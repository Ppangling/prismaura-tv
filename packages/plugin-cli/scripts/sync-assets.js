#!/usr/bin/env node
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const PKG_ROOT = path.resolve(__dirname, '..');
const REPO_ROOT = path.resolve(PKG_ROOT, '../..');
const SOURCE_RUNTIME_PATH = path.join(REPO_ROOT, 'app/src/main/assets/plugin-runtime.js');
const GRADLE_PROPS_PATH = path.join(REPO_ROOT, 'gradle.properties');
const DIST_DIR = path.join(PKG_ROOT, 'dist');
const DIST_RUNTIME_PATH = path.join(DIST_DIR, 'plugin-runtime.js');
const DIST_META_PATH = path.join(DIST_DIR, 'host-meta.json');

function readGradleAppVersion() {
  const props = fs.readFileSync(GRADLE_PROPS_PATH, 'utf8');
  const match = props.match(/^\s*appVersionName\s*=\s*(.+)\s*$/m);
  if (!match || !match[1]) {
    throw new Error('Could not find appVersionName in ' + GRADLE_PROPS_PATH);
  }
  return match[1].trim();
}

function computeExpectedAssets() {
  if (!fs.existsSync(SOURCE_RUNTIME_PATH)) {
    throw new Error('Missing source runtime asset: ' + SOURCE_RUNTIME_PATH);
  }
  const runtimeBuf = fs.readFileSync(SOURCE_RUNTIME_PATH);
  const runtimeSha256 = crypto.createHash('sha256').update(runtimeBuf).digest('hex');
  const appVersion = readGradleAppVersion();
  const metaJson = JSON.stringify({ appVersion, runtimeSha256 }, null, 2) + '\n';
  const metaBuf = Buffer.from(metaJson, 'utf8');
  return { runtimeBuf, runtimeSha256, appVersion, metaBuf };
}

function checkAssets() {
  const expected = computeExpectedAssets();
  const diffs = [];

  if (!fs.existsSync(DIST_RUNTIME_PATH)) {
    diffs.push('Missing ' + path.relative(REPO_ROOT, DIST_RUNTIME_PATH));
  } else {
    const actualRuntime = fs.readFileSync(DIST_RUNTIME_PATH);
    if (!actualRuntime.equals(expected.runtimeBuf)) {
      const actualSha = crypto.createHash('sha256').update(actualRuntime).digest('hex');
      diffs.push(
        path.relative(REPO_ROOT, DIST_RUNTIME_PATH) +
          ' differs from app/src/main/assets/plugin-runtime.js\n' +
          '  expected sha256: ' + expected.runtimeSha256 + ' (' + expected.runtimeBuf.length + ' bytes)\n' +
          '  actual   sha256: ' + actualSha + ' (' + actualRuntime.length + ' bytes)'
      );
    }
  }

  if (!fs.existsSync(DIST_META_PATH)) {
    diffs.push('Missing ' + path.relative(REPO_ROOT, DIST_META_PATH));
  } else {
    const actualMeta = fs.readFileSync(DIST_META_PATH);
    if (!actualMeta.equals(expected.metaBuf)) {
      diffs.push(
        path.relative(REPO_ROOT, DIST_META_PATH) +
          ' differs from expected host-meta.json\n' +
          '  expected:\n' + expected.metaBuf.toString('utf8').trimEnd() + '\n' +
          '  actual:\n' + actualMeta.toString('utf8').trimEnd()
      );
    }
  }

  if (diffs.length > 0) {
    console.error('[sync-assets] Asset check FAILED:\n- ' + diffs.join('\n- '));
    console.error('Run `node packages/plugin-cli/scripts/sync-assets.js` to resync.');
    process.exit(1);
  }

  console.log(
    '[sync-assets] OK: dist/plugin-runtime.js (' +
      expected.runtimeBuf.length +
      ' bytes, sha256=' +
      expected.runtimeSha256.slice(0, 12) +
      '…) and dist/host-meta.json (appVersion=' +
      expected.appVersion +
      ') are in sync.'
  );
}

function syncAssets() {
  const expected = computeExpectedAssets();
  fs.mkdirSync(DIST_DIR, { recursive: true });
  fs.writeFileSync(DIST_RUNTIME_PATH, expected.runtimeBuf);
  fs.writeFileSync(DIST_META_PATH, expected.metaBuf);
  console.log(
    '[sync-assets] Synced dist/plugin-runtime.js (' +
      expected.runtimeBuf.length +
      ' bytes, sha256=' +
      expected.runtimeSha256.slice(0, 12) +
      '…) and dist/host-meta.json (appVersion=' +
      expected.appVersion +
      ').'
  );
}

if (require.main === module) {
  const checkOnly = process.argv.includes('--check');
  try {
    if (checkOnly) checkAssets();
    else syncAssets();
  } catch (err) {
    console.error('[sync-assets] Error:', err && err.message ? err.message : err);
    process.exit(1);
  }
}

module.exports = {
  syncAssets,
  checkAssets,
  computeExpectedAssets,
};
