import { $, type FocusTarget } from "../views/dom";
import type { ChoicePreferenceKey, RemoteSnapshot } from "../api/snapshot";

export var pageLabels = {home:"首页", search:"搜索", library:"我的", discover:"发现", plugins:"设置"};
export var modeShort = {sequential:"顺序", repeat_all:"列表", repeat_one:"单曲", shuffle:"随机"};
var qualityLabels = {low:"流畅", standard:"标准", high:"高品质", super:"无损优先", flac:"无损 FLAC",
  flac24bit:"24-bit 无损", hires:"Hi-Res 高解析", dolby:"Dolby 杜比", atmos:"Atmos 全景声", atmos_plus:"Atmos+ 增强档", master:"母带（音源档位）",
  "64k":"64 kbps", "128k":"128 kbps", "192k":"192 kbps", "320k":"320 kbps", mgg:"OGG 音质"};
export var tabNames = ["play", "search", "cloud", "sources", "settings"];
export var sessionState = {
  snapshot: null as RemoteSnapshot | null,
  booted: false,
  polling: false,
  disconnects: 0,
  sessionExpired: false,
  pollTimer: 0
};

export var navigationState = {
  tab: "play",
  tabChosen: false,
  overlayHistoryId: null as number | null,
  overlaySequence: 0,
  overlayBackPending: false,
  pendingOverlayOpen: null as (() => void) | null,
  tabScroll: {} as Record<string, number>,
  appliedHostLabel: "",
  sheetSavedMainScroll: null as number | null,
  lastShellTrigger: null as FocusTarget | null,
  pendingPopScroll: null as number | null
};

export var playbackState = {
  dragging: false,
  dragRatio: 0,
  progressFrame: 0,
  progressSnapshotAt: 0,
  pendingSeek: null as { key: string; position: number; sentAt: number; accepted: boolean } | null,
  pendingControls: new Set<string>(),
  partyQueueSignature: "",
  pendingFavToggle: null as { key: string; from: boolean; at: number } | null,
  favAnimTimer: 0
};

export var sourcesState = {
  openConfig: null as string | null,
  sourceDragging: false,
  sourcesSignature: "",
  dismissedResults: {sources:0, importSheet:0},
  sourcesOpen: true,
  batchMode: false,
  batchSelected: {} as Record<string, boolean>
};

export interface CloudPlaylistsEntry {
  loading: boolean;
  loadingMore: boolean;
  loaded: boolean;
  error: string;
  token: string;
  page: number;
  isEnd: boolean;
  items: any[];
  lastAppend: boolean;
  lastRefresh: boolean;
  tokenAutoRefreshed: boolean;
  reqId: number;
  accountFingerprint: string;
}

export var cloudState = {
  cloudReadyAvailable: false,
  cloudTabAvailable: false,
  cloudSourceId: "",
  cloudSignature: "",
  cloudPlaylists: {} as Record<string, CloudPlaylistsEntry>,
  cloudReqSeq: 0,
  accountFeed: null as any,
  accountFeedReqId: 0
};

export var searchState = {
  party: null as boolean | null,
  type: "music",
  sources: [] as string[],
  submitted: "",
  generation: null as number | null,
  request: 0,
  pending: false,
  suggestions: "",
  filtersSignature: "",
  searchResultsSignature: "",
  partyGuestName: "",
  searchActionTarget: null as { key: string; generation: number; entryId?: string } | null
};

export var preferencesState = {
  pendingPreferences: new Set<string>(),
  hueDragging: false,
  hueDragDirty: false,
  hueDragValue: 195,
  hueSyncTimer: 0,
  lastSentHue: null as number | null,
  pendingHue: null as number | null,
  pendingHueAt: 0,
};

export var sheetsState = {
  sheetOpen: false,
  sheetKind: "",
  sheetSourcesSignature: "",
  draftSources: [] as string[],
  sheetQueueSignature: "",
  sheetSongActions: "",
  sheetReturnFocus: null as FocusTarget | null,
  sheetPreferenceKey: null as ChoicePreferenceKey | null,
  sheetPreferenceSignature: "",
  sheetLyricFallbackSignature: "",
  sheetLyricSearchSongKey: "",
  sheetLyricEntryId: "",
  sheetHomeShelvesSignature: "",
  sheetRadioSourcesSignature: "",
  sheetSourceDetailId: null as string | null,
  sheetSourceDetailSignature: "",
  sheetImportSourceId: "",
  sheetImportSourceSignature: "",
  sheetSubscriptionsSignature: "",
  sheetSubBaselineRevision: 0,
  sheetSubActiveUrl: "",
  replacementReturnFocus: null as FocusTarget | null,
  replacementScrollY: null as number | null
};

export var backupState = {
  backupExporting: false,
  diagExporting: false,
  diagReportText: "",
  restoreSubmitting: false,
  musicFreeImporting: false,
  restoreLocalError: ""
};


try { if (typeof history !== "undefined" && history && "scrollRestoration" in history) history.scrollRestoration = "manual"; } catch (e) {}
var PARTY_GUEST_MAX = 12;
var PARTY_GUEST_SEEDS = ["午夜黑胶","微风听众","星河点唱","极光麦霸","晴天来客","霓虹唱片","晚风乐迷","沙发主唱","留声访客","绒光来客"];
function defaultPartyGuestName(){
  var prefix = PARTY_GUEST_SEEDS[Math.floor(Math.random() * PARTY_GUEST_SEEDS.length)];
  var num = Math.floor(10 + Math.random() * 90);
  return Array.from(prefix + num).slice(0, PARTY_GUEST_MAX).join("");
}
function syncPartyGuestUi(){
  $("party-guest-text").textContent = searchState.partyGuestName;
  $("party-guest-input").value = searchState.partyGuestName;
}
export function savePartyGuest(raw){
  var clean = Array.from(String(raw || "").replace(/\s+/g, " ").trim()).slice(0, PARTY_GUEST_MAX).join("");
  if (!clean) clean = defaultPartyGuestName();
  searchState.partyGuestName = clean;
  try { localStorage.setItem("prism-party-guest", searchState.partyGuestName); } catch (e) {}
  syncPartyGuestUi();
}
try { searchState.partyGuestName = Array.from((localStorage.getItem("prism-party-guest") || "").trim()).slice(0, PARTY_GUEST_MAX).join(""); } catch (e) {}
if (!searchState.partyGuestName) savePartyGuest("");
else syncPartyGuestUi();

export function isAllowedFileType(file, extensions){
  if (!file) return false;
  var name = String(file.name || "").trim().toLowerCase();
  var mime = String(file.type || "").trim().toLowerCase();
  if (mime && (mime.indexOf("image/") === 0 || mime.indexOf("video/") === 0 || mime.indexOf("audio/") === 0 || mime === "application/pdf" || mime === "application/zip")) return false;
  for (var i = 0; i < extensions.length; i++){
    if (name.slice(-extensions[i].length) === extensions[i]) return true;
  }
  return false;
}
export function looksLikeBinaryText(text){
  var sample = String(text || "").slice(0, 4096);
  if (!sample) return false;
  var ctrl = 0;
  for (var i = 0; i < sample.length; i++){
    var code = sample.charCodeAt(i);
    if (code === 0) return true;
    if (code < 32 && code !== 9 && code !== 10 && code !== 12 && code !== 13) ctrl++;
  }
  return ctrl * 20 > sample.length;
}
export function hostName(s?: RemoteSnapshot){
  var src = s || sessionState.snapshot;
  var label = src && src.hostLabel ? String(src.hostLabel).trim() : "";
  return label || "设备";
}
export function clock(ms){ ms = Math.max(0, Number(ms) || 0); var s = Math.floor(ms / 1000); return Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0"); }
export function qualityName(id){ return qualityLabels[id] || id; }
export function queuePlacements(s: RemoteSnapshot, position?: number){
  // queueIndex is one-based, so it also names the zero-based slot after the current track.
  return {
    next: position == null || position !== (s.nextQueuePosition ?? s.queueIndex),
    last: position !== s.queueSize - 1
  };
}

export function isPlaybackLoading(s?: RemoteSnapshot | null): boolean {
  if (!s) return false;
  if (s.loading) return true;
  var p = s.playbackPhase;
  return p === "Connecting" || p === "WaitingForNetwork" || p === "Resolving" || p === "Buffering" || p === "Switching";
}
/* ---- 音源管理（「音源」标签） ---- */
/* 音源列表默认展开；用户手动折起后在当前会话记住。列表为空时强制展开以展示引导提示。 */

try {
  var savedSourcesOpen = sessionStorage.getItem("prism-sources-open");
  if (savedSourcesOpen === "0") sourcesState.sourcesOpen = false;
  else if (savedSourcesOpen === "1") sourcesState.sourcesOpen = true;
} catch (e) {}
