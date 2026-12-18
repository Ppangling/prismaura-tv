import { openSheet, closeSheet } from "../sheets/modal";
import { poll } from "../api/client";
import { cloudState, sessionState } from "../store/state";
import { $, toast } from "../views/dom";
import { openAccountFeed, openAccountFeedSheet } from "../views/account-feeds";
import { activeCloudSource, allCloudSources, cloudAccountFingerprint, cloudAccountProfileKey, cloudEntryFor, loadCloudPlaylists, renderCloud } from "../views/cloud";
import { jumpToSourceSettings } from "../views/sources";

export function bindCloudEvents() {
  $("cloud-refresh").addEventListener("click", function(){
    var src = activeCloudSource();
    if (!src) return;
    if (src.accountFeedReady && src.supportsUserPlaylists){
      loadCloudPlaylists(src.id, false, true);
    } else {
      toast("已刷新云端状态");
    }
    poll();
  });
  $("cloud-settings").addEventListener("click", function(){
    var src = activeCloudSource();
    jumpToSourceSettings(src && src.id);
  });
  $("cloud-login-nudge-btn").addEventListener("click", function(){
    var list = (sessionState.snapshot && sessionState.snapshot.sources) || [];
    var target = list.filter(function(item){ return item.enabled && item.accountFeedNeedsLogin; })[0]
      || allCloudSources().filter(function(item){ return !item.accountFeedReady; })[0];
    jumpToSourceSettings(target && target.id);
  });
  $("cloud-switch").addEventListener("click", function(){ openSheet("切换云端账号", "", "cloud-sources"); });
  $("cloud-sources").addEventListener("click", function(event){
    var target = event.target as Element;
    var srcBtn = target.closest<HTMLButtonElement>("[data-cloud-source]");
    if (srcBtn){
      closeSheet();
      var nextId = srcBtn.getAttribute("data-cloud-source");
      if (nextId && nextId !== cloudState.cloudSourceId){
        cloudState.cloudSourceId = nextId;
        cloudState.cloudSignature = "";
        if (sessionState.snapshot){
          var ready = (sessionState.snapshot.sources || []).filter(function(item){ return item.enabled && item.accountFeedReady; });
          renderCloud(sessionState.snapshot, ready);
        }
      }
      return;
    }
  });
  $("panel-cloud").addEventListener("click", function(event){
    var target = event.target as Element;
    var loginBtn = target.closest<HTMLButtonElement>("[data-cloud-login]");
    if (loginBtn){
      var loginSourceId = loginBtn.getAttribute("data-cloud-login") || (activeCloudSource() && activeCloudSource().id);
      jumpToSourceSettings(loginSourceId);
      return;
    }
    var src = activeCloudSource();
    if (!src || !src.accountFeedReady) return;
    var pickBtn = target.closest<HTMLButtonElement>("[data-cloud-pick]");
    if (pickBtn){
      openAccountFeed(src, pickBtn.getAttribute("data-cloud-pick"));
      return;
    }
    var openSheetBtn = target.closest<HTMLButtonElement>("[data-cloud-open-sheet]");
    if (openSheetBtn){
      var fp = cloudAccountFingerprint(src);
      var entry = cloudState.cloudPlaylists[src.id];
      if (!entry || entry.accountFingerprint !== fp || !entry.items.length){
        delete cloudState.cloudPlaylists[src.id];
        loadCloudPlaylists(src.id, false, false);
        return;
      }
      var idx = Number(openSheetBtn.getAttribute("data-cloud-open-sheet"));
      cloudState.accountFeed = {
        pluginId: src.id,
        pluginName: src.name || src.id,
        accountFingerprint: fp,
        accountSessionRevision: src.accountSessionRevision || "",
        accountFeedReady: !!src.accountFeedReady,
        accountProfileKey: cloudAccountProfileKey(src),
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
        directSheet: true,
        sheet: null
      };
      openAccountFeedSheet(idx, false);
      return;
    }
    var retryBtn = target.closest<HTMLButtonElement>("[data-cloud-retry]");
    if (retryBtn){
      var rEntry = cloudEntryFor(src.id);
      var retryAppend = !!rEntry.lastAppend && rEntry.items.length > 0 && !rEntry.isEnd;
      var retryRefresh = !retryAppend && (!!rEntry.lastRefresh || rEntry.items.length === 0);
      loadCloudPlaylists(src.id, retryAppend, retryRefresh);
      return;
    }
    var moreBtn = target.closest<HTMLButtonElement>("[data-cloud-more]");
    if (moreBtn){
      loadCloudPlaylists(src.id, true, false);
    }
  });
}
