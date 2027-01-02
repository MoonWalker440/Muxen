// SPDX-License-Identifier: GPL-2.0-or-later
// Reads the times typed for a cut, however they were typed, into the exact form mkvmerge wants.
package com.krish.subextractor.core

/** "13", "0:13", "00:00:13.5" in milliseconds, or null. */
fun clockMs(text: String): Long? {
    val parts = text.trim().removeSuffix("s").split(':')
    if (parts.size > 3) return null
    var seconds = 0.0
    for ((i, part) in parts.withIndex()) {
        val number = part.toDoubleOrNull() ?: return null
        if (number < 0 || (i > 0 && number >= 60)) return null
        seconds = seconds * 60 + number
    }
    return Math.round(seconds * 1000)
}

private fun clock(ms: Long) = "%02d:%02d:%02d.%03d".format(java.util.Locale.US, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

private fun range(from: String, to: String): String? {
    val start = if (from.isBlank()) null else clockMs(from) ?: return null
    val end = if (to.isBlank()) null else clockMs(to) ?: return null
    if (start == null && end == null) return null
    if (start != null && end != null && end <= start) return null
    return start?.let(::clock).orEmpty() + "-" + end?.let(::clock).orEmpty()
}

/**
 * The parts to keep, as "start-end" pairs. Accepts "a-b", "a to b", several of those with commas,
 * and a plain "a,b" meaning from a to b. Null if it cannot be read.
 */
fun keepRanges(text: String): String? {
    val clean = text.lowercase().replace("to", "-").replace('–', '-').replace('—', '-').replace(" ", "")
    val items = clean.split(',').filter { it.isNotEmpty() }
    if (items.isEmpty()) return null
    if (items.size == 2 && items.none { '-' in it }) return range(items[0], items[1])
    return items.map { item ->
        val ends = item.split('-')
        if (ends.size != 2) return null
        range(ends[0], ends[1]) ?: return null
    }.joinToString(",")
}

/** Points to split at, or null if any cannot be read. */
fun splitPoints(text: String): String? {
    val items = text.replace(" ", "").split(',').filter { it.isNotEmpty() }
    if (items.isEmpty()) return null
    return items.map { clock(clockMs(it) ?: return null) }.joinToString(",")
}
