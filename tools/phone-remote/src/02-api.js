var partyClientId = "";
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

function online(ok, expired){
  if (!ok && disconnects === 0 && state && state.advancing){
    state = Object.assign({}, state, {position:displayedPosition(performance.now()),advancing:false});
  }
  if (expired) sessionExpired = true;
  else if (ok) sessionExpired = false;
  disconnects = ok ? 0 : disconnects + 1;
  $("link").classList.toggle("on", !!ok);
  $("link-text").textContent = ok ? "已连接" : expired ? "会话已失效" : disconnects < 3 ? "正在重连" : "连接已断开";
  var host = hostName();
  $("connection-help").textContent = expired
    ? "当前连接已失效（" + host + "已切换模式或结束遥控），请在" + host + "重新扫码连接。"
    : disconnects >= 3
      ? "连接已断开，" + host + "可能已结束遥控，请重新扫码（或保持同一网络与应用前台）。"
      : "暂时无法连接" + host + "，正在重试。请保持同一网络和应用前台；会话结束或过期后需重新扫码。";
  $("connection-help").hidden = !!ok;
  if (!ok && (expired || disconnects >= 3)) pendingTasks.forEach(function(pending){
    pending.finish({ok:false,error:expired ? "当前连接已失效，请在" + host + "重新扫码后重试" : "连接已中断，无法确认结果。输入已保留，请检查" + host + "后重试"});
  });
  if (sessionExpired) {
    clearTimeout(pollTimer);
    pollTimer = 0;
  }
}

function fetchJson(path, options, timeoutMs){
  var controller = new AbortController();
  var timer = setTimeout(function(){ controller.abort(); }, timeoutMs || 10000);
  options = options || {}; options.signal = controller.signal; options.cache = "no-store";
  return fetch(base + path, options).then(function(r){
    if (r.status === 401 || r.status === 403){
      return r.json().then(function(j){
        if (j && j.code && j.code !== "SESSION_EXPIRED") return j;
        var err = new Error("expired");
        err.expired = true;
        throw err;
      }, function(){
        var err = new Error("expired");
        err.expired = true;
        throw err;
      });
    }
    if (!r.ok && path.indexOf("/state") === 0) throw new Error("state");
    return r.json();
  }).then(function(j){
    clearTimeout(timer); return j;
  }, function(error){ clearTimeout(timer); throw error; });
}
function settleTasks(s){
  pendingTasks.forEach(function(pending, key){
    var task = s.tasks && s.tasks[key];
    if (!task || task.revision < pending.revision) return;
    if (task.revision > pending.revision){ pending.finish({ok:false,error:"操作状态已更新，请查看" + hostName() + "或重新选择"}); return; }
    if (pending.feedback) setFeedback(pending.feedback, task.message, !!task.failed, !!task.running, task.revision);
    if (!task.running) pending.finish({ok:!task.failed,error:task.failed ? task.message : "",message:task.message});
  });
}
function waitTask(j, feedback){
  return new Promise(function(resolve){
    var previous = pendingTasks.get(j.taskKey);
    if (previous) previous.finish({ok:false,error:"操作状态已更新，请查看" + hostName()});
    var pending = {revision:j.taskRevision, feedback:feedback};
    if (feedback) feedback.dataset.revision = String(j.taskRevision);
    pending.finish = function(result){ clearTimeout(pending.timer); pendingTasks.delete(j.taskKey); resolve(result); };
    pending.timer = setTimeout(function(){ pending.finish({ok:false,error:"操作尚未确认完成，请查看" + hostName() + "；输入已保留"}); }, 300000);
    pendingTasks.set(j.taskKey, pending);
    poll();
    if (state) settleTasks(state);
  });
}
function resultScope(node){ return node.id === "sheet-result" ? "importSheet" : "sources"; }
function latestTask(s, scope){
  return Object.keys(s && s.tasks || {}).filter(function(key){
    return scope === "importSheet" ? key === "importSheet" : key === "import" || key === "sources" || key.indexOf("source:") === 0;
  }).map(function(key){ return {key:key,task:s.tasks[key]}; }).sort(function(a,b){ return b.task.revision-a.task.revision; })[0];
}
function dismissFeedback(node){
  if (node.dataset.localPending) return;
  var hadFocus = node.contains(document.activeElement);
  var scope = resultScope(node), latest = latestTask(state, scope);
  dismissedResults[scope] = Math.max(dismissedResults[scope], Number(node.dataset.revision) || 0, latest ? latest.task.revision : 0);
  (scope === "sources" ? [$("sources-result"), $("import-result"), node] : [node]).forEach(function(item){
    if (!item.dataset.localPending) { item.hidden = true; delete item.dataset.localResult; }
  });
  if (hadFocus){
    var form = node.closest("form") || $(scope === "importSheet" ? "sheet-form" : node.id === "import-result" ? "import-form" : "sources-update");
    var target = form && (form.tagName === "BUTTON" ? form : form.querySelector('button[type="submit"]'));
    if (target) target.focus({preventScroll:true});
  }
}
function setFeedback(node, message, failed, running, revision){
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
  node.querySelector(".feedback-dismiss").hidden = !!running;
}
function renderTaskMessages(s){
  ["sources", "importSheet"].forEach(function(scope){
    var latest = latestTask(s, scope);
    var nodes = scope === "sources" ? [$("sources-result"), $("import-result")] : [$("sheet-result")];
    var target = scope === "importSheet" ? $("sheet-result") : latest && latest.key === "import" ? $("import-result") : $("sources-result");
    nodes.forEach(function(node){
      if (node.dataset.localPending) return;
      if (node.dataset.localResult && (!latest || latest.task.revision <= Number(node.dataset.revisionFloor || 0))) return;
      if (!latest || latest.task.revision <= dismissedResults[scope] || node !== target || (openConfig && latest.key === "source:" + openConfig)) { node.hidden = true; return; }
      setFeedback(node, latest.task.message, latest.task.failed, latest.task.running, latest.task.revision);
    });
  });
}
function submitAction(form, type, value, feedback, onSuccess){
  if (feedback && feedback.dataset.localPending) return;
  if (feedback){
    dismissFeedback(feedback);
    var latest = latestTask(state, resultScope(feedback));
    feedback.dataset.revisionFloor = String(latest ? latest.task.revision : 0);
    delete feedback.dataset.revision;
    feedback.dataset.localPending = "true"; setFeedback(feedback, "正在提交…", false, true);
  }
  var buttons = !form ? [] : (form.tagName === "BUTTON" ? [form] : Array.from(form.querySelectorAll("button")));
  if (feedback === $("import-result")) buttons = Array.from(new Set(buttons.concat([$("plugin-file-pick"), $("import-form").querySelector("button")])));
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
function send(type, value, after, feedback){
  var body = JSON.stringify({type:type, value:value == null ? "" : String(value), cid:partyClientId});
  if (preview){
    if (type === "queueRemove"){
      var rm = JSON.parse(value);
      sample.queueSongs = (sample.queueSongs || []).filter(function(item){
        if (rm.entryId && item.entryId) return item.entryId !== rm.entryId;
        return !(item.index === rm.index && item.key === rm.key);
      });
      render(sample);
    }
    if (type === "preference"){ var preference = JSON.parse(value); var pv = preference.value === "true" ? true : preference.value === "false" ? false : (preference.key === "pluginWorkerLimit" || preference.key === "playerIdleMinutes" || preference.key === "customThemeHue") ? Number(preference.value) : preference.value; sample[preference.key] = pv; if (preference.key === "quality") sample.preferredQuality = pv; render(sample); }
    if (type === "homeShelf"){ var shelf = JSON.parse(value); (sample.homeShelves || []).forEach(function(item){ if (item.id === shelf.id) item.visible = shelf.visible; }); render(sample); }
    if (type === "sourceRemove") sample.sources = sample.sources.filter(function(source){ return source.id !== value; });
    if (type === "sourceToggle") sample.sources.forEach(function(source){ if (source.id === value) source.enabled = !source.enabled; });
    if (type === "sourceReorder"){
      var orderIds = JSON.parse(value);
      var byId = {};
      sample.sources.forEach(function(source){ byId[source.id] = source; });
      var nextList = [];
      orderIds.forEach(function(id){ if (byId[id]){ nextList.push(byId[id]); delete byId[id]; } });
      sample.sources.forEach(function(source){ if (byId[source.id]) nextList.push(source); });
      sample.sources = nextList;
      render(sample);
    }
    if (type === "sourceConfig"){
      var config = JSON.parse(value);
      sample.sources.forEach(function(source){ if (source.id === config.id) (source.fields || []).forEach(function(field){ field.value = config.values[field.key]; }); });
    }
    if (type === "theme"){ sample.theme = value; render(sample); }
    if (type === "mode"){ sample.mode = value; render(sample); }
    if (type === "miniLyrics"){ sample.miniLyrics = !sample.miniLyrics; render(sample); }
    if (type === "quality"){ sample.quality = value; sample.qualityLabel = qualityName(value); render(sample); }
    if (type === "favorite"){ sample.favorite = !sample.favorite; render(sample); }
    if (type === "playPause"){ sample.playing = !sample.playing; sample.advancing = sample.playing; render(sample); }
    if (type === "seek"){ sample.position = Number(value) || 0; render(sample); }
    if (type === "openMv"){ sample.mvActive = true; sample.mvTitle = sample.title; render(sample); }
    if (type === "closeMv"){ sample.mvActive = false; render(sample); }
    if (type === "mvLoop"){ sample.mvLoop = !sample.mvLoop; render(sample); }
    if (type === "mvFill"){ sample.mvFill = !sample.mvFill; render(sample); }
    if (type === "mvSpeed"){
      var sp = [0.75,1,1.25,1.5,2];
      sample.mvSpeed = sp[(sp.indexOf(sample.mvSpeed || 1) + 1) % sp.length];
      render(sample);
    }
    if (type === "mvRestart"){ sample.position = 0; render(sample); }
    if (type === "player"){ sample.mvActive = false; sample.playerOpen = true; render(sample); }
    if (type === "closePlayer"){ sample.playerOpen = false; render(sample); }
    if (type === "page"){ sample.mvActive = false; sample.playerOpen = false; sample.page = value; render(sample); }
    if (type === "searchType"){ sample.searchType = value; render(sample); }
    if (type === "searchSource"){
      sample.searchSources = !value ? [] : (sample.searchSources.indexOf(value) >= 0
        ? sample.searchSources.filter(function(id){ return id !== value; })
        : sample.searchSources.concat([value]));
      render(sample);
    }
    toast("预览：" + type + (value ? " · " + value : ""));
    if (after) after();
    return Promise.resolve({ok:true});
  }
  return fetchJson("/action", {method:"POST", headers:{"Content-Type":"application/json"}, body:body})
    .then(function(j){ return j.ok && j.taskKey ? waitTask(j, feedback) : j; })
    .then(function(j){ if (!j.ok) { if (!feedback) toast(j.error || "操作失败"); } else if (after) after(j); if (!sessionExpired) setTimeout(poll, 120); return j; })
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
  if (disconnects <= 0) return 1200;
  if (disconnects <= 2) return 1800;
  if (disconnects <= 5) return 3500;
  return 8000;
}
function schedulePoll(delayMs){
  clearTimeout(pollTimer);
  pollTimer = 0;
  if (sessionExpired || document.hidden) return;
  pollTimer = setTimeout(poll, delayMs == null ? nextPollDelay() : delayMs);
}
function poll(){
  if (polling || document.hidden || sessionExpired) return;
  if (preview){ render(sample); schedulePoll(1200); return; }
  polling = true;
  fetchJson("/state?cid=" + encodeURIComponent(partyClientId))
    .then(function(s){ render(s); })
    .catch(function(err){ online(false, !!(err && err.expired)); })
    .then(function(){
      polling = false;
      schedulePoll();
    });
}

function sendControl(id, type, value){
  if (pendingControls.has(id)) return;
  var button = $(id);
  pendingControls.add(id);
  button.disabled = true;
  button.setAttribute("aria-busy", "true");
  return send(type, value).then(function(result){
    pendingControls.delete(id);
    button.disabled = false;
    button.removeAttribute("aria-busy");
    return result;
  });
}
