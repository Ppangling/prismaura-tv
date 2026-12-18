import { send } from "../api/client";
import type { RemoteSnapshot } from "../api/snapshot";
import { hostName, searchState } from "../store/state";
import { playlistMonogram } from "./cloud";
import { thumbnailImage } from "./artwork";
import { $, esc, toast } from "./dom";

export function renderFilters(s: RemoteSnapshot){
  var types = s.searchTypeOptions || [];
  var enabled = (s.sources || []).filter(function(item){ return item.enabled; });
  var chosen = s.searchSources || [];
  var signature = JSON.stringify([s.searchType, types, chosen, enabled.map(function(i){ return i.id; })]);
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
    button.setAttribute("aria-pressed", String(button.getAttribute("data-search-type") === s.searchType));
  });
  $("pick-sources-text").textContent = chosen.length ? String(chosen.length) + " 个音源" : "全部音源";
  $("pick-sources").disabled = !enabled.length;
  $("pick-sources").classList.toggle("narrow", chosen.length > 0);
  $("sources-hint").textContent = enabled.length + " 启用 / " + (s.sources || []).length + " 个";
}

export function renderSearchResults(s: RemoteSnapshot){
  // 仅在输入框仍显示上次设备查询时同步，保留正在编辑的关键词。
  var input = $("search-input");
  var previous = input.getAttribute("data-term") || "";
  if (previous !== (s.searchTerm || "")){
    if (input.value === previous && document.activeElement !== input) input.value = s.searchTerm || "";
    input.setAttribute("data-term", s.searchTerm || "");
  }
  var party = !!s.partyMode;
  var music = party || s.searchType === "music";
  var songs = music ? s.searchResults || [] : [];
  var needsSource = !party && !(s.sources || []).some(function(item){ return item.enabled; });
  $("search-sources").hidden = !needsSource;
  var suggestions = $("artist-search");
  suggestions.hidden = true;
  if (!s.searchTerm && !party && !needsSource && music && s.queueSize){
    var artists = Array.from(new Set([s.artist].concat((s.queueSongs || []).map(function(song){ return song.artist; }))))
      .filter(function(name){ return name && name.trim() && name !== "未知歌手"; }).slice(0, 6);
    var choices = $("artist-choices");
    var artistKey = JSON.stringify(artists);
    if (choices.getAttribute("data-artists") !== artistKey){
      choices.setAttribute("data-artists", artistKey);
      choices.innerHTML = artists.map(function(name){
        return '<button type="button">' + esc(name) + '</button>';
      }).join("");
    }
    suggestions.hidden = !artists.length;
  }
  var total = s.searchResultCount || 0;
  $("search-result-count").textContent = total ? total + (music ? " 首" : " 条") : "";
  var searchError = !s.searchBusy && !total && s.searchTerm && s.searchError ? String(s.searchError) : "";
  var message = needsSource && !s.searchTerm ? "暂无启用的音源" : !s.searchTerm ? (party ? "输入歌名或歌手开始点歌" : "输入关键词开始搜索") : !music ? "「" + s.searchTerm + "」的结果请在" + hostName(s) + "查看" :
    s.searchBusy ? "正在搜索「" + s.searchTerm + "」…" : total ? (party ? "点歌排到队尾，插播排到下一首" : "点击歌曲播放") :
    searchError ? ("搜索异常：" + searchError) : "没有找到歌曲，可尝试其他关键词或音源";
  if (total > songs.length && music) message += "（手机显示前 " + songs.length + " 首）";
  if ($("search-result-status").textContent !== message) $("search-result-status").textContent = message;
  var signature = JSON.stringify([party, s.searchGeneration, music, songs]);
  if (signature !== searchState.searchResultsSignature){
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
        var more = row.lastElementChild;
        more.setAttribute("data-song-actions", song.key);
        more.setAttribute("aria-label", song.title + "，更多操作");
      }
      var rowSignature = JSON.stringify([party, song, index]);
      if (row.getAttribute("data-signature") !== rowSignature){
        var art = thumbnailImage(song.artwork, song.artworkFallback);
        var mono = esc(playlistMonogram(song.title || ""));
        var coverHtml = '<span class="result-cover' + (art ? ' art-pending' : '') + '" aria-hidden="true"><b class="result-mono">' + mono + '</b>'
          + art
          + '</span>';
        var badges = '';
        if (song.vip) badges += '<i class="rbadge">VIP</i>';
        if (song.qualityBadge) badges += '<i class="rbadge">' + esc(song.qualityBadge) + '</i>';
        if (song.mv) badges += '<i class="rbadge">MV</i>';
        var subParts: string[] = [];
        subParts.push(esc(song.artist || '未知歌手'));
        if (song.album) subParts.push(esc(song.album));
        if (song.source) subParts.push(esc(song.source));
        button.innerHTML = coverHtml
          + '<span class="result-copy">'
          + '<span class="result-head"><strong>' + esc(song.title) + '</strong>' + badges + '</span>'
          + '<span class="result-sub">'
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
  $("search-retry").hidden = !music || !searchError;
  $("search-retry").disabled = !!s.searchBusy;
  $("search-more").hidden = !music || !s.searchHasMore || songs.length >= 200;
  $("search-more").disabled = !!s.searchBusy;
  $("search-more").textContent = s.searchBusy ? "正在加载…" : "加载更多";
}

interface PartyFeedbackButton extends HTMLButtonElement {
  _partyTimer?: number;
}

export function queuePartyTrack(row: HTMLElement, key: string, generation: string, placement: string, title: string, feedbackBtn: PartyFeedbackButton){
  if (!row || row.dataset.partyBusy === "1") return;
  row.dataset.partyBusy = "1";
  var buttons = Array.from(row.querySelectorAll("button"));
  buttons.forEach(function(b){ b.disabled = true; });
  var originalText = feedbackBtn ? feedbackBtn.textContent : "";
  send("queueSearchResult", JSON.stringify({
    key:key,
    generation:Number(generation),
    placement:placement,
    guest:searchState.partyGuestName
  }), function(res){
    var ahead = res && typeof res.songsAhead === "number" ? res.songsAhead : null;
    if (ahead != null && ahead < 0) {
      toast("立即播放：《" + title + "》");
    } else if (ahead === 0) {
      toast("下一首播放：《" + title + "》");
    } else if (ahead != null && ahead > 0) {
      toast("已点歌：《" + title + "》（前面还有 " + ahead + " 首）");
    } else {
      toast((placement === "next" ? "已插播下一首：" : "已点歌：") + title);
    }
    if (feedbackBtn && feedbackBtn.isConnected){
      feedbackBtn.textContent = (ahead != null && ahead < 0)
        ? "正在播放 ✓"
        : ahead === 0
          ? "下一首 ✓"
          : (ahead != null && ahead > 0)
            ? ("排第 " + (ahead + 1) + " 位 ✓")
            : (placement === "next" ? "已插播 ✓" : "已点歌 ✓");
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
