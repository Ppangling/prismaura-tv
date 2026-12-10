'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const {
  generateQrMatrix,
  renderQrToTerminal,
  detectTerminalQrSupport,
  formatTerminalQrUnsupportedHint,
  detectImageExtension,
  saveQrArtifact,
} = require('../src/qr.js');

const VALID_BLOCK_CHARS_RE = /^[▀▄█ ]+$/;

function assertFinderPattern(modules, top, left) {
  for (let dr = 0; dr < 7; dr++) {
    for (let dc = 0; dc < 7; dc++) {
      const expected =
        dr === 0 || dr === 6 || dc === 0 || dc === 6 ||
        (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4);
      assert.equal(
        modules[top + dr][left + dc],
        expected,
        `finder pattern mismatch at (${top + dr}, ${left + dc})`
      );
    }
  }
}

test('generateQrMatrix builds valid ISO 18004 structure for short and long URLs', () => {
  const shortUrl = 'https://a.co/1';
  const mShort = generateQrMatrix(shortUrl);
  assert.equal(mShort.version, 1);
  assert.equal(mShort.size, 21);
  assert.equal(mShort.modules.length, 21);
  assertFinderPattern(mShort.modules, 0, 0);
  assertFinderPattern(mShort.modules, 0, 14);
  assertFinderPattern(mShort.modules, 14, 0);
  // Dark module at (4*version + 9, 8)
  assert.equal(mShort.modules[4 * mShort.version + 9][8], true);

  // Timing pattern alternates starting dark at index 8
  for (let i = 8; i < mShort.size - 8; i++) {
    assert.equal(mShort.modules[6][i], i % 2 === 0);
    assert.equal(mShort.modules[i][6], i % 2 === 0);
  }

  const longUrl = 'https://login.example.com/oauth2/qr/authorize?' +
    'client_id=prismaura_tv_living_room&session=9f8e7d6c5b4a3210fedcba9876543210' +
    '&scope=user_playlists+daily_recommend+personal_radar&ts=1734000000&sig=abcdef1234567890';
  const mLong = generateQrMatrix(longUrl);
  assert.ok(mLong.version >= 7 && mLong.version <= 14, `expected V7..V14, got V${mLong.version}`);
  assert.equal(mLong.size, 17 + mLong.version * 4);
  assertFinderPattern(mLong.modules, 0, 0);
  assertFinderPattern(mLong.modules, 0, mLong.size - 7);
  assertFinderPattern(mLong.modules, mLong.size - 7, 0);
  assert.equal(mLong.modules[4 * mLong.version + 9][8], true);

  assert.throws(() => generateQrMatrix(''), /不能为空/);
});

test('renderQrToTerminal produces uniform multi-line Unicode block art for short, long, and UTF-8 URLs', () => {
  const samples = [
    'https://x.io/qr',
    'https://passport.example.com/tv/qr?ticket=abc123def456ghi789jkl012mno345pqr678stu901vwx234&device=tv',
    'https://music.example.com/扫码登录?code=你好世界123456',
  ];

  for (const text of samples) {
    const matrix = generateQrMatrix(text);
    const art = renderQrToTerminal(text);
    const lines = art.split('\n');
    const expectedWidth = matrix.size + 4; // default quietZone = 2 on both sides
    const expectedLines = Math.ceil(expectedWidth / 2);

    assert.equal(lines.length, expectedLines, `unexpected line count for "${text}"`);
    for (const line of lines) {
      assert.equal(line.length, expectedWidth, `non-uniform row width for "${text}"`);
      assert.match(line, VALID_BLOCK_CHARS_RE);
    }
    // Default invert=true starts with solid bright border row (quiet zone)
    assert.equal(lines[0], '█'.repeat(expectedWidth));

    // invert=false starts with blank quiet zone
    const nonInverted = renderQrToTerminal(text, { invert: false, quietZone: 1 });
    const niLines = nonInverted.split('\n');
    assert.equal(niLines[0].length, matrix.size + 2);
    assert.ok(niLines.every((l) => VALID_BLOCK_CHARS_RE.test(l)));
    assert.notEqual(nonInverted, art);
  }
});

test('saveQrArtifact handles qrText, qrImageBase64 (PNG/JPG), and rejects data: URI prefix', () => {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'prism-qr-test-'));
  try {
    // 0. qrText without explicitQrOut generates terminalQr WITHOUT writing any temp .txt file to disk
    const resInline = saveQrArtifact({ qrText: 'https://login.example.com/q/inline' }, 'demo-no-disk');
    assert.equal(resInline.hasDataUriPrefix, false);
    assert.equal(resInline.qrImagePath, '');
    assert.equal(resInline.qrTextPath, '');
    assert.ok(resInline.terminalQr.includes('\n'));
    assert.equal(fs.existsSync(path.join(os.tmpdir(), 'prism-login-demo-no-disk-qr.txt')), false);

    // 1. qrText with explicitQrOut saves text file and attaches terminalQr
    const txtOut = path.join(tmpDir, 'login-qr.txt');
    const resText = saveQrArtifact({ qrText: 'https://login.example.com/q/42' }, 'demo', txtOut);
    assert.equal(resText.hasDataUriPrefix, false);
    assert.equal(resText.qrImagePath, '');
    assert.equal(resText.qrTextPath, txtOut);
    assert.equal(fs.readFileSync(txtOut, 'utf8'), 'https://login.example.com/q/42\n');
    assert.ok(resText.terminalQr.includes('\n'));
    assert.ok(resText.terminalQr.split('\n').every((l) => VALID_BLOCK_CHARS_RE.test(l)));

    // 2. qrImageBase64 with valid PNG header saves decoded binary image
    const pngBytes = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x01]);
    assert.equal(detectImageExtension(pngBytes), '.png');
    const pngOut = path.join(tmpDir, 'qr.png');
    const resPng = saveQrArtifact({ qrImageBase64: pngBytes.toString('base64') }, 'demo', pngOut);
    assert.equal(resPng.hasDataUriPrefix, false);
    assert.equal(resPng.qrImagePath, pngOut);
    assert.equal(resPng.qrTextPath, '');
    assert.deepEqual(fs.readFileSync(pngOut), pngBytes);

    // 3. JPEG magic detection when explicitQrOut is omitted
    const jpgBytes = Buffer.from([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10]);
    assert.equal(detectImageExtension(jpgBytes), '.jpg');
    const resJpg = saveQrArtifact({ qrImageBase64: jpgBytes.toString('base64') }, 'demo-jpg-test');
    try {
      assert.equal(resJpg.hasDataUriPrefix, false);
      assert.ok(resJpg.qrImagePath.endsWith('.jpg'));
      assert.deepEqual(fs.readFileSync(resJpg.qrImagePath), jpgBytes);
    } finally {
      if (resJpg.qrImagePath && fs.existsSync(resJpg.qrImagePath)) fs.unlinkSync(resJpg.qrImagePath);
    }

    // 4. data: URI prefix is rejected without writing any file
    const badOut = path.join(tmpDir, 'should-not-exist.png');
    const resBad = saveQrArtifact(
      { qrImageBase64: 'data:image/png;base64,' + pngBytes.toString('base64') },
      'demo',
      badOut
    );
    assert.equal(resBad.hasDataUriPrefix, true);
    assert.equal(resBad.qrImagePath, '');
    assert.equal(resBad.qrTextPath, '');
    assert.equal(fs.existsSync(badOut), false);
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
});

test('detectTerminalQrSupport checks TTY, TERM=dumb, terminal width, and --no-qr-terminal', () => {
  const art = renderQrToTerminal('https://login.example.com/q/tty-check');
  const width = art.split('\n')[0].length;

  const ok = detectTerminalQrSupport(art, { stream: { isTTY: true, columns: width + 10 }, env: { TERM: 'xterm-256color' } });
  assert.equal(ok.supported, true);
  assert.equal(ok.reason, '');

  const nonTty = detectTerminalQrSupport(art, { stream: { isTTY: false, columns: 120 }, env: { TERM: 'xterm-256color' } });
  assert.equal(nonTty.supported, false);
  assert.equal(nonTty.reason, 'not-tty');
  assert.match(formatTerminalQrUnsupportedHint(nonTty), /非交互式终端/);

  const dumb = detectTerminalQrSupport(art, { stream: { isTTY: true, columns: 120 }, env: { TERM: 'dumb' } });
  assert.equal(dumb.supported, false);
  assert.equal(dumb.reason, 'dumb-term');

  const narrow = detectTerminalQrSupport(art, { stream: { isTTY: true, columns: width - 4 }, env: { TERM: 'xterm-256color' } });
  assert.equal(narrow.supported, false);
  assert.equal(narrow.reason, 'too-narrow');
  assert.match(formatTerminalQrUnsupportedHint(narrow), new RegExp(String(width)));

  const disabled = detectTerminalQrSupport(art, { renderQr: false, stream: { isTTY: true, columns: 120 } });
  assert.equal(disabled.supported, false);
  assert.equal(disabled.reason, 'disabled');

  const failed = detectTerminalQrSupport('', { stream: { isTTY: true, columns: 120 } });
  assert.equal(failed.supported, false);
  assert.equal(failed.reason, 'encode-failed');
});
