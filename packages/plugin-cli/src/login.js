'use strict';

const { loginReason, sanitizeText, sanitizeVariablesSummary } = require('./sanitize.js');
const { saveQrArtifact, detectTerminalQrSupport, formatTerminalQrUnsupportedHint } = require('./qr.js');

const DEFAULT_LOGIN_UNCOVERED = [
  '翻页边界（page >= 2 分页与 isEnd 终止一致性）',
  '登录后音频取流与真实播放解码（请使用 doctor --login 校验 getMediaSource，并在 Android TV 端实测 Media3 解码）',
];

function buildLoginUncovered(meta, verify, confirmed) {
  const list = DEFAULT_LOGIN_UNCOVERED.slice();
  if (!confirmed) {
    list.unshift('登录尚未确认，未执行登录后账号状态与账号信息流校验');
    return list;
  }
  if (!verify) {
    list.push('登录态后置验证（因 --no-verify 跳过 getAccountInfo 与账号信息流验证）');
  } else if (!meta.accountInfo) {
    list.push('getAccountInfo（插件未声明该接口）');
  }
  return list;
}

/**
 * Reproduces PluginSettings.kt PluginLoginQr + onApplied + refreshAccountInfo + account feeds end-to-end.
 */
async function runLoginDiagnostics(runner, meta, initialVariables, options = {}) {
  const intervalMs = Math.max(50, Number(options.intervalMs || 2000));
  const maxPolls = options.maxPolls > 0 ? Number(options.maxPolls) : Infinity;
  const verify = options.verify !== false;
  const renderQr = options.renderQr !== false;
  const rawDebug = options.debugMode === 'raw';
  const emit = typeof options.log === 'function' ? options.log : console.log;
  const events = [];

  function logLine(tag, msg, extra) {
    const record = Object.assign({ ts: new Date().toISOString(), tag, msg }, extra || {});
    events.push(record);
    emit('[' + tag + '] ' + msg);
  }

  function presentQr(artifact, rotated) {
    const prefix = rotated ? '插件轮换二维码' : '二维码已生成';
    if (artifact.qrImagePath) {
      logLine('PrismLogin', prefix + '（图片格式），已保存：' + artifact.qrImagePath + '（请打开图片扫码）');
      return;
    }
    const support = detectTerminalQrSupport(artifact.terminalQr, {
      renderQr,
      forceTerminalQr: options.forceTerminalQr === true,
      stream: options.terminalStream,
      env: options.terminalEnv,
    });
    if (support.supported) {
      const savedNote = artifact.qrTextPath ? '（已同步写入 ' + artifact.qrTextPath + '）' : '';
      logLine('PrismLogin', prefix + '，请直接使用手机扫描下方二维码' + savedNote + '：');
      emit(artifact.terminalQr);
    } else {
      const hint = formatTerminalQrUnsupportedHint(support);
      if (hint) logLine('PrismLogin', (rotated ? prefix + '；' : '') + hint);
      const savedNote = artifact.qrTextPath ? '（已写入 ' + artifact.qrTextPath + '）' : '';
      logLine('PrismLogin', '二维码原文（qrText）：' + sanitizeText(artifact.qrText, rawDebug) + savedNote);
    }
  }

  function failReturn(payload) {
    return Object.assign({
      loginOk: false,
      accountInfoOk: null,
      accountFeedsOk: null,
      postLoginVerified: false,
      uncovered: buildLoginUncovered(meta, verify, false),
      events,
    }, payload);
  }

  if (!meta.loginQr) {
    throw new Error('插件未声明扫码登录能力（需同时实现 getLoginSession 与 pollLoginStatus 且未被 capabilities.loginQr=false 关闭）');
  }

  const methods = Array.isArray(meta.loginMethods) ? meta.loginMethods : [];
  const methodKey = options.methodKey != null
    ? String(options.methodKey)
    : ((methods[0] && methods[0].key) || '');
  const platformSlug = String(meta.platform || 'plugin').replace(/[^a-zA-Z0-9_-]/g, '_') || 'plugin';

  logLine('PrismLogin', '获取二维码：' + meta.platform + (meta.version ? ' v' + meta.version : '') +
    ' 方式=' + (methodKey || '默认') +
    (methods.length > 1 ? '（可选：' + methods.map(function (m) { return m.key + ':' + m.name; }).join(', ') + '）' : ''));

  let variables = Object.assign({}, initialVariables || {});
  const sessionRes = await runner.call('getLoginSession', [methodKey], variables);
  if (!sessionRes.ok || !sessionRes.value || typeof sessionRes.value !== 'object') {
    const why = sessionRes.error || '该音源没有返回登录会话';
    const safeWhy = sanitizeText(why, rawDebug);
    logLine('PrismLogin', '获取二维码失败：' + safeWhy + ' | UI截断=' + loginReason(safeWhy),
      { level: 'WARN', rawError: safeWhy });
    return failReturn({ outcome: 'session_failed', error: why, variables });
  }

  const opened = sessionRes.value;
  let sessionKey = typeof opened.session === 'string' ? opened.session : '';
  if (!sessionKey.trim()) {
    logLine('PrismLogin', '该音源没有返回登录会话标识（session 为空）', { level: 'WARN' });
    return failReturn({ outcome: 'invalid_session', error: '缺少 session', variables });
  }

  const qrArtifact = saveQrArtifact(opened, platformSlug, options.qrOut);
  if (qrArtifact.hasDataUriPrefix) {
    const errMsg = 'qrImageBase64 包含 "data:..." URI 前缀，电视端 Base64.decode(NO_WRAP) 会解码失败，请去掉前缀仅返回纯 Base64';
    logLine('PrismLogin', errMsg, { level: 'WARN' });
    return failReturn({ outcome: 'invalid_qr', error: errMsg, variables });
  }
  if (!qrArtifact.qrImagePath && !qrArtifact.qrText) {
    logLine('PrismLogin', '该音源没有返回可用的二维码（qrText 与 qrImageBase64 均为空）', { level: 'WARN' });
    return failReturn({ outcome: 'invalid_qr', error: '缺少二维码内容', variables });
  }

  presentQr(qrArtifact, false);
  if (opened.hint) {
    logLine('PrismLogin', '提示：' + sanitizeText(opened.hint, rawDebug));
  }

  function resolveDeadline(payload) {
    const rawSec = Number(payload && payload.expiresIn != null ? payload.expiresIn : opened.expiresIn);
    if (Number.isFinite(rawSec) && rawSec > 0) {
      return Date.now() + Math.min(rawSec, 86400) * 1000;
    }
    return Infinity;
  }

  let expiresAt = resolveDeadline(opened);
  logLine('PrismLogin', '二维码已出，开始每 ' + (intervalMs / 1000) + ' 秒轮询（每次调用均按真机重载模块）');

  let pollIndex = 0;
  while (pollIndex < maxPolls) {
    await new Promise(function (resolve) { setTimeout(resolve, intervalMs); });
    if (Date.now() >= expiresAt) {
      logLine('PrismLogin', '二维码已过期（超过 expiresIn 倒计时）', { level: 'WARN' });
      return failReturn({ outcome: 'expired', pollIndex, variables });
    }

    pollIndex++;
    const poll = await runner.call('pollLoginStatus', [sessionKey], variables);
    if (!poll.ok) {
      const failure = poll.error || '未知错误';
      const safeFailure = sanitizeText(failure, rawDebug);
      logLine('PrismLogin', '轮询 #' + pollIndex + ' 调用抛错：raw=' + safeFailure +
        ' | UI=' + loginReason(safeFailure), { level: 'WARN', pollIndex, rawError: safeFailure });
      return failReturn({ outcome: 'poll_threw', pollIndex, error: failure, variables });
    }

    const stateObj = (poll.value && typeof poll.value === 'object') ? poll.value : {};
    const state = typeof stateObj.state === 'string' ? stateObj.state : '';
    const rawMessage = typeof stateObj.message === 'string' ? stateObj.message : '';
    const safeMessage = sanitizeText(rawMessage, rawDebug);
    const uiMessage = loginReason(safeMessage);
    const truncated = rawMessage.length > 60;

    if (state !== 'confirmed' && typeof stateObj.session === 'string' && stateObj.session.trim() && stateObj.session !== sessionKey) {
      sessionKey = stateObj.session;
      const rotatedQr = saveQrArtifact(stateObj, platformSlug, options.qrOut);
      if (rotatedQr.hasDataUriPrefix) {
        const errMsg = '轮换二维码 qrImageBase64 包含 "data:..." URI 前缀，电视端将显示「新的二维码无法显示」';
        logLine('PrismLogin', errMsg, { level: 'WARN' });
        return failReturn({ outcome: 'invalid_qr', pollIndex, error: errMsg, variables });
      }
      expiresAt = resolveDeadline(stateObj);
      presentQr(rotatedQr, true);
    }

    logLine('PrismLogin', '轮询 #' + pollIndex + ' state=' + (state || '<empty>') +
      (rawMessage ? ' message=' + safeMessage : '') +
      (truncated ? ' [TV截断: ' + uiMessage + ']' : ''),
      { pollIndex, state, rawMessage: safeMessage, uiMessage });

    if (state === 'pending' || state === 'scanned') {
      continue;
    }

    if (state === 'confirmed') {
      const returned = (stateObj.variables && typeof stateObj.variables === 'object') ? stateObj.variables : {};
      const returnedKeys = Object.keys(returned);
      const merged = Object.assign({}, variables);
      for (const key of returnedKeys) {
        merged[key] = returned[key] == null ? '' : String(returned[key]);
      }
      variables = merged;
      const jarSummary = runner.jar ? runner.jar.summary() : [];
      logLine('PrismLogin', '登录成功，写入配置键：' + JSON.stringify(returnedKeys) +
        '（合并后 variables 键：' + JSON.stringify(Object.keys(variables)) +
        '，自动 CookieJar 条目：' + JSON.stringify(jarSummary.map(function (c) { return c.name + '@' + c.domain; })) + '）',
        { returnedKeys, mergedVariables: sanitizeVariablesSummary(variables), cookieJarCount: jarSummary.length });

      let accountInfo = null;
      let accountInfoOk = null;
      let accountFeedsOk = null;
      let postLoginVerified = true;
      const accountFeeds = {};

      if (verify && meta.accountInfo) {
        logLine('PrismLogin', '按 TV 宿主顺序调用 getAccountInfo，传入最新合并配置键：' + JSON.stringify(Object.keys(variables)));
        const accRes = await runner.call('getAccountInfo', [], variables);
        accountInfo = accRes;
        if (accRes.ok) {
          const accVal = accRes.value && typeof accRes.value === 'object' ? accRes.value : null;
          const accStatus = accVal ? accVal.status : 'null';
          logLine('PrismLogin', 'getAccountInfo 返回：status=' + accStatus +
            (accVal && accVal.message ? ' message=' + sanitizeText(accVal.message, rawDebug) : ''),
            { accountStatus: accStatus, hasProfile: Boolean(accVal && accVal.profile) });
          if (accStatus === 'authenticated') {
            accountInfoOk = true;
          } else {
            accountInfoOk = false;
            postLoginVerified = false;
            logLine('PrismLogin', '[告警] 扫码已返回 confirmed，但紧随其后的 getAccountInfo 状态为 "' + accStatus +
              '"（电视端会显示凭证失效/未登录！请核查返回的 variables 键名或 CookieJar 域名是否匹配网关）', { level: 'WARN' });
          }
        } else {
          accountInfoOk = false;
          postLoginVerified = false;
          const safeAccErr = sanitizeText(accRes.error, rawDebug);
          logLine('PrismLogin', 'getAccountInfo 抛错：' + safeAccErr, { level: 'WARN', error: safeAccErr });
        }
      }

      if (verify) {
        const enabledFeeds = [
          { enabled: meta.userPlaylists, method: 'getUserPlaylists' },
          { enabled: meta.dailyRecommend, method: 'getDailyRecommendations' },
          { enabled: meta.personalRadar, method: 'getPersonalRadar' },
        ].filter(function (f) { return f.enabled; });

        if (enabledFeeds.length > 0) {
          accountFeedsOk = true;
          for (const feedSpec of enabledFeeds) {
            const feedRes = await runner.call(feedSpec.method, [1], variables);
            if (feedRes.ok) {
              const count = feedRes.value && Array.isArray(feedRes.value.data) ? feedRes.value.data.length : 0;
              accountFeeds[feedSpec.method] = { ok: true, count };
              logLine('PrismLogin', '登录后验证 ' + feedSpec.method + '(1) -> 成功 (' + count + ' 条)');
            } else {
              accountFeedsOk = false;
              postLoginVerified = false;
              accountFeeds[feedSpec.method] = { ok: false, error: sanitizeText(feedRes.error, rawDebug) };
              logLine('PrismLogin', '[告警] 登录后验证 ' + feedSpec.method + '(1) 抛错：' + sanitizeText(feedRes.error, rawDebug), { level: 'WARN' });
            }
          }
        }
      }

      return {
        outcome: 'confirmed',
        loginOk: true,
        accountInfoOk,
        accountFeedsOk,
        postLoginVerified,
        pollIndex,
        returnedKeys,
        variables,
        accountInfo,
        accountFeeds,
        uncovered: buildLoginUncovered(meta, verify, true),
        events,
      };
    }

    if (state === 'expired') {
      logLine('PrismLogin', '二维码失效：' + (safeMessage || '请重新获取二维码后扫码登录'), { level: 'WARN' });
      return failReturn({ outcome: 'expired', pollIndex, message: rawMessage, variables });
    }

    if (state === 'failed') {
      logLine('PrismLogin', '扫码登录失败（state=failed）：raw=' + safeMessage +
        (truncated ? ' | UI=' + uiMessage : ''), { level: 'WARN' });
      return failReturn({ outcome: 'failed', pollIndex, message: rawMessage, variables });
    }

    logLine('PrismLogin', '登录状态未知：state=' + JSON.stringify(state) + ' message=' + safeMessage, { level: 'WARN' });
    return failReturn({ outcome: 'unknown_state', pollIndex, state, message: rawMessage, variables });
  }

  logLine('PrismLogin', '已达到最大轮询次数（' + maxPolls + '），停止轮询', { level: 'WARN' });
  return failReturn({ outcome: 'max_polls_reached', pollIndex, variables });
}

module.exports = {
  runLoginDiagnostics,
};
