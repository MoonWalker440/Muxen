package com.krish.subextractor

import com.krish.subextractor.core.FrameClock
import com.krish.subextractor.core.LinkFile
import com.krish.subextractor.core.frameRate
import com.krish.subextractor.core.fetchParts
import com.krish.subextractor.core.planParts
import com.krish.subextractor.core.trackExtension
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicLong

class PartsTest {
    @Test fun extensionsFromShortNamesAndIds() {
        for ((codec, ext) in listOf("AAC" to "aac", "A_AAC" to "aac", "E-AC-3" to "eac3", "AC-3" to "ac3", "A_EAC3" to "eac3", "Opus" to "opus", "MP3" to "mp3", "TrueHD Atmos" to "thd", "DTS-HD Master Audio" to "dts")) {
            assertEquals(codec, ext, trackExtension("audio", codec))
        }
        assertEquals("srt", trackExtension("subtitles", "SubRip/SRT"))
        assertEquals("ass", trackExtension("subtitles", "SubStationAlpha"))
        assertEquals("sup", trackExtension("subtitles", "HDMV PGS"))
        assertEquals("h265", trackExtension("video", "HEVC/H.265/MPEG-H"))
    }

    @Test fun planKeepsBigGapsAndCapsRequests() {
        assertEquals(listOf(0L..99L, 200_000L..200_099L), planParts(listOf(0L..99L, 200_000L..200_099L)))
        val many = (0 until 100).map { (it * 1_000_000L)..(it * 1_000_000L + 10) }
        assertTrue(planParts(many, maxRequests = 10, piece = Long.MAX_VALUE / 2).size <= 10)
        assertEquals(3, planParts(listOf(0L..2_499L), piece = 1_000L).size)
    }

    @Test fun fetchesOnlyThePartsAndContinues() {
        val data = ByteArray(3_000_000) { (it * 31 % 251 + 1).toByte() }
        val sent = AtomicLong()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/f") { exchange ->
            val (from, to) = exchange.requestHeaders.getFirst("Range").removePrefix("bytes=").split("-").map { it.toInt() }
            exchange.sendResponseHeaders(206, (to - from + 1).toLong())
            exchange.responseBody.use { it.write(data, from, to - from + 1) }
            sent.addAndGet((to - from + 1).toLong())
        }
        server.start()
        val target = File.createTempFile("parts", ".bin").apply { delete() }
        val record = File.createTempFile("parts", ".done").apply { delete() }
        try {
            val file = LinkFile("http://127.0.0.1:${server.address.port}/f", "f", data.size.toLong())
            val parts = planParts(listOf(0L..99_999L, 1_000_000L..1_099_999L, 2_900_000L..2_999_999L), piece = 40_000L)
            assertTrue(fetchParts(file, parts, target, record, { false }) {})
            val got = target.readBytes()
            assertArrayEquals(data.copyOfRange(1_000_000, 1_100_000), got.copyOfRange(1_000_000, 1_100_000))
            assertEquals(0, got[500_000].toInt())
            assertEquals(300_000L, sent.get())
            assertTrue(fetchParts(file, parts, target, record, { false }) {})
            assertEquals(300_000L, sent.get())
        } finally {
            server.stop(0)
            target.delete()
            record.delete()
        }
    }

    @Test fun frameClockDropsAndRepeats() {
        assertEquals(24_000 to 1001, frameRate("23.976 film, anime"))
        assertEquals(null, frameRate("Same as source"))
        fun count(source: Int, num: Int, den: Int): Int {
            val clock = FrameClock(num, den, 1_000_000L / source)
            return (0 until source * 10).sumOf { clock.take(it * 1_000_000L / source).size }
        }
        assertEquals(240, count(60, 24, 1))
        assertTrue(count(24, 60, 1) in 599..600)
        assertEquals(240, count(30, 24_000, 1001))
    }
}
