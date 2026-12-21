package com.xxtcracked.neo.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AppUpdateCheckerTest {

    @Test
    fun compareSemver_handlesPrefixesAndLengths() {
        assertTrue(AppUpdateChecker.compareSemver("v2.2.5", "2.2.2") > 0)
        assertTrue(AppUpdateChecker.compareSemver("2.10.0", "2.2.9") > 0)
        assertEquals(0, AppUpdateChecker.compareSemver("v2.2.5", "2.2.5"))
        assertEquals(0, AppUpdateChecker.compareSemver("2.2", "2.2.0"))
        assertTrue(AppUpdateChecker.compareSemver("2.2.1", "2.2.5") < 0)
    }

    @Test
    fun isRemoteAssetNewer_usesSemverForMainAndExam() {
        assertTrue(
            AppUpdateChecker.isRemoteAssetNewer(
                remoteVersion = "2.2.6",
                remoteUpdatedAtIso = "2026-12-20T00:00:00Z",
                localVersion = "2.2.5",
                localLastUpdateTimeMs = Instant.parse("2026-12-21T00:00:00Z").toEpochMilli(),
            ),
        )
        assertFalse(
            AppUpdateChecker.isRemoteAssetNewer(
                remoteVersion = "v2.2.5",
                remoteUpdatedAtIso = "2026-12-25T00:00:00Z",
                localVersion = "2.2.5",
                localLastUpdateTimeMs = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli(),
            ),
        )
    }

    @Test
    fun isRemoteAssetNewer_usesTimestampForCliPluginsOn100() {
        val localMs = Instant.parse("2026-12-21T10:00:00Z").toEpochMilli()
        assertFalse(
            AppUpdateChecker.isRemoteAssetNewer(
                remoteVersion = "2.2.5",
                remoteUpdatedAtIso = "2026-12-21T10:01:00Z",
                localVersion = "1.0.0",
                localLastUpdateTimeMs = localMs,
            ),
        )
        assertTrue(
            AppUpdateChecker.isRemoteAssetNewer(
                remoteVersion = "2.2.6",
                remoteUpdatedAtIso = "2026-12-21T10:05:00Z",
                localVersion = "1.0.0",
                localLastUpdateTimeMs = localMs,
            ),
        )
    }

    @Test
    fun buildBatchFingerprint_isOrderIndependent() {
        val a = UpdateSummaryItem("main", "主程序", "2.2.6", "2.2.7", "https://x", "main:2.2.7")
        val b = UpdateSummaryItem("exam", "考试插件", "2.2.6", "2.2.7", "https://y", "exam:2.2.7")
        assertEquals(
            AppUpdateChecker.buildBatchFingerprint(listOf(a, b)),
            AppUpdateChecker.buildBatchFingerprint(listOf(b, a)),
        )
    }

    @Test
    fun shouldSuppressAutoPrompt_honorsVersionAndTodayIgnore() {
        val fp = "exam:2.2.7|main:2.2.7"
        assertFalse(AppUpdateChecker.shouldSuppressAutoPrompt("2026-12-22", fp, "", ""))
        // Permanent ignore for same version batch
        assertTrue(AppUpdateChecker.shouldSuppressAutoPrompt("2026-12-23", fp, fp, ""))
        // New version batch re-prompts
        assertFalse(AppUpdateChecker.shouldSuppressAutoPrompt("2026-12-23", "exam:2.2.8|main:2.2.8", fp, ""))
        // Temporary ignore applies only to today
        assertTrue(AppUpdateChecker.shouldSuppressAutoPrompt("2026-12-22", fp, "", "2026-12-22"))
        assertFalse(AppUpdateChecker.shouldSuppressAutoPrompt("2026-12-23", fp, "", "2026-12-22"))
    }
}
