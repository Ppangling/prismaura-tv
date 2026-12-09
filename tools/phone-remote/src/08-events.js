$("party-guest-pill").addEventListener("click", function(){
  $("party-guest-pill").hidden = true;
  $("party-guest-edit").hidden = false;
  var inp = $("party-guest-input");
  inp.value = partyGuestName;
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
    tabChosen = true;
    showTab(button.getAttribute("data-tab"));
    try { history.replaceState(null, "", "#" + tab); } catch (e) {}
  });
});

document.querySelector(".tabs").addEventListener("keydown", function(event){
  var activeTabs = visibleTabNames();
  var index = activeTabs.indexOf(tab), next = index;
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
  sourcesOpen = !sourcesOpen;
  try { sessionStorage.setItem("prism-sources-open", sourcesOpen ? "1" : "0"); } catch (e) {}
  applySourcesFold();
});

document.querySelector(".shell").addEventListener("pointerdown", function(event){
  var trigger = event.target && event.target.closest ? event.target.closest("button, summary, a") : null;
  if (trigger) lastShellTrigger = trigger;
}, true);

window.addEventListener("hashchange", function(){ if (landFromLink()) booted = true; });

window.addEventListener("popstate", function(){
  var popScroll = pendingPopScroll;
  pendingPopScroll = null;
  if (overlayBackPending){
    overlayBackPending = false;
    restoreMainScroll(popScroll);
    var next = pendingOverlayOpen;
    pendingOverlayOpen = null;
    if (next) next();
    else requestAnimationFrame(function(){ restoreMainScroll(popScroll); });
    return;
  }
  if (overlayHistoryId === null || (history.state && history.state.prismOverlay === overlayHistoryId)) return;
  overlayHistoryId = null;
  if (!$("plugin-replacement").hidden){
    if (state && state.importBusy){ openOverlayHistory(); return; }
    if (state && state.pluginReplacement) send("importCancel", state.pluginReplacement.id).then(function(result){
      if (!result.ok && !$("plugin-replacement").hidden) openOverlayHistory();
    });
  } else if (sheetOpen) closeSheet(true);
});

$("cloud-refresh").addEventListener("click", function(){
  var src = activeCloudSource();
  if (!src) return;
  if (src.supportsUserPlaylists){
    loadCloudPlaylists(src.id, false, true);
  } else {
    toast("已刷新云端状态");
  }
  poll();
});
$("cloud-settings").addEventListener("click", function(){
  var src = activeCloudSource();
  jumpToSourceSettings(src && src.id, false);
});
$("cloud-login-nudge-btn").addEventListener("click", function(){
  var list = (state && state.sources) || [];
  var target = list.filter(function(item){ return item.enabled && item.accountFeedNeedsLogin; })[0];
  jumpToSourceSettings(target && target.id, true);
});
$("panel-cloud").addEventListener("click", function(event){
  var srcBtn = event.target.closest("[data-cloud-source]");
  if (srcBtn){
    var nextId = srcBtn.getAttribute("data-cloud-source");
    if (nextId && nextId !== cloudSourceId){
      cloudSourceId = nextId;
      cloudSignature = "";
      if (state){
        var ready = (state.sources || []).filter(function(item){ return item.enabled && item.accountFeedReady; });
        renderCloud(state, ready);
      }
    }
    return;
  }
  var src = activeCloudSource();
  if (!src) return;
  var pickBtn = event.target.closest("[data-cloud-pick]");
  if (pickBtn){
    openAccountFeed(src, pickBtn.getAttribute("data-cloud-pick"));
    return;
  }
  var openSheetBtn = event.target.closest("[data-cloud-open-sheet]");
  if (openSheetBtn){
    var entry = cloudEntryFor(src.id);
    var idx = Number(openSheetBtn.getAttribute("data-cloud-open-sheet"));
    accountFeed = {
      pluginId: src.id,
      pluginName: src.name || src.id,
      kind: "userPlaylists",
      title: "我的歌单",
      isPlaylist: true,
      view: "feed",
      loading: false,
      loadingMore: false,
      error: "",
      token: entry.token,
      page: entry.page,
      isEnd: entry.isEnd,
      items: entry.items.slice(),
      lastAppend: false,
      lastRefresh: false,
      tokenAutoRefreshed: false,
      sheet: null
    };
    openAccountFeedSheet(idx, false);
    return;
  }
  var tvBtn = event.target.closest("[data-cloud-tv-sheet]");
  if (tvBtn && !tvBtn.disabled){
    var tvEntry = cloudEntryFor(src.id);
    tvBtn.disabled = true;
    postFeedAction("accountFeedOpenSheet", {token:tvEntry.token, itemIndex:Number(tvBtn.getAttribute("data-cloud-tv-sheet"))}, 15000).then(function(res){
      if (tvBtn.isConnected) tvBtn.disabled = false;
      if (handleFeedActionExpired(res, src.id)) return;
      toast((res && (res.message || res.error)) || (res && res.ok ? ("已在" + hostName(state) + "打开歌单") : "操作失败"));
      if (res && res.ok) setTimeout(poll, 120);
    });
    return;
  }
  var retryBtn = event.target.closest("[data-cloud-retry]");
  if (retryBtn){
    var rEntry = cloudEntryFor(src.id);
    var retryAppend = !!rEntry.lastAppend && rEntry.items.length > 0 && !rEntry.isEnd;
    var retryRefresh = !retryAppend && (!!rEntry.lastRefresh || rEntry.items.length === 0);
    loadCloudPlaylists(src.id, retryAppend, retryRefresh);
    return;
  }
  var moreBtn = event.target.closest("[data-cloud-more]");
  if (moreBtn){
    loadCloudPlaylists(src.id, true, false);
  }
});

$("sources").addEventListener("click", function(event){
  var feedButton = event.target.closest("button[data-feed]");
  if (feedButton){
    var feedHost = feedButton.closest(".src");
    if (!feedHost) return;
    var feedSourceId = feedHost.getAttribute("data-id");
    var feedSource = null;
    ((state && state.sources) || []).forEach(function(entry){ if (entry.id === feedSourceId) feedSource = entry; });
    if (feedSource) openAccountFeed(feedSource, feedButton.getAttribute("data-feed"));
    return;
  }
  var button = event.target.closest("button[data-act]");
  if (!button || button.disabled) return;
  var host = button.closest(".src");
  if (!host) return;
  var id = host.getAttribute("data-id");
  var source = null;
  ((state && state.sources) || []).forEach(function(entry){ if (entry.id === id) source = entry; });
  if (!source) return;
  var action = button.getAttribute("data-act");
  if (action === "toggle"){
    var prevEnabled = !!source.enabled;
    var nextEnabled = !prevEnabled;
    button.classList.toggle("on", nextEnabled);
    button.classList.add("busy");
    button.setAttribute("aria-pressed", String(nextEnabled));
    host.classList.toggle("off", !nextEnabled);
    submitAction(button, "sourceToggle", id, $("sources-result"), function(){
      source.enabled = nextEnabled;
      delete cloudPlaylists[id]; cloudSignature = "";
      if (state) renderFilters(state);
    }).then(function(result){
      button.classList.remove("busy");
      if (!result || !result.ok){
        button.classList.toggle("on", prevEnabled);
        button.setAttribute("aria-pressed", String(prevEnabled));
        host.classList.toggle("off", !prevEnabled);
      }
      poll();
    });
  }
  else if (action === "menu") showSourceDetail(id);
  else if (action === "pin") submitAction(button, "sourcePinVersion", id, $("sources-result"));
  else if (action === "account") submitAction(button, "sourceAccountRefresh", id, $("sources-result"), function(){ delete cloudPlaylists[id]; cloudSignature = ""; });
  else if (action === "update") submitAction(button, "sourceUpdate", id, $("sources-result"), function(){ delete cloudPlaylists[id]; cloudSignature = ""; });
  else if (action === "config") openSourceConfig(source);
  else if (action === "remove"){
    if (!confirm("删除音源「" + source.name + "」？收藏与播放记录不会受影响")) return;
    removeSource(source);
  }
});

$("panel-sources").addEventListener("toggle", function(event){
  var target = event.target;
  if (target && target.hasAttribute && target.hasAttribute("data-sources-fold")){
    target.dataset.userToggled = "1";
  }
}, true);

$("sources-subs-btn").addEventListener("click", showSubscriptionsSheet);
$("sources-update").addEventListener("click", function(){ submitAction(this, "sourcesUpdate", "", $("sources-result")); });

function commitSourceOrder(orderedIds){
  if (!state || !orderedIds || orderedIds.length <= 1) return;
  var prevSources = (state.sources || []).slice();
  var currentIds = prevSources.map(function(item){ return item.id; });
  if (JSON.stringify(currentIds) === JSON.stringify(orderedIds)) return;
  var byId = {};
  prevSources.forEach(function(item){ byId[item.id] = item; });
  var next = [];
  orderedIds.forEach(function(id){ if (byId[id]){ next.push(byId[id]); delete byId[id]; } });
  prevSources.forEach(function(item){ if (byId[item.id]) next.push(item); });
  state.sources = next;
  sourcesSignature = "";
  renderSources(state.sources);
  send("sourceReorder", JSON.stringify(orderedIds), function(){
    toast("已保存音源顺序");
    poll();
  }).then(function(res){
    if ((!res || !res.ok) && state){
      state.sources = prevSources;
      sourcesSignature = "";
      renderSources(state.sources);
    }
  });
}

(function initSourceDragReorder(){
  var container = $("sources");
  if (!container) return;
  var active = null;
  function finishDrag(commit){
    if (!active) return;
    var row = active.row;
    var flat = active.flat;
    var handle = active.handle;
    var pid = active.pointerId;
    var startOrder = active.startOrder;
    active = null;
    sourceDragging = false;
    row.classList.remove("dragging");
    row.style.transform = "";
    try { if (handle && handle.releasePointerCapture) handle.releasePointerCapture(pid); } catch (e) {}
    if (commit && flat){
      var nextOrder = Array.from(flat.querySelectorAll(".src")).map(function(node){ return node.getAttribute("data-id"); });
      if (JSON.stringify(nextOrder) !== JSON.stringify(startOrder)){
        commitSourceOrder(nextOrder);
      } else if (state){
        sourcesSignature = "";
        renderSources(state.sources);
      }
    } else if (state){
      sourcesSignature = "";
      renderSources(state.sources);
    }
  }
  container.addEventListener("pointerdown", function(event){
    var handle = event.target.closest("[data-drag-handle]");
    if (!handle || openConfig) return;
    var row = handle.closest(".src");
    var flat = row && row.parentElement;
    if (!row || !flat || flat.querySelectorAll(".src").length <= 1) return;
    event.preventDefault();
    sourceDragging = true;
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

$("party-queue-list").addEventListener("click", function(event){
  var del = event.target.closest("[data-party-remove-index]");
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
  var partyBtn = event.target.closest("[data-party-queue]");
  if (partyBtn){
    queuePartyTrack(
      partyBtn.closest(".search-hit"),
      partyBtn.getAttribute("data-result-key"),
      partyBtn.getAttribute("data-result-generation"),
      partyBtn.getAttribute("data-party-queue"),
      partyBtn.getAttribute("data-result-title") || "歌曲",
      partyBtn
    );
    return;
  }
  var actions = event.target.closest("[data-song-actions]");
  if (actions){ showSongActions(actions.getAttribute("data-song-actions")); return; }
  var button = event.target.closest("[data-result-key]");
  if (!button) return;
  if (state && state.partyMode){
    var hitRow = button.closest(".search-hit");
    queuePartyTrack(
      hitRow,
      button.getAttribute("data-result-key"),
      button.getAttribute("data-result-generation"),
      "last",
      button.getAttribute("data-result-title") || "歌曲",
      hitRow && hitRow.querySelector('[data-party-queue="last"]')
    );
    return;
  }
  send("playSearchResult", JSON.stringify({key:button.getAttribute("data-result-key"),generation:Number(button.getAttribute("data-result-generation"))}));
});
$("search-retry").addEventListener("click", function(){
  var term = (state && state.searchTerm || $("search-input").value || "").trim();
  if (term) send("search", term);
});
$("search-more").addEventListener("click", function(){ send("searchMore"); });
$("next").addEventListener("click", function(){ sendControl("next", "next"); });
$("play").addEventListener("click", function(){ sendControl("play", "playPause"); });
$("fav").addEventListener("click", function(){ sendControl("fav", "favorite"); });
$("quality").addEventListener("click", showQuality);
$("mode").addEventListener("click", showMode);
$("queue").addEventListener("click", showQueue);
$("lyrics").addEventListener("click", function(){ sendControl("lyrics", "miniLyrics"); });
$("mv").addEventListener("click", function(){ sendControl("mv", state && state.mvActive ? "closeMv" : "openMv"); });
$("mv-restart").addEventListener("click", function(){ sendControl("mv-restart", "mvRestart"); });
$("mv-loop").addEventListener("click", function(){ sendControl("mv-loop", "mvLoop"); });
$("mv-speed").addEventListener("click", function(){ sendControl("mv-speed", "mvSpeed"); });
$("mv-fill").addEventListener("click", function(){ sendControl("mv-fill", "mvFill"); });
$("player-btn").addEventListener("click", function(){ sendControl("player-btn", state && state.playerOpen ? "closePlayer" : "player"); });
$("pick-type").addEventListener("click", showTypes);
$("pick-sources").addEventListener("click", showSources);

$("seek").addEventListener("pointerdown", function(event){
  if (!canSeek()) return;
  dragging = true;
  dragRatio = ratioAt(event);
  startProgress();
  this.setPointerCapture(event.pointerId);
});
$("seek").addEventListener("pointermove", function(event){
  if (!dragging) return;
  dragRatio = ratioAt(event);
  startProgress();
});
$("seek").addEventListener("pointerup", function(event){
  if (!dragging) return;
  dragging = false;
  if (canSeek()) seekTo(ratioAt(event) * state.duration); else startProgress();
});
$("seek").addEventListener("pointercancel", function(){ dragging = false; startProgress(); });
$("seek").addEventListener("keydown", function(event){
  if (!canSeek()) return;
  var step = event.key === "ArrowRight" ? 5000 : event.key === "ArrowLeft" ? -5000 : 0;
  var target = event.key === "Home" ? 0 : event.key === "End" ? state.duration : displayedPosition(performance.now()) + step;
  if (!step && event.key !== "Home" && event.key !== "End") return;
  event.preventDefault();
  seekTo(target);
});

document.querySelectorAll(".chips button").forEach(function(button){
  button.addEventListener("click", function(){
    send(button.parentElement.getAttribute("data-group"), button.getAttribute("data-value"));
  });
});
(function(){
  var range = $("custom-hue-range");
  if (!range) return;
  function commitHue(h, immediate){
    var normalized = normalizeThemeHue(h);
    pendingHue = normalized;
    pendingHueAt = performance.now();
    if (immediate){
      clearTimeout(hueSyncTimer);
      hueSyncTimer = 0;
      if (lastSentHue !== normalized){
        lastSentHue = normalized;
        send("preference", JSON.stringify({key:"customThemeHue", value:String(normalized)}));
      }
      return;
    }
    if (!hueSyncTimer){
      hueSyncTimer = setTimeout(function(){
        hueSyncTimer = 0;
        if (lastSentHue !== hueDragValue){
          lastSentHue = hueDragValue;
          send("preference", JSON.stringify({key:"customThemeHue", value:String(hueDragValue)}));
        }
      }, 180);
    }
  }
  function beginHueDrag(){
    hueDragging = true;
    hueDragDirty = false;
    hueDragValue = normalizeThemeHue(range.value);
    lastSentHue = hueDragValue;
  }
  function endHueDrag(){
    if (!hueDragging) return;
    var dirty = hueDragDirty;
    hueDragging = false;
    hueDragDirty = false;
    if (dirty) commitHue(hueDragValue, true);
  }
  range.addEventListener("pointerdown", beginHueDrag);
  range.addEventListener("touchstart", beginHueDrag, {passive:true});
  range.addEventListener("input", function(){
    hueDragging = true;
    hueDragDirty = true;
    hueDragValue = normalizeThemeHue(range.value);
    applyCustomThemeCss("custom", hueDragValue);
    $("custom-hue-label").textContent = customHueName(hueDragValue) + " · " + hueDragValue + "°";
    commitHue(hueDragValue, false);
  });
  range.addEventListener("change", function(){
    hueDragValue = normalizeThemeHue(range.value);
    hueDragging = false;
    hueDragDirty = false;
    commitHue(hueDragValue, true);
  });
  range.addEventListener("pointerup", endHueDrag);
  range.addEventListener("pointercancel", endHueDrag);
  range.addEventListener("touchend", endHueDrag);
  range.addEventListener("touchcancel", endHueDrag);
})();
function handlePreferenceChange(event){
  var control = event.target;
  var key = control.getAttribute("data-preference");
  var shelf = control.getAttribute("data-shelf");
  if (!key && shelf === null) return;
  var pending = key || "shelf:" + shelf;
  pendingPreferences.add(pending);
  control.disabled = true;
  var value = control.type === "checkbox" ? String(control.checked) : control.value;
  var command = key ? "preference" : "homeShelf";
  var payload = key ? {key:key,value:value} : {id:shelf,visible:control.checked};
  send(command, JSON.stringify(payload)).then(function(result){
    pendingPreferences.delete(pending);
    if (result.ok && state){
      if (key) state[key] = control.checked;
      else (state.homeShelves || []).forEach(function(item){ if (item.id === shelf) item.visible = control.checked; });
    }
    if (state) renderPreferences(state);
    poll();
  });
}
$("panel-settings").addEventListener("change", handlePreferenceChange);
$("panel-sources").addEventListener("change", handlePreferenceChange);
document.querySelectorAll("details.settings-fold[data-settings-group]").forEach(function(node){
  var gid = node.getAttribute("data-settings-group");
  if (gid && Object.prototype.hasOwnProperty.call(settingsGroupStates, gid)){
    node.open = !!settingsGroupStates[gid];
  }
});
$("panel-settings").addEventListener("toggle", function(event){
  var target = event.target;
  var gid = target && target.getAttribute ? target.getAttribute("data-settings-group") : null;
  if (!gid) return;
  settingsGroupStates[gid] = !!target.open;
  try { sessionStorage.setItem("prism-settings-groups", JSON.stringify(settingsGroupStates)); } catch (e) {}
}, true);
$("panel-settings").addEventListener("click", function(event){
  var fallbackBtn = event.target.closest("[data-lyric-fallback]");
  if (fallbackBtn){
    if (!fallbackBtn.disabled) showLyricFallbacks();
    return;
  }
  var shelvesBtn = event.target.closest("[data-home-shelves]");
  if (shelvesBtn){
    if (!shelvesBtn.disabled) showHomeShelves();
    return;
  }
  var control = event.target.closest(".setting-choice");
  if (control && control.getAttribute("data-preference")) showPreference(control.getAttribute("data-preference"));
});
document.querySelectorAll("[data-page]").forEach(function(button){
  button.addEventListener("click", function(){ send("page", button.getAttribute("data-page"), poll); });
});
if ($("nav-player-btn")){
  $("nav-player-btn").addEventListener("click", function(){
    if (state && !state.playerOpen && !state.mvActive && (state.queueSize || 0) <= 0){
      toast(hostName(state) + "当前暂无播放曲目，请先点播歌曲");
      return;
    }
    sendControl("nav-player-btn", state && state.playerOpen && !state.mvActive ? "closePlayer" : "player");
  });
}

$("sheet-close").addEventListener("click", closeSheet);
$("sheet").addEventListener("click", function(event){ if (event.target === this) closeSheet(); });
$("sheet-body").addEventListener("click", function(event){
  if (sheetKind === "accountFeed" && accountFeed){
    var feedBack = event.target.closest("[data-feed-back]");
    if (feedBack){
      accountFeedReqId++;
      accountFeed.view = "feed";
      accountFeed.sheet = null;
      renderAccountFeedSheet(true);
      return;
    }
    var feedRefresh = event.target.closest("[data-feed-refresh]");
    if (feedRefresh){
      loadAccountFeed(false, true);
      return;
    }
    var feedRetry = event.target.closest("[data-feed-retry]");
    if (feedRetry){
      if (accountFeed.view === "sheet" && accountFeed.sheet){
        var shRetry = accountFeed.sheet;
        openAccountFeedSheet(shRetry.itemIndex, shRetry.items.length > 0 && !shRetry.isEnd && !!shRetry.token);
      } else {
        var retryAppend = !!accountFeed.lastAppend && accountFeed.items.length > 0 && !accountFeed.isEnd;
        var retryRefresh = !retryAppend && (!!accountFeed.lastRefresh || accountFeed.items.length === 0);
        loadAccountFeed(retryAppend, retryRefresh);
      }
      return;
    }
    var feedMore = event.target.closest("[data-feed-more]");
    if (feedMore){
      if (accountFeed.view === "sheet" && accountFeed.sheet) openAccountFeedSheet(accountFeed.sheet.itemIndex, true);
      else loadAccountFeed(true, false);
      return;
    }
    var openSheetBtn = event.target.closest("[data-feed-open-sheet]");
    if (openSheetBtn){
      openAccountFeedSheet(Number(openSheetBtn.getAttribute("data-feed-open-sheet")), false);
      return;
    }
    var tvSheetBtn = event.target.closest("[data-feed-tv-sheet]");
    if (tvSheetBtn && !tvSheetBtn.disabled){
      tvSheetBtn.disabled = true;
      var tvPayload = (accountFeed.view === "sheet" && accountFeed.sheet && accountFeed.sheet.token)
        ? {sheetToken:accountFeed.sheet.token}
        : {token:accountFeed.token, itemIndex:Number(tvSheetBtn.getAttribute("data-feed-tv-sheet"))};
      postFeedAction("accountFeedOpenSheet", tvPayload, 15000).then(function(res){
        if (tvSheetBtn.isConnected) tvSheetBtn.disabled = false;
        if (handleFeedActionExpired(res, null)) return;
        toast((res && (res.message || res.error)) || (res && res.ok ? ("已在" + hostName(state) + "打开歌单") : "操作失败"));
        if (res && res.ok) setTimeout(poll, 120);
      });
      return;
    }
    var activeToken = (accountFeed.view === "sheet" && accountFeed.sheet) ? accountFeed.sheet.token : accountFeed.token;
    var playAllBtn = event.target.closest("[data-feed-play-all]");
    if (playAllBtn && !playAllBtn.disabled){
      playAllBtn.disabled = true;
      var shuffle = playAllBtn.getAttribute("data-feed-play-all") === "1";
      postFeedAction("accountFeedPlay", {token:activeToken, playAll:true, shuffle:shuffle}, 15000).then(function(res){
        if (playAllBtn.isConnected) playAllBtn.disabled = false;
        if (handleFeedActionExpired(res, null)) return;
        toast((res && (res.message || res.error)) || (res && res.ok ? (shuffle ? "已开始随机播放" : "已开始播放全部") : "播放失败"));
        if (res && res.ok) setTimeout(poll, 120);
      });
      return;
    }
    var playTrackBtn = event.target.closest("[data-feed-play]");
    if (playTrackBtn && !playTrackBtn.disabled){
      playTrackBtn.disabled = true;
      postFeedAction("accountFeedPlay", {token:activeToken, index:Number(playTrackBtn.getAttribute("data-feed-play"))}, 15000).then(function(res){
        if (playTrackBtn.isConnected) playTrackBtn.disabled = false;
        if (handleFeedActionExpired(res, null)) return;
        toast((res && (res.message || res.error)) || (res && res.ok ? "已开始播放" : "播放失败"));
        if (res && res.ok) setTimeout(poll, 120);
      });
      return;
    }
    var queueTrackBtn = event.target.closest("[data-feed-queue]");
    if (queueTrackBtn && !queueTrackBtn.disabled){
      queueTrackBtn.disabled = true;
      var next = queueTrackBtn.getAttribute("data-feed-queue") === "next";
      postFeedAction("accountFeedQueue", {token:activeToken, index:Number(queueTrackBtn.getAttribute("data-feed-index")), next:next}, 15000).then(function(res){
        if (queueTrackBtn.isConnected) queueTrackBtn.disabled = false;
        if (handleFeedActionExpired(res, null)) return;
        toast((res && (res.message || res.error)) || (res && res.ok ? (next ? "已设为下一首" : "已添加到播放队列") : "操作失败"));
        if (res && res.ok) setTimeout(poll, 120);
      });
      return;
    }
    return;
  }
  var subSync = event.target.closest("[data-sub-sheet-sync]");
  if (subSync && !subSync.disabled){
    var syncUrl = subSync.getAttribute("data-sub-sheet-sync");
    submitAction(subSync, "subscriptionUpdate", syncUrl, $("sources-result")).then(function(){ poll(); });
    return;
  }
  var subRemove = event.target.closest("[data-sub-sheet-remove]");
  if (subRemove && !subRemove.disabled){
    var rmUrl = subRemove.getAttribute("data-sub-sheet-remove");
    if (!confirm("移除此订阅地址？已安装的音源、歌单和收藏都会保留")) return;
    submitAction(subRemove, "subscriptionRemove", rmUrl, $("sources-result"), function(){
      sourcesSignature = "";
      poll();
    });
    return;
  }
  var sheetImpOpt = event.target.closest("[data-sheet-import-source]");
  if (sheetImpOpt && state){
    var keepImportScroll = sheetSavedMainScroll;
    sheetImportSourceId = sheetImpOpt.getAttribute("data-sheet-import-source") || "";
    closeSheet();
    renderSheetTarget(state);
    restoreMainScroll(keepImportScroll);
    return;
  }
  var fallbackOpt = event.target.closest("[data-lyric-fallback-key]");
  if (fallbackOpt && !fallbackOpt.disabled && state && !state.restoreBusy){
    var fbKey = fallbackOpt.getAttribute("data-lyric-fallback-key");
    if (!fbKey || pendingPreferences.has(fbKey)) return;
    var nextVal = !state[fbKey];
    pendingPreferences.add(fbKey);
    fallbackOpt.disabled = true;
    send("preference", JSON.stringify({key:fbKey, value:String(nextVal)})).then(function(result){
      pendingPreferences.delete(fbKey);
      if (result.ok && state) state[fbKey] = nextVal;
      if (state) renderPreferences(state);
      if (sheetOpen && sheetKind === "lyricFallbacks") showLyricFallbacks();
      poll();
    });
    return;
  }
  var shelfOpt = event.target.closest("[data-shelf-opt]");
  if (shelfOpt && !shelfOpt.disabled && state && !state.restoreBusy){
    var shelfId = shelfOpt.getAttribute("data-shelf-opt");
    var pendingKey = "shelf:" + shelfId;
    if (!shelfId || pendingPreferences.has(pendingKey)) return;
    var curShelf = ((state.homeShelves || []).filter(function(item){ return item.id === shelfId; }))[0];
    if (!curShelf) return;
    var nextVisible = !curShelf.visible;
    pendingPreferences.add(pendingKey);
    shelfOpt.disabled = true;
    send("homeShelf", JSON.stringify({id:shelfId, visible:nextVisible})).then(function(result){
      pendingPreferences.delete(pendingKey);
      if (result.ok && state && state.homeShelves){
        state.homeShelves.forEach(function(item){ if (item.id === shelfId) item.visible = nextVisible; });
      }
      if (state) renderPreferences(state);
      if (sheetOpen && sheetKind === "homeShelves") showHomeShelves();
      poll();
    });
    return;
  }
  var srcSheetMove = event.target.closest("[data-src-sheet-move]");
  if (srcSheetMove && !srcSheetMove.disabled && sheetSourceDetailId && state && state.sources){
    var dir = srcSheetMove.getAttribute("data-src-sheet-move");
    var ids = state.sources.map(function(item){ return item.id; });
    var curIdx = ids.indexOf(sheetSourceDetailId);
    if (curIdx >= 0){
      var targetIdx = dir === "top" ? 0 : dir === "up" ? Math.max(0, curIdx - 1) : Math.min(ids.length - 1, curIdx + 1);
      if (targetIdx !== curIdx){
        ids.splice(curIdx, 1);
        ids.splice(targetIdx, 0, sheetSourceDetailId);
        commitSourceOrder(ids);
        showSourceDetail(sheetSourceDetailId);
      }
    }
    return;
  }
  var srcSheetFeed = event.target.closest("[data-src-sheet-feed]");
  if (srcSheetFeed && sheetSourceDetailId && state){
    var feedSrc = ((state.sources || []).filter(function(item){ return item.id === sheetSourceDetailId; }))[0];
    var feedKind = srcSheetFeed.getAttribute("data-src-sheet-feed");
    if (feedSrc && feedKind) openAccountFeed(feedSrc, feedKind);
    return;
  }
  var srcPlatformOpt = event.target.closest("[data-src-platform-opt]");
  if (srcPlatformOpt && !srcPlatformOpt.disabled && sheetSourceDetailId && state){
    var targetId = sheetSourceDetailId;
    var chosenPlatform = srcPlatformOpt.getAttribute("data-src-platform-opt") || "";
    $("sheet-body").querySelectorAll("button").forEach(function(button){ button.disabled = true; });
    send("sourcePlatform", JSON.stringify({id:targetId, platform:chosenPlatform})).then(function(res){
      if (res && res.ok){
        if (res.message) toast(res.message);
        if (state && state.sources){
          state.sources.forEach(function(s){
            if (s.id === targetId){
              s.platformOverride = chosenPlatform;
              var matched = ((state.platformChoices || []).filter(function(c){ return String(c.id || "") === chosenPlatform; }))[0];
              if (matched && chosenPlatform) s.platformLabel = matched.label;
            }
          });
        }
        poll();
        showSourceDetail(targetId);
      } else if (sheetOpen && sheetKind === "sourcePlatform") {
        showSourcePlatformSheet(targetId);
      }
    });
    return;
  }
  var srcSheetAct = event.target.closest("[data-src-sheet-act]");
  if (srcSheetAct && !srcSheetAct.disabled && sheetSourceDetailId && state){
    var actId = sheetSourceDetailId;
    var actSrc = ((state.sources || []).filter(function(item){ return item.id === actId; }))[0];
    var actName = srcSheetAct.getAttribute("data-src-sheet-act");
    if (!actSrc) return;
    if (actName === "config"){
      closeSheet();
      requestAnimationFrame(function(){
        openSourceConfig(actSrc);
        var node = sourceNode(actId);
        var form = node && node.nextElementSibling;
        if (form && form.classList.contains("src-form")) form.scrollIntoView({block:"center"});
      });
    } else if (actName === "platform"){
      showSourcePlatformSheet(actId);
    } else if (actName === "pin"){
      srcSheetAct.classList.add("busy");
      submitAction(srcSheetAct, "sourcePinVersion", actId, $("sources-result")).then(function(){
        srcSheetAct.classList.remove("busy");
        poll();
      });
    } else if (actName === "account"){
      srcSheetAct.classList.add("busy");
      submitAction(srcSheetAct, "sourceAccountRefresh", actId, $("sources-result"), function(){ delete cloudPlaylists[actId]; cloudSignature = ""; }).then(function(){
        srcSheetAct.classList.remove("busy");
        poll();
      });
    } else if (actName === "update"){
      closeSheet();
      submitAction(null, "sourceUpdate", actId, $("sources-result"), function(){ delete cloudPlaylists[actId]; cloudSignature = ""; });
    } else if (actName === "reset"){
      if (!confirm("重置音源「" + actSrc.name + "」填写的参数和本机保存的登录信息？音源、收藏与歌单会保留")) return;
      closeSheet();
      submitAction(null, "sourceResetConfig", actId, $("sources-result"), function(){
        delete cloudPlaylists[actId];
        cloudSignature = "";
        openConfig = null;
        sourcesSignature = "";
        poll();
      });
    } else if (actName === "remove"){
      if (!confirm("删除音源「" + actSrc.name + "」？收藏与播放记录不会受影响")) return;
      closeSheet();
      removeSource(actSrc);
    }
    return;
  }
  var setting = event.target.closest("[data-setting-choice]");
  if (setting && sheetPreferenceKey){
    var key = sheetPreferenceKey, value = setting.getAttribute("data-setting-choice");
    var backendKey = key === "preferredQuality" ? "quality" : key;
    if (pendingPreferences.has(key) || state.restoreBusy || !preferenceChoices(key, state).some(function(choice){ return choice.id === value; })) return;
    pendingPreferences.add(key);
    $("sheet-body").querySelectorAll("button").forEach(function(button){ button.disabled = true; });
    send("preference", JSON.stringify({key:backendKey,value:value})).then(function(result){
      pendingPreferences.delete(key);
      if (result.ok) state[key] = (key === "pluginWorkerLimit" || key === "playerIdleMinutes") ? Number(value) : value;
      renderPreferences(state);
      if (result.ok && sheetOpen && sheetKind === "preference" && sheetPreferenceKey === key){ closeSheet(); toast("已更新设置"); }
      else if (sheetOpen && sheetKind === "preference" && sheetPreferenceKey === key) showPreference(key);
      poll();
    });
    return;
  }
  var songAction = event.target.closest("[data-song-action]");
  if (songAction && searchActionTarget){
    var placement = songAction.getAttribute("data-song-action"), payload = {key:searchActionTarget.key,generation:searchActionTarget.generation};
    payload.placement = placement;
    send("queueSearchResult", JSON.stringify(payload), function(){
      closeSheet(); toast(placement === "next" ? "已设为下一首" : "已添加到播放队列");
    });
    return;
  }
  var queuePage = event.target.closest("[data-queue-page]");
  if (queuePage){ send("queuePage", queuePage.getAttribute("data-queue-page"), function(){ poll(); }); return; }

  var quality = event.target.closest("[data-quality]");
  if (quality){ send("quality", quality.getAttribute("data-quality"), function(){ closeSheet(); poll(); }); return; }
  var mode = event.target.closest("[data-mode]");
  if (mode){ send("mode", mode.getAttribute("data-mode"), function(){ closeSheet(); poll(); }); return; }
  var queueRemove = event.target.closest("[data-queue-remove]");
  if (queueRemove && !queueRemove.disabled){
    var rmIndex = Number(queueRemove.getAttribute("data-queue-remove"));
    var rmKey = queueRemove.getAttribute("data-queue-key") || "";
    var rmEntryId = queueRemove.getAttribute("data-queue-entry") || "";
    var rmTitle = queueRemove.getAttribute("data-queue-title") || "歌曲";
    if (!confirm("确定将「" + rmTitle + "」移出播放列表？")) return;
    queueRemove.disabled = true;
    send("queueRemove", JSON.stringify({index: rmIndex, key: rmKey, entryId: rmEntryId}), function(){
      toast("已移出：" + rmTitle);
    }).then(function(res){
      if ((!res || !res.ok) && queueRemove.isConnected) queueRemove.disabled = false;
    });
    return;
  }
  var song = event.target.closest("[data-queue]");
  if (song){ send("queuePlay", JSON.stringify({index:Number(song.getAttribute("data-queue")),key:song.getAttribute("data-queue-key"),entryId:song.getAttribute("data-queue-entry") || ""}), function(){ closeSheet(); poll(); }); return; }
  var type = event.target.closest("[data-search-type]");
  if (type){ send("searchType", type.getAttribute("data-search-type"), function(){ closeSheet(); poll(); }); return; }
  var source = event.target.closest("[data-search-source]");
  if (source){
    /* 多选：切换后抽屉保持打开，标记由 syncSheet() 跟上电视的确认结果。 */
    send("searchSource", source.getAttribute("data-search-source"), poll);
  }
});
document.addEventListener("keydown", function(event){
  if (!sheetOpen) return;
  if (event.key === "Escape"){ event.preventDefault(); closeSheet(); return; }
  if (event.key === "Tab"){
    var buttons = Array.from($("sheet").querySelectorAll("button:not(:disabled)")).filter(function(button){ return !button.hidden; });
    var first = buttons[0], last = buttons[buttons.length - 1];
    if (event.shiftKey && document.activeElement === first){ event.preventDefault(); last.focus(); }
    else if (!event.shiftKey && document.activeElement === last){ event.preventDefault(); first.focus(); }
  }
});
["import-form", "sheet-form"].forEach(function(id){
  $(id).addEventListener("input", function(){ dismissFeedback($(id === "import-form" ? "import-result" : "sheet-result")); });
});

$("search-form").addEventListener("submit", function(event){
  event.preventDefault();
  var input = $("search-input"), q = input.value.trim();
  if (!q){ input.focus(); return; }
  send("search", q, function(){ input.blur(); });
});
$("import-form").addEventListener("submit", function(event){
  event.preventDefault();
  var input = $("import-input"), url = input.value.trim();
  if (!url){ input.focus(); return; }
  submitAction(this, "import", url, $("import-result"), function(){ if (input.value.trim() === url) input.value = ""; input.blur(); });
});
$("plugin-file-pick").addEventListener("click", function(){ $("plugin-file").click(); });
$("plugin-file").addEventListener("change", function(){
  var input = this;
  var file = input.files && input.files[0];
  if (!file) return;
  if (!isAllowedFileType(file, [".js", ".mjs", ".cjs", ".json"])){
    toast("仅支持导入 .js 插件脚本或 .json 订阅文件");
    input.value = "";
    return;
  }
  var maxPluginBytes = Number(state && state.maxPluginBytes);
  if (!isFinite(maxPluginBytes) || maxPluginBytes <= 0){ toast("请先连接" + hostName(state) + "再导入插件"); input.value = ""; return; }
  var isJsonManifest = /\.json$/i.test(file.name || "");
  var maxAllowedBytes = isJsonManifest ? Number((state && state.maxManifestBytes) || (384 * 1024)) : maxPluginBytes;
  if (file.size > maxAllowedBytes){
    toast((isJsonManifest ? "订阅文件超过 " : "插件文件超过 ") + Math.round(maxAllowedBytes / 1024) + " KiB");
    input.value = "";
    return;
  }
  var reader = new FileReader();
  reader.onload = function(){
    var rawText = String(reader.result || "");
    if (looksLikeBinaryText(rawText)){
      toast("文件包含二进制内容，请选择 .js 或 .json 文本文件");
      input.value = "";
      return;
    }
    submitAction(null, "importFile", JSON.stringify({name:file.name, source:rawText}), $("import-result"), function(){ input.value = ""; });
  };
  reader.onerror = function(){ toast("无法读取插件文件"); input.value = ""; };
  reader.readAsText(file, "UTF-8");
});
$("plugin-replacement-cancel").addEventListener("click", function(){
  if (state && state.pluginReplacement) send("importCancel", state.pluginReplacement.id, poll);
});
$("plugin-replacement-confirm").addEventListener("click", function(){
  if (state && state.pluginReplacement) send("importReplace", JSON.stringify({id:state.pluginReplacement.id, targetId:$("plugin-replacement-target").value}), poll);
});
$("plugin-replacement-new").addEventListener("click", function(){
  if (state && state.pluginReplacement) send("importNew", state.pluginReplacement.id, poll);
});
$("plugin-replacement-target").addEventListener("change", function(){
  if (state) renderPluginReplacement(state);
});

document.addEventListener("focusin", function(event){
  var modal = $("plugin-replacement");
  if (!modal.hidden && !modal.contains(event.target)) focusPluginReplacement();
});
document.addEventListener("keydown", function(event){
  var modal = $("plugin-replacement");
  if (modal.hidden) return;
  if (event.key === "Escape" || event.key === "Esc"){
    event.preventDefault();
    if (!$("plugin-replacement-cancel").disabled) $("plugin-replacement-cancel").click();
  } else if (event.key === "Tab"){
    var buttons = modal.querySelectorAll("button:not([disabled]),select:not([disabled])");
    if (!buttons.length){ event.preventDefault(); return; }
    var first = buttons[0], last = buttons[buttons.length - 1];
    if (event.shiftKey && document.activeElement === first){ event.preventDefault(); last.focus(); }
    else if (!event.shiftKey && document.activeElement === last){ event.preventDefault(); first.focus(); }
  }
});
$("plugin-replacement").addEventListener("click", function(event){
  if (event.target === this){
    if (!$("plugin-replacement-cancel").disabled) $("plugin-replacement-cancel").click();
  }
});
$("sheet-source-pick").addEventListener("click", function(){
  if (!this.disabled) showSheetImportSource();
});
$("sheet-form").addEventListener("submit", function(event){
  event.preventDefault();
  if ($("sheet-import-btn").disabled) return;
  var input = $("sheet-url"), link = input.value.trim(), name = $("sheet-name").value.trim();
  if (!link){ input.focus(); return; }
  submitAction(this, "importSheet", JSON.stringify({url:link,name:name,sourceId:sheetImportSourceId}), $("sheet-result"), function(){
    if (input.value.trim() === link) input.value = "";
    if ($("sheet-name").value.trim() === name) $("sheet-name").value = "";
    input.blur();
  });
});

document.addEventListener("visibilitychange", function(){
  startProgress();
  if (!document.hidden && !sessionExpired) poll();
  else { clearTimeout(pollTimer); pollTimer = 0; }
});
if (landFromLink()) booted = true;
else showTab("play");
poll();
