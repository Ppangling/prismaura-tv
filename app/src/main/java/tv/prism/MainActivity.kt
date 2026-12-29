package tv.prism

import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.catalog.DiscoverySession
import tv.prism.catalog.SearchSession
import tv.prism.catalog.SearchSuggestion
import tv.prism.catalog.SearchUpdate
import tv.prism.diagnostics.AudioFormatSnapshot
import tv.prism.diagnostics.PlaybackDiagnosticsSnapshot
import tv.prism.library.MusicFreeImportResult
import tv.prism.library.MusicLibrary
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricProbe
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.playback.HEAD_START_MS
import tv.prism.playback.MvRemoteSession
import tv.prism.playback.PersonalRadarSession
import tv.prism.playback.PinnedSources
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlaybackStallWatchdog
import tv.prism.playback.ResolvePlayIntent
import tv.prism.playback.ResumeStore
import tv.prism.playback.SourceRecovery
import tv.prism.playback.VideoSource
import tv.prism.remote.ContentTask
import tv.prism.remote.PhoneSessions
import tv.prism.remote.PhoneSnapshotMemo
import tv.prism.sources.ArtworkPrefetch
import tv.prism.sources.Plugin
import tv.prism.sources.PluginReplacement
import tv.prism.sources.PluginWorkers
import tv.prism.sources.Plugins
import tv.prism.sources.SyncResult
import tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE
import tv.prism.ui.DeviceProfile
import tv.prism.ui.LibraryViewModel
import tv.prism.ui.MvOverlayController
import tv.prism.ui.PluginViewModel
import tv.prism.ui.SearchViewModel
import tv.prism.ui.SettingsViewModel
import tv.prism.updates.AppUpdates

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MainActivity : ComponentActivity() {
    internal val hostId: Long = ActiveQueue.nextHostId()
    internal lateinit var appUpdates: AppUpdates
    internal val isAppUpdatesInitialized: Boolean get() = ::appUpdates.isInitialized
    internal var repeatedDirection by mutableIntStateOf(KeyEvent.KEYCODE_UNKNOWN)
    internal var lastDirectionRepeatAt = 0L
    internal var firstFrameDrawn by mutableStateOf(false)
    internal var updateDialogOpen by mutableStateOf(false)
    internal var updateJob: Job? = null

    internal fun checkAppUpdates() {
        updateDialogOpen = true
        if (updateJob?.isActive == true) return
        updateJob = lifecycleScope.launch { appUpdates.check(force = true) }
    }
    internal fun cancelAppUpdate() {
        updateJob?.cancel(); appUpdates.cancelNetwork()
    }
    internal fun downloadAppUpdate(otherSource: Boolean) {
        if (updateJob?.isActive == true) return
        updateJob = lifecycleScope.launch { appUpdates.download(otherSource) }
    }

    internal lateinit var plugins: Plugins
    internal val isPluginsInitialized: Boolean get() = ::plugins.isInitialized
    internal val discoverySession by lazy { DiscoverySession(this, lifecycleScope) { plugins.client } }
    internal lateinit var library: MusicLibrary
    internal val isLibraryInitialized: Boolean get() = ::library.isInitialized
    internal lateinit var resumeStore: ResumeStore
    internal val isResumeStoreInitialized: Boolean get() = ::resumeStore.isInitialized
    internal lateinit var pinnedSources: PinnedSources
    internal var lyricHeadStartMs = HEAD_START_MS
    /* Position to restore once the controller connects; -1 means nothing is waiting. */
    internal var resumePending = -1L
    internal var resumePendingWasPlaying = false
    internal val collectionProgress by lazy { tv.prism.library.CollectionProgressStore(applicationContext) }
    internal var exitingAfterResumeSave = false
    internal var connection: ListenableFuture<MediaController>? = null
    internal var controller by mutableStateOf<MediaController?>(null)
    private val statusBacking = mutableStateOf("正在连接播放器…")
    internal var statusToken by mutableIntStateOf(0)
    internal var playbackFailureToken by mutableIntStateOf(-1)
        private set
    internal var status: String
        get() = statusBacking.value
        set(value) { statusBacking.value = value; statusToken++ }
    internal fun clearInitialConnectingStatus() {
        if (statusBacking.value == "正在连接播放器…") {
            statusBacking.value = ""
        }
    }
    internal var playbackPhase: PlaybackPhase
        get() = ActiveQueue.phase
        set(value) { ActiveQueue.phase = value }
    internal var playbackDetail: String
        get() = ActiveQueue.failureDetail
        set(value) { ActiveQueue.failureDetail = value }

    /* 持焦节点被换掉后按键会整页落空；记一次，由界面按当前页面补落焦。 */
    internal var focusRecovery by mutableStateOf(0)
    /* 被吞掉的那次按键，落焦后重放一次。 */
    internal var replayKey by mutableStateOf<KeyEvent?>(null)
    internal var replaying = false
    /* A BACK swallowed by lost focus: the down event is forwarded to the dispatcher so the
       press still navigates, and its matching up event is absorbed. */
    internal var swallowedBackDown = false
    /* Tracks BACK ACTION_DOWN received by this window so an orphan ACTION_UP leaked after an IME
       dismissed itself on ACTION_DOWN never triggers a spurious page navigation. */
    internal var observedBackDown = false
    internal val replayableKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_SELECT,
    )

    internal fun reportPlayback(message: String, failure: Boolean = false) {
        status = message
        if (failure) playbackFailureToken = statusToken
    }
    internal var page by mutableStateOf("home")
    internal val searchViewModel by viewModels<SearchViewModel>()
    internal val libraryViewModel by viewModels<LibraryViewModel>()
    internal val pluginViewModel by viewModels<PluginViewModel>()
    internal val settingsViewModel by viewModels<SettingsViewModel>()
    internal var playerFullVisual by mutableStateOf(false)
    internal val mvController = MvOverlayController(this)
    private var playerVisible by mutableStateOf(false)
    internal var playerOpen: Boolean
        get() = playerVisible
        set(value) {
            if (playerVisible && !value) mvController.cancelPendingOpen()
            playerVisible = value
        }
    internal var activeMv by mutableStateOf<VideoSource?>(null)
    internal var activeMvSong by mutableStateOf<Song?>(null)
    internal var mvRemote by mutableStateOf<MvRemoteSession?>(null)
    internal var playerScreenOff by mutableStateOf(false)
    // Retain the player during the fade; remove it once the black curtain is opaque.
    internal var screenOffSettled by mutableStateOf(true)
    internal var appReady by mutableStateOf(false)
    internal var pendingOpenPlayer = false
    internal val wakeKeys = mutableSetOf<Int>()
    internal var selectedPlugin by mutableStateOf("")
    internal var searchSources: Set<String>
        get() = searchViewModel.state.value.sources
        set(value) { searchViewModel.setSources(value) }
    internal var recommendationPluginId by mutableStateOf("")
    internal var chartPluginId by mutableStateOf("")
    internal var radioSourceIds by mutableStateOf<Set<String>>(emptySet())
    internal var radioLoading by mutableStateOf(false)
    internal var radioStatus by mutableStateOf("")
    internal var radioJob: Job? = null
    internal var radioAdvanceJob: Job? = null
    internal var radioRetryAt = 0L
    internal var personalRadarJob: Job? = null
    internal var personalRadarAdvanceJob: Job? = null
    internal var personalRadarRetryAt = 0L
    internal var personalRadarLoading by mutableStateOf(false)
    internal var radioMenuOpen by mutableStateOf(false)
    internal val radioSheets = mutableListOf<String>()
    internal val results get() = searchViewModel.state.value.songs
    internal var searchType: String
        get() = searchViewModel.state.value.type
        set(value) { searchViewModel.setType(value) }
    internal val entities get() = searchViewModel.state.value.entities
    internal var searchTerm: String
        get() = searchViewModel.state.value.term
        set(value) { searchViewModel.setTerm(value) }
    internal var recentArtists by mutableStateOf<List<SavedSubject>>(emptyList())
    internal var searchHistory by mutableStateOf<Map<String, List<String>>>(emptyMap())
    /* Initialized in onCreate (or pre-injected before onCreate by tests for isolated storage).
       Never read this during Activity construction / field initializers. */
    internal lateinit var searchPreferences: SharedPreferences
    internal val isSearchPreferencesInitialized: Boolean get() = ::searchPreferences.isInitialized
    internal val hasMore get() = searchViewModel.state.value.hasMore
    internal val artistMetadataCache = tv.prism.catalog.ArtistMetadataCache()
    internal val searchSession by lazy {
        SearchSession(lifecycleScope, plugins.client, searchPreferences) { update ->
            when (update) {
                is SearchUpdate.Page -> {
                    if (searchType == "artist" && update.value.entities.isNotEmpty()) {
                        update.value.entities.forEach { entity ->
                            artistMetadataCache.remember(
                                pluginId = entity.pluginId,
                                data = entity.data,
                                isValidDescription = { tv.prism.ui.discovery.sanitizeSubjectDescription(it).isNotEmpty() },
                            )
                        }
                    }
                    searchViewModel.setPage(update.value)
                }
                is SearchUpdate.Term -> searchTerm = update.value
                is SearchUpdate.Notice -> status = update.value
                is SearchUpdate.Running -> searchBusy = update.value
                SearchUpdate.Unavailable -> focusSearchResults = false
            }
        }
    }
    internal val hotSearchCache = linkedMapOf<String, Pair<Long, List<SearchSuggestion>>>()
    internal var focusSearchResults by mutableStateOf(false)
    internal var browseTitle by mutableStateOf("")
    internal var browseReturnPage by mutableStateOf("home")
    internal var playerMenuRestoreRow by mutableStateOf<String?>(null)
    internal var browseKind by mutableStateOf("")
    internal var browseItem by mutableStateOf<JSONObject?>(null)
    internal var browsePluginId by mutableStateOf("")
    internal var browseSongs by mutableStateOf<List<Song>>(emptyList())
    internal var browsePage by mutableIntStateOf(1)
    internal var browseMore by mutableStateOf(false)
    internal var browsePartial by mutableStateOf(false)
    internal var browseStatus by mutableStateOf("")
    internal var browseLoading by mutableStateOf(false)
    internal var browseJob: Job? = null
    internal var browseQueueFillJob: Job? = null
    internal var browseGeneration by mutableIntStateOf(0)
    /* An artist page carries its albums above the songs. The info object is a Prism-only extra
       from our own plugins (bio, photo, publish date); standard plugins simply omit it. */
    internal var browseAlbums by mutableStateOf<List<JSONObject>>(emptyList())
    internal var browseAlbumPage by mutableIntStateOf(1)
    internal var browseAlbumMore by mutableStateOf(false)
    internal var browseAlbumStatus by mutableStateOf("")
    internal var browseAlbumLoading by mutableStateOf(false)
    internal var browseAlbumJob: Job? = null
    internal var browseInfo by mutableStateOf<JSONObject?>(null)
    internal var browseArtistSubView by mutableStateOf<String?>(null)
    /* Detail pages stack: an album opened from an artist returns there, and a detail opened
       from the player returns to the player. */
    internal val browseStack = ArrayDeque<BrowseReturn>()
    /* The card that opened a detail, so Back can put the remote back on it instead of
       dropping focus on the first row. */
    internal var pendingReturnFocus by mutableStateOf("")
    internal var queueOpen by mutableStateOf(false)
    internal var subjectJob: Job? = null
    internal var queue: List<Song>
        get() = ActiveQueue.songs
        set(value) { ActiveQueue.songs = value }
    internal var queueIndex: Int
        get() = ActiveQueue.index
        set(value) { ActiveQueue.index = value }
    internal var playMode by mutableStateOf(PlaybackMode.SEQUENTIAL)
    internal var quality by mutableStateOf("standard")
    internal var autoSourceFallback by mutableStateOf(false)
    internal var autoResume by mutableStateOf(false)
    internal var loudnessNormalization by mutableStateOf(false)
    internal var loudnessTargetLufs by mutableStateOf(tv.prism.playback.DEFAULT_LOUDNESS_TARGET_LUFS)
    internal var loudnessDiagnostics by mutableStateOf<tv.prism.playback.LoudnessProcessingSnapshot?>(null)
    internal var recovery: PlaybackRecovery? = null
    internal var recoveryMemory: Pair<String, SourceRecovery>? = null
    internal var streamFormat by mutableStateOf("")
    internal var audioFormatSnapshot by mutableStateOf<AudioFormatSnapshot?>(null)
    /* The tier of the stream that is actually playing, blank until a source resolves one.
       The preference is what to ask for; this is what came back after the ladder ran. */
    internal var playingQuality by mutableStateOf("")
    /* Requested quality ladder key (e.g. "high") even when the plugin reports an alias (e.g. "320k"). */
    internal var playingRequestedTier by mutableStateOf("")
    /* A tier the plugin answered with no URL is one it does not serve; offering it in the
       player pill again would promise a stream that cannot play. Keyed by song. */
    internal val unsupportedTiers = mutableStateMapOf<String, Set<String>>()
    // Per-song session overrides leave the global quality preference unchanged.
    internal val songTier = mutableStateMapOf<String, String>()
    internal fun tierFor(song: Song?): String = song?.let { songTier[it.key] } ?: quality
    internal val tierCache = mutableMapOf<String, List<String>>()
    internal var availableTiers by mutableStateOf<List<String>>(emptyList())
    /* 正在为哪一档取流。面板靠它把「按了」和「切好了」分开显示，也靠它吃掉连发键。 */
    internal var qualitySwitching by mutableStateOf("")
    /* 上一次切换为什么没成。面板里那一行提示的生命周期比状态条短，四秒后自己散。 */
    internal var qualityNotice by mutableStateOf("")
    internal var qualityNoticeJob: Job? = null
    internal var playing by mutableStateOf(false)
    internal var playbackActive by mutableStateOf(false)
    internal var exitArmedAt = 0L
    internal var playbackState by mutableIntStateOf(Player.STATE_IDLE)
    internal var seekRevision by mutableIntStateOf(0)
    internal val busyState = mutableStateOf(false)
    internal var busy by busyState
    internal var searchBusy by mutableStateOf(false)
    internal val subscriptionUpdateProgress = mutableStateOf<Pair<String, String>?>(null)
    internal var resolving: Job? = null
    internal var playbackIntentGeneration: Long = 0L
    internal fun bumpPlaybackIntent(): Long {
        browseQueueFillJob?.cancel()
        browseQueueFillJob = null
        return ++playbackIntentGeneration
    }
    internal var pendingResolvePlayIntent by mutableStateOf<Boolean?>(null)
    internal val resolvePlayIntent = ResolvePlayIntent { pendingResolvePlayIntent = it }
    internal var streamSwap: Job? = null
    internal var qualitySwap: QualitySwitch? = null
    internal var remintKey = ""
    internal var loadedKey = ""
    /* Automatic skips share one failure pass; manual selection or normal track advancement resets it. */
    internal val failedSongs = mutableSetOf<String>()
    internal var autoSkipToken = 0; internal var autoSkipJob: Job? = null
    internal var suppressLaunchAutoSkip = false
    internal var launchRetryUntil = 0L
    internal var launchRetries = 0

    internal var lyricJob: Job? = null
    internal var lyrics by mutableStateOf<List<LyricLine>>(emptyList())
    internal var lyricSongKey by mutableStateOf("")
    internal var lyricStatus by mutableStateOf<LyricStatus>(LyricStatus.Empty())
    internal var lyricToken = 0
    /* 歌词字号档位与副歌词开关全机共享；校准是当前这首歌的（换歌即重载）。 */
    internal var lyricFontLevel by mutableStateOf("标准")
    internal var hideHeading by mutableStateOf(true)
    internal var subLyrics by mutableStateOf(true)
    internal var lyricCalibrationMs by mutableStateOf(0L)
    internal var lyricPluginSearch by mutableStateOf(false)
    internal var lyricPreferencesRevision = 0
    internal var lyricLrclib by mutableStateOf(false)
    internal var lyricKugou by mutableStateOf(false)
    internal var lyricNetease by mutableStateOf(false)
    internal var lyricSourceLabel by mutableStateOf("")
    internal var lyricActiveSource by mutableStateOf("")
    internal var lyricSourceOverride by mutableStateOf<String?>(null)
    internal var lyricOverrideKey = ""
    internal var lyricProbes by mutableStateOf<Map<String, LyricProbe>>(emptyMap())
    internal var lyricProbeJob: Job? = null
    internal var lyricProbeKey = ""
    internal var positionMs by mutableLongStateOf(0L)
    internal var streamSeekable by mutableStateOf(false)
    internal var durationMs by mutableLongStateOf(0L)
    internal val liveStreamTitle: String
        get() {
            if (!playing || playbackPhase != PlaybackPhase.Ready || timelineDurationMs >= 0) return ""
            val title = ActiveQueue.attempt.streamTitle
            return if (title.equals(playbackSong()?.title, ignoreCase = true)) "" else title
        }

    // A live HLS window can have a positive length. Only expose a finite timeline for tracks.
    internal val timelineDurationMs: Long
        get() = if (playbackSong()?.hasLiveDuration == true) -1L else durationMs
    internal var theme by mutableStateOf("gold")
    internal var customThemeUnlocked by mutableStateOf(false)
    internal var customThemeHue by mutableIntStateOf(DEFAULT_CUSTOM_THEME_HUE)
    internal var galleryStyle by mutableStateOf("architect")
    internal var showMiniLyrics by mutableStateOf(false)
    internal var reduceMotion by mutableStateOf(false)
    internal var oledPixelShift by mutableStateOf(true)
    internal var playerIdleEnabled by mutableStateOf(false)
    internal var playerIdleMinutes by mutableIntStateOf(5)
    internal var playerIdleAction by mutableStateOf("gallery")
    internal var developerMode by mutableStateOf(false)
    internal var activeDeviceProfile = DeviceProfile()

    internal var partyMode by mutableStateOf(false)
    internal var partyRequestNotice by mutableStateOf<PartyRequestNotice?>(null)
    internal var partyRequestToken = 0
    internal val partyRequesters = mutableStateMapOf<String, String>()
    internal val partyRequesterClients = mutableStateMapOf<String, String>()
    internal val partySearches = LinkedHashMap<String, PartyClientSearch>()
    /* 0 is automatic; PluginWorkers turns it into a count for this device. */
    internal var pluginWorkerLimit by mutableIntStateOf(0)
    internal var autoUpdateSubscriptions by mutableStateOf(false)
    /* Home shelves are visible unless the user hides them, so a new favourite list —
       an imported playlist most of all — shows up on its own. */
    internal var homeShelfHidden by mutableStateOf(setOf<String>())
    /* The import runs outside the composable that owns 我的's tab state, so the playlist it
       writes comes across as an id to open rather than a page nobody can find. */
    internal var playlistToShow by mutableStateOf<String?>(null)
    internal val phoneSessions = PhoneSessions(this, themeProvider = { theme }) { status = it }
    internal var preloadLyricTimeoutMs: Long = 8_000L
    internal var preloadedNext: PreloadedTrack?
        get() = ActiveQueue.preloadedNext
        set(value) {
            ActiveQueue.preloadedNext = value
        }
    internal var resumeRestoreDone: Boolean = true
    internal var lastSavedEntryId: String? = null
    internal var lastSavedFinished = false
    internal var preloadJob: Job? = null
    internal var preloadAttemptedKey = ""
    internal var artworkPrefetch = ArtworkPrefetch()
    internal var prefetchedArtKey = ""
    internal val phoneSnapshotMemo = PhoneSnapshotMemo()
    internal val cachedAutomaticWorkers by lazy { PluginWorkers.automatic(this) }
    internal val contentTasks = mutableStateMapOf<String, ContentTask>()
    internal var contentTaskRevision = 0L
    internal val phoneQueueOffsets = LinkedHashMap<String, Int>(16, 0.75f, false)

    internal var remoteConfirmation by mutableStateOf<RemoteConfirmationRequest?>(null)
    internal var restoringBackup by mutableStateOf(false)
    internal var restoreMessage by mutableStateOf("")
    internal var restoreFailed by mutableStateOf(false)
    internal val pluginReplacements = mutableStateListOf<PluginReplacement>()
    internal val syncNoticeTracker = tv.prism.sources.SyncNoticeTracker()
    internal var listenDeadline: Job? = null
    internal var seekHold = SeekHold()
    internal var playbackSuppressionReason by mutableIntStateOf(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
    internal val stallWatchdog = PlaybackStallWatchdog()
    internal val listener: Player.Listener = createPlayerListener()

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSessionIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        bootstrapOnCreate(savedInstanceState)
    }

    override fun onStart() {
        super.onStart()
        ActiveQueue.claimHost(hostId)
    }

    internal fun startPlaybackAndMaintenance() = startPlaybackAndMaintenanceImpl()
    internal fun connect(retryPlayback: Boolean = false) = connectImpl(retryPlayback)

    // Forwarding member APIs preserving exact call sites across tv.prism.ui.* and androidTest.
    internal fun resetStream(player: Player?, pause: Boolean = true) = resetStreamImpl(player, pause)
    internal fun trustedPosition(player: Player? = controller): Long = trustedPositionImpl(player)
    internal fun onAttemptEvent(data: Bundle) = onAttemptEventImpl(data)
    internal fun searchUsingSources(ids: Set<String>) = searchUsingSourcesImpl(ids)
    internal fun search(query: String, append: Boolean = false, focusResults: Boolean = true, navigating: Boolean = false) =
        searchImpl(query, append, focusResults, navigating)
    internal fun captureBrowse(
        songsLoading: Boolean = browseLoading,
        albumsLoading: Boolean = browseAlbumLoading,
    ): BrowseSnapshot? = captureBrowseImpl(songsLoading, albumsLoading)
    internal fun restoreBrowse(snapshot: BrowseSnapshot) = restoreBrowseImpl(snapshot)
    internal fun clearBrowse() = clearBrowseImpl()
    internal fun leaveBrowse() = leaveBrowseImpl()
    internal fun openShellvonEasterEgg(originFocus: String) = openShellvonEasterEggImpl(originFocus)
    internal fun unlockCustomTheme(applyNow: Boolean = true) = unlockCustomThemeImpl(applyNow)
    internal fun openBrowse(plugin: Plugin, item: JSONObject, kind: String, originFocus: String? = null, playerMenuRow: String? = null) =
        openBrowseImpl(plugin, item, kind, originFocus, playerMenuRow)
    internal fun loadBrowse(append: Boolean) = loadBrowseImpl(append)
    internal fun loadBrowseAlbums(append: Boolean = false) = loadBrowseAlbumsImpl(append)
    internal fun supportsSubjectSearch(plugin: Plugin?, kind: String): Boolean = plugin?.supportsSearchType(kind) == true
    internal fun detailSongRowOffset(): Int =
        2 + if (browseKind == "artist" && (browseAlbums.isNotEmpty() || browseAlbumStatus.isNotBlank())) 2 else 0
    internal fun normalizedName(value: String): String =
        value.lowercase().replace(Regex("[\\s·・/\\\\|（）()\\[\\]【】《》<>-]"), "")
    internal fun leaveRadio() = leaveRadioImpl()
    internal fun leavePersonalRadar() = leavePersonalRadarImpl()
    internal fun playQueue(
        songs: List<Song>,
        index: Int = 0,
        radio: Boolean = false,
        radarSession: PersonalRadarSession? = null,
        collectionId: String = "",
        startAt: Long = 0L,
    ) = playQueueImpl(songs, index, radio, radarSession, collectionId, startAt)
    internal fun playPersonalRadar(
        plugin: Plugin, songs: List<Song>, startIndex: Int = 0,
        loadedPage: Int = 1, hasMore: Boolean = true, shuffle: Boolean = false,
    ) = playPersonalRadarImpl(plugin, songs, startIndex, loadedPage, hasMore, shuffle)
    internal fun playCollection(
        songs: List<Song>,
        shuffle: Boolean = false,
        startIndex: Int = 0,
        collectionId: String = "",
        resume: Boolean = false,
    ) = playCollectionImpl(songs, shuffle, startIndex, collectionId, resume)
    internal fun playSingle(song: Song) = playSingleImpl(song)
    internal fun playAlternateSource(
        original: Song, candidateSong: Song, matchesRecording: Boolean = false,
        targetQueueIndex: Int = -1, preservePauseState: Boolean = false,
    ) = playAlternateSourceImpl(original, candidateSong, matchesRecording, targetQueueIndex, preservePauseState)
    internal fun enqueueSong(song: Song, next: Boolean, targetEntryId: String? = null) =
        enqueueSongImpl(song, next, targetEntryId)
    internal fun partySearch(clientId: String, query: String, append: Boolean = false) = partySearchImpl(clientId, query, append)
    internal fun changePartySearchSource(clientId: String, id: String) = changePartySearchSourceImpl(clientId, id)
    internal fun enqueuePartySong(song: Song, next: Boolean, guest: String, clientId: String = ""): PartyEnqueueResult =
        enqueuePartySongImpl(song, next, guest, clientId)
    internal fun removeQueueItem(index: Int) = removeQueueItemImpl(index)
    internal suspend fun radioCandidates(): Pair<List<Song>, Boolean> = radioCandidatesImpl()
    internal fun startRadio(restart: Boolean = false, keepCurrent: Boolean = false) {
        bumpPlaybackIntent()
        startRadioImpl(restart, keepCurrent)
    }
    internal fun ensureRadioTail(force: Boolean = false): Job? = ensureRadioTailImpl(force)
    internal fun ensurePersonalRadarTail(force: Boolean = false): Job? = ensurePersonalRadarTailImpl(force)
    internal fun toggleFavorite(song: Song?, onSuccess: () -> Unit = {}, onFailure: (String) -> Unit = { status = it }) =
        toggleFavoriteImpl(song, onSuccess, onFailure)
    internal fun toggleSubject(
        pluginId: String, kind: String, item: JSONObject, sourceName: String,
        onSuccess: (String) -> Unit = { status = it }, onFailure: (String) -> Unit = { status = it },
    ) = toggleSubjectImpl(pluginId, kind, item, sourceName, onSuccess, onFailure)
    internal fun playAt(
        index: Int, openPlayer: Boolean = true, autoplay: Boolean = true, startAt: Long = 0L,
        autoSkip: Boolean = false, sourceSong: Song? = null, restart: Boolean = false,
        pinSource: Boolean = false, allowAutoSkip: Boolean = true,
    ) = playAtImpl(index, openPlayer, autoplay, startAt, autoSkip, sourceSong, restart, pinSource, allowAutoSkip)
    internal fun playbackSong(): Song? = playbackSongImpl()
    internal fun qualityFailure(message: String) = qualityFailureImpl(message)
    internal fun switchQuality(tier: String) = switchQualityImpl(tier)
    internal fun setAutoSourceFallback(enabled: Boolean, persist: Boolean = true) = setAutoSourceFallbackImpl(enabled, persist)
    internal fun pauseRecoveryIfPending(): Boolean = pauseRecoveryIfPendingImpl()
    internal fun effectivePlayIntent(): Boolean = effectivePlayIntentImpl()
    internal fun pausePlayback() = pausePlaybackImpl()
    internal fun togglePlayback() = togglePlaybackImpl()
    internal fun resumePlayback() = resumePlaybackImpl()
    internal fun seekPlayback(target: Long, player: Player? = controller) = seekPlaybackImpl(target, player)
    internal fun continueRecovery(pass: PlaybackRecovery, startAt: Long) = continueRecoveryImpl(pass, startAt)
    internal fun advanceAfterFailure(song: Song, detail: String, autoplay: Boolean = true) = advanceAfterFailureImpl(song, detail, autoplay)
    internal fun loadLyrics(plugin: Plugin?, song: Song, keepExistingIfBetter: Boolean = false) =
        loadLyricsImpl(plugin, song, keepExistingIfBetter)
    internal fun enabledExternalLyricSources(): Set<String> = enabledExternalLyricSourcesImpl()
    internal fun selectLyricSource(source: String?) = selectLyricSourceImpl(source)
    internal fun probeLyricSources() = probeLyricSourcesImpl()
    internal fun importCandidates(url: String): List<Plugin> = importCandidatesImpl(url)
    internal fun autoPlaylistName(plugin: Plugin, existing: Set<String>): String = autoPlaylistNameImpl(plugin, existing)
    internal fun shareUrlOf(input: String): String = shareUrlOfImpl(input)
    internal fun importPlaylist(name: String, input: String, target: Plugin? = null): String = importPlaylistImpl(name, input, target)
    internal fun saveResume() = saveResumeImpl()
    internal fun step(direction: Int) = stepImpl(direction)
    internal fun playbackIndices(): List<Int> = playbackIndicesImpl()
    internal fun nextIndex(direction: Int): Int = nextIndexImpl(direction)
    internal fun readPlaybackMode(): PlaybackMode = readPlaybackModeImpl()
    internal fun updatePreference(key: String, value: String) = updatePreferenceImpl(key, value)
    internal fun toggleHomeShelf(id: String) = toggleHomeShelfImpl(id)
    internal fun setLocalConsoleCapture(enabled: Boolean) = setLocalConsoleCaptureImpl(enabled)
    internal fun buildPlaybackDiagnosticsSnapshot(): PlaybackDiagnosticsSnapshot = buildPlaybackDiagnosticsSnapshotImpl()
    internal suspend fun buildDiagnosticsReportMarkdown(displayProfileOverride: String? = null): String =
        buildDiagnosticsReportMarkdownImpl(displayProfileOverride)
    internal fun applyAppPreferences(prefs: AppPreferencesSnapshot, onPartyChanged: Boolean) =
        applyAppPreferencesImpl(prefs, onPartyChanged)
    internal fun reloadBackedState() = reloadBackedStateImpl()
    internal fun loadSearchHistory(): Map<String, List<String>> = loadSearchHistoryImpl()
    internal fun loadRecentArtists(): List<SavedSubject> = loadRecentArtistsImpl()
    internal fun saveRecentArtists(artists: List<SavedSubject>) = saveRecentArtistsImpl(artists)
    internal fun saveSearchHistory() = saveSearchHistoryImpl()
    internal fun showPluginImport(result: SyncResult) = showPluginImportImpl(result)
    internal fun resolvePluginReplacement(id: String, action: String, targetId: String? = null, applyToAll: Boolean = false) =
        resolvePluginReplacementImpl(id, action, targetId, applyToAll)
    internal fun runContentTask(key: String, message: String, block: suspend ((String) -> Unit) -> SyncResult): String =
        runContentTaskImpl(key, message, block)
    internal fun currentPhoneQualities(): List<String> = currentPhoneQualitiesImpl()
    internal fun phoneSnapshot(importTarget: String, importCapableCount: Int, clientId: String = "", forcePartyMode: Boolean = false): String =
        phoneSnapshotImpl(importTarget, importCapableCount, clientId, forcePartyMode)
    internal fun capturePhoneSnapshotEncoder(importTarget: String, importCapableCount: Int, clientId: String = "", forcePartyMode: Boolean = false): () -> String =
        capturePhoneSnapshotEncoderImpl(importTarget, importCapableCount, clientId, forcePartyMode)
    internal fun openSavedSubject(subject: SavedSubject, originFocus: String = "") = openSavedSubjectImpl(subject, originFocus)
    internal fun searchSavedSubjectFallback(subject: SavedSubject) = searchSavedSubjectFallbackImpl(subject)
    internal fun togglePhonePlayback() = togglePlayback()
    internal fun changePhoneSearchType(type: String) = changePhoneSearchTypeImpl(type)
    internal fun changePhoneSearchSource(id: String) = changePhoneSearchSourceImpl(id)
    internal suspend fun requestCredentialBackup() = requestCredentialBackupImpl()
    internal suspend fun requestPhoneBackupRestore(value: java.io.Reader): String = requestPhoneBackupRestoreImpl(value)
    internal suspend fun importMusicFreePhoneBackup(raw: String): MusicFreeImportResult = importMusicFreePhoneBackupImpl(raw)
    internal fun searchTypeChoices(active: List<Plugin>): List<Pair<String, String>> = searchTypeChoicesImpl(active)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        onActivityWindowFocusChanged(hasFocus)
    }

    /* androidx 把 ComponentActivity.dispatchKeyEvent 标成库内可见，只是不想让外部改它的
       按键分发；遥控器需要在视图之前拦媒体键与熄屏唤醒键，只能在这里接，按原意抑制。 */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        handleActivityKeyEvent(event) { super.dispatchKeyEvent(it) }

    @SuppressLint("RestrictedApi")
    internal fun dispatchWithFocusRecovery(event: KeyEvent): Boolean =
        recoverDispatchWithFocus(event) { super.dispatchKeyEvent(it) }

    @OptIn(ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onDestroy() {
        tearDownOnDestroy()
        super.onDestroy()
    }

    override fun onStop() {
        pauseSessionOnStop()
        super.onStop()
    }
}
