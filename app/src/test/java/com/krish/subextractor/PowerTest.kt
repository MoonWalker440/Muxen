// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerTest {
    private val random = java.util.Random(7)
    private val sound = FloatArray(60_000) { if (random.nextInt(100) < 4) 0.5f + random.nextFloat() / 2 else random.nextFloat() / 20 }

    @Test
    fun findsACutBetweenReleases() {
        // The new release has 5 s of padding at the start and another 3 s after minute five.
        val gap = { n: Int -> FloatArray(n) { random.nextFloat() / 30 } }
        val new = gap(500) + sound.copyOfRange(0, 30_000) + gap(300) + sound.copyOfRange(30_000, sound.size)
        val found = mergeSegments(segmentOffsets(sound, new))
        assertEquals(listOf(5_000L, 8_000L), found.map { it.offsetMs })
        assertEquals(300_000L, found[1].startMs)
        assertEquals(8_000L, offsetAt(found, 400_000))
    }

    @Test
    fun fitsASteadyDrift() {
        val segments = (0..20).map { Segment(it * 60_000L, 2_000 + it * 60L) }
        val drift = fitDrift(segments)
        assertEquals(1.001, drift.speed, 1e-9)
        assertEquals(2_000L, drift.shiftMs)
        assertTrue(drift.steady)
    }

    @Test
    fun retimesEachLineByItsStart() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\nA\n\n2\n00:10:00,000 --> 00:10:01,000\nB"
        val out = retimeEach(srt, "srt") { start, ms -> ms + if (start > 60_000) 500 else 0 }
        assertTrue(out.contains("00:00:01,000 --> 00:00:02,000"))
        assertTrue(out.contains("00:10:00,500 --> 00:10:01,500"))
        val ass = "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,{\\pos(1,2)}A"
        assertEquals("Dialogue: 0,0:00:02.00,0:00:03.00,Default,,0,0,0,,{\\pos(1,2)}A", retime(ass, "ass", 1.0, 1000))
    }

    @Test
    fun snapsToSpeech() {
        val level = FloatArray(1000) { if (it in 200 until 400) 0.5f else 0.001f }
        assertEquals(listOf(Cue(2000, 4000, "a")), snapToSpeech(listOf(Cue(2150, 3850, "a")), level))
    }

    @Test
    fun describesSubtitleChanges() {
        val old = listOf(Cue(0, 1000, "one"), Cue(2000, 3000, "two"), Cue(9000, 9500, "gone"))
        val new = listOf(Cue(0, 1000, "one"), Cue(2000, 3000, "2"), Cue(20_000, 21_000, "extra"))
        assertTrue(subtitleDiff(old, new).startsWith("1 changed, 0 retimed, 1 added, 1 removed."))
    }

    @Test
    fun checksReleaseRules() {
        val tracks = listOf(
            LintTrack("audio", "AC-3", "jpn", "", true, false),
            LintTrack("subtitles", "SubRip/SRT", "eng", "Forced", false, false),
        )
        val found = lintRelease(DEFAULT_RULES, "Get more at www.example.com", tracks)
        assertEquals(3, found.size)
    }

    @Test
    fun classifiesUpgrades() {
        val old = listOf(Release("Show - 01.mkv", 720, 2_000_000, listOf("jpn"), listOf("eng")))
        val new = listOf(
            Release("Show - 01 v2.mkv", 1080, 5_000_000, listOf("jpn"), listOf("eng")),
            Release("Show - 02.mkv", 1080, 5_000_000, listOf("jpn"), listOf("eng")),
        )
        val report = compareSets(old, new)
        assertTrue(report, report.contains("S01E01: Upgrade"))
        assertTrue(report, report.contains("S01E02: New"))
    }

    @Test
    fun choosesTracksAndHeaders() {
        val languages = listOf("jpn", "en-US", "fre")
        assertEquals(listOf(0, 1, 2), tracksByLanguage("all", languages))
        assertEquals(listOf(1), tracksByLanguage("eng", languages))
        assertEquals(emptyList<Int>(), tracksByLanguage("none", languages))
        assertEquals(mapOf("Cookie" to "a=b:c"), parseHeaders("Cookie: a=b:c\nbad line\n: x"))
    }

    @Test
    fun readsZonesAndCaptions() {
        val zones = parseZones("00:00:10-00:00:20=150; 00:01:00-00:02:00=50%")!!
        assertEquals(150, zonePercent(zones, 15_000))
        assertEquals(50, zonePercent(zones, 90_000))
        assertEquals(100, zonePercent(zones, 30_000))
        assertEquals(null, parseZones("20-10=150"))
        assertEquals("Ep 2/3", caption("Ep {part}", "n", 2, 3, "", ""))
    }

    @Test
    fun readsFeeds() {
        val rss = """<rss><channel><link>https://site</link><item><link>https://site/page</link>
            <enclosure url="https://site/a.mkv?x=1&amp;y=2"/></item></channel></rss>"""
        assertEquals(listOf("https://site/a.mkv?x=1&y=2"), feedLinks(rss))
        assertEquals(listOf("https://a/1", "https://a/2"), feedLinks("https://a/1\nhttps://a/2 https://a/1"))
        assertEquals(listOf("https://a/x"), feedLinks("<urlset><url><loc>https://a/x</loc></url></urlset>"))
    }
}
