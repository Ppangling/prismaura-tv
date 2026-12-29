import { hostName, playbackState, qualityName, sessionState, sourcesState } from "../store/state";
import { base, preview } from "./config";
import { sample } from "./preview";
import { $, toast } from "../views/dom";
import { displayedPosition } from "../store/playback-clock";
import type { RemoteSnapshot } from "./snapshot";

interface ActionResult {
  ok: boolean;
  error?: string;
  message?: string;
  token?: string;
  next?: number;
  entryId?: string;
  songsAhead?: number;
  waitLabel?: string;
  alreadyQueued?: boolean;
  generation?: number;
  candidates?: Array<{ title: string; artist: string; album: string; duration: string }>;
  taskKey?: string;
  taskRevision?: number;
}

interface PendingTask {
  revision: number;
  feedback?: HTMLElement;
  finish(result: ActionResult): void;
  timer?: number;
}

var pendingTasks = new Map<string, PendingTask>();
var receiveSnapshot: (snapshot: RemoteSnapshot) => void;

export function bindSnapshotReceiver(receiver: (snapshot: RemoteSnapshot) => void) {
  receiveSnapshot = receiver;
}

export var partyClientId = "";
try {
  partyClientId = (localStorage.getItem("prism-client-id") || "").replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32);
  if (!partyClientId) {
    var bytes = new Uint8Array(16);
    if (typeof crypto !== "undefined" && typeof crypto.getRandomValues === "function") {
      crypto.getRandomValues(bytes);
    } else {
      for (var b = 0; b < bytes.length; b++) bytes[b] = Math.floor(Math.random() * 256);
    }
    partyClientId = Array.from(bytes, function(v){ return (v + 256).toString(16).slice(1); }).join("");
    localStorage.setItem("prism-client-id", partyClientId);
  }
} catch (e) {
  partyClientId = Math.random().toString(36).slice(2, 12);
}

export function online(ok: boolean, expired?: boolean){
  if (!ok && sessionState.disconnects === 0 && sessionState.snapshot && sessionState.snapshot.advancing){
    sessionState.snapshot = Object.assign({}, sessionState.snapshot, {position:displayedPosition(performance.now()),advancing:false});
    $("dur").classList.remove("pulsing");
  }
  if (expired) sessionState.sessionExpired = true;
  else if (ok) sessionState.sessionExpired = false;
  sessionState.disconnects = ok ? 0 : sessionState.disconnects + 1;
  $("link").classList.toggle("on", !!ok);
  $("link-text").textContent = ok ? "已连接" : expired ? "会话已失效" : sessionState.disconnects < 3 ? "正在重连" : "连接已断开";
  var host = hostName();
  $("connection-help").textContent = expired
    ? "当前连接已失效（" + host + "已切换模式或结束遥控），请在" + host + "重新扫码连接。"
    : sessionState.disconnects >= 3
      ? "连接已断开，" + host + "可能已结束遥控，请重新扫码（或保持同一网络与应用前台）。"
      : "暂时无法连接" + host + "，正在重试。请保持同一网络和应用前台；会话结束或过期后需重新扫码。";
  $("connection-help").hidden = !!ok;
  if (!ok && (expired || sessionState.disconnects >= 3)) pendingTasks.forEach(function(pending){
    pending.finish({ok:false,error:expired ? "当前连接已失效，请在" + host + "重新扫码后重试" : "连接已中断，无法确认结果。输入已保留，请检查" + host + "后重试"});
  });
  if (sessionState.sessionExpired) {
    clearTimeout(sessionState.pollTimer);
    sessionState.pollTimer = 0;
  }
}

export function fetchJson<T = any>(path: string, options?: RequestInit, timeoutMs?: number): Promise<T>{
  var controller = new AbortController();
  var timer = setTimeout(function(){ controller.abort(); }, timeoutMs || 10000);
  options = options || {}; options.signal = controller.signal; options.cache = "no-store";
  return fetch(base + path, options).then(function(r){
    if (r.status === 401 || r.status === 403){
      return r.json().then(function(j){
        if (j && j.code && j.code !== "SESSION_EXPIRED") return j;
        throw Object.assign(new Error("expired"), {expired: true});
      }, function(){
        throw Object.assign(new Error("expired"), {expired: true});
      });
    }
    if (!r.ok && path.indexOf("/state") === 0) throw new Error("state");
    return r.json();
  }).then(function(j){
    clearTimeout(timer); return j;
  }, function(error){ clearTimeout(timer); throw error; });
}
export function settleTasks(s: RemoteSnapshot){
  pendingTasks.forEach(function(pending, key){
    var task = s.tasks && s.tasks[key];
    if (!task || task.revision < pending.revision) return;
    if (task.revision > pending.revision){ pending.finish({ok:false,error:"操作状态已更新，请查看" + hostName() + "或重新选择"}); return; }
    if (pending.feedback) setFeedback(pending.feedback, task.message, !!task.failed, !!task.running, task.revision);
    if (!task.running) pending.finish({ok:!task.failed,error:task.failed ? task.message : "",message:task.message});
  });
}
function waitTask(j: ActionResult, feedback?: HTMLElement){
  return new Promise<ActionResult>(function(resolve){
    var previous = pendingTasks.get(j.taskKey);
    if (previous) previous.finish({ok:false,error:"操作状态已更新，请查看" + hostName()});
    var pending: PendingTask = {
      revision: j.taskRevision,
      feedback: feedback,
      finish: function(result) {
        clearTimeout(pending.timer);
        pendingTasks.delete(j.taskKey);
        resolve(result);
      }
    };
    if (feedback) feedback.dataset.revision = String(j.taskRevision);
    pending.timer = setTimeout(function(){ pending.finish({ok:false,error:"操作尚未确认完成，请查看" + hostName() + "；输入已保留"}); }, 300000);
    pendingTasks.set(j.taskKey, pending);
    poll();
    if (sessionState.snapshot) settleTasks(sessionState.snapshot);
  });
}
function resultScope(node: HTMLElement){ return node.id === "sheet-result" ? "importSheet" : "sources"; }
function latestTask(s: RemoteSnapshot, scope: string){
  return Object.keys(s && s.tasks || {}).filter(function(key){
    return scope === "importSheet" ? key === "importSheet" : key === "import" || key === "sources" || key.indexOf("source:") === 0;
  }).map(function(key){ return {key:key,task:s.tasks[key]}; }).sort(function(a,b){ return b.task.revision-a.task.revision; })[0];
}
export function dismissFeedback(node: HTMLElement){
  if (node.dataset.localPending) return;
  var hadFocus = node.contains(document.activeElement);
  var scope = resultScope(node), latest = latestTask(sessionState.snapshot, scope);
  sourcesState.dismissedResults[scope] = Math.max(sourcesState.dismissedResults[scope], Number(node.dataset.revision) || 0, latest ? latest.task.revision : 0);
  (scope === "sources" ? [$("sources-result"), $("import-result"), node] : [node]).forEach(function(item){
    if (!item.dataset.localPending) { item.hidden = true; delete item.dataset.localResult; }
  });
  if (hadFocus){
    var form = node.closest("form") || $(scope === "importSheet" ? "sheet-form" : node.id === "import-result" ? "import-form" : "sources-update");
    var target = form && (form.tagName === "BUTTON" ? form : form.querySelector<HTMLButtonElement>('button[type="submit"]'));
    if (target) target.focus({preventScroll:true});
  }
}
function setFeedback(node: HTMLElement, message: string, failed: boolean, running: boolean, revision?: number){
  if (!node) return;
  var copy = node.querySelector(".feedback-copy");
  if (!copy){
    node.textContent = "";
    copy = document.createElement("span"); copy.className = "feedback-copy"; node.appendChild(copy);
    var close = document.createElement("button"); close.type = "button"; close.className = "feedback-dismiss";
    close.textContent = "×"; close.setAttribute("aria-label", "关闭操作提示");
    close.addEventListener("click", function(){ dismissFeedback(node); }); node.appendChild(close);
  }
  copy.textContent = message || "";
  node.hidden = !message;
  node.classList.toggle("failed", !!failed);
  node.dataset.running = String(!!running);
  if (revision) node.dataset.revision = String(revision);
  node.querySelector<HTMLButtonElement>(".feedback-dismiss").hidden = !!running;
}
export function renderTaskMessages(s: RemoteSnapshot){
  ["sources", "importSheet"].forEach(function(scope){
    var latest = latestTask(s, scope);
    var nodes = scope === "sources" ? [$("sources-result"), $("import-result")] : [$("sheet-result")];
    var target = scope === "importSheet" ? $("sheet-result") : latest && latest.key === "import" ? $("import-result") : $("sources-result");
    nodes.forEach(function(node){
      if (node.dataset.localPending) return;
      if (node.dataset.localResult && (!latest || latest.task.revision <= Number(node.dataset.revisionFloor || 0))) return;
      if (!latest || latest.task.revision <= sourcesState.dismissedResults[scope] || node !== target || (sourcesState.openConfig && latest.key === "source:" + sourcesState.openConfig)) { node.hidden = true; return; }
      setFeedback(node, latest.task.message, latest.task.failed, latest.task.running, latest.task.revision);
    });
  });
}
export function submitAction(form: HTMLElement, type: string, value: string, feedback?: HTMLElement, onSuccess?: (result: ActionResult) => void){
  if (feedback && feedback.dataset.localPending) return;
  if (feedback){
    dismissFeedback(feedback);
    var latest = latestTask(sessionState.snapshot, resultScope(feedback));
    feedback.dataset.revisionFloor = String(latest ? latest.task.revision : 0);
    delete feedback.dataset.revision;
    feedback.dataset.localPending = "true"; setFeedback(feedback, "正在提交…", false, true);
  }
  var buttons: (HTMLButtonElement | HTMLInputElement)[] = [];
  if (form){
    buttons = form.tagName === "BUTTON" || form.tagName === "INPUT"
      ? [form as HTMLButtonElement | HTMLInputElement] : Array.from(form.querySelectorAll("button"));
  }
  if (feedback === $("import-result")) buttons = Array.from(new Set(buttons.concat([$("plugin-file-pick"), $("import-submit"), $("file-submit")])));
  var disabled = buttons.map(function(button){ return button.disabled; });
  buttons.forEach(function(button){ button.disabled = true; });
  return send(type, value, null, feedback).then(function(result){
    if (feedback){
      delete feedback.dataset.localPending;
      feedback.dataset.localResult = "true";
      setFeedback(feedback, result.ok ? result.message || (hostName() + "已接受操作") : result.error || "操作失败，输入已保留", !result.ok, false);
    }
    buttons.forEach(function(button,index){ button.disabled = disabled[index]; });
    if (result.ok && onSuccess) onSuccess(result);
    return result;
  });
}

/* ---- 与电视的往返 ---- */
export function send(type: string, value?: string | number, after?: (result?: ActionResult) => void, feedback?: HTMLElement): Promise<ActionResult>{
  if (sessionState.disconnects > 0 || sessionState.sessionExpired){
    var error = sessionState.sessionExpired ? "会话已失效，请重新扫码" : "连接中断，请在重连后重试";
    if (!feedback) toast(error);
    return Promise.resolve({ok:false, error:error});
  }
  var body = JSON.stringify({type:type, value:value == null ? "" : String(value), cid:partyClientId});
  if (preview){
    if (type === "queueRemove"){
      var rm = JSON.parse(String(value));
      sample.queueSongs = (sample.queueSongs || []).filter(function(item){
        if (rm.entryId && item.entryId) return item.entryId !== rm.entryId;
        return !(item.index === rm.index && item.key === rm.key);
      });
      receiveSnapshot(sample);
    }
    if (type === "preference"){ var preference = JSON.parse(String(value)); var pv = preference.key === "radioSources" ? String(preference.value || "").split(",").filter(Boolean) : preference.value === "true" ? true : preference.value === "false" ? false : (preference.key === "pluginWorkerLimit" || preference.key === "playerIdleMinutes" || preference.key === "customThemeHue" || preference.key === "loudnessTargetLufs") ? Number(preference.value) : preference.value; sample[preference.key] = pv; if (preference.key === "quality") sample.preferredQuality = pv; receiveSnapshot(sample); }
    if (type === "homeShelf"){ var shelf = JSON.parse(String(value)); (sample.homeShelves || []).forEach(function(item){ if (item.id === shelf.id) item.visible = shelf.visible; }); receiveSnapshot(sample); }
    if (type === "sourceRemove") sample.sources = sample.sources.filter(function(source){ return source.id !== value; });
    if (type === "sourceToggle") sample.sources.forEach(function(source){ if (source.id === value) source.enabled = !source.enabled; });
    if (type === "sourceBatch"){
      var batch = JSON.parse(String(value));
      var batchSet: Record<string, boolean> = {};
      (batch.ids || []).forEach(function(id: string){ batchSet[id] = true; });
      if (batch.action === "enable") sample.sources.forEach(function(source){ if (batchSet[source.id]) source.enabled = true; });
      if (batch.action === "disable") sample.sources.forEach(function(source){ if (batchSet[source.id]) source.enabled = false; });
      if (batch.action === "remove") sample.sources = sample.sources.filter(function(source){ return !batchSet[source.id]; });
      receiveSnapshot(sample);
    }
    if (type === "sourceReorder"){
      var orderIds = JSON.parse(String(value));
      var byId = {};
      sample.sources.forEach(function(source){ byId[source.id] = source; });
      var nextList = [];
      orderIds.forEach(function(id){ if (byId[id]){ nextList.push(byId[id]); delete byId[id]; } });
      sample.sources.forEach(function(source){ if (byId[source.id]) nextList.push(source); });
      sample.sources = nextList;
      receiveSnapshot(sample);
    }
    if (type === "sourceConfig"){
      var config = JSON.parse(String(value));
      sample.sources.forEach(function(source){ if (source.id === config.id) (source.fields || []).forEach(function(field){ field.value = config.values[field.key]; }); });
    }
    if (type === "theme"){ sample.theme = String(value); receiveSnapshot(sample); }
    if (type === "mode"){ sample.mode = String(value); receiveSnapshot(sample); }
    if (type === "miniLyrics"){ sample.miniLyrics = !sample.miniLyrics; receiveSnapshot(sample); }
    if (type === "quality"){ sample.quality = String(value); sample.qualityLabel = qualityName(String(value)); receiveSnapshot(sample); }
    if (type === "favorite"){ sample.favorite = !sample.favorite; receiveSnapshot(sample); }
    if (type === "playPause"){ sample.playing = !sample.playing; sample.advancing = sample.playing; receiveSnapshot(sample); }
    if (type === "seek"){
      var seekPos = Number(value);
      if (isNaN(seekPos)){
        try {
          var seekPayload = JSON.parse(String(value));
          seekPos = Number(seekPayload && seekPayload.position);
        } catch (e) { seekPos = 0; }
      }
      sample.position = isNaN(seekPos) ? 0 : seekPos;
      receiveSnapshot(sample);
    }
    if (type === "openMv"){ sample.mvActive = true; sample.mvTitle = sample.title; receiveSnapshot(sample); }
    if (type === "closeMv"){ sample.mvActive = false; receiveSnapshot(sample); }
    if (type === "mvLoop"){ sample.mvLoop = !sample.mvLoop; receiveSnapshot(sample); }
    if (type === "mvFill"){ sample.mvFill = !sample.mvFill; receiveSnapshot(sample); }
    if (type === "mvSpeed"){
      var sp = [0.75,1,1.25,1.5,2];
      sample.mvSpeed = sp[(sp.indexOf(sample.mvSpeed || 1) + 1) % sp.length];
      receiveSnapshot(sample);
    }
    if (type === "mvRestart"){ sample.position = 0; receiveSnapshot(sample); }
    if (type === "player"){ sample.mvActive = false; sample.playerOpen = true; receiveSnapshot(sample); }
    if (type === "closePlayer"){ sample.playerOpen = false; receiveSnapshot(sample); }
    if (type === "page"){ sample.mvActive = false; sample.playerOpen = false; sample.page = String(value); receiveSnapshot(sample); }
    if (type === "searchQuery"){
      var request = JSON.parse(String(value));
      sample.searchType = request.type;
      sample.searchTerm = request.query;
      sample.searchSources = request.sources;
      sample.searchGeneration++;
      receiveSnapshot(sample);
      return Promise.resolve({ok:true, generation:sample.searchGeneration});
    }
    if (type === "searchType"){ sample.searchType = String(value); receiveSnapshot(sample); }
    if (type === "searchSource"){
      sample.searchSources = !value ? [] : (sample.searchSources.indexOf(String(value)) >= 0
        ? sample.searchSources.filter(function(id){ return id !== value; })
        : sample.searchSources.concat([String(value)]));
      receiveSnapshot(sample);
    }
    toast("预览：" + type + (value ? " · " + value : ""));
    if (after) after();
    return Promise.resolve({ok:true});
  }
  return fetchJson<ActionResult>("/action", {method:"POST", headers:{"Content-Type":"application/json"}, body:body},
    type === "lyricSearch" ? 31000 : undefined)
    .then(function(j){ return j.ok && j.taskKey ? waitTask(j, feedback) : j; })
    .then(function(j){ if (!j.ok) { if (!feedback) toast(j.error || "操作失败"); } else if (after) after(j); if (!sessionState.sessionExpired) setTimeout(poll, 120); return j; })
    .catch(function(err){
      var expired = !!(err && err.expired);
      online(false, expired);
      var host = hostName();
      var msg = expired ? "当前连接已失效，请在" + host + "重新扫码连接" : host + "未响应，请确认仍在同一网络后重试。";
      if (!feedback) toast(expired ? "连接已失效，请重新扫码" : host + "未响应");
      return {ok:false,error:msg};
    });
}
function nextPollDelay(){
  if (sessionState.disconnects <= 0) return 1200;
  if (sessionState.disconnects <= 2) return 1800;
  if (sessionState.disconnects <= 5) return 3500;
  return 8000;
}
function schedulePoll(delayMs?: number){
  clearTimeout(sessionState.pollTimer);
  sessionState.pollTimer = 0;
  if (sessionState.sessionExpired || document.hidden) return;
  sessionState.pollTimer = setTimeout(poll, delayMs == null ? nextPollDelay() : delayMs);
}
export function poll(){
  if (sessionState.polling || document.hidden || sessionState.sessionExpired) return;
  if (preview){ receiveSnapshot(sample); schedulePoll(1200); return; }
  sessionState.polling = true;
  fetchJson<RemoteSnapshot>("/state?cid=" + encodeURIComponent(partyClientId))
    .then(receiveSnapshot)
    .catch(function(err){ online(false, !!(err && err.expired)); })
    .then(function(){
      sessionState.polling = false;
      schedulePoll();
    });
}

export function sendControl(id: string, type: string, value?: string | number){
  if (playbackState.pendingControls.has(id)) return;
  var button = $(id) as HTMLButtonElement;
  playbackState.pendingControls.add(id);
  button.disabled = true;
  button.setAttribute("aria-busy", "true");
  return send(type, value).then(function(result){
    playbackState.pendingControls.delete(id);
    button.disabled = false;
    button.removeAttribute("aria-busy");
    return result;
  });
}
