'use strict';

const staticCheck = require('./static-check.js');
const doctor = require('./doctor.js');

module.exports = {
  ALLOWED_MODULES: staticCheck.ALLOWED_MODULES,
  ALLOWED_CAPABILITY_KEYS: staticCheck.ALLOWED_CAPABILITY_KEYS,
  ALLOWED_SEARCH_TYPES: staticCheck.ALLOWED_SEARCH_TYPES,
  DEPRECATED_EXPORTS: staticCheck.DEPRECATED_EXPORTS,
  trimSandboxToChrome66: staticCheck.trimSandboxToChrome66,
  extractPluginStackLocation: staticCheck.extractPluginStackLocation,
  tokenizeJs: staticCheck.tokenizeJs,
  scanChrome66AndSandboxTokens: staticCheck.scanChrome66AndSandboxTokens,
  runEsbuildChecks: staticCheck.runEsbuildChecks,
  checkPluginSource: staticCheck.checkPluginSource,
  runPluginDoctor: doctor.runPluginDoctor,
  formatCheckReport: staticCheck.formatCheckReport,
  formatDoctorReport: doctor.formatDoctorReport,
};
