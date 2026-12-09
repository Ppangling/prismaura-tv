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
    var plIcon = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 6h16M4 12h11M4 18h8M17 15v5M14.5 17.5h5"/></svg>';
    html = '<div class="feed-list">' + entry.items.map(function(item, idx){
      var index = item.index == null ? idx : Number(item.index);
      var countLabel = item.worksNum != null && item.worksNum !== "" ? (item.worksNum + " 首") : "";
      var meta = [item.artist, countLabel, item.description].filter(Boolean).join(" · ");
      return '<div class="feed-playlist">'
        + '<button type="button" class="feed-playlist-main" data-cloud-open-sheet="' + index + '">'
        + '<span class="feed-playlist-icon">' + plIcon + '</span>'
        + '<span class="feed-playlist-copy"><b>' + esc(item.title || "未命名歌单") + '</b>'
        + (meta ? '<small>' + esc(meta) + '</small>' : '') + '</span></button>'
        + '<div class="feed-playlist-acts">'
        + '<button type="button" class="accent" data-cloud-open-sheet="' + index + '">查看曲目</button>'
        + '<button type="button" data-cloud-tv-sheet="' + index + '">在' + esc(hostName(state)) + '打开</button>'
        + '</div></div>';
    }).join("") + '</div>';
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

  var sig = JSON.stringify([cloudSourceId, readySources.map(function(item){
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
      var level = item.accountInfo && item.accountInfo.level;
      return '<button type="button" class="cloud-src-pill' + (on ? ' on' : '') + '" data-cloud-source="' + esc(item.id) + '" aria-pressed="' + (on ? 'true' : 'false') + '">'
        + '<span>' + esc(item.name) + '</span>'
        + (level ? '<small>' + esc(level) + '</small>' : '') + '</button>';
    }).join("");
  } else {
    switcher.hidden = true;
    switcher.innerHTML = "";
  }

  var picks = [];
  if (active.supportsDailyRecommend){
    picks.push('<button type="button" class="cloud-pick" data-cloud-pick="dailyRecommend">'
      + '<span class="cloud-pick-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3l2.2 5.4L20 10.6l-4.4 3.8L17 20l-5-3-5 3 1.4-5.6L4 10.6l5.8-2.2Z"/></svg></span>'
      + '<span class="cloud-pick-copy"><b>每日推荐</b><small>为你挑选的今日曲目</small></span></button>');
  }
  if (active.supportsPersonalRadar){
    picks.push('<button type="button" class="cloud-pick" data-cloud-pick="personalRadar">'
      + '<span class="cloud-pick-icon"><svg viewBox="0 0 24 24" aria-hidden="true"><circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="4"/><path d="M12 12l5.5-5.5"/></svg></span>'
      + '<span class="cloud-pick-copy"><b>私人雷达</b><small>按听歌口味持续发现</small></span></button>');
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
    var group = node.closest("details.source-group");
    if (group && !group.open){
      group.open = true;
      var gid = group.getAttribute("data-source-group");
      if (gid !== null){
        sourceGroupStates[gid] = true;
        try { sessionStorage.setItem("prism-source-groups", JSON.stringify(sourceGroupStates)); } catch (e) {}
      }
    }
    node.scrollIntoView({block:"center"});
    if (openForm){
      var cfgBtn = node.querySelector('button[data-act="config"]');
      if (cfgBtn) cfgBtn.focus({preventScroll:true});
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
  var descriptions = (state && state.subscriptionDescriptions) || {};
  if (!list.length && !subscriptions.length){
    if (sourcesSignature !== "empty"){ box.innerHTML = '<p class="empty">还没有音源。用下面的「导入」添加插件或订阅地址</p>'; sourcesSignature = "empty"; }
    return;
  }
  /* Rebuilding the list while someone is typing in a config form would erase it. */
  if (openConfig) return;
  var signature = JSON.stringify([subscriptions,descriptions,list.map(function(s){
    return [s.id, s.name, s.author, s.enabled, s.version, s.canUpdate, s.pinnedVersion, s.canPinVersion, s.canRemove, s.supportsSearch, s.supportsAccountInfo, s.supportsUserPlaylists, s.supportsDailyRecommend, s.supportsPersonalRadar, s.accountFeedReady, s.accountFeedNeedsLogin, s.accountInfo, s.capabilities, s.groupId, s.groupName, s.healthStatus, s.healthLabel, (s.fields || []).length];
  })]);
  if (signature === sourcesSignature) return;
  sourcesSignature = signature;
  var focused = document.activeElement;
  var focusedSource = focused && box.contains(focused) ? focused.closest(".src") : null;
  var focusedId = focusedSource && focusedSource.getAttribute("data-id");
  var focusedAction = focusedSource && focused.getAttribute("data-act");
  var focusedFeed = focusedSource && focused.getAttribute("data-feed");
  var focusedGroup = focused && box.contains(focused) ? focused.closest("[data-source-group]") : null;
  var focusedGroupId = focusedGroup && focusedGroup.getAttribute("data-source-group");
  var focusedGroupAction = ["data-sub-search", "data-sub-update", "data-sub-remove"].find(function(name){ return focused && focused.hasAttribute(name); });
  var groups = new Map();
  subscriptions.forEach(function(url){
    var host = url; try { host = new URL(url).hostname; } catch(e) {}
    groups.set(url, {id:url,name:descriptions[url] || host,sources:[]});
  });
  list.forEach(function(source){
    var id = source.groupId || "";
    if (!groups.has(id)) groups.set(id, {id:id,name:source.groupName || "单独安装",sources:[]});
    groups.get(id).sources.push(source);
    if (source.groupName) groups.get(id).name = source.groupName;
  });
  box.innerHTML = Array.from(groups.values()).map(function(group){
    var open = Object.prototype.hasOwnProperty.call(sourceGroupStates, group.id) ? sourceGroupStates[group.id] : groups.size === 1 && list.length <= 6;
    var count = group.sources.filter(function(source){ return source.enabled; }).length;
    var searchable = group.sources.filter(function(source){ return source.enabled && source.supportsSearch; }).length;
    return '<details class="source-group" data-source-group="' + esc(group.id) + '"' + (open ? ' open' : '') + '><summary>'
      + '<span class="group-title" title="' + esc(group.name) + '">' + esc(group.name) + '</span><small>启用 ' + count + ' / ' + group.sources.length + '</small></summary>'
      + (group.id ? '<p class="group-description">' + esc(descriptions[group.id] || group.name) + '<span class="group-address">' + esc(group.id) + '</span></p>' : '')
      + (group.id ? '<div class="group-actions source-group-actions"><button data-sub-search="' + esc(group.id) + '"' + (searchable ? '' : ' disabled')
        + ' title="' + (searchable ? '使用组内 ' + searchable + ' 个已启用音源' : '组内没有已启用且支持搜索的音源') + '">使用此组搜索</button>'
        + '<button data-sub-update="' + esc(group.id) + '">更新订阅</button><button data-sub-remove="' + esc(group.id) + '">移除订阅及其音源</button></div>' : '')
      + group.sources.map(sourceMarkup).join("") + '</details>';
  }).join("");
  if (focusedId && (focusedAction || focusedFeed)){
    var row = sourceNode(focusedId), target = row && row.querySelector(focusedFeed ? '[data-feed="' + focusedFeed + '"]' : '[data-act="' + focusedAction + '"]');
    if (target && !target.disabled) target.focus({preventScroll:true});
  } else if (focusedGroupId && focusedGroupAction){
    var groupNode = Array.from(box.querySelectorAll("[data-source-group]")).find(function(node){ return node.getAttribute("data-source-group") === focusedGroupId; });
    var groupTarget = groupNode && groupNode.querySelector("[" + focusedGroupAction + "]");
    if (groupTarget) (groupTarget.disabled ? groupNode.querySelector("summary") : groupTarget).focus({preventScroll:true});
  }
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
function sourceFeedsMarkup(s){
    if (!s.enabled || (state && state.partyMode)) return "";
    var btns = [];
    if (s.supportsUserPlaylists) btns.push('<button type="button" class="src-feed-btn" data-feed="userPlaylists">我的歌单</button>');
    if (s.supportsDailyRecommend) btns.push('<button type="button" class="src-feed-btn" data-feed="dailyRecommend">每日推荐</button>');
    if (s.supportsPersonalRadar) btns.push('<button type="button" class="src-feed-btn" data-feed="personalRadar">私人雷达</button>');
    return btns.length ? '<div class="src-feeds">' + btns.join("") + "</div>" : "";
}
function healthMarkup(s){
    if (!s.enabled || !s.healthLabel || s.healthStatus !== "FAILING") return "";
    return '<div><span class="src-health-pill" data-health="FAILING">' + esc(s.healthLabel) + "</span></div>";
}
function sourceMarkup(s){
    var pinMark = s.pinnedVersion
      ? '<span class="src-pin-icon" title="已锁定当前版本" aria-label="已锁定当前版本"><svg viewBox="0 0 24 24" aria-hidden="true"><rect x="5" y="11" width="14" height="10" rx="2"/><path d="M8 11V8a4 4 0 0 1 8 0v3"/></svg></span>'
      : "";
    return '<div class="src" data-id="' + esc(s.id) + '">'
      + '<button class="switch' + (s.enabled ? " on" : "") + '" data-act="toggle" aria-pressed="' + (s.enabled ? "true" : "false")
      + '" aria-label="' + esc(s.name) + (s.enabled ? " 已启用" : " 已停用") + '"></button>'
      + '<div class="src-main"><b>' + esc(s.name) + pinMark + "</b><small>"
      + esc([s.version ? "v" + s.version : "无版本", s.author, s.enabled ? "已启用" : "已停用"].filter(Boolean).join(" · ")) + "</small>"
      + '<small>' + esc((s.capabilities || []).join(" · ")) + "</small>"
      + healthMarkup(s)
      + accountMarkup(s.accountInfo) + "</div>"
      + sourceFeedsMarkup(s)
      + '<div class="src-acts">'
      + (s.supportsAccountInfo ? '<button data-act="account">刷新账号</button>' : "")
      + '<button data-act="config">配置</button>'
      + (s.canPinVersion ? '<button data-act="pin">' + (s.pinnedVersion ? "取消锁定" : "锁定版本") + "</button>" : "")
      + '<button data-act="update"' + (s.canUpdate ? "" : " disabled") + ">更新</button>"
      + (s.canRemove ? '<button data-act="remove" class="danger">删除</button>' : "")
      + "</div></div>";
}
function sourceNode(id){
  var nodes = document.querySelectorAll(".src");
  for (var i = 0; i < nodes.length; i++) if (nodes[i].getAttribute("data-id") === id) return nodes[i];
  return null;
}
