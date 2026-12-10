'use strict';

const vm = require('node:vm');
const path = require('node:path');
const { loadRuntimeCode, readAppVersion } = require('../runtime-assets.js');

function loadEsbuild() {
  try {
    return require('esbuild');
  } catch (primaryErr) {
    try {
      return require(path.resolve(__dirname, '../../../../tools/plugin-runtime/node_modules/esbuild'));
    } catch (_) {
      throw primaryErr;
    }
  }
}

const esbuild = loadEsbuild();

const MAX_SCRIPT_BYTES = 1024 * 1024; // Matches Plugins.MAX_SCRIPT (1 MiB)
const IPC_SPILL_THRESHOLD_CHARS = 128 * 1024; // Matches PluginService.IPC_SPILL_THRESHOLD_CHARS
const MAX_REPLY_CHARS = 2 * 1024 * 1024; // Matches PluginService.MAX_REPLY_CHARS

const ALLOWED_MODULES = new Set([
  'axios', 'crypto-js', 'dayjs', 'big-integer', 'qs', 'he', 'cheerio',
  '@react-native-cookies/cookies',
]);

const ALLOWED_CAPABILITY_KEYS = new Set([
  'recommendTags', 'recommendPlaylistTags', 'recommendSheets', 'recommendPlaylists',
  'sheetInfo', 'playlistInfo', 'albumInfo', 'artistWorks', 'topLists', 'topDetail',
  'lyric', 'mvSource', 'hotSearch', 'loginQr', 'accountInfo', 'userPlaylists',
  'dailyRecommend', 'personalRadar',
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
const DECL_KEYWORDS = new Set(['var', 'let', 'const', 'function', 'class']);
const THREE_CHAR_PUNCTS = new Set(['??=', '||=', '&&=', '===', '!==', '>>>', '...', '**=', '<<=', '>>=']);
const TWO_CHAR_PUNCTS = new Set([
  '??', '||', '&&', '==', '!=', '<=', '>=', '=>', '**', '++', '--',
  '+=', '-=', '*=', '/=', '%=', '&=', '|=', '^=', '<<', '>>',
]);

const CAP_METHOD_MAP = {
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

const CHROME66_TRIM_SCRIPT = `(function () {
  ['globalThis', 'BigInt', 'structuredClone', 'AggregateError', 'WeakRef', 'FinalizationRegistry']
    .forEach(function (k) { try { delete this[k]; } catch (_) {} }, this);
  [[Object, 'fromEntries'], [Object, 'hasOwn'], [Array.prototype, 'flat'], [Array.prototype, 'flatMap'],
   [Array.prototype, 'at'], [String.prototype, 'replaceAll'], [String.prototype, 'matchAll'],
   [String.prototype, 'at'], [Promise, 'allSettled'], [Promise, 'any']]
    .forEach(function (p) { try { delete p[0][p[1]]; } catch (_) {} });
})();`;

// [severity, code, message, hint]
const FORBIDDEN_GLOBALS = {
  Buffer: ['error', 'FORBIDDEN_GLOBAL_BUFFER', '禁止使用 Node.js 全局 Buffer（电视 WebView 中为 undefined）', '请改用 Uint8Array / DataView / ArrayBuffer，或通过宿主 axios arraybuffer / fetch 二进制桥接'],
  BigInt: ['error', 'FORBIDDEN_GLOBAL_BIGINT', '禁止使用全局 BigInt（Android 9 TV Chrome 66 不支持，Chrome 67+ 才引入）', "请改用内置模块 require('big-integer')"],
  globalThis: ['error', 'FORBIDDEN_GLOBAL_GLOBALTHIS', '禁止直接使用未加 typeof 守卫的 globalThis（Chrome 71+ 才引入，Chrome 66 会抛 ReferenceError）', '请改用 window / global / env 形参，或使用 typeof globalThis !== "undefined" 守卫'],
  structuredClone: ['error', 'FORBIDDEN_GLOBAL_STRUCTURED_CLONE', '禁止使用 structuredClone（Chrome 98+ 才引入）', '请改用 JSON.parse(JSON.stringify(...)) 或显式对象浅/深拷贝'],
  XMLHttpRequest: ['error', 'FORBIDDEN_BROWSER_XHR', '禁止使用 XMLHttpRequest（沙箱已封锁直接网络加载且无法携带插件 Cookie）', "请改用内置 require('axios') 或全局 fetch"],
  WebSocket: ['error', 'FORBIDDEN_BROWSER_WS', '禁止使用 WebSocket（插件沙箱禁止直连套接字）', '请仅通过 HTTP(S) 桥接请求数据'],
  localStorage: ['error', 'FORBIDDEN_DOM_STORAGE', '禁止使用 localStorage（WebView domStorageEnabled=false，访问会抛异常或为空）', '插件必须保持无状态；登录态请通过 @react-native-cookies/cookies 或扫码返回 variables 持久化'],
  sessionStorage: ['error', 'FORBIDDEN_DOM_STORAGE', '禁止使用 sessionStorage（WebView domStorageEnabled=false）', '插件每次调用均会重新加载，请勿依赖浏览器会话存储'],
  indexedDB: ['error', 'FORBIDDEN_INDEXED_DB', '禁止使用 indexedDB（WebView 沙箱禁用持久化 DOM 存储）', '请保持插件无状态'],
  atob: ['warning', 'WARN_ATOB_BTOA', '检测到调用 atob()（处理 UTF-8 多字节或 URL-Safe Base64 时易抛 InvalidCharacterError）', '二进制请求建议直接使用 responseType: "arraybuffer" 或自备纯 JS Base64 解码'],
  btoa: ['warning', 'WARN_ATOB_BTOA', '检测到调用 btoa()（传入非 Latin1 字符在 WebView 中会直接抛 InvalidCharacterError）', "建议改用 require('crypto-js').enc.Base64 或纯字节编码"],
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

function pushIssue(list, code, line, column, message, hint) {
  list.push({ code, line, column, message, hint });
}

/** Removes post-Chrome-66 globals/prototypes inside a fresh vm context to match Android 9 TV WebView. */
function trimSandboxToChrome66(ctx) {
  vm.runInContext(CHROME66_TRIM_SCRIPT, ctx);
}

/** Extracts 1-based line/column in plugin source from V8 `new Function(...)` stacks. */
function extractPluginStackLocation(error) {
  const stack = error && typeof error.stack === 'string' ? error.stack : '';
  for (const line of stack.split('\n')) {
    const m = line.match(/<anonymous>:(\d+):(\d+)/);
    if (m && Number(m[1]) >= 3) return { line: Number(m[1]) - 2, column: Number(m[2]) };
  }
  return null;
}

function isIdentStart(ch) {
  if (!ch) return false;
  const c = ch.charCodeAt(0);
  return (c >= 65 && c <= 90) || (c >= 97 && c <= 122) || c === 95 || c === 36 || c > 127;
}
function isDigit(ch) { return Boolean(ch) && ch >= '0' && ch <= '9'; }
function isIdentPart(ch) { return isDigit(ch) || isIdentStart(ch); }

/** Tokenizes JS source while tracking 1-based line/column and regex-vs-division state. */
function tokenizeJs(source) {
  const tokens = [];
  const len = source.length;
  let i = 0, line = 1, col = 1, canStartRegex = true;
  const tplBraces = [];

  function advance(n = 1) {
    for (let k = 0; k < n && i < len; k++) {
      if (source[i] === '\n') { line++; col = 1; } else { col++; }
      i++;
    }
  }

  function readTemplateTail(startLine, startCol) {
    let raw = '';
    while (i < len) {
      const ch = source[i];
      if (ch === '\\') { raw += source.slice(i, i + 2); advance(2); continue; }
      if (ch === '`') {
        advance(1);
        tokens.push({ type: 'template', value: raw, line: startLine, column: startCol });
        canStartRegex = false;
        return;
      }
      if (ch === '$' && source[i + 1] === '{') {
        advance(2);
        tokens.push({ type: 'template_head', value: raw, line: startLine, column: startCol });
        tplBraces.push(0);
        canStartRegex = true;
        return;
      }
      raw += ch;
      advance(1);
    }
    tokens.push({ type: 'template', value: raw, line: startLine, column: startCol });
    canStartRegex = false;
  }

  if (source.startsWith('#!')) while (i < len && source[i] !== '\n') advance(1);

  while (i < len) {
    const ch = source[i], next = source[i + 1] || '';
    if (ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n' || ch === '\uFEFF') { advance(1); continue; }
    if (ch === '/' && next === '/') { advance(2); while (i < len && source[i] !== '\n') advance(1); continue; }
    if (ch === '/' && next === '*') {
      advance(2);
      while (i < len && !(source[i] === '*' && source[i + 1] === '/')) advance(1);
      advance(2);
      continue;
    }

    const startLine = line, startCol = col;
    if (ch === "'" || ch === '"') {
      let val = '';
      advance(1);
      while (i < len) {
        const c = source[i];
        if (c === '\\') { val += source[i + 1] || ''; advance(2); continue; }
        if (c === ch) { advance(1); break; }
        val += c;
        advance(1);
      }
      tokens.push({ type: 'string', value: val, quote: ch, line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }
    if (ch === '`') { advance(1); readTemplateTail(startLine, startCol); continue; }
    if (ch === '}' && tplBraces.length > 0 && tplBraces[tplBraces.length - 1] === 0) {
      tplBraces.pop(); advance(1); readTemplateTail(startLine, startCol); continue;
    }
    if (ch === '/' && canStartRegex && next !== '/' && next !== '*') {
      let raw = '/';
      advance(1);
      let inClass = false;
      while (i < len) {
        const c = source[i];
        if (c === '\\') { raw += source.slice(i, i + 2); advance(2); continue; }
        if (c === '[') inClass = true;
        else if (c === ']') inClass = false;
        else if (c === '/' && !inClass) {
          raw += '/'; advance(1);
          while (i < len && isIdentPart(source[i])) { raw += source[i]; advance(1); }
          break;
        } else if (c === '\n') break;
        raw += c; advance(1);
      }
      tokens.push({ type: 'regex', value: raw, line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }
    if (isDigit(ch) || (ch === '.' && isDigit(next))) {
      let raw = '';
      if (ch === '0' && /[xXbBoO]/.test(next)) {
        raw += ch + next; advance(2);
        while (i < len && /[0-9a-fA-F_]/.test(source[i])) { raw += source[i]; advance(1); }
      } else {
        while (i < len && (isDigit(source[i]) || source[i] === '_')) { raw += source[i]; advance(1); }
        if (source[i] === '.') {
          raw += '.'; advance(1);
          while (i < len && (isDigit(source[i]) || source[i] === '_')) { raw += source[i]; advance(1); }
        }
        if (source[i] === 'e' || source[i] === 'E') {
          raw += source[i]; advance(1);
          if (source[i] === '+' || source[i] === '-') { raw += source[i]; advance(1); }
          while (i < len && (isDigit(source[i]) || source[i] === '_')) { raw += source[i]; advance(1); }
        }
      }
      if (source[i] === 'n') { raw += 'n'; advance(1); }
      tokens.push({ type: 'number', value: raw, line: startLine, column: startCol });
      canStartRegex = false;
      continue;
    }
    if (isIdentStart(ch)) {
      let raw = '';
      while (i < len && isIdentPart(source[i])) { raw += source[i]; advance(1); }
      tokens.push({ type: 'ident', value: raw, line: startLine, column: startCol });
      const prev = tokens.length >= 2 ? tokens[tokens.length - 2] : null;
      const isProp = prev && prev.type === 'punct' && (prev.value === '.' || prev.value === '?.');
      canStartRegex = !isProp && KEYWORDS_PRECEDING_EXPR.has(raw);
      continue;
    }

    const three = source.slice(i, i + 3), two = source.slice(i, i + 2);
    if (THREE_CHAR_PUNCTS.has(three)) {
      advance(3); tokens.push({ type: 'punct', value: three, line: startLine, column: startCol }); canStartRegex = true; continue;
    }
    if (two === '?.' && !isDigit(source[i + 2] || '')) {
      advance(2); tokens.push({ type: 'punct', value: '?.', line: startLine, column: startCol }); canStartRegex = false; continue;
    }
    if (TWO_CHAR_PUNCTS.has(two)) {
      advance(2); tokens.push({ type: 'punct', value: two, line: startLine, column: startCol }); canStartRegex = two !== '++' && two !== '--'; continue;
    }
    if (ch === '{' && tplBraces.length > 0) tplBraces[tplBraces.length - 1]++;
    else if (ch === '}' && tplBraces.length > 0) tplBraces[tplBraces.length - 1]--;
    advance(1);
    tokens.push({ type: 'punct', value: ch, line: startLine, column: startCol });
    canStartRegex = ch !== ')' && ch !== ']' && ch !== '}';
  }
  return tokens;
}

function collectDeclaredNames(tokens) {
  const declared = new Set();
  for (let i = 0; i < tokens.length - 1; i++) {
    if (tokens[i].type === 'ident' && DECL_KEYWORDS.has(tokens[i].value) && tokens[i + 1].type === 'ident') {
      declared.add(tokens[i + 1].value);
    }
  }
  return declared;
}

function isObjectPropertyKey(tokens, idx) {
  const prev = tokens[idx - 1], next = tokens[idx + 1];
  return Boolean(next && next.type === 'punct' && next.value === ':' && !(prev && prev.type === 'punct' && prev.value === '?'));
}

function hasTypeofGuardNearby(tokens, idx, name) {
  for (let k = Math.max(0, idx - 12); k < idx; k++) {
    if (tokens[k] && tokens[k].type === 'ident' && tokens[k].value === 'typeof' &&
        tokens[k + 1] && tokens[k + 1].type === 'ident' && tokens[k + 1].value === name) return true;
  }
  return false;
}

function hasGuardNearby(tokens, idx, first, second) {
  if (hasTypeofGuardNearby(tokens, idx, first)) return true;
  for (let k = Math.max(0, idx - 12); k < idx; k++) {
    const a = tokens[k], b = tokens[k + 1], c = tokens[k + 2], d = tokens[k + 3];
    if (a && a.type === 'ident' && a.value === first && b && b.type === 'punct' && b.value === '.' &&
        c && c.type === 'ident' && c.value === second && (!d || !(d.type === 'punct' && d.value === '('))) {
      return true;
    }
  }
  return false;
}

function hasAnyTypeofCheck(tokens, name) {
  for (let i = 0; i < tokens.length - 1; i++) {
    if (tokens[i].type === 'ident' && tokens[i].value === 'typeof' &&
        tokens[i + 1].type === 'ident' && tokens[i + 1].value === name) return true;
  }
  return false;
}

function scanChrome66AndSandboxTokens(source) {
  const errors = [], warnings = [];
  const tokens = tokenizeJs(source);
  const declaredNames = collectDeclaredNames(tokens);
  const fileHasTypeofBigInt = hasAnyTypeofCheck(tokens, 'BigInt');

  for (let i = 0; i < tokens.length; i++) {
    const tok = tokens[i], prev = tokens[i - 1], next = tokens[i + 1];
    if (tok.type === 'punct') {
      if (tok.value === '?.') {
        pushIssue(errors, 'CHROME66_OPTIONAL_CHAINING', tok.line, tok.column,
          '禁止使用可选链 "?."（Android 9 TV Chrome 66 会直接抛出 SyntaxError，整份插件无法加载）', '请改用显式判空：obj && obj.prop');
      } else if (tok.value === '??' || tok.value === '??=') {
        pushIssue(errors, 'CHROME66_NULLISH', tok.line, tok.column,
          `禁止使用空值合并运算符 "${tok.value}"（Chrome 80+ 才支持，Chrome 66 会直接抛出 SyntaxError）`, '请改用 val != null ? val : fallback');
      } else if (tok.value === '||=' || tok.value === '&&=') {
        pushIssue(errors, 'CHROME66_LOGICAL_ASSIGN', tok.line, tok.column,
          `禁止使用逻辑赋值运算符 "${tok.value}"（Chrome 85+ 才支持，Chrome 66 会直接抛出 SyntaxError）`, `请改用 a = a ${tok.value.slice(0, 2)} b`);
      }
      continue;
    }
    if (tok.type === 'number') {
      if (tok.value.endsWith('n')) {
        pushIssue(errors, 'CHROME66_BIGINT_LITERAL', tok.line, tok.column,
          `禁止使用 BigInt 字面量 "${tok.value}"（Android 9 TV Chrome 66 会抛出 SyntaxError）`, "请改用内置模块 require('big-integer')");
      } else if (tok.value.includes('_')) {
        pushIssue(errors, 'CHROME66_NUMERIC_SEPARATOR', tok.line, tok.column,
          `禁止使用数值分隔符 "${tok.value}"（Chrome 75+ 才支持，Chrome 66 会抛出 SyntaxError）`, `请去掉下划线改为 ${tok.value.replace(/_/g, '')}`);
      }
      continue;
    }
    if (tok.type !== 'ident') continue;

    const isProp = prev && prev.type === 'punct' && (prev.value === '.' || prev.value === '?.');
    if (!isProp && (tok.value === 'require' || tok.value === '__musicfree_require')) {
      const open = tokens[i + 1], arg = tokens[i + 2], close = tokens[i + 3];
      if (open && open.type === 'punct' && open.value === '(' && arg && arg.type === 'string' &&
          close && close.type === 'punct' && (close.value === ')' || close.value === ',') && !ALLOWED_MODULES.has(arg.value)) {
        pushIssue(errors, 'UNSUPPORTED_REQUIRE_MODULE', arg.line, arg.column,
          `不支持的 require 模块 "${arg.value}"（宿主运行时会直接抛错）`, '仅允许 require 内置模块：' + Array.from(ALLOWED_MODULES).join(', '));
      }
    }

    if (!isProp && (tok.value === 'Object' || tok.value === 'Promise')) {
      const dot = tokens[i + 1], member = tokens[i + 2], paren = tokens[i + 3];
      if (dot && dot.type === 'punct' && dot.value === '.' && member && member.type === 'ident' &&
          paren && paren.type === 'punct' && paren.value === '(') {
        const fullKey = `${tok.value}.${member.value}`;
        if (Object.prototype.hasOwnProperty.call(POST_CHROME66_STATIC_CALLS, fullKey) &&
            !hasGuardNearby(tokens, i, tok.value, member.value)) {
          pushIssue(errors, 'CHROME66_BUILTIN_API', tok.line, tok.column,
            `禁止无守卫调用 ${fullKey}()`, POST_CHROME66_STATIC_CALLS[fullKey]);
        }
      }
    }

    if (isProp && Object.prototype.hasOwnProperty.call(POST_CHROME66_PROTOTYPE_METHODS, tok.value) &&
        next && next.type === 'punct' && next.value === '(') {
      const owner = tokens[i - 2];
      if (!(owner && owner.type === 'ident' && (owner.value === 'cheerio' || owner.value === '$'))) {
        pushIssue(warnings, 'WARN_CHROME66_METHOD', tok.line, tok.column,
          `检测到调用 .${tok.value}()（Chrome 66 原生原型不含该方法）`, POST_CHROME66_PROTOTYPE_METHODS[tok.value]);
      }
    }

    const isLocalDecl = prev && prev.type === 'ident' && DECL_KEYWORDS.has(prev.value);
    if (!isProp && Object.prototype.hasOwnProperty.call(FORBIDDEN_GLOBALS, tok.value) &&
        !declaredNames.has(tok.value) && !isLocalDecl && !isObjectPropertyKey(tokens, i) &&
        !hasTypeofGuardNearby(tokens, i, tok.value)) {
      if (tok.value === 'BigInt' && fileHasTypeofBigInt) {
        pushIssue(warnings, 'WARN_GUARDED_BIGINT', tok.line, tok.column,
          '检测到调用全局 BigInt（文件中虽含 typeof BigInt 判断不会导致整包加载失败，但在 Chrome 66 电视上 BigInt 为 undefined）',
          "若该分支涉及登录 RSA 签名或核心解析逻辑，请改用内置 require('big-integer')，否则在 Android 9 TV 上会走入不支持分支");
        continue;
      }
      const [severity, code, message, hint] = FORBIDDEN_GLOBALS[tok.value];
      pushIssue(severity === 'error' ? errors : warnings, code, tok.line, tok.column, message, hint);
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
      pushIssue(errors, 'JS_SYNTAX_ERROR', loc ? loc.line : 1, loc ? loc.column + 1 : 1,
        'JavaScript 语法错误：' + (item.text || item.message || String(item)), '请先修复基础 JS 语法错误');
    }
    return errors;
  }
  try {
    esbuild.transformSync(source, { loader: 'js', target: 'chrome66', logLevel: 'silent' });
  } catch (err) {
    const list = (err && Array.isArray(err.errors) && err.errors.length) ? err.errors : [err];
    for (const item of list) {
      const text = item.text || item.message || String(item);
      if (/Big integer literals/i.test(text)) continue;
      const loc = item && item.location ? item.location : null;
      pushIssue(errors, 'CHROME66_TARGET_UNSUPPORTED', loc ? loc.line : 1, loc ? loc.column + 1 : 1,
        'Chrome 66 引擎不支持的特性：' + text,
        '请改写为 ES2017 / Chrome 66 兼容语法（例如避免正则后行断言 (?<=...) 或 Unicode 属性转义）');
    }
  }
  return errors;
}

const CAPTURE_EXPORT_SCRIPT = `(function () {
  var OrigFunction = Function;
  window.__capturedPluginExport = null;
  window.Function = function () {
    var fn = OrigFunction.apply(this, arguments);
    return function () {
      var origRequire = arguments[0], modArg = arguments[2], loading = true;
      if (typeof origRequire === 'function') {
        var wrapped = function (name) {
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
        arguments[0] = wrapped; arguments[1] = wrapped;
      }
      try {
        var res = fn.apply(this, arguments);
        if (modArg && typeof modArg === 'object' && 'exports' in modArg) {
          window.__capturedPluginExport = (modArg.exports && modArg.exports.default) || modArg.exports;
        }
        return res;
      } finally { loading = false; }
    };
  };
  window.Function.prototype = OrigFunction.prototype;
})();`;

function inspectDescribeAndExports(source, runtimeCode, appVersion) {
  const errors = [], warnings = [];

  function runIsolatedLoad() {
    const effects = [];
    const ctx = {
      console: { log() {}, info() {}, warn() {}, error() {}, debug() {} },
      setTimeout: () => { effects.push({ type: 'timer', fn: 'setTimeout' }); return 0; },
      clearTimeout: () => {},
      setInterval: () => { effects.push({ type: 'timer', fn: 'setInterval' }); return 0; },
      clearInterval: () => {},
      URL, URLSearchParams, TextEncoder, TextDecoder,
      __recordCookieEffect: (action) => effects.push({ type: 'cookies', action }),
      PrismBridge: {
        request: (_id, rawSpec) => {
          let url = '';
          try { url = JSON.parse(rawSpec).url || ''; } catch (_) {}
          effects.push({ type: 'network', url });
        },
        abortRequest: () => {},
        result: () => {},
        cookies: (action) => { effects.push({ type: 'cookies', action }); return JSON.stringify({ ok: true, value: {} }); },
      },
    };
    ctx.window = ctx;
    vm.createContext(ctx);
    vm.runInContext(runtimeCode, ctx);
    trimSandboxToChrome66(ctx);
    vm.runInContext(CAPTURE_EXPORT_SCRIPT, ctx);

    const meta = JSON.parse(ctx.PrismEngine.load(source, {}, appVersion));
    const snapshot = JSON.parse(vm.runInContext(`(function () {
      var p = window.__capturedPluginExport || {};
      return JSON.stringify({
        ownKeys: Object.keys(p),
        fnNames: Object.keys(p).filter(function (k) { return typeof p[k] === 'function'; }).sort(),
        capabilities: p.capabilities && typeof p.capabilities === 'object' ? p.capabilities : null,
        supportedSearchType: Array.isArray(p.supportedSearchType) ? p.supportedSearchType : null
      });
    })();`, ctx));
    return { meta, effects, rawExport: snapshot };
  }

  let first, second;
  try {
    first = runIsolatedLoad();
    second = runIsolatedLoad();
  } catch (error) {
    const loc = extractPluginStackLocation(error);
    pushIssue(errors, 'DESCRIBE_LOAD_FAILED', loc ? loc.line : null, loc ? loc.column : null,
      '插件在匿名沙箱（describe 阶段，空 variables）加载失败：' + (error && error.message ? error.message : String(error)),
      '安装/更新阶段 env.getUserVariables() 为空对象且禁止 Cookie/网络访问，请勿在模块顶层直接依赖登录凭据或 Chrome >66 API');
    return { metadata: null, errors, warnings };
  }

  for (const eff of first.effects) {
    if (eff.type === 'network') {
      pushIssue(errors, 'DESCRIBE_NETWORK_CALL', null, null,
        '模块顶层加载阶段发起了网络请求' + (eff.url ? `（${eff.url}）` : ''),
        '插件每次调用都会重新执行模块，且安装校验（describe）不应发起网络请求；请将请求移入具体协议方法内部');
    } else if (eff.type === 'cookies') {
      pushIssue(errors, 'DESCRIBE_COOKIE_CALL', null, null,
        `模块顶层加载阶段调用了 Cookie API（${eff.action}）`, '电视端 describe 阶段未绑定 pluginId，调用 Cookie API 会直接报错「未选择插件」');
    } else if (eff.type === 'timer') {
      pushIssue(warnings, 'DESCRIBE_TIMER', null, null,
        `模块顶层注册了 ${eff.fn} 定时器`, '宿主按单次调用无状态运行，顶层后台定时器无法跨调用保持且可能拖慢沙箱回收');
    }
  }

  if (JSON.stringify(first.meta) !== JSON.stringify(second.meta)) {
    pushIssue(warnings, 'NON_DETERMINISTIC_DESCRIBE', null, null,
      '连续两次无状态加载产生的 describe 元数据不一致', '请确保插件导出结构确定且不依赖随机动态能力位');
  }

  const rawExport = first.rawExport;
  for (const key of Object.keys(DEPRECATED_EXPORTS)) {
    if (rawExport.ownKeys.includes(key)) {
      pushIssue(warnings, 'DEPRECATED_METADATA_FIELD', null, null, `导出了已废弃字段 module.exports.${key}`, DEPRECATED_EXPORTS[key]);
    }
  }

  const fnSet = new Set(rawExport.fnNames);
  const rawCaps = rawExport.capabilities || {};
  for (const key of Object.keys(rawCaps)) {
    const val = rawCaps[key];
    if (!ALLOWED_CAPABILITY_KEYS.has(key)) {
      pushIssue(warnings, 'UNKNOWN_CAPABILITY_KEY', null, null, `capabilities 包含未知或不可关闭的能力键 "${key}"`,
        '可关闭能力键参见 docs/PLUGIN_API.md §4.1（search / media / importSheet / importItem 不可通过 capabilities 关闭）');
    } else if (val === true) {
      const req = CAP_METHOD_MAP[key] || [];
      const hasImpl = key === 'loginQr' ? req.every((m) => fnSet.has(m)) : req.some((m) => fnSet.has(m));
      if (!hasImpl) {
        pushIssue(errors, 'CAPABILITY_TRUE_WITHOUT_METHOD', null, null,
          `capabilities.${key} 设为 true，但未导出对应实现函数（${req.join(' / ')}）`,
          'capabilities 只能设为 false 收窄空实现，不能凭 true 凭空开启未实现的方法');
      } else {
        pushIssue(warnings, 'CAPABILITY_REDUNDANT_TRUE', null, null,
          `capabilities.${key}: true 为冗余配置（宿主会自动探测导出函数，仅在收窄关闭时填写 false）`,
          '建议删去值为 true 的项，仅保留需要显式关闭的 false 项');
      }
    } else if (val !== false && val !== undefined) {
      pushIssue(warnings, 'INVALID_CAPABILITY_VALUE', null, null,
        `capabilities.${key} 的值应为布尔 false（当前为 ${JSON.stringify(val)}）`, '请仅使用 false 关闭占位实现');
    }
  }

  const hasLoginSession = fnSet.has('getLoginSession'), hasPollLogin = fnSet.has('pollLoginStatus');
  if (rawCaps.loginQr !== false && (hasLoginSession !== hasPollLogin)) {
    pushIssue(errors, 'INCOMPLETE_LOGIN_QR', null, null,
      `扫码登录方法未成对实现（getLoginSession=${hasLoginSession}, pollLoginStatus=${hasPollLogin}）`,
      '电视端要求同时实现 getLoginSession 与 pollLoginStatus 才会显示「扫码登录」入口');
  }

  const meta = first.meta;
  if (meta.userPlaylists && !meta.sheetInfo) {
    pushIssue(errors, 'MISSING_PLAYLIST_INFO_FOR_USER_PLAYLISTS', null, null,
      '导出了 getUserPlaylists，但缺少歌单详情接口（getPlaylistInfo 或 getMusicSheetInfo）',
      '「我的 → 云端」与配置页账号歌单依赖歌单详情接口打开，缺失时电视端不会展示账号歌单入口（docs/PLUGIN_API.md §4.8）');
  }
  if (meta.recommendSheets && !meta.sheetInfo) {
    pushIssue(errors, 'MISSING_PLAYLIST_INFO_FOR_RECOMMEND', null, null,
      '导出了推荐歌单列表接口，但缺少歌单详情接口（getPlaylistInfo 或 getMusicSheetInfo）', '宿主需要歌单详情接口才能将插件列入首页推荐音源');
  }
  if (meta.topLists !== meta.topDetail) {
    pushIssue(errors, 'INCOMPLETE_TOP_LISTS', null, null,
      `榜单接口未成对生效（topLists=${meta.topLists}, topDetail=${meta.topDetail}）`, 'getTopLists 与 getTopListDetail 需同时具备，电视端发现页才能展示榜单');
  }
  if (Array.isArray(rawExport.supportedSearchType)) {
    const unknown = rawExport.supportedSearchType.filter((t) => !ALLOWED_SEARCH_TYPES.has(t));
    if (unknown.length) {
      pushIssue(warnings, 'UNSUPPORTED_SEARCH_TYPE', null, null,
        `supportedSearchType 包含宿主不使用的类型：${JSON.stringify(unknown)}`, "PrismAura TV 仅识别 'music' | 'artist' | 'album' | 'playlist' | 'sheet'");
    }
  }
  return { metadata: meta, errors, warnings };
}

/** Tier 1 Gate (`check`): fast offline Chrome 66 syntax, sandbox purity, and metadata contract gate. */
function checkPluginSource(rawSource, options = {}) {
  const startedAt = Date.now();
  const source = String(rawSource == null ? '' : rawSource).replace(/^\uFEFF/, '');
  const runtimeCode = options.runtimeCode || loadRuntimeCode();
  const appVersion = options.appVersion || (typeof readAppVersion === 'function' ? readAppVersion() : '0.11.0');
  const errors = [], warnings = [];

  if (!source.trim()) {
    pushIssue(errors, 'EMPTY_SCRIPT', 1, 1, '插件脚本内容为空', '请提供有效的 CommonJS 插件文件');
    return { ok: false, errors, warnings, metadata: null, durationMs: Date.now() - startedAt };
  }
  const byteLen = Buffer.byteLength(source, 'utf8');
  if (byteLen > MAX_SCRIPT_BYTES) {
    pushIssue(errors, 'SCRIPT_TOO_LARGE', 1, 1,
      `插件脚本体积（${(byteLen / 1024).toFixed(1)} KiB）超过客户端 1024 KiB 上限`, '请精简打包体积至 1 MiB 以内');
  }
  if (source.trimStart().startsWith('<')) {
    pushIssue(errors, 'HTML_PAYLOAD', 1, 1, '脚本内容以 "<" 开头，疑似 HTML 错误页而非插件代码', '请检查下载链接或构建产物');
    return { ok: false, errors, warnings, metadata: null, durationMs: Date.now() - startedAt };
  }

  const esbuildErrors = runEsbuildChecks(source);
  errors.push(...esbuildErrors);
  if (esbuildErrors.some((e) => e.code === 'JS_SYNTAX_ERROR')) {
    return { ok: false, errors, warnings, metadata: null, durationMs: Date.now() - startedAt };
  }

  const scanned = scanChrome66AndSandboxTokens(source);
  errors.push(...scanned.errors);
  warnings.push(...scanned.warnings);

  const described = inspectDescribeAndExports(source, runtimeCode, appVersion);
  errors.push(...described.errors);
  warnings.push(...described.warnings);

  return { ok: errors.length === 0, errors, warnings, metadata: described.metadata, durationMs: Date.now() - startedAt };
}

function collapseRepeatedFindings(items, maxPerCode = 3) {
  const counts = new Map(), kept = [];
  for (const item of items) {
    const key = item.code || item.message;
    const n = (counts.get(key) || 0) + 1;
    counts.set(key, n);
    if (n <= maxPerCode) kept.push(item);
  }
  return { items: kept, counts };
}

function formatFindingsSection(lines, fileLabel, items, marker) {
  const collapsed = collapseRepeatedFindings(items, 3);
  const shown = new Set();
  for (const item of collapsed.items) {
    const loc = item.line ? `${fileLabel}:${item.line}:${item.column || 1} ` : `${fileLabel} `;
    lines.push(`  ${marker} ${loc}${item.message}`);
    const key = item.code || item.message;
    if (!shown.has(key)) {
      shown.add(key);
      if (item.hint) lines.push(`    ↳ 建议：${item.hint}`);
      const total = collapsed.counts.get(key) || 0;
      if (total > 3) lines.push(`    ↳ （同类型共 ${total} 处，已折叠其余 ${total - 3} 处）`);
    }
  }
}

function formatCheckReport(fileLabel, result) {
  const lines = [];
  if (result.ok) {
    const meta = result.metadata || {};
    lines.push(`[PASS] Chrome 66 语法与沙箱契约门禁通过 (${result.durationMs}ms) — ${meta.platform || fileLabel}${meta.version ? ' v' + meta.version : ''}`);
  } else {
    lines.push(`[FAIL] Chrome 66 语法与沙箱契约门禁未通过（共 ${result.errors.length} 处错误）`);
  }
  formatFindingsSection(lines, fileLabel, result.errors, '✗');
  if (result.warnings.length > 0) {
    lines.push(`[WARN] 契约与兼容提示（共 ${result.warnings.length} 处）`);
    formatFindingsSection(lines, fileLabel, result.warnings, '!');
  }
  return lines.join('\n');
}

module.exports = {
  ALLOWED_MODULES,
  ALLOWED_CAPABILITY_KEYS,
  ALLOWED_SEARCH_TYPES,
  DEPRECATED_EXPORTS,
  IPC_SPILL_THRESHOLD_CHARS,
  MAX_REPLY_CHARS,
  trimSandboxToChrome66,
  extractPluginStackLocation,
  tokenizeJs,
  scanChrome66AndSandboxTokens,
  runEsbuildChecks,
  checkPluginSource,
  collapseRepeatedFindings,
  formatCheckReport,
};
