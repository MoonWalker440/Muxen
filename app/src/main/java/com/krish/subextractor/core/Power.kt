// SPDX-License-Identifier: GPL-2.0-or-later
// Retiming between releases, subtitle comparison, release rules, upgrades and link lists.
package com.krish.subextractor.core

import kotlin.math.abs
import kotlin.math.roundToLong

// ---- retiming between two releases ----

/** From [startMs] in the first release, the same sound is [offsetMs] later in the second. */
class Segment(val startMs: Long, val offsetMs: Long, val sure: Boolean = true)

/**
 * Finds where each stretch of [from] is in [to]. Both hold one loudness value per 10 ms. Stretches
 * that cannot be matched keep the offset of the one before.
 */
fun segmentOffsets(from: FloatArray, to: FloatArray, windowMs: Long = 30_000, searchMs: Long = 30_000): List<Segment> {
    val window = (windowMs / 10).toInt()
    val search = (searchMs / 10).toInt()
    val head = minOf(from.size, 30_000)
    val first = audioOffset(from.copyOfRange(0, head), to.copyOfRange(0, minOf(to.size, head + 6_000)))
    var offset = if (first.score > 0.15) first.offsetMs else 0L
    val found = ArrayList<Segment>()
    var start = 0
    while (start < from.size) {
        // A short last piece is joined to the one before.
        val end = if (from.size - start < window * 3 / 2) from.size else start + window
        val low = (start + offset / 10 - search).toInt().coerceIn(0, to.size)
        val high = (end + offset / 10 + search).toInt().coerceIn(low, to.size)
        var sure = false
        if (high - low >= 1000) {
            // audioOffset looks both ways from the start of the slice.
            val match = audioOffset(from.copyOfRange(start, end), to.copyOfRange(low, high), maxMs = 2 * searchMs)
            if (match.score > 0.25) {
                offset = (low - start) * 10L + match.offsetMs
                sure = true
            }
        }
        found.add(Segment(start * 10L, offset, sure))
        start = end
    }
    return found
}

/** Neighbouring stretches with about the same offset become one. */
fun mergeSegments(segments: List<Segment>, toleranceMs: Long = 80): List<Segment> {
    val out = ArrayList<Segment>()
    for (segment in segments) {
        val last = out.lastOrNull()
        if (last == null || abs(segment.offsetMs - last.offsetMs) > toleranceMs) out.add(segment)
    }
    return out
}

fun offsetAt(segments: List<Segment>, ms: Long): Long =
    (segments.lastOrNull { it.startMs <= ms } ?: segments.firstOrNull())?.offsetMs ?: 0L

/** offset(t) = [shiftMs] + t × ([speed] - 1): the second release runs at this rate. */
class Drift(val speed: Double, val shiftMs: Long, val steady: Boolean)

fun fitDrift(segments: List<Segment>, toleranceMs: Long = 150): Drift {
    val points = segments.filter { it.sure }
    if (points.size < 2) return Drift(1.0, points.firstOrNull()?.offsetMs ?: 0L, points.isNotEmpty())
    val x = points.map { it.startMs.toDouble() }
    val y = points.map { it.offsetMs.toDouble() }
    // The median of all pairwise slopes ignores a few wrong matches.
    val slopes = ArrayList<Double>()
    for (i in points.indices) for (j in i + 1 until points.size) slopes.add((y[j] - y[i]) / (x[j] - x[i]))
    slopes.sort()
    val slope = slopes[slopes.size / 2]
    val rest = points.indices.map { y[it] - slope * x[it] }.sorted()
    val shift = rest[rest.size / 2]
    val close = points.indices.count { abs(y[it] - shift - slope * x[it]) <= toleranceMs }
    return Drift(1.0 + slope, shift.roundToLong(), close * 10 >= points.size * 8)
}

/** Moves line edges to where the sound starts or stops, when that is within [withinMs]. */
fun snapToSpeech(cues: List<Cue>, sound: FloatArray, withinMs: Long = 300): List<Cue> {
    if (sound.isEmpty()) return cues
    val sorted = sound.copyOf().also { it.sort() }
    val quiet = sorted[sorted.size / 10]
    val loud = sorted[sorted.size * 9 / 10]
    val limit = quiet + (loud - quiet) * 0.25f
    fun speaking(i: Int) = i in sound.indices && sound[i] > limit
    fun nearest(ms: Long, rising: Boolean): Long {
        val at = (ms / 10).toInt()
        for (away in 0..(withinMs / 10).toInt()) {
            for (i in intArrayOf(at - away, at + away)) {
                val edge = if (rising) speaking(i) && !speaking(i - 1) && !speaking(i - 5) else !speaking(i) && speaking(i - 1) && !speaking(i + 5)
                if (i in sound.indices && edge) return i * 10L
            }
        }
        return ms
    }
    return cues.map {
        val start = nearest(it.startMs, true)
        val end = nearest(it.endMs, false)
        if (end > start) it.copy(startMs = start, endMs = end) else it
    }
}

// ---- comparing two subtitle files ----

/** A readable list of what differs between two versions of a subtitle file. */
fun subtitleDiff(old: List<Cue>, new: List<Cue>): String {
    val used = BooleanArray(new.size)
    val notes = ArrayList<Pair<Long, String>>()
    var changed = 0
    var moved = 0
    var removed = 0
    fun stamp(ms: Long) = chapterTime(ms)
    fun flat(text: String) = text.replace('\n', ' ')
    for (line in old) {
        var best = -1
        var bestOverlap = 0L
        for (i in new.indices) {
            if (used[i]) continue
            val overlap = minOf(line.endMs, new[i].endMs) - maxOf(line.startMs, new[i].startMs)
            if (new[i].text == line.text && abs(new[i].startMs - line.startMs) < 5000) {
                best = i
                break
            }
            if (overlap > bestOverlap) {
                bestOverlap = overlap
                best = i
            }
        }
        if (best < 0) {
            removed++
            notes.add(line.startMs to "− ${stamp(line.startMs)} ${flat(line.text)}")
            continue
        }
        used[best] = true
        val other = new[best]
        if (other.text != line.text) {
            changed++
            notes.add(line.startMs to "~ ${stamp(line.startMs)}\n    was: ${flat(line.text)}\n    now: ${flat(other.text)}")
        } else if (abs(other.startMs - line.startMs) > 50 || abs(other.endMs - line.endMs) > 50) {
            moved++
            notes.add(line.startMs to "↔ ${stamp(line.startMs)} → ${stamp(other.startMs)} ${flat(line.text)}")
        }
    }
    var added = 0
    new.forEachIndexed { i, line ->
        if (!used[i]) {
            added++
            notes.add(line.startMs to "+ ${stamp(line.startMs)} ${flat(line.text)}")
        }
    }
    val summary = "$changed changed, $moved retimed, $added added, $removed removed."
    return summary + notes.sortedBy { it.first }.joinToString("") { "\n" + it.second }
}

// ---- release rules ----

class LintTrack(
    val type: String, val codec: String, val language: String, val name: String,
    val isDefault: Boolean, val forced: Boolean,
)

const val DEFAULT_RULES = "audio-codec=aac,opus,flac\nneed-audio=jpn\nneed-subs=eng\nno-urls\nforced-flag\none-default"

private val WEB = Regex("""(?i)(https?://|www\.|t\.me/|\b[a-z0-9-]+\.(com|net|org|io|to|me|cc)\b)""")

/** One sentence for every broken rule. [rules] holds one rule a line. */
fun lintRelease(rules: String, title: String, tracks: List<LintTrack>): List<String> {
    val out = ArrayList<String>()
    fun same(a: String, b: String) = a.take(2).equals(b.take(2), true) ||
        setOf(a.lowercase(), b.lowercase()) in listOf(setOf("jpn", "ja"), setOf("ger", "de"), setOf("chi", "zh"), setOf("spa", "es"))
    for (raw in rules.lines()) {
        val rule = raw.substringBefore('=').trim().lowercase()
        val values = raw.substringAfter('=', "").split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        when (rule) {
            "" -> {}
            "audio-codec" -> tracks.filter { it.type == "audio" }.forEachIndexed { i, t ->
                if (values.none { codecKey(t.codec).equals(it, true) || t.codec.contains(it, true) }) {
                    out.add("Audio ${i + 1} is ${t.codec}; allowed: ${values.joinToString()}.")
                }
            }
            "need-audio" -> values.filter { v -> tracks.none { it.type == "audio" && same(it.language, v) } }
                .forEach { out.add("No $it audio.") }
            "need-subs" -> values.filter { v -> tracks.none { it.type == "subtitles" && same(it.language, v) } }
                .forEach { out.add("No $it subtitles.") }
            "no-urls" -> {
                if (WEB.containsMatchIn(title)) out.add("The title contains a web address.")
                tracks.filter { WEB.containsMatchIn(it.name) }.forEach { out.add("Track name \"${it.name}\" contains a web address.") }
            }
            "forced-flag" -> tracks.filter { it.type == "subtitles" && !it.forced }.filter {
                it.name.contains("forced", true) || it.name.contains("signs", true) && !it.name.contains("dialog", true) && !it.name.contains("full", true)
            }.forEach { out.add("\"${it.name}\" looks forced but is not flagged as forced.") }
            "one-default" -> for (type in listOf("video", "audio", "subtitles")) {
                if (tracks.count { it.type == type && it.isDefault } > 1) out.add("More than one default $type track.")
            }
            else -> out.add("Unknown rule \"${raw.trim()}\".")
        }
    }
    return out
}

// ---- is the new release better? ----

class Release(val name: String, val height: Int, val bitrate: Long, val audio: List<String>, val subtitles: List<String>)

private fun verdict(old: Release, new: Release): String {
    val sharper = new.height > old.height || new.height == old.height && new.bitrate > old.bitrate * 115 / 100
    val worse = new.height < old.height || new.height == old.height && new.bitrate < old.bitrate * 85 / 100
    val more = !old.audio.containsAll(new.audio) || !old.subtitles.containsAll(new.subtitles)
    val less = !new.audio.containsAll(old.audio) || !new.subtitles.containsAll(old.subtitles)
    return when {
        sharper && !less -> "Upgrade"
        sharper -> "Better picture, but tracks are missing"
        !worse && more && !less -> "Upgrade (more tracks)"
        worse && more -> "Sidegrade: other tracks, weaker picture"
        worse -> "Downgrade"
        more -> "Sidegrade: different tracks"
        less -> "Downgrade (fewer tracks)"
        else -> "Same"
    }
}

fun compareSets(old: List<Release>, new: List<Release>): String {
    fun key(release: Release) = episodeOf(release.name)?.let { "S%02dE%02d".format(it.season ?: 1, it.number) }
        ?: if (old.size == 1 && new.size == 1) "File" else release.name
    val before = old.associateBy(::key)
    val after = new.associateBy(::key)
    return (before.keys + after.keys).sorted().joinToString("\n") { id ->
        val a = before[id]
        val b = after[id]
        "$id: " + when {
            a == null -> "New"
            b == null -> "Missing from the new set"
            else -> verdict(a, b) + " (${a.height}p → ${b.height}p, ${a.bitrate / 1000} → ${b.bitrate / 1000} kb/s)"
        }
    }
}

// ---- link lists ----

private val FEED_LINK = Regex("""<enclosure[^>]*\burl\s*=\s*["']([^"']+)["']|<link>\s*([^<\s]+)\s*</link>|<loc>\s*([^<\s]+)\s*</loc>|<link[^>]*\bhref\s*=\s*["']([^"']+)["']""")
private val PLAIN_LINK = Regex("""https?://[^\s<>"']+""")

/** The links in an RSS or Atom feed, a sitemap, or a plain list. An RSS item's file wins over its page. */
fun feedLinks(text: String): List<String> {
    val xml = text.trimStart().startsWith("<")
    val found = if (!xml) PLAIN_LINK.findAll(text).map { it.value }.toList() else {
        val items = Regex("""(?s)<(item|entry)[ >].*?</\1>""").findAll(text).map { it.value }.toList()
        fun links(part: String) = FEED_LINK.findAll(part).map { m -> m.groupValues.drop(1).first { it.isNotEmpty() } }
        if (items.isEmpty()) links(text).toList()
        else items.mapNotNull { item -> links(item).sortedBy { link -> if (item.contains("url=\"$link\"")) 0 else 1 }.firstOrNull() }
    }
    return found.map { it.replace("&amp;", "&") }.filter { it.startsWith("http") }.distinct()
}

// ---- remuxing straight from a link ----

/** Positions (from 0) of the tracks whose language is asked for. [wanted] is "all", "none" or codes. */
fun tracksByLanguage(wanted: String, languages: List<String>): List<Int> {
    val codes = wanted.split(',', ' ').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    if (codes.isEmpty() || "all" in codes) return languages.indices.toList()
    if ("none" in codes) return emptyList()
    val pairs = listOf("jpn" to "ja", "eng" to "en", "ger" to "de", "fre" to "fr", "spa" to "es", "chi" to "zh", "kor" to "ko", "hin" to "hi", "ben" to "bn")
    val all = codes.flatMap { code -> listOf(code) + pairs.filter { it.first == code }.map { it.second } + pairs.filter { it.second == code }.map { it.first } }
    return languages.indices.filter { languages[it].lowercase().substringBefore('-') in all }
}

/** Lines of "Name: value". */
fun parseHeaders(text: String): Map<String, String> = text.lines().mapNotNull { line ->
    val at = line.indexOf(':')
    val name = line.take(maxOf(0, at)).trim()
    val value = line.substring(at + 1).trim()
    if (at > 0 && name.matches(Regex("[A-Za-z0-9-]+")) && value.isNotEmpty()) name to value else null
}.toMap()

// ---- encoder zones and Telegram captions ----

class Zone(val fromMs: Long, val toMs: Long, val percent: Int)

/** "00:10:00-00:11:30=150", several separated by lines or semicolons. Null when something is wrong. */
fun parseZones(text: String): List<Zone>? = text.split('\n', ';').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
    val times = part.substringBefore('=').split('-')
    val percent = part.substringAfter('=', "").trim().removeSuffix("%").toIntOrNull()
    val from = parseClock(times[0].trim())
    val to = times.getOrNull(1)?.let { parseClock(it.trim()) }
    if (times.size != 2 || from == null || to == null || to <= from || percent == null || percent !in 10..400) return null
    Zone(from, to, percent)
}

fun zonePercent(zones: List<Zone>, ms: Long) = zones.firstOrNull { ms >= it.fromMs && ms < it.toMs }?.percent ?: 100

fun caption(template: String, name: String, part: Int, parts: Int, size: String, crc: String) = template
    .replace("{name}", name).replace("{part}", if (parts > 1) "$part/$parts" else "").replace("{size}", size)
    .replace("{crc32}", crc).trim().take(1024)
