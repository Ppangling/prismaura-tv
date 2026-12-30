import { send } from "../api/client";
import type { RemoteSnapshot } from "../api/snapshot";
import { queuePlacements, searchState, sessionState } from "../store/state";
import { platformIcon, trackCover } from "./artwork";
import { $, esc, toast } from "./dom";

export function searchSources(s: RemoteSnapshot){
  return (s?.sources || []).filter(item => item.enabled && item.supportsSearch !== false);
}

function resetSubmission(){
  searchState.request++;
  searchState.submitted = "";
  searchState.generation = null;
  searchState.pending = false;
}

export function editSearch(){
  resetSubmission();
  if (sessionState.snapshot) renderSearchResults(sessionState.snapshot);
}

export function changeSearchFilters(type: string, sources: string[]){
  var s = sessionState.snapshot;
  if (!s) return;
  var resubmit = searchState.submitted && searchState.submitted === $("search-input").value.trim();
  searchState.type = type;
  searchState.sources = sources;
  renderFilters(s);
  if (resubmit){
    submitSearch(true);
  } else editSearch();
}

export function submitSearch(navigating?: boolean, more?: boolean){
  var input = $("search-input"), query = input.value.trim();
  var s = sessionState.snapshot;
  if (!query || !s || !searchSources(s).length) { editSearch(); input.focus(); return; }
  if (more && (searchState.generation == null || searchState.pending)) return;
  var request = ++searchState.request;
  searchState.submitted = query;
  searchState.pending = true;
  if (!more) searchState.generation = null;
  renderSearchResults(s);
  send("searchQuery", JSON.stringify({query, type:searchState.type,
    sources:searchState.sources, party:!!s.partyMode, navigating, more:more ? searchState.generation : undefined})).then(function(result){
    if (request !== searchState.request) return;
    searchState.pending = false;
    if (result.ok && typeof result.generation === "number") {
      searchState.generation = result.generation;
      if (!navigating && !more) input.blur();
    } else if (!more) resetSubmission();
    if (sessionState.snapshot) renderSearchResults(sessionState.snapshot);
  });
}

export function renderFilters(s: RemoteSnapshot){
  var types = s.searchTypeOptions || [];
  var enabled = (s.sources || []).filter(function(item){ return item.enabled; });
  var searchable = searchSources(s);
  if (searchState.party !== !!s.partyMode) {
    if (searchState.party != null) $("search-input").value = "";
    resetSubmission();
    searchState.party = !!s.partyMode;
    searchState.type = "music";
    searchState.sources = (s.searchSources || []).slice();
  }
  var chosen = searchState.sources.filter(id => searchable.some(item => item.id === id));
  if (chosen.length !== searchState.sources.length) resetSubmission();
  searchState.sources = chosen;
  if (chosen.length && !s.partyMode){
    var scope = searchable.filter(item => chosen.includes(item.id));
    types = types.filter(t => scope.some(item => !item.searchTypes || item.searchTypes.includes(t.id)));
  }
  if (types.length && !s.partyMode && !types.some(t => t.id === searchState.type)){
    searchState.type = types[0].id;
    resetSubmission();
  }
  var signature = JSON.stringify([searchState.type, types, chosen, searchable.length, enabled.length, (s.sources || []).length]);
  if (signature === searchState.filtersSignature) return;
  searchState.filtersSignature = signature;
  var group = $("pick-type");
  var options = JSON.stringify(types);
  if (group.getAttribute("data-options") !== options){
    group.setAttribute("data-options", options);
    group.innerHTML = types.map(function(t){
      return '<button type="button" data-search-type="' + esc(t.id) + '">' + esc(t.label) + '</button>';
    }).join("");
  }
  group.querySelectorAll("button").forEach(function(button){
    button.setAttribute("aria-pressed", String(button.getAttribute("data-search-type") === searchState.type));
  });
  $("pick-sources-text").textContent = chosen.length ? String(chosen.length) + " 个音源" : "全部音源";
  $("pick-sources").disabled = !searchable.length;
  $("pick-sources").classList.toggle("narrow", chosen.length > 0);
  $("sources-hint").textContent = enabled.length + " 启用 / " + (s.sources || []).length + " 个";
}

export function renderSearchResults(s: RemoteSnapshot){
  var input = $("search-input"), query = input.value.trim();
  var party = !!s.partyMode, type = searchState.type, music = type === "music";
  var label = ((s.searchTypeOptions || []).find(t => t.id === type) || {label:"歌曲"}).label;
  input.placeholder = party ? "输入歌名或歌手搜索点歌" : music ? "输入歌名或歌手" : "输入" + label + "名称";
  var submitted = !!query && searchState.submitted === query;
  var generation = searchState.generation;
  var current = submitted && generation != null && generation === s.searchGeneration &&
    type === s.searchType && query === s.searchTerm;
  var pending = submitted && (searchState.pending || (generation != null && s.searchGeneration < generation));
  var songs = current && music ? s.searchResults || [] : [];
  var entities = current && !music && !party ? s.searchEntities || [] : [];
  var visibleCount = music ? songs.length : entities.length;
  var searchable = searchSources(s);
  var needsSource = !searchable.length;
  $("search-sources").hidden = party || !needsSource;
  var suggestions = $("search-suggestions");
  var content = "";
  if (!query && !party && !needsSource){
    var sameScope = searchState.sources.length === (s.searchSources || []).length &&
      searchState.sources.every(id => s.searchSources.includes(id));
    var hot = sameScope && s.searchHot && s.searchHot[type];
    if (hot && hot.length) content += '<h2>' + esc(label) + '热搜</h2><div>' + hot.map(item =>
      '<button type="button" data-query="' + esc(item.keyword) + '">' + esc(item.title) + '</button>').join("") + '</div>';
    if (type === "artist" && s.queueSize){
      var artists = Array.from(new Set([s.artist].concat((s.queueSongs || []).map(song => song.artist))))
        .filter(name => name && name.trim() && name !== "未知歌手").slice(0, 6);
      if (artists.length) content += '<h2>队列中的歌手</h2><div>' + artists.map(name =>
        '<button type="button" data-query="' + esc(name) + '">' + esc(name) + '</button>').join("") + '</div>';
    }
  }
  if (searchState.suggestions !== content) {
    searchState.suggestions = content;
    suggestions.innerHTML = content;
  }
  suggestions.hidden = !content;
  var total = current ? s.searchResultCount || 0 : 0;
  $("search-result-count").textContent = total ? total + (music ? " 首" : " 条") : "";
  var busy = pending || (current && s.searchBusy);
  var empty = current && !busy && !total && !s.searchHasMore;
  var searchError = empty ? s.searchError : "";
  var filtered = searchState.sources.length > 0 && searchState.sources.length < searchable.length;
  $("search-all-sources").hidden = !empty || !!searchError || !filtered;
  var message = needsSource ? "暂无支持搜索的音源" : !query ? (party ? "输入歌名或歌手开始点歌" : "搜索" + label) :
    !submitted ? "提交后搜索" + label : busy ? "正在搜索「" + query + "」…" :
    !current ? "设备上的结果已更新，请重新搜索" :
    !total && s.searchHasMore ? "本页暂无结果" :
    searchError ? "搜索未完成，请重试" : !total && filtered ? "在已选音源中没有找到" + label :
    !total ? "没有找到" + label + "，试试其他关键词或音源" :
    !music ? (type === "artist" ? "点击歌手查看作品" : "点击" + label + "查看曲目") :
    !party ? "点击歌曲播放" : s.radioActive ? "点歌排在电台推荐之前" :
    s.mode === "repeat_one" ? "当前单曲循环，点歌后需切歌才会播放" : "点歌排到队尾，插播排到下一首";
  if (total > visibleCount) message += "（手机显示前 " + visibleCount + (music ? " 首" : " 条") + "）";
  if ($("search-result-status").textContent !== message) $("search-result-status").textContent = message;
  var signature = JSON.stringify([party, generation, type, songs, entities, s.queueIndex, s.nextQueuePosition, s.queueSize]);
  if (signature !== searchState.searchResultsSignature){
    var box = $("search-results"), existing = new Map();
    var oldFocus = document.activeElement, hadFocus = box.contains(oldFocus);
    Array.from(box.children).forEach(function(row){ existing.set(row.getAttribute("data-key"), row); });
    entities.forEach(function(item, index){
      var row = existing.get(item.key);
      if (!row || !row.hasAttribute("data-entity-index")){
        if (row) row.remove();
        row = document.createElement("button");
        row.type = "button";
        row.className = "search-result search-entity" + (type === "artist" ? " artist-result" : "");
        row.setAttribute("data-key", item.key);
      }
      row.setAttribute("data-entity-index", String(index));
      row.setAttribute("data-result-generation", String(generation));
      var itemSignature = JSON.stringify(item);
      if (row.getAttribute("data-signature") !== itemSignature){
        var subtitle = [type !== "artist" && item.artist !== item.title && item.artist, item.source].filter(Boolean).join(" · ");
        row.innerHTML = trackCover(item) + '<span class="result-copy"><span class="result-head"><strong>'
          + esc(item.title) + '</strong></span><span class="result-sub">' + platformIcon(item.platformIcon)
          + '<span class="result-meta-text">' + esc(subtitle) + '</span></span></span>'
          + '<svg class="feed-playlist-chev" viewBox="0 0 24 24" aria-hidden="true"><path d="M9 6l6 6-6 6"/></svg>';
        row.setAttribute("data-signature", itemSignature);
      }
      if (box.children[index] !== row) box.insertBefore(row, box.children[index] || null);
      existing.delete(item.key);
    });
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
      button.setAttribute("data-result-generation", String(Number(s.searchGeneration || 0)));
      button.setAttribute("aria-label", (party ? "点歌：" : "播放：") + song.title + "，" + song.artist);
      if (party){
        var acts = row.querySelectorAll("[data-party-queue]");
        for (var a = 0; a < acts.length; a++){
          acts[a].setAttribute("data-result-key", song.key);
          acts[a].setAttribute("data-result-title", song.title || "");
          acts[a].setAttribute("data-result-generation", String(Number(s.searchGeneration || 0)));
        }
      } else {
        var more = row.lastElementChild as HTMLElement;
        var placements = queuePlacements(s, song.queuePosition);
        more.hidden = !!song.current || (!placements.next && !placements.last);
        more.setAttribute("data-song-actions", song.key);
        more.setAttribute("aria-label", song.title + "，更多操作");
      }
      var rowSignature = JSON.stringify([party, song, index]);
      if (row.getAttribute("data-signature") !== rowSignature){
        var badges = '';
        if (song.vip) badges += '<i class="rbadge">VIP</i>';
        if (song.qualityBadge) badges += '<i class="rbadge">' + esc(song.qualityBadge) + '</i>';
        if (song.mv) badges += '<i class="rbadge">MV</i>';
        var subParts: string[] = [];
        subParts.push(esc(song.artist || '未知歌手'));
        if (song.album) subParts.push(esc(song.album));
        if (song.source) subParts.push(esc(song.source));
        button.innerHTML = trackCover(song)
          + '<span class="result-copy">'
          + '<span class="result-head"><strong>' + esc(song.title) + '</strong>' + badges + '</span>'
          + '<span class="result-sub">'
          + platformIcon(song.platformIcon)
          + (song.current ? '<span class="result-current">' + (s.playing ? '正在播放' : '当前曲目') + '</span><span class="result-dot">·</span>' : '')
          + '<span class="result-meta-text">' + subParts.join(' · ') + '</span>'
          + (song.duration ? '<span class="result-duration">' + esc(song.duration) + '</span>' : '')
          + '</span></span>';
        row.setAttribute("data-signature", rowSignature);
      }
      if (box.children[index] !== row) box.insertBefore(row, box.children[index] || null);
      existing.delete(song.key);
    });
    existing.forEach(function(row){ row.remove(); });
    if (hadFocus && !oldFocus.isConnected) $("search-input").focus({preventScroll:true});
    searchState.searchResultsSignature = signature;
  }
  $("search-results").querySelectorAll(".result-current").forEach(function(node){ node.textContent = s.playing ? "正在播放" : "当前曲目"; });
  $("search-retry").hidden = !searchError && !(submitted && !current && !pending);
  $("search-retry").disabled = !!busy;
  $("search-more").hidden = !current || !s.searchHasMore || visibleCount >= 200;
  $("search-more").disabled = !!busy;
  $("search-more").textContent = busy ? "正在加载…" : "加载更多";
}

interface PartyFeedbackButton extends HTMLButtonElement {
  _partyTimer?: number;
}

export function queuePartyTrack(row: HTMLElement, key: string, generation: string, placement: string, title: string, feedbackBtn: PartyFeedbackButton){
  if (!row || row.dataset.partyBusy === "1") return;
  row.dataset.partyBusy = "1";
  var buttons = Array.from(row.querySelectorAll("button"));
  buttons.forEach(function(b){ b.setAttribute("aria-disabled", "true"); });
  var originalText = placement === "next" ? "插播" : "点歌";
  send("queueSearchResult", JSON.stringify({
    key:key,
    generation:Number(generation),
    placement:placement,
    guest:searchState.partyGuestName
  }), function(res){
    var ahead = res && typeof res.songsAhead === "number" ? res.songsAhead : null;
    if (res && res.alreadyQueued) {
      toast("已点过：《" + title + "》" + (res.waitLabel ? " · " + res.waitLabel : ""));
    } else if (ahead != null && ahead < 0) {
      toast("立即播放：《" + title + "》");
    } else if (res && res.waitLabel) {
      toast((placement === "next" && ahead === 0 ? "已插播" : "已点歌") + "：《" + title + "》 · " + res.waitLabel);
    } else if (ahead === 0) {
      toast("下一首播放：《" + title + "》");
    } else if (ahead != null && ahead > 0) {
      toast("已点歌：《" + title + "》（前面还有 " + ahead + " 首）");
    } else {
      toast("已加入队列：" + title);
    }
    if (feedbackBtn && feedbackBtn.isConnected){
      feedbackBtn.textContent = res && res.alreadyQueued ? "已点过 ✓" : (ahead != null && ahead < 0)
        ? "正在播放 ✓"
        : ahead === 0
          ? "下一首 ✓"
          : (ahead != null && ahead > 0)
            ? ("排第 " + (ahead + 1) + " 位 ✓")
            : "已加入 ✓";
      clearTimeout(feedbackBtn._partyTimer);
      feedbackBtn._partyTimer = setTimeout(function(){
        if (feedbackBtn.isConnected) feedbackBtn.textContent = originalText;
      }, 1200);
    }
  }).then(function(){
    delete row.dataset.partyBusy;
    buttons.forEach(function(b){ b.removeAttribute("aria-disabled"); });
  });
}
