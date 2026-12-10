#!/usr/bin/env node
/* Backward-compatible shim forwarding to packages/plugin-cli/. */
'use strict';

const cli = require('../../packages/plugin-cli');

if (require.main === module) {
  cli.main().catch(function (error) {
    console.error('failed: ' + (error && error.message ? error.message : error));
    process.exitCode = 1;
  });
}

module.exports = cli;
