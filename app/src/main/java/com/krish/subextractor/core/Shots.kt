// SPDX-License-Identifier: GPL-2.0-or-later
// Where to take screenshots, and which subtitle track was meant.
package com.krish.subextractor.core

/** Times spread evenly through the video, keeping away from the very start and end. */
fun shotTargets(durationMs: Long, count: Int): List<Long> =
    if (durationMs <= 0) listOf(0L) else (1..count).map { durationMs * it / (count + 1) }

/** [wanted] is a track number from 1, or a language code; blank means the first. Null if none fits. */
fun subtitleChoice(wanted: String, languages: List<List<String>>): Int? {
    val text = wanted.trim().lowercase()
    if (text.isEmpty()) return 0.takeIf { languages.isNotEmpty() }
    text.toIntOrNull()?.let { return (it - 1).takeIf { i -> i in languages.indices } }
    return languages.indexOfFirst { codes -> codes.any { it.lowercase() == text || it.lowercase().startsWith("$text-") } }
        .takeIf { it >= 0 }
}

/** The largest size with the source's shape inside a box, turned upright for tall video. */
fun upscaleSize(width: Int, height: Int, boxHeight: Int): Pair<Int, Int> {
    val long = boxHeight * 16 / 9
    val scale = if (width >= height) minOf(long.toDouble() / width, boxHeight.toDouble() / height)
    else minOf(boxHeight.toDouble() / width, long.toDouble() / height)
    return Math.round(width * scale).toInt() / 2 * 2 to Math.round(height * scale).toInt() / 2 * 2
}
