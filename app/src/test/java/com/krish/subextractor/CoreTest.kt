package com.krish.subextractor

import com.krish.subextractor.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreTest {
    /** A frame whose "text" is a striped block; the pattern id says which line it is. */
    private fun frame(line: Int): RgbImage {
        val f = RgbImage(320, 80)
        if (line > 0) for (y in 30 until 50) for (x in 60 until 260) {
            if ((x / (line * 3) + y / 5) % 2 == 0) f.pixels[y * 320 + x] = 0xFFFFFF
        }
        return f
    }

    private class FakeOcr : Ocr {
        var detections = 0
        override fun detect(frame: RgbImage): List<Box> {
            detections++
            return if (frame.pixels.any { it != 0 }) listOf(Box(60, 30, 260, 50, 0.9f)) else emptyList()
        }
        override fun recognize(line: RgbImage): Reading {
            var run = 0
            while (run < line.width && line.pixels[run] == line.pixels[0]) run++
            return Reading(if (run == 3) "你好世界" else "再见朋友", 0.95f)
        }
    }

    @Test fun trackerMakesOneCuePerLine() {
        val ocr = FakeOcr()
        val t = Tracker(ocr)
        listOf(0, 1, 1, 1, 2, 2, 0).forEachIndexed { i, id -> t.feed(i * 500L, frame(id)) }
        t.finish(3500)
        assertEquals(listOf(Cue(500, 2000, "你好世界"), Cue(2000, 3000, "再见朋友")), t.cues.map { it.copy(confidence = 1f) })
        assertEquals("unchanged frames must be skipped", 4, ocr.detections)
    }

    @Test fun detectorMapBecomesMergedLineBoxes() {
        val map = FloatArray(100 * 60)
        fun fill(l: Int, t: Int, r: Int, b: Int) { for (y in t until b) for (x in l until r) map[y * 100 + x] = 0.9f }
        fill(10, 10, 30, 18); fill(40, 10, 60, 18); fill(10, 40, 60, 48)
        val boxes = boxesFromMap(map, 100, 60)
        assertEquals(2, boxes.size)
        assertTrue(boxes[0].left < 10 && boxes[0].right > 60)
        assertTrue(boxes[0].top < boxes[1].top)
    }

    @Test fun dictionaryKeepsQuotedAndUnicodeSpaceEntries() {
        val yml = "PostProcess:\n  name: CTCLabelDecode\n  character_dict:\n  - '!'\n  - ''''\n  - \"\\u4F60\"\n  - \u3000\n  - 好\nOther: 1\n"
        assertEquals(listOf("!", "'", "你", "\u3000", "好"), parseDictionary(yml))
    }

    @Test fun ctcDropsRepeatsAndBlanks() {
        val dict = listOf("a", "b")
        val path = intArrayOf(1, 1, 0, 1, 3, 2)
        val probs = FloatArray(path.size * 4)
        path.forEachIndexed { t, c -> probs[t * 4 + c] = 1f }
        assertEquals("aa b", ctcDecode(probs, path.size, 4, dict).text)
    }

    @Test fun cleanUpMergesFlickerAndFormatsSrt() {
        val out = cleanUp(listOf(Cue(0, 1000, "今天天气很好"), Cue(1100, 1400, "今天天气很奸"), Cue(5000, 5050, "x"))).cues
        assertEquals(listOf(Cue(0, 1400, "今天天气很好")), out)
        assertEquals("1\n00:00:00,000 --> 00:00:01,400\n今天天气很好\n\n", toSrt(out))
        assertEquals("01:01:01,001", timestamp(3_661_001))
    }

    @Test fun cleanUpRemovesWatermark() {
        val cues = (0 until 30).map { Cue(it * 2000L, it * 2000L + 1000, "TV-LOGO\n台词$it$it$it$it") }
        assertTrue(cleanUp(cues).cues.none { "TV-LOGO" in it.text })
    }

    @Test fun longLineSplitIntoManyPiecesSurvives() {
        val split = (0 until 20).map { Cue(it * 100L, it * 100L + 100, "这是一句很长的台词") }
        val others = (0 until 20).map { Cue(10_000 + it * 2000L, 11_000 + it * 2000L, "台词$it$it$it$it") }
        val result = cleanUp(split + others)
        assertEquals(21, result.cues.size)
        assertEquals(Cue(0, 2000, "这是一句很长的台词"), result.cues.first())
        assertEquals(19, result.merged)
    }

    @Test fun shortFlickeringPiecesBecomeOneSubtitle() {
        val pieces = listOf(Cue(0, 130, "你好吗"), Cue(130, 260, "你好妈"), Cue(260, 390, "你好吗"))
        assertEquals(listOf(Cue(0, 390, "你好吗")), cleanUp(pieces).cues)
    }

    @Test fun autoReaderPicksTheModelThatFits() {
        var mainCalls = 0
        val reader = AutoReader({ mainCalls++; Reading("口口口", 0.65f) }, { Reading("안녕하세요", 0.95f) })
        repeat(12) { assertEquals("안녕하세요", reader.read(RgbImage(10, 10)).text) }
        assertEquals("locks after eight agreeing lines", 8, mainCalls)
        val chinese = AutoReader({ Reading("你好", 0.95f) }, { Reading("ll", 0.4f) })
        assertEquals("你好", chinese.read(RgbImage(10, 10)).text)
        assertEquals("Japanese", languageOf("これは本です"))
        assertEquals("Chinese", languageOf("今天天气很好"))
        assertEquals("Korean", languageOf("안녕하세요"))
    }

    private fun tag(n: Int, text: String) = "[TRANSLATE_$n]$text[/TRANSLATE_$n]"

    private fun echo(prompt: String, edit: (Int, String) -> String?): String =
        Regex("""^\[TRANSLATE_(\d+)](.*)\[/TRANSLATE_\d+]$""", RegexOption.MULTILINE)
            .findAll(prompt)
            .mapNotNull { m -> edit(m.groupValues[1].toInt(), m.groupValues[2])?.let { tag(m.groupValues[1].toInt(), it) } }
            .joinToString("\n")

    @Test
    fun replyIsReadByNumber() {
        assertEquals(listOf("a", "b"), com.krish.subextractor.core.parseReply(tag(1, "b") + tag(0, "a"), 2))
        // numbered from 1: rejected as a whole
        assertEquals(listOf(null, null), com.krish.subextractor.core.parseReply(tag(1, "a") + tag(2, "b"), 2))
        // a gap also discards the line before it
        assertEquals(listOf(null, null, "c"), com.krish.subextractor.core.parseReply(tag(0, "ab") + tag(2, "c"), 3))
    }

    @Test
    fun missingLinesAreAskedAgain() {
        val lines = (0 until 45).map { "line$it" }
        var calls = 0
        val out = com.krish.subextractor.core.translateWithContext(lines, "Chinese", "English", ask = { prompt ->
            calls++
            echo(prompt) { n, text -> if (calls == 1 && n == 3) null else "T-$text" }
        })
        assertEquals(lines.map { "T-$it" }, out.lines)
        assertEquals(0, out.failed)
    }

    @Test
    fun lineThatNeverComesBackKeepsOriginal() {
        val out = com.krish.subextractor.core.translateWithContext(listOf("a", "bad", "c"), "Korean", "Hindi", ask = { prompt ->
            echo(prompt) { _, text -> if (text == "bad") null else text.uppercase() }
        })
        assertEquals(listOf("A", "bad", "C"), out.lines)
        assertEquals(1, out.failed)
    }

    @Test
    fun badKeyStopsAtOnceAndBusyServerIsRetried() {
        var calls = 0
        try {
            com.krish.subextractor.core.translateWithContext(listOf("a"), "Chinese", "English", ask = {
                calls++
                throw com.krish.subextractor.core.TranslateError("Error 401")
            })
            throw AssertionError("expected an error")
        } catch (e: com.krish.subextractor.core.TranslateError) {
            assertEquals(1, calls)
        }
        calls = 0
        val out = com.krish.subextractor.core.translateWithContext(listOf("a"), "Chinese", "English", sleep = {}, ask = { prompt ->
            if (++calls < 3) throw com.krish.subextractor.core.TranslateError("Error 429", retry = true)
            echo(prompt) { _, _ -> "ok" }
        })
        assertEquals(listOf("ok"), out.lines)
    }

    /** A patterned background with a white line on it, over several frames. */
    @org.junit.Test
    fun eraserRestoresRememberedBackground() {
        val w = 160
        val h = 64
        fun background(i: Int) = (60 + (i % w) / 4 + (i / w) % 7 * 3).toByte()
        val eraser = com.krish.subextractor.core.Eraser(w, h)
        fun chroma() = com.krish.subextractor.core.Plane(w / 2, h / 2, ByteArray(w * h / 4) { 128.toByte() })
        val box = com.krish.subextractor.core.Box(40, 20, 120, 40)
        eraser.erase(com.krish.subextractor.core.Plane(w, h, ByteArray(w * h) { background(it) }), chroma(), chroma(), emptyList())
        val frame = ByteArray(w * h) { background(it) }
        for (y in 24 until 36) for (x in 44 until 116 step 6) for (dx in 0 until 3) frame[y * w + x + dx] = 235.toByte()
        val luma = com.krish.subextractor.core.Plane(w, h, frame)
        eraser.erase(luma, chroma(), chroma(), listOf(box))
        org.junit.Assert.assertArrayEquals(ByteArray(w * h) { background(it) }, luma.data)
    }

    @org.junit.Test
    fun holesAreFilledFromSurroundings() {
        val w = 32
        val h = 32
        val plane = com.krish.subextractor.core.Plane(w, h, ByteArray(w * h) { 90 })
        val mask = BooleanArray(w * h)
        for (y in 8 until 24) for (x in 8 until 24) {
            mask[y * w + x] = true
            plane.data[y * w + x] = 255.toByte()
        }
        com.krish.subextractor.core.fillHoles(plane, mask)
        org.junit.Assert.assertTrue(plane.data.all { it.toInt() == 90 })
    }

    @org.junit.Test
    fun srtKeepsNumbersAndTimes() {
        val doc = com.krish.subextractor.core.parseSubtitle(
            "1\r\n00:00:01,000 --> 00:00:02,000\r\n<i>hello\r\nthere</i>\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\nbye\r\n", "srt",
        )
        org.junit.Assert.assertEquals(listOf("hello\nthere", "bye"), doc.texts)
        org.junit.Assert.assertEquals(
            "1\n00:00:01,000 --> 00:00:02,000\n<i>A</i>\n\n2\n00:00:03,000 --> 00:00:04,000\nB\n", doc.render(listOf("A", "B")),
        )
    }

    @org.junit.Test
    fun assKeepsStylesAndCommas() {
        val head = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
        val line = "Dialogue: 0,0:00:01.00,0:00:02.00,Default,,0,0,0,,"
        val doc = com.krish.subextractor.core.parseSubtitle(head + line + "{\\an8}one, two\\Nthree", "ass")
        org.junit.Assert.assertEquals(listOf("one, two\nthree"), doc.texts)
        org.junit.Assert.assertEquals(head + line + "{\\an8}x\\Ny", doc.render(listOf("x\ny")))
    }

    @org.junit.Test
    fun oldEncodingsAreRecognised() {
        val samples = mapOf(
            "GB18030" to "我们知道他是一个好人，你说的那个地方在这里吗",
            "Big5" to "我們知道他是一個好人，你說的那個地方在這裡嗎",
            "Shift_JIS" to "それはとてもいいことですね、わたしもそうおもっています",
            "EUC-KR" to "우리는 그가 좋은 사람이라는 것을 알고 있어요",
        )
        samples.forEach { (name, text) ->
            val bytes = text.toByteArray(java.nio.charset.Charset.forName(name))
            org.junit.Assert.assertEquals(name, text, com.krish.subextractor.core.decodeSubtitle(bytes))
        }
    }

    @org.junit.Test
    fun groupsFallBackToSingleLines() {
        val good = com.krish.subextractor.core.translateInGroups(listOf("a", "b\nc"), { it.uppercase() })
        org.junit.Assert.assertEquals(listOf("A", "B C"), good)
        val merged = com.krish.subextractor.core.translateInGroups(listOf("a", "b"), { it.replace("\n", " ").uppercase() })
        org.junit.Assert.assertEquals(listOf("A", "B"), merged)
    }

    @org.junit.Test
    fun hiddenLeadInIsSkipped() {
        org.junit.Assert.assertEquals(0L, com.krish.subextractor.core.showFromUs(-7_424_000, 7_502_000))
        org.junit.Assert.assertEquals(7_502_000L, com.krish.subextractor.core.showFromUs(83_000, 7_502_000))
        val file = java.io.File.createTempFile("plain", ".bin").apply { writeText("not a video"); deleteOnExit() }
        java.io.FileInputStream(file).use { org.junit.Assert.assertEquals(0L, com.krish.subextractor.core.leadInUs(it.channel)) }
    }

    @Test
    fun readsJsonAndFileNames() {
        val map = com.krish.subextractor.core.parseJson("""{"a":[1,2.5,"x\n\u0041"],"b":{"c":true,"d":null}}""") as Map<*, *>
        org.junit.Assert.assertEquals(listOf(1L, 2.5, "x\nA"), map["a"])
        org.junit.Assert.assertEquals(true, (map["b"] as Map<*, *>)["c"])
        val name = { d: String?, u: String -> com.krish.subextractor.core.fileNameFrom(d, u) }
        org.junit.Assert.assertEquals("my film.mkv", name("attachment; filename=\"my film.mkv\"", "http://h/x"))
        org.junit.Assert.assertEquals("é.mp4", name("attachment; filename*=UTF-8''%C3%A9.mp4", "http://h/x"))
        org.junit.Assert.assertEquals("a b.mkv", name(null, "https://h/d/a%20b.mkv?token=1"))
        org.junit.Assert.assertEquals("download", name(null, "https://host.com"))
    }

    @Test
    fun listsZipWithoutReadingTheData() {
        val bytes = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("dir/a.txt"))
            zip.write("hello".repeat(100).toByteArray())
        }
        val data = bytes.toByteArray()
        val reader = com.krish.subextractor.core.RangeReader { at, n ->
            data.copyOfRange(at.toInt(), minOf(data.size, at.toInt() + n))
        }
        val entry = com.krish.subextractor.core.listArchive(reader, data.size.toLong(), "zip").single()
        org.junit.Assert.assertEquals("dir/a.txt", entry.name)
        org.junit.Assert.assertEquals(500L, entry.size)
        org.junit.Assert.assertTrue(entry.deflated)
    }

    @Test
    fun matchesEpisodesWithSubtitles() {
        val videos = listOf("Show S01E01 1080p.mkv", "Show S01E02 1080p.mkv", "[Grp] Title - 03 [720p][ABCD1234].mkv")
        val subs = listOf("show.s01e02.en.srt", "show.s01e01.srt", "Title 03.ass", "Other 09.srt")
        org.junit.Assert.assertEquals(
            listOf(listOf(1), listOf(0), listOf(2)),
            com.krish.subextractor.core.matchSubtitles(videos, subs),
        )
        org.junit.Assert.assertEquals("en", com.krish.subextractor.core.languageTag(subs[0]))
    }

    @Test
    fun readsAndShiftsCues() {
        val cues = com.krish.subextractor.core.parseCues("1\r\n00:00:01,500 --> 00:00:02,000\r\nhi\r\nthere\r\n\r\n2\r\n00:03.000 --> 00:04.000\r\nbye\r\n")
        org.junit.Assert.assertEquals(listOf("hi\nthere", "bye"), cues.map { it.text })
        org.junit.Assert.assertEquals(3000L, cues[1].startMs)
        org.junit.Assert.assertEquals(0L, com.krish.subextractor.core.shiftCues(cues, -2000)[0].startMs)
        val ass = com.krish.subextractor.core.assCues("Dialogue: 0,0:00:01.50,0:00:02.00,Default,,0,0,0,,{\\i1}a, b\\Nc")
        org.junit.Assert.assertEquals("a, b\nc", ass.single().text)
    }
}
