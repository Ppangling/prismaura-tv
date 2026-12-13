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
  var sources = (s.sources || []).filter(p => p.enabled && p.supportsLyricSearch);
  var options = sources.map(p => '<option value="' + esc(p.id) + '">' + esc(p.name) + '</option>').join("");
  openSheet("搜索歌词", '<form class="field lyric-lookup" id="lyric-lookup">' +
    (options ? '<select aria-label="歌词音源">' + options + '</select>' +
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
    if (!cur || cur.songKey !== key || cur.partyMode || cur.mvActive || cur.restoreBusy) {
      closeSheet(); toast("播放状态已变化，请重新打开"); return;
    }
    if (action === "search" && (!query || !query.value.trim())) { if (query) query.focus(); return; }
    busy = true;
    status.textContent = action === "search" ? "正在搜索…" : "正在获取歌词…";
    form.querySelectorAll("input,select,button").forEach(el => el.setAttribute("disabled", ""));
    send("lyricSearch", JSON.stringify({action, songKey:key, source:source && source.value,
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
