function preferenceChoices(key, s){
  if (key === "mode") return [{id:"sequential",label:"顺序播放"},{id:"repeat_all",label:"列表循环"},{id:"repeat_one",label:"单曲循环"},{id:"shuffle",label:"随机播放"}];
  if (key === "preferredQuality" || key === "quality") return Array.from(new Set(["low","standard","high","super"].concat(preferenceValue("preferredQuality", s) || []))).map(function(id){ return {id:id,label:qualityName(id)}; });
  if (key === "pluginWorkerLimit") return ["0","1","2","3","4"].map(function(id){ return {id:id,label:id === "0" ? "自动" : id + " 个音源"}; });
  if (key === "lyricFontLevel") return ["小","标准","大","特大"].map(function(id){ return {id:id,label:id}; });
  if (key === "playerIdleMinutes") return [{id:"3",label:"3 分钟"},{id:"5",label:"5 分钟"},{id:"10",label:"10 分钟"}];
  if (key === "playerIdleAction") return [{id:"gallery",label:"氛围画框"},{id:"immersion",label:"沉浸歌词"},{id:"screen_off",label:"纯黑熄屏"}];
  var capability = key === "recommendationSource" ? "supportsRecommendations" : key === "chartSource" ? "supportsCharts" : null;
  return capability ? (s.sources || []).filter(function(source){ return source.enabled && source[capability]; }).map(function(source){ return {id:source.id,label:source.name}; }) : [];
}
function showPreference(key){
  if (!state) return;
  var control = document.querySelector('.setting-choice[data-preference="' + key + '"]');
  if (!control || control.disabled) return;
  sheetPreferenceKey = key;
  var choices = preferenceChoices(key, state), current = String(preferenceValue(key, state));
  sheetPreferenceSignature = JSON.stringify([current, choices, !!state.restoreBusy]);
  openSheet(control.querySelector("b").textContent, choices.map(function(choice){
    var on = choice.id === current;
    return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-setting-choice="' + esc(choice.id) + '" aria-pressed="' + on + '"><span>' + esc(choice.label) + '</span>' + (on ? tick : '') + '</button>';
  }).join(""), "preference");
}
function lyricFallbackChoices(s){
  return [
    {key:"lyricLrclib", label:"LRCLIB", desc:"开放词库，部分歌曲支持逐词高亮", on:!!(s && s.lyricLrclib)},
    {key:"lyricKugou", label:"酷狗", desc:"可查找中文歌曲的逐行歌词", on:!!(s && s.lyricKugou)},
    {key:"lyricNetease", label:"网易云", desc:"部分歌曲提供逐字歌词和翻译", on:!!(s && s.lyricNetease)}
  ];
}
function showLyricFallbacks(){
  if (!state) return;
  var items = lyricFallbackChoices(state);
  sheetLyricFallbackSignature = JSON.stringify([items.map(function(i){ return i.on; }), !!state.restoreBusy]);
  var body = '<p class="meta">缺少歌词时按需自动兜底查找；全部关闭则仅使用音源插件。</p>' + items.map(function(item){
    var busy = !!state.restoreBusy || pendingPreferences.has(item.key);
    return '<button type="button" class="sheet-option' + (item.on ? ' on' : '') + '" data-lyric-fallback-key="' + esc(item.key) + '" aria-pressed="' + item.on + '"' + (busy ? ' disabled' : '') + '>'
      + '<span>' + esc(item.label) + '<small>' + esc(item.desc) + '</small></span>' + (item.on ? tick : '') + '</button>';
  }).join("");
  openSheet("补充词库 · 可多选", body, "lyricFallbacks");
}
function showHomeShelves(){
  if (!state) return;
  var shelves = state.homeShelves || [];
  sheetHomeShelvesSignature = JSON.stringify([shelves.map(function(i){ return [i.id, i.name, !!i.visible]; }), !!state.restoreBusy]);
  var body = '<p class="meta">取消勾选即从' + esc(hostName(state)) + '首页隐藏，不删除收藏或歌单。</p>' + shelves.map(function(shelf){
    var on = !!shelf.visible;
    var busy = !!state.restoreBusy || pendingPreferences.has("shelf:" + shelf.id);
    return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-shelf-opt="' + esc(shelf.id) + '" aria-pressed="' + on + '"' + (busy ? ' disabled' : '') + '>'
      + '<span>' + esc(shelf.name) + '</span>' + (on ? tick : '') + '</button>';
  }).join("");
  openSheet("首页栏目 · 可多选", body, "homeShelves");
}
function sourceDetailSignatureOf(s){
  return s ? JSON.stringify([s.id, s.name, s.author, s.version, s.enabled, s.canUpdate, s.pinnedVersion, s.canPinVersion, s.canRemove, s.platformOverride, s.platformLabel, s.supportsAccountInfo, s.supportsUserPlaylists, s.supportsDailyRecommend, s.supportsPersonalRadar, s.healthStatus, s.healthLabel, s.accountInfo, s.capabilities, (s.fields || []).length]) : "";
}
function showSourceDetail(id){
  if (!state) return;
  var source = ((state.sources || []).filter(function(item){ return item.id === id; }))[0];
  if (!source){ closeSheet(); return; }
  sheetSourceDetailId = source.id;
  sheetSourceDetailSignature = sourceDetailSignatureOf(source);
  var infoParts = [source.version ? "v" + source.version : "无版本", source.author, source.enabled ? "已启用" : "已停用"].filter(Boolean);
  var caps = (source.capabilities || []).join(" · ");
  var html = '<div class="src-sheet-meta">'
    + '<p class="src-sheet-line">' + esc(infoParts.join(" · ")) + '</p>'
    + (caps ? '<p class="src-sheet-caps">' + esc(caps) + '</p>' : '')
    + healthMarkup(source)
    + accountMarkup(source.accountInfo)
    + '</div>';
  if (source.enabled && !state.partyMode){
    var feedBtns = [];
    if (source.supportsUserPlaylists) feedBtns.push('<button type="button" class="src-feed-btn" data-src-sheet-feed="userPlaylists">我的歌单</button>');
    if (source.supportsDailyRecommend) feedBtns.push('<button type="button" class="src-feed-btn" data-src-sheet-feed="dailyRecommend">每日推荐</button>');
    if (source.supportsPersonalRadar) feedBtns.push('<button type="button" class="src-feed-btn" data-src-sheet-feed="personalRadar">私人雷达</button>');
    if (feedBtns.length) html += '<div class="src-sheet-feeds">' + feedBtns.join("") + '</div>';
  }
  var allSources = state.sources || [];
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
  html += '<button type="button" class="sheet-option" data-src-sheet-act="config"><span>配置音源<small>' + (hasFields ? '编辑 Cookie、密钥或自定义参数' : '查看音源配置项') + '</small></span></button>';
  if (source.supportsAccountInfo){
    html += '<button type="button" class="sheet-option" data-src-sheet-act="account"><span>刷新账号状态<small>重新读取登录状态与会员信息</small></span></button>';
  }
  html += '<button type="button" class="sheet-option" data-src-sheet-act="platform"><span>平台归属<small>当前：' + esc(source.platformLabel || "自动识别") + '</small></span></button>';
  if (source.canPinVersion){
    html += '<button type="button" class="sheet-option' + (source.pinnedVersion ? ' on' : '') + '" data-src-sheet-act="pin"><span>'
      + (source.pinnedVersion ? '取消锁定' : '锁定版本')
      + '<small>' + (source.pinnedVersion ? '已锁定当前版本，更新全部订阅与自动更新会跳过此音源' : '锁定后自动更新与批量更新将跳过此音源') + '</small></span>'
      + (source.pinnedVersion ? tick : '') + '</button>';
  }
  html += '<button type="button" class="sheet-option" data-src-sheet-act="update"' + (source.canUpdate ? '' : ' disabled') + '><span>更新插件<small>'
    + (source.canUpdate ? '检查并安装此音源的新版本' : '此音源未提供更新地址') + '</small></span></button>';
  html += '<button type="button" class="sheet-option" data-src-sheet-act="reset"><span>重置配置<small>清除该音源保存的参数、本机登录信息与流缓存</small></span></button>';
  if (source.canRemove){
    html += '<button type="button" class="sheet-option danger" data-src-sheet-act="remove"><span>删除音源<small>移除后不会删除已收藏歌曲与歌单</small></span></button>';
  }
  html += '</div>';
  openSheet(source.name, html, "sourceDetail");
}
function showSourcePlatformSheet(id){
  if (!state) return;
  var source = ((state.sources || []).filter(function(item){ return item.id === id; }))[0];
  if (!source){ closeSheet(); return; }
  sheetSourceDetailId = source.id;
  var current = source.platformOverride || "";
  var choices = state.platformChoices || [{id:"", label:"自动识别"}];
  var html = '<p class="meta">覆盖音源自动识别的平台图标与歌单链接匹配归属。</p>'
    + choices.map(function(choice){
      var on = String(choice.id || "") === current;
      return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-src-platform-opt="' + esc(choice.id || "") + '" aria-pressed="' + on + '">'
        + '<span>' + esc(choice.label || "自动识别") + '</span>' + (on ? tick : '') + '</button>';
    }).join("");
  openSheet(source.name + " · 平台归属", html, "sourcePlatform");
}
function showSheetImportSource(){
  if (!state) return;
  var list = importCapableSources(state);
  sheetImportSourceSignature = JSON.stringify([sheetImportSourceId, list.map(function(i){ return [i.id, i.name]; })]);
  var autoOn = !sheetImportSourceId;
  var html = '<p class="meta">选择指定音源后，导入失败时仅会尝试同平台其他音源，不再试无关平台。</p>'
    + '<button type="button" class="sheet-option' + (autoOn ? ' on' : '') + '" data-sheet-import-source="" aria-pressed="' + autoOn + '">'
    + '<span>自动匹配<small>按分享链接自动识别平台并匹配对应音源</small></span>' + (autoOn ? tick : '') + '</button>'
    + list.map(function(item){
      var on = item.id === sheetImportSourceId;
      return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-sheet-import-source="' + esc(item.id) + '" aria-pressed="' + on + '">'
        + '<span>' + esc(item.name) + '</span>' + (on ? tick : '') + '</button>';
    }).join("");
  openSheet("选择导入音源", html, "sheetImportSource");
}
function showSubscriptionsSheet(){
  if (!state) return;
  var subs = state.subscriptions || [];
  var descs = state.subscriptionDescriptions || {};
  sheetSubscriptionsSignature = JSON.stringify([subs, descs]);
  if (!subs.length){
    openSheet("订阅源管理", '<p class="sheet-empty">还没有保存的订阅源，可在「导入插件或订阅」中添加。</p>', "subscriptions");
    return;
  }
  var html = '<p class="meta">移除订阅仅删除订阅地址，已安装的音源、歌单和收藏都会保留。</p>' + subs.map(function(url){
    var host = url;
    try { host = new URL(url).hostname; } catch (e) {}
    var label = descs[url] || host;
    return '<div class="sub-sheet-row">'
      + '<div class="sub-sheet-copy"><b title="' + esc(label) + '">' + esc(label) + '</b><small title="' + esc(url) + '">' + esc(url) + '</small></div>'
      + '<div class="sub-sheet-acts">'
      + '<button type="button" data-sub-sheet-sync="' + esc(url) + '">同步</button>'
      + '<button type="button" class="danger" data-sub-sheet-remove="' + esc(url) + '">移除</button>'
      + '</div></div>';
  }).join("");
  openSheet("订阅源管理", html, "subscriptions");
}

/* ---- 选项抽屉：音质 / 播放列表 / 播放模式 / 类型 / 音源 ---- */
function openOverlayHistory(){
  if (overlayHistoryId !== null) return;
  var id = ++overlaySequence;
  try { history.pushState({prismOverlay:id}, ""); overlayHistoryId = id; } catch (e) {}
}
function closeOverlayHistory(){
  var id = overlayHistoryId;
  overlayHistoryId = null;
  if (id !== null && history.state && history.state.prismOverlay === id){
    overlayBackPending = true;
    history.back();
  }
}

function mainScrollBox(){
  return document.querySelector(".main");
}
function restoreMainScroll(y){
  if (y === null || y === undefined) return;
  var main = mainScrollBox();
  if (main) main.scrollTop = y;
}
function resolveOverlayReturnFocus(){
  var active = document.activeElement;
  if (active && active !== document.body && active !== document.documentElement) return active;
  if (lastShellTrigger && lastShellTrigger.isConnected && lastShellTrigger !== document.body && lastShellTrigger !== document.documentElement) {
    return lastShellTrigger;
  }
  return null;
}
function safeReturnFocus(target, savedScroll){
  restoreMainScroll(savedScroll);
  if (target && target.isConnected && !target.disabled && target !== document.body && target !== document.documentElement){
    try { target.focus({preventScroll:true}); } catch (e) {}
  }
  restoreMainScroll(savedScroll);
  requestAnimationFrame(function(){
    if (!sheetOpen && $("plugin-replacement").hidden) restoreMainScroll(savedScroll);
  });
}

function openSheet(title, html, kind){
  if (overlayBackPending){ pendingOverlayOpen = function(){ openSheet(title, html, kind); }; return; }
  var wasOpen = sheetOpen;
  var focusIndex = Array.from($("sheet").querySelectorAll("button")).indexOf(document.activeElement);
  if (!wasOpen) {
    var main = mainScrollBox();
    sheetSavedMainScroll = main ? main.scrollTop : 0;
    sheetReturnFocus = resolveOverlayReturnFocus();
    openOverlayHistory();
  }
  var scrollTop = wasOpen && sheetKind === kind ? $("sheet-body").scrollTop : 0;
  sheetKind = kind || "";
  $("sheet-title").textContent = title;
  $("sheet-body").innerHTML = html || '<p class="sheet-empty">没有可显示的内容</p>';
  var sheet = $("sheet");
  sheet.hidden = false;
  sheetOpen = true;
  document.querySelector(".shell").setAttribute("inert", "");
  document.querySelector(".shell").setAttribute("aria-hidden", "true");
  requestAnimationFrame(function(){
    if (!sheetOpen) return;
    sheet.classList.add("on");
    $("sheet-body").scrollTop = scrollTop;
    var target = wasOpen && focusIndex >= 0 ? sheet.querySelectorAll("button")[focusIndex] : $("sheet-body").querySelector(".on") || $("sheet-body").querySelector("button:not(:disabled)");
    (target || $("sheet-close")).focus({preventScroll:true});
  });
}
function closeSheet(fromHistory){
  var sheet = $("sheet");
  var wasOpen = sheetOpen;
  var savedScroll = sheetSavedMainScroll;
  sheetSavedMainScroll = null;
  sheetOpen = false;
  sheetKind = "";
  sheetSourceDetailId = null;
  accountFeed = null;
  accountFeedReqId++;
  sheet.classList.remove("on");
  sheet.classList.remove("wide");
  if ($("plugin-replacement").hidden){
    document.querySelector(".shell").removeAttribute("inert");
    document.querySelector(".shell").removeAttribute("aria-hidden");
    if (wasOpen && fromHistory !== true){
      pendingPopScroll = savedScroll;
      closeOverlayHistory();
    }
  }
  if (wasOpen && $("plugin-replacement").hidden){
    var target = sheetReturnFocus && sheetReturnFocus.isConnected && !sheetReturnFocus.disabled ? sheetReturnFocus : null;
    safeReturnFocus(target, savedScroll);
  }
  sheetReturnFocus = null;
  setTimeout(function(){ if (!sheetOpen) sheet.hidden = true; }, 180);
}
function qualityChoices(){
  var list = state && state.qualities;
  return (list && list.length) ? list : ["low", "standard", "high", "super"].map(function(id){
    return {id:id, label:qualityName(id)};
  });
}
function showQuality(){
  var current = (state && state.quality) || "standard";
  var information = '<p class="meta">音源标称档位' + (state && state.streamFormat ? ' · 输入：' + esc(state.streamFormat) : ' · 实际格式待解析') + '</p>';
  openSheet("音源档位", information + qualityChoices().map(function(item){
    var on = item.id === current;
    return '<button class="sheet-option' + (on ? " on" : "") + '" data-quality="' + esc(item.id) + '">'
      + "<span>" + esc(item.label || qualityName(item.id)) + "</span>" + (on ? tick : "") + "</button>";
  }).join(""), "quality");
}
function showMode(){
  var current = (state && state.mode) || "sequential";
  openSheet("播放模式", Object.keys(modeShort).map(function(name){
    var on = name === current;
    return '<button class="sheet-option' + (on ? " on" : "") + '" data-mode="' + esc(name) + '">'
      + "<span>" + esc(modeShort[name]) + "</span>" + (on ? tick : "") + "</button>";
  }).join(""), "mode");
}
function queueSignatureOf(s){
  return s ? JSON.stringify([s.queueIndex, s.queueSongs, !!s.personalRadarActive, s.personalRadarSource || "", !!s.personalRadarLoading, !!s.radioActive]) : "";
}
function showQueue(){
  var songs = (state && state.queueSongs) || [];
  sheetQueueSignature = queueSignatureOf(state);
  if (!songs.length){ openSheet("播放列表", '<p class="sheet-empty">当前没有播放列表</p>', "queue"); return; }
  var current = (state.queueIndex || 1) - 1;
  var start = Number(songs[0].position == null ? songs[0].index : songs[0].position) || 0;
  var last = songs[songs.length - 1], end = Number(last.position == null ? last.index : last.position) + 1;
  var radarActive = !!(state && state.personalRadarActive);
  var radioActive = !radarActive && !!(state && state.radioActive);
  var radioIcon = '<svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="2.2"/><path d="M8.5 15.5a5 5 0 0 1 0-7M15.5 8.5a5 5 0 0 1 0 7M5.6 18.4a9 9 0 0 1 0-12.8M18.4 5.6a9 9 0 0 1 0 12.8"/></svg>';
  var html = "";
  if (radarActive){
    html += '<div class="queue-endless-head"><span class="queue-endless-pill">' + radioIcon
      + esc(state.personalRadarLoading ? "私人雷达 · 续曲中…" : "私人雷达 · 无限续播") + '</span></div>';
  } else if (radioActive){
    html += '<div class="queue-endless-head"><span class="queue-endless-pill">' + radioIcon + '极光电台 · 无限续播</span></div>';
  }
  html += songs.map(function(song){
    var index = Number(song.index) || 0;
    var position = song.position == null ? index : Number(song.position);
    return '<div class="queue-row">'
      + '<button class="sheet-option' + (position === current ? " on" : "") + '" data-queue="' + index + '" data-queue-key="' + esc(song.key || "") + '" data-queue-entry="' + esc(song.entryId || "") + '">'
      + '<span>' + esc(song.title || "未知歌曲") + '<small>' + esc(song.artist || "") + '</small></span>'
      + '<span class="sheet-index">' + (position + 1) + '</span></button>'
      + '<button type="button" class="queue-del" data-queue-remove="' + index + '" data-queue-key="' + esc(song.key || "") + '" data-queue-entry="' + esc(song.entryId || "") + '" data-queue-title="' + esc(song.title || "歌曲") + '" aria-label="移出' + esc(song.title || "歌曲") + '">移出</button>'
      + '</div>';
  }).join("");
  if (radarActive){
    var radarSource = state.personalRadarSource ? (" · " + esc(state.personalRadarSource)) : "";
    html += '<p class="queue-endless-foot">'
      + (state.personalRadarLoading ? "私人雷达正在续曲…" : ("播至队尾自动续播" + radarSource)) + '</p>';
  } else if (radioActive){
    html += '<p class="queue-endless-foot">临近队尾自动续曲</p>';
  }
  html += '<div class="group-actions">'
    + (start > 0 ? '<button data-queue-page="' + Math.max(0, start - 200) + '">上一页</button>' : '')
    + '<button data-queue-page="-1">定位当前</button>'
    + (end < state.queueSize ? '<button data-queue-page="' + end + '">下一页</button>' : '') + '</div>';
  openSheet('播放列表 · ' + (start + 1) + '–' + end + ' / ' + state.queueSize, html, "queue");
  requestAnimationFrame(function(){ var active = $("sheet-body").querySelector(".on"); if (active) active.scrollIntoView({block:"center"}); });
}
function showSongActions(key){
  var song = ((state && state.searchResults) || []).filter(function(item){ return item.key === key; })[0];
  if (!song) return;
  searchActionTarget = {key:key, generation:state.searchGeneration};
  openSheet(song.title, '<p class="sheet-empty">' + esc([song.artist,song.album,song.source].filter(Boolean).join(' · ')) + '</p>'
    + '<button class="sheet-option" data-song-action="next">下一首播放</button>'
    + '<button class="sheet-option" data-song-action="last">添加到播放队列</button>', "songActions");
}
function showTypes(){
  var types = (state && state.searchTypeOptions) || [];
  var current = state && state.searchType;
  openSheet("搜索类型", types.map(function(t){
    var on = t.id === current;
    return '<button class="sheet-option' + (on ? " on" : "") + '" data-search-type="' + esc(t.id) + '">'
      + "<span>" + esc(t.label) + "</span>" + (on ? tick : "") + "</button>";
  }).join(""), "types");
}
/* 音源范围是多选：点一个就切换一个，抽屉不关，收起时才看到结果。 */
function showSources(){
  var chosen = (state && state.searchSources) || [];
  var enabled = ((state && state.sources) || []).filter(function(item){ return item.enabled && item.supportsSearch !== false; });
  sheetSourcesSignature = JSON.stringify(chosen);
  var all = '<button class="sheet-option' + (chosen.length ? "" : " on") + '" data-search-source="">'
    + "<span>全部音源</span>" + (chosen.length ? "" : tick) + "</button>";
  openSheet("搜索音源 · 可多选", all + enabled.map(function(item){
    var on = chosen.indexOf(item.id) >= 0;
    return '<button class="sheet-option' + (on ? " on" : "") + '" data-search-source="' + esc(item.id) + '">'
      + "<span>" + esc(item.name) + "</span>" + (on ? tick : "") + "</button>";
  }).join("") + '<p class="sheet-empty">不选任何音源即全部一起搜</p>', "sources");
}
function syncSheet(){
  if (sheetOpen && sheetKind === "accountFeed" && accountFeed){
    var src = ((state && state.sources) || []).filter(function(item){ return item.id === accountFeed.pluginId; })[0];
    var supported = src && src.enabled && (
      (accountFeed.kind === "userPlaylists" && src.supportsUserPlaylists) ||
      (accountFeed.kind === "dailyRecommend" && src.supportsDailyRecommend) ||
      (accountFeed.kind === "personalRadar" && src.supportsPersonalRadar)
    );
    if (!supported){ closeSheet(); toast("音源已停用或移除"); return; }
  }
  if (sheetOpen && sheetKind === "preference" && !pendingPreferences.has(sheetPreferenceKey)){
    var signature = JSON.stringify([String(preferenceValue(sheetPreferenceKey, state)), preferenceChoices(sheetPreferenceKey, state), !!state.restoreBusy]);
    if (signature !== sheetPreferenceSignature) {
      var control = document.querySelector('.setting-choice[data-preference="' + sheetPreferenceKey + '"]');
      if (!control || control.disabled) closeSheet(); else showPreference(sheetPreferenceKey);
    }
  }
  if (sheetOpen && sheetKind === "lyricFallbacks"){
    var fbSig = JSON.stringify([lyricFallbackChoices(state).map(function(i){ return i.on; }), !!state.restoreBusy]);
    if (fbSig !== sheetLyricFallbackSignature) showLyricFallbacks();
  }
  if (sheetOpen && sheetKind === "homeShelves"){
    var hsSig = JSON.stringify([(state.homeShelves || []).map(function(i){ return [i.id, i.name, !!i.visible]; }), !!state.restoreBusy]);
    if (hsSig !== sheetHomeShelvesSignature) showHomeShelves();
  }
  if (sheetOpen && sheetKind === "sourceDetail" && sheetSourceDetailId){
    var detailSrc = ((state && state.sources) || []).filter(function(item){ return item.id === sheetSourceDetailId; })[0];
    if (!detailSrc){ closeSheet(); return; }
    var detailSig = sourceDetailSignatureOf(detailSrc);
    if (detailSig !== sheetSourceDetailSignature) showSourceDetail(detailSrc.id);
  }
  if (sheetOpen && sheetKind === "sheetImportSource"){
    var impList = importCapableSources(state);
    if (!impList.length){ closeSheet(); return; }
    var impSig = JSON.stringify([sheetImportSourceId, impList.map(function(i){ return [i.id, i.name]; })]);
    if (impSig !== sheetImportSourceSignature) showSheetImportSource();
  }
  if (sheetOpen && sheetKind === "subscriptions"){
    var subSig = JSON.stringify([state.subscriptions || [], state.subscriptionDescriptions || {}]);
    if (subSig !== sheetSubscriptionsSignature) showSubscriptionsSheet();
  }
  if (sheetOpen && sheetKind === "queue"){
    var signature = queueSignatureOf(state);
    if (signature !== sheetQueueSignature){ sheetQueueSignature = signature; showQueue(); }
  }
  if (!sheetOpen || sheetKind !== "sources") return;
  if (JSON.stringify((state && state.searchSources) || []) !== sheetSourcesSignature) showSources();
}

function renderPluginReplacement(s){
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
      select.value = (allowed[0] || candidates[0] || {}).id || "";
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
      if (overlayBackPending){ pendingOverlayOpen = function(){ if (state) renderPluginReplacement(state); }; return; }
      var main = mainScrollBox();
      replacementReturnFocus = resolveOverlayReturnFocus();
      replacementScrollY = main ? main.scrollTop : 0;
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
    var savedRepScroll = replacementScrollY;
    replacementScrollY = null;
    if (applyAllInput) applyAllInput.checked = false;
    if (applyAllWrap) applyAllWrap.hidden = true;
    modal.hidden = true;
    document.querySelector(".shell").removeAttribute("inert");
    pendingPopScroll = savedRepScroll;
    closeOverlayHistory();
    modal.removeAttribute("data-request-id");
    document.querySelector(".shell").removeAttribute("aria-hidden");
    document.documentElement.classList.remove("replacement-open");
    var returnFocus = replacementReturnFocus;
    replacementReturnFocus = null;
    var repTarget = returnFocus && returnFocus.isConnected && !returnFocus.disabled && returnFocus !== document.body
      ? returnFocus : $("plugin-file-pick");
    safeReturnFocus(repTarget, savedRepScroll);
  }
  $("plugin-file-pick").disabled = !!s.importBusy || !!replacement;
  $("import-form").querySelector("button").disabled = !!s.importBusy || !!replacement;
}

function submitPluginReplacement(action, forceSingle){
  if (!state || !state.pluginReplacement || state.importBusy) return;
  var rep = state.pluginReplacement;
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

function focusPluginReplacement(){
  var modal = $("plugin-replacement");
  var btn = modal.querySelector("button:not([disabled]):not([hidden])") || modal.querySelector('[role="dialog"]');
  if (btn) btn.focus({preventScroll:true});
}

function openSourceConfig(source){
  var node = sourceNode(source.id);
  if (!node) return;
  var existing = node.nextElementSibling && node.nextElementSibling.classList.contains("src-form") ? node.nextElementSibling : null;
  if (existing){
    existing.remove();
    openConfig = null;
    sourcesSignature = "";
    render(state, true);
    return;
  }
  $("sources").querySelectorAll(".src-form").forEach(function(item){ item.remove(); });
  openConfig = source.id;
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
  cancel.addEventListener("click", function(){ dismissFeedback(feedback); openConfig = null; sourcesSignature = ""; form.remove(); render(state, true); });
  row.appendChild(save);
  row.appendChild(cancel);
  form.appendChild(row);
  var feedback = document.createElement("div"); feedback.className = "operation-result"; feedback.hidden = true;
  feedback.setAttribute("role", "status"); feedback.setAttribute("aria-live", "polite"); form.appendChild(feedback);
  form.addEventListener("input", function(){ dismissFeedback(feedback); });
  form.addEventListener("submit", function(event){
    event.preventDefault();
    var values = {}, clearKeys = [];
    (source.fields || []).forEach(function(field){
      var input = form.elements[field.key];
      if (input){
        values[field.key] = input.value;
        if (field.secret && input.dataset.clearSecret === "1" && !input.value) clearKeys.push(field.key);
      }
    });
    submitAction(form, "sourceConfig", JSON.stringify({id:source.id, values:values, clearKeys:clearKeys}), feedback, function(){
      delete cloudPlaylists[source.id];
      cloudSignature = "";
      openConfig = null; sourcesSignature = ""; form.remove(); render(state, true);
    });
  });
  node.after(form);
  var first = form.querySelector("input");
  if (first) first.focus();
}
function removeSource(source){
  submitAction(null, "sourceRemove", source.id, $("sources-result"), function(){
    var node = sourceNode(source.id), form = node && node.nextElementSibling;
    if (form && form.classList.contains("src-form")) form.remove();
    openConfig = null; sourcesSignature = ""; poll();
  });
}
