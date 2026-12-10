import { send } from "../api/client";
import type { RemoteSnapshot } from "../api/snapshot";
import { hostName, searchState } from "../store/state";
import { $, esc, toast } from "./dom";

export function renderFilters(s: RemoteSnapshot){
  var types = s.searchTypeOptions || [];
  var enabled = (s.sources || []).filter(function(item){ return item.enabled; });
  var chosen = s.searchSources || [];
  var signature = JSON.stringify([s.searchType, types.map(function(t){ return t.id; }), chosen, enabled.map(function(i){ return i.id; })]);
  if (signature === searchState.filtersSignature) return;
  searchState.filtersSignature = signature;
  var type = types.filter(function(t){ return t.id === s.searchType; })[0] || types[0];
  $("pick-type-text").textContent = type ? type.label : "歌曲";
  $("pick-type").disabled = !types.length;
  $("pick-sources-text").textContent = chosen.length ? String(chosen.length) + " 个" : "全部";
  $("pick-sources").disabled = !enabled.length;
  $("pick-sources").classList.toggle("narrow", chosen.length > 0);
  $("sources-hint").textContent = enabled.length + " 启用 / " + (s.sources || []).length + " 个";
}

export function renderSearchResults(s: RemoteSnapshot){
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
