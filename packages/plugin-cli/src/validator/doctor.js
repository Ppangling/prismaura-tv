'use strict';

const {
  checkPluginSource,
  collapseRepeatedFindings,
  IPC_SPILL_THRESHOLD_CHARS,
  MAX_REPLY_CHARS,
} = require('./static-check.js');
const { sampleSearchTypes, isLyricCandidate, sampleMediaTier } = require('../samples.js');

const VALID_ACCOUNT_STATUSES = new Set(['authenticated', 'unauthenticated', 'expired', 'unknown']);
const VALID_LOGIN_STATES = new Set(['pending', 'scanned', 'confirmed', 'expired', 'failed']);

function privateKeysOf(obj) {
  if (!obj || typeof obj !== 'object') return [];
  return Object.keys(obj).filter((k) => k.startsWith('_') && obj[k] !== undefined && obj[k] !== null && obj[k] !== '');
}

function detectSmallArtworkDimension(url) {
  const s = String(url || '');
  if (!s) return null;
  for (const re of [/[?&]param=(\d{2,4})y(\d{2,4})\b/i, /\b(\d{2,4})x(\d{2,4})\b/i, /R(\d{2,4})x(\d{2,4})M/i]) {
    const m = s.match(re);
    if (m && Number(m[1]) > 0 && Number(m[2]) > 0 && Math.max(Number(m[1]), Number(m[2])) < 300) {
      return `${Number(m[1])}x${Number(m[2])}`;
    }
  }
  return null;
}

function auditTrackList(tracks, contextLabel) {
  const errors = [], warnings = [], seenIds = new Set();
  let warnedDuration = false, warnedArtwork = false, missingIdCount = 0, duplicateId = null;

  for (const item of tracks) {
    if (!item || typeof item !== 'object') continue;
    const rawId = item.id == null ? '' : String(item.id).trim();
    if (!rawId) missingIdCount++;
    else if (seenIds.has(rawId) && duplicateId === null) duplicateId = rawId;
    else seenIds.add(rawId);

    if (!warnedDuration && item.duration != null) {
      const dur = Number(item.duration);
      if (Number.isFinite(dur) && dur > 36000) {
        warnedDuration = true;
        warnings.push(`${contextLabel} 返回的曲目 duration=${dur} 疑似毫秒单位（协议要求单位为秒，如 240 表示 4 分钟）`);
      }
    }

    const art = item.artwork || item.coverImg || '';
    if (!warnedArtwork && art) {
      if (!/^https?:\/\//i.test(String(art))) {
        warnedArtwork = true;
        warnings.push(`${contextLabel} 曲目封面地址非 http(s) 协议：${String(art).slice(0, 60)}`);
      } else {
        const small = detectSmallArtworkDimension(art);
        if (small) {
          warnedArtwork = true;
          warnings.push(`${contextLabel} 曲目封面尺寸偏小（检测到 ${small}），电视大屏建议返回 >=500x500 封面以免发虚`);
        }
      }
    }
  }

  if (missingIdCount > 0) errors.push(`${contextLabel} 存在 ${missingIdCount} 首曲目缺少非空唯一 id（primaryKey 已废弃，曲目必须有非空 id）`);
  if (duplicateId !== null) warnings.push(`${contextLabel} 同一页内出现重复曲目 id="${duplicateId}"（多 P / 分集也须使用独立唯一 id）`);
  return { errors, warnings };
}

function validateMediaSourceObject(ms, label) {
  const errors = [], warnings = [];
  if (!ms || typeof ms !== 'object') {
    errors.push(`${label} getMediaSource 未返回有效对象`);
    return { ok: false, errors, warnings };
  }
  const url = typeof ms.url === 'string' ? ms.url.trim() : '';
  if (!url) {
    errors.push(`${label} getMediaSource 返回的 url 为空`);
    return { ok: false, errors, warnings };
  }
  try {
    const parsed = new URL(url);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
      errors.push(`${label} getMediaSource url 协议无效（仅支持 http/https）：${parsed.protocol}`);
    }
    if (parsed.username || parsed.password) {
      errors.push(`${label} getMediaSource url 禁止内嵌用户名或密码（宿主会直接拒绝该流地址）`);
    }
  } catch (_) {
    errors.push(`${label} getMediaSource 返回了无法解析的 URL`);
  }

  const hasEkey = typeof ms.ekey === 'string' && ms.ekey.trim().length > 0;
  const hasCek = typeof ms.cek === 'string' && ms.cek.trim().length > 0;
  if (hasEkey && hasCek) {
    errors.push(`${label} getMediaSource 同时返回了 ekey 与 cek（两者互斥，宿主 requireSupportedAudioEncryption 会直接抛错）`);
  }
  if (ms.maxAge !== undefined && ms.maxAge !== null && (typeof ms.maxAge !== 'number' || !Number.isFinite(ms.maxAge))) {
    warnings.push(`${label} MediaSource.maxAge 应为有限数字（秒），当前值 ${JSON.stringify(ms.maxAge)} 会回退默认 600 秒`);
  }
  return { ok: errors.length === 0, errors, warnings };
}

function validateLyricObject(lyricVal, label) {
  const errors = [], warnings = [];
  if (!lyricVal || typeof lyricVal !== 'object') return { errors, warnings, summary: '无歌词返回' };

  const serialized = JSON.stringify(lyricVal);
  if (serialized.length > MAX_REPLY_CHARS) {
    errors.push(`${label} getLyric 返回体积（${(serialized.length / 1024).toFixed(1)} KiB）超过宿主 2 MiB 硬上限`);
  } else if (serialized.length > IPC_SPILL_THRESHOLD_CHARS) {
    warnings.push(`${label} getLyric 返回体积（${(serialized.length / 1024).toFixed(1)} KiB）超过 128 KiB Binder 落盘阈值`);
  }

  const rawLrc = typeof lyricVal.rawLrc === 'string' ? lyricVal.rawLrc.trim() : '';
  const hasLines = Array.isArray(lyricVal.lines) && lyricVal.lines.length > 0;
  if (rawLrc) {
    if (/^krc1/i.test(rawLrc)) {
      errors.push(`${label} getLyric 返回了未解密的 KRC 歌词头（宿主不支持直接解析加密 KRC）`);
    } else if (rawLrc.startsWith('<?xml') && /<QrcInfos/i.test(rawLrc)) {
      errors.push(`${label} getLyric 返回了未提取正文的 QRC XML 容器（请提取 LyricContent 明文后再返回）`);
    } else if (/^\s*\[\d+,\d+\].*\(\d+,\d+(?:,\d+)?\)/m.test(rawLrc)) {
      warnings.push(`${label} getLyric.rawLrc 含 QRC/YRC 毫秒逐字标记，旧宿主上会显示乱码。建议 rawLrc 保持标准 [mm:ss.xx] LRC，检测到 env && env.capabilities && env.capabilities.structuredLyric 时把逐字内容放入 lines`);
    }
  }
  if (hasLines && !rawLrc) {
    warnings.push(`${label} getLyric 返回了结构化 lines（${lyricVal.lines.length} 行），未提供 rawLrc。有效 lines 可以独立使用，兼容旧宿主时建议补充标准行词`);
  }

  const summary = hasLines
    ? `结构化 lines (${lyricVal.lines.length} 行) + rawLrc=${rawLrc ? '齐全' : '缺失'}, ${(serialized.length / 1024).toFixed(1)} KiB`
    : (rawLrc ? `rawLrc (${rawLrc.split('\n').length} 行), ${(serialized.length / 1024).toFixed(1)} KiB` : '空歌词');
  return { errors, warnings, summary };
}

function summarizeFindingsForStep(items) {
  const collapsed = collapseRepeatedFindings(items, 2);
  const seen = new Set(), out = [];
  for (const f of collapsed.items) {
    const key = f.code || f.message;
    const loc = f.line ? `L${f.line}:${f.column} ` : '';
    const total = collapsed.counts.get(key) || 0;
    const foldNote = (!seen.has(key) && total > 2) ? ` [共 ${total} 处]` : '';
    const hintNote = (!seen.has(key) && f.hint) ? `（${f.hint}）` : '';
    seen.add(key);
    out.push(loc + f.message + foldNote + hintNote);
  }
  return out;
}

function makeStep(name, startedAt, detail, errors = [], warnings = [], statusOverride = null) {
  const status = statusOverride || (errors.length ? 'fail' : (warnings.length ? 'warn' : 'pass'));
  return { name, status, durationMs: Date.now() - startedAt, detail, errors, warnings };
}

function findDuplicateTrackId(tracks) {
  const seen = new Set();
  for (const item of tracks) {
    const id = item && item.id != null ? String(item.id).trim() : '';
    if (!id) continue;
    if (seen.has(id)) return id;
    seen.add(id);
  }
  return null;
}

async function runWarmReuseCheck(source, meta, query, variables, createRunner, sourceJar) {
  const t0 = Date.now();
  const stepErrors = [], stepWarnings = [];
  const warmRunner = createRunner(source, { chrome66: true, warm: true });
  if (sourceJar && typeof sourceJar.exportSnapshot === 'function' &&
      warmRunner && warmRunner.jar && typeof warmRunner.jar.importSnapshot === 'function') {
    warmRunner.jar.importSnapshot(sourceJar.exportSnapshot());
  }

  const descRes = await warmRunner.call('describe', [], variables);
  if (!descRes.ok) stepErrors.push(`热模块首次 describe 失败：${descRes.error}`);

  let repeatMethod = 'describe', repeatArgs = [];
  const searchType = sampleSearchTypes(meta)[0];
  if (searchType) { repeatMethod = 'search'; repeatArgs = [query, 1, searchType]; }
  else if (meta.hotSearch) { repeatMethod = 'getHotSearch'; }
  else if (meta.topLists) { repeatMethod = 'getTopLists'; }

  const call1 = await warmRunner.call(repeatMethod, repeatArgs, variables);
  const call2 = await warmRunner.call(repeatMethod, repeatArgs, variables);

  if (!call1.ok) {
    stepErrors.push(`热模块首次 ${repeatMethod} 调用失败：${call1.error}`);
  } else if (!call2.ok) {
    stepErrors.push(`热模块复用二次 ${repeatMethod} 调用失败（疑似模块级状态污染）：${call2.error}`);
  } else if (repeatMethod === 'search') {
    const list1 = call1.value && Array.isArray(call1.value.data) ? call1.value.data : [];
    const list2 = call2.value && Array.isArray(call2.value.data) ? call2.value.data : [];
    const dup1 = findDuplicateTrackId(list1), dup2 = findDuplicateTrackId(list2);
    if (!dup1 && dup2 !== null) {
      stepErrors.push(`热模块复用二次 search 出现新增重复曲目 id="${dup2}"（疑似模块级数组未重置导致跨调用污染）`);
    } else if (list1.length > 0 && list2.length === 0) {
      stepErrors.push(`热模块复用二次 search 返回空列表（首轮 ${list1.length} 首），疑似一次性模块状态被消费`);
    }
  } else if (repeatMethod === 'getHotSearch' || repeatMethod === 'getTopLists') {
    const arr1 = Array.isArray(call1.value) ? call1.value : null;
    const arr2 = Array.isArray(call2.value) ? call2.value : null;
    if (arr1 && arr2) {
      if (arr1.length > 0 && arr2.length === 0) {
        stepErrors.push(`热模块复用二次 ${repeatMethod} 返回空数组（首轮 ${arr1.length} 项），疑似状态污染`);
      } else if (arr1.length > 0 && arr2.length >= arr1.length * 2 &&
          JSON.stringify(arr2.slice(0, arr1.length)) === JSON.stringify(arr1)) {
        stepErrors.push(`热模块复用二次 ${repeatMethod} 返回翻倍累积数据（${arr1.length} -> ${arr2.length}），疑似模块级数组未清空`);
      }
    }
  } else if (JSON.stringify(call1.value) !== JSON.stringify(call2.value)) {
    stepErrors.push('热模块复用连续两次 describe 返回不一致');
  }

  return {
    repeatMethod,
    step: makeStep('热模块复用校验 (warmReuse)', t0, `describe + ${repeatMethod} × 2`, stepErrors, stepWarnings),
  };
}

/**
 * Tier 1 Live Contract Suite (`doctor`): offline `check` + multi-hop contract assertions,
 * warm-module reuse check, and structured coverage / uncovered reporting.
 */
async function runPluginDoctor(source, options = {}) {
  const query = options.query || '周杰伦';
  const variables = options.variables && typeof options.variables === 'object' ? options.variables : {};
  const createRunner = options.createRunner;
  const probeFn = options.probeFn;
  const checkWarm = options.checkWarm !== false;
  if (typeof createRunner !== 'function' && !options.runner) {
    throw new Error('runPluginDoctor requires options.createRunner');
  }

  const steps = [], checked = ['check (Chrome 66 语法与沙箱门禁)'], skipped = [], uncovered = [];
  const check = checkPluginSource(source, { runtimeCode: options.runtimeCode, appVersion: options.appVersion });
  steps.push({
    name: 'describe 沙箱纯度、Chrome 66 门禁与无状态重载校验',
    status: check.ok ? (check.warnings.length ? 'warn' : 'pass') : 'fail',
    durationMs: check.durationMs,
    detail: check.ok ? `${check.metadata.platform}${check.metadata.version ? ' v' + check.metadata.version : ''}` : `发现 ${check.errors.length} 处阻断项`,
    errors: summarizeFindingsForStep(check.errors),
    warnings: summarizeFindingsForStep(check.warnings),
  });

  if (!check.metadata) {
    return {
      ok: false,
      check,
      steps,
      coverage: {
        checked,
        skipped,
        uncovered: [
          '离线门禁未通过，未执行在线契约探测',
          '翻页边界（page >= 2 分页与 isEnd 终止一致性）',
          'Android WebView 真机内核渲染与 Media3 音视频真实解码/加密流播放',
        ],
      },
    };
  }

  checked.push('describe');
  const meta = check.metadata;
  const searchTypes = sampleSearchTypes(meta);

  const runner = options.runner || createRunner(source, { chrome66: true });
  const hasJarCookies = Boolean(runner && runner.jar && typeof runner.jar.summary === 'function' && runner.jar.summary().length > 0);
  const hasCredentials = Object.keys(variables).some((k) => String(variables[k] || '').trim().length > 0) || hasJarCookies;

  // 1. Unauthenticated account feed gate check (isolated empty variables & clean CookieJar)
  const accountFeedDefs = [
    { enabled: meta.userPlaylists, method: 'getUserPlaylists', label: '账号歌单' },
    { enabled: meta.dailyRecommend, method: 'getDailyRecommendations', label: '每日推荐' },
    { enabled: meta.personalRadar, method: 'getPersonalRadar', label: '私人雷达' },
  ].filter((d) => d.enabled);

  if (accountFeedDefs.length > 0 && typeof createRunner === 'function') {
    const t0 = Date.now(), anonRunner = createRunner(source, { chrome66: true });
    const stepWarnings = [], results = [];
    for (const feed of accountFeedDefs) {
      const res = await anonRunner.call(feed.method, [1], {});
      if (!res.ok) {
        results.push(`${feed.method}: 抛错合规`);
      } else {
        const list = res.value && Array.isArray(res.value.data) ? res.value.data : null;
        if (list && list.length === 0) {
          stepWarnings.push(`${feed.method}(1) 在无凭据时静默返回空列表 {data: []}（电视端将显示「暂无内容」而非引导用户登录，请改为 throw new Error(...)）`);
          results.push(`${feed.method}: 静默空列表`);
        } else {
          results.push(`${feed.method}: 匿名返回 ${list ? list.length : 0} 条`);
        }
      }
    }
    checked.push('未登录账号态门禁 (variables={})');
    steps.push(makeStep('未登录账号态门禁合规检测 (variables={})', t0, results.join(' · '), [], stepWarnings));
  }

  // 1b. Account info check
  if (meta.accountInfo) {
    const t0 = Date.now();
    const accRes = await runner.call('getAccountInfo', [], variables);
    if (!accRes.ok) {
      if (hasCredentials) {
        checked.push('getAccountInfo');
        steps.push(makeStep('账号状态检查 (getAccountInfo)', t0, accRes.error || '调用失败', [`getAccountInfo() 调用失败：${accRes.error}`]));
      } else {
        skipped.push('getAccountInfo (未提供登录凭据)');
        steps.push(makeStep('账号状态检查 (getAccountInfo)', t0, `未提供登录凭据，跳过（返回：${accRes.error}）`, [], [], 'skip'));
      }
    } else {
      const stepErrors = [], stepWarnings = [];
      const accVal = accRes.value && typeof accRes.value === 'object' ? accRes.value : null;
      const accStatus = accVal ? accVal.status : '';
      if (!accVal || !VALID_ACCOUNT_STATUSES.has(accStatus)) {
        stepErrors.push(`getAccountInfo() 返回了非法 status=${JSON.stringify(accStatus)}（仅允许 authenticated/unauthenticated/expired/unknown）`);
      } else if (hasCredentials && accStatus !== 'authenticated') {
        stepWarnings.push(`已携带登录凭据或 Cookie，但 getAccountInfo 返回 status="${accStatus}"`);
      }
      checked.push('getAccountInfo');
      steps.push(makeStep('账号状态检查 (getAccountInfo)', t0, `status=${accStatus || 'null'}`, stepErrors, stepWarnings));
    }
  }

  const baselinePrivateKeys = new Set();
  let mvSourceChecked = false, hotSearchChecked = false;

  // 2. Search -> MediaSource -> Probe -> Lyric -> MV
  for (const type of searchTypes) {
    const t0 = Date.now(), stepErrors = [], stepWarnings = [];
    const isMusic = type === 'music';
    const stepName = isMusic ? `搜索 → 播放 → 歌词链路 (${query})` : `歌词搜索 → getLyric (${query})`;
    checked.push(isMusic ? 'search(page=1)' : 'search(lyric,page=1)');
    const searchRes = await runner.call('search', [query, 1, type], variables);
    if (!searchRes.ok) {
      stepErrors.push(`search("${query}", 1, "${type}") 调用失败：${searchRes.error}`);
      steps.push(makeStep(stepName, t0, searchRes.error || '搜索失败', stepErrors, stepWarnings));
    } else {
      const val = searchRes.value || {};
      let tracks = Array.isArray(val.data) ? val.data : [];
      if (!Array.isArray(val.data)) stepErrors.push(`search(${type}) 返回对象缺少 data 数组`);
      if (val.isEnd !== undefined && typeof val.isEnd !== 'boolean') {
        stepWarnings.push(`search 返回的 isEnd 应为布尔值，当前为 ${typeof val.isEnd}`);
      }
      if (tracks.length === 0 && val.isEnd === false) {
        const page2 = await runner.call('search', [query, 2, type], variables);
        if (page2.ok && Array.isArray(page2.value?.data)) {
          tracks = page2.value.data;
          if (!tracks.length && page2.value.isEnd === false) {
            stepWarnings.push('search 连续多页返回 { data: [], isEnd: false }，请确认过滤后不会死循环续查');
          }
        } else {
          stepWarnings.push(`search(${type}) 空页续查失败，${page2.error || '返回对象缺少 data 数组'}`);
        }
      }

      if (!isMusic) {
        const candidates = tracks.filter(isLyricCandidate);
        if (candidates.length !== tracks.length) {
          stepErrors.push('search(lyric) 需返回带有非空 id 和 title 的歌曲候选');
        }
        tracks = candidates;
      }
      const trackAudit = auditTrackList(tracks, 'search');
      stepErrors.push(...trackAudit.errors);
      stepWarnings.push(...trackAudit.warnings);

      if (isMusic && tracks.length > 0) {
        for (const k of privateKeysOf(tracks[0])) {
          if (tracks.slice(0, Math.min(tracks.length, 5)).every((t) => privateKeysOf(t).includes(k))) {
            baselinePrivateKeys.add(k);
          }
        }
      }

      let resolvedMediaInfo = tracks.length ? '' : ' · 无候选曲目';
      if (isMusic && tracks.length > 0) {
        let anyResolved = false, lastMediaErr = '';
        for (const sample of tracks.slice(0, 2)) {
          const preferredTier = sampleMediaTier(meta, sample);
          if (!preferredTier) continue;
          const methodLabel = meta.media ? 'getMediaSource' : '静态直链';
          if (!checked.includes(methodLabel)) checked.push(methodLabel);
          const msRes = await runner.call('getMediaSource', [sample, preferredTier], variables);
          if (!msRes.ok) { lastMediaErr = msRes.error || '调用抛错'; continue; }
          if (!msRes.value || !msRes.value.url) { lastMediaErr = '返回 null 或空 url'; continue; }
          const v = validateMediaSourceObject(msRes.value, `search 曲目 "${sample.title || sample.id}"`);
          stepErrors.push(...v.errors);
          stepWarnings.push(...v.warnings);
          const probeText = (v.ok && typeof probeFn === 'function') ? ' -> ' + await probeFn(msRes.value.url, msRes.value.headers) : '';
          resolvedMediaInfo = ` · ${methodLabel}("${preferredTier}")${probeText}`;
          anyResolved = true;
          break;
        }
        if (!anyResolved && lastMediaErr) {
          stepWarnings.push(`search 前 ${Math.min(2, tracks.length)} 首曲目未能解析出播放链接（${lastMediaErr}）`);
          resolvedMediaInfo = ` · 未取得链接 (${lastMediaErr})`;
        }
      }

      let lyricSummary = '';
      if (tracks.length > 0 && meta.lyric) {
        checked.push(isMusic ? 'getLyric' : 'getLyric(lyric 候选)');
        const lyrRes = await runner.call('getLyric', [tracks[0]], variables);
        if (!lyrRes.ok) {
          stepWarnings.push(`getLyric 调用抛错：${lyrRes.error}`);
        } else {
          const lv = validateLyricObject(lyrRes.value, isMusic ? 'search 首曲' : 'lyric 搜索首项');
          stepErrors.push(...lv.errors);
          stepWarnings.push(...lv.warnings);
          lyricSummary = ' · lyric: ' + lv.summary;
        }
      }

      if (isMusic && tracks.length > 0 && meta.mvSource) {
        const mvSong = tracks.find((t) => t && typeof t.mvId === 'string' && t.mvId.trim());
        if (mvSong) {
          mvSourceChecked = true;
          checked.push('getMvSource');
          const mvRes = await runner.call('getMvSource', [mvSong], variables);
          if (!mvRes.ok) stepWarnings.push(`getMvSource(mvId=${mvSong.mvId}) 调用抛错：${mvRes.error}`);
          else if (mvRes.value && mvRes.value.url && !/^https?:\/\//i.test(String(mvRes.value.url))) {
            stepErrors.push(`getMvSource 返回了非 http(s) 地址：${mvRes.value.url}`);
          }
        }
      }

      steps.push(makeStep(stepName, t0, `${tracks.length} 首${resolvedMediaInfo}${lyricSummary}`, stepErrors, stepWarnings));
    }
  }

  // 3. Multi-hop Personal Radar & Daily Recommendations -> getMediaSource (catches missing `_src`)
  for (const trackFeed of [
    { enabled: meta.personalRadar, method: 'getPersonalRadar', label: '私人雷达' },
    { enabled: meta.dailyRecommend, method: 'getDailyRecommendations', label: '每日推荐' },
  ]) {
    if (!trackFeed.enabled) continue;
    const t0 = Date.now(), stepName = `${trackFeed.label} (${trackFeed.method}) → getMediaSource 跨跳校验`;
    const feedRes = await runner.call(trackFeed.method, [1], variables);
    if (!feedRes.ok) {
      if (!hasCredentials) {
        skipped.push(`${trackFeed.method} (未提供登录凭据)`);
        steps.push(makeStep(stepName, t0, `未提供 PRISM_VARS 登录凭据，跳过已登录数据拉取（返回：${feedRes.error}）`, [], [], 'skip'));
      } else {
        checked.push(`${trackFeed.method}(page=1)`);
        steps.push(makeStep(stepName, t0, feedRes.error || '调用失败', [`${trackFeed.method}(1) 调用失败：${feedRes.error}`]));
      }
      continue;
    }

    checked.push(`${trackFeed.method}(page=1)`);
    const stepErrors = [], stepWarnings = [];
    const list = (feedRes.value && Array.isArray(feedRes.value.data)) ? feedRes.value.data : [];
    const audit = auditTrackList(list, trackFeed.method);
    stepErrors.push(...audit.errors);
    stepWarnings.push(...audit.warnings);

    if (list.length > 0) {
      const sample = list[0], samplePriv = new Set(privateKeysOf(sample));
      const missingPriv = Array.from(baselinePrivateKeys).filter((k) => !samplePriv.has(k));
      if (missingPriv.length > 0) {
        stepWarnings.push(`字段差异告警：search 曲目包含私有字段 ${JSON.stringify(Array.from(baselinePrivateKeys))}，但 ${trackFeed.method} 曲目缺少 ${JSON.stringify(missingPriv)}`);
      }
      const preferredTier = sampleMediaTier(meta, sample);
      if (preferredTier) {
        const msRes = await runner.call('getMediaSource', [sample, preferredTier], variables);
        if (!msRes.ok || !msRes.value || !msRes.value.url) {
          const reason = !msRes.ok ? msRes.error : '返回空播放链接';
          stepErrors.push(missingPriv.length > 0
            ? `${trackFeed.method} -> getMediaSource("${preferredTier}") 链路断裂！缺失私有字段 ${JSON.stringify(missingPriv)}，调用结果：${reason}`
            : `${trackFeed.method} 首曲调用 getMediaSource("${preferredTier}") 失败：${reason}`);
        } else {
          const v = validateMediaSourceObject(msRes.value, `${trackFeed.method} 首曲`);
          stepErrors.push(...v.errors);
          stepWarnings.push(...v.warnings);
        }
      }
    }
    steps.push(makeStep(stepName, t0, `${list.length} 首曲目`, stepErrors, stepWarnings));
  }

  // 4. Multi-hop User Playlists -> getPlaylistInfo -> getMediaSource
  if (meta.userPlaylists && meta.sheetInfo) {
    const t0 = Date.now(), stepName = '账号歌单 → 歌单详情 → getMediaSource 三跳校验';
    const plRes = await runner.call('getUserPlaylists', [1], variables);
    if (!plRes.ok) {
      if (hasCredentials) checked.push('getUserPlaylists(page=1)');
      else skipped.push('getUserPlaylists (未提供登录凭据)');
      steps.push(makeStep(stepName, t0,
        hasCredentials ? plRes.error : `未提供 PRISM_VARS 登录凭据，跳过（返回：${plRes.error}）`,
        hasCredentials ? [`getUserPlaylists(1) 失败：${plRes.error}`] : [], [], hasCredentials ? 'fail' : 'skip'));
    } else {
      checked.push('getUserPlaylists(page=1)');
      const stepErrors = [], stepWarnings = [];
      const playlists = (plRes.value && Array.isArray(plRes.value.data)) ? plRes.value.data : [];
      if (playlists.length > 0) {
        const firstPl = playlists[0];
        if (!firstPl.id || !String(firstPl.id).trim()) stepErrors.push('getUserPlaylists 返回的歌单缺少非空 id');
        checked.push('getPlaylistInfo(page=1)');
        const detailRes = await runner.call('getPlaylistInfo', [firstPl, 1], variables);
        if (!detailRes.ok) {
          stepErrors.push(`getUserPlaylists -> getPlaylistInfo(item, 1) 失败：${detailRes.error}`);
        } else {
          const musicList = detailRes.value && Array.isArray(detailRes.value.musicList) ? detailRes.value.musicList : null;
          if (!musicList) {
            stepErrors.push('getPlaylistInfo 返回结构缺少 musicList 数组');
          } else if (musicList.length > 0) {
            const audit = auditTrackList(musicList, 'getPlaylistInfo');
            stepErrors.push(...audit.errors);
            stepWarnings.push(...audit.warnings);
            const firstSong = musicList[0];
            const missingPriv = Array.from(baselinePrivateKeys).filter((k) => !privateKeysOf(firstSong).includes(k));
            if (missingPriv.length > 0) stepWarnings.push(`歌单详情曲目相比 search 缺少私有字段 ${JSON.stringify(missingPriv)}`);
            const preferredTier = sampleMediaTier(meta, firstSong);
            if (preferredTier) {
              const msRes = await runner.call('getMediaSource', [firstSong, preferredTier], variables);
              if (!msRes.ok || !msRes.value || !msRes.value.url) {
                const reason = !msRes.ok ? msRes.error : '返回空播放链接';
                if (missingPriv.length > 0) stepErrors.push(`歌单详情曲目 -> getMediaSource 断裂（缺少私有字段 ${JSON.stringify(missingPriv)}）：${reason}`);
                else stepWarnings.push(`歌单详情首曲 getMediaSource 未取得链接：${reason}`);
              }
            }
          }
        }
      }
      steps.push(makeStep(stepName, t0, `${playlists.length} 张歌单`, stepErrors, stepWarnings));
    }
  }

  // 5. TopLists -> TopListDetail
  if (meta.topLists && meta.topDetail) {
    const t0 = Date.now(), stepErrors = [], stepWarnings = [];
    checked.push('getTopLists');
    const topRes = await runner.call('getTopLists', [], variables);
    let summary = '0 组榜单';
    if (!topRes.ok) stepErrors.push(`getTopLists() 失败：${topRes.error}`);
    else if (!Array.isArray(topRes.value)) stepErrors.push('getTopLists() 返回值必须为分组数组');
    else {
      const groups = topRes.value;
      const firstGroup = groups.find((g) => g && Array.isArray(g.data) && g.data.length > 0);
      summary = `${groups.length} 组榜单`;
      if (firstGroup) {
        checked.push('getTopListDetail(page=1)');
        const firstBoard = firstGroup.data[0];
        const detailRes = await runner.call('getTopListDetail', [firstBoard, 1], variables);
        if (!detailRes.ok) stepErrors.push(`getTopListDetail("${firstBoard.title || firstBoard.id}", 1) 失败：${detailRes.error}`);
        else {
          const list = detailRes.value && Array.isArray(detailRes.value.musicList) ? detailRes.value.musicList : null;
          if (!list) stepErrors.push('getTopListDetail 返回对象缺少 musicList 数组');
          else {
            const audit = auditTrackList(list, 'getTopListDetail');
            stepErrors.push(...audit.errors);
            stepWarnings.push(...audit.warnings);
            summary += ` · 首榜 ${list.length} 首`;
          }
        }
      }
    }
    steps.push(makeStep('榜单列表 → 榜单详情闭环', t0, summary, stepErrors, stepWarnings));
  }

  // 5b. RecommendPlaylistTags -> RecommendPlaylistsByTag -> PlaylistInfo
  if (meta.recommendTags && meta.recommendSheets && meta.sheetInfo) {
    const t0 = Date.now(), stepErrors = [], stepWarnings = [];
    checked.push('getRecommendPlaylistTags');
    const tagRes = await runner.call('getRecommendPlaylistTags', [], variables);
    let summary = '推荐分类';
    if (!tagRes.ok) {
      stepErrors.push(`getRecommendPlaylistTags() 失败：${tagRes.error}`);
    } else {
      const val = tagRes.value || {};
      const pinned = Array.isArray(val.pinned) ? val.pinned : [];
      const groups = Array.isArray(val.data) ? val.data : [];
      const firstGroupTag = groups.find((g) => g && Array.isArray(g.data) && g.data.length > 0);
      const sampleTag = pinned[0] || (firstGroupTag && firstGroupTag.data[0]) || { id: '', title: '默认' };
      checked.push('getRecommendPlaylistsByTag(page=1)');
      const sheetsRes = await runner.call('getRecommendPlaylistsByTag', [sampleTag, 1], variables);
      if (!sheetsRes.ok) {
        stepErrors.push(`getRecommendPlaylistsByTag("${sampleTag.title || sampleTag.id}", 1) 失败：${sheetsRes.error}`);
      } else {
        const sheets = sheetsRes.value && Array.isArray(sheetsRes.value.data) ? sheetsRes.value.data : [];
        summary = `tag="${sampleTag.title || sampleTag.id || '默认'}" -> ${sheets.length} 张推荐歌单`;
        if (sheets.length > 0) {
          if (!checked.includes('getPlaylistInfo(page=1)')) checked.push('getPlaylistInfo(page=1)');
          const detailRes = await runner.call('getPlaylistInfo', [sheets[0], 1], variables);
          if (!detailRes.ok) stepErrors.push(`推荐歌单 -> getPlaylistInfo("${sheets[0].title || sheets[0].id}", 1) 失败：${detailRes.error}`);
          else {
            const list = detailRes.value && Array.isArray(detailRes.value.musicList) ? detailRes.value.musicList : null;
            if (!list) stepErrors.push('推荐歌单 getPlaylistInfo 返回缺少 musicList 数组');
            else {
              const audit = auditTrackList(list, '推荐歌单详情');
              stepErrors.push(...audit.errors);
              stepWarnings.push(...audit.warnings);
              summary += ` · 首单 ${list.length} 首`;
            }
          }
        }
      }
    }
    steps.push(makeStep('推荐分类 → 推荐歌单 → 歌单详情闭环', t0, summary, stepErrors, stepWarnings));
  }

  // 6. Non-interactive QR Login Session & First Poll Smoke Test
  if (meta.loginQr && !options.skipLoginSmoke) {
    const t0 = Date.now(), stepErrors = [], stepWarnings = [];
    const methods = Array.isArray(meta.loginMethods) ? meta.loginMethods : [];
    const methodKey = (methods[0] && methods[0].key) || '';
    const loginRunner = typeof createRunner === 'function' ? createRunner(source, { chrome66: true }) : runner;
    checked.push('loginQr (getLoginSession + 首轮 pollLoginStatus)');
    const sessRes = await loginRunner.call('getLoginSession', [methodKey], variables);
    let detail = `method="${methodKey || '默认'}"`;
    if (!sessRes.ok || !sessRes.value || typeof sessRes.value !== 'object') {
      stepErrors.push(`getLoginSession("${methodKey}") 失败：${sessRes.error || '未返回对象'}`);
    } else {
      const opened = sessRes.value;
      const sessionKey = typeof opened.session === 'string' ? opened.session.trim() : '';
      const qrText = typeof opened.qrText === 'string' ? opened.qrText.trim() : '';
      const qrBase64 = typeof opened.qrImageBase64 === 'string' ? opened.qrImageBase64.trim() : '';
      if (!sessionKey) stepErrors.push('getLoginSession 返回缺少非空 session 字符串');
      if (!qrText && !qrBase64) stepErrors.push('getLoginSession 返回的 qrText 与 qrImageBase64 均为空');
      if (/^data:/i.test(qrBase64)) {
        stepErrors.push('qrImageBase64 包含 "data:..." URI 前缀（电视端 Base64.decode(NO_WRAP) 会直接解码失败，请仅返回纯 Base64 字符串）');
      }
      if (sessionKey) {
        const pollRes = await loginRunner.call('pollLoginStatus', [sessionKey], variables);
        if (!pollRes.ok || !pollRes.value || typeof pollRes.value !== 'object') {
          stepErrors.push(`首轮 pollLoginStatus 失败：${pollRes.error || '未返回状态对象'}`);
        } else {
          const st = pollRes.value.state;
          if (!VALID_LOGIN_STATES.has(st)) {
            stepErrors.push(`pollLoginStatus 返回了非法 state=${JSON.stringify(st)}（仅允许 pending/scanned/confirmed/expired/failed）`);
          } else {
            detail += ` -> session 正常, 首轮 state=${st}`;
          }
        }
      }
    }
    steps.push(makeStep('扫码登录出码与无状态首轮轮询冒烟 (loginQr)', t0, detail, stepErrors, stepWarnings));
  } else if (meta.loginQr && options.skipLoginSmoke) {
    skipped.push('loginQr (skipLoginSmoke)');
  }

  // 7. Warm-module reuse check
  if (checkWarm && typeof createRunner === 'function') {
    const warmResult = await runWarmReuseCheck(source, meta, query, variables, createRunner, runner && runner.jar);
    if (warmResult.repeatMethod === 'getHotSearch') hotSearchChecked = true;
    checked.push(`warmReuse (热模块复用: ${warmResult.repeatMethod}×2)`);
    steps.push(warmResult.step);
  } else if (!checkWarm) {
    skipped.push('warmReuse (checkWarm=false)');
  }

  // Explicit uncovered summary
  uncovered.push('翻页边界（page >= 2 分页与 isEnd 终止一致性）');
  uncovered.push('Android WebView 真机内核渲染与 Media3 音视频真实解码/加密流播放');
  if (meta.albumInfo) uncovered.push('getAlbumInfo（专辑详情未自动执行）');
  if (meta.artistWorks) uncovered.push('getArtistWorks（歌手作品未自动执行）');
  if (meta.hotSearch && !hotSearchChecked) uncovered.push('getHotSearch（热搜词未自动执行）');
  if (meta.importSheet) uncovered.push('importMusicSheet（歌单导入未自动执行）');
  if (meta.importItem) uncovered.push('importMusicItem（单曲导入未自动执行）');
  if (meta.mvSource && !mvSourceChecked) uncovered.push('getMvSource（首屏搜索结果无 mvId 样本，未触发）');
  if (Array.isArray(meta.supportedSearchType)) {
    const untested = meta.supportedSearchType.filter(t => t && !searchTypes.includes(t));
    if (untested.length > 0) uncovered.push(`未自动执行的搜索类型（${untested.join('/')}）`);
  }
  if (meta.loginQr && !hasCredentials) uncovered.push('扫码确认后完整登录态切换（请使用 doctor --login 实测）');

  const hasFail = !check.ok || steps.some((s) => s.status === 'fail');
  return { ok: !hasFail, check, steps, coverage: { checked, skipped, uncovered } };
}

function formatDoctorReport(result) {
  const lines = [];
  for (const step of result.steps) {
    const badge = step.status === 'pass'
      ? '[PASS]'
      : (step.status === 'warn' ? '[WARN]' : (step.status === 'skip' ? '[SKIP]' : '[FAIL]'));
    lines.push(`${badge} ${step.name} (${step.durationMs}ms)${step.detail ? ' -> ' + step.detail : ''}`);
    for (const err of step.errors || []) lines.push(`  ✗ ${err}`);
    for (const warn of step.warnings || []) lines.push(`  ! ${warn}`);
  }
  const cov = result && result.coverage;
  if (cov && Array.isArray(cov.skipped) && cov.skipped.length > 0) {
    lines.push(`[INFO] 已跳过项：${cov.skipped.join('；')}`);
  }
  if (cov && Array.isArray(cov.uncovered) && cov.uncovered.length > 0) {
    lines.push('[INFO] 未覆盖项：');
    for (const item of cov.uncovered) lines.push(`  - ${item}`);
  }
  return lines.join('\n');
}

module.exports = {
  runPluginDoctor,
  formatDoctorReport,
};
