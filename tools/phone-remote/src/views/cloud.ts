import type { RemoteSnapshot, RemoteSource } from "../api/snapshot";
import { cloudState, navigationState, sessionState } from "../store/state";
import { platformIcon, playlistMonogram, thumbnailImage } from "./artwork";
import { $, esc } from "./dom";
import { postFeedAction, type AccountFeedRequest } from "./account-feeds";

export function isCloudCapableSource(item: RemoteSource | null | undefined): boolean {
  if (!item || !item.enabled) return false;
  return !!(
    item.accountFeedReady ||
    item.accountFeedNeedsLogin ||
    item.supportsAccountInfo ||
    item.supportsUserPlaylists ||
    item.supportsDailyRecommend ||
    item.supportsPersonalRadar
  );
}
export function allCloudSources(snapshot?: RemoteSnapshot | null): RemoteSource[] {
  var s = snapshot || sessionState.snapshot;
  var list = (s && !s.partyMode && s.sources) || [];
  return list.filter(isCloudCapableSource);
}
export function activeCloudSource(){
  var sources = allCloudSources();
  if (!sources.length) return null;
  for (var i = 0; i < sources.length; i++) if (sources[i].id === cloudState.cloudSourceId) return sources[i];
  for (var j = 0; j < sources.length; j++) if (sources[j].accountFeedReady) return sources[j];
  return sources[0];
}
export function findCloudSourceById(sourceId: string, snapshot?: RemoteSnapshot | null): RemoteSource | null {
  if (!sourceId) return null;
  var s = snapshot || sessionState.snapshot;
  var list = (s && !s.partyMode && s.sources) || [];
  for (var i = 0; i < list.length; i++){
    if (list[i].id === sourceId) return list[i];
  }
  return null;
}
export function cloudAccountProfileKey(src: RemoteSource | null | undefined): string {
  var profile = src && src.accountInfo && src.accountInfo.profile;
  if (!profile) return "";
  var id = profile.id ? String(profile.id).trim() : "";
  var nick = profile.nickname ? String(profile.nickname).trim() : "";
  return (id || nick) ? JSON.stringify([id, nick]) : "";
}
export function cloudAccountFingerprint(src: RemoteSource | null | undefined): string {
  if (!src) return "";
  var ai = src.accountInfo || null;
  var profile = (ai && ai.profile) || null;
  return JSON.stringify([
    src.accountSessionRevision || "",
    src.accountFeedReady ? 1 : 0,
    (ai && ai.status) || "",
    (ai && ai.credentialsFingerprint) || "",
    (profile && profile.id) || "",
    (profile && profile.nickname) || ""
  ]);
}
export function isAccountFeedSessionChanged(af: any, src: RemoteSource | null | undefined): boolean {
  if (!af || !src) return false;
  var nextRev = src.accountSessionRevision || "";
  if (af.accountSessionRevision !== undefined && nextRev !== af.accountSessionRevision) return true;
  if (af.accountFeedReady && !src.accountFeedReady) return true;
  var nextStatus = (src.accountInfo && src.accountInfo.status) || "";
  if (af.accountFeedReady && (nextStatus === "unauthenticated" || nextStatus === "expired")) return true;
  var nextProfileKey = cloudAccountProfileKey(src);
  if (af.accountProfileKey && nextProfileKey && nextProfileKey !== af.accountProfileKey) return true;
  return false;
}
export function syncAccountFeedSession(af: any, src: RemoteSource | null | undefined){
  if (!af || !src) return;
  af.accountSessionRevision = src.accountSessionRevision || "";
  af.accountFeedReady = af.accountFeedReady || !!src.accountFeedReady;
  var nextProfileKey = cloudAccountProfileKey(src);
  if (!af.accountProfileKey && nextProfileKey) af.accountProfileKey = nextProfileKey;
  af.accountFingerprint = cloudAccountFingerprint(src);
}
export function cloudEntryFor(sourceId: string, accountFingerprint?: string){
  if (!cloudState.cloudPlaylists[sourceId]){
    var fp = accountFingerprint !== undefined ? accountFingerprint : cloudAccountFingerprint(findCloudSourceById(sourceId));
    cloudState.cloudPlaylists[sourceId] = {
      loading:false, loadingMore:false, loaded:false, error:"",
      token:"", page:0, isEnd:true, items:[], lastAppend:false, lastRefresh:false, tokenAutoRefreshed:false, reqId:0,
      accountFingerprint: fp
    };
  }
  return cloudState.cloudPlaylists[sourceId];
}
function cloudMark(source: RemoteSource){
  return platformIcon(source.platformIcon) + '<span>' + esc(playlistMonogram(source.name)) + '</span>';
}

export function feedSkeleton(layout: "tracks" | "playlists" | "grid"){
  var grid = layout === "grid";
  var label = layout === "tracks" ? "正在加载曲目" : "正在加载歌单";
  var row = '<div class="skeleton-row" aria-hidden="true"><i></i><span></span>'
    + (layout === "tracks" ? '<em></em>' : '') + '</div>';
  return '<div class="feed-skeleton ' + layout + '" role="status" aria-label="' + label + '">'
    + row.repeat(grid ? 4 : 12) + '</div>';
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
    var art = thumbnailImage(item.artwork, item.artworkFallback);
    return '<button type="button" class="feed-playlist" ' + openAttr + '="' + index + '">'
      + '<span class="feed-playlist-mono' + (art ? ' art-pending' : '') + '" aria-hidden="true"><b>' + esc(playlistMonogram(title)) + '</b>'
      + art
      + '</span>'
      + '<span class="feed-playlist-copy"><b>' + esc(title) + '</b>'
      + (meta ? '<small>' + esc(meta) + '</small>' : '') + '</span>'
      + chev + '</button>';
  }).join("") + '</div>';
}
export function renderCloudPlaylists(){
  var src = activeCloudSource();
  var card = $("cloud-playlists-card");
  if (!src){
    card.hidden = true;
    $("cloud-refresh").disabled = false;
    $("cloud-refresh").removeAttribute("aria-busy");
    return;
  }
  if (!src.accountFeedReady){
    var expired = !!(src.accountInfo && src.accountInfo.status === "expired");
    var host = (sessionState.snapshot && sessionState.snapshot.hostLabel) || "设备";
    var copy = expired
      ? (esc(src.name) + " 的登录凭据已失效，前往「音源」重新配置凭据或在" + esc(host) + "扫码登录后即可恢复同步。")
      : (esc(src.name) + " 尚未登录账号，前往「音源」配置凭据或在" + esc(host) + "扫码登录后即可同步账号歌单与推荐。");
    var btnLabel = expired ? "重新登录" : "前往配置登录";
    card.hidden = false;
    $("cloud-playlists-count").textContent = expired ? "登录已过期" : "未登录";
    $("cloud-playlists-body").innerHTML = '<div class="cloud-nudge-copy">'
      + '<p class="meta">' + copy + '</p>'
      + '<p style="margin:12px 0 0"><button type="button" class="btn" data-cloud-login="' + esc(src.id) + '">' + btnLabel + '</button></p>'
      + '</div>';
    $("cloud-refresh").disabled = false;
    $("cloud-refresh").removeAttribute("aria-busy");
    return;
  }
  if (!src.supportsUserPlaylists){
    card.hidden = true;
    $("cloud-refresh").disabled = false;
    $("cloud-refresh").removeAttribute("aria-busy");
    return;
  }
  card.hidden = false;
  var fp = cloudAccountFingerprint(src);
  if (cloudState.cloudPlaylists[src.id] && cloudState.cloudPlaylists[src.id].accountFingerprint !== fp){
    delete cloudState.cloudPlaylists[src.id];
  }
  var entry = cloudEntryFor(src.id, fp);
  var busy = entry.loading || entry.loadingMore;
  $("cloud-playlists-count").textContent = entry.items.length ? (entry.items.length + " 个") : (entry.loading ? "加载中…" : "");
  var html = "";
  if (entry.loading && !entry.items.length){
    html = feedSkeleton("grid");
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
  $("cloud-refresh").setAttribute("aria-busy", String(entry.loading));
}
export function loadCloudPlaylists(sourceId, append, refresh){
  var src = activeCloudSource();
  if (!src || src.id !== sourceId || !src.accountFeedReady || !src.supportsUserPlaylists) return;
  var expectedFingerprint = cloudAccountFingerprint(src);
  var existing = cloudState.cloudPlaylists[sourceId];
  if (existing && existing.accountFingerprint !== expectedFingerprint){
    delete cloudState.cloudPlaylists[sourceId];
    append = false;
  }
  var entry = cloudEntryFor(sourceId, expectedFingerprint);
  entry.accountFingerprint = expectedFingerprint;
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
    if (!cur || cur.reqId !== reqId || cur.accountFingerprint !== expectedFingerprint) return;
    var liveSrc = findCloudSourceById(sourceId);
    if (!liveSrc || !liveSrc.accountFeedReady || !liveSrc.supportsUserPlaylists || cloudAccountFingerprint(liveSrc) !== expectedFingerprint){
      if (cloudState.cloudPlaylists[sourceId] === cur) delete cloudState.cloudPlaylists[sourceId];
      if (cloudState.cloudSourceId === sourceId) renderCloudPlaylists();
      return;
    }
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
  if (!src || !src.accountFeedReady || !src.supportsUserPlaylists) return;
  var fp = cloudAccountFingerprint(src);
  var existing = cloudState.cloudPlaylists[src.id];
  if (existing && existing.accountFingerprint !== fp){
    delete cloudState.cloudPlaylists[src.id];
  }
  var entry = cloudEntryFor(src.id, fp);
  if (forceRefresh || (!entry.loaded && !entry.loading)){
    loadCloudPlaylists(src.id, false, !!forceRefresh);
  }
}
export function renderCloud(s: RemoteSnapshot, readySources: RemoteSource[]){
  if (!readySources || !readySources.length){
    cloudState.cloudSourceId = "";
    cloudState.cloudSignature = "";
    cloudState.cloudPlaylists = {};
    $("cloud-header-card").hidden = true;
    $("cloud-switch").hidden = true;
    $("cloud-picks-card").hidden = true;
    $("cloud-playlists-card").hidden = true;
    return;
  }
  var allList = allCloudSources(s);
  var seenIds: Record<string, boolean> = {};
  var cloudList: RemoteSource[] = [];
  allList.forEach(function(item){ seenIds[item.id] = true; cloudList.push(item); });
  readySources.forEach(function(item){ if (!seenIds[item.id]){ seenIds[item.id] = true; cloudList.push(item); } });

  $("cloud-header-card").hidden = false;
  var active: RemoteSource | null = null;
  for (var i = 0; i < cloudList.length; i++){
    if (cloudList[i].id === cloudState.cloudSourceId){ active = cloudList[i]; break; }
  }
  if (!active){
    active = readySources[0] || cloudList[0];
    cloudState.cloudSourceId = active.id;
  }
  var cloudById: Record<string, RemoteSource> = {};
  cloudList.forEach(function(item){ cloudById[item.id] = item; });
  var activeCacheInvalidated = false;
  Object.keys(cloudState.cloudPlaylists).forEach(function(id){
    var item = cloudById[id];
    var entry = cloudState.cloudPlaylists[id];
    if (!item || !item.accountFeedReady || !item.supportsUserPlaylists || !entry || entry.accountFingerprint !== cloudAccountFingerprint(item)){
      delete cloudState.cloudPlaylists[id];
      if (active && id === active.id) activeCacheInvalidated = true;
    }
  });

  var sig = JSON.stringify([cloudState.cloudSourceId, !!(s && s.personalRadarActive), (s && s.personalRadarSource) || "", cloudList.map(function(item){
    var ai = item.accountInfo || null;
    return [item.id, item.name, item.platformIcon, item.accountFeedReady, item.accountFeedNeedsLogin, item.supportsAccountInfo,
      item.supportsUserPlaylists, item.supportsDailyRecommend, item.supportsPersonalRadar,
      cloudAccountFingerprint(item), ai && ai.level];
  })]);
  if (sig === cloudState.cloudSignature && !activeCacheInvalidated) return;
  cloudState.cloudSignature = sig;

  var info = active.accountInfo || null;
  var name = active.name || "云端账号";
  $("cloud-switch").hidden = false;
  $("cloud-switch").disabled = cloudList.length < 2;
  $("cloud-name").textContent = name;
  $("cloud-initial").innerHTML = cloudMark(active);
  var profile = info && info.profile && info.profile.nickname;
  $("cloud-source-meta").textContent = active.accountFeedReady
    ? [profile || "已登录", info && info.level].filter(Boolean).join(" · ")
    : info && info.status === "expired" ? "登录已过期" : "未登录";

  var accountRows = cloudList.map(function(item){
    var on = item.id === active.id;
    var label = item.accountFeedReady ? "已登录" : item.accountInfo && item.accountInfo.status === "expired" ? "已过期" : "未登录";
    return '<button type="button" class="sheet-option' + (on ? ' on' : '') + '" data-cloud-source="' + esc(item.id) + '" aria-pressed="' + on + '">'
      + '<span class="platform-mark" aria-hidden="true">' + cloudMark(item) + '</span>'
      + '<span>' + esc(item.name) + '</span><span class="account-label">' + label + '</span></button>';
  }).join("");

  var picker = $("cloud-sources");
  if (picker.getAttribute("data-options") !== accountRows){
    picker.setAttribute("data-options", accountRows);
    picker.innerHTML = accountRows;
  }

  var picks = [];
  if (active.accountFeedReady){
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
  }
  $("cloud-picks-card").hidden = !picks.length;
  $("cloud-picks").classList.toggle("single", picks.length === 1);
  $("cloud-picks").innerHTML = picks.join("");

  renderCloudPlaylists();
  if (navigationState.tab === "cloud" && active.accountFeedReady && active.supportsUserPlaylists) ensureCloudPlaylistsLoaded(false);
}
