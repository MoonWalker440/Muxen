package com.krish.subextractor

import com.krish.subextractor.core.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class StudioTest {
    @Test fun chaptersAndArgs() {
        assertEquals("CHAPTER01=00:00:00.000\nCHAPTER01NAME=Chapter 1\n", simpleChapters(listOf(0)))
        assertEquals(listOf("--title", "My Film", "--x", ""), splitArgs("--title \"My Film\"  --x ''"))
    }

    @Test fun playlist() {
        fun be(v: Long, n: Int) = (n - 1 downTo 0).map { ((v shr (it * 8)) and 255).toByte() }
        fun item(clip: String, from: Long, to: Long): List<Byte> {
            val body = (clip + "M2TS").toByteArray().toList() + listOf<Byte>(0, 0, 0) + be(from, 4) + be(to, 4)
            return be(body.size.toLong(), 2) + body
        }
        val items = item("00001", 45000, 45000 * 11) + item("00002", 90000, 90000 + 45000 * 5)
        val header = "MPLS0200".toByteArray().toList() + be(40, 4)
        val list = be((items.size + 6).toLong(), 4) + be(0, 2) + be(2, 2) + be(0, 2) + items
        val markAt = 40 + list.size
        val mark = listOf<Byte>(0, 1) + be(1, 2) + be(90000 + 45000, 4) + be(0, 6)
        val data = header + be(markAt.toLong(), 4) + List(24) { 0.toByte() } + list + be(20, 4) + be(1, 2) + mark
        val playlist = parseMpls(data.toByteArray())
        assertEquals(listOf("00001.m2ts", "00002.m2ts"), playlist.clips)
        assertEquals(listOf(11_000L), playlist.chapters)
    }

    @Test fun editing() {
        val cues = listOf(Cue(0, 2000, "hello big world"), Cue(2000, 3000, "bye"))
        val split = splitCue(cues, 0)
        assertEquals(3, split.size)
        assertEquals("hello big world", split[0].text + " " + split[1].text)
        assertEquals("hello big world\nbye", mergeCues(cues, 0).single().text)
        assertEquals("bye", swapText(cues, 0, 1)[0].text)
        assertTrue(cueWarnings(Cue(0, 500, "a".repeat(60)), null).size >= 2)
        assertEquals(listOf(Cue(1000, 4000, "hello big world"), Cue(4000, 5500, "bye")), twoPoint(cues, 0, 1000, 2000, 4000))
        assertEquals(2100L, snapToScenes(cues, listOf(2100L))[0].endMs)
    }

    @Test fun styles() {
        val ass = "[V4+ Styles]\nFormat: Name, Fontname, Fontsize\nStyle: Default,Arial,20\n[Events]\n" +
            "Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,ab cd"
        val style = assStyles(ass).single()
        assertEquals("20", style.fields["Fontsize"])
        style.fields["Fontsize"] = "44"
        assertTrue("Style: Default,Arial,44" in replaceAssStyle(ass, "Default", style.fields))
        assertTrue(assEffect(ass, null, "\\an8", true).endsWith(",{\\an8}{\\k120}ab {\\k80}cd"))
    }

    @Test fun pictures() {
        val a = IntArray(64 * 64) { (it * 7) % 251 }
        assertEquals(1.0, ssim(a, a, 64, 64), 1e-9)
        assertTrue(ssim(a, IntArray(a.size) { 255 - a[it] }, 64, 64) < 0.5)
        val framed = IntArray(10 * 10) { if (it / 10 < 2 || it / 10 > 7) 0 else 0xFFFFFF }
        assertArrayEquals(intArrayOf(0, 2, 0, 2), blackBars(framed, 10, 10))
    }

    @Test fun loudnessOfATone() {
        // A full-scale 997 Hz sine in one channel reads -3.01 LUFS.
        val meter = LoudnessMeter(1, 48000)
        meter.add(ShortArray(48000 * 3) { (32767 * kotlin.math.sin(2 * Math.PI * 997 * it / 48000)).toInt().toShort() })
        assertEquals(-3.01, meter.integrated()!!, 0.1)
        assertEquals(0.891, loudnessGain(-30.0, 1.0, -14.0), 1e-9)
    }

    @Test fun flacKeepsEverySample() {
        val random = Random(3)
        val pcm = ShortArray(6 * 10000) {
            if (it % 6 == 3) 0 else (8000 * kotlin.math.sin(it / 50.0) + random.nextInt(2000) - 1000).toInt().toShort()
        }
        pcm[0] = -32768
        pcm[6] = 32767
        val file = java.io.File.createTempFile("tone", ".flac")
        file.outputStream().use { val w = FlacWriter(it, 48000, 6); w.write(pcm); w.finish() }
        System.getProperty("flacOut")?.let { file.copyTo(java.io.File(it), true) }
        assertTrue(file.length() < pcm.size * 2)
        System.getProperty("pcmOut")?.let { out ->
            val b = java.nio.ByteBuffer.allocate(pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            pcm.forEach { b.putShort(it) }
            java.io.File(out).writeBytes(b.array())
        }
    }
}
