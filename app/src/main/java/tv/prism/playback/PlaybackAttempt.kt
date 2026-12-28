package tv.prism.playback

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.session.SessionCommand
import java.util.UUID

internal enum class PlaybackPhase(
    val message: String = "",
    val holdControls: Boolean = false,
    val loading: Boolean = false,
) {
    Idle,
    Connecting("正在连接播放器…", loading = true),
    WaitingForNetwork("等待网络恢复…", loading = true),
    Resolving("正在解析音源…", loading = true),
    Buffering("正在缓冲…", loading = true),
    Switching("正在尝试其他音质或音源…", loading = true),
    Ready,
    Failed("播放失败", holdControls = true),
    Finished("队列已播完", holdControls = true),
}

internal val playbackAttemptCommand = SessionCommand("tv.prism.playback.ATTEMPT_EVENT", Bundle.EMPTY)
internal val playbackQueueStateCommand = SessionCommand("tv.prism.playback.QUEUE_STATE", Bundle.EMPTY)
internal val playbackSessionStepCommand = SessionCommand("tv.prism.playback.SESSION_STEP", Bundle.EMPTY)
internal val playbackLoudnessConfigCommand = SessionCommand("tv.prism.playback.LOUDNESS_CONFIG", Bundle.EMPTY)
internal val playbackLoudnessStatusCommand = SessionCommand("tv.prism.playback.LOUDNESS_STATUS", Bundle.EMPTY)

internal class PlaybackAttempt {
    var streamTitle by mutableStateOf("")
        private set
    var item: MediaItem? = null
        private set(value) {
            if (field?.mediaId != value?.mediaId) streamTitle = ""
            field = value
        }

    fun updateStreamTitle(extras: Bundle) {
        if (accepts(extras.getString(ICY_MEDIA_ID))) streamTitle = extras.getString(ICY_TITLE).orEmpty()
    }

    fun begin(source: MediaItem): MediaItem =
        source.buildUpon().setMediaId(UUID.randomUUID().toString()).build().also { item = it }

    fun adopt(existing: MediaItem) { item = existing }

    fun clear() { item = null }

    fun accepts(mediaId: String?): Boolean = mediaId != null && mediaId == item?.mediaId
}

/** Tracks the latest Play/Pause intent while a track's stream URL is resolving asynchronously. */
internal class ResolvePlayIntent(private val onChange: (Boolean?) -> Unit = {}) {
    private var token: Long = 0L
    var active: Boolean = false
        private set
    var playWhenResolved: Boolean = false
        private set

    private fun notifyState() = onChange(if (active) playWhenResolved else null)

    fun begin(autoplay: Boolean): Long {
        token++
        active = true
        playWhenResolved = autoplay
        notifyState()
        return token
    }

    fun setIntent(play: Boolean): Boolean? {
        if (!active) return null
        playWhenResolved = play
        notifyState()
        return play
    }

    fun toggle(): Boolean? {
        if (!active) return null
        playWhenResolved = !playWhenResolved
        notifyState()
        return playWhenResolved
    }

    fun consume(expectedToken: Long, fallback: Boolean): Boolean {
        if (!active || token != expectedToken) return fallback
        val result = playWhenResolved
        active = false
        playWhenResolved = false
        notifyState()
        return result
    }

    fun clear(expectedToken: Long? = null) {
        if (expectedToken != null && token != expectedToken) return
        if (!active && !playWhenResolved) return
        active = false
        playWhenResolved = false
        notifyState()
    }
}
