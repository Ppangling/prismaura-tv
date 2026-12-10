'use strict';

const fs = require('node:fs');
const path = require('node:path');
const https = require('node:https');
const crypto = require('node:crypto');
const { decodeBuffer } = require('./http-bridge.js');

const MAX_PLUGIN_BYTES = 1024 * 1024; // Matches Plugins.MAX_SCRIPT (1 MiB)
const DEFAULT_REMOTE_TIMEOUT_MS = 15000;
const MAX_REMOTE_REDIRECTS = 5;

function sha256Hex(input) {
  return crypto.createHash('sha256').update(input).digest('hex');
}

function deriveRemoteLabel(urlObj) {
  const rawBase = path.posix.basename(urlObj.pathname || '');
  if (rawBase && rawBase !== '/') {
    try {
      return decodeURIComponent(rawBase);
    } catch (_) {
      return rawBase;
    }
  }
  return urlObj.hostname || 'remote-plugin.js';
}

function assertSafeRemoteContent(buffer, contentType) {
  if (buffer.includes(0)) {
    throw new Error('远程插件内容包含二进制空字节（\\0），疑似非脚本文本，已拒绝加载');
  }
  const text = buffer.toString('utf8');
  const trimmedStart = text.replace(/^\uFEFF/, '').trimStart();
  const lowerHead = trimmedStart.slice(0, 512).toLowerCase();
  if (/^<!doctype\s+html\b/.test(lowerHead) || /^<html\b/.test(lowerHead)) {
    throw new Error('远程 URL 返回的是 HTML 页面而非插件脚本，已拒绝加载');
  }
  const ct = String(contentType || '').toLowerCase();
  if (ct.includes('text/html') && trimmedStart.startsWith('<')) {
    throw new Error('远程 URL 返回了 text/html 页面而非插件脚本，已拒绝加载');
  }
  return text;
}

function downloadRemoteHttps(initialUrl, options) {
  const timeoutMs = Number(options.timeoutMs) > 0 ? Number(options.timeoutMs) : DEFAULT_REMOTE_TIMEOUT_MS;
  const maxBytes = Number(options.maxBytes) > 0 ? Number(options.maxBytes) : MAX_PLUGIN_BYTES;
  const requestFn = typeof options.requestFn === 'function' ? options.requestFn : https.request;
  const tlsOptions = options.tlsOptions && typeof options.tlsOptions === 'object' ? options.tlsOptions : null;

  return new Promise(function (resolve, reject) {
    let settled = false;
    let activeReq = null;
    let activeRes = null;

    function destroyActive() {
      const r = activeRes;
      const q = activeReq;
      activeRes = null;
      activeReq = null;
      if (r) { try { r.destroy(); } catch (_) {} }
      if (q) { try { q.destroy(); } catch (_) {} }
    }

    function fail(err) {
      if (settled) return;
      settled = true;
      clearTimeout(deadlineTimer);
      destroyActive();
      reject(err instanceof Error ? err : new Error(String(err)));
    }

    function succeed(value) {
      if (settled) return;
      settled = true;
      clearTimeout(deadlineTimer);
      resolve(value);
    }

    const deadlineTimer = setTimeout(function () {
      fail(new Error('远程插件下载超时（总时限 ' + timeoutMs + 'ms）'));
    }, timeoutMs);

    function fetchHop(urlStr, hop) {
      if (settled) return;
      let target;
      try {
        target = new URL(urlStr);
      } catch (_) {
        fail(new Error('无效的远程插件 URL: ' + urlStr));
        return;
      }
      if (target.protocol !== 'https:') {
        fail(new Error('远程插件仅允许使用 https:// 协议，已拒绝非 HTTPS 地址: ' + urlStr));
        return;
      }

      const reqOpts = Object.assign(
        {
          method: 'GET',
          headers: {
            'Accept-Encoding': 'gzip, deflate',
            'User-Agent': 'prismaura-plugin-cli',
          },
        },
        tlsOptions || {}
      );

      const req = requestFn(target, reqOpts, function (res) {
        if (settled) {
          try { res.destroy(); } catch (_) {}
          return;
        }
        activeRes = res;
        const status = res.statusCode || 0;
        const location = res.headers && res.headers.location;

        if ([301, 302, 303, 307, 308].includes(status) && location) {
          if (hop >= MAX_REMOTE_REDIRECTS) {
            fail(new Error('远程插件重定向次数过多（上限 ' + MAX_REMOTE_REDIRECTS + ' 次）'));
            return;
          }
          let nextUrl;
          try {
            nextUrl = new URL(location, urlStr).toString();
          } catch (_) {
            fail(new Error('无效的远程重定向地址: ' + location));
            return;
          }
          res.resume();
          activeRes = null;
          activeReq = null;
          fetchHop(nextUrl, hop + 1);
          return;
        }

        if (status < 200 || status >= 300) {
          fail(new Error('远程插件下载失败（HTTP ' + status + '）'));
          return;
        }

        const declaredLength = Number(res.headers && res.headers['content-length']);
        if (Number.isFinite(declaredLength) && declaredLength > maxBytes) {
          fail(new Error('远程插件文件过大（上限 ' + Math.floor(maxBytes / 1024) + ' KiB）'));
          return;
        }

        const chunks = [];
        let total = 0;
        let ended = false;

        res.on('data', function (chunk) {
          if (settled) return;
          total += chunk.length;
          if (total > maxBytes) {
            fail(new Error('远程插件文件过大（上限 ' + Math.floor(maxBytes / 1024) + ' KiB）'));
            return;
          }
          chunks.push(chunk);
        });

        res.on('error', function (err) {
          fail(new Error('远程插件下载中断: ' + (err && err.message ? err.message : String(err))));
        });

        res.on('close', function () {
          if (!ended && !settled) {
            fail(new Error('远程插件下载连接提前关闭'));
          }
        });

        res.on('end', function () {
          ended = true;
          if (settled) return;
          activeRes = null;
          activeReq = null;
          const rawBuf = Buffer.concat(chunks);
          const encoding = String((res.headers && res.headers['content-encoding']) || '').trim().toLowerCase();
          const decoded = encoding && encoding !== 'identity' ? decodeBuffer(rawBuf, encoding) : rawBuf;
          if (decoded.length > maxBytes) {
            fail(new Error('远程插件解压后超过大小上限（' + Math.floor(maxBytes / 1024) + ' KiB）'));
            return;
          }
          try {
            const source = assertSafeRemoteContent(decoded, res.headers && res.headers['content-type']);
            const sourceBuf = Buffer.from(source, 'utf8');
            succeed({
              source,
              label: deriveRemoteLabel(target),
              location: target.toString(),
              isRemote: true,
              sha256: sha256Hex(sourceBuf),
              bytes: sourceBuf.length,
            });
          } catch (err) {
            fail(err);
          }
        });
      });

      activeReq = req;
      req.on('error', function (err) {
        fail(new Error('远程插件请求失败: ' + (err && err.message ? err.message : String(err))));
      });
      req.end();
    }

    fetchHop(initialUrl, 0);
  });
}

async function loadPluginSource(target, options = {}) {
  const trimmed = typeof target === 'string' ? target.trim() : '';
  if (!trimmed) {
    throw new Error('缺少插件路径或 HTTPS 链接');
  }

  if (/^http:\/\//i.test(trimmed)) {
    throw new Error(
      '出于安全考虑，远程插件禁止使用明文 http:// 链接。请改用 https:// 并显式传入 --allow-remote（Node vm 不是安全沙箱，请仅运行可信插件）。'
    );
  }

  if (/^https:\/\//i.test(trimmed)) {
    if (!options.allowRemote) {
      throw new Error(
        '出于安全考虑，默认禁止直接加载远程插件 URL。如确认来源可信，请显式传入 --allow-remote（Node vm 不是安全沙箱，请仅运行可信插件）。'
      );
    }
    return downloadRemoteHttps(trimmed, options);
  }

  const resolved = path.resolve(trimmed);
  if (!fs.existsSync(resolved)) {
    throw new Error('找不到插件文件: ' + resolved);
  }
  const stat = fs.statSync(resolved);
  if (!stat.isFile()) {
    throw new Error('目标路径不是文件: ' + resolved);
  }
  const source = fs.readFileSync(resolved, 'utf8');
  const buf = Buffer.from(source, 'utf8');
  return {
    source,
    label: path.basename(resolved),
    location: resolved,
    isRemote: false,
    sha256: sha256Hex(buf),
    bytes: buf.length,
  };
}

module.exports = {
  loadPluginSource,
  MAX_PLUGIN_BYTES,
};
