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
    // Every edit replaces this list. Phone snapshots can safely retain the previous value.
    var entryIds by mutableStateOf<List<String>>(emptyList())
        private set
    private var nextEntrySeq = 0L

    private fun newEntryId(): String = "q-${++nextEntrySeq}"

    fun entryIdAt(index: Int): String? = entryIds.getOrNull(index)

    fun indexOfEntryId(entryId: String): Int = if (entryId.isBlank()) -1 else entryIds.indexOf(entryId)

    fun indexOfEntryId(entryId: String, key: String): Int =
        indexOfEntryId(entryId).takeIf { entries.getOrNull(it)?.key == key } ?: -1

    private fun updateEntries(items: List<Song>, ids: List<String>) {
        entryIds = ids
        order = order.updated(items.map { it.key }, ids)
        entries = items
    }

    var songs: List<Song>
        get() = entries
        set(value) {
            if (value.isEmpty()) {
                preloadedNext = null
                setCollection("")
            }
            // Whole-list assignment restores or clears a queue. Edits carry their IDs explicitly.
            updateEntries(value, List(value.size) { newEntryId() })
        }

    fun continueAsRadio(tail: List<Song>) {
        val current = entries[index]
        val currentId = entryIds[index]
        radio = true
        setCollection("")
        updateEntries(listOf(current) + tail, listOf(currentId) + List(tail.size) { newEntryId() })
        index = 0
    }

    fun appendTail(added: List<Song>, drop: Int = 0) {
        updateEntries(entries.drop(drop) + added, entryIds.drop(drop) + List(added.size) { newEntryId() })
        index -= drop
    }

    var order by mutableStateOf(PlaybackOrder())
    val attempt = PlaybackAttempt()
    var preloadedNext: PreloadedTrack? = null
    var phase by mutableStateOf(PlaybackPhase.Connecting)
    var failureDetail by mutableStateOf("")
    var index by mutableIntStateOf(-1)
    var radio by mutableStateOf(false)
    var personalRadar by mutableStateOf<PersonalRadarSession?>(null)
    // A queue edit can shift slots or insert unrelated songs. Keep the original immutable
    // entry IDs so even two occurrences of the same song retain their own collection index.
    private var originalSlots: List<String>? = null
    var collectionId by mutableStateOf("")
        private set

    fun setCollection(id: String) {
        originalSlots = null
        collectionId = id
        collectionComplete = true
    }

    fun extendCollection(merged: List<Song>) {
        val priorSize = entries.size
        updateEntries(merged, entryIds + List(merged.size - priorSize) { newEntryId() })
        // Background pages belong to the collection even if the listener edited the queue.
        originalSlots = originalSlots?.let { it + entryIds.drop(priorSize) }
    }

    private fun beforeQueueEdit() {
        if (collectionId.isNotBlank() && originalSlots == null) originalSlots = entryIds
    }

    fun collectionIndex(queueIndex: Int): Int? {
        if (collectionId.isBlank()) return null
        val slots = originalSlots ?: return queueIndex
        val id = entryIdAt(queueIndex) ?: return null
        return slots.indexOf(id).takeIf { it >= 0 }
    }

    val intactCollection get() = collectionComplete && originalSlots == null

    // Finishing a bounded prefix must not clear the full playlist's listening position.
    var collectionComplete = true
    // Keep the current play across host recreation and stream replacements.
    class Listen(val entryId: String, val song: Song) {
        var playedMs = 0L
        var startedAt: Long? = null
        var counted = false
    }
    var listen: Listen? = null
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
        setCollection(if (radioMode || radarSession != null) "" else collectionContextId)
        val nextIds = List(items.size) { newEntryId() }
        entryIds = nextIds
        entries = items
        order = PlaybackOrder().updated(items.map { it.key }, nextIds).let {
            if (!radioMode && shuffle) it.randomized(start) else it
        }
    }

    fun resetOrder() {
        order = PlaybackOrder().updated(entries.map { it.key }, entryIds)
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
        updateEntries(nextEntries, nextIds)
        order = order.placed(target, index, next = true)
        return target
    }

    private fun upcomingIndices(): List<Int> {
        if (!radio && order.indices.size == entries.size) {
            return order.indices.drop(order.indices.indexOf(index) + 1)
        }
        val split = if (index in entries.indices) index + 1 else 0
        return (split until entries.size).toList()
    }

    fun upcomingIndexOf(key: String): Int? = upcomingIndices().firstOrNull { entries[it].key == key }

    fun enqueueEntry(
        song: Song,
        next: Boolean,
        insertAfterIndex: Int? = null,
        allowCurrentDuplicate: Boolean = false,
        promoteIndex: Int? = null,
        targetEntryId: String? = null,
    ): Int {
        if (targetEntryId == null && !allowCurrentDuplicate && entries.getOrNull(index)?.key == song.key) return -1
        val exactIndex = when {
            promoteIndex != null -> {
                require(next && promoteIndex in upcomingIndices() && entries[promoteIndex].key == song.key)
                promoteIndex
            }
            targetEntryId != null -> indexOfEntryId(targetEntryId, song.key)
                .takeIf { it >= 0 && it != index } ?: return -1
            else -> upcomingIndexOf(song.key)
        }
        beforeQueueEdit()
        val nextEntries = ArrayList<Song>(entries.size + 1)
        val nextIds = ArrayList<String>(entries.size + 1)
        var removedBeforeCurrent = 0
        var removedBeforeAnchor = 0
        var reusedEntryId: String? = null
        val anchorIndex = insertAfterIndex?.takeIf { !next && it in entries.indices }
        for (i in entries.indices) {
            val item = entries[i]
            val replace = exactIndex != null && i == exactIndex
            if (replace) {
                reusedEntryId = entryIds.getOrNull(i)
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
        nextEntries.add(at, exactIndex?.let { entries[it] } ?: song)
        nextIds.add(at, reusedEntryId ?: newEntryId())
        updateEntries(nextEntries, nextIds)
        index = adjustedCurrent.coerceAtLeast(0)
        order = if (anchorIndex != null) {
            order.placed(at, (at - 1).coerceAtLeast(index), next = true)
        } else {
            order.placed(at, index, next)
        }
        return at
    }

    fun enqueue(song: Song, next: Boolean, targetEntryId: String? = null): Boolean =
        enqueueEntry(song, next, targetEntryId = targetEntryId) >= 0

    fun removeAt(removeIndex: Int) {
        if (removeIndex !in entries.indices) return
        beforeQueueEdit()
        val nextEntries = entries.toMutableList().also { it.removeAt(removeIndex) }
        val nextIds = entryIds.toMutableList().also {
            if (removeIndex in it.indices) it.removeAt(removeIndex)
        }
        order = order.removedAt(removeIndex)
        entryIds = nextIds
        entries = nextEntries
        if (entries.isEmpty()) setCollection("")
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
