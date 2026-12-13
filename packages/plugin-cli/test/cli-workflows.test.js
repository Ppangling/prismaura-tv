'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const crypto = require('node:crypto');
const zlib = require('node:zlib');
const { EventEmitter } = require('node:events');
const { execFile } = require('node:child_process');
const {
  createHostRunner,
  runLoginDiagnostics,
  runPluginDoctor,
  loadPluginSource,
} = require('../index.js');
const { MAX_PLUGIN_BYTES } = require('../src/source-loader.js');

const CLI_BIN = path.resolve(__dirname, '../bin/prismaura.js');

function runCli(args, options = {}) {
  return new Promise((resolve) => {
    execFile(
      process.execPath,
      [CLI_BIN, ...args],
      {
        cwd: options.cwd || os.tmpdir(),
        env: Object.assign({}, process.env, options.env || {}),
        timeout: options.timeout || 20000,
      },
      (error, stdout, stderr) => {
        resolve({
          code: error ? (typeof error.code === 'number' ? error.code : 1) : 0,
          stdout: String(stdout || ''),
          stderr: String(stderr || ''),
        });
      }
    );
  });
}

function startMockMusicServer(options = {}) {
  const callLog = [];
  const state = {
    pollCount: 0,
    failPlaylists: Boolean(options.failPlaylists),
    failLogin: Boolean(options.failLogin),
  };

  function isAuthed(req) {
    const cookie = String(req.headers.cookie || '');
    const token = String(req.headers['x-token'] || '');
    return cookie.includes('sid=sess_ok') && token === 'tok_secret_99';
  }

  return new Promise((resolve, reject) => {
    const server = http.createServer((req, res) => {
      const urlObj = new URL(req.url, 'http://127.0.0.1');
      const pathname = urlObj.pathname;
      callLog.push({
        method: req.method,
        path: pathname,
        cookie: req.headers.cookie || '',
        token: req.headers['x-token'] || '',
      });

      if (pathname === '/qr/create') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({
          session: 'login-sess-1',
          qrText: 'https://login.example.test/qr/login-sess-1',
        }));
        return;
      }

      if (pathname === '/qr/poll') {
        state.pollCount++;
        if (state.failLogin) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ state: 'failed', message: '用户拒绝了本次登录' }));
          return;
        }
        if (state.pollCount === 1) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ state: 'scanned', message: '已扫码，请在手机确认' }));
          return;
        }
        res.writeHead(200, {
          'Content-Type': 'application/json',
          'Set-Cookie': 'sid=sess_ok; Path=/; HttpOnly',
        });
        res.end(JSON.stringify({
          state: 'confirmed',
          variables: { uid: 'u_42', apiToken: 'tok_secret_99' },
        }));
        return;
      }

      if (pathname === '/account/info') {
        if (!isAuthed(req)) {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ status: 'unauthenticated', message: '未登录' }));
          return;
        }
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({
          status: 'authenticated',
          profile: { name: 'MockTester', vip: true },
        }));
        return;
      }

      if (pathname === '/account/playlists') {
        if (!isAuthed(req)) {
          res.writeHead(401, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ error: '请先登录' }));
          return;
        }
        if (state.failPlaylists) {
          res.writeHead(500, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ error: '上游歌单接口 500' }));
          return;
        }
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({
          isEnd: true,
          data: [{ id: 'pl-1', title: '我喜欢的音乐' }],
        }));
        return;
      }

      if (pathname === '/playlist/detail') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({
          isEnd: true,
          musicList: [{
            id: 'song-pl-1',
            title: '歌单曲目',
            artist: '歌手A',
            duration: 210,
            _src: 'ok',
          }],
        }));
        return;
      }

      if (pathname === '/account/radar') {
        if (!isAuthed(req)) {
          res.writeHead(401, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ error: '请先登录' }));
          return;
        }
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({
          isEnd: true,
          data: [{
            id: 'song-radar-1',
            title: '雷达推荐',
            artist: '歌手B',
            duration: 198,
            _src: 'ok',
          }],
        }));
        return;
      }

      if (pathname === '/search') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({
          isEnd: true,
          data: [{
            id: 'song-1',
            title: '晴天',
            artist: '周杰伦',
            duration: 269,
            _src: 'ok',
          }],
        }));
        return;
      }

      if (pathname === '/media') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ url: `http://127.0.0.1:${server.address().port}/audio.mp3` }));
        return;
      }

      if (pathname === '/audio.mp3') {
        res.writeHead(206, { 'Content-Type': 'audio/mpeg' });
        res.end(Buffer.from('ID3mockmp3data'));
        return;
      }

      if (pathname === '/lyric') {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ rawLrc: '[00:00.00]晴天 - 周杰伦' }));
        return;
      }

      res.writeHead(404);
      res.end('not found');
    });

    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const port = server.address().port;
      resolve({
        baseUrl: `http://127.0.0.1:${port}`,
        callLog,
        state,
        close: () => new Promise((done) => {
          server.closeAllConnections?.();
          server.close(() => done());
        }),
      });
    });
  });
}

function buildAuthPluginSource(baseUrl) {
  return `'use strict';
const axios = require('axios');
const BASE = ${JSON.stringify(baseUrl)};

function authHeaders() {
  const vars = (env && env.getUserVariables ? env.getUserVariables() : {}) || {};
  return vars.apiToken ? { 'X-Token': vars.apiToken } : {};
}

module.exports = {
  platform: 'MockAuthSource',
  version: '1.0.0',
  description: 'End-to-end mock plugin for CLI workflow tests',
  supportedSearchType: ['music', 'album'],
  supportedQualities: ['standard'],
  userVariables: [
    { key: 'uid', name: '用户ID' },
    { key: 'apiToken', name: '接口令牌' },
  ],
  async getLoginSession() {
    const r = await axios.post(BASE + '/qr/create');
    return r.data;
  },
  async pollLoginStatus(session) {
    const r = await axios.get(BASE + '/qr/poll?s=' + encodeURIComponent(session));
    return r.data;
  },
  async getAccountInfo() {
    const r = await axios.get(BASE + '/account/info', { headers: authHeaders() });
    return r.data;
  },
  async getUserPlaylists(page) {
    const r = await axios.get(BASE + '/account/playlists?page=' + page, { headers: authHeaders() });
    return r.data;
  },
  async getPlaylistInfo(sheet, page) {
    const r = await axios.get(BASE + '/playlist/detail?id=' + encodeURIComponent(sheet.id) + '&page=' + page, { headers: authHeaders() });
    return r.data;
  },
  async getPersonalRadar(page) {
    const r = await axios.get(BASE + '/account/radar?page=' + page, { headers: authHeaders() });
    return r.data;
  },
  async search(query, page, type) {
    const r = await axios.get(BASE + '/search?q=' + encodeURIComponent(query) + '&page=' + page + '&type=' + type, { headers: authHeaders() });
    return r.data;
  },
  async getMediaSource(song, quality) {
    if (!song || !song._src) throw new Error('missing _src');
    const r = await axios.get(BASE + '/media?id=' + encodeURIComponent(song.id) + '&q=' + quality, { headers: authHeaders() });
    return r.data;
  },
  async getLyric(song) {
    const r = await axios.get(BASE + '/lyric?id=' + encodeURIComponent(song.id));
    return r.data;
  },
};
`;
}

function makeMockHttpsRequestFn(responder) {
  return function mockRequest(urlObj, reqOpts, onResponse) {
    const req = new EventEmitter();
    req.destroyed = false;
    req.destroy = () => { req.destroyed = true; };
    req.end = () => {
      process.nextTick(() => {
        if (req.destroyed) return;
        const spec = responder(urlObj, reqOpts);
        if (spec.error) {
          req.emit('error', spec.error);
          return;
        }
        const res = new EventEmitter();
        res.statusCode = spec.statusCode || 200;
        res.headers = spec.headers || {};
        res.destroyed = false;
        res.resume = () => {};
        res.destroy = () => {
          res.destroyed = true;
          res.emit('close');
        };
        onResponse(res);
        process.nextTick(() => {
          if (res.destroyed) return;
          const chunks = Array.isArray(spec.chunks)
            ? spec.chunks
            : (spec.body != null ? [Buffer.isBuffer(spec.body) ? spec.body : Buffer.from(String(spec.body), 'utf8')] : []);
          for (const chunk of chunks) {
            if (res.destroyed) return;
            res.emit('data', chunk);
          }
          if (!res.destroyed) {
            res.emit('end');
            res.emit('close');
          }
        });
      });
    };
    return req;
  };
}

test('doctor uses lyric-only search for both discovery and warm reuse and passes the full candidate to getLyric', async () => {
  const source = `module.exports = {
    platform: 'lyrics', supportedSearchType: ['lyric'],
    search(query, page, type) {
      if (type !== 'lyric') throw Error('unexpected ' + type);
      if (page === 1) return { data: [], isEnd: false };
      return { data: [{ id: 7, title: query, artist: 'Singer', _key: 42 }] };
    },
    getLyric(song) {
      if (song._key !== 42 || song.title !== 'Title') throw Error('wrong candidate');
      return { rawLrc: 'one\\ntwo' };
    },
    getMediaSource() { throw Error('lyric candidates must not be played'); }
  }`;
  const result = await runPluginDoctor(source, { query: 'Title', createRunner: createHostRunner });
  assert.equal(result.ok, true);
  assert.deepEqual(result.check.warnings, []);
  const step = result.steps.find(s => s.name.includes('歌词搜索'));
  assert.equal(step.status, 'pass');
  assert.match(step.detail, /rawLrc \(2 行\)/);
  assert.ok(!result.coverage.checked.includes('getMediaSource'));
  assert.ok(!result.coverage.uncovered.some(note => note.includes('lyric')));
});

test('doctor checks static tier links and requires explicit lyric declaration in supportedSearchType', async () => {
  const source = `module.exports = {
    platform: 'direct',
    search(query, page, type) {
      return { data: [{ id: type, title: query, artist: 'Singer',
        url: 'https://music.example.test/song',
        qualities: { high: { url: 'https://music.example.test/high' } }
      }] };
    },
    getLyric(song) { return { rawLrc: song.id }; }
  }`;
  const probes = [];
  const result = await runPluginDoctor(source, {
    createRunner: createHostRunner,
    probeFn: async url => { probes.push(url); return 'ok'; }
  });
  assert.equal(result.ok, true);
  assert.deepEqual(probes, ['https://music.example.test/high']);
  assert.ok(!result.coverage.checked.includes('search(lyric,page=1)'));
  assert.ok(result.coverage.checked.includes('静态直链'));
  assert.equal(result.check.metadata.media, false);
});

test('doctor rejects lyric text in place of song candidates and skips disabled getLyric', async () => {
  const source = `module.exports = {
    platform: 'malformed', supportedSearchType: ['lyric'],
    search() { return { data: ['text', { rawLrc: 'invalid candidate' }] }; },
    getLyric() { throw Error('no valid candidate'); }
  };`;
  const result = await runPluginDoctor(source, { createRunner: createHostRunner });
  assert.equal(result.ok, false);
  assert.ok(result.steps.some(s => s.errors.some(message => message.includes('id 和 title'))));
  assert.ok(!result.coverage.checked.includes('getLyric(lyric 候选)'));
  const disabled = await runPluginDoctor(source + 'module.exports.capabilities = { lyric: false };', {
    createRunner: createHostRunner,
  });
  assert.equal(disabled.ok, true);
  assert.ok(!disabled.coverage.checked.includes('search(lyric,page=1)'));
});

test('doctor <plugin.js> --login runs login FIRST, carries cookies + variables into doctor, and reports distinct login/doctor/uncovered sections', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-cli-doc-login-'));
  const srv = await startMockMusicServer();
  const pluginPath = path.join(tmpDir, 'mock-auth-plugin.js');
  const pluginSource = buildAuthPluginSource(srv.baseUrl);
  fs.writeFileSync(pluginPath, pluginSource, 'utf8');
  const expectedSha = crypto.createHash('sha256').update(pluginSource, 'utf8').digest('hex');

  try {
    const res = await runCli([
      'doctor', pluginPath, '--login', '--interval', '50', '--no-qr-terminal', '--json',
    ], { cwd: tmpDir });

    assert.equal(res.code, 0, `expected exit 0, got ${res.code}\nstderr:\n${res.stderr}\nstdout:\n${res.stdout}`);
    const out = JSON.parse(res.stdout);

    assert.equal(out.ok, true);
    assert.equal(out.plugin.sha256, expectedSha);
    assert.equal(out.login.outcome, 'confirmed');
    assert.equal(out.login.loginOk, true);
    assert.equal(out.login.postLoginVerified, true);
    assert.equal(out.login.accountInfoStatus, 'authenticated');
    assert.equal(out.login.accountFeeds.getUserPlaylists.ok, true);
    assert.equal(out.login.accountFeeds.getPersonalRadar.ok, true);

    assert.equal(out.doctor.ok, true);
    assert.ok(Array.isArray(out.doctor.steps) && out.doctor.steps.length >= 4);
    assert.ok(Array.isArray(out.doctor.coverage.uncovered) && out.doctor.coverage.uncovered.length > 0);
    assert.ok(out.doctor.coverage.uncovered.some((u) => u.includes('翻页')));
    assert.ok(out.doctor.coverage.uncovered.some((u) => u.includes('Media3')));

    // Verify execution order: /qr/create and /qr/poll MUST precede /search
    const pollIdx = srv.callLog.findIndex((c) => c.path === '/qr/poll');
    const searchIdx = srv.callLog.findIndex((c) => c.path === '/search');
    assert.ok(pollIdx >= 0 && searchIdx > pollIdx, 'login polling must execute before doctor search');

    // Verify cookies AND variables carried into doctor's authenticated calls
    const searchCall = srv.callLog[searchIdx];
    assert.ok(searchCall.cookie.includes('sid=sess_ok'), 'CookieJar sid must carry into doctor');
    assert.equal(searchCall.token, 'tok_secret_99', 'merged variables apiToken must carry into doctor');
  } finally {
    await srv.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('doctor <plugin.js> --login aborts with exit code 1 and skips doctor if login fails', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-cli-doc-login-fail-'));
  const srv = await startMockMusicServer({ failLogin: true });
  const pluginPath = path.join(tmpDir, 'mock-auth-plugin.js');
  fs.writeFileSync(pluginPath, buildAuthPluginSource(srv.baseUrl), 'utf8');

  try {
    const res = await runCli([
      'doctor', pluginPath, '--login', '--interval', '50', '--no-qr-terminal', '--json',
    ], { cwd: tmpDir });

    assert.equal(res.code, 1);
    const out = JSON.parse(res.stdout);
    assert.equal(out.ok, false);
    assert.equal(out.login.outcome, 'failed');
    assert.equal(out.login.postLoginVerified, false);
    assert.equal(out.doctor, null);
    assert.equal(srv.callLog.some((c) => c.path === '/search'), false, 'doctor must not run when login fails');
  } finally {
    await srv.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('account feed failure after confirmed login sets postLoginVerified=false and CLI exits with code 1 (NOT 0)', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-cli-feed-fail-'));
  const srv = await startMockMusicServer({ failPlaylists: true });
  const pluginPath = path.join(tmpDir, 'mock-auth-plugin.js');
  const source = buildAuthPluginSource(srv.baseUrl);
  fs.writeFileSync(pluginPath, source, 'utf8');

  try {
    // 1. Direct programmatic check of runLoginDiagnostics
    const runner = createHostRunner(source);
    const desc = await runner.call('describe', [], {});
    assert.equal(desc.ok, true);
    const loginRes = await runLoginDiagnostics(runner, desc.value, {}, {
      intervalMs: 50,
      renderQr: false,
      log: () => {},
    });
    assert.equal(loginRes.outcome, 'confirmed');
    assert.equal(loginRes.loginOk, true);
    assert.equal(loginRes.accountInfoOk, true);
    assert.equal(loginRes.accountFeedsOk, false);
    assert.equal(loginRes.postLoginVerified, false);
    assert.equal(loginRes.accountFeeds.getUserPlaylists.ok, false);

    // 2. Standalone CLI `--login` MUST exit with code 1
    srv.state.pollCount = 0;
    const standaloneCli = await runCli([
      pluginPath, '--login', '--interval', '50', '--no-qr-terminal',
    ], { cwd: tmpDir });
    assert.equal(standaloneCli.code, 1, 'standalone --login must exit 1 when account feed fails post-login');

    // 3. `doctor --login --json` MUST report postLoginVerified:false and exit with code 1
    srv.state.pollCount = 0;
    const doctorCli = await runCli([
      'doctor', pluginPath, '--login', '--interval', '50', '--no-qr-terminal', '--json',
    ], { cwd: tmpDir });
    assert.equal(doctorCli.code, 1, 'doctor --login must exit 1 when postLoginVerified is false');
    const out = JSON.parse(doctorCli.stdout);
    assert.equal(out.ok, false);
    assert.equal(out.login.outcome, 'confirmed');
    assert.equal(out.login.postLoginVerified, false);
    assert.equal(out.login.accountFeedsOk, false);
  } finally {
    await srv.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('--session <tmpfile> persists cookies + variables with mode 0600 and reloads them on a subsequent doctor run without --login', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-cli-session-'));
  const srv = await startMockMusicServer();
  const pluginPath = path.join(tmpDir, 'mock-auth-plugin.js');
  const sessionPath = path.join(tmpDir, 'saved-session.json');
  fs.writeFileSync(pluginPath, buildAuthPluginSource(srv.baseUrl), 'utf8');

  try {
    // Run 1: login and persist session
    const run1 = await runCli([
      'doctor', pluginPath, '--login', '--session', sessionPath, '--interval', '50', '--no-qr-terminal', '--json',
    ], { cwd: tmpDir });
    assert.equal(run1.code, 0, `run1 failed: ${run1.stderr}`);
    assert.equal(fs.existsSync(sessionPath), true);

    if (process.platform !== 'win32') {
      const mode = fs.statSync(sessionPath).mode & 0o777;
      assert.equal(mode, 0o600, `expected session file mode 0600, got 0${mode.toString(8)}`);
    }

    const saved = JSON.parse(fs.readFileSync(sessionPath, 'utf8'));
    assert.equal(saved.variables.apiToken, 'tok_secret_99');
    assert.equal(saved.variables.uid, 'u_42');
    assert.ok(Array.isArray(saved.cookies) && saved.cookies.some((c) => c.name === 'sid' && c.value === 'sess_ok'));
    assert.ok(typeof saved.updatedAt === 'string' && saved.updatedAt.length > 0);

    // Reset call log and run doctor WITHOUT --login, loading --session
    srv.callLog.length = 0;
    const run2 = await runCli([
      'doctor', pluginPath, '--session', sessionPath, '--json',
    ], { cwd: tmpDir });
    assert.equal(run2.code, 0, `run2 failed: ${run2.stderr}\n${run2.stdout}`);

    const out2 = JSON.parse(run2.stdout);
    assert.equal(out2.ok, true);
    const accStep = out2.steps.find((s) => s.name.includes('getAccountInfo'));
    assert.ok(accStep, 'getAccountInfo step should exist');
    assert.equal(accStep.status, 'pass');
    assert.ok(accStep.detail.includes('status=authenticated'), `expected authenticated, got ${accStep.detail}`);

    const plStep = out2.steps.find((s) => s.name.includes('账号歌单'));
    assert.ok(plStep && plStep.status === 'pass', 'getUserPlaylists should pass using reloaded session');
    const radarStep = out2.steps.find((s) => s.name.includes('私人雷达'));
    assert.ok(radarStep && radarStep.status === 'pass', 'getPersonalRadar should pass using reloaded session');

    // Verify server received both cookie and token on run2 without needing QR confirmation
    const authedAccCall = srv.callLog.find((c) => c.path === '/account/info');
    assert.ok(authedAccCall.cookie.includes('sid=sess_ok'));
    assert.equal(authedAccCall.token, 'tok_secret_99');
  } finally {
    await srv.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('warm-module reuse mode (warm:true) catches stateful pollution while strict mode (warm:false) catches stateless violations', async () => {
  // Plugin A: accumulates search results in a module-level array -> pollutes on warm reuse!
  const pollutedPlugin = `'use strict';
const leakedResults = [];
module.exports = {
  platform: 'StatefulPolluter',
  version: '1.0.0',
  supportedSearchType: ['music'],
  supportedQualities: ['standard'],
  async search(query, page, type) {
    leakedResults.push({ id: 'track-1', title: 'Song 1', artist: 'Artist', duration: 200 });
    return { isEnd: true, data: leakedResults.slice() };
  },
  async getMediaSource() {
    return { url: 'https://example.com/a.mp3' };
  },
};
`;

  // Strict runner reloads module every call, so both calls return 1 track
  const strictRunner = createHostRunner(pollutedPlugin, { warm: false });
  const s1 = await strictRunner.call('search', ['test', 1, 'music'], {});
  const s2 = await strictRunner.call('search', ['test', 1, 'music'], {});
  assert.equal(s1.ok, true);
  assert.equal(s2.ok, true);
  assert.equal(s1.value.data.length, 1);
  assert.equal(s2.value.data.length, 1);

  // Warm runner reuses module, exposing duplicate accumulation on 2nd call
  const warmRunner = createHostRunner(pollutedPlugin, { warm: true });
  const w1 = await warmRunner.call('search', ['test', 1, 'music'], {});
  const w2 = await warmRunner.call('search', ['test', 1, 'music'], {});
  assert.equal(w1.ok, true);
  assert.equal(w2.ok, true);
  assert.equal(w1.value.data.length, 1);
  assert.equal(w2.value.data.length, 2, 'warm runner must preserve module state across calls');

  // runPluginDoctor catches this automatically via its warmReuse step
  const docRes = await runPluginDoctor(pollutedPlugin, {
    createRunner: (src, opts) => createHostRunner(src, opts),
  });
  assert.equal(docRes.ok, false, 'doctor must fail when warmReuse detects module state pollution');
  const warmStep = docRes.steps.find((s) => s.name.includes('warmReuse'));
  assert.ok(warmStep, 'warmReuse step must be present');
  assert.equal(warmStep.status, 'fail');
  assert.ok(warmStep.errors.some((e) => e.includes('重复曲目') || e.includes('污染')));

  // Plugin B: relies on module-level memory across getLoginSession -> pollLoginStatus (stateless violation)
  const statelessViolator = `'use strict';
let inMemoryToken = '';
module.exports = {
  platform: 'StatelessViolator',
  version: '1.0.0',
  async getLoginSession() {
    inMemoryToken = 'ephemeral-secret';
    return { session: 's1', qrText: 'https://example.com/qr/s1' };
  },
  async pollLoginStatus() {
    if (!inMemoryToken) throw new Error('丢失内存登录态');
    return { state: 'pending' };
  },
};
`;

  // Warm mode masks the bug (succeeds)
  const warmB = createHostRunner(statelessViolator, { warm: true });
  assert.equal((await warmB.call('getLoginSession', [''], {})).ok, true);
  assert.equal((await warmB.call('pollLoginStatus', ['s1'], {})).ok, true);

  // Strict mode (warm: false) catches the stateless violation!
  const strictB = createHostRunner(statelessViolator, { warm: false });
  assert.equal((await strictB.call('getLoginSession', [''], {})).ok, true);
  const pollStrict = await strictB.call('pollLoginStatus', ['s1'], {});
  assert.equal(pollStrict.ok, false);
  assert.match(pollStrict.error, /丢失内存登录态/);
});

test('remote URL loading enforces --allow-remote, HTTPS-only, non-HTML, <=1 MiB, and reports exact SHA-256', async () => {
  // 1. Rejected without allowRemote
  await assert.rejects(
    () => loadPluginSource('https://plugins.example.com/demo.js'),
    /--allow-remote/
  );

  // 2. Rejected for http:// even with allowRemote: true
  await assert.rejects(
    () => loadPluginSource('http://plugins.example.com/demo.js', { allowRemote: true }),
    /禁止使用明文 http:\/\//
  );

  // 3. CLI rejects https:// without --allow-remote and rejects http:// even with --allow-remote
  const cliNoFlag = await runCli(['check', 'https://plugins.example.com/demo.js']);
  assert.equal(cliNoFlag.code, 1);
  assert.match(cliNoFlag.stderr, /--allow-remote/);

  const cliHttp = await runCli(['check', 'http://plugins.example.com/demo.js', '--allow-remote']);
  assert.equal(cliHttp.code, 1);
  assert.match(cliHttp.stderr, /http:\/\//);

  // 4. Rejected for HTML error page (DOCTYPE & text/html)
  await assert.rejects(
    () => loadPluginSource('https://plugins.example.com/not-js.js', {
      allowRemote: true,
      requestFn: makeMockHttpsRequestFn(() => ({
        statusCode: 200,
        headers: { 'content-type': 'text/html; charset=utf-8' },
        body: '<!DOCTYPE html><html><body>404 Not Found</body></html>',
      })),
    }),
    /HTML 页面/
  );

  // 5. Rejected for > 1 MiB (both declared Content-Length and streamed body)
  await assert.rejects(
    () => loadPluginSource('https://plugins.example.com/huge-header.js', {
      allowRemote: true,
      requestFn: makeMockHttpsRequestFn(() => ({
        statusCode: 200,
        headers: { 'content-length': String(MAX_PLUGIN_BYTES + 1) },
        body: '',
      })),
    }),
    /文件过大/
  );

  await assert.rejects(
    () => loadPluginSource('https://plugins.example.com/huge-stream.js', {
      allowRemote: true,
      requestFn: makeMockHttpsRequestFn(() => ({
        statusCode: 200,
        headers: { 'content-type': 'application/javascript' },
        chunks: [Buffer.alloc(600 * 1024, 0x61), Buffer.alloc(600 * 1024, 0x62)],
      })),
    }),
    /文件过大/
  );

  // 6. Rejected for binary null bytes & HTTPS -> HTTP downgrade redirect
  await assert.rejects(
    () => loadPluginSource('https://plugins.example.com/bin.js', {
      allowRemote: true,
      requestFn: makeMockHttpsRequestFn(() => ({
        statusCode: 200,
        body: Buffer.from([0x61, 0x00, 0x62]),
      })),
    }),
    /二进制空字节/
  );

  await assert.rejects(
    () => loadPluginSource('https://plugins.example.com/downgrade.js', {
      allowRemote: true,
      requestFn: makeMockHttpsRequestFn(() => ({
        statusCode: 302,
        headers: { location: 'http://insecure.example.com/p.js' },
      })),
    }),
    /仅允许使用 https:\/\//
  );

  // 7. Accepted for valid mocked HTTPS JS (with HTTPS redirect + gzip) and returns exact SHA-256
  const validJs = "module.exports = { platform: 'RemoteOK', version: '1.0.0' };\n";
  const expectedSha = crypto.createHash('sha256').update(validJs, 'utf8').digest('hex');
  const loaded = await loadPluginSource('https://plugins.example.com/redirect.js', {
    allowRemote: true,
    requestFn: makeMockHttpsRequestFn((urlObj) => {
      if (urlObj.pathname === '/redirect.js') {
        return {
          statusCode: 302,
          headers: { location: 'https://cdn.example.com/final-remote.js' },
        };
      }
      return {
        statusCode: 200,
        headers: {
          'content-type': 'application/javascript',
          'content-encoding': 'gzip',
        },
        body: zlib.gzipSync(Buffer.from(validJs, 'utf8')),
      };
    }),
  });

  assert.equal(loaded.isRemote, true);
  assert.equal(loaded.label, 'final-remote.js');
  assert.equal(loaded.location, 'https://cdn.example.com/final-remote.js');
  assert.equal(loaded.source, validJs);
  assert.equal(loaded.sha256, expectedSha);
  assert.equal(loaded.bytes, Buffer.byteLength(validJs, 'utf8'));
});

test('standalone execution works when run from cwd = os.tmpdir() with zero repo-relative path assumptions', async () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-cli-standalone-'));
  const srv = await startMockMusicServer();
  const pluginPath = path.join(tmpDir, 'standalone-plugin.js');
  const simplePlugin = `'use strict';
const axios = require('axios');
module.exports = {
  platform: 'StandaloneDemo',
  version: '2.0.0',
  supportedSearchType: ['music'],
  supportedQualities: ['standard'],
  async search(query, page) {
    const r = await axios.get(${JSON.stringify(srv.baseUrl)} + '/search?q=' + encodeURIComponent(query) + '&page=' + page);
    return r.data;
  },
  async getMediaSource(song, q) {
    const r = await axios.get(${JSON.stringify(srv.baseUrl)} + '/media?id=' + encodeURIComponent(song.id) + '&q=' + q);
    return r.data;
  },
};
`;
  fs.writeFileSync(pluginPath, simplePlugin, 'utf8');
  const expectedSha = crypto.createHash('sha256').update(simplePlugin, 'utf8').digest('hex');

  try {
    const verRes = await runCli(['--version'], { cwd: os.tmpdir() });
    assert.equal(verRes.code, 0, verRes.stderr);
    assert.match(verRes.stdout, /prismaura v\d+\.\d+\.\d+/);

    const checkRes = await runCli(['check', pluginPath, '--json'], { cwd: os.tmpdir() });
    assert.equal(checkRes.code, 0, `check failed from tmpdir: ${checkRes.stderr}\n${checkRes.stdout}`);
    const checkJson = JSON.parse(checkRes.stdout);
    assert.equal(checkJson.ok, true);
    assert.equal(checkJson.sha256, expectedSha);
    assert.equal(checkJson.metadata.platform, 'StandaloneDemo');

    const docRes = await runCli(['doctor', pluginPath, '--json'], { cwd: os.tmpdir() });
    assert.equal(docRes.code, 0, `doctor failed from tmpdir: ${docRes.stderr}\n${docRes.stdout}`);
    const docJson = JSON.parse(docRes.stdout);
    assert.equal(docJson.ok, true);
    assert.equal(docJson.sha256, expectedSha);
    assert.ok(Array.isArray(docJson.steps) && docJson.steps.length >= 2);
    assert.ok(Array.isArray(docJson.coverage.uncovered) && docJson.coverage.uncovered.length > 0);
  } finally {
    await srv.close();
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});
