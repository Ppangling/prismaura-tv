package tv.prism.playback

import java.util.ArrayDeque

/** A stable playback permutation; the source list and its indices never change when shuffled. */
internal class PlaybackOrder private constructor(
    private val keys: List<String>,
    private val entryIds: List<String>,
    val indices: List<Int>,
) {
    constructor() : this(emptyList(), emptyList(), emptyList())

    fun updated(nextKeys: List<String>, nextEntryIds: List<String> = emptyList()): PlaybackOrder {
        if (keys == nextKeys && (nextEntryIds.isEmpty() || entryIds == nextEntryIds)) return this
        // Match exact entryIds first, then remaining occurrences in queue order so projecting
        // playback order never swaps duplicate keys when items are appended or shifted.
        val mapping = IntArray(keys.size) { -1 }
        val claimedNew = BooleanArray(nextKeys.size)
        if (entryIds.size == keys.size && nextEntryIds.size == nextKeys.size) {
            val newById = HashMap<String, Int>(nextEntryIds.size)
            nextEntryIds.forEachIndexed { newIndex, id ->
                if (id.isNotBlank() && id !in newById) newById[id] = newIndex
            }
            entryIds.forEachIndexed { oldIndex, id ->
                val matched = if (id.isNotBlank()) newById[id] else null
                if (matched != null && !claimedNew[matched]) {
                    mapping[oldIndex] = matched
                    claimedNew[matched] = true
                }
            }
        }
        val positions = mutableMapOf<String, ArrayDeque<Int>>()
        nextKeys.forEachIndexed { index, key ->
            if (!claimedNew[index]) positions.getOrPut(key) { ArrayDeque() }.addLast(index)
        }
        keys.forEachIndexed { oldIndex, key ->
            if (mapping[oldIndex] < 0) {
                val matched = positions[key]?.pollFirst()
                if (matched != null) {
                    mapping[oldIndex] = matched
                    claimedNew[matched] = true
                }
            }
        }
        val kept = indices.mapNotNull { oldIndex -> mapping.getOrNull(oldIndex)?.takeIf { it >= 0 } }
        val added = nextKeys.indices.filter { !claimedNew[it] }
        return PlaybackOrder(nextKeys.toList(), nextEntryIds.toList(), kept + added)
    }

    fun randomized(current: Int): PlaybackOrder = PlaybackOrder(
        keys,
        entryIds,
        listOfNotNull(current.takeIf { it in keys.indices }) + keys.indices.filter { it != current }.shuffled(),
    )

    /** Shuffles only the positions holding [appendedIndices] in-place so played/current/play-next order stays intact. */
    fun shuffleRange(
        appendedIndices: Set<Int>,
        random: kotlin.random.Random = kotlin.random.Random.Default,
    ): PlaybackOrder {
        if (appendedIndices.size <= 1) return this
        val positions = mutableListOf<Int>()
        val values = mutableListOf<Int>()
        indices.forEachIndexed { pos, idx ->
            if (idx in appendedIndices) {
                positions += pos
                values += idx
            }
        }
        if (values.size <= 1) return this
        values.shuffle(random)
        val updated = indices.toMutableList()
        positions.forEachIndexed { i, pos -> updated[pos] = values[i] }
        return PlaybackOrder(keys, entryIds, updated)
    }

    fun restored(saved: List<Int>, current: Int, shuffle: Boolean): PlaybackOrder =
        if (saved.size == keys.size && saved.toSet().size == keys.size && saved.all { it in keys.indices })
            PlaybackOrder(keys, entryIds, saved.toList())
        else if (shuffle) randomized(current) else this

    fun placed(index: Int, current: Int, next: Boolean): PlaybackOrder {
        if (index !in keys.indices || index == current) return this
        val updated = indices.filterNot { it == index }.toMutableList()
        val at = updated.indexOf(current)
        updated.add(if (next && at >= 0) at + 1 else updated.size, index)
        return PlaybackOrder(keys, entryIds, updated)
    }

    fun removedAt(removedIndex: Int): PlaybackOrder {
        if (removedIndex !in keys.indices) return this
        val nextKeys = keys.toMutableList().also { it.removeAt(removedIndex) }
        val nextEntryIds = if (removedIndex in entryIds.indices) {
            entryIds.toMutableList().also { it.removeAt(removedIndex) }
        } else {
            emptyList()
        }
        val nextIndices = indices.mapNotNull { idx ->
            when {
                idx == removedIndex -> null
                idx > removedIndex -> idx - 1
                else -> idx
            }
        }
        return PlaybackOrder(nextKeys, nextEntryIds, nextIndices)
    }
}

/** Position in the displayed playback order, including shuffle and loop wraparound. */
internal fun nextQueuePosition(cursor: Int, size: Int, mode: String, radio: Boolean, radar: Boolean): Int? = when {
    size <= 1 || cursor !in 0 until size -> null
    !radio && mode == PlaybackMode.REPEAT_ONE.id -> null
    cursor + 1 < size -> cursor + 1
    radio || radar -> null
    mode == PlaybackMode.REPEAT_ALL.id || mode == PlaybackMode.SHUFFLE.id -> 0
    else -> null
}

enum class PlaybackMode(val id: String, val label: String) {
    SEQUENTIAL("sequential", "顺序播放"),
    REPEAT_ALL("repeat_all", "列表循环"),
    REPEAT_ONE("repeat_one", "单曲循环"),
    SHUFFLE("shuffle", "随机播放");

    companion object {
        fun fromId(id: String?): PlaybackMode? = entries.firstOrNull { it.id == id }
    }
}
