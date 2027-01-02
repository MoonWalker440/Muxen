// SPDX-License-Identifier: GPL-2.0-or-later
// Rules behind the pro tools. Plain Kotlin, so it can be tested without a phone.
package com.krish.subextractor.core

import kotlin.math.abs
import kotlin.math.roundToInt

fun xml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** "90", "01:30", "00:01:30.500" to milliseconds. */
fun parseClock(text: String): Long? {
    val parts = text.trim().replace(',', '.').split(':')
    if (parts.size > 3) return null
    var seconds = 0.0
    for (part in parts) seconds = seconds * 60 + (part.toDoubleOrNull()?.takeIf { it >= 0 } ?: return null)
    return Math.round(seconds * 1000)
}

// ---- will it play ----

class MediaFacts(
    val container: String, val videoCodec: String, val width: Int, val height: Int, val fps: Double,
    val tenBit: Boolean, val hdr: Boolean, val audio: List<String>, val subtitles: List<String>,
)

class Device(
    val name: String, val containers: List<String>, val video: List<String>, val maxHeight: Int, val maxFps: Int,
    val tenBitH264: Boolean, val hdr: Boolean, val audio: List<String>, val subtitles: List<String>,
)

val DEVICES = listOf(
    Device("Android TV / box", listOf("mkv", "mp4", "webm", "ts"), listOf("h264", "hevc", "vp9"), 2160, 60, false, true, listOf("aac", "ac3", "eac3", "mp3", "opus", "flac", "vorbis"), listOf("srt", "ass", "pgs")),
    Device("Chromecast (HD)", listOf("mkv", "mp4", "webm"), listOf("h264", "vp9"), 1080, 60, false, false, listOf("aac", "mp3", "opus", "flac", "vorbis"), listOf("vtt")),
    Device("Fire TV Stick 4K", listOf("mkv", "mp4", "webm", "ts"), listOf("h264", "hevc", "vp9", "av1"), 2160, 60, false, true, listOf("aac", "ac3", "eac3", "mp3", "opus", "flac"), listOf("srt")),
    Device("Samsung / LG smart TV", listOf("mkv", "mp4", "ts"), listOf("h264", "hevc", "av1", "vp9"), 2160, 60, false, true, listOf("aac", "ac3", "eac3", "mp3", "flac"), listOf("srt", "ass")),
    Device("Older TV or USB player", listOf("mp4", "mkv", "avi"), listOf("h264", "mpeg4", "mpeg2"), 1080, 30, false, false, listOf("aac", "ac3", "mp3"), listOf("srt")),
    Device("Web browser", listOf("mp4", "webm"), listOf("h264", "vp9", "av1"), 2160, 60, false, false, listOf("aac", "mp3", "opus", "vorbis", "flac"), listOf("vtt")),
    Device("iPhone / Apple TV", listOf("mp4", "mov"), listOf("h264", "hevc"), 2160, 60, false, true, listOf("aac", "ac3", "eac3", "mp3", "flac"), listOf("srt", "vtt")),
)

/** Short names for the codec descriptions mkvmerge gives. */
fun codecKey(name: String): String {
    val n = name.lowercase()
    return when {
        "avc" in n || "h.264" in n -> "h264"
        "hevc" in n || "h.265" in n -> "hevc"
        "av1" in n -> "av1"
        "vp9" in n -> "vp9"
        "mpeg-4p2" in n -> "mpeg4"
        "mpeg-1/2" in n && "audio" !in n -> "mpeg2"
        "e-ac-3" in n || "eac3" in n -> "eac3"
        "truehd" in n -> "truehd"
        "ac-3" in n || "ac3" in n -> "ac3"
        "aac" in n -> "aac"
        "dts" in n -> "dts"
        "opus" in n -> "opus"
        "flac" in n -> "flac"
        "vorbis" in n -> "vorbis"
        "mp3" in n || "layer iii" in n -> "mp3"
        "pgs" in n -> "pgs"
        "vobsub" in n -> "vobsub"
        "substation" in n || "ass" in n || "ssa" in n -> "ass"
        "webvtt" in n -> "vtt"
        "subrip" in n || "srt" in n -> "srt"
        else -> n
    }
}

/** What would stop [facts] from playing on [device]. Empty means it should play. */
fun compatibility(facts: MediaFacts, device: Device): List<String> {
    val out = ArrayList<String>()
    if (facts.container !in device.containers) out.add("${facts.container} files are not supported: remux to ${device.containers.first()}")
    if (facts.videoCodec.isNotEmpty() && facts.videoCodec !in device.video) out.add("${facts.videoCodec} video: re-encode to h264")
    if (facts.height > device.maxHeight) out.add("${facts.height}p is above ${device.maxHeight}p")
    if (facts.fps > device.maxFps + 0.5) out.add("${facts.fps.roundToInt()} fps is above ${device.maxFps}")
    if (facts.tenBit && facts.videoCodec == "h264" && !device.tenBitH264) out.add("10-bit H.264 is rarely decoded by hardware")
    if (facts.hdr && !device.hdr) out.add("HDR will look washed out: convert to SDR")
    if (facts.audio.isNotEmpty() && facts.audio.none { it in device.audio }) out.add("no playable audio (${facts.audio.distinct().joinToString()}): convert to AAC")
    val bad = facts.subtitles.filter { it !in device.subtitles }.distinct()
    if (bad.isNotEmpty()) out.add("${bad.joinToString()} subtitles may not show")
    return out
}

// ---- ordered chapters and editions ----

class Part(val startMs: Long, val endMs: Long, val name: String, val linked: Int?)
class Edition(val name: String, val parts: List<Part>)

/** One edition per line: `Name: 00:00-01:30 Opening; @1 00:00-01:30 Ending`. `@1` is the first linked file. */
fun parseEditions(text: String): List<Edition> = text.lines().filter { it.isNotBlank() }.map { line ->
    val cut = line.indexOf(": ")
    require(cut > 0) { "Write each line as \"Name: start-end Title; start-end Title\"." }
    val parts = line.substring(cut + 2).split(';').filter { it.isNotBlank() }.map { raw ->
        val words = raw.trim().split(Regex("\\s+")).toMutableList()
        val linked = if (words[0].startsWith("@")) words.removeAt(0).drop(1).toIntOrNull() else null
        require(words.isNotEmpty()) { "A part has no times." }
        val times = words.removeAt(0).split('-')
        val start = times.getOrNull(0)?.let { parseClock(it) }
        val end = times.getOrNull(1)?.let { parseClock(it) }
        require(start != null && end != null && end > start) { "Bad times in \"${raw.trim()}\"." }
        Part(start, end, words.joinToString(" "), linked)
    }
    require(parts.isNotEmpty()) { "An edition has no parts." }
    Edition(line.substring(0, cut).trim(), parts)
}

/** Matroska chapter XML. [uids] are the segment ids (hex) of the linked files. */
fun editionXml(editions: List<Edition>, ordered: Boolean, uids: List<String>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Chapters>\n")
    editions.forEachIndexed { e, edition ->
        append("<EditionEntry>\n<EditionUID>${1000 + e}</EditionUID>\n")
        append("<EditionFlagDefault>${if (e == 0) 1 else 0}</EditionFlagDefault>\n")
        append("<EditionFlagOrdered>${if (ordered) 1 else 0}</EditionFlagOrdered>\n")
        append("<EditionDisplay><EditionString>${xml(edition.name)}</EditionString></EditionDisplay>\n")
        edition.parts.forEachIndexed { i, part ->
            append("<ChapterAtom>\n<ChapterUID>${(e + 1) * 1000 + i + 1}</ChapterUID>\n")
            append("<ChapterTimeStart>${chapterTime(part.startMs)}</ChapterTimeStart>\n")
            append("<ChapterTimeEnd>${chapterTime(part.endMs)}</ChapterTimeEnd>\n")
            part.linked?.let {
                val uid = uids.getOrNull(it - 1) ?: throw IllegalArgumentException("There is no linked file @$it.")
                append("<ChapterSegmentUID format=\"hex\">$uid</ChapterSegmentUID>\n")
            }
            append("<ChapterDisplay><ChapterString>${xml(part.name.ifEmpty { "Part ${i + 1}" })}</ChapterString></ChapterDisplay>\n")
            append("</ChapterAtom>\n")
        }
        append("</EditionEntry>\n")
    }
    append("</Chapters>\n")
}

// ---- intros, credits, silence ----

class Span(val startMs: Long, val endMs: Long)

private fun tenths(sound: FloatArray) = FloatArray(sound.size / 10) { i ->
    var sum = 0f
    for (j in 0 until 10) sum += sound[i * 10 + j]
    sum / 10
}

/** The longest stretch both pieces of sound share (values are one per 10 ms), as a span in each. */
fun sharedSegment(first: FloatArray, second: FloatArray, minMs: Long = 15_000): Pair<Span, Span>? {
    val a = tenths(first)
    val b = tenths(second)
    var best = 0
    var from = 0
    var to = 0
    var shift = 0
    for (d in -(b.size - 1) until a.size) {
        var run = 0
        var start = 0
        var i = maxOf(0, d)
        val end = minOf(a.size, b.size + d)
        while (i < end) {
            val x = a[i]
            val y = b[i - d]
            val same = abs(x - y) <= 0.12f * (x + y) / 2 + 0.001f
            if (run == 0) start = i
            run = if (!same) maxOf(0, run - 4) else if (x > 0.004f) run + 1 else run
            if (run > best) {
                best = run
                from = start
                to = i + 1
                shift = d
            }
            i++
        }
    }
    if ((to - from) * 100L < minMs) return null
    return Span(from * 100L, to * 100L) to Span((from - shift) * 100L, (to - shift) * 100L)
}

/** Stretches quieter than [db] decibels for at least [minMs]. */
fun silences(sound: FloatArray, db: Double, minMs: Long): List<Span> {
    val limit = Math.pow(10.0, db / 20).toFloat()
    val out = ArrayList<Span>()
    var start = -1
    for (i in 0..sound.size) {
        val quiet = i < sound.size && sound[i] < limit
        if (quiet && start < 0) start = i
        if (!quiet && start >= 0) {
            if ((i - start) * 10L >= minMs) out.add(Span(start * 10L, i * 10L))
            start = -1
        }
    }
    return out
}

/** The parts of [lengthMs] that are left after [cut] is taken out. */
fun keptParts(cut: List<Span>, lengthMs: Long): List<Span> {
    val out = ArrayList<Span>()
    var at = 0L
    for (span in cut.sortedBy { it.startMs }) {
        if (span.startMs - at >= 500) out.add(Span(at, span.startMs))
        at = maxOf(at, span.endMs)
    }
    if (lengthMs - at >= 500) out.add(Span(at, lengthMs))
    return out
}

/** The value for mkvmerge's --split that keeps [parts] and joins them into one file. */
fun splitParts(parts: List<Span>): String =
    "parts:" + parts.mapIndexed { i, s -> (if (i > 0) "+" else "") + chapterTime(s.startMs) + "-" + chapterTime(s.endMs) }.joinToString(",")

// ---- NFO and tags ----

fun nfo(show: String, title: String, season: Int?, episode: Int?, year: String, plot: String, width: Int, height: Int, audio: List<String>): String = buildString {
    val root = if (episode != null) "episodedetails" else "movie"
    append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<$root>\n")
    append("  <title>${xml(title)}</title>\n")
    if (episode != null) {
        append("  <showtitle>${xml(show)}</showtitle>\n  <season>${season ?: 1}</season>\n  <episode>$episode</episode>\n")
    }
    if (year.isNotBlank()) append("  <year>${xml(year)}</year>\n")
    if (plot.isNotBlank()) append("  <plot>${xml(plot)}</plot>\n")
    append("  <fileinfo><streamdetails>\n")
    if (height > 0) append("    <video><width>$width</width><height>$height</height></video>\n")
    audio.forEach { append("    <audio><language>${xml(it)}</language></audio>\n") }
    append("  </streamdetails></fileinfo>\n</$root>\n")
}

fun tagXml(tags: Map<String, String>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Tags><Tag><Targets/>\n")
    tags.filterValues { it.isNotBlank() }.forEach { (name, value) ->
        append("<Simple><Name>${xml(name)}</Name><String>${xml(value)}</String></Simple>\n")
    }
    append("</Tag></Tags>\n")
}

// ---- subtitle formats ----

fun toAss(cues: List<Cue>): String = buildString {
    append("[Script Info]\nScriptType: v4.00+\nPlayResX: 640\nPlayResY: 360\n\n[V4+ Styles]\n")
    append("Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n")
    append("Style: Default,Arial,22,&H00FFFFFF,&H000000FF,&H00000000,&H64000000,0,0,0,0,100,100,0,0,1,2,0,2,20,20,18,1\n\n")
    append("[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n")
    cues.forEach { append("Dialogue: 0,${assTime(it.startMs)},${assTime(it.endMs)},Default,,0,0,0,,${it.text.replace("\n", "\\N")}\n") }
}

fun assTime(ms: Long) = "%d:%02d:%02d.%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms / 10 % 100)

fun toVtt(cues: List<Cue>): String = "WEBVTT\n\n" + cues.joinToString("") {
    "${chapterTime(it.startMs)} --> ${chapterTime(it.endMs)}\n${it.text}\n\n"
}

fun toTtml(cues: List<Cue>): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<tt xmlns=\"http://www.w3.org/ns/ttml\">\n<body><div>\n")
    cues.forEach {
        append("<p begin=\"${chapterTime(it.startMs)}\" end=\"${chapterTime(it.endMs)}\">${it.text.split('\n').joinToString("<br/>") { line -> xml(line) }}</p>\n")
    }
    append("</div></body>\n</tt>\n")
}

private val TTML_LINE = Regex("""<(?:\w+:)?p\b([^>]*)>(.*?)</(?:\w+:)?p>""", RegexOption.DOT_MATCHES_ALL)

private fun ttmlTime(attributes: String, name: String): Long? {
    val value = Regex("""\b$name="([^"]+)"""").find(attributes)?.groupValues?.get(1) ?: return null
    return when {
        value.endsWith("ms") -> value.dropLast(2).toDoubleOrNull()?.toLong()
        value.endsWith("s") -> value.dropLast(1).toDoubleOrNull()?.let { (it * 1000).toLong() }
        else -> parseClock(value)
    }
}

/** Reads TTML with clock times or second offsets. */
fun ttmlCues(content: String): List<Cue> = TTML_LINE.findAll(content).mapNotNull { match ->
    val begin = ttmlTime(match.groupValues[1], "begin") ?: return@mapNotNull null
    val end = ttmlTime(match.groupValues[1], "end") ?: return@mapNotNull null
    val text = match.groupValues[2].replace(Regex("\\s*\\n\\s*"), " ")
        .replace(Regex("<(?:\\w+:)?br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&").trim()
    if (text.isEmpty()) null else Cue(begin, end, text)
}.toList()

// ---- season report ----

class EpisodeFile(val name: String, val height: Int, val video: String, val audio: List<String>, val subtitles: List<String>)

fun seasonReport(files: List<EpisodeFile>): String {
    val out = StringBuilder()
    val numbered = files.map { it to episodeOf(it.name) }
    numbered.filter { it.second != null }.groupBy { it.second!!.season ?: 1 }.toSortedMap().forEach { (season, list) ->
        val numbers = list.map { it.second!!.number }.sorted()
        val missing = (numbers.first()..numbers.last()).filter { it !in numbers }
        out.append("Season $season: ${numbers.distinct().size} episodes (${numbers.first()}–${numbers.last()})\n")
        if (missing.isNotEmpty()) out.append("Missing: ${missing.joinToString()}\n")
        val twice = numbers.groupBy { it }.filter { it.value.size > 1 }.keys
        if (twice.isNotEmpty()) out.append("More than one file: ${twice.joinToString()}\n")
    }
    fun odd(label: String, value: (EpisodeFile) -> String) {
        val groups = files.groupBy(value)
        if (groups.size < 2) return
        val usual = groups.maxBy { it.value.size }.key
        groups.filterKeys { it != usual }.forEach { (other, list) ->
            out.append("\n$label is $other (most are $usual):\n")
            list.forEach { out.append("  ${it.name}\n") }
        }
    }
    odd("Resolution") { "${it.height}p" }
    odd("Video codec") { it.video }
    odd("Audio") { it.audio.sorted().joinToString("+").ifEmpty { "none" } }
    odd("Subtitles") { it.subtitles.sorted().joinToString("+").ifEmpty { "none" } }
    val unnumbered = numbered.filter { it.second == null }.map { it.first.name }
    if (unnumbered.isNotEmpty()) out.append("\nNo episode number: ${unnumbered.joinToString()}\n")
    return out.toString().trim().ifEmpty { "All files match." }
}

/**
 * A bit rate for [quality] (1 to 100). [videoRate] is what the source's picture alone uses; at
 * "60" an HEVC or AV1 result takes half of that, and H.264 three quarters.
 */
fun videoBitrate(width: Int, height: Int, fps: Int, quality: Int, efficient: Boolean, videoRate: Long, areaShare: Double): Int {
    val standard = width.toDouble() * height * fps * (0.03 + 0.0018 * quality) * if (efficient) 0.65 else 1.0
    if (videoRate <= 0) return standard.toInt()
    val source = videoRate * areaShare
    val wanted = source * (quality / 60.0) * if (efficient) 0.5 else 0.75
    // A phone encoder needs more bits than the source had to keep the same picture. Up to "balanced" the
    // result stays below the source; higher qualities may grow, to 2.5 times it at 90.
    val ceiling = 0.9 + ((quality - 60).coerceAtLeast(0) / 30.0) * 1.6
    return minOf(wanted.coerceIn(standard * 0.5, standard * 1.8), source * ceiling).toInt()
}

/** The coarsest step a high quality encode may use, which is what stops blocks in flat areas. Null: no limit. */
fun maxQuantizer(quality: Int): Int? = if (quality < 75) null else (36 - (quality - 75) * 2 / 5).coerceAtLeast(26)
