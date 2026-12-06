const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');

function runtime(onRequest, onCookie = () => ({ok:true,value:true}), onAbort = () => {}) {
  const waiters = new Map();
  const context = {console, setTimeout, clearTimeout, URL, URLSearchParams, TextEncoder, TextDecoder,
    PrismBridge: {
      request(id, request) { onRequest(id, JSON.parse(request), context); },
      abortRequest(id) { onAbort(id); },
      result(id, result) { waiters.get(id)?.(JSON.parse(result)); },
      cookies(action, data) { return JSON.stringify(onCookie(action, JSON.parse(data))); }
    }};
  context.window = context;
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(path.join(__dirname, '../../../app/src/main/assets/plugin-runtime.js'), 'utf8'), context);
  return {
    context,
    call(method, args) {
      return new Promise((resolve, reject) => {
        // Keep the Node test worker event loop alive while a simulated WebView call is pending
        // (matching Android WebView where setTimeout has no Node-style .unref()).
        const keepAlive = setInterval(() => {}, 50);
        waiters.set('call', value => {
          clearInterval(keepAlive);
          resolve(value);
        });
        try {
          context.PrismEngine.invoke('call', method, args);
        } catch (err) {
          clearInterval(keepAlive);
          reject(err);
        }
      });
    },
  };
}

test('MusicFree search uses axios and plugin variables and preserves source data', async () => {
  const r = runtime((id, request, context) => {
    assert.match(request.url, /source=netease/);
    assert.match(request.url, /name=hello/);
    context.PrismEngine.networkComplete(id, {ok:true,status:200,statusText:'OK',headers:{'content-type':'application/json'},body:'[{"id":"42","secret":"kept"}]'});
  });
  const meta = JSON.parse(r.context.PrismEngine.load(`const axios = require('axios'); module.exports = { platform:'fixture', userVariables:[{key:'source'}], async search(q) { const res = await axios.get('https://example.test/search', {params:{name:q, source:env.getUserVariables().source}}); return {data:res.data}; } };`, {source:'netease'}));
  assert.equal(meta.platform, 'fixture');
  const result = await r.call('search', ['hello', 1, 'music']);
  assert.equal(result.ok, true);
  assert.equal(result.value.data[0].secret, 'kept');
});

test('getMediaSource returns plugin headers and reports missing modules', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  r.context.PrismEngine.load(`module.exports={platform:'fixture',getMediaSource(song){return {url:song.url,headers:{Referer:'https://example.test'}}}}`, {});
  const result = await r.call('getMediaSource', [{url:'https://example.test/track'}, 'standard']);
  assert.equal(result.value.headers.Referer, 'https://example.test');
  assert.throws(() => r.context.PrismEngine.load(`require('missing-package'); module.exports={platform:'x'}`, {}), /不支持的模块/);
});

test('describe keeps standard import hints including importPlaylist and drops non-string entries', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'hinted',hints:{importPlaylist:['p1','p2'],importMusicSheet:['a',42,'b'],importMusicItem:[],other:'x'},importMusicSheet(){return []}}`, {}));
  assert.deepEqual(meta.hints, {importPlaylist: ['p1', 'p2'], importMusicSheet: ['a', 'b']});
  assert.equal(meta.importSheet, true);
});

test('Optional extensions declare quality and resolve MV with headers', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'bili',supportedQualities:['128k','flac'],getMvSource(song){return {url:'https://example.test/'+song.mvId,headers:{Referer:'https://video.example.test/'}}}}`, {}));
  assert.equal(meta.mvSource, true);
  assert.deepEqual(meta.supportedQualities, ['128k','flac']);
  const result = await r.call('getMvSource', [{mvId:'BV1'}]);
  assert.equal(result.value.headers.Referer, 'https://video.example.test/');
  assert.match(result.value.url, /BV1$/);
});

test('scan login is advertised only when both session and poll methods exist', async () => {
  const half = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'half',getLoginSession(){return {session:'k'}}}`, {}));
  assert.equal(half.loginQr, false);
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'qr',
    getLoginSession(){return {session:'k',qrText:'https://example.test/login?codekey=k'}},
    pollLoginStatus(key){return key==='k'?{state:'confirmed',variables:{cookie:'MUSIC_U=abc'}}:{state:'expired'}}}`, {}));
  assert.equal(meta.loginQr, true);
  assert.equal((await r.call('getLoginSession', [])).value.qrText, 'https://example.test/login?codekey=k');
  assert.equal((await r.call('pollLoginStatus', ['k'])).value.variables.cookie, 'MUSIC_U=abc');
  assert.equal((await r.call('pollLoginStatus', ['gone'])).value.state, 'expired');
});

test('Scan login can declare several QR methods for the dialog', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'multi',
    loginMethods:[{key:'qq',name:'QQ 扫码'},{key:'wx',name:'微信扫码'},{key:'bad'},{}],
    getLoginSession(method){return {session:method,qrText:'https://example.test/'+method}},
    pollLoginStatus(){return {state:'pending'}}}`, {}));
  assert.deepEqual(meta.loginMethods, [{key:'qq',name:'QQ 扫码'},{key:'wx',name:'微信扫码'}]);
  assert.equal((await r.call('getLoginSession', ['wx'])).value.session, 'wx');
  const plain = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'single',getLoginSession(){return {session:'k'}},pollLoginStatus(){return {state:'pending'}}}`, {}));
  assert.deepEqual(plain.loginMethods, []);
});


test('axios arraybuffer returns bytes to the plugin', async () => {
  const r = runtime((id, request, context) => {
    assert.equal(request.responseType, 'arraybuffer');
    context.PrismEngine.networkComplete(id, {ok:true,status:200,statusText:'OK',headers:{},binary:true,body:'AAH/'});
  });
  r.context.PrismEngine.load(`const axios=require('axios'); module.exports={platform:'binary',async search(){const r=await axios.get('https://example.test/bytes',{responseType:'arraybuffer'});return {data:[Array.from(new Uint8Array(r.data))]}}};`, {});
  const result = await r.call('search', ['test', 1, 'music']);
  assert.deepEqual(JSON.parse(JSON.stringify(result.value.data[0])), [0, 1, 255]);
});

test('the final URL after redirects reaches the plugin in both request styles', async () => {
  const r = runtime((id, request, context) => {
    context.PrismEngine.networkComplete(id, {ok:true, url:'https://music.example.test/playlist/12345/?id=12345', status:200, statusText:'OK', headers:{}, body:'{}'});
  });
  r.context.PrismEngine.load(`const axios=require('axios'); module.exports={platform:'redirected',async search(){
    const viaAxios = await axios.get('https://short.example.test/abc').then(res => res.request.res.responseUrl);
    const viaFetch = await fetch('https://short.example.test/abc').then(res => res.url);
    return {data:[{axios:viaAxios, fetch:viaFetch}]}}};`, {});
  const result = await r.call('search', ['q', 1, 'music']);
  assert.equal(result.value.data[0].axios, 'https://music.example.test/playlist/12345/?id=12345');
  assert.equal(result.value.data[0].fetch, 'https://music.example.test/playlist/12345/?id=12345');
});

test('global fetch routes through the bridge and returns a fetch-shaped response', async () => {
  const r = runtime((id, request, context) => {
    assert.equal(request.method, 'GET');
    assert.equal(request.url, 'https://example.test/api/list?page=2');
    assert.equal(request.headers['X-Token'], 'abc');
    context.PrismEngine.networkComplete(id, {ok:true,status:200,statusText:'OK',headers:{'Content-Type':'application/json'},body:'{"items":[1,2]}'});
  });
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'fetchy',async search(){const res=await fetch('https://example.test/api/list?page=2',{headers:{'X-Token':'abc'}});const json=await res.json();return {data:[{id:String(res.ok),title:res.headers.get('content-type'),n:json.items.length}]}}};`, {}));
  assert.equal(meta.platform, 'fetchy');
  const result = await r.call('search', ['q', 1, 'music']);
  assert.equal(result.value.data[0].id, 'true');
  assert.equal(result.value.data[0].title, 'application/json');
  assert.equal(result.value.data[0].n, 2);
});

test('global fetch resolves non-2xx like the standard instead of throwing', async () => {
  const r = runtime((id, request, context) => {
    context.PrismEngine.networkComplete(id, {ok:true,status:404,statusText:'Not Found',headers:{},body:'missing'});
  });
  r.context.PrismEngine.load(`module.exports={platform:'fetchy404',async search(){const res=await fetch('https://example.test/gone');return {data:[{ok:res.ok,status:res.status,body:await res.text()}]}}};`, {});
  const result = await r.call('search', ['q', 1, 'music']);
  assert.deepEqual(JSON.parse(JSON.stringify(result.value.data[0])), {ok:false, status:404, body:'missing'});
});

test('global fetch returns bytes for binary bodies', async () => {
  const r = runtime((id, request, context) => {
    assert.equal(request.responseType, 'arraybuffer');
    context.PrismEngine.networkComplete(id, {ok:true,status:200,statusText:'OK',headers:{},binary:true,body:'AAH/'});
  });
  r.context.PrismEngine.load(`module.exports={platform:'fetchbin',async search(){const buf=await (await fetch('https://example.test/bytes')).arrayBuffer();return {data:[Array.from(new Uint8Array(buf))]}}};`, {});
  const result = await r.call('search', ['q', 1, 'music']);
  assert.deepEqual(JSON.parse(JSON.stringify(result.value.data[0])), [0, 1, 255]);
});

test('standard metadata keeps update URL and variable titles while dropping deprecated primaryKey and cacheControl', () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'fixture',primaryKey:['id','cid'],srcUrl:'https://plugins.example.test/source.js',cacheControl:'no-store',userVariables:[{key:'cookie',title:'登录信息'},{key:'server',name:'服务地址',title:'兼容标题'},null]}`, {}));
  assert.equal(meta.primaryKey, undefined);
  assert.equal(meta.cacheControl, undefined);
  assert.equal(meta.srcUrl, 'https://plugins.example.test/source.js');
  assert.deepEqual(meta.userVariables.map(v => v.name), ['登录信息', '服务地址']);
  const defaults = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'plain'}`, {}));
  assert.equal(defaults.primaryKey, undefined);
  assert.equal(defaults.cacheControl, undefined);
});

test('song lyric URLs work without a getLyric implementation', async () => {
  const r = runtime((id, request, context) => {
    assert.equal(request.url, 'https://lyrics.example.test/song.lrc');
    context.PrismEngine.networkComplete(id, {ok:true,status:200,headers:{},binary:true,body:Buffer.from('[00:01.00]演示歌词').toString('base64')});
  });
  r.context.PrismEngine.load(`module.exports={platform:'lyrics'}`, {});
  const response = await r.call('getLyric', [{id:'one',lrc:'https://lyrics.example.test/song.lrc'}]);
  assert.equal(response.ok, true);
  assert.equal(response.value.rawLrc, '[00:01.00]演示歌词');
});

test('single-track import is an independent standard capability', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'single',importMusicItem(input){return {id:input,title:'导入曲目',opaque:'kept'}}}`, {}));
  assert.equal(meta.importItem, true);
  assert.equal(meta.importSheet, false);
  const result = await r.call('importMusicItem', ['local-id']);
  assert.deepEqual(result.value, {id:'local-id',title:'导入曲目',opaque:'kept'});
});

test('MusicFree cookie module exposes promise based set and get', async () => {
  const calls = [];
  const r = runtime(() => assert.fail('unexpected HTTP'), (action, input) => {
    calls.push(action);
    return {ok:true, value:action === 'get' ? {session:{value:'saved'}} : true};
  });
  r.context.PrismEngine.load(`const c=require('@react-native-cookies/cookies').default; module.exports={platform:'cookie',async search(){await c.setFromResponse('https://example.test','session=saved'); const v=await c.get('https://example.test'); return {data:[{id:v.session.value}]}}};`, {});
  const result = await r.call('search', ['test', 1, 'music']);
  assert.equal(result.value.data[0].id, 'saved');
  assert.deepEqual(calls, ['setFromResponse', 'get']);
});

test('MusicFree tags, search types and detail calls preserve the original item', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports={
    platform:'fixture', supportedSearchType:['music','artist','album','sheet'],
    async search(q,page,type){return {data:[{id:'a',title:q,type,opaque:'kept'}],isEnd:true}},
    async getRecommendSheetTags(){return {pinned:[{id:'tag',title:'分类'}]}},
    async getRecommendSheetsByTag(tag,page){return {data:[{id:tag.id,title:'歌单',page}],isEnd:true}},
    async getMusicSheetInfo(item,page){return {musicList:[{id:item.opaque,title:'歌曲'}],isEnd:true}},
    async getArtistWorks(item,page,type){return {data:[{id:item.opaque,title:type}],isEnd:true}},
    async getAlbumInfo(item,page){return {musicList:[{id:item.opaque,title:'专辑歌曲'}],isEnd:true}},
    async getTopLists(){return [{title:'榜单',data:[{id:'top',title:'热门'}]}]},
    async getTopListDetail(item){return {musicList:[{id:item.id,title:'榜单歌曲'}]}}
  }`, {}));
  assert.deepEqual(meta.supportedSearchType, ['music','artist','album','sheet']);
  assert.equal(meta.recommendTags, true);
  assert.equal(meta.artistWorks, true);
  const artist = (await r.call('search', ['歌手', 1, 'artist'])).value.data[0];
  assert.equal((await r.call('getArtistWorks', [artist, 1, 'music'])).value.data[0].id, 'kept');
  assert.equal((await r.call('getAlbumInfo', [artist, 1])).value.musicList[0].id, 'kept');
  assert.equal((await r.call('getMusicSheetInfo', [artist, 1])).value.musicList[0].id, 'kept');
  assert.equal((await r.call('getRecommendSheetTags', [])).value.pinned[0].id, 'tag');
  assert.equal((await r.call('getRecommendSheetsByTag', [{id:'tag', title:'分类'}, 2])).value.data[0].page, 2);
  assert.equal((await r.call('getTopLists', [])).value[0].data[0].id, 'top');
  assert.equal((await r.call('getTopListDetail', [{id:'top'}])).value.musicList[0].id, 'top');
});

test('hot search capability is advertised only when the plugin implements it', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const enabled = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'hot-fixture',getHotSearch(type){return [{title:type,keyword:'模拟热词',artwork:'https://example.test/cover.png',subtitle:'榜单出处'}]}}`, {}));
  assert.equal(enabled.hotSearch, true);
  const result = await r.call('getHotSearch', ['music']);
  assert.equal(result.ok, true);
  assert.deepEqual(result.value, [{title:'music',keyword:'模拟热词',artwork:'https://example.test/cover.png',subtitle:'榜单出处'}]);
  const disabled = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'plain'}`, {}));
  assert.equal(disabled.hotSearch, false);
  const invalid = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'invalid',getHotSearch:true}`, {}));
  assert.equal(invalid.hotSearch, false);
});

test('plugin sandbox injects the MusicFree parameters, process included', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  r.context.PrismEngine.load(`module.exports={platform:'env-fixture',search(){return {
    platform: process.platform, version: process.version, os: env.os, app: env.appVersion,
    cookie: process.env.userVariables.cookie, alias: typeof __musicfree_require, url: typeof URL,
    buffer: typeof Buffer
  }}}`, {cookie:'kept'}, '0.4.0');
  const result = await r.call('search', ['hello', 1, 'music']);
  assert.deepEqual(result.value, {platform:'android', version:'0.4.0', os:'android', app:'0.4.0',
    cookie:'kept', alias:'function', url:'function', buffer:'undefined'});
});

test('process is also reachable as a global for pre-captured closures', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  // Bundled plugins read process and env from global/globalThis/window closures the parameter never reaches.
  r.context.PrismEngine.load(`const platform = globalThis.process.platform;
    const version = window.process.version;
    const cookieFromGlobal = global.env.getUserVariables().cookie;
    const cookieFromWindow = window.env.getUserVariables().cookie;
    module.exports={platform:'global-fixture',search(){return {platform, version, cookieFromGlobal, cookieFromWindow}}}`,
    {cookie: 'MUSIC_U=ok'}, '0.4.0');
  const result = await r.call('search', ['hello', 1, 'music']);
  assert.deepEqual(result.value, {platform:'android', version:'0.4.0', cookieFromGlobal:'MUSIC_U=ok', cookieFromWindow:'MUSIC_U=ok'});
});

test('accountInfo capability respects function presence and capabilities.accountInfo=false override', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const enabled = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'acct-fixture',
    async getAccountInfo(){return {status:'authenticated',profile:{nickname:'听歌人',id:'10086',avatar:'https://example.test/a.png'},
      entitlements:[{name:'黑胶 VIP',status:'active',expiresAt:'2026-12-31'}],level:'Lv.9'}}}`, {}));
  assert.equal(enabled.accountInfo, true);
  const result = await r.call('getAccountInfo', []);
  assert.equal(result.ok, true);
  assert.equal(result.value.status, 'authenticated');
  assert.equal(result.value.profile.nickname, '听歌人');
  assert.equal(result.value.level, 'Lv.9');

  const disabledByOverride = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'acct-off',capabilities:{accountInfo:false},getAccountInfo(){return {status:'unknown'}}}`, {}));
  assert.equal(disabledByOverride.accountInfo, false);
  assert.equal(disabledByOverride.capabilities.accountInfo, false);

  const missing = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'plain'}`, {}));
  assert.equal(missing.accountInfo, false);
});

test('account feed capabilities detect methods, honor false overrides, preserve private fields, and propagate errors', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const enabled = JSON.parse(r.context.PrismEngine.load(`module.exports={platform:'feeds-fixture',
    async getUserPlaylists(page){
      if (page === 99) throw new Error('请先登录账号');
      return {isEnd:false, data:[{id:'pl-1', title:'我喜欢的音乐', artwork:'https://example.test/pl.png', worksNum:42, _ssrc:'netease', _srcOrder:0}]};
    },
    async getMusicSheetInfo(item, page){
      return {isEnd:true, musicList:[{id:item.id + '-' + item._ssrc + '-' + item._srcOrder, title:'曲目', artist:'歌手'}]};
    },
    async getDailyRecommendations(page){
      return {isEnd:true, data:[{id:'dr-' + page, title:'日推歌曲', artist:'歌手A', _ssrc:'netease', _srcOrder:1}]};
    },
    async getPersonalRadar(page){
      return {isEnd:false, data:[{id:'pr-' + page, title:'雷达歌曲', artist:'歌手B', _ssrc:'netease', _srcOrder:2}]};
    }
  }`, {}));
  assert.equal(enabled.userPlaylists, true);
  assert.equal(enabled.dailyRecommend, true);
  assert.equal(enabled.personalRadar, true);

  const playlists = await r.call('getUserPlaylists', [1]);
  assert.equal(playlists.ok, true);
  assert.equal(playlists.value.isEnd, false);
  assert.equal(playlists.value.data[0]._ssrc, 'netease');
  assert.equal(playlists.value.data[0]._srcOrder, 0);

  const sheet = await r.call('getMusicSheetInfo', [playlists.value.data[0], 1]);
  assert.equal(sheet.ok, true);
  assert.equal(sheet.value.musicList[0].id, 'pl-1-netease-0');

  const daily = await r.call('getDailyRecommendations', [1]);
  assert.equal(daily.ok, true);
  assert.equal(daily.value.isEnd, true);
  assert.equal(daily.value.data[0].id, 'dr-1');
  assert.equal(daily.value.data[0]._ssrc, 'netease');
  assert.equal(daily.value.data[0]._srcOrder, 1);

  const radar = await r.call('getPersonalRadar', [1]);
  assert.equal(radar.ok, true);
  assert.equal(radar.value.isEnd, false);
  assert.equal(radar.value.data[0].id, 'pr-1');
  assert.equal(radar.value.data[0]._ssrc, 'netease');
  assert.equal(radar.value.data[0]._srcOrder, 2);

  const unauth = await r.call('getUserPlaylists', [99]);
  assert.equal(unauth.ok, false);
  assert.equal(unauth.error, '请先登录账号');

  const disabledByOverride = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'feeds-off',
      capabilities:{userPlaylists:false, dailyRecommend:false, personalRadar:false},
      getUserPlaylists(){return {data:[]}},
      getDailyRecommendations(){return {data:[]}},
      getPersonalRadar(){return {data:[]}}}`, {}));
  assert.equal(disabledByOverride.userPlaylists, false);
  assert.equal(disabledByOverride.dailyRecommend, false);
  assert.equal(disabledByOverride.personalRadar, false);
  assert.equal(disabledByOverride.capabilities.userPlaylists, false);
  assert.equal(disabledByOverride.capabilities.dailyRecommend, false);
  assert.equal(disabledByOverride.capabilities.personalRadar, false);

  const cannotInvent = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'feeds-missing',
      capabilities:{userPlaylists:true, dailyRecommend:true, personalRadar:true}}`, {}));
  assert.equal(cannotInvent.userPlaylists, false);
  assert.equal(cannotInvent.dailyRecommend, false);
  assert.equal(cannotInvent.personalRadar, false);

  const nonFunctions = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports={platform:'feeds-bad',
      getUserPlaylists:true, getDailyRecommendations:{}, getPersonalRadar:'nope'}`, {}));
  assert.equal(nonFunctions.userPlaylists, false);
  assert.equal(nonFunctions.dailyRecommend, false);
  assert.equal(nonFunctions.personalRadar, false);
});

test('AbortSignal.timeout and AbortSignal.abort polyfills work on older WebViews', async () => {
  const seenTimeouts = [];
  const r = runtime((id, request, context) => {
    seenTimeouts.push(request.timeout);
    if (request.url.endsWith('/ok')) {
      context.PrismEngine.networkComplete(id, {ok:true, status:200, statusText:'OK', headers:{}, body:'{"ok":1}'});
    }
    // /hang intentionally never completes so AbortSignal.timeout fires.
  });
  r.context.PrismEngine.load(`module.exports={platform:'abort-fixture',
    async search(mode){
      if (mode === 'ok') {
        const res = await fetch('https://example.test/ok', {signal: AbortSignal.timeout(5000)});
        return {data: [await res.json()]};
      }
      if (mode === 'hang') {
        await fetch('https://example.test/hang', {signal: AbortSignal.timeout(30)});
        return {data: []};
      }
      await fetch('https://example.test/never', {signal: AbortSignal.abort()});
      return {data: []};
    }}`, {});
  const ok = await r.call('search', ['ok', 1, 'music']);
  assert.equal(ok.ok, true);
  assert.equal(ok.value.data[0].ok, 1);
  assert.equal(seenTimeouts[0], 5000);

  const timedOut = await r.call('search', ['hang', 1, 'music']);
  assert.equal(timedOut.ok, false);
  assert.match(timedOut.error, /超时/);

  const preAborted = await r.call('search', ['aborted', 1, 'music']);
  assert.equal(preAborted.ok, false);
  assert.match(preAborted.error, /取消/);
  assert.equal(seenTimeouts.length, 2);
});

test('axios adapter honors AbortSignal.timeout and CancelToken', async () => {
  const seenTimeouts = [];
  const abortedIds = [];
  const r = runtime((id, request) => {
    seenTimeouts.push(request.timeout);
    // Intentionally hang to verify AbortSignal rejects axios without waiting for native bridge.
  }, undefined, id => abortedIds.push(id));
  r.context.PrismEngine.load(`const axios = require('axios');
    module.exports = {
      platform: 'axios-abort-fixture',
      async search(mode) {
        if (mode === 'timeout') {
          await axios.get('https://example.test/hang', { signal: AbortSignal.timeout(30) });
        } else {
          const src = axios.CancelToken.source();
          setTimeout(() => src.cancel('手动取消'), 20);
          await axios.get('https://example.test/cancel', { cancelToken: src.token });
        }
        return { data: [] };
      }
    };`, {});
  const started = Date.now();
  const timedOut = await r.call('search', ['timeout', 1, 'music']);
  assert.equal(timedOut.ok, false);
  assert.ok(Date.now() - started < 1000, 'axios should reject promptly when AbortSignal fires');
  assert.match(timedOut.error, /canceled|超时/i);
  assert.equal(seenTimeouts[0], 1000);

  const canceled = await r.call('search', ['cancel', 1, 'music']);
  assert.equal(canceled.ok, false);
  assert.match(canceled.error, /手动取消/);
  assert.equal(abortedIds.length, 2, 'native OkHttp bridge should receive abortRequest for both canceled calls');
});

test('axios maxRedirects:0 and fetch redirect modes forward followRedirects and preserve set-cookie arrays', async () => {
  const requests = [];
  const r = runtime((id, request, context) => {
    requests.push(request);
    if (request.url.endsWith('/short')) {
      context.PrismEngine.networkComplete(id, {
        ok: true, status: 302, statusText: 'Found', url: request.url,
        headers: {
          location: 'https://target.test/playlist?id=42',
          'set-cookie': ['a=1; Path=/', 'b=2; Path=/'],
        },
        body: '',
      });
    } else {
      context.PrismEngine.networkComplete(id, {
        ok: true, status: 200, statusText: 'OK', url: request.url,
        headers: { 'set-cookie': ['c=3; Path=/', 'd=4; Path=/'] },
        body: '{"ok":true}',
      });
    }
  });
  r.context.PrismEngine.load(`const axios = require('axios');
    module.exports = {
      platform: 'redirect-cookie-fixture',
      async search(mode) {
        if (mode === 'axios-no-redirect') {
          const res = await axios.get('https://example.test/short', { maxRedirects: 0, validateStatus: null });
          return { data: [{ status: res.status, loc: res.headers.location, cookies: res.headers['set-cookie'] }] };
        }
        if (mode === 'fetch-manual') {
          const res = await fetch('https://example.test/short', { redirect: 'manual' });
          return { data: [{ status: res.status, loc: res.headers.get('location'), cookieJoined: res.headers.get('set-cookie'), cookies: res.headers.getSetCookie() }] };
        }
        if (mode === 'fetch-error') {
          await fetch('https://example.test/short', { redirect: 'error' });
          return { data: [] };
        }
        const res = await axios.get('https://example.test/final');
        return { data: [{ status: res.status, cookies: res.headers['set-cookie'] }] };
      }
    };`, {});

  const ax = await r.call('search', ['axios-no-redirect', 1, 'music']);
  assert.equal(ax.ok, true);
  assert.equal(ax.value.data[0].status, 302);
  assert.equal(ax.value.data[0].loc, 'https://target.test/playlist?id=42');
  assert.deepEqual(ax.value.data[0].cookies, ['a=1; Path=/', 'b=2; Path=/']);
  assert.equal(requests[0].followRedirects, false);

  const fm = await r.call('search', ['fetch-manual', 1, 'music']);
  assert.equal(fm.ok, true);
  assert.equal(fm.value.data[0].status, 302);
  assert.equal(fm.value.data[0].loc, 'https://target.test/playlist?id=42');
  assert.equal(fm.value.data[0].cookieJoined, 'a=1; Path=/, b=2; Path=/');
  assert.deepEqual(fm.value.data[0].cookies, ['a=1; Path=/', 'b=2; Path=/']);
  assert.equal(requests[1].followRedirects, false);

  const fe = await r.call('search', ['fetch-error', 1, 'music']);
  assert.equal(fe.ok, false);
  assert.match(fe.error, /redirect/i);
  assert.equal(requests[2].followRedirects, false);

  const def = await r.call('search', ['default', 1, 'music']);
  assert.equal(def.ok, true);
  assert.deepEqual(def.value.data[0].cookies, ['c=3; Path=/', 'd=4; Path=/']);
  assert.equal(requests[3].followRedirects, true);
});

test('fetch response headers support standard entries, keys, values, and Symbol.iterator', async () => {
  const r = runtime((id, _request, context) => {
    context.PrismEngine.networkComplete(id, {
      ok: true, status: 200, statusText: 'OK', url: 'https://example.test/headers',
      headers: { 'Content-Type': 'application/json', 'X-Trace': 'abc', 'Set-Cookie': ['a=1', 'b=2'] },
      body: '{}',
    });
  });
  r.context.PrismEngine.load(`module.exports = {
    platform: 'headers-iter-fixture',
    async search() {
      const res = await fetch('https://example.test/headers');
      const entries = Array.from(res.headers.entries());
      const keys = Array.from(res.headers.keys());
      const values = Array.from(res.headers.values());
      const iterated = [];
      for (const pair of res.headers) iterated.push(pair);
      const seen = [];
      const ctx = { tag: 'ok' };
      res.headers.forEach(function (v, k, h) { seen.push([this.tag, k, v, h === res.headers]); }, ctx);
      return { data: [{ entries, keys, values, iterated, seen, joinedCookie: res.headers.get('set-cookie'), setCookies: res.headers.getSetCookie() }] };
    }
  };`, {});
  const out = await r.call('search', ['q', 1, 'music']);
  assert.equal(out.ok, true);
  const row = out.value.data[0];
  assert.deepEqual(row.keys, ['content-type', 'set-cookie', 'set-cookie', 'x-trace']);
  assert.deepEqual(row.values, ['application/json', 'a=1', 'b=2', 'abc']);
  assert.deepEqual(row.entries, [
    ['content-type', 'application/json'],
    ['set-cookie', 'a=1'],
    ['set-cookie', 'b=2'],
    ['x-trace', 'abc'],
  ]);
  assert.deepEqual(row.iterated, row.entries);
  assert.deepEqual(row.seen, [
    ['ok', 'content-type', 'application/json', true],
    ['ok', 'set-cookie', 'a=1', true],
    ['ok', 'set-cookie', 'b=2', true],
    ['ok', 'x-trace', 'abc', true],
  ]);
  assert.equal(row.joinedCookie, 'a=1, b=2');
  assert.deepEqual(row.setCookies, ['a=1', 'b=2']);
});

test('MusicFree 1.0 playlist-only plugin detects capabilities, emits metadataSchema 2, and dispatches both alias names', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports = {
    platform: 'mf1-playlist',
    supportedSearchType: ['music', 'playlist'],
    async getPlaylistInfo(item, page) {
      return { playlistItem: { id: item.id, title: this.platform }, musicList: [{ id: item.id + '-' + page, title: '曲目' }], isEnd: true };
    },
    async importPlaylist(urlLike) {
      return [{ id: 'imp-' + urlLike, title: this.platform }];
    },
    async getRecommendPlaylistTags() {
      return { pinned: [{ id: 'pop', title: '流行' }] };
    },
    async getRecommendPlaylistsByTag(tag, page) {
      return { data: [{ id: tag.id + '-' + page, title: this.platform }], isEnd: true };
    },
  };`, {}));
  assert.equal(meta.metadataSchema, 2);
  assert.equal(meta.sheetInfo, true);
  assert.equal(meta.importSheet, true);
  assert.equal(meta.recommendTags, true);
  assert.equal(meta.recommendSheets, true);
  assert.deepEqual(meta.supportedSearchType, ['music', 'playlist']);

  // Host calling legacy sheet method names routes to new playlist methods with `this === plugin`.
  const infoViaLegacy = await r.call('getMusicSheetInfo', [{ id: 'pl-1' }, 2]);
  assert.equal(infoViaLegacy.ok, true);
  assert.equal(infoViaLegacy.value.playlistItem.title, 'mf1-playlist');
  assert.equal(infoViaLegacy.value.musicList[0].id, 'pl-1-2');

  const importViaLegacy = await r.call('importMusicSheet', ['12345']);
  assert.equal(importViaLegacy.ok, true);
  assert.deepEqual(importViaLegacy.value, [{ id: 'imp-12345', title: 'mf1-playlist' }]);

  const tagsViaLegacy = await r.call('getRecommendSheetTags', []);
  assert.equal(tagsViaLegacy.ok, true);
  assert.equal(tagsViaLegacy.value.pinned[0].id, 'pop');

  const recViaLegacy = await r.call('getRecommendSheetsByTag', [{ id: 'pop' }, 3]);
  assert.equal(recViaLegacy.ok, true);
  assert.equal(recViaLegacy.value.data[0].id, 'pop-3');

  // Host calling new playlist method names works identically.
  const infoViaNew = await r.call('getPlaylistInfo', [{ id: 'pl-2' }, 1]);
  assert.equal(infoViaNew.ok, true);
  assert.equal(infoViaNew.value.musicList[0].id, 'pl-2-1');
  assert.equal((await r.call('importPlaylist', ['678'])).value[0].id, 'imp-678');
  assert.equal((await r.call('getRecommendPlaylistTags', [])).value.pinned[0].id, 'pop');
  assert.equal((await r.call('getRecommendPlaylistsByTag', [{ id: 'pop' }, 1])).value.data[0].id, 'pop-1');

  // Missing alias pair reports the requested method name.
  const empty = runtime(() => assert.fail('unexpected HTTP'));
  const emptyMeta = JSON.parse(empty.context.PrismEngine.load(`module.exports = { platform: 'empty-pl' };`, {}));
  assert.equal(emptyMeta.metadataSchema, 2);
  assert.equal(emptyMeta.sheetInfo, false);
  assert.equal(emptyMeta.importSheet, false);
  assert.equal(emptyMeta.recommendTags, false);
  assert.equal(emptyMeta.recommendSheets, false);
  const missingLegacy = await empty.call('getMusicSheetInfo', [{ id: '1' }, 1]);
  assert.equal(missingLegacy.ok, false);
  assert.match(missingLegacy.error, /插件不支持 getMusicSheetInfo/);
  const missingNew = await empty.call('getPlaylistInfo', [{ id: '1' }, 1]);
  assert.equal(missingNew.ok, false);
  assert.match(missingNew.error, /插件不支持 getPlaylistInfo/);
});

test('MusicFree 1.0 playlist methods take precedence when both new and legacy methods exist', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports = {
    platform: 'dual-pl',
    getPlaylistInfo() { return { source: 'new-info', musicList: [] }; },
    getMusicSheetInfo() { return { source: 'legacy-info', musicList: [] }; },
    importPlaylist() { return [{ id: 'new-import' }]; },
    importMusicSheet() { return [{ id: 'legacy-import' }]; },
    getRecommendPlaylistTags() { return { pinned: [{ id: 'new-tags', title: '新' }] }; },
    getRecommendSheetTags() { return { pinned: [{ id: 'legacy-tags', title: '旧' }] }; },
    getRecommendPlaylistsByTag() { return { data: [{ id: 'new-rec' }] }; },
    getRecommendSheetsByTag() { return { data: [{ id: 'legacy-rec' }] }; },
  };`, {}));
  assert.equal(meta.metadataSchema, 2);
  assert.equal(meta.sheetInfo, true);
  assert.equal(meta.importSheet, true);
  assert.equal(meta.recommendTags, true);
  assert.equal(meta.recommendSheets, true);

  for (const method of ['getMusicSheetInfo', 'getPlaylistInfo']) {
    assert.equal((await r.call(method, [{ id: '1' }, 1])).value.source, 'new-info');
  }
  for (const method of ['importMusicSheet', 'importPlaylist']) {
    assert.equal((await r.call(method, ['url'])).value[0].id, 'new-import');
  }
  for (const method of ['getRecommendSheetTags', 'getRecommendPlaylistTags']) {
    assert.equal((await r.call(method, [])).value.pinned[0].id, 'new-tags');
  }
  for (const method of ['getRecommendSheetsByTag', 'getRecommendPlaylistsByTag']) {
    assert.equal((await r.call(method, [{ id: 't' }, 1])).value.data[0].id, 'new-rec');
  }

  // Non-function new property falls back to legacy implementation.
  const fallback = runtime(() => assert.fail('unexpected HTTP'));
  fallback.context.PrismEngine.load(`module.exports = {
    platform: 'fallback-pl',
    getPlaylistInfo: 'not-a-fn',
    getMusicSheetInfo() { return { source: 'legacy-fallback', musicList: [] }; },
  };`, {});
  assert.equal((await fallback.call('getPlaylistInfo', [{ id: '1' }, 1])).value.source, 'legacy-fallback');
  assert.equal((await fallback.call('getMusicSheetInfo', [{ id: '1' }, 1])).value.source, 'legacy-fallback');
});

test('Legacy sheet-only plugin remains fully compatible via both legacy and new invocation names', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`module.exports = {
    platform: 'legacy-sheet',
    supportedSearchType: ['music', 'sheet'],
    hints: { importPlaylist: ['   ', 123], importMusicSheet: ['旧提示'] },
    getMusicSheetInfo(item, page) { return { sheetItem: { id: item.id }, musicList: [{ id: 's-' + page }] }; },
    importMusicSheet(url) { return [{ id: 'legacy-' + url }]; },
    getRecommendSheetTags() { return { pinned: [{ id: 'old', title: '经典' }] }; },
    getRecommendSheetsByTag(tag, page) { return { data: [{ id: tag.id + '-' + page }] }; },
  };`, {}));
  assert.equal(meta.metadataSchema, 2);
  assert.equal(meta.sheetInfo, true);
  assert.equal(meta.importSheet, true);
  assert.equal(meta.recommendTags, true);
  assert.equal(meta.recommendSheets, true);
  // Malformed/empty hints.importPlaylist must be omitted so it does not shadow hints.importMusicSheet.
  assert.deepEqual(meta.hints, { importMusicSheet: ['旧提示'] });

  assert.equal((await r.call('getMusicSheetInfo', [{ id: 'a' }, 1])).value.musicList[0].id, 's-1');
  assert.equal((await r.call('getPlaylistInfo', [{ id: 'a' }, 2])).value.musicList[0].id, 's-2');
  assert.equal((await r.call('importMusicSheet', ['x'])).value[0].id, 'legacy-x');
  assert.equal((await r.call('importPlaylist', ['y'])).value[0].id, 'legacy-y');
  assert.equal((await r.call('getRecommendSheetTags', [])).value.pinned[0].id, 'old');
  assert.equal((await r.call('getRecommendPlaylistTags', [])).value.pinned[0].id, 'old');
  assert.equal((await r.call('getRecommendSheetsByTag', [{ id: 'old' }, 1])).value.data[0].id, 'old-1');
  assert.equal((await r.call('getRecommendPlaylistsByTag', [{ id: 'old' }, 3])).value.data[0].id, 'old-3');
});

test('capabilities false-override honors both legacy sheet keys and new playlist keys', () => {
  const legacyDisabled = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports = {
      platform: 'off-legacy-keys',
      capabilities: { sheetInfo: false, recommendTags: false, recommendSheets: false, importSheet: false },
      getPlaylistInfo() { return { musicList: [] }; },
      getRecommendPlaylistTags() { return {}; },
      getRecommendPlaylistsByTag() { return { data: [] }; },
      importPlaylist() { return []; },
    };`, {}));
  assert.equal(legacyDisabled.sheetInfo, false);
  assert.equal(legacyDisabled.recommendTags, false);
  assert.equal(legacyDisabled.recommendSheets, false);
  assert.equal(legacyDisabled.importSheet, true);

  const newDisabled = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports = {
      platform: 'off-new-keys',
      capabilities: { playlistInfo: false, recommendPlaylistTags: false, recommendPlaylists: false, importPlaylist: false },
      getMusicSheetInfo() { return { musicList: [] }; },
      getRecommendSheetTags() { return {}; },
      getRecommendSheetsByTag() { return { data: [] }; },
      importMusicSheet() { return []; },
    };`, {}));
  assert.equal(newDisabled.sheetInfo, false);
  assert.equal(newDisabled.recommendTags, false);
  assert.equal(newDisabled.recommendSheets, false);
  assert.equal(newDisabled.importSheet, true);

  const cannotInvent = JSON.parse(runtime(() => assert.fail('unexpected HTTP'))
    .context.PrismEngine.load(`module.exports = {
      platform: 'cannot-invent-pl',
      capabilities: { playlistInfo: true, recommendPlaylistTags: true, recommendPlaylists: true },
    };`, {}));
  assert.equal(cannotInvent.sheetInfo, false);
  assert.equal(cannotInvent.recommendTags, false);
  assert.equal(cannotInvent.recommendSheets, false);
});

test('search and getHotSearch map playlist/sheet wire types according to plugin declaration and exported methods', async () => {
  const probe = async (pluginDef, requestedTypes) => {
    const r = runtime(() => assert.fail('unexpected HTTP'));
    r.context.PrismEngine.load(`module.exports = Object.assign({
      platform: 'wire-probe',
      search(q, page, type) { return { data: [{ q, page, type }] }; },
      getHotSearch(type) { return [{ title: type }]; },
    }, ${pluginDef});`, {});
    const out = {};
    for (const reqType of requestedTypes) {
      const searchArgs = ['kw', 1, reqType];
      const hotArgs = [reqType];
      const s = await r.call('search', searchArgs);
      const h = await r.call('getHotSearch', hotArgs);
      assert.equal(searchArgs[2], reqType, 'caller search args must not be mutated');
      assert.equal(hotArgs[0], reqType, 'caller hotSearch args must not be mutated');
      out[reqType] = { search: s.value.data[0].type, hot: h.value[0].title };
    }
    return out;
  };

  // 1. supportedSearchType: ['music', 'playlist'] -> maps both 'sheet' and 'playlist' to 'playlist'
  assert.deepEqual(
    await probe(`{ supportedSearchType: ['music', 'playlist'] }`, ['music', 'sheet', 'playlist']),
    {
      music: { search: 'music', hot: 'music' },
      sheet: { search: 'playlist', hot: 'playlist' },
      playlist: { search: 'playlist', hot: 'playlist' },
    },
  );

  // 2. supportedSearchType: ['music', 'sheet'] -> maps both 'sheet' and 'playlist' to 'sheet'
  assert.deepEqual(
    await probe(`{ supportedSearchType: ['music', 'sheet'] }`, ['music', 'sheet', 'playlist']),
    {
      music: { search: 'music', hot: 'music' },
      sheet: { search: 'sheet', hot: 'sheet' },
      playlist: { search: 'sheet', hot: 'sheet' },
    },
  );

  // 3. supportedSearchType: ['music', 'sheet', 'playlist'] -> prefers 'sheet' when both declared
  assert.deepEqual(
    await probe(`{ supportedSearchType: ['music', 'sheet', 'playlist'] }`, ['music', 'sheet', 'playlist']),
    {
      music: { search: 'music', hot: 'music' },
      sheet: { search: 'sheet', hot: 'sheet' },
      playlist: { search: 'sheet', hot: 'sheet' },
    },
  );

  // 4. supportedSearchType: ['music'] (neither sheet nor playlist) -> keeps original requested type
  assert.deepEqual(
    await probe(`{ supportedSearchType: ['music'] }`, ['music', 'sheet', 'playlist']),
    {
      music: { search: 'music', hot: 'music' },
      sheet: { search: 'sheet', hot: 'sheet' },
      playlist: { search: 'playlist', hot: 'playlist' },
    },
  );

  // 5. Omitted supportedSearchType with any new playlist method -> sends 'playlist'
  for (const method of ['getPlaylistInfo', 'importPlaylist', 'getRecommendPlaylistTags', 'getRecommendPlaylistsByTag']) {
    assert.deepEqual(
      await probe(`{ ${method}() {} }`, ['music', 'sheet', 'playlist']),
      {
        music: { search: 'music', hot: 'music' },
        sheet: { search: 'playlist', hot: 'playlist' },
        playlist: { search: 'playlist', hot: 'playlist' },
      },
      `omitted supportedSearchType with ${method} should send playlist`,
    );
  }

  // 6. Omitted supportedSearchType with only legacy sheet methods (or none) -> sends 'sheet'
  assert.deepEqual(
    await probe(`{ getMusicSheetInfo() {}, importMusicSheet() {} }`, ['music', 'sheet', 'playlist']),
    {
      music: { search: 'music', hot: 'music' },
      sheet: { search: 'sheet', hot: 'sheet' },
      playlist: { search: 'sheet', hot: 'sheet' },
    },
  );
  assert.deepEqual(
    await probe(`{}`, ['music', 'sheet', 'playlist']),
    {
      music: { search: 'music', hot: 'music' },
      sheet: { search: 'sheet', hot: 'sheet' },
      playlist: { search: 'sheet', hot: 'sheet' },
    },
  );
});

test('env.capabilities exposes frozen readonly structuredLyric flag, tolerates strict defensive assignment, and passes structured payload through', async () => {
  const r = runtime(() => assert.fail('unexpected HTTP'));
  const meta = JSON.parse(r.context.PrismEngine.load(`
    'use strict';
    const loadCap = env.capabilities && env.capabilities.structuredLyric === true;
    const windowCap = window.env && window.env.capabilities && window.env.capabilities.structuredLyric === true;
    const globalCap = global.env && global.env.capabilities && global.env.capabilities.structuredLyric === true;
    const processCap = process.env && process.env.capabilities && process.env.capabilities.structuredLyric === true;
    const isFrozen = Object.isFrozen(env.capabilities);
    // Strict-mode defensive assignment must NOT throw (MusicFree 1.0.1 parity) and must NOT overwrite.
    env.capabilities = env.capabilities || {};
    env.capabilities = { structuredLyric: false };
    let propThrow = false;
    let redefineThrow = false;
    try { env.capabilities.structuredLyric = false; } catch (_) { propThrow = true; }
    try { Object.defineProperty(env, 'capabilities', { value: { structuredLyric: false } }); } catch (_) { redefineThrow = true; }
    const afterLoadMutate = env.capabilities && env.capabilities.structuredLyric === true;
    module.exports = {
      platform: 'structured-lyric-fixture',
      getLyric() {
        const invokeCap = env.capabilities && env.capabilities.structuredLyric === true;
        env.capabilities = { structuredLyric: false };
        const afterInvokeMutate = env.capabilities && env.capabilities.structuredLyric === true;
        return {
          lines: [
            {
              start: 1000,
              end: 2500,
              original: [{ start: 1000, end: 1700, text: 'Hello ' }, { start: 1700, end: 2500, text: 'world' }],
              translation: '你好世界',
              romanization: 'he lo',
              voice: 'v1',
              isBackground: true,
            },
          ],
          romanization: '[00:01.00]he lo',
          meta: { loadCap, windowCap, globalCap, processCap, isFrozen, propThrow, redefineThrow, afterLoadMutate, invokeCap, afterInvokeMutate },
        };
      },
    };
  `, {}));
  assert.equal(meta.lyric, true);
  const result = await r.call('getLyric', [{ id: 'track-1', title: 'Song' }]);
  assert.equal(result.ok, true);
  assert.deepEqual(result.value.meta, {
    loadCap: true,
    windowCap: true,
    globalCap: true,
    processCap: true,
    isFrozen: true,
    propThrow: true,
    redefineThrow: true,
    afterLoadMutate: true,
    invokeCap: true,
    afterInvokeMutate: true,
  });
  assert.equal(result.value.romanization, '[00:01.00]he lo');
  assert.equal(result.value.lines.length, 1);
  assert.equal(result.value.lines[0].start, 1000);
  assert.equal(result.value.lines[0].end, 2500);
  assert.equal(result.value.lines[0].voice, 'v1');
  assert.equal(result.value.lines[0].isBackground, true);
  assert.deepEqual(result.value.lines[0].original, [
    { start: 1000, end: 1700, text: 'Hello ' },
    { start: 1700, end: 2500, text: 'world' },
  ]);
});

test('resident invoke cleans up leftover pending requests between calls and flags unloaded plugin for reload', async () => {
  const abortedIds = [];
  const r = runtime((id, request, context) => {
    if (request.url.endsWith('/fast')) {
      context.PrismEngine.networkComplete(id, { ok: true, status: 200, statusText: 'OK', headers: {}, body: '"fast-ok"' });
    }
    // /slow never completes so Promise.race leaves a dangling pending entry on settlement.
  }, undefined, id => abortedIds.push(id));

  // Unloaded runtime flags __needReload so host can transparently recover.
  const beforeLoad = await r.call('search', ['q', 1, 'music']);
  assert.equal(beforeLoad.ok, false);
  assert.equal(beforeLoad.__needReload, true);

  // Failed load (missing platform) must leave plugin unloaded, not partially assigned.
  assert.throws(() => r.context.PrismEngine.load(`module.exports = { search() { return { data: [] }; } };`, {}), /缺少 platform/);
  const afterFailedLoad = await r.call('search', ['q', 1, 'music']);
  assert.equal(afterFailedLoad.ok, false);
  assert.equal(afterFailedLoad.__needReload, true);

  // Load once, invoke multiple times without reloading; verify leftover pending request is aborted.
  r.context.PrismEngine.load(`
    let loads = 0;
    loads++;
    module.exports = {
      platform: 'resident-fixture',
      async search(mode) {
        if (mode === 'race') {
          const winner = await Promise.race([
            fetch('https://example.test/fast').then(res => res.json()),
            fetch('https://example.test/slow').then(res => res.text()),
          ]);
          return { data: [{ winner, loads }] };
        }
        return { data: [{ mode, loads }] };
      }
    };
  `, {});

  const first = await r.call('search', ['race', 1, 'music']);
  assert.equal(first.ok, true);
  assert.equal(first.value.data[0].winner, 'fast-ok');
  assert.equal(first.value.data[0].loads, 1);
  assert.equal(abortedIds.length, 1, 'losing request from Promise.race should be aborted when call settles');

  const second = await r.call('search', ['plain', 1, 'music']);
  assert.equal(second.ok, true);
  assert.equal(second.value.data[0].mode, 'plain');
  assert.equal(second.value.data[0].loads, 1);
});

test('multi-slot pool isolates child-frame realms, axios instances, variables, and protects warm slots in Segmented LRU', async () => {
  let activeFrames = 0;
  let totalCreatedFrames = 0;
  const waiters = new Map();
  const makeChildRealm = () => {
    const child = {
      console,
      setTimeout,
      clearTimeout,
      URL,
      URLSearchParams,
      TextEncoder,
      TextDecoder,
      stop() {},
    };
    child.window = child;
    child.self = child;
    vm.createContext(child);
    child.Function = vm.runInContext('Function', child);
    return child;
  };
  const bodyChildren = new Set();
  const fakeDocument = {
    body: {
      appendChild(frame) {
        bodyChildren.add(frame);
        activeFrames = bodyChildren.size;
        frame.parentNode = fakeDocument.body;
        frame.contentWindow = makeChildRealm();
      },
      removeChild(frame) {
        bodyChildren.delete(frame);
        activeFrames = bodyChildren.size;
        frame.parentNode = null;
        frame.contentWindow = null;
      },
    },
    createElement(tag) {
      assert.equal(tag, 'iframe');
      totalCreatedFrames += 1;
      return { style: {}, parentNode: null, contentWindow: null };
    },
  };
  const context = {
    console,
    setTimeout,
    clearTimeout,
    URL,
    URLSearchParams,
    TextEncoder,
    TextDecoder,
    location: { href: 'https://prism.invalid/plugin-host.html' },
    document: fakeDocument,
    PrismBridge: {
      request(id, raw) {
        const req = JSON.parse(raw);
        context.PrismEngine.networkComplete(id, {
          ok: true,
          status: 200,
          statusText: 'OK',
          headers: { 'content-type': 'application/json' },
          body: JSON.stringify({ echoedHeaders: req.headers }),
        });
      },
      abortRequest() {},
      result(id, raw) { waiters.get(id)?.(JSON.parse(raw)); },
      cookies() { return JSON.stringify({ ok: true, value: true }); },
    },
  };
  context.window = context;
  vm.createContext(context);
  vm.runInContext(fs.readFileSync(path.join(__dirname, '../../../app/src/main/assets/plugin-runtime.js'), 'utf8'), context);

  const invokeSlot = (slotKey, method, args) => new Promise(resolve => {
    const callId = 'c-' + Math.random();
    waiters.set(callId, resolve);
    context.PrismEngine.invoke(callId, method, args, slotKey);
  });

  // 1. Global window + axios.defaults + env.getUserVariables isolation across two resident slots
  context.PrismEngine.load(`
    const axios = require('axios');
    axios.defaults.headers.common['X-Plugin-Leak'] = 'FROM_A';
    window.__secretGlobal = 'LEAK_A';
    module.exports = {
      platform: 'SlotA',
      async search() {
        const r = await axios.get('https://example.test/a');
        return { data: [{ globalVal: window.__secretGlobal, hdr: r.data.echoedHeaders['X-Plugin-Leak'], key: global.env.getUserVariables().k }] };
      }
    };
  `, { k: 'val-A' }, '0.12.1', 'pluginA:h1:v1', 5, false);

  context.PrismEngine.load(`
    const axios = require('axios');
    module.exports = {
      platform: 'SlotB',
      async search() {
        const r = await axios.get('https://example.test/b');
        return { data: [{ globalVal: String(window.__secretGlobal), hdr: String(r.data.echoedHeaders['X-Plugin-Leak']), key: global.env.getUserVariables().k }] };
      }
    };
  `, { k: 'val-B' }, '0.12.1', 'pluginB:h1:v1', 5, false);

  const resA1 = await invokeSlot('pluginA:h1:v1', 'search', ['q', 1, 'music']);
  const resB1 = await invokeSlot('pluginB:h1:v1', 'search', ['q', 1, 'music']);
  assert.equal(resA1.value.data[0].globalVal, 'LEAK_A');
  assert.equal(resA1.value.data[0].hdr, 'FROM_A');
  assert.equal(resA1.value.data[0].key, 'val-A');
  assert.equal(resB1.value.data[0].globalVal, 'undefined');
  assert.equal(resB1.value.data[0].hdr, 'undefined');
  assert.equal(resB1.value.data[0].key, 'val-B');
  assert.equal(activeFrames, 2);

  // 2. Both pluginA and pluginB now have hits >= 2 (warm); sweeping 10 cold tail plugins in maxSlots=5 must keep A & B!
  for (let i = 1; i <= 10; i++) {
    context.PrismEngine.load(
      `module.exports = { platform: 'Tail${i}', search() { return { data: [{ i: ${i} }] }; } };`,
      {},
      '0.12.1',
      `tail${i}:h1:v1`,
      5,
      false,
    );
  }
  assert.equal(activeFrames, 5, 'iframe count must be strictly bounded by maxSlots');
  assert.equal(context.PrismEngine.has('pluginA:h1:v1'), true, 'warm mainstream slot A must survive cold tail sweep');
  assert.equal(context.PrismEngine.has('pluginB:h1:v1'), true, 'warm mainstream slot B must survive cold tail sweep');

  // 3. Transient load (describe) destroys its iframe immediately before returning
  const framesBeforeDescribe = activeFrames;
  const descMeta = JSON.parse(context.PrismEngine.load(
    `window.__descTemp = 1; module.exports = { platform: 'DescOnly', search() {} };`,
    {},
    '0.12.1',
    'desc:h1:v1',
    5,
    true,
  ));
  assert.equal(descMeta.platform, 'DescOnly');
  assert.equal(activeFrames, framesBeforeDescribe);
  assert.equal(context.PrismEngine.has('desc:h1:v1'), false);

  // 4. evict(pluginPrefix) removes the slot and tears down its iframe
  assert.equal(context.PrismEngine.evict('pluginA'), 1);
  assert.equal(context.PrismEngine.has('pluginA:h1:v1'), false);
  assert.equal(activeFrames, framesBeforeDescribe - 1);
  assert.ok(totalCreatedFrames >= 13);
});
