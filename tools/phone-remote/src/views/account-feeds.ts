import { fetchJson, online, partyClientId } from "../api/client";
import type { RemoteSource } from "../api/snapshot";
import { openSheet } from "../sheets/modal";
import { cloudState, hostName, sessionState, sheetsState } from "../store/state";
import { preview } from "../api/config";
import { $, esc, toast } from "./dom";
import { platformIcon, trackCover } from "./artwork";
import { cloudAccountFingerprint, cloudAccountProfileKey, cloudEntryFor, feedPlaylistRowsMarkup, feedSkeleton, findCloudSourceById, isAccountFeedSessionChanged, loadCloudPlaylists, renderCloudPlaylists } from "./cloud";

/* ---- 账号内容浏览（我的歌单 / 每日推荐 / 私人雷达） ---- */
function feedTitleFor(kind){
  if (kind === "userPlaylists") return "我的歌单";
  if (kind === "dailyRecommend") return "每日推荐";
  if (kind === "personalRadar") return "私人雷达";
  return "账号内容";
}
export function postFeedAction(type, payload, timeoutMs){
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
    var previewMsg = type === "accountFeedOpenSheet" ? ("预览：已在" + hostName(sessionState.snapshot) + "打开歌单")
      : type === "accountFeedQueue" ? (payload.next ? "预览：已设为下一首" : "预览：已添加到播放队列")
      : payload.playAll ? (payload.shuffle ? "预览：已开始随机播放" : "预览：已开始播放全部")
      : "预览：正在播放";
    return Promise.resolve({ok:true, message:previewMsg});
  }
  var body = JSON.stringify({type:type, value:JSON.stringify(payload), cid:partyClientId});
  return fetchJson("/action", {method:"POST", headers:{"Content-Type":"application/json"}, body:body}, timeoutMs || 35000)
    .catch(function(err){
      var expired = !!(err && err.expired);
      online(false, expired);
      return {ok:false, message:expired ? "连接已失效，请重新扫码" : hostName(sessionState.snapshot) + "未响应，请确认仍在同一网络后重试。"};
    });
}
function feedTrackRowsMarkup(items){
  return '<div class="feed-list">' + items.map(function(song, idx){
    var index = song.index == null ? idx : Number(song.index);
    var meta = [song.artist || "未知歌手", song.album, song.duration].filter(Boolean).join(" · ");
    return '<div class="feed-track">'
      + '<span class="feed-track-num">' + (idx + 1) + '</span>'
      + '<button type="button" class="feed-track-main" data-feed-play="' + index + '">'
      + trackCover(song)
      + '<span class="feed-track-copy">'
      + '<span class="feed-track-title"><b>' + esc(song.title || "未知歌曲") + '</b>'
      + (song.hasMv ? '<span class="feed-mv">MV</span>' : '') + '</span>'
      + '<small>' + esc(meta) + '</small></span></button>'
      + '<div class="feed-track-acts">'
      + '<button type="button" data-feed-queue="next" data-feed-index="' + index + '">+下一首</button>'
      + '<button type="button" data-feed-queue="last" data-feed-index="' + index + '">+队列</button>'
      + '</div></div>';
  }).join("") + '</div>';
}
export function renderAccountFeedSheet(resetScroll){
  if (!cloudState.accountFeed) return;
  var af = cloudState.accountFeed;
  var html = "";
  var title = af.title + " · " + af.pluginName;
  if (af.view === "sheet" && af.sheet){
    var sh = af.sheet;
    title = sh.title || "歌单详情";
    var subParts = [af.pluginName, sh.subtitle, af.search ? "" : sh.summary].filter(Boolean);
    if (af.search){
      var artist = af.search.type === "artist";
      var kind = artist ? "歌手作品" : af.search.type === "album" ? "专辑" : "歌单";
      html += '<div class="subject-head' + (artist ? ' artist-result' : '') + '">' + trackCover(sh)
        + '<div><b>' + kind + (sh.items.length ? ' · ' + esc(sh.summary || sh.items.length + ' 首') : '') + '</b><small>'
        + platformIcon(af.items[0].platformIcon) + esc(subParts.join(" · ")) + '</small></div></div>';
    } else if (subParts.length) html += '<p class="feed-subhead">' + esc(subParts.join(" · ")) + '</p>';
    var busy = sh.loading || sh.loadingMore;
    var showBackToFeed = !af.directSheet;
    html += '<div class="feed-toolbar' + (showBackToFeed ? '' : ' tri') + '">'
      + (showBackToFeed ? '<button type="button" data-feed-back="1">← 返回歌单</button>' : '')
      + '<button type="button" class="primary" data-feed-play-all="0"' + (sh.items.length && !sh.loading ? '' : ' disabled') + '>播放全部</button>'
      + '<button type="button" data-feed-play-all="1"' + (sh.items.length && !sh.loading ? '' : ' disabled') + '>随机播放</button>'
      + '<button type="button" data-feed-tv-sheet="' + Number(sh.itemIndex) + '"' + (af.search && !sh.token ? ' disabled' : '') + '>在' + esc(hostName(sessionState.snapshot)) + '打开</button>'
      + '</div>';
    if (sh.loading && !sh.items.length){
      html += feedSkeleton("tracks");
    } else if (sh.error && !sh.items.length){
      html += '<div class="feed-error"><p>' + esc(sh.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
    } else if (!sh.items.length){
      html += '<p class="sheet-empty">暂无歌曲</p>';
    } else {
      html += feedTrackRowsMarkup(sh.items);
      if (sh.error){
        html += '<div class="feed-error"><p>' + esc(sh.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
      }
    }
    if (!sh.isEnd && !sh.error){
      html += '<button type="button" class="btn ghost feed-more" data-feed-more="1"' + (busy ? ' disabled' : '') + '>'
        + (sh.loadingMore ? '正在加载更多…' : '加载更多') + '</button>';
    }
  } else if (af.isPlaylist){
    var pBusy = af.loading || af.loadingMore;
    html += '<div class="feed-toolbar">'
      + '<span class="feed-count">' + (af.items.length ? ('已加载 ' + af.items.length + ' 个歌单') : (af.loading ? '正在获取歌单…' : '账号歌单')) + '</span>'
      + '<button type="button" data-feed-refresh="1"' + (pBusy ? ' disabled' : '') + '>' + (af.loading ? '刷新中…' : '刷新') + '</button>'
      + '</div>';
    if (af.loading && !af.items.length){
      html += feedSkeleton("playlists");
    } else if (af.error && !af.items.length){
      html += '<div class="feed-error"><p>' + esc(af.error) + '</p><button type="button" class="btn ghost" data-feed-retry="1">重试</button></div>';
    } else if (!af.items.length){
      html += '<p class="sheet-empty">暂无账号歌单</p>';
    } else {
      html += feedPlaylistRowsMarkup(af.items, "data-feed-open-sheet");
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
      html += feedSkeleton("tracks");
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
  openSheet(title, html, "accountFeed");
  if (resetScroll){
    requestAnimationFrame(function(){ if (sheetsState.sheetOpen && sheetsState.sheetKind === "accountFeed") $("sheet-body").scrollTop = 0; });
  }
}
export interface AccountFeedRequest {
  id: string;
  kind: string;
  append: boolean;
  refresh: boolean;
  token?: string;
}

export function loadAccountFeed(append, refresh){
  if (!cloudState.accountFeed) return;
  if (append) {
    if (cloudState.accountFeed.loading || cloudState.accountFeed.loadingMore) return;
    cloudState.accountFeed.loadingMore = true;
  } else {
    cloudState.accountFeed.loading = true;
    cloudState.accountFeed.loadingMore = false;
  }
  cloudState.accountFeed.lastAppend = !!append;
  cloudState.accountFeed.lastRefresh = !!refresh;
  cloudState.accountFeed.error = "";
  renderAccountFeedSheet(!append && !cloudState.accountFeed.items.length);
  var reqId = ++cloudState.accountFeedReqId;
  var targetId = cloudState.accountFeed.pluginId;
  var targetKind = cloudState.accountFeed.kind;
  var expectedSessionRevision = cloudState.accountFeed.accountSessionRevision;
  var prevPage = Number(cloudState.accountFeed.page) || 0;
  var reqPayload: AccountFeedRequest = {id:targetId, kind:targetKind, append:!!append, refresh:!!refresh};
  if (append && cloudState.accountFeed.token) reqPayload.token = cloudState.accountFeed.token;
  postFeedAction("accountFeed", reqPayload, 35000).then(function(res){
    if (reqId !== cloudState.accountFeedReqId || !cloudState.accountFeed || cloudState.accountFeed.pluginId !== targetId || cloudState.accountFeed.kind !== targetKind) return;
    var liveSrc = findCloudSourceById(targetId);
    if (!liveSrc || !liveSrc.enabled || isAccountFeedSessionChanged(cloudState.accountFeed, liveSrc)) return;
    cloudState.accountFeed.loading = false;
    cloudState.accountFeed.loadingMore = false;
    if (!res || !res.ok){
      var errMsg = (res && (res.message || res.error)) || "加载失败";
      if (res && res.code === "session_changed"){
        cloudState.accountFeed.items = [];
        cloudState.accountFeed.token = "";
        cloudState.accountFeed.page = 0;
        cloudState.accountFeed.isEnd = true;
      }
      if (append && res && (res.code === "cache_expired" || res.code === "token_expired")){
        cloudState.accountFeed.lastAppend = false;
        cloudState.accountFeed.lastRefresh = true;
      }
      cloudState.accountFeed.error = errMsg;
    } else {
      var nextPage = Number(res.page) || 1;
      if (append && prevPage > 0 && nextPage < prevPage){
        cloudState.accountFeed.error = "列表已过期，请刷新";
        cloudState.accountFeed.lastAppend = false;
        cloudState.accountFeed.lastRefresh = true;
      } else {
        cloudState.accountFeed.title = res.title || feedTitleFor(targetKind);
        cloudState.accountFeed.isPlaylist = !!res.isPlaylist;
        cloudState.accountFeed.token = res.token || "";
        cloudState.accountFeed.page = nextPage;
        cloudState.accountFeed.isEnd = res.isEnd !== false;
        cloudState.accountFeed.items = Array.isArray(res.items) ? res.items : [];
        cloudState.accountFeed.error = "";
        cloudState.accountFeed.tokenAutoRefreshed = false;
        if (targetKind === "userPlaylists" && cloudState.cloudPlaylists[targetId] && liveSrc.accountFeedReady && liveSrc.supportsUserPlaylists){
          var cEntry = cloudState.cloudPlaylists[targetId];
          var liveFp = cloudAccountFingerprint(liveSrc);
          if (cEntry.accountFingerprint === liveFp && (expectedSessionRevision === undefined || (liveSrc.accountSessionRevision || "") === expectedSessionRevision)){
            cEntry.token = cloudState.accountFeed.token;
            cEntry.page = cloudState.accountFeed.page;
            cEntry.isEnd = cloudState.accountFeed.isEnd;
            cEntry.items = cloudState.accountFeed.items.slice();
            cEntry.loaded = true;
            cEntry.error = "";
            cEntry.tokenAutoRefreshed = false;
            if (cloudState.cloudSourceId === targetId) renderCloudPlaylists();
          }
        }
      }
    }
    renderAccountFeedSheet(false);
  });
}
export function openSearchSubject(index: number, generation: number, key: string){
  var s = sessionState.snapshot;
  var item = s?.searchEntities?.[index];
  if (!item || s.partyMode || s.searchGeneration !== generation || item.key !== key){
    toast("搜索结果已更新，请重新搜索");
    return;
  }
  var source = findCloudSourceById(item.pluginId);
  if (!source || !source.enabled){ toast("音源已停用或移除"); return; }
  cloudState.accountFeed = {
    ...feedSource(source), kind:"search", directSheet:true, items:[item],
    search:{index:index, generation:generation, type:s.searchType, key:key}
  };
  openAccountFeedSheet(0, false);
}

function feedSource(source: RemoteSource){
  return {
    pluginId:source.id, pluginName:source.name || source.id,
    accountFingerprint:cloudAccountFingerprint(source),
    accountSessionRevision:source.accountSessionRevision || "",
    accountFeedReady:!!source.accountFeedReady, accountProfileKey:cloudAccountProfileKey(source)
  };
}

export function openAccountFeed(source: RemoteSource, kind: string){
  if (!source || !source.enabled || (sessionState.snapshot && sessionState.snapshot.partyMode)) return;
  cloudState.accountFeed = {
    ...feedSource(source),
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
export function openAccountFeedSheet(itemIndex, loadMore){
  if (!cloudState.accountFeed) return;
  var reqId;
  var targetId = cloudState.accountFeed.pluginId;
  if (!loadMore){
    var item = cloudState.accountFeed.items[itemIndex];
    var sub = item ? [item.artist, item.worksNum != null && item.worksNum !== "" ? (item.worksNum + " 首") : ""].filter(Boolean).join(" · ") : "";
    var prevSheetAutoRefreshed = !!(cloudState.accountFeed.sheet && cloudState.accountFeed.sheet.tokenAutoRefreshed);
    cloudState.accountFeed.view = "sheet";
    cloudState.accountFeed.sheet = {
      itemIndex: itemIndex,
      title: (item && item.title) || "歌单详情",
      artwork: item && item.artwork,
      artworkFallback: item && item.artworkFallback,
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
    reqId = ++cloudState.accountFeedReqId;
    var payload = cloudState.accountFeed.search ? {search:cloudState.accountFeed.search, page:1}
      : {token:cloudState.accountFeed.token, itemIndex:itemIndex, page:1};
    postFeedAction("accountFeedSheet", payload, 35000).then(function(res){
      if (reqId !== cloudState.accountFeedReqId || !cloudState.accountFeed || cloudState.accountFeed.view !== "sheet" || !cloudState.accountFeed.sheet) return;
      var liveSrc = findCloudSourceById(targetId);
      if (!liveSrc || !liveSrc.enabled || isAccountFeedSessionChanged(cloudState.accountFeed, liveSrc)) return;
      cloudState.accountFeed.sheet.loading = false;
      cloudState.accountFeed.sheet.loadingMore = false;
      if (!res || !res.ok){
        if (res && res.code === "token_expired" && !cloudState.accountFeed.search && !cloudState.accountFeed.tokenAutoRefreshed){
          cloudState.accountFeed.tokenAutoRefreshed = true;
          cloudState.accountFeed.view = "feed";
          cloudState.accountFeed.sheet = null;
          toast("列表会话已过期，已自动刷新");
          loadAccountFeed(false, true);
          return;
        }
        if (res && res.code === "session_changed"){
          cloudState.accountFeed.token = "";
        }
        cloudState.accountFeed.sheet.error = (res && (res.message || res.error)) || "加载曲目失败";
      } else {
        cloudState.accountFeed.sheet.token = res.sheetToken || "";
        cloudState.accountFeed.sheet.title = res.title || cloudState.accountFeed.sheet.title;
        if (!cloudState.accountFeed.sheet.artwork && res.artwork){
          cloudState.accountFeed.sheet.artwork = res.artwork;
          cloudState.accountFeed.sheet.artworkFallback = res.artworkFallback;
        }
        cloudState.accountFeed.sheet.subtitle = res.subtitle != null ? res.subtitle : cloudState.accountFeed.sheet.subtitle;
        cloudState.accountFeed.sheet.summary = res.summary || "";
        cloudState.accountFeed.sheet.page = Number(res.page) || 1;
        cloudState.accountFeed.sheet.isEnd = res.isEnd !== false;
        cloudState.accountFeed.sheet.items = Array.isArray(res.items) ? res.items : [];
        cloudState.accountFeed.sheet.tokenAutoRefreshed = false;
        cloudState.accountFeed.sheet.error = "";
      }
      renderAccountFeedSheet(false);
    });
  } else {
    var sh = cloudState.accountFeed.sheet;
    if (!sh || sh.loading || sh.loadingMore || !sh.token) return;
    sh.loadingMore = true;
    sh.error = "";
    renderAccountFeedSheet(false);
    reqId = ++cloudState.accountFeedReqId;
    postFeedAction("accountFeedSheet", {sheetToken:sh.token, page:(sh.page || 1) + 1, offset:sh.items.length}, 35000).then(function(res){
      if (reqId !== cloudState.accountFeedReqId || !cloudState.accountFeed || cloudState.accountFeed.view !== "sheet" || !cloudState.accountFeed.sheet) return;
      var liveSrc = findCloudSourceById(targetId);
      if (!liveSrc || !liveSrc.enabled || isAccountFeedSessionChanged(cloudState.accountFeed, liveSrc)) return;
      cloudState.accountFeed.sheet.loading = false;
      cloudState.accountFeed.sheet.loadingMore = false;
      if (!res || !res.ok){
        if (res && res.code === "token_expired" && !cloudState.accountFeed.sheet.tokenAutoRefreshed){
          cloudState.accountFeed.sheet.tokenAutoRefreshed = true;
          toast("列表会话已过期，已自动刷新");
          openAccountFeedSheet(cloudState.accountFeed.sheet.itemIndex, false);
          return;
        }
        if (res && res.code === "session_changed"){
          cloudState.accountFeed.sheet.token = "";
        }
        cloudState.accountFeed.sheet.error = (res && (res.message || res.error)) || "加载更多失败";
      } else {
        cloudState.accountFeed.sheet.token = res.sheetToken || cloudState.accountFeed.sheet.token;
        cloudState.accountFeed.sheet.page = Number(res.page) || (cloudState.accountFeed.sheet.page + 1);
        cloudState.accountFeed.sheet.isEnd = res.isEnd !== false;
        sh.summary = res.summary || "";
        if (Array.isArray(res.items)) sh.items = res.offset === sh.items.length ? sh.items.concat(res.items) : res.items;
        cloudState.accountFeed.sheet.tokenAutoRefreshed = false;
        cloudState.accountFeed.sheet.error = "";
      }
      renderAccountFeedSheet(false);
    });
  }
}
export function handleFeedActionExpired(res, cloudId){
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
  if (!cloudState.accountFeed) return false;
  if (cloudState.accountFeed.view === "sheet" && cloudState.accountFeed.sheet){
    if (!cloudState.accountFeed.sheet.tokenAutoRefreshed){
      cloudState.accountFeed.sheet.tokenAutoRefreshed = true;
      toast("列表会话已过期，已自动刷新");
      openAccountFeedSheet(cloudState.accountFeed.sheet.itemIndex, false);
      return true;
    }
    return false;
  }
  if (!cloudState.accountFeed.tokenAutoRefreshed){
    cloudState.accountFeed.tokenAutoRefreshed = true;
    toast("列表会话已过期，已自动刷新");
    loadAccountFeed(false, true);
    return true;
  }
  return false;
}
