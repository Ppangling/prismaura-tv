package tv.prism

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import androidx.tv.material3.Text
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import tv.prism.library.Song
import tv.prism.lyrics.LyricLine
import tv.prism.lyrics.LyricPayload
import tv.prism.lyrics.LyricStatus
import tv.prism.playback.ActiveQueue
import tv.prism.sources.Plugin
import tv.prism.ui.playback.PrismLoadingSkeleton
import tv.prism.ui.widgets.LocalPrismColors
import java.io.File

internal const val DISCOVERY_FRESH_MS = 15 * 60_000L
internal const val MAX_CONSECUTIVE_AUTO_SKIP_FAILURES = 5

internal data class CardFocusRow(val cards: List<FocusRequester>, val horizontal: LazyListState? = null)
internal data class CollectionMenuTarget(val title: String, val songs: List<Song>, val playlistId: String? = null)
internal data class TrackMenuTarget(
    val song: Song,
    val list: String? = null,
    val originFocus: String = "",
    val queueEntryId: String? = null,
) {
    fun liveQueueIndex(): Int = queueEntryId?.let { ActiveQueue.indexOfEntryId(it, song.key) } ?: -1

    fun isCurrent(): Boolean = ActiveQueue.songs.getOrNull(ActiveQueue.index)?.key == song.key &&
        (queueEntryId == null || queueEntryId == ActiveQueue.entryIdAt(ActiveQueue.index))
}
internal data class PartyRequestNotice(
    val token: Int,
    val title: String,
    val artist: String,
    val guest: String,
    val next: Boolean,
    val waitLabel: String,
)

internal data class PartyEnqueueResult(
    val entryId: String,
    val songsAhead: Int?,
    val waitLabel: String,
    val alreadyQueued: Boolean = false,
)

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
    val lyricPreferencesRevision: Int = 0,
)

internal sealed interface RemoteConfirmationRequest {
    val title: String
    val message: String
    val confirmLabel: String
    val destructive: Boolean
    fun onApprove()
    fun onCancel()

    class CredentialBackup(
        val decision: CompletableDeferred<Boolean>,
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

internal data class BrowseSnapshot(
    val title: String, val kind: String, val item: JSONObject, val pluginId: String,
    val songs: List<Song>, val page: Int, val more: Boolean, val status: String,
    val albums: List<JSONObject>, val info: JSONObject?,
    val albumPage: Int = 1, val albumMore: Boolean = false,
    val songsLoading: Boolean = false, val albumsLoading: Boolean = false,
    val artistSubView: String? = null,
    val partial: Boolean = false,
)

internal data class BrowseReturn(
    val page: String,
    val playerOpen: Boolean,
    val browse: BrowseSnapshot?,
    val focusKey: String = "",
    val playerMenuRow: String? = null,
)

internal fun clock(ms: Long) = "%d:%02d".format(ms / 60_000, (ms / 1000) % 60)

internal fun directorySize(dir: File): Long =
    dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

internal fun clearDirectory(dir: File, except: File? = null) {
    dir.listFiles()?.forEach { if (it != except) it.deleteRecursively() }
}

@Composable
internal fun LoadingStatus(status: String, fontSize: Int) {
    if (status.startsWith("正在加载")) PrismLoadingSkeleton(status)
    else Text(status, color = LocalPrismColors.current.muted, fontSize = fontSize.sp)
}
