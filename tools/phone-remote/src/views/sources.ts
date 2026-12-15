import type { RemoteAccountInfo, RemoteSource } from "../api/snapshot";
import { openSourceConfig } from "../sheets/modal";
import { navigationState, sessionState, sourcesState } from "../store/state";
import { $, esc } from "./dom";
import { showTab } from "./player";

export function jumpToSourceSettings(sourceId, openForm){
  navigationState.tabChosen = true;
  showTab("sources");
  try { history.replaceState(null, "", "#sources"); } catch (e) {}
  sourcesState.sourcesOpen = true;
  try { sessionStorage.setItem("prism-sources-open", "1"); } catch (e) {}
  applySourcesFold();
  requestAnimationFrame(function(){
    var node = sourceId ? sourceNode(sourceId) : $("sources").querySelector(".src");
    if (!node) return;
    node.scrollIntoView({block:"center"});
    if (openForm){
      var targetSource = null;
      ((sessionState.snapshot && sessionState.snapshot.sources) || []).forEach(function(entry){ if (entry.id === (sourceId || node.getAttribute("data-id"))) targetSource = entry; });
      if (targetSource) openSourceConfig(targetSource);
    }
  });
}

export function applySourcesFold(){
  var box = $("sources");
  var show = sourcesState.sourcesOpen || sourcesState.batchMode || !box.querySelector(".src");
  box.hidden = !show;
  $("sources-fold").setAttribute("aria-expanded", show ? "true" : "false");
}
export function renderSources(list: RemoteSource[]){
  var box = $("sources");
  list = list || [];
  var subscriptions = (sessionState.snapshot && sessionState.snapshot.subscriptions) || [];
  var subsBtn = $("sources-subs-btn");
  if (subsBtn){
    subsBtn.hidden = !subscriptions.length;
    subsBtn.textContent = "订阅管理（" + subscriptions.length + "）";
  }
  var batchBtn = $("sources-batch-btn");
  var batchBar = $("sources-batch-bar");
  var manageBar = $("sources-manage-bar");
  var idSet: Record<string, boolean> = {};
  list.forEach(function(s){ idSet[s.id] = true; });
  Object.keys(sourcesState.batchSelected).forEach(function(id){
    if (!idSet[id]) delete sourcesState.batchSelected[id];
  });
  if (!list.length && sourcesState.batchMode){
    sourcesState.batchMode = false;
    sourcesState.batchSelected = {};
  }
  if (manageBar) manageBar.hidden = sourcesState.batchMode;
  if (batchBtn){
    batchBtn.hidden = !list.length || sourcesState.batchMode;
  }
  var importFold = $("import-fold");
  if (!list.length){
    if (batchBar) batchBar.hidden = true;
    if (importFold && !importFold.dataset.userToggled) importFold.open = true;
    if (sourcesState.sourcesSignature !== "empty"){ box.innerHTML = '<p class="empty">还没有音源，展开下方「导入插件或订阅」添加吧</p>'; sourcesState.sourcesSignature = "empty"; }
    return;
  }
  if (batchBar){
    batchBar.hidden = !sourcesState.batchMode;
    if (sourcesState.batchMode){
      var selectedList = list.filter(function(s){ return !!sourcesState.batchSelected[s.id]; });
      var disabledCount = list.filter(function(s){ return !s.enabled; }).length;
      var selCount = selectedList.length;
      var allSelected = list.length > 0 && selCount >= list.length;
      var countEl = $("sources-batch-count");
      if (countEl) countEl.textContent = selCount ? ("已选 " + selCount + " / " + list.length + " 个音源") : "点击下方音源勾选";
      var allBtn = $("sources-batch-all");
      if (allBtn) allBtn.textContent = allSelected ? "取消全选" : "全选";
      var disBtn = $("sources-batch-disabled");
      if (disBtn){
        disBtn.hidden = !disabledCount;
        disBtn.textContent = "选已停用（" + disabledCount + "）";
      }
      var enBtn = $("sources-batch-enable") as HTMLButtonElement;
      if (enBtn){
        var canEnable = selectedList.some(function(s){ return !s.enabled; });
        enBtn.hidden = !canEnable;
        enBtn.disabled = !canEnable;
      }
      var offBtn = $("sources-batch-disable") as HTMLButtonElement;
      if (offBtn){
        var canDisable = selectedList.some(function(s){ return !!s.enabled; });
        offBtn.hidden = !canDisable;
        offBtn.disabled = !canDisable;
      }
      var rmBtn = $("sources-batch-remove") as HTMLButtonElement;
      if (rmBtn){
        rmBtn.hidden = !selCount;
        rmBtn.disabled = !selCount;
        rmBtn.textContent = selCount ? ("移除（" + selCount + "）") : "移除";
      }
    }
  }
  /* Rebuilding the list while someone is typing in a config form or dragging would break interaction. */
  if (sourcesState.openConfig || sourcesState.sourceDragging) return;
  var batchKey = sourcesState.batchMode ? ("batch:" + list.map(function(s){ return sourcesState.batchSelected[s.id] ? s.id : ""; }).join(",")) : "normal";
  var signature = batchKey + "|" + JSON.stringify(list.map(function(s){
    return [s.id, s.name, s.author, s.enabled, s.version, s.canUpdate, s.pinnedVersion, s.canPinVersion, s.canRemove, s.supportsSearch, s.supportsAccountInfo, s.supportsUserPlaylists, s.supportsDailyRecommend, s.supportsPersonalRadar, s.accountFeedReady, s.accountFeedNeedsLogin, s.accountInfo, s.capabilities, s.healthStatus, s.healthLabel, (s.fields || []).length];
  }));
  if (signature === sourcesState.sourcesSignature) return;
  sourcesState.sourcesSignature = signature;
  var focused = document.activeElement;
  var focusedSource = focused && box.contains(focused) ? focused.closest(".src") : null;
  var focusedId = focusedSource && focusedSource.getAttribute("data-id");
  var focusedAction = focusedSource && focused.getAttribute("data-act");
  var canReorder = !sourcesState.batchMode && list.length > 1;
  var main = document.querySelector(".main");
  var keepScroll = (navigationState.tab === "sources" && main) ? main.scrollTop : null;
  var hintHtml = canReorder ? '<p class="src-order-hint">拖动左侧手柄调整顺序，首页、云端、搜索及自动换源将同步生效</p>' : '';
  box.innerHTML = hintHtml + '<div class="src-flat">' + list.map(function(s){ return sourceMarkup(s, canReorder, sourcesState.batchMode, !!sourcesState.batchSelected[s.id]); }).join("") + '</div>';
  if (focusedId && focusedAction){
    var row = sourceNode(focusedId), target = row && row.querySelector<HTMLButtonElement>('[data-act="' + focusedAction + '"]');
    if (target && !target.disabled) target.focus({preventScroll:true});
  }
  if (keepScroll !== null && main) main.scrollTop = keepScroll;
}
export function accountMarkup(info: RemoteAccountInfo){
    if (!info) return "";
    var profile = info.profile || {};
    var label = info.statusLabel || info.shortLabel || "状态未知";
    var who = profile.nickname ? (profile.nickname + " · " + label) : label;
    var parts = ['<span class="src-account-pill" data-status="' + esc(info.status || "unknown") + '">' + esc(who) + "</span>"];
    if (info.level) parts.push('<span class="src-account-level">' + esc(info.level) + "</span>");
    (info.entitlements || []).slice(0, 3).forEach(function(item){
      if (!item || !item.name) return;
      var entText = item.name + (item.statusLabel ? " · " + item.statusLabel : "");
      parts.push('<span class="src-account-ent">' + esc(entText) + "</span>");
    });
    if (info.checkedAtLabel) parts.push("<span>" + esc(info.checkedAtLabel) + "</span>");
    return '<div class="src-account">' + parts.join("") + "</div>";
}
export function healthMarkup(s: RemoteSource){
    if (!s.enabled || !s.healthLabel || s.healthStatus !== "FAILING") return "";
    return '<div><span class="src-health-pill" data-health="FAILING">' + esc(s.healthLabel) + "</span></div>";
}
function compactAccountBadge(s: RemoteSource){
    var info = s.accountInfo;
    if (info && info.status === "authenticated"){
      var authLabel = (info.profile && info.profile.nickname) || info.statusLabel || "已登录";
      return '<span class="src-badge" data-status="authenticated">' + esc(authLabel) + '</span>';
    }
    if (info && info.status === "expired"){
      return '<span class="src-badge" data-status="expired">' + esc(info.statusLabel || "登录已过期") + '</span>';
    }
    if (s.accountFeedReady){
      return '<span class="src-badge" data-status="authenticated">已登录</span>';
    }
    if (s.accountFeedNeedsLogin || (info && info.status === "unauthenticated")){
      return '<span class="src-badge" data-status="unauthenticated">未登录</span>';
    }
    return "";
}
function sourceMarkup(s: RemoteSource, canReorder: boolean, batchMode: boolean, batchChecked: boolean){
    var pinMark = s.pinnedVersion
      ? '<span class="src-pin-icon" title="已锁定当前版本" aria-label="已锁定当前版本"><svg viewBox="0 0 24 24" aria-hidden="true"><rect x="5" y="11" width="14" height="10" rx="2"/><path d="M8 11V8a4 4 0 0 1 8 0v3"/></svg></span>'
      : "";
    var failBadge = (s.enabled && s.healthStatus === "FAILING" && s.healthLabel)
      ? '<span class="src-badge" data-health="FAILING">' + esc(s.healthLabel) + '</span>'
      : "";
    var accBadge = s.enabled ? compactAccountBadge(s) : "";
    var metaLine = [s.version ? "v" + s.version : "", s.author].filter(Boolean).join(" · ") || "音源插件";
    if (batchMode){
      var checkMark = batchChecked
        ? '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 13l4 4L19 7"/></svg>'
        : "";
      return '<div class="src' + (s.enabled ? "" : " off") + (batchChecked ? " batch-selected" : "") + '" data-id="' + esc(s.id) + '">'
        + '<button type="button" class="src-batch-row" data-act="batch-toggle" aria-pressed="' + (batchChecked ? "true" : "false") + '">'
        + '<span class="src-batch-check' + (batchChecked ? " on" : "") + '">' + checkMark + '</span>'
        + '<span class="src-batch-copy">'
        + '<span class="src-title-row"><b>' + esc(s.name) + '</b>' + pinMark + '</span>'
        + '<small>' + esc(metaLine) + '</small>'
        + '</span>'
        + '<span class="src-batch-state' + (s.enabled ? " on" : "") + '">' + (s.enabled ? "已启用" : "已停用") + '</span>'
        + '</button>'
        + '</div>';
    }
    var dragHandle = canReorder
      ? '<span class="src-drag" data-drag-handle="1" aria-label="拖动调整顺序"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 7h14M5 12h14M5 17h14"/></svg></span>'
      : "";
    return '<div class="src' + (canReorder ? " has-drag" : "") + (s.enabled ? "" : " off") + '" data-id="' + esc(s.id) + '">'
      + dragHandle
      + '<button type="button" class="src-info" data-act="menu" aria-label="管理音源：' + esc(s.name) + '">'
      + '<span class="src-title-row"><b>' + esc(s.name) + '</b>' + pinMark + failBadge + accBadge + '</span>'
      + '<small>' + esc(metaLine) + '</small>'
      + '</button>'
      + '<button type="button" class="src-more" data-act="menu" aria-label="' + esc(s.name) + ' 更多操作">⋯</button>'
      + '<button type="button" class="switch' + (s.enabled ? " on" : "") + '" data-act="toggle" aria-pressed="' + (s.enabled ? "true" : "false")
      + '" aria-label="' + esc(s.name) + (s.enabled ? " 已启用" : " 已停用") + '"></button>'
      + '</div>';
}
export function sourceNode(id: string){
  var nodes = document.querySelectorAll(".src");
  for (var i = 0; i < nodes.length; i++) if (nodes[i].getAttribute("data-id") === id) return nodes[i];
  return null;
}
