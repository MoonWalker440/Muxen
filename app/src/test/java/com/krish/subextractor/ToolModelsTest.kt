package com.krish.subextractor

import com.krish.subextractor.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolModelsTest {
    @Test fun hubsAndBadges() {
        assertEquals(Hub.VIDEO, hubOf("encode"))
        assertEquals(Hub.MUX, hubOf("something-new"))
        assertTrue(isHeavy("burn") && !isHeavy("mp4") && needsInternet("upload"))
    }

    @Test fun actionsFollowTheFileType() {
        assertEquals(FileType.SUBTITLE, fileType("a.b.ASS"))
        assertEquals(FileType.OTHER, fileType("noext"))
        assertTrue("@subs" in quickActions(FileType.VIDEO))
        assertTrue(quickActions(FileType.SUBTITLE).none { it == "encode" })
    }

    @Test fun remainingTime() {
        assertEquals("", timeLeft(1_000, 0f, 0.5f))
        assertEquals("1m 0s left", timeLeft(60_000, 0f, 0.5f))
        assertEquals("2h 0m left", timeLeft(800_000, 0f, 0.1f))
    }

    @Test fun onlyLongPagesAreFolded() {
        val keys = listOf("video", "a", "b", "c", "d", "e", "f")
        assertEquals(setOf("d", "e", "f"), advancedKeys(keys, setOf("video"), emptyMap()))
        assertTrue(advancedKeys(keys.take(6), setOf("video"), emptyMap()).isEmpty())
        // A setting shown by a visible switch stays with it.
        assertTrue("f" !in advancedKeys(keys + "g", setOf("video"), mapOf("f" to "a")))
    }
}

class EncodeRateTest {
    // A 1080p anime source of about 1.6 Mbit/s enlarged to 1440p.
    private fun rate(quality: Int) = videoBitrate(2560, 1440, 24, quality, true, 1_600_000, 4.0 / 3)

    @Test fun highQualityGetsRoomAndBalancedStaysSmall() {
        assertTrue(rate(60) <= 1_600_000 * 4 / 3 * 0.9 + 1)
        assertTrue(rate(90) > 5_000_000)
        assertEquals(null, maxQuantizer(60))
        assertEquals(30, maxQuantizer(90))
    }
}

class CutTimesTest {
    @Test fun anyWayOfTypingARange() {
        val want = "00:00:01.000-00:00:13.000"
        listOf("00:00:01,00:00:13", "00:00:01-00:00:13", "1 to 13", "0:01 – 0:13", "1s-13s").forEach { assertEquals(it, want, keepRanges(it)) }
        assertEquals("00:01:00.000-00:02:00.000,00:05:00.000-", keepRanges("1:00-2:00, 5:00-"))
        assertEquals(null, keepRanges("13-1"))
        assertEquals(null, keepRanges("abc"))
        assertEquals("00:10:00.000,00:20:00.500", splitPoints("10:00, 20:00.5"))
    }
}
