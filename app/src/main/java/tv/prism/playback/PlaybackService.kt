package tv.prism.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import tv.prism.MainActivity
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.common.util.Util
import android.net.Uri
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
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

internal const val ACTION_OPEN_PLAYER = "tv.prism.action.OPEN_PLAYER"
internal const val EXTRA_OPEN_PLAYER = "tv.prism.extra.OPEN_PLAYER"

internal class PlaybackSourceConfig(
    val headers: Map<String, String>,
    val cipher: Qmc2Cipher?,
    val clearKey: String?,
    val loudness: AudioLoudnessMetadata? = null,
)

/**
 * Bounded in-process lookup keeping sanitized plugin-supplied loudness metadata available to
 * [PlaybackService] even after [PrismMediaSourceFactory] strips [PlaybackSourceConfig] (headers,
 * ciphers, keys) from the [MediaItem] stored in ExoPlayer's Timeline and notifications.
 */
internal class SourceLoudnessStore(private val maxEntries: Int = 32) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<String, AudioLoudnessMetadata>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AudioLoudnessMetadata>?): Boolean =
            size > maxEntries
    }

    fun keyFor(mediaItem: MediaItem?): String? {
        if (mediaItem == null) return null
        val id = mediaItem.mediaId.trim()
        val uri = mediaItem.localConfiguration?.uri?.toString().orEmpty()
        if (id.isEmpty() && uri.isEmpty()) return null
        return "$id|$uri"
    }

    fun record(mediaItem: MediaItem, loudness: AudioLoudnessMetadata?) {
        val key = keyFor(mediaItem) ?: return
        synchronized(lock) {
            if (loudness == null || loudness.isEmpty) {
                entries.remove(key)
            } else {
                entries[key] = loudness
            }
        }
    }

    fun lookup(mediaItem: MediaItem?): AudioLoudnessMetadata? {
        val key = keyFor(mediaItem) ?: return null
        return synchronized(lock) { entries[key] }
    }

    fun clear() = synchronized(lock) { entries.clear() }

    internal fun size(): Int = synchronized(lock) { entries.size }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun stripSourceConfigForTimeline(
    mediaItem: MediaItem,
    loudnessStore: SourceLoudnessStore,
    configOverride: PlaybackSourceConfig? = mediaItem.localConfiguration?.tag as? PlaybackSourceConfig,
): MediaItem {
    loudnessStore.record(mediaItem, configOverride?.loudness)
    return mediaItem.buildUpon().setTag(null).build()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ClearKeyManagerCache(private val maxEntries: Int = 4) {
    private val lock = Any()
    private val managers = object : LinkedHashMap<String, DefaultDrmSessionManager>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DefaultDrmSessionManager>?): Boolean =
            size > maxEntries
    }

    fun getOrCreate(key: String): DefaultDrmSessionManager = synchronized(lock) {
        managers.getOrPut(key) { clearKeySessionManager(key) }
    }

    fun size(): Int = synchronized(lock) { managers.size }

    fun keysSnapshot(): List<String> = synchronized(lock) { managers.keys.toList() }

    fun clear() = synchronized(lock) { managers.clear() }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun configureServiceMediaItems(mediaItems: List<MediaItem>, isInternalController: Boolean): List<MediaItem> =
    mediaItems.map { item ->
        if (!isInternalController) {
            val scheme = item.localConfiguration?.uri?.scheme
            require(!scheme.equals("file", ignoreCase = true)) { "外部控制器不允许访问本地文件地址" }
            val extras = item.mediaMetadata.extras ?: return@map item.buildUpon().setTag(null).build()
            val publicExtras = Bundle(extras).apply {
                remove("headers")
                remove(QMC_EKEY_EXTRA)
                remove(CENC_KEY_EXTRA)
                remove(LOUDNESS_LUFS_EXTRA)
                remove(LOUDNESS_PEAK_DBFS_EXTRA)
            }
            return@map item.buildUpon().setTag(null)
                .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(publicExtras).build())
                .build()
        }
        val extras = item.mediaMetadata.extras ?: return@map item
        val bundle = extras.getBundle("headers")
        require((bundle?.size() ?: 0) <= 64) { "音频请求头过多" }
        val headers = bundle?.keySet().orEmpty().mapNotNull { key ->
            val value = bundle?.getString(key)
            if (value != null && value.length <= 8192 && key.matches(Regex("[!#\\$%&'*+.^_`|~0-9A-Za-z-]+")) && !value.contains('\r') && !value.contains('\n')) key to value else null
        }.toMap()
        val ekey = extras.getString(QMC_EKEY_EXTRA)
        val loudness = AudioLoudness.sanitize(
            loudnessLufs = if (extras.containsKey(LOUDNESS_LUFS_EXTRA)) extras.getDouble(LOUDNESS_LUFS_EXTRA) else null,
            peakDbfs = if (extras.containsKey(LOUDNESS_PEAK_DBFS_EXTRA)) extras.getDouble(LOUDNESS_PEAK_DBFS_EXTRA) else null,
        )
        val config = PlaybackSourceConfig(
            headers = headers,
            cipher = ekey?.let(Qmc2Cipher::fromEkey),
            clearKey = extras.getString(CENC_KEY_EXTRA)?.let(::clearKeyValue),
            loudness = loudness,
        )
        val publicExtras = Bundle(extras).apply {
            remove("headers")
            remove(QMC_EKEY_EXTRA)
            remove(CENC_KEY_EXTRA)
            remove(LOUDNESS_LUFS_EXTRA)
            remove(LOUDNESS_PEAK_DBFS_EXTRA)
        }
        item.buildUpon().setTag(config)
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(publicExtras).build()).build()
    }

internal fun shouldStripCredentialsOnRedirect(from: HttpUrl, to: HttpUrl): Boolean {
    val sameOrigin = from.scheme.equals(to.scheme, ignoreCase = true) &&
        from.host.equals(to.host, ignoreCase = true) &&
        from.port == to.port
    val downgrade = from.isHttps && !to.isHttps
    return !sameOrigin || downgrade
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun resolveHttpRangeHeader(
    activeHeaders: Map<String, String>,
    position: Long,
    length: Long,
): String? {
    val computed = HttpUtil.buildRangeRequestHeader(position, length)
    if (computed != null) return computed
    return activeHeaders.entries.firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value
}

/** HTTP DataSource backed by OkHttp with explicit redirect handling that strips credentials on cross-origin or HTTPS->HTTP redirects. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SafeRedirectHttpDataSource(
    private val client: OkHttpClient,
    initialHeaders: Map<String, String> = emptyMap(),
) : BaseDataSource(true), HttpDataSource {
    class Factory(
        private val client: OkHttpClient,
        private val defaultHeaders: Map<String, String> = emptyMap(),
    ) : HttpDataSource.Factory {
        private val properties = LinkedHashMap<String, String>(defaultHeaders)

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory = apply {
            properties.clear()
            properties.putAll(defaultRequestProperties)
        }

        override fun createDataSource(): HttpDataSource = SafeRedirectHttpDataSource(client, properties)
    }

    private val requestProperties = LinkedHashMap<String, String>(initialHeaders)
    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseStream: InputStream? = null
    private var responseCode = -1
    private var responseHeaders: Map<String, List<String>> = emptyMap()
    private var responseUri: Uri? = null
    private var opened = false
    private var bytesToSkip = 0L
    private var bytesRemaining = 0L

    override fun setRequestProperty(name: String, value: String) {
        synchronized(requestProperties) {
            requestProperties[name] = value
        }
    }

    override fun clearRequestProperty(name: String) {
        synchronized(requestProperties) {
            requestProperties.remove(name)
        }
    }

    override fun clearAllRequestProperties() {
        synchronized(requestProperties) {
            requestProperties.clear()
        }
    }

    override fun getResponseCode(): Int = if (opened) responseCode else -1

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    override fun getUri(): Uri? = responseUri ?: dataSpec?.uri

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        bytesToSkip = 0L
        bytesRemaining = 0L
        transferInitializing(dataSpec)

        var currentUrl = dataSpec.uri.toString().toHttpUrlOrNull()
            ?: throw HttpDataSource.HttpDataSourceException(
                "Invalid HTTP URL",
                dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        val activeHeaders = LinkedHashMap<String, String>()
        synchronized(requestProperties) { activeHeaders.putAll(requestProperties) }
        activeHeaders.putAll(dataSpec.httpRequestHeaders)

        var method = dataSpec.httpMethodString
        var bodyBytes: ByteArray? = dataSpec.httpBody

        for (hop in 0..MAX_REDIRECTS) {
            val reqBuilder = Request.Builder().url(currentUrl)
            activeHeaders.forEach { (k, v) ->
                if (!k.equals("Range", ignoreCase = true) && !isManagedStreamTransportHeader(k)) {
                    reqBuilder.header(k, v)
                }
            }
            resolveHttpRangeHeader(activeHeaders, dataSpec.position, dataSpec.length)?.let {
                reqBuilder.header("Range", it)
            }
            if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
                reqBuilder.header("Accept-Encoding", "identity")
            }
            val requestBody = if (method == "POST" || method == "PUT") {
                (bodyBytes ?: Util.EMPTY_BYTE_ARRAY).toRequestBody(null)
            } else null
            reqBuilder.method(method, requestBody)

            val call = client.newCall(reqBuilder.build())
            val resp = try {
                call.execute()
            } catch (e: IOException) {
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }

            if (resp.code in REDIRECT_CODES) {
                val code = resp.code
                val msg = resp.message
                val hdrs = resp.headers.toMultimap()
                val location = resp.header("Location")
                resp.close()
                if (hop == MAX_REDIRECTS || location.isNullOrBlank()) {
                    throw HttpDataSource.InvalidResponseCodeException(code, msg, null, hdrs, dataSpec, Util.EMPTY_BYTE_ARRAY)
                }
                val nextUrl = currentUrl.resolve(location)
                    ?: throw HttpDataSource.HttpDataSourceException(
                        "Invalid redirect location",
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                    )
                if (shouldStripCredentialsOnRedirect(currentUrl, nextUrl)) {
                    val sensitive = activeHeaders.keys.filter {
                        it.equals("Cookie", ignoreCase = true) ||
                            it.equals("Authorization", ignoreCase = true) ||
                            it.equals("Proxy-Authorization", ignoreCase = true)
                    }
                    sensitive.forEach(activeHeaders::remove)
                }
                if (code in setOf(300, 301, 302, 303)) {
                    method = "GET"
                    bodyBytes = null
                }
                currentUrl = nextUrl
                continue
            }

            if (!resp.isSuccessful) {
                val code = resp.code
                val msg = resp.message
                val hdrs = resp.headers.toMultimap()
                if (code == 416) {
                    val documentSize = resp.header("Content-Range")?.let(HttpUtil::getDocumentSize) ?: C.LENGTH_UNSET.toLong()
                    if (documentSize != C.LENGTH_UNSET.toLong() && dataSpec.position == documentSize) {
                        responseCode = code
                        responseHeaders = hdrs
                        responseUri = Uri.parse(resp.request.url.toString())
                        response = null
                        responseStream = null
                        bytesToSkip = 0L
                        bytesRemaining = 0L
                        resp.close()
                        opened = true
                        transferStarted(dataSpec)
                        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0L
                    }
                }
                var oversized = false
                val errorBody = try {
                    runCatching {
                        readBoundedErrorBody(resp.body, MAX_ERROR_BODY_BYTES) {
                            oversized = true
                        }
                    }.getOrDefault(Util.EMPTY_BYTE_ARRAY)
                } finally {
                    // Cancel the call before closing an oversized error stream so OkHttp skips its
                    // connection-pool discard() drain and tears down the socket immediately.
                    if (oversized) call.cancel()
                    resp.close()
                }
                val cause = if (code == 416) {
                    DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                } else null
                throw HttpDataSource.InvalidResponseCodeException(code, msg, cause, hdrs, dataSpec, errorBody)
            }

            response = resp
            responseCode = resp.code
            responseHeaders = resp.headers.toMultimap()
            responseUri = Uri.parse(resp.request.url.toString())
            responseStream = resp.body?.byteStream()
            bytesToSkip = if (responseCode == 200 && dataSpec.position > 0L) dataSpec.position else 0L
            bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                dataSpec.length
            } else {
                val total = HttpUtil.getContentLength(resp.header("Content-Length"), resp.header("Content-Range"))
                if (total != C.LENGTH_UNSET.toLong()) (total - bytesToSkip).coerceAtLeast(0L) else C.LENGTH_UNSET.toLong()
            }
            opened = true
            transferStarted(dataSpec)
            return bytesRemaining
        }

        throw HttpDataSource.HttpDataSourceException(
            "Too many redirects",
            dataSpec,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN,
        )
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        try {
            val stream = responseStream ?: return C.RESULT_END_OF_INPUT
            if (bytesToSkip > 0L) {
                val skipBuf = ByteArray(minOf(4096L, bytesToSkip).toInt())
                while (bytesToSkip > 0L) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                    val step = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), bytesToSkip).toInt())
                    if (step == -1) {
                        throw HttpDataSource.HttpDataSourceException(
                            dataSpec ?: DataSpec(Uri.EMPTY),
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                            HttpDataSource.HttpDataSourceException.TYPE_READ,
                        )
                    }
                    bytesToSkip -= step
                    bytesTransferred(step)
                }
            }
            if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
            val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), bytesRemaining).toInt()
            val read = stream.read(buffer, offset, toRead)
            if (read == -1) return C.RESULT_END_OF_INPUT
            if (bytesRemaining != C.LENGTH_UNSET.toLong()) bytesRemaining -= read
            bytesTransferred(read)
            return read
        } catch (e: HttpDataSource.HttpDataSourceException) {
            throw e
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec ?: DataSpec(Uri.EMPTY),
                HttpDataSource.HttpDataSourceException.TYPE_READ,
            )
        }
    }

    override fun close() {
        try {
            runCatching { responseStream?.close() }
            runCatching { response?.close() }
        } finally {
            responseStream = null
            response = null
            responseUri = null
            responseHeaders = emptyMap()
            dataSpec = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 20
        private const val MAX_ERROR_BODY_BYTES = 8192
        private val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)

        private fun readBoundedErrorBody(
            body: okhttp3.ResponseBody?,
            maxBytes: Int,
            onOversized: () -> Unit = {},
        ): ByteArray {
            if (body == null) return Util.EMPTY_BYTE_ARRAY
            val declared = body.contentLength()
            if (declared > maxBytes) {
                onOversized()
                return Util.EMPTY_BYTE_ARRAY
            }
            val stream = body.byteStream()
            val buf = ByteArray(maxBytes)
            var total = 0
            while (total < maxBytes) {
                val read = stream.read(buf, total, maxBytes - total)
                if (read == -1) break
                total += read
            }
            // Stop immediately if the response exceeds the cap instead of buffering an unbounded body.
            if (total == maxBytes && stream.read() != -1) {
                onOversized()
                return Util.EMPTY_BYTE_ARRAY
            }
            return if (total == buf.size) buf else buf.copyOf(total)
        }
    }
}

/** Each item owns its request headers and cipher; tracks on the same CDN never share keys. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PrismMediaSourceFactory(
    private val context: Context,
    private val loudnessStore: SourceLoudnessStore = SourceLoudnessStore(),
) : MediaSource.Factory {
    companion object {
        private const val MAX_CLEAR_KEY_MANAGERS = 4
    }

    private val supported = DefaultMediaSourceFactory(context).supportedTypes
    private var drm: DrmSessionManagerProvider? = null
    private var errors: LoadErrorHandlingPolicy? = null
    private val clearKeyCache = ClearKeyManagerCache(MAX_CLEAR_KEY_MANAGERS)
    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12_000, TimeUnit.MILLISECONDS)
            .readTimeout(15_000, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private fun clearKeyManager(key: String): DefaultDrmSessionManager = clearKeyCache.getOrCreate(key)

    internal fun cachedClearKeyCount(): Int = clearKeyCache.size()

    fun release() {
        clearKeyCache.clear()
        val client = httpClient
        val cleanup = Runnable {
            runCatching { client.connectionPool.evictAll() }
            runCatching { client.dispatcher.executorService.shutdown() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Thread(cleanup, "prism-player-http-release").apply { isDaemon = true }.start()
        } else {
            cleanup.run()
        }
    }

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory = apply { drm = provider }
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory = apply { errors = policy }
    override fun getSupportedTypes(): IntArray = supported.clone()

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val config = mediaItem.localConfiguration?.tag as? PlaybackSourceConfig
        val http = SafeRedirectHttpDataSource.Factory(httpClient, config?.headers.orEmpty())
        val upstream = DefaultDataSource.Factory(context, http)
        val cipher = config?.cipher
        val clearKey = config?.clearKey
        val dataSources = when {
            cipher != null -> DataSource.Factory { QmcDataSource(upstream.createDataSource(), cipher) }
            clearKey != null -> {
                val keyBytes = clearKeyBytesFromEncoded(clearKey)
                val planRef = AtomicReference<CencMp4Plan?>(null)
                DataSource.Factory { CencMp4DataSource(upstream.createDataSource(), keyBytes, planRef) }
            }
            else -> upstream
        }
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val factory = DefaultMediaSourceFactory(dataSources, extractors)
        if (clearKey == null) drm?.let(factory::setDrmSessionManagerProvider)
        else factory.setDrmSessionManagerProvider { clearKeyManager(clearKey) }
        errors?.let(factory::setLoadErrorHandlingPolicy)
        // Neither headers nor keys are included in the timeline/notification metadata,
        // while sanitized plugin loudness stays available to PlaybackService by mediaId/uri.
        return factory.createMediaSource(stripSourceConfigForTimeline(mediaItem, loudnessStore, config))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PrismSessionPlayer(
    private val rawPlayer: ExoPlayer,
    private val onPlaylistReplaced: () -> Unit = {},
    private val onExternalStep: (Int) -> Boolean,
) : ForwardingPlayer(rawPlayer) {
    private val wrappedListeners = LinkedHashMap<Player.Listener, Player.Listener>()
    private var appQueueActive = false
    private var canStepPrev = false
    private var canStepNext = false

    // Implement Player.Listener directly instead of `Player.Listener by delegate`: Kotlin interface
    // delegation skips Java `default` methods, which would turn every other Media3 callback into a no-op.
    @Suppress("DEPRECATION")
    private inner class ListenerWrapper(
        private val delegate: Player.Listener,
    ) : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) =
            delegate.onEvents(this@PrismSessionPlayer, events)

        override fun onTimelineChanged(timeline: Timeline, reason: Int) =
            delegate.onTimelineChanged(timeline, reason)

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) =
            delegate.onMediaItemTransition(mediaItem, reason)

        override fun onTracksChanged(tracks: Tracks) =
            delegate.onTracksChanged(tracks)

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onMediaMetadataChanged(mediaMetadata)

        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) =
            delegate.onPlaylistMetadataChanged(mediaMetadata)

        override fun onIsLoadingChanged(isLoading: Boolean) =
            delegate.onIsLoadingChanged(isLoading)

        @Deprecated("Deprecated in Java")
        override fun onLoadingChanged(isLoading: Boolean) =
            delegate.onLoadingChanged(isLoading)

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) =
            delegate.onAvailableCommandsChanged(this@PrismSessionPlayer.availableCommands)

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) =
            delegate.onTrackSelectionParametersChanged(parameters)

        @Deprecated("Deprecated in Java")
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) =
            delegate.onPlayerStateChanged(playWhenReady, playbackState)

        override fun onPlaybackStateChanged(playbackState: Int) =
            delegate.onPlaybackStateChanged(playbackState)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
            delegate.onPlayWhenReadyChanged(playWhenReady, reason)

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) =
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)

        override fun onIsPlayingChanged(isPlaying: Boolean) =
            delegate.onIsPlayingChanged(isPlaying)

        override fun onRepeatModeChanged(repeatMode: Int) =
            delegate.onRepeatModeChanged(repeatMode)

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) =
            delegate.onShuffleModeEnabledChanged(shuffleModeEnabled)

        override fun onPlayerError(error: PlaybackException) =
            delegate.onPlayerError(error)

        override fun onPlayerErrorChanged(error: PlaybackException?) =
            delegate.onPlayerErrorChanged(error)

        @Deprecated("Deprecated in Java")
        override fun onPositionDiscontinuity(reason: Int) =
            delegate.onPositionDiscontinuity(reason)

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) =
            delegate.onPlaybackParametersChanged(playbackParameters)

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) =
            delegate.onSeekBackIncrementChanged(seekBackIncrementMs)

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) =
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)

        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) =
            delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)

        override fun onAudioSessionIdChanged(audioSessionId: Int) =
            delegate.onAudioSessionIdChanged(audioSessionId)

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) =
            delegate.onAudioAttributesChanged(audioAttributes)

        override fun onVolumeChanged(volume: Float) =
            delegate.onVolumeChanged(volume)

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) =
            delegate.onDeviceInfoChanged(deviceInfo)

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) =
            delegate.onDeviceVolumeChanged(volume, muted)

        override fun onVideoSizeChanged(videoSize: VideoSize) =
            delegate.onVideoSizeChanged(videoSize)

        override fun onSurfaceSizeChanged(width: Int, height: Int) =
            delegate.onSurfaceSizeChanged(width, height)

        override fun onRenderedFirstFrame() =
            delegate.onRenderedFirstFrame()

        @Deprecated("Deprecated in Java")
        override fun onCues(cues: List<Cue>) =
            delegate.onCues(cues)

        override fun onCues(cueGroup: CueGroup) =
            delegate.onCues(cueGroup)

        override fun onMetadata(metadata: Metadata) =
            delegate.onMetadata(metadata)
    }

    override fun addListener(listener: Player.Listener) {
        if (listener in wrappedListeners) return
        val wrapper = ListenerWrapper(listener)
        wrappedListeners[listener] = wrapper
        rawPlayer.addListener(wrapper)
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

    override fun setMediaItem(mediaItem: MediaItem) {
        onPlaylistReplaced()
        super.setMediaItem(mediaItem)
    }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        onPlaylistReplaced()
        super.setMediaItem(mediaItem, startPositionMs)
    }

    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        onPlaylistReplaced()
        super.setMediaItem(mediaItem, resetPosition)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) {
        onPlaylistReplaced()
        super.setMediaItems(mediaItems)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        onPlaylistReplaced()
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        onPlaylistReplaced()
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun clearMediaItems() {
        onPlaylistReplaced()
        super.clearMediaItems()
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val sourceLoudnessStore = SourceLoudnessStore()
    private val appQueueStates = LinkedHashMap<ControllerInfo, Triple<Boolean, Boolean, Boolean>>()
    private val loudnessProcessor = LoudnessNormalizerAudioProcessor {
        mainHandler.post { if (currentPlayerRef != null) broadcastLoudnessStatus() }
    }
    private var loudnessEnabled = false
    private var loudnessTargetLufs = DEFAULT_LOUDNESS_TARGET_LUFS
    private var currentSourceLoudness: AudioLoudnessMetadata? = null
    private var currentContainerLoudness: AudioLoudnessMetadata? = null
    private var audioTrackInitialized = false
    private var audioTrackEncoding = C.ENCODING_INVALID
    private var audioTrackOffload = false
    private var currentPlayerRef: ExoPlayer? = null
    private var lastBroadcastLoudness: LoudnessProcessingSnapshot? = null

    private fun broadcastLoudnessStatus(force: Boolean = false) {
        val liveSession = session ?: return
        val p = currentPlayerRef
        val audioPathSupported = LoudnessNormalizerAudioProcessor.resolveAudioPathSupported(
            processorConfigured = loudnessProcessor.isFormatConfigured(),
            processorSupported = loudnessProcessor.isAudioPathSupported(),
            audioTrackInitialized = audioTrackInitialized,
            audioTrackEncoding = audioTrackEncoding,
            audioTrackOffload = audioTrackOffload,
        )
        val snapshot = AudioLoudness.buildProcessingSnapshot(
            enabled = loudnessEnabled,
            targetLufs = loudnessTargetLufs,
            sourceMetadata = currentSourceLoudness,
            containerMetadata = currentContainerLoudness,
            audioPathSupported = audioPathSupported,
            hasActiveMedia = p?.currentMediaItem != null,
            mediaReady = p?.playbackState == Player.STATE_READY,
        )
        if (!force && snapshot == lastBroadcastLoudness) return
        lastBroadcastLoudness = snapshot
        val bundle = snapshot.toBundle()
        liveSession.connectedControllers
            .filter { it.uid == applicationInfo.uid }
            .forEach { liveSession.sendCustomCommand(it, playbackLoudnessStatusCommand, bundle) }
    }

    private fun applyLoudnessGain(immediate: Boolean, forceBroadcast: Boolean = false) {
        val effective = currentSourceLoudness?.mergeWithFallback(currentContainerLoudness) ?: currentContainerLoudness
        val eval = AudioLoudness.evaluate(
            enabled = loudnessEnabled,
            targetLufs = loudnessTargetLufs.toDouble(),
            metadata = effective,
        )
        loudnessProcessor.setTargetGainDb(
            gainDb = eval.appliedGainDb,
            immediate = immediate,
            softLimit = eval.softLimitRequired,
        )
        broadcastLoudnessStatus(force = forceBroadcast)
    }

    override fun onCreate() {
        super.onCreate()
        val playbackPrefs = getSharedPreferences("playback", Context.MODE_PRIVATE)
        loudnessEnabled = (playbackPrefs.all["loudness_normalization"] as? Boolean) ?: false
        val savedTarget = when (val raw = playbackPrefs.all["loudness_target_lufs"]) {
            is Int -> raw
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else DEFAULT_LOUDNESS_TARGET_LUFS
            else -> DEFAULT_LOUDNESS_TARGET_LUFS
        }
        loudnessTargetLufs = if (savedTarget in ALLOWED_LOUDNESS_TARGET_LUFS) savedTarget else DEFAULT_LOUDNESS_TARGET_LUFS
        mediaSourceFactory = PrismMediaSourceFactory(this, sourceLoudnessStore)
        val renderers = object : PrismRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setAudioProcessors(arrayOf(loudnessProcessor))
                .build()
        }
            .setEnableDecoderFallback(true)
            .setMediaCodecSelector { mime, secure, tunneling ->
                val codecs = MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                if (MimeTypes.isAudio(mime)) codecs.sortedBy { !it.softwareOnly } else codecs
            }
        var icy = Bundle.EMPTY
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true).build()
        currentPlayerRef = player
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                icy = Bundle.EMPTY
                currentSourceLoudness = (mediaItem?.localConfiguration?.tag as? PlaybackSourceConfig)?.loudness
                    ?: sourceLoudnessStore.lookup(mediaItem)
                currentContainerLoudness = null
                applyLoudnessGain(immediate = true)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                broadcastLoudnessStatus()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY || playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                    broadcastLoudnessStatus()
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                var parsed: AudioLoudnessMetadata? = null
                for (group in tracks.groups) {
                    if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
                    for (i in 0 until group.length) {
                        if (!group.isTrackSelected(i)) continue
                        val meta = AudioLoudness.parseContainerMetadata(group.getTrackFormat(i).metadata)
                        if (meta != null) {
                            parsed = parsed?.mergeWithFallback(meta) ?: meta
                        }
                    }
                }
                if (parsed != null) {
                    val updated = currentContainerLoudness?.mergeWithFallback(parsed) ?: parsed
                    if (updated != currentContainerLoudness) {
                        currentContainerLoudness = updated
                        applyLoudnessGain(immediate = player.playbackState != Player.STATE_READY)
                        return
                    }
                }
                broadcastLoudnessStatus()
            }

            override fun onMetadata(metadata: Metadata) {
                val parsed = AudioLoudness.parseContainerMetadata(metadata) ?: return
                val updated = currentContainerLoudness?.mergeWithFallback(parsed) ?: parsed
                if (updated != currentContainerLoudness) {
                    currentContainerLoudness = updated
                    applyLoudnessGain(immediate = player.playbackState != Player.STATE_READY)
                }
            }
        })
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
        sessionPlayer = PrismSessionPlayer(
            rawPlayer = player,
            onPlaylistReplaced = { sourceLoudnessStore.clear() },
        ) { direction ->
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
                // A new activity may attach between two ICY updates.
                builder.setSessionExtras(icy)
                val defaults = builder.build()
                return builder
                    .setAvailableSessionCommands(
                        defaults.availableSessionCommands.buildUpon()
                            .add(playbackQueueStateCommand)
                            .add(playbackLoudnessConfigCommand)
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
                if (controller.uid == applicationInfo.uid && customCommand.customAction == playbackLoudnessConfigCommand.customAction) {
                    loudnessEnabled = args.getBoolean("enabled", false)
                    val rawTarget = args.getInt("targetLufs", DEFAULT_LOUDNESS_TARGET_LUFS)
                    loudnessTargetLufs = if (rawTarget in ALLOWED_LOUDNESS_TARGET_LUFS) rawTarget else DEFAULT_LOUDNESS_TARGET_LUFS
                    applyLoudnessGain(immediate = false, forceBroadcast = true)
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

            override fun onAddMediaItems(session: MediaSession, controller: ControllerInfo, mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
                try {
                    Futures.immediateFuture(configureServiceMediaItems(mediaItems, controller.uid == applicationInfo.uid))
                } catch (e: Exception) {
                    Futures.immediateFailedFuture(e)
                }
        }
        val sessionIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_OPEN_PLAYER
            putExtra(EXTRA_OPEN_PLAYER, true)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            sessionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, sessionPlayer)
            .setSessionActivity(sessionActivity)
            .setCallback(callback)
            .build()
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

            override fun onMetadata(eventTime: AnalyticsListener.EventTime, metadata: Metadata) {
                val title = metadata.icyStreamTitle() ?: return
                if (eventTime.windowIndex !in 0 until eventTime.timeline.windowCount) return
                val item = eventTime.timeline.getWindow(eventTime.windowIndex, window).mediaItem
                if (item.mediaId != player.currentMediaItem?.mediaId) return
                if (title == icy.getString(ICY_TITLE)) return
                icy = icyExtras(item.mediaId, title)
                val liveSession = session ?: return
                liveSession.connectedControllers.filter { it.uid == applicationInfo.uid }.forEach {
                    liveSession.setSessionExtras(it, icy)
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

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                audioTrackInitialized = true
                audioTrackEncoding = audioTrackConfig.encoding
                audioTrackOffload = audioTrackConfig.offload
                broadcastLoudnessStatus()
            }

            override fun onAudioTrackReleased(
                eventTime: AnalyticsListener.EventTime,
                audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                audioTrackInitialized = false
                audioTrackEncoding = C.ENCODING_INVALID
                audioTrackOffload = false
                broadcastLoudnessStatus()
            }

            override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
                send(eventTime, Bundle().apply { putBoolean("active", isPlaying) })
            }

            override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) send(eventTime, Bundle().apply { putBoolean("pause", true) })
            }

            override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
                val causes = generateSequence(error as Throwable) { it.cause }.take(8).toList()
                val http = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
                send(eventTime, Bundle().apply {
                    putBundle("error", error.toBundle())
                    putString("httpCode", http?.responseCode?.toString() ?: causes.firstNotNullOfOrNull {
                        Regex("Response code: (\\d{3})").find(it.message.orEmpty())?.groupValues?.get(1)
                    })
                    if (http?.responseCode == 403 && http.dataSpec.uri.scheme == "https") {
                        // An advisory only. Never adjust the device clock or cache deadlines from a CDN response.
                        val date = http.headerFields.entries.firstOrNull { it.key.equals("Date", true) }?.value?.firstOrNull()
                        val serverMs = date?.let { runCatching { headersOf("Date", it).getDate("Date")?.time }.getOrNull() }
                        if (serverMs != null && kotlin.math.abs(System.currentTimeMillis() - serverMs) > TimeUnit.MINUTES.toMillis(15)) {
                            putBoolean("clockSkew", true)
                        }
                    }
                    putString("protection", causes.filterIsInstance<QmcDecryptionException>().firstOrNull()?.message)
                })
            }
        })
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session
    override fun onDestroy() {
        currentPlayerRef = null
        lastBroadcastLoudness = null
        audioTrackInitialized = false
        audioTrackEncoding = C.ENCODING_INVALID
        audioTrackOffload = false
        mainHandler.removeCallbacksAndMessages(null)
        sourceLoudnessStore.clear()
        session?.run { player.release(); release() }
        session = null
        if (::mediaSourceFactory.isInitialized) mediaSourceFactory.release()
        super.onDestroy()
    }
}
