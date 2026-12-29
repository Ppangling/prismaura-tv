import { lyricSourceSummary, syncLyricSources } from "../sheets/lyric-search";
import { detailParent, showDetail } from "./detail";
import { online, renderTaskMessages, send, settleTasks } from "../api/client";
import type { RemoteSnapshot } from "../api/snapshot";
import { displayedPosition } from "../store/playback-clock";
import { closeSheet, preferenceChoices, renderPluginReplacement, syncSheet } from "../sheets/modal";
import { backupState, clock, cloudState, hostName, isPlaybackLoading, modeShort, navigationState, pageLabels, playbackState, preferencesState, qualityName, sessionState, sheetsState, tabNames } from "../store/state";
import { platformIcon, playlistMonogram, renderNowArtwork, trackCover } from "./artwork";
import { $, chip, esc } from "./dom";
import { applyCustomThemeCss, customHueName, normalizeThemeHue } from "./theme";
import { ensureCloudPlaylistsLoaded, renderCloud } from "./cloud";
import { renderFilters, renderSearchResults } from "./search";
import { applySourcesFold, renderSources } from "./sources";

var loopPath = "M3 11V9q0-4 4-4h13l-3-3m3 3-3 3M21 13v2q0 4-4 4H4l3 3m-3-3 3-3";
var modePaths = {
  sequential: "M4 12h16m-6-6 6 6-6 6",
  repeat_all: loopPath,
  repeat_one: loopPath + "M10 11l2-2v6",
  shuffle: "M3 6h3c5 0 7 12 12 12h3m-3-3 3 3-3 3M3 18h3q2 0 4-3m4-6q2-3 4-3h3m-3-3 3 3-3 3"
};

function isReducedMotionActive(s?: RemoteSnapshot | null): boolean {
  if (s && s.reduceMotion) return true;
  try {
    return !!(typeof window !== "undefined" && typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches);
  } catch (e) {
    return false;
  }
}

function triggerFavAnimation(favorited: boolean, s: RemoteSnapshot){
  var favBtn = $("fav");
  if (!favBtn) return;
  favBtn.classList.remove("fav-pop", "fav-unpop");
  clearTimeout(playbackState.favAnimTimer);
  playbackState.favAnimTimer = 0;
  if (isReducedMotionActive(s)) return;
  void favBtn.offsetWidth;
  favBtn.classList.add(favorited ? "fav-pop" : "fav-unpop");
  playbackState.favAnimTimer = setTimeout(function(){
    favBtn.classList.remove("fav-pop", "fav-unpop");
    playbackState.favAnimTimer = 0;
  }, favorited ? 520 : 320);
}

export function setTitleExpanded(expanded: boolean){
  var toggle = $("title-toggle");
  toggle.setAttribute("aria-expanded", String(expanded));
  toggle.setAttribute("aria-label", expanded ? "收起标题" : "展开完整标题");
}

export function measureTitle(){
  var title = $("title");
  if (!title.clientWidth) return;
  var toggle = $("title-toggle");
  // 按未给箭头留白的完整宽度判断，避免横屏后本来能放下的标题仍被截断。
  toggle.hidden = true;
  toggle.hidden = title.scrollHeight <= 2 * parseFloat(getComputedStyle(title).lineHeight) + 1;
  if (toggle.hidden) setTitleExpanded(false);
}

function syncMiniPlayer(){
  var s = sessionState.snapshot;
  $("mini").hidden = navigationState.tab === "play" || !s || (!s.queueSize && !s.mvActive);
}

export function showTab(name: string){
  if (tabNames.indexOf(name) < 0) name = "play";
  if (name === "cloud" && (!cloudState.cloudTabAvailable || (sessionState.snapshot && sessionState.snapshot.partyMode))){
    name = (sessionState.snapshot && sessionState.snapshot.partyMode) ? "search" : "play";
  }
  var main = document.querySelector(".main");
  var changed = name !== navigationState.tab;
  if (changed) showDetail("");
  if (changed) navigationState.tabScroll[navigationState.tab] = main.scrollTop;
  // 两种视图共用同一个图片节点，切页保留加载和备用封面的状态。
  if (changed && (name === "play" || navigationState.tab === "play")){
    var holder = $(name === "play" ? "hero" : "mini-cover");
    holder.insertBefore($("now-cover"), holder.firstChild);
  }
  navigationState.tab = name;
  syncMiniPlayer();
  for (var i = 0; i < tabNames.length; i++) {
    var on = tabNames[i] === name;
    $("panel-" + tabNames[i]).hidden = !on;
    $("tab-" + tabNames[i]).classList.toggle("on", on);
    $("tab-" + tabNames[i]).setAttribute("aria-selected", on ? "true" : "false");
    $("tab-" + tabNames[i]).tabIndex = on ? 0 : -1;
  }
  if (changed && name === "play") requestAnimationFrame(measureTitle);
  if (changed) main.scrollTop = navigationState.tabScroll[name] || 0;
  startProgress();
  if (name === "cloud" && cloudState.cloudReadyAvailable) ensureCloudPlaylistsLoaded(false);
  if (navigationState.tabChosen) { try { sessionStorage.setItem("prism-tab", name); } catch (e) {} }
}

export function visibleTabNames(){
  if (sessionState.snapshot && sessionState.snapshot.partyMode) return ["play", "search"];
  return cloudState.cloudTabAvailable ? ["play", "search", "cloud", "sources", "settings"] : ["play", "search", "sources", "settings"];
}

export function landFromLink(){
  var entry = location.hash.slice(1);
  var parent = detailParent(entry);
  if (!parent && tabNames.indexOf(entry) < 0) return false;
  navigationState.tabChosen = false;
  var target = parent || entry;
  if (sessionState.snapshot && sessionState.snapshot.partyMode && (target === "cloud" || target === "sources" || target === "settings")) {
    showTab("search");
    return true;
  }
  if (target === "cloud" && !sessionState.snapshot) return false;
  if (target === "cloud" && !cloudState.cloudTabAvailable){
    showTab("play");
    return true;
  }
  showTab(target);
  showDetail(parent ? entry : "");
  return true;
}

/* 扫码入口优先；旧链接仍沿用上次标签和电视页面的推断。电视换页不挪动手机标签。 */
function land(s: RemoteSnapshot){
  if (sessionState.booted) return;
  sessionState.booted = true;
  if (s.partyMode){ showTab("search"); return; }
  if (landFromLink()) return;
  var stored = null;
  try { stored = sessionStorage.getItem("prism-tab"); } catch (e) {}
  if (stored && tabNames.indexOf(stored) >= 0 && (stored !== "cloud" || cloudState.cloudTabAvailable)){ navigationState.tabChosen = true; showTab(stored); return; }
  if (s.page === "plugins") showTab("settings");
  else if (s.page === "search" || (!s.mvActive && (s.queueSize || 0) <= 0)) showTab("search");
  else showTab("play");
}

function setProgress(ratio){
  ratio = Math.max(0, Math.min(1, ratio));
  $("fill").style.width = (ratio * 100) + "%";
  $("knob").style.left = (ratio * 100) + "%";
}

export function canSeek(){ return !!(sessionState.snapshot && !sessionState.snapshot.partyMode && sessionState.snapshot.seekable && sessionState.snapshot.duration > 0 && !sessionState.snapshot.restoreBusy); }
function paintProgress(){
  playbackState.progressFrame = 0;
  if (!sessionState.snapshot || (!sessionState.snapshot.queueSize && !sessionState.snapshot.mvActive)) return;
  if (sessionState.snapshot.duration <= 0) return;
  var position = displayedPosition(performance.now());
  setProgress(position / sessionState.snapshot.duration);
  if ($("pos").textContent !== clock(position)) $("pos").textContent = clock(position);
  var seconds = String(Math.round(position / 1000));
  if ($("seek").getAttribute("aria-valuenow") !== seconds){
    $("seek").setAttribute("aria-valuenow", seconds);
    $("seek").setAttribute("aria-valuemax", String(Math.round(sessionState.snapshot.duration / 1000)));
    $("seek").setAttribute("aria-valuetext", clock(position) + " / " + clock(sessionState.snapshot.duration));
  }
  if (navigationState.tab === "play" && !document.hidden && sessionState.snapshot.advancing && !playbackState.dragging && !playbackState.pendingSeek && sessionState.disconnects === 0 &&
      performance.now() - playbackState.progressSnapshotAt < 2500) playbackState.progressFrame = requestAnimationFrame(paintProgress);
}
export function startProgress(){
  if (playbackState.progressFrame) cancelAnimationFrame(playbackState.progressFrame);
  playbackState.progressFrame = 0;
  var s = sessionState.snapshot;
  $("dur").classList.toggle("pulsing", !!(s && s.queueSize && !s.mvActive && s.duration < 0 &&
    s.advancing && !document.hidden && navigationState.tab === "play" && !sessionState.disconnects));
  if (document.hidden) return;
  if (navigationState.tab === "play") paintProgress();
  else if (!$("mini").hidden){
    var duration = sessionState.snapshot.duration;
    var ratio = duration > 0 ? displayedPosition(performance.now()) / duration : 0;
    $("mini-progress").style.width = Math.min(100, Math.max(0, ratio * 100)) + "%";
  }
}
export function seekTo(position: number){
  if (!canSeek()) return;
  var s = sessionState.snapshot;
  var request = {key:s.songKey,position:Math.max(0,Math.min(s.duration,Math.round(position))),sentAt:performance.now(),accepted:false};
  playbackState.pendingSeek = request;
  startProgress();
  var payload = JSON.stringify({ position: request.position, key: s.songKey || "", entryId: s.queueEntryId || "", mvActive: !!s.mvActive });
  return send("seek", payload).then(function(result){
    if (playbackState.pendingSeek !== request) return;
    if (!result.ok) playbackState.pendingSeek = null; else request.accepted = true;
    startProgress();
  });
}
export function ratioAt(event: MouseEvent){
  var rect = $("seek").getBoundingClientRect();
  return rect.width ? Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width)) : 0;
}

function applyHostLabels(s: RemoteSnapshot){
  var host = hostName(s);
  if (navigationState.appliedHostLabel === host) return;
  navigationState.appliedHostLabel = host;
  if ($("open-tv-search-text")) $("open-tv-search-text").textContent = "打开" + host + "搜索页";
  if ($("sheet-import-btn")) $("sheet-import-btn").textContent = "导入到" + host + "歌单";
  if ($("sheet-import-foot")) $("sheet-import-foot").textContent = "保存到" + host + "「我的 → 歌单」。私有歌单需先登录相应账号。";
  if ($("settings-page-eyebrow")) $("settings-page-eyebrow").textContent = host + "页面";
  if ($("settings-quick-hint")) $("settings-quick-hint").textContent = "配色会同步到" + host + "，不影响播放。";
  var shelvesBtnSmall = $("home-shelves") && $("home-shelves").querySelector("small");
  if (shelvesBtnSmall) shelvesBtnSmall.textContent = "取消勾选即从" + host + "首页隐藏，不删除收藏或歌单";
  if ($("backup-cred-hint")) $("backup-cred-hint").textContent = "默认不导出，开启后需在" + host + "确认。";
  if ($("backup-meta-hint")) $("backup-meta-hint").textContent = "恢复备份会覆盖" + host + "的收藏、播放记录、音源和设置。MusicFree v1 / v2 备份会合并到现有曲库。";
  if ($("settings-foot")) $("settings-foot").textContent = "手机需要与" + host + "在同一局域网";
}

export function render(s: RemoteSnapshot, localOnly?: boolean){
  var previous = sessionState.snapshot;
  var playbackTargetChanged = !previous || previous.songKey !== s.songKey ||
    previous.queueEntryId !== s.queueEntryId || previous.mvActive !== s.mvActive;
  if (playbackTargetChanged){
    playbackState.dragging = false;
    playbackState.pendingSeek = null;
  }
  if (previous && previous.songKey !== s.songKey){
    playbackState.pendingFavToggle = null;
    var favResetBtn = $("fav");
    if (favResetBtn) favResetBtn.classList.remove("fav-pop", "fav-unpop");
    clearTimeout(playbackState.favAnimTimer);
    playbackState.favAnimTimer = 0;
  }
  if (playbackState.pendingSeek && (playbackState.pendingSeek.key !== s.songKey || !s.seekable ||
      (playbackState.pendingSeek.accepted && Math.abs((s.position || 0) - playbackState.pendingSeek.position) < 2000) ||
      performance.now() - playbackState.pendingSeek.sentAt > 5000)) playbackState.pendingSeek = null;
  if (sessionState.snapshot && !!sessionState.snapshot.partyMode !== !!s.partyMode){
    var confirmation = $("confirm-action") as HTMLDialogElement;
    if (confirmation.open) confirmation.close("cancel");
  }
  sessionState.snapshot = s;
  applyHostLabels(s);
  var host = hostName(s);
  if (!localOnly) playbackState.progressSnapshotAt = performance.now();
  settleTasks(s);
  renderTaskMessages(s);
  var themeName = s.theme || "gold";
  var serverHue = normalizeThemeHue(s.customThemeHue == null ? 195 : s.customThemeHue);
  if (preferencesState.pendingHue !== null && (serverHue === preferencesState.pendingHue || performance.now() - preferencesState.pendingHueAt > 1500)) preferencesState.pendingHue = null;
  if (!preferencesState.hueDragging && preferencesState.pendingHue === null){
    preferencesState.hueDragValue = serverHue;
    preferencesState.lastSentHue = serverHue;
  }
  var activeHue = preferencesState.hueDragging ? preferencesState.hueDragValue : (preferencesState.pendingHue !== null ? preferencesState.pendingHue : serverHue);
  document.documentElement.setAttribute("data-theme", themeName);
  document.body.setAttribute("data-theme", themeName);
  applyCustomThemeCss(themeName, activeHue);
  document.body.setAttribute("data-reduce-motion", s.reduceMotion ? "true" : "false");
  var party = !!s.partyMode;
  var allSources = s.sources || [];
  var readyCloudSources = party ? [] : allSources.filter(function(item){ return item.enabled && item.accountFeedReady; });
  var needsLoginCloudSources = party ? [] : allSources.filter(function(item){ return item.enabled && item.accountFeedNeedsLogin; });
  cloudState.cloudReadyAvailable = !party && readyCloudSources.length > 0;
  var showCloudNudge = !party && !cloudState.cloudReadyAvailable && needsLoginCloudSources.length > 0;
  cloudState.cloudTabAvailable = cloudState.cloudReadyAvailable || showCloudNudge;
  document.body.setAttribute("data-party", party ? "true" : "false");
  $("tab-bar").classList.toggle("party", party);
  $("tab-bar").classList.toggle("has-cloud", cloudState.cloudTabAvailable);
  $("tab-cloud").hidden = !cloudState.cloudTabAvailable;
  if ($("tab-cloud-dot")) $("tab-cloud-dot").hidden = !showCloudNudge;
  $("tab-sources").hidden = party;
  $("tab-settings").hidden = party;
  $("tab-play-label").textContent = party ? "正在播放" : "播放";
  $("tab-search-label").textContent = party ? "点歌" : "搜索";
  $("cloud-login-nudge").hidden = !showCloudNudge;
  if (showCloudNudge){
    var uniqueNames: string[] = [];
    var seenLower: Record<string, boolean> = {};
    needsLoginCloudSources.forEach(function(item){
      var n = String(item.name || "").trim();
      var k = n.toLowerCase();
      if (n && !seenLower[k]){ seenLower[k] = true; uniqueNames.push(n); }
    });
    var summary = uniqueNames.length <= 3
      ? uniqueNames.join("、")
      : (uniqueNames.slice(0, 3).join("、") + " 等 " + uniqueNames.length + " 个音源");
    $("cloud-login-nudge-text").textContent = summary + " 支持同步账号歌单、每日推荐与私人雷达，在「音源」配置凭据或在" + host + "扫码登录后即可在此浏览。";
    var badgesBox = $("cloud-nudge-badges");
    if (badgesBox){
      badgesBox.innerHTML = uniqueNames.slice(0, 6).map(function(n){
        return '<span class="cloud-nudge-pill">' + esc(n) + '</span>';
      }).join("") + (uniqueNames.length > 6 ? '<span class="cloud-nudge-pill">+' + (uniqueNames.length - 6) + '</span>' : '');
    }
  }
  if (sheetsState.sheetKind === "cloud-sources" && (!readyCloudSources.length || allSources.length < 2)) closeSheet();
  if (party) {
    if (sheetsState.sheetOpen && sheetsState.sheetKind !== "sources") closeSheet();
    if (navigationState.tab === "cloud" || navigationState.tab === "sources" || navigationState.tab === "settings") showTab("search");
    renderPluginReplacement({pluginReplacement: null, importBusy: false});
  } else if (navigationState.tab === "cloud" && !cloudState.cloudTabAvailable) {
    showTab("play");
  }
  var hasQueue = (s.queueSize || 0) > 0 || !!s.mvActive;
  $("device").hidden = party;
  $("party-title").hidden = !party;
  $("where").textContent = host + " · " + (s.mvActive ? "MV" : s.playerOpen ? "播放器" : pageLabels[s.page] || s.page);
  var scopedStatus = Object.keys(s.tasks || {}).some(function(key){ return s.tasks[key].message === s.status; });
  var status = s.status || "";
  var routinePlayback = /^(正在播放|已暂停|上次听到|已有手机连入遥控)/.test(status) ||
    status === "播放完毕" ||
    (!s.mvActive && s.playbackPhase === "WaitingForNetwork" && status === s.playbackMessage) ||
    (status === "正在连接播放器…" && s.playbackPhase !== "Connecting");
  $("status").textContent = party || scopedStatus || routinePlayback ? "" : status;
  $("status").hidden = !$("status").textContent;
  if (!party) renderPluginReplacement(s);

  syncMiniPlayer();
  if (sheetsState.sheetKind === "playback-actions" && (!hasQueue || s.mvActive)) closeSheet();
  $("now-card").hidden = !hasQueue;
  $("idle-line").hidden = hasQueue;
  $("idle-text").textContent = "队列还是空的，搜一首喜欢的歌吧。";
  $("idle-search").textContent = party ? "去点歌" : "搜索音乐";
  document.querySelector<HTMLElement>(".transport").hidden = party;
  document.querySelector<HTMLElement>(".util").hidden = party;
  $("player-btn").hidden = party;
  $("player-btn").textContent = (s.playerOpen && !s.mvActive ? "关闭" : "打开") + host + "播放器";
  $("party-header").hidden = !party;
  $("party-queue-card").hidden = !party;
  $("pick-type").hidden = party || !(s.searchTypeOptions || []).length;
  $("open-tv-search").hidden = party;
  $("search-card-title").textContent = party ? "点歌" : "搜索";
  if (party) renderPartyQueue(s);
  var customBtn = $("theme-custom");
  if (customBtn) customBtn.hidden = !s.customThemeUnlocked;
  var hueWrap = $("custom-hue-wrap");
  if (hueWrap){
    hueWrap.hidden = party || !s.customThemeUnlocked || themeName !== "custom";
    $("custom-hue-label").textContent = customHueName(activeHue) + " · " + activeHue + "°";
    if (!preferencesState.hueDragging) $("custom-hue-range").value = String(activeHue);
  }
  chip("theme", themeName);
  renderPreferences(s);
  var backupBusy = backupState.restoreSubmitting || backupState.musicFreeImporting || !!s.restoreBusy || backupState.backupExporting;
  var restoreText = backupState.restoreSubmitting ? ("正在发送备份到" + host + "…")
    : backupState.musicFreeImporting ? "正在导入 MusicFree 备份…"
    : backupState.restoreLocalError || s.restoreMessage || "";
  $("restore-result").hidden = !restoreText;
  $("restore-result").textContent = restoreText;
  $("restore-result").classList.toggle("failed", !!backupState.restoreLocalError || !!s.restoreFailed);
  $("backup-import").disabled = backupBusy || party;
  $("backup-export").disabled = backupBusy || party;
  if ($("backup-include-credentials")) $("backup-include-credentials").disabled = backupBusy || party;
  $("musicfree-import").hidden = party;
  $("musicfree-import").disabled = backupBusy || party;
  $("backup-export").textContent = backupState.backupExporting ? ($("backup-include-credentials") && $("backup-include-credentials").checked ? ("请在" + host + "确认…") : "正在导出…") : "导出备份";
  $("backup-import").textContent = s.restoreBusy && !backupState.musicFreeImporting ? "恢复中…" : "恢复备份";
  $("musicfree-import").textContent = backupState.musicFreeImporting ? "导入中…" : "导入 MusicFree 备份";
  var diagCard = $("diagnostics-card");
  var showDiag = !party && !!s.developerMode;
  if (diagCard) diagCard.hidden = !showDiag;
  if (!showDiag && backupState.diagReportText){
    backupState.diagReportText = "";
    $("diag-actions").hidden = true;
    $("diag-preview").hidden = true;
    $("diag-preview").textContent = "";
  }
  $("diag-export").disabled = !showDiag || backupState.diagExporting;
  $("diag-export").textContent = backupState.diagExporting ? "正在生成…" : "导出诊断报告";
  $("diag-copy").disabled = !showDiag || !backupState.diagReportText;
  $("diag-download").disabled = !showDiag || !backupState.diagReportText;
  var inPlayerView = !!s.playerOpen && !s.mvActive;
  var nav = document.querySelectorAll(".nav [data-page]");
  for (var i = 0; i < nav.length; i++) nav[i].classList.toggle("on", !inPlayerView && !s.mvActive && nav[i].getAttribute("data-page") === s.page);
  var navPlayerBtn = $("nav-player-btn");
  if (navPlayerBtn){
    navPlayerBtn.classList.toggle("on", inPlayerView);
    navPlayerBtn.setAttribute("aria-pressed", String(inPlayerView));
  }

  renderNowArtwork(hasQueue && !s.mvActive ? s : null);
  if (hasQueue){
    var inMv = !!s.mvActive;
    var live = !inMv && s.duration < 0;
    var displayTitle = (inMv && s.mvTitle ? s.mvTitle : s.title) || "未在播放";
    $("eyebrow").textContent = inMv ? (s.mvStatus || "正在观看 MV") : (s.playbackMessage || (s.playing ? "正在播放" : "已暂停"));
    $("eq").classList.toggle("on", !!s.advancing);
    if (playbackTargetChanged || $("title").textContent !== displayTitle){
      $("title").textContent = displayTitle;
      $("title").title = displayTitle;
      setTitleExpanded(false);
      requestAnimationFrame(measureTitle);
    }
    var artist = (inMv ? s.mvArtist : s.artist) || "";
    $("artist").textContent = artist;
    var streamTitle = live ? s.streamTitle || "" : "";
    $("stream-title").hidden = !streamTitle;
    $("stream-title").textContent = streamTitle;
    if (!previous || previous.mvActive !== s.mvActive || previous.source !== s.source || previous.platformIcon !== s.platformIcon){
      $("track-source").innerHTML = inMv || !s.source ? "" : platformIcon(s.platformIcon) + esc(s.source);
    }
    $("eyebrow").hidden = !inMv && s.playing && s.playbackPhase === "Ready" && !s.playbackMessage;
    $("mini-title").textContent = displayTitle;
    $("mini-open").setAttribute("aria-label", displayTitle + (party ? "，查看点歌队列" : "，返回播放页"));
    $("mini-artist").textContent = party ? "查看点歌队列" : streamTitle || [artist, inMv && "MV"].filter(Boolean).join(" · ");
    $("mini-play").hidden = party;
    $("mini-queue").hidden = inMv && !party;
    $("mini-queue").setAttribute("aria-label", party ? "点歌队列" : "播放队列");
    var monoEl = $("now-cover-mono");
    if (monoEl) monoEl.textContent = inMv ? "MV" : playlistMonogram(displayTitle);
    var nextBar = $("next-up-bar");
    if (nextBar){
      var isRepeatOne = s.nextMode === "repeat_one";
      var showNextBar = !party && !inMv && !!s.nextTitle && (isRepeatOne ? (s.queueSize || 0) >= 1 : (s.queueSize || 0) > 1);
      nextBar.hidden = !showNextBar;
      if (showNextBar){
        $("next-up-title").textContent = (isRepeatOne ? "单曲循环 · " : "") + (s.nextTitle || "");
        $("next-up-artist").textContent = s.nextArtist ? (" · " + s.nextArtist) : "";
        $("queue-position").textContent = String(s.queueIndex || 1);
      }
    }
    var tags = [];
    if (inMv){
      if (s.mvQuality) tags.push(s.mvQuality);
      if (s.mvSpeed && s.mvSpeed !== 1) tags.push(s.mvSpeed + "x");
      if (s.mvLoop) tags.push("单曲循环");
      tags.push(s.mvFill ? "铺满屏幕" : "适应屏幕");
    } else {
      if (s.personalRadarActive) tags.push(s.personalRadarLoading ? "私人雷达 · 续曲中…" : "私人雷达 · 无限续播");
      else if (s.radioActive) tags.push("极光电台 · 无限续播");
    }
    $("tags").innerHTML = tags.map(function(tag){ return '<span class="tag">' + esc(tag) + "</span>"; }).join("");

    $("progress").hidden = !(live || s.duration > 0);
    $("seek").hidden = live;
    $("pos").hidden = live;
    $("dur").classList.toggle("live", live);
    $("dur").textContent = live ? "直播" : clock(s.duration);
    if (live) $("dur").setAttribute("aria-label", "直播节目无法快进或回退");
    else $("dur").removeAttribute("aria-label");
    $("seek").setAttribute("aria-disabled", String(!canSeek()));
    $("seek").tabIndex = canSeek() ? 0 : -1;
    $("seek").setAttribute("aria-label", canSeek() ? "播放进度" : (party ? "播放进度（聚会点歌模式仅展示）" : "当前音源暂不可跳转"));
    $("prev").setAttribute("aria-label", inMv ? (s.mvCanPrev ? "上一个 MV" : "快退 10 秒") : "上一曲");
    $("next").setAttribute("aria-label", inMv ? (s.mvCanNext ? "下一个 MV" : "快进 10 秒") : "下一曲");
    $("quality").disabled = s.playbackPhase === "Switching" || !!s.restoreBusy;
    var nextPlayState = s.playing ? "pause" : "play";
    if ($("play").getAttribute("data-state") !== nextPlayState){
      $("play").innerHTML = s.playing
        ? '<svg viewBox="0 0 24 24"><path d="M7 5h4v14H7zM13 5h4v14h-4z"/></svg>'
        : '<svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg>';
      $("mini-play").innerHTML = $("play").innerHTML;
      $("play").setAttribute("data-state", nextPlayState);
    }
    $("play").setAttribute("aria-label", s.playbackPhase === "Failed" && !inMv ? "重试播放" : s.playbackPhase === "Finished" && !inMv ? "重新播放" : s.playing ? "暂停" : "播放");
    $("mini-play").setAttribute("aria-label", $("play").getAttribute("aria-label"));
    $("prev").setAttribute("data-skip", inMv && !s.mvCanPrev ? "−10s" : "");
    $("next").setAttribute("data-skip", inMv && !s.mvCanNext ? "+10s" : "");
    var qualityLoading = isPlaybackLoading(s) && !s.quality && !s.qualityLabel;
    $("quality-text").textContent = qualityLoading ? "加载中" : (s.qualityLabel || qualityName(s.quality || "standard"));
    $("quality").title = "音源档位：" + $("quality-text").textContent + (s.streamFormat ? " · " + s.streamFormat : "");
    $("queue-text").textContent = String(s.queueSize);
    $("queue").title = "播放列表 · " + s.queueSize + " 首"
      + (s.personalRadarActive ? " · 私人雷达无限续播" : s.radioActive ? " · 极光电台无限续播" : "");
    $("queue").setAttribute("aria-label", $("queue").title);
    $("mode-icon").setAttribute("d", modePaths[s.mode] || modePaths.sequential);
    $("mode").title = "播放模式：" + (modeShort[s.mode] || "顺序")
      + (s.personalRadarActive ? " · 私人雷达无限续播中，切换模式会退出续播"
        : s.radioActive ? " · 电台已开启，切换模式会退出电台" : "");
    $("mode").setAttribute("aria-label", $("mode").title);
    var isFav = !!s.favorite;
    var pendingFav = playbackState.pendingFavToggle;
    if (pendingFav){
      var sameFavSong = (s.songKey || "") === pendingFav.key;
      var expiredFav = performance.now() - pendingFav.at > 5000;
      if (!sameFavSong || expiredFav){
        playbackState.pendingFavToggle = null;
      } else if (isFav !== pendingFav.from){
        playbackState.pendingFavToggle = null;
        triggerFavAnimation(isFav, s);
      }
    }
    $("fav").classList.toggle("on", isFav);
    $("fav").setAttribute("aria-pressed", String(isFav));
    var favSvg = $("fav").querySelector("svg");
    if (favSvg) favSvg.classList.toggle("heart-filled", isFav);
    ["fav","quality","play-options","queue","mode"].forEach(function(id){ $(id).hidden = party || inMv; });
    ["mv-restart","mv-loop","mv-speed","mv-fill"].forEach(function(id){ $(id).hidden = !inMv; });
    $("mv-loop").classList.toggle("on", !!s.mvLoop);
    $("mv-loop").setAttribute("aria-pressed", String(!!s.mvLoop));
    var mvSpeedVal = Number(s.mvSpeed || 1);
    $("mv-speed").classList.toggle("on", mvSpeedVal !== 1);
    $("mv-speed-text").textContent = (mvSpeedVal === 1 ? "1.0" : String(mvSpeedVal)) + "x";
    $("mv-fill").classList.toggle("on", !!s.mvFill);
    $("mv-fill").setAttribute("aria-pressed", String(!!s.mvFill));
    $("mv-fill-text").textContent = s.mvFill ? "铺满" : "适应";
    var resolvingMv = !inMv && !!s.mvResolving;
    $("mv").hidden = !(s.hasMv || inMv || resolvingMv);
    $("util").classList.toggle("has-mv", !inMv && (!!s.hasMv || resolvingMv));
    $("mv").classList.toggle("on", inMv);
    $("mv").setAttribute("aria-pressed", String(inMv));
    $("mv-text").textContent = inMv ? "退出MV" : resolvingMv ? "取消MV" : "MV";
    $("mv").setAttribute("aria-label", inMv ? "退出 MV" : resolvingMv ? "取消解析 MV" : "观看 MV");
  } else if ($("next-up-bar")) {
    $("next-up-bar").hidden = true;
  }
  renderSources(s.sources);
  renderCloud(s, readyCloudSources);
  applySourcesFold();
  renderFilters(s);
  renderSearchResults(s);
  renderSheetTarget(s);
  syncSheet();
  syncLyricSources(s);
  if (!localOnly) online(true);
  startProgress();
  land(s);
}
export function importCapableSources(s: RemoteSnapshot){
  return ((s && s.sources) || []).filter(function(item){ return item.enabled && item.supportsImport; });
}
export function renderSheetTarget(s: RemoteSnapshot){
  var list = importCapableSources(s);
  var capable = list.length || Number(s.importCapableCount || 0);
  var chosen = null;
  if (sheetsState.sheetImportSourceId){
    chosen = list.filter(function(item){ return item.id === sheetsState.sheetImportSourceId; })[0] || null;
    if (!chosen) sheetsState.sheetImportSourceId = "";
  }
  var pick = $("sheet-source-pick");
  if (pick){
    pick.disabled = !list.length || !!s.importBusy;
    var valNode = $("sheet-source-value");
    if (valNode) valNode.textContent = !list.length ? "暂无支持导入的音源" : (chosen ? chosen.name : "自动匹配");
  }
  var hintsBox = $("sheet-hints");
  if (hintsBox){
    var hints = (chosen && Array.isArray(chosen.importHints)) ? chosen.importHints : [];
    if (hints.length){
      var hintsHtml = '<p class="sheet-hints-title">' + esc(chosen.name) + ' · 导入说明</p>'
        + hints.map(function(h){ return '<p class="sheet-hints-line">' + esc(h) + '</p>'; }).join("");
      if (hintsBox.innerHTML !== hintsHtml) hintsBox.innerHTML = hintsHtml;
      hintsBox.hidden = false;
    } else {
      hintsBox.hidden = true;
      if (hintsBox.innerHTML) hintsBox.innerHTML = "";
    }
  }
  var line = $("sheet-target");
  var text = !capable ? "没有支持链接导入的音源，请先添加并启用"
    : chosen ? ("将优先使用「" + chosen.name + "」，失败时仅尝试同平台其他音源")
    : ("按链接匹配，" + capable + " 个音源可用。");
  if (line.textContent !== text) line.textContent = text;
  line.hidden = false;
  $("sheet-import-btn").disabled = !capable || !!s.importBusy;
}
function partyWaitMarkup(label: string){
  return label.split(" · ").map(function(part, i){
    return "<span>" + (i ? "<i> · </i>" : "") + esc(part) + "</span>";
  }).join("");
}

function renderPartyQueue(s: RemoteSnapshot){
  var songs = (s && s.queueSongs) || [];
  var current = (s.queueIndex || 1) - 1;
  var count = $("party-queue-count");
  var countLabel = s.queueSize ? ("共 " + s.queueSize + " 首") : "空队列";
  var remaining = s.queueSize && s.queueRemaining ? " · " + s.queueRemaining : "";
  if (count.textContent !== countLabel + remaining){
    count.textContent = countLabel;
    if (remaining){
      var estimate = document.createElement("span");
      estimate.textContent = remaining;
      count.appendChild(estimate);
    }
  }
  var predictableOrder = s.mode !== "repeat_one" || !!s.radioActive;
  var list = $("party-queue-list");
  var labels = s.partyWaitLabels || {};
  var sig = JSON.stringify([current, predictableOrder, s.playing, s.queueSize, s.partyEarlierOffset, s.partyLaterOffset, songs]);
  if (sig === playbackState.partyQueueSignature) {
    // Minute changes must not remount the focused withdrawal button or reload covers.
    list.querySelectorAll<HTMLElement>("[data-party-wait]").forEach(function(node){
      var label = labels[node.dataset.partyWait];
      if (label && node.textContent !== label) node.innerHTML = partyWaitMarkup(label);
    });
    return;
  }
  playbackState.partyQueueSignature = sig;
  var focused = document.activeElement as HTMLElement;
  var inList = focused && list.contains(focused);
  var focusId = inList && focused.dataset.partyRemoveEntry;
  var focusIndex = focusId ? Array.from(list.querySelectorAll(".party-q-del")).indexOf(focused) : -1;
  var previous = -1;
  var html = songs.map(function(song){
    var idx = Number(song.index);
    var pos = song.position == null ? idx : Number(song.position);
    var gap = pos - previous - 1;
    var omitted = gap > 0 ? '<p class="party-gap">' + (previous < 0 ? "前方还有 " : "中间省略 ") + gap + ' 首</p>' : "";
    previous = pos;
    var isNow = pos === current;
    var isPlayed = pos < current;
    var ahead = pos - current - 1;
    var personal = song.mine && pos > current;
    var waitLabel = personal ? labels[String(pos)] ||
      (!predictableOrder ? "当前单曲循环" : ahead === 0 ? "下一首" : "前面还有 " + ahead + " 首") : "";
    var badge = isNow ? (s.playing ? "播放中" : "当前曲目") : isPlayed ? "已播" :
      !personal && predictableOrder && ahead === 0 ? "下一首" : "";
    return omitted + '<div class="party-q-row' + (isNow ? ' on' : isPlayed ? ' played' : '') + '">'
      + '<span class="party-q-num">' + (isNow ? '♪' : String(pos + 1).padStart(2, '0')) + '</span>'
      + trackCover(song)
      + '<div class="party-q-copy"><strong>' + esc(song.title || "未知歌曲") + '</strong>'
      + '<small>' + esc(song.artist || "未知歌手") + (song.guest ? ' · ' + esc(song.guest) + ' 点的' : '') + '</small>'
      + (personal ? '<span class="party-q-guest" data-party-wait="' + pos + '">' + partyWaitMarkup(waitLabel) + '</span>' : '') + '</div>'
      + (badge ? '<span class="party-q-guest' + (isPlayed ? ' muted' : '') + '">' + badge + '</span>' : '')
      + (personal ? '<button type="button" class="party-q-del" aria-label="撤回点歌 ' + esc(song.title) + '" data-party-remove-index="' + idx + '" data-party-remove-key="' + esc(song.key || "") + '" data-party-remove-entry="' + esc(song.entryId || "") + '" data-party-remove-title="' + esc(song.title || "歌曲") + '">撤回</button>' : '')
      + '</div>';
  }).join("");
  if (songs.length && previous + 1 < s.queueSize) html += '<p class="party-gap">后面还有 ' + (s.queueSize - previous - 1) + ' 首</p>';
  function page(offset: number | undefined, label: string) {
    return offset == null ? "" : '<button class="party-page" data-party-page="' + offset + '">' + label + '</button>';
  }
  list.innerHTML = html ? page(s.partyEarlierOffset, "查看我排在前面的歌") + html + page(s.partyLaterOffset, "查看我排在后面的歌")
    : '<p class="empty">还没有歌曲，去「点歌」添加一首吧</p>';
  if (inList) {
    var controls = Array.from(list.querySelectorAll<HTMLButtonElement>(".party-q-del"));
    var target = controls.find(function(button){ return button.dataset.partyRemoveEntry === focusId; })
      || controls[Math.max(0, Math.min(focusIndex, controls.length - 1))] || $("party-queue-count");
    target.focus({preventScroll:true});
    target.scrollIntoView({block:"nearest"});
  }
}

export function preferenceValue(key: keyof RemoteSnapshot, s: RemoteSnapshot){
  if (key === "preferredQuality") return s.preferredQuality || s.quality || "standard";
  if (key === "loudnessTargetLufs") return s.loudnessTargetLufs != null ? s.loudnessTargetLufs : -16;
  if (key === "galleryStyle") return s.galleryStyle || "architect";
  return s[key];
}
export function renderPreferences(s: RemoteSnapshot){
  document.querySelectorAll<HTMLInputElement | HTMLButtonElement>("[data-preference]").forEach(function(control){
    var key = control.getAttribute("data-preference") as keyof RemoteSnapshot;
    var choices = control.classList.contains("setting-choice") ? preferenceChoices(key, s) : null;
    control.disabled = !!s.restoreBusy || preferencesState.pendingPreferences.has(key) || (choices && !choices.length);
    if (!preferencesState.pendingPreferences.has(key) && (key === "preferredQuality" || key === "galleryStyle" || key === "loudnessTargetLufs" || Object.prototype.hasOwnProperty.call(s, key))) {
      var val = preferenceValue(key, s);
      if (control.type === "checkbox") (control as HTMLInputElement).checked = !!val;
      else {
        var selected = choices.filter(function(option){ return option.id === String(val); })[0];
        control.querySelector(".setting-value").textContent = selected ? selected.label : choices.length ? "请选择" : "暂无可用音源";
      }
    }
  });
  if ((!s.developerMode || s.partyMode) && sheetsState.sheetOpen && sheetsState.sheetKind === "preference" && (sheetsState.sheetPreferenceKey === "loudnessTargetLufs" || sheetsState.sheetPreferenceKey === "pluginWorkerLimit")) {
    closeSheet();
  }
  var idleSubsettings = $("idle-subsettings");
  if (idleSubsettings) {
    var showIdleSub = !!s.playerIdleEnabled;
    idleSubsettings.hidden = !showIdleSub;
    if (!showIdleSub && sheetsState.sheetOpen && sheetsState.sheetKind === "preference" && (sheetsState.sheetPreferenceKey === "playerIdleMinutes" || sheetsState.sheetPreferenceKey === "playerIdleAction")) closeSheet();
  }
  var searchLyrics = $("lyric-search-btn") as HTMLButtonElement;
  if (searchLyrics) {
    searchLyrics.hidden = !s.songKey || s.partyMode || s.mvActive;
    searchLyrics.disabled = !!s.restoreBusy;
    $("find-lyrics").hidden = searchLyrics.hidden;
    $("find-lyrics").disabled = searchLyrics.disabled;
    $("pick-lyrics").hidden = $("lyric-source-btn").hidden = searchLyrics.hidden;
    $("pick-lyrics").disabled = $("lyric-source-btn").disabled = searchLyrics.disabled;
    $("current-lyrics").textContent = $("lyric-source-value").textContent = lyricSourceSummary(s);
  }
  var enabledFallbacks = [];
  if (s.lyricLrclib) enabledFallbacks.push("LRCLIB");
  if (s.lyricKugou) enabledFallbacks.push("酷狗");
  if (s.lyricNetease) enabledFallbacks.push("网易云");
  $("lyric-fallback-summary").textContent = enabledFallbacks.length ? enabledFallbacks.join("、") : "未启用";
  if ($("lyric-fallback-btn")) $("lyric-fallback-btn").disabled = !!s.restoreBusy;
  if ($("summary-playback")){
    var qTxt = qualityName(s.preferredQuality || s.quality || "standard");
    var extras = [];
    if (s.loudnessNormalization) extras.push("音量均衡");
    if (s.autoResume) extras.push("自动续播");
    $("summary-playback").textContent = extras.length ? (qTxt + " · " + extras.join(" · ")) : qTxt;
  }
  if ($("summary-display")){
    var galleryMap = {architect:"建筑画框", vinyl:"黑胶唱机", poster:"静夜画报"};
    var galleryLabel = galleryMap[s.galleryStyle] || "建筑画框";
    var idleMap = {gallery:"氛围画框", immersion:"沉浸歌词", screen_off:"纯黑熄屏"};
    $("summary-display").textContent = s.playerIdleEnabled
      ? (galleryLabel + " · " + (s.playerIdleMinutes || 5) + " 分钟" + (idleMap[s.playerIdleAction] || "氛围画框"))
      : (galleryLabel + (s.reduceMotion ? " · 减少动效" : ""));
  }
  var shelves = s.homeShelves || [];
  var visibleShelves = shelves.filter(function(item){ return item.visible; }).length;
  var shelvesSummary = !shelves.length ? "暂无栏目"
    : visibleShelves === shelves.length ? "全部显示"
    : visibleShelves === 0 ? "已全部隐藏"
    : ("显示 " + visibleShelves + " / " + shelves.length);
  if ($("summary-discovery")){
    $("summary-discovery").textContent = shelves.length ? ("首页 " + shelvesSummary) : "自定义首页";
  }
  if ($("home-shelves-summary")) $("home-shelves-summary").textContent = shelvesSummary;
  if ($("home-shelves")) $("home-shelves").disabled = !!s.restoreBusy || !shelves.length;
  var radioCapable = (s.sources || []).filter(function(source){
    return source.enabled && (source.supportsDailyRecommend || source.supportsPersonalRadar || source.supportsRecommendations || source.supportsCharts);
  });
  var radioSelected = (s.radioSources || []).filter(function(id){
    return radioCapable.some(function(source){ return source.id === id; });
  });
  var radioSummary = !radioCapable.length ? "暂无可用音源"
    : !radioSelected.length ? "全部音源"
    : radioSelected.length === 1 ? ((radioCapable.filter(function(source){ return source.id === radioSelected[0]; })[0] || {}).name || "已选 1 个音源")
    : ("已选 " + radioSelected.length + " 个音源");
  if ($("radio-sources-summary")) $("radio-sources-summary").textContent = radioSummary;
  if ($("radio-sources")) $("radio-sources").disabled = !!s.restoreBusy || preferencesState.pendingPreferences.has("radioSources") || !radioCapable.length;
  if ($("summary-data")){
    $("summary-data").textContent = s.developerMode ? "备份 · 诊断 · 反馈" : "备份 · 反馈";
  }
}
