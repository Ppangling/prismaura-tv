'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const { execFileSync } = require('node:child_process');
const {
  PluginCookies,
  createHostRunner,
  runLoginDiagnostics,
  checkPluginSource,
  runPluginDoctor,
  loginReason,
  maskCookieHeader,
  sanitizeText,
  sanitizeAccountInfo,
} = require('../run-plugin.js');

const CLI_PATH = path.join(__dirname, '../run-plugin.js');

function startServer(handler) {
  return new Promise((resolve) => {
    const server = http.createServer(handler);
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      resolve({
        server,
        baseUrl: 'http://127.0.0.1:' + addr.port,
        close: () => new Promise((done) => server.close(done)),
      });
    });
  });
}

test('PluginCookies enforces RFC 6265 domain, hostOnly, path, secure, and expiry rules with detailed outcomes', () => {
  const jar = new PluginCookies();
  const c1 = jar.parseSetCookie('https://api.example.test/auth/login', 'sid=abc123; Domain=.example.test; Path=/auth; HttpOnly');
  assert.ok(c1);
  assert.equal(c1.domain, 'example.test');
  assert.equal(c1.hostOnly, false);
  assert.equal(c1.path, '/auth');
  jar.saveFromResponse('https://api.example.test/auth/login', [c1]);

  assert.equal(jar.loadForRequest('https://sub.example.test/auth/check').length, 1);
  assert.equal(jar.loadForRequest('https://sub.example.test/other').length, 0);
  assert.equal(jar.loadForRequest('https://evil-example.test/auth/check').length, 0);

  const rejectedDetail = jar.parseSetCookieDetailed('https://api.example.test/', 'x=1; Domain=other.test');
  assert.equal(rejectedDetail.cookie, null);
  assert.equal(rejectedDetail.outcome, 'rejected');
  assert.match(rejectedDetail.reason, /domain_mismatch/);

  const deletedDetail = jar.parseSetCookieDetailed('https://api.example.test/', 'sid=; Max-Age=0');
  assert.equal(deletedDetail.outcome, 'deleted');

  const hostOnly = jar.parseSetCookie('https://api.example.test/a/b', 'local=1; Secure');
  jar.saveFromResponse('https://api.example.test/a/b', [hostOnly]);
  assert.equal(jar.loadForRequest('https://api.example.test/a/c').some((c) => c.name === 'local'), true);
  assert.equal(jar.loadForRequest('http://api.example.test/a/c').some((c) => c.name === 'local'), false);
  assert.equal(jar.loadForRequest('https://sub.example.test/a/c').some((c) => c.name === 'local'), false);
});

test('createHostRunner reloads plugin per call, persists CookieJar across 302 redirects, and mirrors PluginService explicitCookie isolation', async () => {
  const seenRequests = [];
  const primary = await startServer((req, res) => {
    seenRequests.push({ host: 'primary', url: req.url, cookie: req.headers.cookie || '' });
    if (req.url === '/start-redirect') {
      res.writeHead(302, {
        Location: '/landing',
        'Set-Cookie': ['hop_cookie=from302; Path=/', 'second_cookie=ok; Path=/'],
      });
      res.end();
      return;
    }
    if (req.url === '/landing') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ receivedCookie: req.headers.cookie || '' }));
      return;
    }
    if (req.url === '/explicit-same') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ receivedCookie: req.headers.cookie || '' }));
      return;
    }
    if (req.url === '/cross-redirect') {
      res.writeHead(302, { Location: secondary.baseUrl + '/after-cross' });
      res.end();
      return;
    }
    res.writeHead(404);
    res.end();
  });

  const secondary = await startServer((req, res) => {
    seenRequests.push({ host: 'secondary', url: req.url, cookie: req.headers.cookie || '' });
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ receivedCookie: req.headers.cookie || '' }));
  });

  try {
    const source = `
      const axios = require('axios');
      const Cookies = require('@react-native-cookies/cookies');
      let counter = 0;
      module.exports = {
        platform: 'bridge-fixture',
        async search(mode) {
          counter += 1;
          if (mode === 'redirect') {
            const r = await axios.get('${primary.baseUrl}/start-redirect');
            return { data: [{ counter, cookie: r.data.receivedCookie, finalUrl: r.request.res.responseUrl }] };
          }
          if (mode === 'no-redirect') {
            const r = await axios.get('${primary.baseUrl}/start-redirect', { maxRedirects: 0, validateStatus: null });
            return { data: [{ status: r.status, location: r.headers.location, setCookie: r.headers['set-cookie'] }] };
          }
          if (mode === 'explicit-same') {
            const r = await axios.get('${primary.baseUrl}/explicit-same', {
              headers: { Cookie: 'manual=only; hop_cookie=; second_cookie=override' },
            });
            return { data: [{ counter, cookie: r.data.receivedCookie }] };
          }
          if (mode === 'cross-strip') {
            const r = await axios.get('${primary.baseUrl}/cross-redirect', { headers: { Cookie: 'secret=do-not-leak' } });
            return { data: [{ cookie: r.data.receivedCookie }] };
          }
          if (mode === 'cookie-api') {
            await Cookies.set('${primary.baseUrl}/', { name: 'rn_tok', value: 'v42', path: '/', expires: '2029-01-01T00:00:00Z' });
            const got = await Cookies.get('${primary.baseUrl}/landing');
            return { data: [{ counter, rnTok: got.rn_tok && got.rn_tok.value, hop: got.hop_cookie && got.hop_cookie.value }] };
          }
          if (mode === 'bad-cookie-expires') {
            await Cookies.set('${primary.baseUrl}/', { name: 'bad', value: '1', expires: 'Wed, 21 Oct 2029 07:28:00 GMT' });
            return { data: [] };
          }
          return { data: [] };
        }
      };
    `;

    const traces = [];
    const runner = createHostRunner(source, { onTrace: (e) => traces.push(e) });

    // 1. 302 Set-Cookie is captured before following redirect and sent to /landing
    const r1 = await runner.call('search', ['redirect', 1, 'music']);
    assert.equal(r1.ok, true);
    assert.equal(r1.value.data[0].counter, 1);
    assert.match(r1.value.data[0].cookie, /hop_cookie=from302/);
    assert.match(r1.value.data[0].cookie, /second_cookie=ok/);
    assert.equal(r1.value.data[0].finalUrl, primary.baseUrl + '/landing');

    // 2. Next call reloads module (counter resets to 1); same-origin explicit Cookie merges with CookieJar
    //    (empty placeholder preserves jar's hop_cookie=from302, non-empty overrides second_cookie=override)
    const r2 = await runner.call('search', ['explicit-same', 1, 'music']);
    assert.equal(r2.ok, true);
    assert.equal(r2.value.data[0].counter, 1, 'module-level state must reset on every call like PluginService.kt');
    assert.equal(r2.value.data[0].cookie, 'hop_cookie=from302; second_cookie=override; manual=only');
    assert.ok(traces.some((t) => t.cookieSource && t.cookieSource.startsWith('merged(')));

    // 3. Explicit Cookie is stripped on cross-origin redirects (PluginService.kt lines 419-423)
    const r3 = await runner.call('search', ['cross-strip', 1, 'music']);
    assert.equal(r3.ok, true);
    assert.equal(r3.value.data[0].cookie, '');
    assert.ok(traces.some((t) => t.cookieWarning && t.cookieWarning.includes('跨域重定向已剥离')));

    // 4. maxRedirects: 0 returns raw 302 with set-cookie array intact
    const r4 = await runner.call('search', ['no-redirect', 1, 'music']);
    assert.equal(r4.ok, true);
    assert.equal(r4.value.data[0].status, 302);
    assert.equal(r4.value.data[0].location, '/landing');
    assert.equal(r4.value.data[0].setCookie.length, 2);

    // 5. @react-native-cookies/cookies shares the same PluginCookies jar across calls & enforces strict ISO-8601 expires
    const r5 = await runner.call('search', ['cookie-api', 1, 'music']);
    assert.equal(r5.ok, true);
    assert.equal(r5.value.data[0].counter, 1);
    assert.equal(r5.value.data[0].rnTok, 'v42');
    assert.equal(r5.value.data[0].hop, 'from302');

    const r6 = await runner.call('search', ['bad-cookie-expires', 1, 'music']);
    assert.equal(r6.ok, false);
    assert.match(r6.error, /Cookie 过期时间无效/);
  } finally {
    await primary.close();
    await secondary.close();
  }
});

test('runLoginDiagnostics mirrors PluginLoginQr lifecycle: session rotation, variables merge, and post-login getAccountInfo', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-login-test-'));
  const qrOut = path.join(tmpDir, 'qr.png');
  const tinyPngBase64 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=';

  const source = `
    module.exports = {
      platform: 'qr-fixture',
      version: '1.2.3',
      loginMethods: [{ key: 'app', name: 'App 扫码' }],
      async getLoginSession(method) {
        return {
          session: JSON.stringify({ step: 0, method }),
          qrImageBase64: '${tinyPngBase64}',
          expiresIn: 60,
          hint: '测试扫码提示'
        };
      },
      async pollLoginStatus(session) {
        const s = JSON.parse(session);
        if (s.step === 0) {
          return {
            state: 'pending',
            message: '风控轮换二维码',
            session: JSON.stringify({ step: 1, method: s.method }),
            qrImageBase64: '${tinyPngBase64}'
          };
        }
        return {
          state: 'confirmed',
          message: '登录成功',
          variables: { cookie: 'sessionid=secret_token_987654321', uid: '42' }
        };
      },
      async getAccountInfo() {
        const vars = env.getUserVariables();
        if (!vars.cookie) return { status: 'unauthenticated', message: '未读取到新配置' };
        return {
          status: 'authenticated',
          profile: { nickname: '测试用户', id: vars.uid || '' }
        };
      }
    };
  `;

  try {
    const runner = createHostRunner(source, { chrome66: true });
    const desc = await runner.call('describe', []);
    const logs = [];
    const result = await runLoginDiagnostics(runner, desc.value, { existing: 'keep' }, {
      intervalMs: 50,
      qrOut,
      log: (line) => logs.push(line),
    });

    assert.equal(result.outcome, 'confirmed');
    assert.equal(result.postLoginVerified, true);
    assert.equal(result.pollIndex, 2);
    assert.deepEqual(result.returnedKeys, ['cookie', 'uid']);
    assert.equal(result.variables.existing, 'keep');
    assert.equal(result.variables.uid, '42');
    assert.equal(result.accountInfo.ok, true);
    assert.equal(result.accountInfo.value.status, 'authenticated');
    assert.equal(result.accountInfo.value.profile.id, '42');
    assert.equal(fs.existsSync(qrOut), true);
    assert.ok(logs.some((l) => l.includes('插件轮换二维码')));
    assert.ok(logs.some((l) => l.includes('登录成功，写入配置键')));
    assert.equal(logs.some((l) => l.includes('secret_token_987654321')), false, 'logs must not leak raw cookie values');
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('runLoginDiagnostics catches post-confirm Chrome 66 runtime incompatibilities and post-login expired accountInfo', async () => {
  // Case A: Plugin calls Object.fromEntries only inside the confirmed branch (reproduces Issue #12 post-confirm failure!)
  const chrome66CrashSource = `
    module.exports = {
      platform: 'qr-chrome66-crash',
      async getLoginSession() { return { session: 's1', qrText: 'https://example.test/qr' }; },
      async pollLoginStatus() {
        const parsed = Object.fromEntries([['token', 'abc']]);
        return { state: 'confirmed', variables: parsed };
      }
    };
  `;
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-login-c66-'));
  try {
    const strictRunner = createHostRunner(chrome66CrashSource, { chrome66: true });
    const desc = await strictRunner.call('describe', []);
    const crashResult = await runLoginDiagnostics(strictRunner, desc.value, {}, {
      intervalMs: 50,
      qrOut: path.join(tmpDir, 'qr1.txt'),
      log: () => {},
    });
    assert.equal(crashResult.outcome, 'poll_threw');
    assert.match(crashResult.error, /fromEntries/);

    // Case B: Confirmed succeeds, but getAccountInfo returns status='expired' (reproduces Kugou in Issue #12!)
    const expiredAccSource = `
      module.exports = {
        platform: 'qr-expired-after-confirm',
        async getLoginSession() { return { session: 's1', qrText: 'https://example.test/qr' }; },
        async pollLoginStatus() { return { state: 'confirmed', variables: { cookie: 'bad=1' } }; },
        async getAccountInfo() { return { status: 'expired', message: '登录凭证已失效，请重新扫码' }; }
      };
    `;
    const expRunner = createHostRunner(expiredAccSource, { chrome66: true });
    const expDesc = await expRunner.call('describe', []);
    const logs = [];
    const expResult = await runLoginDiagnostics(expRunner, expDesc.value, {}, {
      intervalMs: 50,
      qrOut: path.join(tmpDir, 'qr2.txt'),
      log: (l) => logs.push(l),
    });
    assert.equal(expResult.outcome, 'confirmed');
    assert.equal(expResult.postLoginVerified, false);
    assert.ok(logs.some((l) => l.includes('状态为 "expired"')));

    // Case C: qrImageBase64 with illegal data: URI prefix is rejected like Android Base64.decode(NO_WRAP)
    const dataUriQrSource = `
      module.exports = {
        platform: 'qr-data-uri',
        async getLoginSession() { return { session: 's1', qrImageBase64: 'data:image/png;base64,iVBORw0KGgo=' }; },
        async pollLoginStatus() { return { state: 'pending' }; }
      };
    `;
    const duRunner = createHostRunner(dataUriQrSource, { chrome66: true });
    const duDesc = await duRunner.call('describe', []);
    const duResult = await runLoginDiagnostics(duRunner, duDesc.value, {}, {
      intervalMs: 50,
      log: () => {},
    });
    assert.equal(duResult.outcome, 'invalid_qr');
    assert.match(duResult.error, /data:/);

    // Case D: Chrome 66 sandbox removes global BigInt so typeof BigInt === 'undefined' (reproduces Kugou RSA failure)
    const bigIntAccSource = `
      module.exports = {
        platform: 'qr-bigint-rsa',
        async getLoginSession() { return { session: 's1', qrText: 'https://example.test/qr' }; },
        async pollLoginStatus() { return { state: 'confirmed', variables: { token: 't1' } }; },
        async getAccountInfo() {
          if (typeof BigInt === 'undefined') {
            return { status: 'unknown', message: '当前宿主不支持 BigInt，无法校验登录态' };
          }
          return { status: 'authenticated' };
        }
      };
    `;
    const biCheck = checkPluginSource(`
      function modPow(a) { return BigInt(a); }
      ${bigIntAccSource}
    `);
    assert.equal(biCheck.ok, true, 'file with typeof BigInt feature-check should pass with warning rather than hard-failing load');
    assert.ok(biCheck.warnings.some((w) => w.code === 'WARN_GUARDED_BIGINT'));

    const unguardedBiCheck = checkPluginSource(`
      module.exports = { platform: 'unguarded-bi', search() { return { data: [String(BigInt(1))] }; } };
    `);
    assert.equal(unguardedBiCheck.ok, false);
    assert.ok(unguardedBiCheck.errors.some((e) => e.code === 'FORBIDDEN_GLOBAL_BIGINT'));

    const biRunner = createHostRunner(bigIntAccSource, { chrome66: true });
    const biDesc = await biRunner.call('describe', []);
    const biLogin = await runLoginDiagnostics(biRunner, biDesc.value, {}, {
      intervalMs: 50,
      qrOut: path.join(tmpDir, 'qr3.txt'),
      log: () => {},
    });
    assert.equal(biLogin.outcome, 'confirmed');
    assert.equal(biLogin.postLoginVerified, false);
    assert.equal(biLogin.accountInfo.value.status, 'unknown');
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('runLoginDiagnostics surfaces failed state with both raw message and 60-char loginReason', async () => {
  const longMessage = '平台返回了非常长的原始错误说明用于排查验证并且超过六十个字符以便确认电视端截断前后都能看到完整内容和原始错误码1234567890';
  const source = `
    module.exports = {
      platform: 'qr-fail-fixture',
      async getLoginSession() { return { session: 's1', qrText: 'https://example.test/qr?id=1' }; },
      async pollLoginStatus() { return { state: 'failed', message: '${longMessage}' }; }
    };
  `;
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-login-fail-'));
  try {
    const runner = createHostRunner(source);
    const desc = await runner.call('describe', []);
    const logs = [];
    const result = await runLoginDiagnostics(runner, desc.value, {}, {
      intervalMs: 50,
      qrOut: path.join(tmpDir, 'qr.txt'),
      log: (line) => logs.push(line),
    });
    assert.equal(result.outcome, 'failed');
    assert.equal(result.message, longMessage);
    assert.equal(loginReason(longMessage).length, 61);
    assert.ok(logs.some((l) => l.includes(longMessage)));
    assert.ok(logs.some((l) => l.includes('[TV截断:')));
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('sanitization redacts cookies and token values cleanly', () => {
  const masked = maskCookieHeader('sessionid=abcdef1234567890; passport_csrf_token=xyz987654321');
  assert.equal(masked.includes('abcdef1234567890'), false);
  assert.equal(masked.includes('xyz987654321'), false);
  assert.match(masked, /sessionid=abc…\(16\)/);
  assert.equal(maskCookieHeader(masked), masked, 'maskCookieHeader must be idempotent');

  const redacted = sanitizeText('https://example.test/cb?token=supersecrettoken123&ok=1', false);
  assert.equal(redacted.includes('supersecrettoken123'), false);
  assert.match(redacted, /token=sup…\(19\)&ok=1/);
  assert.equal(sanitizeText(redacted, false), redacted, 'sanitizeText must be idempotent');

  const bearerAndSid = sanitizeText(
    '401 Unauthorized: sessionid=my_session_secret_987654; Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secret_sig_payload',
    false
  );
  assert.equal(bearerAndSid.includes('my_session_secret_987654'), false);
  assert.equal(bearerAndSid.includes('eyJhbGciOiJIUzI1NiJ9.secret_sig_payload'), false);
  assert.match(bearerAndSid, /sessionid=my_…\(24\)/);
  assert.match(bearerAndSid, /Authorization: Bearer eyJ…\(39\)/);

  assert.equal(sanitizeAccountInfo(null, false), null);
  const rawAcc = {
    ok: true,
    value: {
      status: 'authenticated',
      message: 'verify https://api.example.test/me?token=msg_secret_token_123',
      profile: {
        id: 'user_secret_id_10086',
        nickname: '私密昵称_Alice',
        avatar: 'https://cdn.example.test/avatar.jpg?access_token=avatar_secret_456',
      },
      extraRawPayload: { vipToken: 'vip_secret_789' },
    },
  };
  assert.deepEqual(sanitizeAccountInfo(rawAcc, false), {
    ok: true,
    value: {
      status: 'authenticated',
      hasProfile: true,
      message: 'verify https://api.example.test/me?token=msg…(20)',
    },
  });
  assert.equal(sanitizeAccountInfo(rawAcc, true), rawAcc);

  const errAcc = {
    ok: false,
    error: 'GET https://api.example.test/account?token=err_secret_token_999 failed with Bearer bearer_secret_888',
  };
  const sanitizedErrAcc = sanitizeAccountInfo(errAcc, false);
  assert.equal(sanitizedErrAcc.ok, false);
  assert.equal(sanitizedErrAcc.error.includes('err_secret_token_999'), false);
  assert.equal(sanitizedErrAcc.error.includes('bearer_secret_888'), false);
});

test('CLI --out-trace redacts accountInfo profile/errors, callMethod errors, HTTP_ERR, and doctor steps unless --raw-debug is set', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-trace-sanitize-'));
  const loginProfilePlugin = path.join(tmpDir, 'login-profile.js');
  const loginErrPlugin = path.join(tmpDir, 'login-err.js');
  const callAndDoctorPlugin = path.join(tmpDir, 'call-doctor.js');

  fs.writeFileSync(loginProfilePlugin, `
    module.exports = {
      platform: 'trace-login-profile',
      version: '1.0.0',
      getLoginSession: function () {
        return Promise.resolve({ session: 's-1', qrText: 'https://login.example.test/qr?ticket=qr_secret_ticket_111' });
      },
      pollLoginStatus: function () {
        return Promise.resolve({
          state: 'confirmed',
          message: 'confirmed with token=poll_secret_token_222',
          variables: { cookie: 'sessionid=login_cookie_secret_333' }
        });
      },
      getAccountInfo: function () {
        return Promise.resolve({
          status: 'authenticated',
          message: 'welcome https://api.example.test/u?token=acc_msg_secret_444',
          profile: {
            id: 'secret_uid_9527',
            nickname: '敏感用户昵称_Bob',
            avatar: 'https://img.example.test/a.png?token=avatar_url_secret_555'
          },
          rawBackendDump: 'raw_dump_secret_666'
        });
      }
    };
  `);

  fs.writeFileSync(loginErrPlugin, `
    module.exports = {
      platform: 'trace-login-err',
      version: '1.0.0',
      getLoginSession: function () {
        return Promise.resolve({ session: 's-1', qrText: 'https://login.example.test/qr' });
      },
      pollLoginStatus: function () {
        return Promise.resolve({
          state: 'confirmed',
          variables: { cookie: 'sessionid=login_cookie_secret_777' }
        });
      },
      getAccountInfo: function () {
        return Promise.reject(new Error('Account check failed: https://api.example.test/me?token=acc_throw_secret_888 & Bearer jwt_secret_token_999'));
      }
    };
  `);

  fs.writeFileSync(callAndDoctorPlugin, `
    var axios = require('axios');
    module.exports = {
      platform: 'trace-call-doctor',
      version: '1.0.0',
      search: function () {
        return axios.get('http://127.0.0.1:1/unreachable?token=http_err_url_secret_101').then(function () {
          return { isEnd: true, data: [] };
        }, function (e) {
          throw new Error('search upstream failed: sessionid=call_sid_secret_202; Authorization: Bearer call_bearer_secret_303 (' + (e && e.message || '') + ')');
        });
      },
      getMediaSource: function () {
        return Promise.reject(new Error('media error Bearer media_bearer_secret_404'));
      },
      getLyric: function () {
        return Promise.reject(new Error('lyric error https://api.example.test/lrc?access_token=lyric_secret_505'));
      }
    };
  `);

  try {
    // 1. --login --out-trace with sensitive getAccountInfo profile
    const loginTracePath = path.join(tmpDir, 'login-profile-trace.json');
    execFileSync(process.execPath, [
      CLI_PATH, loginProfilePlugin, '--login', '--interval', '50',
      '--qr-out', path.join(tmpDir, 'qr1.txt'), '--out-trace', loginTracePath,
    ], { encoding: 'utf8' });

    const loginTraceRaw = fs.readFileSync(loginTracePath, 'utf8');
    for (const secret of [
      'qr_secret_ticket_111',
      'poll_secret_token_222',
      'login_cookie_secret_333',
      'acc_msg_secret_444',
      'secret_uid_9527',
      '敏感用户昵称_Bob',
      'avatar_url_secret_555',
      'raw_dump_secret_666',
    ]) {
      assert.equal(loginTraceRaw.includes(secret), false, `trace must not leak "${secret}"`);
    }
    const loginTrace = JSON.parse(loginTraceRaw);
    assert.deepEqual(loginTrace.summary.accountInfo, {
      ok: true,
      value: {
        status: 'authenticated',
        hasProfile: true,
        message: 'welcome https://api.example.test/u?token=acc…(18)',
      },
    });
    assert.equal(loginTrace.summary.accountInfoStatus, 'authenticated');

    // 1b. PRISM_CALL=getAccountInfo --out-trace also redacts accountInfo profile
    const callAccTracePath = path.join(tmpDir, 'call-acc-trace.json');
    execFileSync(process.execPath, [CLI_PATH, loginProfilePlugin, '--out-trace', callAccTracePath], {
      encoding: 'utf8',
      env: Object.assign({}, process.env, { PRISM_CALL: 'getAccountInfo', PRISM_ARGS: '[]' }),
    });
    const callAccRaw = fs.readFileSync(callAccTracePath, 'utf8');
    assert.equal(callAccRaw.includes('secret_uid_9527'), false);
    assert.equal(callAccRaw.includes('敏感用户昵称_Bob'), false);
    assert.equal(callAccRaw.includes('avatar_url_secret_555'), false);
    const callAccTrace = JSON.parse(callAccRaw);
    assert.equal(callAccTrace.summary.accountInfo.value.hasProfile, true);
    assert.equal('profile' in callAccTrace.summary.accountInfo.value, false);

    // 2. --login --out-trace when getAccountInfo throws an error with token URL & Bearer
    const loginErrTracePath = path.join(tmpDir, 'login-err-trace.json');
    let loginErrExitedNonZero = false;
    try {
      execFileSync(process.execPath, [
        CLI_PATH, loginErrPlugin, '--login', '--interval', '50',
        '--qr-out', path.join(tmpDir, 'qr2.txt'), '--out-trace', loginErrTracePath,
      ], { encoding: 'utf8' });
    } catch (err) {
      loginErrExitedNonZero = err.status === 1;
    }
    assert.equal(loginErrExitedNonZero, true);
    const loginErrRaw = fs.readFileSync(loginErrTracePath, 'utf8');
    for (const secret of ['login_cookie_secret_777', 'acc_throw_secret_888', 'jwt_secret_token_999']) {
      assert.equal(loginErrRaw.includes(secret), false, `login error trace must not leak "${secret}"`);
    }
    const loginErrTrace = JSON.parse(loginErrRaw);
    assert.equal(loginErrTrace.summary.accountInfo.ok, false);
    assert.match(loginErrTrace.summary.accountInfo.error, /token=acc…\(20\)/);
    assert.match(loginErrTrace.summary.accountInfo.error, /Bearer jwt…\(20\)/);

    // 3. PRISM_CALL=search --out-trace when method throws sessionid=... / Bearer ...
    const callErrTracePath = path.join(tmpDir, 'call-err-trace.json');
    let callExitedNonZero = false;
    try {
      execFileSync(process.execPath, [CLI_PATH, callAndDoctorPlugin, '--out-trace', callErrTracePath], {
        encoding: 'utf8',
        env: Object.assign({}, process.env, { PRISM_CALL: 'search', PRISM_ARGS: '["晴天",1,"music"]' }),
      });
    } catch (err) {
      callExitedNonZero = err.status === 1;
    }
    assert.equal(callExitedNonZero, true);
    const callErrRaw = fs.readFileSync(callErrTracePath, 'utf8');
    for (const secret of ['http_err_url_secret_101', 'call_sid_secret_202', 'call_bearer_secret_303']) {
      assert.equal(callErrRaw.includes(secret), false, `callMethod trace must not leak "${secret}"`);
    }
    const callErrTrace = JSON.parse(callErrRaw);
    assert.equal(callErrTrace.summary.ok, false);
    assert.match(callErrTrace.summary.error, /sessionid=cal…\(19\)/);
    assert.match(callErrTrace.summary.error, /Bearer cal…\(22\)/);

    // 4. doctor --out-trace redacts step detail / errors / warnings and HTTP_ERR trace entries
    const doctorTracePath = path.join(tmpDir, 'doctor-trace.json');
    let doctorExitedNonZero = false;
    try {
      execFileSync(process.execPath, [CLI_PATH, 'doctor', callAndDoctorPlugin, '--out-trace', doctorTracePath], {
        encoding: 'utf8',
      });
    } catch (err) {
      doctorExitedNonZero = err.status === 1;
    }
    assert.equal(doctorExitedNonZero, true);
    const doctorRaw = fs.readFileSync(doctorTracePath, 'utf8');
    for (const secret of ['http_err_url_secret_101', 'call_sid_secret_202', 'call_bearer_secret_303']) {
      assert.equal(doctorRaw.includes(secret), false, `doctor trace must not leak "${secret}"`);
    }
    const doctorTrace = JSON.parse(doctorRaw);
    const searchStep = doctorTrace.steps.find((s) => s.name.includes('搜索 → 播放 → 歌词链路'));
    assert.ok(searchStep);
    assert.match(searchStep.detail, /sessionid=cal…\(19\)/);
    assert.match(searchStep.errors[0], /Bearer cal…\(22\)/);

    // 5. --raw-debug explicitly preserves raw accountInfo when opted in
    const rawDebugTracePath = path.join(tmpDir, 'login-raw-debug-trace.json');
    execFileSync(process.execPath, [
      CLI_PATH, loginProfilePlugin, '--login', '--raw-debug', '--interval', '50',
      '--qr-out', path.join(tmpDir, 'qr3.txt'), '--out-trace', rawDebugTracePath,
    ], { encoding: 'utf8' });
    const rawDebugTrace = JSON.parse(fs.readFileSync(rawDebugTracePath, 'utf8'));
    assert.equal(rawDebugTrace.summary.accountInfo.value.profile.id, 'secret_uid_9527');
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('Tier 1 checkPluginSource catches Chrome 66 syntax bombs, forbidden globals, bad require, and contract violations with exact locations', () => {
  // 1. Clean Chrome 66 plugin with tricky comments/strings/ternary `.5` passes with 0 errors
  const cleanSource = `
    var axios = require('axios');
    // Optional chaining in comment a?.b ?? c and 123n and Buffer should be ignored!
    var literal = "a?.b ?? 0n Buffer";
    var tpl = \`hello \${1 ? .5 : 0} a?.b\`;
    var re = /a\\?.b|123n/;
    var safeGlobal = typeof globalThis !== 'undefined' ? globalThis : window;
    module.exports = {
      platform: 'clean-source',
      version: '1.0.0',
      search: function (q) { return Promise.resolve({ isEnd: true, data: [] }); },
      getMediaSource: function (song) { return Promise.resolve({ url: song.url, maxAge: 300 }); }
    };
  `;
  const cleanRes = checkPluginSource(cleanSource);
  assert.equal(cleanRes.ok, true, JSON.stringify(cleanRes.errors));
  assert.equal(cleanRes.errors.length, 0);
  assert.equal(cleanRes.warnings.length, 0);

  // 2. Syntax & API violations report exact lines and codes
  // Note: Syntax tokens (?. / ?? / 123n / 1_000) fail compilation in Chrome 66, while
  // runtime-only violations (unsupported require inside method, capability contract mismatches)
  // are caught during describe inspection on syntactically Chrome-66-valid scripts.
  const syntaxBadSource = [
    "module.exports = {",
    "  platform: 'syntax-broken-source',",
    "  search: function (item) {",
    "    const fs = require('fs');",                    // L4: unsupported require
    "    const title = item?.title ?? 'fallback';",     // L5: ?. and ??
    "    const big = 123n;",                            // L6: BigInt literal
    "    const num = 1_000;",                           // L7: numeric separator
    "    const buf = Buffer.from('abc');",              // L8: Buffer
    "    const obj = Object.fromEntries([]);",          // L9: Object.fromEntries
    "    return { data: [{ id: '1', title, big, num, buf, obj, fs }] };",
    "  }",
    "};",
  ].join('\n');

  const badRes = checkPluginSource(syntaxBadSource);
  assert.equal(badRes.ok, false);
  const codes = new Set(badRes.errors.map((e) => e.code));
  assert.ok(codes.has('UNSUPPORTED_REQUIRE_MODULE'));
  assert.ok(codes.has('CHROME66_OPTIONAL_CHAINING'));
  assert.ok(codes.has('CHROME66_NULLISH'));
  assert.ok(codes.has('CHROME66_BIGINT_LITERAL'));
  assert.ok(codes.has('CHROME66_NUMERIC_SEPARATOR'));
  assert.ok(codes.has('FORBIDDEN_GLOBAL_BUFFER'));
  assert.ok(codes.has('CHROME66_BUILTIN_API'));

  const optChainErr = badRes.errors.find((e) => e.code === 'CHROME66_OPTIONAL_CHAINING');
  assert.equal(optChainErr.line, 5);
  const bigIntErr = badRes.errors.find((e) => e.code === 'CHROME66_BIGINT_LITERAL');
  assert.equal(bigIntErr.line, 6);

  // 3. Metadata & capability contract checks on syntactically valid script
  const contractBadSource = [
    "module.exports = {",
    "  platform: 'contract-broken-source',",
    "  cacheControl: 'no-store',",
    "  primaryKey: ['id'],",
    "  capabilities: { lyric: true },",
    "  getLoginSession: function () { return {}; },",
    "  getUserPlaylists: function () { return {}; },",
    "  getTopLists: function () { return []; }",
    "};",
  ].join('\n');
  const contractRes = checkPluginSource(contractBadSource);
  assert.equal(contractRes.ok, false);
  const contractCodes = new Set(contractRes.errors.map((e) => e.code));
  assert.ok(contractCodes.has('CAPABILITY_TRUE_WITHOUT_METHOD'));
  assert.ok(contractCodes.has('INCOMPLETE_LOGIN_QR'));
  assert.ok(contractCodes.has('MISSING_PLAYLIST_INFO_FOR_USER_PLAYLISTS'));
  assert.ok(contractCodes.has('INCOMPLETE_TOP_LISTS'));

  const warnCodes = new Set(contractRes.warnings.map((w) => w.code));
  assert.ok(warnCodes.has('DEPRECATED_METADATA_FIELD'));
});

test('Tier 1 checkPluginSource catches network and Cookie side-effects during describe load', () => {
  const impureSource = `
    var axios = require('axios');
    var Cookies = require('@react-native-cookies/cookies');
    axios.get('https://api.example.test/warmup');
    Cookies.get('https://api.example.test/');
    module.exports = { platform: 'impure-load' };
  `;
  const res = checkPluginSource(impureSource);
  assert.equal(res.ok, false);
  const codes = new Set(res.errors.map((e) => e.code));
  assert.ok(codes.has('DESCRIBE_NETWORK_CALL'));
  assert.ok(codes.has('DESCRIBE_COOKIE_CALL'));
});

test('Tier 1 runPluginDoctor catches missing _src private key on getPersonalRadar (#17), silent empty unauth feeds, and lyric/media contract issues', async () => {
  const doctorFixture = `
    module.exports = {
      platform: 'doctor-fixture',
      version: '1.0.0',
      search: function (q) {
        return Promise.resolve({
          isEnd: true,
          data: [{
            id: 's-1',
            title: q,
            artist: 'Tester',
            artwork: 'https://img.example.test/cover.jpg?param=120y120',
            duration: 240000,
            _src: 'kuwo',
            _srcOrder: 1
          }]
        });
      },
      getMediaSource: function (song, quality) {
        if (!song._src) {
          return Promise.reject(new Error('聚合取链失败：所有可用源均未取得播放链接'));
        }
        return Promise.resolve({
          url: 'https://cdn.example.test/audio/' + song.id + '.flac',
          maxAge: 300
        });
      },
      getLyric: function () {
        return Promise.resolve({
          lines: [{ start: 0, end: 1000, original: [{ start: 0, end: 1000, text: 'Hi' }] }]
        });
      },
      getPersonalRadar: function () {
        var vars = env.getUserVariables();
        // Bug 1: silently returns empty array instead of throwing when unauthenticated!
        if (!vars.cookie) return Promise.resolve({ isEnd: true, data: [] });
        // Bug 2 (#17): forgets to attach _src required by getMediaSource!
        return Promise.resolve({
          isEnd: true,
          data: [{
            id: 'radar-1',
            title: 'Radar Track',
            artist: 'Tester',
            artwork: 'https://img.example.test/radar.jpg',
            duration: 200,
            _srcOrder: 1
          }]
        });
      }
    };
  `;

  const report = await runPluginDoctor(doctorFixture, {
    query: '晴天',
    variables: { cookie: 'login_ok=1' },
    createRunner: (src, opts) => createHostRunner(src, opts),
    probeFn: async () => '206 · audio/flac',
  });

  assert.equal(report.ok, false, 'doctor must fail when getPersonalRadar -> getMediaSource breaks');

  const unauthStep = report.steps.find((s) => s.name.includes('未登录账号态门禁'));
  assert.ok(unauthStep);
  assert.equal(unauthStep.status, 'warn');
  assert.ok(unauthStep.warnings.some((w) => w.includes('静默返回空列表')));

  const searchStep = report.steps.find((s) => s.name.includes('搜索 → 播放 → 歌词链路'));
  assert.ok(searchStep);
  assert.ok(searchStep.warnings.some((w) => w.includes('疑似毫秒单位')));
  assert.ok(searchStep.warnings.some((w) => w.includes('120x120')));
  assert.ok(searchStep.warnings.some((w) => w.includes('未提供 rawLrc')));

  const radarStep = report.steps.find((s) => s.name.includes('私人雷达'));
  assert.ok(radarStep);
  assert.equal(radarStep.status, 'fail');
  assert.ok(radarStep.errors.some((e) => e.includes('["_src"]') && e.includes('链路断裂')));
});

test('CLI subcommands check and doctor support --json and appropriate exit codes', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-cli-tier1-'));
  const goodPlugin = path.join(tmpDir, 'good.js');
  const badPlugin = path.join(tmpDir, 'bad.js');

  fs.writeFileSync(goodPlugin, `
    module.exports = {
      platform: 'cli-good',
      version: '0.1.0',
      search: function () { return Promise.resolve({ isEnd: true, data: [{ id: '1', title: 'A', artist: 'B', artwork: 'https://img.example.test/500.jpg', duration: 180, _src: 'ok' }] }); },
      getMediaSource: function (song) { return Promise.resolve({ url: song._src ? 'https://cdn.example.test/1.mp3' : '' }); }
    };
  `);
  fs.writeFileSync(badPlugin, `
    module.exports = {
      platform: 'cli-bad',
      search: function (x) { return Promise.resolve({ data: [x?.id] }); }
    };
  `);

  try {
    const checkOut = execFileSync(process.execPath, [CLI_PATH, 'check', goodPlugin, '--json'], { encoding: 'utf8' });
    const parsedGood = JSON.parse(checkOut);
    assert.equal(parsedGood.ok, true);
    assert.equal(parsedGood.metadata.platform, 'cli-good');

    let badFailed = false;
    try {
      execFileSync(process.execPath, [CLI_PATH, 'check', badPlugin, '--json'], { encoding: 'utf8' });
    } catch (err) {
      badFailed = true;
      assert.equal(err.status, 1);
      const parsedBad = JSON.parse(err.stdout);
      assert.equal(parsedBad.ok, false);
      assert.ok(parsedBad.errors.some((e) => e.code === 'CHROME66_OPTIONAL_CHAINING'));
    }
    assert.equal(badFailed, true);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('createHostRunner normalizes accept-encoding: gzip, deflate, br to gzip and strips compression headers (#23)', async () => {
  const zlib = require('zlib');
  let receivedAcceptEncoding = '';
  const server = http.createServer((req, res) => {
    receivedAcceptEncoding = String(req.headers['accept-encoding'] || '');
    if (receivedAcceptEncoding.includes('br')) {
      res.writeHead(200, { 'Content-Type': 'application/json', 'Content-Encoding': 'br' });
      res.end(Buffer.from([0x1b, 0x00, 0x7f]));
      return;
    }
    const gz = zlib.gzipSync(Buffer.from(JSON.stringify({ code: 0, list: [{ id: 'bv1', title: 'B站测试曲' }] }), 'utf8'));
    res.writeHead(200, {
      'Content-Type': 'application/json; charset=utf-8',
      'Content-Encoding': 'gzip',
      'Content-Length': String(gz.length),
    });
    res.end(gz);
  });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const port = server.address().port;
  try {
    const pluginSource = `
      const axios = require('axios');
      module.exports = {
        platform: 'BiliAcceptEncodingTest',
        version: '0.1.0',
        async search(query) {
          const res = await axios.get('http://127.0.0.1:${port}/search?q=' + encodeURIComponent(query), {
            headers: {
              'accept-encoding': 'gzip, deflate, br',
              'referer': 'https://www.bilibili.com/'
            }
          });
          return {
            isEnd: true,
            data: [{
              id: res.data.list[0].id,
              title: res.data.list[0].title,
              ce: res.headers['content-encoding'] || 'none'
            }]
          };
        }
      };
    `;
    const runner = createHostRunner(pluginSource);
    const out = await runner.call('search', ['jay', 1, 'music']);
    assert.equal(out.ok, true);
    assert.equal(receivedAcceptEncoding, 'gzip');
    assert.equal(out.value.data[0].title, 'B站测试曲');
    assert.equal(out.value.data[0].ce, 'none');
  } finally {
    await new Promise((resolve) => server.close(resolve));
  }
});
