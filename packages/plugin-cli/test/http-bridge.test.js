'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const zlib = require('node:zlib');
const contract = require('./http-bridge-contract.json');
const {
  createHttpBridge,
  normalizeAcceptEncoding,
  MAX_BODY_BYTES,
  MAX_REDIRECTS,
} = require('../src/http-bridge.js');

function startServer(handler) {
  return new Promise((resolve, reject) => {
    const server = http.createServer(handler);
    server.on('error', reject);
    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      resolve({
        server,
        port: addr.port,
        baseUrl: `http://127.0.0.1:${addr.port}`,
        close: () => new Promise((done) => {
          server.closeAllConnections?.();
          server.close(() => done());
        }),
      });
    });
  });
}

test('http-bridge constants match contract fixture', () => {
  assert.equal(MAX_BODY_BYTES, contract.limits.maxBodyBytes);
  assert.equal(MAX_REDIRECTS, contract.limits.maxRedirects);
});

test('total wall-clock timeout aborts slow dripping response (~1000ms, NOT after 1600ms+)', async () => {
  const timers = new Set();
  const srv = await startServer((req, res) => {
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    let count = 0;
    const interval = setInterval(() => {
      count++;
      if (res.destroyed || count > 10) {
        clearInterval(interval);
        timers.delete(interval);
        if (!res.destroyed) res.end();
        return;
      }
      res.write('x');
    }, 200);
    timers.add(interval);
    req.on('close', () => {
      clearInterval(interval);
      timers.delete(interval);
    });
  });

  try {
    const traces = [];
    const bridge = createHttpBridge({ recordTrace: (type, detail) => traces.push({ type, detail }) });
    const started = Date.now();
    const res = await bridge.request({
      url: `${srv.baseUrl}/drip`,
      method: 'GET',
      timeout: contract.limits.minTimeoutMs,
    });
    const elapsed = Date.now() - started;

    assert.equal(res.ok, false, 'slow dripping stream must fail instead of succeeding');
    assert.equal(res.error, contract.errors.timeout);
    assert.ok(elapsed >= 850, `timeout fired too early: ${elapsed}ms`);
    assert.ok(elapsed < 1550, `total wall-clock timeout exceeded budget: ${elapsed}ms`);
    assert.equal(bridge.inFlightCount(), 0, 'in-flight request map must be cleaned up');
    assert.ok(traces.some((t) => t.type === 'HTTP_ERR' && t.detail.error === contract.errors.timeout));
  } finally {
    for (const t of timers) clearInterval(t);
    await srv.close();
  }
});

test('multi-hop redirects share ONE total wall-clock timeout budget', async () => {
  let hopsHit = 0;
  const pendingTimers = new Set();
  const srv = await startServer((req, res) => {
    const match = /^\/hop\/(\d+)$/.exec(req.url || '');
    if (match) {
      const hop = Number(match[1]);
      hopsHit++;
      const timer = setTimeout(() => {
        pendingTimers.delete(timer);
        if (res.destroyed) return;
        if (hop < 4) {
          res.writeHead(302, { Location: `/hop/${hop + 1}` });
          res.end();
        } else {
          res.writeHead(200, { 'Content-Type': 'text/plain' });
          res.end('should-not-arrive');
        }
      }, 400);
      pendingTimers.add(timer);
      return;
    }
    if (req.url === '/fast/0') {
      res.writeHead(302, { Location: '/fast/1' });
      res.end();
      return;
    }
    if (req.url === '/fast/1') {
      res.writeHead(302, { Location: '/fast/2' });
      res.end();
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end('fast-ok');
  });

  try {
    const bridge = createHttpBridge();

    // Slow multi-hop: 4 hops x 400ms = 1600ms > 1000ms budget -> MUST timeout around ~1000ms
    const started = Date.now();
    const slowRes = await bridge.request({
      url: `${srv.baseUrl}/hop/0`,
      method: 'GET',
      timeout: 1000,
    });
    const elapsed = Date.now() - started;

    assert.equal(slowRes.ok, false);
    assert.equal(slowRes.error, contract.errors.timeout);
    assert.ok(elapsed >= 850 && elapsed < 1550, `multi-hop timeout took ${elapsed}ms`);
    assert.ok(hopsHit < 5, `expected redirect chain to abort before completion, hit ${hopsHit} hops`);
    assert.equal(bridge.inFlightCount(), 0);

    // Fast multi-hop within budget succeeds
    const fastRes = await bridge.request({
      url: `${srv.baseUrl}/fast/0`,
      method: 'GET',
      timeout: 2000,
    });
    assert.equal(fastRes.ok, true);
    assert.equal(fastRes.status, 200);
    assert.equal(fastRes.body, 'fast-ok');
    assert.equal(fastRes.url, `${srv.baseUrl}/fast/2`);
  } finally {
    for (const t of pendingTimers) clearTimeout(t);
    await srv.close();
  }
});

test('cross-origin redirect strips explicit Cookie, Authorization, and custom Host; same-origin merges jar + explicit Cookie', async () => {
  let targetHeaders = null;
  let sameOriginHeaders = null;

  const targetSrv = await startServer((req, res) => {
    targetHeaders = Object.assign({}, req.headers);
    res.writeHead(200, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify({ ok: true }));
  });

  const originSrv = await startServer((req, res) => {
    if (req.url === '/cross') {
      res.writeHead(302, {
        Location: `${targetSrv.baseUrl}/landed`,
        'Set-Cookie': 'origin_sid=from_origin; Path=/',
      });
      res.end();
      return;
    }
    if (req.url === '/same-start') {
      res.writeHead(302, {
        Location: '/same-end',
        'Set-Cookie': 'jar_token=from_jar; Path=/',
      });
      res.end();
      return;
    }
    if (req.url === '/same-end') {
      sameOriginHeaders = Object.assign({}, req.headers);
      res.writeHead(200, { 'Content-Type': 'text/plain' });
      res.end('same-ok');
      return;
    }
    res.writeHead(404);
    res.end();
  });

  try {
    const traces = [];
    const bridge = createHttpBridge({
      rawDebug: true,
      recordTrace: (type, detail) => traces.push({ type, detail }),
    });

    // Cross-origin redirect (different port -> different origin)
    const crossRes = await bridge.request({
      url: `${originSrv.baseUrl}/cross`,
      method: 'GET',
      headers: {
        Cookie: 'explicit_secret=topsecret',
        Authorization: 'Bearer super_secret_jwt',
        Host: 'spoof.invalid.example',
      },
    });
    assert.equal(crossRes.ok, true);
    assert.equal(crossRes.status, 200);
    assert.equal(targetHeaders.cookie, undefined, 'explicit Cookie must be stripped on cross-origin redirect');
    assert.equal(targetHeaders.authorization, undefined, 'Authorization must be stripped on cross-origin redirect');
    assert.notEqual(targetHeaders.host, 'spoof.invalid.example', 'custom Host must be stripped on cross-origin redirect');
    const doneTrace = traces.find((t) => t.type === 'HTTP_DONE' && t.detail.url.includes('/landed'));
    assert.ok(doneTrace, 'HTTP_DONE trace should exist for redirected request');
    assert.equal(doneTrace.detail.cookieSource, contract.crossOriginRedirect.cookieSource);
    assert.ok(doneTrace.detail.cookieWarning, 'cookieWarning should be emitted on cross-origin Cookie strip');

    // Same-origin redirect merges CookieJar + explicit headers.Cookie
    const sameRes = await bridge.request({
      url: `${originSrv.baseUrl}/same-start`,
      method: 'GET',
      headers: {
        Cookie: 'explicit_key=val1',
      },
    });
    assert.equal(sameRes.ok, true);
    assert.equal(sameRes.body, 'same-ok');
    assert.ok(sameOriginHeaders.cookie.includes('jar_token=from_jar'), 'same-origin must carry jar cookie');
    assert.ok(sameOriginHeaders.cookie.includes('explicit_key=val1'), 'same-origin must preserve explicit cookie');
  } finally {
    await originSrv.close();
    await targetSrv.close();
  }
});

test('Accept-Encoding normalization matches all contract fixture cases and transparently decodes gzip', async () => {
  for (const tc of contract.acceptEncodingCases) {
    assert.equal(
      normalizeAcceptEncoding(tc.raw, tc.hasRange),
      tc.expected,
      `normalizeAcceptEncoding failed for case: ${tc.name}`
    );
  }

  const seenHeaders = [];
  const srv = await startServer((req, res) => {
    seenHeaders.push({ url: req.url, ae: req.headers['accept-encoding'], range: req.headers.range });
    if (req.url === '/gzip') {
      const zipped = zlib.gzipSync(Buffer.from('hello-compressed-body', 'utf8'));
      res.writeHead(200, {
        'Content-Type': 'text/plain',
        'Content-Encoding': 'gzip',
        'Content-Length': String(zipped.length),
      });
      res.end(zipped);
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end('plain');
  });

  try {
    const bridge = createHttpBridge();

    const r1 = await bridge.request({ url: `${srv.baseUrl}/gzip`, headers: { 'Accept-Encoding': 'br, zstd' } });
    assert.equal(r1.ok, true);
    assert.equal(r1.body, 'hello-compressed-body');
    assert.equal(r1.headers['content-encoding'], undefined, 'content-encoding stripped after transparent decode');
    assert.equal(r1.headers['content-length'], undefined, 'content-length stripped after transparent decode');
    assert.equal(seenHeaders[0].ae, 'gzip');

    const r2 = await bridge.request({ url: `${srv.baseUrl}/range`, headers: { Range: 'bytes=0-10', 'Accept-Encoding': 'gzip' } });
    assert.equal(r2.ok, true);
    assert.equal(seenHeaders[1].ae, undefined, 'Accept-Encoding omitted when Range is present');

    const r3 = await bridge.request({ url: `${srv.baseUrl}/id`, headers: { 'Accept-Encoding': 'identity' } });
    assert.equal(r3.ok, true);
    assert.equal(seenHeaders[2].ae, 'identity');
  } finally {
    await srv.close();
  }
});

test('4 MiB body cap enforces declared Content-Length, chunked streaming, gzip decompression, and request body limits', async () => {
  const srv = await startServer((req, res) => {
    if (req.url === '/declared-big') {
      res.writeHead(200, {
        'Content-Type': 'application/octet-stream',
        'Content-Length': String(MAX_BODY_BYTES + 1),
      });
      res.end();
      return;
    }
    if (req.url === '/chunked-big') {
      res.writeHead(200, { 'Content-Type': 'application/octet-stream' });
      const chunk = Buffer.alloc(512 * 1024, 0x61);
      let written = 0;
      function pump() {
        while (!res.destroyed && written <= MAX_BODY_BYTES + 512 * 1024) {
          written += chunk.length;
          if (!res.write(chunk)) {
            res.once('drain', pump);
            return;
          }
        }
        if (!res.destroyed) res.end();
      }
      pump();
      return;
    }
    if (req.url === '/gzip-bomb') {
      const zeros = Buffer.alloc(MAX_BODY_BYTES + 1024, 0x41);
      const zipped = zlib.gzipSync(zeros);
      res.writeHead(200, {
        'Content-Type': 'text/plain',
        'Content-Encoding': 'gzip',
        'Content-Length': String(zipped.length),
      });
      res.end(zipped);
      return;
    }
    if (req.url === '/exact-4m') {
      res.writeHead(200, { 'Content-Type': 'text/plain' });
      res.end(Buffer.alloc(MAX_BODY_BYTES, 0x62));
      return;
    }
    res.writeHead(404);
    res.end();
  });

  try {
    const bridge = createHttpBridge();

    const rDeclared = await bridge.request({ url: `${srv.baseUrl}/declared-big` });
    assert.equal(rDeclared.ok, false);
    assert.equal(rDeclared.error, contract.errors.responseTooLarge);

    const rChunked = await bridge.request({ url: `${srv.baseUrl}/chunked-big` });
    assert.equal(rChunked.ok, false);
    assert.equal(rChunked.error, contract.errors.responseTooLarge);

    const rBomb = await bridge.request({ url: `${srv.baseUrl}/gzip-bomb` });
    assert.equal(rBomb.ok, false);
    assert.equal(rBomb.error, contract.errors.responseTooLarge);

    const rExact = await bridge.request({ url: `${srv.baseUrl}/exact-4m` });
    assert.equal(rExact.ok, true);
    assert.equal(Buffer.byteLength(rExact.body, 'utf8'), MAX_BODY_BYTES);

    const rReqBig = await bridge.request({
      url: `${srv.baseUrl}/declared-big`,
      method: 'POST',
      body: 'a'.repeat(MAX_BODY_BYTES + 1),
    });
    assert.equal(rReqBig.ok, false);
    assert.equal(rReqBig.error, contract.errors.requestTooLarge);
    assert.equal(bridge.inFlightCount(), 0);
  } finally {
    await srv.close();
  }
});

test('abort cancellation cancels via AbortSignal and bridge.abort(netId)', async () => {
  let serverHits = 0;
  const openRes = new Set();
  const srv = await startServer((req, res) => {
    serverHits++;
    openRes.add(res);
    res.on('close', () => openRes.delete(res));
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.write('partial');
    // Intentionally never end to keep connection open until aborted
  });

  try {
    const bridge = createHttpBridge();

    // 1. Pre-aborted signal never hits server
    const preAborted = new AbortController();
    preAborted.abort();
    const rPre = await bridge.request({ url: `${srv.baseUrl}/never` }, { signal: preAborted.signal });
    assert.equal(rPre.ok, false);
    assert.equal(rPre.error, contract.errors.aborted);
    assert.equal(serverHits, 0);

    // 2. Abort in-flight request via AbortController
    const ac = new AbortController();
    const started = Date.now();
    setTimeout(() => ac.abort(), 120);
    const rAbort = await bridge.request(
      { url: `${srv.baseUrl}/hang`, timeout: 5000 },
      { signal: ac.signal }
    );
    const elapsed = Date.now() - started;
    assert.equal(rAbort.ok, false);
    assert.equal(rAbort.error, contract.errors.aborted);
    assert.ok(elapsed < 1000, `abort should resolve promptly, took ${elapsed}ms`);
    assert.equal(bridge.inFlightCount(), 0);

    // 3. Direct handleRequest + bridge.abort(netId) suppresses onComplete and cleans up
    let callbackCalled = false;
    bridge.handleRequest('req-manual-abort', { url: `${srv.baseUrl}/hang2`, timeout: 5000 }, () => {
      callbackCalled = true;
    });
    assert.equal(bridge.inFlightCount(), 1);
    await new Promise((r) => setTimeout(r, 80));
    assert.equal(bridge.abort('req-manual-abort'), true);
    assert.equal(bridge.abort('req-manual-abort'), false);
    assert.equal(bridge.inFlightCount(), 0);
    await new Promise((r) => setTimeout(r, 80));
    assert.equal(callbackCalled, false, 'aborted handleRequest must not fire onComplete');
  } finally {
    for (const r of openRes) { try { r.destroy(); } catch (_) {} }
    await srv.close();
  }
});
