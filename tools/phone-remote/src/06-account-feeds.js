/* ---- 账号内容浏览（我的歌单 / 每日推荐 / 私人雷达） ---- */
function feedTitleFor(kind){
  if (kind === "userPlaylists") return "我的歌单";
  if (kind === "dailyRecommend") return "每日推荐";
  if (kind === "personalRadar") return "私人雷达";
  return "账号内容";
}
function postFeedAction(type, payload, timeoutMs){
  if (preview){
    if (type === "accountFeed"){
      if (payload.kind === "userPlaylists"){
        return Promise.resolve({
          ok:true, kind:"userPlaylists", title:"我的歌单", pluginId:payload.id, pluginName:"自有音频",
          isPlaylist:true, token:"preview-pl", page:1, isEnd:true,
          items:[
            {index:0, id:"p1", title:"夜晚散步歌单", artist:"示例听众", worksNum:18, description:"柔和器乐与民谣"},
            {index:1, id:"p2", title:"客厅工作专注", artist:"示例听众", worksNum:24, description:"轻音乐与爵士"}
          ]
        });
      }
      return Promise.resolve({
        ok:true, kind:payload.kind, title:feedTitleFor(payload.kind), pluginId:payload.id, pluginName:"自有音频",
        isPlaylist:false, token:"preview-tr", page:1, isEnd:true,
        items:[
          {index:0, key:"demo:1", title:"客厅练习曲", artist:"示例演奏者", album:"午后录音", duration:"4:29", hasMv:true},
          {index:1, key:"demo:2", title:"夜间片段", artist:"示例演奏者", album:"室内乐", duration:"3:42", hasMv:false}
        ]
      });
    }
    if (type === "accountFeedSheet"){
      return Promise.resolve({
        ok:true, sheetToken:"preview-sheet", title:"夜晚散步歌单", subtitle:"示例听众 · 18 首", page:1, isEnd:true,
        items:[
          {index:0, key:"demo:1", title:"客厅练习曲", artist:"示例演奏者", album:"午后录音", duration:"4:29", hasMv:true},
          {index:1, key:"demo:2", title:"夜间片段", artist:"示例演奏者", album:"室内乐", duration:"3:42", hasMv:false}
        ]
      });
    }
    var previewMsg = type === "accountFeedOpenSheet" ? ("预览：已在" + hostName(state) + "打开歌单")
      : type === "accountFeedQueue" ? (payload.next ? "预览：已设为下一首" : "预览：已添加到播放队列")
      : payload.playAll ? (payload.shuffle ? "预览：已开始随机播放" : "预览：已开始播放全部")
      : "预览：正在播放";
    return Promise.resolve({ok:true, message:previewMsg});
  }
  var body = JSON.stringify({type:type, value:JSON.stringify(payload), cid:partyClientId});
  return fetchJson("/action", {method:"POST", headers:{"Content-Type":"application/json"}, body:body}, timeoutMs || 35000)
    .catch(function(){ online(false); return {ok:false, message:hostName(state) + "未响应，请确认仍在同一网络后重试。"}; });
}
function feedTrackRowsMarkup(items){
  return '<div class="feed-list">' + items.map(function(song, idx){
    var index = song.index == null ? idx : Number(song.index);
    var meta = [song.artist || "未知歌手", song.album, song.duration].filter(Boolean).join(" · ");
    return '<div class="feed-track">'
      + '<span class="feed-track-num">' + (idx + 1) + '</span>'
      + '<button type="button" class="feed-track-main" data-feed-play="' + index + '">'
      + '<span class="feed-track-title"><b>' + esc(song.title || "未知歌曲") + '</b>'
      + (song.hasMv ? '<span class="feed-mv">MV</span>' : '') + '</span>'
      + '<small>' + esc(meta) + '</small></button>'
      + '<div class="feed-track-acts">'
      + '<button type="button" data-feed-queue="next" data-feed-index="' + index + '">+下一首</button>'
      + '<button type="button" data-feed-queue="last" data-feed-index="' + index + '">+队列</button>'
      + '</div></div>';
  }).join("") + '</div>';
}
function renderAccountFeedSheet(resetScroll){
  if (!accountFeed) return;
  var af = accountFeed;
  var html = "";
  var title = af.title + " · " + af.pluginName;
  if (af.view === "sheet" && af.sheet){
    var sh = af.sheet;
    title = sh.title || "歌单详情";
    var subParts = [af.pluginName, sh.subtitle].filter(Boolean);
    if (subParts.length) html += '<p class="feed-subhead">' + esc(subParts.join(" · ")) + '</p>';
    var busy = sh.loading || sh.loadingMore;
    html += '<div class="feed-toolbar">'
      + '<button type="button" data-feed-back="1">← 返回歌单</button>'
      + '<button type="button" class="primary" data-feed-play-all="0"' + (sh.items.length && !sh.loading ? '' : ' disabled') + '>播放全部</button>'
      + '<button type="button" data-feed-play-all="1"' + (sh.items.length && !sh.loading ? '' : ' disabled') + '>随机播放</button>'
      + '<button type="button" data-feed-tv-sheet="' + Number(sh.itemIndex) + '">在' + esc(hostName(state)) + '打开</button>'
      + '</div>';
    if (sh.loading && !sh.items.length){
      html += '<p class="feed-status">正在加载歌单曲目…</p>';
    } else if (sh.error && !sh.items.length){
      html += '<div class="feed-error"><p>' + esc(sh.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
    } else if (!sh.items.length){
      html += '<p class="sheet-empty">这个歌单暂时没有歌曲</p>';
    } else {
      html += feedTrackRowsMarkup(sh.items);
      if (sh.error){
        html += '<div class="feed-error"><p>' + esc(sh.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
      }
      if (!sh.isEnd){
        html += '<button type="button" class="btn ghost feed-more" data-feed-more="1"' + (busy ? ' disabled' : '') + '>'
          + (sh.loadingMore ? '正在加载更多…' : '加载更多') + '</button>';
      }
    }
  } else if (af.isPlaylist){
    var pBusy = af.loading || af.loadingMore;
    html += '<div class="feed-toolbar">'
      + '<span class="feed-count">' + (af.items.length ? ('已加载 ' + af.items.length + ' 个歌单') : (af.loading ? '正在获取歌单…' : '账号歌单')) + '</span>'
      + '<button type="button" data-feed-refresh="1"' + (pBusy ? ' disabled' : '') + '>' + (af.loading ? '刷新中…' : '刷新') + '</button>'
      + '</div>';
    if (af.loading && !af.items.length){
      html += '<p class="feed-status">正在加载歌单…</p>';
    } else if (af.error && !af.items.length){
      html += '<div class="feed-error"><p>' + esc(af.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
    } else if (!af.items.length){
      html += '<p class="sheet-empty">暂无账号歌单</p>';
    } else {
      var plIcon = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M4 6h16M4 12h11M4 18h8M17 15v5M14.5 17.5h5"/></svg>';
      html += '<div class="feed-list">' + af.items.map(function(item, idx){
        var index = item.index == null ? idx : Number(item.index);
        var countLabel = item.worksNum != null && item.worksNum !== "" ? (item.worksNum + " 首") : "";
        var meta = [item.artist, countLabel, item.description].filter(Boolean).join(" · ");
        return '<div class="feed-playlist">'
          + '<button type="button" class="feed-playlist-main" data-feed-open-sheet="' + index + '">'
          + '<span class="feed-playlist-icon">' + plIcon + '</span>'
          + '<span class="feed-playlist-copy"><b>' + esc(item.title || "未命名歌单") + '</b>'
          + (meta ? '<small>' + esc(meta) + '</small>' : '') + '</span></button>'
          + '<div class="feed-playlist-acts">'
          + '<button type="button" class="accent" data-feed-open-sheet="' + index + '">查看曲目</button>'
          + '<button type="button" data-feed-tv-sheet="' + index + '">在' + esc(hostName(state)) + '打开</button>'
          + '</div></div>';
      }).join("") + '</div>';
      if (af.error){
        html += '<div class="feed-error"><p>' + esc(af.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
      }
      if (!af.isEnd){
        html += '<button type="button" class="btn ghost feed-more" data-feed-more="1"' + (pBusy ? ' disabled' : '') + '>'
          + (af.loadingMore ? '正在加载更多…' : '加载更多') + '</button>';
      }
    }
  } else {
    var tBusy = af.loading || af.loadingMore;
    html += '<div class="feed-toolbar">'
      + '<button type="button" class="primary" data-feed-play-all="0"' + (af.items.length && !af.loading ? '' : ' disabled') + '>播放全部</button>'
      + '<button type="button" data-feed-play-all="1"' + (af.items.length && !af.loading ? '' : ' disabled') + '>随机播放</button>'
      + '<button type="button" data-feed-refresh="1"' + (tBusy ? ' disabled' : '') + '>' + (af.loading ? '刷新中…' : '刷新') + '</button>'
      + '</div>';
    if (af.loading && !af.items.length){
      html += '<p class="feed-status">正在加载曲目…</p>';
    } else if (af.error && !af.items.length){
      html += '<div class="feed-error"><p>' + esc(af.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
    } else if (!af.items.length){
      html += '<p class="sheet-empty">暂无推荐歌曲</p>';
    } else {
      html += feedTrackRowsMarkup(af.items);
      if (af.error){
        html += '<div class="feed-error"><p>' + esc(af.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
      }
      if (!af.isEnd){
        html += '<button type="button" class="btn ghost feed-more" data-feed-more="1"' + (tBusy ? ' disabled' : '') + '>'
          + (af.loadingMore ? '正在加载更多…' : '加载更多') + '</button>';
      }
    }
  }
  $("sheet").classList.add("wide");
  openSheet(title, html, "accountFeed");
  if (resetScroll){
    requestAnimationFrame(function(){ if (sheetOpen && sheetKind === "accountFeed") $("sheet-body").scrollTop = 0; });
  }
}
function loadAccountFeed(append, refresh){
  if (!accountFeed) return;
  if (append) {
    if (accountFeed.loading || accountFeed.loadingMore) return;
    accountFeed.loadingMore = true;
  } else {
    accountFeed.loading = true;
    accountFeed.loadingMore = false;
  }
  accountFeed.lastAppend = !!append;
  accountFeed.lastRefresh = !!refresh;
  accountFeed.error = "";
  renderAccountFeedSheet(!append && !accountFeed.items.length);
  var reqId = ++accountFeedReqId;
  var targetId = accountFeed.pluginId;
  var targetKind = accountFeed.kind;
  var prevPage = Number(accountFeed.page) || 0;
  var reqPayload = {id:targetId, kind:targetKind, append:!!append, refresh:!!refresh};
  if (append && accountFeed.token) reqPayload.token = accountFeed.token;
  postFeedAction("accountFeed", reqPayload, 35000).then(function(res){
    if (reqId !== accountFeedReqId || !accountFeed || accountFeed.pluginId !== targetId || accountFeed.kind !== targetKind) return;
    accountFeed.loading = false;
    accountFeed.loadingMore = false;
    if (!res || !res.ok){
      var errMsg = (res && (res.message || res.error)) || "加载失败";
      if (res && res.code === "session_changed"){
        accountFeed.items = [];
        accountFeed.token = "";
        accountFeed.page = 0;
        accountFeed.isEnd = true;
      }
      if (append && res && (res.code === "cache_expired" || res.code === "token_expired")){
        accountFeed.lastAppend = false;
        accountFeed.lastRefresh = true;
      }
      accountFeed.error = errMsg;
    } else {
      var nextPage = Number(res.page) || 1;
      if (append && prevPage > 0 && nextPage < prevPage){
        accountFeed.error = "列表已过期，请刷新";
        accountFeed.lastAppend = false;
        accountFeed.lastRefresh = true;
      } else {
        accountFeed.title = res.title || feedTitleFor(targetKind);
        accountFeed.isPlaylist = !!res.isPlaylist;
        accountFeed.token = res.token || "";
        accountFeed.page = nextPage;
        accountFeed.isEnd = res.isEnd !== false;
        accountFeed.items = Array.isArray(res.items) ? res.items : [];
        accountFeed.error = "";
        accountFeed.tokenAutoRefreshed = false;
        if (targetKind === "userPlaylists" && cloudPlaylists[targetId]){
          var cEntry = cloudPlaylists[targetId];
          cEntry.token = accountFeed.token;
          cEntry.page = accountFeed.page;
          cEntry.isEnd = accountFeed.isEnd;
          cEntry.items = accountFeed.items.slice();
          cEntry.loaded = true;
          cEntry.error = "";
          cEntry.tokenAutoRefreshed = false;
          if (cloudSourceId === targetId) renderCloudPlaylists();
        }
      }
    }
    renderAccountFeedSheet(false);
  });
}
function openAccountFeed(source, kind){
  if (!source || !source.enabled || (state && state.partyMode)) return;
  accountFeed = {
    pluginId: source.id,
    pluginName: source.name || source.id,
    kind: kind,
    title: feedTitleFor(kind),
    isPlaylist: kind === "userPlaylists",
    view: "feed",
    loading: false,
    loadingMore: false,
    error: "",
    token: "",
    page: 0,
    isEnd: true,
    items: [],
    tokenAutoRefreshed: false,
    sheet: null
  };
  loadAccountFeed(false, false);
}
function openAccountFeedSheet(itemIndex, loadMore){
  if (!accountFeed) return;
  var reqId;
  if (!loadMore){
    var item = accountFeed.items[itemIndex];
    var sub = item ? [item.artist, item.worksNum != null && item.worksNum !== "" ? (item.worksNum + " 首") : ""].filter(Boolean).join(" · ") : "";
    var prevSheetAutoRefreshed = !!(accountFeed.sheet && accountFeed.sheet.tokenAutoRefreshed);
    accountFeed.view = "sheet";
    accountFeed.sheet = {
      itemIndex: itemIndex,
      title: (item && item.title) || "歌单详情",
      subtitle: sub,
      token: "",
      page: 0,
      isEnd: true,
      items: [],
      loading: true,
      loadingMore: false,
      tokenAutoRefreshed: prevSheetAutoRefreshed,
      error: ""
    };
    renderAccountFeedSheet(true);
    reqId = ++accountFeedReqId;
    postFeedAction("accountFeedSheet", {token:accountFeed.token, itemIndex:itemIndex, page:1}, 35000).then(function(res){
      if (reqId !== accountFeedReqId || !accountFeed || accountFeed.view !== "sheet" || !accountFeed.sheet) return;
      accountFeed.sheet.loading = false;
      accountFeed.sheet.loadingMore = false;
      if (!res || !res.ok){
        if (res && res.code === "token_expired" && !accountFeed.tokenAutoRefreshed){
          accountFeed.tokenAutoRefreshed = true;
          accountFeed.view = "feed";
          accountFeed.sheet = null;
          toast("列表会话已过期，已自动刷新");
          loadAccountFeed(false, true);
          return;
        }
        if (res && res.code === "session_changed"){
          accountFeed.token = "";
        }
        accountFeed.sheet.error = (res && (res.message || res.error)) || "加载歌单失败";
      } else {
        accountFeed.sheet.token = res.sheetToken || "";
        accountFeed.sheet.title = res.title || accountFeed.sheet.title;
        accountFeed.sheet.subtitle = res.subtitle || accountFeed.sheet.subtitle;
        accountFeed.sheet.page = Number(res.page) || 1;
        accountFeed.sheet.isEnd = res.isEnd !== false;
        accountFeed.sheet.items = Array.isArray(res.items) ? res.items : [];
        accountFeed.sheet.tokenAutoRefreshed = false;
        accountFeed.sheet.error = "";
      }
      renderAccountFeedSheet(false);
    });
  } else {
    var sh = accountFeed.sheet;
    if (!sh || sh.loading || sh.loadingMore || !sh.token) return;
    sh.loadingMore = true;
    sh.error = "";
    renderAccountFeedSheet(false);
    reqId = ++accountFeedReqId;
    postFeedAction("accountFeedSheet", {sheetToken:sh.token, page:(sh.page || 1) + 1}, 35000).then(function(res){
      if (reqId !== accountFeedReqId || !accountFeed || accountFeed.view !== "sheet" || !accountFeed.sheet) return;
      accountFeed.sheet.loading = false;
      accountFeed.sheet.loadingMore = false;
      if (!res || !res.ok){
        if (res && res.code === "token_expired" && !accountFeed.sheet.tokenAutoRefreshed){
          accountFeed.sheet.tokenAutoRefreshed = true;
          toast("列表会话已过期，已自动刷新");
          openAccountFeedSheet(accountFeed.sheet.itemIndex, false);
          return;
        }
        if (res && res.code === "session_changed"){
          accountFeed.sheet.token = "";
        }
        accountFeed.sheet.error = (res && (res.message || res.error)) || "加载更多失败";
      } else {
        accountFeed.sheet.token = res.sheetToken || accountFeed.sheet.token;
        accountFeed.sheet.page = Number(res.page) || (accountFeed.sheet.page + 1);
        accountFeed.sheet.isEnd = res.isEnd !== false;
        accountFeed.sheet.items = Array.isArray(res.items) ? res.items : accountFeed.sheet.items;
        accountFeed.sheet.tokenAutoRefreshed = false;
        accountFeed.sheet.error = "";
      }
      renderAccountFeedSheet(false);
    });
  }
}
function handleFeedActionExpired(res, cloudId){
  if (!res || res.ok || res.code !== "token_expired") return false;
  if (cloudId){
    var cEntry = cloudEntryFor(cloudId);
    if (!cEntry.tokenAutoRefreshed){
      cEntry.tokenAutoRefreshed = true;
      toast("列表会话已过期，已自动刷新");
      loadCloudPlaylists(cloudId, false, true);
      return true;
    }
    return false;
  }
  if (!accountFeed) return false;
  if (accountFeed.view === "sheet" && accountFeed.sheet){
    if (!accountFeed.sheet.tokenAutoRefreshed){
      accountFeed.sheet.tokenAutoRefreshed = true;
      toast("列表会话已过期，已自动刷新");
      openAccountFeedSheet(accountFeed.sheet.itemIndex, false);
      return true;
    }
    return false;
  }
  if (!accountFeed.tokenAutoRefreshed){
    accountFeed.tokenAutoRefreshed = true;
    toast("列表会话已过期，已自动刷新");
    loadAccountFeed(false, true);
    return true;
  }
  return false;
}
