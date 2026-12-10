'use strict';

const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

// ISO/IEC 18004 Table 9 (ECC Level L) & Annex E alignment coordinates for Versions 1-14.
const QR_VERSION_SPECS = [
  null,
  { ecPerBlock: 7, blocks: [[1, 19]], align: [] },
  { ecPerBlock: 10, blocks: [[1, 34]], align: [6, 18] },
  { ecPerBlock: 15, blocks: [[1, 55]], align: [6, 22] },
  { ecPerBlock: 20, blocks: [[1, 80]], align: [6, 26] },
  { ecPerBlock: 26, blocks: [[1, 108]], align: [6, 30] },
  { ecPerBlock: 18, blocks: [[2, 68]], align: [6, 34] },
  { ecPerBlock: 20, blocks: [[2, 78]], align: [6, 22, 38] },
  { ecPerBlock: 24, blocks: [[2, 97]], align: [6, 24, 42] },
  { ecPerBlock: 30, blocks: [[2, 116]], align: [6, 26, 46] },
  { ecPerBlock: 18, blocks: [[2, 68], [2, 69]], align: [6, 28, 50] },
  { ecPerBlock: 20, blocks: [[4, 81]], align: [6, 30, 54] },
  { ecPerBlock: 24, blocks: [[2, 92], [2, 93]], align: [6, 32, 58] },
  { ecPerBlock: 26, blocks: [[4, 107]], align: [6, 34, 62] },
  { ecPerBlock: 30, blocks: [[3, 115], [1, 116]], align: [6, 26, 46, 66] },
];

// GF(256) exp/log tables with primitive polynomial 0x11d (x^8 + x^4 + x^3 + x^2 + 1).
const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
(function initGaloisField() {
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
})();

function gfMul(a, b) {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function rsGeneratorPoly(degree) {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = new Array(poly.length + 1).fill(0);
    const factor = GF_EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], factor);
    }
    poly = next;
  }
  return poly;
}

function rsRemainder(data, ecLen) {
  const gen = rsGeneratorPoly(ecLen);
  const res = new Uint8Array(ecLen);
  for (let i = 0; i < data.length; i++) {
    const factor = data[i] ^ res[0];
    for (let j = 0; j < ecLen - 1; j++) res[j] = res[j + 1];
    res[ecLen - 1] = 0;
    if (factor !== 0) {
      for (let j = 0; j < ecLen; j++) res[j] ^= gfMul(gen[j + 1], factor);
    }
  }
  return res;
}

function totalDataCodewords(spec) {
  return spec.blocks.reduce((sum, [count, dataLen]) => sum + count * dataLen, 0);
}

function selectVersion(byteLen) {
  for (let v = 1; v < QR_VERSION_SPECS.length; v++) {
    const capacityBits = totalDataCodewords(QR_VERSION_SPECS[v]) * 8;
    const countBits = v <= 9 ? 8 : 16;
    if (4 + countBits + byteLen * 8 <= capacityBits) return v;
  }
  throw new Error(`QR 文本长度（${byteLen} 字节）超出内置 V1-V14 编码容量上限`);
}

function encodeDataCodewords(bytes, version) {
  const spec = QR_VERSION_SPECS[version];
  const dataCapacity = totalDataCodewords(spec);
  const totalBits = dataCapacity * 8;
  const bits = [];

  function pushBits(val, count) {
    for (let i = count - 1; i >= 0; i--) bits.push((val >>> i) & 1);
  }

  pushBits(0b0100, 4); // Byte mode
  pushBits(bytes.length, version <= 9 ? 8 : 16);
  for (let i = 0; i < bytes.length; i++) pushBits(bytes[i], 8);

  const term = Math.min(4, totalBits - bits.length);
  for (let i = 0; i < term; i++) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);

  const codewords = new Uint8Array(dataCapacity);
  let idx = 0;
  for (let i = 0; i < bits.length; i += 8) {
    let b = 0;
    for (let j = 0; j < 8; j++) b = (b << 1) | bits[i + j];
    codewords[idx++] = b;
  }
  const padBytes = [0xec, 0x11];
  let padIdx = 0;
  while (idx < dataCapacity) codewords[idx++] = padBytes[padIdx++ & 1];
  return codewords;
}

function buildFinalCodewords(dataCodewords, spec) {
  const dataBlocks = [];
  const ecBlocks = [];
  let offset = 0;
  for (const [count, dataLen] of spec.blocks) {
    for (let i = 0; i < count; i++) {
      const slice = dataCodewords.subarray(offset, offset + dataLen);
      offset += dataLen;
      dataBlocks.push(slice);
      ecBlocks.push(rsRemainder(slice, spec.ecPerBlock));
    }
  }

  const out = [];
  const maxDataLen = Math.max(...dataBlocks.map((b) => b.length));
  for (let i = 0; i < maxDataLen; i++) {
    for (const blk of dataBlocks) {
      if (i < blk.length) out.push(blk[i]);
    }
  }
  for (let i = 0; i < spec.ecPerBlock; i++) {
    for (const blk of ecBlocks) out.push(blk[i]);
  }
  return out;
}

function computeFormatBits(mask) {
  // ECC Level L = 01
  const data = (0b01 << 3) | (mask & 7);
  let rem = data << 10;
  for (let i = 14; i >= 10; i--) {
    if ((rem >>> i) & 1) rem ^= 0x537 << (i - 10);
  }
  return ((data << 10) | rem) ^ 0x5412;
}

function computeVersionBits(version) {
  let rem = version << 12;
  for (let i = 17; i >= 12; i--) {
    if ((rem >>> i) & 1) rem ^= 0x1f25 << (i - 12);
  }
  return (version << 12) | rem;
}

function createFunctionGrid(version) {
  const size = 17 + version * 4;
  const spec = QR_VERSION_SPECS[version];
  const modules = Array.from({ length: size }, () => new Array(size).fill(false));
  const reserved = Array.from({ length: size }, () => new Array(size).fill(false));

  function setFn(r, c, dark) {
    if (r < 0 || c < 0 || r >= size || c >= size) return;
    modules[r][c] = dark;
    reserved[r][c] = true;
  }

  // Finder patterns + 1-module white separator
  for (const [fr, fc] of [[0, 0], [0, size - 7], [size - 7, 0]]) {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const r = fr + dr;
        const c = fc + dc;
        if (r < 0 || c < 0 || r >= size || c >= size) continue;
        const inOuter = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const dark = inOuter && (
          dr === 0 || dr === 6 || dc === 0 || dc === 6 ||
          (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4)
        );
        setFn(r, c, dark);
      }
    }
  }

  // Timing patterns
  for (let i = 8; i < size - 8; i++) {
    const dark = (i % 2) === 0;
    if (!reserved[6][i]) setFn(6, i, dark);
    if (!reserved[i][6]) setFn(i, 6, dark);
  }

  // Alignment patterns
  const coords = spec.align;
  for (const ar of coords) {
    for (const ac of coords) {
      if (reserved[ar][ac]) continue;
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          const dist = Math.max(Math.abs(dr), Math.abs(dc));
          setFn(ar + dr, ac + dc, dist !== 1);
        }
      }
    }
  }

  // Dark module
  setFn(4 * version + 9, 8, true);

  // Reserve format info areas (filled after mask selection)
  for (let i = 0; i <= 8; i++) {
    if (i !== 6) {
      reserved[8][i] = true;
      reserved[i][8] = true;
    }
  }
  for (let i = size - 8; i < size; i++) {
    reserved[8][i] = true;
    if (i >= size - 7) reserved[i][8] = true;
  }

  // Version info areas (versions >= 7)
  if (version >= 7) {
    const verBits = computeVersionBits(version);
    for (let i = 0; i < 18; i++) {
      const dark = Boolean((verBits >>> i) & 1);
      const r = Math.floor(i / 3);
      const c = size - 11 + (i % 3);
      setFn(r, c, dark);
      setFn(c, r, dark);
    }
  }

  return { size, modules, reserved };
}

function placeDataBits(modules, reserved, codewords) {
  const size = modules.length;
  let bitIdx = 0;
  const totalBits = codewords.length * 8;
  let upward = true;

  for (let right = size - 1; right >= 1; right -= 2) {
    if (right === 6) right = 5;
    for (let step = 0; step < size; step++) {
      const r = upward ? (size - 1 - step) : step;
      for (let dx = 0; dx < 2; dx++) {
        const c = right - dx;
        if (reserved[r][c]) continue;
        let dark = false;
        if (bitIdx < totalBits) {
          dark = Boolean((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1);
          bitIdx++;
        }
        modules[r][c] = dark;
      }
    }
    upward = !upward;
  }
}

const MASK_FNS = [
  (r, c) => (r + c) % 2 === 0,
  (r) => r % 2 === 0,
  (_r, c) => c % 3 === 0,
  (r, c) => (r + c) % 3 === 0,
  (r, c) => (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0,
  (r, c) => ((r * c) % 2) + ((r * c) % 3) === 0,
  (r, c) => (((r * c) % 2) + ((r * c) % 3)) % 2 === 0,
  (r, c) => (((r + c) % 2) + ((r * c) % 3)) % 2 === 0,
];

function applyMaskAndFormat(baseModules, reserved, mask) {
  const size = baseModules.length;
  const fn = MASK_FNS[mask];
  const grid = baseModules.map((row, r) =>
    row.map((val, c) => (reserved[r][c] ? val : (fn(r, c) ? !val : val)))
  );

  const fmt = computeFormatBits(mask);
  const bit = (i) => Boolean((fmt >>> i) & 1);

  // Copy 1 (around top-left finder)
  const topLeftRow = [0, 1, 2, 3, 4, 5, 7, 8];
  for (let i = 0; i < topLeftRow.length; i++) grid[8][topLeftRow[i]] = bit(14 - i);
  const topLeftCol = [7, 5, 4, 3, 2, 1, 0];
  for (let i = 0; i < topLeftCol.length; i++) grid[topLeftCol[i]][8] = bit(6 - i);

  // Copy 2 (bottom-left vertical + top-right horizontal)
  for (let i = 0; i < 7; i++) grid[size - 1 - i][8] = bit(14 - i);
  for (let i = 0; i < 8; i++) grid[8][size - 8 + i] = bit(7 - i);

  return grid;
}

function evaluatePenalty(grid) {
  const size = grid.length;
  let penalty = 0;

  // N1: 5+ consecutive same-color modules in rows/cols
  for (let r = 0; r < size; r++) {
    let runColor = grid[r][0];
    let runLen = 1;
    for (let c = 1; c < size; c++) {
      if (grid[r][c] === runColor) {
        runLen++;
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5);
        runColor = grid[r][c];
        runLen = 1;
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5);
  }
  for (let c = 0; c < size; c++) {
    let runColor = grid[0][c];
    let runLen = 1;
    for (let r = 1; r < size; r++) {
      if (grid[r][c] === runColor) {
        runLen++;
      } else {
        if (runLen >= 5) penalty += 3 + (runLen - 5);
        runColor = grid[r][c];
        runLen = 1;
      }
    }
    if (runLen >= 5) penalty += 3 + (runLen - 5);
  }

  // N2: 2x2 same-color blocks
  for (let r = 0; r < size - 1; r++) {
    for (let c = 0; c < size - 1; c++) {
      const v = grid[r][c];
      if (v === grid[r][c + 1] && v === grid[r + 1][c] && v === grid[r + 1][c + 1]) {
        penalty += 3;
      }
    }
  }

  // N3: 1:1:3:1:1 finder-like pattern flanked by 4 light modules
  function isFinderLike(arr) {
    let count = 0;
    for (let i = 0; i <= arr.length - 11; i++) {
      const p1 = arr[i] && !arr[i + 1] && arr[i + 2] && arr[i + 3] && arr[i + 4] && !arr[i + 5] && arr[i + 6] &&
        !arr[i + 7] && !arr[i + 8] && !arr[i + 9] && !arr[i + 10];
      const p2 = !arr[i] && !arr[i + 1] && !arr[i + 2] && !arr[i + 3] &&
        arr[i + 4] && !arr[i + 5] && arr[i + 6] && arr[i + 7] && arr[i + 8] && !arr[i + 9] && arr[i + 10];
      if (p1 || p2) count++;
    }
    return count;
  }
  for (let r = 0; r < size; r++) penalty += isFinderLike(grid[r]) * 40;
  for (let c = 0; c < size; c++) {
    const col = new Array(size);
    for (let r = 0; r < size; r++) col[r] = grid[r][c];
    penalty += isFinderLike(col) * 40;
  }

  // N4: dark module balance around 50%
  let darkCount = 0;
  for (let r = 0; r < size; r++) {
    for (let c = 0; c < size; c++) {
      if (grid[r][c]) darkCount++;
    }
  }
  const percent = (darkCount * 100) / (size * size);
  const k = Math.floor(Math.abs(percent - 50) / 5);
  penalty += k * 10;

  return penalty;
}

/**
 * Generates an ISO/IEC 18004 Byte-mode QR matrix (ECC Level L, Versions 1-14).
 */
function generateQrMatrix(text) {
  const bytes = Buffer.from(String(text == null ? '' : text), 'utf8');
  if (bytes.length === 0) throw new Error('QR 文本不能为空');
  const version = selectVersion(bytes.length);
  const spec = QR_VERSION_SPECS[version];
  const dataCodewords = encodeDataCodewords(bytes, version);
  const finalCodewords = buildFinalCodewords(dataCodewords, spec);
  const { size, modules, reserved } = createFunctionGrid(version);
  placeDataBits(modules, reserved, finalCodewords);

  let bestMask = 0;
  let bestScore = Infinity;
  let bestGrid = null;
  for (let mask = 0; mask < 8; mask++) {
    const candidate = applyMaskAndFormat(modules, reserved, mask);
    const score = evaluatePenalty(candidate);
    if (score < bestScore) {
      bestScore = score;
      bestMask = mask;
      bestGrid = candidate;
    }
  }

  return { version, size, mask: bestMask, modules: bestGrid };
}

/**
 * Renders text as a compact scannable terminal QR code using Unicode half-blocks (`▀`, `▄`, `█`, ` `).
 * Defaults to `invert: true` (bright block border + dark background dots) for dark developer terminals.
 */
function renderQrToTerminal(text, options = {}) {
  const quietZone = Number.isInteger(options.quietZone) && options.quietZone >= 1 ? options.quietZone : 2;
  const invert = options.invert !== false;
  const { size, modules } = generateQrMatrix(text);
  const total = size + quietZone * 2;

  function cellBit(r, c) {
    const mr = r - quietZone;
    const mc = c - quietZone;
    const isDark = mr >= 0 && mc >= 0 && mr < size && mc < size ? modules[mr][mc] : false;
    return invert ? !isDark : isDark;
  }

  const lines = [];
  for (let r = 0; r < total; r += 2) {
    let line = '';
    for (let c = 0; c < total; c++) {
      const top = cellBit(r, c);
      const bottom = (r + 1 < total) ? cellBit(r + 1, c) : invert;
      if (top && bottom) line += '█';
      else if (top) line += '▀';
      else if (bottom) line += '▄';
      else line += ' ';
    }
    lines.push(line);
  }
  return lines.join('\n');
}

function detectImageExtension(buffer) {
  if (buffer.length >= 4 && buffer[0] === 0x89 && buffer[1] === 0x50 && buffer[2] === 0x4e && buffer[3] === 0x47) return '.png';
  if (buffer.length >= 3 && buffer[0] === 0xff && buffer[1] === 0xd8 && buffer[2] === 0xff) return '.jpg';
  if (buffer.length >= 4 && buffer[0] === 0x47 && buffer[1] === 0x49 && buffer[2] === 0x46) return '.gif';
  if (buffer.length >= 12 && buffer.slice(0, 4).toString('ascii') === 'RIFF' && buffer.slice(8, 12).toString('ascii') === 'WEBP') return '.webp';
  return '.png';
}

function measureQrWidth(terminalQr) {
  if (!terminalQr || typeof terminalQr !== 'string') return 0;
  const firstLine = terminalQr.split('\n')[0] || '';
  return Array.from(firstLine).length;
}

function detectTerminalQrSupport(terminalQr, options = {}) {
  const requiredColumns = measureQrWidth(terminalQr);
  const stream = options.stream || process.stdout;
  const env = options.env || process.env;
  const actualColumns = stream && Number.isInteger(stream.columns) && stream.columns > 0 ? stream.columns : 0;

  if (options.renderQr === false) {
    return { supported: false, reason: 'disabled', requiredColumns, actualColumns };
  }
  if (!terminalQr || requiredColumns <= 0) {
    return { supported: false, reason: 'encode-failed', requiredColumns, actualColumns };
  }
  if (options.forceTerminalQr === true) {
    return { supported: true, reason: '', requiredColumns, actualColumns };
  }
  if (!stream || !stream.isTTY) {
    return { supported: false, reason: 'not-tty', requiredColumns, actualColumns };
  }
  if (env && String(env.TERM || '').trim().toLowerCase() === 'dumb') {
    return { supported: false, reason: 'dumb-term', requiredColumns, actualColumns };
  }
  if (actualColumns > 0 && actualColumns < requiredColumns) {
    return { supported: false, reason: 'too-narrow', requiredColumns, actualColumns };
  }
  return { supported: true, reason: '', requiredColumns, actualColumns };
}

function formatTerminalQrUnsupportedHint(support) {
  if (!support || support.supported) return '';
  switch (support.reason) {
    case 'too-narrow':
      return '当前终端宽度（' + support.actualColumns + ' 列）小于二维码所需宽度（' + support.requiredColumns +
        ' 列），已跳过终端渲染；请拉宽终端窗口，或使用下方链接 / --qr-out 保存后扫码';
    case 'not-tty':
      return '当前输出非交互式终端，已跳过终端二维码渲染；请使用下方链接或通过 --qr-out <path> 导出';
    case 'dumb-term':
      return '当前终端（TERM=dumb）不支持 Unicode 块字符，已跳过终端二维码渲染；请使用下方链接扫码';
    case 'disabled':
      return '已通过 --no-qr-terminal 关闭终端二维码渲染';
    case 'encode-failed':
      return '二维码内容超出终端直接渲染上限，已跳过终端渲染；请使用下方链接扫码';
    default:
      return '当前终端不支持直接展示二维码，请使用下方链接扫码';
  }
}

function saveQrArtifact(payload, platformSlug, explicitQrOut) {
  const qrText = payload && typeof payload.qrText === 'string' ? payload.qrText.trim() : '';
  const qrBase64 = payload && typeof payload.qrImageBase64 === 'string' ? payload.qrImageBase64.trim() : '';
  const result = { qrText, qrImagePath: '', qrTextPath: '', hasDataUriPrefix: false, terminalQr: '' };
  if (/^data:/i.test(qrBase64)) {
    result.hasDataUriPrefix = true;
    return result;
  }
  if (qrText) {
    try {
      result.terminalQr = renderQrToTerminal(qrText);
    } catch (_) {
      result.terminalQr = '';
    }
  }
  if (qrBase64) {
    const buf = Buffer.from(qrBase64, 'base64');
    const ext = detectImageExtension(buf);
    const outPath = explicitQrOut
      ? path.resolve(explicitQrOut)
      : path.join(os.tmpdir(), 'prism-login-' + platformSlug + '-qr' + ext);
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, buf);
    result.qrImagePath = outPath;
  } else if (qrText && explicitQrOut) {
    // When qrText is displayed directly in terminal, avoid writing unnecessary temp files to disk
    // unless the user explicitly requested --qr-out <path>.
    const outPath = path.resolve(explicitQrOut);
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, qrText + '\n', 'utf8');
    result.qrTextPath = outPath;
  }
  return result;
}

module.exports = {
  generateQrMatrix,
  renderQrToTerminal,
  detectTerminalQrSupport,
  formatTerminalQrUnsupportedHint,
  detectImageExtension,
  saveQrArtifact,
};
