import { poll, send, sendControl } from "../api/client";
import { showMode, showQuality, showQueue, showSongActions, showSources, openSheet, closeSheet } from "../sheets/modal";
import { showLyricSearch, showLyricSources } from "../sheets/lyric-search";
import { displayedPosition } from "../store/playback-clock";
import { playbackState, searchState, sessionState } from "../store/state";
import { bindArtworkEvents } from "../views/artwork";
import { openSearchSubject } from "../views/account-feeds";
import { $, toast, confirmAction } from "../views/dom";
import { canSeek, measureTitle, ratioAt, seekTo, setTitleExpanded, startProgress } from "../views/player";
import { changeSearchFilters, queuePartyTrack, submitSearch } from "../views/search";

export function bindControlsEvents() {
  $("title-toggle").addEventListener("click", function(){
    setTitleExpanded(this.getAttribute("aria-expanded") !== "true");
  });
  window.addEventListener("resize", measureTitle);

  $("party-queue-list").addEventListener("click", function(event){
    var target = event.target as Element;
    var page = target.closest<HTMLButtonElement>("[data-party-page]");
    if (page) {
      send("queuePage", page.dataset.partyPage);
      return;
    }
    var del = target.closest<HTMLButtonElement>("[data-party-remove-index]");
    if (!del || del.getAttribute("aria-disabled") === "true") return;
    var index = Number(del.getAttribute("data-party-remove-index"));
    var key = del.getAttribute("data-party-remove-key") || "";
    var entryId = del.getAttribute("data-party-remove-entry") || "";
    var title = del.getAttribute("data-party-remove-title") || "歌曲";
    confirmAction("撤回点歌", "确定撤回「" + title + "」？", function(){
      del.setAttribute("aria-disabled", "true");
      send("queueRemove", JSON.stringify({index: index, key: key, entryId: entryId}), function(){
        toast("已撤回点歌：" + title);
      }).then(function(res){
        if ((!res || !res.ok) && del.isConnected) del.removeAttribute("aria-disabled");
      });
    });
  });

  $("prev").addEventListener("click", function(){ sendControl("prev", "prev"); });

  $("search-results").addEventListener("click", function(event){
    var target = event.target as Element;
    var entity = target.closest<HTMLButtonElement>("[data-entity-index]");
    if (entity){
      openSearchSubject(Number(entity.getAttribute("data-entity-index")), Number(entity.getAttribute("data-result-generation")), entity.getAttribute("data-key"));
      return;
    }
    var partyBtn = target.closest<HTMLButtonElement>("[data-party-queue]");
    if (partyBtn){
      queuePartyTrack(
        partyBtn.closest<HTMLElement>(".search-hit"),
        partyBtn.getAttribute("data-result-key"),
        partyBtn.getAttribute("data-result-generation"),
        partyBtn.getAttribute("data-party-queue"),
        partyBtn.getAttribute("data-result-title") || "歌曲",
        partyBtn
      );
      return;
    }
    var actions = target.closest<HTMLButtonElement>("[data-song-actions]");
    if (actions){ showSongActions(actions.getAttribute("data-song-actions")); return; }
    var button = target.closest<HTMLButtonElement>("[data-result-key]");
    if (!button) return;
    if (sessionState.snapshot && sessionState.snapshot.partyMode){
      var hitRow = button.closest<HTMLElement>(".search-hit");
      queuePartyTrack(
        hitRow,
        button.getAttribute("data-result-key"),
        button.getAttribute("data-result-generation"),
        "last",
        button.getAttribute("data-result-title") || "歌曲",
        hitRow && hitRow.querySelector<HTMLButtonElement>('[data-party-queue="last"]')
      );
      return;
    }
    send("playSearchResult", JSON.stringify({key:button.getAttribute("data-result-key"),generation:Number(button.getAttribute("data-result-generation"))}));
  });
  $("search-retry").addEventListener("click", function(){
    submitSearch();
  });
  $("search-all-sources").addEventListener("click", function(){
    changeSearchFilters(searchState.type, []);
  });
  $("search-more").addEventListener("click", function(){ submitSearch(false, true); });
  $("next").addEventListener("click", function(){ sendControl("next", "next"); });
  $("play").addEventListener("click", function(){ sendControl("play", "playPause"); });
  $("fav").addEventListener("click", function(){
    if (playbackState.pendingControls.has("fav")) return;
    var s = sessionState.snapshot;
    var key = (s && s.songKey) || "";
    playbackState.pendingFavToggle = { key: key, from: !!(s && s.favorite), at: performance.now() };
    var payload = s ? JSON.stringify({ key: key, entryId: s.queueEntryId || "", mvActive: !!s.mvActive }) : "";
    var req = sendControl("fav", "favorite", payload);
    if (req) req.then(function(res){
      if (!res || !res.ok) playbackState.pendingFavToggle = null;
    });
  });
  $("fav").addEventListener("animationend", function(event){
    var name = event && event.animationName;
    if (name === "favPop" || name === "favUnpop"){
      $("fav").classList.remove("fav-pop", "fav-unpop");
      clearTimeout(playbackState.favAnimTimer);
      playbackState.favAnimTimer = 0;
    }
  });
  $("quality").addEventListener("click", showQuality);
  $("mode").addEventListener("click", showMode);
  $("mini-play").addEventListener("click", function(){ $("play").click(); });
  $("mini-queue").addEventListener("click", function(){
    if (sessionState.snapshot.partyMode) $("tab-play").click();
    else showQueue(true);
  });
  $("queue").addEventListener("click", function(){ showQueue(true); });
  if ($("next-up-bar")) $("next-up-bar").addEventListener("click", function(){ showQueue(true); });
  bindArtworkEvents();
  document.addEventListener("keydown", function(event){
    if (event.key === "Tab" || event.key === "ArrowUp" || event.key === "ArrowDown" || event.key === "ArrowLeft" || event.key === "ArrowRight"){
      document.body.setAttribute("data-kbd", "true");
    }
  }, true);
  document.addEventListener("pointerdown", function(){
    document.body.removeAttribute("data-kbd");
  }, true);
  document.addEventListener("touchstart", function(){
    document.body.removeAttribute("data-kbd");
  }, true);
  $("play-options").addEventListener("click", function(){
    openSheet("播放选项", "", "playback-actions");
  });
  $("pick-lyrics").addEventListener("click", showLyricSources);
  $("lyric-source-btn").addEventListener("click", showLyricSources);
  $("find-lyrics").addEventListener("click", showLyricSearch);
  $("mv").addEventListener("click", function(){
    var s = sessionState.snapshot;
    sendControl("mv", s && (s.mvActive || s.mvResolving) ? "closeMv" : "openMv");
  });
  $("mv-restart").addEventListener("click", function(){ sendControl("mv-restart", "mvRestart"); });
  $("mv-loop").addEventListener("click", function(){ sendControl("mv-loop", "mvLoop"); });
  $("mv-speed").addEventListener("click", function(){ sendControl("mv-speed", "mvSpeed"); });
  $("mv-fill").addEventListener("click", function(){ sendControl("mv-fill", "mvFill"); });
  $("player-btn").addEventListener("click", function(){
    closeSheet();
    sendControl("player-btn", sessionState.snapshot && sessionState.snapshot.playerOpen && !sessionState.snapshot.mvActive ? "closePlayer" : "player");
  });
  $("pick-type").addEventListener("click", function(event){
    var button = (event.target as Element).closest("[data-search-type]");
    if (!button || button.getAttribute("aria-pressed") === "true") return;
    changeSearchFilters(button.getAttribute("data-search-type"), searchState.sources);
  });
  $("pick-sources").addEventListener("click", showSources);

  $("seek").addEventListener("pointerdown", function(event){
    if (!canSeek()) return;
    playbackState.dragging = true;
    playbackState.dragRatio = ratioAt(event);
    startProgress();
    this.setPointerCapture(event.pointerId);
  });
  $("seek").addEventListener("pointermove", function(event){
    if (!playbackState.dragging) return;
    playbackState.dragRatio = ratioAt(event);
    startProgress();
  });
  $("seek").addEventListener("pointerup", function(event){
    if (!playbackState.dragging) return;
    playbackState.dragging = false;
    if (canSeek()) seekTo(ratioAt(event) * sessionState.snapshot.duration); else startProgress();
  });
  $("seek").addEventListener("pointercancel", function(){ playbackState.dragging = false; startProgress(); });
  $("seek").addEventListener("keydown", function(event){
    if (!canSeek()) return;
    var step = event.key === "ArrowRight" ? 5000 : event.key === "ArrowLeft" ? -5000 : 0;
    var target = event.key === "Home" ? 0 : event.key === "End" ? sessionState.snapshot.duration : displayedPosition(performance.now()) + step;
    if (!step && event.key !== "Home" && event.key !== "End") return;
    event.preventDefault();
    seekTo(target);
  });
}
