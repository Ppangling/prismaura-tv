package tv.prism

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import tv.prism.catalog.DiscoverySession
import tv.prism.catalog.SearchSession
import tv.prism.catalog.SearchSuggestion
import tv.prism.catalog.SearchUpdate
import tv.prism.diagnostics.AudioFormatSnapshot
import tv.prism.diagnostics.DiagnosticEventCategory
import tv.prism.diagnostics.PlaybackDiagnosticsSnapshot
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.MusicFreeImportResult
import tv.prism.library.MusicLibrary
import tv.prism.library.SavedSubject
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricPayload
import tv.prism.lyrics.LyricProbe
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ACTION_OPEN_PLAYER
import tv.prism.playback.ActiveQueue
import tv.prism.playback.EXTRA_OPEN_PLAYER
import tv.prism.playback.HEAD_START_MS
import tv.prism.playback.MvRemoteSession
import tv.prism.playback.PersonalRadarSession
import tv.prism.playback.PinnedSources
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlaybackService
import tv.prism.playback.PlaybackStallWatchdog
import tv.prism.playback.ResolvePlayIntent
import tv.prism.playback.ResumeStore
import tv.prism.playback.SourceRecovery
import tv.prism.playback.VideoSource
import tv.prism.playback.audioStreamLabel
import tv.prism.playback.playbackAttemptCommand
import tv.prism.playback.playbackQueueStateCommand
import tv.prism.playback.playbackSessionStepCommand
import tv.prism.remote.ContentTask
import tv.prism.remote.PhoneSessions
import tv.prism.remote.PhoneSnapshotMemo
import tv.prism.sources.AppPlugins
import tv.prism.sources.Plugin
import tv.prism.sources.PluginReplacement
import tv.prism.sources.PluginWorkers
import tv.prism.sources.Plugins
import tv.prism.sources.SourcePlatforms
import tv.prism.sources.SyncResult
import tv.prism.ui.DeviceProfile
import tv.prism.ui.LibraryViewModel
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismDensity
import tv.prism.ui.PluginViewModel
import tv.prism.ui.PrismApp
import tv.prism.ui.SearchViewModel
import tv.prism.ui.SettingsViewModel
import tv.prism.ui.playback.PrismLoadingSkeleton
import tv.prism.ui.resolveDeviceProfile
import tv.prism.ui.resolveEffectiveDensity
import tv.prism.ui.widgets.AuraBrand
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismBackground
import tv.prism.ui.widgets.prismColors
import tv.prism.updates.AppUpdates

internal const val DISCOVERY_FRESH_MS = 15 * 60_000L
internal const val MAX_CONSECUTIVE_AUTO_SKIP_FAILURES = 5
internal data class CardFocusRow(val cards: List<FocusRequester>, val horizontal: LazyListState? = null)
internal data class CollectionMenuTarget(val title: String, val songs: List<Song>, val playlistId: String? = null)
internal data class TrackMenuTarget(
    val song: Song,
    val list: String? = null,
    val originFocus: String = "",
    val queueIndex: Int? = null,
    val queueEntryId: String? = null,
)
internal data class PartyRequestNotice(val token: Int, val title: String, val artist: String, val guest: String, val next: Boolean)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MainActivity : ComponentActivity() {
    internal lateinit var appUpdates: AppUpdates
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
    internal fun downloadAppUpdate() {
        if (updateJob?.isActive == true) return
        updateJob = lifecycleScope.launch { appUpdates.download() }
    }

    internal lateinit var plugins: Plugins
    internal val isPluginsInitialized: Boolean get() = ::plugins.isInitialized
    internal val discoverySession by lazy { DiscoverySession(this, lifecycleScope) { plugins.client } }
    internal lateinit var library: MusicLibrary
    internal lateinit var resumeStore: ResumeStore
    internal lateinit var pinnedSources: PinnedSources
    internal var lyricHeadStartMs = HEAD_START_MS
    /* Position to restore once the controller connects; -1 means nothing is waiting. */
    internal var resumePending = -1L
    internal var exitingAfterResumeSave = false
    internal var connection: ListenableFuture<MediaController>? = null
    internal var controller by mutableStateOf<MediaController?>(null)
    internal var status by mutableStateOf("正在连接播放器…")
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
    private var swallowedBackDown = -1L
    internal val replayableKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_SELECT,
    )

    internal fun reportPlayback(message: String) {
        status = message
    }
    internal var page by mutableStateOf("home")
    internal val searchViewModel by viewModels<SearchViewModel>()
    internal val libraryViewModel by viewModels<LibraryViewModel>()
    internal val pluginViewModel by viewModels<PluginViewModel>()
    internal val settingsViewModel by viewModels<SettingsViewModel>()
    internal var playerOpen by mutableStateOf(false)
    internal var activeMv by mutableStateOf<VideoSource?>(null)
    internal var activeMvSong by mutableStateOf<Song?>(null)
    internal var mvRemote by mutableStateOf<MvRemoteSession?>(null)
    internal var playerScreenOff by mutableStateOf(false)
    // Retain the player during the fade; remove it once the black curtain is opaque.
    internal var screenOffSettled by mutableStateOf(true)
    internal var appReady by mutableStateOf(false)
    private var pendingOpenPlayer = false
    internal val wakeKeys = mutableSetOf<Int>()
    internal var selectedPlugin by mutableStateOf("")
    internal var searchSources: Set<String>
        get() = searchViewModel.state.value.sources
        set(value) { searchViewModel.setSources(value) }
    internal var recommendationPluginId by mutableStateOf("")
    internal var chartPluginId by mutableStateOf("")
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
    internal val hasMore get() = searchViewModel.state.value.hasMore
    internal val searchSession by lazy {
        SearchSession(lifecycleScope, plugins.client, searchPreferences) { update ->
            when (update) {
                is SearchUpdate.Page -> searchViewModel.setPage(update.value)
                is SearchUpdate.Term -> searchTerm = update.value
                is SearchUpdate.Notice -> status = update.value
                is SearchUpdate.Running -> busy = update.value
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
    internal var browseStatus by mutableStateOf("")
    internal var browseLoading by mutableStateOf(false)
    internal var browseJob: Job? = null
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
    internal val subscriptionUpdateProgress = mutableStateOf<Pair<String, String>?>(null)
    internal var resolving: Job? = null
    internal var pendingResolvePlayIntent by mutableStateOf<Boolean?>(null)
    internal val resolvePlayIntent = ResolvePlayIntent { pendingResolvePlayIntent = it }
    /* A tier swap is not a track change; it gets its own job so it can never cancel, or be
       cancelled by, the resolver that put the current song on screen. */
    internal var streamSwap: Job? = null
    internal var qualitySwap: QualitySwitch? = null
    /* One re-mint per track per failure: a second 403 on a freshly minted address means the
       source itself is refusing, and asking a third time would only spin. */
    internal var remintKey = ""
    /* The song the player actually holds. Re-picking it — from an album page, a shelf or the
       queue — has to keep the audio running instead of starting the track over. */
    internal var loadedKey = ""
    /* Automatic skips share one failure pass; manual selection or normal track advancement resets it. */
    internal val failedSongs = mutableSetOf<String>()
    internal var autoSkipToken = 0; internal var autoSkipJob: Job? = null
    internal var suppressLaunchAutoSkip = false

    internal var lyricJob: Job? = null
    internal var lyrics by mutableStateOf<List<LyricLine>>(emptyList())
    internal var lyricStatus by mutableStateOf<LyricStatus>(LyricStatus.Empty())
    internal var lyricToken = 0
    /* 歌词字号档位与副歌词开关全机共享；校准是当前这首歌的（换歌即重载）。 */
    internal var lyricFontLevel by mutableStateOf("标准")
    internal var hideHeading by mutableStateOf(true)
    internal var subLyrics by mutableStateOf(true)
    internal var lyricCalibrationMs by mutableStateOf(0L)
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
    internal var theme by mutableStateOf("gold")
    internal var customThemeUnlocked by mutableStateOf(false)
    internal var customThemeHue by mutableIntStateOf(tv.prism.ui.DEFAULT_CUSTOM_THEME_HUE)
    internal var showMiniLyrics by mutableStateOf(false)
    internal var reduceMotion by mutableStateOf(false)
    internal var oledPixelShift by mutableStateOf(true)
    internal var playerIdleEnabled by mutableStateOf(false)
    internal var playerIdleMinutes by mutableIntStateOf(5)
    internal var playerIdleAction by mutableStateOf("gallery")
    internal var developerMode by mutableStateOf(false)
    private var activeDeviceProfile = DeviceProfile()

    internal var partyMode by mutableStateOf(false)
    internal var partyRequestNotice by mutableStateOf<PartyRequestNotice?>(null)
    internal var partyRequestToken = 0
    internal val partyRequesters = mutableStateMapOf<String, String>()
    internal val partyRequesterClients = mutableStateMapOf<String, String>()
    internal inner class PartyClientSearch {
        var term by mutableStateOf("")
        var results by mutableStateOf<List<Song>>(emptyList())
        var nextPages by mutableStateOf<Map<String, Int>>(emptyMap())
        var failureSummary by mutableStateOf("")
        var busy by mutableStateOf(false)
        var sources by mutableStateOf<Set<String>>(emptySet())
        val session: SearchSession = SearchSession(lifecycleScope, plugins.client, searchPreferences) { update ->
            when (update) {
                is SearchUpdate.Page -> {
                    results = update.value.songs
                    nextPages = update.value.nextPages
                    failureSummary = update.value.failureSummary
                }
                is SearchUpdate.Term -> term = update.value
                is SearchUpdate.Running -> busy = update.value
                is SearchUpdate.Notice, SearchUpdate.Unavailable -> Unit
            }
        }
    }
    internal val partySearches = LinkedHashMap<String, PartyClientSearch>()
    internal fun peekPartySearch(clientId: String): PartyClientSearch? =
        partySearches[clientId.ifBlank { "default" }]

    internal fun partySearchFor(clientId: String): PartyClientSearch {
        val key = clientId.ifBlank { "default" }
        partySearches.remove(key)?.let { existing ->
            partySearches[key] = existing
            return existing
        }
        while (partySearches.size >= 16) {
            val eldestKey = partySearches.entries.firstOrNull()?.key ?: break
            partySearches.remove(eldestKey)?.session?.cancel()
        }
        return PartyClientSearch().also { partySearches[key] = it }
    }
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
    internal data class PreloadedTrack(
        val song: Song,
        val streamSong: Song,
        val plugin: Plugin,
        val source: JSONObject,
        val quality: String,
        val requestedTier: String = "",
        val item: MediaItem,
        val queueIndex: Int = -1,
        val lyrics: LyricPayload? = null,
        val parsedLyrics: List<LyricLine> = emptyList(),
        val lyricStatus: LyricStatus = LyricStatus.Empty(),
        val lyricResolved: Boolean = false,
    )
    internal var preloadLyricTimeoutMs: Long = 8_000L
    internal var preloadedNext: PreloadedTrack? = null
    internal var preloadJob: Job? = null
    internal var preloadAttemptedKey = ""
    internal var prefetchedArtKey = ""
    internal val phoneSnapshotMemo = PhoneSnapshotMemo()
    internal val cachedAutomaticWorkers by lazy { PluginWorkers.automatic(this) }
    internal val contentTasks = mutableStateMapOf<String, ContentTask>()
    internal var contentTaskRevision = 0L
    internal val phoneQueueOffsets = LinkedHashMap<String, Int>(16, 0.75f, false)

    internal fun phoneQueueOffsetFor(clientId: String): Int =
        phoneQueueOffsets[clientId.ifBlank { "default" }] ?: -1

    internal fun setPhoneQueueOffset(clientId: String, offset: Int) {
        val key = clientId.ifBlank { "default" }
        phoneQueueOffsets.remove(key)
        phoneQueueOffsets[key] = offset
        while (phoneQueueOffsets.size > 32) {
            val eldestKey = phoneQueueOffsets.entries.firstOrNull()?.key ?: break
            phoneQueueOffsets.remove(eldestKey)
        }
    }

    internal var phoneQueueOffset: Int
        get() = phoneQueueOffsets.values.maxOrNull() ?: -1
        set(value) {
            if (value < 0) {
                phoneQueueOffsets.clear()
            } else {
                val it = phoneQueueOffsets.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    if (entry.value >= queue.size) entry.setValue(value)
                }
            }
        }

    internal sealed interface RemoteConfirmationRequest {
        val title: String
        val message: String
        val confirmLabel: String
        val destructive: Boolean
        fun onApprove()
        fun onCancel()

        class CredentialBackup(
            val decision: kotlinx.coroutines.CompletableDeferred<Boolean>,
        ) : RemoteConfirmationRequest {
            override val title: String = "导出包含敏感凭据的备份？"
            override val message: String = "该备份将包含各音源的 Cookie、令牌或密钥，请仅在本人可信手机上导出并妥善保管。"
            override val confirmLabel: String = "确认导出"
            override val destructive: Boolean = false
            override fun onApprove() { decision.complete(true) }
            override fun onCancel() { decision.complete(false) }
        }

        class Restore(
            summary: String,
            private val approveAction: () -> Unit,
            private val cancelAction: () -> Unit,
        ) : RemoteConfirmationRequest {
            override val title: String = "确认从手机恢复备份？"
            override val message: String = "$summary\n恢复将覆盖电视当前的曲库、音源与设置，请确认这是来自本人手机的操作。"
            override val confirmLabel: String = "确认恢复"
            override val destructive: Boolean = true
            override fun onApprove() { approveAction() }
            override fun onCancel() { cancelAction() }
        }
    }

    internal var remoteConfirmation by mutableStateOf<RemoteConfirmationRequest?>(null)
    internal var restoringBackup by mutableStateOf(false)
    internal var restoreMessage by mutableStateOf("")
    internal var restoreFailed by mutableStateOf(false)
    internal val pluginReplacements = mutableStateListOf<PluginReplacement>()
    internal var lastPlayingSample = 0L
    internal var seekHold = SeekHold()
    internal var playbackSuppressionReason by mutableIntStateOf(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
    internal val stallWatchdog = PlaybackStallWatchdog()

    internal fun applySuppressionReason(reason: Int) {
        val changed = playbackSuppressionReason != reason
        playbackSuppressionReason = reason
        if (changed) {
            val action = when (reason) {
                Player.PLAYBACK_SUPPRESSION_REASON_NONE -> "focus_restored"
                Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS -> "transient_focus_loss"
                else -> "suppressed_$reason"
            }
            RuntimeDiagnostics.recordEvent(
                category = DiagnosticEventCategory.AUDIO_FOCUS,
                pluginName = playbackSong()?.sourceLabel ?: "-",
                action = action,
            )
        }
        if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) {
            if (playbackPhase == PlaybackPhase.Ready) {
                playbackDetail = if (reason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                    "音频焦点被占用，等待恢复…"
                } else {
                    "播放被系统暂停，等待恢复…"
                }
            }
        } else if (playbackDetail in setOf("音频焦点被占用，等待恢复…", "播放被系统暂停，等待恢复…")) {
            playbackDetail = ""
        }
    }

    internal val listener = object : Player.Listener {
        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            streamSeekable = availableCommands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            playing = playWhenReady
        }
        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            applySuppressionReason(playbackSuppressionReason)
        }
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                seekHold.onSeekDiscontinuity(newPosition.positionMs)
                stallWatchdog.onSeek(newPosition.positionMs, android.os.SystemClock.elapsedRealtime())
                seekRevision++
            }
        }
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            seekHold.clear()
            val pre = preloadedNext
            if (pre != null && mediaItem?.mediaId == pre.item.mediaId &&
                (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
            ) {
                adoptPreloadedTransition(pre, (controller?.duration ?: 0L).coerceAtLeast(0L))
                return
            }
            controller?.let(::prunePlayedPrefixIfSynced)
        }
        override fun onTracksChanged(tracks: Tracks) {
            if (!ActiveQueue.attempt.accepts(controller?.currentMediaItem?.mediaId)) return
            val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            val format = group?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
            val summary = format?.let(::audioStreamLabel).orEmpty()
            streamFormat = summary
            audioFormatSnapshot = format?.let {
                AudioFormatSnapshot(
                    sampleMimeType = it.sampleMimeType.orEmpty(),
                    sampleRate = it.sampleRate,
                    channelCount = it.channelCount,
                    bitrate = it.bitrate,
                    codecs = it.codecs.orEmpty(),
                    summaryLabel = summary,
                )
            }
        }
    }

    internal fun isOpenPlayerIntent(intent: Intent?): Boolean =
        intent?.action == ACTION_OPEN_PLAYER ||
            intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true

    internal fun openPlayerFromSessionIntent(): Boolean {
        if (queue.getOrNull(queueIndex) == null) return false
        playerScreenOff = false
        if (activeMv == null) playerOpen = true
        return true
    }

    private fun handleSessionIntent(intent: Intent?) {
        if (!isOpenPlayerIntent(intent)) return
        intent?.removeExtra(EXTRA_OPEN_PLAYER)
        if (intent?.action == ACTION_OPEN_PLAYER) intent.action = null
        if (appReady) {
            pendingOpenPlayer = false
            openPlayerFromSessionIntent()
        } else {
            pendingOpenPlayer = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSessionIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appReady = false
        pendingOpenPlayer = false
        if (savedInstanceState == null) handleSessionIntent(intent)
        if (!::searchPreferences.isInitialized) searchPreferences = getSharedPreferences("search", MODE_PRIVATE)
        val pluginLoad = if (::plugins.isInitialized) null else lifecycleScope.async(Dispatchers.IO) { AppPlugins.get(applicationContext) }
        SourcePlatforms.initialize(this)
        appUpdates = (application as PrismApplication).appUpdates
        if (!::resumeStore.isInitialized) resumeStore = ResumeStore(this)
        pinnedSources = PinnedSources(this)
        val restoreQueue = queue.isEmpty()
        val localLoad = if (::library.isInitialized) null else lifecycleScope.async(Dispatchers.IO) {
            MusicLibrary(applicationContext) to if (restoreQueue) resumeStore.read() else null
        }
        AppPreferences.purgeLegacyDisplayPreferences(this)
        applyAppPreferences(AppPreferences.load(this), onPartyChanged = false)
        val initialProfile = resolveDeviceProfile(this).also { activeDeviceProfile = it }
        WindowCompat.setDecorFitsSystemWindows(window, initialProfile.isTv)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        RuntimeDiagnostics.setLocalConsoleCaptureEnabled(false)
        searchHistory = loadSearchHistory()
        recentArtists = loadRecentArtists()
        setContent {
            val config = LocalConfiguration.current
            val baseDensity = LocalDensity.current
            val containerSize = LocalWindowInfo.current.containerSize
            val profile = remember(config, containerSize) {
                resolveDeviceProfile(this@MainActivity, config).also { activeDeviceProfile = it }
            }
            val effectiveDensity = remember(profile, baseDensity, config) {
                resolveEffectiveDensity(this@MainActivity, profile, baseDensity)
            }
            val prismDensityOverride = if (kotlin.math.abs(effectiveDensity.density - baseDensity.density) > 0.001f) effectiveDensity else null
            LaunchedEffect(profile.isTv) {
                WindowCompat.setDecorFitsSystemWindows(window, profile.isTv)
            }
            CompositionLocalProvider(
                LocalDensity provides effectiveDensity,
                LocalPrismDensity provides prismDensityOverride,
                LocalDeviceProfile provides profile,
            ) {
                MaterialTheme {
                    if (appReady) PrismApp()
                    else CompositionLocalProvider(LocalPrismColors provides prismColors(theme, customThemeHue)) {
                        PrismBackground {
                            AuraBrand(Modifier.align(Alignment.Center))
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            snapshotFlow {
                val (hasQueue, canPrev, canNext) = computeSessionQueueState()
                listOf(controller, hasQueue, canPrev, canNext)
            }.distinctUntilChanged().collect {
                syncSessionQueueState()
            }
        }
        lifecycleScope.launch {
            var pendingRadarRestore: tv.prism.playback.PersonalRadarSession? = null
            localLoad?.await()?.let { (loadedLibrary, saved) ->
                library = loadedLibrary
                // The service may already own the queue when the activity is recreated.
                if (queue.isEmpty() && saved != null) {
                    queue = saved.songs
                    queueIndex = saved.index
                    ActiveQueue.radio = saved.radio
                    ActiveQueue.radioRecent = saved.radioRecent
                    pendingRadarRestore = if (saved.radio) null else saved.personalRadar
                    ActiveQueue.order = ActiveQueue.order.restored(saved.shuffleOrder, saved.index,
                        playMode == PlaybackMode.SHUFFLE && !saved.radio)
                    positionMs = saved.position
                    if (saved.finished) {
                        durationMs = saved.position
                        playbackPhase = PlaybackPhase.Finished
                    } else resumePending = saved.position
                }
            }
            pluginLoad?.await()?.let { loadedPlugins ->
                plugins = loadedPlugins
                pendingRadarRestore?.let { radar ->
                    val matched = loadedPlugins.state.value.plugins.firstOrNull {
                        it.id == radar.pluginId && it.enabled && it.capabilities.personalRadar
                    }
                    ActiveQueue.personalRadar = matched?.let {
                        radar.copy(
                            revision = loadedPlugins.accountFeeds.sessionRevision(it),
                            sourceName = radar.sourceName.ifBlank { it.displayName },
                        )
                    }
                }
            }
            if (pendingOpenPlayer) {
                pendingOpenPlayer = false
                openPlayerFromSessionIntent()
            }
            appReady = true
        }
    }

    internal fun startPlaybackAndMaintenance() {
        if (firstFrameDrawn || isDestroyed) return
        firstFrameDrawn = true
        val restoringQueue = resumePending >= 0
        connect()
        if (!restoringQueue) playbackSong()?.let { song ->
            /* 重建时后台服务仍在播这首歌：校准要和歌曲身份一起恢复，不能回默认 0。 */
            lyricCalibrationMs = LyricCalibration.load(this@MainActivity, song.key)
            val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId }
            loadLyrics(plugin, song)
        }
        lifecycleScope.launch(Dispatchers.IO) { AppPlugins.schedule(this@MainActivity) }
        lifecycleScope.launch {
            delay(10_000)
            if (updateJob?.isActive != true) updateJob = lifecycleScope.launch { appUpdates.check() }
        }
        lifecycleScope.launch {
            var nextResumeSave = android.os.SystemClock.elapsedRealtime() + 15_000L
            while (isActive) {
                val p = controller
                /* While a restored track is still being prepared, the controller reports 0 and
                   would overwrite the saved position with it. */
                if (p != null && ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId)) {
                    positionMs = trustedPosition(p)
                    val duration = p.duration
                    if (duration > 0 && playbackState == Player.STATE_READY && qualitySwap?.replaced != true && recovery?.ready == null) {
                        if (durationMs != duration) durationMs = duration
                    }
                    if (ActiveQueue.radio && p.isPlaying) ensureRadioTail()
                    if (ActiveQueue.personalRadar != null && p.isPlaying) ensurePersonalRadarTail()
                    checkPlaybackStall(p)
                    maybePreloadNext(p)
                }
                sampleListen(p)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= nextResumeSave) {
                    saveResume()
                    nextResumeSave = now + 15_000L
                }
                val foreground = lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
                val playerVisible = playerOpen && !playerScreenOff && activeMv == null
                val miniVisible = !playerOpen && activeMv == null && queue.getOrNull(queueIndex) != null
                delay(if (foreground && (playerVisible || miniVisible)) 500 else 1_000)
            }
        }
    }

    internal suspend fun sampleListen(player: Player?) {
        val song = queue.getOrNull(queueIndex)
        if (player?.isPlaying == true && song != null && (song.pluginId != "local" || song.data.optBoolean("persisted")) && song.key == loadedKey && resolving?.isActive != true) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (ActiveQueue.listenKey != song.key) {
                ActiveQueue.listenKey = song.key; ActiveQueue.listenMs = 0; ActiveQueue.listenCounted = false
                lastPlayingSample = 0
            }
            if (!ActiveQueue.listenCounted && lastPlayingSample > 0)
                ActiveQueue.listenMs += (now - lastPlayingSample).coerceIn(0, 1000)
            lastPlayingSample = now
            if (!ActiveQueue.listenCounted && ActiveQueue.listenMs >= 30_000) {
                ActiveQueue.listenCounted = true
                try { library.recordListen(song, System.currentTimeMillis()) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { status = e.message ?: "收听记录保存失败" }
            }
        } else lastPlayingSample = 0
    }

    private fun computeSessionQueueState(): Triple<Boolean, Boolean, Boolean> {
        if (activeMv != null) return Triple(true, false, false)
        if (queue.isEmpty()) return Triple(false, false, false)
        val canPrev = if (ActiveQueue.radio) queueIndex > 0 else queue.size > 1
        val canNext = queue.size > 1 || ActiveQueue.radio || ActiveQueue.personalRadar?.hasMore == true
        return Triple(true, canPrev, canNext)
    }

    internal fun syncSessionQueueState(
        target: MediaController? = controller,
        overrideState: Triple<Boolean, Boolean, Boolean>? = null,
    ) {
        val c = target ?: return
        if (!c.isConnected) return
        val (hasQueue, canPrev, canNext) = overrideState ?: computeSessionQueueState()
        c.sendCustomCommand(
            playbackQueueStateCommand,
            Bundle().apply {
                putBoolean("hasQueue", hasQueue)
                putBoolean("canPrev", canPrev)
                putBoolean("canNext", canNext)
            },
        )
    }

    internal fun connect(retryPlayback: Boolean = false) {
        val previous = controller
        controller = null
        previous?.removeListener(listener)
        connection?.let(MediaController::releaseFuture)
        val appContext = applicationContext
        val future = MediaController.Builder(appContext, SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java)))
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (isDestroyed || isFinishing || this@MainActivity.controller !== controller) return
                    this@MainActivity.controller = null
                    playbackPhase = PlaybackPhase.Failed
                    playbackDetail = "播放器连接中断，按播放重新连接"
                    reportPlayback(playbackDetail)
                }

                override fun onCustomCommand(controller: MediaController, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                    if (this@MainActivity.controller === controller) {
                        when (command.customAction) {
                            playbackAttemptCommand.customAction -> onAttemptEvent(args)
                            playbackSessionStepCommand.customAction -> {
                                val direction = args.getInt("direction", 0)
                                if (direction != 0) step(if (direction > 0) 1 else -1)
                            }
                        }
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }).buildAsync()
        connection = future
        future.addListener({
            if (connection !== future || isDestroyed) return@addListener
            try {
                val player = future.get()
                controller = player
                if (playbackDetail == "播放器连接中断，按播放重新连接" || playbackDetail.startsWith("播放器连接失败：")) {
                    playbackDetail = ""
                }
                player.addListener(listener)
                syncSessionQueueState(player)
                streamSeekable = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                playing = player.playWhenReady
                playbackActive = player.isPlaying
                playbackState = player.playbackState
                applySuppressionReason(player.playbackSuppressionReason)
                if (ActiveQueue.attempt.accepts(player.currentMediaItem?.mediaId)) {
                    loadedKey = queue.getOrNull(queueIndex)?.key.orEmpty()
                    listener.onTracksChanged(player.currentTracks)
                    if (playbackPhase == PlaybackPhase.Connecting) {
                        playbackPhase = if (playbackState == Player.STATE_READY) PlaybackPhase.Ready else PlaybackPhase.Buffering
                    }
                    if (playbackState == Player.STATE_ENDED) finishCurrentTrack()
                } else if (playbackPhase == PlaybackPhase.Connecting) playbackPhase = PlaybackPhase.Idle
                /* Restore paused by default: reopening the app keeps where you stopped unless autoResume is enabled. */
                val at = resumePending
                if (at >= 0 && queue.isNotEmpty()) {
                    resumePending = -1
                    playAt(
                        queueIndex,
                        openPlayer = false,
                        autoplay = shouldAutoResumeOnLaunch(retryPlayback, autoResume, activeMv != null),
                        startAt = at,
                        allowAutoSkip = retryPlayback,
                    )
                } else if (retryPlayback && queue.isNotEmpty()) {
                    playAt(queueIndex, openPlayer = false, startAt = positionMs, sourceSong = ephemeralSourceOverride())
                }
                syncSessionQueueState(player)
            } catch (e: Exception) {
                playbackPhase = PlaybackPhase.Failed
                playbackDetail = "播放器连接失败：${e.cause?.message ?: e.message}"
                reportPlayback(playbackDetail)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // Forwarding member APIs preserving exact call sites across tv.prism.ui.* and androidTest.
    internal fun resetStream(player: Player?, pause: Boolean = true) = resetStreamImpl(player, pause)
    internal fun trustedPosition(player: Player? = controller): Long = trustedPositionImpl(player)
    internal fun onAttemptEvent(data: Bundle) = onAttemptEventImpl(data)
    internal fun searchUsingSources(ids: Set<String>) = searchUsingSourcesImpl(ids)
    internal fun search(query: String, append: Boolean = false, focusResults: Boolean = true, navigating: Boolean = false) =
        searchImpl(query, append, focusResults, navigating)
    internal fun captureBrowse(): BrowseSnapshot? = captureBrowseImpl()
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
    internal fun playQueue(songs: List<Song>, index: Int = 0, radio: Boolean = false, radarSession: PersonalRadarSession? = null) =
        playQueueImpl(songs, index, radio, radarSession)
    internal fun playPersonalRadar(
        plugin: Plugin, songs: List<Song>, startIndex: Int = 0,
        loadedPage: Int = 1, hasMore: Boolean = true, shuffle: Boolean = false,
    ) = playPersonalRadarImpl(plugin, songs, startIndex, loadedPage, hasMore, shuffle)
    internal fun playCollection(songs: List<Song>, shuffle: Boolean = false) = playCollectionImpl(songs, shuffle)
    internal fun playSingle(song: Song) = playSingleImpl(song)
    internal fun playAlternateSource(
        original: Song, candidateSong: Song, matchesRecording: Boolean = false,
        targetQueueIndex: Int = -1, preservePauseState: Boolean = false,
    ) = playAlternateSourceImpl(original, candidateSong, matchesRecording, targetQueueIndex, preservePauseState)
    internal fun enqueueSong(song: Song, next: Boolean) = enqueueSongImpl(song, next)
    internal fun partySearch(clientId: String, query: String, append: Boolean = false) = partySearchImpl(clientId, query, append)
    internal fun changePartySearchSource(clientId: String, id: String) = changePartySearchSourceImpl(clientId, id)
    internal fun enqueuePartySong(song: Song, next: Boolean, guest: String, clientId: String = "") =
        enqueuePartySongImpl(song, next, guest, clientId)
    internal fun removeQueueItem(index: Int) = removeQueueItemImpl(index)
    internal suspend fun radioCandidates(): Pair<List<Song>, Boolean> = radioCandidatesImpl()
    internal fun startRadio(restart: Boolean = false, keepCurrent: Boolean = false) = startRadioImpl(restart, keepCurrent)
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
    internal fun loadLyrics(plugin: Plugin?, song: Song) = loadLyricsImpl(plugin, song)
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
    internal suspend fun requestCredentialBackup(): String = requestCredentialBackupImpl()
    internal suspend fun requestPhoneBackupRestore(value: String): String = requestPhoneBackupRestoreImpl(value)
    internal fun restorePhoneBackup(value: String) = restorePhoneBackupImpl(value)
    internal suspend fun importMusicFreePhoneBackup(raw: String): MusicFreeImportResult = importMusicFreePhoneBackupImpl(raw)
    internal fun searchTypeChoices(active: List<Plugin>): List<Pair<String, String>> = searchTypeChoicesImpl(active)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
    }

    /* androidx 把 ComponentActivity.dispatchKeyEvent 标成库内可见，只是不想让外部改它的
       按键分发；遥控器需要在视图之前拦媒体键与熄屏唤醒键，只能在这里接，按原意抑制。 */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) tv.prism.ui.widgets.PointerHoverGate.recordKeyDown()
        if (!::plugins.isInitialized) return super.dispatchKeyEvent(event)
        // Consume the whole wake press; a fresh down also recovers from a missing key-up.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) wakeKeys.remove(event.keyCode)
        if (event.keyCode in wakeKeys) {
            if (event.action == KeyEvent.ACTION_UP) wakeKeys.remove(event.keyCode)
            return true
        }
        val wakeKey = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SEARCH,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_SELECT -> true
            else -> false
        }
        if (playerScreenOff && playerOpen && wakeKey) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                wakeKeys.add(event.keyCode)
                playerScreenOff = false
            }
            return true
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (event.action == KeyEvent.ACTION_UP && event.keyCode == repeatedDirection) {
                    repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
                } else if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
                        lastDirectionRepeatAt = 0
                    } else {
                        repeatedDirection = event.keyCode
                        if (event.eventTime - lastDirectionRepeatAt < 42L) return true
                        lastDirectionRepeatAt = event.eventTime
                    }
                }
            }
        }
        if (activeMv != null && event.keyCode in setOf(
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            )) {
            dispatchWithFocusRecovery(event)
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> { step(1); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { step(-1); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlayback(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { pausePlayback(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { resumePlayback(); return true }
                KeyEvent.KEYCODE_SEARCH -> { page = "search"; return true }
                /* Remotes have a MENU key that long-press does not cover. The queue is the
                   thing with no other one-press door on the home page. */
                KeyEvent.KEYCODE_MENU -> {
                    dispatchWithFocusRecovery(event)
                    return true
                }
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_UP) {
            if (dispatchWithFocusRecovery(event)) return true
            if (activeMv == null && queue.isNotEmpty()) queueOpen = true
            return true
        }
        /* The TV IME can swallow the first BACK while a text field is its target, which would
           strand the press before the app's BackHandler sees it. On TV, closing it here lets the
           same press through so BACK navigates in one press; on touch/car devices, let the open
           IME consume the first BACK to dismiss itself without leaving the current page. */
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_DOWN && activeDeviceProfile.isTv) {
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            if (imm?.isAcceptingText == true) imm.hideSoftInputFromWindow(window.decorView.windowToken, 0)
        }
        val dispatched = dispatchWithFocusRecovery(event)
        // Some TV keyboards leave BACK's release unhandled by the platform back bridge.
        // Child players/dialogs keep their handled events; only an unhandled release falls back.
        if (!dispatched && event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return dispatched
    }

    @SuppressLint("RestrictedApi") // Forward unhandled keys through ComponentActivity's dispatcher.
    internal fun dispatchWithFocusRecovery(event: KeyEvent): Boolean {
        return try {
            super.dispatchKeyEvent(event)
        } catch (e: IllegalStateException) {
            val noActiveFocus = e.message == "Event can't be processed because we do not have an active focus target."
            val detachedTarget = e.message?.contains("FocusRequester is not initialized") == true
            if (!noActiveFocus && !detachedTarget) throw e
            if (event.action == KeyEvent.ACTION_DOWN) wakeKeys.add(event.keyCode)
            if (noActiveFocus) {
                // Android can still consider the Compose view focused after its internal
                // target disappears. Reacquire view focus after the current dispatch finishes.
                val owner = currentFocus ?: window.decorView
                owner.post {
                    if (!isFinishing && !isDestroyed && owner.isAttachedToWindow && owner.hasWindowFocus()) {
                        owner.clearFocus()
                        owner.requestFocus()
                    }
                }
                focusRecovery++
                /* BACK／菜单不重放：换了上下文再做一次就串味了。 */
                if (event.action == KeyEvent.ACTION_DOWN && !replaying && event.keyCode in replayableKeys) replayKey = KeyEvent(event)
            }
            /* BACK is the one key that must never be dropped: a detail whose focused node
               was just replaced would otherwise need a second press to go back at all. */
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (swallowedBackDown != event.downTime) {
                        swallowedBackDown = event.downTime
                        onBackPressedDispatcher.onBackPressed()
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    val matchedDown = swallowedBackDown == event.downTime
                    swallowedBackDown = -1L
                    if (!matchedDown && !event.isCanceled) {
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
            android.util.Log.w("PrismFocus", "焦点暂不可用，忽略本次按键 ${event.keyCode}；恢复焦点=$noActiveFocus")
            true
        }
    }

    @OptIn(ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onDestroy() {
        radioJob?.cancel(); radioAdvanceJob?.cancel()
        personalRadarJob?.cancel(); personalRadarAdvanceJob?.cancel()
        if (::appUpdates.isInitialized) { updateJob?.cancel(); appUpdates.cancelNetwork() }
        closePhoneSessions()
        recovery?.ready?.cancel(); recovery = null; recoveryMemory = null
        lyricJob?.cancel(); resolving?.cancel(); resolvePlayIntent.clear()
        val previous = controller
        controller = null
        syncSessionQueueState(previous, Triple(false, false, false))
        previous?.removeListener(listener)
        connection?.let { MediaController.releaseFuture(it); connection = null }
        super.onDestroy()
    }

    override fun onStop() {
        repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
        lastDirectionRepeatAt = 0
        playerScreenOff = false
        screenOffSettled = true
        wakeKeys.clear()
        if (::resumeStore.isInitialized && !exitingAfterResumeSave) saveResume()
        closePhoneSessions()
        super.onStop()
    }
}

internal data class BrowseSnapshot(
    val title: String, val kind: String, val item: JSONObject, val pluginId: String,
    val songs: List<Song>, val page: Int, val more: Boolean, val status: String,
    val albums: List<JSONObject>, val info: JSONObject?,
    val albumPage: Int = 1, val albumMore: Boolean = false,
)

internal data class BrowseReturn(val page: String, val playerOpen: Boolean, val browse: BrowseSnapshot?, val focusKey: String = "", val playerMenuRow: String? = null)

internal fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, (ms / 1000) % 60)

internal fun directorySize(dir: java.io.File): Long =
    dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

internal fun clearDirectory(dir: java.io.File, except: java.io.File? = null) {
    dir.listFiles()?.forEach { if (it != except) it.deleteRecursively() }
}

@Composable
internal fun LoadingStatus(status: String, fontSize: Int) {
    if (status.startsWith("正在加载")) PrismLoadingSkeleton(status)
    else Text(status, color = LocalPrismColors.current.muted, fontSize = fontSize.sp)
}
