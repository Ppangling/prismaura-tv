import type { RemoteSnapshot } from "../api/snapshot";
import { send } from "../api/client";
import { navigationState, sessionState, sheetsState } from "../store/state";
import { $, esc, toast } from "../views/dom";
import { closeSheet, openSheet } from "./modal";

export function showLyricSearch(){
  if (navigationState.overlayBackPending){
    navigationState.pendingOverlayOpen = showLyricSearch;
    return;
  }
  var s = sessionState.snapshot;
  if (!s || !s.songKey || s.partyMode || s.mvActive || s.restoreBusy) return;
  var key = s.songKey;
  sheetsState.sheetLyricSearchSongKey = key;
  sheetsState.sheetLyricEntryId = s.queueEntryId || "";
  var sources = (s.sources || []).filter(p => p.enabled && p.supportsLyricSearch);
  var options = sources.map(p => '<option value="' + esc(p.id) + '">' + esc(p.name) + '</option>').join("");
  openSheet("搜索歌词", '<form class="field lyric-lookup" id="lyric-lookup">' +
    (options ? '<label>搜索音源<select aria-label="歌词音源">' + options + '</select></label>' +
    '<input aria-label="歌名" maxlength="128" required><button class="btn" type="submit">搜索歌词</button>'
    : '<p class="meta">暂无支持歌词搜索的音源</p>') +
    '<button type="button" class="btn ghost" id="lyric-reset">恢复自动选择并重新获取</button>' +
    '<p class="meta" role="status">仅更换本次播放的歌词</p><div id="lyric-results"></div></form>', "lyricSearch");
  var form = document.getElementById("lyric-lookup") as HTMLFormElement | null;
  if (!form) return;
  var status = form.querySelector("p[role=status]") as HTMLElement;
  var list = $("lyric-results");
  var query = form.querySelector("input") as HTMLInputElement | null;
  var source = form.querySelector("select") as HTMLSelectElement | null;
  var busy = false;
  var token = "";
  function live(){ return form.isConnected && sheetsState.sheetOpen && sheetsState.sheetKind === "lyricSearch"; }
  function request(action: string, page?: number, index?: number) {
    if (busy || !live()) return;
    var cur = sessionState.snapshot;
    if (!cur || cur.songKey !== key || cur.queueEntryId !== s.queueEntryId || cur.partyMode || cur.mvActive || cur.restoreBusy) {
      closeSheet(); toast("播放状态已变化，请重新打开"); return;
    }
    if (action === "search" && (!query || !query.value.trim())) { if (query) query.focus(); return; }
    busy = true;
    status.textContent = action === "search" ? "正在搜索…" : "正在获取歌词…";
    form.querySelectorAll("input,select,button").forEach(el => el.setAttribute("disabled", ""));
    send("lyricSearch", JSON.stringify({action, songKey:key, entryId:s.queueEntryId, source:source && source.value,
      query:query && query.value.trim(), page, token, index}), undefined, status).then(function(result){
      busy = false;
      if (!live()) return;
      form.querySelectorAll("input,select,button").forEach(el => el.removeAttribute("disabled"));
      if (!result.ok) { status.textContent = result.error || "请重试"; return; }
      if (action !== "search") { closeSheet(); toast(action === "select" ? "已切换歌词" : "已恢复自动选择"); return; }
      token = result.token;
      var items = result.candidates || [];
      status.textContent = items.length ? "选择与当前录音匹配的版本" : "没有找到匹配的歌词";
      list.innerHTML = items.map((song, i) => '<button type="button" class="sheet-option" data-candidate="' + i + '"><span>' +
        esc(song.title) + '<small>' + esc([song.artist, song.album, song.duration].filter(Boolean).join(" · ")) + '</small></span></button>').join("") +
        (result.next ? '<button type="button" class="btn ghost" data-next="' + Number(result.next) + '">下一页</button>' : "");
      var first = list.querySelector("button") as HTMLButtonElement | null;
      if (first) first.focus({ preventScroll: true });
    });
  }
  if (query && source) {
    query.value = (s.title || "").slice(0, 128);
    query.oninput = source.onchange = () => { list.textContent = ""; status.textContent = ""; };
    form.onsubmit = event => { event.preventDefault(); request("search"); };
  }
  $("lyric-reset").onclick = () => { request("reset"); };
  list.onclick = event => {
    var item = (event.target as Element).closest("button");
    if (!item) return;
    if (item.hasAttribute("data-next")) request("search", Number(item.getAttribute("data-next")));
    else request("select", 1, Number(item.getAttribute("data-candidate")));
  };
}

function lyricChoices(s: RemoteSnapshot){
  var choices = [{id:"plugin", name:"当前播放音源", detail:s.source || "随歌曲提供的歌词"}];
  if (s.lyricLrclib) choices.push({id:"lrclib", name:"LRCLIB", detail:"补充词库"});
  if (s.lyricKugou) choices.push({id:"kugou", name:"酷狗音乐", detail:"补充词库"});
  if (s.lyricNetease) choices.push({id:"netease", name:"网易云音乐", detail:"补充词库"});
  return choices;
}

export function lyricSourceSummary(s: RemoteSnapshot){
  var id = s.lyricOverride || s.lyricActive;
  var label = id === "searchedLyric" ? s.lyricLabel || "搜索结果" :
    id === "plugin" ? s.source || "当前播放音源" : lyricChoices(s).find(item => item.id === id)?.name;
  if (s.lyricOverride === "searchedLyric") return "手动选择 · " + label;
  if (s.lyricOverride) return label || "手动选择";
  return label ? "自动 · " + label : "自动选择";
}

export function syncLyricSources(s: RemoteSnapshot){
  if (!sheetsState.sheetOpen || sheetsState.sheetKind !== "lyricSources") return;
  var list = $("lyric-choices");
  if (!list || list.getAttribute("aria-busy") === "true") return;
  var choices = lyricChoices(s);
  var probes = s.lyricProbes || {};
  if (probes.plugin) list.removeAttribute("data-initial");
  var missing = list.hasAttribute("data-initial") ? "LOADING" : "UNKNOWN";
  var signature = JSON.stringify([choices, probes, missing, s.lyricOverride, s.lyricActive, s.lyricLabel]);
  if (list.getAttribute("data-state") === signature) return;
  list.setAttribute("data-state", signature);
  var focused = list.contains(document.activeElement) ? document.activeElement.getAttribute("data-lyric-id") : null;
  var auto = !s.lyricOverride;
  var labels = {UNKNOWN:"点击查询", LOADING:"查询中…", READY:"可用", EMPTY:"暂无歌词", FAILED:"重试", UNSUPPORTED:"不支持"};
  $("lyric-summary").textContent = "当前 · " + lyricSourceSummary(s);
  list.innerHTML = '<button type="button" class="sheet-option' + (auto ? ' on' : '') + '" aria-pressed="' + auto +
    '" data-lyric-id="auto"><span>自动选择<small>优先使用当前播放音源，按设置自动补充</small></span>' +
    (auto ? '重新获取' : '恢复') + '</button>' + choices.map(item => {
      var state = probes[item.id] || missing;
      var selected = item.id === s.lyricOverride;
      var current = s.lyricActive === item.id && state === "READY";
      return '<button type="button" class="sheet-option' + (selected ? ' on' : '') +
        '" data-lyric-id="' + item.id + '" aria-pressed="' + selected + '"' +
        (state !== "UNKNOWN" && state !== "READY" && state !== "FAILED" ? ' disabled' : '') + '><span>' +
        item.name + '<small>' + esc(item.detail) + '</small></span>' +
        (current ? '使用中' : labels[state]) + '</button>';
    }).join("");
  if (focused) (list.querySelector<HTMLButtonElement>('button[data-lyric-id="' + focused + '"]:not(:disabled)') ||
    list.querySelector("button")).focus({preventScroll:true});
}

export function showLyricSources(){
  if (navigationState.overlayBackPending){
    navigationState.pendingOverlayOpen = showLyricSources;
    return;
  }
  var s = sessionState.snapshot;
  if (!s || !s.songKey || s.partyMode || s.mvActive || s.restoreBusy) return;
  sheetsState.sheetLyricSearchSongKey = s.songKey;
  sheetsState.sheetLyricEntryId = s.queueEntryId || "";
  openSheet("歌词来源", '<p class="meta" id="lyric-summary"></p><div id="lyric-choices" data-initial></div>' +
    '<p class="meta" id="lyric-source-status" role="status">仅影响当前歌曲。可在「播放与歌词」中启用补充词库。</p>', "lyricSources");
  var list = $("lyric-choices"), status = $("lyric-source-status");
  syncLyricSources(s);
  function request(action: string, source?: string){
    if (!list.isConnected || list.getAttribute("aria-busy") === "true") return;
    list.setAttribute("aria-busy", "true");
    status.textContent = action === "probe" ? "正在查询可用歌词…" : "正在切换歌词…";
    send("lyricSearch", JSON.stringify({action, source, songKey:s.songKey, entryId:s.queueEntryId}), undefined, status).then(function(result){
      if (!list.isConnected || sheetsState.sheetKind !== "lyricSources") return;
      list.removeAttribute("aria-busy");
      if (!result.ok) {
        list.removeAttribute("data-initial");
        syncLyricSources(sessionState.snapshot);
        status.textContent = result.error || "暂时无法查询，请稍后重试";
        return;
      }
      if (action !== "probe") { closeSheet(); toast(action === "reset" ? "已恢复自动选择" : "已切换歌词来源"); }
      else {
        status.textContent = "仅影响当前歌曲。可在「播放与歌词」中启用补充词库。";
        syncLyricSources(sessionState.snapshot);
      }
    });
  }
  list.onclick = event => {
    var item = (event.target as Element).closest<HTMLButtonElement>("button[data-lyric-id]");
    if (!item || item.disabled) return;
    var id = item.getAttribute("data-lyric-id");
    if (id === "auto") request("reset");
    else if (sessionState.snapshot.lyricProbes?.[id] !== "READY") request("probe");
    else request("source", id);
  };
  request("probe");
}
