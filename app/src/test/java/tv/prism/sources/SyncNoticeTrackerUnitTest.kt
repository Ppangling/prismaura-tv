package tv.prism.sources

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncNoticeTrackerUnitTest {
    private fun fakeReplacement(id: String, origin: String): PluginReplacement {
        val candidate = Plugin("old-$id", "https://old.example/$id.js", "module.exports={}", JSONObject().put("platform", "源$id"), JSONObject())
        val incoming = Plugin(id, "https://new.example/$id.js", "module.exports={}", JSONObject().put("platform", "源$id"), JSONObject(), origin = origin)
        return PluginReplacement(candidates = listOf(candidate), incoming = incoming)
    }

    @Test
    fun batchConfirmationUpdatesSubscriptionRowFromPendingZeroOfSevenToSevenOfSeven() {
        val tracker = SyncNoticeTracker()
        val subUrl = "https://sub.example/plugins.json"
        val replacements = (1..7).map { fakeReplacement("in-$it", subUrl) }
        tracker.recordImportResult(
            SyncResult(
                message = "更新成功 0/7；7 个同名/变更插件待确认",
                failed = false,
                replacements = replacements,
                updatedCount = 0,
                totalCount = 7,
                subscriptionUrl = subUrl,
            ),
        )

        assertEquals("更新成功 0/7；7 个同名/变更插件待确认", tracker.subscriptionNotices[subUrl]?.message)

        val resolved = tracker.recordResolution(
            confirmedIds = replacements.map { it.incoming.id },
            fallbackSummary = "已批量覆盖更新 7 个音源",
        )
        assertNotNull(resolved)
        assertEquals("更新成功 7/7", resolved?.message)
        assertFalse(resolved?.failed ?: true)
        assertEquals("更新成功 7/7", tracker.subscriptionNotices[subUrl]?.message)
        assertEquals("更新成功 7/7", tracker.latestSourceNotice)
    }

    @Test
    fun incrementalConfirmationAndSkipTracksExactCounts() {
        val tracker = SyncNoticeTracker()
        val subUrl = "https://sub.example/plugins.json"
        val replacements = (1..3).map { fakeReplacement("p-$it", subUrl) }
        tracker.recordImportResult(
            SyncResult(
                message = "更新成功 2/7（已跳过 1 个锁定版本，已跳过 1 个停用音源）；3 个同名/变更插件待确认",
                failed = false,
                replacements = replacements,
                skippedLocked = 1,
                skippedDisabled = 1,
                updatedCount = 2,
                totalCount = 7,
                subscriptionUrl = subUrl,
            ),
        )

        tracker.recordResolution(confirmedIds = listOf("p-1"))
        assertEquals(
            "更新成功 3/7（已跳过 1 个锁定版本，已跳过 1 个停用音源）；2 个同名/变更插件待确认",
            tracker.subscriptionNotices[subUrl]?.message,
        )

        tracker.recordResolution(skippedIds = listOf("p-2"))
        assertEquals(
            "更新成功 3/7（已跳过 1 个锁定版本，已跳过 1 个停用音源，已跳过 1 个待确认）；1 个同名/变更插件待确认",
            tracker.subscriptionNotices[subUrl]?.message,
        )

        val finalNotice = tracker.recordResolution(failedIds = listOf("p-3"))
        assertNotNull(finalNotice)
        assertTrue(finalNotice!!.failed)
        assertEquals(
            "更新成功 3/7（已跳过 1 个锁定版本，已跳过 1 个停用音源，已跳过 1 个待确认）；确认失败 1 个",
            tracker.subscriptionNotices[subUrl]?.message,
        )
    }

    @Test
    fun genericUpdateAllBatchUpdatesLatestSourceNoticeAndClearsTracking() {
        val tracker = SyncNoticeTracker()
        val replacements = listOf(fakeReplacement("g-1", ""), fakeReplacement("g-2", ""))
        tracker.recordImportResult(
            SyncResult(
                message = "已更新 1 · 待确认 2",
                replacements = replacements,
            ),
        )
        val updated = tracker.recordResolution(
            confirmedIds = listOf("g-1", "g-2"),
            fallbackSummary = "已批量覆盖更新 2 个音源",
        )
        assertEquals("已批量覆盖更新 2 个音源", updated?.message)
        assertEquals("已批量覆盖更新 2 个音源", tracker.latestSourceNotice)
        assertNull(tracker.recordResolution(confirmedIds = listOf("g-1"), fallbackSummary = "ignored"))
    }
}
