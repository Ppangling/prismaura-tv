import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { execFileSync } from "node:child_process";
import { PATHS, checkPhoneRemote, listOrderedFiles } from "./build.mjs";

const builtHtml = fs.readFileSync(PATHS.output, "utf8");

function extractSingleScript(html) {
  const matches = [...html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/g)];
  assert.equal(matches.length, 1, `Expected exactly 1 <script> block, found ${matches.length}`);
  return matches[0][1];
}

function listTypeScriptFiles(dir) {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
    const file = path.join(dir, entry.name);
    return entry.isDirectory() ? listTypeScriptFiles(file) : entry.name.endsWith(".ts") ? [file] : [];
  });
}

test("build.mjs --check passes and matches generated phone_remote.html byte-for-byte", () => {
  const status = checkPhoneRemote();
  assert.equal(status.ok, true, status.reason || "checkPhoneRemote failed");

  const stdout = execFileSync(process.execPath, [path.join(PATHS.toolDir, "build.mjs"), "--check"], {
    encoding: "utf8",
  });
  assert.match(stdout, /OK: phone_remote\.html matches modular sources/);
});

test("built phone_remote.html preserves runtime placeholders and compiles cleanly in vm.Script", () => {
  assert.ok(builtHtml.includes('<meta name="referrer" content="no-referrer">'));
  assert.match(builtHtml, /<img id="now-cover-img"[^>]*referrerpolicy="no-referrer"/);
  assert.ok(builtHtml.includes('<script nonce="{{nonce}}">'), "Missing {{nonce}} script attribute");
  assert.match(builtHtml, /\bvar base\s*=\s*\{\{base\}\};/, "Missing {{base}} placeholder");

  const rawScript = extractSingleScript(builtHtml);
  assert.match(rawScript.trim(), /^(?:["']use strict["'];\s*)?\(function\s*\(\)\s*\{[\s\S]*\}\)\(\);$/, "Script must be wrapped in a single IIFE");

  const executableScript = rawScript.replace("{{base}}", JSON.stringify("#preview"));
  assert.doesNotThrow(
    () => new vm.Script(executableScript, { filename: "phone_remote.html" }),
    "Assembled script must have zero JavaScript syntax errors"
  );
});

test("assembled script bootstraps cleanly in #preview mode inside a minimal DOM sandbox", () => {
  const rawScript = extractSingleScript(builtHtml);
  const executableScript = rawScript.replace("{{base}}", JSON.stringify("#preview"));

  function makeEl(id = "") {
    const attrs = {};
    const cls = new Set();
    return {
      id,
      hidden: false,
      disabled: false,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      checked: false,
      type: "",
      dataset: {},
      children: [],
      isConnected: true,
      style: { setProperty() {}, removeProperty() {} },
      classList: {
        add(c) { cls.add(c); },
        remove(c) { cls.delete(c); },
        toggle(c, force) {
          if (force === undefined) {
            if (cls.has(c)) cls.delete(c);
            else cls.add(c);
          } else if (force) cls.add(c);
          else cls.delete(c);
        },
        contains(c) { return cls.has(c); },
      },
      setAttribute(k, v) { attrs[k] = String(v); },
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
      removeAttribute(k) { delete attrs[k]; },
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
      addEventListener() {},
      querySelector() { return makeEl(); },
      querySelectorAll() { return []; },
      closest() { return null; },
      contains() { return false; },
      focus() {},
      blur() {},
      click() {},
      scrollIntoView() {},
      getBoundingClientRect() { return { left: 0, width: 100 }; },
      appendChild(c) { return c; },
      insertBefore(c) { return c; },
      remove() {},
    };
  }

  const elements = new Map();
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const makeStorage = () => {
    const store = new Map();
    return {
      getItem: (k) => (store.has(k) ? store.get(k) : null),
      setItem: (k, v) => { store.set(k, String(v)); },
    };
  };

  const document = {
    getElementById: getById,
    querySelector: () => makeEl(),
    querySelectorAll: () => [],
    createElement: () => makeEl(),
    addEventListener() {},
    documentElement: makeEl("html"),
    body: makeEl("body"),
    activeElement: null,
    hidden: false,
  };
  document.activeElement = document.body;

  const sandbox = {
    document,
    window: null,
    location: { hash: "" },
    history: { state: null, pushState() {}, replaceState() {}, back() {} },
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: makeStorage(),
    sessionStorage: makeStorage(),
    performance: { now: () => 1000 },
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    URL,
    console,
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  vm.runInNewContext(executableScript, sandbox, { filename: "phone_remote.html" });
  assert.equal(getById("title").textContent, "客厅练习曲");
  assert.equal(getById("artist").textContent, "示例演奏者");
  assert.equal(getById("link-text").textContent, "已连接");
  assert.equal(getById("queue-text").textContent, "12");
  assert.equal(getById("diagnostics-card").hidden, true, "Diagnostics card must stay hidden when developerMode is off");
  assert.equal(getById("settings-page-eyebrow").textContent, "电视页面");
});

test("bundled script retains the ES5 syntax baseline for mobile WebViews", () => {
  const script = extractSingleScript(builtHtml);
  assert.doesNotMatch(script, /\b(?:const|let)\s+/, "Must emit var instead of const/let");
  assert.doesNotMatch(script, /=>/, "Must emit functions instead of arrows");
  assert.doesNotMatch(script, /`/, "Must avoid template literals");
  assert.doesNotMatch(script, /\?\./, "Must avoid optional chaining");
  assert.doesNotMatch(script, /\?\?/, "Must avoid nullish coalescing");
});

test("built phone_remote.html preserves critical DOM IDs and preference controls", () => {
  const requiredIds = [
    "where",
    "link",
    "link-text",
    "status",
    "connection-help",
    "panel-play",
    "now-card",
    "seek",
    "fill",
    "knob",
    "prev",
    "play",
    "next",
    "fav",
    "quality",
    "lyrics",
    "queue",
    "mode",
    "mv",
    "party-queue-card",
    "party-queue-list",
    "panel-search",
    "party-header",
    "party-guest-pill",
    "search-form",
    "search-input",
    "search-results",
    "pick-type",
    "pick-sources",
    "panel-cloud",
    "cloud-sources",
    "cloud-picks",
    "cloud-playlists-body",
    "panel-sources",
    "sources-fold",
    "sources",
    "import-form",
    "plugin-file-pick",
    "sheet-form",
    "sheet-source-pick",
    "panel-settings",
    "nav-player-btn",
    "home-shelves",
    "idle-subsettings",
    "backup-card",
    "backup-include-credentials",
    "backup-export",
    "backup-import",
    "backup-file",
    "musicfree-import",
    "musicfree-file",
    "restore-result",
    "diagnostics-card",
    "diag-export",
    "diag-copy",
    "diag-download",
    "diag-preview",
    "tab-bar",
    "tab-play",
    "tab-search",
    "tab-cloud",
    "tab-sources",
    "tab-settings",
    "sheet",
    "sheet-body",
    "plugin-replacement",
    "plugin-replacement-all-wrap",
    "plugin-replacement-all",
    "plugin-replacement-all-label",
    "toast",
  ];

  for (const id of requiredIds) {
    assert.ok(builtHtml.includes(`id="${id}"`), `Missing DOM element id="${id}"`);
  }

  assert.ok(builtHtml.includes('data-preference="autoResume"'), "Missing autoResume preference switch");
  assert.ok(builtHtml.includes('data-preference="autoUpdateSubscriptions"'), "Missing autoUpdateSubscriptions preference switch");
  assert.ok(builtHtml.includes('data-preference="playerIdleEnabled"'), "Missing playerIdleEnabled preference switch");
  assert.ok(builtHtml.includes('data-preference="oledPixelShift"'), "Missing oledPixelShift preference switch");
  assert.ok(builtHtml.includes('data-preference="galleryStyle"'), "Missing galleryStyle preference choice");
});

test("built phone_remote.html preserves API endpoints, queue entryId handling, and MusicFree v2 UI", () => {
  const requiredSnippets = [
    "/action",
    "/state?cid=",
    "/api/backup/import-musicfree",
    "/api/diagnostics",
    "data-queue-entry",
    "data-party-remove-entry",
    "导入 MusicFree 备份",
    "MusicFree（v1 / v2）",
    "starredAdded",
    "sourcePinVersion",
    "锁定版本",
    "prism@240524.xyz",
    "hostLabel",
    "lyric-fallback-btn",
  ];

  for (const snippet of requiredSnippets) {
    assert.ok(builtHtml.includes(snippet), `Missing required runtime snippet: ${snippet}`);
  }

  const script = extractSingleScript(builtHtml);
  assert.match(script, /\bentryId\s*:\s*rmEntryId\b/);
  assert.match(script, /\bentryId\s*:\s*entryId\b/);
  assert.match(script, /\bentryId\s*:\s*song\.getAttribute\(["']data-queue-entry["']\)/);
});

test("every modular source file under tools/phone-remote/ stays well under 1,000 lines", () => {
  const MAX_LINES = 1000;
  const files = [
    PATHS.template,
    ...listOrderedFiles(PATHS.stylesDir, ".css"),
    ...listTypeScriptFiles(PATHS.srcDir),
  ];

  assert.ok(files.length >= 10, `Expected modular split with >= 10 source files, found ${files.length}`);
  for (const file of files) {
    const content = fs.readFileSync(file, "utf8");
    const lineCount = content.replace(/\n$/, "").split("\n").length;
    const rel = path.relative(PATHS.toolDir, file);
    assert.ok(lineCount < MAX_LINES, `${rel} has ${lineCount} lines (must stay under ${MAX_LINES})`);
  }
});

test("switching import source, closing plugin replacement modal, and toggling nav-player-btn preserve .main scrollTop", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const rawScript = extractSingleScript(freshHtml);
  const executableScript = rawScript.replace("{{base}}", JSON.stringify("#preview"));

  const listeners = new Map();
  const winListeners = new Map();
  let bodyFocusCount = 0;
  let rafQueue = [];

  function makeEl(id = "") {
    const attrs = {};
    const cls = new Set();
    const elListeners = new Map();
    return {
      id,
      hidden: id === "plugin-replacement" || id === "plugin-replacement-all-wrap" || id === "sheet",
      disabled: false,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      checked: false,
      type: "",
      dataset: {},
      children: [],
      isConnected: true,
      style: { setProperty() {}, removeProperty() {} },
      classList: {
        add(c) { cls.add(c); },
        remove(c) { cls.delete(c); },
        toggle(c, force) {
          if (force === undefined) {
            if (cls.has(c)) cls.delete(c);
            else cls.add(c);
          } else if (force) cls.add(c);
          else cls.delete(c);
        },
        contains(c) { return cls.has(c); },
      },
      setAttribute(k, v) { attrs[k] = String(v); },
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
      removeAttribute(k) { delete attrs[k]; },
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
      addEventListener(evt, fn) {
        if (!elListeners.has(evt)) elListeners.set(evt, []);
        elListeners.get(evt).push(fn);
      },
      dispatch(evt, eventObj = {}) {
        const list = elListeners.get(evt) || [];
        for (const fn of list) fn.call(this, eventObj);
      },
      querySelector() { return makeEl(); },
      querySelectorAll() { return []; },
      closest() { return null; },
      contains() { return false; },
      focus(opts) {
        if (this === document.body) {
          bodyFocusCount++;
          mainEl.scrollTop = 0;
        } else if (!opts || !opts.preventScroll) {
          mainEl.scrollTop = 0;
        }
      },
      blur() {},
      click() { this.dispatch("click", { target: this, preventDefault() {} }); },
      scrollIntoView() {},
      getBoundingClientRect() { return { left: 0, top: 0, width: 100, height: 40 }; },
      appendChild(c) { return c; },
      insertBefore(c) { return c; },
      remove() {},
    };
  }

  const elements = new Map();
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const shellEl = makeEl("shell");
  const mainEl = makeEl("main");

  const document = {
    getElementById: getById,
    querySelector: (sel) => {
      if (sel === ".main") return mainEl;
      if (sel === ".shell") return shellEl;
      return makeEl(sel);
    },
    querySelectorAll: () => [],
    createElement: () => makeEl(),
    addEventListener(evt, fn) {
      if (!listeners.has(evt)) listeners.set(evt, []);
      listeners.get(evt).push(fn);
    },
    documentElement: makeEl("html"),
    body: makeEl("body"),
    activeElement: null,
    hidden: false,
  };
  document.activeElement = document.body;

  const historyObj = {
    state: null,
    scrollRestoration: "auto",
    pushState(st) { this.state = st; },
    replaceState(st) { this.state = st; },
    back() {
      this.state = null;
      // Simulate mobile browser scroll-restoration reset during history.back() before popstate handlers run
      mainEl.scrollTop = 0;
      for (const fn of winListeners.get("popstate") || []) fn({});
    },
  };

  const sandbox = {
    document,
    window: null,
    location: { hash: "" },
    history: historyObj,
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: { getItem: () => null, setItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {} },
    performance: { now: () => 1000 },
    requestAnimationFrame: (fn) => { rafQueue.push(fn); return rafQueue.length; },
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    URL,
    console,
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = (evt, fn) => {
    if (!winListeners.has(evt)) winListeners.set(evt, []);
    winListeners.get(evt).push(fn);
  };
  sandbox.window.scrollTo = () => {};

  const flushRaf = () => {
    const q = rafQueue;
    rafQueue = [];
    for (const fn of q) fn();
  };

  vm.runInNewContext(executableScript, sandbox, { filename: "phone_remote.html" });
  assert.equal(historyObj.scrollRestoration, "manual", "history.scrollRestoration must be set to manual");

  // 1. Simulate scrolling down 3420px past 57 sources on mobile touch (activeElement stays document.body)
  mainEl.scrollTop = 3420;
  document.activeElement = document.body;
  const pickBtn = getById("sheet-source-pick");
  shellEl.dispatch("pointerdown", { target: { closest: () => pickBtn } });
  pickBtn.click();
  flushRaf();
  assert.equal(getById("sheet").hidden, false, "Import source picker sheet should open");

  // Pick a specific import source option inside sheet-body
  const optTarget = {
    closest: (sel) => (sel === "[data-sheet-import-source]" ? { getAttribute: () => "demo-primary" } : null),
  };
  getById("sheet-body").dispatch("click", { target: optTarget });
  flushRaf();

  assert.equal(bodyFocusCount, 0, "document.body.focus() must NEVER be called when closing sheet");
  assert.equal(mainEl.scrollTop, 3420, ".main.scrollTop must be preserved after switching import source");
  assert.equal(getById("sheet-source-value").textContent, "自有音频");

  // 2. Toggle TV fullscreen player from Settings -> 设备页面 -> 播放页 (#nav-player-btn)
  const navPlayerBtn = getById("nav-player-btn");
  assert.equal(navPlayerBtn.classList.contains("on"), false);
  navPlayerBtn.click();
  await Promise.resolve();
  assert.equal(navPlayerBtn.classList.contains("on"), true, "#nav-player-btn should highlight when TV playerOpen is true");
  navPlayerBtn.click();
  await Promise.resolve();
  assert.equal(navPlayerBtn.classList.contains("on"), false, "#nav-player-btn should toggle off when closing TV player");
});

test("batch plugin replacement switch updates button labels and dispatches applyAll payload", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const rawScript = extractSingleScript(freshHtml);
  const executableRealApi = rawScript.replace("{{base}}", JSON.stringify("http://127.0.0.1:19527"));

  function makeEl(id = "") {
    const attrs = {};
    const cls = new Set();
    const elListeners = new Map();
    return {
      id,
      hidden: id === "plugin-replacement" || id === "plugin-replacement-all-wrap" || id === "sheet",
      disabled: false,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      checked: false,
      type: "",
      dataset: {},
      children: [],
      isConnected: true,
      style: { setProperty() {}, removeProperty() {} },
      classList: {
        add(c) { cls.add(c); },
        remove(c) { cls.delete(c); },
        toggle(c, force) {
          if (force === undefined) {
            if (cls.has(c)) cls.delete(c);
            else cls.add(c);
          } else if (force) cls.add(c);
          else cls.delete(c);
        },
        contains(c) { return cls.has(c); },
      },
      setAttribute(k, v) { attrs[k] = String(v); },
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
      removeAttribute(k) { delete attrs[k]; },
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
      addEventListener(evt, fn) {
        if (!elListeners.has(evt)) elListeners.set(evt, []);
        elListeners.get(evt).push(fn);
      },
      dispatch(evt, eventObj = {}) {
        const list = elListeners.get(evt) || [];
        for (const fn of list) fn.call(this, eventObj);
      },
      querySelector() { return makeEl(); },
      querySelectorAll() { return []; },
      closest() { return null; },
      contains() { return false; },
      focus() {},
      blur() {},
      click() { this.dispatch("click", { target: this, preventDefault() {} }); },
      scrollIntoView() {},
      getBoundingClientRect() { return { left: 0, top: 0, width: 100, height: 40 }; },
      appendChild(c) { return c; },
      insertBefore(c) { return c; },
      remove() {},
    };
  }

  const elements = new Map();
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const shellEl = makeEl("shell");
  const mainEl = makeEl("main");
  const document = {
    getElementById: getById,
    querySelector: (sel) => (sel === ".main" ? mainEl : sel === ".shell" ? shellEl : makeEl(sel)),
    querySelectorAll: () => [],
    createElement: () => makeEl(),
    addEventListener() {},
    documentElement: makeEl("html"),
    body: makeEl("body"),
    activeElement: null,
    hidden: false,
  };
  document.activeElement = document.body;

  let sentAction = null;
  let sentValue = null;
  const sandbox = {
    document,
    window: null,
    location: { hash: "" },
    history: { state: null, scrollRestoration: "auto", pushState() {}, replaceState() {}, back() {} },
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: { getItem: () => null, setItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {} },
    performance: { now: () => 1000 },
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    AbortController,
    URL,
    console,
    fetch: async (url, init) => {
      if (String(url).includes("/action") && init && init.body) {
        const parsed = JSON.parse(init.body);
        sentAction = parsed.type;
        sentValue = parsed.value;
        return { ok: true, status: 200, json: async () => ({ ok: true }) };
      }
      return {
        ok: true,
        status: 200,
        json: async () => ({
          sources: [],
          subscriptions: [],
          pluginReplacement: {
            id: "rep-1",
            name: "测试音源 A",
            author: "Prism",
            newVersion: "2.0.0",
            reason: "插件 srcUrl 切换到了不同来源（cdn2.example）",
            allowIndependentInstall: false,
            totalCount: 5,
            remainingCount: 4,
            candidates: [{ id: "old-1", name: "测试音源 A", version: "1.0.0", blocker: "" }],
          },
        }),
      };
    },
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  vm.runInNewContext(executableRealApi, sandbox, { filename: "phone_remote_batch.html" });
  for (let i = 0; i < 6; i++) await Promise.resolve();

  assert.equal(getById("plugin-replacement").hidden, false, "Plugin replacement modal should open");
  assert.equal(getById("plugin-replacement-title").textContent, "发现同名插件（还有 4 个待确认）");
  assert.equal(getById("plugin-replacement-all-wrap").hidden, false, "Batch toggle should be visible when remainingCount > 0");
  assert.equal(getById("plugin-replacement-all-label").textContent, "对本次其余 4 个待确认音源执行相同操作");
  assert.equal(getById("plugin-replacement-confirm").textContent, "确认替换");

  const allToggle = getById("plugin-replacement-all");
  allToggle.checked = true;
  allToggle.dispatch("change", { target: allToggle });
  assert.equal(getById("plugin-replacement-confirm").textContent, "全部替换");
  assert.equal(getById("plugin-replacement-cancel").textContent, "全部跳过");

  getById("plugin-replacement-target").value = "old-1";
  getById("plugin-replacement-confirm").click();
  for (let i = 0; i < 4; i++) await Promise.resolve();
  assert.equal(sentAction, "importReplace");
  assert.deepEqual(JSON.parse(sentValue), { id: "rep-1", targetId: "old-1", applyAll: true });
});

test("cloud account picker omits levels while the active account shows its name and level (#26)", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const executableRealApi = extractSingleScript(freshHtml).replace("{{base}}", JSON.stringify("http://127.0.0.1:19527"));
  const elements = new Map();
  const makeEl = (id = "") => {
    const listeners = new Map();
    const classes = new Set();
    const attrs = new Map();
    return {
      id,
      value: "",
      checked: false,
      disabled: false,
      hidden: id === "cloud-sources" || id === "sheet" || id === "plugin-replacement",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      isConnected: true,
      children: [],
      style: { setProperty() {}, removeProperty() {} },
      dataset: {},
      classList: {
        add: (...names) => names.forEach((n) => classes.add(n)),
        remove: (...names) => names.forEach((n) => classes.delete(n)),
        toggle: (name, force) => {
          const on = force === undefined ? !classes.has(name) : Boolean(force);
          if (on) classes.add(name);
          else classes.delete(name);
          return on;
        },
        contains: (name) => classes.has(name),
      },
      addEventListener: (name,fn) => listeners.set(name,fn),
      setAttribute: (k, v) => attrs.set(k, String(v)),
      getAttribute: (k) => (attrs.has(k) ? attrs.get(k) : null),
      removeAttribute: (k) => attrs.delete(k),
      hasAttribute: (k) => attrs.has(k),
      appendChild: (c) => c,
      insertBefore: (c) => c,
      removeChild: () => {},
      remove: () => {},
      querySelector: () => makeEl(),
      querySelectorAll: () => [],
      closest: () => null,
      contains: () => false,
      focus: () => {},
      blur: () => {},
      click: () => listeners.get("click")?.(),
      scrollIntoView: () => {},
      getBoundingClientRect: () => ({ left: 0, top: 0, width: 100, height: 40 }),
    };
  };
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const doc = {
    body: makeEl("body"),
    documentElement: makeEl("html"),
    activeElement: null,
    hidden: false,
    getElementById: getById,
    createElement: (tag) => makeEl(tag),
    querySelector: () => makeEl("main"),
    querySelectorAll: () => [],
    addEventListener: () => {},
  };
  doc.activeElement = doc.body;
  const sandbox = {
    document: doc,
    window: null,
    navigator: { userAgent: "Mozilla/5.0", clipboard: { writeText: async () => {} } },
    localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    location: { hash: "#cloud" },
    history: { state: null, scrollRestoration: "auto", pushState() {}, replaceState() {}, back() {} },
    performance: { now: () => 1000 },
    matchMedia: () => ({ matches: false, addEventListener: () => {} }),
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    AbortController,
    URL,
    console,
    fetch: async (url) => {
      if (String(url).includes("/action")) {
        return {
          ok: true,
          status: 200,
          json: async () => ({
            ok: true,
            page: 1,
            isEnd: true,
            token: "tok-1",
            items: [{ id: "p1", title: "《华语经典》", artist: "收藏", worksNum: 85, description: "" }],
          }),
        };
      }
      return {
        ok: true,
        status: 200,
        json: async () => ({
          sources: [
            {
              id: "s1",
              name: "网易云音乐",
              enabled: true,
              accountFeedReady: true,
              supportsUserPlaylists: true,
              accountInfo: { status: "authenticated", level: "Lv.10", profile: { nickname: "Alice" } },
            },
            {
              id: "s2",
              name: "QQ音乐",
              enabled: true,
              accountFeedReady: true,
              supportsUserPlaylists: true,
              accountInfo: { status: "authenticated", level: "绿钻Lv.8", profile: { nickname: "Bob" } },
            },
          ],
          subscriptions: [],
        }),
      };
    },
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  vm.runInNewContext(executableRealApi, sandbox, { filename: "phone_remote_cloud26.html" });
  for (let i = 0; i < 20; i++) await Promise.resolve();

  assert.equal(getById("panel-cloud").hidden, false, "#cloud hash must land on Cloud tab once initial /state arrives");
  assert.equal(getById("cloud-name").textContent, "网易云音乐");
  assert.equal(getById("cloud-source-meta").textContent, "Alice · Lv.10");
  assert.equal(getById("cloud-sources").hidden, true);
  getById("cloud-switch").click();
  assert.equal(getById("cloud-sources").hidden, false);
  const accountsHtml = getById("cloud-sources").innerHTML;
  assert.ok(accountsHtml.includes("<span>网易云音乐</span>"), "First cloud source name missing");
  assert.ok(accountsHtml.includes("<span>QQ音乐</span>"), "Second cloud source name missing");
  assert.ok(!accountsHtml.includes("<small>"), "Account rows must not render <small> level badges (#26)");
  assert.ok(!accountsHtml.includes("Lv.10") && !accountsHtml.includes("绿钻Lv.8"), "Account rows must omit level text (#26)");
  const playlistsHtml = getById("cloud-playlists-body").innerHTML;
  assert.ok(playlistsHtml.includes("feed-playlist-mono") && playlistsHtml.includes(">华<"), "Monogram tile should skip leading punctuation");
  assert.ok(playlistsHtml.includes("85 首 · 收藏"), "Playlist subtitle should show count first");
  assert.ok(!playlistsHtml.includes("查看曲目") && !playlistsHtml.includes("<img"), "Playlist rows must stay minimal without external cover images");
});

test("player-btn treats mvActive overlay as not in audio player view and sends player instead of closePlayer", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const executableRealApi = extractSingleScript(freshHtml).replace("{{base}}", JSON.stringify("http://127.0.0.1:19527"));
  const elements = new Map();
  const makeEl = (id = "") => {
    const classes = new Set();
    const attrs = new Map();
    const listeners = new Map();
    return {
      id,
      value: "",
      checked: false,
      disabled: false,
      hidden: false,
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      isConnected: true,
      children: [],
      style: { setProperty() {}, removeProperty() {} },
      dataset: {},
      classList: {
        add: (...names) => names.forEach((n) => classes.add(n)),
        remove: (...names) => names.forEach((n) => classes.delete(n)),
        toggle: (name, force) => {
          const on = force === undefined ? !classes.has(name) : Boolean(force);
          if (on) classes.add(name);
          else classes.delete(name);
          return on;
        },
        contains: (name) => classes.has(name),
      },
      addEventListener: (type, fn) => {
        if (!listeners.has(type)) listeners.set(type, []);
        listeners.get(type).push(fn);
      },
      dispatch: (type, ev = {}) => (listeners.get(type) || []).forEach((fn) => fn(ev)),
      setAttribute: (k, v) => attrs.set(k, String(v)),
      getAttribute: (k) => (attrs.has(k) ? attrs.get(k) : null),
      removeAttribute: (k) => attrs.delete(k),
      hasAttribute: (k) => attrs.has(k),
      appendChild: (c) => c,
      insertBefore: (c) => c,
      removeChild: () => {},
      remove: () => {},
      querySelector: () => makeEl(),
      querySelectorAll: () => [],
      closest: () => null,
      contains: () => false,
      focus: () => {},
      blur: () => {},
      click() { this.dispatch("click", { target: this }); },
      scrollIntoView: () => {},
      getBoundingClientRect: () => ({ left: 0, top: 0, width: 100, height: 40 }),
    };
  };
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const doc = {
    body: makeEl("body"),
    documentElement: makeEl("html"),
    activeElement: null,
    hidden: false,
    getElementById: getById,
    createElement: (tag) => makeEl(tag),
    querySelector: () => makeEl("main"),
    querySelectorAll: () => [],
    addEventListener: () => {},
  };
  doc.activeElement = doc.body;
  const actions = [];
  const sandbox = {
    document: doc,
    window: null,
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    location: { hash: "" },
    history: { state: null, scrollRestoration: "auto", pushState() {}, replaceState() {}, back() {} },
    performance: { now: () => 1000 },
    matchMedia: () => ({ matches: false, addEventListener: () => {} }),
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    AbortController,
    URL,
    console,
    fetch: async (url, init) => {
      if (String(url).includes("/action") && init && init.body) {
        actions.push(JSON.parse(init.body));
        return { ok: true, status: 200, json: async () => ({ ok: true }) };
      }
      return {
        ok: true,
        status: 200,
        json: async () => ({
          hostLabel: "电视",
          playerOpen: true,
          mvActive: true,
          queueSize: 1,
          title: "测试曲",
          mvTitle: "测试 MV",
          sources: [],
          subscriptions: [],
        }),
      };
    },
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  vm.runInNewContext(executableRealApi, sandbox, { filename: "phone_remote_mv_player_btn.html" });
  for (let i = 0; i < 10; i++) await Promise.resolve();

  assert.equal(getById("player-btn").textContent, "打开电视播放器");
  getById("player-btn").click();
  for (let i = 0; i < 6; i++) await Promise.resolve();
  assert.equal(actions.length, 1);
  assert.equal(actions[0].type, "player", "Must send player (not closePlayer) while mvActive is true");
});

test("unauthenticated cloud sources keep tab-cloud persistent with notice dot, and search/player render no-referrer covers & next-up bar", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const rawScript = extractSingleScript(freshHtml);
  const executableRealApi = rawScript.replace("{{base}}", JSON.stringify("http://127.0.0.1:43210/t"));

  const elements = new Map();
  const makeEl = (id = "") => {
    const attrs = {};
    const cls = new Set();
    const elListeners = new Map();
    const children = [];
    return {
      id,
      hidden: id === "plugin-replacement" || id === "plugin-replacement-all-wrap" || id === "sheet",
      disabled: false,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      checked: false,
      dataset: {},
      children,
      get firstElementChild() { return children[0] || null; },
      get lastElementChild() { return children[children.length - 1] || null; },
      isConnected: true,
      style: { setProperty() {}, removeProperty() {} },
      classList: {
        add(c) { cls.add(c); },
        remove(c) { cls.delete(c); },
        toggle(c, f) { if (f === undefined) { cls.has(c) ? cls.delete(c) : cls.add(c); } else { f ? cls.add(c) : cls.delete(c); } },
        contains(c) { return cls.has(c); },
      },
      setAttribute(k, v) { attrs[k] = String(v); },
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
      removeAttribute(k) { delete attrs[k]; },
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
      addEventListener(evt, fn) {
        if (!elListeners.has(evt)) elListeners.set(evt, []);
        elListeners.get(evt).push(fn);
      },
      dispatch(evt, obj = {}) { for (const fn of (elListeners.get(evt) || [])) fn.call(this, obj); },
      querySelector: () => makeEl(),
      querySelectorAll: () => [],
      closest: () => null,
      contains: () => false,
      focus: () => {},
      blur: () => {},
      click() { this.dispatch("click", { target: this }); },
      scrollIntoView: () => {},
      getBoundingClientRect: () => ({ left: 0, top: 0, width: 100, height: 40 }),
      insertBefore(c) {
        if (!children.includes(c)) children.push(c);
        return c;
      },
      remove() {},
    };
  };
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const doc = {
    body: makeEl("body"),
    documentElement: makeEl("html"),
    activeElement: null,
    hidden: false,
    getElementById: getById,
    createElement: (tag) => {
      const el = makeEl(tag);
      el.children.push(makeEl("btn1"), makeEl("btn2"));
      return el;
    },
    querySelector: () => makeEl("main"),
    querySelectorAll: () => [],
    addEventListener: () => {},
  };
  doc.activeElement = doc.body;
  const actions = [];
  const sandbox = {
    document: doc,
    window: null,
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {}, removeItem: () => {} },
    location: { hash: "#cloud" },
    history: { state: null, scrollRestoration: "auto", pushState() {}, replaceState() {}, back() {} },
    performance: { now: () => 1000 },
    matchMedia: () => ({ matches: false, addEventListener: () => {} }),
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    AbortController,
    URL,
    console,
    fetch: async (url, init) => {
      if (url.endsWith("/action")) {
        actions.push(JSON.parse(init.body));
        return { ok: true, status: 200, json: async () => ({ ok: true, generation: 2 }) };
      }
      return ({
      ok: true,
      status: 200,
      json: async () => ({
        hostLabel: "电视",
        page: "home",
        queueSize: 3,
        queueIndex: 1,
        title: "《夜曲》",
        artist: "周杰伦",
        artwork: "https://y.gtimg.cn/music/photo_new/T002R300x300M0000024bjiL2aocxT.jpg",
        nextTitle: "富士山下",
        nextArtist: "陈奕迅",
        playing: true,
        hasMv: true,
        importBusy: true,
        tasks: { sources: { running: true, failed: false, revision: 4, message: "正在同步 2/6：汽水音乐" } },
        duration: 220000,
        position: 30000,
        searchType: "music",
        searchTerm: "周杰伦",
        searchTypeOptions: [{id:"music", label:"歌曲"}, {id:"artist", label:"歌手"}],
        searchHot: {music:[{title:"歌曲热词", keyword:"歌曲热词"}]},
        searchGeneration: 2,
        searchResultCount: 1,
        searchResults: [{
          key: "qq:1",
          title: "《夜曲》",
          artist: "周杰伦",
          album: "十一月的萧邦",
          source: "QQ音乐",
          duration: "03:46",
          current: false,
          artwork: "https://y.gtimg.cn/music/photo_new/T002R300x300M0000024bjiL2aocxT.jpg",
          vip: true,
          mv: true,
          qualityBadge: "Hi-Res",
        }],
        sources: [
          { id: "s1", name: "QQ音乐", enabled: true, supportsSearch: true, accountFeedReady: false, accountFeedNeedsLogin: true },
          { id: "s2", name: "QQ音乐", enabled: true, supportsSearch: true, accountFeedReady: false, accountFeedNeedsLogin: true },
          { id: "s3", name: "汽水音乐", enabled: true, supportsSearch: true, accountFeedReady: false, accountFeedNeedsLogin: true },
        ],
        subscriptions: ["https://example.com/sub.json"],
        subscriptionDescriptions: { "https://example.com/sub.json": "测试订阅" },
      }),
    });
    },
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  vm.runInNewContext(executableRealApi, sandbox, { filename: "phone_remote_cloud_parity.html" });
  for (let i = 0; i < 10; i++) await Promise.resolve();

  // 1) Unauthenticated cloud keeps tab-cloud visible with dot, lands on #cloud, and deduplicates source names
  assert.equal(getById("tab-cloud").hidden, false);
  assert.equal(getById("tab-cloud-dot").hidden, false);
  assert.equal(getById("panel-cloud").hidden, false);
  assert.equal(getById("cloud-login-nudge").hidden, false);
  assert.equal(getById("cloud-header-card").hidden, true);
  assert.ok(getById("cloud-login-nudge-text").textContent.startsWith("QQ音乐、汽水音乐 支持"), "Expected deduplicated source names");

  // 2) Now Playing cover monogram strips leading 《, sets no-referrer img src, and shows next-up bar
  assert.equal(getById("now-cover-mono").textContent, "夜");
  assert.equal(getById("now-cover").classList.contains("art-pending"), true, "Pending cover download must hide monogram via art-pending");
  assert.equal(getById("now-cover-img").hidden, false);
  assert.equal(getById("now-cover-img").getAttribute("src"), "https://y.gtimg.cn/music/photo_new/T002R300x300M0000024bjiL2aocxT.jpg");
  assert.equal(getById("next-up-bar").hidden, false);
  assert.equal(getById("next-up-title").textContent, "富士山下");

  // 3) Search result renders cover with art-pending while downloading, referrerpolicy="no-referrer", monogram 夜, and VIP / Hi-Res / MV badges
  const input = getById("search-input");
  const switchTo = type => {
    const btn = makeEl();
    btn.setAttribute("data-search-type", type);
    btn.closest = () => btn;
    getById("pick-type").dispatch("click", {target:btn});
  };
  assert.equal(input.value, "");
  assert.equal(getById("search-results").children.length, 0);
  assert.match(getById("search-suggestions").innerHTML, /歌曲热词/);
  assert.doesNotMatch(getById("search-suggestions").innerHTML, /队列中的歌手/);
  switchTo("artist");
  assert.match(getById("search-suggestions").innerHTML, /队列中的歌手/);
  input.value = "周杰伦";
  input.dispatch("input");
  switchTo("music");
  assert.equal(actions.length, 0);
  getById("search-form").dispatch("submit", {preventDefault() {}});
  for (let i = 0; i < 20; i++) await Promise.resolve();
  assert.equal(actions[0].type, "searchQuery");
  assert.deepEqual(JSON.parse(actions[0].value), {query:"周杰伦",type:"music",sources:[],party:false});
  const rowEl = getById("search-results").children[0];
  const btnHtml = rowEl.firstElementChild.innerHTML;
  assert.ok(btnHtml.includes('class="result-cover art-pending"'));
  assert.ok(btnHtml.includes('referrerpolicy="no-referrer"'));
  assert.ok(btnHtml.includes('<b class="result-mono">夜</b>'));
  assert.ok(btnHtml.includes('<i class="rbadge">VIP</i>'));
  assert.ok(btnHtml.includes('<i class="rbadge">Hi-Res</i>'));
  assert.ok(btnHtml.includes('<i class="rbadge">MV</i>'));

  input.value = "";
  input.dispatch("input");
  switchTo("artist");
  assert.equal(actions.length, 1);
  assert.equal(getById("search-result-count").textContent, "");

  // 4) MV action is available and the subscriptions sheet locks the syncing row.
  assert.equal(getById("util").classList.contains("has-mv"), true);
  getById("sources-subs-btn").click();
  assert.equal(getById("sheet").hidden, false);
  const subsSheetHtml = getById("sheet-body").innerHTML;
  assert.ok(!subsSheetHtml.includes("operation-result"), "Subscriptions sheet must not render duplicate top banner when row shows inline status");
  assert.ok(subsSheetHtml.includes('<small class="sub-accent" title="正在同步 2/6：汽水音乐">正在同步 2/6：汽水音乐</small>'), "Subscriptions sheet row must show inline sync progress in subtitle slot");
  assert.ok(subsSheetHtml.includes('>同步中…</button>'), "Active subscription row button must read 同步中…");
  assert.ok(subsSheetHtml.includes('data-sub-sheet-sync="https://example.com/sub.json" disabled'), "Sync button must be disabled while syncing");
  assert.ok(subsSheetHtml.includes('data-sub-sheet-remove="https://example.com/sub.json" disabled'), "Remove button must be disabled while syncing");

  // 5) Entering batch manage while #sources is folded automatically unfolds the list and renders checkboxes
  getById("sources-fold").click();
  assert.equal(getById("sources").hidden, true, "Fold click hides #sources");
  getById("sources-batch-btn").click();
  assert.equal(getById("sources").hidden, false, "Batch manage must unfold #sources so items can be checked");
  assert.ok(getById("sources").innerHTML.includes('data-act="batch-toggle"'), "Batch manage must render checkboxes");
});

test("queue pagination resets scrollTop on next/prev page and defers cross-page center until active row arrives", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const executableRealApi = extractSingleScript(freshHtml).replace("{{base}}", JSON.stringify("http://127.0.0.1:19527"));

  let rafQueue = [];
  let centeredCount = 0;
  let pageStart = 0;
  const activeProxy = {
    scrollIntoView(opts) {
      if (opts && opts.block === "center") centeredCount++;
    },
    focus() {},
  };

  function makeEl(id = "") {
    const attrs = {};
    const cls = new Set();
    const elListeners = new Map();
    const el = {
      id,
      hidden: id === "sheet" || id === "plugin-replacement",
      disabled: false,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      checked: false,
      type: "",
      dataset: {},
      children: [],
      isConnected: true,
      style: { setProperty() {}, removeProperty() {} },
      classList: {
        add(...names) { names.forEach((n) => cls.add(n)); },
        remove(...names) { names.forEach((n) => cls.delete(n)); },
        toggle(c, force) {
          const on = force === undefined ? !cls.has(c) : Boolean(force);
          if (on) cls.add(c);
          else cls.delete(c);
          return on;
        },
        contains(c) { return cls.has(c); },
      },
      setAttribute(k, v) { attrs[k] = String(v); },
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
      removeAttribute(k) { delete attrs[k]; },
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
      addEventListener(evt, fn) {
        if (!elListeners.has(evt)) elListeners.set(evt, []);
        elListeners.get(evt).push(fn);
      },
      dispatch(evt, eventObj = {}) {
        const list = elListeners.get(evt) || [];
        for (const fn of list) fn.call(this, eventObj);
      },
      querySelector(sel) {
        if (id === "sheet-body" && sel === ".on") {
          return this.innerHTML.includes("queue-item on") ? activeProxy : null;
        }
        return makeEl();
      },
      querySelectorAll() { return []; },
      closest() { return null; },
      contains() { return false; },
      focus() {},
      blur() {},
      click() { this.dispatch("click", { target: this, preventDefault() {} }); },
      scrollIntoView() {},
      getBoundingClientRect() { return { left: 0, top: 0, bottom: 40, width: 100, height: 40 }; },
      appendChild(c) { return c; },
      insertBefore(c) { return c; },
      remove() {},
    };
    return el;
  }

  const elements = new Map();
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const doc = {
    body: makeEl("body"),
    documentElement: makeEl("html"),
    activeElement: null,
    hidden: false,
    getElementById: getById,
    createElement: (tag) => makeEl(tag),
    querySelector: () => makeEl("main"),
    querySelectorAll: () => [],
    addEventListener: () => {},
  };
  doc.activeElement = doc.body;

  const makePageSnapshot = (start) => ({
    songKey: "song-5",
    queueSize: 400,
    queueIndex: 6,
    playing: true,
    playbackPhase: "Ready",
    quality: "high",
    qualityLabel: "高品质",
    queueSongs: [
      { title: "Track " + start, artist: "A", index: start, position: start, key: "song-" + start, entryId: "e-" + start },
      { title: "Track " + (start + 5), artist: "A", index: start + 5, position: start + 5, key: "song-" + (start + 5), entryId: "e-" + (start + 5) },
    ],
    sources: [],
    subscriptions: [],
  });

  let pendingPollResolve = null;
  let deferNextState = false;
  const sandbox = {
    document: doc,
    window: null,
    location: { hash: "" },
    history: { state: null, scrollRestoration: "auto", pushState() {}, replaceState() {}, back() {} },
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: { getItem: () => null, setItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {} },
    performance: { now: () => 1000 },
    requestAnimationFrame: (fn) => { rafQueue.push(fn); return rafQueue.length; },
    cancelAnimationFrame: () => {},
    setTimeout: () => 1,
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    AbortController,
    URL,
    console,
    fetch: async (url, init) => {
      if (String(url).includes("/action")) {
        const parsed = JSON.parse(init.body);
        if (parsed.type === "queuePage") {
          const val = Number(parsed.value);
          pageStart = val === -1 ? 0 : val;
        }
        return { ok: true, status: 200, json: async () => ({ ok: true }) };
      }
      if (deferNextState) {
        deferNextState = false;
        return new Promise((resolve) => {
          pendingPollResolve = () => resolve({ ok: true, status: 200, json: async () => makePageSnapshot(pageStart) });
        });
      }
      return { ok: true, status: 200, json: async () => makePageSnapshot(pageStart) };
    },
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  const flushRaf = () => {
    const q = rafQueue;
    rafQueue = [];
    for (const fn of q) fn();
  };
  const flushAsync = async () => {
    for (let i = 0; i < 25; i++) await Promise.resolve();
  };

  vm.runInNewContext(executableRealApi, sandbox, { filename: "phone_remote_queue_page.html" });
  await flushAsync();

  // Open queue sheet on page 1 (0..200)
  getById("queue").click();
  flushRaf();
  assert.equal(centeredCount, 1, "Initial queue open should center active song");

  // Simulate scrolled to bottom of page 1, then click 下一页 (200)
  const sheetBody = getById("sheet-body");
  sheetBody.scrollTop = 1800;
  sheetBody.dispatch("click", {
    target: { closest: (sel) => (sel === "[data-queue-page]" ? { getAttribute: () => "200" } : null) },
  });
  await flushAsync();
  flushRaf();
  assert.equal(sheetBody.scrollTop, 0, "Navigating to next queue page must reset #sheet-body scrollTop to 0");
  assert.equal(sheetBody.innerHTML.includes("queue-item on"), false, "Page 2 should not contain active row");

  // Now click cross-page 定位当前 (-1) while /state is deferred
  deferNextState = true;
  sheetBody.scrollTop = 1400;
  sheetBody.dispatch("click", {
    target: { closest: (sel) => (sel === "[data-queue-page]" ? { getAttribute: () => "-1" } : null) },
  });
  await flushAsync();
  flushRaf();
  assert.equal(centeredCount, 1, "Should NOT prematurely clear/center before new page arrives");

  // Now resolve the /state fetch with page 1 containing active song
  assert.ok(pendingPollResolve, "Expected deferred poll after queuePage -1");
  pendingPollResolve();
  await flushAsync();
  flushRaf();
  assert.equal(centeredCount, 2, "Cross-page 定位当前 must center .on once the new page renders");
});

test("party mode immediate-play contract, backup/diagnostics cid, loading quality, automaticWorkers, preview mocks, and fav animation", async () => {
  const freshHtml = fs.readFileSync(PATHS.output, "utf8");
  const script = extractSingleScript(freshHtml);

  // Check backup & diagnostics endpoints carry ?cid=
  assert.ok(script.includes('"/api/backup/restore?cid="'), "Backup restore must attach cid");
  assert.ok(script.includes('"/api/backup/import-musicfree?cid="'), "MusicFree import must attach cid");
  assert.ok(script.includes('"/api/diagnostics?cid="'), "Diagnostics GET must attach cid");

  // Verify runtime behaviors in a real-API sandbox
  const executableRealApi = script.replace("{{base}}", JSON.stringify("http://127.0.0.1:19527"));
  let currentSnapshot = {
    songKey: "track-a",
    queueSize: 5,
    queueIndex: 1,
    playing: false,
    playbackPhase: "Resolving",
    quality: "",
    qualityLabel: "",
    favorite: false,
    reduceMotion: false,
    developerMode: true,
    pluginWorkerLimit: 0,
    automaticWorkers: 3,
    partyMode: false,
    sources: [],
    subscriptions: [],
    qualities: [{ id: "low", label: "流畅" }, { id: "standard", label: "标准" }, { id: "high", label: "高品质" }],
  };
  let nextSongsAhead = -1;
  let reducedMedia = false;
  let diagUrl = "";

  function makeEl(id = "") {
    const attrs = {};
    const cls = new Set();
    const elListeners = new Map();
    const el = {
      id,
      hidden: id === "sheet" || id === "plugin-replacement",
      disabled: false,
      value: "",
      textContent: "",
      innerHTML: "",
      title: "",
      tabIndex: 0,
      scrollTop: 0,
      checked: false,
      type: "",
      dataset: {},
      children: [],
      isConnected: true,
      style: { setProperty() {}, removeProperty() {} },
      classList: {
        add(...names) { names.forEach((n) => cls.add(n)); },
        remove(...names) { names.forEach((n) => cls.delete(n)); },
        toggle(c, force) {
          const on = force === undefined ? !cls.has(c) : Boolean(force);
          if (on) cls.add(c);
          else cls.delete(c);
          return on;
        },
        contains(c) { return cls.has(c); },
      },
      setAttribute(k, v) { attrs[k] = String(v); },
      getAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
      removeAttribute(k) { delete attrs[k]; },
      hasAttribute(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
      addEventListener(evt, fn) {
        if (!elListeners.has(evt)) elListeners.set(evt, []);
        elListeners.get(evt).push(fn);
      },
      dispatch(evt, eventObj = {}) {
        const list = elListeners.get(evt) || [];
        for (const fn of list) fn.call(this, eventObj);
      },
      querySelector(sel) {
        if (sel === ".setting-value") return this._valEl || (this._valEl = makeEl(id + ":val"));
        if (sel === "b") return this._bEl || (this._bEl = makeEl(id + ":b"));
        if (sel === "svg") return this._svgEl || (this._svgEl = makeEl(id + ":svg"));
        return makeEl();
      },
      querySelectorAll() { return []; },
      closest() { return null; },
      contains() { return false; },
      focus() {},
      blur() {},
      click() { this.dispatch("click", { target: this, preventDefault() {} }); },
      scrollIntoView() {},
      getBoundingClientRect() { return { left: 0, top: 0, width: 100, height: 40 }; },
      appendChild(c) { return c; },
      insertBefore(c) { return c; },
      remove() {},
    };
    return el;
  }

  const elements = new Map();
  const getById = (id) => {
    if (!elements.has(id)) elements.set(id, makeEl(id));
    return elements.get(id);
  };
  const workerPrefBtn = makeEl("pref-worker");
  workerPrefBtn.classList.add("setting-choice");
  workerPrefBtn.setAttribute("data-preference", "pluginWorkerLimit");

  const doc = {
    body: makeEl("body"),
    documentElement: makeEl("html"),
    activeElement: null,
    hidden: false,
    getElementById: getById,
    createElement: (tag) => makeEl(tag),
    querySelector: (sel) => {
      if (sel === '.setting-choice[data-preference="pluginWorkerLimit"]') return workerPrefBtn;
      return makeEl(sel);
    },
    querySelectorAll: (sel) => {
      if (sel === "[data-preference]") return [workerPrefBtn];
      return [];
    },
    addEventListener: () => {},
  };
  doc.activeElement = doc.body;

  let pollCb = null;
  const sandbox = {
    document: doc,
    window: null,
    location: { hash: "" },
    history: { state: null, scrollRestoration: "auto", pushState() {}, replaceState() {}, back() {} },
    navigator: { userAgent: "Mozilla/5.0" },
    localStorage: { getItem: () => null, setItem: () => {} },
    sessionStorage: { getItem: () => null, setItem: () => {} },
    performance: { now: () => 1000 },
    matchMedia: () => ({ matches: reducedMedia }),
    requestAnimationFrame: () => 1,
    cancelAnimationFrame: () => {},
    setTimeout: (fn, ms) => {
      if (ms === 120) pollCb = fn;
      return 1;
    },
    clearTimeout: () => {},
    crypto: { getRandomValues: (arr) => arr.fill(7) },
    AbortController,
    URL,
    console,
    fetch: async (url, init) => {
      const u = String(url);
      if (u.includes("/api/diagnostics")) {
        diagUrl = u;
        return { ok: true, status: 200, text: async () => "# Diagnostics" };
      }
      if (u.includes("/action")) {
        const parsed = JSON.parse(init.body);
        if (parsed.type === "favorite") {
          currentSnapshot = Object.assign({}, currentSnapshot, { favorite: !currentSnapshot.favorite });
          return { ok: true, status: 200, json: async () => ({ ok: true }) };
        }
        if (parsed.type === "queueSearchResult") {
          return { ok: true, status: 200, json: async () => ({ ok: true, songsAhead: nextSongsAhead }) };
        }
        return { ok: true, status: 200, json: async () => ({ ok: true }) };
      }
      return { ok: true, status: 200, json: async () => currentSnapshot };
    },
  };
  sandbox.window = sandbox;
  sandbox.window.addEventListener = () => {};
  sandbox.window.scrollTo = () => {};

  const flushAsync = async () => {
    for (let i = 0; i < 25; i++) await Promise.resolve();
  };

  vm.runInNewContext(executableRealApi, sandbox, { filename: "phone_remote_fixes.html" });
  await flushAsync();

  // 1) Loading state with empty quality/qualityLabel displays 加载中 instead of 标准
  assert.equal(getById("quality-text").textContent, "加载中");
  getById("quality").click();
  assert.equal(getById("sheet-body").innerHTML.includes('class="sheet-option on"'), false, "Loading quality sheet must not highlight standard");

  // 2) pluginWorkerLimit option "0" shows "自动 · 3 个"
  assert.equal(workerPrefBtn.querySelector(".setting-value").textContent, "自动 · 3 个");

  // 3) Diagnostics GET includes ?cid=
  getById("diag-export").click();
  await flushAsync();
  assert.match(diagUrl, /\/api\/diagnostics\?cid=[A-Za-z0-9_-]+/);

  // 4) Favorite heart animation on user click (false -> true => fav-pop, true -> false => fav-unpop)
  const favBtn = getById("fav");
  assert.equal(favBtn.classList.contains("fav-pop"), false);
  favBtn.click();
  await flushAsync();
  if (pollCb) pollCb();
  await flushAsync();
  assert.equal(favBtn.classList.contains("fav-pop"), true, "Favoriting should trigger fav-pop animation");
  favBtn.dispatch("animationend", { animationName: "favPop" });
  assert.equal(favBtn.classList.contains("fav-pop"), false, "animationend should clean up fav-pop");

  // Unfavorite triggers fav-unpop
  favBtn.click();
  await flushAsync();
  if (pollCb) pollCb();
  await flushAsync();
  assert.equal(favBtn.classList.contains("fav-unpop"), true, "Unfavoriting should trigger fav-unpop animation");
  favBtn.dispatch("animationend", { animationName: "favUnpop" });
  assert.equal(favBtn.classList.contains("fav-unpop"), false);

  // Song switch does NOT trigger fav-pop even when new song has favorite: true
  currentSnapshot = Object.assign({}, currentSnapshot, { songKey: "track-b", favorite: true });
  if (pollCb) pollCb();
  await flushAsync();
  assert.equal(favBtn.classList.contains("fav-pop"), false, "Song switch must not trigger fav-pop");

  // Reduced motion suppresses fav-unpop / fav-pop
  currentSnapshot = Object.assign({}, currentSnapshot, { reduceMotion: true });
  favBtn.click();
  await flushAsync();
  if (pollCb) pollCb();
  await flushAsync();
  assert.equal(favBtn.classList.contains("fav-unpop"), false, "reduceMotion must suppress fav-unpop");
  assert.equal(favBtn.classList.contains("fav-pop"), false, "reduceMotion must suppress fav-pop");

  // 5) Party mode songsAhead contract (-1, 0, >0)
  const partyRow = makeEl("row");
  const partyBtn = makeEl("pbtn");
  partyBtn.textContent = "点歌";
  partyBtn.closest = (sel) => (sel === "[data-party-queue]" ? partyBtn : sel === ".search-hit" ? partyRow : null);
  partyBtn.setAttribute("data-result-key", "k1");
  partyBtn.setAttribute("data-result-generation", "1");
  partyBtn.setAttribute("data-party-queue", "last");
  partyBtn.setAttribute("data-result-title", "晴天");
  partyRow.querySelectorAll = () => [partyBtn];

  nextSongsAhead = -1;
  getById("search-results").dispatch("click", { target: partyBtn });
  await flushAsync();
  assert.equal(getById("toast").textContent, "立即播放：《晴天》");
  assert.equal(partyBtn.textContent, "正在播放 ✓");

  nextSongsAhead = 0;
  getById("search-results").dispatch("click", { target: partyBtn });
  await flushAsync();
  assert.equal(getById("toast").textContent, "下一首播放：《晴天》");
  assert.equal(partyBtn.textContent, "下一首 ✓");

  nextSongsAhead = 2;
  getById("search-results").dispatch("click", { target: partyBtn });
  await flushAsync();
  assert.equal(getById("toast").textContent, "已点歌：《晴天》（前面还有 2 首）");
  assert.equal(partyBtn.textContent, "排第 3 位 ✓");
});
