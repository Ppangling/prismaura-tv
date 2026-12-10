'use strict';

const SESSION_COOKIE_EXPIRES_AT = 253402300799999; // Matches OkHttp Cookie.MAX_DATE
const STRICT_COOKIE_EXPIRES_ISO_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3})?(?:Z|[+-]\d{2}:\d{2})$/;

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

  exportSnapshot() {
    const now = Date.now();
    return this.cookies
      .filter(function (c) { return c.expiresAt > now; })
      .map(function (c) {
        return {
          name: c.name,
          value: c.value,
          domain: c.domain,
          path: c.path,
          hostOnly: Boolean(c.hostOnly),
          secure: Boolean(c.secure),
          httpOnly: Boolean(c.httpOnly),
          expiresAt: c.expiresAt,
        };
      });
  }

  importSnapshot(list) {
    if (!Array.isArray(list)) return 0;
    const now = Date.now();
    let count = 0;
    const normalized = [];
    for (const item of list) {
      if (!item || typeof item !== 'object') continue;
      const name = typeof item.name === 'string' ? item.name.trim() : '';
      const rawDomain = typeof item.domain === 'string' ? item.domain.trim() : '';
      const domain = rawDomain.replace(/^\.+/, '').toLowerCase();
      if (!name || !domain) continue;
      const cookiePath = typeof item.path === 'string' && item.path.startsWith('/') ? item.path : '/';
      const parsedExp = Number(item.expiresAt);
      const expiresAt = Number.isFinite(parsedExp) ? parsedExp : SESSION_COOKIE_EXPIRES_AT;
      normalized.push({
        name,
        value: item.value == null ? '' : String(item.value),
        domain,
        path: cookiePath,
        hostOnly: Boolean(item.hostOnly),
        secure: Boolean(item.secure),
        httpOnly: Boolean(item.httpOnly),
        expiresAt,
      });
      if (expiresAt > now) count++;
    }
    this.saveFromResponse('', normalized);
    return count;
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

module.exports = {
  PluginCookies,
  mergePluginCookieHeader,
  SESSION_COOKIE_EXPIRES_AT,
  STRICT_COOKIE_EXPIRES_ISO_RE,
};
