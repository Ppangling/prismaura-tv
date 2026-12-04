#!/usr/bin/env node
/* Runs one plugin against the real network with the same runtime and host-bridge
   semantics the Android TV app ships (PluginService.kt + PluginSettings.kt).
   Usage:
     node tools/plugin-runtime/run-plugin.js <plugin.js> [query] [page]
     node tools/plugin-runtime/run-plugin.js <plugin.js> --login [--method <key>] [--debug]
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

const REPO_ROOT = path.resolve(__dirname, '../..');
const RUNTIME_ASSET_PATH = path.join(REPO_ROOT, 'app/src/main/assets/plugin-runtime.js');
const MAX_BODY_BYTES = 4 * 1024 * 1024;
const MAX_REDIRECTS = 20;
const SESSION_COOKIE_EXPIRES_AT = 253402300799999; // Matches OkHttp Cookie.MAX_DATE
const CREDENTIAL_KEY_RE = /(password|passwd|cookie|token|secret|sessdata|session|authst|keyst|musickey|api_key|apikey|cardkey)|((^|[_-])ck($|[_-]))|Ck$/i;

function readAppVersion() {
  try {
    const props = fs.readFileSync(path.join(REPO_ROOT, 'gradle.properties'), 'utf8');
    const match = props.match(/^\s*appVersionName\s*=\s*(.+)\s*$/m);
    if (match && match[1]) return match[1].trim();
  } catch (_) {}
  return '0.1.0';
}

function loginReason(why) {
  const text = String(why || '');
  return text.length <= 60 ? text : text.slice(0, 60) + '…';
}

function maskTokenValue(value) {
  const s = String(value == null ? '' : value);
  if (!s) return '';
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
      out[key] = val;
    }
  }
  return out;
}

function sanitizeText(text, rawDebug) {
  const s = String(text == null ? '' : text);
  if (rawDebug) return s;
  return s.replace(
    /((?:[?&]|["']?)(?:sessionid|sessionid_ss|sid_tt|sid_guard|token|access_token|refresh_token|pacmtoken|cookie|msToken|kugouCookie|miguToken|secret|authorization|ticket)["']?\s*[:=]\s*["']?)([^"',&#\s}]{6,})(["']?)/gi,
    function (_, pre, val, post) { return pre + maskTokenValue(val) + post; }
  );
}

function sanitizeVariablesSummary(vars) {
  const summary = {};
  for (const key of Object.keys(vars || {})) {
    const val = String(vars[key] == null ? '' : vars[key]);
    summary[key] = CREDENTIAL_KEY_RE.test(key)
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

  parseSetCookie(requestUrl, rawHeader) {
    const target = new URL(requestUrl);
    const parts = String(rawHeader || '').split(';').map(function (s) { return s.trim(); }).filter(Boolean);
    if (!parts.length) return null;
    const eq = parts[0].indexOf('=');
    if (eq <= 0) return null;
    const name = parts[0].slice(0, eq).trim();
    const value = parts[0].slice(eq + 1).trim();
    if (!name) return null;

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
          return null;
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

    return { name, value, domain, path: cookiePath, expiresAt, hostOnly, secure, httpOnly };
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
          'cookie=' + detail.cookieSource, 'set-cookie=' + JSON.stringify(detail.setCookieNames));
      } else if (type === 'HTTP_DONE') {
        console.error('[HTTP ' + detail.method + ' ' + detail.status + ']',
          detail.url,
          'cookie=' + detail.cookieSource,
          'set-cookie=' + JSON.stringify(detail.setCookieNames));
        console.error('  reqHeaders:', JSON.stringify(detail.reqHeaders));
        if (detail.bodyPreview) {
          console.error('  resBody:', detail.bodyPreview);
        }
      } else if (type === 'HTTP_ERR') {
        console.error('[HTTP ERR ' + detail.method + ']', detail.url, detail.error);
      } else if (type === 'COOKIE_API') {
        console.error('[COOKIE ' + detail.action + ']', detail.url || '', detail.ok ? 'ok' : detail.error);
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
          const probe = jar.parseSetCookie(input.url, 'prism_probe=1; Domain=' + domain);
          if (!probe) throw new Error('Cookie 域名无效');
          hostOnly = false;
          cleanDomain = probe.domain;
        }
        let expiresAt = SESSION_COOKIE_EXPIRES_AT;
        if (item.expires) {
          const parsedDate = Date.parse(String(item.expires));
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
      recordTrace('COOKIE_API', { action, url: input.url || '', ok: true });
      return JSON.stringify({ ok: true, value });
    } catch (error) {
      const msg = error && error.message ? error.message : 'Cookie 操作失败';
      recordTrace('COOKIE_API', { action, ok: false, error: msg });
      return JSON.stringify({ ok: false, error: msg });
    }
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
    } catch (e) {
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
        if (lower === 'cookie') continue;
        if (hop > 0 && (lower === 'content-length' || lower === 'content-type') && (method === 'GET' || method === 'HEAD')) {
          continue;
        }
        if (hop > 0 && !sameOrigin && lower === 'authorization') continue;
        reqHeaders[key] = baseHeaders[key];
      }

      /* Match OkHttp String.toRequestBody(headers.optString("Content-Type").toMediaTypeOrNull()) in PluginService.kt */
      if (hop === 0 && method !== 'GET' && method !== 'HEAD' && exactContentType && !/charset=/i.test(exactContentType)) {
        reqHeaders['Content-Type'] = exactContentType + '; charset=utf-8';
      }

      /* Match PluginService.kt lines 409-425:
         explicit Cookie is sent exclusively on same-origin and stripped on cross-origin redirects;
         otherwise CookieJar populates domain/path-matching cookies. */
      let cookieSource = 'none';
      if (explicitCookie !== null) {
        if (sameOrigin) {
          reqHeaders.Cookie = explicitCookie;
          cookieSource = 'explicit';
        } else {
          cookieSource = 'stripped-cross-origin';
        }
      } else {
        const jarList = jar.loadForRequest(currentUrlStr);
        if (jarList.length) {
          reqHeaders.Cookie = jarList.map(function (c) { return c.name + '=' + c.value; }).join('; ');
          cookieSource = 'jar(' + jarList.map(function (c) { return c.name; }).join(',') + ')';
        }
      }

      const hasAcceptEncoding = Object.keys(reqHeaders).some(function (k) { return k.toLowerCase() === 'accept-encoding'; });
      if (!hasAcceptEncoding) reqHeaders['Accept-Encoding'] = 'gzip';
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
          if (setCookieList.length) {
            const parsedCookies = setCookieList.map(function (line) {
              return jar.parseSetCookie(currentUrlStr, line);
            }).filter(Boolean);
            jar.saveFromResponse(currentUrlStr, parsedCookies);
          }

          const setCookieNames = setCookieList.map(function (line) {
            return String(line).split('=')[0].trim();
          }).filter(Boolean);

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
            });
            sendHop(nextUrl, nextMethod, hop + 1);
            return;
          }

          const rawBuf = Buffer.concat(chunks);
          const decoded = decodeBuffer(rawBuf, String(res.headers['content-encoding'] || '').toLowerCase());
          const binary = spec.responseType === 'arraybuffer';
          const responseHeaders = {};
          for (const hk of Object.keys(res.headers)) {
            const lk = hk.toLowerCase();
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
        recordTrace('HTTP_ERR', { hop, method, url: sanitizeText(currentUrlStr, rawDebug), error: msg });
        finish({ ok: false, error: msg });
      });
      if (method !== 'GET' && method !== 'HEAD' && bodyBytes > 0) {
        client.write(bodyText, 'utf8');
      }
      client.end();
    }

    sendHop(spec.url, initialMethod, 0);
  }

  function createSandbox() {
    const ctx = {
      console,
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
    return ctx;
  }

  /* Mirrors PluginService.kt:
     - Every call runs PrismEngine.load(source, variables, appVersion) to enforce statelessness.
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
      return Promise.resolve({ ok: false, error: String(error && error.message || error) });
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
  const result = { qrText, qrImagePath: '', qrTextPath: '' };
  if (qrBase64) {
    const clean = qrBase64.replace(/^data:image\/[^;]+;base64,/i, '');
    const buf = Buffer.from(clean, 'base64');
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

/* Reproduces PluginSettings.kt PluginLoginQr + onApplied + refreshAccountInfo end-to-end. */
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
    logLine('PrismLogin', '获取二维码失败：' + why + ' | UI截断=' + loginReason(why), { level: 'WARN', rawError: why });
    return { outcome: 'session_failed', error: why, events, variables };
  }

  const opened = sessionRes.value;
  let sessionKey = typeof opened.session === 'string' ? opened.session : '';
  if (!sessionKey.trim()) {
    logLine('PrismLogin', '该音源没有返回登录会话标识（session 为空）', { level: 'WARN' });
    return { outcome: 'invalid_session', error: '缺少 session', events, variables };
  }

  const qrArtifact = saveQrArtifact(opened, platformSlug, options.qrOut);
  if (!qrArtifact.qrImagePath && !qrArtifact.qrText) {
    logLine('PrismLogin', '该音源没有返回可用的二维码（qrText 与 qrImageBase64 均为空）', { level: 'WARN' });
    return { outcome: 'invalid_qr', error: '缺少二维码内容', events, variables };
  }

  if (qrArtifact.qrImagePath) {
    logLine('PrismLogin', '二维码图片已保存：' + qrArtifact.qrImagePath);
  } else {
    logLine('PrismLogin', '二维码原文（qrText）：' + qrArtifact.qrText + '（已写入 ' + qrArtifact.qrTextPath + '）');
  }
  if (opened.hint) {
    logLine('PrismLogin', '提示：' + opened.hint);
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
      logLine('PrismLogin', '轮询 #' + pollIndex + ' 调用抛错：raw=' + sanitizeText(failure, rawDebug) +
        ' | UI=' + loginReason(failure), { level: 'WARN', pollIndex, rawError: sanitizeText(failure, rawDebug) });
      return { outcome: 'poll_threw', pollIndex, error: failure, events, variables };
    }

    const stateObj = (poll.value && typeof poll.value === 'object') ? poll.value : {};
    const state = typeof stateObj.state === 'string' ? stateObj.state : '';
    const rawMessage = typeof stateObj.message === 'string' ? stateObj.message : '';
    const uiMessage = loginReason(rawMessage);
    const truncated = rawMessage.length > 60;

    if (state !== 'confirmed' && typeof stateObj.session === 'string' && stateObj.session.trim() && stateObj.session !== sessionKey) {
      sessionKey = stateObj.session;
      const rotatedQr = saveQrArtifact(stateObj, platformSlug, options.qrOut);
      expiresAt = resolveDeadline(stateObj);
      logLine('PrismLogin', '插件轮换二维码，继续轮询' +
        (rotatedQr.qrImagePath ? '（新图片：' + rotatedQr.qrImagePath + '）' : (rotatedQr.qrText ? '（新原文：' + rotatedQr.qrText + '）' : '')));
    }

    logLine('PrismLogin', '轮询 #' + pollIndex + ' state=' + (state || '<empty>') +
      (rawMessage ? ' message=' + sanitizeText(rawMessage, rawDebug) : '') +
      (truncated ? ' [TV截断: ' + uiMessage + ']' : ''),
      { pollIndex, state, rawMessage: sanitizeText(rawMessage, rawDebug), uiMessage });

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
      logLine('PrismLogin', '登录成功，写入配置键：' + JSON.stringify(returnedKeys) +
        '（合并后 variables 键：' + JSON.stringify(Object.keys(variables)) + '）',
        { returnedKeys, mergedVariables: sanitizeVariablesSummary(variables) });

      let accountInfo = null;
      if (verify && meta.accountInfo) {
        logLine('PrismLogin', '按 TV 宿主顺序调用 getAccountInfo，传入最新合并配置键：' + JSON.stringify(Object.keys(variables)));
        const accRes = await runner.call('getAccountInfo', [], variables);
        accountInfo = accRes;
        if (accRes.ok) {
          logLine('PrismLogin', 'getAccountInfo 返回：' + sanitizeText(JSON.stringify(accRes.value), rawDebug), { accountInfo: accRes.value });
        } else {
          logLine('PrismLogin', 'getAccountInfo 失败：' + sanitizeText(accRes.error, rawDebug), { level: 'WARN', error: accRes.error });
        }
      }
      return { outcome: 'confirmed', pollIndex, returnedKeys, variables, accountInfo, events };
    }

    if (state === 'expired') {
      logLine('PrismLogin', '二维码失效：' + (rawMessage || '请重新获取二维码后扫码登录'), { level: 'WARN' });
      return { outcome: 'expired', pollIndex, message: rawMessage, events, variables };
    }

    if (state === 'failed') {
      logLine('PrismLogin', '扫码登录失败（state=failed）：raw=' + sanitizeText(rawMessage, rawDebug) +
        (truncated ? ' | UI=' + uiMessage : ''), { level: 'WARN' });
      return { outcome: 'failed', pollIndex, message: rawMessage, events, variables };
    }

    logLine('PrismLogin', '登录状态未知：state=' + JSON.stringify(state) + ' message=' + sanitizeText(rawMessage, rawDebug), { level: 'WARN' });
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
  const flags = {
    login: false,
    method: null,
    qrOut: '',
    intervalMs: 2000,
    maxPolls: 0,
    verify: true,
    debugMode: process.env.PRISM_DEBUG === 'raw' ? 'raw' : (process.env.PRISM_DEBUG ? 'masked' : 'off'),
    traceOut: '',
  };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--login') flags.login = true;
    else if (arg === '--debug') flags.debugMode = 'masked';
    else if (arg === '--raw-debug') flags.debugMode = 'raw';
    else if (arg === '--no-verify') flags.verify = false;
    else if (arg === '--method' && i + 1 < argv.length) flags.method = argv[++i];
    else if (arg === '--qr-out' && i + 1 < argv.length) flags.qrOut = argv[++i];
    else if (arg === '--interval' && i + 1 < argv.length) flags.intervalMs = Number(argv[++i]) || 2000;
    else if (arg === '--max-polls' && i + 1 < argv.length) flags.maxPolls = Number(argv[++i]) || 0;
    else if (arg === '--out-trace' && i + 1 < argv.length) flags.traceOut = argv[++i];
    else positional.push(arg);
  }
  return { positional, flags };
}

function printUsage() {
  console.error('usage:');
  console.error('  node tools/plugin-runtime/run-plugin.js <plugin.js> [query] [page]');
  console.error('  node tools/plugin-runtime/run-plugin.js <plugin.js> --login [--method <key>] [--qr-out <path>] [--interval <ms>] [--max-polls <n>] [--debug|--raw-debug] [--out-trace <json>] [--no-verify]');
  console.error('  PRISM_VARS=\'{"cookie":"..."}\' PRISM_CALL=getAccountInfo PRISM_ARGS=\'[]\' node tools/plugin-runtime/run-plugin.js <plugin.js>');
}

async function main() {
  const { positional, flags } = parseCliArgs(process.argv.slice(2));
  const pluginPath = positional[0] ? path.resolve(positional[0]) : '';
  const query = positional[1] || 'hello';
  const page = Number(positional[2] || 1);
  const variables = process.env.PRISM_VARS ? JSON.parse(process.env.PRISM_VARS) : {};
  const callMethod = process.env.PRISM_CALL || '';
  const callArgs = process.env.PRISM_ARGS ? JSON.parse(process.env.PRISM_ARGS) : [];

  if (!pluginPath || !fs.existsSync(pluginPath)) {
    printUsage();
    process.exit(1);
  }

  const traceEntries = [];
  const source = fs.readFileSync(pluginPath, 'utf8');
  const runner = createHostRunner(source, {
    debugMode: flags.debugMode,
    onTrace: function (entry) { traceEntries.push(entry); },
  });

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

  if (flags.login || callMethod === 'login') {
    const loginResult = await runLoginDiagnostics(runner, meta, variables, {
      methodKey: flags.method,
      qrOut: flags.qrOut,
      intervalMs: flags.intervalMs,
      maxPolls: flags.maxPolls,
      verify: flags.verify,
      debugMode: flags.debugMode,
    });
    writeTraceIfNeeded({
      outcome: loginResult.outcome,
      pollIndex: loginResult.pollIndex || 0,
      returnedKeys: loginResult.returnedKeys || [],
      variables: sanitizeVariablesSummary(loginResult.variables),
      accountInfo: loginResult.accountInfo || null,
      events: loginResult.events,
    });
    if (loginResult.outcome !== 'confirmed') {
      process.exitCode = 1;
    }
    return;
  }

  if (callMethod) {
    const result = await runner.call(callMethod, callArgs, variables);
    console.log(JSON.stringify(result, null, 2));
    writeTraceIfNeeded({ callMethod, ok: result.ok, error: result.error || null });
    if (!result.ok) process.exitCode = 1;
    return;
  }

  const search = await runner.call('search', [query, page, 'music'], variables);
  if (!search.ok) throw new Error(String(search.error));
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
      const text = lyric.ok && lyric.value ? lyric.value.rawLrc || '' : '';
      console.log('  lyric: ' + (text ? text.split('\n').slice(0, 2).join(' / ') : '无'));
    }
  }
  writeTraceIfNeeded({ query, page, count: songs.length });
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
  loginReason,
  maskCookieHeader,
  sanitizeHeaders,
  sanitizeText,
  parseCliArgs,
};
