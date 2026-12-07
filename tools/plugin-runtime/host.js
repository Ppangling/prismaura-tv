/* Trusted host coordinator running inside https://prism.invalid/plugin-host.html.
   Never executes untrusted plugin code directly: every plugin runs in an isolated
   opaque-origin <iframe sandbox="allow-scripts"> communicated over a private
   MessageChannel and gated by a host-only activeCall state machine + bridgeSecret. */
(() => {
  'use strict';

  const SLOT_HOST_URL = 'https://prism.invalid/plugin-slot.html';
  const DEFAULT_MAX_SLOTS = 8;
  const SLOT_BOOT_TIMEOUT_MS = 8000;

  let bridgeSecret = null;
  let slotSeq = 0;
  let slotUseTick = 0;
  let networkId = 0;

  /* Map<slotKey, { slotKey, slotId, frame, port, hits, lastUsed, destroyed }> */
  const slots = new Map();
  /* Map<frame, { slotId, frame, resolve, reject, timer, port }> */
  const bootingFrames = new Map();
  /* Pre-warmed blank opaque-origin iframe ready for the next cold load. */
  let standby = null;
  /* Strict Active-Call Gate: only the exact slotId + callId of the active call may reach native bridge. */
  let activeCall = null;
  /* Map<hostNetId, { slotId, slotNetId, callId, port }> */
  const pendingNet = new Map();

  const hasOwn = Object.prototype.hasOwnProperty;

  const isPlainBridge = () => typeof PrismBridge !== 'undefined' && PrismBridge !== null;

  const sendResult = (callId, fields) => {
    if (!isPlainBridge() || typeof PrismBridge.result !== 'function') return;
    if (fields && fields.ok && typeof fields.valueJson === 'string') {
      const wireJson = '{"__hostToken":' + JSON.stringify(bridgeSecret) + ',"ok":true,"value":' + fields.valueJson + '}';
      PrismBridge.result(callId, wireJson);
      return;
    }
    const payload = { ok: Boolean(fields && fields.ok) };
    if (fields) {
      if (hasOwn.call(fields, 'value')) payload.value = fields.value;
      if (hasOwn.call(fields, 'error')) payload.error = String(fields.error);
      if (fields.__needReload) payload.__needReload = true;
      if (fields.__loadFailed) payload.__loadFailed = true;
    }
    const coreJson = JSON.stringify(payload);
    const wireJson = '{"__hostToken":' + JSON.stringify(bridgeSecret) + ',' + coreJson.slice(1);
    PrismBridge.result(callId, wireJson);
  };

  const sendRequest = (hostNetId, spec) => {
    if (!isPlainBridge() || typeof PrismBridge.request !== 'function') {
      throw new Error('PrismBridge.request 不可用');
    }
    const clean = {
      url: spec && spec.url != null ? String(spec.url) : '',
      method: spec && spec.method != null ? String(spec.method) : 'get',
      headers: spec && spec.headers && typeof spec.headers === 'object' ? spec.headers : {},
      body: spec && spec.body != null ? spec.body : null,
      timeout: spec && typeof spec.timeout === 'number' ? spec.timeout : 15000,
      responseType: spec && spec.responseType != null ? String(spec.responseType) : '',
      followRedirects: spec ? spec.followRedirects !== false : true,
      __hostToken: bridgeSecret,
    };
    PrismBridge.request(hostNetId, JSON.stringify(clean));
  };

  const sendAbort = hostNetId => {
    if (!isPlainBridge() || typeof PrismBridge.abortRequest !== 'function') return;
    try {
      PrismBridge.abortRequest(String(bridgeSecret || '') + ':' + String(hostNetId));
    } catch (_) {}
  };

  const sendCookies = (action, data) => {
    if (!isPlainBridge() || typeof PrismBridge.cookies !== 'function') {
      return JSON.stringify({ ok: false, error: 'PrismBridge.cookies 不可用' });
    }
    const cleanData = Object.assign({}, data && typeof data === 'object' ? data : {}, {
      __hostToken: bridgeSecret,
    });
    return PrismBridge.cookies(String(action || ''), JSON.stringify(cleanData));
  };

  const clearPendingNet = () => {
    if (pendingNet.size === 0) return;
    const keys = Array.from(pendingNet.keys());
    pendingNet.clear();
    for (let i = 0; i < keys.length; i++) {
      sendAbort(keys[i]);
    }
  };

  const destroySlot = slot => {
    if (!slot || slot.destroyed) return;
    slot.destroyed = true;
    try {
      if (slot.port) {
        slot.port.onmessage = null;
        if (typeof slot.port.close === 'function') slot.port.close();
      }
    } catch (_) {}
    slot.port = null;
    try {
      if (slot.frame) {
        if ('src' in slot.frame) slot.frame.src = 'about:blank';
        if (slot.frame.parentNode) slot.frame.parentNode.removeChild(slot.frame);
      }
    } catch (_) {}
    slot.frame = null;
  };

  const evictSlotKey = key => {
    const existing = slots.get(key);
    if (!existing) return false;
    slots.delete(key);
    destroySlot(existing);
    return true;
  };

  const evictByPrefix = (prefix, keepKey) => {
    if (!prefix) return 0;
    const targetPrefix = String(prefix);
    const keep = typeof keepKey === 'string' && keepKey.length > 0 ? keepKey : null;
    const toDelete = [];
    slots.forEach((_, key) => {
      if ((key === targetPrefix || key.indexOf(targetPrefix + ':') === 0) && key !== keep) {
        toDelete.push(key);
      }
    });
    for (let i = 0; i < toDelete.length; i++) {
      evictSlotKey(toDelete[i]);
    }
    return toDelete.length;
  };

  const evictForCapacity = (maxSlots, explicitEvictKey) => {
    if (typeof explicitEvictKey === 'string' && explicitEvictKey.length > 0) {
      evictSlotKey(explicitEvictKey);
    }
    const cap = Math.max(1, Number(maxSlots) || DEFAULT_MAX_SLOTS);
    while (slots.size >= cap) {
      let warmCount = 0;
      slots.forEach(entry => {
        if (entry.hits >= 2) warmCount++;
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

  const onSlotMessage = (slot, rawMsg) => {
    if (!slot || slot.destroyed || !rawMsg || typeof rawMsg !== 'object') return;
    const type = rawMsg.type;

    if (type === 'net:request') {
      const slotNetId = String(rawMsg.slotNetId || '');
      if (!activeCall || activeCall.slotId !== slot.slotId || activeCall.callId !== rawMsg.callId || !activeCall.allowNetwork) {
        const deniedMsg = activeCall && activeCall.callId === rawMsg.callId && !activeCall.allowNetwork
          ? '插件预检阶段禁止发起网络请求'
          : '插件调用已结束';
        try {
          slot.port.postMessage({
            type: 'net:complete',
            slotNetId,
            payload: { ok: false, error: deniedMsg },
          });
        } catch (_) {}
        return;
      }
      let spec;
      try {
        spec = typeof rawMsg.specJson === 'string' ? JSON.parse(rawMsg.specJson) : rawMsg.spec;
      } catch (e) {
        try {
          slot.port.postMessage({
            type: 'net:complete',
            slotNetId,
            payload: { ok: false, error: String((e && e.message) || e || '请求参数解析失败') },
          });
        } catch (_) {}
        return;
      }
      const hostNetId = String(++networkId);
      pendingNet.set(hostNetId, {
        slotId: slot.slotId,
        slotNetId,
        callId: activeCall.callId,
        port: slot.port,
      });
      try {
        sendRequest(hostNetId, spec);
      } catch (e) {
        pendingNet.delete(hostNetId);
        try {
          slot.port.postMessage({
            type: 'net:complete',
            slotNetId,
            payload: { ok: false, error: String(e && e.message || e) },
          });
        } catch (_) {}
      }
      return;
    }

    if (type === 'net:abort') {
      const slotNetId = String(rawMsg.slotNetId || '');
      if (!activeCall || activeCall.slotId !== slot.slotId || activeCall.callId !== rawMsg.callId) return;
      let targetHostNetId = null;
      pendingNet.forEach((entry, hId) => {
        if (targetHostNetId === null && entry.slotId === slot.slotId && entry.slotNetId === slotNetId && entry.callId === rawMsg.callId) {
          targetHostNetId = hId;
        }
      });
      if (targetHostNetId !== null) {
        pendingNet.delete(targetHostNetId);
        sendAbort(targetHostNetId);
      }
      return;
    }

    if (type === 'cookies') {
      const reqId = String(rawMsg.reqId || '');
      if (!activeCall || activeCall.slotId !== slot.slotId || activeCall.callId !== rawMsg.callId || !activeCall.allowCookies) {
        try {
          slot.port.postMessage({
            type: 'cookies:complete',
            reqId,
            response: { ok: false, error: '插件调用已结束' },
          });
        } catch (_) {}
        return;
      }
      let data;
      try {
        data = typeof rawMsg.dataJson === 'string' ? JSON.parse(rawMsg.dataJson) : rawMsg.data;
      } catch (e) {
        try {
          slot.port.postMessage({
            type: 'cookies:complete',
            reqId,
            response: { ok: false, error: String((e && e.message) || e || 'Cookie 参数解析失败') },
          });
        } catch (_) {}
        return;
      }
      let response;
      try {
        response = JSON.parse(sendCookies(rawMsg.action, data));
      } catch (e) {
        response = { ok: false, error: String(e && e.message || e || 'Cookie 操作失败') };
      }
      try {
        slot.port.postMessage({ type: 'cookies:complete', reqId, response });
      } catch (_) {}
      return;
    }

    if (type === 'describe:done') {
      if (!activeCall || activeCall.slotId !== slot.slotId || activeCall.callId !== rawMsg.callId || !activeCall.isDescribe) return;
      const callId = activeCall.callId;
      activeCall = null;
      clearPendingNet();
      destroySlot(slot);
      ensureStandbySlot();
      if (rawMsg.ok) {
        try {
          const parsedMeta = typeof rawMsg.metadataJson === 'string' ? JSON.parse(rawMsg.metadataJson) : rawMsg.metadataJson;
          sendResult(callId, { ok: true, value: parsedMeta });
        } catch (e) {
          sendResult(callId, { ok: false, error: String(e && e.message || e), __loadFailed: true });
        }
      } else {
        sendResult(callId, { ok: false, error: String(rawMsg.error || '插件预检失败'), __loadFailed: true });
      }
      return;
    }

    if (type === 'call:done') {
      if (!activeCall || activeCall.slotId !== slot.slotId || activeCall.callId !== rawMsg.callId || activeCall.isDescribe) return;
      const callInfo = activeCall;
      activeCall = null;
      clearPendingNet();
      if (rawMsg.__loadFailed) {
        destroySlot(slot);
        ensureStandbySlot();
        sendResult(callInfo.callId, { ok: false, error: String(rawMsg.error || '插件加载失败'), __loadFailed: true });
        return;
      }
      if (callInfo.transient) {
        destroySlot(slot);
        ensureStandbySlot();
      } else if (callInfo.isLoad && callInfo.slotKey) {
        slot.slotKey = callInfo.slotKey;
        slot.hits = 1;
        slot.lastUsed = ++slotUseTick;
        slots.set(callInfo.slotKey, slot);
        ensureStandbySlot();
      }
      if (rawMsg.ok) {
        if (typeof rawMsg.valueJson === 'string') {
          sendResult(callInfo.callId, { ok: true, valueJson: rawMsg.valueJson });
        } else {
          sendResult(callInfo.callId, { ok: true, value: rawMsg.value === undefined ? null : rawMsg.value });
        }
      } else {
        sendResult(callInfo.callId, { ok: false, error: String(rawMsg.error || '插件执行失败') });
      }
    }
  };

  const spawnBlankSlot = () => {
    if (
      typeof document === 'undefined' ||
      !document ||
      !document.body ||
      typeof document.createElement !== 'function' ||
      typeof MessageChannel !== 'function'
    ) {
      return Promise.reject(new Error('插件运行环境不支持子帧隔离'));
    }
    return new Promise((resolve, reject) => {
      const slotId = 'slot-' + (++slotSeq);
      const frame = document.createElement('iframe');
      if (typeof frame.setAttribute === 'function') {
        frame.setAttribute('sandbox', 'allow-scripts');
      } else {
        frame.sandbox = 'allow-scripts';
      }
      if (!frame.style) frame.style = {};
      frame.style.display = 'none';

      let settled = false;
      const timer = setTimeout(() => {
        if (settled) return;
        settled = true;
        const booting = bootingFrames.get(frame);
        bootingFrames.delete(frame);
        destroySlot({ frame, port: booting ? booting.port : null, destroyed: false });
        reject(new Error('插件隔离沙箱启动超时'));
      }, SLOT_BOOT_TIMEOUT_MS);
      if (timer && typeof timer.unref === 'function') timer.unref();

      bootingFrames.set(frame, {
        slotId,
        frame,
        port: null,
        resolve(slotRecord) {
          if (settled) return;
          settled = true;
          clearTimeout(timer);
          bootingFrames.delete(frame);
          resolve(slotRecord);
        },
        reject(err) {
          if (settled) return;
          settled = true;
          clearTimeout(timer);
          bootingFrames.delete(frame);
          destroySlot({ frame, port: null, destroyed: false });
          reject(err);
        },
      });

      frame.src = SLOT_HOST_URL;
      document.body.appendChild(frame);
    });
  };

  if (typeof window !== 'undefined' && typeof window.addEventListener === 'function') {
    window.addEventListener('message', event => {
      if (!event || !event.data || event.data.__prismSlotBoot !== true) return;
      /* Opaque-origin sandboxed iframes ALWAYS report origin === 'null' (or '' in test harnesses). */
      if (event.origin !== 'null' && event.origin !== '') return;

      let matched = null;
      bootingFrames.forEach(entry => {
        if (matched === null && entry.frame && entry.frame.contentWindow === event.source) {
          matched = entry;
        }
      });
      if (!matched || matched.port !== null) return;

      const ch = new MessageChannel();
      matched.port = ch.port1;
      const slotRecord = {
        slotKey: null,
        slotId: matched.slotId,
        frame: matched.frame,
        port: ch.port1,
        hits: 0,
        lastUsed: 0,
        destroyed: false,
      };
      ch.port1.onmessage = portEvent => {
        const msg = portEvent && portEvent.data;
        if (msg && msg.type === 'slot:ready' && msg.slotId === matched.slotId) {
          ch.port1.onmessage = e => onSlotMessage(slotRecord, e && e.data);
          matched.resolve(slotRecord);
          return;
        }
        onSlotMessage(slotRecord, msg);
      };
      try {
        event.source.postMessage(
          { __prismSlotInit: true, slotId: matched.slotId },
          '*',
          [ch.port2],
        );
      } catch (err) {
        try { ch.port1.close(); } catch (_) {}
        try { ch.port2.close(); } catch (_) {}
        matched.reject(err);
      }
    });
  }

  const ensureStandbySlot = () => {
    if (standby || bridgeSecret === null) return;
    if (typeof document === 'undefined' || !document || !document.body) return;
    const entry = { promise: null };
    entry.promise = spawnBlankSlot().then(
      slot => slot,
      err => {
        if (standby === entry) standby = null;
        throw err;
      },
    );
    standby = entry;
  };

  const acquireFreshSlot = () => {
    if (standby) {
      const currentStandby = standby;
      standby = null;
      return currentStandby.promise.then(
        slot => {
          if (slot && !slot.destroyed) return slot;
          return spawnBlankSlot();
        },
        () => spawnBlankSlot(),
      );
    }
    return spawnBlankSlot();
  };

  const postToSlot = (slot, message) => {
    slot.port.postMessage(message);
  };

  const prefixOf = key => {
    if (typeof key !== 'string') return '';
    const idx = key.indexOf(':');
    return idx > 0 ? key.slice(0, idx) : '';
  };

  window.PrismEngine = {
    initHost(secret) {
      if (typeof secret !== 'string' || !secret) return false;
      if (bridgeSecret !== null) return bridgeSecret === secret;
      bridgeSecret = secret;
      ensureStandbySlot();
      return true;
    },

    describe(callId, source, variables, appVersion) {
      activeCall = {
        callId,
        slotId: null,
        slotKey: null,
        method: 'describe',
        allowNetwork: false,
        allowCookies: false,
        isDescribe: true,
        transient: true,
        isLoad: false,
      };
      clearPendingNet();
      acquireFreshSlot().then(
        slot => {
          if (!activeCall || activeCall.callId !== callId) {
            destroySlot(slot);
            return;
          }
          activeCall.slotId = slot.slotId;
          try {
            postToSlot(slot, {
              type: 'load',
              callId,
              source,
              variables: variables || {},
              appVersion: appVersion || '',
            });
          } catch (e) {
            activeCall = null;
            destroySlot(slot);
            ensureStandbySlot();
            sendResult(callId, { ok: false, error: String(e && e.message || e), __loadFailed: true });
          }
        },
        err => {
          if (!activeCall || activeCall.callId !== callId) return;
          activeCall = null;
          ensureStandbySlot();
          sendResult(callId, { ok: false, error: String(err && err.message || err), __loadFailed: true });
        },
      );
    },

    loadAndInvoke(callId, slotKey, source, variables, appVersion, method, args, maxSlots, evictKey, transient) {
      const hasSlotKey = typeof slotKey === 'string' && slotKey.length > 0;
      const isTransient = Boolean(transient);
      if (hasSlotKey) {
        const prefix = prefixOf(slotKey);
        if (prefix) evictByPrefix(prefix);
        else evictSlotKey(slotKey);
        if (!isTransient) evictForCapacity(maxSlots, evictKey);
      }
      activeCall = {
        callId,
        slotId: null,
        slotKey: hasSlotKey ? slotKey : null,
        method,
        allowNetwork: false,
        allowCookies: false,
        isDescribe: false,
        transient: isTransient || !hasSlotKey,
        isLoad: true,
      };
      clearPendingNet();
      acquireFreshSlot().then(
        slot => {
          if (!activeCall || activeCall.callId !== callId) {
            destroySlot(slot);
            return;
          }
          activeCall.slotId = slot.slotId;
          activeCall.allowNetwork = true;
          activeCall.allowCookies = true;
          try {
            postToSlot(slot, {
              type: 'loadAndInvoke',
              callId,
              source,
              variables: variables || {},
              appVersion: appVersion || '',
              method,
              args: Array.isArray(args) ? args : [],
            });
          } catch (e) {
            activeCall = null;
            destroySlot(slot);
            ensureStandbySlot();
            sendResult(callId, { ok: false, error: String(e && e.message || e), __loadFailed: true });
          }
        },
        err => {
          if (!activeCall || activeCall.callId !== callId) return;
          activeCall = null;
          ensureStandbySlot();
          sendResult(callId, { ok: false, error: String(err && err.message || err), __loadFailed: true });
        },
      );
    },

    invoke(callId, slotKey, method, args) {
      clearPendingNet();
      const slot = typeof slotKey === 'string' && slotKey.length > 0 ? slots.get(slotKey) : null;
      if (!slot || slot.destroyed) {
        if (slot) slots.delete(slotKey);
        activeCall = null;
        sendResult(callId, { ok: false, error: '插件尚未加载', __needReload: true });
        return;
      }
      slot.hits += 1;
      slot.lastUsed = ++slotUseTick;
      activeCall = {
        callId,
        slotId: slot.slotId,
        slotKey,
        method,
        allowNetwork: true,
        allowCookies: true,
        isDescribe: false,
        transient: false,
        isLoad: false,
      };
      try {
        postToSlot(slot, {
          type: 'invoke',
          callId,
          method,
          args: Array.isArray(args) ? args : [],
        });
      } catch (e) {
        activeCall = null;
        slots.delete(slotKey);
        destroySlot(slot);
        sendResult(callId, { ok: false, error: String(e && e.message || e), __needReload: true });
      }
    },

    evict(prefixOrKey, keepKey) {
      return evictByPrefix(prefixOrKey, keepKey);
    },

    has(slotKey) {
      return typeof slotKey === 'string' && slotKey.length > 0 && slots.has(slotKey);
    },

    networkComplete(hostNetId, payload) {
      const id = String(hostNetId);
      const entry = pendingNet.get(id);
      if (!entry) return;
      pendingNet.delete(id);
      if (!activeCall || activeCall.callId !== entry.callId || activeCall.slotId !== entry.slotId) return;
      try {
        entry.port.postMessage({
          type: 'net:complete',
          slotNetId: entry.slotNetId,
          payload,
        });
      } catch (_) {}
    },
  };

  Object.freeze(window.PrismEngine);
  try {
    Object.defineProperty(window, 'PrismEngine', {
      value: window.PrismEngine,
      writable: false,
      configurable: false,
    });
  } catch (_) {}
})();
