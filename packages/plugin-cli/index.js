'use strict';

const { PluginCookies, mergePluginCookieHeader } = require('./src/cookies.js');
const { createHostRunner } = require('./src/runner.js');
const { runLoginDiagnostics } = require('./src/login.js');
const {
  checkPluginSource,
  runPluginDoctor,
  formatCheckReport,
  formatDoctorReport,
} = require('./src/validator/index.js');
const {
  loginReason,
  maskCookieHeader,
  sanitizeHeaders,
  sanitizeText,
  sanitizeAccountInfo,
  sanitizeDoctorSteps,
  sanitizeVariablesSummary,
} = require('./src/sanitize.js');
const { parseCliArgs, loadSessionFile, saveSessionFile, main } = require('./src/cli.js');
const {
  renderQrToTerminal,
  detectTerminalQrSupport,
  formatTerminalQrUnsupportedHint,
  saveQrArtifact,
} = require('./src/qr.js');
const { loadPluginSource } = require('./src/source-loader.js');
const { loadRuntimeCode, readHostMeta } = require('./src/runtime-assets.js');
const { probe } = require('./src/http-bridge.js');

module.exports = {
  PluginCookies,
  mergePluginCookieHeader,
  createHostRunner,
  runLoginDiagnostics,
  checkPluginSource,
  runPluginDoctor,
  formatCheckReport,
  formatDoctorReport,
  loginReason,
  maskCookieHeader,
  sanitizeHeaders,
  sanitizeText,
  sanitizeAccountInfo,
  sanitizeDoctorSteps,
  sanitizeVariablesSummary,
  parseCliArgs,
  loadSessionFile,
  saveSessionFile,
  renderQrToTerminal,
  detectTerminalQrSupport,
  formatTerminalQrUnsupportedHint,
  saveQrArtifact,
  loadPluginSource,
  loadRuntimeCode,
  readHostMeta,
  probe,
  main,
};
