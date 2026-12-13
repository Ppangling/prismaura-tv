'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { readHostMeta } = require('./runtime-assets.js');
const {
  sanitizeText,
  sanitizeAccountInfo,
  sanitizeDoctorSteps,
  sanitizeVariablesSummary,
} = require('./sanitize.js');
const { probe } = require('./http-bridge.js');
const { createHostRunner } = require('./runner.js');
const { sampleSearchTypes, isLyricCandidate, sampleMediaTier } = require('./samples.js');
const { loadPluginSource } = require('./source-loader.js');
const { runLoginDiagnostics } = require('./login.js');
const {
  checkPluginSource,
  runPluginDoctor,
  formatCheckReport,
  formatDoctorReport,
} = require('./validator/index.js');

const PKG_VERSION = (function () {
  try {
    return require('../package.json').version || '0.1.0';
  } catch (_) {
    return '0.1.0';
  }
})();

function parseCliArgs(argv) {
  const args = Array.isArray(argv) ? argv : [];
  const positional = [];
  let command = '';
  const flags = {
    login: false,
    method: null,
    qrOut: '',
    query: '',
    json: false,
    chrome66: true,
    warm: false,
    allowRemote: false,
    qrTerminal: true,
    session: '',
    intervalMs: 2000,
    maxPolls: 0,
    verify: true,
    debugMode: process.env.PRISM_DEBUG === 'raw' ? 'raw' : (process.env.PRISM_DEBUG ? 'masked' : 'off'),
    traceOut: '',
    help: false,
    version: false,
  };

  let idx = 0;
  if (args[0] === 'check' || args[0] === 'doctor') {
    command = args[0];
    idx = 1;
  }

  for (let i = idx; i < args.length; i++) {
    const arg = args[i];
    if (arg === '--login') flags.login = true;
    else if (arg === '--json') flags.json = true;
    else if (arg === '--chrome66') flags.chrome66 = true;
    else if (arg === '--no-chrome66') flags.chrome66 = false;
    else if (arg === '--debug') flags.debugMode = 'masked';
    else if (arg === '--raw-debug') flags.debugMode = 'raw';
    else if (arg === '--no-verify') flags.verify = false;
    else if (arg === '--warm') flags.warm = true;
    else if (arg === '--allow-remote') flags.allowRemote = true;
    else if (arg === '--no-qr-terminal') flags.qrTerminal = false;
    else if (arg === '--help' || arg === '-h') flags.help = true;
    else if (arg === '--version' || arg === '-v') flags.version = true;
    else if (arg === '--query' && i + 1 < args.length) flags.query = args[++i];
    else if (arg.startsWith('--query=')) flags.query = arg.slice('--query='.length);
    else if (arg === '--method' && i + 1 < args.length) flags.method = args[++i];
    else if (arg.startsWith('--method=')) flags.method = arg.slice('--method='.length);
    else if (arg === '--qr-out' && i + 1 < args.length) flags.qrOut = args[++i];
    else if (arg.startsWith('--qr-out=')) flags.qrOut = arg.slice('--qr-out='.length);
    else if (arg === '--interval' && i + 1 < args.length) flags.intervalMs = Number(args[++i]) || 2000;
    else if (arg.startsWith('--interval=')) flags.intervalMs = Number(arg.slice('--interval='.length)) || 2000;
    else if (arg === '--max-polls' && i + 1 < args.length) flags.maxPolls = Number(args[++i]) || 0;
    else if (arg.startsWith('--max-polls=')) flags.maxPolls = Number(arg.slice('--max-polls='.length)) || 0;
    else if (arg === '--out-trace' && i + 1 < args.length) flags.traceOut = args[++i];
    else if (arg.startsWith('--out-trace=')) flags.traceOut = arg.slice('--out-trace='.length);
    else if (arg === '--session' && i + 1 < args.length) flags.session = args[++i];
    else if (arg.startsWith('--session=')) flags.session = arg.slice('--session='.length);
    else positional.push(arg);
  }
  return { command, positional, flags };
}

function loadSessionFile(sessionPath) {
  if (!sessionPath) {
    return { exists: false, path: '', variables: {}, cookies: [] };
  }
  const absPath = path.resolve(sessionPath);
  if (!fs.existsSync(absPath)) {
    return { exists: false, path: absPath, variables: {}, cookies: [] };
  }
  let parsed;
  try {
    parsed = JSON.parse(fs.readFileSync(absPath, 'utf8'));
  } catch (error) {
    throw new Error('读取会话文件失败 (' + absPath + '): ' + (error && error.message ? error.message : error));
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    throw new Error('会话文件格式无效 (' + absPath + '): 需为 JSON 对象');
  }
  const rawVars = parsed.variables && typeof parsed.variables === 'object' && !Array.isArray(parsed.variables)
    ? parsed.variables
    : {};
  const variables = {};
  for (const key of Object.keys(rawVars)) {
    variables[key] = rawVars[key] == null ? '' : String(rawVars[key]);
  }
  const cookies = Array.isArray(parsed.cookies) ? parsed.cookies : [];
  return { exists: true, path: absPath, variables, cookies };
}

function saveSessionFile(sessionPath, variables, cookies, options) {
  if (!sessionPath) return '';
  const opts = options || {};
  const absPath = path.resolve(sessionPath);
  fs.mkdirSync(path.dirname(absPath), { recursive: true });
  const payload = {
    variables: variables && typeof variables === 'object' ? variables : {},
    cookies: Array.isArray(cookies) ? cookies : [],
    updatedAt: new Date().toISOString(),
  };
  fs.writeFileSync(absPath, JSON.stringify(payload, null, 2) + '\n', {
    encoding: 'utf8',
    mode: 0o600,
  });
  try {
    fs.chmodSync(absPath, 0o600);
  } catch (_) {
    // Ignore on platforms that do not support POSIX file modes
  }
  const log = typeof opts.log === 'function' ? opts.log : console.error;
  log('[PrismSession] 登录会话已保存至 ' + absPath + '（权限 0600），包含敏感凭证，切勿提交到版本库！');
  return absPath;
}

function writeJsonFile(outPath, data) {
  const absPath = path.resolve(outPath);
  fs.mkdirSync(path.dirname(absPath), { recursive: true });
  fs.writeFileSync(absPath, JSON.stringify(data, null, 2));
  return absPath;
}

function printUsage() {
  console.error('usage:');
  console.error('  prismaura check <plugin.js|https://...> [--allow-remote] [--json]');
  console.error('  prismaura doctor <plugin.js|https://...> [--query <关键词>] [--login] [--session <path>] [--warm] [--allow-remote] [--json] [--debug] [--out-trace <json>]');
  console.error('  prismaura <plugin.js|https://...> [query] [page] [--session <path>] [--warm] [--allow-remote]');
  console.error('  prismaura <plugin.js|https://...> --login [--method <key>] [--qr-out <path>] [--no-qr-terminal] [--session <path>] [--interval <ms>] [--max-polls <n>] [--debug|--raw-debug] [--out-trace <json>] [--no-verify]');
  console.error('  PRISM_VARS=\'{"cookie":"..."}\' PRISM_CALL=getAccountInfo PRISM_ARGS=\'[]\' prismaura <plugin.js>');
}

function buildLoginSummary(loginResult, rawDebug, cookieWarnings) {
  const confirmed = loginResult.outcome === 'confirmed';
  const summary = {
    outcome: loginResult.outcome,
    loginOk: confirmed,
    postLoginVerified: confirmed ? loginResult.postLoginVerified !== false : false,
    pollIndex: loginResult.pollIndex || 0,
    returnedKeys: loginResult.returnedKeys || [],
    variables: sanitizeVariablesSummary(loginResult.variables),
    accountInfoStatus: loginResult.accountInfo && loginResult.accountInfo.ok && loginResult.accountInfo.value
      ? loginResult.accountInfo.value.status
      : null,
    accountInfo: sanitizeAccountInfo(loginResult.accountInfo, rawDebug),
    accountFeeds: loginResult.accountFeeds || {},
  };
  if (typeof loginResult.accountInfoOk === 'boolean') {
    summary.accountInfoOk = loginResult.accountInfoOk;
  }
  if (typeof loginResult.accountFeedsOk === 'boolean') {
    summary.accountFeedsOk = loginResult.accountFeedsOk;
  }
  if (Array.isArray(loginResult.uncovered)) {
    summary.uncovered = loginResult.uncovered;
  }
  if (Array.isArray(cookieWarnings)) {
    summary.cookieWarnings = cookieWarnings;
  }
  if (loginResult.error) {
    summary.error = sanitizeText(loginResult.error, rawDebug);
  }
  return summary;
}

function formatLoginSection(loginSummary) {
  const lines = [];
  lines.push('=== 登录验证（Login） ===');
  lines.push('  结果: outcome=' + loginSummary.outcome + ' · postLoginVerified=' + loginSummary.postLoginVerified);
  if (loginSummary.error) {
    lines.push('  错误: ' + loginSummary.error);
  }
  if (loginSummary.accountInfo) {
    if (loginSummary.accountInfo.ok && loginSummary.accountInfo.value) {
      lines.push('  getAccountInfo: status=' + (loginSummary.accountInfo.value.status || 'null') +
        (loginSummary.accountInfo.value.message ? ' · ' + loginSummary.accountInfo.value.message : ''));
    } else {
      lines.push('  getAccountInfo: 失败 — ' + (loginSummary.accountInfo.error || '未知错误'));
    }
  }
  const feedNames = Object.keys(loginSummary.accountFeeds || {});
  if (feedNames.length > 0) {
    const feedParts = feedNames.map(function (name) {
      const f = loginSummary.accountFeeds[name];
      return name + '=' + (f && f.ok ? ('ok(' + f.count + ')') : ('FAIL(' + (f && f.error || 'error') + ')'));
    });
    lines.push('  账号内容源: ' + feedParts.join(', '));
  }
  return lines.join('\n');
}

async function main(argv) {
  const { command, positional, flags } = parseCliArgs(argv !== undefined ? argv : process.argv.slice(2));

  if (flags.help) {
    printUsage();
    return;
  }

  if (flags.version) {
    const hostMeta = readHostMeta();
    console.log('prismaura v' + PKG_VERSION + ' (host appVersion ' + hostMeta.appVersion + ')');
    return;
  }

  const pluginTarget = positional[0] || '';
  if (!pluginTarget) {
    printUsage();
    process.exitCode = 1;
    return;
  }

  const query = flags.query || positional[1] || (command === 'doctor' ? '周杰伦' : 'hello');
  const page = Number(positional[2] || 1);
  const envVars = process.env.PRISM_VARS ? JSON.parse(process.env.PRISM_VARS) : {};
  const callMethod = process.env.PRISM_CALL || '';
  const callArgs = process.env.PRISM_ARGS ? JSON.parse(process.env.PRISM_ARGS) : [];

  const loaded = await loadPluginSource(pluginTarget, { allowRemote: flags.allowRemote });
  const fileLabel = loaded.label;
  const source = loaded.source;
  const pluginMeta = {
    label: fileLabel,
    location: loaded.location,
    isRemote: Boolean(loaded.isRemote),
    sha256: loaded.sha256,
    bytes: loaded.bytes,
  };

  if (command === 'check') {
    const checkResult = checkPluginSource(source);
    if (flags.json) {
      console.log(JSON.stringify(Object.assign({ plugin: pluginMeta, sha256: loaded.sha256 }, checkResult), null, 2));
    } else {
      console.log(formatCheckReport(fileLabel, checkResult));
      console.log('SHA-256: ' + loaded.sha256);
    }
    if (!checkResult.ok) process.exitCode = 1;
    return;
  }

  const sessionState = loadSessionFile(flags.session);
  const variables = Object.assign({}, sessionState.variables, envVars);
  const initialCookies = sessionState.cookies;

  const traceEntries = [];
  const rawDebug = flags.debugMode === 'raw';
  const makeRunner = function (src, extraOpts) {
    return createHostRunner(src, Object.assign({
      chrome66: flags.chrome66,
      debugMode: flags.debugMode,
      warm: flags.warm,
      onTrace: function (entry) { traceEntries.push(entry); },
    }, extraOpts || {}));
  };

  if (command === 'doctor' && flags.login) {
    const progressLog = flags.json ? function (line) { console.error(line); } : console.log;
    const sharedRunner = makeRunner(source, { initialCookies });
    const desc = await sharedRunner.call('describe', [], variables);
    if (!desc.ok) {
      const errMsg = sanitizeText(desc.error || 'describe 失败', rawDebug);
      if (flags.traceOut) {
        writeJsonFile(flags.traceOut, {
          plugin: fileLabel,
          sha256: loaded.sha256,
          ok: false,
          login: { outcome: 'describe_failed', loginOk: false, postLoginVerified: false, error: errMsg },
          doctor: null,
          trace: traceEntries,
        });
      }
      if (flags.json) {
        console.log(JSON.stringify({
          ok: false,
          plugin: pluginMeta,
          login: { outcome: 'describe_failed', loginOk: false, postLoginVerified: false, error: errMsg },
          doctor: null,
        }, null, 2));
      } else {
        console.error('describe 失败: ' + errMsg);
      }
      process.exitCode = 1;
      return;
    }

    const meta = desc.value;
    const loginResult = await runLoginDiagnostics(sharedRunner, meta, variables, {
      methodKey: flags.method,
      qrOut: flags.qrOut,
      intervalMs: flags.intervalMs,
      maxPolls: flags.maxPolls,
      verify: flags.verify,
      debugMode: flags.debugMode,
      renderQr: flags.qrTerminal,
      log: progressLog,
    });
    const cookieWarnings = traceEntries
      .filter(function (e) { return Boolean(e.cookieWarning); })
      .map(function (e) { return e.method + ' ' + e.url + ' -> ' + e.cookieWarning; });
    const loginSummary = buildLoginSummary(loginResult, rawDebug, cookieWarnings);

    if (loginResult.outcome !== 'confirmed') {
      if (flags.traceOut) {
        writeJsonFile(flags.traceOut, {
          plugin: fileLabel,
          sha256: loaded.sha256,
          ok: false,
          login: Object.assign({}, loginSummary, { events: loginResult.events }),
          doctor: null,
          cookieJar: sharedRunner.jar.summary(),
          trace: traceEntries,
        });
      }
      if (flags.json) {
        console.log(JSON.stringify({
          ok: false,
          plugin: pluginMeta,
          login: loginSummary,
          doctor: null,
        }, null, 2));
      } else {
        console.log('插件: ' + fileLabel + ' (sha256: ' + loaded.sha256 + ')');
        console.log(formatLoginSection(loginSummary));
        console.error('[PrismDoctor] 登录未成功，已跳过 doctor 诊断。');
      }
      process.exitCode = 1;
      return;
    }

    if (flags.session) {
      saveSessionFile(flags.session, loginResult.variables, sharedRunner.jar.exportSnapshot(), { log: progressLog });
    }

    const doctorResult = await runPluginDoctor(source, {
      query,
      variables: loginResult.variables,
      runner: sharedRunner,
      createRunner: makeRunner,
      probeFn: probe,
      skipLoginSmoke: true,
    });

    const combinedOk = Boolean(loginResult.postLoginVerified !== false && doctorResult.ok);
    const doctorSection = {
      ok: doctorResult.ok,
      check: doctorResult.check,
      steps: doctorResult.steps,
      coverage: doctorResult.coverage,
    };

    if (flags.traceOut) {
      writeJsonFile(flags.traceOut, {
        plugin: fileLabel,
        sha256: loaded.sha256,
        ok: combinedOk,
        login: Object.assign({}, loginSummary, { events: loginResult.events }),
        doctor: {
          ok: doctorResult.ok,
          steps: sanitizeDoctorSteps(doctorResult.steps, rawDebug),
          coverage: doctorResult.coverage,
        },
        cookieJar: sharedRunner.jar.summary(),
        trace: traceEntries,
      });
    }

    if (flags.json) {
      console.log(JSON.stringify({
        ok: combinedOk,
        plugin: pluginMeta,
        login: loginSummary,
        doctor: doctorSection,
      }, null, 2));
    } else {
      console.log('插件: ' + fileLabel + ' (sha256: ' + loaded.sha256 + ')');
      console.log(formatLoginSection(loginSummary));
      console.log('');
      if (!doctorResult.check.ok) {
        console.log(formatCheckReport(fileLabel, doctorResult.check));
      }
      console.log(formatDoctorReport(doctorResult));
    }

    if (!combinedOk) process.exitCode = 1;
    return;
  }

  if (command === 'doctor') {
    const sharedRunner = initialCookies.length > 0 ? makeRunner(source, { initialCookies }) : undefined;
    const doctorResult = await runPluginDoctor(source, {
      query,
      variables,
      runner: sharedRunner,
      createRunner: makeRunner,
      probeFn: probe,
    });
    if (flags.traceOut) {
      writeJsonFile(flags.traceOut, {
        plugin: fileLabel,
        sha256: loaded.sha256,
        ok: doctorResult.ok,
        steps: sanitizeDoctorSteps(doctorResult.steps, rawDebug),
        coverage: doctorResult.coverage,
        trace: traceEntries,
      });
    }
    if (flags.json) {
      console.log(JSON.stringify(Object.assign({
        plugin: pluginMeta,
        sha256: loaded.sha256,
      }, doctorResult), null, 2));
    } else {
      console.log('插件: ' + fileLabel + ' (sha256: ' + loaded.sha256 + ')');
      if (!doctorResult.check.ok) {
        console.log(formatCheckReport(fileLabel, doctorResult.check));
      }
      console.log(formatDoctorReport(doctorResult));
    }
    if (!doctorResult.ok) process.exitCode = 1;
    return;
  }

  // Pre-flight Chrome 66 static check warning during interactive --login so subtle syntax/API traps surface upfront
  if (flags.login && flags.chrome66) {
    const preCheck = checkPluginSource(source);
    if (!preCheck.ok) {
      console.error(formatCheckReport(fileLabel, preCheck));
      console.error('[PrismLogin] 提示：检测到 Chrome 66 兼容风险（已启用 Chrome 66 严格沙箱继续模拟，可用 --no-chrome66 临时跳过）');
    }
  }

  const runner = makeRunner(source, { initialCookies });
  const desc = await runner.call('describe', [], variables);
  if (!desc.ok) throw new Error(String(desc.error || 'describe 失败'));
  const meta = desc.value;
  console.log(meta.platform + ' ' + (meta.version || '') + ' — ' + (meta.description || ''));

  const writeTraceIfNeeded = function (summary) {
    if (!flags.traceOut) return;
    const outPath = writeJsonFile(flags.traceOut, {
      plugin: fileLabel,
      sha256: loaded.sha256,
      platform: meta.platform,
      version: meta.version || '',
      summary,
      cookieJar: runner.jar.summary(),
      trace: traceEntries,
    });
    console.log('[PrismLogin] 诊断轨迹已保存：' + outPath);
  };

  if (flags.login || callMethod === 'login') {
    const loginResult = await runLoginDiagnostics(runner, meta, variables, {
      methodKey: flags.method,
      qrOut: flags.qrOut,
      intervalMs: flags.intervalMs,
      maxPolls: flags.maxPolls,
      verify: flags.verify,
      debugMode: flags.debugMode,
      renderQr: flags.qrTerminal,
    });
    if (loginResult.outcome === 'confirmed' && flags.session) {
      saveSessionFile(flags.session, loginResult.variables, runner.jar.exportSnapshot());
    }
    const cookieWarnings = traceEntries
      .filter(function (e) { return Boolean(e.cookieWarning); })
      .map(function (e) { return e.method + ' ' + e.url + ' -> ' + e.cookieWarning; });
    if (cookieWarnings.length > 0) {
      console.log('[PrismLogin] 捕获到 ' + cookieWarnings.length + ' 条宿主 Cookie 差异提醒：');
      cookieWarnings.slice(0, 8).forEach(function (w) { console.log('  ! ' + w); });
    }
    const loginSummary = buildLoginSummary(loginResult, rawDebug, cookieWarnings);
    writeTraceIfNeeded(Object.assign({}, loginSummary, { events: loginResult.events }));
    if (loginResult.outcome !== 'confirmed' || (flags.verify && loginResult.postLoginVerified === false)) {
      process.exitCode = 1;
    }
    return;
  }

  if (callMethod) {
    const result = await runner.call(callMethod, callArgs, variables);
    console.log(JSON.stringify(result, null, 2));
    const traceSummary = {
      callMethod,
      ok: result.ok,
      error: result.error ? sanitizeText(result.error, rawDebug) : null,
    };
    if (callMethod === 'getAccountInfo') {
      traceSummary.accountInfo = sanitizeAccountInfo(result, rawDebug);
    }
    writeTraceIfNeeded(traceSummary);
    if (!result.ok) process.exitCode = 1;
    return;
  }

  const searchType = sampleSearchTypes(meta)[0];
  if (!searchType) throw new Error('此插件未提供歌曲搜索或可取词的歌词搜索，请指定调用方法');
  const search = await runner.call('search', [query, page, searchType], variables);
  if (!search.ok) {
    writeTraceIfNeeded({
      query: sanitizeText(query, rawDebug),
      page,
      ok: false,
      error: search.error ? sanitizeText(search.error, rawDebug) : null,
    });
    throw new Error(String(search.error));
  }
  if (!Array.isArray(search.value?.data)) throw new Error('search 返回对象缺少 data 数组');
  const songs = searchType === 'lyric' ? search.value.data.filter(isLyricCandidate) : search.value.data;
  console.log((searchType === 'lyric' ? 'lyric ' : '') + 'search "' + query + '" page ' + page + ': ' + songs.length + ' 条, isEnd=' + search.value.isEnd);
  for (const song of songs.slice(0, 3)) {
    console.log('- ' + song.title + ' / ' + song.artist + ' · ' + (song.duration || 0) + 's');
    const tier = searchType === 'music' && sampleMediaTier(meta, song);
    if (tier) {
      const sourceRes = await runner.call('getMediaSource', [song, tier], variables);
      const url = sourceRes.value && sourceRes.value.url;
      if (!sourceRes.ok || !url) console.log('  media: ' + (sourceRes.error || '无播放地址'));
      else {
        console.log('  media: ' + url);
        console.log('  probe: ' + await probe(url, sourceRes.value.headers));
      }
    }
    if (meta.lyric) {
      const lyric = await runner.call('getLyric', [song], variables);
      const val = lyric.ok && lyric.value ? lyric.value : null;
      const lines = val && Array.isArray(val.lines) ? val.lines : null;
      const text = val && typeof val.rawLrc === 'string' ? val.rawLrc : '';
      if (lines && lines.length > 0) {
        const firstOrig = lines[0] && lines[0].original;
        const sample = typeof firstOrig === 'string'
          ? firstOrig
          : (Array.isArray(firstOrig) ? firstOrig.map(function (s) { return s && s.text ? s.text : ''; }).join('') : '');
        console.log('  lyric: lines=' + lines.length + (text ? ' (with rawLrc)' : ' (lines-only)') + (sample ? ' · ' + sample : ''));
      } else {
        console.log('  lyric: ' + (text ? text.split('\n').slice(0, 2).join(' / ') : '无'));
      }
    }
  }
  writeTraceIfNeeded({ query: sanitizeText(query, rawDebug), page, count: songs.length });
}

module.exports = {
  parseCliArgs,
  loadSessionFile,
  saveSessionFile,
  main,
};
