function renderFilters(s){
  var types = s.searchTypeOptions || [];
  var enabled = (s.sources || []).filter(function(item){ return item.enabled; });
  var chosen = s.searchSources || [];
  var signature = JSON.stringify([s.searchType, types.map(function(t){ return t.id; }), chosen, enabled.map(function(i){ return i.id; })]);
  if (signature === filtersSignature) return;
  filtersSignature = signature;
  var type = types.filter(function(t){ return t.id === s.searchType; })[0] || types[0];
  $("pick-type-text").textContent = type ? type.label : "歌曲";
  $("pick-type").disabled = !types.length;
  $("pick-sources-text").textContent = chosen.length ? String(chosen.length) + " 个" : "全部";
  $("pick-sources").disabled = !enabled.length;
  $("pick-sources").classList.toggle("narrow", chosen.length > 0);
  $("sources-hint").textContent = enabled.length + " 启用 / " + (s.sources || []).length + " 个";
}

function renderSearchResults(s){
  var party = !!s.partyMode;
  var music = party || s.searchType === "music";
  var songs = music ? s.searchResults || [] : [];
  var total = s.searchResultCount || 0;
  $("search-result-count").textContent = total ? total + (music ? " 首" : " 条") : "";
  var searchError = !s.searchBusy && !total && s.searchTerm && s.searchError ? String(s.searchError) : "";
  var message = !s.searchTerm ? (party ? "输入歌名或歌手开始点歌" : "输入关键词开始搜索") : !music ? "「" + s.searchTerm + "」的结果请在" + hostName(s) + "查看" :
    s.searchBusy ? "正在搜索「" + s.searchTerm + "」…" : total ? ("「" + s.searchTerm + "」· " + (party ? "点击歌曲加入队列" : "点击歌曲播放")) :
    searchError ? ("搜索异常：" + searchError) : "没有找到歌曲，可尝试其他关键词或音源";
  if (total > songs.length && music) message += "（手机显示前 " + songs.length + " 首）";
  if ($("search-result-status").textContent !== message) $("search-result-status").textContent = message;
  var signature = JSON.stringify([party, s.searchGeneration, music, songs]);
  if (signature !== searchResultsSignature){
    var box = $("search-results"), existing = new Map();
    var oldFocus = document.activeElement, hadFocus = box.contains(oldFocus);
    Array.from(box.children).forEach(function(row){ existing.set(row.getAttribute("data-key"), row); });
    songs.forEach(function(song, index){
      var row = existing.get(song.key);
      var modeKey = party ? "party" : "normal";
      if (!row || row.getAttribute("data-mode") !== modeKey){
        if (row) row.remove();
        row = document.createElement("div");
        row.className = "search-hit";
        row.setAttribute("data-key", song.key);
        row.setAttribute("data-mode", modeKey);
        row.innerHTML = party
          ? '<button type="button" class="search-result"></button><span class="party-actions"><button type="button" class="party-act primary" data-party-queue="last">点歌</button><button type="button" class="party-act" data-party-queue="next">插播</button></span>'
          : '<button type="button" class="search-result"></button><button type="button" class="search-more-actions">⋯</button>';
      }
      var button = row.firstElementChild;
      button.classList.toggle("on", !!song.current);
      button.setAttribute("data-result-key", song.key);
      button.setAttribute("data-result-title", song.title || "");
      button.setAttribute("data-result-generation", Number(s.searchGeneration || 0));
      button.setAttribute("aria-label", (party ? "点歌：" : "播放：") + song.title + "，" + song.artist);
      if (party){
        var acts = row.querySelectorAll("[data-party-queue]");
        for (var a = 0; a < acts.length; a++){
          acts[a].setAttribute("data-result-key", song.key);
          acts[a].setAttribute("data-result-title", song.title || "");
          acts[a].setAttribute("data-result-generation", Number(s.searchGeneration || 0));
        }
      } else {
        var more = row.lastElementChild;
        more.setAttribute("data-song-actions", song.key);
        more.setAttribute("aria-label", song.title + "，更多操作");
      }
      var rowSignature = JSON.stringify([party, song, index]);
      if (row.getAttribute("data-signature") !== rowSignature){
        button.innerHTML = '<span class="result-disc" aria-hidden="true"><svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="2"/><path d="M5.5 12a6.5 6.5 0 0 1 6.5-6.5M18.5 12a6.5 6.5 0 0 1-6.5 6.5"/></svg><small>' + String(index + 1).padStart(2,'0') + '</small></span>'
          + '<span class="result-copy"><strong>' + esc(song.title) + '</strong><span class="result-artist">' + esc(song.artist || '未知歌手') + '</span>'
          + (song.album ? '<span class="result-album">' + esc(song.album) + '</span>' : '')
          + '<span class="result-meta">' + (song.current ? '<span class="result-current">' + (s.playing ? '正在播放' : '当前曲目') + '</span>' : '')
          + (song.source ? '<span class="result-source">' + esc(song.source) + '</span>' : '')
          + '<span class="result-duration">' + esc(song.duration || '') + '</span></span></span>';
        row.setAttribute("data-signature", rowSignature);
      }
      if (box.children[index] !== row) box.insertBefore(row, box.children[index] || null);
      existing.delete(song.key);
    });
    existing.forEach(function(row){ row.remove(); });
    if (hadFocus && !oldFocus.isConnected) $("search-input").focus({preventScroll:true});
    searchResultsSignature = signature;
  }
  $("search-results").querySelectorAll(".result-current").forEach(function(node){ node.textContent = s.playing ? "正在播放" : "当前曲目"; });
  $("search-retry").hidden = !music || !searchError;
  $("search-retry").disabled = !!s.searchBusy;
  $("search-more").hidden = !music || !s.searchHasMore || songs.length >= 200;
  $("search-more").disabled = !!s.searchBusy;
  $("search-more").textContent = s.searchBusy ? "正在加载…" : "加载更多";
}

function queuePartyTrack(row, key, generation, placement, title, feedbackBtn){
  if (!row || row.dataset.partyBusy === "1") return;
  row.dataset.partyBusy = "1";
  var buttons = Array.from(row.querySelectorAll("button"));
  buttons.forEach(function(b){ b.disabled = true; });
  var originalText = feedbackBtn ? feedbackBtn.textContent : "";
  send("queueSearchResult", JSON.stringify({
    key:key,
    generation:Number(generation),
    placement:placement,
    guest:partyGuestName
  }), function(){
    toast((placement === "next" ? "已插播下一首：" : "已点歌：") + title);
    if (feedbackBtn && feedbackBtn.isConnected){
      feedbackBtn.textContent = placement === "next" ? "已插播 ✓" : "已点歌 ✓";
      clearTimeout(feedbackBtn._partyTimer);
      feedbackBtn._partyTimer = setTimeout(function(){
        if (feedbackBtn.isConnected) feedbackBtn.textContent = originalText;
      }, 1200);
    }
  }).then(function(){
    delete row.dataset.partyBusy;
    buttons.forEach(function(b){ b.disabled = false; });
  });
}

/* ---- 条件「云端」标签页（同步电视端 我的 → 云端 体验） ---- */
function activeCloudSource(){
  var list = (state && !state.partyMode && state.sources) || [];
  var ready = list.filter(function(item){ return item.enabled && item.accountFeedReady; });
  if (!ready.length) return null;
  for (var i = 0; i < ready.length; i++) if (ready[i].id === cloudSourceId) return ready[i];
  return ready[0];
}
function cloudEntryFor(sourceId){
  if (!cloudPlaylists[sourceId]){
    cloudPlaylists[sourceId] = {
      loading:false, loadingMore:false, loaded:false, error:"",
      token:"", page:0, isEnd:true, items:[], lastAppend:false, lastRefresh:false, tokenAutoRefreshed:false, reqId:0
    };
  }
  return cloudPlaylists[sourceId];
}
function playlistMonogram(title){
  var clean = String(title || "").replace(/^[\s\[【(（《"'#「『]+/, "");
  if (!clean) return "♪";
  var ch = clean.charAt(0);
  var code = clean.charCodeAt(0);
  if (code >= 0xD800 && code <= 0xDBFF) return "♪";
  if ((ch >= "a" && ch <= "z") || (ch >= "A" && ch <= "Z")) return ch.toUpperCase();
  if ((ch >= "0" && ch <= "9") || code > 127) return ch;
  return "♪";
}
function feedPlaylistRowsMarkup(items, openAttr){
  var chev = '<svg class="feed-playlist-chev" viewBox="0 0 24 24" aria-hidden="true"><path d="M9 6l6 6-6 6"/></svg>';
  return '<div class="feed-playlist-list">' + items.map(function(item, idx){
    var index = item.index == null ? idx : Number(item.index);
    var title = item.title || "未命名歌单";
    var countLabel = item.worksNum != null && item.worksNum !== "" ? (item.worksNum + " 首") : "";
    var metaParts = [];
    if (countLabel) metaParts.push(countLabel);
    if (item.artist && item.artist !== countLabel) metaParts.push(item.artist);
    if (item.description && item.description !== countLabel && item.description !== item.artist) metaParts.push(item.description);
    var meta = metaParts.join(" · ");
    return '<button type="button" class="feed-playlist" ' + openAttr + '="' + index + '">'
      + '<span class="feed-playlist-mono" aria-hidden="true">' + esc(playlistMonogram(title)) + '</span>'
      + '<span class="feed-playlist-copy"><b>' + esc(title) + '</b>'
      + (meta ? '<small>' + esc(meta) + '</small>' : '') + '</span>'
      + chev + '</button>';
  }).join("") + '</div>';
}
function renderCloudPlaylists(){
  var src = activeCloudSource();
  var card = $("cloud-playlists-card");
  if (!src || !src.supportsUserPlaylists){
    card.hidden = true;
    $("cloud-refresh").disabled = false;
    $("cloud-refresh").textContent = "刷新";
    return;
  }
  card.hidden = false;
  var entry = cloudEntryFor(src.id);
  var busy = entry.loading || entry.loadingMore;
  $("cloud-playlists-count").textContent = entry.items.length ? (entry.items.length + " 个") : (entry.loading ? "加载中…" : "");
  var html = "";
  if (entry.loading && !entry.items.length){
    html = '<p class="feed-status">正在加载账号歌单…</p>';
  } else if (entry.error && !entry.items.length){
    html = '<div class="feed-error"><p>' + esc(entry.error) + '</p><button type="button" class="btn ghost" data-cloud-retry="1">重试</button></div>';
  } else if (!entry.items.length){
    html = '<p class="sheet-empty">暂无账号歌单</p>';
  } else {
    html = feedPlaylistRowsMarkup(entry.items, "data-cloud-open-sheet");
    if (entry.error){
      html += '<div class="feed-error"><p>' + esc(entry.error) + '</p><button type="button" class="btn ghost" data-cloud-retry="1">重试</button></div>';
    }
    if (!entry.isEnd){
      html += '<button type="button" class="btn ghost feed-more" data-cloud-more="1"' + (busy ? ' disabled' : '') + '>'
        + (entry.loadingMore ? '正在加载更多…' : '加载更多') + '</button>';
    }
  }
  $("cloud-playlists-body").innerHTML = html;
  $("cloud-refresh").disabled = busy;
  $("cloud-refresh").textContent = entry.loading ? "刷新中…" : "刷新";
}
function loadCloudPlaylists(sourceId, append, refresh){
  var src = activeCloudSource();
  if (!src || src.id !== sourceId || !src.supportsUserPlaylists) return;
  var entry = cloudEntryFor(sourceId);
  if (append){
    if (entry.loading || entry.loadingMore) return;
    entry.loadingMore = true;
  } else {
    entry.loading = true;
    entry.loadingMore = false;
  }
  entry.lastAppend = !!append;
  entry.lastRefresh = !!refresh;
  entry.error = "";
  renderCloudPlaylists();
  var reqId = ++cloudReqSeq;
  entry.reqId = reqId;
  var prevPage = Number(entry.page) || 0;
  var reqPayload = {id:sourceId, kind:"userPlaylists", append:!!append, refresh:!!refresh};
  if (append && entry.token) reqPayload.token = entry.token;
  postFeedAction("accountFeed", reqPayload, 35000).then(function(res){
    var cur = cloudPlaylists[sourceId];
    if (!cur || cur.reqId !== reqId) return;
    cur.loading = false;
    cur.loadingMore = false;
    cur.loaded = true;
    if (!res || !res.ok){
      var errMsg = (res && (res.message || res.error)) || "加载失败";
      if (res && res.code === "session_changed"){
        cur.items = [];
        cur.token = "";
        cur.page = 0;
        cur.isEnd = true;
      }
      if (append && res && (res.code === "cache_expired" || res.code === "token_expired")){
        cur.lastAppend = false;
        cur.lastRefresh = true;
      }
      cur.error = errMsg;
    } else {
      var nextPage = Number(res.page) || 1;
      if (append && prevPage > 0 && nextPage < prevPage){
        cur.error = "列表已过期，请刷新";
        cur.lastAppend = false;
        cur.lastRefresh = true;
      } else {
        cur.token = res.token || "";
        cur.page = nextPage;
        cur.isEnd = res.isEnd !== false;
        cur.items = Array.isArray(res.items) ? res.items : [];
        cur.error = "";
        cur.tokenAutoRefreshed = false;
      }
    }
    if (cloudSourceId === sourceId) renderCloudPlaylists();
  });
}
function ensureCloudPlaylistsLoaded(forceRefresh){
  var src = activeCloudSource();
  if (!src || !src.supportsUserPlaylists) return;
  var entry = cloudEntryFor(src.id);
  if (forceRefresh || (!entry.loaded && !entry.loading)){
    loadCloudPlaylists(src.id, false, !!forceRefresh);
  }
}
function renderCloud(s, readySources){
  if (!readySources || !readySources.length){
    cloudSourceId = "";
    cloudSignature = "";
    cloudPlaylists = {};
    return;
  }
  var active = null;
  for (var i = 0; i < readySources.length; i++){
    if (readySources[i].id === cloudSourceId){ active = readySources[i]; break; }
  }
  if (!active){
    active = readySources[0];
    cloudSourceId = active.id;
  }
  var readyIds = {};
  readySources.forEach(function(item){ readyIds[item.id] = true; });
  Object.keys(cloudPlaylists).forEach(function(id){ if (!readyIds[id]) delete cloudPlaylists[id]; });

  var sig = JSON.stringify([cloudSourceId, !!(s && s.personalRadarActive), (s && s.personalRadarSource) || "", readySources.map(function(item){
    var ai = item.accountInfo || null;
    return [item.id, item.name, item.supportsUserPlaylists, item.supportsDailyRecommend, item.supportsPersonalRadar,
      ai && ai.status, ai && ai.level, ai && ai.profile && ai.profile.nickname];
  })]);
  if (sig === cloudSignature) return;
  cloudSignature = sig;

  var info = active.accountInfo || null;
  var metaParts = [active.name];
  if (info && info.profile && info.profile.nickname) metaParts.push(info.profile.nickname);
  if (info && info.level) metaParts.push(info.level);
  $("cloud-source-meta").textContent = metaParts.join(" · ");

  var switcher = $("cloud-sources");
  if (readySources.length >= 2){
    switcher.hidden = false;
    switcher.innerHTML = readySources.map(function(item){
      var on = item.id === active.id;
      return '<button type="button" class="cloud-src-pill' + (on ? ' on' : '') + '" data-cloud-source="' + esc(item.id) + '" aria-pressed="' + (on ? 'true' : 'false') + '">'
        + '<span>' + esc(item.name) + '</span></button>';
    }).join("");
  } else {
    switcher.hidden = true;
    switcher.innerHTML = "";
  }

  var picks = [];
  var pickChev = '<svg class="cloud-pick-chev" viewBox="0 0 24 24" aria-hidden="true"><path d="M9 6l6 6-6 6"/></svg>';
  if (active.supportsDailyRecommend){
    picks.push('<button type="button" class="cloud-pick" data-cloud-pick="dailyRecommend">'
      + '<span class="cloud-pick-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3l2.2 5.4L20 10.6l-4.4 3.8L17 20l-5-3-5 3 1.4-5.6L4 10.6l5.8-2.2Z"/></svg></span>'
      + '<span class="cloud-pick-copy"><b>每日推荐</b><small>每日更新</small></span>' + pickChev + '</button>');
  }
  if (active.supportsPersonalRadar){
    var radarLive = !!(s && s.personalRadarActive && s.personalRadarSource === active.name);
    picks.push('<button type="button" class="cloud-pick' + (radarLive ? ' on' : '') + '" data-cloud-pick="personalRadar">'
      + '<span class="cloud-pick-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="4"/><path d="M12 12l5.5-5.5"/></svg></span>'
      + '<span class="cloud-pick-copy"><b>私人雷达</b><small>' + (radarLive ? '正在续播' : '口味发现') + '</small></span>' + pickChev + '</button>');
  }
  $("cloud-picks-card").hidden = !picks.length;
  $("cloud-picks").classList.toggle("single", picks.length === 1);
  $("cloud-picks").innerHTML = picks.join("");

  renderCloudPlaylists();
  if (tab === "cloud" && active.supportsUserPlaylists) ensureCloudPlaylistsLoaded(false);
}
function jumpToSourceSettings(sourceId, openForm){
  tabChosen = true;
  showTab("sources");
  try { history.replaceState(null, "", "#sources"); } catch (e) {}
  sourcesOpen = true;
  try { sessionStorage.setItem("prism-sources-open", "1"); } catch (e) {}
  applySourcesFold();
  requestAnimationFrame(function(){
    var node = sourceId ? sourceNode(sourceId) : $("sources").querySelector(".src");
    if (!node) return;
    node.scrollIntoView({block:"center"});
    if (openForm){
      var targetSource = null;
      ((state && state.sources) || []).forEach(function(entry){ if (entry.id === (sourceId || node.getAttribute("data-id"))) targetSource = entry; });
      if (targetSource) openSourceConfig(targetSource);
    }
  });
}

function applySourcesFold(){
  var box = $("sources");
  var show = sourcesOpen || !box.querySelector(".src");
  box.hidden = !show;
  $("sources-fold").setAttribute("aria-expanded", show ? "true" : "false");
}
function renderSources(list){
  var box = $("sources");
  list = list || [];
  var subscriptions = (state && state.subscriptions) || [];
  var subsBtn = $("sources-subs-btn");
  if (subsBtn){
    subsBtn.hidden = !subscriptions.length;
    subsBtn.textContent = "订阅管理（" + subscriptions.length + "）";
  }
  var importFold = $("import-fold");
  if (!list.length){
    if (importFold && !importFold.dataset.userToggled) importFold.open = true;
    if (sourcesSignature !== "empty"){ box.innerHTML = '<p class="empty">还没有音源，展开下方「导入插件或订阅」添加吧</p>'; sourcesSignature = "empty"; }
    return;
  }
  /* Rebuilding the list while someone is typing in a config form or dragging would break interaction. */
  if (openConfig || sourceDragging) return;
  var signature = JSON.stringify(list.map(function(s){
    return [s.id, s.name, s.author, s.enabled, s.version, s.canUpdate, s.pinnedVersion, s.canPinVersion, s.canRemove, s.supportsSearch, s.supportsAccountInfo, s.supportsUserPlaylists, s.supportsDailyRecommend, s.supportsPersonalRadar, s.accountFeedReady, s.accountFeedNeedsLogin, s.accountInfo, s.capabilities, s.healthStatus, s.healthLabel, (s.fields || []).length];
  }));
  if (signature === sourcesSignature) return;
  sourcesSignature = signature;
  var focused = document.activeElement;
  var focusedSource = focused && box.contains(focused) ? focused.closest(".src") : null;
  var focusedId = focusedSource && focusedSource.getAttribute("data-id");
  var focusedAction = focusedSource && focused.getAttribute("data-act");
  var canReorder = list.length > 1;
  var main = document.querySelector(".main");
  var keepScroll = (tab === "sources" && main) ? main.scrollTop : null;
  var hintHtml = canReorder ? '<p class="src-order-hint">拖动左侧手柄调整顺序，首页、云端、搜索及自动换源将同步生效</p>' : '';
  box.innerHTML = hintHtml + '<div class="src-flat">' + list.map(function(s){ return sourceMarkup(s, canReorder); }).join("") + '</div>';
  if (focusedId && focusedAction){
    var row = sourceNode(focusedId), target = row && row.querySelector('[data-act="' + focusedAction + '"]');
    if (target && !target.disabled) target.focus({preventScroll:true});
  }
  if (keepScroll !== null && main) main.scrollTop = keepScroll;
}
function accountMarkup(info){
    if (!info) return "";
    var profile = info.profile || {};
    var label = info.statusLabel || info.shortLabel || "状态未知";
    var who = profile.nickname ? (profile.nickname + " · " + label) : label;
    var parts = ['<span class="src-account-pill" data-status="' + esc(info.status || "unknown") + '">' + esc(who) + "</span>"];
    if (info.level) parts.push('<span class="src-account-level">' + esc(info.level) + "</span>");
    (info.entitlements || []).slice(0, 3).forEach(function(item){
      if (!item || !item.name) return;
      var entText = item.name + (item.statusLabel ? " · " + item.statusLabel : "");
      parts.push('<span class="src-account-ent">' + esc(entText) + "</span>");
    });
    if (info.checkedAtLabel) parts.push("<span>" + esc(info.checkedAtLabel) + "</span>");
    return '<div class="src-account">' + parts.join("") + "</div>";
}
function healthMarkup(s){
    if (!s.enabled || !s.healthLabel || s.healthStatus !== "FAILING") return "";
    return '<div><span class="src-health-pill" data-health="FAILING">' + esc(s.healthLabel) + "</span></div>";
}
function compactAccountBadge(info){
    if (!info || !info.status) return "";
    if (info.status !== "authenticated" && info.status !== "expired") return "";
    var label = info.status === "authenticated"
      ? ((info.profile && info.profile.nickname) || info.statusLabel || "已登录")
      : (info.statusLabel || "登录已过期");
    return '<span class="src-badge" data-status="' + esc(info.status) + '">' + esc(label) + '</span>';
}
function sourceMarkup(s, canReorder){
    var pinMark = s.pinnedVersion
      ? '<span class="src-pin-icon" title="已锁定当前版本" aria-label="已锁定当前版本"><svg viewBox="0 0 24 24" aria-hidden="true"><rect x="5" y="11" width="14" height="10" rx="2"/><path d="M8 11V8a4 4 0 0 1 8 0v3"/></svg></span>'
      : "";
    var failBadge = (s.enabled && s.healthStatus === "FAILING" && s.healthLabel)
      ? '<span class="src-badge" data-health="FAILING">' + esc(s.healthLabel) + '</span>'
      : "";
    var accBadge = s.enabled ? compactAccountBadge(s.accountInfo) : "";
    var metaLine = [s.version ? "v" + s.version : "", s.author].filter(Boolean).join(" · ") || "音源插件";
    var dragHandle = canReorder
      ? '<span class="src-drag" data-drag-handle="1" aria-label="拖动调整顺序"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 7h14M5 12h14M5 17h14"/></svg></span>'
      : "";
    return '<div class="src' + (canReorder ? " has-drag" : "") + (s.enabled ? "" : " off") + '" data-id="' + esc(s.id) + '">'
      + dragHandle
      + '<button type="button" class="src-info" data-act="menu" aria-label="管理音源：' + esc(s.name) + '">'
      + '<span class="src-title-row"><b>' + esc(s.name) + '</b>' + pinMark + failBadge + accBadge + '</span>'
      + '<small>' + esc(metaLine) + '</small>'
      + '</button>'
      + '<button type="button" class="src-more" data-act="menu" aria-label="' + esc(s.name) + ' 更多操作">⋯</button>'
      + '<button type="button" class="switch' + (s.enabled ? " on" : "") + '" data-act="toggle" aria-pressed="' + (s.enabled ? "true" : "false")
      + '" aria-label="' + esc(s.name) + (s.enabled ? " 已启用" : " 已停用") + '"></button>'
      + '</div>';
}
function sourceNode(id){
  var nodes = document.querySelectorAll(".src");
  for (var i = 0; i < nodes.length; i++) if (nodes[i].getAttribute("data-id") === id) return nodes[i];
  return null;
}
