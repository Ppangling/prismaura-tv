import { dismissFeedback, poll, send, sendControl, submitAction } from "../api/client";
import { commitSourceOrder } from "./sources";
import { openSheet, closeSheet, openSourceConfig, preferenceChoices, removeSource, requestQueueCenter, requestQueueScrollTop, updateQueueLocator, restoreMainScroll, showHomeShelves, showLyricFallbacks, showPreference, showRadioSources, toggleDraftSource, showSourceDetail, showSourcePlatformSheet } from "../sheets/modal";
import { cloudState, hostName, navigationState, preferencesState, searchState, sessionState, sheetsState, sourcesState } from "../store/state";
import { $, toast, confirmAction } from "../views/dom";
import { handleFeedActionExpired, loadAccountFeed, openAccountFeed, openAccountFeedSheet, postFeedAction, renderAccountFeedSheet } from "../views/account-feeds";
import { renderPreferences, renderSheetTarget } from "../views/player";
import { changeSearchFilters, searchSources } from "../views/search";
import { sourceNode } from "../views/sources";

function setQueueExpanded(button: Element, expanded: boolean){
  var actions = button.nextElementSibling as HTMLElement;
  var title = actions.querySelector(".queue-del").getAttribute("data-queue-title") || "歌曲";
  button.setAttribute("aria-expanded", String(expanded));
  button.setAttribute("aria-label", title + (expanded ? "，收起操作" : "，更多操作"));
  actions.hidden = !expanded;
  if (expanded) actions.scrollIntoView({block:"nearest"});
  updateQueueLocator();
}

export function bindOverlaysEvents() {
  function devicePages(){
    if (!sessionState.snapshot || sessionState.snapshot.partyMode) return;
    openSheet(hostName(sessionState.snapshot) + "页面", "", "device-pages");
  }
  $("device").addEventListener("click", devicePages);
  $("settings-page-eyebrow").addEventListener("click", devicePages);
  document.querySelectorAll("[data-page]").forEach(function(button){
    button.addEventListener("click", function(){
      if (sheetsState.sheetKind === "device-pages") closeSheet();
      send("page", button.getAttribute("data-page"), poll);
    });
  });
  if ($("nav-player-btn")){
    $("nav-player-btn").addEventListener("click", function(){
      if (sessionState.snapshot && !sessionState.snapshot.playerOpen && !sessionState.snapshot.mvActive && (sessionState.snapshot.queueSize || 0) <= 0){
        toast(hostName(sessionState.snapshot) + "当前暂无播放曲目，请先点播歌曲");
        return;
      }
      if (sheetsState.sheetKind === "device-pages") closeSheet();
      sendControl("nav-player-btn", sessionState.snapshot && sessionState.snapshot.playerOpen && !sessionState.snapshot.mvActive ? "closePlayer" : "player");
    });
  }

  $("source-reset").addEventListener("click", function(){ toggleDraftSource(""); });
  $("source-apply").addEventListener("click", function(){
    var selected = sheetsState.draftSources;
    if (selected.length === searchSources(sessionState.snapshot).length) selected = [];
    closeSheet();
    if (selected.length !== searchState.sources.length || selected.some(id => !searchState.sources.includes(id))){
      changeSearchFilters(searchState.type, selected);
    }
  });
  $("sheet-body").addEventListener("scroll", updateQueueLocator, {passive:true});
  window.addEventListener("resize", updateQueueLocator);
  $("queue-locate").addEventListener("click", function(){
    var current = $("sheet-body").querySelector<HTMLButtonElement>(".queue-item.on");
    if (current){
      current.scrollIntoView({block:"center"});
      current.focus({preventScroll:true});
    } else {
      send("queuePage", "-1", function(){ requestQueueCenter(); poll(); });
    }
  });
  $("sheet-close").addEventListener("click", function(){ closeSheet(); });
  $("sheet").addEventListener("click", function(event){ if (event.target === this) closeSheet(); });
  $("sheet-body").addEventListener("click", function(event){
    var target = event.target as Element;
    if (sheetsState.sheetKind === "accountFeed" && cloudState.accountFeed){
      var feedBack = target.closest<HTMLButtonElement>("[data-feed-back]");
      if (feedBack){
        cloudState.accountFeedReqId++;
        cloudState.accountFeed.view = "feed";
        cloudState.accountFeed.sheet = null;
        renderAccountFeedSheet(true);
        return;
      }
      var feedRefresh = target.closest<HTMLButtonElement>("[data-feed-refresh]");
      if (feedRefresh){
        loadAccountFeed(false, true);
        return;
      }
      var feedRetry = target.closest<HTMLButtonElement>("[data-feed-retry]");
      if (feedRetry){
        if (cloudState.accountFeed.view === "sheet" && cloudState.accountFeed.sheet){
          var shRetry = cloudState.accountFeed.sheet;
          openAccountFeedSheet(shRetry.itemIndex, shRetry.items.length > 0 && !shRetry.isEnd && !!shRetry.token);
        } else {
          var retryAppend = !!cloudState.accountFeed.lastAppend && cloudState.accountFeed.items.length > 0 && !cloudState.accountFeed.isEnd;
          var retryRefresh = !retryAppend && (!!cloudState.accountFeed.lastRefresh || cloudState.accountFeed.items.length === 0);
          loadAccountFeed(retryAppend, retryRefresh);
        }
        return;
      }
      var feedMore = target.closest<HTMLButtonElement>("[data-feed-more]");
      if (feedMore){
        if (cloudState.accountFeed.view === "sheet" && cloudState.accountFeed.sheet) openAccountFeedSheet(cloudState.accountFeed.sheet.itemIndex, true);
        else loadAccountFeed(true, false);
        return;
      }
      var openSheetBtn = target.closest<HTMLButtonElement>("[data-feed-open-sheet]");
      if (openSheetBtn){
        openAccountFeedSheet(Number(openSheetBtn.getAttribute("data-feed-open-sheet")), false);
        return;
      }
      var tvSheetBtn = target.closest<HTMLButtonElement>("[data-feed-tv-sheet]");
      if (tvSheetBtn && !tvSheetBtn.disabled){
        tvSheetBtn.disabled = true;
        var tvPayload = (cloudState.accountFeed.view === "sheet" && cloudState.accountFeed.sheet && cloudState.accountFeed.sheet.token)
          ? {sheetToken:cloudState.accountFeed.sheet.token}
          : {token:cloudState.accountFeed.token, itemIndex:Number(tvSheetBtn.getAttribute("data-feed-tv-sheet"))};
        postFeedAction("accountFeedOpenSheet", tvPayload, 15000).then(function(res){
          if (tvSheetBtn.isConnected) tvSheetBtn.disabled = false;
          if (handleFeedActionExpired(res, null)) return;
          toast((res && (res.message || res.error)) || (res && res.ok ? ("已在" + hostName(sessionState.snapshot) + "打开歌单") : "操作失败"));
          if (res && res.ok) setTimeout(poll, 120);
        });
        return;
      }
      var activeToken = (cloudState.accountFeed.view === "sheet" && cloudState.accountFeed.sheet) ? cloudState.accountFeed.sheet.token : cloudState.accountFeed.token;
      var playAllBtn = target.closest<HTMLButtonElement>("[data-feed-play-all]");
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
      var playTrackBtn = target.closest<HTMLButtonElement>("[data-feed-play]");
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
      var queueTrackBtn = target.closest<HTMLButtonElement>("[data-feed-queue]");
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
    var subSync = target.closest<HTMLButtonElement>("[data-sub-sheet-sync]");
    if (subSync && !subSync.disabled){
      var syncUrl = subSync.getAttribute("data-sub-sheet-sync") || "";
      sheetsState.sheetSubActiveUrl = syncUrl;
      submitAction(subSync, "subscriptionUpdate", syncUrl, $("sources-result")).then(function(){ poll(); });
      return;
    }
    var subRemove = target.closest<HTMLButtonElement>("[data-sub-sheet-remove]");
    if (subRemove && !subRemove.disabled){
      var rmUrl = subRemove.getAttribute("data-sub-sheet-remove") || "";
      confirmAction("移除订阅", "移除此订阅地址？已安装的音源、歌单和收藏都会保留", function(){
        sheetsState.sheetSubActiveUrl = "";
        submitAction(subRemove, "subscriptionRemove", rmUrl, $("sources-result"), function(){
          sourcesState.sourcesSignature = "";
          poll();
        });
      });
      return;
    }
    var sheetImpOpt = target.closest<HTMLButtonElement>("[data-sheet-import-source]");
    if (sheetImpOpt && sessionState.snapshot){
      var keepImportScroll = navigationState.sheetSavedMainScroll;
      sheetsState.sheetImportSourceId = sheetImpOpt.getAttribute("data-sheet-import-source") || "";
      closeSheet();
      renderSheetTarget(sessionState.snapshot);
      restoreMainScroll(keepImportScroll);
      return;
    }
    var fallbackOpt = target.closest<HTMLButtonElement>("[data-lyric-fallback-key]");
    if (fallbackOpt && !fallbackOpt.disabled && sessionState.snapshot && !sessionState.snapshot.restoreBusy){
      var fbKey = fallbackOpt.getAttribute("data-lyric-fallback-key");
      if (!fbKey || preferencesState.pendingPreferences.has(fbKey)) return;
      var nextVal = !sessionState.snapshot[fbKey];
      preferencesState.pendingPreferences.add(fbKey);
      fallbackOpt.disabled = true;
      send("preference", JSON.stringify({key:fbKey, value:String(nextVal)})).then(function(result){
        preferencesState.pendingPreferences.delete(fbKey);
        if (result.ok && sessionState.snapshot) sessionState.snapshot[fbKey] = nextVal;
        if (sessionState.snapshot) renderPreferences(sessionState.snapshot);
        if (sheetsState.sheetOpen && sheetsState.sheetKind === "lyricFallbacks") showLyricFallbacks();
        poll();
      });
      return;
    }
    var radioSourceOpt = target.closest<HTMLButtonElement>("[data-radio-source-opt]");
    if (radioSourceOpt && !radioSourceOpt.disabled && sessionState.snapshot && !sessionState.snapshot.restoreBusy){
      if (preferencesState.pendingPreferences.has("radioSources")) return;
      var chosenId = radioSourceOpt.getAttribute("data-radio-source-opt") || "";
      var capableIds = (sessionState.snapshot.sources || [])
        .filter(function(source){
          return source.enabled && (source.supportsDailyRecommend || source.supportsPersonalRadar || source.supportsRecommendations || source.supportsCharts);
        })
        .map(function(source){ return source.id; });
      var currentIds = (sessionState.snapshot.radioSources || []).filter(function(id){ return capableIds.indexOf(id) >= 0; });
      var nextIds = !chosenId ? [] : (
        currentIds.indexOf(chosenId) >= 0
          ? currentIds.filter(function(id){ return id !== chosenId; })
          : currentIds.concat([chosenId])
      );
      preferencesState.pendingPreferences.add("radioSources");
      radioSourceOpt.disabled = true;
      send("preference", JSON.stringify({key:"radioSources", value:nextIds.join(",")})).then(function(result){
        preferencesState.pendingPreferences.delete("radioSources");
        if (result.ok && sessionState.snapshot) sessionState.snapshot.radioSources = nextIds;
        if (sessionState.snapshot) renderPreferences(sessionState.snapshot);
        if (sheetsState.sheetOpen && sheetsState.sheetKind === "radioSources") showRadioSources();
        poll();
      });
      return;
    }
    var shelfOpt = target.closest<HTMLButtonElement>("[data-shelf-opt]");
    if (shelfOpt && !shelfOpt.disabled && sessionState.snapshot && !sessionState.snapshot.restoreBusy){
      var shelfId = shelfOpt.getAttribute("data-shelf-opt");
      var pendingKey = "shelf:" + shelfId;
      if (!shelfId || preferencesState.pendingPreferences.has(pendingKey)) return;
      var curShelf = ((sessionState.snapshot.homeShelves || []).filter(function(item){ return item.id === shelfId; }))[0];
      if (!curShelf) return;
      var nextVisible = !curShelf.visible;
      preferencesState.pendingPreferences.add(pendingKey);
      shelfOpt.disabled = true;
      send("homeShelf", JSON.stringify({id:shelfId, visible:nextVisible})).then(function(result){
        preferencesState.pendingPreferences.delete(pendingKey);
        if (result.ok && sessionState.snapshot && sessionState.snapshot.homeShelves){
          sessionState.snapshot.homeShelves.forEach(function(item){ if (item.id === shelfId) item.visible = nextVisible; });
        }
        if (sessionState.snapshot) renderPreferences(sessionState.snapshot);
        if (sheetsState.sheetOpen && sheetsState.sheetKind === "homeShelves") showHomeShelves();
        poll();
      });
      return;
    }
    var srcSheetMove = target.closest<HTMLButtonElement>("[data-src-sheet-move]");
    if (srcSheetMove && !srcSheetMove.disabled && sheetsState.sheetSourceDetailId && sessionState.snapshot && sessionState.snapshot.sources){
      var dir = srcSheetMove.getAttribute("data-src-sheet-move");
      var ids = sessionState.snapshot.sources.map(function(item){ return item.id; });
      var curIdx = ids.indexOf(sheetsState.sheetSourceDetailId);
      if (curIdx >= 0){
        var targetIdx = dir === "top" ? 0 : dir === "up" ? Math.max(0, curIdx - 1) : Math.min(ids.length - 1, curIdx + 1);
        if (targetIdx !== curIdx){
          ids.splice(curIdx, 1);
          ids.splice(targetIdx, 0, sheetsState.sheetSourceDetailId);
          commitSourceOrder(ids);
          showSourceDetail(sheetsState.sheetSourceDetailId);
        }
      }
      return;
    }
    var srcSheetFeed = target.closest<HTMLButtonElement>("[data-src-sheet-feed]");
    if (srcSheetFeed && sheetsState.sheetSourceDetailId && sessionState.snapshot){
      var feedSrc = ((sessionState.snapshot.sources || []).filter(function(item){ return item.id === sheetsState.sheetSourceDetailId; }))[0];
      var feedKind = srcSheetFeed.getAttribute("data-src-sheet-feed");
      if (feedSrc && feedKind) openAccountFeed(feedSrc, feedKind);
      return;
    }
    var srcPlatformOpt = target.closest<HTMLButtonElement>("[data-src-platform-opt]");
    if (srcPlatformOpt && !srcPlatformOpt.disabled && sheetsState.sheetSourceDetailId && sessionState.snapshot){
      var targetId = sheetsState.sheetSourceDetailId;
      var chosenPlatform = srcPlatformOpt.getAttribute("data-src-platform-opt") || "";
      $("sheet-body").querySelectorAll("button").forEach(function(button){ button.disabled = true; });
      send("sourcePlatform", JSON.stringify({id:targetId, platform:chosenPlatform})).then(function(res){
        if (res && res.ok){
          if (res.message) toast(res.message);
          if (sessionState.snapshot && sessionState.snapshot.sources){
            sessionState.snapshot.sources.forEach(function(s){
              if (s.id === targetId){
                s.platformOverride = chosenPlatform;
                var matched = ((sessionState.snapshot.platformChoices || []).filter(function(c){ return String(c.id || "") === chosenPlatform; }))[0];
                if (matched && chosenPlatform) s.platformLabel = matched.label;
              }
            });
          }
          poll();
          showSourceDetail(targetId);
        } else if (sheetsState.sheetOpen && sheetsState.sheetKind === "sourcePlatform") {
          showSourcePlatformSheet(targetId);
        }
      });
      return;
    }
    var srcSheetAct = target.closest<HTMLButtonElement>("[data-src-sheet-act]");
    if (srcSheetAct && !srcSheetAct.disabled && sheetsState.sheetSourceDetailId && sessionState.snapshot){
      var actId = sheetsState.sheetSourceDetailId;
      var actSrc = ((sessionState.snapshot.sources || []).filter(function(item){ return item.id === actId; }))[0];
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
        submitAction(srcSheetAct, "sourceAccountRefresh", actId, $("sources-result"), function(){ delete cloudState.cloudPlaylists[actId]; cloudState.cloudSignature = ""; }).then(function(){
          srcSheetAct.classList.remove("busy");
          poll();
        });
      } else if (actName === "update"){
        closeSheet();
        submitAction(null, "sourceUpdate", actId, $("sources-result"), function(){ delete cloudState.cloudPlaylists[actId]; cloudState.cloudSignature = ""; });
      } else if (actName === "reset"){
        confirmAction("重置配置", "重置音源「" + actSrc.name + "」填写的参数和本机保存的登录信息？音源、收藏与歌单会保留", function(){
          closeSheet();
          submitAction(null, "sourceResetConfig", actId, $("sources-result"), function(){
            delete cloudState.cloudPlaylists[actId];
            cloudState.cloudSignature = "";
            sourcesState.openConfig = null;
            sourcesState.sourcesSignature = "";
            poll();
          });
        });
      } else if (actName === "remove"){
        confirmAction("移除音源", "删除音源「" + actSrc.name + "」？收藏与播放记录不会受影响", function(){
          closeSheet();
          removeSource(actSrc);
        });
      }
      return;
    }
    var setting = target.closest<HTMLButtonElement>("[data-setting-choice]");
    if (setting && sheetsState.sheetPreferenceKey){
      var key = sheetsState.sheetPreferenceKey, value = setting.getAttribute("data-setting-choice");
      var backendKey = key === "preferredQuality" ? "quality" : key;
      if (preferencesState.pendingPreferences.has(key) || sessionState.snapshot.restoreBusy || !preferenceChoices(key, sessionState.snapshot).some(function(choice){ return choice.id === value; })) return;
      preferencesState.pendingPreferences.add(key);
      $("sheet-body").querySelectorAll("button").forEach(function(button){ button.disabled = true; });
      send("preference", JSON.stringify({key:backendKey,value:value})).then(function(result){
        preferencesState.pendingPreferences.delete(key);
        if (result.ok) {
          if (key === "pluginWorkerLimit" || key === "playerIdleMinutes" || key === "loudnessTargetLufs") {
            sessionState.snapshot[key] = Number(value);
          } else {
            sessionState.snapshot[key] = value;
          }
        }
        renderPreferences(sessionState.snapshot);
        if (result.ok && sheetsState.sheetOpen && sheetsState.sheetKind === "preference" && sheetsState.sheetPreferenceKey === key){ closeSheet(); toast("已更新设置"); }
        else if (sheetsState.sheetOpen && sheetsState.sheetKind === "preference" && sheetsState.sheetPreferenceKey === key) showPreference(key);
        poll();
      });
      return;
    }
    var songAction = target.closest<HTMLButtonElement>("[data-song-action]");
    if (songAction && searchState.searchActionTarget){
      var placement = songAction.getAttribute("data-song-action");
      var payload = {...searchState.searchActionTarget, placement:placement};
      send("queueSearchResult", JSON.stringify(payload), function(result){
        closeSheet(); toast(placement === "next" ? "已设为下一首" : result?.alreadyQueued ? "已移到队尾" : "已添加到播放队列");
      });
      return;
    }
    var queuePage = target.closest<HTMLButtonElement>("[data-queue-page]");
    if (queuePage){
      var pageArg = queuePage.getAttribute("data-queue-page");
      send("queuePage", pageArg, function(){
        if (pageArg === "-1") requestQueueCenter();
        else requestQueueScrollTop();
        poll();
      });
      return;
    }

    var quality = target.closest<HTMLButtonElement>("[data-quality]");
    if (quality){ send("quality", quality.getAttribute("data-quality"), function(){ closeSheet(); poll(); }); return; }
    var mode = target.closest<HTMLButtonElement>("[data-mode]");
    if (mode){ send("mode", mode.getAttribute("data-mode"), function(){ closeSheet(); poll(); }); return; }
    var more = target.closest<HTMLButtonElement>(".queue-more");
    if (more){
      var expand = more.getAttribute("aria-expanded") !== "true";
      $("sheet-body").querySelectorAll('.queue-more[aria-expanded="true"]').forEach(function(button){
        if (button !== more) setQueueExpanded(button, false);
      });
      setQueueExpanded(more, expand);
      return;
    }
    var move = target.closest<HTMLButtonElement>("[data-queue-move]");
    if (move && !move.disabled){
      var row = move.closest(".queue-row");
      var item = row.querySelector(".queue-item");
      var where = move.getAttribute("data-queue-move");
      move.disabled = true;
      send("queueMove", JSON.stringify({index:Number(item.getAttribute("data-queue")), key:item.getAttribute("data-queue-key"),
        entryId:item.getAttribute("data-queue-entry"), placement:where}), function(){
        toast(where === "next" ? "已设为下一首" : "已移到队尾");
        var trigger = row.querySelector<HTMLButtonElement>(".queue-more");
        setQueueExpanded(trigger, false);
        if (trigger.isConnected) trigger.focus({preventScroll:true});
        poll();
      }).then(function(){ move.disabled = false; });
      return;
    }
    var queueRemove = target.closest<HTMLButtonElement>("[data-queue-remove]");
    if (queueRemove && !queueRemove.disabled){
      var rmIndex = Number(queueRemove.getAttribute("data-queue-remove"));
      var rmKey = queueRemove.getAttribute("data-queue-key") || "";
      var rmEntryId = queueRemove.getAttribute("data-queue-entry") || "";
      var rmTitle = queueRemove.getAttribute("data-queue-title") || "歌曲";
      confirmAction("移出队列", "确定将「" + rmTitle + "」移出播放列表？", function(){
        queueRemove.disabled = true;
        send("queueRemove", JSON.stringify({index: rmIndex, key: rmKey, entryId: rmEntryId}), function(){
          toast("已移出：" + rmTitle);
        }).then(function(res){
          if ((!res || !res.ok) && queueRemove.isConnected) queueRemove.disabled = false;
        });
      });
      return;
    }
    var song = target.closest<HTMLButtonElement>("[data-queue]");
    if (song){ send("queuePlay", JSON.stringify({index:Number(song.getAttribute("data-queue")),key:song.getAttribute("data-queue-key"),entryId:song.getAttribute("data-queue-entry") || ""}), function(){ closeSheet(); poll(); }); return; }
    var source = target.closest<HTMLButtonElement>("[data-search-source]");
    if (source) toggleDraftSource(source.getAttribute("data-search-source"));
  });
  document.addEventListener("keydown", function(event){
    if (!sheetsState.sheetOpen) return;
    if (event.key === "Escape"){ event.preventDefault(); closeSheet(); return; }
    if (event.key === "Tab"){
      var buttons = Array.from($("sheet").querySelectorAll<HTMLElement>("button:not(:disabled),input:not(:disabled),textarea:not(:disabled),select:not(:disabled)")).filter(function(control){ return !control.closest("[hidden]"); });
      var first = buttons[0], last = buttons[buttons.length - 1];
      if (event.shiftKey && document.activeElement === first){ event.preventDefault(); last.focus(); }
      else if (!event.shiftKey && document.activeElement === last){ event.preventDefault(); first.focus(); }
    }
  });
  ["import-form", "sheet-form"].forEach(function(id){
    $(id).addEventListener("input", function(){ dismissFeedback($(id === "import-form" ? "import-result" : "sheet-result")); });
  });
}
