#!/usr/bin/env node
'use strict';

const { main } = require('../src/cli.js');

main().catch(function (error) {
  console.error('failed: ' + (error && error.message ? error.message : error));
  process.exitCode = 1;
});
