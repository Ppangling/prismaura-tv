'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const {
  PluginCookies,
  createHostRunner,
  runLoginDiagnostics,
  loginReason,
  maskCookieHeader,
  sanitizeText,
} = require('../run-plugin.js');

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

test('PluginCookies enforces RFC 6265 domain, hostOnly, path, secure, and expiry rules', () => {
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

  const rejected = jar.parseSetCookie('https://api.example.test/', 'x=1; Domain=other.test');
  assert.equal(rejected, null);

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
            const r = await axios.get('${primary.baseUrl}/explicit-same', { headers: { Cookie: 'manual=only' } });
            return { data: [{ counter, cookie: r.data.receivedCookie }] };
          }
          if (mode === 'cross-strip') {
            const r = await axios.get('${primary.baseUrl}/cross-redirect', { headers: { Cookie: 'secret=do-not-leak' } });
            return { data: [{ cookie: r.data.receivedCookie }] };
          }
          if (mode === 'cookie-api') {
            await Cookies.set('${primary.baseUrl}/', { name: 'rn_tok', value: 'v42', path: '/' });
            const got = await Cookies.get('${primary.baseUrl}/landing');
            return { data: [{ counter, rnTok: got.rn_tok && got.rn_tok.value, hop: got.hop_cookie && got.hop_cookie.value }] };
          }
          return { data: [] };
        }
      };
    `;

    const runner = createHostRunner(source);

    // 1. 302 Set-Cookie is captured before following redirect and sent to /landing
    const r1 = await runner.call('search', ['redirect', 1, 'music']);
    assert.equal(r1.ok, true);
    assert.equal(r1.value.data[0].counter, 1);
    assert.match(r1.value.data[0].cookie, /hop_cookie=from302/);
    assert.match(r1.value.data[0].cookie, /second_cookie=ok/);
    assert.equal(r1.value.data[0].finalUrl, primary.baseUrl + '/landing');

    // 2. Next call reloads module (counter resets to 1), explicit Cookie is NOT merged with jar
    const r2 = await runner.call('search', ['explicit-same', 1, 'music']);
    assert.equal(r2.ok, true);
    assert.equal(r2.value.data[0].counter, 1, 'module-level state must reset on every call like PluginService.kt');
    assert.equal(r2.value.data[0].cookie, 'manual=only');

    // 3. Explicit Cookie is stripped on cross-origin redirects (PluginService.kt lines 419-423)
    const r3 = await runner.call('search', ['cross-strip', 1, 'music']);
    assert.equal(r3.ok, true);
    assert.equal(r3.value.data[0].cookie, '');

    // 4. maxRedirects: 0 returns raw 302 with set-cookie array intact
    const r4 = await runner.call('search', ['no-redirect', 1, 'music']);
    assert.equal(r4.ok, true);
    assert.equal(r4.value.data[0].status, 302);
    assert.equal(r4.value.data[0].location, '/landing');
    assert.equal(r4.value.data[0].setCookie.length, 2);

    // 5. @react-native-cookies/cookies shares the same PluginCookies jar across calls
    const r5 = await runner.call('search', ['cookie-api', 1, 'music']);
    assert.equal(r5.ok, true);
    assert.equal(r5.value.data[0].counter, 1);
    assert.equal(r5.value.data[0].rnTok, 'v42');
    assert.equal(r5.value.data[0].hop, 'from302');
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
    const runner = createHostRunner(source);
    const desc = await runner.call('describe', []);
    const logs = [];
    const result = await runLoginDiagnostics(runner, desc.value, { existing: 'keep' }, {
      intervalMs: 50,
      qrOut,
      log: (line) => logs.push(line),
    });

    assert.equal(result.outcome, 'confirmed');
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

  const redacted = sanitizeText('https://example.test/cb?token=supersecrettoken123&ok=1', false);
  assert.equal(redacted.includes('supersecrettoken123'), false);
  assert.match(redacted, /token=sup…\(19\)&ok=1/);
});
