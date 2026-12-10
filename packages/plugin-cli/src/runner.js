'use strict';

const vm = require('node:vm');
const { loadRuntimeCode, readAppVersion } = require('./runtime-assets.js');
const { PluginCookies, SESSION_COOKIE_EXPIRES_AT, STRICT_COOKIE_EXPIRES_ISO_RE } = require('./cookies.js');
const { createHttpBridge } = require('./http-bridge.js');
const { sanitizeText } = require('./sanitize.js');
const { trimSandboxToChrome66, extractPluginStackLocation } = require('./validator/static-check.js');

function createHostRunner(source, options = {}) {
  const runtimeCode = options.runtimeCode || loadRuntimeCode();
  const appVersion = options.appVersion || readAppVersion();
  const debugMode = options.debugMode || 'off'; // 'off' | 'masked' | 'raw'
  const rawDebug = debugMode === 'raw';
  const chrome66 = options.chrome66 !== false;
  const warm = Boolean(options.warm);
  const onTrace = typeof options.onTrace === 'function' ? options.onTrace : null;
  const jar = options.jar instanceof PluginCookies ? options.jar : new PluginCookies();

  if (Array.isArray(options.initialCookies)) {
    jar.importSnapshot(options.initialCookies);
  } else if (options.initialCookies && Array.isArray(options.initialCookies.cookies)) {
    jar.importSnapshot(options.initialCookies.cookies);
  }

  let sandbox = null;
  let lastVarsJson = null;
  let loadedMeta = null;
  let nextCallId = 1;
  const pendingCalls = new Map();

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

  const bridge = createHttpBridge({
    jar,
    rawDebug,
    recordTrace,
  });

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
        request: function (id, spec) {
          bridge.handleRequest(id, spec, function (netId, payload) {
            ctx.PrismEngine.networkComplete(netId, payload);
          });
        },
        abortRequest: function (id) {
          bridge.abort(id);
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

  /* Mirrors PluginService.kt bridge semantics:
     - warm=false (default strict stateless check): runs PrismEngine.load(...) on every call.
     - warm=true (APK hot-module reuse parity): loads once per sandbox/variables and invokes directly on subsequent calls.
     - Changing variables reloads the sandbox context (matching contextKeyFor varsHash mismatch).
     - PluginCookies persists across calls for the same plugin instance. */
  function call(method, args = [], variables = {}) {
    const normalizedVars = variables && typeof variables === 'object' ? variables : {};
    const varsJson = JSON.stringify(normalizedVars);
    if (!sandbox || lastVarsJson !== varsJson) {
      sandbox = createSandbox();
      lastVarsJson = varsJson;
      loadedMeta = null;
    }
    if (!warm || !loadedMeta) {
      try {
        loadedMeta = JSON.parse(sandbox.PrismEngine.load(source, JSON.parse(varsJson), appVersion));
      } catch (error) {
        loadedMeta = null;
        const loc = extractPluginStackLocation(error);
        const locSuffix = loc ? ' (plugin:' + loc.line + ':' + loc.column + ')' : '';
        return Promise.resolve({
          ok: false,
          error: String((error && error.message) || error) + locSuffix,
          location: loc || undefined,
        });
      }
    }
    if (method === 'describe') {
      return Promise.resolve({ ok: true, value: loadedMeta });
    }
    return new Promise(function (resolve) {
      const id = String(nextCallId++);
      pendingCalls.set(id, resolve);
      sandbox.PrismEngine.invoke(id, method, Array.isArray(args) ? args : []);
    });
  }

  function resetSandbox() {
    bridge.abortAll();
    sandbox = null;
    lastVarsJson = null;
    loadedMeta = null;
  }

  function exportSession(variables) {
    const vars = variables && typeof variables === 'object'
      ? Object.assign({}, variables)
      : (lastVarsJson ? JSON.parse(lastVarsJson) : {});
    return {
      variables: vars,
      cookies: jar.exportSnapshot(),
      updatedAt: new Date().toISOString(),
    };
  }

  function importSession(session) {
    if (!session) return { variables: {}, cookiesCount: 0 };
    if (Array.isArray(session)) {
      return { variables: {}, cookiesCount: jar.importSnapshot(session) };
    }
    const cookiesCount = Array.isArray(session.cookies) ? jar.importSnapshot(session.cookies) : 0;
    const variables = session.variables && typeof session.variables === 'object'
      ? Object.assign({}, session.variables)
      : {};
    return { variables, cookiesCount };
  }

  return {
    call,
    jar,
    resetSandbox,
    exportSession,
    importSession,
    warm,
  };
}

module.exports = {
  createHostRunner,
};
