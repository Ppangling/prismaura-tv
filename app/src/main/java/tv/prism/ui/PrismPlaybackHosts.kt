package tv.prism.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tv.prism.LyricSearch
import tv.prism.canSearchLyrics
import tv.prism.MainActivity
import tv.prism.toggleRadio
import tv.prism.TrackMenuTarget
import tv.prism.cancelStreamSwapImpl
import tv.prism.library.LibraryState
import tv.prism.library.Song
import tv.prism.lyrics.LyricCalibration
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricSources
import tv.prism.playback.ActiveQueue
import tv.prism.playback.PlaybackMode
import tv.prism.playback.alternateSongSources
import tv.prism.playback.mvQualityLabel
import tv.prism.playback.qualityLadder
import tv.prism.playback.qualityOptions
import tv.prism.sources.Plugin
import tv.prism.ui.playback.PrismMiniPlayer
import tv.prism.ui.widgets.*

@Stable
internal class MvOverlayController(
    private val activity: MainActivity,
) {
    var mvResolving by mutableStateOf(false)
    private var mvRequestToken by mutableIntStateOf(0)
    private var mvJob: Job? = null
    var mvSwitchNotice by mutableStateOf<Pair<Int, String>?>(null)
    var mvError by mutableStateOf("")
    var mvQualitySwitching by mutableStateOf("")
    var activeMvQueueIndex by mutableStateOf<Int?>(null)
    var activeMvEntryId by mutableStateOf<String?>(null)
    private var resumeAfterMv by mutableStateOf(false)

    fun resetWhenMvClosed() {
        mvJob?.cancel()
        mvJob = null
        mvResolving = false
        mvQualitySwitching = ""
        mvSwitchNotice = null
        activeMvQueueIndex = null
        activeMvEntryId = null
        resumeAfterMv = false
    }

    fun cancelPendingOpen() {
        if (!mvResolving || activity.activeMv != null) return
        mvRequestToken++
        mvJob?.cancel()
        mvJob = null
        mvResolving = false
        mvQualitySwitching = ""
        mvSwitchNotice = null
    }

    fun closeMv() {
        mvRequestToken++
        mvJob?.cancel()
        mvJob = null
        mvResolving = false
        mvSwitchNotice = null
        activity.activeMv = null
        activity.activeMvSong = null
        activeMvQueueIndex = null
        activeMvEntryId = null
        activity.reportPlayback("")
        val shouldResume = resumeAfterMv
        resumeAfterMv = false
        if (shouldResume) {
            val player = activity.controller
            if (player != null && player.currentMediaItem != null &&
                activity.playbackState != androidx.media3.common.Player.STATE_IDLE &&
                activity.playbackState != androidx.media3.common.Player.STATE_ENDED
            ) {
                // Gently fade music back in over 320ms to avoid an abrupt loudness jump exiting MV.
                player.volume = 0.15f
                player.play()
                activity.lifecycleScope.launch {
                    try {
                        for (step in 1..10) {
                            delay(32)
                            if (activity.activeMv != null) break
                            player.volume = (0.15f + 0.85f * (step / 10f)).coerceIn(0f, 1f)
                        }
                    } finally {
                        player.volume = 1f
                    }
                }
            } else {
                activity.resumePlayback()
            }
        }
    }

    fun openMv(
        song: Song?,
        qualityOverride: String? = null,
        queueIndex: Int? = null,
        queueEntryId: String? = null,
    ) {
        if (song == null || mvResolving) return
        val switchingSame = qualityOverride != null && activity.activeMv != null && activity.activeMvSong?.key == song.key
        val initialPlayIntent = activity.effectivePlayIntent()
        val prefs = activity.getSharedPreferences("mv_progress", android.content.Context.MODE_PRIVATE)
        val savedQuality = prefs.getString("pref_mv_quality", null)
        val token = ++mvRequestToken
        mvResolving = true
        mvQualitySwitching = qualityOverride.orEmpty()
        mvError = ""
        mvJob = activity.lifecycleScope.launch {
            if (switchingSame) mvSwitchNotice = token to "正在切换至 ${mvQualityLabel(qualityOverride!!)}…"
            else if (activity.activeMv != null) mvSwitchNotice = token to "正在加载 MV…"
            else if (activity.playerOpen) activity.reportPlayback("正在解析 MV…")
            else activity.status = "正在加载 MV：${song.title}"
            try {
                val source = withTimeoutOrNull(15_000) {
                    activity.plugins.resolveVideo(song, preferredQuality = savedQuality, selectedQuality = qualityOverride)
                } ?: error("音源没有返回可播放的 MV 地址，或请求已超时")
                if (token != mvRequestToken) return@launch
                if (activity.activeMv == null) {
                    resumeAfterMv = activity.effectivePlayIntent() || initialPlayIntent
                }
                activity.playerScreenOff = false
                activity.cancelStreamSwapImpl()
                activity.pausePlayback()
                if (qualityOverride != null) prefs.edit().putString("pref_mv_quality", qualityOverride).apply()
                val previousUrl = activity.activeMv?.url.orEmpty()
                mvSwitchNotice = if (switchingSame) {
                    val label = source.availableQualities.firstOrNull { it.key.equals(source.quality, ignoreCase = true) }?.label
                        ?: mvQualityLabel(source.quality.ifBlank { qualityOverride!! })
                    if (previousUrl.isNotBlank() && source.url == previousUrl) {
                        token to "该音源此曲仅提供单一画质流"
                    } else {
                        token to "已切换至 $label"
                    }
                } else {
                    null
                }
                val resolvedEntryId = queueEntryId
                    ?: queueIndex?.takeIf { activity.queue.getOrNull(it)?.key == song.key }?.let { ActiveQueue.entryIdAt(it) }
                    ?: if (switchingSame) activeMvEntryId else null
                    ?: activity.queueIndex.takeIf { activity.queue.getOrNull(it)?.key == song.key }?.let { ActiveQueue.entryIdAt(it) }
                val resolvedQueueIndex = resolvedEntryId
                    ?.let { id -> ActiveQueue.indexOfEntryId(id).takeIf { it in activity.queue.indices && activity.queue[it].key == song.key } }
                    ?: queueIndex?.takeIf { activity.queue.getOrNull(it)?.key == song.key }
                    ?: if (switchingSame) activeMvQueueIndex?.takeIf { activity.queue.getOrNull(it)?.key == song.key } else null
                    ?: activity.queueIndex.takeIf { activity.queue.getOrNull(it)?.key == song.key }
                activeMvEntryId = resolvedEntryId
                activeMvQueueIndex = resolvedQueueIndex
                activity.activeMvSong = song
                activity.activeMv = source
                activity.reportPlayback("")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token == mvRequestToken) {
                    val rawDetail = "MV 解析失败：${e.message ?: "音源不可用"}"
                    val shortHint = "MV 暂不可用"
                    if (activity.activeMv != null) mvSwitchNotice = token to rawDetail
                    if (activity.queue.getOrNull(activity.queueIndex)?.key == song.key) mvError = shortHint
                    activity.reportPlayback(rawDetail)
                }
            } finally {
                if (token == mvRequestToken || mvJob === coroutineContext[Job]) {
                    mvResolving = false
                    mvQualitySwitching = ""
                    mvJob = null
                }
            }
        }
    }
}

@Composable
internal fun MainActivity.rememberMvOverlayController(): MvOverlayController {
    val controller = remember(this) { MvOverlayController(this) }
    val currentTrackKey = queue.getOrNull(queueIndex)?.key
    LaunchedEffect(currentTrackKey) {
        controller.mvError = ""
        controller.cancelPendingOpen()
    }
    LaunchedEffect(activeMv) {
        if (activeMv == null) {
            controller.resetWhenMvClosed()
        }
    }
    return controller
}

@Composable
internal fun MainActivity.PrismMiniPlayerHost(
    shellFocus: PrismShellFocusState,
    overlays: PrismOverlayState,
    visibleLyrics: List<LyricLine>,
    hasSearchResults: Boolean,
    searchSuggestionsVisible: Boolean,
    libraryActiveFeed: AccountFeedRoute?,
    pluginActiveFeed: AccountFeedRoute?,
    selectedList: String,
    pageScope: CoroutineScope,
    entryFocus: (String) -> FocusAnchor?,
    onEnterPage: (String) -> Unit,
) {
    PrismMiniPlayer(
        song = queue.getOrNull(queueIndex),
        playbackSource = playbackSong(),
        playbackFailed = playbackPhase == tv.prism.playback.PlaybackPhase.Failed,
        playbackMessage = playbackPhase.takeIf { it.holdControls }?.message.orEmpty(),
        playing = (if (resolving?.isActive == true) effectivePlayIntent() else playing) && !playerOpen && activeMv == null,
        // Read the playback clock inside the mini player so progress ticks do not
        // invalidate the surrounding page content (including home shelf cards).
        progress = {
            val total = durationMs
            if (total > 0) (positionMs.toFloat() / total).coerceIn(0f, 1f) else 0f
        },
        lyrics = visibleLyrics,
        lyricPosition = { positionMs - lyricCalibrationMs },
        showLyric = showMiniLyrics,
        visible = !playerOpen && activeMv == null,
        onOpen = {
            if (queue.getOrNull(queueIndex) == null) {
                onEnterPage("search")
            } else {
                overlays.playerOrigin = page to shellFocus.miniFocus
                playerMenuRestoreRow = null
                playerOpen = true
            }
        },
        onToggle = { togglePlayback() },
        openFocus = shellFocus.miniFocus,
        upTarget = {
            if (page == "search" && hasSearchResults) shellFocus.searchResultsFocus else entryFocus(page)
        },
        upMemory = shellFocus.bodyFocusMemory,
        upRestore = {
            when {
                page == "home" -> {
                    val remembered = shellFocus.homeFocusMemory.value
                    if (remembered != null && runCatching { remembered.requestFocus() }.getOrDefault(false)) {
                        true
                    } else if (entryFocus("home")?.requestIfAttached() == true) {
                        true
                    } else {
                        pageScope.launch {
                            runCatching { shellFocus.homeListState.scrollToItem(0) }
                            repeat(4) {
                                withFrameNanos { }
                                if (entryFocus("home")?.requestIfAttached() == true) return@launch
                            }
                            shellFocus.focusActiveTab(page)
                        }
                        true
                    }
                }
                page == "search" && !searchSuggestionsVisible -> {
                    val memory = shellFocus.searchFocusMemory.value
                    if (memory == null) {
                        false
                    } else {
                        shellFocus.searchNavigationScope.coroutineContext.cancelChildren()
                        shellFocus.searchNavigationScope.launch {
                            val (requester, index, _) = memory
                            if (!requester.requestAfterScroll { shellFocus.searchListState.scrollToItem(index) }
                                && !shellFocus.searchResultsFocus.requestIfAttached()
                            ) {
                                shellFocus.searchInputFocus.requestIfAttached()
                            }
                        }
                        true
                    }
                }
                page == "discover" && (browseItem != null || discoverySession.chartSelection != null) -> {
                    val detailList = if (browseItem != null) shellFocus.browseSongListState else shellFocus.chartSongListState
                    val memory = shellFocus.detailFocusMemory.value
                    if (memory == null) {
                        false
                    } else {
                        pageScope.launch {
                            val (requester, row) = memory
                            if (!requester.requestAfterScroll { detailList.scrollToItem(row) }
                                && !shellFocus.detailHeaderFocus.requestIfAttached()
                            ) {
                                shellFocus.focusActiveTab(page)
                            }
                        }
                        true
                    }
                }
                page == "discover" -> {
                    val memory = shellFocus.discoverFocusMemory.value
                    if (memory == null) {
                        false
                    } else {
                        pageScope.launch {
                            val (requester, row) = memory
                            runCatching { shellFocus.activeDiscoverList.scrollToItem(row) }
                            repeat(4) { withFrameNanos { } }
                            if (!runCatching { requester.requestFocus() }.getOrDefault(false)
                                && !shellFocus.discoverEntryFocus.requestIfAttached()
                            ) {
                                shellFocus.focusActiveTab(page)
                            }
                        }
                        true
                    }
                }
                page == "library" && libraryActiveFeed != null -> {
                    val memory = shellFocus.accountFeedFocusMemory.value
                    if (memory == null) {
                        false
                    } else {
                        pageScope.launch {
                            val (requester, row) = memory
                            if (!requester.requestAfterScroll { shellFocus.accountFeedListState.scrollToItem(row) }
                                && !shellFocus.accountFeedEntryFocus.requestIfAttached()
                            ) {
                                shellFocus.focusActiveTab(page)
                            }
                        }
                        true
                    }
                }
                page == "library" && selectedList == "cloud" -> {
                    val memory = shellFocus.libraryCloudFocusMemory.value
                    if (memory == null) {
                        false
                    } else {
                        pageScope.launch {
                            val (requester, row) = memory
                            if (!requester.requestAfterScroll { shellFocus.libraryCloudListState.scrollToItem(row) }
                                && !shellFocus.libraryContentFocus.requestIfAttached()
                                && !shellFocus.libraryEmptyFocus.requestIfAttached()
                            ) {
                                shellFocus.focusActiveTab(page)
                            }
                        }
                        true
                    }
                }
                page == "plugins" && pluginActiveFeed != null -> {
                    val memory = shellFocus.accountFeedFocusMemory.value
                    if (memory == null) {
                        false
                    } else {
                        pageScope.launch {
                            val (requester, row) = memory
                            if (!requester.requestAfterScroll { shellFocus.accountFeedListState.scrollToItem(row) }
                                && !shellFocus.accountFeedEntryFocus.requestIfAttached()
                            ) {
                                shellFocus.focusActiveTab(page)
                            }
                        }
                        true
                    }
                }
                else -> false
            }
        },
    )
}

@Composable
internal fun MainActivity.PrismFullscreenPlayerHost(
    allPlugins: List<Plugin>,
    activePlugins: List<Plugin>,
    mvCapableIds: Set<String>,
    libraryState: LibraryState,
    visibleLyrics: List<LyricLine>,
    mvController: MvOverlayController,
    overlays: PrismOverlayState,
    motionEnabled: Boolean,
    visualTier: AuraVisualTier,
    onOpenSubjectFromPlayer: (Song, String, String) -> Unit,
) {
    val currentPlaybackSong = playbackSong()
    val currentPlaybackPlugin = currentPlaybackSong?.let { target ->
        allPlugins.firstOrNull { it.id == target.pluginId }
    }
    LaunchedEffect(
        playerOpen,
        queueIndex,
        currentPlaybackSong?.key,
        currentPlaybackPlugin?.source,
        currentPlaybackPlugin?.metadata?.optJSONArray("supportedQualities")?.toString(),
        currentPlaybackPlugin?.variables?.toString(),
    ) {
        availableTiers = emptyList()
        if (!playerOpen || currentPlaybackSong == null) return@LaunchedEffect
        val plugin = currentPlaybackPlugin ?: return@LaunchedEffect
        availableTiers = qualityOptions(plugin, currentPlaybackSong)
    }
    LaunchedEffect(
        firstFrameDrawn,
        currentPlaybackSong?.key,
        playbackPhase,
        lyricSongKey,
    ) {
        if (!firstFrameDrawn || playbackPhase != tv.prism.playback.PlaybackPhase.Ready) return@LaunchedEffect
        val target = currentPlaybackSong ?: return@LaunchedEffect
        if (lyricSongKey.isNotEmpty() && lyricSongKey != target.key && lyricJob?.isActive != true && resolving?.isActive != true) {
            lyricCalibrationMs = LyricCalibration.load(this@PrismFullscreenPlayerHost, target.key)
            loadLyrics(currentPlaybackPlugin, target)
        }
    }

    val playerMotion = motionEnabled && visualTier != AuraVisualTier.Lite
    AnimatedVisibility(
        visible = playerOpen,
        enter = fadeIn(tween(if (playerMotion) 220 else 0, easing = FastOutSlowInEasing)) +
            scaleIn(tween(if (playerMotion) 240 else 0, easing = FastOutSlowInEasing), initialScale = .975f),
        exit = fadeOut(tween(if (playerMotion) 150 else 0, easing = FastOutSlowInEasing)) +
            scaleOut(tween(if (playerMotion) 160 else 0, easing = FastOutSlowInEasing), targetScale = .985f),
    ) {
        Box(Modifier.fillMaxSize()) {
            val song = queue.getOrNull(queueIndex)
            val playerVisible = playerOpen && !playerScreenOff && activeMv == null
            val ladder = remember(currentPlaybackSong?.key, currentPlaybackPlugin) {
                val target = currentPlaybackSong ?: song
                val owner = currentPlaybackPlugin ?: allPlugins.firstOrNull { it.id == target?.pluginId }
                if (target == null || owner == null || target.pluginId == "local") emptyList()
                else qualityLadder(owner, target)
            }
            if (!playerScreenOff || !screenOffSettled) {
                CompositionLocalProvider(
                    LocalAuraMotion provides (motionEnabled && playerVisible),
                ) {
                    PrismBackground {
                        val streamSong = playbackSong() ?: song
                        val otherSources = remember(song, activePlugins) {
                            song?.let { alternateSongSources(it, activePlugins) }.orEmpty()
                        }
                        val canRestoreOriginalSource = remember(song, streamSong, activePlugins) {
                            song != null && streamSong != null && streamSong.key != song.key && (
                                song.pluginId == "local" ||
                                    activePlugins.any { it.id == song.pluginId && it.capabilities.has("media") }
                            )
                        }
                        val externalLyricSources = enabledExternalLyricSources()
                        tv.prism.ui.playback.PrismPlayer(
                            song,
                            visibleLyrics,
                            lyricStatus,
                            { positionMs },
                            durationMs,
                            if (resolving?.isActive == true) effectivePlayIntent() else playing,
                            playMode,
                            song != null && libraryState.favorites.any { it.key == song.key },
                            tierFor(song),
                            playingQuality,
                            playbackIndices().indexOf(queueIndex).coerceAtLeast(0),
                            queue.size,
                            playbackPhase,
                            playbackDetail,
                            streamFormat,
                            streamSeekable = streamSeekable,
                            playbackSource = streamSong,
                            onOtherSources = if (song != null && (otherSources.isNotEmpty() || canRestoreOriginalSource)) {
                                {
                                    overlays.playerSourceChooser = song to tv.prism.playback.rankAlternatePlugins(
                                        otherSources,
                                        pinnedCounts = pinnedSources.pluginCounts(),
                                        searchLatencies = searchSession.latenciesSnapshot(),
                                    )
                                }
                            } else null,
                            hasMv = song != null && song.hasMv && song.pluginId in mvCapableIds,
                            mvResolving = mvController.mvResolving,
                            mvError = mvController.mvError,
                            mvOpen = activeMv != null,
                            visible = playerVisible,
                            overlayOpen = overlays.playerSourceChooser != null || queueOpen || radioMenuOpen ||
                                phoneSessions.dialogVisible || overlays.pendingSong != null ||
                                overlays.trackMenu != null || overlays.subjectMenu != null ||
                                overlays.collectionMenu != null || updateDialogOpen ||
                                pluginReplacements.isNotEmpty() || remoteConfirmation != null,
                            readPosition = { trustedPosition() },
                            lyricFontLevel = lyricFontLevel,
                            onLyricFontLevel = { level -> updatePreference("lyricFontLevel", level) },
                            hideHeading = hideHeading,
                            onHideHeading = { updatePreference("hideHeading", it.toString()) },
                            subLyrics = subLyrics,
                            onSubLyrics = { show -> updatePreference("subLyrics", show.toString()) },
                            lyricSource = lyricSourceOverride.orEmpty(),
                            lyricSourceLabel = lyricSourceLabel,
                            lyricActiveSource = lyricActiveSource,
                            lyricSearch = remember(streamSong, ActiveQueue.entryIdAt(queueIndex), activePlugins) {
                                val candidates = activePlugins.filter { it.canSearchLyrics() }
                                if (streamSong != null && candidates.isNotEmpty())
                                    LyricSearch(this@PrismFullscreenPlayerHost, streamSong, candidates)
                                else null
                            },
                            lyricPluginSearch = lyricPluginSearch,
                            lyricLrclib = LyricSources.LRCLIB in externalLyricSources,
                            lyricKugou = LyricSources.KUGOU in externalLyricSources,
                            lyricNetease = LyricSources.NETEASE in externalLyricSources,
                            lyricProbes = lyricProbes,
                            onProbeLyrics = { probeLyricSources() },
                            onLyricSource = { selectLyricSource(it) },
                            lyricOffsetMs = lyricCalibrationMs,
                            onLyricCalibration = { value ->
                                lyricCalibrationMs = value
                                playbackSong()?.let { LyricCalibration.save(this@PrismFullscreenPlayerHost, it.key, value) }
                            },
                            onScreenOff = { playerScreenOff = true; screenOffSettled = false },
                            onBack = { playerMenuRestoreRow = null; playerOpen = false },
                            onPlay = { togglePlayback() },
                            onPrevious = { step(-1) },
                            onNext = { step(1) },
                            onShuffle = {
                                val modes = PlaybackMode.entries
                                updatePreference("mode", modes[(modes.indexOf(playMode) + 1) % modes.size].id)
                                saveResume()
                            },
                            onModeStep = { dir ->
                                val modes = PlaybackMode.entries
                                updatePreference("mode", modes[(modes.indexOf(playMode) + dir + modes.size) % modes.size].id)
                                saveResume()
                            },
                            radioActive = ActiveQueue.radio,
                            radioLoading = radioLoading,
                            personalRadarActive = ActiveQueue.personalRadar?.hasMore == true,
                            onRadioToggle = { toggleRadio(keepCurrent = true) },
                            onRadioMenu = { radioMenuOpen = true },
                            onFavorite = { toggleFavorite(song) },
                            onSeek = { target -> seekPlayback(target) },
                            seekRevision = seekRevision,
                            onSongMenu = { current, focus ->
                                overlays.menuReturnFocus = focus
                                overlays.trackMenu = TrackMenuTarget(
                                    current,
                                    list = "player",
                                    queueIndex = queueIndex,
                                    queueEntryId = ActiveQueue.entryIdAt(queueIndex),
                                )
                            },
                            onAddToPlaylist = { current, focus ->
                                overlays.menuReturnFocus = focus
                                overlays.pendingSong = current
                            },
                            onRemoveFromQueue = if (song != null && queueIndex in queue.indices) {
                                val targetIndex = queueIndex
                                val targetEntryId = ActiveQueue.entryIdAt(targetIndex)
                                val targetSong = song
                                {
                                    val liveIndex = targetEntryId?.let { ActiveQueue.indexOfEntryId(it) }
                                        ?.takeIf { it in queue.indices && queue[it].key == targetSong.key }
                                        ?: targetIndex.takeIf { it in queue.indices && queue[it].key == targetSong.key }
                                        ?: -1
                                    if (liveIndex !in queue.indices) {
                                        status = "播放列表已变化"
                                    } else {
                                        removeQueueItem(liveIndex)
                                        status = "已移出播放队列：${targetSong.title}"
                                    }
                                }
                            } else null,
                            onArtist = song?.let { s -> { onOpenSubjectFromPlayer(s, "artist", "artist") } },
                            onAlbum = song?.let { s -> { onOpenSubjectFromPlayer(s, "album", "album") } },
                            onQueue = { queueOpen = true },
                            onMv = {
                                mvController.openMv(
                                    song,
                                    queueIndex = queueIndex,
                                    queueEntryId = ActiveQueue.entryIdAt(queueIndex),
                                )
                            },
                            tiers = availableTiers.filterNot { it in unsupportedTiers[playbackSong()?.key].orEmpty() },
                            ladder = ladder,
                            qualityEnabled = (playbackSong() ?: song)?.pluginId?.let { it != "local" } ?: false,
                            qualitySwitching = qualitySwitching,
                            qualityNotice = qualityNotice,
                            onSelectQuality = { tier -> switchQuality(tier) },
                            menuStartRow = playerMenuRestoreRow,
                            onMenuStartConsumed = { playerMenuRestoreRow = null },
                            oledPixelShift = oledPixelShift,
                            galleryStyle = galleryStyle,
                            playerIdleMinutes = if (playerIdleEnabled) playerIdleMinutes else 0,
                            playerIdleAction = playerIdleAction,
                        )
                    }
                }
            }
            val curtain = remember { Animatable(0f) }
            LaunchedEffect(playerScreenOff, screenOffSettled, motionEnabled) {
                when {
                    playerScreenOff && !screenOffSettled -> {
                        if (motionEnabled) curtain.animateTo(1f, tween(780, easing = FastOutSlowInEasing)) else curtain.snapTo(1f)
                        screenOffSettled = true
                    }
                    !playerScreenOff && curtain.value > 0f -> {
                        repeat(2) { withFrameNanos { } }
                        if (motionEnabled) curtain.animateTo(0f, tween(380, easing = FastOutSlowInEasing)) else curtain.snapTo(0f)
                    }
                }
            }
            if (curtain.value > 0f) {
                Box(
                    Modifier.fillMaxSize()
                        .alpha(curtain.value)
                        .background(Color.Black)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    awaitPointerEvent().changes.forEach { it.consume() }
                                }
                            }
                        },
                )
            }
            if (playerScreenOff || curtain.value > 0f) {
                tv.prism.ui.playback.PrismScreenOff(
                    active = playerScreenOff,
                    keepAwake = playerScreenOff && playing && playbackState in setOf(Player.STATE_READY, Player.STATE_BUFFERING),
                    motion = motionEnabled,
                    settled = screenOffSettled,
                    onWake = { playerScreenOff = false },
                )
            }
        }
    }
}

@Composable
internal fun MainActivity.PrismMvPlayerHost(
    mvCapableIds: Set<String>,
    visibleLyrics: List<LyricLine>,
    mvController: MvOverlayController,
) {
    val source = activeMv ?: return
    val mvSong = activeMvSong ?: queue.getOrNull(queueIndex)
    val queueMvEntries = remember(queue, queueIndex, playMode, mvCapableIds) {
        playbackIndices().mapNotNull { idx ->
            val candidate = queue.getOrNull(idx) ?: return@mapNotNull null
            if (candidate.hasMv && candidate.pluginId in mvCapableIds) {
                Triple(idx, candidate, ActiveQueue.entryIdAt(idx))
            } else null
        }
    }
    val mvPos = mvSong?.let { s ->
        val byEntry = mvController.activeMvEntryId?.let { id ->
            queueMvEntries.indexOfFirst { it.third == id && it.second.key == s.key }
        } ?: -1
        if (byEntry >= 0) byEntry
        else {
            val byIdx = mvController.activeMvQueueIndex?.let { idx ->
                queueMvEntries.indexOfFirst { it.first == idx && it.second.key == s.key }
            } ?: -1
            if (byIdx >= 0) byIdx
            else {
                val byCurrent = queueMvEntries.indexOfFirst { it.first == queueIndex && it.second.key == s.key }
                if (byCurrent >= 0) byCurrent else queueMvEntries.indexOfFirst { it.second.key == s.key }
            }
        }
    } ?: -1
    val prevMvEntry = if (mvPos > 0) queueMvEntries[mvPos - 1] else null
    val nextMvEntry = if (mvPos >= 0 && mvPos < queueMvEntries.lastIndex) queueMvEntries[mvPos + 1] else null
    val currentQueueEntryId = ActiveQueue.entryIdAt(queueIndex)
    val sameAsQueueTrack = when {
        mvController.activeMvEntryId != null && currentQueueEntryId != null ->
            mvController.activeMvEntryId == currentQueueEntryId && mvSong?.key == queue.getOrNull(queueIndex)?.key
        mvController.activeMvQueueIndex != null ->
            mvController.activeMvQueueIndex == queueIndex && mvSong?.key == queue.getOrNull(queueIndex)?.key
        else -> mvSong?.key == queue.getOrNull(queueIndex)?.key
    }
    val mvLyrics = if (sameAsQueueTrack) visibleLyrics else emptyList()
    tv.prism.ui.playback.MvPlayer(
        source = source,
        title = mvSong?.title.orEmpty(),
        artist = mvSong?.artist.orEmpty(),
        progressKey = mvSong?.key.orEmpty(),
        songPositionMs = if (sameAsQueueTrack) trustedPosition() else 0L,
        songDurationMs = if (sameAsQueueTrack) durationMs else 0L,
        lyrics = mvLyrics,
        subLyrics = subLyrics,
        lyricOffsetMs = lyricCalibrationMs,
        qualitySwitching = mvController.mvQualitySwitching,
        onSelectQuality = mvSong?.let { target ->
            { q ->
                mvController.openMv(
                    target,
                    qualityOverride = q,
                    queueIndex = mvController.activeMvQueueIndex,
                    queueEntryId = mvController.activeMvEntryId,
                )
            }
        },
        onPrevMv = remember(prevMvEntry) {
            prevMvEntry?.let { (idx, target, entryId) ->
                { mvController.openMv(target, queueIndex = idx, queueEntryId = entryId) }
            }
        },
        onNextMv = remember(nextMvEntry) {
            nextMvEntry?.let { (idx, target, entryId) ->
                { mvController.openMv(target, queueIndex = idx, queueEntryId = entryId) }
            }
        },
        externalNotice = mvController.mvSwitchNotice,
        onRemoteSession = { session -> mvRemote = session },
        onClose = mvController::closeMv,
    )
}
