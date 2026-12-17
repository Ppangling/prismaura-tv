package tv.prism.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import tv.prism.PreloadedTrack
import tv.prism.library.Song

internal data class PlayingSource(
    val originalKey: String,
    val song: Song,
    val pinEligible: Boolean = false,
)

data class PersonalRadarSession(
    val pluginId: String,
    val revision: String,
    val nextPage: Int,
    val hasMore: Boolean = true,
    val sourceName: String = "",
)

// Keep the UI's queue when Android recreates the activity; the audio itself lives in PlaybackService.
internal object ActiveQueue {
    private var entries by mutableStateOf<List<Song>>(emptyList())
    private var entryIds by mutableStateOf<List<String>>(emptyList())
    private var nextEntrySeq = 0L

    private fun newEntryId(): String = "q-${++nextEntrySeq}"

    fun entryIdAt(index: Int): String? = entryIds.getOrNull(index)

    fun indexOfEntryId(entryId: String): Int = if (entryId.isBlank()) -1 else entryIds.indexOf(entryId)

    private fun deriveEntryIds(nextEntries: List<Song>): List<String> {
        if (nextEntries.isEmpty()) return emptyList()
        val oldEntries = entries
        val oldIds = entryIds
        if (oldEntries.size == oldIds.size && oldEntries.isNotEmpty()) {
            for (drop in oldEntries.indices) {
                val keep = oldEntries.size - drop
                if (nextEntries.size >= keep && (0 until keep).all { i -> nextEntries[i].key == oldEntries[drop + i].key }) {
                    return oldIds.subList(drop, oldEntries.size) + List(nextEntries.size - keep) { newEntryId() }
                }
            }
        }
        return List(nextEntries.size) { newEntryId() }
    }

    var songs: List<Song>
        get() = entries
        set(value) {
            if (value.isEmpty()) preloadedNext = null
            val nextIds = deriveEntryIds(value)
            entryIds = nextIds
            order = order.updated(value.map { it.key }, nextIds)
            entries = value
        }
    var order by mutableStateOf(PlaybackOrder())
    val attempt = PlaybackAttempt()
    var preloadedNext: PreloadedTrack? = null
    var phase by mutableStateOf(PlaybackPhase.Connecting)
    var failureDetail by mutableStateOf("")
    var index by mutableIntStateOf(-1)
    var radio by mutableStateOf(false)
    var personalRadar by mutableStateOf<PersonalRadarSession?>(null)
    var collectionId by mutableStateOf("")
    var listenKey = ""
    var listenMs = 0L
    var listenCounted = false
    var radioRecent: List<String> = emptyList()
    var source by mutableStateOf<PlayingSource?>(null)
    @Volatile private var activeHostId: Long = 0L
    private var nextHostSeq = 0L

    internal fun nextHostId(): Long = synchronized(this) { ++nextHostSeq }

    internal fun claimHost(hostId: Long) {
        activeHostId = hostId
    }

    internal fun isActiveHost(hostId: Long): Boolean = activeHostId == hostId

    internal fun releaseHost(hostId: Long) {
        synchronized(this) {
            if (activeHostId == hostId) activeHostId = 0L
        }
    }

    fun replace(
        items: List<Song>,
        start: Int,
        radioMode: Boolean,
        shuffle: Boolean,
        radarSession: PersonalRadarSession? = null,
        collectionContextId: String = "",
    ) {
        preloadedNext = null
        radio = radioMode
        personalRadar = if (radioMode) null else radarSession
        collectionId = if (radioMode || radarSession != null) "" else collectionContextId
        val nextIds = List(items.size) { newEntryId() }
        entryIds = nextIds
        entries = items
        order = PlaybackOrder().updated(items.map { it.key }, nextIds).let {
            if (!radioMode && shuffle) it.randomized(start) else it
        }
    }

    fun placeForImmediatePlayback(song: Song): Int {
        if (index in entries.indices && entries[index].key == song.key) {
            return index
        }
        if (entries.getOrNull(index + 1)?.key == song.key) {
            val target = index + 1
            order = order.placed(target, index, next = true)
            return target
        }
        val target = (index + 1).coerceIn(0, entries.size)
        val nextEntries = entries.toMutableList().also { it.add(target, song) }
        val nextIds = entryIds.toMutableList().also { it.add(target, newEntryId()) }
        entryIds = nextIds
        entries = nextEntries
        order = order.updated(nextEntries.map { it.key }, nextIds).placed(target, index, next = true)
        return target
    }

    fun enqueueEntry(
        song: Song,
        next: Boolean,
        insertAfterIndex: Int? = null,
        allowCurrentDuplicate: Boolean = false,
    ): Int {
        val current = entries.getOrNull(index)?.key
        if (!allowCurrentDuplicate && current == song.key) return -1
        val upcomingSet: Set<Int> = if (!radio && order.indices.size == entries.size) {
            val curPos = order.indices.indexOf(index)
            if (curPos >= 0) order.indices.drop(curPos + 1).toSet() else order.indices.toSet()
        } else {
            val split = if (index in entries.indices) index + 1 else 0
            (split until entries.size).toSet()
        }
        val nextEntries = ArrayList<Song>(entries.size + 1)
        val nextIds = ArrayList<String>(entries.size + 1)
        var removedBeforeCurrent = 0
        var removedBeforeAnchor = 0
        val anchorIndex = insertAfterIndex?.takeIf { !next && it in entries.indices }
        for (i in entries.indices) {
            val item = entries[i]
            if (i in upcomingSet && item.key == song.key) {
                if (i < index) removedBeforeCurrent++
                if (anchorIndex != null && i <= anchorIndex) removedBeforeAnchor++
                continue
            }
            nextEntries.add(item)
            nextIds.add(entryIds.getOrNull(i) ?: newEntryId())
        }
        val adjustedCurrent = if (index in entries.indices) index - removedBeforeCurrent else index
        val at = when {
            next && adjustedCurrent in nextEntries.indices -> adjustedCurrent + 1
            anchorIndex != null -> (anchorIndex - removedBeforeAnchor + 1).coerceIn(0, nextEntries.size)
            else -> nextEntries.size
        }
        nextEntries.add(at, song)
        nextIds.add(at, newEntryId())
        entryIds = nextIds
        entries = nextEntries
        index = if (adjustedCurrent < 0) 0 else adjustedCurrent
        order = if (anchorIndex != null) {
            order.updated(nextEntries.map { it.key }, nextIds).placed(at, (at - 1).coerceAtLeast(index), next = true)
        } else {
            order.updated(nextEntries.map { it.key }, nextIds).placed(at, index, next)
        }
        return at
    }

    fun enqueue(song: Song, next: Boolean): Boolean = enqueueEntry(song, next) >= 0

    fun removeAt(removeIndex: Int) {
        if (removeIndex !in entries.indices) return
        val nextEntries = entries.toMutableList().also { it.removeAt(removeIndex) }
        val nextIds = entryIds.toMutableList().also {
            if (removeIndex in it.indices) it.removeAt(removeIndex)
        }
        order = order.removedAt(removeIndex)
        entryIds = nextIds
        entries = nextEntries
    }
}

internal fun playbackArtworkCandidates(song: Song?, sourceSong: Song? = null): List<String> {
    val activeSource = sourceSong ?: song?.let { s ->
        ActiveQueue.source?.takeIf { it.originalKey == s.key }?.song
    }
    val primary = song?.artwork?.trim().orEmpty()
    val alt = activeSource?.artwork?.trim().orEmpty()
    return buildList(2) {
        if (primary.isNotEmpty()) add(primary)
        if (alt.isNotEmpty() && alt != primary) add(alt)
    }
}

internal fun effectivePlaybackArtwork(song: Song?, sourceSong: Song? = null): String =
    playbackArtworkCandidates(song, sourceSong).firstOrNull().orEmpty()

internal fun fallbackPlaybackArtwork(song: Song?, sourceSong: Song? = null): String =
    playbackArtworkCandidates(song, sourceSong).getOrNull(1).orEmpty()
