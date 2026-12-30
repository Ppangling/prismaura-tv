interface RemoteChoice {
  id: string;
  label: string;
}

interface RemoteQueueSong {
  source?: string;
  duration?: string;
  title: string;
  artist: string;
  artwork?: string;
  artworkFallback?: string;
  index: number;
  position: number;
  key: string;
  entryId?: string;
  guest?: string;
  mine?: boolean;
}

interface RemoteSearchEntity {
  pluginId: string;
  key: string;
  title: string;
  artist: string;
  source: string;
  platformIcon?: string;
  artwork?: string;
  artworkFallback?: string;
}

interface RemoteSearchSong {
  queuePosition?: number;
  queueEntryId?: string;
  key: string;
  title: string;
  artist: string;
  album: string;
  source: string;
  platformIcon?: string;
  duration: string;
  current: boolean;
  artwork?: string;
  artworkFallback?: string;
  vip?: boolean;
  mv?: boolean;
  qualityBadge?: string;
}

interface RemoteHomeShelf {
  id: string;
  name: string;
  visible: boolean;
}

interface RemoteAccountProfile {
  nickname?: string;
  id?: string;
  avatar?: string;
}

interface RemoteAccountEntitlement {
  name: string;
  status: "active" | "expired" | "inactive" | "unknown";
  statusLabel: string;
  expiresAtMs?: number;
  expiresAt?: string;
}

export interface RemoteAccountInfo {
  status: "authenticated" | "unauthenticated" | "expired" | "unknown";
  statusLabel: string;
  shortLabel: string;
  message?: string;
  profile?: RemoteAccountProfile;
  entitlements?: RemoteAccountEntitlement[];
  level?: string;
  checkedAt: number;
  checkedAtLabel: string;
  credentialsFingerprint?: string;
}

interface RemoteSourceField {
  key: string;
  title: string;
  hint: string;
  secret: boolean;
  hasValue: boolean;
  value: string;
}

export interface RemoteSource {
  id: string;
  name: string;
  enabled: boolean;
  supportsSearch: boolean;

  // Party guests receive only the fields above.
  searchTypes?: string[];
  supportsLyricSearch?: boolean;
  platformIcon?: string;
  supportsRecommendations?: boolean;
  supportsCharts?: boolean;
  supportsImport?: boolean;
  importHints?: string[];
  supportsAccountInfo?: boolean;
  supportsUserPlaylists?: boolean;
  supportsDailyRecommend?: boolean;
  supportsPersonalRadar?: boolean;
  accountFeedReady?: boolean;
  accountFeedNeedsLogin?: boolean;
  accountSessionRevision?: string;
  author?: string;
  version?: string;
  capabilities?: string[];
  canUpdate?: boolean;
  pinnedVersion?: boolean;
  canPinVersion?: boolean;
  canRemove?: boolean;
  platformOverride?: string;
  platformLabel?: string;
  healthStatus?: string;
  healthLabel?: string;
  fields?: RemoteSourceField[];
  accountInfo?: RemoteAccountInfo;
}

interface RemoteReplacementCandidate {
  id: string;
  name: string;
  author: string;
  version: string;
  blocker: string;
}

interface RemotePluginReplacement {
  id: string;
  name: string;
  author: string;
  newVersion: string;
  reason: string;
  allowIndependentInstall: boolean;
  totalCount: number;
  remainingCount: number;
  candidates: RemoteReplacementCandidate[];
}

interface RemoteTask {
  revision: number;
  message: string;
  running: boolean;
  failed: boolean;
}

/** JSON returned by PhoneRemoteSnapshot in RemoteSnapshot.kt. */
export interface RemoteSnapshot {
  songKey: string;
  queueEntryId?: string;
  partyMode: boolean;
  loading?: boolean;
  playbackPhase: "Idle" | "Connecting" | "WaitingForNetwork" | "Resolving" | "Buffering" | "Switching" | "Ready" | "Failed" | "Finished";
  playbackMessage: string;
  nextQueuePosition?: number;
  advancing: boolean;
  seekable: boolean;
  hasMv: boolean;
  mvActive: boolean;
  mvResolving?: boolean;
  mvTitle: string;
  mvArtist: string;
  mvQuality: string;
  mvLoop: boolean;
  mvSpeed: number;
  mvFill: boolean;
  mvCanPrev: boolean;
  mvCanNext: boolean;
  mvStatus: string;
  title: string;
  artist: string;
  artwork?: string;
  artworkFallback?: string;
  artworkAlternates?: string[];
  nextTitle?: string;
  nextArtist?: string;
  nextMode?: string;
  source: string;
  platformIcon?: string;
  playing: boolean;
  position: number;
  /** Milliseconds; a negative value marks a live stream. */
  duration: number;
  quality: string;
  qualityLabel: string;
  streamFormat: string;
  streamTitle?: string;
  mode: string;
  radioActive: boolean;
  personalRadarActive: boolean;
  personalRadarSource: string;
  personalRadarLoading: boolean;
  favorite: boolean;
  queueSize: number;
  queueIndex: number;
  queueSongs: RemoteQueueSong[];
  partyEarlierOffset?: number;
  partyLaterOffset?: number;
  queueRemaining?: string;
  partyWaitLabels?: Record<string, string>;
  qualities: RemoteChoice[];

  theme: string;
  customThemeUnlocked: boolean;
  customThemeHue: number;
  reduceMotion: boolean;
  sources: RemoteSource[];

  // TV preferences and source management are omitted in party mode.
  preferredQuality?: string;
  developerMode?: boolean;
  hideHeading?: boolean;
  lyricOverride?: string;
  lyricActive?: string;
  lyricLabel?: string;
  lyricProbes?: Record<string, "LOADING" | "READY" | "EMPTY" | "FAILED" | "UNSUPPORTED">;
  lyricPluginSearch?: boolean;
  lyricLrclib?: boolean;
  lyricKugou?: boolean;
  lyricNetease?: boolean;
  miniLyrics?: boolean;
  galleryStyle?: string;
  oledPixelShift?: boolean;
  playerIdleEnabled?: boolean;
  playerIdleMinutes?: number;
  playerIdleAction?: string;
  autoResume?: boolean;
  loudnessNormalization?: boolean;
  loudnessTargetLufs?: number;
  autoUpdateSubscriptions?: boolean;
  autoSourceFallback?: boolean;
  lyricFontLevel?: string;
  subLyrics?: boolean;
  pluginWorkerLimit?: number;
  automaticWorkers?: number;
  recommendationSource?: string;
  chartSource?: string;
  radioSources?: string[];
  homeShelves?: RemoteHomeShelf[];
  maxPluginBytes?: number;
  maxManifestBytes?: number;
  platformChoices?: (RemoteChoice & { platformIcon?: string })[];
  subscriptions?: string[];
  subscriptionDescriptions?: Record<string, string>;
  importTarget?: string;
  importCapableCount?: number;
  pluginReplacement?: RemotePluginReplacement;

  searchType: string;
  searchTerm: string;
  searchHot?: Record<string, Array<{ title: string; keyword: string }>>;
  searchGeneration: number;
  searchBusy: boolean;
  searchHasMore: boolean;
  searchError: string;
  searchResultCount: number;
  searchResults: RemoteSearchSong[];
  searchEntities?: RemoteSearchEntity[];
  searchTypeOptions: RemoteChoice[];
  searchSources: string[];

  status: string;
  page: string;
  hostLabel: string;
  playerOpen: boolean;
  importBusy: boolean;
  restoreBusy: boolean;
  restoreMessage: string;
  restoreFailed: boolean;
  tasks: Record<string, RemoteTask>;
}

export type ChoicePreferenceKey = keyof Pick<RemoteSnapshot,
  "mode" | "quality" | "preferredQuality" | "loudnessTargetLufs" | "pluginWorkerLimit" | "lyricFontLevel" |
  "galleryStyle" | "playerIdleMinutes" | "playerIdleAction" | "recommendationSource" | "chartSource">;
