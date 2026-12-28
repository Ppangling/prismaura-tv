@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package tv.prism

import android.content.ComponentName
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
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
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.prism.diagnostics.AudioFormatSnapshot
import tv.prism.diagnostics.DiagnosticEventCategory
import tv.prism.diagnostics.RuntimeDiagnostics
import tv.prism.library.AppLibrary
import tv.prism.lyrics.LyricCalibration
import tv.prism.playback.ACTION_OPEN_PLAYER
import tv.prism.playback.ActiveQueue
import tv.prism.playback.EXTRA_OPEN_PLAYER
import tv.prism.playback.PersonalRadarSession
import tv.prism.playback.PinnedSources
import tv.prism.playback.PlaybackMode
import tv.prism.playback.PlaybackPhase
import tv.prism.playback.PlaybackService
import tv.prism.playback.ResumeStore
import tv.prism.playback.audioStreamLabel
import tv.prism.playback.playbackAttemptCommand
import tv.prism.playback.LoudnessProcessingSnapshot
import tv.prism.playback.playbackLoudnessConfigCommand
import tv.prism.playback.playbackLoudnessStatusCommand
import tv.prism.playback.playbackQueueStateCommand
import tv.prism.playback.playbackSessionStepCommand
import tv.prism.sources.AppPlugins
import tv.prism.sources.SourcePlatforms
import tv.prism.ui.LocalDeviceProfile
import tv.prism.ui.LocalPrismDensity
import tv.prism.ui.PrismApp
import tv.prism.ui.resolveDeviceProfile
import tv.prism.ui.resolveEffectiveDensity
import tv.prism.ui.widgets.AuraBrand
import tv.prism.ui.widgets.LocalPrismColors
import tv.prism.ui.widgets.PrismBackground
import tv.prism.ui.widgets.prismColors
import kotlin.math.abs

private data class StartupLocalBundle(
    val prefs: AppPreferencesSnapshot,
    val platformPrefs: android.content.SharedPreferences,
    val platformOverrides: Map<String, tv.prism.sources.MusicPlatform>,
    val searchPrefs: android.content.SharedPreferences,
    val library: tv.prism.library.MusicLibrary?,
    val savedResume: tv.prism.playback.PlaybackResume?,
)

internal fun MainActivity.applySuppressionReason(reason: Int) {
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

internal fun MainActivity.createPlayerListener(): Player.Listener = object : Player.Listener {
    override fun onEvents(player: Player, events: Player.Events) {
        if (player !== controller) return
        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            syncListening(player)
        }
    }

    override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
        streamSeekable = availableCommands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
    }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        playing = playWhenReady
        val currentAttempt = ActiveQueue.attempt.accepts(controller?.currentMediaItem?.mediaId)
        val saveIntent = when (playbackPhase) {
            PlaybackPhase.Ready, PlaybackPhase.Buffering -> currentAttempt
            // Quality fallback can clear the old item without pausing between candidates.
            PlaybackPhase.Switching -> qualitySwap != null || (currentAttempt && recovery == null)
            else -> false
        }
        if (saveIntent) saveResumeIfActive()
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
            stallWatchdog.onSeek(newPosition.positionMs, SystemClock.elapsedRealtime())
            seekRevision++
        }
    }
    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (!ActiveQueue.isActiveHost(hostId)) return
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

internal fun MainActivity.isOpenPlayerIntent(intent: Intent?): Boolean =
    intent?.action == ACTION_OPEN_PLAYER ||
        intent?.getBooleanExtra(EXTRA_OPEN_PLAYER, false) == true

internal fun MainActivity.openPlayerFromSessionIntent(): Boolean {
    if (queue.getOrNull(queueIndex) == null) return false
    playerScreenOff = false
    if (activeMv == null) playerOpen = true
    return true
}

internal fun MainActivity.handleSessionIntent(intent: Intent?) {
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

internal fun MainActivity.bootstrapOnCreate(savedInstanceState: Bundle?) {
    ActiveQueue.claimHost(hostId)
    appReady = false
    pendingOpenPlayer = false
    if (savedInstanceState == null) handleSessionIntent(intent)
    val activityContext = this
    val appContext = applicationContext
    val pluginLoad = if (isPluginsInitialized) null else lifecycleScope.async(Dispatchers.IO) { AppPlugins.get(appContext) }
    appUpdates = (application as PrismApplication).appUpdates
    if (!isResumeStoreInitialized) resumeStore = ResumeStore(this)
    pinnedSources = PinnedSources(this)
    val restoreQueue = queue.isEmpty()
    val needLibrary = !isLibraryInitialized
    val needSearchPrefs = !isSearchPreferencesInitialized
    val localLoad = lifecycleScope.async(Dispatchers.IO) {
        // Plugin and library readers also guard startup and expose failures in their error state.
        runCatching { tv.prism.library.RestoreJournal.beforeFirstRead(appContext) }
        AppPreferences.purgeLegacyDisplayPreferences(activityContext)
        val prefsSnapshot = AppPreferences.load(activityContext)
        val platformOverrides = SourcePlatforms.readOverrides(activityContext)
        val loadedSearchPrefs = if (needSearchPrefs) activityContext.getSharedPreferences("search", MODE_PRIVATE) else searchPreferences
        val loadedLibrary = if (needLibrary) AppLibrary.get(appContext) else null
        val savedResume = if (needLibrary && restoreQueue) resumeStore.read() else null
        StartupLocalBundle(
            prefs = prefsSnapshot,
            platformPrefs = platformOverrides.first,
            platformOverrides = platformOverrides.second,
            searchPrefs = loadedSearchPrefs,
            library = loadedLibrary,
            savedResume = savedResume,
        )
    }
    resumeRestoreDone = !needLibrary || !restoreQueue
    val (splashTheme, splashHue) = AppPreferences.loadSplashTheme(this)
    theme = splashTheme
    customThemeHue = splashHue
    val initialProfile = resolveDeviceProfile(this).also { activeDeviceProfile = it }
    WindowCompat.setDecorFitsSystemWindows(window, initialProfile.isTv)
    WindowCompat.getInsetsController(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (!initialProfile.isHandset) hide(WindowInsetsCompat.Type.systemBars())
    }
    RuntimeDiagnostics.setLocalConsoleCaptureEnabled(false)
    setContent {
        val config = LocalConfiguration.current
        val baseDensity = LocalDensity.current
        val containerSize = LocalWindowInfo.current.containerSize
        val profile = remember(config, containerSize) {
            resolveDeviceProfile(this@bootstrapOnCreate, config).also { activeDeviceProfile = it }
        }
        val effectiveDensity = remember(profile, baseDensity, config) {
            resolveEffectiveDensity(this@bootstrapOnCreate, profile, baseDensity)
        }
        val prismDensityOverride = if (abs(effectiveDensity.density - baseDensity.density) > 0.001f) effectiveDensity else null
        val handset = profile.isHandset
        val light = remember(theme, customThemeHue) { prismColors(theme, customThemeHue).isLight }
        LaunchedEffect(profile.isTv, handset, light) {
            if (handset) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { !light },
                    navigationBarStyle = SystemBarStyle.auto(0xE6FFFFFF.toInt(), 0x80101010.toInt()) { !light },
                )
                if (Build.VERSION.SDK_INT >= 28) {
                    window.attributes = window.attributes.apply {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            } else {
                WindowCompat.setDecorFitsSystemWindows(window, profile.isTv)
            }
        }
        val fullscreen = !handset || activeMv != null || (playerOpen && (playerScreenOff || playerFullVisual))
        LaunchedEffect(fullscreen) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreen) bars.hide(WindowInsetsCompat.Type.systemBars())
            else bars.show(WindowInsetsCompat.Type.systemBars())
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
        var pendingRadarRestore: PersonalRadarSession? = null
        try {
            val bundle = localLoad.await()
            SourcePlatforms.applyOverrides(bundle.platformPrefs, bundle.platformOverrides)
            if (!isSearchPreferencesInitialized) searchPreferences = bundle.searchPrefs
            applyAppPreferences(bundle.prefs, onPartyChanged = false)
            searchHistory = loadSearchHistory()
            recentArtists = loadRecentArtists()
            bundle.library?.let { loadedLibrary ->
                library = loadedLibrary
                val saved = bundle.savedResume
                // The service may already own the queue when the activity is recreated.
                if (queue.isEmpty() && saved != null) {
                    queue = saved.songs
                    queueIndex = saved.index
                    ActiveQueue.setCollection(saved.collectionId)
                    ActiveQueue.radio = saved.radio
                    ActiveQueue.radioRecent = saved.radioRecent
                    pendingRadarRestore = if (saved.radio) null else saved.personalRadar
                    ActiveQueue.order = ActiveQueue.order.restored(
                        saved.shuffleOrder, saved.index,
                        playMode == PlaybackMode.SHUFFLE && !saved.radio,
                    )
                    positionMs = if (timelineDurationMs < 0) 0L else saved.position
                    if (saved.finished) {
                        durationMs = positionMs
                        playbackPhase = PlaybackPhase.Finished
                    } else {
                        resumePending = positionMs
                        resumePendingWasPlaying = saved.wasPlaying
                    }
                }
            }
        } finally {
            resumeRestoreDone = true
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

internal fun MainActivity.startPlaybackAndMaintenanceImpl() {
    if (firstFrameDrawn || isDestroyed) return
    firstFrameDrawn = true
    val restoringQueue = resumePending >= 0
    connect()
    if (!restoringQueue) playbackSong()?.let { song ->
        /* 重建时后台服务仍在播这首歌：校准要和歌曲身份一起恢复，不能回默认 0。 */
        lyricCalibrationMs = LyricCalibration.load(this, song.key)
        val plugin = plugins.state.value.plugins.firstOrNull { it.id == song.pluginId }
        loadLyrics(plugin, song)
    }
    lifecycleScope.launch(Dispatchers.IO) { AppPlugins.schedule(this@startPlaybackAndMaintenanceImpl) }
    lifecycleScope.launch {
        delay(10_000)
        if (updateJob == null) updateJob = lifecycleScope.launch { appUpdates.check() }
    }
    lifecycleScope.launch {
        var nextResumeSave = SystemClock.elapsedRealtime() + 15_000L
        while (isActive) {
            val p = controller
            val activeHost = ActiveQueue.isActiveHost(hostId)
            /* While a restored track is still being prepared, the controller reports 0 and
               would overwrite the saved position with it. */
            if (p != null && ActiveQueue.attempt.accepts(p.currentMediaItem?.mediaId)) {
                positionMs = trustedPosition(p)
                val duration = p.duration
                if (duration > 0 && playbackState == Player.STATE_READY && qualitySwap?.replaced != true && recovery?.ready == null) {
                    if (durationMs != duration) durationMs = duration
                }
                if (activeHost) {
                    if (ActiveQueue.radio && p.isPlaying) ensureRadioTail()
                    if (ActiveQueue.personalRadar != null && p.isPlaying) ensurePersonalRadarTail()
                    checkPlaybackStall(p)
                    maybePreloadNext(p)
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (activeHost && now >= nextResumeSave) {
                saveResumeIfActive()
                nextResumeSave = now + 15_000L
            }
            val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            val playerVisible = playerOpen && !playerScreenOff && activeMv == null
            val miniVisible = !playerOpen && activeMv == null && queue.getOrNull(queueIndex) != null
            delay(if (foreground && (playerVisible || miniVisible)) 500 else 1_000)
        }
    }
}

private const val LISTEN_THRESHOLD_MS = 30_000L

// Only the playing intervals count. A seek changes the media position, never this clock.
internal fun MainActivity.syncListening(player: Player?) {
    if (!ActiveQueue.isActiveHost(hostId)) return
    val song = queue.getOrNull(queueIndex)
    val entry = ActiveQueue.entryIdAt(queueIndex)
    if (player?.isPlaying != true || song == null || entry == null ||
        !ActiveQueue.attempt.accepts(player.currentMediaItem?.mediaId) ||
        (song.pluginId == "local" && !song.displayData.optBoolean("persisted"))) {
        pauseListening()
        return
    }
    val listen = ActiveQueue.listen?.takeIf { it.entryId == entry } ?: run {
        pauseListening()
        ActiveQueue.Listen(entry, song).also { ActiveQueue.listen = it }
    }
    if (listen.counted || listenDeadline?.isActive == true) return
    val now = SystemClock.elapsedRealtime()
    val start = listen.startedAt ?: now.also { listen.startedAt = it }
    // One deadline per uninterrupted interval, including when a new host takes over.
    listenDeadline = lifecycleScope.launch {
        delay(LISTEN_THRESHOLD_MS - listen.playedMs - (now - start))
        if (ActiveQueue.isActiveHost(hostId) && ActiveQueue.listen === listen) {
            recordListenOnce(listen)
        }
    }
}

internal fun MainActivity.pauseListening(finished: Boolean = false) {
    listenDeadline?.cancel()
    listenDeadline = null
    if (!ActiveQueue.isActiveHost(hostId)) return
    val listen = ActiveQueue.listen ?: return
    if (finished) ActiveQueue.listen = null
    listen.startedAt?.let { start ->
        listen.startedAt = null
        listen.playedMs += SystemClock.elapsedRealtime() - start
        // A transition can be delivered before the pending deadline on the main thread.
        if (listen.playedMs >= LISTEN_THRESHOLD_MS) recordListenOnce(listen)
    }
}

private fun MainActivity.recordListenOnce(listen: ActiveQueue.Listen) {
    if (listen.counted) return
    listen.counted = true
    val at = System.currentTimeMillis()
    val target = library
    // Reserve the write before returning to the player. Never cancel an in-flight commit.
    lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
        var retry = false
        try {
            while (true) {
                try {
                    withContext(NonCancellable) { target.recordListen(listen.song, at) }
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!retry) status = e.message ?: "收听记录保存失败"
                    // Give even a just-finished preview one retry. Only the current play keeps retrying.
                    if (retry && ActiveQueue.listen !== listen) return@launch
                    retry = true
                    delay(5_000L)
                    if (library !== target) return@launch
                }
            }
        } catch (e: CancellationException) {
            listen.counted = false
            throw e
        }
    }
}

private fun MainActivity.computeSessionQueueState(): Triple<Boolean, Boolean, Boolean> {
    if (activeMv != null) return Triple(true, false, false)
    if (queue.isEmpty()) return Triple(false, false, false)
    val canPrev = if (ActiveQueue.radio) queueIndex > 0 else queue.size > 1
    val canNext = queue.size > 1 || ActiveQueue.radio || ActiveQueue.personalRadar?.hasMore == true
    return Triple(true, canPrev, canNext)
}

internal fun MainActivity.syncSessionQueueState(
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

internal fun MainActivity.syncSessionLoudnessConfig(target: MediaController? = controller) {
    val c = target ?: return
    if (!c.isConnected) return
    c.sendCustomCommand(
        playbackLoudnessConfigCommand,
        Bundle().apply {
            putBoolean("enabled", loudnessNormalization)
            putInt("targetLufs", loudnessTargetLufs)
        },
    )
}

internal fun MainActivity.connectImpl(retryPlayback: Boolean = false) {
    val activity = this
    val previous = controller
    pauseListening()
    controller = null
    previous?.removeListener(listener)
    connection?.let(MediaController::releaseFuture)
    val appContext = applicationContext
    val future = MediaController.Builder(appContext, SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java)))
        .setListener(object : MediaController.Listener {
            override fun onExtrasChanged(controller: MediaController, extras: Bundle) {
                if (activity.controller === controller && ActiveQueue.isActiveHost(hostId)) {
                    ActiveQueue.attempt.updateStreamTitle(extras)
                }
            }

            override fun onDisconnected(controller: MediaController) {
                if (isDestroyed || isFinishing || activity.controller !== controller) return
                pauseListening()
                activity.controller = null
                playbackPhase = PlaybackPhase.Failed
                playbackDetail = "播放器连接中断，按播放重新连接"
                reportPlayback(playbackDetail, failure = true)
            }

            override fun onCustomCommand(controller: MediaController, command: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
                if (activity.controller === controller && ActiveQueue.isActiveHost(hostId)) {
                    when (command.customAction) {
                        playbackAttemptCommand.customAction -> onAttemptEvent(args)
                        playbackLoudnessStatusCommand.customAction -> {
                            loudnessDiagnostics = LoudnessProcessingSnapshot.fromBundle(args)
                        }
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
            clearInitialConnectingStatus()
            if (playbackDetail == "播放器连接中断，按播放重新连接" || playbackDetail.startsWith("播放器连接失败：")) {
                playbackDetail = ""
            }
            player.addListener(listener)
            if (ActiveQueue.isActiveHost(hostId)) {
                ActiveQueue.attempt.updateStreamTitle(player.sessionExtras)
                syncSessionQueueState(player)
            }
            syncSessionLoudnessConfig(player)
            streamSeekable = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            playing = player.playWhenReady
            playbackActive = player.isPlaying
            playbackState = player.playbackState
            applySuppressionReason(player.playbackSuppressionReason)
            val pendingPreloaded = preloadedNext
            if (pendingPreloaded != null && player.currentMediaItem?.mediaId == pendingPreloaded.item.mediaId && ActiveQueue.isActiveHost(hostId)) {
                adoptPreloadedTransition(pendingPreloaded, player.duration.coerceAtLeast(0L))
                listener.onTracksChanged(player.currentTracks)
                if (playbackState == Player.STATE_ENDED) finishCurrentTrack()
            } else if (ActiveQueue.attempt.accepts(player.currentMediaItem?.mediaId)) {
                loadedKey = queue.getOrNull(queueIndex)?.key.orEmpty()
                listener.onTracksChanged(player.currentTracks)
                if (playbackPhase == PlaybackPhase.Connecting) {
                    playbackPhase = if (playbackState == Player.STATE_READY) PlaybackPhase.Ready else PlaybackPhase.Buffering
                }
                if (playbackState == Player.STATE_ENDED && ActiveQueue.isActiveHost(hostId)) finishCurrentTrack()
            } else if (playbackPhase == PlaybackPhase.Connecting) playbackPhase = PlaybackPhase.Idle
            val at = resumePending
            if (at >= 0 && queue.isNotEmpty()) {
                val wasPlaying = resumePendingWasPlaying
                resumePending = -1
                resumePendingWasPlaying = false
                restorePlayback(at, retryPlayback, wasPlaying)
            } else if (retryPlayback && queue.isNotEmpty()) {
                playAt(queueIndex, openPlayer = false, startAt = positionMs, sourceSong = ephemeralSourceOverride(),
                    restart = true, allowAutoSkip = false)
            }
            syncListening(player)
            if (ActiveQueue.isActiveHost(hostId)) syncSessionQueueState(player)
        } catch (e: Exception) {
            playbackPhase = PlaybackPhase.Failed
            playbackDetail = "播放器连接失败：${e.cause?.message ?: e.message}"
            reportPlayback(playbackDetail, failure = true)
        }
    }, ContextCompat.getMainExecutor(this))
}

internal fun MainActivity.pauseSessionOnStop() {
    repeatedDirection = KeyEvent.KEYCODE_UNKNOWN
    lastDirectionRepeatAt = 0
    playerScreenOff = false
    screenOffSettled = true
    wakeKeys.clear()
    if (playbackPhase == PlaybackPhase.WaitingForNetwork) updatePendingResolveIntent(false)
    saveResumeIfActive()
    if (!phoneSessions.keepAliveForLocalBrowser) closePhoneSessions()
}

internal fun MainActivity.tearDownOnDestroy() {
    val wasActiveHost = ActiveQueue.isActiveHost(hostId)
    closePhoneSessions()
    pauseListening()
    ActiveQueue.releaseHost(hostId)
    radioJob?.cancel(); radioAdvanceJob?.cancel()
    personalRadarJob?.cancel(); personalRadarAdvanceJob?.cancel()
    if (isAppUpdatesInitialized) { updateJob?.cancel(); appUpdates.cancelNetwork() }
    closePhoneSessions()
    recovery?.ready?.cancel(); recovery = null; recoveryMemory = null
    lyricJob?.cancel(); resolving?.cancel(); resolvePlayIntent.clear()
    val previous = controller
    controller = null
    if (wasActiveHost) syncSessionQueueState(previous, Triple(false, false, false))
    previous?.removeListener(listener)
    connection?.let { MediaController.releaseFuture(it); connection = null }
}
