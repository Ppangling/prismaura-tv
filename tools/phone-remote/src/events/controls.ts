import { poll, send, sendControl } from "../api/client";
import { showMode, showQuality, showQueue, showSongActions, showSources, openSheet, closeSheet } from "../sheets/modal";
import { showLyricSearch } from "../sheets/lyric-search";
import { displayedPosition } from "../store/playback-clock";
import { playbackState, sessionState } from "../store/state";
import { $, toast } from "../views/dom";
import { canSeek, ratioAt, seekTo, startProgress } from "../views/player";
import { queuePartyTrack } from "../views/search";

export function bindControlsEvents() {
  $("party-queue-list").addEventListener("click", function(event){
    var target = event.target as Element;
    var del = target.closest<HTMLButtonElement>("[data-party-remove-index]");
    if (!del || del.disabled) return;
    var index = Number(del.getAttribute("data-party-remove-index"));
    var key = del.getAttribute("data-party-remove-key") || "";
    var entryId = del.getAttribute("data-party-remove-entry") || "";
    var title = del.getAttribute("data-party-remove-title") || "歌曲";
    if (!confirm("确定移除「" + title + "」？")) return;
    del.disabled = true;
    send("queueRemove", JSON.stringify({index: index, key: key, entryId: entryId}), function(){
      toast("已从歌单移除：" + title);
    }).then(function(res){
      if ((!res || !res.ok) && del.isConnected) del.disabled = false;
    });
  });

  $("prev").addEventListener("click", function(){ sendControl("prev", "prev"); });

  $("search-results").addEventListener("click", function(event){
    var target = event.target as Element;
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
    var term = (sessionState.snapshot && sessionState.snapshot.searchTerm || $("search-input").value || "").trim();
    if (term) send("search", term);
  });
  $("search-more").addEventListener("click", function(){ send("searchMore"); });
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
  var nowCoverImg = $("now-cover-img");
  if (nowCoverImg){
    nowCoverImg.addEventListener("load", function(){
      nowCoverImg.classList.add("loaded");
      var box = $("now-cover");
      if (box){
        box.classList.remove("art-pending");
        box.classList.add("has-art");
      }
    });
    nowCoverImg.addEventListener("error", function(){
      var fallbackUrl = nowCoverImg.getAttribute("data-fallback-src") || "";
      var primaryUrl = nowCoverImg.getAttribute("data-src") || "";
      if (fallbackUrl && fallbackUrl !== primaryUrl && nowCoverImg.getAttribute("data-fallback-used") !== "1"){
        nowCoverImg.setAttribute("data-fallback-used", "1");
        nowCoverImg.classList.remove("loaded");
        var pendingBox = $("now-cover");
        if (pendingBox){
          pendingBox.classList.remove("has-art");
          pendingBox.classList.add("art-pending");
        }
        nowCoverImg.hidden = false;
        nowCoverImg.setAttribute("src", fallbackUrl);
        return;
      }
      nowCoverImg.classList.remove("loaded");
      var box = $("now-cover");
      if (box) box.classList.remove("art-pending", "has-art");
      nowCoverImg.hidden = true;
    });
  }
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
  document.addEventListener("load", function(event){
    var img = event.target as HTMLElement | null;
    if (img && img.tagName === "IMG" && img.parentElement && (img.parentElement.classList.contains("result-cover") || img.parentElement.classList.contains("feed-playlist-mono"))){
      img.classList.add("loaded");
      img.parentElement.classList.remove("art-pending");
      img.parentElement.classList.add("has-art");
    }
  }, true);
  document.addEventListener("error", function(event){
    var img = event.target as HTMLElement | null;
    if (img && img.tagName === "IMG" && img.parentElement && (img.parentElement.classList.contains("result-cover") || img.parentElement.classList.contains("feed-playlist-mono"))){
      img.classList.remove("loaded");
      img.parentElement.classList.remove("art-pending", "has-art");
      img.hidden = true;
    }
  }, true);
  $("play-options").addEventListener("click", function(){
    openSheet("播放选项", "", "playback-actions");
  });
  $("find-lyrics").addEventListener("click", showLyricSearch);
  $("mv").addEventListener("click", function(){ sendControl("mv", sessionState.snapshot && sessionState.snapshot.mvActive ? "closeMv" : "openMv"); });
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
    send("searchType", button.getAttribute("data-search-type"), poll);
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
