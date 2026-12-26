import { dismissFeedback, poll, send, submitAction } from "../api/client";
import type { ChoicePreferenceKey, RemoteSnapshot } from "../api/snapshot";
import { cloudState, hostName, isPlaybackLoading, modeShort, navigationState, preferencesState, qualityName, queuePlacements, searchState, sessionState, sheetsState, sourcesState } from "../store/state";
import { $, esc, tick, toast, type FocusTarget } from "../views/dom";
import { platformIcon, trackCover } from "../views/artwork";
import { importCapableSources, preferenceValue, render } from "../views/player";
import { isAccountFeedSessionChanged, syncAccountFeedSession } from "../views/cloud";
import { accountMarkup, healthMarkup, sourceNode } from "../views/sources";

type RemoteSource = RemoteSnapshot["sources"][number];

export function preferenceChoices(key: keyof RemoteSnapshot, s: RemoteSnapshot): {id:string; label:string; platformIcon?:string}[]{
  if (key === "mode") return [{id:"sequential",label:"顺序播放"},{id:"repeat_all",label:"列表循环"},{id:"repeat_one",label:"单曲循环"},{id:"shuffle",label:"随机播放"}];
  if (key === "preferredQuality" || key === "quality") return Array.from(new Set(["low","standard","high","super"].concat(s.preferredQuality || s.quality || []))).map(function(id){ return {id:id,label:qualityName(id)}; });
  if (key === "loudnessTargetLufs") return [{id:"-14",label:"响亮（-14 LUFS）"},{id:"-16",label:"标准（-16 LUFS）"},{id:"-18",label:"柔和（-18 LUFS）"}];
  if (key === "pluginWorkerLimit") {
    var autoWorkers = Number(s && s.automaticWorkers);
    var autoLabel = autoWorkers > 0 ? ("自动 · " + autoWorkers + " 个") : "自动";
    return ["0","1","2","3","4"].map(function(id){ return {id:id,label:id === "0" ? autoLabel : id + " 个音源"}; });
  }
  if (key === "lyricFontLevel") return ["小","标准","大","特大"].map(function(id){ return {id:id,label:id}; });
  if (key === "galleryStyle") return [{id:"architect",label:"建筑画框"},{id:"vinyl",label:"黑胶唱机"},{id:"poster",label:"静夜画报"}];
  if (key === "playerIdleMinutes") return [{id:"3",label:"3 分钟"},{id:"5",label:"5 分钟"},{id:"10",label:"10 分钟"}];
  if (key === "playerIdleAction") return [{id:"gallery",label:"氛围画框"},{id:"immersion",label:"沉浸歌词"},{id:"screen_off",label:"纯黑熄屏"}];
  var capability = key === "recommendationSource" ? "supportsRecommendations" : key === "chartSource" ? "supportsCharts" : null;
  return capability ? (s.sources || []).filter(function(source){ return source.enabled && source[capability]; }).map(function(source){ return {id:source.id,label:source.name,platformIcon:source.platformIcon}; }) : [];
}
export function showPreference(key: ChoicePreferenceKey){
  if (!sessionState.snapshot) return;
  var control = document.querySelector<HTMLButtonElement>('.setting-choice[data-preference="' + key + '"]');
  if (!control || control.disabled) return;
  sheetsState.sheetPreferenceKey = key;
  var choices = preferenceChoices(key, sessionState.snapshot), current = String(preferenceValue(key, sessionState.snapshot));
  sheetsState.sheetPreferenceSignature = JSON.stringify([current, choices, !!sessionState.snapshot.restoreBusy]);
  openSheet(control.querySelector("b").textContent, choices.map(function(choice){
    var on = choice.id === current;
    return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-setting-choice="' + esc(choice.id) + '" aria-pressed="' + on + '">' + platformIcon(choice.platformIcon) + '<span>' + esc(choice.label) + '</span>' + (on ? tick : '') + '</button>';
  }).join(""), "preference");
}
function lyricFallbackChoices(s: RemoteSnapshot){
  return [
    {key:"lyricLrclib", label:"LRCLIB", desc:"开放词库，部分歌曲支持逐词高亮", on:!!(s && s.lyricLrclib)},
    {key:"lyricKugou", label:"酷狗", desc:"可查找中文歌曲的逐行歌词", on:!!(s && s.lyricKugou)},
    {key:"lyricNetease", label:"网易云", desc:"部分歌曲提供逐字歌词和翻译", on:!!(s && s.lyricNetease)}
  ];
}
export function showLyricFallbacks(){
  if (!sessionState.snapshot) return;
  var items = lyricFallbackChoices(sessionState.snapshot);
  sheetsState.sheetLyricFallbackSignature = JSON.stringify([items.map(function(i){ return i.on; }), !!sessionState.snapshot.restoreBusy]);
  var body = '<p class="meta">选择可在缺词时自动查询的外部词库。跨插件搜索由独立开关控制。</p>' + items.map(function(item){
    var busy = !!sessionState.snapshot.restoreBusy || preferencesState.pendingPreferences.has(item.key);
    return '<button type="button" class="sheet-option' + (item.on ? ' on' : '') + '" data-lyric-fallback-key="' + esc(item.key) + '" aria-pressed="' + item.on + '"' + (busy ? ' disabled' : '') + '>'
      + '<span>' + esc(item.label) + '<small>' + esc(item.desc) + '</small></span>' + (item.on ? tick : '') + '</button>';
  }).join("");
  openSheet("补充词库 · 可多选", body, "lyricFallbacks");
}
export function radioCapableSources(s: RemoteSnapshot | null){
  var list = ((s && s.sources) || []).filter(function(source){
    return source.enabled && (source.supportsDailyRecommend || source.supportsPersonalRadar || source.supportsRecommendations || source.supportsCharts);
  });
  var personalized = list.filter(function(source){ return !!(source.supportsDailyRecommend || source.supportsPersonalRadar); });
  var others = list.filter(function(source){ return !(source.supportsDailyRecommend || source.supportsPersonalRadar); });
  return personalized.concat(others);
}
function radioSourceDesc(source: RemoteSource){
  var parts: string[] = [];
  if (source.supportsDailyRecommend) parts.push("每日推荐");
  if (source.supportsPersonalRadar) parts.push("私人雷达");
  if (source.supportsRecommendations) parts.push("推荐歌单");
  if (source.supportsCharts) parts.push("排行榜");
  if ((source.supportsDailyRecommend || source.supportsPersonalRadar) && source.accountFeedNeedsLogin) parts.push("待登录");
  return parts.join(" · ");
}
function radioSourcesSignatureOf(s: RemoteSnapshot | null){
  var list = radioCapableSources(s);
  return JSON.stringify([
    (s && s.radioSources) || [],
    list.map(function(i){ return [i.id, i.name, i.platformIcon, radioSourceDesc(i)]; }),
    !!(s && s.restoreBusy),
    preferencesState.pendingPreferences.has("radioSources")
  ]);
}
export function showRadioSources(){
  if (!sessionState.snapshot) return;
  var s = sessionState.snapshot;
  var list = radioCapableSources(s);
  var selectedIds = (s.radioSources || []).filter(function(id){ return list.some(function(src){ return src.id === id; }); });
  var busy = !!s.restoreBusy || preferencesState.pendingPreferences.has("radioSources");
  sheetsState.sheetRadioSourcesSignature = radioSourcesSignatureOf(s);
  var allOn = selectedIds.length === 0;
  var body = '<p class="meta">指定参与极光电台选歌的音源；不限制收藏和听歌记录中的熟悉曲目。</p>'
    + '<button type="button" class="sheet-option' + (allOn ? ' on' : '') + '" data-radio-source-opt="" aria-pressed="' + allOn + '"' + (busy ? ' disabled' : '') + '>'
    + '<span>全部参与（默认）<small>混合所有已启用音源的日推、雷达与推荐内容</small></span>' + (allOn ? tick : '') + '</button>'
    + list.map(function(source){
      var on = selectedIds.indexOf(source.id) >= 0;
      var desc = radioSourceDesc(source);
      return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-radio-source-opt="' + esc(source.id) + '" aria-pressed="' + on + '"' + (busy ? ' disabled' : '') + '>'
        + platformIcon(source.platformIcon) + '<span>' + esc(source.name) + (desc ? '<small>' + esc(desc) + '</small>' : '') + '</span>' + (on ? tick : '') + '</button>';
    }).join("");
  openSheet("极光电台音源 · 可多选", body, "radioSources");
}
export function showHomeShelves(){
  if (!sessionState.snapshot) return;
  var shelves = sessionState.snapshot.homeShelves || [];
  sheetsState.sheetHomeShelvesSignature = JSON.stringify([shelves.map(function(i){ return [i.id, i.name, !!i.visible]; }), !!sessionState.snapshot.restoreBusy]);
  var body = '<p class="meta">取消勾选即从' + esc(hostName(sessionState.snapshot)) + '首页隐藏，保留原有记录。常听收录近四周播放至少两次的歌曲。</p>' + shelves.map(function(shelf){
    var on = !!shelf.visible;
    var busy = !!sessionState.snapshot.restoreBusy || preferencesState.pendingPreferences.has("shelf:" + shelf.id);
    return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-shelf-opt="' + esc(shelf.id) + '" aria-pressed="' + on + '"' + (busy ? ' disabled' : '') + '>'
      + '<span>' + esc(shelf.name) + '</span>' + (on ? tick : '') + '</button>';
  }).join("");
  openSheet("首页栏目 · 可多选", body, "homeShelves");
}
function sourceDetailSignatureOf(s: RemoteSource){
  return s ? JSON.stringify([s.id, s.name, s.author, s.version, s.enabled, s.canUpdate, s.pinnedVersion, s.canPinVersion, s.canRemove, s.platformOverride, s.platformLabel, s.supportsAccountInfo, s.supportsUserPlaylists, s.supportsDailyRecommend, s.supportsPersonalRadar, s.healthStatus, s.healthLabel, s.accountInfo, s.capabilities, (s.fields || []).length]) : "";
}
export function showSourceDetail(id: string){
  if (!sessionState.snapshot) return;
  var source = ((sessionState.snapshot.sources || []).filter(function(item){ return item.id === id; }))[0];
  if (!source){ closeSheet(); return; }
  sheetsState.sheetSourceDetailId = source.id;
  sheetsState.sheetSourceDetailSignature = sourceDetailSignatureOf(source);
  var infoParts = [source.version ? "v" + source.version : "无版本", source.author, source.enabled ? "已启用" : "已停用"].filter(Boolean);
  var caps = (source.capabilities || []).join(" · ");
  var html = '<div class="src-sheet-meta">'
    + '<p class="src-sheet-line">' + esc(infoParts.join(" · ")) + '</p>'
    + (caps ? '<p class="src-sheet-caps">' + esc(caps) + '</p>' : '')
    + healthMarkup(source)
    + accountMarkup(source.accountInfo)
    + '</div>';
  if (source.enabled && !sessionState.snapshot.partyMode){
    var feedBtns = [];
    if (source.supportsUserPlaylists) feedBtns.push('<button type="button" class="src-feed-btn" data-src-sheet-feed="userPlaylists">我的歌单</button>');
    if (source.supportsDailyRecommend) feedBtns.push('<button type="button" class="src-feed-btn" data-src-sheet-feed="dailyRecommend">每日推荐</button>');
    if (source.supportsPersonalRadar) feedBtns.push('<button type="button" class="src-feed-btn" data-src-sheet-feed="personalRadar">私人雷达</button>');
    if (feedBtns.length) html += '<div class="src-sheet-feeds">' + feedBtns.join("") + '</div>';
  }
  var allSources = sessionState.snapshot.sources || [];
  if (allSources.length > 1){
    var srcIdx = -1;
    for (var si = 0; si < allSources.length; si++) if (allSources[si].id === source.id){ srcIdx = si; break; }
    html += '<div class="src-sheet-move-bar">'
      + '<button type="button" data-src-sheet-move="top"' + (srcIdx <= 0 ? ' disabled' : '') + '>置顶</button>'
      + '<button type="button" data-src-sheet-move="up"' + (srcIdx <= 0 ? ' disabled' : '') + '>上移</button>'
      + '<button type="button" data-src-sheet-move="down"' + (srcIdx < 0 || srcIdx >= allSources.length - 1 ? ' disabled' : '') + '>下移</button>'
      + '</div>';
  }
  html += '<div class="src-sheet-actions">';
  var hasFields = (source.fields || []).length > 0;
  html += '<button type="button" class="sheet-option" data-src-sheet-act="config"><span>配置音源<small>' + (hasFields ? '编辑 Cookie、密钥或自定义参数' : '查看音源配置项') + '</small></span><span class="src-opt-trail" aria-hidden="true">›</span></button>';
  if (source.supportsAccountInfo){
    html += '<button type="button" class="sheet-option" data-src-sheet-act="account"><span>刷新账号状态<small>重新读取登录状态与会员信息</small></span></button>';
  }
  html += '<button type="button" class="sheet-option" data-src-sheet-act="platform"><span>平台归属<small>覆盖图标与歌单链接匹配归属</small></span><span class="src-opt-trail">' + esc(source.platformLabel || "自动识别") + ' <i aria-hidden="true">›</i></span></button>';
  if (source.canPinVersion){
    html += '<button type="button" class="sheet-option' + (source.pinnedVersion ? ' on' : '') + '" data-src-sheet-act="pin"><span>'
      + (source.pinnedVersion ? '取消锁定' : '锁定版本')
      + '<small>' + (source.pinnedVersion ? '已锁定当前版本，更新全部订阅与自动更新会跳过此音源' : '锁定后自动更新与批量更新将跳过此音源') + '</small></span>'
      + (source.pinnedVersion ? tick : '<span class="src-opt-trail">未锁定</span>') + '</button>';
  }
  html += '<button type="button" class="sheet-option" data-src-sheet-act="update"' + (source.canUpdate ? '' : ' disabled') + '><span>更新插件<small>'
    + (source.canUpdate ? '检查并安装此音源的新版本' : '此音源未提供更新地址') + '</small></span></button>';
  html += '<div class="src-sheet-divider" role="separator"></div><p class="src-sheet-sec">管理</p>';
  html += '<button type="button" class="sheet-option warn" data-src-sheet-act="reset"><span>重置配置<small>清除该音源保存的参数、本机登录信息与流缓存</small></span></button>';
  if (source.canRemove){
    html += '<button type="button" class="sheet-option danger" data-src-sheet-act="remove"><span>删除音源<small>移除后不会删除已收藏歌曲与歌单</small></span></button>';
  }
  html += '</div>';
  openSheet(source.name, html, "sourceDetail");
}
export function showSourcePlatformSheet(id: string){
  if (!sessionState.snapshot) return;
  var source = ((sessionState.snapshot.sources || []).filter(function(item){ return item.id === id; }))[0];
  if (!source){ closeSheet(); return; }
  sheetsState.sheetSourceDetailId = source.id;
  var current = source.platformOverride || "";
  var choices = sessionState.snapshot.platformChoices || [{id:"", label:"自动识别"}];
  var html = '<p class="meta">覆盖音源自动识别的平台图标与歌单链接匹配归属。</p>'
    + choices.map(function(choice){
      var on = String(choice.id || "") === current;
      return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-src-platform-opt="' + esc(choice.id || "") + '" aria-pressed="' + on + '">'
        + platformIcon(choice.platformIcon) + '<span>' + esc(choice.label || "自动识别") + '</span>' + (on ? tick : '') + '</button>';
    }).join("");
  openSheet(source.name + " · 平台归属", html, "sourcePlatform");
}
export function showSheetImportSource(){
  if (!sessionState.snapshot) return;
  var list = importCapableSources(sessionState.snapshot);
  sheetsState.sheetImportSourceSignature = JSON.stringify([sheetsState.sheetImportSourceId, list.map(function(i){ return [i.id, i.name, i.platformIcon]; })]);
  var autoOn = !sheetsState.sheetImportSourceId;
  var html = '<p class="meta">选择指定音源后，导入失败时仅会尝试同平台其他音源，不再试无关平台。</p>'
    + '<button type="button" class="sheet-option' + (autoOn ? ' on' : '') + '" data-sheet-import-source="" aria-pressed="' + autoOn + '">'
    + '<span>自动匹配<small>按分享链接自动识别平台并匹配对应音源</small></span>' + (autoOn ? tick : '') + '</button>'
    + list.map(function(item){
      var on = item.id === sheetsState.sheetImportSourceId;
      return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-sheet-import-source="' + esc(item.id) + '" aria-pressed="' + on + '">'
        + platformIcon(item.platformIcon) + '<span>' + esc(item.name) + '</span>' + (on ? tick : '') + '</button>';
    }).join("");
  openSheet("选择导入音源", html, "sheetImportSource");
}
function subscriptionsSignatureOf(s: RemoteSnapshot | null){
  if (!s) return "";
  var srcTask = s.tasks && s.tasks.sources;
  var showTask = !!(srcTask && (srcTask.running || srcTask.revision > sheetsState.sheetSubBaselineRevision) && srcTask.message);
  return JSON.stringify([
    s.subscriptions || [],
    s.subscriptionDescriptions || {},
    !!s.importBusy || !!(srcTask && srcTask.running),
    sheetsState.sheetSubActiveUrl,
    showTask ? [srcTask.revision, srcTask.message, !!srcTask.running, !!srcTask.failed] : null
  ]);
}
export function showSubscriptionsSheet(){
  if (!sessionState.snapshot) return;
  var s = sessionState.snapshot;
  var srcTask = s.tasks && s.tasks.sources;
  var subs = s.subscriptions || [];
  if (!sheetsState.sheetOpen || sheetsState.sheetKind !== "subscriptions"){
    sheetsState.sheetSubBaselineRevision = (srcTask && !srcTask.running) ? (Number(srcTask.revision) || 0) : 0;
    if (!(srcTask && srcTask.running)) sheetsState.sheetSubActiveUrl = "";
    else if (!sheetsState.sheetSubActiveUrl && subs.length === 1) sheetsState.sheetSubActiveUrl = subs[0];
  }
  var descs = s.subscriptionDescriptions || {};
  var busy = !!s.importBusy || !!(srcTask && srcTask.running);
  var showTask = !!(srcTask && (srcTask.running || srcTask.revision > sheetsState.sheetSubBaselineRevision) && srcTask.message);
  var inlineRowUrl = showTask && sheetsState.sheetSubActiveUrl && subs.indexOf(sheetsState.sheetSubActiveUrl) >= 0
    ? sheetsState.sheetSubActiveUrl
    : (showTask && subs.length === 1 ? subs[0] : "");
  sheetsState.sheetSubscriptionsSignature = subscriptionsSignatureOf(s);
  var bannerHtml = (showTask && !inlineRowUrl)
    ? '<p class="operation-result' + (srcTask.failed ? ' failed' : '') + '">' + esc(srcTask.message) + '</p>'
    : '';
  if (!subs.length){
    openSheet("订阅源管理", bannerHtml + '<p class="sheet-empty">还没有保存的订阅源，可在「导入插件或订阅」中添加。</p>', "subscriptions");
    return;
  }
  var html = bannerHtml
    + '<p class="meta">移除订阅仅删除订阅地址，已安装的音源、歌单和收藏都会保留。</p>'
    + subs.map(function(url){
      var host = url;
      try { host = new URL(url).hostname; } catch (e) {}
      var label = descs[url] || host;
      var hasRowStatus = url === inlineRowUrl;
      var syncingThis = hasRowStatus && !!(srcTask && srcTask.running);
      var subText = hasRowStatus ? srcTask.message : url;
      var subClass = hasRowStatus ? (srcTask.failed ? ' class="sub-err"' : ' class="sub-accent"') : '';
      return '<div class="sub-sheet-row' + (syncingThis ? ' syncing' : '') + '">'
        + '<div class="sub-sheet-copy"><b title="' + esc(label) + '">' + esc(label) + '</b><small' + subClass + ' title="' + esc(subText) + '">' + esc(subText) + '</small></div>'
        + '<div class="sub-sheet-acts">'
        + '<button type="button" data-sub-sheet-sync="' + esc(url) + '"' + (busy ? ' disabled' : '') + '>' + (syncingThis ? '同步中…' : '同步') + '</button>'
        + '<button type="button" class="danger" data-sub-sheet-remove="' + esc(url) + '"' + (busy ? ' disabled' : '') + '>移除</button>'
        + '</div></div>';
    }).join("");
  openSheet("订阅源管理", html, "subscriptions");
}

/* ---- 选项抽屉：音质 / 播放列表 / 播放模式 / 音源 ---- */
export function openOverlayHistory(){
  if (navigationState.overlayHistoryId !== null) return;
  var id = ++navigationState.overlaySequence;
  try { history.pushState({prismOverlay:id}, ""); navigationState.overlayHistoryId = id; } catch (e) {}
}
function closeOverlayHistory(){
  var id = navigationState.overlayHistoryId;
  navigationState.overlayHistoryId = null;
  if (id !== null && history.state && history.state.prismOverlay === id){
    navigationState.overlayBackPending = true;
    history.back();
  }
}

function mainScrollBox(){
  return document.querySelector(".main");
}
export function restoreMainScroll(y: number | null | undefined){
  if (y === null || y === undefined) return;
  var main = mainScrollBox();
  if (main) main.scrollTop = y;
}
function resolveOverlayReturnFocus(): FocusTarget | null {
  var active = document.activeElement as FocusTarget | null;
  if (active && active !== document.body && active !== document.documentElement) return active;
  if (navigationState.lastShellTrigger && navigationState.lastShellTrigger.isConnected && navigationState.lastShellTrigger !== document.body && navigationState.lastShellTrigger !== document.documentElement) {
    return navigationState.lastShellTrigger;
  }
  return null;
}
function safeReturnFocus(target: FocusTarget | null, savedScroll: number | null){
  restoreMainScroll(savedScroll);
  if (target && target.isConnected && !target.disabled && target !== document.body && target !== document.documentElement){
    try { target.focus({preventScroll:true}); } catch (e) {}
  }
  restoreMainScroll(savedScroll);
  requestAnimationFrame(function(){
    if (!sheetsState.sheetOpen && $("plugin-replacement").hidden) restoreMainScroll(savedScroll);
  });
}

export function openSheet(title: string, html: string, kind: string){
  if (navigationState.overlayBackPending){ navigationState.pendingOverlayOpen = function(){ openSheet(title, html, kind); }; return; }
  var wasOpen = sheetsState.sheetOpen;
  var focusIndex = wasOpen && sheetsState.sheetKind === kind
    ? Array.from<Element>($("sheet-body").querySelectorAll("button")).indexOf(document.activeElement) : -1;
  if (!wasOpen) {
    var main = mainScrollBox();
    navigationState.sheetSavedMainScroll = main ? main.scrollTop : 0;
    sheetsState.sheetReturnFocus = resolveOverlayReturnFocus();
    openOverlayHistory();
  }
  var scrollTop = wasOpen && sheetsState.sheetKind === kind ? $("sheet-body").scrollTop : 0;
  sheetsState.sheetKind = kind || "";
  $("sheet-title").textContent = title;
  $("source-scope-actions").hidden = kind !== "sources";
  if (kind !== "queue") $("queue-locate").hidden = true;
  $("queue-range").hidden = kind !== "queue" || !sessionState.snapshot?.queueSongs?.length;
  var fixed = kind === "device-pages" || kind === "playback-actions" || kind === "cloud-sources";
  $("cloud-sources").hidden = kind !== "cloud-sources";
  $("device-pages").hidden = kind !== "device-pages";
  $("playback-actions").hidden = kind !== "playback-actions";
  $("sheet-body").hidden = fixed;
  $("sheet-body").innerHTML = fixed ? "" : html || '<p class="sheet-empty">没有可显示的内容</p>';
  var sheet = $("sheet");
  sheet.classList.toggle("feed-sheet", kind === "accountFeed");
  sheet.hidden = false;
  sheetsState.sheetOpen = true;
  document.querySelector(".shell").setAttribute("inert", "");
  document.querySelector(".shell").setAttribute("aria-hidden", "true");
  requestAnimationFrame(function(){
    if (!sheetsState.sheetOpen || sheetsState.sheetKind !== kind) return;
    sheet.classList.add("on");
    $("sheet-body").scrollTop = scrollTop;
    var content = fixed ? $(kind) : $("sheet-body");
    var target = focusIndex >= 0 ? content.querySelectorAll("button")[focusIndex] : null;
    if (!target || target.hidden || target.disabled){
      target = content.querySelector<HTMLButtonElement>("button.on:not(:disabled):not([hidden])")
        || content.querySelector<HTMLButtonElement>("button:not(:disabled):not([hidden]):not(.danger)");
    }
    if (fixed) content.scrollTop = 0;
    (target || $("sheet-close")).focus({preventScroll:true});
  });
}
export function closeSheet(fromHistory?: boolean){
  var sheet = $("sheet");
  var wasOpen = sheetsState.sheetOpen;
  var savedScroll = navigationState.sheetSavedMainScroll;
  navigationState.sheetSavedMainScroll = null;
  sheetsState.sheetOpen = false;
  sheetsState.sheetKind = "";
  sheetsState.draftSources = [];
  sheetsState.sheetSourceDetailId = null;
  pendingQueueCenter = false;
  pendingQueueScrollFromStart = null;
  lastRenderedQueueStart = null;
  cloudState.accountFeed = null;
  cloudState.accountFeedReqId++;
  sheet.classList.remove("on");
  if ($("plugin-replacement").hidden){
    document.querySelector(".shell").removeAttribute("inert");
    document.querySelector(".shell").removeAttribute("aria-hidden");
    if (wasOpen && fromHistory !== true){
      navigationState.pendingPopScroll = savedScroll;
      closeOverlayHistory();
    }
  }
  if (wasOpen && $("plugin-replacement").hidden){
    var target = sheetsState.sheetReturnFocus && sheetsState.sheetReturnFocus.isConnected && !sheetsState.sheetReturnFocus.disabled ? sheetsState.sheetReturnFocus : null;
    safeReturnFocus(target, savedScroll);
  }
  sheetsState.sheetReturnFocus = null;
  setTimeout(function(){ if (!sheetsState.sheetOpen) sheet.hidden = true; }, 180);
}
function qualityChoices(){
  var list = sessionState.snapshot && sessionState.snapshot.qualities;
  return (list && list.length) ? list : ["low", "standard", "high", "super"].map(function(id){
    return {id:id, label:qualityName(id)};
  });
}
export function showQuality(){
  var s = sessionState.snapshot;
  var qualityLoading = !!(s && isPlaybackLoading(s) && !s.quality && !s.qualityLabel);
  var current = qualityLoading ? "" : ((s && s.quality) || "standard");
  var information = '<p class="meta">音源标称档位' + (s && s.streamFormat ? ' · ' + esc(s.streamFormat) : (qualityLoading ? ' · 加载中…' : ' · 正在读取音频格式…')) + '</p>';
  openSheet("音源档位", information + qualityChoices().map(function(item){
    var on = item.id === current;
    return '<button class="sheet-option' + (on ? " on" : "") + '" data-quality="' + esc(item.id) + '">'
      + "<span>" + esc(item.label || qualityName(item.id)) + "</span>" + (on ? tick : "") + "</button>";
  }).join(""), "quality");
}
export function showMode(){
  var current = (sessionState.snapshot && sessionState.snapshot.mode) || "sequential";
  openSheet("播放模式", Object.keys(modeShort).map(function(name){
    var on = name === current;
    return '<button class="sheet-option' + (on ? " on" : "") + '" data-mode="' + esc(name) + '">'
      + "<span>" + esc(modeShort[name]) + "</span>" + (on ? tick : "") + "</button>";
  }).join(""), "mode");
}
function queueSignatureOf(s: RemoteSnapshot){
  return s ? JSON.stringify([s.queueIndex, s.nextQueuePosition, s.queueSize || 0, s.queueSongs, !!s.personalRadarActive, s.personalRadarSource || "", !!s.personalRadarLoading, !!s.radioActive]) : "";
}
function syncQueuePlayingInPlace(s: RemoteSnapshot){
  var body = $("sheet-body");
  if (!body) return;
  var isPlaying = !!(s && s.playing);
  var remaining = body.querySelector<HTMLElement>("[data-queue-remaining]");
  if (remaining) {
    remaining.hidden = !s.queueRemaining;
    if (remaining.textContent !== (s.queueRemaining || "")) remaining.textContent = s.queueRemaining || "";
  }
  var label = body.querySelector(".queue-row.current .queue-status");
  if (label) label.textContent = isPlaying ? "正在播放" : "当前曲目";
}
var pendingQueueCenter = false;
var pendingQueueScrollFromStart: number | null = null;
var lastRenderedQueueStart: number | null = null;
export function requestQueueCenter(){
  pendingQueueCenter = true;
  pendingQueueScrollFromStart = null;
}
export function requestQueueScrollTop(){
  pendingQueueCenter = false;
  pendingQueueScrollFromStart = lastRenderedQueueStart == null ? -1 : lastRenderedQueueStart;
}
export function updateQueueLocator(){
  if (!sheetsState.sheetOpen || sheetsState.sheetKind !== "queue") return;
  var body = $("sheet-body"), button = $("queue-locate");
  var current = body.querySelector(".queue-row.current");
  if (!current){
    button.hidden = !body.querySelector(".queue-row");
    return;
  }
  var rect = current.getBoundingClientRect(), viewport = body.getBoundingClientRect();
  button.hidden = rect.bottom > viewport.top && rect.top < viewport.bottom;
}
function centerCurrentQueueRow(){
  var sb = $("sheet-body");
  if (!sb) return;
  var active = sb.querySelector<HTMLElement>(".on");
  if (active){
    pendingQueueCenter = false;
    active.scrollIntoView({block:"center"});
  }
}
export function showQueue(scrollToCurrent?: boolean){
  var wasQueueOpen = sheetsState.sheetOpen && sheetsState.sheetKind === "queue";
  var songs = (sessionState.snapshot && sessionState.snapshot.queueSongs) || [];
  var current = ((sessionState.snapshot && sessionState.snapshot.queueIndex) || 1) - 1;
  var start = songs.length ? (Number(songs[0].position == null ? songs[0].index : songs[0].position) || 0) : 0;
  var hasCurrentInPage = songs.some(function(song){
    var idx = Number(song.index) || 0;
    var pos = song.position == null ? idx : Number(song.position);
    return pos === current;
  });
  var shouldCenterCurrent = !wasQueueOpen || scrollToCurrent === true || pendingQueueCenter;
  if (shouldCenterCurrent && (hasCurrentInPage || !songs.length)) pendingQueueCenter = false;
  var shouldScrollTop = !shouldCenterCurrent && pendingQueueScrollFromStart !== null && start !== pendingQueueScrollFromStart;
  if (shouldScrollTop || !songs.length) pendingQueueScrollFromStart = null;
  var body = $("sheet-body");
  var savedAnchor: { entryId: string; key: string; offset: number } | null = null;
  var savedFocus: { entryId: string; key: string; isDel: boolean } | null = null;
  if (wasQueueOpen && !shouldCenterCurrent && !shouldScrollTop && body){
    var bodyRect = body.getBoundingClientRect();
    var rows = body.querySelectorAll<HTMLElement>(".queue-row");
    for (var ri = 0; ri < rows.length; ri++){
      var r = rows[ri];
      var rect = r.getBoundingClientRect();
      if (rect.bottom > bodyRect.top + 4){
        var itemBtn = r.querySelector<HTMLButtonElement>(".queue-item");
        if (itemBtn){
          savedAnchor = {
            entryId: itemBtn.getAttribute("data-queue-entry") || "",
            key: itemBtn.getAttribute("data-queue-key") || "",
            offset: rect.top - bodyRect.top,
          };
        }
        break;
      }
    }
    var activeEl = document.activeElement as HTMLElement | null;
    if (activeEl && body.contains(activeEl)){
      var isDel = activeEl.classList.contains("queue-del") || activeEl.classList.contains("queue-more");
      if (isDel || activeEl.classList.contains("queue-item")){
        savedFocus = {
          entryId: activeEl.getAttribute("data-queue-entry") || "",
          key: activeEl.getAttribute("data-queue-key") || "",
          isDel: isDel,
        };
      }
    }
  }
  sheetsState.sheetQueueSignature = queueSignatureOf(sessionState.snapshot);
  if (!songs.length){ $("queue-locate").hidden = true; lastRenderedQueueStart = null; openSheet("播放列表", '<p class="sheet-empty">当前没有播放列表</p>', "queue"); return; }
  lastRenderedQueueStart = start;
  var last = songs[songs.length - 1], end = Number(last.position == null ? last.index : last.position) + 1;
  var radarActive = !!(sessionState.snapshot && sessionState.snapshot.personalRadarActive);
  var radioActive = !radarActive && !!(sessionState.snapshot && sessionState.snapshot.radioActive);
  var radioIcon = '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="2.2"/><path d="M8.5 15.5a5 5 0 0 1 0-7M15.5 8.5a5 5 0 0 1 0 7M5.6 18.4a9 9 0 0 1 0-12.8M18.4 5.6a9 9 0 0 1 0 12.8"/></svg>';
  var remaining = sessionState.snapshot.queueRemaining;
  var html = '<p class="feed-subhead" data-queue-remaining' + (remaining ? '' : ' hidden') + '>' + esc(remaining || "") + '</p>';
  if (radarActive){
    html += '<div class="queue-endless-head"><span class="queue-endless-pill">' + radioIcon
      + esc(sessionState.snapshot.personalRadarLoading ? "私人雷达 · 续曲中…" : "私人雷达 · 无限续播") + '</span></div>';
  } else if (radioActive){
    html += '<div class="queue-endless-head"><span class="queue-endless-pill">' + radioIcon + '极光电台 · 无限续播</span></div>';
  }
  var isPlaying = !!(sessionState.snapshot && sessionState.snapshot.playing);
  html += songs.map(function(song){
    var index = Number(song.index) || 0;
    var position = song.position == null ? index : Number(song.position);
    var active = position === current;
    var leadHtml = '<span class="queue-lead">' + String(position + 1).padStart(2, '0') + '</span>';
    var artistLine = esc([song.artist || "未知歌手", song.source, song.guest].filter(Boolean).join(" · "));
    var status = active ? (isPlaying ? "正在播放" : "当前曲目") : position === sessionState.snapshot.nextQueuePosition ? "下一首" : "";
    var meta = (status ? '<span class="queue-status">' + status + '</span>' : '') + esc(song.duration || "");
    var move = !active && song.entryId && !sessionState.snapshot.partyMode
      ? placementButtons(position, true) : "";
    return '<div class="queue-row' + (active ? ' current' : '') + '">'
      + '<button class="sheet-option queue-item' + (active ? ' on' : '') + '" data-queue="' + index + '" data-queue-key="' + esc(song.key || "") + '" data-queue-entry="' + esc(song.entryId || "") + '">'
      + leadHtml + trackCover(song)
      + '<span class="queue-copy"><b>' + esc(song.title || "未知歌曲") + '</b><small>' + artistLine + '</small></span>'
      + (meta ? '<span class="queue-meta">' + meta + '</span>' : '')
      + '</button>'
      + '<button type="button" class="queue-more" aria-expanded="false" data-queue-key="' + esc(song.key || "") + '" data-queue-entry="' + esc(song.entryId || "") + '" aria-label="' + esc(song.title || "歌曲") + '，更多操作">'
      + '<span aria-hidden="true">⋯</span><svg viewBox="0 0 24 24" aria-hidden="true"><path d="m6 15 6-6 6 6"/></svg></button>'
      + '<div class="queue-actions" hidden>' + move
      + '<button type="button" class="queue-del" data-queue-remove="' + index + '" data-queue-key="' + esc(song.key || "") + '" data-queue-entry="' + esc(song.entryId || "") + '" data-queue-title="' + esc(song.title || "歌曲") + '" aria-label="移出' + esc(song.title || "歌曲") + '">移出</button>'
      + '</div></div>';
  }).join("");
  if (radarActive){
    var radarSource = sessionState.snapshot.personalRadarSource ? (" · " + esc(sessionState.snapshot.personalRadarSource)) : "";
    html += '<p class="queue-endless-foot">'
      + (sessionState.snapshot.personalRadarLoading ? "私人雷达正在续曲…" : ("播至队尾自动续播" + radarSource)) + '</p>';
  } else if (radioActive){
    html += '<p class="queue-endless-foot">临近队尾自动续曲</p>';
  }
  if (start > 0 || end < sessionState.snapshot.queueSize) {
    html += '<div class="group-actions">'
      + (start > 0 ? '<button data-queue-page="' + Math.max(0, start - 200) + '">上一页</button>' : '')
      + (end < sessionState.snapshot.queueSize ? '<button data-queue-page="' + end + '">下一页</button>' : '') + '</div>';
  }
  $("queue-range").textContent = (start + 1) + '–' + end + ' / ' + sessionState.snapshot.queueSize;
  openSheet("播放列表", html, "queue");
  requestAnimationFrame(function(){
    var sb = $("sheet-body");
    if (!sb || sheetsState.sheetKind !== "queue") return;
    requestAnimationFrame(updateQueueLocator);
    if (shouldCenterCurrent){
      var active = sb.querySelector<HTMLElement>(".on");
      if (active){
        pendingQueueCenter = false;
        active.scrollIntoView({block:"center"});
      }
      return;
    }
    if (shouldScrollTop){
      sb.scrollTop = 0;
      var firstItem = sb.querySelector<HTMLButtonElement>(".queue-item");
      if (firstItem) try { firstItem.focus({preventScroll:true}); } catch (e) {}
      return;
    }
    if (savedAnchor){
      var candidates = sb.querySelectorAll<HTMLButtonElement>(".queue-item");
      var matchedBtn: HTMLButtonElement | null = null;
      for (var ci = 0; ci < candidates.length; ci++){
        var b = candidates[ci];
        if (savedAnchor.entryId && b.getAttribute("data-queue-entry") === savedAnchor.entryId){ matchedBtn = b; break; }
        if (!savedAnchor.entryId && savedAnchor.key && b.getAttribute("data-queue-key") === savedAnchor.key){ matchedBtn = b; break; }
      }
      var matchedRow = matchedBtn && matchedBtn.closest<HTMLElement>(".queue-row");
      if (matchedRow){
        var sbRect = sb.getBoundingClientRect();
        var rowRect = matchedRow.getBoundingClientRect();
        sb.scrollTop += (rowRect.top - sbRect.top) - savedAnchor.offset;
      }
    }
    if (savedFocus){
      var sel = savedFocus.isDel ? ".queue-more" : ".queue-item";
      var btns = sb.querySelectorAll<HTMLButtonElement>(sel);
      var focusBtn: HTMLButtonElement | null = null;
      for (var fi = 0; fi < btns.length; fi++){
        var fb = btns[fi];
        if (savedFocus.entryId && fb.getAttribute("data-queue-entry") === savedFocus.entryId){ focusBtn = fb; break; }
        if (!savedFocus.entryId && savedFocus.key && fb.getAttribute("data-queue-key") === savedFocus.key){ focusBtn = fb; break; }
      }
      if (focusBtn) try { focusBtn.focus({preventScroll:true}); } catch (e) {}
    }
  });
}
function placementButtons(position: number | undefined, inQueue: boolean){
  var placements = queuePlacements(sessionState.snapshot, position);
  var attr = inQueue ? "data-queue-move" : 'class="sheet-option" data-song-action';
  var html = "";
  if (placements.next) html += '<button type="button" ' + attr + '="next">下一首播放</button>';
  if (placements.last) html += '<button type="button" ' + attr + '="last">' + (position == null ? "添加到播放队列" : "移到队尾") + '</button>';
  return html;
}

export function showSongActions(key: string){
  var song = sessionState.snapshot?.searchResults.find(item => item.key === key);
  if (!song || song.current) return;
  var actions = placementButtons(song.queuePosition, false);
  if (!actions) return;
  sheetsState.sheetSongActions = actions;
  searchState.searchActionTarget = {key:key, generation:sessionState.snapshot.searchGeneration, entryId:song.queueEntryId};
  openSheet(song.title, '<p class="sheet-empty">' + esc([song.artist,song.album,song.source].filter(Boolean).join(' · ')) + '</p>'
    + actions, "songActions");
}
export function searchSources(){
  return (sessionState.snapshot?.sources || []).filter(item => item.enabled && item.supportsSearch !== false);
}

export function toggleDraftSource(id?: string){
  var draft = sheetsState.draftSources;
  if (id === "") draft.length = 0;
  else if (id && draft.includes(id)) draft.splice(draft.indexOf(id), 1);
  else if (id) draft.push(id);
  $("sheet-body").querySelectorAll<HTMLButtonElement>("[data-search-source]").forEach(function(button){
    var chosen = draft.includes(button.getAttribute("data-search-source"));
    button.classList.toggle("on", chosen);
    button.setAttribute("aria-pressed", String(chosen));
  });
  $("source-apply").textContent = draft.length ? "应用 " + draft.length + " 个音源" : "应用全部音源";
}

export function showSources(){
  var enabled = searchSources();
  var selected = sheetsState.sheetKind === "sources" ? sheetsState.draftSources : searchState.sources;
  sheetsState.draftSources = selected.filter(id => enabled.some(item => item.id === id));
  sheetsState.sheetSourcesSignature = JSON.stringify(enabled.map(item => [item.id, item.name]));
  openSheet("搜索音源 · 可多选", enabled.map(function(item){
    return '<button class="sheet-option" data-search-source="' + esc(item.id) + '">'
      + platformIcon(item.platformIcon) + "<span>" + esc(item.name) + "</span>" + tick + "</button>";
  }).join(""), "sources");
  toggleDraftSource();
}
export function syncSheet(){
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "songActions" && searchState.searchActionTarget){
    var target = searchState.searchActionTarget;
    var snapshot = sessionState.snapshot;
    var song = snapshot.searchResults.find(item => item.key === target.key);
    var actions = song && placementButtons(song.queuePosition, false);
    if (snapshot.searchGeneration !== target.generation || !song || song.current || song.queueEntryId !== target.entryId || !actions){
      closeSheet();
      toast("歌曲状态已变化，请重新选择");
      return;
    }
    if (actions !== sheetsState.sheetSongActions) showSongActions(target.key);
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "accountFeed" && cloudState.accountFeed){
    var src = ((sessionState.snapshot && sessionState.snapshot.sources) || []).filter(function(item){ return item.id === cloudState.accountFeed.pluginId; })[0];
    var supported = src && src.enabled && (
      (cloudState.accountFeed.search && src.supportsSearch) ||
      (cloudState.accountFeed.kind === "userPlaylists" && src.supportsUserPlaylists) ||
      (cloudState.accountFeed.kind === "dailyRecommend" && src.supportsDailyRecommend) ||
      (cloudState.accountFeed.kind === "personalRadar" && src.supportsPersonalRadar)
    );
    if (!supported){ closeSheet(); toast("音源已停用或移除"); return; }
    if (isAccountFeedSessionChanged(cloudState.accountFeed, src)){
      closeSheet();
      toast(src.accountFeedReady ? "音源账号已切换，请重新打开" : "账号登录状态已变更");
      return;
    }
    syncAccountFeedSession(cloudState.accountFeed, src);
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "preference" && !preferencesState.pendingPreferences.has(sheetsState.sheetPreferenceKey)){
    var signature = JSON.stringify([String(preferenceValue(sheetsState.sheetPreferenceKey, sessionState.snapshot)), preferenceChoices(sheetsState.sheetPreferenceKey, sessionState.snapshot), !!sessionState.snapshot.restoreBusy]);
    if (signature !== sheetsState.sheetPreferenceSignature) {
      var control = document.querySelector<HTMLButtonElement>('.setting-choice[data-preference="' + sheetsState.sheetPreferenceKey + '"]');
      if (!control || control.disabled) closeSheet(); else showPreference(sheetsState.sheetPreferenceKey);
    }
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "lyricFallbacks"){
    var fbSig = JSON.stringify([lyricFallbackChoices(sessionState.snapshot).map(function(i){ return i.on; }), !!sessionState.snapshot.restoreBusy]);
    if (fbSig !== sheetsState.sheetLyricFallbackSignature) showLyricFallbacks();
  }
  if (sheetsState.sheetOpen && (sheetsState.sheetKind === "lyricSearch" || sheetsState.sheetKind === "lyricSources")){
    var ls = sessionState.snapshot;
    if (!ls || !ls.songKey || ls.songKey !== sheetsState.sheetLyricSearchSongKey || (ls.queueEntryId || "") !== sheetsState.sheetLyricEntryId || ls.partyMode || ls.mvActive || ls.restoreBusy){
      closeSheet();
      return;
    }
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "homeShelves"){
    var hsSig = JSON.stringify([(sessionState.snapshot.homeShelves || []).map(function(i){ return [i.id, i.name, !!i.visible]; }), !!sessionState.snapshot.restoreBusy]);
    if (hsSig !== sheetsState.sheetHomeShelvesSignature) showHomeShelves();
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "radioSources"){
    var rsList = radioCapableSources(sessionState.snapshot);
    if (!rsList.length){ closeSheet(); return; }
    var rsSig = radioSourcesSignatureOf(sessionState.snapshot);
    if (rsSig !== sheetsState.sheetRadioSourcesSignature) showRadioSources();
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "sourceDetail" && sheetsState.sheetSourceDetailId){
    var detailSrc = ((sessionState.snapshot && sessionState.snapshot.sources) || []).filter(function(item){ return item.id === sheetsState.sheetSourceDetailId; })[0];
    if (!detailSrc){ closeSheet(); return; }
    var detailSig = sourceDetailSignatureOf(detailSrc);
    if (detailSig !== sheetsState.sheetSourceDetailSignature) showSourceDetail(detailSrc.id);
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "sheetImportSource"){
    var impList = importCapableSources(sessionState.snapshot);
    if (!impList.length){ closeSheet(); return; }
    var impSig = JSON.stringify([sheetsState.sheetImportSourceId, impList.map(function(i){ return [i.id, i.name, i.platformIcon]; })]);
    if (impSig !== sheetsState.sheetImportSourceSignature) showSheetImportSource();
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "subscriptions"){
    var subSig = subscriptionsSignatureOf(sessionState.snapshot);
    if (subSig !== sheetsState.sheetSubscriptionsSignature) showSubscriptionsSheet();
  }
  if (sheetsState.sheetOpen && sheetsState.sheetKind === "queue"){
    var signature = queueSignatureOf(sessionState.snapshot);
    if (signature !== sheetsState.sheetQueueSignature){ sheetsState.sheetQueueSignature = signature; showQueue(false); }
    else {
      if (sessionState.snapshot) syncQueuePlayingInPlace(sessionState.snapshot);
      if (pendingQueueCenter) centerCurrentQueueRow();
    }
  }
  if (!sheetsState.sheetOpen || sheetsState.sheetKind !== "sources") return;
  if (JSON.stringify(searchSources().map(item => [item.id, item.name])) !== sheetsState.sheetSourcesSignature) showSources();
}

export function renderPluginReplacement(s: Pick<RemoteSnapshot, "pluginReplacement" | "importBusy">){
  var replacement = s.pluginReplacement;
  var modal = $("plugin-replacement");
  var applyAllInput = $("plugin-replacement-all");
  var applyAllWrap = $("plugin-replacement-all-wrap");
  $("plugin-replacement-cancel").disabled = !!s.importBusy;
  $("plugin-replacement-new").disabled = !!s.importBusy;
  $("plugin-replacement-confirm").disabled = !!s.importBusy;
  if (replacement){
    var allowNew = replacement.allowIndependentInstall !== false;
    var remainingCount = Math.max(0, Number(replacement.remainingCount) || 0);
    $("plugin-replacement-new").hidden = !allowNew;
    $("plugin-replacement-new").disabled = !!s.importBusy || !allowNew;
    var candidates = replacement.candidates || [];
    var select = $("plugin-replacement-target");
    var fresh = modal.getAttribute("data-request-id") !== replacement.id;
    if (fresh){
      select.innerHTML = candidates.map(function(item){
        var label = [item.name, item.author, item.version || "未知版本"].filter(Boolean).join(" · ");
        return '<option value="' + esc(item.id) + '"' + (item.blocker ? " disabled" : "") + '>' + esc(label) + '</option>';
      }).join("");
      var allowed = candidates.filter(function(item){ return !item.blocker; });
      var firstTarget = allowed[0] || candidates[0];
      select.value = firstTarget ? firstTarget.id || "" : "";
      modal.setAttribute("data-request-id", replacement.id);
      if (applyAllInput) applyAllInput.checked = false;
    }
    if (remainingCount <= 0 && applyAllInput) applyAllInput.checked = false;
    if (applyAllWrap) applyAllWrap.hidden = remainingCount <= 0;
    if (applyAllInput) applyAllInput.disabled = !!s.importBusy || remainingCount <= 0;
    if ($("plugin-replacement-all-label")){
      $("plugin-replacement-all-label").textContent = "对本次其余 " + remainingCount + " 个待确认音源执行相同操作";
    }
    $("plugin-replacement-title").textContent = remainingCount > 0
      ? ("发现同名插件（还有 " + remainingCount + " 个待确认）")
      : "发现同名插件";
    var applyAllOn = remainingCount > 0 && !!(applyAllInput && applyAllInput.checked);
    $("plugin-replacement-cancel").textContent = applyAllOn ? "全部跳过" : "取消";
    $("plugin-replacement-new").textContent = applyAllOn ? "全部独立安装" : "独立安装";
    $("plugin-replacement-confirm").textContent = applyAllOn ? "全部替换" : "确认替换";
    var target = candidates.filter(function(item){ return item.id === select.value; })[0];
    select.disabled = !!s.importBusy || candidates.length <= 1 || !candidates.some(function(item){ return !item.blocker; });
    $("plugin-replacement-confirm").disabled = !!s.importBusy || !target || !!target.blocker;
    $("plugin-replacement-blocker").textContent = target && target.blocker || "";
    $("plugin-replacement-blocker").hidden = !target || !target.blocker;
    $("plugin-replacement-name").textContent = [replacement.name, replacement.author, replacement.newVersion || "未知版本", replacement.reason].filter(Boolean).join(" · ");
    if (modal.hidden){
      if (navigationState.overlayBackPending){ navigationState.pendingOverlayOpen = function(){ if (sessionState.snapshot) renderPluginReplacement(sessionState.snapshot); }; return; }
      var main = mainScrollBox();
      sheetsState.replacementReturnFocus = resolveOverlayReturnFocus();
      sheetsState.replacementScrollY = main ? main.scrollTop : 0;
      closeSheet(true);
      openOverlayHistory();
      $("sheet").hidden = true;
      document.documentElement.classList.add("replacement-open");
      modal.hidden = false;
      focusPluginReplacement();
      document.querySelector(".shell").setAttribute("aria-hidden", "true");
      document.querySelector(".shell").setAttribute("inert", "");
    }
    if (fresh && !s.importBusy) focusPluginReplacement();
  } else if (!modal.hidden && !s.importBusy){
    var savedRepScroll = sheetsState.replacementScrollY;
    sheetsState.replacementScrollY = null;
    if (applyAllInput) applyAllInput.checked = false;
    if (applyAllWrap) applyAllWrap.hidden = true;
    modal.hidden = true;
    document.querySelector(".shell").removeAttribute("inert");
    navigationState.pendingPopScroll = savedRepScroll;
    closeOverlayHistory();
    modal.removeAttribute("data-request-id");
    document.querySelector(".shell").removeAttribute("aria-hidden");
    document.documentElement.classList.remove("replacement-open");
    var returnFocus = sheetsState.replacementReturnFocus;
    sheetsState.replacementReturnFocus = null;
    var repTarget = returnFocus && returnFocus.isConnected && !returnFocus.disabled && returnFocus !== document.body
      ? returnFocus : $("plugin-file-pick");
    safeReturnFocus(repTarget, savedRepScroll);
  }
  var importing = !!s.importBusy || !!replacement || !!$("import-result").dataset.localPending;
  $("plugin-file-pick").disabled = importing;
  $("import-submit").disabled = importing;
  $("file-submit").disabled = importing || !$("plugin-file").value;
}

export function submitPluginReplacement(action: "replace" | "new" | "cancel", forceSingle?: boolean){
  if (!sessionState.snapshot || !sessionState.snapshot.pluginReplacement || sessionState.snapshot.importBusy) return;
  var rep = sessionState.snapshot.pluginReplacement;
  var applyAllInput = $("plugin-replacement-all");
  var applyAll = !forceSingle && (Number(rep.remainingCount) || 0) > 0 && !!(applyAllInput && applyAllInput.checked);
  if (applyAllInput) applyAllInput.checked = false;
  if (action === "replace"){
    var payload = applyAll
      ? {id:rep.id, targetId:$("plugin-replacement-target").value, applyAll:true}
      : {id:rep.id, targetId:$("plugin-replacement-target").value};
    send("importReplace", JSON.stringify(payload), poll);
  } else if (action === "new"){
    send("importNew", applyAll ? JSON.stringify({id:rep.id, applyAll:true}) : rep.id, poll);
  } else {
    send("importCancel", applyAll ? JSON.stringify({id:rep.id, applyAll:true}) : rep.id, poll);
  }
}

export function focusPluginReplacement(){
  var modal = $("plugin-replacement");
  var btn = modal.querySelector<HTMLButtonElement>("button:not([disabled]):not([hidden])") || modal.querySelector<HTMLElement>('[role="dialog"]');
  if (btn) btn.focus({preventScroll:true});
}

export function openSourceConfig(source: RemoteSource){
  var node = sourceNode(source.id);
  if (!node) return;
  var existing = node.nextElementSibling && node.nextElementSibling.classList.contains("src-form") ? node.nextElementSibling : null;
  if (existing){
    existing.remove();
    sourcesState.openConfig = null;
    sourcesState.sourcesSignature = "";
    render(sessionState.snapshot, true);
    return;
  }
  $("sources").querySelectorAll(".src-form").forEach(function(item){ item.remove(); });
  sourcesState.openConfig = source.id;
  var form = document.createElement("form");
  form.className = "src-form";
  (source.fields || []).forEach(function(field){
    var label = document.createElement("label");
    label.className = "field";
    var title = document.createElement("span");
    title.textContent = field.title || field.key;
    title.style.color = "var(--muted)";
    title.style.fontSize = "11px";
    var input = document.createElement("input");
    input.type = field.secret ? "password" : "text";
    input.name = field.key;
    input.value = field.value || "";
    input.placeholder = (field.secret && field.hasValue) ? "已保存密钥（留空保持不变）" : (field.hint || "");
    input.autocomplete = "off";
    input.maxLength = 4096;
    label.appendChild(title);
    label.appendChild(input);
    if (field.secret){
      var secretRow = document.createElement("div");
      secretRow.className = "row";
      var reveal = document.createElement("button");
      reveal.type = "button"; reveal.className = "btn ghost grow"; reveal.textContent = "显示" + (field.title || field.key);
      reveal.setAttribute("aria-pressed", "false");
      reveal.addEventListener("click", function(){
        var visible = input.type === "password"; input.type = visible ? "text" : "password";
        reveal.textContent = (visible ? "隐藏" : "显示") + (field.title || field.key);
        reveal.setAttribute("aria-pressed", String(visible));
      });
      secretRow.appendChild(reveal);
      if (field.hasValue){
        var clearBtn = document.createElement("button");
        clearBtn.type = "button"; clearBtn.className = "btn ghost"; clearBtn.textContent = "清空已存项";
        clearBtn.setAttribute("aria-pressed", "false");
        clearBtn.addEventListener("click", function(){
          var clearing = input.dataset.clearSecret !== "1";
          input.dataset.clearSecret = clearing ? "1" : "";
          clearBtn.setAttribute("aria-pressed", String(clearing));
          clearBtn.textContent = clearing ? "将清空（保存后生效）" : "清空已存项";
          if (clearing) input.value = "";
        });
        input.addEventListener("input", function(){
          if (input.value && input.dataset.clearSecret === "1"){
            input.dataset.clearSecret = "";
            clearBtn.setAttribute("aria-pressed", "false");
            clearBtn.textContent = "清空已存项";
          }
        });
        secretRow.appendChild(clearBtn);
      }
      label.appendChild(secretRow);
    }
    form.appendChild(label);
  });
  if (!(source.fields || []).length){
    var empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "这个音源没有可填写的配置项";
    form.appendChild(empty);
  }
  var row = document.createElement("div");
  row.className = "row";
  var save = document.createElement("button");
  save.type = "submit";
  save.className = "btn grow";
  save.textContent = "保存";
  var cancel = document.createElement("button");
  cancel.type = "button";
  cancel.className = "btn ghost grow";
  cancel.textContent = "取消";
  cancel.addEventListener("click", function(){ dismissFeedback(feedback); sourcesState.openConfig = null; sourcesState.sourcesSignature = ""; form.remove(); render(sessionState.snapshot, true); });
  row.appendChild(save);
  row.appendChild(cancel);
  form.appendChild(row);
  var feedback = document.createElement("div"); feedback.className = "operation-result"; feedback.hidden = true;
  feedback.setAttribute("role", "status"); feedback.setAttribute("aria-live", "polite"); form.appendChild(feedback);
  form.addEventListener("input", function(){ dismissFeedback(feedback); });
  form.addEventListener("submit", function(event){
    event.preventDefault();
    var values: Record<string, string> = {}, clearKeys: string[] = [];
    (source.fields || []).forEach(function(field){
      var input = form.elements[field.key] as HTMLInputElement | undefined;
      if (input){
        values[field.key] = input.value;
        if (field.secret && input.dataset.clearSecret === "1" && !input.value) clearKeys.push(field.key);
      }
    });
    submitAction(form, "sourceConfig", JSON.stringify({id:source.id, values:values, clearKeys:clearKeys}), feedback, function(){
      delete cloudState.cloudPlaylists[source.id];
      cloudState.cloudSignature = "";
      sourcesState.openConfig = null; sourcesState.sourcesSignature = ""; form.remove(); render(sessionState.snapshot, true);
    });
  });
  node.after(form);
  var first = form.querySelector("input");
  if (first) first.focus();
}
export function removeSource(source: RemoteSource){
  submitAction(null, "sourceRemove", source.id, $("sources-result"), function(){
    var node = sourceNode(source.id), form = node && node.nextElementSibling;
    if (form && form.classList.contains("src-form")) form.remove();
    sourcesState.openConfig = null; sourcesState.sourcesSignature = ""; poll();
  });
}
