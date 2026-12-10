'use strict';

const fs = require('node:fs');
const path = require('node:path');

const RUNTIME_DIST_PATH = path.resolve(__dirname, '../dist/plugin-runtime.js');
const HOST_META_PATH = path.resolve(__dirname, '../dist/host-meta.json');
const FALLBACK_APP_VERSION = '0.11.0';

function loadRuntimeCode() {
  return fs.readFileSync(RUNTIME_DIST_PATH, 'utf8');
}

function readHostMeta() {
  const raw = fs.readFileSync(HOST_META_PATH, 'utf8');
  const parsed = JSON.parse(raw);
  return {
    appVersion: typeof parsed.appVersion === 'string' && parsed.appVersion.trim()
      ? parsed.appVersion.trim()
      : FALLBACK_APP_VERSION,
    runtimeSha256: typeof parsed.runtimeSha256 === 'string' ? parsed.runtimeSha256.trim() : '',
  };
}

function readAppVersion() {
  try {
    return readHostMeta().appVersion;
  } catch (_) {
    return FALLBACK_APP_VERSION;
  }
}

module.exports = {
  loadRuntimeCode,
  readHostMeta,
  readAppVersion,
  RUNTIME_DIST_PATH,
  HOST_META_PATH,
};
