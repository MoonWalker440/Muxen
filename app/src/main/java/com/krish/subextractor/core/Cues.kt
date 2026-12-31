// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor.core

private val TIMING = Regex("""^\s*(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3}).*""")

private fun time(h: String, m: String, s: String, ms: String) =
    (h.toLongOrNull() ?: 0L) * 3_600_000 + m.toLong() * 60_000 + s.toLong() * 1000 + ms.padEnd(3, '0').toLong()

/** Reads the cues of an .srt or .vtt file for editing. */
fun parseCues(content: String): List<Cue> {
    val lines = content.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val cues = ArrayList<Cue>()
    var i = 0
    while (i < lines.size) {
        val match = TIMING.matchEntire(lines[i++]) ?: continue
        val g = match.groupValues
        val text = ArrayList<String>()
        while (i < lines.size && lines[i].isNotBlank() && !TIMING.matches(lines[i])) text.add(lines[i++])
        cues.add(Cue(time(g[1], g[2], g[3], g[4]), time(g[5], g[6], g[7], g[8]), text.joinToString("\n")))
    }
    return cues
}

fun shiftCues(cues: List<Cue>, byMs: Long): List<Cue> =
    cues.map { it.copy(startMs = (it.startMs + byMs).coerceAtLeast(0), endMs = (it.endMs + byMs).coerceAtLeast(0)) }

/** Reads the spoken lines of an .ass or .ssa file with their times. */
fun assCues(content: String): List<Cue> {
    val tags = Regex("""\{[^}]*\}""")
    fun time(text: String): Long? {
        val m = Regex("""(\d+):(\d{2}):(\d{2})\.(\d{1,3})""").matchEntire(text.trim()) ?: return null
        val (h, min, s, part) = m.destructured
        return h.toLong() * 3_600_000 + min.toLong() * 60_000 + s.toLong() * 1000 + part.padEnd(3, '0').toLong()
    }
    return content.lineSequence().filter { it.startsWith("Dialogue:") }.mapNotNull { line ->
        val fields = line.substringAfter(':').split(',', limit = 10)
        if (fields.size < 10 || Regex("""\\p[1-9]""").containsMatchIn(fields[9])) return@mapNotNull null
        val start = time(fields[1]) ?: return@mapNotNull null
        val end = time(fields[2]) ?: return@mapNotNull null
        val text = fields[9].replace(tags, "").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ").trim()
        if (text.isEmpty()) null else Cue(start, end, text)
    }.sortedBy { it.startMs }.toList()
}
