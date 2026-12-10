'use strict';

const http = require('node:http');
const https = require('node:https');
const zlib = require('node:zlib');
const { PluginCookies, mergePluginCookieHeader } = require('./cookies.js');
const { sanitizeHeaders, sanitizeText } = require('./sanitize.js');

const MAX_BODY_BYTES = 4 * 1024 * 1024;
const MAX_REDIRECTS = 20;
const ALLOWED_HTTP_METHODS = new Set(['GET', 'HEAD', 'POST', 'PUT', 'PATCH', 'DELETE']);
const FORBIDDEN_TRANSPORT_HEADERS = new Set([
  'cookie', 'connection', 'keep-alive', 'proxy-connection',
  'transfer-encoding', 'upgrade', 'content-length',
]);

function decodeBuffer(buffer, encoding) {
  if (!buffer || buffer.length === 0) return buffer;
  try {
    if (encoding === 'gzip' || encoding === 'x-gzip') return zlib.gunzipSync(buffer);
    if (encoding === 'deflate') {
      try { return zlib.inflateSync(buffer); } catch (_) { return zlib.inflateRawSync(buffer); }
    }
    if (encoding === 'br') return zlib.brotliDecompressSync(buffer);
  } catch (_) { /* keep raw bytes */ }
  return buffer;
}

function normalizeAcceptEncoding(rawAcceptEncoding, hasRange) {
  if (rawAcceptEncoding == null || String(rawAcceptEncoding).trim() === '') {
    return hasRange ? null : 'gzip';
  }
  let identityAllowed = false;
  let deflateAllowed = false;
  let otherCompressed = false;
  for (const entry of String(rawAcceptEncoding).trim().split(',')) {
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
  if (identityAllowed && !deflateAllowed && !otherCompressed) return 'identity';
  if (!hasRange && deflateAllowed && !otherCompressed) return 'deflate';
  return hasRange ? null : 'gzip';
}

function buildHopHeaders(params) {
  const { baseHeaders, exactContentType, explicitCookie, target, originUrl, method, hop, bodyBytes, jar } = params;
  const currentUrlStr = target.toString();
  const sameOrigin =
    target.protocol === originUrl.protocol &&
    target.hostname === originUrl.hostname &&
    target.port === originUrl.port;

  const reqHeaders = {};
  for (const key of Object.keys(baseHeaders)) {
    const lower = key.toLowerCase();
    if (key.startsWith(':') || FORBIDDEN_TRANSPORT_HEADERS.has(lower)) continue;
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
    if (hop > 0 && lower === 'content-type' && (method === 'GET' || method === 'HEAD')) continue;
    if (hop > 0 && !sameOrigin && lower === 'authorization') continue;
    reqHeaders[key] = baseHeaders[key];
  }

  /* Match OkHttp String.toRequestBody(headers.optString("Content-Type").toMediaTypeOrNull()) in PluginHttpBridge.kt */
  if (hop === 0 && method !== 'GET' && method !== 'HEAD' && exactContentType && !/charset=/i.test(exactContentType)) {
    reqHeaders['Content-Type'] = exactContentType + '; charset=utf-8';
  }

  /* Same-origin merges CookieJar + explicit headers.Cookie; cross-origin redirects strip explicit Cookie. */
  let cookieSource = 'none';
  let cookieWarning = '';
  const matchingJarCookies = jar.loadForRequest(currentUrlStr);
  if (explicitCookie !== null) {
    if (sameOrigin) {
      reqHeaders.Cookie = mergePluginCookieHeader(matchingJarCookies, explicitCookie);
      cookieSource = matchingJarCookies.length > 0
        ? 'merged(jar:' + matchingJarCookies.map((c) => c.name).join(',') + '+explicit)'
        : 'explicit';
    } else {
      cookieSource = 'stripped-cross-origin';
      cookieWarning = '跨域重定向已剥离显式 headers.Cookie（对齐 PluginService.kt）';
    }
  } else if (matchingJarCookies.length) {
    reqHeaders.Cookie = matchingJarCookies.map((c) => c.name + '=' + c.value).join('; ');
    cookieSource = 'jar(' + matchingJarCookies.map((c) => c.name).join(',') + ')';
  }

  const aeKey = Object.keys(reqHeaders).find((k) => k.toLowerCase() === 'accept-encoding');
  const hasRange = Object.keys(reqHeaders).some((k) => k.toLowerCase() === 'range');
  const rawAe = aeKey ? reqHeaders[aeKey] : null;
  if (aeKey) delete reqHeaders[aeKey];
  const normalizedAe = normalizeAcceptEncoding(rawAe, hasRange);
  if (normalizedAe) reqHeaders['Accept-Encoding'] = normalizedAe;

  if (!Object.keys(reqHeaders).some((k) => k.toLowerCase() === 'user-agent')) {
    reqHeaders['User-Agent'] = 'okhttp/4.12.0';
  }
  if (method !== 'GET' && method !== 'HEAD') {
    reqHeaders['Content-Length'] = bodyBytes;
  }

  return { reqHeaders, cookieSource, cookieWarning };
}

function collectResponseHeaders(rawHeaders, didDecompress) {
  const responseHeaders = {};
  for (const hk of Object.keys(rawHeaders)) {
    const lk = hk.toLowerCase();
    if (didDecompress && (lk === 'content-encoding' || lk === 'content-length')) continue;
    const hv = rawHeaders[hk];
    if (lk === 'set-cookie') {
      responseHeaders[lk] = Array.isArray(hv) ? hv.map(String) : [String(hv)];
    } else if (Array.isArray(hv)) {
      responseHeaders[lk] = hv.join(', ');
    } else if (hv !== undefined) {
      responseHeaders[lk] = String(hv);
    }
  }
  return responseHeaders;
}

function createHttpBridge(options = {}) {
  const jar = options.jar || new PluginCookies();
  const rawDebug = Boolean(options.rawDebug);
  const recordTrace = typeof options.recordTrace === 'function' ? options.recordTrace : function () {};
  const inFlightRequests = new Map();
  let nextInternalId = 1;

  function abort(netId) {
    const entry = inFlightRequests.get(netId);
    if (!entry) return false;
    inFlightRequests.delete(netId);
    entry.abort();
    return true;
  }

  function abortAll() {
    const entries = Array.from(inFlightRequests.values());
    inFlightRequests.clear();
    for (const entry of entries) {
      try { entry.abort(); } catch (_) {}
    }
  }

  function handleRequest(netId, rawSpec, onComplete) {
    let spec;
    try {
      spec = typeof rawSpec === 'string' ? JSON.parse(rawSpec) : rawSpec;
      if (!spec || typeof spec !== 'object') throw new Error('无效的请求配置');
    } catch (e) {
      onComplete(netId, { ok: false, error: (e && e.message) || '无效的请求配置' });
      return;
    }

    const initialMethod = String(spec.method || 'get').toUpperCase();
    if (!ALLOWED_HTTP_METHODS.has(initialMethod)) {
      onComplete(netId, { ok: false, error: '不支持的 HTTP 方法' });
      return;
    }

    let originUrl;
    try { originUrl = new URL(spec.url); } catch (_) {
      onComplete(netId, { ok: false, error: '无效的 URL: ' + spec.url });
      return;
    }
    if (originUrl.protocol !== 'http:' && originUrl.protocol !== 'https:') {
      onComplete(netId, { ok: false, error: '不支持的 URL 协议: ' + originUrl.protocol });
      return;
    }

    const baseHeaders = {};
    let explicitCookie = null;
    let exactContentType = '';
    for (const key of Object.keys(spec.headers || {})) {
      const value = spec.headers[key];
      if (typeof value === 'string' || typeof value === 'number') {
        baseHeaders[key] = String(value);
        if (key.toLowerCase() === 'cookie') explicitCookie = String(value);
        if (key === 'Content-Type') exactContentType = String(value);
      }
    }

    const bodyText = spec.body == null ? '' : String(spec.body);
    const bodyBytes = Buffer.byteLength(bodyText, 'utf8');
    if (bodyBytes > MAX_BODY_BYTES) {
      onComplete(netId, { ok: false, error: '请求体过大' });
      return;
    }

    const followRedirects = spec.followRedirects !== false;
    const rawTimeout = Number(spec.timeout);
    const timeoutMs = Math.min(Math.max(Number.isFinite(rawTimeout) && rawTimeout > 0 ? rawTimeout : 15000, 1000), 30000);

    let settled = false;
    let aborted = false;
    let activeClient = null;
    let activeRes = null;
    let activeHop = 0;
    let activeMethod = initialMethod;
    let activeUrl = originUrl.toString();
    let deadlineTimer = null;

    function destroyActive() {
      const r = activeRes;
      const c = activeClient;
      activeRes = null;
      activeClient = null;
      if (r) { try { r.destroy(); } catch (_) {} }
      if (c) { try { c.destroy(); } catch (_) {} }
    }

    function finish(payload) {
      if (settled) return;
      settled = true;
      if (deadlineTimer) { clearTimeout(deadlineTimer); deadlineTimer = null; }
      inFlightRequests.delete(netId);
      if (!aborted) onComplete(netId, payload);
    }

    function failHop(hop, method, urlStr, msg) {
      if (settled || aborted) return;
      recordTrace('HTTP_ERR', { hop, method, url: sanitizeText(urlStr, rawDebug), error: sanitizeText(msg, rawDebug) });
      finish({ ok: false, error: msg });
      destroyActive();
    }

    inFlightRequests.set(netId, {
      abort: function () {
        aborted = true;
        settled = true;
        if (deadlineTimer) { clearTimeout(deadlineTimer); deadlineTimer = null; }
        destroyActive();
      },
    });

    /* Single total wall-clock call deadline matching OkHttp call.timeout() in PluginHttpBridge.kt:170-171.
       Governs all redirects and slow streaming body chunks without resetting on per-chunk activity. */
    deadlineTimer = setTimeout(function () {
      failHop(activeHop, activeMethod, activeUrl, '请求超时');
    }, timeoutMs);

    function sendHop(currentUrlStr, method, hop) {
      if (settled || aborted) return;
      let target;
      try { target = new URL(currentUrlStr); } catch (_) {
        failHop(hop, method, currentUrlStr, '无效的重定向 URL: ' + currentUrlStr);
        return;
      }
      if (target.protocol !== 'http:' && target.protocol !== 'https:') {
        failHop(hop, method, currentUrlStr, '不支持的 URL 协议: ' + target.protocol);
        return;
      }

      activeHop = hop;
      activeMethod = method;
      activeUrl = currentUrlStr;

      const lib = target.protocol === 'https:' ? https : http;
      const built = buildHopHeaders({
        baseHeaders, exactContentType, explicitCookie, target, originUrl, method, hop, bodyBytes, jar,
      });
      const reqHeaders = built.reqHeaders;
      const cookieSource = built.cookieSource;
      let cookieWarning = built.cookieWarning;

      const client = lib.request(target, { method, headers: reqHeaders }, function (res) {
        if (settled || aborted) { try { res.destroy(); } catch (_) {} return; }
        activeRes = res;

        const declaredLength = Number(res.headers['content-length']);
        if (Number.isFinite(declaredLength) && declaredLength > MAX_BODY_BYTES) {
          failHop(hop, method, currentUrlStr, '响应过大');
          return;
        }

        const chunks = [];
        let totalBytes = 0;
        let overflowed = false;
        let ended = false;

        res.on('data', function (chunk) {
          if (settled || aborted || overflowed) return;
          totalBytes += chunk.length;
          if (totalBytes > MAX_BODY_BYTES) {
            overflowed = true;
            failHop(hop, method, currentUrlStr, '响应过大');
            return;
          }
          chunks.push(chunk);
        });

        res.on('error', function (error) {
          if (!overflowed) failHop(hop, method, currentUrlStr, (error && error.message) || '网络请求失败');
        });

        res.on('close', function () {
          if (!ended && !overflowed) failHop(hop, method, currentUrlStr, '响应连接提前关闭');
        });

        res.on('end', function () {
          ended = true;
          if (overflowed || settled || aborted) return;
          activeRes = null;
          activeClient = null;

          const status = res.statusCode || 0;
          const rawSetCookies = res.headers['set-cookie'];
          const setCookieList = !rawSetCookies ? [] : (Array.isArray(rawSetCookies) ? rawSetCookies : [String(rawSetCookies)]);
          const setCookieDetails = setCookieList.map((line) => jar.parseSetCookieDetailed(currentUrlStr, line));
          if (setCookieDetails.length) {
            jar.saveFromResponse(currentUrlStr, setCookieDetails.map((d) => d.cookie).filter(Boolean));
          }

          const setCookieNames = setCookieDetails.map((d) => d.name).filter(Boolean);
          const setCookieOutcomes = setCookieDetails.map((d) => (d.name || '<invalid>') + ':' + d.outcome + (d.reason ? '(' + d.reason + ')' : ''));
          const rejectedCookies = setCookieDetails.filter((d) => d.outcome === 'rejected');
          if (rejectedCookies.length > 0 && !cookieWarning) {
            cookieWarning = '部分 Set-Cookie 被宿主规则丢弃：' + rejectedCookies.map((d) => (d.name || '<invalid>') + ' [' + d.reason + ']').join(', ');
          }

          const location = res.headers.location;
          if (followRedirects && [301, 302, 303, 307, 308].includes(status) && location && hop < MAX_REDIRECTS) {
            let nextUrl;
            try { nextUrl = new URL(location, currentUrlStr).toString(); } catch (_) {
              failHop(hop, method, currentUrlStr, '无效的重定向地址: ' + location);
              return;
            }
            const nextMethod = status === 303 || ((status === 301 || status === 302) && method !== 'HEAD') ? 'GET' : method;
            recordTrace('HTTP_REDIRECT', {
              hop, method, url: sanitizeText(currentUrlStr, rawDebug), status,
              location: sanitizeText(nextUrl, rawDebug), cookieSource, setCookieNames, setCookieOutcomes,
              cookieWarning: cookieWarning ? sanitizeText(cookieWarning, rawDebug) : undefined,
            });
            sendHop(nextUrl, nextMethod, hop + 1);
            return;
          }

          const rawBuf = Buffer.concat(chunks);
          const rawEncoding = String(res.headers['content-encoding'] || '').trim().toLowerCase();
          const mayHaveBody = method !== 'HEAD' && !(status >= 100 && status < 200) && status !== 204 && status !== 304;
          const decoded = mayHaveBody ? decodeBuffer(rawBuf, rawEncoding) : rawBuf;
          if (decoded.length > MAX_BODY_BYTES) {
            failHop(hop, method, currentUrlStr, '响应过大');
            return;
          }
          const didDecompress = mayHaveBody && (rawEncoding === 'gzip' || rawEncoding === 'x-gzip' || rawEncoding === 'deflate' || rawEncoding === 'br');
          const binary = spec.responseType === 'arraybuffer';
          const responseHeaders = collectResponseHeaders(res.headers, didDecompress);
          const bodyPreview = binary
            ? '<binary ' + decoded.length + 'B>'
            : sanitizeText(decoded.toString('utf8').slice(0, 400), rawDebug);

          recordTrace('HTTP_DONE', {
            hop, method, url: sanitizeText(currentUrlStr, rawDebug), status, cookieSource,
            reqHeaders: sanitizeHeaders(reqHeaders, rawDebug), setCookieNames, setCookieOutcomes,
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

      activeClient = client;
      client.on('error', function (error) {
        failHop(hop, method, currentUrlStr, (error && error.message) || '网络请求失败');
      });
      if (method !== 'GET' && method !== 'HEAD' && bodyBytes > 0) {
        client.write(bodyText, 'utf8');
      }
      client.end();
    }

    sendHop(originUrl.toString(), initialMethod, 0);
  }

  function request(specOrJson, reqOptions = {}) {
    return new Promise(function (resolve) {
      const id = reqOptions.id != null ? String(reqOptions.id) : 'bridge-' + (nextInternalId++);
      const signal = reqOptions.signal;
      if (signal && signal.aborted) { resolve({ ok: false, error: '请求已取消' }); return; }
      let onAbort = null;
      const cleanup = function () {
        if (signal && onAbort && typeof signal.removeEventListener === 'function') {
          signal.removeEventListener('abort', onAbort);
        }
      };
      if (signal && typeof signal.addEventListener === 'function') {
        onAbort = function () { cleanup(); abort(id); resolve({ ok: false, error: '请求已取消' }); };
        signal.addEventListener('abort', onAbort, { once: true });
      }
      handleRequest(id, specOrJson, function (_netId, payload) {
        cleanup();
        resolve(payload);
      });
    });
  }

  return {
    jar,
    handleRequest,
    request,
    abort,
    abortAll,
    inFlightCount: function () { return inFlightRequests.size; },
  };
}

function probe(url, headers, timeoutMs) {
  return new Promise(function (resolve) {
    let target;
    try { target = new URL(url); } catch (_) { resolve('invalid URL'); return; }
    if (target.protocol !== 'http:' && target.protocol !== 'https:') { resolve('invalid URL'); return; }
    const deadlineMs = Number(timeoutMs) > 0 ? Number(timeoutMs) : 10000;
    const lib = target.protocol === 'https:' ? https : http;
    let done = false;
    let activeRes = null;

    function finish(text) {
      if (done) return;
      done = true;
      clearTimeout(timer);
      resolve(text);
    }

    const req = lib.request(
      target,
      { method: 'GET', headers: Object.assign({ Range: 'bytes=0-4095' }, headers || {}) },
      function (res) {
        activeRes = res;
        const status = res.statusCode || 0;
        const type = res.headers['content-type'] || '';
        try { res.destroy(); } catch (_) {}
        finish(status + (type ? ' · ' + type : ''));
      }
    );

    const timer = setTimeout(function () {
      try { if (activeRes) activeRes.destroy(); } catch (_) {}
      try { req.destroy(); } catch (_) {}
      finish('timeout');
    }, deadlineMs);

    req.on('error', function (error) {
      finish('error: ' + (error && error.message ? error.message : String(error)));
    });
    req.end();
  });
}

module.exports = {
  createHttpBridge,
  probe,
  decodeBuffer,
  normalizeAcceptEncoding,
  MAX_BODY_BYTES,
  MAX_REDIRECTS,
};
