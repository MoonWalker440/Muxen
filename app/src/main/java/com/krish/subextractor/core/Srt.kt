package com.krish.subextractor.core

import java.util.Locale

/** [confidence] is how sure the text reader was, from 0 to 1. */
data class Cue(val startMs: Long, val endMs: Long, val text: String, val confidence: Float = 1f)

fun similarity(a: String, b: String): Double {
    val x = a.filterNot { it.isWhitespace() }
    val y = b.filterNot { it.isWhitespace() }
    if (x.isEmpty() || y.isEmpty()) return if (x == y) 1.0 else 0.0
    var previous = IntArray(y.length + 1) { it }
    var row = IntArray(y.length + 1)
    for (i in 1..x.length) {
        row[0] = i
        for (j in 1..y.length) {
            val cost = if (x[i - 1] == y[j - 1]) 0 else 1
            row[j] = minOf(row[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
        }
        previous = row.also { row = previous }
    }
    return 1.0 - previous[y.length].toDouble() / maxOf(x.length, y.length)
}

data class Cleaned(val cues: List<Cue>, val merged: Int, val dropped: Int)

/** Joins the pieces of one subtitle. Pieces shorter than half a second may differ more. */
private fun mergePieces(cues: List<Cue>): List<Cue> {
    val out = ArrayList<Cue>()
    var longest = 0L // duration of the piece whose text the last cue carries
    var previous = 0L // duration of the piece just before this one
    for (cue in cues) {
        val last = out.lastOrNull()
        val duration = cue.endMs - cue.startMs
        val needed = if (minOf(duration, previous) < 500) 0.6 else 0.8
        if (last != null && cue.startMs - last.endMs <= 250 && similarity(last.text, cue.text) >= needed) {
            val text = if (duration > longest) cue.text else last.text
            longest = maxOf(longest, duration)
            out[out.lastIndex] = Cue(last.startMs, cue.endMs, text, if (text == cue.text) cue.confidence else last.confidence)
        } else {
            out += cue
            longest = duration
        }
        previous = duration
    }
    return out
}

/** A line present in a large share of all subtitles is a watermark, not dialogue. */
private fun removeWatermarks(cues: List<Cue>): List<Cue> {
    if (cues.size < 20) return cues
    val counts = cues.flatMap { it.text.split('\n').distinct() }.groupingBy { it }.eachCount()
    val marks = counts.filterValues { it >= cues.size * 0.4 }.keys
    return cues.mapNotNull { cue ->
        val kept = cue.text.split('\n').filterNot { it in marks }
        if (kept.isEmpty()) null else cue.copy(text = kept.joinToString("\n"))
    }
}

fun cleanUp(pieces: List<Cue>, minDurationMs: Long = 200): Cleaned {
    val joined = mergePieces(pieces)
    // Count watermarks on whole subtitles: a long line split into many pieces is not one.
    val marked = removeWatermarks(joined)
    val again = if (marked == joined) joined else mergePieces(marked)
    val cues = again.filter { it.endMs - it.startMs >= minDurationMs }
    return Cleaned(cues, pieces.size - joined.size, joined.size - cues.size)
}

fun timestamp(ms: Long): String = String.format(
    Locale.ROOT, "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000,
)

fun toSrt(cues: List<Cue>): String = buildString {
    cues.forEachIndexed { i, c ->
        append(i + 1).append('\n')
        append(timestamp(c.startMs)).append(" --> ").append(timestamp(c.endMs)).append('\n')
        append(c.text).append("\n\n")
    }
}
