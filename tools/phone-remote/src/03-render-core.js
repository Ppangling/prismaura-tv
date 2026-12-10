function showTab(name){
  if (tabNames.indexOf(name) < 0) name = "play";
  if (name === "cloud" && (!cloudReadyAvailable || (state && state.partyMode))){
    name = (state && state.partyMode) ? "search" : "play";
  }
  var main = document.querySelector(".main");
  var changed = name !== tab;
  if (changed) tabScroll[tab] = main.scrollTop;
  tab = name;
  for (var i = 0; i < tabNames.length; i++) {
    var on = tabNames[i] === name;
    $("panel-" + tabNames[i]).hidden = !on;
    $("tab-" + tabNames[i]).classList.toggle("on", on);
    $("tab-" + tabNames[i]).setAttribute("aria-selected", on ? "true" : "false");
    $("tab-" + tabNames[i]).tabIndex = on ? 0 : -1;
  }
  if (changed) main.scrollTop = tabScroll[name] || 0;
  startProgress();
  if (name === "cloud") ensureCloudPlaylistsLoaded(false);
  if (tabChosen) { try { sessionStorage.setItem("prism-tab", name); } catch (e) {} }
}

function visibleTabNames(){
  if (state && state.partyMode) return ["play", "search"];
  return cloudReadyAvailable ? ["play", "search", "cloud", "sources", "settings"] : ["play", "search", "sources", "settings"];
}

function landFromLink(){
  var entry = location.hash.slice(1);
  var form = entry === "import-source" ? "import-form" : entry === "import-sheet" ? "sheet-form" : null;
  var fold = entry === "import-source" ? "import-fold" : entry === "import-sheet" ? "sheet-import-fold" : null;
  if (!form && tabNames.indexOf(entry) < 0) return false;
  tabChosen = false;
  var target = form ? "sources" : entry;
  if (state && state.partyMode && (target === "cloud" || target === "sources" || target === "settings")) {
    showTab("search");
    return true;
  }
  if (target === "cloud" && !state) return false;
  if (target === "cloud" && !cloudReadyAvailable){
    showTab("play");
    return true;
  }
  showTab(target);
  if (fold && $(fold)) $(fold).open = true;
  if (form) requestAnimationFrame(function(){ $(form).scrollIntoView({block:"start"}); });
  return true;
}

/* 扫码入口优先；旧链接仍沿用上次标签和电视页面的推断。电视换页不挪动手机标签。 */
function land(s){
  if (booted) return;
  booted = true;
  if (s.partyMode){ showTab("search"); return; }
  if (landFromLink()) return;
  var stored = null;
  try { stored = sessionStorage.getItem("prism-tab"); } catch (e) {}
  if (stored && tabNames.indexOf(stored) >= 0 && (stored !== "cloud" || cloudReadyAvailable)){ tabChosen = true; showTab(stored); return; }
  if (s.page === "plugins") showTab("settings");
  else if (s.page === "search" || (!s.mvActive && (s.queueSize || 0) <= 0)) showTab("search");
  else showTab("play");
}

function setProgress(ratio){
  ratio = Math.max(0, Math.min(1, ratio));
  $("fill").style.width = (ratio * 100) + "%";
  $("knob").style.left = (ratio * 100) + "%";
}

function canSeek(){ return !!(state && !state.partyMode && state.seekable && state.duration > 0 && !state.restoreBusy); }
function displayedPosition(now){
  if (!state) return 0;
  if (dragging) return dragRatio * state.duration;
  if (pendingSeek) return pendingSeek.position;
  var rate = state.mvActive ? (Number(state.mvSpeed) || 1) : 1;
  var elapsed = state.advancing && disconnects === 0 ? Math.min(2500, Math.max(0, now - progressSnapshotAt)) * rate : 0;
  return Math.max(0, Math.min(state.duration || 0, (state.position || 0) + elapsed));
}
function paintProgress(){
  progressFrame = 0;
  if (!state || !state.duration || (!state.queueSize && !state.mvActive)) return;
  var position = displayedPosition(performance.now());
  setProgress(position / state.duration);
  if ($("pos").textContent !== clock(position)) $("pos").textContent = clock(position);
  $("dur").textContent = clock(state.duration);
  var seconds = String(Math.round(position / 1000));
  if ($("seek").getAttribute("aria-valuenow") !== seconds){
    $("seek").setAttribute("aria-valuenow", seconds);
    $("seek").setAttribute("aria-valuemax", Math.round(state.duration / 1000));
    $("seek").setAttribute("aria-valuetext", clock(position) + " / " + clock(state.duration));
  }
  if (tab === "play" && !document.hidden && state.advancing && !dragging && !pendingSeek && disconnects === 0 &&
      performance.now() - progressSnapshotAt < 2500) progressFrame = requestAnimationFrame(paintProgress);
}
function startProgress(){
  if (progressFrame) cancelAnimationFrame(progressFrame);
  progressFrame = 0;
  if (tab === "play" && !document.hidden) paintProgress();
}
function seekTo(position){
  if (!canSeek()) return;
  var request = {key:state.songKey,position:Math.max(0,Math.min(state.duration,Math.round(position))),sentAt:performance.now(),accepted:false};
  pendingSeek = request;
  startProgress();
  return send("seek", request.position).then(function(result){
    if (pendingSeek !== request) return;
    if (!result.ok) pendingSeek = null; else request.accepted = true;
    startProgress();
  });
}
function ratioAt(event){
  var rect = $("seek").getBoundingClientRect();
  return rect.width ? Math.max(0, Math.min(1, (event.clientX - rect.left) / rect.width)) : 0;
}

function applyHostLabels(s){
  var host = hostName(s);
  if (appliedHostLabel === host) return;
  appliedHostLabel = host;
  if ($("open-tv-search-text")) $("open-tv-search-text").textContent = "打开" + host + "搜索页";
  if ($("sheet-import-btn")) $("sheet-import-btn").textContent = "导入到" + host + "歌单";
  if ($("settings-page-eyebrow")) $("settings-page-eyebrow").textContent = host + "页面";
  if ($("settings-quick-hint")) $("settings-quick-hint").textContent = "切页与配色会实时同步到" + host + "，播放不会中断";
  var shelvesBtnSmall = $("home-shelves") && $("home-shelves").querySelector("small");
  if (shelvesBtnSmall) shelvesBtnSmall.textContent = "取消勾选即从" + host + "首页隐藏，不删除收藏或歌单";
  if ($("backup-cred-hint")) $("backup-cred-hint").textContent = "默认脱敏不含凭据；勾选导出需在" + host + "确认";
  if ($("backup-meta-hint")) $("backup-meta-hint").textContent = "包含收藏、最近播放、音源与设置；恢复会覆盖" + host + "当前数据，导入 MusicFree（v1 / v2）则合并追加。";
  if ($("settings-foot")) $("settings-foot").textContent = "手机需要与" + host + "在同一局域网";
}

function render(s, localOnly){
  if (state && state.songKey !== s.songKey){ dragging = false; pendingSeek = null; }
  if (pendingSeek && (pendingSeek.key !== s.songKey || !s.seekable ||
      (pendingSeek.accepted && Math.abs((s.position || 0) - pendingSeek.position) < 2000) ||
      performance.now() - pendingSeek.sentAt > 5000)) pendingSeek = null;
  state = s;
  applyHostLabels(s);
  var host = hostName(s);
  if (!localOnly) progressSnapshotAt = performance.now();
  settleTasks(s);
  renderTaskMessages(s);
  var themeName = s.theme || "gold";
  var serverHue = normalizeThemeHue(s.customThemeHue == null ? 195 : s.customThemeHue);
  if (pendingHue !== null && (serverHue === pendingHue || performance.now() - pendingHueAt > 1500)) pendingHue = null;
  if (!hueDragging && pendingHue === null){
    hueDragValue = serverHue;
    lastSentHue = serverHue;
  }
  var activeHue = hueDragging ? hueDragValue : (pendingHue !== null ? pendingHue : serverHue);
  document.documentElement.setAttribute("data-theme", themeName);
  document.body.setAttribute("data-theme", themeName);
  applyCustomThemeCss(themeName, activeHue);
  document.body.setAttribute("data-reduce-motion", s.reduceMotion ? "true" : "false");
  var party = !!s.partyMode;
  var allSources = s.sources || [];
  var readyCloudSources = party ? [] : allSources.filter(function(item){ return item.enabled && item.accountFeedReady; });
  var needsLoginCloudSources = party ? [] : allSources.filter(function(item){ return item.enabled && item.accountFeedNeedsLogin; });
  cloudReadyAvailable = !party && readyCloudSources.length > 0;
  document.body.setAttribute("data-party", party ? "true" : "false");
  $("tab-bar").classList.toggle("party", party);
  $("tab-bar").classList.toggle("has-cloud", cloudReadyAvailable);
  $("tab-cloud").hidden = !cloudReadyAvailable;
  $("tab-sources").hidden = party;
  $("tab-settings").hidden = party;
  $("tab-play-label").textContent = party ? "正在播放" : "播放";
  $("tab-search-label").textContent = party ? "点歌" : "搜索";
  var showCloudNudge = !party && !cloudReadyAvailable && needsLoginCloudSources.length > 0;
  $("cloud-login-nudge").hidden = !showCloudNudge;
  if (showCloudNudge){
    var names = needsLoginCloudSources.map(function(item){ return item.name; }).slice(0, 3).join("、");
    $("cloud-login-nudge-text").textContent = names + " 支持账号歌单与推荐，配置凭据或在" + host + "扫码登录后即可解锁「云端」。";
  }
  if (party) {
    if (sheetOpen && sheetKind !== "sources") closeSheet();
    if (tab === "cloud" || tab === "sources" || tab === "settings") showTab("search");
    renderPluginReplacement({pluginReplacement: null, importBusy: false});
  } else if (tab === "cloud" && !cloudReadyAvailable) {
    showTab("play");
  }
  var hasQueue = (s.queueSize || 0) > 0 || !!s.mvActive;
  $("where").textContent = party
    ? "聚会点歌台 · 客厅接龙点歌"
    : (host + "在 " + (pageLabels[s.page] || s.page) + (s.mvActive ? " · MV" : s.playerOpen ? " · 播放器" : ""));
  var scopedStatus = Object.keys(s.tasks || {}).some(function(key){ return s.tasks[key].message === s.status; });
  var status = s.status || "";
  var routinePlayback = /^(正在播放|已暂停|上次听到)/.test(status) || status === "播放完毕";
  $("status").textContent = party || scopedStatus || routinePlayback ? "" : status;
  $("status").hidden = !$("status").textContent;
  if (!party) renderPluginReplacement(s);

  $("now-card").hidden = !hasQueue;
  $("idle-line").hidden = hasQueue;
  $("idle-text").textContent = party
    ? "客厅暂未播放歌曲 · 去「点歌」搜索你想听的第一首歌"
    : ("未在播放 · " + host + "还没有播放列表，去「搜索」标签找一首");
  document.querySelector(".transport").hidden = party;
  document.querySelector(".util").hidden = party;
  $("player-btn").hidden = party;
  $("player-btn").textContent = (s.playerOpen && !s.mvActive ? "关闭" : "打开") + host + "播放器";
  $("party-header").hidden = !party;
  $("party-queue-card").hidden = !party;
  $("pick-type").hidden = party;
  $("open-tv-search").hidden = party;
  $("search-card-title").textContent = party ? "搜索点歌" : "搜索音乐";
  $("search-input").placeholder = party ? "输入歌名或歌手搜索点歌" : "歌曲、歌手、专辑或歌单";
  $("search-helper").textContent = party
    ? "点「点歌」排入队尾，「插播」排入下一首，不打断当前歌曲。"
    : ("歌曲结果可直接点击播放；歌手、专辑和歌单详情在" + host + "查看。");
  if (party) renderPartyQueue(s);
  var customBtn = $("theme-custom");
  if (customBtn) customBtn.hidden = !s.customThemeUnlocked;
  var hueWrap = $("custom-hue-wrap");
  if (hueWrap){
    hueWrap.hidden = party || !s.customThemeUnlocked || themeName !== "custom";
    $("custom-hue-label").textContent = customHueName(activeHue) + " · " + activeHue + "°";
    if (!hueDragging) $("custom-hue-range").value = String(activeHue);
  }
  chip("theme", themeName);
  renderPreferences(s);
  var backupBusy = restoreSubmitting || musicFreeImporting || !!s.restoreBusy || backupExporting;
  var restoreText = restoreSubmitting ? ("正在发送备份到" + host + "…")
    : musicFreeImporting ? "正在导入 MusicFree 备份…"
    : restoreLocalError || s.restoreMessage || "";
  $("restore-result").hidden = !restoreText;
  $("restore-result").textContent = restoreText;
  $("restore-result").classList.toggle("failed", !!restoreLocalError || !!s.restoreFailed);
  if ((restoreText || backupBusy) && $("settings-data-fold")) $("settings-data-fold").open = true;
  $("backup-import").disabled = backupBusy || party;
  $("backup-export").disabled = backupBusy || party;
  if ($("backup-include-credentials")) $("backup-include-credentials").disabled = backupBusy || party;
  $("musicfree-import").hidden = party;
  $("musicfree-import").disabled = backupBusy || party;
  $("backup-export").textContent = backupExporting ? ($("backup-include-credentials") && $("backup-include-credentials").checked ? ("请在" + host + "确认…") : "正在导出…") : "导出备份";
  $("backup-import").textContent = s.restoreBusy && !musicFreeImporting ? "恢复中…" : "恢复备份";
  $("musicfree-import").textContent = musicFreeImporting ? "导入中…" : "导入 MusicFree 备份";
  var diagCard = $("diagnostics-card");
  var showDiag = !party && !!s.developerMode;
  if (diagCard) diagCard.hidden = !showDiag;
  if (!showDiag && diagReportText){
    diagReportText = "";
    $("diag-actions").hidden = true;
    $("diag-preview").hidden = true;
    $("diag-preview").textContent = "";
  }
  $("diag-export").disabled = !showDiag || diagExporting;
  $("diag-export").textContent = diagExporting ? "正在生成…" : "导出诊断报告";
  $("diag-copy").disabled = !showDiag || !diagReportText;
  $("diag-download").disabled = !showDiag || !diagReportText;
  var inPlayerView = !!s.playerOpen && !s.mvActive;
  var nav = document.querySelectorAll(".nav [data-page]");
  for (var i = 0; i < nav.length; i++) nav[i].classList.toggle("on", !inPlayerView && !s.mvActive && nav[i].getAttribute("data-page") === s.page);
  var navPlayerBtn = $("nav-player-btn");
  if (navPlayerBtn){
    navPlayerBtn.classList.toggle("on", inPlayerView);
    navPlayerBtn.setAttribute("aria-pressed", String(inPlayerView));
  }

  if (hasQueue){
    var inMv = !!s.mvActive;
    $("eyebrow").textContent = inMv ? (s.mvStatus || ("正在观看 MV" + (s.mvTitle ? " · " + s.mvTitle : ""))) : (s.playbackMessage || (s.playing ? "正在播放" : "已暂停"));
    $("eq").classList.toggle("on", !!s.advancing);
    $("title").textContent = (inMv && s.mvTitle ? s.mvTitle : s.title) || "未在播放";
    $("artist").textContent = inMv ? (s.mvArtist || "") : (s.artist || "");
    var tags = [];
    if (inMv){
      if (s.mvQuality) tags.push(s.mvQuality);
      if (s.mvSpeed && s.mvSpeed !== 1) tags.push(s.mvSpeed + "x");
      if (s.mvLoop) tags.push("单曲循环");
      tags.push(s.mvFill ? "铺满屏幕" : "适应屏幕");
    } else {
      if (s.source) tags.push(s.source);
      if (s.personalRadarActive) tags.push(s.personalRadarLoading ? "私人雷达 · 续曲中…" : "私人雷达 · 无限续播");
      else if (s.radioActive) tags.push("极光电台 · 无限续播");
      tags.push("第 " + (s.queueIndex || 1) + " / " + s.queueSize + " 首");
    }
    $("tags").innerHTML = tags.map(function(tag){ return '<span class="tag">' + esc(tag) + "</span>"; }).join("");

    $("progress").hidden = !(s.duration > 0);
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
      $("play").setAttribute("data-state", nextPlayState);
    }
    $("play").setAttribute("aria-label", s.playbackPhase === "Failed" && !inMv ? "重试播放" : s.playing ? "暂停" : "播放");
    $("quality-text").textContent = s.qualityLabel || qualityName(s.quality || "standard");
    $("quality").title = "音源档位：" + $("quality-text").textContent + (s.streamFormat ? "；输入：" + s.streamFormat : "");
    $("queue-text").textContent = String(s.queueSize);
    $("queue").title = "播放列表 · " + s.queueSize + " 首"
      + (s.personalRadarActive ? " · 私人雷达无限续播" : s.radioActive ? " · 极光电台无限续播" : "");
    $("mode-text").textContent = modeShort[s.mode] || "顺序";
    $("mode").title = "播放模式：" + (modeShort[s.mode] || "顺序")
      + (s.personalRadarActive ? " · 私人雷达无限续播中，切换模式会退出续播"
        : s.radioActive ? " · 电台已开启，切换模式会退出电台" : "");
    $("mode").setAttribute("aria-label", $("mode").title);
    $("lyrics").classList.toggle("on", !!s.miniLyrics);
    $("lyrics").title = s.miniLyrics ? "迷你歌词：开" : "迷你歌词：关";
    $("fav").classList.toggle("on", !!s.favorite);
    $("fav").setAttribute("aria-pressed", String(!!s.favorite));
    var favSvg = $("fav").querySelector("svg");
    if (favSvg) favSvg.classList.toggle("heart-filled", !!s.favorite);
    $("lyrics").setAttribute("aria-pressed", String(!!s.miniLyrics));
    ["fav","quality","lyrics","queue","mode"].forEach(function(id){ $(id).hidden = inMv; });
    ["mv-restart","mv-loop","mv-speed","mv-fill"].forEach(function(id){ $(id).hidden = !inMv; });
    $("mv-loop").classList.toggle("on", !!s.mvLoop);
    $("mv-loop").setAttribute("aria-pressed", String(!!s.mvLoop));
    var mvSpeedVal = Number(s.mvSpeed || 1);
    $("mv-speed").classList.toggle("on", mvSpeedVal !== 1);
    $("mv-speed-text").textContent = (mvSpeedVal === 1 ? "1.0" : String(mvSpeedVal)) + "x";
    $("mv-fill").classList.toggle("on", !!s.mvFill);
    $("mv-fill").setAttribute("aria-pressed", String(!!s.mvFill));
    $("mv-fill-text").textContent = s.mvFill ? "铺满" : "适应";
    $("mv").hidden = !(s.hasMv || inMv);
    $("mv").classList.toggle("on", inMv);
    $("mv").setAttribute("aria-pressed", String(inMv));
    $("mv-text").textContent = inMv ? "退出MV" : "MV";
    $("mv").setAttribute("aria-label", inMv ? "退出 MV" : "观看 MV");
  }
  renderSources(s.sources);
  renderCloud(s, readyCloudSources);
  applySourcesFold();
  renderFilters(s);
  renderSearchResults(s);
  renderSheetTarget(s);
  syncSheet();
  if (!localOnly) online(true);
  startProgress();
  land(s);
}
function importCapableSources(s){
  return ((s && s.sources) || []).filter(function(item){ return item.enabled && item.supportsImport; });
}
function renderSheetTarget(s){
  var list = importCapableSources(s);
  var capable = list.length || Number(s.importCapableCount || 0);
  var chosen = null;
  if (sheetImportSourceId){
    chosen = list.filter(function(item){ return item.id === sheetImportSourceId; })[0] || null;
    if (!chosen) sheetImportSourceId = "";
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
    : ("自动 · 按链接识别平台匹配（共 " + capable + " 个支持导入的音源）");
  if (line.textContent !== text) line.textContent = text;
  line.hidden = false;
  $("sheet-import-btn").disabled = !capable || !!s.importBusy;
}
function renderPartyQueue(s){
  var songs = (s && s.queueSongs) || [];
  var current = (s.queueIndex || 1) - 1;
  $("party-queue-count").textContent = s.queueSize ? ("共 " + s.queueSize + " 首") : "空队列";
  var sig = JSON.stringify([current, songs]);
  if (sig === partyQueueSignature) return;
  partyQueueSignature = sig;
  if (!songs.length){
    $("party-queue-list").innerHTML = '<p class="empty">还没有歌曲，去「点歌」添加一首吧</p>';
    return;
  }
  $("party-queue-list").innerHTML = songs.map(function(song){
    var idx = Number(song.index);
    var pos = song.position == null ? idx : Number(song.position);
    var isNow = pos === current;
    var isPlayed = pos < current;
    return '<div class="party-q-row' + (isNow ? ' on' : isPlayed ? ' played' : '') + '">'
      + '<span class="party-q-num">' + (isNow ? '♪' : (pos + 1)) + '</span>'
      + '<div class="party-q-copy"><strong>' + esc(song.title || "未知歌曲") + '</strong>'
      + '<small>' + esc(song.artist || "未知歌手") + '</small></div>'
      + (song.guest ? '<span class="party-q-guest">' + esc(song.guest) + '</span>' : '')
      + (isNow ? '<span class="party-q-guest">播放中</span>' : isPlayed ? '<span class="party-q-guest muted">已播</span>' : '')
      + (!isNow && !isPlayed && song.mine ? '<button type="button" class="party-q-del" data-party-remove-index="' + idx + '" data-party-remove-key="' + esc(song.key || "") + '" data-party-remove-entry="' + esc(song.entryId || "") + '" data-party-remove-title="' + esc(song.title || "歌曲") + '">移除</button>' : '')
      + '</div>';
  }).join("");
}

function preferenceValue(key, s){
  if (key === "preferredQuality") return s.preferredQuality || s.quality || "standard";
  return s[key];
}
function renderPreferences(s){
  document.querySelectorAll("[data-preference]").forEach(function(control){
    var key = control.getAttribute("data-preference");
    var choices = control.classList.contains("setting-choice") ? preferenceChoices(key, s) : null;
    control.disabled = !!s.restoreBusy || pendingPreferences.has(key) || (choices && !choices.length);
    if (!pendingPreferences.has(key) && (key === "preferredQuality" || Object.prototype.hasOwnProperty.call(s, key))) {
      var val = preferenceValue(key, s);
      if (control.type === "checkbox") control.checked = !!val;
      else {
        var selected = choices.filter(function(option){ return option.id === String(val); })[0];
        control.querySelector(".setting-value").textContent = selected ? selected.label : choices.length ? "请选择" : "暂无可用音源";
      }
    }
  });
  var idleSubsettings = $("idle-subsettings");
  if (idleSubsettings) {
    var showIdleSub = !!s.playerIdleEnabled;
    idleSubsettings.hidden = !showIdleSub;
    if (!showIdleSub && sheetOpen && sheetKind === "preference" && (sheetPreferenceKey === "playerIdleMinutes" || sheetPreferenceKey === "playerIdleAction")) closeSheet();
  }
  var enabledFallbacks = [];
  if (s.lyricLrclib) enabledFallbacks.push("LRCLIB");
  if (s.lyricKugou) enabledFallbacks.push("酷狗");
  if (s.lyricNetease) enabledFallbacks.push("网易云");
  $("lyric-fallback-summary").textContent = enabledFallbacks.length ? enabledFallbacks.join("、") : "未启用";
  if ($("lyric-fallback-btn")) $("lyric-fallback-btn").disabled = !!s.restoreBusy;
  if ($("summary-playback")){
    var qTxt = qualityName(s.preferredQuality || s.quality || "standard");
    $("summary-playback").textContent = s.autoResume ? (qTxt + " · 自动续播") : qTxt;
  }
  if ($("summary-display")){
    var idleMap = {gallery:"氛围画框", immersion:"沉浸歌词", screen_off:"纯黑熄屏"};
    $("summary-display").textContent = s.playerIdleEnabled
      ? ((s.playerIdleMinutes || 5) + " 分钟 · " + (idleMap[s.playerIdleAction] || "氛围画框"))
      : (s.reduceMotion ? "减少动效 · 护屏关" : "护屏已关");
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
  if ($("summary-data")){
    $("summary-data").textContent = s.developerMode ? "备份 · 诊断 · 反馈" : "备份 · 反馈";
  }
}
