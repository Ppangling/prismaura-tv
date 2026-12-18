import { poll, send, submitAction } from "../api/client";
import { openSourceConfig, removeSource, showSourceDetail, showSubscriptionsSheet } from "../sheets/modal";
import { cloudState, sessionState, sourcesState } from "../store/state";
import { $, toast, confirmAction } from "../views/dom";
import { openAccountFeed } from "../views/account-feeds";
import { renderFilters } from "../views/search";
import { applySourcesFold, renderSources } from "../views/sources";

export function commitSourceOrder(orderedIds: string[]){
  if (!sessionState.snapshot || !orderedIds || orderedIds.length <= 1) return;
  var prevSources = (sessionState.snapshot.sources || []).slice();
  var currentIds = prevSources.map(function(item){ return item.id; });
  if (JSON.stringify(currentIds) === JSON.stringify(orderedIds)) return;
  var byId: Record<string, typeof prevSources[number]> = {};
  prevSources.forEach(function(item){ byId[item.id] = item; });
  var next: typeof prevSources = [];
  orderedIds.forEach(function(id){ if (byId[id]){ next.push(byId[id]); delete byId[id]; } });
  prevSources.forEach(function(item){ if (byId[item.id]) next.push(item); });
  sessionState.snapshot.sources = next;
  sourcesState.sourcesSignature = "";
  renderSources(sessionState.snapshot.sources);
  send("sourceReorder", JSON.stringify(orderedIds), function(){
    toast("已保存音源顺序");
    poll();
  }).then(function(res){
    if ((!res || !res.ok) && sessionState.snapshot){
      sessionState.snapshot.sources = prevSources;
      sourcesState.sourcesSignature = "";
      renderSources(sessionState.snapshot.sources);
    }
  });
}

export function bindSourcesEvents() {
  $("sources").addEventListener("click", function(event){
    var target = event.target as Element;
    var feedButton = target.closest<HTMLButtonElement>("button[data-feed]");
    if (feedButton){
      var feedHost = feedButton.closest(".src");
      if (!feedHost) return;
      var feedSourceId = feedHost.getAttribute("data-id");
      var feedSource = null;
      ((sessionState.snapshot && sessionState.snapshot.sources) || []).forEach(function(entry){ if (entry.id === feedSourceId) feedSource = entry; });
      if (feedSource) openAccountFeed(feedSource, feedButton.getAttribute("data-feed"));
      return;
    }
    var button = target.closest<HTMLButtonElement | HTMLInputElement>("[data-act]");
    if (!button || button.disabled) return;
    var host = button.closest(".src");
    if (!host) return;
    var id = host.getAttribute("data-id");
    var source = null;
    ((sessionState.snapshot && sessionState.snapshot.sources) || []).forEach(function(entry){ if (entry.id === id) source = entry; });
    if (!source) return;
    var action = button.getAttribute("data-act");
    if (action === "batch-toggle"){
      if (sourcesState.batchSelected[id]) delete sourcesState.batchSelected[id];
      else sourcesState.batchSelected[id] = true;
      sourcesState.sourcesSignature = "";
      if (sessionState.snapshot) renderSources(sessionState.snapshot.sources || []);
      return;
    }
    if (action === "toggle"){
      var prevEnabled = !!source.enabled;
      var toggle = button as HTMLInputElement;
      var nextEnabled = toggle.checked;
      button.classList.add("busy");
      host.classList.toggle("off", !nextEnabled);
      submitAction(button, "sourceToggle", id, $("sources-result"), function(){
        source.enabled = nextEnabled;
        delete cloudState.cloudPlaylists[id]; cloudState.cloudSignature = "";
        if (sessionState.snapshot) renderFilters(sessionState.snapshot);
      }).then(function(result){
        button.classList.remove("busy");
        if (!result || !result.ok){
          toggle.checked = prevEnabled;
          host.classList.toggle("off", !prevEnabled);
        }
        poll();
      });
    }
    else if (action === "menu") showSourceDetail(id);
    else if (action === "pin") submitAction(button, "sourcePinVersion", id, $("sources-result"));
    else if (action === "account") submitAction(button, "sourceAccountRefresh", id, $("sources-result"), function(){ delete cloudState.cloudPlaylists[id]; cloudState.cloudSignature = ""; });
    else if (action === "update") submitAction(button, "sourceUpdate", id, $("sources-result"), function(){ delete cloudState.cloudPlaylists[id]; cloudState.cloudSignature = ""; });
    else if (action === "config") openSourceConfig(source);
    else if (action === "remove"){
      confirmAction("移除音源", "删除音源「" + source.name + "」？收藏与播放记录不会受影响", function(){
        removeSource(source);
      });
    }
  });

  $("sources-subs-btn").addEventListener("click", showSubscriptionsSheet);
  $("sources-update").addEventListener("click", function(){ submitAction(this, "sourcesUpdate", "", $("sources-result")); });
  function rerenderSources(){
    sourcesState.sourcesSignature = "";
    if (sessionState.snapshot) renderSources(sessionState.snapshot.sources || []);
  }
  function selectedBatchIds(){
    var list = (sessionState.snapshot && sessionState.snapshot.sources) || [];
    return list.filter(function(s){ return !!sourcesState.batchSelected[s.id]; }).map(function(s){ return s.id; });
  }
  function runBatchAction(btn: HTMLButtonElement, action: string, ids: string[]){
    if (!ids.length) return;
    submitAction(btn, "sourceBatch", JSON.stringify({action: action, ids: ids}), $("sources-result"), function(){
      ids.forEach(function(id){ delete cloudState.cloudPlaylists[id]; });
      cloudState.cloudSignature = "";
      if (action === "remove") sourcesState.batchSelected = {};
      rerenderSources();
      if (sessionState.snapshot) renderFilters(sessionState.snapshot);
    }).then(function(){ poll(); });
  }
  var batchBtn = $("sources-batch-btn");
  if (batchBtn) batchBtn.addEventListener("click", function(){
    sourcesState.batchMode = true;
    sourcesState.batchSelected = {};
    sourcesState.openConfig = null;
    sourcesState.sourcesOpen = true;
    try { sessionStorage.setItem("prism-sources-open", "1"); } catch (e) {}
    applySourcesFold();
    rerenderSources();
  });
  var batchDone = $("sources-batch-done");
  if (batchDone) batchDone.addEventListener("click", function(){
    sourcesState.batchMode = false;
    sourcesState.batchSelected = {};
    rerenderSources();
  });
  var batchAll = $("sources-batch-all");
  if (batchAll) batchAll.addEventListener("click", function(){
    var list = (sessionState.snapshot && sessionState.snapshot.sources) || [];
    var selCount = selectedBatchIds().length;
    sourcesState.batchSelected = {};
    if (selCount < list.length){
      list.forEach(function(s){ sourcesState.batchSelected[s.id] = true; });
    }
    rerenderSources();
  });
  var batchDisabled = $("sources-batch-disabled");
  if (batchDisabled) batchDisabled.addEventListener("click", function(){
    var list = (sessionState.snapshot && sessionState.snapshot.sources) || [];
    sourcesState.batchSelected = {};
    list.forEach(function(s){ if (!s.enabled) sourcesState.batchSelected[s.id] = true; });
    rerenderSources();
  });
  var batchEnable = $("sources-batch-enable") as HTMLButtonElement;
  if (batchEnable) batchEnable.addEventListener("click", function(){
    var list = (sessionState.snapshot && sessionState.snapshot.sources) || [];
    var ids = list.filter(function(s){ return !!sourcesState.batchSelected[s.id] && !s.enabled; }).map(function(s){ return s.id; });
    runBatchAction(this, "enable", ids);
  });
  var batchDisable = $("sources-batch-disable") as HTMLButtonElement;
  if (batchDisable) batchDisable.addEventListener("click", function(){
    var list = (sessionState.snapshot && sessionState.snapshot.sources) || [];
    var ids = list.filter(function(s){ return !!sourcesState.batchSelected[s.id] && !!s.enabled; }).map(function(s){ return s.id; });
    runBatchAction(this, "disable", ids);
  });
  var batchRemove = $("sources-batch-remove") as HTMLButtonElement;
  if (batchRemove) batchRemove.addEventListener("click", function(){
    var ids = selectedBatchIds();
    if (!ids.length) return;
    confirmAction("批量移除", "移除已选的 " + ids.length + " 个音源？歌单、收藏和播放记录不会受影响", function(){
      runBatchAction(batchRemove, "remove", ids);
    });
  });

  (function initSourceDragReorder(){
    var container = $("sources");
    if (!container) return;
    var active: {
      row: HTMLElement;
      flat: HTMLElement;
      handle: HTMLSpanElement;
      pointerId: number;
      startY: number;
      startOrder: string[];
    } | null = null;
    function finishDrag(commit){
      if (!active) return;
      var row = active.row;
      var flat = active.flat;
      var handle = active.handle;
      var pid = active.pointerId;
      var startOrder = active.startOrder;
      active = null;
      sourcesState.sourceDragging = false;
      row.classList.remove("dragging");
      row.style.transform = "";
      try { if (handle && handle.releasePointerCapture) handle.releasePointerCapture(pid); } catch (e) {}
      if (commit && flat){
        var nextOrder = Array.from(flat.querySelectorAll(".src")).map(function(node){ return node.getAttribute("data-id"); });
        if (JSON.stringify(nextOrder) !== JSON.stringify(startOrder)){
          commitSourceOrder(nextOrder);
        } else if (sessionState.snapshot){
          sourcesState.sourcesSignature = "";
          renderSources(sessionState.snapshot.sources);
        }
      } else if (sessionState.snapshot){
        sourcesState.sourcesSignature = "";
        renderSources(sessionState.snapshot.sources);
      }
    }
    container.addEventListener("pointerdown", function(event){
      var target = event.target as Element;
      var handle = target.closest<HTMLSpanElement>("[data-drag-handle]");
      if (!handle || sourcesState.openConfig) return;
      var row = handle.closest<HTMLElement>(".src");
      var flat = row && row.parentElement;
      if (!row || !flat || flat.querySelectorAll(".src").length <= 1) return;
      event.preventDefault();
      sourcesState.sourceDragging = true;
      row.classList.add("dragging");
      try { if (handle.setPointerCapture) handle.setPointerCapture(event.pointerId); } catch (e) {}
      active = {
        row: row,
        flat: flat,
        handle: handle,
        pointerId: event.pointerId,
        startY: event.clientY,
        startOrder: Array.from(flat.querySelectorAll(".src")).map(function(node){ return node.getAttribute("data-id"); })
      };
    });
    container.addEventListener("pointermove", function(event){
      if (!active || event.pointerId !== active.pointerId) return;
      event.preventDefault();
      var dy = event.clientY - active.startY;
      active.row.style.transform = "translateY(" + dy + "px)";
      var rowRect = active.row.getBoundingClientRect();
      var rowMid = rowRect.top + rowRect.height / 2;
      var prev = active.row.previousElementSibling;
      if (prev && prev.classList.contains("src")){
        var prevRect = prev.getBoundingClientRect();
        if (rowMid < prevRect.top + prevRect.height / 2){
          active.flat.insertBefore(active.row, prev);
          active.startY -= prevRect.height;
          active.row.style.transform = "translateY(" + (event.clientY - active.startY) + "px)";
          return;
        }
      }
      var next = active.row.nextElementSibling;
      if (next && next.classList.contains("src")){
        var nextRect = next.getBoundingClientRect();
        if (rowMid > nextRect.top + nextRect.height / 2){
          active.flat.insertBefore(next, active.row);
          active.startY += nextRect.height;
          active.row.style.transform = "translateY(" + (event.clientY - active.startY) + "px)";
        }
      }
    });
    container.addEventListener("pointerup", function(event){
      if (active && event.pointerId === active.pointerId) finishDrag(true);
    });
    container.addEventListener("pointercancel", function(event){
      if (active && event.pointerId === active.pointerId) finishDrag(false);
    });
  })();
}
