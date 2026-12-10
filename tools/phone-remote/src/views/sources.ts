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
  var show = sourcesState.sourcesOpen || !box.querySelector(".src");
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
  var importFold = $("import-fold");
  if (!list.length){
    if (importFold && !importFold.dataset.userToggled) importFold.open = true;
    if (sourcesState.sourcesSignature !== "empty"){ box.innerHTML = '<p class="empty">还没有音源，展开下方「导入插件或订阅」添加吧</p>'; sourcesState.sourcesSignature = "empty"; }
    return;
  }
  /* Rebuilding the list while someone is typing in a config form or dragging would break interaction. */
  if (sourcesState.openConfig || sourcesState.sourceDragging) return;
  var signature = JSON.stringify(list.map(function(s){
    return [s.id, s.name, s.author, s.enabled, s.version, s.canUpdate, s.pinnedVersion, s.canPinVersion, s.canRemove, s.supportsSearch, s.supportsAccountInfo, s.supportsUserPlaylists, s.supportsDailyRecommend, s.supportsPersonalRadar, s.accountFeedReady, s.accountFeedNeedsLogin, s.accountInfo, s.capabilities, s.healthStatus, s.healthLabel, (s.fields || []).length];
  }));
  if (signature === sourcesState.sourcesSignature) return;
  sourcesState.sourcesSignature = signature;
  var focused = document.activeElement;
  var focusedSource = focused && box.contains(focused) ? focused.closest(".src") : null;
  var focusedId = focusedSource && focusedSource.getAttribute("data-id");
  var focusedAction = focusedSource && focused.getAttribute("data-act");
  var canReorder = list.length > 1;
  var main = document.querySelector(".main");
  var keepScroll = (navigationState.tab === "sources" && main) ? main.scrollTop : null;
  var hintHtml = canReorder ? '<p class="src-order-hint">拖动左侧手柄调整顺序，首页、云端、搜索及自动换源将同步生效</p>' : '';
  box.innerHTML = hintHtml + '<div class="src-flat">' + list.map(function(s){ return sourceMarkup(s, canReorder); }).join("") + '</div>';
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
function compactAccountBadge(info: RemoteAccountInfo){
    if (!info || !info.status) return "";
    if (info.status !== "authenticated" && info.status !== "expired") return "";
    var label = info.status === "authenticated"
      ? ((info.profile && info.profile.nickname) || info.statusLabel || "已登录")
      : (info.statusLabel || "登录已过期");
    return '<span class="src-badge" data-status="' + esc(info.status) + '">' + esc(label) + '</span>';
}
function sourceMarkup(s: RemoteSource, canReorder: boolean){
    var pinMark = s.pinnedVersion
      ? '<span class="src-pin-icon" title="已锁定当前版本" aria-label="已锁定当前版本"><svg viewBox="0 0 24 24" aria-hidden="true"><rect x="5" y="11" width="14" height="10" rx="2"/><path d="M8 11V8a4 4 0 0 1 8 0v3"/></svg></span>'
      : "";
    var failBadge = (s.enabled && s.healthStatus === "FAILING" && s.healthLabel)
      ? '<span class="src-badge" data-health="FAILING">' + esc(s.healthLabel) + '</span>'
      : "";
    var accBadge = s.enabled ? compactAccountBadge(s.accountInfo) : "";
    var metaLine = [s.version ? "v" + s.version : "", s.author].filter(Boolean).join(" · ") || "音源插件";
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
