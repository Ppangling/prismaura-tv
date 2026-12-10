'use strict';

const CREDENTIAL_KEY_RE = /(password|passwd|cookie|token|secret|sessdata|session|authst|keyst|musickey|api_key|apikey|cardkey)|((^|[_-])ck($|[_-]))|Ck$/i;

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

module.exports = {
  CREDENTIAL_KEY_RE,
  loginReason,
  isAlreadyMaskedToken,
  maskTokenValue,
  maskCookieHeader,
  sanitizeHeaders,
  sanitizeText,
  sanitizeAccountInfo,
  sanitizeDoctorSteps,
  sanitizeVariablesSummary,
};
