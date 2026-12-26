import { bindDetailEvents } from "../views/detail";
import { send } from "../api/client";
import { closeSheet, openOverlayHistory, restoreMainScroll } from "../sheets/modal";
import { navigationState, savePartyGuest, searchState, sessionState, sheetsState, sourcesState } from "../store/state";
import { $ } from "../views/dom";
import { landFromLink, showTab, visibleTabNames } from "../views/player";
import { applySourcesFold } from "../views/sources";

export function bindNavigationEvents() {
  $("mini-open").addEventListener("click", function(){ $("tab-play").click(); });
  $("idle-search").addEventListener("click", function(){ $("tab-search").click(); });
  bindDetailEvents();
  $("party-guest-pill").addEventListener("click", function(){
    $("party-guest-pill").hidden = true;
    $("party-guest-edit").hidden = false;
    var inp = $("party-guest-input");
    inp.value = searchState.partyGuestName;
    inp.focus();
    try { inp.setSelectionRange(0, inp.value.length); } catch (e) {}
  });
  function closePartyGuestEdit(){
    savePartyGuest($("party-guest-input").value);
    $("party-guest-edit").hidden = true;
    $("party-guest-pill").hidden = false;
  }
  $("party-guest-edit").addEventListener("submit", function(e){
    e.preventDefault();
    closePartyGuestEdit();
  });
  $("party-guest-input").addEventListener("blur", function(){
    setTimeout(function(){
      if (!$("party-guest-edit").hidden && document.activeElement !== $("party-guest-save")) closePartyGuestEdit();
    }, 120);
  });

  document.querySelectorAll(".tab").forEach(function(button){
    button.addEventListener("click", function(){
      /* 人自己选了标签，之后电视换页不该再把手机这边挪走；这个选择刷新后也保留。 */
      navigationState.tabChosen = true;
      showTab(button.getAttribute("data-tab"));
      try { history.replaceState(null, "", "#" + navigationState.tab); } catch (e) {}
    });
  });

  document.querySelector<HTMLElement>(".tabs").addEventListener("keydown", function(event){
    var activeTabs = visibleTabNames();
    var index = activeTabs.indexOf(navigationState.tab), next = index;
    if (event.key === "ArrowRight") next = Math.min(index + 1, activeTabs.length - 1);
    else if (event.key === "ArrowLeft") next = Math.max(index - 1, 0);
    else if (event.key === "Home") next = 0;
    else if (event.key === "End") next = activeTabs.length - 1;
    else return;
    event.preventDefault();
    $("tab-" + activeTabs[next]).click();
    $("tab-" + activeTabs[next]).focus({preventScroll:true});
  });
  $("sources-fold").addEventListener("click", function(){
    sourcesState.sourcesOpen = !sourcesState.sourcesOpen;
    try { sessionStorage.setItem("prism-sources-open", sourcesState.sourcesOpen ? "1" : "0"); } catch (e) {}
    applySourcesFold();
  });

  document.querySelector(".shell").addEventListener("pointerdown", function(event){
    var target = event.target as Element;
    var trigger = target && target.closest ? target.closest<HTMLElement>("button, summary, a") : null;
    if (trigger) navigationState.lastShellTrigger = trigger;
  }, true);

  window.addEventListener("hashchange", function(){ if (landFromLink()) sessionState.booted = true; });

  window.addEventListener("popstate", function(){
    var popScroll = navigationState.pendingPopScroll;
    navigationState.pendingPopScroll = null;
    if (navigationState.overlayBackPending){
      navigationState.overlayBackPending = false;
      restoreMainScroll(popScroll);
      var next = navigationState.pendingOverlayOpen;
      navigationState.pendingOverlayOpen = null;
      if (next) next();
      else requestAnimationFrame(function(){ restoreMainScroll(popScroll); });
      return;
    }
    var confirmation = $("confirm-action") as HTMLDialogElement;
    var confirming = confirmation.open;
    if (confirming) confirmation.close("cancel");
    if (navigationState.overlayHistoryId === null || (history.state && history.state.prismOverlay === navigationState.overlayHistoryId)) return;
    navigationState.overlayHistoryId = null;
    // 这次返回只取消确认框，补回底层抽屉的历史记录。
    if (confirming){ openOverlayHistory(); return; }
    if (!$("plugin-replacement").hidden){
      if (sessionState.snapshot && sessionState.snapshot.importBusy){ openOverlayHistory(); return; }
      if (sessionState.snapshot && sessionState.snapshot.pluginReplacement) send("importCancel", sessionState.snapshot.pluginReplacement.id).then(function(result){
        if (!result.ok && !$("plugin-replacement").hidden) openOverlayHistory();
      });
    } else if (sheetsState.sheetOpen) closeSheet(true);
  });
}
