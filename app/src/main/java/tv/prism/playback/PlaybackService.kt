package tv.prism.playback

import android.content.Context
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import java.lang.reflect.Proxy
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

private class PlaybackSourceConfig(val headers: Map<String, String>, val cipher: Qmc2Cipher?, val clearKey: String?)

/** Each item owns its request headers and cipher; tracks on the same CDN never share keys. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PrismMediaSourceFactory(private val context: Context) : MediaSource.Factory {
    private val supported = DefaultMediaSourceFactory(context).supportedTypes
    private var drm: DrmSessionManagerProvider? = null
    private var errors: LoadErrorHandlingPolicy? = null
    private val clearKeyManagers = mutableMapOf<String, DefaultDrmSessionManager>()

    private fun clearKeyManager(key: String) = clearKeyManagers.getOrPut(key) { clearKeySessionManager(key) }
    fun release() { clearKeyManagers.values.forEach { it.release() }; clearKeyManagers.clear() }

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory = apply { drm = provider }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory = apply { errors = policy }
    override fun getSupportedTypes(): IntArray = supported.clone()

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val config = mediaItem.localConfiguration?.tag as? PlaybackSourceConfig
        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(config?.headers.orEmpty())
        val upstream = DefaultDataSource.Factory(context, http)
        val cipher = config?.cipher
        val dataSources = if (cipher == null) upstream else DataSource.Factory { QmcDataSource(upstream.createDataSource(), cipher) }
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val factory = DefaultMediaSourceFactory(dataSources, extractors)
        val clearKey = config?.clearKey
        if (clearKey == null) drm?.let(factory::setDrmSessionManagerProvider)
        else factory.setDrmSessionManagerProvider { clearKeyManager(clearKey) }
        errors?.let(factory::setLoadErrorHandlingPolicy)
        // Neither headers nor keys are included in the timeline/notification metadata.
        return factory.createMediaSource(mediaItem.buildUpon().setTag(null).build())
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PrismSessionPlayer(
    private val rawPlayer: ExoPlayer,
    private val onExternalStep: (Int) -> Boolean,
) : ForwardingPlayer(rawPlayer) {
    private val wrappedListeners = LinkedHashMap<Player.Listener, Player.Listener>()
    private var appQueueActive = false
    private var canStepPrev = false
    private var canStepNext = false

    override fun addListener(listener: Player.Listener) {
        if (listener in wrappedListeners) return
        val proxy = Proxy.newProxyInstance(
            Player.Listener::class.java.classLoader,
            arrayOf(Player.Listener::class.java),
        ) { proxyObj, method, args ->
            when (method.name) {
                "onEvents" -> {
                    val events = args?.getOrNull(1) as? Player.Events
                    if (events != null) listener.onEvents(this@PrismSessionPlayer, events)
                    null
                }
                "onAvailableCommandsChanged" -> {
                    listener.onAvailableCommandsChanged(this@PrismSessionPlayer.availableCommands)
                    null
                }
                "equals" -> proxyObj === args?.getOrNull(0)
                "hashCode" -> System.identityHashCode(proxyObj)
                "toString" -> "PrismSessionPlayerListener($listener)"
                else -> method.invoke(listener, *(args ?: emptyArray()))
            }
        } as Player.Listener
        wrappedListeners[listener] = proxy
        rawPlayer.addListener(proxy)
    }

    override fun removeListener(listener: Player.Listener) {
        val proxy = wrappedListeners.remove(listener) ?: return
        rawPlayer.removeListener(proxy)
    }

    fun updateAppQueueState(active: Boolean, prev: Boolean, next: Boolean) {
        if (appQueueActive == active && canStepPrev == prev && canStepNext == next) return
        appQueueActive = active
        canStepPrev = prev
        canStepNext = next
        val cmds = availableCommands
        wrappedListeners.keys.toList().forEach { it.onAvailableCommandsChanged(cmds) }
    }

    override fun getAvailableCommands(): Player.Commands {
        val base = super.getAvailableCommands()
        if (!appQueueActive) return base
        return base.buildUpon().apply {
            if (canStepPrev) {
                add(COMMAND_SEEK_TO_PREVIOUS)
                add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            } else {
                remove(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            }
            if (canStepNext) {
                add(COMMAND_SEEK_TO_NEXT)
                add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            } else {
                remove(COMMAND_SEEK_TO_NEXT)
                remove(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
        }.build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        if (!appQueueActive) super.isCommandAvailable(command) else availableCommands.contains(command)

    override fun seekToNext() {
        if (appQueueActive) {
            if (canStepNext) onExternalStep(1)
            return
        }
        super.seekToNext()
    }

    override fun seekToNextMediaItem() {
        if (appQueueActive) {
            if (canStepNext) onExternalStep(1)
            return
        }
        super.seekToNextMediaItem()
    }

    override fun seekToPrevious() {
        if (appQueueActive && canStepPrev) {
            if (onExternalStep(-1)) return
        }
        super.seekToPrevious()
    }

    override fun seekToPreviousMediaItem() {
        if (appQueueActive) {
            if (canStepPrev) onExternalStep(-1)
            return
        }
        super.seekToPreviousMediaItem()
    }
}

/** Playback is separate from the UI so a native decoder crash does not also kill the UI. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var mediaSourceFactory: PrismMediaSourceFactory
    private val appQueueStates = LinkedHashMap<ControllerInfo, Triple<Boolean, Boolean, Boolean>>()

    override fun onCreate() {
        super.onCreate()
        mediaSourceFactory = PrismMediaSourceFactory(this)
        val renderers = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector { mime, secure, tunneling ->
                val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                if (MimeTypes.isAudio(mime)) codecs.sortedBy { !it.softwareOnly } else codecs
            }
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).build()
        lateinit var sessionPlayer: PrismSessionPlayer
        fun syncQueueCapabilities() {
            val connected = session?.connectedControllers?.toSet().orEmpty()
            appQueueStates.keys.retainAll(connected)
            val active = appQueueStates.entries.lastOrNull { it.value.first }?.value
            if (active != null) {
                sessionPlayer.updateAppQueueState(active = true, prev = active.second, next = active.third)
            } else {
                sessionPlayer.updateAppQueueState(active = false, prev = false, next = false)
            }
        }
        sessionPlayer = PrismSessionPlayer(player) { direction ->
            val liveSession = session ?: return@PrismSessionPlayer false
            val connected = liveSession.connectedControllers.toSet()
            appQueueStates.keys.retainAll(connected)
            val target = appQueueStates.entries.lastOrNull { it.value.first }?.key
            if (target == null) {
                syncQueueCapabilities()
                false
            } else {
                liveSession.sendCustomCommand(
                    target,
                    playbackSessionStepCommand,
                    Bundle().apply { putInt("direction", direction) },
                )
                true
            }
        }
        val callback = object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: ControllerInfo): MediaSession.ConnectionResult {
                val builder = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                if (controller.uid != applicationInfo.uid) return builder.build()
                val defaults = builder.build()
                return builder
                    .setAvailableSessionCommands(
                        defaults.availableSessionCommands.buildUpon()
                            .add(playbackQueueStateCommand)
                            .build(),
                    )
                    .build()
            }

            override fun onCustomCommand(
                session: MediaSession,
                controller: ControllerInfo,
                customCommand: SessionCommand,
                args: Bundle,
            ): ListenableFuture<SessionResult> {
                if (controller.uid == applicationInfo.uid && customCommand.customAction == playbackQueueStateCommand.customAction) {
                    val hasQueue = args.getBoolean("hasQueue", false)
                    val canPrev = args.getBoolean("canPrev", false)
                    val canNext = args.getBoolean("canNext", false)
                    appQueueStates.remove(controller)
                    appQueueStates[controller] = Triple(hasQueue, canPrev, canNext)
                    syncQueueCapabilities()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                return super.onCustomCommand(session, controller, customCommand, args)
            }

            override fun onDisconnected(session: MediaSession, controller: ControllerInfo) {
                if (appQueueStates.remove(controller) != null) {
                    val active = appQueueStates.entries.lastOrNull { it.value.first }?.value
                    if (active != null) {
                        sessionPlayer.updateAppQueueState(active = true, prev = active.second, next = active.third)
                    } else {
                        sessionPlayer.updateAppQueueState(active = false, prev = false, next = false)
                    }
                }
            }

            override fun onAddMediaItems(session: MediaSession, controller: ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> {
                val configured = mediaItems.map { item ->
                    val extras = item.mediaMetadata.extras ?: return@map item
                    val bundle = extras.getBundle("headers")
                    require((bundle?.size() ?: 0) <= 64) { "音频请求头过多" }
                    val headers = bundle?.keySet().orEmpty().mapNotNull { key ->
                        val value = bundle?.get(key) as? String
                        if (value != null && value.length <= 8192 && key.matches(Regex("[!#\\$%&'*+.^_`|~0-9A-Za-z-]+")) && !value.contains('\r') && !value.contains('\n')) key to value else null
                    }.toMap()
                    val ekey = extras.getString(QMC_EKEY_EXTRA)
                    val config = PlaybackSourceConfig(headers, ekey?.let(Qmc2Cipher::fromEkey), extras.getString(CENC_KEY_EXTRA)?.let(::clearKeyValue))
                    val publicExtras = Bundle(extras).apply { remove("headers"); remove(QMC_EKEY_EXTRA); remove(CENC_KEY_EXTRA) }
                    item.buildUpon().setTag(config)
                        .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(publicExtras).build()).build()
                }
                return Futures.immediateFuture(configured)
            }
        }
        session = MediaSession.Builder(this, sessionPlayer).setCallback(callback).build()
        player.addAnalyticsListener(object : AnalyticsListener {
            private val window = Timeline.Window()

            private fun send(time: AnalyticsListener.EventTime, data: Bundle) {
                // Use the timeline that produced the event, before crossing the process boundary.
                if (time.windowIndex !in 0 until time.timeline.windowCount) return
                val id = time.timeline.getWindow(time.windowIndex, window).mediaItem.mediaId
                data.putString("mediaId", id)
                session?.let { session ->
                    session.connectedControllers.filter { it.uid == applicationInfo.uid }.forEach {
                        session.sendCustomCommand(it, playbackAttemptCommand, data)
                    }
                }
            }

            override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
                send(eventTime, Bundle().apply {
                    putInt("state", state)
                    putLong("duration", player.duration)
                    putInt("suppressionReason", player.playbackSuppressionReason)
                })
            }

            override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) {
                send(eventTime, Bundle().apply {
                    putInt("suppressionReason", playbackSuppressionReason)
                })
            }

            override fun onMediaItemTransition(eventTime: AnalyticsListener.EventTime, mediaItem: MediaItem?, reason: Int) {
                if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) &&
                    mediaItem != null
                ) {
                    send(eventTime, Bundle().apply {
                        putBoolean("autoTransition", true)
                        putLong("duration", player.duration)
                    })
                }
            }

            override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
                send(eventTime, Bundle().apply { putBoolean("active", isPlaying) })
            }

            override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) send(eventTime, Bundle().apply { putBoolean("pause", true) })
            }

            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                val causes = generateSequence(error as Throwable) { it.cause }.take(8).toList()
                send(eventTime, Bundle().apply {
                    putBundle("error", error.toBundle())
                    putString("httpCode", causes.firstNotNullOfOrNull {
                        (it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode?.toString()
                            ?: Regex("Response code: (\\d{3})").find(it.message.orEmpty())?.groupValues?.get(1)
                    })
                    putString("protection", causes.filterIsInstance<QmcDecryptionException>().firstOrNull()?.message)
                })
            }
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
    override fun onDestroy() {
        session?.run { player.release(); release() }
        session = null
        if (::mediaSourceFactory.isInitialized) mediaSourceFactory.release()
        super.onDestroy()
    }
}
