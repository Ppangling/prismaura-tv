const baseAxios = require('axios');
const moduleLoaders = {
  'crypto-js': () => require('crypto-js'),
  dayjs: () => require('dayjs'),
  'big-integer': () => require('big-integer'),
  qs: () => require('qs'),
  he: () => require('he'),
  cheerio: () => require('cheerio'),
};
const sharedModules = Object.create(null);
/* 二进制响应从桥上下来是 base64 字符串。这里自己解，不去要宿主的 atob：
   WebView 天生有、Node 测试壳没有，靠它等于让运行时依赖一个没人承诺的全局。
   插件代码在 new Function 里跑，看不到这里的函数，所以这也不构成给插件新增 API。 */
const BASE64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
const BASE64_VALUES = (() => {
  const table = new Uint8Array(256);
  for (let index = 0; index < BASE64.length; index++) table[BASE64.charCodeAt(index)] = index;
  return table;
})();
const decodeBase64 = input => {
  const text = String(input == null ? '' : input).replace(/[^A-Za-z0-9+/=]/g, '');
  const out = new Uint8Array((text.length * 3) >> 2);
  let size = 0;
  let buffer = 0;
  let bits = 0;
  for (let index = 0; index < text.length; index++) {
    const code = text.charCodeAt(index);
    if (code === 61) break; /* '='：后面只剩填充 */
    buffer = (buffer << 6) | BASE64_VALUES[code];
    bits += 6;
    if (bits >= 8) { bits -= 8; out[size++] = (buffer >> bits) & 0xff; }
  }
  /* 带填充时 (n*3)>>2 会多出零字节；调用方拿 .buffer 当 ArrayBuffer 用时尾巴会被算进内容。 */
  return size === out.length ? out : out.slice(0, size);
};
let networkId = 0;
const pending = new Map();
let activeCallId = null;
const isErrorLike = value => (
  value instanceof Error ||
  (typeof value === 'object' && value !== null && typeof value.message === 'string')
);
const abortErrorFor = signal => {
  if (signal && isErrorLike(signal.reason)) return signal.reason;
  if (signal && isErrorLike(signal._prismReason)) return signal._prismReason;
  const aborted = new Error('请求已取消');
  aborted.name = 'AbortError';
  return aborted;
};
const abortNative = id => {
  if (typeof PrismBridge !== 'undefined' && typeof PrismBridge.abortRequest === 'function') {
    try { PrismBridge.abortRequest(id); } catch (_) {}
  }
};
const clearPending = () => {
  if (pending.size === 0) return;
  const entries = Array.from(pending.entries());
  pending.clear();
  for (let i = 0; i < entries.length; i++) {
    const id = entries[i][0];
    const entry = entries[i][1];
    if (entry.cleanup) entry.cleanup();
    abortNative(id);
  }
};
const bindSignal = (id, signal, reject) => {
  if (!signal || typeof signal.addEventListener !== 'function') return null;
  const onAbort = () => {
    const entry = pending.get(id);
    if (!entry) return;
    pending.delete(id);
    if (entry.cleanup) entry.cleanup();
    abortNative(id);
    reject(abortErrorFor(signal));
  };
  signal.addEventListener('abort', onAbort, { once: true });
  return () => {
    if (typeof signal.removeEventListener === 'function') signal.removeEventListener('abort', onAbort);
  };
};
const prismAxiosAdapter = config => new Promise((resolve, reject) => {
  const signal = config && config.signal;
  if (signal && signal.aborted) { reject(abortErrorFor(signal)); return; }
  const cancelToken = config && config.cancelToken;
  if (cancelToken && cancelToken.reason) { reject(cancelToken.reason); return; }
  const id = String(++networkId);
  const cleanupSignal = bindSignal(id, signal, reject);
  let onCancelToken = null;
  if (cancelToken && typeof cancelToken.subscribe === 'function') {
    onCancelToken = reason => {
      const entry = pending.get(id);
      if (!entry) return;
      pending.delete(id);
      if (entry.cleanup) entry.cleanup();
      abortNative(id);
      reject(reason || abortErrorFor(null));
    };
    cancelToken.subscribe(onCancelToken);
  }
  const cleanup = () => {
    if (cleanupSignal) cleanupSignal();
    if (onCancelToken && cancelToken && typeof cancelToken.unsubscribe === 'function') {
      cancelToken.unsubscribe(onCancelToken);
    }
  };
  const timeout = config.timeout > 0
    ? config.timeout
    : (signal && signal._prismTimeoutMs > 0
      ? Math.min(Math.max(1000, Math.round(signal._prismTimeoutMs)), 30000)
      : 15000);
  pending.set(id, { resolve, reject, config, cleanup });
  try {
    const url = baseAxios.getUri(config);
    const followRedirects = config.maxRedirects == null || Number.isNaN(Number(config.maxRedirects)) || Number(config.maxRedirects) > 0;
    PrismBridge.request(id, JSON.stringify({url, method: config.method || 'get',
      headers: config.headers || {}, body: config.data == null ? null : config.data,
      timeout, responseType: config.responseType || '', followRedirects}));
  } catch (e) { pending.delete(id); cleanup(); reject(e); }
});
baseAxios.defaults.adapter = prismAxiosAdapter;
const createPluginAxios = () => {
  const instance = baseAxios.create({ adapter: prismAxiosAdapter });
  instance.create = cfg => baseAxios.create(Object.assign({ adapter: prismAxiosAdapter }, cfg || {}));
  instance.CancelToken = baseAxios.CancelToken;
  instance.Cancel = baseAxios.Cancel;
  instance.isCancel = baseAxios.isCancel;
  instance.all = baseAxios.all;
  instance.spread = baseAxios.spread;
  instance.isAxiosError = baseAxios.isAxiosError;
  if (baseAxios.AxiosError) instance.AxiosError = baseAxios.AxiosError;
  if (baseAxios.CanceledError) instance.CanceledError = baseAxios.CanceledError;
  return instance;
};
const cookieCall = (action, data = {}) => Promise.resolve().then(() => {
  const response = JSON.parse(PrismBridge.cookies(action, JSON.stringify(data)));
  if (!response.ok) throw new Error(response.error || 'Cookie 操作失败');
  return response.value;
});
const cookieManager = {
  get: url => cookieCall('get', {url}),
  set: (url, cookie) => cookieCall('set', {url, cookie}),
  setFromResponse: (url, value) => cookieCall('setFromResponse', {url, value}),
  clearAll: () => cookieCall('clearAll'),
  flush: () => Promise.resolve(true),
};
cookieManager.default = cookieManager;
sharedModules['@react-native-cookies/cookies'] = cookieManager;
/* Plugins written against the standard fetch need it, but the WebView's own fetch would bypass
   PrismBridge: no plugin cookies, and cross-origin rules against a file:// page. Route the
   plugin-visible fetch through the same bridge axios uses so both share one code path. */
const headerMap = raw => {
  const out = {};
  if (!raw) return out;
  if (typeof raw.forEach === 'function' && !Array.isArray(raw)) { raw.forEach((value, key) => { out[key] = value; }); return out; }
  if (Array.isArray(raw)) { raw.forEach(pair => { if (pair && pair.length === 2) out[pair[0]] = pair[1]; }); return out; }
  Object.keys(raw).forEach(key => { out[key] = raw[key]; });
  return out;
};
const prismResponse = payload => {
  const raw = payload.headers || {};
  const lower = {};
  Object.keys(raw).forEach(key => {
    const value = raw[key];
    lower[key.toLowerCase()] = Array.isArray(value) ? value.join(', ') : String(value);
  });
  let body = payload.body;
  if (payload.binary) body = decodeBase64(body);
  const asText = () => typeof body === 'string' ? body : new TextDecoder().decode(body);
  const getSetCookie = () => {
    const scKey = Object.keys(raw).find(key => key.toLowerCase() === 'set-cookie');
    if (!scKey) return [];
    const val = raw[scKey];
    return Array.isArray(val) ? val.map(v => String(v)) : [String(val)];
  };
  const headerPairs = () => {
    const pairs = [];
    Object.keys(lower).sort().forEach(key => {
      if (key === 'set-cookie') {
        const cookies = getSetCookie();
        if (cookies.length) {
          cookies.forEach(cookie => { pairs.push(['set-cookie', cookie]); });
          return;
        }
      }
      pairs.push([key, lower[key]]);
    });
    return pairs;
  };
  const headers = {
    get: name => { const key = String(name).toLowerCase(); return key in lower ? lower[key] : null; },
    has: name => String(name).toLowerCase() in lower,
    forEach: (fn, thisArg) => headerPairs().forEach(pair => fn.call(thisArg, pair[1], pair[0], headers)),
    keys: () => headerPairs().map(pair => pair[0])[Symbol.iterator](),
    values: () => headerPairs().map(pair => pair[1])[Symbol.iterator](),
    entries: () => headerPairs()[Symbol.iterator](),
    getSetCookie,
  };
  if (typeof Symbol === 'function' && Symbol.iterator) headers[Symbol.iterator] = headers.entries;
  const response = {
    ok: payload.status >= 200 && payload.status < 300,
    status: payload.status,
    statusText: payload.statusText || '',
    url: payload.url || '',
    headers,
    text: () => Promise.resolve(asText()),
    json: () => Promise.resolve().then(() => JSON.parse(asText())),
    arrayBuffer: () => Promise.resolve().then(() => typeof body === 'string' ? new TextEncoder().encode(body).buffer : body.slice().buffer),
  };
  response.clone = () => prismResponse(payload);
  return response;
};
/* 老版本电视 WebView（Chrome 66–102）缺少 AbortSignal.timeout / AbortSignal.abort
   （极旧环境可能连 AbortController 也没有）。这里仅在缺失时做标准形状兜底。 */
const installAbortPolyfill = target => {
  if (!target) return;
  if (typeof target.AbortController !== 'function') {
    function PrismAbortSignal() {
      this.aborted = false;
      this.reason = undefined;
      this._listeners = [];
    }
    PrismAbortSignal.prototype.addEventListener = function (type, fn) {
      if (type === 'abort' && typeof fn === 'function') this._listeners.push(fn);
    };
    PrismAbortSignal.prototype.removeEventListener = function (type, fn) {
      if (type !== 'abort') return;
      const i = this._listeners.indexOf(fn);
      if (i >= 0) this._listeners.splice(i, 1);
    };
    PrismAbortSignal.prototype.throwIfAborted = function () {
      if (this.aborted) throw this.reason;
    };
    function PrismAbortController() {
      this.signal = new PrismAbortSignal();
    }
    PrismAbortController.prototype.abort = function (reason) {
      if (this.signal.aborted) return;
      this.signal.aborted = true;
      const err = reason !== undefined ? reason : Object.assign(new Error('请求已取消'), { name: 'AbortError' });
      this.signal.reason = err;
      const listeners = this.signal._listeners.slice();
      this.signal._listeners.length = 0;
      listeners.forEach(fn => { try { fn({ type: 'abort', target: this.signal }); } catch (_) {} });
      if (typeof this.signal.onabort === 'function') {
        try { this.signal.onabort({ type: 'abort', target: this.signal }); } catch (_) {}
      }
    };
    target.AbortSignal = target.AbortSignal || PrismAbortSignal;
    target.AbortController = PrismAbortController;
  }
  if (target.AbortSignal && typeof target.AbortSignal.abort !== 'function') {
    target.AbortSignal.abort = function (reason) {
      const controller = new target.AbortController();
      controller.abort(reason);
      return controller.signal;
    };
  }
  if (target.AbortSignal && typeof target.AbortSignal.timeout !== 'function') {
    const scheduleTimeout = typeof target.setTimeout === 'function' ? target.setTimeout.bind(target) : setTimeout;
    target.AbortSignal.timeout = function (ms) {
      const delay = Math.max(0, Number(ms) || 0);
      const controller = new target.AbortController();
      const signal = controller.signal;
      signal._prismTimeoutMs = delay;
      const timer = scheduleTimeout(() => {
        const err = new Error('请求超时');
        err.name = 'TimeoutError';
        signal._prismReason = err;
        controller.abort(err);
      }, delay);
      if (timer && typeof timer.unref === 'function') timer.unref();
      return signal;
    };
  }
};
installAbortPolyfill(window);
function prismFetch(input, init) {
  const options = init || {};
  const signal = options.signal || (input && typeof input === 'object' ? input.signal : null);
  if (signal && signal.aborted) {
    return Promise.reject(abortErrorFor(signal));
  }
  const request = typeof input === 'string' ? {url: input} : (input && typeof input === 'object' ? input : {url: String(input)});
  const url = request.url || String(input);
  const method = String(options.method || request.method || 'GET').toUpperCase();
  const headers = Object.assign({}, headerMap(request.headers), headerMap(options.headers));
  const payload = options.body !== undefined ? options.body : request.body;
  const body = payload == null ? null : (typeof payload === 'string' ? payload : String(payload));
  const redirect = String(options.redirect || request.redirect || 'follow').toLowerCase();
  const followRedirects = redirect !== 'manual' && redirect !== 'error';
  const timeout = signal && signal._prismTimeoutMs > 0
    ? Math.min(Math.max(1000, Math.round(signal._prismTimeoutMs)), 30000)
    : 20000;
  const id = String(++networkId);
  return new Promise((resolve, reject) => {
    const cleanup = bindSignal(id, signal, reject);
    pending.set(id, {resolve, reject, fetch: true, url, method, redirect, cleanup});
    try { PrismBridge.request(id, JSON.stringify({url, method, headers, body, timeout, responseType: 'arraybuffer', followRedirects})); }
    catch (e) { pending.delete(id); if (cleanup) cleanup(); reject(e); }
  });
}
window.fetch = prismFetch;
/* MusicFree 1.0.0 将歌单相关方法由 sheet 命名迁移为 playlist 命名；双端同时导出时按新标准优先。 */
const PLAYLIST_METHOD_PAIRS = [
  ['getPlaylistInfo', 'getMusicSheetInfo'],
  ['importPlaylist', 'importMusicSheet'],
  ['getRecommendPlaylistTags', 'getRecommendSheetTags'],
  ['getRecommendPlaylistsByTag', 'getRecommendSheetsByTag'],
];
const METHOD_ALIASES = PLAYLIST_METHOD_PAIRS.reduce((map, pair) => {
  map[pair[0]] = pair;
  map[pair[1]] = pair;
  return map;
}, {});
const PLAYLIST_NEW_METHODS = PLAYLIST_METHOD_PAIRS.map(pair => pair[0]);
const resolveMethodName = (target, method) => {
  const pair = Object.prototype.hasOwnProperty.call(METHOD_ALIASES, method) ? METHOD_ALIASES[method] : null;
  if (pair) {
    if (typeof target[pair[0]] === 'function') return pair[0];
    if (typeof target[pair[1]] === 'function') return pair[1];
    return null;
  }
  return typeof target[method] === 'function' ? method : null;
};
const resolveSearchWireType = (target, type) => {
  if (type !== 'sheet' && type !== 'playlist') return type;
  if (Array.isArray(target.supportedSearchType)) {
    const hasSheet = target.supportedSearchType.includes('sheet');
    const hasPlaylist = target.supportedSearchType.includes('playlist');
    if (hasPlaylist && !hasSheet) return 'playlist';
    if (hasSheet) return 'sheet';
    return type;
  }
  return PLAYLIST_NEW_METHODS.some(name => typeof target[name] === 'function') ? 'playlist' : 'sheet';
};
const DEFAULT_SLOT = '__default__';
const DEFAULT_MAX_SLOTS = 10;
const slots = new Map();
let slotUseTick = 0;

const destroyFrame = frame => {
  if (!frame) return;
  try {
    if (frame.contentWindow && typeof frame.contentWindow.stop === 'function') {
      frame.contentWindow.stop();
    }
  } catch (_) {}
  try {
    if (frame.parentNode) frame.parentNode.removeChild(frame);
  } catch (_) {}
};

const evictSlotKey = key => {
  const existing = slots.get(key);
  if (!existing) return false;
  slots.delete(key);
  destroyFrame(existing.frame);
  return true;
};

const evictByPrefix = prefix => {
  if (!prefix) return 0;
  const targetPrefix = String(prefix);
  const toDelete = [];
  slots.forEach((entry, key) => {
    if (key === targetPrefix || key.indexOf(targetPrefix + ':') === 0) {
      toDelete.push(key);
    }
  });
  for (let i = 0; i < toDelete.length; i++) evictSlotKey(toDelete[i]);
  return toDelete.length;
};

/* Segmented LRU: keep frequently used mainstream plugins (hits >= 2, up to maxSlots - 2)
   resident even when a 50+ plugin sweep cycles single-use tail plugins through the pool. */
const evictForCapacity = maxSlots => {
  const cap = Math.max(1, Number(maxSlots) || DEFAULT_MAX_SLOTS);
  while (slots.size >= cap) {
    let warmCount = 0;
    slots.forEach(entry => {
      if (entry.key !== DEFAULT_SLOT && entry.hits >= 2) warmCount++;
    });
    const maxProtectedWarm = Math.max(1, cap - 2);
    const preferColdVictim = warmCount < maxProtectedWarm;
    let victimKey = null;
    let victimTick = Infinity;
    if (preferColdVictim) {
      slots.forEach((entry, key) => {
        if (entry.hits < 2 && entry.lastUsed < victimTick) {
          victimTick = entry.lastUsed;
          victimKey = key;
        }
      });
    }
    if (victimKey === null) {
      slots.forEach((entry, key) => {
        if (entry.lastUsed < victimTick) {
          victimTick = entry.lastUsed;
          victimKey = key;
        }
      });
    }
    if (victimKey === null) break;
    evictSlotKey(victimKey);
  }
};

const createExecutionRealm = useChildFrame => {
  if (
    useChildFrame &&
    typeof document !== 'undefined' &&
    document &&
    document.body &&
    typeof document.createElement === 'function'
  ) {
    const frame = document.createElement('iframe');
    frame.style.display = 'none';
    document.body.appendChild(frame);
    const realm = frame.contentWindow;
    if (realm) {
      installAbortPolyfill(realm);
      realm.fetch = prismFetch;
      realm.global = realm;
      realm.globalThis = realm;
      try { Object.defineProperty(realm, 'frameElement', { get: () => null, configurable: false }); } catch (_) {}
      return { realm, frame };
    }
    destroyFrame(frame);
  }
  return { realm: window, frame: null };
};

const hostCapabilities = Object.freeze({ structuredLyric: true });

const buildMetadataJson = plugin => {
  // Optional declarations can turn an empty/unsupported implementation off, never invent one.
  const capability = (names, methods) => {
    const methodList = Array.isArray(methods) ? methods : [methods];
    const nameList = Array.isArray(names) ? names : [names];
    return methodList.some(method => typeof plugin[method] === 'function')
      && !(plugin.capabilities && nameList.some(name => plugin.capabilities[name] === false));
  };
  return JSON.stringify({metadataSchema: 2, platform: plugin.platform, author: plugin.author || '', version: plugin.version || '', description: plugin.description || '',
    userVariables: Array.isArray(plugin.userVariables) ? plugin.userVariables.filter(field => field && typeof field.key === 'string' && field.key).map(field => Object.assign({}, field, {name: field.name || field.title || field.key})) : [],
    srcUrl: typeof plugin.srcUrl === 'string' ? plugin.srcUrl : '',
    capabilities: Object.keys(plugin.capabilities || {}).reduce((disabled, key) => {
      if (plugin.capabilities[key] === false) disabled[key] = false;
      return disabled;
    }, {}),
    supportedQualities: Array.isArray(plugin.supportedQualities) ? plugin.supportedQualities : [],
    supportedVideoQualities: Array.isArray(plugin.supportedVideoQualities) ? plugin.supportedVideoQualities : [],
    mvSource: capability('mvSource', 'getMvSource'),
    supportedSearchType: Array.isArray(plugin.supportedSearchType) ? plugin.supportedSearchType : undefined,
    recommendTags: capability(['recommendTags', 'recommendPlaylistTags'], ['getRecommendPlaylistTags', 'getRecommendSheetTags']),
    recommendSheets: capability(['recommendSheets', 'recommendPlaylists'], ['getRecommendPlaylistsByTag', 'getRecommendSheetsByTag']),
    sheetInfo: capability(['sheetInfo', 'playlistInfo'], ['getPlaylistInfo', 'getMusicSheetInfo']),
    albumInfo: capability('albumInfo', 'getAlbumInfo'),
    artistWorks: capability('artistWorks', 'getArtistWorks'), topLists: capability('topLists', 'getTopLists'), topDetail: capability('topDetail', 'getTopListDetail'),
    search: typeof plugin.search === 'function', media: typeof plugin.getMediaSource === 'function',
    lyric: capability('lyric', 'getLyric'),
    importSheet: typeof plugin.importPlaylist === 'function' || typeof plugin.importMusicSheet === 'function',
    importItem: typeof plugin.importMusicItem === 'function',
    /* 标准 hints：{ importPlaylist: [...], importMusicItem: [...] }（兼容旧键 importMusicSheet），只留字符串。 */
    hints: plugin.hints && typeof plugin.hints === 'object' ? Object.keys(plugin.hints).reduce((kept, key) => {
      const value = plugin.hints[key];
      if (Array.isArray(value)) {
        const lines = value.filter(item => typeof item === 'string' && item.trim());
        if (lines.length) kept[key] = lines;
      }
      return kept;
    }, {}) : undefined,
    hotSearch: capability('hotSearch', 'getHotSearch'),
    /* Prism 扩展（仅用于展示）：账号状态与资料概览，宿主绝不据此限制播放或音质。 */
    accountInfo: capability('accountInfo', 'getAccountInfo'),
    /* Prism 扩展（只读账号内容）：账号歌单、每日推荐与私人雷达；未登录由插件抛错直出，不依赖 accountInfo 门禁。 */
    userPlaylists: capability('userPlaylists', 'getUserPlaylists'),
    dailyRecommend: capability('dailyRecommend', 'getDailyRecommendations'),
    personalRadar: capability('personalRadar', 'getPersonalRadar'),
    /* Prism 扩展（非 MusicFree 标准）：扫码登录。两个方法齐全，电视端才显示「扫码登录」；
       缺少时配置页照常提供 Cookie 手填与扫码输入。
       loginMethods 是同一个登录入口里的几种出码方式（例如 QQ 扫码/微信扫码、桌面端码/网页端码），
       二维码弹窗会把它们画成一行动作按钮，按下即以该 key 重新调用 getLoginSession(key)；
       没有声明的插件界面保持只有一张码，标准 MusicFree 插件不会看到这个字段。 */
    loginQr: capability('loginQr', 'getLoginSession') && capability('loginQr', 'pollLoginStatus'),
    loginMethods: Array.isArray(plugin.loginMethods) ? plugin.loginMethods.filter(function (item) {
      return item && typeof item.key === 'string' && item.key && typeof item.name === 'string' && item.name;
    }) : []});
};

window.PrismEngine = {
  load(source, variables, appVersion, contextKey, maxSlots, transient) {
    activeCallId = null;
    clearPending();
    const hasSlotKey = typeof contextKey === 'string' && contextKey.length > 0;
    const isTransient = Boolean(transient);
    const slotKey = hasSlotKey ? contextKey : DEFAULT_SLOT;
    if (hasSlotKey) {
      const colonIdx = contextKey.indexOf(':');
      const pluginPrefix = colonIdx > 0 ? contextKey.slice(0, colonIdx) : contextKey;
      evictByPrefix(pluginPrefix);
      if (!isTransient) evictForCapacity(maxSlots);
    } else {
      evictSlotKey(DEFAULT_SLOT);
    }
    const useChildFrame = hasSlotKey || isTransient;
    const { realm, frame } = createExecutionRealm(useChildFrame);
    try {
      const module = { exports: {} };
      const varsSnapshot = variables || {};
      const env = {
        getUserVariables: () => varsSnapshot,
        get userVariables() { return varsSnapshot; },
        appVersion: appVersion || '',
        os: 'android',
        lang: 'zh-CN',
      };
      /* 对齐 MusicFree 1.0.1：严格模式插件若写 `env.capabilities = env.capabilities || {}` 防御初始化，
         无 setter 的不可写属性会抛 TypeError 导致插件加载失败；空 setter 静默忽略赋值，读取恒为冻结真值。 */
      Object.defineProperty(env, 'capabilities', {
        get: () => hostCapabilities,
        set: () => undefined,
        enumerable: true,
        configurable: false,
      });
      /* MusicFree 第八形参 process；部分打包/混淆后的插件也会从 global.env / window.env 读取用户变量。 */
      const processShim = { platform: 'android', version: env.appVersion, env };
      realm.global = realm;
      realm.env = env;
      realm.process = processShim;
      if (realm !== window) {
        window.global = window;
        window.env = env;
        window.process = processShim;
      }
      const pluginAxios = createPluginAxios();
      const requireModule = name => {
        if (name === 'axios') return pluginAxios;
        if (Object.prototype.hasOwnProperty.call(sharedModules, name)) return sharedModules[name];
        if (Object.prototype.hasOwnProperty.call(moduleLoaders, name)) {
          const loadedMod = moduleLoaders[name]();
          sharedModules[name] = loadedMod;
          return loadedMod;
        }
        throw new Error('不支持的模块: ' + name);
      };
      const Compiler = realm.Function || Function;
      new Compiler('require', '__musicfree_require', 'module', 'exports', 'console', 'env', 'URL', 'process', source)(
        requireModule, requireModule, module, module.exports, realm.console || window.console, env, realm.URL || window.URL, processShim);
      const loaded = module.exports.default || module.exports;
      if (!loaded || typeof loaded !== 'object' || typeof loaded.platform !== 'string' || !loaded.platform.trim()) throw new Error('插件缺少 platform 名称');
      const metadataJson = buildMetadataJson(loaded);
      if (isTransient) {
        destroyFrame(frame);
      } else {
        slots.set(slotKey, {
          key: slotKey,
          plugin: loaded,
          env,
          processShim,
          frame,
          hits: 1,
          lastUsed: ++slotUseTick,
        });
      }
      return metadataJson;
    } catch (err) {
      destroyFrame(frame);
      throw err;
    }
  },
  evict(prefixOrKey) {
    return evictByPrefix(prefixOrKey);
  },
  has(contextKey) {
    const slotKey = (typeof contextKey === 'string' && contextKey.length > 0) ? contextKey : DEFAULT_SLOT;
    return slots.has(slotKey);
  },
  invoke(id, method, args, contextKey) {
    clearPending();
    activeCallId = id;
    const slotKey = (typeof contextKey === 'string' && contextKey.length > 0) ? contextKey : DEFAULT_SLOT;
    Promise.resolve().then(() => {
      const entry = slots.get(slotKey);
      if (!entry || !entry.plugin) {
        const err = new Error('插件尚未加载');
        err._prismNeedReload = true;
        throw err;
      }
      entry.hits += 1;
      entry.lastUsed = ++slotUseTick;
      window.env = entry.env;
      window.process = entry.processShim;
      const plugin = entry.plugin;
      if (method === 'getMediaSource' && typeof plugin[method] !== 'function') return args[0] && args[0].url ? {url: args[0].url} : null;
      if (method === 'getLyric' && typeof plugin[method] !== 'function' && args[0] && args[0].lrc) {
        return prismFetch(args[0].lrc).then(response => {
          if (!response.ok) throw new Error('歌词请求失败: HTTP ' + response.status);
          return response.text();
        }).then(rawLrc => ({rawLrc}));
      }
      const resolved = resolveMethodName(plugin, method);
      if (!resolved) throw new Error('插件不支持 ' + method);
      const callArgs = Array.isArray(args) ? args.slice() : [];
      if (method === 'search' && callArgs.length > 2) {
        callArgs[2] = resolveSearchWireType(plugin, callArgs[2]);
      } else if (method === 'getHotSearch' && callArgs.length > 0) {
        callArgs[0] = resolveSearchWireType(plugin, callArgs[0]);
      }
      return plugin[resolved](...callArgs);
    }).then(
      value => {
        if (activeCallId === id) {
          activeCallId = null;
          clearPending();
        }
        PrismBridge.result(id, JSON.stringify({ok:true, value: value === undefined ? null : value}));
      },
      error => {
        if (activeCallId === id) {
          activeCallId = null;
          clearPending();
        }
        const payload = {ok:false, error: String(error && error.message || error)};
        if (error && error._prismNeedReload) payload.__needReload = true;
        PrismBridge.result(id, JSON.stringify(payload));
      }
    );
  },
  networkComplete(id, payload) {
    const p = pending.get(id); if (!p) return;
    pending.delete(id);
    if (p.cleanup) p.cleanup();
    if (!payload.ok) { p.reject(new Error(payload.error || '网络请求失败')); return; }
    if (p.fetch) {
      if (p.redirect === 'error' && payload.status >= 300 && payload.status < 400) {
        p.reject(new TypeError('Failed to fetch: redirect disallowed'));
        return;
      }
      p.resolve(prismResponse(payload));
      return;
    }
    let body = payload.body;
    if (payload.binary) body = decodeBase64(body).buffer;
    /* responseUrl 是 Node axios 的字段（response.request.res.responseUrl）：真实浏览器/Node 里
       重定向后的地址就在这里，插件靠它把手机分享的短链还原成歌单链接。桥接层没给就留空。 */
    const response = {
      data: body, status: payload.status, statusText: payload.statusText, headers: payload.headers,
      config: p.config, request: { res: { responseUrl: payload.url || '' } },
    };
    if (p.config.validateStatus && !p.config.validateStatus(payload.status)) {
      const error = new Error('Request failed with status code ' + payload.status); error.response = response; p.reject(error);
    } else p.resolve(response);
  }
};
Object.freeze(window.PrismEngine);
try {
  Object.defineProperty(window, 'PrismEngine', {
    value: window.PrismEngine,
    writable: false,
    configurable: false,
  });
} catch (_) {}
