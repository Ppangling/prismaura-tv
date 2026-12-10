#!/usr/bin/env node
/* Runs, checks, and diagnoses one plugin locally with the same runtime, Chrome 66 target,
   and host-bridge semantics the Android TV app ships (PluginService.kt + PluginSettings.kt).
   Usage:
     node tools/plugin-runtime/run-plugin.js check <plugin.js> [--json]
     node tools/plugin-runtime/run-plugin.js doctor <plugin.js> [--query <kw>] [--json] [--out-trace <json>]
     node tools/plugin-runtime/run-plugin.js <plugin.js> [query] [page]
     node tools/plugin-runtime/run-plugin.js <plugin.js> --login [--method <key>] [--debug] [--out-trace <json>]
     PRISM_CALL=getArtistWorks PRISM_ARGS='[{"id":"1"}]' PRISM_VARS='{"cookie":"..."}' \
       node tools/plugin-runtime/run-plugin.js <plugin.js> */
'use strict';

const fs = require('node:fs');
const os = require('node:os');
const vm = require('node:vm');
const path = require('node:path');
const http = require('node:http');
const https = require('node:https');
const zlib = require('node:zlib');
const {
  trimSandboxToChrome66,
  extractPluginStackLocation,
  checkPluginSource,
  runPluginDoctor,
  formatCheckReport,
  formatDoctorReport,
} = require('./validator.js');

const REPO_ROOT = path.resolve(__dirname, '../..');
const RUNTIME_ASSET_PATH = path.join(REPO_ROOT, 'app/src/main/assets/plugin-runtime.js');
const MAX_BODY_BYTES = 4 * 1024 * 1024;
const MAX_REDIRECTS = 20;
const SESSION_COOKIE_EXPIRES_AT = 253402300799999; // Matches OkHttp Cookie.MAX_DATE
const STRICT_COOKIE_EXPIRES_ISO_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3})?(?:Z|[+-]\d{2}:\d{2})$/;
const CREDENTIAL_KEY_RE = /(password|passwd|cookie|token|secret|sessdata|session|authst|keyst|musickey|api_key|apikey|cardkey)|((^|[_-])ck($|[_-]))|Ck$/i;

function readAppVersion() {
  try {
    const props = fs.readFileSync(path.join(REPO_ROOT, 'gradle.properties'), 'utf8');
    const match = props.match(/^\s*appVersionName\s*=\s*(.+)\s*$/m);
    if (match && match[1]) return match[1].trim();
  } catch (_) {}
  return '0.11.0';
}

function loginReason(why) {
  const text = String(why || '');
  return text.length <= 60 ? text : text.slice(0, 60) + '…';
}

// Closing ')' may sit outside token-capture character classes (which stop before ')'),
// so both `abc…(19)` and `abc…(19` must be recognized as already masked for idempotency.
function isAlreadyMaskedToken(value) {
  return /^(?:\*{3}|.{3}\u2026(?:\(\d+\)?)?|<redacted\b.*|\[REDACTED\])$/i.test(String(value == null ? '' : value));
}

function maskTokenValue(value) {
  const s = String(value == null ? '' : value);
  if (!s) return '';
  if (isAlreadyMaskedToken(s)) return s;
  if (s.length <= 6) return '***';
  return s.slice(0, 3) + '…(' + s.length + ')';
}

function maskCookieHeader(rawCookie) {
  if (!rawCookie) return '';
  return String(rawCookie)
    .split(';')
    .map(function (part) {
      const trimmed = part.trim();
      if (!trimmed) return '';
      const eq = trimmed.indexOf('=');
      if (eq <= 0) return trimmed;
      const key = trimmed.slice(0, eq).trim();
      const val = trimmed.slice(eq + 1).trim();
      return key + '=' + maskTokenValue(val);
    })
    .filter(Boolean)
    .join('; ');
}

function sanitizeHeaders(headers, rawDebug) {
  if (rawDebug) return Object.assign({}, headers || {});
  const out = {};
  for (const key of Object.keys(headers || {})) {
    const lower = key.toLowerCase();
    const val = headers[key];
    if (lower === 'cookie') {
      out[key] = maskCookieHeader(val);
    } else if (lower === 'set-cookie') {
      const list = Array.isArray(val) ? val : [val];
      out[key] = list.map(function (line) {
        const pair = String(line).split(';')[0] || '';
        const eq = pair.indexOf('=');
        return eq > 0 ? pair.slice(0, eq).trim() + '=<redacted>' : '<redacted>';
      });
    } else if (lower === 'authorization' || CREDENTIAL_KEY_RE.test(lower)) {
      out[key] = maskTokenValue(val);
    } else {
      out[key] = typeof val === 'string' ? sanitizeText(val, false) : val;
    }
  }
  return out;
}

function sanitizeText(text, rawDebug) {
  const s = String(text == null ? '' : text);
  if (rawDebug) return s;
  return s
    .replace(
      /(https?:\/\/[^/\s:@]+:)([^/\s@]+)(@)/gi,
      function (_, pre, val, post) { return pre + maskTokenValue(val) + post; }
    )
    .replace(
      /(\b(?:set-)?cookie["']?\s*:\s*["'])([^"'\r\n]+)(["'])/gi,
      function (_, pre, val, post) { return pre + maskCookieHeader(val) + post; }
    )
    .replace(
      /\b(Bearer|Basic)(\s+)(?!null\b|true\b|false\b|undefined\b)([^\s"',;&#})\]）]{4,})/gi,
      function (_, scheme, space, val) { return scheme + space + maskTokenValue(val); }
    )
    .replace(
      /((?:[?&]|["']?)(?:[a-z0-9_.-]*(?:token|cookie|secret|passwd|password|sessdata|authst|keyst|musickey|apikey|api_key|cardkey|ticket)|sessionid|sessionid_ss|sid_tt|sid_guard|odin_tt|bili_jct|authorization(?!["']?\s*[:=]\s*["']?(?:Bearer|Basic)\b))["']?\s*[:=]\s*["']?)(?!true\b|false\b|null\b|undefined\b)([^"',&#\s;})\]）]{6,})(["']?)/gi,
      function (_, pre, val, post) { return pre + maskTokenValue(val) + post; }
    );
}

function sanitizeAccountInfo(accountInfo, rawDebug) {
  if (!accountInfo) return null;
  if (rawDebug === true) return accountInfo;
  if (accountInfo.ok) {
    const val = accountInfo.value && typeof accountInfo.value === 'object' ? accountInfo.value : null;
    if (!val) return { ok: true, value: null };
    const summary = {
      status: val.status || null,
      hasProfile: Boolean(val.profile),
    };
    if (val.message) {
      summary.message = sanitizeText(val.message, false);
    }
    return { ok: true, value: summary };
  }
  return {
    ok: false,
    error: sanitizeText(accountInfo.error || '', false),
  };
}

function sanitizeDoctorSteps(steps, rawDebug) {
  if (!Array.isArray(steps)) return [];
  if (rawDebug) return steps;
  return steps.map(function (step) {
    if (!step || typeof step !== 'object') return step;
    return Object.assign({}, step, {
      name: typeof step.name === 'string' ? sanitizeText(step.name, false) : step.name,
      detail: typeof step.detail === 'string' ? sanitizeText(step.detail, false) : step.detail,
      errors: Array.isArray(step.errors)
        ? step.errors.map(function (e) { return sanitizeText(e, false); })
        : [],
      warnings: Array.isArray(step.warnings)
        ? step.warnings.map(function (w) { return sanitizeText(w, false); })
        : [],
    });
  });
}

function sanitizeVariablesSummary(vars) {
  const summary = {};
  for (const key of Object.keys(vars || {})) {
    const val = String(vars[key] == null ? '' : vars[key]);
    const looksSensitive = CREDENTIAL_KEY_RE.test(key) || val.length > 64 || (val.includes('=') && val.includes(';'));
    summary[key] = looksSensitive
      ? '<redacted len=' + val.length + '>'
      : (val.length > 60 ? val.slice(0, 60) + '…' : val);
  }
  return summary;
}

/* Matches tv.prism.sources.PluginCookies (Plugins.kt) + OkHttp Cookie RFC 6265 rules. */
class PluginCookies {
  constructor() {
    this.cookies = [];
  }

  parseSetCookieDetailed(requestUrl, rawHeader) {
    let target;
    try {
      target = new URL(requestUrl);
    } catch (_) {
      return { cookie: null, name: '', outcome: 'rejected', reason: 'invalid_request_url' };
    }
    const parts = String(rawHeader || '').split(';').map(function (s) { return s.trim(); }).filter(Boolean);
    if (!parts.length) return { cookie: null, name: '', outcome: 'rejected', reason: 'empty_header' };
    const eq = parts[0].indexOf('=');
    if (eq <= 0) return { cookie: null, name: '', outcome: 'rejected', reason: 'malformed_name_value' };
    const name = parts[0].slice(0, eq).trim();
    const value = parts[0].slice(eq + 1).trim();
    if (!name) return { cookie: null, name: '', outcome: 'rejected', reason: 'empty_name' };

    let domain = target.hostname.toLowerCase();
    let hostOnly = true;
    let cookiePath = null;
    let expiresAt = SESSION_COOKIE_EXPIRES_AT;
    let maxAgeSeen = false;
    let secure = false;
    let httpOnly = false;

    for (let i = 1; i < parts.length; i++) {
      const piece = parts[i];
      const idx = piece.indexOf('=');
      const attrName = (idx >= 0 ? piece.slice(0, idx) : piece).trim().toLowerCase();
      const attrVal = idx >= 0 ? piece.slice(idx + 1).trim() : '';
      if (attrName === 'domain' && attrVal) {
        const cleanDomain = attrVal.replace(/^\.+/, '').toLowerCase();
        const reqHost = target.hostname.toLowerCase();
        if (cleanDomain && (reqHost === cleanDomain || reqHost.endsWith('.' + cleanDomain))) {
          domain = cleanDomain;
          hostOnly = false;
        } else {
          return {
            cookie: null,
            name,
            outcome: 'rejected',
            reason: 'domain_mismatch(' + cleanDomain + ' vs ' + reqHost + ')',
          };
        }
      } else if (attrName === 'path' && attrVal.startsWith('/')) {
        cookiePath = attrVal;
      } else if (attrName === 'max-age') {
        const seconds = parseInt(attrVal, 10);
        if (!Number.isNaN(seconds)) {
          expiresAt = seconds <= 0 ? 0 : Date.now() + seconds * 1000;
          maxAgeSeen = true;
        }
      } else if (attrName === 'expires' && !maxAgeSeen) {
        const parsed = Date.parse(attrVal);
        if (!Number.isNaN(parsed)) expiresAt = parsed;
      } else if (attrName === 'secure') {
        secure = true;
      } else if (attrName === 'httponly') {
        httpOnly = true;
      }
    }

    if (!cookiePath) {
      const pathname = target.pathname || '/';
      const lastSlash = pathname.lastIndexOf('/');
      cookiePath = lastSlash > 0 ? pathname.slice(0, lastSlash) : '/';
    }

    const cookie = { name, value, domain, path: cookiePath, expiresAt, hostOnly, secure, httpOnly };
    const now = Date.now();
    if (expiresAt <= now) {
      return { cookie, name, outcome: 'deleted', reason: 'expired_or_max_age_0' };
    }
    return {
      cookie,
      name,
      outcome: 'saved',
      reason: (hostOnly ? 'host=' : 'domain=.') + domain + ',path=' + cookiePath,
    };
  }

  parseSetCookie(requestUrl, rawHeader) {
    return this.parseSetCookieDetailed(requestUrl, rawHeader).cookie;
  }

  saveFromResponse(requestUrl, cookieList) {
    const now = Date.now();
    for (const cookie of cookieList || []) {
      if (!cookie) continue;
      this.cookies = this.cookies.filter(function (item) {
        return !(item.name === cookie.name && item.domain === cookie.domain && item.path === cookie.path);
      });
      if (cookie.expiresAt > now) {
        this.cookies.push(cookie);
      }
    }
  }

  matches(cookie, requestUrl) {
    const target = new URL(requestUrl);
    const host = target.hostname.toLowerCase();
    if (cookie.secure && target.protocol !== 'https:') return false;
    if (cookie.hostOnly) {
      if (host !== cookie.domain) return false;
    } else if (host !== cookie.domain && !host.endsWith('.' + cookie.domain)) {
      return false;
    }
    const reqPath = target.pathname || '/';
    if (reqPath === cookie.path) return true;
    if (reqPath.startsWith(cookie.path)) {
      if (cookie.path.endsWith('/')) return true;
      if (reqPath[cookie.path.length] === '/') return true;
    }
    return false;
  }

  loadForRequest(requestUrl) {
    const now = Date.now();
    return this.cookies.filter((cookie) => cookie.expiresAt > now && this.matches(cookie, requestUrl));
  }

  clear() {
    this.cookies = [];
  }

  summary() {
    const now = Date.now();
    return this.cookies
      .filter(function (c) { return c.expiresAt > now; })
      .map(function (c) {
        return {
          name: c.name,
          domain: c.domain,
          path: c.path,
          hostOnly: c.hostOnly,
          secure: c.secure,
          httpOnly: c.httpOnly,
          valueLength: c.value.length,
        };
      });
  }
}

function decodeBuffer(buffer, encoding) {
  try {
    if (encoding === 'gzip') return zlib.gunzipSync(buffer);
    if (encoding === 'deflate') return zlib.inflateSync(buffer);
    if (encoding === 'br') return zlib.brotliDecompressSync(buffer);
  } catch (_) { /* keep raw bytes */ }
  return buffer;
}

function createHostRunner(source, options = {}) {
  const runtimeCode = options.runtimeCode || fs.readFileSync(RUNTIME_ASSET_PATH, 'utf8');
  const appVersion = options.appVersion || readAppVersion();
  const debugMode = options.debugMode || 'off'; // 'off' | 'masked' | 'raw'
  const rawDebug = debugMode === 'raw';
  const chrome66 = Boolean(options.chrome66);
  const onTrace = typeof options.onTrace === 'function' ? options.onTrace : null;
  const jar = new PluginCookies();

  let sandbox = null;
  let lastVarsJson = null;
  let nextCallId = 1;
  const pendingCalls = new Map();
  const inFlightRequests = new Map();

  function recordTrace(type, detail) {
    const entry = Object.assign({ ts: new Date().toISOString(), type }, detail);
    if (onTrace) onTrace(entry);
    if (debugMode !== 'off') {
      if (type === 'HTTP_REDIRECT') {
        console.error('[HTTP ' + detail.status + ' -> ' + detail.location + ']',
          'cookie=' + detail.cookieSource,
          'set-cookie=' + JSON.stringify(detail.setCookieOutcomes || detail.setCookieNames));
        if (detail.cookieWarning) console.error('  ! cookieWarning:', detail.cookieWarning);
      } else if (type === 'HTTP_DONE') {
        console.error('[HTTP ' + detail.method + ' ' + detail.status + ']',
          detail.url,
          'cookie=' + detail.cookieSource,
          'set-cookie=' + JSON.stringify(detail.setCookieOutcomes || detail.setCookieNames));
        if (detail.cookieWarning) console.error('  ! cookieWarning:', detail.cookieWarning);
        console.error('  reqHeaders:', JSON.stringify(detail.reqHeaders));
        if (detail.bodyPreview) {
          console.error('  resBody:', detail.bodyPreview);
        }
      } else if (type === 'HTTP_ERR') {
        console.error('[HTTP ERR ' + detail.method + ']', detail.url, detail.error);
      } else if (type === 'COOKIE_API') {
        console.error('[COOKIE ' + detail.action + ']', detail.url || '', detail.ok ? 'ok' : detail.error);
      } else if (type === 'CONSOLE') {
        console.error('[CONSOLE.' + detail.level + ']', detail.message);
      }
    }
  }

  function handleCookies(action, rawData) {
    try {
      const input = rawData ? JSON.parse(rawData) : {};
      let value;
      if (action === 'clearAll') {
        jar.clear();
        value = true;
      } else if (action === 'get') {
        const list = jar.loadForRequest(input.url);
        value = {};
        for (const cookie of list) {
          value[cookie.name] = {
            name: cookie.name,
            value: cookie.value,
            domain: cookie.domain,
            path: cookie.path,
            secure: cookie.secure,
            httpOnly: cookie.httpOnly,
          };
        }
      } else if (action === 'setFromResponse') {
        const header = String(input.value || '');
        if (header.length > 4096) throw new Error('Cookie 过长');
        const parsed = jar.parseSetCookie(input.url, header);
        if (!parsed) throw new Error('Cookie 无效');
        jar.saveFromResponse(input.url, [parsed]);
        value = true;
      } else if (action === 'set') {
        const target = new URL(input.url);
        const item = input.cookie || {};
        if (!item.name) throw new Error('Cookie 缺少 name');
        const domain = String(item.domain || '').trim();
        let hostOnly = true;
        let cleanDomain = target.hostname.toLowerCase();
        if (domain) {
          const probeCookie = jar.parseSetCookie(input.url, 'prism_probe=1; Domain=' + domain);
          if (!probeCookie) throw new Error('Cookie 域名无效');
          hostOnly = false;
          cleanDomain = probeCookie.domain;
        }
        let expiresAt = SESSION_COOKIE_EXPIRES_AT;
        if (item.expires) {
          const expiresStr = String(item.expires).trim();
          // Matches PluginService.kt strict ISO-8601 SimpleDateFormat patterns:
          // yyyy-MM-dd'T'HH:mm:ss.SSSXXX and yyyy-MM-dd'T'HH:mm:ssXXX
          if (!STRICT_COOKIE_EXPIRES_ISO_RE.test(expiresStr)) {
            throw new Error('Cookie 过期时间无效（电视端仅接受 ISO-8601 格式如 2027-01-01T00:00:00Z）');
          }
          const parsedDate = Date.parse(expiresStr);
          if (Number.isNaN(parsedDate)) throw new Error('Cookie 过期时间无效');
          expiresAt = parsedDate;
        }
        jar.saveFromResponse(input.url, [{
          name: String(item.name),
          value: String(item.value == null ? '' : item.value),
          domain: cleanDomain,
          path: String(item.path || '/').trim() || '/',
          expiresAt,
          hostOnly,
          secure: Boolean(item.secure),
          httpOnly: Boolean(item.httpOnly),
        }]);
        value = true;
      } else {
        throw new Error('不支持的 Cookie 操作');
      }
      recordTrace('COOKIE_API', { action, url: sanitizeText(input.url || '', rawDebug), ok: true });
      return JSON.stringify({ ok: true, value });
    } catch (error) {
      const msg = error && error.message ? error.message : 'Cookie 操作失败';
      recordTrace('COOKIE_API', { action, ok: false, error: sanitizeText(msg, rawDebug) });
      return JSON.stringify({ ok: false, error: msg });
    }
  }

  function mergePluginCookieHeader(jarCookies, explicitCookie) {
    if (!jarCookies || jarCookies.length === 0) return explicitCookie;
    const merged = new Map();
    for (const c of jarCookies) {
      if (c && c.name && String(c.name).trim()) {
        merged.set(String(c.name), String(c.value == null ? '' : c.value));
      }
    }
    const bareTokens = [];
    for (const rawPart of String(explicitCookie).split(';')) {
      const part = rawPart.trim();
      if (!part) continue;
      const eq = part.indexOf('=');
      if (eq <= 0) {
        bareTokens.push(part);
        continue;
      }
      const name = part.slice(0, eq).trim();
      const value = part.slice(eq + 1).trim();
      if (!name) continue;
      const existing = merged.get(name);
      if (value.length > 0 || !existing) {
        merged.set(name, value);
      }
    }
    const pairs = [];
    for (const [k, v] of merged.entries()) {
      pairs.push(k + '=' + v);
    }
    for (const bare of bareTokens) {
      pairs.push(bare);
    }
    return pairs.length === 0 ? explicitCookie : pairs.join('; ');
  }

  function handleRequest(ctx, netId, rawSpec) {
    let spec;
    try {
      spec = JSON.parse(rawSpec);
    } catch (e) {
      ctx.PrismEngine.networkComplete(netId, { ok: false, error: e.message });
      return;
    }

    const initialMethod = String(spec.method || 'get').toUpperCase();
    if (!['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE'].includes(initialMethod)) {
      ctx.PrismEngine.networkComplete(netId, { ok: false, error: '不支持的 HTTP 方法' });
      return;
    }

    let originUrl;
    try {
      originUrl = new URL(spec.url);
    } catch (_) {
      ctx.PrismEngine.networkComplete(netId, { ok: false, error: '无效的 URL: ' + spec.url });
      return;
    }

    const rawHeaders = spec.headers || {};
    const baseHeaders = {};
    let explicitCookie = null;
    let exactContentType = '';
    for (const key of Object.keys(rawHeaders)) {
      const value = rawHeaders[key];
      if (typeof value === 'string' || typeof value === 'number') {
        baseHeaders[key] = String(value);
        if (key.toLowerCase() === 'cookie') explicitCookie = String(value);
        if (key === 'Content-Type') exactContentType = String(value);
      }
    }

    const bodyText = spec.body == null ? '' : String(spec.body);
    const bodyBytes = Buffer.byteLength(bodyText, 'utf8');
    if (bodyBytes > MAX_BODY_BYTES) {
      ctx.PrismEngine.networkComplete(netId, { ok: false, error: '请求体过大' });
      return;
    }

    const followRedirects = spec.followRedirects !== false;
    const timeoutMs = Math.min(Math.max(Number(spec.timeout) || 15000, 1000), 30000);
    let aborted = false;

    function finish(payload) {
      inFlightRequests.delete(netId);
      if (aborted) return;
      ctx.PrismEngine.networkComplete(netId, payload);
    }

    function sendHop(currentUrlStr, method, hop) {
      if (aborted) return;
      const target = new URL(currentUrlStr);
      const lib = target.protocol === 'https:' ? https : http;
      const sameOrigin =
        target.protocol === originUrl.protocol &&
        target.hostname === originUrl.hostname &&
        target.port === originUrl.port;

      const reqHeaders = {};
      for (const key of Object.keys(baseHeaders)) {
        const lower = key.toLowerCase();
        if (key.startsWith(':') || lower === 'cookie' || lower === 'connection' || lower === 'keep-alive' ||
            lower === 'proxy-connection' || lower === 'transfer-encoding' || lower === 'upgrade' || lower === 'content-length') {
          continue;
        }
        if (lower === 'host') {
          const trimmedHost = String(baseHeaders[key] || '').trim();
          if (!trimmedHost || !sameOrigin ||
              trimmedHost.toLowerCase() === target.hostname.toLowerCase() ||
              trimmedHost.toLowerCase() === target.host.toLowerCase()) {
            continue;
          }
          reqHeaders[key] = trimmedHost;
          continue;
        }
        if (hop > 0 && lower === 'content-type' && (method === 'GET' || method === 'HEAD')) {
          continue;
        }
        if (hop > 0 && !sameOrigin && lower === 'authorization') continue;
        reqHeaders[key] = baseHeaders[key];
      }

      /* Match OkHttp String.toRequestBody(headers.optString("Content-Type").toMediaTypeOrNull()) in PluginService.kt */
      if (hop === 0 && method !== 'GET' && method !== 'HEAD' && exactContentType && !/charset=/i.test(exactContentType)) {
        reqHeaders['Content-Type'] = exactContentType + '; charset=utf-8';
      }

      /* Match PluginService.kt + PluginCookieHeader.kt:
         same-origin requests merge CookieJar entries with explicit headers.Cookie (non-empty explicit
         values override same-named jar entries; empty placeholders preserve non-empty jar entries);
         cross-origin redirects strip explicit headers.Cookie and use target-domain CookieJar only. */
      let cookieSource = 'none';
      let cookieWarning = '';
      const matchingJarCookies = jar.loadForRequest(currentUrlStr);
      if (explicitCookie !== null) {
        if (sameOrigin) {
          reqHeaders.Cookie = mergePluginCookieHeader(matchingJarCookies, explicitCookie);
          if (matchingJarCookies.length > 0) {
            const jarNames = matchingJarCookies.map(function (c) { return c.name; });
            cookieSource = 'merged(jar:' + jarNames.join(',') + '+explicit)';
          } else {
            cookieSource = 'explicit';
          }
        } else {
          cookieSource = 'stripped-cross-origin';
          cookieWarning = '跨域重定向已剥离显式 headers.Cookie（对齐 PluginService.kt）';
        }
      } else if (matchingJarCookies.length) {
        reqHeaders.Cookie = matchingJarCookies.map(function (c) { return c.name + '=' + c.value; }).join('; ');
        cookieSource = 'jar(' + matchingJarCookies.map(function (c) { return c.name; }).join(',') + ')';
      }

      const aeKey = Object.keys(reqHeaders).find(function (k) { return k.toLowerCase() === 'accept-encoding'; });
      const hasRange = Object.keys(reqHeaders).some(function (k) { return k.toLowerCase() === 'range'; });
      if (aeKey) {
        const rawAe = String(reqHeaders[aeKey] || '').trim();
        delete reqHeaders[aeKey];
        let identityAllowed = false;
        let deflateAllowed = false;
        let otherCompressed = false;
        for (const entry of rawAe.split(',')) {
          const parts = entry.trim().split(';');
          const coding = (parts[0] || '').trim().toLowerCase();
          if (!coding) continue;
          let q = 1.0;
          for (let i = 1; i < parts.length; i++) {
            const p = parts[i].trim();
            if (/^q=/i.test(p)) {
              const parsed = Number(p.slice(2).trim());
              q = Number.isNaN(parsed) ? 1.0 : parsed;
            }
          }
          if (q <= 0) continue;
          if (coding === 'identity') identityAllowed = true;
          else if (coding === 'deflate') deflateAllowed = true;
          else otherCompressed = true;
        }
        if (identityAllowed && !deflateAllowed && !otherCompressed) reqHeaders['Accept-Encoding'] = 'identity';
        else if (!hasRange && deflateAllowed && !otherCompressed) reqHeaders['Accept-Encoding'] = 'deflate';
        else if (!hasRange) reqHeaders['Accept-Encoding'] = 'gzip';
      } else if (!hasRange) {
        reqHeaders['Accept-Encoding'] = 'gzip';
      }
      const hasUa = Object.keys(reqHeaders).some(function (k) { return k.toLowerCase() === 'user-agent'; });
      if (!hasUa) reqHeaders['User-Agent'] = 'okhttp/4.12.0';
      if (method !== 'GET' && method !== 'HEAD') {
        reqHeaders['Content-Length'] = bodyBytes;
      }

      const client = lib.request(target, { method, headers: reqHeaders }, function (res) {
        const chunks = [];
        let totalBytes = 0;
        let overflowed = false;
        res.on('data', function (chunk) {
          totalBytes += chunk.length;
          if (totalBytes > MAX_BODY_BYTES) {
            overflowed = true;
            client.destroy(new Error('响应过大'));
            return;
          }
          chunks.push(chunk);
        });
        res.on('end', function () {
          if (overflowed || aborted) return;
          const status = res.statusCode || 0;
          const rawSetCookies = res.headers['set-cookie'];
          const setCookieList = !rawSetCookies ? [] : (Array.isArray(rawSetCookies) ? rawSetCookies : [String(rawSetCookies)]);
          const setCookieDetails = setCookieList.map(function (line) {
            return jar.parseSetCookieDetailed(currentUrlStr, line);
          });
          if (setCookieDetails.length) {
            const accepted = setCookieDetails.map(function (d) { return d.cookie; }).filter(Boolean);
            jar.saveFromResponse(currentUrlStr, accepted);
          }

          const setCookieNames = setCookieDetails.map(function (d) { return d.name; }).filter(Boolean);
          const setCookieOutcomes = setCookieDetails.map(function (d) {
            return (d.name || '<invalid>') + ':' + d.outcome + (d.reason ? '(' + d.reason + ')' : '');
          });
          const rejectedCookies = setCookieDetails.filter(function (d) { return d.outcome === 'rejected'; });
          if (rejectedCookies.length > 0 && !cookieWarning) {
            cookieWarning = '部分 Set-Cookie 被宿主规则丢弃：' + rejectedCookies.map(function (d) {
              return (d.name || '<invalid>') + ' [' + d.reason + ']';
            }).join(', ');
          }

          const location = res.headers.location;
          if (followRedirects && [301, 302, 303, 307, 308].includes(status) && location && hop < MAX_REDIRECTS) {
            const nextUrl = new URL(location, currentUrlStr).toString();
            const nextMethod = status === 303 || ((status === 301 || status === 302) && method !== 'HEAD') ? 'GET' : method;
            recordTrace('HTTP_REDIRECT', {
              hop,
              method,
              url: sanitizeText(currentUrlStr, rawDebug),
              status,
              location: sanitizeText(nextUrl, rawDebug),
              cookieSource,
              setCookieNames,
              setCookieOutcomes,
              cookieWarning: cookieWarning ? sanitizeText(cookieWarning, rawDebug) : undefined,
            });
            sendHop(nextUrl, nextMethod, hop + 1);
            return;
          }

          const rawBuf = Buffer.concat(chunks);
          const rawEncoding = String(res.headers['content-encoding'] || '').trim().toLowerCase();
          const mayHaveBody = method !== 'HEAD' && !(status >= 100 && status < 200) && status !== 204 && status !== 304;
          const decoded = mayHaveBody ? decodeBuffer(rawBuf, rawEncoding) : rawBuf;
          const didDecompress = mayHaveBody && (rawEncoding === 'gzip' || rawEncoding === 'x-gzip' || rawEncoding === 'deflate' || rawEncoding === 'br');
          const binary = spec.responseType === 'arraybuffer';
          const responseHeaders = {};
          for (const hk of Object.keys(res.headers)) {
            const lk = hk.toLowerCase();
            if (didDecompress && (lk === 'content-encoding' || lk === 'content-length')) continue;
            const hv = res.headers[hk];
            if (lk === 'set-cookie') {
              responseHeaders[lk] = Array.isArray(hv) ? hv.map(String) : [String(hv)];
            } else if (Array.isArray(hv)) {
              responseHeaders[lk] = hv.join(', ');
            } else if (hv !== undefined) {
              responseHeaders[lk] = String(hv);
            }
          }

          const bodyPreview = binary
            ? '<binary ' + decoded.length + 'B>'
            : sanitizeText(decoded.toString('utf8').slice(0, 400), rawDebug);

          recordTrace('HTTP_DONE', {
            hop,
            method,
            url: sanitizeText(currentUrlStr, rawDebug),
            status,
            cookieSource,
            reqHeaders: sanitizeHeaders(reqHeaders, rawDebug),
            setCookieNames,
            setCookieOutcomes,
            cookieWarning: cookieWarning ? sanitizeText(cookieWarning, rawDebug) : undefined,
            bodyPreview,
          });

          finish({
            ok: true,
            url: currentUrlStr,
            status,
            statusText: res.statusMessage || '',
            headers: responseHeaders,
            binary,
            body: binary ? decoded.toString('base64') : decoded.toString('utf8'),
          });
        });
      });

      inFlightRequests.set(netId, {
        abort: function () {
          aborted = true;
          client.destroy();
        },
      });
      client.setTimeout(timeoutMs, function () {
        client.destroy(new Error('请求超时'));
      });
      client.on('error', function (error) {
        const msg = error && error.message ? error.message : '网络请求失败';
        recordTrace('HTTP_ERR', { hop, method, url: sanitizeText(currentUrlStr, rawDebug), error: sanitizeText(msg, rawDebug) });
        finish({ ok: false, error: msg });
      });
      if (method !== 'GET' && method !== 'HEAD' && bodyBytes > 0) {
        client.write(bodyText, 'utf8');
      }
      client.end();
    }

    sendHop(spec.url, initialMethod, 0);
  }

  function makeSandboxConsole() {
    function emitConsole(level, args) {
      const formatted = args.map(function (item) {
        if (typeof item === 'string') return item;
        try { return JSON.stringify(item); } catch (_) { return String(item); }
      }).join(' ');
      recordTrace('CONSOLE', { level, message: sanitizeText(formatted.slice(0, 500), rawDebug) });
    }
    return {
      log: function (...args) { emitConsole('log', args); },
      info: function (...args) { emitConsole('info', args); },
      warn: function (...args) { emitConsole('warn', args); },
      error: function (...args) { emitConsole('error', args); },
      debug: function (...args) { emitConsole('debug', args); },
    };
  }

  function createSandbox() {
    const ctx = {
      console: makeSandboxConsole(),
      setTimeout,
      clearTimeout,
      URL,
      URLSearchParams,
      TextEncoder,
      TextDecoder,
      PrismBridge: {
        request: function (id, spec) { handleRequest(ctx, id, spec); },
        abortRequest: function (id) {
          const entry = inFlightRequests.get(id);
          if (entry) {
            inFlightRequests.delete(id);
            entry.abort();
          }
        },
        result: function (id, raw) {
          const waiter = pendingCalls.get(id);
          pendingCalls.delete(id);
          if (waiter) waiter(JSON.parse(raw));
        },
        cookies: function (action, data) { return handleCookies(action, data); },
      },
    };
    ctx.window = ctx;
    vm.createContext(ctx);
    vm.runInContext(runtimeCode, ctx);
    if (chrome66) {
      trimSandboxToChrome66(ctx);
    }
    return ctx;
  }

  /* Mirrors PluginService.kt bridge semantics with a strict stateless guardrail:
     - Every call runs PrismEngine.load(source, variables, appVersion) to enforce the stateless
       plugin contract (Android reuses warm same-context modules after successful calls).
     - Changing variables reloads the sandbox context (matching contextKeyFor varsHash mismatch).
     - PluginCookies persists across calls for the same plugin instance. */
  function call(method, args = [], variables = {}) {
    const normalizedVars = variables && typeof variables === 'object' ? variables : {};
    const varsJson = JSON.stringify(normalizedVars);
    if (!sandbox || lastVarsJson !== varsJson) {
      sandbox = createSandbox();
      lastVarsJson = varsJson;
    }
    let meta;
    try {
      meta = JSON.parse(sandbox.PrismEngine.load(source, JSON.parse(varsJson), appVersion));
    } catch (error) {
      const loc = extractPluginStackLocation(error);
      const locSuffix = loc ? ` (plugin:${loc.line}:${loc.column})` : '';
      return Promise.resolve({
        ok: false,
        error: String(error && error.message || error) + locSuffix,
        location: loc || undefined,
      });
    }
    if (method === 'describe') {
      return Promise.resolve({ ok: true, value: meta });
    }
    return new Promise(function (resolve) {
      const id = String(nextCallId++);
      pendingCalls.set(id, resolve);
      sandbox.PrismEngine.invoke(id, method, Array.isArray(args) ? args : []);
    });
  }

  return {
    call,
    jar,
    resetSandbox: function () { sandbox = null; lastVarsJson = null; },
  };
}

function detectImageExtension(buffer) {
  if (buffer.length >= 4 && buffer[0] === 0x89 && buffer[1] === 0x50 && buffer[2] === 0x4e && buffer[3] === 0x47) return '.png';
  if (buffer.length >= 3 && buffer[0] === 0xff && buffer[1] === 0xd8 && buffer[2] === 0xff) return '.jpg';
  if (buffer.length >= 4 && buffer[0] === 0x47 && buffer[1] === 0x49 && buffer[2] === 0x46) return '.gif';
  if (buffer.length >= 12 && buffer.slice(0, 4).toString('ascii') === 'RIFF' && buffer.slice(8, 12).toString('ascii') === 'WEBP') return '.webp';
  return '.png';
}

function saveQrArtifact(payload, platformSlug, explicitQrOut) {
  const qrText = typeof payload.qrText === 'string' ? payload.qrText.trim() : '';
  const qrBase64 = typeof payload.qrImageBase64 === 'string' ? payload.qrImageBase64.trim() : '';
  const result = { qrText, qrImagePath: '', qrTextPath: '', hasDataUriPrefix: false };
  if (/^data:/i.test(qrBase64)) {
    result.hasDataUriPrefix = true;
    return result;
  }
  if (qrBase64) {
    const buf = Buffer.from(qrBase64, 'base64');
    const ext = detectImageExtension(buf);
    const outPath = explicitQrOut
      ? path.resolve(explicitQrOut)
      : path.join(os.tmpdir(), 'prism-login-' + platformSlug + '-qr' + ext);
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, buf);
    result.qrImagePath = outPath;
  } else if (qrText) {
    const outPath = explicitQrOut
      ? path.resolve(explicitQrOut)
      : path.join(os.tmpdir(), 'prism-login-' + platformSlug + '-qr.txt');
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, qrText + '\n', 'utf8');
    result.qrTextPath = outPath;
  }
  return result;
}

/* Reproduces PluginSettings.kt PluginLoginQr + onApplied + refreshAccountInfo + account feeds end-to-end. */
async function runLoginDiagnostics(runner, meta, initialVariables, options = {}) {
  const intervalMs = Math.max(50, Number(options.intervalMs || 2000));
  const maxPolls = options.maxPolls > 0 ? Number(options.maxPolls) : Infinity;
  const verify = options.verify !== false;
  const rawDebug = options.debugMode === 'raw';
  const emit = typeof options.log === 'function' ? options.log : console.log;
  const events = [];
  function logLine(tag, msg, extra) {
    const record = Object.assign({ ts: new Date().toISOString(), tag, msg }, extra || {});
    events.push(record);
    emit('[' + tag + '] ' + msg);
  }

  if (!meta.loginQr) {
    throw new Error('插件未声明扫码登录能力（需同时实现 getLoginSession 与 pollLoginStatus 且未被 capabilities.loginQr=false 关闭）');
  }

  const methods = Array.isArray(meta.loginMethods) ? meta.loginMethods : [];
  const methodKey = options.methodKey != null
    ? String(options.methodKey)
    : ((methods[0] && methods[0].key) || '');
  const platformSlug = String(meta.platform || 'plugin').replace(/[^a-zA-Z0-9_-]/g, '_') || 'plugin';

  logLine('PrismLogin', '获取二维码：' + meta.platform + (meta.version ? ' v' + meta.version : '') +
    ' 方式=' + (methodKey || '默认') +
    (methods.length > 1 ? '（可选：' + methods.map(function (m) { return m.key + ':' + m.name; }).join(', ') + '）' : ''));

  let variables = Object.assign({}, initialVariables || {});
  const sessionRes = await runner.call('getLoginSession', [methodKey], variables);
  if (!sessionRes.ok || !sessionRes.value || typeof sessionRes.value !== 'object') {
    const why = sessionRes.error || '该音源没有返回登录会话';
    const safeWhy = sanitizeText(why, rawDebug);
    logLine('PrismLogin', '获取二维码失败：' + safeWhy + ' | UI截断=' + loginReason(safeWhy),
      { level: 'WARN', rawError: safeWhy });
    return { outcome: 'session_failed', error: why, events, variables };
  }

  const opened = sessionRes.value;
  let sessionKey = typeof opened.session === 'string' ? opened.session : '';
  if (!sessionKey.trim()) {
    logLine('PrismLogin', '该音源没有返回登录会话标识（session 为空）', { level: 'WARN' });
    return { outcome: 'invalid_session', error: '缺少 session', events, variables };
  }

  const qrArtifact = saveQrArtifact(opened, platformSlug, options.qrOut);
  if (qrArtifact.hasDataUriPrefix) {
    const errMsg = 'qrImageBase64 包含 "data:..." URI 前缀，电视端 Base64.decode(NO_WRAP) 会解码失败，请去掉前缀仅返回纯 Base64';
    logLine('PrismLogin', errMsg, { level: 'WARN' });
    return { outcome: 'invalid_qr', error: errMsg, events, variables };
  }
  if (!qrArtifact.qrImagePath && !qrArtifact.qrText) {
    logLine('PrismLogin', '该音源没有返回可用的二维码（qrText 与 qrImageBase64 均为空）', { level: 'WARN' });
    return { outcome: 'invalid_qr', error: '缺少二维码内容', events, variables };
  }

  if (qrArtifact.qrImagePath) {
    logLine('PrismLogin', '二维码图片已保存：' + qrArtifact.qrImagePath);
  } else {
    logLine('PrismLogin', '二维码原文（qrText）：' + sanitizeText(qrArtifact.qrText, rawDebug) + '（已写入 ' + qrArtifact.qrTextPath + '）');
  }
  if (opened.hint) {
    logLine('PrismLogin', '提示：' + sanitizeText(opened.hint, rawDebug));
  }

  function resolveDeadline(payload) {
    const rawSec = Number(payload && payload.expiresIn != null ? payload.expiresIn : opened.expiresIn);
    if (Number.isFinite(rawSec) && rawSec > 0) {
      return Date.now() + Math.min(rawSec, 86400) * 1000;
    }
    return Infinity;
  }

  let expiresAt = resolveDeadline(opened);
  logLine('PrismLogin', '二维码已出，开始每 ' + (intervalMs / 1000) + ' 秒轮询（每次调用均按真机重载模块）');

  let pollIndex = 0;
  while (pollIndex < maxPolls) {
    await new Promise(function (resolve) { setTimeout(resolve, intervalMs); });
    if (Date.now() >= expiresAt) {
      logLine('PrismLogin', '二维码已过期（超过 expiresIn 倒计时）', { level: 'WARN' });
      return { outcome: 'expired', pollIndex, events, variables };
    }

    pollIndex++;
    const poll = await runner.call('pollLoginStatus', [sessionKey], variables);
    if (!poll.ok) {
      const failure = poll.error || '未知错误';
      const safeFailure = sanitizeText(failure, rawDebug);
      logLine('PrismLogin', '轮询 #' + pollIndex + ' 调用抛错：raw=' + safeFailure +
        ' | UI=' + loginReason(safeFailure), { level: 'WARN', pollIndex, rawError: safeFailure });
      return { outcome: 'poll_threw', pollIndex, error: failure, events, variables };
    }

    const stateObj = (poll.value && typeof poll.value === 'object') ? poll.value : {};
    const state = typeof stateObj.state === 'string' ? stateObj.state : '';
    const rawMessage = typeof stateObj.message === 'string' ? stateObj.message : '';
    const safeMessage = sanitizeText(rawMessage, rawDebug);
    const uiMessage = loginReason(safeMessage);
    const truncated = rawMessage.length > 60;

    if (state !== 'confirmed' && typeof stateObj.session === 'string' && stateObj.session.trim() && stateObj.session !== sessionKey) {
      sessionKey = stateObj.session;
      const rotatedQr = saveQrArtifact(stateObj, platformSlug, options.qrOut);
      if (rotatedQr.hasDataUriPrefix) {
        const errMsg = '轮换二维码 qrImageBase64 包含 "data:..." URI 前缀，电视端将显示「新的二维码无法显示」';
        logLine('PrismLogin', errMsg, { level: 'WARN' });
        return { outcome: 'invalid_qr', pollIndex, error: errMsg, events, variables };
      }
      expiresAt = resolveDeadline(stateObj);
      logLine('PrismLogin', '插件轮换二维码，继续轮询' +
        (rotatedQr.qrImagePath ? '（新图片：' + rotatedQr.qrImagePath + '）' : (rotatedQr.qrText ? '（新原文：' + sanitizeText(rotatedQr.qrText, rawDebug) + '）' : '')));
    }

    logLine('PrismLogin', '轮询 #' + pollIndex + ' state=' + (state || '<empty>') +
      (rawMessage ? ' message=' + safeMessage : '') +
      (truncated ? ' [TV截断: ' + uiMessage + ']' : ''),
      { pollIndex, state, rawMessage: safeMessage, uiMessage });

    if (state === 'pending' || state === 'scanned') {
      continue;
    }

    if (state === 'confirmed') {
      const returned = (stateObj.variables && typeof stateObj.variables === 'object') ? stateObj.variables : {};
      const returnedKeys = Object.keys(returned);
      const merged = Object.assign({}, variables);
      for (const key of returnedKeys) {
        merged[key] = returned[key] == null ? '' : String(returned[key]);
      }
      variables = merged;
      const jarSummary = runner.jar ? runner.jar.summary() : [];
      logLine('PrismLogin', '登录成功，写入配置键：' + JSON.stringify(returnedKeys) +
        '（合并后 variables 键：' + JSON.stringify(Object.keys(variables)) +
        '，自动 CookieJar 条目：' + JSON.stringify(jarSummary.map(function (c) { return c.name + '@' + c.domain; })) + '）',
        { returnedKeys, mergedVariables: sanitizeVariablesSummary(variables), cookieJarCount: jarSummary.length });

      let accountInfo = null;
      let postLoginVerified = true;
      const accountFeeds = {};

      if (verify && meta.accountInfo) {
        logLine('PrismLogin', '按 TV 宿主顺序调用 getAccountInfo，传入最新合并配置键：' + JSON.stringify(Object.keys(variables)));
        const accRes = await runner.call('getAccountInfo', [], variables);
        accountInfo = accRes;
        if (accRes.ok) {
          const accVal = accRes.value && typeof accRes.value === 'object' ? accRes.value : null;
          const accStatus = accVal ? accVal.status : 'null';
          logLine('PrismLogin', 'getAccountInfo 返回：status=' + accStatus +
            (accVal && accVal.message ? ' message=' + sanitizeText(accVal.message, rawDebug) : ''),
            { accountStatus: accStatus, hasProfile: Boolean(accVal && accVal.profile) });
          if (accStatus !== 'authenticated') {
            postLoginVerified = false;
            logLine('PrismLogin', '[告警] 扫码已返回 confirmed，但紧随其后的 getAccountInfo 状态为 "' + accStatus +
              '"（电视端会显示凭证失效/未登录！请核查返回的 variables 键名或 CookieJar 域名是否匹配网关）', { level: 'WARN' });
          }
        } else {
          postLoginVerified = false;
          const safeAccErr = sanitizeText(accRes.error, rawDebug);
          logLine('PrismLogin', 'getAccountInfo 抛错：' + safeAccErr, { level: 'WARN', error: safeAccErr });
        }
      }

      if (verify) {
        for (const feedSpec of [
          { enabled: meta.userPlaylists, method: 'getUserPlaylists' },
          { enabled: meta.dailyRecommend, method: 'getDailyRecommendations' },
          { enabled: meta.personalRadar, method: 'getPersonalRadar' },
        ]) {
          if (!feedSpec.enabled) continue;
          const feedRes = await runner.call(feedSpec.method, [1], variables);
          if (feedRes.ok) {
            const count = feedRes.value && Array.isArray(feedRes.value.data) ? feedRes.value.data.length : 0;
            accountFeeds[feedSpec.method] = { ok: true, count };
            logLine('PrismLogin', '登录后验证 ' + feedSpec.method + '(1) -> 成功 (' + count + ' 条)');
          } else {
            accountFeeds[feedSpec.method] = { ok: false, error: sanitizeText(feedRes.error, rawDebug) };
            logLine('PrismLogin', '[告警] 登录后验证 ' + feedSpec.method + '(1) 抛错：' + sanitizeText(feedRes.error, rawDebug), { level: 'WARN' });
          }
        }
      }

      return {
        outcome: 'confirmed',
        postLoginVerified,
        pollIndex,
        returnedKeys,
        variables,
        accountInfo,
        accountFeeds,
        events,
      };
    }

    if (state === 'expired') {
      logLine('PrismLogin', '二维码失效：' + (safeMessage || '请重新获取二维码后扫码登录'), { level: 'WARN' });
      return { outcome: 'expired', pollIndex, message: rawMessage, events, variables };
    }

    if (state === 'failed') {
      logLine('PrismLogin', '扫码登录失败（state=failed）：raw=' + safeMessage +
        (truncated ? ' | UI=' + uiMessage : ''), { level: 'WARN' });
      return { outcome: 'failed', pollIndex, message: rawMessage, events, variables };
    }

    logLine('PrismLogin', '登录状态未知：state=' + JSON.stringify(state) + ' message=' + safeMessage, { level: 'WARN' });
    return { outcome: 'unknown_state', pollIndex, state, message: rawMessage, events, variables };
  }

  logLine('PrismLogin', '已达到最大轮询次数（' + maxPolls + '），停止轮询', { level: 'WARN' });
  return { outcome: 'max_polls_reached', pollIndex, events, variables };
}

function probe(url, headers) {
  return new Promise(function (resolve) {
    let target;
    try { target = new URL(url); } catch (_) { resolve('invalid URL'); return; }
    const lib = target.protocol === 'https:' ? https : http;
    const req = lib.request(target, { method: 'GET', headers: Object.assign({ Range: 'bytes=0-4095' }, headers || {}) }, function (res) {
      const status = res.statusCode || 0;
      const type = res.headers['content-type'] || '';
      res.destroy();
      resolve(status + (type ? ' · ' + type : ''));
    });
    req.on('error', function (error) { resolve('error: ' + error.message); });
    req.setTimeout(10000, function () { req.destroy(); resolve('timeout'); });
    req.end();
  });
}

function parseCliArgs(argv) {
  const positional = [];
  let command = '';
  const flags = {
    login: false,
    method: null,
    qrOut: '',
    query: '',
    json: false,
    chrome66: true,
    intervalMs: 2000,
    maxPolls: 0,
    verify: true,
    debugMode: process.env.PRISM_DEBUG === 'raw' ? 'raw' : (process.env.PRISM_DEBUG ? 'masked' : 'off'),
    traceOut: '',
  };

  let idx = 0;
  if (argv[0] === 'check' || argv[0] === 'doctor') {
    command = argv[0];
    idx = 1;
  }

  for (let i = idx; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--login') flags.login = true;
    else if (arg === '--json') flags.json = true;
    else if (arg === '--chrome66') flags.chrome66 = true;
    else if (arg === '--no-chrome66') flags.chrome66 = false;
    else if (arg === '--debug') flags.debugMode = 'masked';
    else if (arg === '--raw-debug') flags.debugMode = 'raw';
    else if (arg === '--no-verify') flags.verify = false;
    else if (arg === '--query' && i + 1 < argv.length) flags.query = argv[++i];
    else if (arg === '--method' && i + 1 < argv.length) flags.method = argv[++i];
    else if (arg === '--qr-out' && i + 1 < argv.length) flags.qrOut = argv[++i];
    else if (arg === '--interval' && i + 1 < argv.length) flags.intervalMs = Number(argv[++i]) || 2000;
    else if (arg === '--max-polls' && i + 1 < argv.length) flags.maxPolls = Number(argv[++i]) || 0;
    else if (arg === '--out-trace' && i + 1 < argv.length) flags.traceOut = argv[++i];
    else positional.push(arg);
  }
  return { command, positional, flags };
}

function printUsage() {
  console.error('usage:');
  console.error('  node tools/plugin-runtime/run-plugin.js check <plugin.js> [--json]');
  console.error('  node tools/plugin-runtime/run-plugin.js doctor <plugin.js> [--query <关键词>] [--json] [--debug] [--out-trace <json>]');
  console.error('  node tools/plugin-runtime/run-plugin.js <plugin.js> [query] [page]');
  console.error('  node tools/plugin-runtime/run-plugin.js <plugin.js> --login [--method <key>] [--qr-out <path>] [--interval <ms>] [--max-polls <n>] [--debug|--raw-debug] [--out-trace <json>] [--no-verify]');
  console.error('  PRISM_VARS=\'{"cookie":"..."}\' PRISM_CALL=getAccountInfo PRISM_ARGS=\'[]\' node tools/plugin-runtime/run-plugin.js <plugin.js>');
}

async function main() {
  const { command, positional, flags } = parseCliArgs(process.argv.slice(2));
  const pluginPath = positional[0] ? path.resolve(positional[0]) : '';
  const query = flags.query || positional[1] || (command === 'doctor' ? '周杰伦' : 'hello');
  const page = Number(positional[2] || 1);
  const variables = process.env.PRISM_VARS ? JSON.parse(process.env.PRISM_VARS) : {};
  const callMethod = process.env.PRISM_CALL || '';
  const callArgs = process.env.PRISM_ARGS ? JSON.parse(process.env.PRISM_ARGS) : [];

  if (!pluginPath || !fs.existsSync(pluginPath)) {
    printUsage();
    process.exit(1);
  }

  const fileLabel = path.basename(pluginPath);
  const source = fs.readFileSync(pluginPath, 'utf8');

  if (command === 'check') {
    const checkResult = checkPluginSource(source);
    if (flags.json) {
      console.log(JSON.stringify(checkResult, null, 2));
    } else {
      console.log(formatCheckReport(fileLabel, checkResult));
    }
    if (!checkResult.ok) process.exitCode = 1;
    return;
  }

  const traceEntries = [];
  const makeRunner = function (src, extraOpts) {
    return createHostRunner(src, Object.assign({
      chrome66: flags.chrome66,
      debugMode: flags.debugMode,
      onTrace: function (entry) { traceEntries.push(entry); },
    }, extraOpts || {}));
  };

  if (command === 'doctor') {
    const doctorResult = await runPluginDoctor(source, {
      query,
      variables,
      createRunner: makeRunner,
      probeFn: probe,
    });
    if (flags.traceOut) {
      const rawDebug = flags.debugMode === 'raw';
      const outPath = path.resolve(flags.traceOut);
      fs.mkdirSync(path.dirname(outPath), { recursive: true });
      fs.writeFileSync(outPath, JSON.stringify({
        plugin: fileLabel,
        ok: doctorResult.ok,
        steps: sanitizeDoctorSteps(doctorResult.steps, rawDebug),
        trace: traceEntries,
      }, null, 2));
    }
    if (flags.json) {
      console.log(JSON.stringify(doctorResult, null, 2));
    } else {
      if (!doctorResult.check.ok) {
        console.log(formatCheckReport(fileLabel, doctorResult.check));
      }
      console.log(formatDoctorReport(doctorResult));
    }
    if (!doctorResult.ok) process.exitCode = 1;
    return;
  }

  // Pre-flight Chrome 66 static check warning during interactive --login so subtle syntax/API traps surface upfront
  if (flags.login && flags.chrome66) {
    const preCheck = checkPluginSource(source);
    if (!preCheck.ok) {
      console.error(formatCheckReport(fileLabel, preCheck));
      console.error('[PrismLogin] 提示：检测到 Chrome 66 兼容风险（已启用 Chrome 66 严格沙箱继续模拟，可用 --no-chrome66 临时跳过）');
    }
  }

  const runner = makeRunner(source);
  const desc = await runner.call('describe', [], variables);
  if (!desc.ok) throw new Error(String(desc.error || 'describe 失败'));
  const meta = desc.value;
  console.log(meta.platform + ' ' + (meta.version || '') + ' — ' + (meta.description || ''));

  const writeTraceIfNeeded = function (summary) {
    if (!flags.traceOut) return;
    const outPath = path.resolve(flags.traceOut);
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, JSON.stringify({
      platform: meta.platform,
      version: meta.version || '',
      summary,
      cookieJar: runner.jar.summary(),
      trace: traceEntries,
    }, null, 2));
    console.log('[PrismLogin] 诊断轨迹已保存：' + outPath);
  };

  const rawDebug = flags.debugMode === 'raw';

  if (flags.login || callMethod === 'login') {
    const loginResult = await runLoginDiagnostics(runner, meta, variables, {
      methodKey: flags.method,
      qrOut: flags.qrOut,
      intervalMs: flags.intervalMs,
      maxPolls: flags.maxPolls,
      verify: flags.verify,
      debugMode: flags.debugMode,
    });
    const cookieWarnings = traceEntries
      .filter(function (e) { return Boolean(e.cookieWarning); })
      .map(function (e) { return e.method + ' ' + e.url + ' -> ' + e.cookieWarning; });
    if (cookieWarnings.length > 0) {
      console.log('[PrismLogin] 捕获到 ' + cookieWarnings.length + ' 条宿主 Cookie 差异提醒：');
      cookieWarnings.slice(0, 8).forEach(function (w) { console.log('  ! ' + w); });
    }
    writeTraceIfNeeded(Object.assign({
      outcome: loginResult.outcome,
      postLoginVerified: loginResult.postLoginVerified !== false,
      pollIndex: loginResult.pollIndex || 0,
      returnedKeys: loginResult.returnedKeys || [],
      variables: sanitizeVariablesSummary(loginResult.variables),
      accountInfoStatus: loginResult.accountInfo && loginResult.accountInfo.ok && loginResult.accountInfo.value
        ? loginResult.accountInfo.value.status
        : null,
      accountInfo: sanitizeAccountInfo(loginResult.accountInfo, rawDebug),
      accountFeeds: loginResult.accountFeeds || {},
      cookieWarnings,
      events: loginResult.events,
    }, loginResult.error ? { error: sanitizeText(loginResult.error, rawDebug) } : {}));
    if (loginResult.outcome !== 'confirmed' || (flags.verify && loginResult.postLoginVerified === false)) {
      process.exitCode = 1;
    }
    return;
  }

  if (callMethod) {
    const result = await runner.call(callMethod, callArgs, variables);
    console.log(JSON.stringify(result, null, 2));
    const traceSummary = {
      callMethod,
      ok: result.ok,
      error: result.error ? sanitizeText(result.error, rawDebug) : null,
    };
    if (callMethod === 'getAccountInfo') {
      traceSummary.accountInfo = sanitizeAccountInfo(result, rawDebug);
    }
    writeTraceIfNeeded(traceSummary);
    if (!result.ok) process.exitCode = 1;
    return;
  }

  const search = await runner.call('search', [query, page, 'music'], variables);
  if (!search.ok) {
    writeTraceIfNeeded({
      query: sanitizeText(query, rawDebug),
      page,
      ok: false,
      error: search.error ? sanitizeText(search.error, rawDebug) : null,
    });
    throw new Error(String(search.error));
  }
  const songs = (search.value && search.value.data) || [];
  console.log('search "' + query + '" page ' + page + ': ' + songs.length + ' 条, isEnd=' + search.value.isEnd);
  for (const song of songs.slice(0, 3)) {
    console.log('- ' + song.title + ' / ' + song.artist + ' · ' + (song.duration || 0) + 's');
    const sourceRes = await runner.call('getMediaSource', [song, 'standard'], variables);
    if (!sourceRes.ok) { console.log('  media: 失败 — ' + sourceRes.error); continue; }
    const url = sourceRes.value && sourceRes.value.url;
    console.log('  media: ' + url);
    console.log('  probe: ' + await probe(url, sourceRes.value.headers));
    if (meta.lyric) {
      const lyric = await runner.call('getLyric', [song], variables);
      const val = lyric.ok && lyric.value ? lyric.value : null;
      const lines = val && Array.isArray(val.lines) ? val.lines : null;
      const text = val && typeof val.rawLrc === 'string' ? val.rawLrc : '';
      if (lines && lines.length > 0) {
        const firstOrig = lines[0] && lines[0].original;
        const sample = typeof firstOrig === 'string'
          ? firstOrig
          : (Array.isArray(firstOrig) ? firstOrig.map(function (s) { return s && s.text ? s.text : ''; }).join('') : '');
        console.log('  lyric: lines=' + lines.length + (text ? ' (with rawLrc)' : ' (lines-only)') + (sample ? ' · ' + sample : ''));
      } else {
        console.log('  lyric: ' + (text ? text.split('\n').slice(0, 2).join(' / ') : '无'));
      }
    }
  }
  writeTraceIfNeeded({ query: sanitizeText(query, rawDebug), page, count: songs.length });
}

if (require.main === module) {
  main().catch(function (error) {
    console.error('failed: ' + (error && error.message ? error.message : error));
    process.exitCode = 1;
  });
}

module.exports = {
  PluginCookies,
  createHostRunner,
  runLoginDiagnostics,
  checkPluginSource,
  runPluginDoctor,
  formatCheckReport,
  formatDoctorReport,
  loginReason,
  maskCookieHeader,
  sanitizeHeaders,
  sanitizeText,
  sanitizeAccountInfo,
  sanitizeDoctorSteps,
  parseCliArgs,
};
