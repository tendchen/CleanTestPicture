package com.tendchen.cleantestpicture.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageStatsCodecTest {

    @Test
    fun snapshotComputesCombinedTotalsAcrossAndroidAndWeb() {
        val snapshot = UsageStatsSnapshot(
            dateKey = "2026-12-25",
            androidToday = 7L,
            androidTotal = 120L,
            androidUsers = 4L,
            webToday = 5L,
            webTotal = 85L,
            webUsers = 3L
        )

        assertEquals(12L, snapshot.combinedToday)
        assertEquals(205L, snapshot.combinedTotal)
        assertEquals(7L, snapshot.combinedUsers)
    }

    @Test
    fun normalizesCloudflareWorkerAndHttpUrls() {
        assertEquals("", UsageStatsCodec.normalizeBaseUrl("   "))
        assertEquals(
            "https://clean-exam-stats.demo.workers.dev",
            UsageStatsCodec.normalizeBaseUrl("clean-exam-stats.demo.workers.dev/")
        )
        assertEquals(
            "https://clean-exam-stats.demo.workers.dev",
            UsageStatsCodec.normalizeBaseUrl("https://clean-exam-stats.demo.workers.dev///")
        )
        assertEquals(
            "http://192.168.1.50:8787",
            UsageStatsCodec.normalizeBaseUrl("http://192.168.1.50:8787/")
        )
    }

    @Test
    fun detectsFirebaseVsCloudflareWorkerUrls() {
        assertTrue(UsageStatsCodec.isFirebaseRtdbUrl("https://my-exam.firebasedatabase.app"))
        assertTrue(UsageStatsCodec.isFirebaseRtdbUrl("https://my-exam.firebaseio.com/"))
        assertFalse(UsageStatsCodec.isFirebaseRtdbUrl("https://clean-exam-stats.demo.workers.dev"))
    }

    @Test
    fun formatsDateKeyInIsoYyyyMmDd() {
        val key = UsageStatsCodec.todayKey(1_700_000_000_000L)
        assertTrue(Regex("""\d{4}-\d{2}-\d{2}""").matches(key))
    }
}
