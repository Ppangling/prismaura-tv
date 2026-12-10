import type { RemoteSnapshot, RemoteSource } from "../api/snapshot";
import { cloudState, navigationState, sessionState } from "../store/state";
import { $, esc } from "./dom";
import { postFeedAction, type AccountFeedRequest } from "./account-feeds";

export function activeCloudSource(){
  var list = (sessionState.snapshot && !sessionState.snapshot.partyMode && sessionState.snapshot.sources) || [];
  var ready = list.filter(function(item){ return item.enabled && item.accountFeedReady; });
  if (!ready.length) return null;
  for (var i = 0; i < ready.length; i++) if (ready[i].id === cloudState.cloudSourceId) return ready[i];
  return ready[0];
}
export function cloudEntryFor(sourceId){
  if (!cloudState.cloudPlaylists[sourceId]){
    cloudState.cloudPlaylists[sourceId] = {
      loading:false, loadingMore:false, loaded:false, error:"",
      token:"", page:0, isEnd:true, items:[], lastAppend:false, lastRefresh:false, tokenAutoRefreshed:false, reqId:0
    };
  }
  return cloudState.cloudPlaylists[sourceId];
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
export function feedPlaylistRowsMarkup(items, openAttr){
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
export function renderCloudPlaylists(){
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
export function loadCloudPlaylists(sourceId, append, refresh){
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
  var reqId = ++cloudState.cloudReqSeq;
  entry.reqId = reqId;
  var prevPage = Number(entry.page) || 0;
  var reqPayload: AccountFeedRequest = {id:sourceId, kind:"userPlaylists", append:!!append, refresh:!!refresh};
  if (append && entry.token) reqPayload.token = entry.token;
  postFeedAction("accountFeed", reqPayload, 35000).then(function(res){
    var cur = cloudState.cloudPlaylists[sourceId];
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
    if (cloudState.cloudSourceId === sourceId) renderCloudPlaylists();
  });
}
export function ensureCloudPlaylistsLoaded(forceRefresh){
  var src = activeCloudSource();
  if (!src || !src.supportsUserPlaylists) return;
  var entry = cloudEntryFor(src.id);
  if (forceRefresh || (!entry.loaded && !entry.loading)){
    loadCloudPlaylists(src.id, false, !!forceRefresh);
  }
}
export function renderCloud(s: RemoteSnapshot, readySources: RemoteSource[]){
  if (!readySources || !readySources.length){
    cloudState.cloudSourceId = "";
    cloudState.cloudSignature = "";
    cloudState.cloudPlaylists = {};
    return;
  }
  var active = null;
  for (var i = 0; i < readySources.length; i++){
    if (readySources[i].id === cloudState.cloudSourceId){ active = readySources[i]; break; }
  }
  if (!active){
    active = readySources[0];
    cloudState.cloudSourceId = active.id;
  }
  var readyIds = {};
  readySources.forEach(function(item){ readyIds[item.id] = true; });
  Object.keys(cloudState.cloudPlaylists).forEach(function(id){ if (!readyIds[id]) delete cloudState.cloudPlaylists[id]; });

  var sig = JSON.stringify([cloudState.cloudSourceId, !!(s && s.personalRadarActive), (s && s.personalRadarSource) || "", readySources.map(function(item){
    var ai = item.accountInfo || null;
    return [item.id, item.name, item.supportsUserPlaylists, item.supportsDailyRecommend, item.supportsPersonalRadar,
      ai && ai.status, ai && ai.level, ai && ai.profile && ai.profile.nickname];
  })]);
  if (sig === cloudState.cloudSignature) return;
  cloudState.cloudSignature = sig;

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
  if (navigationState.tab === "cloud" && active.supportsUserPlaylists) ensureCloudPlaylistsLoaded(false);
}
