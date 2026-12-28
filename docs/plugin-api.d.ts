/** PrismAura：MusicFree 常用接口 + Prism 扩展。MIT。 */
export type Awaitable<T> = T | Promise<T>;
/** 普通搜索与热搜类别。歌单同时接受 MusicFree 1.0 `'playlist'` 与旧名 `'sheet'`。 */
export type HotSearchType = 'music' | 'artist' | 'album' | 'sheet' | 'playlist';
/** MusicFree 搜索类别。歌词搜索返回歌曲候选，由 getLyric 获取正文。 */
export type SearchType = HotSearchType | 'lyric';
/** 常用四档音质，也接受插件声明的扩展档位。 */
export type Quality = 'low' | 'standard' | 'high' | 'super' | (string & {});
/**
 * @deprecated MusicFree 已废弃；PrismAura TV 跟随 MusicFree Desktop 行为，不再读取插件级 `cacheControl`。
 * 播放解析缓存改由 `MediaSource.maxAge`（单位：秒）控制。
 */
export type CacheControl = 'cache' | 'no-cache' | 'no-store';

export interface Entity {
  /** 平台内唯一标识；宿主按本机插件 ID + id 识别实体并原样传回后续方法。 */
  id: string | number;
  /** 主要显示名称；缺省可使用 name。 */
  title?: string;
  /** 歌手等实体的名称，作为 title 的回退。 */
  name?: string;
  /** 封面 URL；缺失时显示占位图。 */
  artwork?: string;
  /** 歌手头像 URL。 */
  avatar?: string;
  /** 粉丝数；缺失或为 0 时不展示。 */
  fans?: number;
  /** 作品数；缺失或为 0 时不展示。 */
  worksNum?: number;
  /** 播放次数。 */
  playCount?: number;
  /** 歌单创建时间戳。 */
  createAt?: number;
  createdAt?: number;
  /** 专辑发行日期。 */
  date?: string;
  /** 表演者或歌手的显示名称。 */
  artist?: string;
  /** 详情页简介。 */
  description?: string;
  /** 插件自定义字段原样保留，宿主不会只保存已知字段。 */
  [field: string]: unknown;
}

export interface MusicItem extends Entity {
  /** 歌曲名称。 */
  title: string;
  /** 歌曲别名。 */
  alias?: string;
  /** 歌手显示名称；不是歌手实体 ID。 */
  artist: string;
  /** 歌曲所属平台；多平台插件可逐曲声明。 */
  platform?: string;
  /** 专辑显示名称。 */
  album?: string;
  /** 时长，单位为秒；Prism 扩展：小于 0 表示没有固定终点的直播流。未知时长使用 0 或省略。 */
  duration?: number;
  /** 通用音频直链。仅在未提供 getMediaSource 且当前档位没有可用直链时读取。 */
  url?: string;
  /**
   * @deprecated 旧回退字段，推荐实现 `getLyric(song)` 返回 `lines` / `rawLrc`；未提供 `getLyric` 时宿主仍兼容读取。
   */
  rawLrc?: string;
  /**
   * @deprecated 旧歌词字段。播放器可使用内嵌文本，URL 请由插件自行读取并通过 getLyric 返回正文。
   */
  lrc?: string;
  /** 键用于限定单曲可选档位。未实现 getMediaSource 时，优先读取对应档位的 HTTP(S) 直链。 */
  qualities?: Partial<Record<Quality, { url?: string; size?: string | number; loudness?: number; peak?: number; [field: string]: unknown }>>;
  /** MusicFree：按音质内嵌的音频源信息，可包含直链、请求头及可选响度元数据（loudness / peak）。 */
  source?: Partial<Record<Quality, Partial<MediaSource>>>;
  /** Prism：歌手实体 ID，用于直接打开歌手页。 */
  artistId?: string;
  /** Prism：歌手头像；供本机搜索建议使用，不应填写专辑封面。 */
  artistArtwork?: string;
  /** Prism：专辑实体 ID，用于直接打开专辑页。 */
  albumId?: string;
  /** Prism：MV 平台标识，由 getMvSource 解释；不要求与歌曲 ID 相同。 */
  mvId?: string;
  /** Prism：仅用于展示；可播放性与过滤策略由插件负责，宿主不据此过滤或阻止解析。 */
  vip?: boolean;
}

/** Prism 热门搜索建议；由 type 决定头像／封面布局，点击后发起搜索。 */
export interface HotSearchItem {
  /** 显示名称，必填。 */
  title: string;
  /** 实际搜索词；省略或为空时使用 title。 */
  keyword?: string;
  /** HTTP(S) 图片 URL；歌手填头像，歌曲／专辑／歌单填封面。可省略。 */
  artwork?: string;
  /** 歌手、简介或榜单出处等辅助文字；不支持 HTML。 */
  subtitle?: string;
}

export interface VideoQualityDescriptor {
  key: string;
  label?: string;
  height?: number;
  bitrate?: number;
}

export interface MediaSource {
  /** 可播放 HTTP(S) 地址。 */
  url: string;
  /** 媒体请求头；头名及值会经过宿主校验。 */
  headers?: Record<string, string>;
  /** User-Agent 快捷字段，覆盖 headers 中同名项（MusicFree 官方更推荐写入 `headers['user-agent']`，PrismAura TV 两者均兼容）。 */
  userAgent?: string;
  /**
   * 播放解析结果缓存有效期（单位：秒）。
   * 缓存策略仅由此字段决定（不读取 HTTP `Cache-Control` 响应头，也忽略已废弃的插件级 `cacheControl`）：
   * - `> 0`：缓存指定秒数；
   * - `0`：不缓存（每次重新调用 `getMediaSource`，并清除同键已有缓存）；
   * - `< 0`（如 `-1`）：永久缓存，直到强制刷新、插件脚本或配置变更、缓存淘汰或重置；
   * - 省略 / 非有限数字：默认缓存 600 秒（10 分钟）。
   * 包含 `ekey` / `cek` 解密密钥的结果永不缓存。
   */
  maxAge?: number;
  /** Prism：QMC2 解密密钥（与 cek 互斥）。 */
  ekey?: string;
  /** Prism：单密钥 CENC（ClearKey）16 字节内容密钥，支持 32 位十六进制或 Base64/Base64URL。 */
  cek?: string;
  /** Prism（MV）：音视频分离流（如 DASH `.m4s`）的伴音 HTTP(S) 地址；提供时宿主会自动与 url 视频流合并播放。 */
  audioUrl?: string;
  /** Prism（MV）：主链失败时依次尝试的备用播放地址。 */
  backupUrls?: string[];
  /** Prism（MV）：音视频分离流主伴音失败时依次尝试的备用伴音地址。 */
  backupAudioUrls?: string[];
  /** 当前实际返回的音质或 MV 清晰度档位键。 */
  quality?: string;
  /**
   * 积分响度，单位 LUFS（ITU-R BS.1770 门限积分，整首，按原始声道布局计算；MusicFree #748）。
   * 有效接收范围为 `-70`～`0`，超出范围按未知处理；拿不到绝对值时请省略，切勿用 `0` 占位。
   */
  loudness?: number;
  /**
   * 峰值，单位 dBFS（全部声道、整首范围内的最大绝对峰值，优先 true peak；MusicFree #748）。
   * 有效接收范围为 `-60`～`+6`（`0` 表示测得满幅，属有效值），超出范围按未知处理；可独立于 `loudness` 单独提供。
   */
  peak?: number;
  /** Prism（MV）：当前曲目可用的视频清晰度列表。 */
  availableVideoQualities?: Array<string | VideoQualityDescriptor>;
}

/** MusicFree 1.0.1+：结构化歌词中的单个带时间文字片段；各片段按顺序原样拼接即为完整文本（宿主不自动插空格）。 */
export interface RawLyricSegment {
  /** 开始时刻（毫秒，从曲目 0ms 起算的非负整数）。 */
  start: number;
  /** 结束时刻（毫秒，从曲目 0ms 起算）；未知时省略，切勿用下一句的 start 凑数。 */
  end?: number;
  /** 当前片段文本（保留首尾空格）。 */
  text: string;
}

/** MusicFree 1.0.1+：整行字符串，或一组带逐字时间的片段；原文／译文／音译共用。 */
export type RawLyricText = string | RawLyricSegment[];

/** MusicFree 1.0.1+：结构化歌词行（时间单位均为从曲目开头算起的绝对毫秒）。 */
export interface RawLyricLine {
  /** 行开始时刻（毫秒，必填非负）。 */
  start: number;
  /** 行结束时刻（毫秒）；未知时省略。 */
  end?: number;
  /** 原文（字符串或逐字片段数组，必填非空）。 */
  original: RawLyricText;
  /** 译文（字符串或逐字片段数组）。 */
  translation?: RawLyricText;
  /** 音译／罗马音（不限于拉丁字母，字符串或片段数组）。 */
  romanization?: RawLyricText;
  /** 演唱者标识：不透明非空字符串（最长 100 字符），仅表示「相同／不同」演唱者。 */
  voice?: string;
  /** 是否为背景人声（和声、叠句）；不抢占主唱当前行锚点，按自身时间独立高亮。 */
  isBackground?: boolean;
}

export interface LyricSource {
  /**
   * 原文行级歌词。为兼容仅支持标准 LRC 的宿主，推荐始终保持标准 `[mm:ss.xx]` LRC 或纯文本；
   * PrismAura TV 同时兼容解析历史存量的增强 LRC、YRC、QRC 明文与常见 TTML。
   */
  rawLrc?: string;
  /** 译文（标准行级 LRC 或纯文本）；当 `lines` 未自带行内 `translation` 时宿主自动合并。 */
  translation?: string;
  /** MusicFree 1.0.1+：音译／罗马音（标准行级 LRC 或纯文本）；当 `lines` 未自带行内 `romanization` 时宿主自动合并。 */
  romanization?: string;
  /**
   * MusicFree 1.0.1+：结构化／逐字歌词行数组（当 `env.capabilities.structuredLyric === true` 时返回）。
   * 校验存在有效行时优先于 `rawLrc` 采用；为空或整体校验不通过时自动回退至顶层 `rawLrc`。
   */
  lines?: RawLyricLine[];
  /**
   * @deprecated MusicFree 旧协议的歌词 URL 字段（已废弃，请改用 `rawLrc` / `lines`；PrismAura TV 不读取 `getLyric` 返回值上的 `lrc`）。
   */
  lrc?: string;
}

/** MusicFree 1.0.1+ 标准别名。 */
export type RawLyric = LyricSource;

export interface SearchResult<T extends Entity = Entity> {
  /** 当前页结果，保留插件自定义字段。 */
  data: T[];
  /** 是否到末页；省略按 true 处理，页码从 1 开始。空页且 false 时宿主搜索会有限续查。 */
  isEnd?: boolean;
}

export interface TrackResult {
  /** 当前页曲目。 */
  musicList: MusicItem[];
  /** 是否到末页；省略按 true 处理。空页且 false 时宿主歌曲详情会有限续查。 */
  isEnd?: boolean;
  /** MusicFree：专辑详情补充，首屏合并进原始专辑实体。 */
  albumItem?: Partial<Entity>;
  /** MusicFree 1.0：歌单详情补充，首屏合并进原始歌单实体（优先于 `sheetItem`，并保留原始非空 `id`）。 */
  playlistItem?: Partial<Entity>;
  /**
   * @deprecated MusicFree 旧字段名，已被 `playlistItem` 替代；PrismAura TV 仍双兼容读取（与 `playlistItem` 同时存在时以 `playlistItem` 为准）。
   */
  sheetItem?: Partial<Entity>;
  /** 榜单详情补充。宿主保留原榜单标识。 */
  topListItem?: Partial<Entity>;
  /** Prism：专辑补充信息；同名信息以标准 albumItem 为准。 */
  albumInfo?: Partial<Entity> & {
    /** 唱片公司显示名称。 */
    company?: string;
    /** 可读的发行日期。 */
    publishDate?: string;
    /** 发行时间，Unix 毫秒。 */
    publishTime?: number;
  };
}

export interface ArtistInfo extends Partial<Entity> {
  /** 歌手专辑数量，用于信息展示。 */
  albumSize?: number;
  /** 歌手歌曲数量，用于信息展示。 */
  musicSize?: number;
}
export interface ArtistResult extends SearchResult {
  /** Prism：歌手简介、头像及作品数量，首屏合并进歌手实体。 */
  artistInfo?: ArtistInfo;
}

export interface Tag {
  /** 平台分类 ID；默认推荐可使用空串。 */
  id: string;
  /** 分类显示名称；场景入口按实际名称匹配。 */
  title: string;
  /** 分类所需的其它参数会原样传回。 */
  [field: string]: unknown;
}
export interface TagGroup {
  /** 分类组名称。 */
  title: string;
  /** 此组分类。 */
  data: Tag[];
}
export interface TagResult {
  /** 优先显示的分类。 */
  pinned?: Tag[];
  /** 分组分类；宿主汇总为可选择的标签。 */
  data?: TagGroup[];
}
export interface UserVariable {
  /** 配置键，必须非空；通过 env 读取。 */
  key: string;
  /** MusicFree 配置项名称。 */
  title?: string;
  /** 配置项显示名；宿主优先 name，其次 title，再次 key。 */
  name?: string;
  /** 输入提示，不等同于插件级 hints。 */
  hint?: string;
}
/** MusicFree 1.0.1+：宿主静态协议能力声明（只读冻结对象，与用户界面设置无关；缺失某项即视为不支持）。 */
export interface HostCapabilities {
  /** 宿主支持读取 `getLyric` 返回的结构化逐字歌词（`lines` / `romanization` / `voice` / `isBackground`）。 */
  readonly structuredLyric?: boolean;
}

export interface PluginEnvironment {
  /** 读取此插件当前配置；不要依赖模块变量跨方法调用存续。 */
  getUserVariables(): Record<string, string>;
  /** 当前插件配置的只读访问器（与 `getUserVariables()` 返回同一份配置对象）。 */
  readonly userVariables: Record<string, string>;
  /** 宿主客户端版本号；未提供时为空串。 */
  readonly appVersion: string;
  /** 宿主操作系统标识（PrismAura TV 固定为 `'android'`）。 */
  readonly os: string;
  /** 宿主语言标识（PrismAura TV 当前固定为 `'zh-CN'`）。 */
  readonly lang: string;
  /**
   * MusicFree 1.0.1+：宿主能力声明（PrismAura TV 注入冻结的 `{ structuredLyric: true }`，并容忍严格模式下的防御式赋值）。
   * 注意：考虑 Chrome 66 语法兼容，请使用 `env && env.capabilities && env.capabilities.structuredLyric` 判断，勿使用可选链 `?.`。
   */
  readonly capabilities?: HostCapabilities;
}

/** Prism：扫码登录会话；宿主只展示与轮询，不自行实现平台认证。 */
export interface ScanSession {
  /** 能独立恢复轮询的会话字符串，不可依赖内存状态。 */
  session: string;
  /** 二维码原文，由宿主生成图像；与图片至少提供一个。 */
  qrText?: string;
  /** 无 qrText 时使用的 PNG/JPEG base64，不带 data URL 前缀。 */
  qrImageBase64?: string;
  /** 有效秒数，宿主最多按 24 小时计；省略时由轮询状态决定。 */
  expiresIn?: number;
  /** 二维码下方说明，如使用哪个手机 App 扫码。 */
  hint?: string;
}
export interface ScanStatus {
  /** pending 等待；confirmed 成功；expired 过期；failed 失败，后三者停止轮询。 */
  state: 'pending' | 'confirmed' | 'expired' | 'failed';
  /** 当前状态说明。 */
  message?: string;
  /** confirmed 时合并进当前配置，不清空未返回的字段。可能含凭据。 */
  variables?: Record<string, string>;
  /** 非成功状态时，可换成新的轮询会话。 */
  session?: string;
  /** 可替换当前二维码原文。 */
  qrText?: string;
  /** 可替换当前二维码图片，格式同 ScanSession。 */
  qrImageBase64?: string;
  /** 替换后的有效秒数；不提供则沿用当前截止时间。 */
  expiresIn?: number;
}
export interface LoginMethod {
  /** 传给 getLoginSession 的方式标识。 */
  key: string;
  /** TV 上的方式名称，如“网页端码”。 */
  name: string;
}

/** Prism：插件账号登录态（仅用于展示，宿主绝不据此限制播放、音质或插件调用）。 */
export type AccountStatus = 'authenticated' | 'unauthenticated' | 'expired' | 'unknown';

/** Prism：账号会员／权益状态。 */
export type AccountEntitlementStatus = 'active' | 'expired' | 'inactive' | 'unknown';

/** Prism：单条会员或权益信息；与用户等级（`AccountInfo.level`）分离展示。 */
export interface AccountEntitlement {
  /** 权益或会员名称（如“黑胶 VIP”、“绿钻”）。 */
  name: string;
  /** 权益状态。 */
  status?: AccountEntitlementStatus;
  /** 到期时间，支持 Unix 毫秒、Unix 秒或可读日期字符串（如 `'2026-12-31'`）。 */
  expiresAt?: number | string;
}

/** Prism：账号基础资料，所有字段均可选。 */
export interface AccountProfile {
  /** 昵称。 */
  nickname?: string;
  /** 平台账号 ID。 */
  id?: string | number;
  /** HTTP(S) 头像地址。 */
  avatar?: string;
}

/**
 * Prism：插件账号信息返回结构。
 * 严格仅用于设置／音源界面展示，宿主绝不据此过滤歌曲、限制音质或阻止调用插件。
 * 检查时间（`checkedAt`，Unix 毫秒）由宿主每次检查时自行记录，无需插件返回。
 */
export interface AccountInfo {
  /** 登录态，必填。 */
  status: AccountStatus;
  /** 可选状态或错误说明。 */
  message?: string;
  /** 可选账号资料（昵称、ID、头像）。 */
  profile?: AccountProfile;
  /** 可选会员／权益列表，与 `level` 在结构与视觉上相互独立。 */
  entitlements?: AccountEntitlement[];
  /** 可选用户等级徽标（如 `'Lv.9'`、`'音乐人'`），与 `entitlements` 分离。 */
  level?: string;
}

/** Prism：账号歌单分页结果；保留插件自定义字段（如 `_ssrc`、`_srcOrder`），点击时原样传回 `getPlaylistInfo` / `getMusicSheetInfo`。 */
export interface PlaylistPage {
  /** 当前页歌单实体，保留插件自定义字段。 */
  data: Entity[];
  /** 是否到末页；省略按 true 处理，页码从 1 开始。 */
  isEnd?: boolean;
}

/** Prism：个性化推荐曲目分页结果（每日推荐、私人雷达）。 */
export interface TrackPage {
  /** 当前页曲目列表，保留插件自定义字段。 */
  data: MusicItem[];
  /** 是否到末页；省略按 true 处理，页码从 1 开始。 */
  isEnd?: boolean;
}

/** Prism：只允许关闭空实现能力；不能用 true 声明不存在的方法。歌单能力同时接受旧键与 MusicFree 1.0 别名键。 */
export type CapabilityOverrides = Partial<Record<
  'recommendTags' | 'recommendPlaylistTags' |
  'recommendSheets' | 'recommendPlaylists' |
  'sheetInfo' | 'playlistInfo' |
  'albumInfo' | 'artistWorks' |
  'topLists' | 'topDetail' | 'lyric' | 'mvSource' | 'hotSearch' | 'loginQr' | 'accountInfo' |
  'userPlaylists' | 'dailyRecommend' | 'personalRadar', false>>;

export interface PrismPlugin {
  /** 必填的非空插件名称。 */
  platform: string;
  /** 作者显示名。 */
  author?: string;
  /** 插件版本，用于展示和更新降级保护。建议 SemVer。 */
  version?: string;
  /**
   * @deprecated MusicFree 已废弃；PrismAura TV 忽略此字段，不按 MusicFree 版本号限制插件加载。
   */
  appVersion?: string;
  /** 插件介绍，不应写入真实凭据。 */
  description?: string;
  /**
   * @deprecated MusicFree 已废弃；PrismAura TV 不再使用 `primaryKey` 识别实体，统一按 `id` 识别（不同 `id` 不会被复合主键合并）。
   */
  primaryKey?: string[];
  /** 更新地址；相对 URL 按原安装地址解析，省略则使用安装地址。 */
  srcUrl?: string;
  /**
   * @deprecated MusicFree 已废弃；PrismAura TV 跟随 MusicFree Desktop 行为完全忽略此字段，请改用 `MediaSource.maxAge` 控制解析缓存。
   */
  cacheControl?: CacheControl;
  /** 可搜索类型（歌单同时接受 MusicFree 1.0 `'playlist'` 与旧名 `'sheet'`）；省略时不限制常规搜索类型，但 `'lyric'` 必须显式声明才会参与歌词搜索。 */
  supportedSearchType?: SearchType[];
  /** Prism：可选择的音质档位，不代表已经验证码率或账号权益。 */
  supportedQualities?: Quality[];
  /** Prism：插件声明的 MV 可选清晰度档位（支持代号字符串或清晰度描述对象）。 */
  supportedVideoQualities?: Array<string | VideoQualityDescriptor>;
  /** 插件配置字段。 */
  userVariables?: UserVariable[];
  /** 导入提示：纯文本，按分组展示在导入弹窗与音源信息；未声明的分组不显示。 */
  hints?: {
    /** 歌单导入提示（MusicFree 现行字段名）。 */
    importPlaylist?: string[];
    /**
     * @deprecated MusicFree 旧字段名，已被 `importPlaylist` 替代；PrismAura TV 仍兼容读取。
     */
    importMusicSheet?: string[];
    importMusicItem?: string[];
    [group: string]: string[] | undefined;
  };
  /** Prism：收窄自动识别的能力，通常无需填写。 */
  capabilities?: CapabilityOverrides;
  /** page 从 1 开始。music 和 lyric 返回 SearchResult<MusicItem>。歌词候选的自定义字段会传回 getLyric。 */
  search?(query: string, page: number, type: SearchType): Awaitable<SearchResult>;
  /** 返回地址、请求头、实际音质 quality 与可选的 maxAge（秒）。方法返回 null 或抛错时不会改读静态直链。 */
  getMediaSource?(song: MusicItem, quality: Quality): Awaitable<MediaSource | null>;
  /** 标准：返回歌词及可选译文，无歌词返回 null 或空原文。 */
  getLyric?(song: MusicItem): Awaitable<LyricSource | null>;
  /** 标准（MusicFree 1.0）：返回歌单分类；可省略而仅提供默认推荐。与 `getRecommendSheetTags` 同时存在时优先调用本方法。 */
  getRecommendPlaylistTags?(): Awaitable<TagResult>;
  /**
   * @deprecated MusicFree 0.x 旧方法名，请改用 `getRecommendPlaylistTags`；未实现新名时 PrismAura TV 仍兼容回退调用。
   */
  getRecommendSheetTags?(): Awaitable<TagResult>;
  /** 标准（MusicFree 1.0）：接收完整原始 tag，返回指定分类的分页歌单。与 `getRecommendSheetsByTag` 同时存在时优先调用本方法。 */
  getRecommendPlaylistsByTag?(tag: Tag, page: number): Awaitable<SearchResult>;
  /**
   * @deprecated MusicFree 0.x 旧方法名，请改用 `getRecommendPlaylistsByTag`；未实现新名时 PrismAura TV 仍兼容回退调用。
   */
  getRecommendSheetsByTag?(tag: Tag, page: number): Awaitable<SearchResult>;
  /** 标准：按组返回榜单实体。 */
  getTopLists?(): Awaitable<{
    /** 榜单分组名称。 */
    title: string;
    /** 完整榜单实体，原样传给详情方法。 */
    data: Entity[];
  }[]>;
  /** 接收完整榜单实体，page 从 1 开始。若还有下一页，请明确返回 isEnd: false。 */
  getTopListDetail?(item: Entity, page: number): Awaitable<TrackResult>;
  /** 标准：接收专辑实体，返回曲目和 albumItem 补充。 */
  getAlbumInfo?(item: Entity, page: number): Awaitable<TrackResult>;
  /** 标准（MusicFree 1.0）：接收歌单实体，返回曲目和 `playlistItem`（兼容 `sheetItem`）补充。与 `getMusicSheetInfo` 同时存在时优先调用本方法。 */
  getPlaylistInfo?(item: Entity, page: number): Awaitable<TrackResult>;
  /**
   * @deprecated MusicFree 0.x 旧方法名，请改用 `getPlaylistInfo`；未实现新名时 PrismAura TV 仍兼容回退调用。
   */
  getMusicSheetInfo?(item: Entity, page: number): Awaitable<TrackResult>;
  /** 标准：music 返回歌曲，album 返回专辑；不要忽略 type。 */
  getArtistWorks?(item: Entity, page: number, type: 'music' | 'album'): Awaitable<ArtistResult>;
  /** 标准（MusicFree 1.0）：分享链接或平台编号转为曲目数组或带标题的歌单对象（180 秒超时），宿主不写回平台账号。与 `importMusicSheet` 同时存在时优先调用本方法。 */
  importPlaylist?(urlLike: string): Awaitable<MusicItem[] | { musicList: MusicItem[]; title?: string; artwork?: string; worksNum?: number }>;
  /**
   * @deprecated MusicFree 0.x 旧方法名，请改用 `importPlaylist`；未实现新名时 PrismAura TV 仍兼容回退调用。
   */
  importMusicSheet?(urlLike: string): Awaitable<MusicItem[] | { musicList: MusicItem[]; title?: string; artwork?: string; worksNum?: number }>;
  /** 标准：分享链接或平台编号转为单曲，宿主保存为一首歌的本机歌单。 */
  importMusicItem?(urlLike: string): Awaitable<MusicItem>;
  /** Prism：唯一推荐的 MV 解析方法，接收原始歌曲与可选清晰度；鉴权头放对象返回值中。 */
  getMvSource?(song: MusicItem, quality?: string): Awaitable<MediaSource | null>;
  /** Prism：按当前搜索类型返回热门建议（对象数组或纯字符串数组）；歌单类型按插件声明传入 `'playlist'` 或 `'sheet'`；无对应类型的数据时返回 []，不要跨类型填充。 */
  getHotSearch?(type: HotSearchType): Awaitable<Array<HotSearchItem | string>>;
  /** Prism：可选登录方式；一项直接使用，多项显示选择，省略时传空串。 */
  loginMethods?: LoginMethod[];
  /** Prism：按 method 建立会话；与 pollLoginStatus 同时存在才显示入口。 */
  getLoginSession?(method: string): Awaitable<ScanSession>;
  /** Prism：轮询 session；每次完成后约 2 秒再请求，关闭时停止。 */
  pollLoginStatus?(session: string): Awaitable<ScanStatus>;
  /**
   * Prism：查询当前插件账号登录态、资料、会员权益与用户等级（严格仅用于展示，绝不限制播放、音质或插件调用）。
   * 返回 `null`、无效结构或抛出异常时，宿主会降级为 `status: 'unknown'`；检查时间由宿主自行记录。
   */
  getAccountInfo?(): Awaitable<AccountInfo | null>;
  /**
   * Prism（只读）：获取当前账号的歌单列表（page 从 1 开始，isEnd 缺省为 true）。
   * 返回的实体会保留全部插件私有字段（如 `_ssrc`、`_srcOrder`），打开详情时原样传入 `getPlaylistInfo(item, page)` / `getMusicSheetInfo(item, page)`（同时存在时优先 `getPlaylistInfo`）；
   * 插件自身也需确保返回条目带齐歌单详情接口所需的全部私有字段。
   * 需同时实现 `getPlaylistInfo` 或 `getMusicSheetInfo`（且未通过 `capabilities` 关闭）才会在宿主显示入口；未登录时直接抛出含说明文案的 Error。
   */
  getUserPlaylists?(page: number): Awaitable<PlaylistPage>;
  /**
   * Prism（只读）：获取当前账号的每日推荐曲目（page 可选且从 1 开始，宿主默认传 1，isEnd 缺省为 true）。
   * 返回曲目必须带齐插件 `getMediaSource` 等解析方法所需的全部私有字段（如 `_src`、`_ssrc`、`_srcOrder`）。
   * 未登录时直接抛出含说明文案的 Error，宿主不会静默回退或依据 `getAccountInfo` 拦截调用。
   */
  getDailyRecommendations?(page?: number): Awaitable<TrackPage>;
  /**
   * Prism（只读）：获取当前账号的私人雷达推荐曲目（page 从 1 开始，isEnd 缺省为 true）。
   * 首屏不足 9 首且未到末页时宿主最多自动预热 3 页，队列尾端自动续曲并按 15 首已播窗口裁剪历史。
   * 返回曲目必须带齐插件 `getMediaSource` 等解析方法所需的全部私有字段（如 `_src`、`_ssrc`、`_srcOrder`）。
   * 未登录时直接抛出含说明文案的 Error，宿主不会静默回退或依据 `getAccountInfo` 拦截调用。
   */
  getPersonalRadar?(page: number): Awaitable<TrackPage>;
}
