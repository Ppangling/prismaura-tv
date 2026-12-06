'use strict';

const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const esbuild = require('esbuild');

const REPO_ROOT = path.resolve(__dirname, '../..');
const RUNTIME_ASSET_PATH = path.join(REPO_ROOT, 'app/src/main/assets/plugin-runtime.js');
const MAX_SCRIPT_BYTES = 1024 * 1024; // Matches Plugins.MAX_SCRIPT (1 MiB)
const IPC_SPILL_THRESHOLD_CHARS = 128 * 1024; // Matches PluginService.IPC_SPILL_THRESHOLD_CHARS
const MAX_REPLY_CHARS = 2 * 1024 * 1024; // Matches PluginService.MAX_REPLY_CHARS

const ALLOWED_MODULES = new Set([
  'axios',
  'crypto-js',
  'dayjs',
  'big-integer',
  'qs',
  'he',
  'cheerio',
  '@react-native-cookies/cookies',
]);

const ALLOWED_CAPABILITY_KEYS = new Set([
  'recommendTags',
  'recommendPlaylistTags',
  'recommendSheets',
  'recommendPlaylists',
  'sheetInfo',
  'playlistInfo',
  'albumInfo',
  'artistWorks',
  'topLists',
  'topDetail',
  'lyric',
  'mvSource',
  'hotSearch',
  'loginQr',
  'accountInfo',
  'userPlaylists',
  'dailyRecommend',
  'personalRadar',
]);

const ALLOWED_SEARCH_TYPES = new Set(['music', 'artist', 'album', 'playlist', 'sheet']);

const DEPRECATED_EXPORTS = {
  primaryKey: '已废弃并被宿主忽略；宿主统一按唯一非空 id 识别实体',
  cacheControl: '已废弃并被宿主忽略；请在 getMediaSource 返回值中使用 maxAge（秒）控制缓存',
  appVersion: '已废弃并被宿主忽略；宿主不按 MusicFree 版本号限制插件加载',
};

const KEYWORDS_PRECEDING_EXPR = new Set([
  'return', 'throw', 'case', 'delete', 'void', 'typeof', 'instanceof',
  'in', 'of', 'new', 'yield', 'await', 'else', 'do',
]);

const CHROME66_TRIM_SCRIPT = `
  (function () {
    try { delete this.globalThis; } catch (_) {}
    try { delete this.BigInt; } catch (_) {}
    try { delete this.structuredClone; } catch (_) {}
    try { delete this.AggregateError; } catch (_) {}
    try { delete this.WeakRef; } catch (_) {}
    try { delete this.FinalizationRegistry; } catch (_) {}
    try { delete Object.fromEntries; } catch (_) {}
    try { delete Object.hasOwn; } catch (_) {}
    try { delete Array.prototype.flat; } catch (_) {}
    try { delete Array.prototype.flatMap; } catch (_) {}
    try { delete Array.prototype.at; } catch (_) {}
    try { delete String.prototype.replaceAll; } catch (_) {}
    try { delete String.prototype.matchAll; } catch (_) {}
    try { delete String.prototype.at; } catch (_) {}
    try { delete Promise.allSettled; } catch (_) {}
    try { delete Promise.any; } catch (_) {}
  })();
`;

/**
 * Removes post-Chrome-66 globals and prototype methods inside a fresh vm context
 * so local execution catches Android 9 TV WebView (Chromium 66) runtime crashes.
 */
function trimSandboxToChrome66(ctx) {
  vm.runInContext(CHROME66_TRIM_SCRIPT, ctx);
}

/**
 * Extracts `line` and `column` inside plugin source from V8 `new Function(...)` stacks.
 * `new Function(arg1, ..., source)` prepends 2 wrapper lines (`function anonymous(...\n) {\n`),
 * so `<anonymous>:3:10` maps to `plugin.js:1:10`.
 */
function extractPluginStackLocation(error) {
  const stack = error && typeof error.stack === 'string' ? error.stack : '';
  if (!stack) return null;
  const lines = stack.split('\n');
  for (const line of lines) {
    const anonMatch = line.match(/<anonymous>:(\d+):(\d+)/);
    if (anonMatch) {
      const rawLine = Number(anonMatch[1]);
      const col = Number(anonMatch[2]);
      if (Number.isFinite(rawLine) && rawLine >= 3) {
        return { line: rawLine - 2, column: col };
      }
    }
  }
  return null;
}

function isIdentStart(ch) {
  if (!ch) return false;
  const c = ch.charCodeAt(0);
  return (c >= 65 && c <= 90) || (c >= 97 && c <= 122) || c === 95 || c === 36 || c > 127;
}

function isIdentPart(ch) {
  if (!ch) return false;
  const c = ch.charCodeAt(0);
  return (c >= 48 && c <= 57) || isIdentStart(ch);
}

function isDigit(ch) {
  if (!ch) return false;
  const c = ch.charCodeAt(0);
  return c >= 48 && c <= 57;
}

/**
 * Tokenizes JS source while tracking 1-based line/column and regex-vs-division state.
 * Emits `{ type, value, line, column }` tokens (comments and whitespace skipped).
 */
function tokenizeJs(source) {
  const tokens = [];
  const len = source.length;
  let i = 0;
  let line = 1;
  let col = 1;
  let canStartRegex = true;
  const templateBraceStack = [];

  function advance(n = 1) {
    for (let k = 0; k < n && i < len; k++) {
      if (source[i] === '\n') {
        line++;
        col = 1;
      } else {
        col++;
      }
      i++;
    }
  }

  function readTemplateTail(startLine, startCol) {
    let raw = '';
    while (i < len) {
      const ch = source[i];
      if (ch === '\\') {
        raw += source.slice(i, i + 2);
        advance(2);
        continue;
      }
      if (ch === '`') {
        advance(1);
        tokens.push({ type: 'template', value: raw, line: startLine, column: startCol });
        canStartRegex = false;
        return;
      }
      if (ch === '$' && source[i + 1] === '{') {
        advance(2);
        tokens.push({ type: 'template_head', value: raw, line: startLine, column: startCol });
        templateBraceStack.push(0);
        canStartRegex = true;
        return;
      }
      raw += ch;
      advance(1);
    }
    tokens.push({ type: 'template', value: raw, line: startLine, column: startCol });
    canStartRegex = false;
  }

  // Shebang
  if (source.startsWith('#!')) {
    while (i < len && source[i] !== '\n') advance(1);
  }

  while (i < len) {
    const ch = source[i];
    const next = source[i + 1] || '';

    // Whitespace
    if (ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n' || ch === '\uFEFF') {
      advance(1);
      continue;
    }

    // Single-line comment
    if (ch === '/' && next === '/') {
      advance(2);
      while (i < len && source[i] !== '\n') advance(1);
      continue;
    }

    // Block comment
    if (ch === '/' && next === '*') {
      advance(2);
      while (i < len && !(source[i] === '*' && source[i + 1] === '/')) advance(1);
      advance(2);
      continue;
    }

    const startLine = line;
    const startCol = col;

    // String literal
    if (ch === "'" || ch === '"') {
      const quote = ch;
      let val = '';
      advance(1);
      while (i < len) {
        const c = source[i];
        if (c === '\\') {
          const esc = source[i + 1] || '';
          val += esc;
          advance(2);
          continue;
        }
        if (c === quote) {
          advance(1);
          break;
        }
        val += c;
        advance(1);
      }
      tokens.push({ type: 'string', value: val, quote, line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }

    // Template literal
    if (ch === '`') {
      advance(1);
      readTemplateTail(startLine, startCol);
      continue;
    }

    // Closing `}` that may resume a `${...}` template literal
    if (ch === '}' && templateBraceStack.length > 0 && templateBraceStack[templateBraceStack.length - 1] === 0) {
      templateBraceStack.pop();
      advance(1);
      readTemplateTail(startLine, startCol);
      continue;
    }

    // Regex literal
    if (ch === '/' && canStartRegex && next !== '/' && next !== '*') {
      let raw = '/';
      advance(1);
      let inCharClass = false;
      while (i < len) {
        const c = source[i];
        if (c === '\\') {
          raw += source.slice(i, i + 2);
          advance(2);
          continue;
        }
        if (c === '[') inCharClass = true;
        else if (c === ']') inCharClass = false;
        else if (c === '/' && !inCharClass) {
          raw += '/';
          advance(1);
          while (i < len && isIdentPart(source[i])) {
            raw += source[i];
            advance(1);
          }
          break;
        } else if (c === '\n') {
          break;
        }
        raw += c;
        advance(1);
      }
      tokens.push({ type: 'regex', value: raw, line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }

    // Numeric literal (including BigInt `123n` and numeric separators `1_000`)
    if (isDigit(ch) || (ch === '.' && isDigit(next))) {
      let raw = '';
      if (ch === '0' && (next === 'x' || next === 'X' || next === 'b' || next === 'B' || next === 'o' || next === 'O')) {
        raw += ch + next;
        advance(2);
        while (i < len && (/[0-9a-fA-F_]/.test(source[i]))) {
          raw += source[i];
          advance(1);
        }
      } else {
        while (i < len && (isDigit(source[i]) || source[i] === '_')) {
          raw += source[i];
          advance(1);
        }
        if (source[i] === '.') {
          raw += '.';
          advance(1);
          while (i < len && (isDigit(source[i]) || source[i] === '_')) {
            raw += source[i];
            advance(1);
          }
        }
        if (source[i] === 'e' || source[i] === 'E') {
          raw += source[i];
          advance(1);
          if (source[i] === '+' || source[i] === '-') {
            raw += source[i];
            advance(1);
          }
          while (i < len && (isDigit(source[i]) || source[i] === '_')) {
            raw += source[i];
            advance(1);
          }
        }
      }
      if (source[i] === 'n') {
        raw += 'n';
        advance(1);
      }
      tokens.push({ type: 'number', value: raw, line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }

    // Identifier / keyword
    if (isIdentStart(ch)) {
      let raw = '';
      while (i < len && isIdentPart(source[i])) {
        raw += source[i];
        advance(1);
      }
      tokens.push({ type: 'ident', value: raw, line: startLine, column: startCol });
      const prev = tokens.length >= 2 ? tokens[tokens.length - 2] : null;
      const isPropAccess = prev && prev.type === 'punct' && (prev.value === '.' || prev.value === '?.');
      canStartRegex = !isPropAccess && KEYWORDS_PRECEDING_EXPR.has(raw);
      continue;
    }

    // Multi-char punctuators (pay special attention to Chrome >66 operators)
    const three = source.slice(i, i + 3);
    const two = source.slice(i, i + 2);

    if (three === '??=' || three === '||=' || three === '&&=' || three === '===' || three === '!==' ||
        three === '>>>' || three === '...' || three === '**=' || three === '<<=' || three === '>>=') {
      advance(3);
      tokens.push({ type: 'punct', value: three, line: startLine, column: startCol });
      canStartRegex = true;
      continue;
    }

    // Optional chaining `?.` (per ECMAScript spec, `?.` followed by a decimal digit is `?` + `.5`)
    if (two === '?.' && !isDigit(source[i + 2] || '')) {
      advance(2);
      tokens.push({ type: 'punct', value: '?.', line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }

    if (two === '??' || two === '||' || two === '&&' || two === '==' || two === '!=' ||
        two === '<=' || two === '>=' || two === '=>' || two === '**' || two === '++' ||
        two === '--' || two === '+=' || two === '-=' || two === '*=' || two === '/=' ||
        two === '%=' || two === '&=' || two === '|=' || two === '^=' || two === '<<' || two === '>>') {
      advance(2);
      tokens.push({ type: 'punct', value: two, line: startLine, column: startCol });
      canStartRegex = two !== '++' && two !== '--';
      continue;
    }

    // Single-char punctuators & template brace tracking
    if (ch === '{' && templateBraceStack.length > 0) {
      templateBraceStack[templateBraceStack.length - 1]++;
    } else if (ch === '}' && templateBraceStack.length > 0) {
      templateBraceStack[templateBraceStack.length - 1]--;
    }

    advance(1);
    tokens.push({ type: 'punct', value: ch, line: startLine, column: startCol });
    canStartRegex = ch !== ')' && ch !== ']' && ch !== '}';
  }

  return tokens;
}

const FORBIDDEN_GLOBALS = {
  Buffer: {
    severity: 'error',
    code: 'FORBIDDEN_GLOBAL_BUFFER',
    message: '禁止使用 Node.js 全局 Buffer（电视 WebView 中为 undefined）',
    hint: '请改用 Uint8Array / DataView / ArrayBuffer，或通过宿主 axios arraybuffer / fetch 二进制桥接',
  },
  BigInt: {
    severity: 'error',
    code: 'FORBIDDEN_GLOBAL_BIGINT',
    message: '禁止使用全局 BigInt（Android 9 TV Chrome 66 不支持，Chrome 67+ 才引入）',
    hint: "请改用内置模块 require('big-integer')",
  },
  globalThis: {
    severity: 'error',
    code: 'FORBIDDEN_GLOBAL_GLOBALTHIS',
    message: '禁止直接使用未加 typeof 守卫的 globalThis（Chrome 71+ 才引入，Chrome 66 会抛 ReferenceError）',
    hint: '请改用 window / global / env 形参，或使用 typeof globalThis !== "undefined" 守卫',
  },
  structuredClone: {
    severity: 'error',
    code: 'FORBIDDEN_GLOBAL_STRUCTURED_CLONE',
    message: '禁止使用 structuredClone（Chrome 98+ 才引入）',
    hint: '请改用 JSON.parse(JSON.stringify(...)) 或显式对象浅/深拷贝',
  },
  XMLHttpRequest: {
    severity: 'error',
    code: 'FORBIDDEN_BROWSER_XHR',
    message: '禁止使用 XMLHttpRequest（沙箱已封锁直接网络加载且无法携带插件 Cookie）',
    hint: "请改用内置 require('axios') 或全局 fetch",
  },
  WebSocket: {
    severity: 'error',
    code: 'FORBIDDEN_BROWSER_WS',
    message: '禁止使用 WebSocket（插件沙箱禁止直连套接字）',
    hint: '请仅通过 HTTP(S) 桥接请求数据',
  },
  localStorage: {
    severity: 'error',
    code: 'FORBIDDEN_DOM_STORAGE',
    message: '禁止使用 localStorage（WebView domStorageEnabled=false，访问会抛异常或为空）',
    hint: '插件必须保持无状态；登录态请通过 @react-native-cookies/cookies 或扫码返回 variables 持久化',
  },
  sessionStorage: {
    severity: 'error',
    code: 'FORBIDDEN_DOM_STORAGE',
    message: '禁止使用 sessionStorage（WebView domStorageEnabled=false）',
    hint: '插件每次调用均会重新加载，请勿依赖浏览器会话存储',
  },
  indexedDB: {
    severity: 'error',
    code: 'FORBIDDEN_INDEXED_DB',
    message: '禁止使用 indexedDB（WebView 沙箱禁用持久化 DOM 存储）',
    hint: '请保持插件无状态',
  },
  atob: {
    severity: 'warning',
    code: 'WARN_ATOB_BTOA',
    message: '检测到调用 atob()（处理 UTF-8 多字节或 URL-Safe Base64 时易抛 InvalidCharacterError）',
    hint: '二进制请求建议直接使用 responseType: "arraybuffer" 或自备纯 JS Base64 解码',
  },
  btoa: {
    severity: 'warning',
    code: 'WARN_ATOB_BTOA',
    message: '检测到调用 btoa()（传入非 Latin1 字符在 WebView 中会直接抛 InvalidCharacterError）',
    hint: "建议改用 require('crypto-js').enc.Base64 或纯字节编码",
  },
};

const POST_CHROME66_STATIC_CALLS = {
  'Object.fromEntries': 'Chrome 73+ 才支持 Object.fromEntries（扫码确认解析参数常用，Chrome 66 会抛 TypeError）；请改用 forEach / reduce 手动组装对象',
  'Object.hasOwn': 'Chrome 93+ 才支持 Object.hasOwn；请改用 Object.prototype.hasOwnProperty.call(obj, key)',
  'Promise.allSettled': 'Chrome 76+ 才支持 Promise.allSettled；请改用 Promise.all(list.map(p => p.then(v => ({status:"fulfilled",value:v}), r => ({status:"rejected",reason:r}))))',
  'Promise.any': 'Chrome 85+ 才支持 Promise.any；请改用自定义竞速封装',
};

const POST_CHROME66_PROTOTYPE_METHODS = {
  replaceAll: 'Chrome 85+ 才支持 String.prototype.replaceAll；若作用于字符串请改用 str.replace(/.../g, ...) 或 split().join()',
  matchAll: 'Chrome 73+ 才支持 String.prototype.matchAll；若作用于字符串请改用带 /g 的 RegExp.prototype.exec 循环',
  flatMap: 'Chrome 69+ 才支持 Array.prototype.flatMap；若作用于数组请改用 reduce / map + concat',
};

function isLocalDeclarationContext(tokens, idx) {
  const prev = tokens[idx - 1];
  if (!prev) return false;
  if (prev.type === 'ident' && (prev.value === 'var' || prev.value === 'let' || prev.value === 'const' || prev.value === 'function' || prev.value === 'class')) {
    return true;
  }
  return false;
}

function collectDeclaredTopLevelOrParamNames(tokens) {
  const declared = new Set();
  for (let i = 0; i < tokens.length; i++) {
    const t = tokens[i];
    if (t.type === 'ident' && (t.value === 'var' || t.value === 'let' || t.value === 'const' || t.value === 'function' || t.value === 'class')) {
      const next = tokens[i + 1];
      if (next && next.type === 'ident') {
        declared.add(next.value);
      }
    }
  }
  return declared;
}

function isObjectPropertyKey(tokens, idx) {
  const prev = tokens[idx - 1];
  const next = tokens[idx + 1];
  if (!next || next.type !== 'punct' || next.value !== ':') return false;
  // Distinguish `{ Buffer: 1 }` from ternary `cond ? Buffer : null`
  if (prev && prev.type === 'punct' && prev.value === '?') return false;
  return true;
}

function hasTypeofGuardNearby(tokens, idx, identName) {
  const start = Math.max(0, idx - 12);
  for (let k = start; k < idx; k++) {
    const a = tokens[k];
    const b = tokens[k + 1];
    if (a && a.type === 'ident' && a.value === 'typeof' &&
        b && b.type === 'ident' && b.value === identName) {
      return true;
    }
  }
  return false;
}

function hasGuardNearby(tokens, idx, targetFirstIdent, targetSecondIdent) {
  if (hasTypeofGuardNearby(tokens, idx, targetFirstIdent)) return true;
  const start = Math.max(0, idx - 12);
  for (let k = start; k < idx; k++) {
    const a = tokens[k];
    const b = tokens[k + 1];
    const c = tokens[k + 2];
    if (a && a.type === 'ident' && a.value === targetFirstIdent &&
        b && b.type === 'punct' && b.value === '.' &&
        c && c.type === 'ident' && c.value === targetSecondIdent) {
      // Preceded by `if (Object.fromEntries)` or `Object.fromEntries ? ...`
      const nextAfter = tokens[k + 3];
      if (!nextAfter || !(nextAfter.type === 'punct' && nextAfter.value === '(')) {
        return true;
      }
    }
  }
  return false;
}

function hasAnyTypeofCheckInFile(tokens, identName) {
  for (let i = 0; i < tokens.length - 1; i++) {
    if (tokens[i].type === 'ident' && tokens[i].value === 'typeof' &&
        tokens[i + 1].type === 'ident' && tokens[i + 1].value === identName) {
      return true;
    }
  }
  return false;
}

function scanChrome66AndSandboxTokens(source) {
  const errors = [];
  const warnings = [];
  const tokens = tokenizeJs(source);
  const declaredNames = collectDeclaredTopLevelOrParamNames(tokens);
  const fileHasTypeofBigInt = hasAnyTypeofCheckInFile(tokens, 'BigInt');

  for (let i = 0; i < tokens.length; i++) {
    const tok = tokens[i];
    const prev = tokens[i - 1];
    const next = tokens[i + 1];

    if (tok.type === 'punct') {
      if (tok.value === '?.') {
        errors.push({
          code: 'CHROME66_OPTIONAL_CHAINING',
          line: tok.line,
          column: tok.column,
          message: '禁止使用可选链 "?."（Android 9 TV Chrome 66 会直接抛出 SyntaxError，整份插件无法加载）',
          hint: '请改用显式判空：obj && obj.prop',
        });
      } else if (tok.value === '??' || tok.value === '??=') {
        errors.push({
          code: 'CHROME66_NULLISH',
          line: tok.line,
          column: tok.column,
          message: `禁止使用空值合并运算符 "${tok.value}"（Chrome 80+ 才支持，Chrome 66 会直接抛出 SyntaxError）`,
          hint: '请改用 val != null ? val : fallback',
        });
      } else if (tok.value === '||=' || tok.value === '&&=') {
        errors.push({
          code: 'CHROME66_LOGICAL_ASSIGN',
          line: tok.line,
          column: tok.column,
          message: `禁止使用逻辑赋值运算符 "${tok.value}"（Chrome 85+ 才支持，Chrome 66 会直接抛出 SyntaxError）`,
          hint: `请改用 a = a ${tok.value.slice(0, 2)} b`,
        });
      }
      continue;
    }

    if (tok.type === 'number') {
      if (tok.value.endsWith('n')) {
        errors.push({
          code: 'CHROME66_BIGINT_LITERAL',
          line: tok.line,
          column: tok.column,
          message: `禁止使用 BigInt 字面量 "${tok.value}"（Android 9 TV Chrome 66 会抛出 SyntaxError）`,
          hint: "请改用内置模块 require('big-integer')",
        });
      } else if (tok.value.includes('_')) {
        errors.push({
          code: 'CHROME66_NUMERIC_SEPARATOR',
          line: tok.line,
          column: tok.column,
          message: `禁止使用数值分隔符 "${tok.value}"（Chrome 75+ 才支持，Chrome 66 会抛出 SyntaxError）`,
          hint: `请去掉下划线改为 ${tok.value.replace(/_/g, '')}`,
        });
      }
      continue;
    }

    if (tok.type !== 'ident') continue;

    const isPropertyAccess = prev && prev.type === 'punct' && (prev.value === '.' || prev.value === '?.');

    // Static require('...') whitelist check
    if (!isPropertyAccess && (tok.value === 'require' || tok.value === '__musicfree_require')) {
      const openParen = tokens[i + 1];
      const arg = tokens[i + 2];
      const closeParen = tokens[i + 3];
      if (openParen && openParen.type === 'punct' && openParen.value === '(' &&
          arg && arg.type === 'string' &&
          closeParen && closeParen.type === 'punct' && (closeParen.value === ')' || closeParen.value === ',')) {
        if (!ALLOWED_MODULES.has(arg.value)) {
          errors.push({
            code: 'UNSUPPORTED_REQUIRE_MODULE',
            line: arg.line,
            column: arg.column,
            message: `不支持的 require 模块 "${arg.value}"（宿主运行时会直接抛错）`,
            hint: '仅允许 require 内置模块：' + Array.from(ALLOWED_MODULES).join(', '),
          });
        }
      }
    }

    // Post-Chrome-66 static method calls: Object.fromEntries(...), Promise.allSettled(...), etc.
    if (!isPropertyAccess && (tok.value === 'Object' || tok.value === 'Promise')) {
      const dot = tokens[i + 1];
      const member = tokens[i + 2];
      const paren = tokens[i + 3];
      if (dot && dot.type === 'punct' && dot.value === '.' &&
          member && member.type === 'ident' &&
          paren && paren.type === 'punct' && paren.value === '(') {
        const fullKey = `${tok.value}.${member.value}`;
        if (Object.prototype.hasOwnProperty.call(POST_CHROME66_STATIC_CALLS, fullKey) &&
            !hasGuardNearby(tokens, i, tok.value, member.value)) {
          errors.push({
            code: 'CHROME66_BUILTIN_API',
            line: tok.line,
            column: tok.column,
            message: `禁止无守卫调用 ${fullKey}()`,
            hint: POST_CHROME66_STATIC_CALLS[fullKey],
          });
        }
      }
    }

    // Post-Chrome-66 prototype method warnings: .replaceAll(...), .matchAll(...), .flatMap(...)
    if (isPropertyAccess && Object.prototype.hasOwnProperty.call(POST_CHROME66_PROTOTYPE_METHODS, tok.value)) {
      if (next && next.type === 'punct' && next.value === '(') {
        const owner = tokens[i - 2];
        const isKnownSafeModule = owner && owner.type === 'ident' && (owner.value === 'cheerio' || owner.value === '$');
        if (!isKnownSafeModule) {
          warnings.push({
            code: 'WARN_CHROME66_METHOD',
            line: tok.line,
            column: tok.column,
            message: `检测到调用 .${tok.value}()（Chrome 66 原生原型不含该方法）`,
            hint: POST_CHROME66_PROTOTYPE_METHODS[tok.value],
          });
        }
      }
    }

    // Unqualified global identifier checks
    if (!isPropertyAccess &&
        Object.prototype.hasOwnProperty.call(FORBIDDEN_GLOBALS, tok.value) &&
        !declaredNames.has(tok.value) &&
        !isLocalDeclarationContext(tokens, i) &&
        !isObjectPropertyKey(tokens, i)) {
      if (hasTypeofGuardNearby(tokens, i, tok.value)) continue;
      const spec = FORBIDDEN_GLOBALS[tok.value];
      if (tok.value === 'BigInt' && fileHasTypeofBigInt) {
        warnings.push({
          code: 'WARN_GUARDED_BIGINT',
          line: tok.line,
          column: tok.column,
          message: '检测到调用全局 BigInt（文件中虽含 typeof BigInt 判断不会导致整包加载失败，但在 Chrome 66 电视上 BigInt 为 undefined）',
          hint: "若该分支涉及登录 RSA 签名或核心解析逻辑，请改用内置 require('big-integer')，否则在 Android 9 TV 上会走入不支持分支",
        });
        continue;
      }
      const item = {
        code: spec.code,
        line: tok.line,
        column: tok.column,
        message: spec.message,
        hint: spec.hint,
      };
      if (spec.severity === 'error') errors.push(item);
      else warnings.push(item);
    }
  }

  return { errors, warnings };
}

function runEsbuildChecks(source) {
  const errors = [];
  try {
    esbuild.transformSync(source, { loader: 'js', target: 'esnext', logLevel: 'silent' });
  } catch (err) {
    const list = (err && Array.isArray(err.errors) && err.errors.length) ? err.errors : [err];
    for (const item of list) {
      const loc = item && item.location ? item.location : null;
      errors.push({
        code: 'JS_SYNTAX_ERROR',
        line: loc ? loc.line : 1,
        column: loc ? loc.column + 1 : 1,
        message: 'JavaScript 语法错误：' + (item.text || item.message || String(item)),
        hint: '请先修复基础 JS 语法错误',
      });
    }
    return errors;
  }

  try {
    esbuild.transformSync(source, { loader: 'js', target: 'chrome66', logLevel: 'silent' });
  } catch (err) {
    const list = (err && Array.isArray(err.errors) && err.errors.length) ? err.errors : [err];
    for (const item of list) {
      const text = item.text || item.message || String(item);
      // Skip duplicate BigInt report if already caught with richer message by token scanner
      if (/Big integer literals/i.test(text)) continue;
      const loc = item && item.location ? item.location : null;
      errors.push({
        code: 'CHROME66_TARGET_UNSUPPORTED',
        line: loc ? loc.line : 1,
        column: loc ? loc.column + 1 : 1,
        message: 'Chrome 66 引擎不支持的特性：' + text,
        hint: '请改写为 ES2017 / Chrome 66 兼容语法（例如避免正则后行断言 (?<=...) 或 Unicode 属性转义）',
      });
    }
  }
  return errors;
}

function inspectDescribeAndExports(source, runtimeCode, appVersion) {
  const errors = [];
  const warnings = [];

  function runIsolatedLoad() {
    const localEffects = [];
    const ctx = {
      console: { log() {}, info() {}, warn() {}, error() {}, debug() {} },
      setTimeout: function () {
        localEffects.push({ type: 'timer', fn: 'setTimeout' });
        return 0;
      },
      clearTimeout: function () {},
      setInterval: function () {
        localEffects.push({ type: 'timer', fn: 'setInterval' });
        return 0;
      },
      clearInterval: function () {},
      URL,
      URLSearchParams,
      TextEncoder,
      TextDecoder,
      __recordCookieEffect: function (action) {
        localEffects.push({ type: 'cookies', action });
      },
      PrismBridge: {
        request: function (_id, rawSpec) {
          let url = '';
          try { url = JSON.parse(rawSpec).url || ''; } catch (_) {}
          localEffects.push({ type: 'network', url });
        },
        abortRequest: function () {},
        result: function () {},
        cookies: function (action) {
          localEffects.push({ type: 'cookies', action });
          return JSON.stringify({ ok: true, value: {} });
        },
      },
    };
    ctx.window = ctx;
    vm.createContext(ctx);
    vm.runInContext(runtimeCode, ctx);
    trimSandboxToChrome66(ctx);

    vm.runInContext(`
      (function () {
        var OrigFunction = Function;
        window.__capturedPluginExport = null;
        window.Function = function () {
          var fn = OrigFunction.apply(this, arguments);
          return function () {
            var origRequire = arguments[0];
            var modArg = arguments[2];
            var loading = true;
            if (typeof origRequire === 'function') {
              var wrappedRequire = function (name) {
                var target = origRequire(name);
                if (name === '@react-native-cookies/cookies' && target) {
                  var proxy = {};
                  ['get', 'set', 'setFromResponse', 'clearAll', 'flush'].forEach(function (act) {
                    proxy[act] = function () {
                      if (loading) window.__recordCookieEffect(act);
                      return Promise.resolve(act === 'get' ? {} : true);
                    };
                  });
                  proxy.default = proxy;
                  return proxy;
                }
                return target;
              };
              arguments[0] = wrappedRequire;
              arguments[1] = wrappedRequire;
            }
            try {
              var res = fn.apply(this, arguments);
              if (modArg && typeof modArg === 'object' && 'exports' in modArg) {
                window.__capturedPluginExport = (modArg.exports && modArg.exports.default) || modArg.exports;
              }
              return res;
            } finally {
              loading = false;
            }
          };
        };
        window.Function.prototype = OrigFunction.prototype;
      })();
    `, ctx);

    const metaJson = ctx.PrismEngine.load(source, {}, appVersion);
    const meta = JSON.parse(metaJson);
    const snapshotJson = vm.runInContext(`
      (function () {
        var p = window.__capturedPluginExport || {};
        var fnNames = Object.keys(p).filter(function (k) { return typeof p[k] === 'function'; }).sort();
        var ownKeys = Object.keys(p);
        return JSON.stringify({
          ownKeys: ownKeys,
          fnNames: fnNames,
          capabilities: p.capabilities && typeof p.capabilities === 'object' ? p.capabilities : null,
          supportedSearchType: Array.isArray(p.supportedSearchType) ? p.supportedSearchType : null
        });
      })();
    `, ctx);
    return { meta, effects: localEffects, rawExport: JSON.parse(snapshotJson) };
  }

  let first;
  let second;
  try {
    first = runIsolatedLoad();
    second = runIsolatedLoad();
  } catch (error) {
    const loc = extractPluginStackLocation(error);
    errors.push({
      code: 'DESCRIBE_LOAD_FAILED',
      line: loc ? loc.line : null,
      column: loc ? loc.column : null,
      message: '插件在匿名沙箱（describe 阶段，空 variables）加载失败：' + (error && error.message ? error.message : String(error)),
      hint: '安装/更新阶段 env.getUserVariables() 为空对象且禁止 Cookie/网络访问，请勿在模块顶层直接依赖登录凭据或 Chrome >66 API',
    });
    return { metadata: null, errors, warnings };
  }

  const rawExport = first.rawExport;
  const sideEffects = first.effects;
  for (const eff of sideEffects) {
    if (eff.type === 'network') {
      errors.push({
        code: 'DESCRIBE_NETWORK_CALL',
        line: null,
        column: null,
        message: '模块顶层加载阶段发起了网络请求' + (eff.url ? `（${eff.url}）` : ''),
        hint: '插件每次调用都会重新执行模块，且安装校验（describe）不应发起网络请求；请将请求移入具体协议方法内部',
      });
    } else if (eff.type === 'cookies') {
      errors.push({
        code: 'DESCRIBE_COOKIE_CALL',
        line: null,
        column: null,
        message: `模块顶层加载阶段调用了 Cookie API（${eff.action}）`,
        hint: '电视端 describe 阶段未绑定 pluginId，调用 Cookie API 会直接报错「未选择插件」',
      });
    } else if (eff.type === 'timer') {
      warnings.push({
        code: 'DESCRIBE_TIMER',
        line: null,
        column: null,
        message: `模块顶层注册了 ${eff.fn} 定时器`,
        hint: '宿主按单次调用无状态运行，顶层后台定时器无法跨调用保持且可能拖慢沙箱回收',
      });
    }
  }

  if (JSON.stringify(first.meta) !== JSON.stringify(second.meta)) {
    warnings.push({
      code: 'NON_DETERMINISTIC_DESCRIBE',
      line: null,
      column: null,
      message: '连续两次无状态加载产生的 describe 元数据不一致',
      hint: '请确保插件导出结构确定且不依赖随机动态能力位',
    });
  }

  // Deprecated metadata fields
  for (const key of Object.keys(DEPRECATED_EXPORTS)) {
    if (rawExport.ownKeys.includes(key)) {
      warnings.push({
        code: 'DEPRECATED_METADATA_FIELD',
        line: null,
        column: null,
        message: `导出了已废弃字段 module.exports.${key}`,
        hint: DEPRECATED_EXPORTS[key],
      });
    }
  }

  // Capabilities audit
  const fnSet = new Set(rawExport.fnNames);
  const rawCaps = rawExport.capabilities || {};
  const capMethodMap = {
    recommendTags: ['getRecommendPlaylistTags', 'getRecommendSheetTags'],
    recommendPlaylistTags: ['getRecommendPlaylistTags', 'getRecommendSheetTags'],
    recommendSheets: ['getRecommendPlaylistsByTag', 'getRecommendSheetsByTag'],
    recommendPlaylists: ['getRecommendPlaylistsByTag', 'getRecommendSheetsByTag'],
    sheetInfo: ['getPlaylistInfo', 'getMusicSheetInfo'],
    playlistInfo: ['getPlaylistInfo', 'getMusicSheetInfo'],
    albumInfo: ['getAlbumInfo'],
    artistWorks: ['getArtistWorks'],
    topLists: ['getTopLists'],
    topDetail: ['getTopListDetail'],
    lyric: ['getLyric'],
    mvSource: ['getMvSource'],
    hotSearch: ['getHotSearch'],
    loginQr: ['getLoginSession', 'pollLoginStatus'],
    accountInfo: ['getAccountInfo'],
    userPlaylists: ['getUserPlaylists'],
    dailyRecommend: ['getDailyRecommendations'],
    personalRadar: ['getPersonalRadar'],
  };

  for (const key of Object.keys(rawCaps)) {
    const val = rawCaps[key];
    if (!ALLOWED_CAPABILITY_KEYS.has(key)) {
      warnings.push({
        code: 'UNKNOWN_CAPABILITY_KEY',
        line: null,
        column: null,
        message: `capabilities 包含未知或不可关闭的能力键 "${key}"`,
        hint: '可关闭能力键参见 docs/PLUGIN_API.md §4.1（search / media / importSheet / importItem 不可通过 capabilities 关闭）',
      });
      continue;
    }
    if (val === true) {
      const requiredMethods = capMethodMap[key] || [];
      const hasImpl = key === 'loginQr'
        ? requiredMethods.every((m) => fnSet.has(m))
        : requiredMethods.some((m) => fnSet.has(m));
      if (!hasImpl) {
        errors.push({
          code: 'CAPABILITY_TRUE_WITHOUT_METHOD',
          line: null,
          column: null,
          message: `capabilities.${key} 设为 true，但未导出对应实现函数（${requiredMethods.join(' / ')}）`,
          hint: 'capabilities 只能设为 false 收窄空实现，不能凭 true 凭空开启未实现的方法',
        });
      } else {
        warnings.push({
          code: 'CAPABILITY_REDUNDANT_TRUE',
          line: null,
          column: null,
          message: `capabilities.${key}: true 为冗余配置（宿主会自动探测导出函数，仅在收窄关闭时填写 false）`,
          hint: '建议删去值为 true 的项，仅保留需要显式关闭的 false 项',
        });
      }
    } else if (val !== false && val !== undefined) {
      warnings.push({
        code: 'INVALID_CAPABILITY_VALUE',
        line: null,
        column: null,
        message: `capabilities.${key} 的值应为布尔 false（当前为 ${JSON.stringify(val)}）`,
        hint: '请仅使用 false 关闭占位实现',
      });
    }
  }

  // Paired & cross-capability dependencies
  const hasLoginSession = fnSet.has('getLoginSession');
  const hasPollLogin = fnSet.has('pollLoginStatus');
  if (rawCaps.loginQr !== false && (hasLoginSession !== hasPollLogin)) {
    errors.push({
      code: 'INCOMPLETE_LOGIN_QR',
      line: null,
      column: null,
      message: `扫码登录方法未成对实现（getLoginSession=${hasLoginSession}, pollLoginStatus=${hasPollLogin}）`,
      hint: '电视端要求同时实现 getLoginSession 与 pollLoginStatus 才会显示「扫码登录」入口',
    });
  }

  const meta = first.meta;
  if (meta.userPlaylists && !meta.sheetInfo) {
    errors.push({
      code: 'MISSING_PLAYLIST_INFO_FOR_USER_PLAYLISTS',
      line: null,
      column: null,
      message: '导出了 getUserPlaylists，但缺少歌单详情接口（getPlaylistInfo 或 getMusicSheetInfo）',
      hint: '「我的 → 云端」与配置页账号歌单依赖歌单详情接口打开，缺失时电视端不会展示账号歌单入口（docs/PLUGIN_API.md §4.8）',
    });
  }

  if (meta.recommendSheets && !meta.sheetInfo) {
    errors.push({
      code: 'MISSING_PLAYLIST_INFO_FOR_RECOMMEND',
      line: null,
      column: null,
      message: '导出了推荐歌单列表接口，但缺少歌单详情接口（getPlaylistInfo 或 getMusicSheetInfo）',
      hint: '宿主需要歌单详情接口才能将插件列入首页推荐音源',
    });
  }

  if (meta.topLists !== meta.topDetail) {
    errors.push({
      code: 'INCOMPLETE_TOP_LISTS',
      line: null,
      column: null,
      message: `榜单接口未成对生效（topLists=${meta.topLists}, topDetail=${meta.topDetail}）`,
      hint: 'getTopLists 与 getTopListDetail 需同时具备，电视端发现页才能展示榜单',
    });
  }

  if (Array.isArray(rawExport.supportedSearchType)) {
    const unknownTypes = rawExport.supportedSearchType.filter((t) => !ALLOWED_SEARCH_TYPES.has(t));
    if (unknownTypes.length) {
      warnings.push({
        code: 'UNSUPPORTED_SEARCH_TYPE',
        line: null,
        column: null,
        message: `supportedSearchType 包含宿主不使用的类型：${JSON.stringify(unknownTypes)}`,
        hint: "PrismAura TV 仅识别 'music' | 'artist' | 'album' | 'playlist' | 'sheet'",
      });
    }
  }

  return { metadata: meta, errors, warnings };
}

function readDefaultAppVersion() {
  try {
    const props = fs.readFileSync(path.join(REPO_ROOT, 'gradle.properties'), 'utf8');
    const match = props.match(/^\s*appVersionName\s*=\s*(.+)\s*$/m);
    if (match && match[1]) return match[1].trim();
  } catch (_) {}
  return '0.11.0';
}

/**
 * Tier 1 Gate (`check`): fast offline Chrome 66 syntax, sandbox purity, and metadata contract gate.
 */
function checkPluginSource(rawSource, options = {}) {
  const startedAt = Date.now();
  const source = String(rawSource == null ? '' : rawSource).replace(/^\uFEFF/, '');
  const runtimeCode = options.runtimeCode || fs.readFileSync(RUNTIME_ASSET_PATH, 'utf8');
  const appVersion = options.appVersion || readDefaultAppVersion();
  const errors = [];
  const warnings = [];

  const byteLen = Buffer.byteLength(source, 'utf8');
  if (!source.trim()) {
    errors.push({
      code: 'EMPTY_SCRIPT',
      line: 1,
      column: 1,
      message: '插件脚本内容为空',
      hint: '请提供有效的 CommonJS 插件文件',
    });
    return { ok: false, errors, warnings, metadata: null, durationMs: Date.now() - startedAt };
  }

  if (byteLen > MAX_SCRIPT_BYTES) {
    errors.push({
      code: 'SCRIPT_TOO_LARGE',
      line: 1,
      column: 1,
      message: `插件脚本体积（${(byteLen / 1024).toFixed(1)} KiB）超过客户端 1024 KiB 上限`,
      hint: '请精简打包体积至 1 MiB 以内',
    });
  }

  if (source.trimStart().startsWith('<')) {
    errors.push({
      code: 'HTML_PAYLOAD',
      line: 1,
      column: 1,
      message: '脚本内容以 "<" 开头，疑似 HTML 错误页而非插件代码',
      hint: '请检查下载链接或构建产物',
    });
    return { ok: false, errors, warnings, metadata: null, durationMs: Date.now() - startedAt };
  }

  const esbuildErrors = runEsbuildChecks(source);
  errors.push(...esbuildErrors);

  // If basic JS syntax is broken, skip lexer/load noise and return syntax errors directly
  if (esbuildErrors.some((e) => e.code === 'JS_SYNTAX_ERROR')) {
    return { ok: false, errors, warnings, metadata: null, durationMs: Date.now() - startedAt };
  }

  const scanned = scanChrome66AndSandboxTokens(source);
  errors.push(...scanned.errors);
  warnings.push(...scanned.warnings);

  const described = inspectDescribeAndExports(source, runtimeCode, appVersion);
  errors.push(...described.errors);
  warnings.push(...described.warnings);

  return {
    ok: errors.length === 0,
    errors,
    warnings,
    metadata: described.metadata,
    durationMs: Date.now() - startedAt,
  };
}

function privateKeysOf(obj) {
  if (!obj || typeof obj !== 'object') return [];
  return Object.keys(obj).filter((k) => k.startsWith('_') && obj[k] !== undefined && obj[k] !== null && obj[k] !== '');
}

function detectSmallArtworkDimension(url) {
  const s = String(url || '');
  if (!s) return null;
  // Common music CDN thumbnail patterns: ?param=120y120, /120x120/, _100x100.jpg, /T002R150x150M000
  const patterns = [
    /[?&]param=(\d{2,4})y(\d{2,4})\b/i,
    /\b(\d{2,4})x(\d{2,4})\b/i,
    /R(\d{2,4})x(\d{2,4})M/i,
  ];
  for (const re of patterns) {
    const m = s.match(re);
    if (m) {
      const w = Number(m[1]);
      const h = Number(m[2]);
      if (w > 0 && h > 0 && Math.max(w, h) < 300) {
        return `${w}x${h}`;
      }
    }
  }
  return null;
}

function auditTrackList(tracks, contextLabel) {
  const errors = [];
  const warnings = [];
  const seenIds = new Set();
  let warnedDuration = false;
  let warnedArtwork = false;
  let missingIdCount = 0;
  let duplicateId = null;

  for (const item of tracks) {
    if (!item || typeof item !== 'object') continue;
    const rawId = item.id == null ? '' : String(item.id).trim();
    if (!rawId) {
      missingIdCount++;
    } else if (seenIds.has(rawId) && duplicateId === null) {
      duplicateId = rawId;
    } else {
      seenIds.add(rawId);
    }

    if (!warnedDuration && item.duration != null) {
      const dur = Number(item.duration);
      if (Number.isFinite(dur) && dur > 36000) {
        warnedDuration = true;
        warnings.push(`${contextLabel} 返回的曲目 duration=${dur} 疑似毫秒单位（协议要求单位为秒，如 240 表示 4 分钟）`);
      }
    }

    const art = item.artwork || item.coverImg || '';
    if (!warnedArtwork && art) {
      if (!/^https?:\/\//i.test(String(art))) {
        warnedArtwork = true;
        warnings.push(`${contextLabel} 曲目封面地址非 http(s) 协议：${String(art).slice(0, 60)}`);
      } else {
        const small = detectSmallArtworkDimension(art);
        if (small) {
          warnedArtwork = true;
          warnings.push(`${contextLabel} 曲目封面尺寸偏小（检测到 ${small}），电视大屏建议返回 >=500x500 封面以免发虚`);
        }
      }
    }
  }

  if (missingIdCount > 0) {
    errors.push(`${contextLabel} 存在 ${missingIdCount} 首曲目缺少非空唯一 id（primaryKey 已废弃，曲目必须有非空 id）`);
  }
  if (duplicateId !== null) {
    warnings.push(`${contextLabel} 同一页内出现重复曲目 id="${duplicateId}"（多 P / 分集也须使用独立唯一 id）`);
  }

  return { errors, warnings };
}

function validateMediaSourceObject(ms, label) {
  const errors = [];
  const warnings = [];
  if (!ms || typeof ms !== 'object') {
    errors.push(`${label} getMediaSource 未返回有效对象`);
    return { ok: false, errors, warnings };
  }
  const url = typeof ms.url === 'string' ? ms.url.trim() : '';
  if (!url) {
    errors.push(`${label} getMediaSource 返回的 url 为空`);
    return { ok: false, errors, warnings };
  }
  try {
    const parsed = new URL(url);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      errors.push(`${label} getMediaSource url 协议无效（仅支持 http/https）：${parsed.protocol}`);
    }
    if (parsed.username || parsed.password) {
      errors.push(`${label} getMediaSource url 禁止内嵌用户名或密码（宿主会直接拒绝该流地址）`);
    }
  } catch (_) {
    errors.push(`${label} getMediaSource 返回了无法解析的 URL`);
  }

  const hasEkey = typeof ms.ekey === 'string' && ms.ekey.trim().length > 0;
  const hasCek = typeof ms.cek === 'string' && ms.cek.trim().length > 0;
  if (hasEkey && hasCek) {
    errors.push(`${label} getMediaSource 同时返回了 ekey 与 cek（两者互斥，宿主 requireSupportedAudioEncryption 会直接抛错）`);
  }

  if (ms.maxAge !== undefined && ms.maxAge !== null) {
    if (typeof ms.maxAge !== 'number' || !Number.isFinite(ms.maxAge)) {
      warnings.push(`${label} MediaSource.maxAge 应为有限数字（秒），当前值 ${JSON.stringify(ms.maxAge)} 会回退默认 600 秒`);
    }
  }

  return { ok: errors.length === 0, errors, warnings };
}

function validateLyricObject(lyricVal, label) {
  const errors = [];
  const warnings = [];
  if (!lyricVal || typeof lyricVal !== 'object') {
    return { errors, warnings, summary: '无歌词返回' };
  }
  const serialized = JSON.stringify(lyricVal);
  if (serialized.length > MAX_REPLY_CHARS) {
    errors.push(`${label} getLyric 返回体积（${(serialized.length / 1024).toFixed(1)} KiB）超过宿主 2 MiB 硬上限`);
  } else if (serialized.length > IPC_SPILL_THRESHOLD_CHARS) {
    warnings.push(`${label} getLyric 返回体积（${(serialized.length / 1024).toFixed(1)} KiB）超过 128 KiB Binder 落盘阈值`);
  }

  const rawLrc = typeof lyricVal.rawLrc === 'string' ? lyricVal.rawLrc : '';
  const hasLines = Array.isArray(lyricVal.lines) && lyricVal.lines.length > 0;

  if (rawLrc) {
    const trimmed = rawLrc.trimStart();
    if (/^krc1/i.test(trimmed)) {
      errors.push(`${label} getLyric 返回了未解密的 KRC 歌词头（宿主不支持直接解析加密 KRC）`);
    } else if (trimmed.startsWith('<?xml') && /<QrcInfos/i.test(trimmed)) {
      errors.push(`${label} getLyric 返回了未提取正文的 QRC XML 容器（请提取 LyricContent 明文后再返回）`);
    } else if (/^\s*\[\d+,\d+\].*\(\d+,\d+(?:,\d+)?\)/m.test(trimmed)) {
      warnings.push(`${label} getLyric.rawLrc 含 QRC/YRC 毫秒逐字标记，在仅读行级 LRC 的旧宿主上会显示乱码；建议 rawLrc 保持标准 [mm:ss.xx] LRC，逐字内容在 env.capabilities?.structuredLyric 下放入 lines`);
    }
  }

  if (hasLines && !rawLrc.trim()) {
    warnings.push(`${label} getLyric 返回了结构化 lines（${lyricVal.lines.length} 行），但未提供 rawLrc 字符串回退`);
  }

  const summary = hasLines
    ? `结构化 lines (${lyricVal.lines.length} 行) + rawLrc=${rawLrc ? '齐全' : '缺失'}, ${(serialized.length / 1024).toFixed(1)} KiB`
    : (rawLrc ? `rawLrc (${rawLrc.split('\n').length} 行), ${(serialized.length / 1024).toFixed(1)} KiB` : '空歌词');
  return { errors, warnings, summary };
}

/**
 * Tier 1 Live Contract Suite (`doctor`): runs offline `check` + multi-hop contract assertions
 * (search -> media/lyric/mv, private key `_src` survival across radar/daily/playlists,
 * unauthenticated throw compliance, pagination & QR login smoke test).
 */
async function runPluginDoctor(source, options = {}) {
  const query = options.query || '周杰伦';
  const variables = options.variables && typeof options.variables === 'object' ? options.variables : {};
  const hasCredentials = Object.keys(variables).some((k) => String(variables[k] || '').trim().length > 0);
  const createRunner = options.createRunner;
  const probeFn = options.probeFn;
  if (typeof createRunner !== 'function') {
    throw new Error('runPluginDoctor requires options.createRunner');
  }

  const steps = [];
  const check = checkPluginSource(source, {
    runtimeCode: options.runtimeCode,
    appVersion: options.appVersion,
  });

  function summarizeFindingsForStep(items) {
    const collapsed = collapseRepeatedFindings(items, 2);
    const seen = new Set();
    const out = [];
    for (const f of collapsed.items) {
      const key = f.code || f.message;
      const loc = f.line ? `L${f.line}:${f.column} ` : '';
      const total = collapsed.counts.get(key) || 0;
      const foldNote = (!seen.has(key) && total > 2) ? ` [共 ${total} 处]` : '';
      const hintNote = (!seen.has(key) && f.hint) ? `（${f.hint}）` : '';
      seen.add(key);
      out.push(loc + f.message + foldNote + hintNote);
    }
    return out;
  }

  steps.push({
    name: 'describe 沙箱纯度、Chrome 66 门禁与无状态重载校验',
    status: check.ok ? (check.warnings.length ? 'warn' : 'pass') : 'fail',
    durationMs: check.durationMs,
    detail: check.ok
      ? `${check.metadata.platform}${check.metadata.version ? ' v' + check.metadata.version : ''}`
      : `发现 ${check.errors.length} 处阻断项`,
    errors: summarizeFindingsForStep(check.errors),
    warnings: summarizeFindingsForStep(check.warnings),
  });

  if (!check.metadata) {
    return { ok: false, check, steps };
  }

  const meta = check.metadata;
  const preferredTier = (Array.isArray(meta.supportedQualities) && meta.supportedQualities.includes('standard'))
    ? 'standard'
    : ((Array.isArray(meta.supportedQualities) && meta.supportedQualities[0]) || 'standard');

  // 1. Unauthenticated account feed gate check (always with empty variables & clean CookieJar)
  const accountFeedDefs = [
    { enabled: meta.userPlaylists, method: 'getUserPlaylists', label: '账号歌单' },
    { enabled: meta.dailyRecommend, method: 'getDailyRecommendations', label: '每日推荐' },
    { enabled: meta.personalRadar, method: 'getPersonalRadar', label: '私人雷达' },
  ].filter((d) => d.enabled);

  if (accountFeedDefs.length > 0) {
    const t0 = Date.now();
    const anonRunner = createRunner(source, { chrome66: true });
    const stepWarnings = [];
    const results = [];
    for (const feed of accountFeedDefs) {
      const res = await anonRunner.call(feed.method, [1], {});
      if (!res.ok) {
        results.push(`${feed.method}: 抛错合规`);
      } else {
        const list = res.value && Array.isArray(res.value.data) ? res.value.data : null;
        if (list && list.length === 0) {
          stepWarnings.push(`${feed.method}(1) 在无凭据时静默返回空列表 {data: []}（电视端将显示「暂无内容」而非引导用户登录，请改为 throw new Error(...)）`);
          results.push(`${feed.method}: 静默空列表`);
        } else {
          results.push(`${feed.method}: 匿名返回 ${list ? list.length : 0} 条`);
        }
      }
    }
    steps.push({
      name: '未登录账号态门禁合规检测 (variables={})',
      status: stepWarnings.length ? 'warn' : 'pass',
      durationMs: Date.now() - t0,
      detail: results.join(' · '),
      errors: [],
      warnings: stepWarnings,
    });
  }

  // Shared runner for subsequent live steps (with Chrome 66 sandbox trimming)
  const runner = createRunner(source, { chrome66: true });
  let baselinePrivateKeys = new Set();

  // 2. Search -> MediaSource -> Probe -> Lyric -> MV
  if (meta.search) {
    const t0 = Date.now();
    const stepErrors = [];
    const stepWarnings = [];
    const searchRes = await runner.call('search', [query, 1, 'music'], variables);
    if (!searchRes.ok) {
      stepErrors.push(`search("${query}", 1, "music") 调用失败：${searchRes.error}`);
      steps.push({
        name: `搜索 → 播放 → 歌词链路 (${query})`,
        status: 'fail',
        durationMs: Date.now() - t0,
        detail: searchRes.error || '搜索失败',
        errors: stepErrors,
        warnings: stepWarnings,
      });
    } else {
      const val = searchRes.value || {};
      const tracks = Array.isArray(val.data) ? val.data : [];
      if (val.isEnd !== undefined && typeof val.isEnd !== 'boolean') {
        stepWarnings.push(`search 返回的 isEnd 应为布尔值，当前为 ${ typeof val.isEnd }`);
      }
      if (tracks.length === 0 && val.isEnd === false) {
        const page2 = await runner.call('search', [query, 2, 'music'], variables);
        if (page2.ok && page2.value && Array.isArray(page2.value.data) && page2.value.data.length === 0 && page2.value.isEnd === false) {
          stepWarnings.push('search 连续多页返回 { data: [], isEnd: false }，请确认过滤后不会死循环续查');
        }
      }

      const trackAudit = auditTrackList(tracks, 'search');
      stepErrors.push(...trackAudit.errors);
      stepWarnings.push(...trackAudit.warnings);

      // Collect private keys common across searched tracks as baseline for radar/daily/playlist diff
      if (tracks.length > 0) {
        const firstKeys = privateKeysOf(tracks[0]);
        for (const k of firstKeys) {
          if (tracks.slice(0, Math.min(tracks.length, 5)).every((t) => privateKeysOf(t).includes(k))) {
            baselinePrivateKeys.add(k);
          }
        }
      }

      let resolvedMediaInfo = '无候选曲目';
      if (tracks.length > 0 && meta.media) {
        let anyResolved = false;
        let lastMediaErr = '';
        for (const sample of tracks.slice(0, 2)) {
          const msRes = await runner.call('getMediaSource', [sample, preferredTier], variables);
          if (!msRes.ok) {
            lastMediaErr = msRes.error || '调用抛错';
            continue;
          }
          if (!msRes.value || !msRes.value.url) {
            lastMediaErr = '返回 null 或空 url';
            continue;
          }
          const v = validateMediaSourceObject(msRes.value, `search 曲目 "${sample.title || sample.id}"`);
          stepErrors.push(...v.errors);
          stepWarnings.push(...v.warnings);
          let probeText = '';
          if (v.ok && typeof probeFn === 'function') {
            probeText = ' -> ' + await probeFn(msRes.value.url, msRes.value.headers);
          }
          resolvedMediaInfo = `getMediaSource("${preferredTier}")${probeText}`;
          anyResolved = true;
          break;
        }
        if (!anyResolved) {
          stepWarnings.push(`search 前 ${Math.min(2, tracks.length)} 首曲目未能解析出播放链接（${lastMediaErr || '可能受版权/VIP 限制'}）`);
          resolvedMediaInfo = `getMediaSource 未取得链接 (${lastMediaErr})`;
        }
      }

      let lyricSummary = '';
      if (tracks.length > 0 && meta.lyric) {
        const lyrRes = await runner.call('getLyric', [tracks[0]], variables);
        if (!lyrRes.ok) {
          stepWarnings.push(`getLyric 调用抛错：${lyrRes.error}`);
        } else {
          const lv = validateLyricObject(lyrRes.value, 'search 首曲');
          stepErrors.push(...lv.errors);
          stepWarnings.push(...lv.warnings);
          lyricSummary = ' · lyric: ' + lv.summary;
        }
      }

      if (tracks.length > 0 && meta.mvSource) {
        const mvSong = tracks.find((t) => t && typeof t.mvId === 'string' && t.mvId.trim());
        if (mvSong) {
          const mvRes = await runner.call('getMvSource', [mvSong], variables);
          if (!mvRes.ok) {
            stepWarnings.push(`getMvSource(mvId=${mvSong.mvId}) 调用抛错：${mvRes.error}`);
          } else if (mvRes.value && mvRes.value.url && !/^https?:\/\//i.test(String(mvRes.value.url))) {
            stepErrors.push(`getMvSource 返回了非 http(s) 地址：${mvRes.value.url}`);
          }
        }
      }

      steps.push({
        name: `搜索 → 播放 → 歌词链路 (${query})`,
        status: stepErrors.length ? 'fail' : (stepWarnings.length ? 'warn' : 'pass'),
        durationMs: Date.now() - t0,
        detail: `${tracks.length} 首 · ${resolvedMediaInfo}${lyricSummary}`,
        errors: stepErrors,
        warnings: stepWarnings,
      });
    }
  }

  // 3. Multi-hop Personal Radar & Daily Recommendations -> getMediaSource (catches missing `_src` #17!)
  for (const trackFeed of [
    { enabled: meta.personalRadar, method: 'getPersonalRadar', label: '私人雷达' },
    { enabled: meta.dailyRecommend, method: 'getDailyRecommendations', label: '每日推荐' },
  ]) {
    if (!trackFeed.enabled) continue;
    const t0 = Date.now();
    const feedRes = await runner.call(trackFeed.method, [1], variables);
    if (!feedRes.ok) {
      if (!hasCredentials) {
        steps.push({
          name: `${trackFeed.label} (${trackFeed.method}) → getMediaSource 跨跳校验`,
          status: 'skip',
          durationMs: Date.now() - t0,
          detail: `未提供 PRISM_VARS 登录凭据，跳过已登录数据拉取（返回：${feedRes.error}）`,
          errors: [],
          warnings: [],
        });
      } else {
        steps.push({
          name: `${trackFeed.label} (${trackFeed.method}) → getMediaSource 跨跳校验`,
          status: 'fail',
          durationMs: Date.now() - t0,
          detail: feedRes.error || '调用失败',
          errors: [`${trackFeed.method}(1) 调用失败：${feedRes.error}`],
          warnings: [],
        });
      }
      continue;
    }

    const stepErrors = [];
    const stepWarnings = [];
    const list = (feedRes.value && Array.isArray(feedRes.value.data)) ? feedRes.value.data : [];
    const audit = auditTrackList(list, trackFeed.method);
    stepErrors.push(...audit.errors);
    stepWarnings.push(...audit.warnings);

    if (list.length > 0) {
      const sample = list[0];
      const samplePriv = new Set(privateKeysOf(sample));
      const missingPriv = Array.from(baselinePrivateKeys).filter((k) => !samplePriv.has(k));
      if (missingPriv.length > 0) {
        stepWarnings.push(
          `字段差异告警：search 曲目包含私有字段 ${JSON.stringify(Array.from(baselinePrivateKeys))}，但 ${trackFeed.method} 曲目缺少 ${JSON.stringify(missingPriv)}`
        );
      }

      if (meta.media) {
        const msRes = await runner.call('getMediaSource', [sample, preferredTier], variables);
        if (!msRes.ok || !msRes.value || !msRes.value.url) {
          const reason = !msRes.ok ? msRes.error : '返回空播放链接';
          if (missingPriv.length > 0) {
            stepErrors.push(
              `${trackFeed.method} -> getMediaSource("${preferredTier}") 链路断裂！缺失私有字段 ${JSON.stringify(missingPriv)}，调用结果：${reason}`
            );
          } else {
            stepErrors.push(`${trackFeed.method} 首曲调用 getMediaSource("${preferredTier}") 失败：${reason}`);
          }
        } else {
          const v = validateMediaSourceObject(msRes.value, `${trackFeed.method} 首曲`);
          stepErrors.push(...v.errors);
          stepWarnings.push(...v.warnings);
        }
      }
    }

    steps.push({
      name: `${trackFeed.label} (${trackFeed.method}) → getMediaSource 跨跳校验`,
      status: stepErrors.length ? 'fail' : (stepWarnings.length ? 'warn' : 'pass'),
      durationMs: Date.now() - t0,
      detail: `${list.length} 首曲目`,
      errors: stepErrors,
      warnings: stepWarnings,
    });
  }

  // 4. Multi-hop User Playlists -> getPlaylistInfo -> getMediaSource
  if (meta.userPlaylists && meta.sheetInfo) {
    const t0 = Date.now();
    const plRes = await runner.call('getUserPlaylists', [1], variables);
    if (!plRes.ok) {
      steps.push({
        name: '账号歌单 → 歌单详情 → getMediaSource 三跳校验',
        status: hasCredentials ? 'fail' : 'skip',
        durationMs: Date.now() - t0,
        detail: hasCredentials ? plRes.error : `未提供 PRISM_VARS 登录凭据，跳过（返回：${plRes.error}）`,
        errors: hasCredentials ? [`getUserPlaylists(1) 失败：${plRes.error}`] : [],
        warnings: [],
      });
    } else {
      const stepErrors = [];
      const stepWarnings = [];
      const playlists = (plRes.value && Array.isArray(plRes.value.data)) ? plRes.value.data : [];
      if (playlists.length > 0) {
        const firstPl = playlists[0];
        if (!firstPl.id || !String(firstPl.id).trim()) {
          stepErrors.push('getUserPlaylists 返回的歌单缺少非空 id');
        }
        const detailRes = await runner.call('getPlaylistInfo', [firstPl, 1], variables);
        if (!detailRes.ok) {
          stepErrors.push(`getUserPlaylists -> getPlaylistInfo(item, 1) 失败：${detailRes.error}`);
        } else {
          const musicList = detailRes.value && Array.isArray(detailRes.value.musicList) ? detailRes.value.musicList : null;
          if (!musicList) {
            stepErrors.push('getPlaylistInfo 返回结构缺少 musicList 数组');
          } else if (musicList.length > 0) {
            const audit = auditTrackList(musicList, 'getPlaylistInfo');
            stepErrors.push(...audit.errors);
            stepWarnings.push(...audit.warnings);
            const firstSong = musicList[0];
            const missingPriv = Array.from(baselinePrivateKeys).filter((k) => !privateKeysOf(firstSong).includes(k));
            if (missingPriv.length > 0) {
              stepWarnings.push(`歌单详情曲目相比 search 缺少私有字段 ${JSON.stringify(missingPriv)}`);
            }
            if (meta.media) {
              const msRes = await runner.call('getMediaSource', [firstSong, preferredTier], variables);
              if (!msRes.ok || !msRes.value || !msRes.value.url) {
                const reason = !msRes.ok ? msRes.error : '返回空播放链接';
                if (missingPriv.length > 0) {
                  stepErrors.push(`歌单详情曲目 -> getMediaSource 断裂（缺少私有字段 ${JSON.stringify(missingPriv)}）：${reason}`);
                } else {
                  stepWarnings.push(`歌单详情首曲 getMediaSource 未取得链接：${reason}`);
                }
              }
            }
          }
        }
      }
      steps.push({
        name: '账号歌单 → 歌单详情 → getMediaSource 三跳校验',
        status: stepErrors.length ? 'fail' : (stepWarnings.length ? 'warn' : 'pass'),
        durationMs: Date.now() - t0,
        detail: `${playlists.length} 张歌单`,
        errors: stepErrors,
        warnings: stepWarnings,
      });
    }
  }

  // 5. TopLists -> TopListDetail
  if (meta.topLists && meta.topDetail) {
    const t0 = Date.now();
    const stepErrors = [];
    const stepWarnings = [];
    const topRes = await runner.call('getTopLists', [], variables);
    let summary = '0 组榜单';
    if (!topRes.ok) {
      stepErrors.push(`getTopLists() 失败：${topRes.error}`);
    } else if (!Array.isArray(topRes.value)) {
      stepErrors.push('getTopLists() 返回值必须为分组数组');
    } else {
      const groups = topRes.value;
      const firstGroup = groups.find((g) => g && Array.isArray(g.data) && g.data.length > 0);
      summary = `${groups.length} 组榜单`;
      if (firstGroup) {
        const firstBoard = firstGroup.data[0];
        const detailRes = await runner.call('getTopListDetail', [firstBoard, 1], variables);
        if (!detailRes.ok) {
          stepErrors.push(`getTopListDetail("${firstBoard.title || firstBoard.id}", 1) 失败：${detailRes.error}`);
        } else {
          const list = detailRes.value && Array.isArray(detailRes.value.musicList) ? detailRes.value.musicList : null;
          if (!list) {
            stepErrors.push('getTopListDetail 返回对象缺少 musicList 数组');
          } else {
            const audit = auditTrackList(list, 'getTopListDetail');
            stepErrors.push(...audit.errors);
            stepWarnings.push(...audit.warnings);
            summary += ` · 首榜 ${list.length} 首`;
          }
        }
      }
    }
    steps.push({
      name: '榜单列表 → 榜单详情闭环',
      status: stepErrors.length ? 'fail' : (stepWarnings.length ? 'warn' : 'pass'),
      durationMs: Date.now() - t0,
      detail: summary,
      errors: stepErrors,
      warnings: stepWarnings,
    });
  }

  // 5b. RecommendPlaylistTags -> RecommendPlaylistsByTag -> PlaylistInfo
  if (meta.recommendTags && meta.recommendSheets && meta.sheetInfo) {
    const t0 = Date.now();
    const stepErrors = [];
    const stepWarnings = [];
    const tagRes = await runner.call('getRecommendPlaylistTags', [], variables);
    let summary = '推荐分类';
    if (!tagRes.ok) {
      stepErrors.push(`getRecommendPlaylistTags() 失败：${tagRes.error}`);
    } else {
      const val = tagRes.value || {};
      const pinned = Array.isArray(val.pinned) ? val.pinned : [];
      const groups = Array.isArray(val.data) ? val.data : [];
      const firstGroupTag = groups.find((g) => g && Array.isArray(g.data) && g.data.length > 0);
      const sampleTag = pinned[0] || (firstGroupTag && firstGroupTag.data[0]) || { id: '', title: '默认' };
      const sheetsRes = await runner.call('getRecommendPlaylistsByTag', [sampleTag, 1], variables);
      if (!sheetsRes.ok) {
        stepErrors.push(`getRecommendPlaylistsByTag("${sampleTag.title || sampleTag.id}", 1) 失败：${sheetsRes.error}`);
      } else {
        const sheets = sheetsRes.value && Array.isArray(sheetsRes.value.data) ? sheetsRes.value.data : [];
        summary = `tag="${sampleTag.title || sampleTag.id || '默认'}" -> ${sheets.length} 张推荐歌单`;
        if (sheets.length > 0) {
          const detailRes = await runner.call('getPlaylistInfo', [sheets[0], 1], variables);
          if (!detailRes.ok) {
            stepErrors.push(`推荐歌单 -> getPlaylistInfo("${sheets[0].title || sheets[0].id}", 1) 失败：${detailRes.error}`);
          } else {
            const list = detailRes.value && Array.isArray(detailRes.value.musicList) ? detailRes.value.musicList : null;
            if (!list) {
              stepErrors.push('推荐歌单 getPlaylistInfo 返回缺少 musicList 数组');
            } else {
              const audit = auditTrackList(list, '推荐歌单详情');
              stepErrors.push(...audit.errors);
              stepWarnings.push(...audit.warnings);
              summary += ` · 首单 ${list.length} 首`;
            }
          }
        }
      }
    }
    steps.push({
      name: '推荐分类 → 推荐歌单 → 歌单详情闭环',
      status: stepErrors.length ? 'fail' : (stepWarnings.length ? 'warn' : 'pass'),
      durationMs: Date.now() - t0,
      detail: summary,
      errors: stepErrors,
      warnings: stepWarnings,
    });
  }

  // 6. Non-interactive QR Login Session & First Poll Smoke Test
  if (meta.loginQr && !options.skipLoginSmoke) {
    const t0 = Date.now();
    const stepErrors = [];
    const stepWarnings = [];
    const methods = Array.isArray(meta.loginMethods) ? meta.loginMethods : [];
    const methodKey = (methods[0] && methods[0].key) || '';
    const loginRunner = createRunner(source, { chrome66: true });
    const sessRes = await loginRunner.call('getLoginSession', [methodKey], variables);
    let detail = `method="${methodKey || '默认'}"`;
    if (!sessRes.ok || !sessRes.value || typeof sessRes.value !== 'object') {
      stepErrors.push(`getLoginSession("${methodKey}") 失败：${sessRes.error || '未返回对象'}`);
    } else {
      const opened = sessRes.value;
      const sessionKey = typeof opened.session === 'string' ? opened.session.trim() : '';
      const qrText = typeof opened.qrText === 'string' ? opened.qrText.trim() : '';
      const qrBase64 = typeof opened.qrImageBase64 === 'string' ? opened.qrImageBase64.trim() : '';
      if (!sessionKey) {
        stepErrors.push('getLoginSession 返回缺少非空 session 字符串');
      }
      if (!qrText && !qrBase64) {
        stepErrors.push('getLoginSession 返回的 qrText 与 qrImageBase64 均为空');
      }
      if (/^data:/i.test(qrBase64)) {
        stepErrors.push('qrImageBase64 包含 "data:..." URI 前缀（电视端 Base64.decode(NO_WRAP) 会直接解码失败，请仅返回纯 Base64 字符串）');
      }
      if (sessionKey) {
        const pollRes = await loginRunner.call('pollLoginStatus', [sessionKey], variables);
        if (!pollRes.ok || !pollRes.value || typeof pollRes.value !== 'object') {
          stepErrors.push(`首轮 pollLoginStatus 失败：${pollRes.error || '未返回状态对象'}`);
        } else {
          const st = pollRes.value.state;
          if (!['pending', 'scanned', 'confirmed', 'expired', 'failed'].includes(st)) {
            stepErrors.push(`pollLoginStatus 返回了非法 state=${JSON.stringify(st)}（仅允许 pending/scanned/confirmed/expired/failed）`);
          } else {
            detail += ` -> session 正常, 首轮 state=${st}`;
          }
        }
      }
    }
    steps.push({
      name: '扫码登录出码与无状态首轮轮询冒烟 (loginQr)',
      status: stepErrors.length ? 'fail' : (stepWarnings.length ? 'warn' : 'pass'),
      durationMs: Date.now() - t0,
      detail,
      errors: stepErrors,
      warnings: stepWarnings,
    });
  }

  const hasFail = !check.ok || steps.some((s) => s.status === 'fail');
  return {
    ok: !hasFail,
    check,
    steps,
  };
}

function collapseRepeatedFindings(items, maxPerCode = 3) {
  const counts = new Map();
  const kept = [];
  for (const item of items) {
    const key = item.code || item.message;
    const n = (counts.get(key) || 0) + 1;
    counts.set(key, n);
    if (n <= maxPerCode) {
      kept.push(item);
    }
  }
  return { items: kept, counts };
}

function formatCheckReport(fileLabel, result) {
  const lines = [];
  if (result.ok) {
    const meta = result.metadata || {};
    lines.push(`[PASS] Chrome 66 语法与沙箱契约门禁通过 (${result.durationMs}ms) — ${meta.platform || fileLabel}${meta.version ? ' v' + meta.version : ''}`);
  } else {
    lines.push(`[FAIL] Chrome 66 语法与沙箱契约门禁未通过（共 ${result.errors.length} 处错误）`);
  }

  const collapsedErrs = collapseRepeatedFindings(result.errors, 3);
  const shownErrCodes = new Set();
  for (const err of collapsedErrs.items) {
    const loc = err.line ? `${fileLabel}:${err.line}:${err.column || 1} ` : `${fileLabel} `;
    lines.push(`  ✗ ${loc}${err.message}`);
    const key = err.code || err.message;
    if (!shownErrCodes.has(key)) {
      shownErrCodes.add(key);
      if (err.hint) lines.push(`    ↳ 建议：${err.hint}`);
      const total = collapsedErrs.counts.get(key) || 0;
      if (total > 3) lines.push(`    ↳ （同类型共 ${total} 处，已折叠其余 ${total - 3} 处）`);
    }
  }

  if (result.warnings.length > 0) {
    lines.push(`[WARN] 契约与兼容提示（共 ${result.warnings.length} 处）`);
    const collapsedWarns = collapseRepeatedFindings(result.warnings, 3);
    const shownWarnCodes = new Set();
    for (const warn of collapsedWarns.items) {
      const loc = warn.line ? `${fileLabel}:${warn.line}:${warn.column || 1} ` : `${fileLabel} `;
      lines.push(`  ! ${loc}${warn.message}`);
      const key = warn.code || warn.message;
      if (!shownWarnCodes.has(key)) {
        shownWarnCodes.add(key);
        if (warn.hint) lines.push(`    ↳ 建议：${warn.hint}`);
        const total = collapsedWarns.counts.get(key) || 0;
        if (total > 3) lines.push(`    ↳ （同类型共 ${total} 处，已折叠其余 ${total - 3} 处）`);
      }
    }
  }
  return lines.join('\n');
}

function formatDoctorReport(result) {
  const lines = [];
  for (const step of result.steps) {
    const badge = step.status === 'pass'
      ? '[PASS]'
      : (step.status === 'warn' ? '[WARN]' : (step.status === 'skip' ? '[SKIP]' : '[FAIL]'));
    lines.push(`${badge} ${step.name} (${step.durationMs}ms)${step.detail ? ' -> ' + step.detail : ''}`);
    for (const err of step.errors || []) {
      lines.push(`  ✗ ${err}`);
    }
    for (const warn of step.warnings || []) {
      lines.push(`  ! ${warn}`);
    }
  }
  return lines.join('\n');
}

module.exports = {
  ALLOWED_MODULES,
  ALLOWED_CAPABILITY_KEYS,
  trimSandboxToChrome66,
  extractPluginStackLocation,
  tokenizeJs,
  scanChrome66AndSandboxTokens,
  checkPluginSource,
  runPluginDoctor,
  formatCheckReport,
  formatDoctorReport,
};
