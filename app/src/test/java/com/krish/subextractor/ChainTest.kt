// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.core.CHAIN_STEPS
import com.krish.subextractor.core.ChainPool
import com.krish.subextractor.core.FileType
import com.krish.subextractor.core.LanDrop
import com.krish.subextractor.core.brokenStep
import com.krish.subextractor.core.polishTranslation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

class ChainTest {
    private fun step(id: String) = CHAIN_STEPS.first { it.tool == id }

    @Test fun stepsPassTheirFilesOn() {
        val pool = ChainPool(listOf(FileType.VIDEO to "movie.mkv"))
        assertNull(pool.inputs(step("clean")))
        assertEquals(mapOf("video" to listOf("movie.mkv")), pool.inputs(step("preset")))
        pool.add(listOf(FileType.SUBTITLE to "speech.srt"))
        assertEquals(mapOf("subtitle" to listOf("speech.srt")), pool.inputs(step("translatesub")))
        assertEquals(listOf("speech.srt"), pool.inputs(step("preset"))!!["extra"])
        assertEquals(listOf("speech.srt"), pool.inputs(step("upload"))!!["file"])
        pool.add(listOf(FileType.VIDEO to "muxed.mkv"))
        assertEquals(listOf("muxed.mkv"), pool.inputs(step("upload"))!!["file"])
    }

    @Test fun aStartingSubtitleIsNotAnExtra() {
        val pool = ChainPool(listOf(FileType.VIDEO to "a.mkv", FileType.SUBTITLE to "a.srt"))
        assertNull(pool.inputs(step("preset"))!!["extra"])
    }

    @Test fun aBrokenChainIsFoundBeforeItRuns() {
        assertEquals(0, brokenStep(FileType.VIDEO, listOf("transcribe", "translatesub", "preset", "upload")))
        assertEquals(2, brokenStep(FileType.VIDEO, listOf("trim", "clean")))
        assertEquals(1, brokenStep(FileType.SUBTITLE, listOf("encode")))
    }

    @Test fun theSecondPassKeepsFormatting() {
        val reply = "[TRANSLATE_0]{\\an8}Better[/TRANSLATE_0]\n[TRANSLATE_1]lost the tag[/TRANSLATE_1]"
        val out = polishTranslation(listOf("a", "b"), listOf("{\\an8}Good", "<i>Fine</i>"), "English", "", { reply })
        assertEquals(listOf("{\\an8}Better", "<i>Fine</i>"), out)
    }

    @Test fun theDropPageTakesFilesOnlyAtItsAddress() {
        val got = ArrayList<String>()
        LanDrop(file = { name, body, _ -> got.add("$name=${body.readBytes().decodeToString()}"); "ok" }, link = { got.add(it); "ok" }).use { drop ->
            fun post(path: String, body: String): Int {
                val c = URL("http://127.0.0.1:${drop.port}$path").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
                return c.responseCode.also { c.disconnect() }
            }
            assertEquals(404, post("/wrong/file?name=a.srt", "x"))
            assertEquals(200, post("/${drop.code}/file?name=..%2F..%2F.a+b.srt", "hello"))
            assertEquals(400, post("/${drop.code}/link", "file:///etc/passwd"))
            assertEquals(200, post("/${drop.code}/link", "https://example.com/v.mkv"))
        }
        assertEquals(listOf("a b.srt=hello", "https://example.com/v.mkv"), got)
        assertTrue(got.size == 2)
    }
}
