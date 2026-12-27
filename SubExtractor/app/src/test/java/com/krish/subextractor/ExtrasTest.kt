package com.krish.subextractor

import com.krish.subextractor.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class ExtrasTest {
    @Test fun cleanRemovesAdsAndSounds() {
        val cues = listOf(Cue(0, 1, "Visit www.ads.com"), Cue(1, 2, "[door slams]"), Cue(2, 3, "JOHN: Hello there"))
        val out = cleanSubtitles(cues, CleanRules("there", "you", removeAds = true, removeHearing = true))
        assertEquals(listOf("Hello you"), out.map { it.text })
    }

    @Test fun retimeSrtAndAss() {
        assertEquals("00:00:11,500 --> 00:00:21,500", retime("00:00:10,000 --> 00:00:20,000", "srt", 1.0, 1500))
        assertEquals(
            "Dialogue: 0,0:00:02.00,0:00:04.00,Default,,0,0,0,,At 0:00:01.00",
            retime("Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,At 0:00:01.00", "ass", 2.0),
        )
    }

    @Test fun dualAndGlossary() {
        val out = dualCues(listOf(Cue(0, 1000, "a")), listOf(Cue(100, 900, "b"), Cue(2000, 3000, "c")))
        assertEquals(listOf("a\nb", "c"), out.map { it.text })
        assertEquals("Naruto Uzumaki!", applyGlossary("ナルト!", parseGlossary("ナルト=Naruto Uzumaki")))
    }

    @Test fun templateAndWarnings() {
        assertEquals("Some Show - S01E02 [1080p].mkv", templateName("{show} - S{s}E{e} [{res}]", "[Grp] Some.Show.S01E02.1080p.mkv"))
        assertEquals("Frieren - S01E07.mkv", templateName("{show} - S{s}E{e} [{res}]", "[Grp] Frieren - 07.mkv"))
        val w = muxWarnings(listOf(CheckTrack("video", "AVC", null, true), CheckTrack("audio", "AAC", "und", true), CheckTrack("audio", "AAC", "eng", true)), 0)
        assertEquals(2, w.size)
    }

    @Test fun fonts() {
        val ass = "[V4+ Styles]\nFormat: Name, Fontname, Fontsize\nStyle: Default,@Gandhi Sans,20\n[Events]\nDialogue: {\\fnComic Neue\\b1}hi"
        assertEquals(setOf("Gandhi Sans", "Comic Neue"), assFonts(ass))
        val system = java.io.File("/usr/share/fonts").walk().firstOrNull { it.name == "DejaVuSans.ttf" }
        if (system != null) assertTrue("DejaVu Sans" in fontNames(system.readBytes()))
    }

    @Test fun pictureSubtitles() {
        fun segment(ms: Long, type: Int, body: List<Int>): List<Int> {
            val pts = ms * 90
            return listOf('P'.code, 'G'.code) + (3 downTo 0).map { ((pts shr (it * 8)) and 255).toInt() } +
                listOf(0, 0, 0, 0, type, body.size shr 8, body.size and 255) + body
        }
        fun show(ms: Long, objects: Int) = segment(ms, 0x16, listOf(7, 128, 4, 56, 16, 0, 1, 128, 0, 0, objects) +
            if (objects > 0) listOf(0, 0, 0, 0, 0, 0, 0, 0) else emptyList())
        // A 3x2 picture: colour 1 three times, then one line of colour 1, 0, 1.
        val rle = listOf(0, 0x83, 1, 0, 0, 1, 0, 1, 1, 0, 0)
        val data = show(1000, 1) + segment(1000, 0x14, listOf(0, 0, 1, 200, 128, 128, 255)) +
            segment(1000, 0x15, listOf(0, 0, 0, 0xC0, 0, 0, rle.size + 4, 0, 3, 0, 2) + rle) +
            segment(1000, 0x80, emptyList()) + show(2500, 0) + segment(2500, 0x80, emptyList())
        val images = parsePgs(data.map { it.toByte() }.toByteArray())
        assertEquals(1, images.size)
        assertEquals(1000L, images[0].startMs)
        assertEquals(2500L, images[0].endMs)
        assertEquals(listOf(200, 200, 200, 200, 0, 200), images[0].gray.map { it.toInt() and 255 })
    }

    @Test fun matching() {
        val random = Random(1)
        val sound = FloatArray(30000)
        var i = 0
        val cues = ArrayList<Cue>()
        while (i < sound.size - 1000) {
            i += 100 + random.nextInt(500)
            val length = 80 + random.nextInt(250)
            for (j in i until minOf(sound.size, i + length)) sound[j] = 0.3f + random.nextFloat() * 0.3f
            cues.add(Cue(i * 10L - 2300, (i + length) * 10L - 2300, "x"))
            i += length
        }
        assertEquals(2300L, subtitleOffset(sound, cues.filter { it.startMs >= 0 }).offsetMs)
        val later = FloatArray(sound.size) { if (it >= 150) sound[it - 150] * 0.5f else 0f }
        assertEquals(1500L, audioOffset(sound, later).offsetMs)
    }

    @Test fun uploadsMultipart() {
        val server = java.net.ServerSocket(0)
        var received = ""
        val thread = kotlin.concurrent.thread {
            server.accept().use { socket ->
                val input = socket.getInputStream()
                val bytes = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (!bytes.toString("ISO-8859-1").endsWith("0\r\n\r\n")) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    bytes.write(buffer, 0, n)
                }
                received = bytes.toString("ISO-8859-1")
                socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 11\r\nConnection: close\r\n\r\n{\"ok\":true}".toByteArray())
            }
        }
        val file = java.io.File.createTempFile("upload", ".bin").apply { writeText("payload") }
        val method = Class.forName("com.krish.subextractor.core.ExtrasKt").declaredMethods.first { it.name == "multipart" }
        method.isAccessible = true
        val cancelled: () -> Boolean = { false }
        val progress: (Long) -> Unit = {}
        method.invoke(null, "http://127.0.0.1:${server.localPort}/x", "document", file, "a.bin", mapOf("chat_id" to "@c"), cancelled, progress)
        thread.join()
        assertTrue(received.contains("filename=\"a.bin\""))
        assertTrue(received.contains("payload"))
        assertTrue(received.contains("name=\"chat_id\""))
    }
}
