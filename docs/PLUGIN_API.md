# PrismAura TV 插件开发参考（Plugin API Spec）

本文是 **PrismAura TV** 的插件接入规范，适用于希望迁移现有 MusicFree 插件或接入 Prism 扩展能力的插件作者与 AI 开发助手。本文描述客户端当前已上线行为，版本演进见 [变更记录](../CHANGELOG.md)；标准基线参考 [MusicFree 官方协议](https://musicfree.catcat.work/plugin/protocol.html)，完整类型定义见 [plugin-api.d.ts](plugin-api.d.ts)。

> 本文中的域名、ID、凭据与数据样例仅用于说明协议格式，不是音乐源或订阅。

## 目录

- [开发者与 AI Agent 必读：6 条硬约束](#开发者与-ai-agent-必读6-条硬约束)
- [1. 快速总览（元数据、废弃项与全量方法矩阵）](#1-快速总览元数据废弃项与全量方法矩阵)
  - [1.1 模块元数据、废弃字段与协议对照](#11-模块元数据废弃字段与协议对照)
  - [1.2 全量方法与能力位索引](#12-全量方法与能力位索引)
- [2. 运行时环境与资源边界](#2-运行时环境与资源边界)
  - [2.1 内置模块与精确版本](#21-内置模块与精确版本)
  - [2.2 网络、二进制与 Cookie 规则](#22-网络二进制与-cookie-规则)
  - [2.3 资源上限、超时预算与内部保留符号](#23-资源上限超时预算与内部保留符号)
- [3. 数据模型、分页、缓存与歌词契约](#3-数据模型分页缓存与歌词契约)
  - [3.1 实体字段与封面尺寸建议](#31-实体字段与封面尺寸建议)
  - [3.2 分页、空页自动续查与链接导入](#32-分页空页自动续查与链接导入)
  - [3.3 媒体解析、加密音频与 MediaSource.maxAge 缓存](#33-媒体解析加密音频与-mediasourcemaxage-缓存)
  - [3.4 歌词格式与双语／逐字合并规则](#34-歌词格式与双语逐字合并规则)
  - [3.5 安装、更新与订阅机制](#35-安装更新与订阅机制)
- [4. Prism 扩展协议 v1](#4-prism-扩展协议-v1)
  - [4.1 能力声明与收窄（capabilities）](#41-能力声明与收窄capabilities)
  - [4.2 音质与 MV 清晰度声明（supportedQualities / supportedVideoQualities）](#42-音质与-mv-清晰度声明supportedqualities--supportedvideoqualities)
  - [4.3 MV 解析与音视频合流（mvId + getMvSource）](#43-mv-解析与音视频合流mvid--getmvsource)
  - [4.4 详情补充与 VIP 标记](#44-详情补充与-vip-标记)
  - [4.5 热门搜索（getHotSearch）](#45-热门搜索gethotsearch)
  - [4.6 扫码登录（loginMethods / getLoginSession / pollLoginStatus）](#46-扫码登录loginmethods--getloginsession--pollloginstatus)
  - [4.7 账号信息展示（getAccountInfo）](#47-账号信息展示getaccountinfo)
  - [4.8 账号歌单与个性化推荐（getUserPlaylists / getDailyRecommendations / getPersonalRadar）](#48-账号歌单与个性化推荐getuserplaylists--getdailyrecommendations--getpersonalradar)
- [5. 最小可运行模板（Chrome 66）与上线自检清单](#5-最小可运行模板chrome-66与上线自检清单)
- [附录：宿主内置播放增强（非插件 API）](#附录宿主内置播放增强非插件-api)
- [致谢](#致谢)

---

## 开发者与 AI Agent 必读：6 条硬约束

在编写或修改任何插件代码前，必须确认满足以下 6 条底线：

1. **Chrome 66 语法底线**：插件源码由设备 Android System WebView 原样解析，**不做转译**。电视设备普遍运行老版本 WebView（如 Android 9 自带 Chrome 66），使用可选链 `?.`、空值合并 `??`、BigInt 字面量（`1n`）等新语法会直接解析失败并导致整份插件无法加载。实例：[migu-source 歌词解密用了 BigInt，在 WebView 66 上加载失败](https://github.com/hebijunge/musicfree-plugins/issues/5)。
2. **无状态契约与 `describe` 沙箱隔离**：源码按 SHA-256 保存为应用私有执行副本，跨进程调用只传源码哈希、方法和参数。为避免重复编译大体积脚本，宿主在每个 WebView Worker 内通过不透明源子帧（opaque-origin `<iframe sandbox="allow-scripts">`）与独立 `MessageChannel` 维护多插件分段 LRU 常驻池，在同一「插件 ID + 源码哈希 + 用户变量」上下文内复用已加载模块；但多 Worker 并行、LRU 淘汰、源码更新、变量／登录态变更、取消、超时或达到复用上限时均会重建全新沙箱，因此**插件仍必须按无状态契约编写，严禁依赖模块级变量跨调用存续**，也不得因复用产生跨调用状态污染。安装或更新时宿主先以 `describe` 在独立沙箱执行脚本提取元数据（绝不复用为常驻上下文），此时 `env.getUserVariables()` 返回空对象，**禁止发起任何网络请求**且 Cookie 模块操作会报错——`describe` 不得依赖网络、用户配置或登录态。
3. **实体标识与私有字段自洽**：实体统一按「本机插件 ID + `id`」识别（仅 `id` 缺失或为空时回退原始数据／标题）；`primaryKey` 已废弃，每首独立曲目必须拥有唯一 `id`。宿主会完整保留并原样传回所有插件自定义字段，但**插件自身在 `getUserPlaylists`、`getDailyRecommendations`、`getPersonalRadar` 等各入口返回的条目必须带齐其 `getMediaSource` / `getPlaylistInfo`（或 `getMusicSheetInfo`）所依赖的全部私有字段**（如 `_src`、`_ssrc`、`_srcOrder`）。
4. **分页契约**：所有分页接口 `page` 从 **1** 开始，`isEnd` 省略按 `true` 处理。插件过滤后即便当前页为空，只要上游未到末页就必须返回 `{ isEnd: false, data: [] }`（详情接口为 `musicList: []`），不可把空页直接标为末页。
5. **解析缓存仅由 `MediaSource.maxAge` 控制**：已废弃的插件级 `cacheControl` 与 HTTP `Cache-Control` 响应头均被完全忽略；`maxAge` 省略或非法时默认缓存 **600 秒**，含 `ekey` / `cek` 解密密钥的结果**永不缓存**。
6. **`getAccountInfo` 仅用于展示**：账号状态、会员权益与等级绝不作为播放、音质或调用门禁。`getUserPlaylists`、`getDailyRecommendations`、`getPersonalRadar` 在未登录或会话失效时应直接 `throw new Error('...')`，宿主原样展示错误文案，不做静默空列表回退。

---

## 1. 快速总览（元数据、废弃项与全量方法矩阵）

### 1.1 模块元数据、废弃字段与协议对照

插件以 CommonJS 形式交付，推荐 `module.exports = { ... }`，也接受编译后挂在 `module.exports.default` 上的对象。`platform` 必须为非空字符串。使用 TypeScript 或 ESM 编写时，请预先打包为 CommonJS，宿主不直接解析原生 `import` / `export default`。

| 字段 | 类型 | 状态 | 说明 |
| --- | --- | :---: | --- |
| `platform` | `string` | 必填 | 非空插件名称；跨进程与界面识别基础 |
| `author` / `version` / `description` | `string` | 可选 | 作者、版本号（建议 SemVer，用于更新降级保护）与简介 |
| `srcUrl` | `string` | 可选 | 更新地址；相对路径按最初安装地址解析，缺省使用安装地址 |
| `supportedSearchType` | `('music' \| 'artist' \| 'album' \| 'playlist' \| 'sheet' \| 'lyric')[]` | 可选 | 歌单搜索同时接受 MusicFree 1.0 `'playlist'` 与旧名 `'sheet'`；未声明时允许常规目录搜索类型（`music / artist / album / playlist / sheet`），**`'lyric'` 必须显式声明**才会参与宿主歌词搜索 |
| `supportedQualities` | `string[]` | Prism 扩展 | 可选音质档位，缺省回退 `low / standard / high / super` |
| `supportedVideoQualities` | `Array<string \| VideoQualityDescriptor>` | Prism 扩展 | 声明 MV 可选清晰度档位 |
| `userVariables` | `{ key, title?, name?, hint? }[]` | 可选 | 配置字段；展示名优先 `name`，其次 `title`，再次 `key`；`hint` 为输入提示 |
| `hints` | `{ importPlaylist?, importMusicSheet?, importMusicItem?, search? }` | 可选 | 纯文本提示数组；导入分组用于导入弹窗和音源信息，`search` 仅在音源信息展示 |
| `loginMethods` | `{ key: string; name: string }[]` | Prism 扩展 | 扫码登录可选出码方式 |
| `capabilities` | `CapabilityOverrides` | Prism 扩展 | 仅用于将空实现接口设为 `false` 关闭，不能用 `true` 启用缺失方法 |
| `appVersion` | `string` | **已废弃** | 完全忽略，不按 MusicFree 版本号限制插件加载 |
| `primaryKey` | `string[]` | **已废弃** | 不再读取或用于实体标识，统一按 `id` 识别（旧曲库升级自动无损迁移） |
| `cacheControl` | `'cache' \| 'no-cache' \| 'no-store'` | **已废弃** | 跟随 MusicFree Desktop 完全忽略，请改用 `MediaSource.maxAge` |

用户变量通过 `env.getUserVariables()` 读取。配置键名包含 `password`、`cookie`、`token`、`secret` 等敏感词时界面会遮罩展示；遮罩不意味着变量已加密，见 [安全说明](../SECURITY.md)。

> [!WARNING]
> **废弃项（Deprecated）与旧版兼容项（Legacy）速查提醒——新插件与后续维护请一律使用右侧现行标准：**
>
> | 类别 | 旧写法／废弃字段 | 宿主当前处置 | 现行推荐标准 |
> | :---: | --- | --- | --- |
> | 🚫 **已废弃（忽略）** | 顶层 `appVersion`、`primaryKey`、`cacheControl` | **完全忽略，写了不生效** | 实体唯一 `id` + `MediaSource.maxAge` |
> | 🚫 **已废弃（忽略）** | `getLyric()` 返回值中的 `lrc`（URL 字符串） | **不读取**（`song.lrc` 仅接受内嵌文本） | 在 `getLyric()` 中返回 `lines` + `rawLrc` |
> | ⚠️ **旧格式兼容** | 往 `getLyric().rawLrc` 直接塞 QRC / YRC 毫秒逐字文本 | 虽可回退解析，但会导致 MusicFree 1.0.0 等行级宿主乱码 | `rawLrc` 保持标准 `[mm:ss.xx]` LRC，逐字放进 `lines`（见 §3.4.1） |
> | ⚠️ **旧命名兼容** | `getMusicSheetInfo`、`importMusicSheet`、`getRecommendSheetTags`、`getRecommendSheetsByTag`、`sheetItem`、`hints.importMusicSheet`、搜索类型 `'sheet'` | 双兼容保留；新旧并存时优先调用新名 | MusicFree 1.0+ `playlist` 命名（`getPlaylistInfo`、`importPlaylist`、`getRecommendPlaylistTags`、`getRecommendPlaylistsByTag`、`playlistItem`、`hints.importPlaylist`、`'playlist'`） |
> | ⚠️ **旧回退字段** | `MusicItem.rawLrc` / `MusicItem.lrc`、`MediaSource.userAgent` | 作为缺省回退继续兼容 | 独立实现 `getLyric(song)`、使用 `headers['user-agent']` |

**MusicFree 协议演进与兼容细节：**
- **`playlist` 与 `sheet` 双协议优先级与映射（MusicFree 1.0.0+）**：当插件同时导出新旧方法时，宿主遵循 MusicFree 1.0.0 优先调用新的 `playlist` 系列方法；调用 `search(query, page, type)` 与 `getHotSearch(type)` 查询歌单时，宿主依据插件声明的 `supportedSearchType` 决定传参（仅声明 `'playlist'` 时传 `'playlist'`，声明包含 `'sheet'` 时传 `'sheet'`；若省略 `supportedSearchType`，当插件导出了任一 `playlist` 系列方法时传 `'playlist'`，否则传 `'sheet'`）。
- **结构化逐字歌词标准对齐（MusicFree 1.0.1+，[官方文档](https://musicfree.catcat.work/plugin/protocol.html#structured-lyric) / [`maotoumao/MusicFree#706`](https://github.com/maotoumao/MusicFree/issues/706)）**：宿主在 `env.capabilities` 中注入静态冻结的 `{ structuredLyric: true }`，并支持 `getLyric` 返回 `{ lines?, rawLrc?, translation?, romanization? }`（含逐字 `RawLyricSegment[]`、对唱 `voice` 与背景和声 `isBackground`）。插件检测到 `env && env.capabilities && env.capabilities.structuredLyric` 时返回结构化 `lines`，同时将 `rawLrc` 保持为标准 `[mm:ss.xx]` LRC，即可一份代码无冲突兼容旧版 MusicFree 1.0.0、MusicFree 1.0.1+ 与 PrismAura TV（详见 §3.4）。
- **有意忽略的标准接口**：`getMusicInfo(item)`（不单独补全单曲详情，必要字段随列表返回）、`getMusicComments(item)`（TV 不提供评论界面）。PrismAura TV 也不提供 WebDAV 接入。
- **明确不支持项**：`webdav`、任意 React Native / Node 原生模块（内置表之外的 `require` 直接报错）；加密 QRC、QRC XML 容器与加密 KRC（需插件自行解密／提取／转换）。

### 1.2 全量方法与能力位索引

✅ 标准支持　⚠️ 部分支持　🧩 Prism 扩展 v1。所有接口均由插件自行决定是否实现，宿主不会伪造缺失能力；首次加载或更新脚本时识别能力，已有插件新增方法后需更新脚本刷新元数据。

| 方法与参数 | 来源 | 能力键（可 `false` 关闭） | 前置依赖 | 返回值与宿主用途 |
| --- | :---: | --- | --- | --- |
| `search(query, page, type)` | ✅ 标准 | `search`（不可关闭） | 无 | `{ data: Entity[], isEnd? }`；按 `supportedSearchType` 提供歌曲／歌手／专辑／歌单搜索（歌单按插件声明传 `'playlist'` 或 `'sheet'`）。`'lyric'` 返回歌曲候选，见 §3.4 |
| `getMediaSource(song, quality)` | ✅ 标准 | `media`（不可关闭） | 无（方法缺失时读分音质直链或通用直链） | `{ url, quality?, headers?, userAgent?, maxAge?, loudness?, peak?, ekey?, cek? } \| null`；音频流解析、响度元数据与缓存控制 |
| `getLyric(song)` | ✅ 标准 | `lyric`（可关闭） | 无（原曲可回退内嵌歌词） | `{ lines?, rawLrc?, translation?, romanization? } \| null`；优先采用 MusicFree 1.0.1+ 结构化 `lines`，回退兼容标准 LRC / 增强 LRC / YRC / QRC 明文 / TTML / 无时间轴纯文本 |
| `getRecommendPlaylistTags()` / `getRecommendSheetTags()` | ✅ 标准 | `recommendTags` / `recommendPlaylistTags`（可关闭） | 可选分类 | `{ pinned?: Tag[], data?: TagGroup[] }`；推荐分类栏优先展示 `pinned` 置顶项，不足再按场景补位，溢出项置顶于「全部分类」（同时存在时优先 `getRecommendPlaylistTags`） |
| `getRecommendPlaylistsByTag(tag, page)` / `getRecommendSheetsByTag(tag, page)` | ✅ 标准 | `recommendSheets` / `recommendPlaylists`（可关闭） | 需同时具备 `sheetInfo` 才列入推荐选源 | `{ data: Entity[], isEnd? }`；首页与发现页推荐歌单（同时存在时优先 `getRecommendPlaylistsByTag`） |
| `getTopLists()` | ✅ 标准 | `topLists`（可关闭） | 需与 `topDetail` 同时具备 | `{ title: string, data: Entity[] }[]`；分组榜单入口 |
| `getTopListDetail(item, page)` | ✅ 标准 | `topDetail`（可关闭） | 需与 `topLists` 同时具备 | `{ musicList: MusicItem[], isEnd?, topListItem? }`；详情按页追加曲目，`topListItem` 可补充榜单信息，原榜单标识保持不变 |
| `getAlbumInfo(item, page)` | ✅ 标准 | `albumInfo`（可关闭） | 无 | `{ musicList, isEnd?, albumItem?, albumInfo? }`；专辑详情与首屏补充 |
| `getPlaylistInfo(item, page)` / `getMusicSheetInfo(item, page)` | ✅ 标准 | `sheetInfo` / `playlistInfo`（可关闭） | 无 | `{ musicList, isEnd?, playlistItem?, sheetItem? }`；歌单详情与首屏补充（优先 `getPlaylistInfo` / `playlistItem`；供推荐歌单与账号歌单复用） |
| `getArtistWorks(item, page, type)` | ✅ 标准 | `artistWorks`（可关闭） | 无 | `{ data, isEnd?, artistInfo? }`；`music` 与 `album` 均支持分页加载 |
| `importPlaylist(urlLike)` / `importMusicSheet(urlLike)` | ✅ 标准 | `importSheet`（不可关闭） | 无 | MusicFree 标准返回 `MusicItem[]`；PrismAura 也识别歌单名称与封面（见 §3.2）。新旧方法并存时优先 `importPlaylist` |
| `importMusicItem(urlLike)` | ✅ 标准 | `importItem`（不可关闭） | 无 | `MusicItem`；导入为单曲本机歌单 |
| `getMvSource(song, quality?)` | 🧩 扩展 | `mvSource`（可关闭） | 歌曲含非空 `mvId` | `MediaSource \| null`（支持 `audioUrl` DASH 音视频合流、备用链与清晰度） |
| `getHotSearch(type)` | 🧩 扩展 | `hotSearch`（可关闭） | 无 | `Array<HotSearchItem \| string>`；搜索页按类型展示热门建议（歌单类型按插件声明传 `'playlist'` 或 `'sheet'`） |
| `getLoginSession(method)` + `pollLoginStatus(session)` | 🧩 扩展 | `loginQr`（可关闭） | 两个方法必须同时实现 | `ScanSession` / `ScanStatus`；TV 与手机 H5 扫码登录 |
| `getAccountInfo()` | 🧩 扩展 | `accountInfo`（可关闭） | 无 | `AccountInfo \| null`；严格仅用于展示登录态、资料、等级与会员权益 |
| `getUserPlaylists(page)` | 🧩 扩展 | `userPlaylists`（可关闭） | 需同时具备 `sheetInfo` 才显示入口 | `{ data: Entity[], isEnd? }`；只读账号歌单列表，点击走 `getPlaylistInfo` / `getMusicSheetInfo` |
| `getDailyRecommendations(page?)` | 🧩 扩展 | `dailyRecommend`（可关闭） | 无 | `{ data: MusicItem[], isEnd? }`；只读每日推荐曲目 |
| `getPersonalRadar(page)` | 🧩 扩展 | `personalRadar`（可关闭） | 无 | `{ data: MusicItem[], isEnd? }`；只读私人雷达推荐曲目，支持首屏预热与尾端自动续曲 |

---

## 2. 运行时环境与资源边界

### 2.1 内置模块与精确版本

下表为 PrismAura 运行时当前锁定的内置模块版本（随 lockfile 与 APK 第三方声明更新，不等同于 MusicFree 的打包版本）。`require` 仅接受下表模块名及单列的 Cookie 兼容适配名；请求其它模块会直接抛出错误。

| 插件可 `require` 的名称 | 版本 | 说明 |
| --- | --- | --- |
| `axios` | `1.21.0` | 通过宿主原生网络桥发起请求 |
| `crypto-js` | `4.2.0` | JS 加解密工具 |
| `dayjs` | `1.11.4` | 日期时间处理 |
| `big-integer` | `1.6.51` | 大整数运算 |
| `qs` | `6.17.1` | 查询字符串／表单序列化 |
| `he` | `1.2.0` | HTML 实体编解码 |
| `cheerio` | `1.0.0-rc.12` | HTML 解析 |

- **`@react-native-cookies/cookies` 兼容适配**：客户端未打包 React Native 或完整的 `@react-native-cookies/cookies` 包，仅为兼容现有插件提供同名的有限桥接适配；这不代表支持其它任何 RN 模块。
- **标准库兼容**：插件沙箱在加载脚本前通过内置的 `core-js` 补齐缺失的 `Object.fromEntries`、`Object.hasOwn`、数组的 `flat` / `flatMap` / `at`、字符串的 `at` / `replaceAll` / `matchAll`、`Promise.allSettled`、`Promise.any` 和 `AggregateError`。插件直接调用即可，无需也不能 `require('core-js')`。这不会转译新版语法或提供原生 `BigInt`。
- **全局注入与 `env.capabilities`**：运行环境注入 `env`、`process`（`0.11.10`，其中 `process.env === env`）及全局 `fetch`。`env.capabilities` 为静态冻结的宿主协议能力对象 `{ structuredLyric: true }`（与用户设置无关，严格模式下对 `env.capabilities = ...` 防御式赋值静默忽略而不抛错；因 Chrome 66 语法约束，请用 `env && env.capabilities && env.capabilities.structuredLyric` 读取，**切勿使用 `?.`**）。`esbuild 0.28.2` 仅用于宿主打包运行时，不提供给插件。

### 2.2 网络、二进制与 Cookie 规则

`axios` 和全局 `fetch` 共享宿主原生网络桥，支持 `GET` / `HEAD` / `POST` / `PUT` / `PATCH` / `DELETE`，不会使用 WebView 的直接跨源网络请求。

- **二进制类型**：请使用 `ArrayBuffer`、`Uint8Array` 或 `DataView`；运行环境**不提供** Node.js `Buffer`。
- **`axios` 行为**：支持常用配置、请求头、状态校验与 `arraybuffer`；最终重定向地址可从 `response.request.res.responseUrl` 获取。
- **`fetch` 行为**：接受 URL 和 `method`／`headers`／`body`／`signal` 等常用参数；返回 `ok/status/statusText/url`、headers 的 `get`/`has`/`forEach`/`entries`/`keys`/`values`/`Symbol.iterator`/`getSetCookie`，以及 `text`/`json`/`arrayBuffer`/`clone`。4xx/5xx 正常 resolve；二进制经桥按字节返回。不提供完整 Request/Response 流、FormData/Blob 上传和运行中的 AbortSignal 取消（只在开始前检查 `aborted`）。其它浏览器 API 不能据此假定存在。
- **Cookie 桥接**：`@react-native-cookies/cookies` 提供 Promise 形式的 `get(url)`、`set(url, cookie)`、`setFromResponse(url, header)`、`clearAll()`、`flush()`（`flush` 返回成功，兼容前导点号 `domain`；未实现其它 RN Cookie 方法）。Cookie 按插件隔离存储；同源请求传入显式 `Cookie` 请求头时会与宿主 `CookieJar` 自动合并（非空显式值覆盖同名罐内项，形如 `MUSIC_U=` 的空占位符保留罐内已有非空登录态），跨域重定向则会直接剥离 `Cookie` 请求头，请勿依赖自定义鉴权头跨域转发。

### 2.3 资源上限、超时预算与内部保留符号

| 项目 | 当前限制 |
| --- | --- |
| 插件脚本文件 | 单份上限 **1 MiB** |
| 订阅清单文件 | 上限 **384 KiB**；单订阅包含 **1～200** 个插件条目 |
| 原生 HTTP 请求体／响应体 | 各上限 **4 MiB**；单次请求超时 **1～30 秒** |
| 普通插件方法预算 | 默认 **35 秒**（不含等待并发执行槽的排队时间） |
| 歌单导入预算 | `importPlaylist` / `importMusicSheet` **180 秒**；`importMusicItem` 使用普通 35 秒预算 |
| 并发执行 worker | 按设备规格自动选择 **1～4** 个，可在播放设置调整 |
| 运行时 JS 目标 | **Chrome 66**；插件源码由设备原生 JS 引擎直接解析 |

> **内部保留符号**：`describe`、能力位（如 `importItem`、`loginQr`、`hotSearch`、`accountInfo`、`userPlaylists`、`dailyRecommend`、`personalRadar`）以及 `PrismBridge` 均属于宿主内部机制，不是插件应自行调用的 API。运行环境在插件进程中复用且不提供针对恶意代码的强隔离，仅应加载可信插件，参见 [安全说明](../SECURITY.md)。

---

## 3. 数据模型、分页、缓存与歌词契约

### 3.1 实体字段与封面尺寸建议

| 实体类型 | 常用字段 | 说明 |
| --- | --- | --- |
| 歌曲 (`MusicItem`) | `id`、`title`、`artist`、`album`、`artwork`、`duration`（**秒**）、`alias?`、`qualities?`、`url?`、`rawLrc?`、`lrc?` | 按 Prism 的扩展约定，没有固定结束时间的直播流将 `duration` 设为负数。播放器显示「直播」，隐藏计时和进度滑块，禁用跳转，重新连接时从直播默认位置开始。现场录音填写实际时长，歌名中的 `Live` 不会触发直播模式。未知时长使用 `0` 或省略。直播流提供 ICY `StreamTitle` 时，播放页和手机遥控会随播更新节目标题，队列和收藏保留原台名。封面兼容 `coverImg` 回退，可选 Prism 字段见 §4.3 / §4.4 |
| 歌手 (`Entity`) | `id`、`name`、`avatar`、`description`、`fans?`、`worksNum?` | 展示名兼容 `title` / `name` |
| 专辑 (`Entity`) | `id`、`title`、`artist`、`artwork`、`date`、`worksNum`、`description` | 封面兼容 `coverImg` 回退 |
| 歌单 (`Entity`) | `id`、`title`、`artwork`、`description`、`worksNum` | 封面兼容 `coverImg` 回退；缺失字段不展示、不伪造 |

- **封面尺寸建议**：`artwork` / `avatar` 推荐在搜索、榜单与歌单结果中统一返回 **500×500 以上**（如 500–800px 或原图），无需针对手机与 TV 做分支。客户端会在列表页自动按缩略图采样解码，仅在播放页、画框与详情头图按大屏尺寸渲染；返回 `120×120` 等小尺寸缩略图在大屏放大后会明显发虚。
- **实体标识与无损迁移**：实体统一按「本机插件 ID + `id`」识别（仅当 `id` 缺失或为空时才回退至实体原始数据／标题）。**`primaryKey` 已废弃**，不同 `id` 的曲目（例如 B 站多 P 视频）即使共享其它字段（如 `bvid`）也不会被合并，因此插件应确保每首独立曲目拥有唯一 `id`。从旧版升级时，曲库、播放恢复快照、常听歌手及换源记忆中的历史复合键会自动无损迁移，不会丢失已有条目。

### 3.2 分页、空页自动续查与链接导入

- **分页与空页自动续查**：分页从 **1** 开始，`isEnd` 缺省按 `true` 处理。搜索（含歌词候选）、推荐歌单、榜单详情、歌曲详情及账号内容接口在遇到空页且 `isEnd: false` 时会自动续查：单源单次加载最多连续查询 **5 页**，获得执行槽后共享 **35 秒**预算（排队等待不计入），达到页数上限后若仍未结束，允许用户手动继续加载。搜索按音源分别记录实际页码，避免跳页后重复或遗漏。榜单预览只请求第一页，详情页可继续加载。每页最多读取 5000 首榜单歌曲、100 个推荐歌单或 100 个歌词候选。
- **插件单页读取上限**：搜索每个音源每页最多 **100** 项。歌手的专辑列表（`getArtistWorks(..., 'album')`）每页最多 **200** 项。歌单、专辑和歌手作品中的曲目（`getArtistWorks(..., 'music')` 等）每页最多读取 **5000** 首。请按实际页码和 `isEnd` 分页，追加页没有新曲目时宿主会停止翻页。
- **手机遥控**：上述曲目详情按歌曲标识去重，每个列表累计最多 **5000** 首。电视每批向手机返回最多 **500** 首，这个批次大小与插件的分页大小无关。
- **播放全部**：电视和手机遥控都先播放已加载的详情曲目。若还有后续曲目，宿主最多再加载 **5** 批，队列达到 **300** 首后停止后台补充。已加载超过 300 首时，已有曲目全部保留。
- **详情首屏合并优先级**：专辑优先合并 MusicFree 标准的 `albumItem`（Prism 补充字段 `albumInfo` / `artistInfo` 仅补充标准字段未提供的信息，同名字段以标准字段为准）；歌单优先合并 `playlistItem`，缺省时回退合并 `sheetItem`，且合并时**始终保留请求歌单原本的非空 `id`**，避免响应省略或改写 `id` 破坏实体标识。
- **链接导入规则**：
  - 未显式指定音源时，宿主先尝试匹配目标平台的已启用插件，再依次尝试其它具备导入能力的插件；若用户显式指定了某个音源，则优先调用该音源，失败时仅在**同平台**其他具备导入能力的已启用音源间回退。同一插件先尝试歌单导入（优先 `importPlaylist`，回退 `importMusicSheet`），再尝试 `importMusicItem`，首个返回歌曲的结果胜出，单曲也会保存为本机歌单。
  - 每次导入最多保存 **5000** 首，导入结果只保存在本机，**不写回平台账号**；短链、编号或私有链接能否解析由插件负责。
  - 为兼容 MusicFree，建议 `importPlaylist` / `importMusicSheet` 返回 `MusicItem[]`。PrismAura 会在 JSON 序列化前读取数组自身的字符串属性 `title` 和 `artwork`，例如 `return Object.assign(songs, { title, artwork })`。不要先做 JSON 往返转换，否则数组的附加属性会丢失。也兼容对象格式 `{ musicList: MusicItem[], title?, artwork? }`。这两种元数据写法均为兼容扩展，其他宿主未必支持。
  - 电视和手机遥控页均优先使用手填名称，其次使用 `title`（最长 60 个 UTF-16 代码单元），最后按音源名自动命名。封面请提供可直接访问的公网 HTTP(S) 域名链接（最长 2048 字符，无需登录、不跳转）。封面缺失或加载失败时回退到歌曲封面。歌单保留本机独立 ID，曲目数以实际保存的歌曲为准。

### 3.3 媒体解析、加密音频与 `MediaSource.maxAge` 缓存

- **基础解析与回退**：默认音质参数为 `low` / `standard` / `high` / `super`（扩展音质声明见 §4.2）；仅当插件未实现 `getMediaSource` 时，宿主先读取 `song.source[quality].url` 或 `song.qualities[quality].url`（并保留该档位附带的 `headers` / `userAgent` / `loudness` / `peak`），再回退到 `song.url`，仅接受有效 HTTP(S) 直链。需要鉴权请求头时请实现该方法。方法已实现但返回空值或报错时，宿主按取流失败处理，避免绕过插件的授权判断。
- **响度元数据与音量均衡（MusicFree #748）**：`getMediaSource` 返回对象及 `MusicItem.source[quality]`（兼容 `MusicItem.qualities[quality]`）均支持两个平台无关的可选测量字段：
  - `loudness?: number`：整首原始声道布局的积分响度，单位 **LUFS**（ITU-R BS.1770），宿主接收范围为 **`-70`～`0`**（越界按未知处理）。
  - `peak?: number`：全部声道整首范围内的最大绝对峰值，单位 **dBFS**（优先 true peak，无则可用 sample peak），宿主接收范围为 **`-60`～`+6`**（`0` 表示满幅有效值；越界按未知处理）。
  - **填写约定**：仅填客观测量绝对值，不填相对增益或 0～1 线性峰值；拿不到绝对值时省略该字段，不要用 `0` 占位；两个字段可只填其一（仅给 `peak` 时宿主仍可用于防削波）。未提供时播放器会自动回退解析音频流内嵌的 `R128_TRACK_GAIN` / `REPLAYGAIN_TRACK_GAIN` / `iTunNORM` 标签。
- **加密音频（Prism 扩展）**：
  - **QMC2**：通过与 `url` 同级的顶层字符串 `ekey` 返回密钥；请求头与密钥均按歌曲维度传递。
  - **单密钥 CENC（ClearKey）**：通过顶层字符串 `cek` 提供 16 字节内容密钥（接受 32 位十六进制、Base64 或 Base64URL），与 `ekey` **互斥**。音频可返回带 Common System PSSH 的分片 MP4，或带 ClearKey 兼容初始化数据与 KID 的 DASH MPD（`.mpd`）地址，播放器以本地密钥响应设备 ClearKey 请求。普通音频省略密钥字段即可。
- **播放解析缓存（`MediaSource.maxAge`）**：插件级 `cacheControl` 已废弃并被完全忽略，宿主也**不读取 HTTP `Cache-Control` 响应头**。播放解析缓存完全由 `getMediaSource` 返回对象中的 `maxAge?: number`（单位：**秒**）决定：

| `MediaSource.maxAge` | 播放解析缓存行为 |
| --- | --- |
| `maxAge > 0` | 缓存解析结果（URL 与请求头）`maxAge` 秒；过期后自动清除并重新调用 `getMediaSource` |
| `maxAge === 0` | 不缓存；每次重新调用 `getMediaSource`，并清除同键已有缓存 |
| `maxAge < 0`（如 `-1`） | 永久缓存，直到发生强制刷新、插件脚本或配置变更、缓存容量淘汰或插件重置 |
| 省略 / `null` / 非有限数字 | 默认缓存 **600 秒（10 分钟）** |

缓存边界规则：
- **解密密钥永不缓存**：包含 `ekey` 或 `cek` 的解析结果不会被缓存。
- **失效地址与强制刷新**：当前播放或下一首预加载收到 HTTP 403、404 或 410 时，宿主按曲目、请求音质和失败 URL 清理缓存，保留同一缓存键下已经更新的地址。强制刷新时会绕过缓存重新调用 `getMediaSource`。
- **缓存键与容量**：缓存键包含插件 ID、源码、配置、歌曲标识与音质，脚本或配置变化后不复用旧结果。最多保留 **128** 条，单条缓存 JSON 上限 **64 KiB**。该缓存仅保存 URL／请求头而不下载音频，**不代表支持离线听歌**；短时效防盗链地址应显式设置较小的 `maxAge` 或 `0`。

### 3.4 歌词格式与双语／逐字合并规则

原曲优先调用 `getLyric(song)`。方法缺失、调用失败或没有可用歌词时，可回退到原曲内嵌的 `song.rawLrc` 或 `song.lrc` 文本。插件需自行下载歌词文件并返回正文。

直播流（`duration < 0`）仅自动读取当前插件提供的歌词或内嵌歌词，不用台名或 ICY 节目标题向其他音源搜索歌词。手动搜索仍然可用。

**歌词搜索**采用 [MusicFree 的搜索协议](https://musicfree.catcat.work/plugin/protocol.html#搜索-search)。插件需同时提供 `search` 和 `getLyric`，并**在 `supportedSearchType` 中显式包含 `'lyric'`**（未声明 `supportedSearchType` 的旧插件不会参与歌词搜索）。此类型用于播放中的歌词选择，普通搜索和热搜分类保持不变。

- `search(query, page, 'lyric')` 返回 `{ data: MusicItem[], isEnd?: boolean }`。每项需有非空 `id` 和 `title`，建议提供 `artist`、`album`、`duration`（秒）。取词时宿主将选中的完整候选传回同一插件的 `getLyric(candidate)`，包括其私有字段。
- 手动搜索可从 TV 播放页「更多 → 歌词 → 搜索歌词」或手机遥控「播放与歌词 → 搜索歌词」进入。默认填入歌名，用户可编辑关键词、选择音源和翻页。选中后仅替换本次播放的歌词，取词失败保留已有歌词。TV 可在「歌词来源」恢复自动选择，加载失败或无结果时也可手动重新获取。
- 「跨插件搜索歌词」默认关闭，独立于「补充词库」。开启后，主源未命中、失败或等待超过 2.5 秒时启动备选查找。慢主源仍可继续返回，先获得有效歌词的一方胜出。自动查找向其他已启用的歌词插件发送别名或歌名，逐个尝试，每个插件最多 5 秒，合计最多 15 秒。宿主在本机核对歌名或别名、歌手，并要求至少能核对专辑或时长。双方都提供专辑时须匹配，都提供时长时相差不得超过 3 秒。

#### 3.4.1 标准结构化／逐字歌词（MusicFree 1.0.1+ 推荐首选）

PrismAura TV 支持 MusicFree 1.0.1+ 的结构化歌词规范（[`maotoumao/MusicFree#706`](https://github.com/maotoumao/MusicFree/issues/706)）：宿主通过 `env.capabilities` 声明 `{ structuredLyric: true }`，插件在 `getLyric(song)` 中通过 `lines` 返回与平台私有格式无关的结构化逐字／逐行数据，同时保持 `rawLrc` 为标准 `[mm:ss.xx]` 行级 LRC，从而避免在仅支持标准 LRC 的宿主（如 MusicFree 1.0.0）上产生 QRC/YRC 乱码。

```js
// Chrome 66 兼容写法（请勿使用 env?.capabilities?.structuredLyric）
var supportsStructured = !!(env && env.capabilities && env.capabilities.structuredLyric);
// 返回形状参考 docs/plugin-api.d.ts 中的 LyricSource / RawLyricLine / RawLyricSegment：
// {
//   rawLrc: '[00:01.00]Hello world',        // 建议保留标准 LRC 作为旧宿主与异常回退兜底
//   translation: '[00:01.00]你好世界',      // 可放在顶层，也可逐行写入 line.translation
//   romanization: '[00:01.00]he lo',        // 音译／罗马音，同样支持顶层或行内
//   lines: supportsStructured ? [
//     {
//       start: 1000,
//       end: 2500,                          // 未知真实结束时刻时省略，切勿用下一句 start 凑数
//       original: [
//         { start: 1000, end: 1700, text: 'Hello ' },
//         { start: 1700, end: 2500, text: 'world' }
//       ],
//       voice: 'v1',                        // 可选：对唱歌手不透明标识（1..100 字符）
//       isBackground: false                 // 可选：true 表示和声／背景人声
//     }
//   ] : undefined
// }
```

结构化歌词校验、降级与合并规则（含 TV 端显示策略与体量限制）：
- **优先级与空值回退**：当 `lines` 校验后存在至少一行有效正文时，宿主优先采用 `lines`（此时允许省略 `rawLrc`，但建议保留标准 LRC 供旧宿主兜底；跨进程 IPC 超过 **128 KiB** 时自动走私有临时文件传输，单次返回硬上限 **2 MiB**）。若 `lines` 缺失、为空或整体超限失效，宿主自动回退解析顶层 `rawLrc` + `translation` + `romanization`。
- **毫秒时间轴与不修复降级**：`start` / `end` 一律为从曲目 `0ms` 起算的非负整数毫秒（插件须先行算入 `[offset:]`）；`start < 0` 或非有限数值的行会被丢弃，`end < start` 的结束时刻视为未知。`RawLyricSegment.text` 按数组顺序原样拼接（保留空格，宿主不自动插空格）；同一文本段内各非空片段的 `start` 必须单调不减（`>= line.start` 且不超过已知 `line.end`），否则该段自动**降级为拼接后的纯文本字符串**（保留整行显示，仅取消逐字动画）。
- **体量护栏**：单首最多 **3000** 行、累计最多扫描 **60000** 个原始片段、三类文本总长最多 **300000** 字符（超出任一上限则整体放弃 `lines` 回退 `rawLrc`）；单段最多 **300** 个片段、最多 **1000** 字符（超出则丢弃该文本段，原文被丢弃则整行丢弃）；整首保留有效片段超过 **20000** 个时，所有行自动降级为整行字符串。
- **对唱重叠（`voice`）与背景人声（`isBackground`）**：允许相邻行时间区间重叠或 `start` 相同，宿主按 `start` 稳定排序且**绝不按相同时间戳折叠合并**。`isBackground === true` 的和声／伴唱行不会抢占主唱当前行的滚动居中锚点，到点按自身起止区间以伴唱字号独立高亮（TV 显示策略为整首均标记 `isBackground` 时按普通主行展示）。
- **顶层 `translation` / `romanization` 自动合并**：译文与音译各自独立判定——只要 `lines` 中有任意一行已携带该字段，宿主即只采用行内数据；当所有行均未携带该字段且顶层提供了同名非空字符串时，宿主自动将其配入非背景行（顶层为带时间轴 LRC 时按 **300 毫秒**容差由近到远一对一贪心消费，同时间戳多行按出现顺序依次配给同起点对唱行；顶层为无时间标签纯文本时按非空行序号逐行配对）。

#### 3.4.2 存量文本歌词回退格式（`rawLrc` 旧格式兼容）

> [!CAUTION]
> **旧格式兼容警告（新插件与维护更新请勿再用）**：下方在 `rawLrc` 中直接解析 QRC 明文／YRC 的能力**仅面向历史存量插件与外部补充词库兼容保留**。直接向 `getLyric().rawLrc` 写入 `[0,1940](0,129)...` 会导致仅支持标准 LRC 的宿主（如 MusicFree 1.0.0）直接把毫秒标记当作正文乱码显示。**请始终将 `rawLrc` 保持为标准 `[mm:ss.xx]` 行级 LRC，并通过 §3.4.1 的 `lines` 返回逐字歌词。**

当插件未返回有效 `lines`（如旧版插件或外部补充词库）时，宿主从 `rawLrc` 解析歌词；是否启用逐字高亮取决于文本中的词级时间戳，不由歌曲所属平台决定。

| 格式 | 常见来源 | 当前回退支持 |
| --- | --- | --- |
| 普通 LRC | 通用，非平台专属 | 行级歌词（**推荐作为所有插件 `rawLrc` 的标准格式**） |
| 增强 LRC | 通用，非平台专属 | 含 `<mm:ss.xx>` 词级时间戳时逐字高亮 |
| QRC | QQ 音乐 | 兼容已解密并从 XML 容器提取后的明文正文（新插件请改走 `lines`） |
| KRC | 酷狗音乐 | 不直接支持密文；插件需自行解密并转换为结构化 `lines` 或标准 LRC |
| YRC | 网易云音乐 | 兼容逐字正文，不解析 JSON 元数据行（新插件请改走 `lines`） |
| TTML | [Apple Music](https://help.apple.com/itc/videoaudioassetguide/en.lproj/static.html)、[AMLL 国内社区](https://github.com/amll-dev/amll-ttml-db)（[W3C TTML1](https://www.w3.org/TR/ttml1/)） | 支持常见行级／逐字歌词、内嵌译文与注音 |

`rawLrc` 文本回退示例与规则：
- 普通 LRC：`[00:01.00]Hello world`
- 增强 LRC：`[00:01.00]<00:01.00>Hello <00:01.50>world<00:02.00>`（末尾空时间标记可表示最后一词结束）
- YRC（存量兼容）：`[1000,1000](1000,500,0)Hello (1500,500,0)world`
- QRC（存量兼容）：`[1000,1000]Hello (1000,500)world(1500,500)`
- YRC / QRC 中的词起点均为相对歌曲开头的绝对毫秒，时长为毫秒；`[offset:毫秒]` 同时调整行与词时间。请勿返回加密密文或 QRC XML 容器。
- TTML 文本支持 `<p>` 行、`<span>` 词时间、`begin`/`end`/`dur`，以及 Apple / AMLL 的 `x-translation`、`x-roman` 和按行 key 关联的元数据；Ruby 注音及背景人声降为附属文本；XML 禁止 DTD 与外部实体。
- 当 `rawLrc` 为无时间轴的纯文本时，TV 按行展示，沉浸模式可用上下键或触控滚动，不提供逐字进度和时间校准。普通 LRC 与无时间轴正文均可按非空行顺序配对纯文本译文和注音，同一句的多个时间戳共用对应附文。
- 在带时间戳的 `rawLrc` 路径下，双语／注音通过顶层 `rawLrc`、`translation` 与 `romanization` 按起点相差不超过 **150 毫秒**就近匹配；同一 `rawLrc` 内相同时间戳的多行文本会合并去重（优先以含词时间的一行为主行，其余附在下方，TV 最多显示 **3 行**附属文本）。如需保留同时间戳独立对唱行或背景和声，请使用 §3.4.1 的结构化 `lines`。

### 3.5 安装、更新与订阅机制

- **安装入口一致**：除在线 URL 与订阅清单外，手机遥控的音源页可直接导入本地 `.js / .mjs / .cjs` 插件脚本与 `.json` 订阅清单；判重、替换与更新规则与在线安装完全一致，不改变插件写法。
- **单层平铺与订阅管理分离**：已安装音源统一单层平铺展示，支持用户自定义音源优先级排序（同步生效于首页、发现、搜索与自动换源）；订阅地址独立收进「订阅源管理」，**删除订阅仅移除订阅链接记录，不会连带删除已安装的插件**。「全部更新」仅对当前已安装且未锁定版本的音源执行原地检查更新（不会重新装回用户已删除的订阅插件），拉取订阅清单内的新增插件由「同步订阅」独立触发。
- **元数据校验、版本保护与单源版本锁定**：更新下载新脚本后先在 `describe` 阶段加载元数据，失败则保留旧版。`srcUrl` 不改变本机插件 ID 与订阅归属。对于可比较版本号（支持主／次／修订号、预发布标识、构建元数据及短数字版本），较低版本拒绝降级覆盖，相同版本允许覆盖；无法解析的第三方版本字符串不做顺序判断。用户可对单个音源开启「锁定当前版本」以跳过后台自动更新、批量「全部更新」与「同步订阅」升级（仅对该音源手动执行「检查更新」时允许升级）。
- **自动更新默认关闭**：为避免后台静默覆盖可用插件，「自动更新已安装音源」默认关闭；用户手动开启后，约每 **12 小时**由联网后台任务检查已启用且未锁定的已安装音源，另有带 **6 小时**间隔的启动检查（自动避让冷启动续播）；单批更新允许部分成功，并非全批事务。同一订阅清单内变更新地址的同名插件会自动原位升级并保留原配置。

---

## 4. Prism 扩展协议 v1

以下为 PrismAura TV 识别的可选扩展约定，不作为 MusicFree 官方标准宣传；第三方生态中若存在同名接口，仍须按本文参数与返回形状核对。未实现任何扩展都不会妨碍标准能力使用。

### 4.1 能力声明与收窄（`capabilities`）

- **能力键 / 入口**：宿主默认根据导出函数自动探测能力，无需手写完整清单；仅需关闭空实现或占位函数时在 `capabilities` 中标为 `false`。
- **可关闭的 15 项能力键**：`recommendTags`（别名 `recommendPlaylistTags`）、`recommendSheets`（别名 `recommendPlaylists`）、`sheetInfo`（别名 `playlistInfo`）、`albumInfo`、`artistWorks`、`topLists`、`topDetail`、`lyric`、`mvSource`、`hotSearch`、`loginQr`、`accountInfo`、`userPlaylists`、`dailyRecommend`、`personalRadar`。上述三组歌单能力键中，任一别名设为 `false` 即可关闭对应能力。
- **契约规则**：
  - `capabilities` **只能收窄**（设为 `false`），不能凭 `true` 启用未实现的方法。
  - `loginQr: false` 隐藏扫码登录入口；`accountInfo: false` 隐藏账号状态卡片；`userPlaylists` / `dailyRecommend` / `personalRadar` 设为 `false` 隐藏对应账号内容入口（其中 `userPlaylists` 还要求同时具备 `sheetInfo`，即实现 `getPlaylistInfo` 或 `getMusicSheetInfo` 且未关闭）。
  - TV 音源列表展示主要能力，配置页与手机 H5 音源页展示完整能力标签（完整换行展示）；标签仅代表接口存在，不保证每首曲目均有对应数据，临时网络失败不等于永久不支持。

### 4.2 音质与 MV 清晰度声明（`supportedQualities` / `supportedVideoQualities`）

- **能力键 / 入口**：模块顶层数组 `supportedQualities?: Quality[]` 与 `supportedVideoQualities?: Array<string | VideoQualityDescriptor>`；单曲可通过 `song.qualities` 对象的键集合进一步缩小该曲可选范围。
- **契约规则**：
  - 未声明 `supportedQualities` 时回退 MusicFree 常用四档 `low / standard / high / super`。
  - 宿主**不裁剪**插件声明的自定义档位（如 `96k`、`256k`、`master`）：数值码率 `(\d+)k` 自动按码率升序排列并格式化为 `<N> kbps`；常见高解析档位按 `flac → flac24bit → hires → dolby → atmos → atmos_plus → master` 排序；其余未知自定义键保持插件声明时的相对顺序。
  - 全局音质偏好（流畅／标准／高品质／无损优先）会自动映射到对应档位并向下依次降档尝试；若列表存在 `standard` 且尚未尝试则会追加兜底。声明档位不代表宿主已验证真实码率或账号权益。

### 4.3 MV 解析与音视频合流（`mvId` + `getMvSource`）

- **能力键 / 入口**：能力键 `mvSource`（可 `false` 关闭）；仅当歌曲含非空字符串 `mvId` 且插件实现 `getMvSource` 时显示 MV 入口。
- **接口签名**：
  ```ts
  getMvSource?(song: MusicItem, quality?: string): Awaitable<MediaSource | null>;
  ```
- **契约规则**：
  - 接入只需两步：歌曲有 MV 时返回非空 `mvId`（无 MV 时省略）；在 `getMvSource(song, quality?)` 中读取 `song.mvId` 并返回 `{ url, audioUrl?, headers?, userAgent?, backupUrls?, backupAudioUrls?, quality?, availableVideoQualities? }` 或 `null`。
  - **音视频分离合流（如 B 站 DASH）**：将纯视频流填入 `url`、伴音流填入 `audioUrl`（对应备用链 `backupUrls` / `backupAudioUrls`），宿主 ExoPlayer 会自动通过 `MergingMediaSource` 同步合流播放。
  - 默认在插件声明或返回的清晰度范围内优先选择 `1080p`（多清晰度时可在「更多」菜单无缝切换），主链失败时自动按 `backupUrls` 依次回退。
  - 地址需要实时解析或鉴权时由本方法完成并随 `headers` 一并返回，仅接受无内嵌用户名密码的 HTTP(S) 地址。续播位置按歌曲标识保存且打开时仅恢复一次（重新缓冲不跳回旧位置）；进入 MV 暂停音乐，退出按进入前状态决定是否恢复。

### 4.4 详情补充与 VIP 标记

- **能力键 / 入口**：附加在标准曲目或详情返回结构中的可选字段。
- **契约规则**：

| 字段／返回 | 含义与宿主行为 |
| --- | --- |
| `song.artistId` / `song.albumId` | 优先使用平台 ID 直接打开歌手／专辑详情；缺省时回退插件实体搜索 |
| `getArtistWorks(..., 'music').artistInfo` | 补充 `description`、`artwork`、`albumSize`、`musicSize` |
| `getAlbumInfo(...).albumInfo` | Prism 补充信息（含可选 `company`、`publishDate`、`publishTime`）；同名字段以标准 `albumItem` 为准 |
| `song.vip: true` | **严格仅用于展示 VIP 标记**；宿主绝不据此或根据凭据／Cookie 状态过滤歌曲或阻止解析 |

> 可播放性与过滤策略完全由插件与内容服务负责；凭据存在与否不代表实际登录、会员或播放授权。

### 4.5 热门搜索（`getHotSearch`）

- **能力键 / 入口**：能力键 `hotSearch`（可 `false` 关闭）；搜索页展示热门建议。
- **接口签名**：
  ```ts
  interface HotSearchItem {
    title: string;      // 必填显示名称
    keyword?: string;   // 确认搜索词；省略或为空时使用 title
    artwork?: string;   // HTTP(S) 歌手头像或内容封面，可省略
    subtitle?: string;  // 歌手、简介或真实榜单出处等纯文本辅助说明
  }
  getHotSearch?(type: SearchType): Awaitable<Array<HotSearchItem | string>>;
  ```
- **契约规则**：
  - 推荐使用 `HotSearchItem[]`，同时兼容纯字符串数组 `string[]`。歌曲展示为列表，歌手展示圆形头像卡片，专辑／歌单展示方形封面卡片；点击建议始终在当前 `type` 下发起搜索，不直接播放或跳详情。查询歌单热搜时，传入的 `type` 与 `search` 采用相同的 `'playlist'` / `'sheet'` 映射规则（见 §1.1）。
  - 平台没有某个类型的数据时返回 `[]`，禁止用歌曲热搜充当热门歌手；若建议来自榜单或推荐歌单，应在 `subtitle` 标明出处，不伪造热度或排名。
  - 宿主并行请求当前勾选且启用的热搜音源（单源 **8 秒**预算），结果按音源交错排列；输入时本地匹配 `title` / `keyword` 并去重，最多展示 **12 条**。按搜索类型在当前 Activity 内缓存最多 **16 组**、每组 **10 分钟**（音源选择、源码或配置变化即失效，不在类型间回退）；全部失败时回退展示同类型的本机历史／常听歌手／曲库专辑／收藏歌单并标明来源，不自动替用户发起搜索。

### 4.6 扫码登录（`loginMethods` / `getLoginSession` / `pollLoginStatus`）

- **能力键 / 入口**：能力键 `loginQr`（可 `false` 关闭）；**必须同时实现** `getLoginSession` 和 `pollLoginStatus` 才显示扫码登录入口。
- **接口签名**：
  ```ts
  loginMethods?: { key: string; name: string }[];
  getLoginSession?(method: string): Awaitable<ScanSession>;
  pollLoginStatus?(session: string): Awaitable<ScanStatus>;
  ```
- **契约规则**：

| 结构 | 字段 | 说明 |
| --- | --- | --- |
| `ScanSession` | `session: string` | **必填**；可独立恢复轮询的会话串，不可依赖模块内存变量 |
| `ScanSession` | `qrText?: string` | 二维码原文，宿主本地生成图像（与 `qrImageBase64` 至少提供一个） |
| `ScanSession` | `qrImageBase64?: string` | 无 `qrText` 时使用的 PNG/JPEG base64，不带 `data:` 前缀 |
| `ScanSession` | `expiresIn?: number` | 有效秒数，宿主上限按 **24 小时**计；省略时依赖轮询状态 |
| `ScanSession` | `hint?: string` | 显示于二维码下方的操作说明 |
| `ScanStatus` | `state` | `'pending' \| 'confirmed' \| 'expired' \| 'failed'`；其它值按失败处理并停止轮询 |
| `ScanStatus` | `message?: string` | 当前状态说明，长文本会在界面截断 |
| `ScanStatus` | `variables?: Record<string, string>` | `confirmed` 时合并写入插件配置，不清空未返回的既有字段 |
| `ScanStatus` | `session?`, `qrText?`, `qrImageBase64?`, `expiresIn?` | 非 `confirmed` 时可热替换轮询会话与二维码，随后改用新会话继续轮询 |

- `loginMethods` 有多项时展示方式切换按钮；仅一项时直接传其 `key`，未声明时传空串 `""`。每次轮询完成后等待约 **2 秒**再发起下一次，不并发堆叠；到期、失败、确认或关闭弹窗即停止。失败与过期不改动已有配置。

### 4.7 账号信息展示（`getAccountInfo`）

- **能力键 / 入口**：能力键 `accountInfo`（可设为 `false` 关闭），用于「设置 → 云端账号」和音源配置页展示当前登录态、资料、会员权益与用户等级。
- **接口签名**：
  ```ts
  type AccountStatus = 'authenticated' | 'unauthenticated' | 'expired' | 'unknown';
  type AccountEntitlementStatus = 'active' | 'expired' | 'inactive' | 'unknown';

  interface AccountEntitlement {
    name: string;
    status?: AccountEntitlementStatus;
    expiresAt?: number | string; // Unix 毫秒、Unix 秒或可读日期（如 '2026-12-31'）
  }
  interface AccountProfile {
    nickname?: string;
    id?: string | number;
    avatar?: string; // 仅接受 http(s) 地址
  }
  interface AccountInfo {
    status: AccountStatus;
    message?: string;
    profile?: AccountProfile;
    entitlements?: AccountEntitlement[];
    level?: string; // 如 'Lv.9'、'音乐人'，与 entitlements 结构与展示均独立
  }
  getAccountInfo?(): Awaitable<AccountInfo | null>;
  ```
- **契约规则**：
  - **严格仅用于展示**：宿主绝不据此过滤歌曲、限制音质或阻止调用任何插件方法。
  - **检查时间由宿主自记**：宿主自行记录 `checkedAt`（Unix 毫秒）并展示刷新时间；打开配置页、扫码登录确认或保存变量时自动刷新，并提供手动刷新按钮，插件无需返回时间戳。
  - **容错降级**：返回 `null`、无效结构或抛出异常时，宿主优雅降级展示为 `status: 'unknown'`（附带可选 `message`），不影响插件其它功能。

### 4.8 账号歌单与个性化推荐（`getUserPlaylists` / `getDailyRecommendations` / `getPersonalRadar`）

- **能力键 / 入口**：
  - 三个只读能力相互独立：`userPlaylists`、`dailyRecommend`、`personalRadar`（均可通过 `capabilities` 设为 `false` 关闭）。
  - **`userPlaylists` 依赖 `sheetInfo`**：需同时实现 `getPlaylistInfo` 或 `getMusicSheetInfo`（且未通过 `capabilities` 关闭）才会在宿主展示账号歌单入口。
  - **账号内容入口**：
    - 电视端「我的 → 云端」和手机遥控的「云端」在有已就绪或待登录的账号内容音源时显示。已就绪时可切换音源并浏览歌单或推荐曲目。若只有待登录的音源，入口仍然可见并提示登录。聚会点歌模式下，客人手机不显示「云端」。
    - 电视端可在「设置 → 云端账号」管理登录，也可通过「设置 → 音源管理」进入插件配置页。配置页的账号内容入口不受 `getAccountInfo` 状态限制，方便登录排障与直接验证。
- **接口签名**：
  ```ts
  interface PlaylistPage {
    data: Entity[];
    isEnd?: boolean;
  }
  interface TrackPage {
    data: MusicItem[];
    isEnd?: boolean;
  }

  getUserPlaylists?(page: number): Awaitable<PlaylistPage>;
  getDailyRecommendations?(page?: number): Awaitable<TrackPage>;
  getPersonalRadar?(page: number): Awaitable<TrackPage>;
  ```
- **契约规则**：
  - **只读与分页**：全部接口均为只读（不写回平台账号）。`page` 从 **1** 开始（宿主对 `getDailyRecommendations` 也默认传入 `1`，兼容无参实现），`isEnd` 缺省按 `true` 处理；无内容时返回 `{ isEnd: true, data: [] }`。空页且 `isEnd: false` 时沿用统一自动续查（单次最多 **5 页** / **35 秒**预算）；单页最多采纳 **200** 条，单源累计上限为 **200 个歌单** / **500 首曲目**。
  - **私有字段完整自洽**：
    - 点击 `getUserPlaylists` 返回的歌单会直接复用标准 `getPlaylistInfo(item, page)` / `getMusicSheetInfo(item, page)`（同时存在时优先 `getPlaylistInfo`），宿主原样保留并透传全部插件私有字段（如 `_ssrc`、`_srcOrder`）。
    - **重要提醒**：`getDailyRecommendations` 与 `getPersonalRadar` 返回的每首 `MusicItem` 同样必须带齐插件 `getMediaSource` / `getLyric` / `getMvSource` 所依赖的私有解析字段（如 `_src`、`_ssrc`、`_srcOrder`），与 `search` / `getPlaylistInfo` / `getMusicSheetInfo` 保持一致，避免曲目可展示却无法解析播放。
  - **私人雷达首屏预热与无尽续播**：
    - 首屏加载 `getPersonalRadar(1)` 时，若第 1 页返回少于 **9 首**且 `isEnd: false`，宿主会自动继续拉取至多 **3 页**以预热不少于 9 首曲目。
    - 播放私人雷达队列临近队尾时，宿主会自动拉取下一页续曲，并按 **15 首已播历史滑动窗口**（顺序播放与随机播放模式均生效）裁剪旧曲目，确保长时间连续播放时队列内存与续播快照有界。
  - **未登录与错误直出**：未登录、Cookie 失效或账号受限时，插件应直接 `throw new Error('请先登录...')`。宿主**原样展示** `error.message`，绝不做静默空列表回退，也绝不依据 `getAccountInfo()` 状态拦截调用。
  - **内存缓存与自动失效**：宿主仅在内存中短时缓存结果（**5 分钟 TTL**、最多 **24 组** LRU，**绝不落盘、绝不写入 `LibraryBackup` 备份**）。保存配置变量、扫码登录确认、重置配置／清除 Cookie、更新／停用／移除音源或恢复备份时会自动失效并清空缓存，同时支持手动刷新。
- **Chrome 66 兼容示例**：
  ```js
  module.exports = {
    platform: 'example',
    // 亦可使用 MusicFree 1.0 命名 getPlaylistInfo(item, page)
    async getMusicSheetInfo(item, page) {
      // item 原样保留了 getUserPlaylists 返回的 _ssrc / _srcOrder 等私有字段
      return {
        isEnd: true,
        musicList: [{
          id: 'track-1',
          title: '歌单曲目',
          artist: '示例歌手',
          album: '示例专辑',
          artwork: 'https://example.test/track.jpg',
          duration: 210,
          _src: item._ssrc || 'example',
          _ssrc: item._ssrc || 'example',
          _srcOrder: item._srcOrder || 0
        }]
      };
    },
    async getUserPlaylists(page) {
      var vars = env.getUserVariables();
      if (!vars.cookie) throw new Error('请先登录账号后再查看我的歌单');
      return {
        isEnd: true,
        data: [{
          id: 'pl-10001',
          title: '我喜欢的音乐',
          artwork: 'https://example.test/cover.jpg',
          worksNum: 120,
          _ssrc: 'example',
          _srcOrder: 0
        }]
      };
    },
    async getDailyRecommendations(page) {
      var vars = env.getUserVariables();
      if (!vars.cookie) throw new Error('请先登录账号后再查看每日推荐');
      return {
        isEnd: true,
        data: [{
          id: 'daily-1',
          title: '每日推荐曲目',
          artist: '示例歌手',
          album: '示例专辑',
          artwork: 'https://example.test/daily.jpg',
          duration: 215,
          _src: 'example',
          _ssrc: 'example',
          _srcOrder: 0
        }]
      };
    },
    async getPersonalRadar(page) {
      var vars = env.getUserVariables();
      if (!vars.cookie) throw new Error('请先登录账号后再查看私人雷达');
      return {
        isEnd: page >= 3,
        data: [{
          id: 'radar-' + page + '-1',
          title: '私人雷达曲目',
          artist: '示例歌手',
          album: '示例专辑',
          artwork: 'https://example.test/radar.jpg',
          duration: 205,
          _src: 'example',
          _ssrc: 'example',
          _srcOrder: 0
        }]
      };
    }
  };
  ```

---

## 5. 最小可运行模板（Chrome 66）与上线自检清单

### 最小 Chrome 66 插件模板

```js
var axios = require('axios');

module.exports = {
  platform: 'DemoSource',
  author: 'your-name',
  version: '0.1.0',
  description: '最小 Chrome 66 兼容插件示例',
  supportedSearchType: ['music', 'playlist'], // 兼容旧名 'sheet'
  supportedQualities: ['128k', '320k', 'flac'],
  userVariables: [
    { key: 'cookie', name: '账号 Cookie', hint: '用于解锁账号歌单与个性化推荐' }
  ],

  async search(query, page, type) {
    var res = await axios.get('https://api.example.test/search', {
      params: { q: query, page: page, type: type }
    });
    var list = (res.data && res.data.items) || [];
    return {
      isEnd: list.length === 0,
      data: list.map(function (it) {
        return {
          id: String(it.id),
          title: it.title || '',
          artist: it.artist || '',
          album: it.album || '',
          artwork: it.cover || '',
          duration: Number(it.duration) || 0,
          _src: 'demo'
        };
      })
    };
  },

  async getMediaSource(song, quality) {
    var res = await axios.get('https://api.example.test/play', {
      params: { id: song.id, quality: quality, src: song._src || 'demo' }
    });
    var url = res.data && res.data.url;
    if (!url) return null;
    return {
      url: url,
      headers: { 'user-agent': 'DemoClient/1.0' },
      maxAge: 600
    };
  },

  // MusicFree 1.0 命名（宿主同时兼容旧名 getMusicSheetInfo）
  async getPlaylistInfo(item, page) {
    var res = await axios.get('https://api.example.test/playlist', {
      params: { id: item.id, page: page }
    });
    return {
      isEnd: true,
      musicList: (res.data && res.data.tracks) || []
    };
  }
};
```

### 上线前自检清单（Checklist）

- [ ] **Chrome 66 语法**：源码不含 `?.`、`??`、BigInt 字面量（`1n`）或 `Buffer`；仅 `require` 第 2.1 节列出的内置模块。
- [ ] **无状态与 `describe` 安全**：顶层加载逻辑不发起网络请求、不读取 `env.getUserVariables()`、不调用 Cookie API、不依赖模块全局变量跨调用保存状态。
- [ ] **唯一 `id` 与不依赖 `primaryKey`**：同一插件内每首独立曲目（含多 P／分集）均有唯一 `id`。
- [ ] **私有字段自洽**：`search`、`getPlaylistInfo` / `getMusicSheetInfo`、`getUserPlaylists`、`getDailyRecommendations`、`getPersonalRadar` 返回的条目均携带后续解析所需的全部私有字段（如 `_src`、`_ssrc`、`_srcOrder`）。
- [ ] **封面与时长规范**：`artwork` / `avatar` 尽量提供 ≥ 500×500 高清图；`duration` 单位为**秒**。
- [ ] **分页契约正确**：`page` 从 1 开始，空页但上游未结束时返回 `{ isEnd: false, data: [] }`；单页条数合理受控。
- [ ] **解析缓存可控**：短时效防盗链链接显式返回较小的 `MediaSource.maxAge` 或 `0`（不依赖已废弃的 `cacheControl`）。
- [ ] **歌词双端无乱码兼容**：`rawLrc` 保持标准 `[mm:ss.xx]` 行级 LRC，逐字歌词通过判断 `env && env.capabilities && env.capabilities.structuredLyric` 放入 `lines`（不使用 `?.` 可选链，不把 QRC/YRC 毫秒文本直接塞入 `rawLrc`）。
- [ ] **账号接口边界清晰**：`getAccountInfo` 仅做状态展示；账号歌单／日推／雷达未登录时直接 `throw new Error('...')`，不静默返回空列表。
- [ ] **空实现收窄**：未完整实现的占位方法已通过 `capabilities: { <key>: false }` 关闭；实现 `getUserPlaylists` 时已同步实现 `getPlaylistInfo` 或 `getMusicSheetInfo`。
- [ ] **本地门禁与多跳巡检**：使用独立 CLI 工具 [`prismaura`](../packages/plugin-cli/README.md)（`npx prismaura`）完成 `check` 静态语法门禁、`doctor` 跨接口私有字段与热模块复用巡检及 `doctor --login` 扫码登录全链路验证，并在真机或模拟器确认最终行为。

### 本地 CLI 门禁、多跳巡检与扫码登录联调（免克隆仓库、无需真机开发者模式）

独立 npm 工具 **[`prismaura`](https://www.npmjs.com/package/prismaura)**（源码位于 [`packages/plugin-cli`](../packages/plugin-cli/README.md)，需 Node.js >= 18；仓库内亦保留兼容转发入口 `node tools/plugin-runtime/run-plugin.js`）内置与 Android 端同步构建的 `plugin-runtime.js`，在本地 Node 环境中复刻电视端 `PluginService` + `PluginSettings` 的执行与桥接语义（Chrome 66 API 裁剪、默认严格无状态重载 + `warmReuse` 热模块连续调用检查、与 `PluginHttpBridge.kt` 一致的总时限 HTTP 超时、插件级 RFC 6265 `CookieJar`、显式 `Cookie` 同源合并／跨域重定向剥离、严格 ISO-8601 `Cookies.set` 过期时间、终端二维码直接渲染、纯 Base64 二维码校验及 `confirmed` 后自动校验 `getAccountInfo` 与账号内容）：

```sh
# 1. 离线静态门禁（<50ms，适合放入 Git pre-commit / CI）：
#    拦截 ?. / ?? / 123n / 1_000 / Buffer、非法 require、describe 副作用与能力位缺失
npx prismaura check /path/to/plugin.js

# 2. 多跳契约体检，按能力检查歌曲取流、歌词候选到 getLyric 的传参和热模块复用
PRISM_VARS='{"cookie":"..."}' npx prismaura doctor /path/to/plugin.js --query "周杰伦"

# 3. 扫码登录 + 登录后全链路联动诊断（终端直接出二维码 -> 手机真扫确认 -> 复用 CookieJar 与 variables 自动跑 doctor）：
npx prismaura doctor /path/to/plugin.js --login --debug --out-trace /tmp/prism-login-trace.json

# 4. 会话本地复用（0600 权限，免重复扫码；后续可直接 --session 跑 doctor）：
npx prismaura /path/to/plugin.js --login --session ~/.prism-session.json
npx prismaura doctor /path/to/plugin.js --session ~/.prism-session.json
```

> **安全与边界提醒**：本工具基于 Node.js `vm` 执行脚本（**不是安全隔离沙箱**），请仅运行你信任且已审阅的插件；加载远程 `https://` 插件需显式传入 `--allow-remote`。涉及 Android Media3 实际解码播放、旧版 System WebView 差异或 TV 交互时，仍需在真机／模拟器做最终确认。

**排查「手机点确认后登录失败／凭证失效」时的对照清单：**
- `qrText` 会在支持的交互终端中直接渲染二维码（不落盘临时文件；终端过窄或非 TTY 时自动提示并输出原文）；返回 `qrImageBase64` 时会保存为图片（`/tmp/prism-login-*-qr.png`）供手机真实扫码确认；
- `--debug` 会逐跳打印脱敏后的 HTTP 状态码、`cookie=` 来源（`jar(...)` / `explicit` / `merged(...)` / `stripped-cross-origin`）、每条 `Set-Cookie` 的入罐结果（`saved` / `deleted` / `rejected(domain_mismatch)`）以及宿主截断前的完整 `message`；
- 若单测通过但 `--login` 在手机点确认瞬间报 `poll_threw`，重点检查确认分支是否依赖 `Buffer`、原生 `BigInt` 等沙箱未提供或旧设备缺失的能力；
- 若观察到 `cookieWarning`（例如 302 跨域重定向剥离了显式 `headers.Cookie`），请改用内置 `@react-native-cookies/cookies` 或统一走宿主自动 `CookieJar`；
- 若返回 `confirmed` 但紧接着报 `getAccountInfo 状态为 "expired"/"unauthenticated"` 或账号信息流报错（CLI 将返回退出码 `1`），说明 `pollLoginStatus` 返回的 `variables` 键名或落入 `CookieJar` 的域名／路径与对应接口网关不匹配；
- 如需协助排查，可将 `--out-trace` 生成的脱敏摘要（默认已遮罩凭据值，切勿传 `--raw-debug`，也切勿分享 `--session` 文件）核对无私人信息后附入 Issue。

---

## 附录：宿主内置播放增强（非插件 API）

以下两项能力由客户端内部编排实现，**不新增插件 API**，此处集中说明其行为边界以便排查交互预期：

### 极光电台（Aurora Radio）
- **编排与入口**：以本机收藏／历史／歌单为基础，优先接入已启用音源（按用户音源排序最多取前 **4 个**支持个性化接口且未处于待登录门禁的音源）提供的 `getDailyRecommendations`（每日推荐）与 `getPersonalRadar`（私人雷达，按 `loadedPage` / `isEnd` 分页续取），跨音源与跨类型轮转穿插曲库外新曲；未登录、不可用或个性化候选不足 **12 首**时自动回退至推荐歌单与榜单（本机尚无收藏记录时也可直接由在线候选开启）。首页提供开启／继续入口，播放器「更多 → 极光电台」可开关，首页电台卡长按或按菜单键可打开操作菜单更换待播歌曲。从播放器开启或更换待播时保留当前歌曲与进度，关闭电台后保留已有队列；主动播放其它歌单或切换普通播放模式会退出 FM。临近队尾自动续曲（保留前 **15 首**已播滑动窗口），队列与 FM 状态随播放进度保存，默认重启后暂停恢复、按确定继续（开启「启动自动续播」且上次退出时正在播放，才会自动继续）。
- **批次与去重预算**：首次最多编排 **60 首**、续曲每批最多 **30 首**，优先按两首熟悉曲目与一首新发现交替并尽力错开相邻同歌手曲目；优先选择最近 **80 次** FM 播放之外的曲目（候选不足时按较久未听顺序复用），当前整条活跃队列不重复加入；跨源曲目会对歌名装饰尾缀（保留 `Live` / 伴奏 / `Remix` 等真实版本标签）及多歌手分隔符、顺序与中英括号别名做归一化去重（不保证识别所有跨语种译名版本）。
- **网络与容错**：准备／续曲的额外网络请求共用 **12 秒**总预算（个性化源并发上限为 **2**，截止时保留已完成音源的结果；续曲走 `BACKGROUND` 低优先级槽位为交互点播让路）。未登录或请求异常的个性化接口会在当前凭据版本下短时免打扰（**10 分钟**），避免每次续曲重复报错，用户扫码登录或更新音源变量后立即自动恢复参与。在线曲目仍需联网解析和播放（FM 不代表离线收听；个性化推荐质量取决于所装音源是否已登录及其上游接口返回）；无可用曲目时提示重试，连续解析／播放失败会停止自动尝试。

### 播放失败自动换源
- **默认关闭与触发顺序**：开启后，播放失败先补试本源剩余更低音质档位，再按音源健康度分级优先查询其它已启用且支持歌曲搜索／解析的插件（优先已记忆且健康的源、再按用户自定义的音源优先级顺序尝试近期响应健康的源、随后未验证源，报错或慢源垫后；每源仅查首个搜索页）。
- **匹配与超时约束**：严格匹配归一化后的歌名与歌手，要求双方提供时长且差值不超过 **3 秒**且不超过原曲的 **2%**；Live、伴奏等版本标记须一致，特殊版本还须专辑一致。每轮恢复最多 **30 秒**，失败后接回原有自动跳歌流程。
- **原曲身份隔离**：换源绝不改写队列、歌单或收藏中的原曲身份，歌词与来源展示跟随实际播放源。

---

## 致谢

感谢 [@hebijunge](https://github.com/hebijunge) 在多项兼容性问题修复及 Prism 扩展协议（热搜、MV 播放与备用音轨、扫码登录、账号信息展示、旧主键兼容以及账号歌单与个性化推荐）实战联调中的快速反馈与支持。
