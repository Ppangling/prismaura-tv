var base = {{base}};
var preview = base.charAt(0) === "#";
var sample = {songKey:"demo-track",partyMode:false,playbackPhase:"Ready",playbackMessage:"",advancing:true,seekable:true,hideHeading:true,lyricLrclib:false,lyricKugou:false,lyricNetease:false,hasMv:true,mvActive:false,mvTitle:"",mvArtist:"",mvQuality:"",mvLoop:false,mvSpeed:1,mvFill:false,mvCanPrev:false,mvCanNext:false,mvStatus:"",title:"客厅练习曲",artist:"示例演奏者",source:"自有音频",playing:true,position:72000,duration:269000,
  quality:"high",preferredQuality:"high",qualityLabel:"高品",theme:"gold",customThemeUnlocked:false,customThemeHue:195,mode:"sequential",miniLyrics:false,queueSize:12,queueIndex:3,favorite:true,
  radioActive:false,personalRadarActive:false,personalRadarSource:"",personalRadarLoading:false,autoSourceFallback:false,autoResume:false,autoUpdateSubscriptions:false,developerMode:false,reduceMotion:false,oledPixelShift:true,playerIdleEnabled:false,playerIdleMinutes:5,playerIdleAction:"gallery",lyricFontLevel:"标准",subLyrics:true,pluginWorkerLimit:0,homeShelves:[],
  status:"正在播放：客厅练习曲",page:"home",hostLabel:"电视",playerOpen:false,online:true,
  searchType:"music",searchTypeOptions:[{id:"music",label:"歌曲"},{id:"artist",label:"歌手"},{id:"album",label:"专辑"},{id:"sheet",label:"歌单"}],
  searchSources:[],
  qualities:[{id:"low",label:"流畅"},{id:"standard",label:"标准"},{id:"high",label:"高品"},{id:"super",label:"无损优先"}],
  queueSongs:[{title:"客厅练习曲",artist:"示例演奏者",index:0},{title:"午后片段",artist:"示例演奏者",index:1},{title:"夜间片段",artist:"示例演奏者",index:2}],
  sources:[
    {id:"demo-primary",name:"自有音频",enabled:true,version:"0.1.0",canUpdate:true,pinnedVersion:false,canPinVersion:true,canRemove:true,supportsImport:true,importHints:["支持粘贴歌单分享链接或纯歌单 ID"],
      supportsUserPlaylists:true,supportsDailyRecommend:true,supportsPersonalRadar:true,
      accountFeedReady:true,accountFeedNeedsLogin:false,
      accountInfo:{status:"authenticated",statusLabel:"已登录",profile:{nickname:"极光听众"},level:"Lv.8"},
      fields:[{key:"cookie",title:"示例 Cookie",hint:"演示字段，请勿填写真实凭据",secret:true,value:""}]},
    {id:"demo-cloud-2",name:"云端音频二",enabled:true,version:"0.1.0",canUpdate:false,pinnedVersion:false,canPinVersion:true,canRemove:true,supportsImport:false,
      supportsUserPlaylists:true,supportsDailyRecommend:true,supportsPersonalRadar:true,
      accountFeedReady:true,accountFeedNeedsLogin:false,
      accountInfo:{status:"authenticated",statusLabel:"已登录",profile:{nickname:"极光听众"},level:"Lv.10"},fields:[]},
    {id:"demo-secondary",name:"备用音频",enabled:false,version:"0.1.0",canUpdate:false,canRemove:false,
      accountFeedReady:false,accountFeedNeedsLogin:false,fields:[]}
  ]};
var pageLabels = {home:"首页", search:"搜索", library:"我的", discover:"发现", plugins:"设置"};
var modeShort = {sequential:"顺序", repeat_all:"列表", repeat_one:"单曲", shuffle:"随机"};
var qualityLabels = {low:"流畅", standard:"标准", high:"高品质", super:"无损优先", flac:"无损 FLAC",
  flac24bit:"24-bit 无损", hires:"Hi-Res 高解析", dolby:"Dolby 杜比", atmos:"Atmos 全景声", atmos_plus:"Atmos+ 增强档", master:"母带（音源档位）",
  "64k":"64 kbps", "128k":"128 kbps", "192k":"192 kbps", "320k":"320 kbps", mgg:"OGG 音质"};
var tabNames = ["play", "search", "cloud", "sources", "settings"];
var state = null, tab = "play", booted = false, tabChosen = false;
var dragging = false, polling = false, openConfig = null, sourceDragging = false, sourcesSignature = "";
var cloudReadyAvailable = false, cloudSourceId = "", cloudSignature = "", cloudPlaylists = {}, cloudReqSeq = 0;
var dragRatio = 0, progressFrame = 0, progressSnapshotAt = 0, pendingSeek = null;
var overlayHistoryId = null, overlaySequence = 0, overlayBackPending = false, pendingOverlayOpen = null;
var tabScroll = {}, pendingControls = new Set(), backupExporting = false, diagExporting = false, diagReportText = "";
var filtersSignature = "", sheetOpen = false, sheetKind = "", sheetSourcesSignature = "";
var searchResultsSignature = "", sheetQueueSignature = "", partyQueueSignature = "";
var partyGuestName = "";
var pendingPreferences = new Set();
var pendingTasks = new Map(), disconnects = 0, sessionExpired = false, pollTimer = 0, searchActionTarget = null;
var hueDragging = false, hueDragDirty = false, hueDragValue = 195, hueSyncTimer = 0, lastSentHue = null, pendingHue = null, pendingHueAt = 0;
var dismissedResults = {sources:0, importSheet:0};
var sheetReturnFocus = null, sheetPreferenceKey = null, sheetPreferenceSignature = "", sheetLyricFallbackSignature = "";
var sheetHomeShelvesSignature = "", sheetSourceDetailId = null, sheetSourceDetailSignature = "";
var sheetImportSourceId = "", sheetImportSourceSignature = "", sheetSubscriptionsSignature = "";
var appliedHostLabel = "";
var settingsGroupStates = {};
try { settingsGroupStates = JSON.parse(sessionStorage.getItem("prism-settings-groups") || "{}") || {}; } catch (e) {}
var accountFeed = null, accountFeedReqId = 0;
var restoreSubmitting = false, musicFreeImporting = false, restoreLocalError = "";
var replacementReturnFocus = null, replacementScrollY = null;
var sheetSavedMainScroll = null, lastShellTrigger = null, pendingPopScroll = null;
try { if (typeof history !== "undefined" && history && "scrollRestoration" in history) history.scrollRestoration = "manual"; } catch (e) {}
var $ = function(id){ return document.getElementById(id); };
var tick = '<svg class="tick" viewBox="0 0 24 24"><path d="M5 13l4 4 10-10"/></svg>';

var PARTY_GUEST_MAX = 12;
var PARTY_GUEST_SEEDS = ["午夜黑胶","微风听众","星河点唱","极光麦霸","晴天来客","霓虹唱片","晚风乐迷","沙发主唱","留声访客","绒光来客"];
function defaultPartyGuestName(){
  var prefix = PARTY_GUEST_SEEDS[Math.floor(Math.random() * PARTY_GUEST_SEEDS.length)];
  var num = Math.floor(10 + Math.random() * 90);
  return Array.from(prefix + num).slice(0, PARTY_GUEST_MAX).join("");
}
function syncPartyGuestUi(){
  $("party-guest-text").textContent = partyGuestName;
  $("party-guest-input").value = partyGuestName;
}
function savePartyGuest(raw){
  var clean = Array.from(String(raw || "").replace(/\s+/g, " ").trim()).slice(0, PARTY_GUEST_MAX).join("");
  if (!clean) clean = defaultPartyGuestName();
  partyGuestName = clean;
  try { localStorage.setItem("prism-party-guest", partyGuestName); } catch (e) {}
  syncPartyGuestUi();
}
try { partyGuestName = Array.from((localStorage.getItem("prism-party-guest") || "").trim()).slice(0, PARTY_GUEST_MAX).join(""); } catch (e) {}
if (!partyGuestName) savePartyGuest("");
else syncPartyGuestUi();

function esc(value){ return String(value == null ? "" : value).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;").replace(/'/g, "&#39;"); }
function isAllowedFileType(file, extensions){
  if (!file) return false;
  var name = String(file.name || "").trim().toLowerCase();
  var mime = String(file.type || "").trim().toLowerCase();
  if (mime && (mime.indexOf("image/") === 0 || mime.indexOf("video/") === 0 || mime.indexOf("audio/") === 0 || mime === "application/pdf" || mime === "application/zip")) return false;
  for (var i = 0; i < extensions.length; i++){
    if (name.slice(-extensions[i].length) === extensions[i]) return true;
  }
  return false;
}
function looksLikeBinaryText(text){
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
function hostName(s){
  var src = s || state;
  var label = src && src.hostLabel ? String(src.hostLabel).trim() : "";
  return label || "设备";
}
function clock(ms){ ms = Math.max(0, Number(ms) || 0); var s = Math.floor(ms / 1000); return Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0"); }
function qualityName(id){ return qualityLabels[id] || id; }
function toast(text){ var t = $("toast"); t.textContent = text; t.classList.add("on"); clearTimeout(toast.timer);
  toast.timer = setTimeout(function(){ t.classList.remove("on"); }, 1800); }
function chip(group, value){
  var nodes = document.querySelectorAll('[data-group="' + group + '"] button');
  for (var i = 0; i < nodes.length; i++) nodes[i].classList.toggle("on", nodes[i].getAttribute("data-value") === value);
}
var customThemeVars = ["--bg","--surface","--raised","--backdrop","--fg","--muted","--accent","--accent-fg","--accent-soft","--accent-border","--accent-glow","--accent-track","--line","--ok","--bad"];
function normalizeThemeHue(value){
  var n = Math.round(Number(value));
  if (!isFinite(n)) n = 195;
  return ((n % 360) + 360) % 360;
}
function customHueName(hue){
  var h = normalizeThemeHue(hue);
  if (h <= 14 || h >= 345) return "玫瑰绯夜";
  if (h <= 44) return "复古赤陶";
  if (h <= 74) return "暖金琥珀";
  if (h <= 134) return "松林微雾";
  if (h <= 174) return "苔青夜雾";
  if (h <= 214) return "深海微光";
  if (h <= 249) return "夜幕冰蓝";
  if (h <= 294) return "暮光星紫";
  return "晚霞玫瑰";
}
function applyCustomThemeCss(themeName, hue){
  var bodyStyle = document.body.style;
  var rootStyle = document.documentElement.style;
  if (themeName !== "custom"){
    for (var i = 0; i < customThemeVars.length; i++) bodyStyle.removeProperty(customThemeVars[i]);
    rootStyle.removeProperty("background");
    return;
  }
  var h = normalizeThemeHue(hue);
  bodyStyle.setProperty("--bg", "hsl(" + h + ",32%,4.5%)");
  bodyStyle.setProperty("--surface", "hsl(" + h + ",28%,10%)");
  bodyStyle.setProperty("--raised", "hsl(" + h + ",26%,14.5%)");
  bodyStyle.setProperty("--backdrop", "hsl(" + h + ",36%,2.5%)");
  bodyStyle.setProperty("--fg", "hsl(" + h + ",18%,94%)");
  bodyStyle.setProperty("--muted", "hsl(" + h + ",14%,63%)");
  bodyStyle.setProperty("--accent", "hsl(" + h + ",44%,68%)");
  bodyStyle.setProperty("--accent-fg", "hsl(" + h + ",40%,8%)");
  bodyStyle.setProperty("--accent-soft", "hsla(" + h + ",44%,68%,.12)");
  bodyStyle.setProperty("--accent-border", "hsla(" + h + ",44%,68%,.42)");
  bodyStyle.setProperty("--accent-glow", "hsla(" + h + ",34%,52%,.24)");
  bodyStyle.setProperty("--accent-track", "hsla(" + h + ",44%,68%,.28)");
  bodyStyle.setProperty("--line", "hsl(" + h + ",24%,20%)");
  bodyStyle.setProperty("--ok", "#8FBC8F");
  bodyStyle.setProperty("--bad", "#D98C92");
  rootStyle.setProperty("background", "hsl(" + h + ",36%,2.5%)");
}

/* ---- 音源管理（「音源」标签） ---- */
/* 音源列表默认展开；用户手动折起后在当前会话记住。列表为空时强制展开以展示引导提示。 */
var sourcesOpen = true;
try {
  var savedSourcesOpen = sessionStorage.getItem("prism-sources-open");
  if (savedSourcesOpen === "0") sourcesOpen = false;
  else if (savedSourcesOpen === "1") sourcesOpen = true;
} catch (e) {}
