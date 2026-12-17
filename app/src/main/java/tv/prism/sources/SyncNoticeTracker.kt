package tv.prism.sources

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class SyncRowNotice(
    val message: String,
    val failed: Boolean = false,
)

/**
 * Tracks live subscription-sync and source-update status notices across the replacement
 * confirmation lifecycle so both TV subscription rows and phone H5 banners update immediately
 * when pending same-name / URL-changed plugins are confirmed or skipped.
 */
internal class SyncNoticeTracker {
    private data class ActiveSubscriptionBatch(
        val subscriptionUrl: String,
        val totalCount: Int,
        val baseUpdated: Int,
        val lockedSkipped: Int,
        val disabledSkipped: Int,
        val fetchErrors: List<String>,
        val remainingIds: MutableSet<String>,
        var confirmedCount: Int = 0,
        var skippedCount: Int = 0,
        var confirmFailedCount: Int = 0,
    ) {
        fun format(): SyncRowNotice {
            val updated = baseUpdated + confirmedCount
            val notes = buildList {
                if (lockedSkipped > 0) add("已跳过 $lockedSkipped 个锁定版本")
                if (disabledSkipped > 0) add("已跳过 $disabledSkipped 个停用音源")
                if (skippedCount > 0) add("已跳过 $skippedCount 个待确认")
            }
            val msg = "更新成功 $updated/$totalCount" +
                (if (notes.isEmpty()) "" else "（${notes.joinToString("，")}）") +
                (if (remainingIds.isEmpty()) "" else "；${remainingIds.size} 个同名/变更插件待确认") +
                (if (confirmFailedCount == 0) "" else "；确认失败 $confirmFailedCount 个") +
                (if (fetchErrors.isEmpty()) "" else "；失败：${fetchErrors.joinToString("、")}")
            return SyncRowNotice(msg, failed = fetchErrors.isNotEmpty() || confirmFailedCount > 0)
        }
    }

    private data class ActiveGenericBatch(
        val remainingIds: MutableSet<String>,
    )

    val subscriptionNotices = mutableStateMapOf<String, SyncRowNotice>()
    var latestSourceNotice by mutableStateOf("")
        private set

    private val activeSubscriptions = mutableMapOf<String, ActiveSubscriptionBatch>()
    private var activeGeneric: ActiveGenericBatch? = null

    fun setSubscriptionNotice(url: String, message: String, failed: Boolean = false) {
        if (url.isBlank()) return
        subscriptionNotices[url] = SyncRowNotice(message, failed)
        latestSourceNotice = message
    }

    fun clearSubscriptionNotice(url: String) {
        subscriptionNotices.remove(url)
        activeSubscriptions.remove(url)
    }

    fun setSourceNotice(message: String) {
        latestSourceNotice = message
    }

    fun recordImportResult(result: SyncResult, activePendingIds: Set<String>? = null) {
        latestSourceNotice = result.message
        val trackedReplacements = if (activePendingIds != null) {
            result.replacements.filter { it.incoming.id in activePendingIds }
        } else {
            result.replacements
        }
        val subUrl = result.subscriptionUrl?.takeIf { it.isNotBlank() }
        if (subUrl != null) {
            if (result.totalCount > 0 && trackedReplacements.isNotEmpty()) {
                val batch = ActiveSubscriptionBatch(
                    subscriptionUrl = subUrl,
                    totalCount = result.totalCount,
                    baseUpdated = result.updatedCount,
                    lockedSkipped = result.skippedLocked,
                    disabledSkipped = result.skippedDisabled,
                    fetchErrors = result.errorMessages,
                    remainingIds = trackedReplacements.mapTo(linkedSetOf()) { it.incoming.id },
                )
                activeSubscriptions[subUrl] = batch
                subscriptionNotices[subUrl] = batch.format()
            } else {
                activeSubscriptions.remove(subUrl)
                subscriptionNotices[subUrl] = SyncRowNotice(result.message, result.failed)
            }
        } else if (trackedReplacements.isNotEmpty()) {
            val ids = trackedReplacements.mapTo(linkedSetOf()) { it.incoming.id }
            val existing = activeGeneric
            if (existing != null) existing.remainingIds.addAll(ids)
            else activeGeneric = ActiveGenericBatch(ids)
        }
    }

    /**
     * Records user resolution of one or more pending replacements (confirm, failure, or skip).
     * Returns the updated [SyncRowNotice] when a tracked batch changed so callers can also
     * refresh phone H5 task status.
     */
    fun recordResolution(
        confirmedIds: Collection<String> = emptyList(),
        failedIds: Collection<String> = emptyList(),
        skippedIds: Collection<String> = emptyList(),
        fallbackSummary: String = "",
        fallbackFailed: Boolean = false,
    ): SyncRowNotice? {
        var latestUpdated: SyncRowNotice? = null
        val finishedUrls = mutableListOf<String>()
        for ((url, batch) in activeSubscriptions) {
            var touched = false
            for (id in confirmedIds) {
                if (batch.remainingIds.remove(id)) {
                    batch.confirmedCount++
                    touched = true
                }
            }
            for (id in failedIds) {
                if (batch.remainingIds.remove(id)) {
                    batch.confirmFailedCount++
                    touched = true
                }
            }
            for (id in skippedIds) {
                if (batch.remainingIds.remove(id)) {
                    batch.skippedCount++
                    touched = true
                }
            }
            if (touched) {
                val notice = batch.format()
                subscriptionNotices[url] = notice
                latestSourceNotice = notice.message
                latestUpdated = notice
                if (batch.remainingIds.isEmpty()) finishedUrls += url
            }
        }
        finishedUrls.forEach(activeSubscriptions::remove)

        val generic = activeGeneric
        if (generic != null) {
            val allIds = confirmedIds + failedIds + skippedIds
            var touched = false
            for (id in allIds) {
                if (generic.remainingIds.remove(id)) touched = true
            }
            if (touched && fallbackSummary.isNotBlank()) {
                latestSourceNotice = fallbackSummary
                if (latestUpdated == null) latestUpdated = SyncRowNotice(fallbackSummary, fallbackFailed)
            }
            if (generic.remainingIds.isEmpty()) activeGeneric = null
        }
        return latestUpdated
    }
}
