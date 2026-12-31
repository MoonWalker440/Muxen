package com.krish.subextractor.core

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/*
 * Reads .srt, .vtt, .ass and .ssa files so that only the spoken text is translated.
 * Numbers, timings, styles and positions are written back exactly as they were.
 */

/** [texts] are the lines to translate; [render] rebuilds the file around their translations. */
class SubtitleDoc(val texts: List<String>, val render: (List<String>) -> String)

private val TIME = Regex("""^\s*(\d+:)?\d{1,2}:\d{2}[,.]\d{1,3}\s*-->.*""")
private val HTML = Regex("""</?[a-zA-Z][^>]*>""")
private val OVERRIDE = Regex("""\{[^}]*\}""")
private val LEADING = Regex("""^(\{[^}]*\})+""")
private val DRAWING = Regex("""\\p[1-9]""")

fun parseSubtitle(content: String, extension: String): SubtitleDoc {
    val lines = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
    return if (extension.lowercase() in listOf("ass", "ssa")) parseAss(lines) else parseSrt(lines)
}

private fun parseSrt(lines: List<String>): SubtitleDoc {
    class Slot(val from: Int, val to: Int, val italic: Boolean)
    val slots = ArrayList<Slot>()
    val texts = ArrayList<String>()
    var i = 0
    while (i < lines.size) {
        if (!TIME.matches(lines[i])) {
            i++
            continue
        }
        var end = i + 1
        while (end < lines.size && lines[end].isNotBlank() && !TIME.matches(lines[end])) end++
        val raw = lines.subList(i + 1, end).joinToString("\n")
        val text = raw.replace(HTML, "").replace(OVERRIDE, "").trim()
        if (text.isNotEmpty()) {
            slots += Slot(i + 1, end, raw.startsWith("<i>") && raw.endsWith("</i>"))
            texts += text
        }
        i = end
    }
    return SubtitleDoc(texts) { translated ->
        val out = StringBuilder()
        var next = 0
        slots.forEachIndexed { n, slot ->
            while (next < slot.from) out.append(lines[next++]).append('\n')
            // A blank line would end the cue early.
            val text = translated[n].split('\n').filter { it.isNotBlank() }.joinToString("\n")
            out.append(if (slot.italic) "<i>$text</i>" else text).append('\n')
            next = slot.to
        }
        while (next < lines.size) out.append(lines[next++]).append('\n')
        out.toString().trimEnd('\n') + "\n"
    }
}

private fun parseAss(lines: List<String>): SubtitleDoc {
    class Slot(val line: Int, val head: String)
    val slots = ArrayList<Slot>()
    val texts = ArrayList<String>()
    var fields = 10
    var events = false
    lines.forEachIndexed { index, line ->
        if (line.startsWith("[")) events = line.trim().equals("[Events]", true)
        if (events && line.startsWith("Format:")) fields = line.count { it == ',' } + 1
        if (!line.startsWith("Dialogue:")) return@forEachIndexed
        // The text is the last field and may contain commas itself.
        var at = -1
        for (n in 1 until fields) {
            at = line.indexOf(',', at + 1)
            if (at < 0) return@forEachIndexed
        }
        val raw = line.substring(at + 1)
        if (DRAWING.containsMatchIn(raw)) return@forEachIndexed
        val leading = LEADING.find(raw)?.value.orEmpty()
        val text = raw.substring(leading.length).replace(OVERRIDE, "")
            .replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ").trim()
        if (text.isNotEmpty()) {
            slots += Slot(index, line.substring(0, at + 1) + leading)
            texts += text
        }
    }
    return SubtitleDoc(texts) { translated ->
        val out = lines.toMutableList()
        slots.forEachIndexed { n, slot -> out[slot.line] = slot.head + translated[n].trim().replace("\n", "\\N") }
        out.joinToString("\n")
    }
}

/** Very frequent characters of each language, used to recognise old non-UTF-8 files. */
private val COMMON = listOf(
    "GB18030" to "的一是不了我你在他有这个们来到说就那要么吗",
    "Big5" to "的一是不了我你在他有這個們來到說就那要麼嗎",
    "windows-31j" to "のにはてをたしがでいなるとまっかもすよね",
    "x-windows-949" to "이다는에하고지가한을리그기서나아도어은요",
    "windows-1251" to "оеаинтсрвлкмдпуя",
)

private fun strict(bytes: ByteArray, charset: Charset): String? = runCatching {
    charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
}.getOrNull()

fun decodeSubtitle(bytes: ByteArray): String {
    if (bytes.size >= 2) {
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        if (a == 0xFF && b == 0xFE || a == 0xFE && b == 0xFF) return String(bytes, Charsets.UTF_16)
    }
    strict(bytes, Charsets.UTF_8)?.let { return it }
    var best: String? = null
    var bestShare = 0.08
    for ((name, common) in COMMON) {
        val charset = runCatching { Charset.forName(name) }.getOrNull()
            ?: runCatching { Charset.forName(if (name == "x-windows-949") "EUC-KR" else "Shift_JIS") }.getOrNull()
            ?: continue
        // Not strict: one damaged byte must not rule out the right language.
        val text = String(bytes, charset)
        val letters = text.count { it.code > 127 }
        if (letters == 0) continue
        val damaged = text.count { it == '\uFFFD' }
        val share = (text.count { it in common } - 4 * damaged).toDouble() / letters
        if (share > bestShare) {
            best = text
            bestShare = share
        }
    }
    return best ?: String(bytes, runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1))
}
