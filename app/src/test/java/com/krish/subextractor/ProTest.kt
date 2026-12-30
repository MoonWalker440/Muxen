package com.krish.subextractor

import com.krish.subextractor.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.sin
import kotlin.random.Random

class ProTest {
    @Test fun clocksAndEditions() {
        assertEquals(90_500L, parseClock("00:01:30.500"))
        val editions = parseEditions("Full: 00:00-01:00 A; @1 00:00-00:30 Ending")
        assertEquals(2, editions[0].parts.size)
        assertTrue(editionXml(editions, true, listOf("ab".repeat(16))).contains("ChapterSegmentUID"))
    }

    @Test fun compatibilityNotes() {
        val facts = MediaFacts("mkv", codecKey("AVC/H.264/MPEG-4p10"), 1920, 1080, 24.0, true, false, listOf("dts"), listOf("ass"))
        assertEquals(2, compatibility(facts, DEVICES[0]).size)
    }

    @Test fun findsSharedIntro() {
        val random = Random(1)
        fun noise(n: Int) = FloatArray(n) { 0.05f + random.nextFloat() * 0.4f }
        fun held(n: Int) = noise(n / 10).let { v -> FloatArray(n) { v[it / 10] } }
        val intro = held(3000)
        val found = sharedSegment(held(1000) + intro + held(2000), held(500) + intro + held(2500))!!
        assertTrue(kotlin.math.abs(found.first.startMs - 10_000) < 1500)
        assertTrue(kotlin.math.abs(found.second.startMs - 5_000) < 1500)
    }

    @Test fun silenceAndParts() {
        val sound = FloatArray(1000) { if (it in 200..599) 0f else 0.3f }
        val quiet = silences(sound, -40.0, 1000)
        assertEquals(1, quiet.size)
        val kept = keptParts(quiet, 10_000)
        assertEquals("parts:00:00:00.000-00:00:02.000,+00:00:06.000-00:00:10.000", splitParts(kept))
    }

    @Test fun ttmlRoundTrip() {
        val cues = listOf(Cue(1000, 2500, "A & B\nsecond"))
        assertEquals(cues, ttmlCues(toTtml(cues)))
    }

    @Test fun reportsMissingEpisode() {
        fun file(n: Int, h: Int) = EpisodeFile("Show - S01E0$n.mkv", h, "hevc", listOf("jpn"), listOf("eng"))
        val report = seasonReport(listOf(file(1, 1080), file(2, 1080), file(4, 720)))
        assertTrue(report.contains("Missing: 3") && report.contains("720p"))
    }

    @Test fun writesGif() {
        val out = ByteArrayOutputStream()
        val random = Random(2)
        val gif = GifWriter(out, 120, 90, 10)
        repeat(3) { gif.frame(IntArray(120 * 90) { random.nextInt(0xFFFFFF) }) }
        gif.finish()
        File("/tmp/test.gif").writeBytes(out.toByteArray())
    }

    @Test fun stretchKeepsLength() {
        val pcm = ShortArray(48000 * 4) { (sin(it * 0.05) * 8000).toInt().toShort() }
        val stretch = TimeStretch(1, 48000, 1.25)
        var total = 0
        pcm.toList().chunked(4096).forEach { total += stretch.process(it.toShortArray()).size }
        assertEquals(48000 * 4 / 1.25, total.toDouble(), 6000.0)
    }

    @Test fun spectrumCutoff() {
        val tone = FloatArray(1024) { sin(2 * Math.PI * 100 * it / 1024).toFloat() }
        val s = spectrum(tone)
        assertEquals(100, s.indices.maxBy { s[it] })
    }

    @Test fun readsVobSub() {
        // A 4x2 picture: each line is one run of colour 1 to the end.
        val body = byteArrayOf(0x00, 0x01, 0x00, 0x01)
        val control = byteArrayOf(0, 0, 0, 8, 0x03, 0, 0x10, 0x04, 0, 0xF0.toByte(), 0x05, 0, 0, 3, 0, 0, 1, 0x06, 0, 4, 0, 6, 0x01, 0xFF.toByte())
        val size = 4 + body.size + control.size
        val spu = byteArrayOf(0, size.toByte(), 0, 8) + body + control.also { it[3] = 8 }
        val pes = byteArrayOf(0, 0, 1, 0xBD.toByte(), 0, (spu.size + 4).toByte(), 0x80.toByte(), 0, 0, 0x20) + spu
        val images = parseVobSub("palette: 000000, ffffff\ntimestamp: 00:00:01:000, filepos: 000000000", pes)
        assertEquals(1, images.size)
        assertEquals(255, images[0].gray[0].toInt() and 255)
    }

    @Test fun subsetsFont() {
        val font = File("/usr/share/fonts/truetype").walkTopDown().firstOrNull { it.name.startsWith("DejaVuSans.") } ?: return
        val small = subsetFont(font.readBytes(), "Héllo")!!
        assertTrue(small.size < font.length())
        File("/tmp/subset.ttf").writeBytes(small)
    }

    @Test fun readsDavList() {
        val body = "<d:multistatus><d:response><d:href>/dav/</d:href></d:response><d:response><d:href>/dav/My%20Show/</d:href><d:resourcetype><d:collection/></d:resourcetype></d:response></d:multistatus>"
        val list = parseDav(body, "/dav/")
        assertEquals("My Show", list.single().name)
        assertTrue(list.single().folder)
    }
}
