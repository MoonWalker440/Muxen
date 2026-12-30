// SPDX-License-Identifier: GPL-2.0-or-later
// The pro tools: compatibility, chapters, transcription, clean cuts, analysis and library jobs.
package com.krish.subextractor

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.krish.subextractor.core.*
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.model.formatDuration
import com.krish.subextractor.model.sanitizeFileName
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val PLAY = "Muxing"
private const val SUB = "Subtitles"
private const val PIC = "Video and audio"
private const val CHECK = "Quality checks"
private const val LIB = "Files and sharing"

private fun input(label: String, key: String = "video") = Field(key, label, Kind.FILE)
private fun many(label: String, key: String = "files") = Field(key, label, Kind.FILES)
private fun line(key: String, label: String, default: String = "", optional: Boolean = false, lines: Int = 1) =
    Field(key, label, Kind.TEXT, default = default, optional = optional, lines = lines)
private fun flag(key: String, label: String, on: Boolean = false) = Field(key, label, Kind.TOGGLE, default = on.toString())

private fun ToolRun.keep(file: File) = "Saved to " + publish(file)

private fun ToolRun.number(key: String, fallback: Double) = text(key).substringBefore(' ').toDoubleOrNull() ?: fallback

/** A password or key: typed once, then remembered. */
private fun ToolRun.secret(store: String): String {
    val prefs = context.getSharedPreferences("settings", 0)
    val typed = text("key")
    if (typed.isNotEmpty()) prefs.edit().putString(store, typed).apply()
    return typed.ifEmpty { prefs.getString(store, "")!! }
}

private class Probe(val width: Int, val height: Int, val fps: Double, val durationMs: Long, val hdr: Boolean)

private fun probe(file: File): Probe {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        val track = extractor.firstTrack("video/") ?: return Probe(0, 0, 0.0, 0, false)
        val f = extractor.getTrackFormat(track)
        fun int(key: String) = if (f.containsKey(key)) f.getInteger(key) else 0
        val transfer = int(MediaFormat.KEY_COLOR_TRANSFER)
        return Probe(
            int(MediaFormat.KEY_WIDTH), int(MediaFormat.KEY_HEIGHT), int(MediaFormat.KEY_FRAME_RATE).toDouble(),
            if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000 else 0,
            transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG,
        )
    } finally {
        extractor.release()
    }
}

// ---- muxing ----

private fun ToolRun.compatible(): String {
    val source = file("video")
    val tracks = identify(source).tracks
    val picture = probe(source)
    val details = runCatching { report(source) }.getOrDefault("")
    val facts = MediaFacts(
        source.extension.lowercase(), tracks.firstOrNull { it.type == "video" }?.let { codecKey(it.codecName) }.orEmpty(),
        picture.width, picture.height, picture.fps,
        Regex("""Bit depth\s*:?\s*(10|12)""").containsMatchIn(details), picture.hdr,
        tracks.filter { it.type == "audio" }.map { codecKey(it.codecName) },
        tracks.filter { it.type == "subtitles" }.map { codecKey(it.codecName) },
    )
    val chosen = DEVICES.filter { text("device") == "All devices" || it.name == text("device") }
    return chosen.joinToString("\n\n") { device ->
        val problems = compatibility(facts, device)
        if (problems.isEmpty()) "✓ ${device.name}: should play" else "✗ ${device.name}\n" + problems.joinToString("\n") { "  • $it" }
    } + "\n\nThis is based on typical support; individual models differ."
}

private fun ToolRun.editions(): String {
    val main = file("video")
    val editions = parseEditions(text("editions"))
    val linked = files("linked")
    val random = java.security.SecureRandom()
    val uids = ArrayList<String>()
    val notes = StringBuilder()
    linked.forEachIndexed { i, file ->
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        val uid = bytes.joinToString("") { "%02x".format(it) }
        uids.add(uid)
        val out = out("${file.base()} linked.mkv")
        status("Preparing linked file ${i + 1}")
        mkvmerge("-o", out.absolutePath, "--segment-uid", uid, file.absolutePath)
        notes.append(keep(out)).append('\n')
    }
    val chapters = File(work, "editions.xml").apply { writeText(editionXml(editions, on("ordered"), uids)) }
    val out = out("${main.base()} editions.mkv")
    status("Writing chapters")
    mkvmerge("-o", out.absolutePath, "--no-chapters", "--chapters", chapters.absolutePath, main.absolutePath)
    notes.append(keep(out))
    if (linked.isNotEmpty()) notes.append("\nKeep the files in one folder. Linked chapters play in MPV and VLC, not in most TVs.")
    return notes.toString()
}

private const val DECODE_MINUTES = 180
private const val TEN_MINUTES = 60_000

private fun ToolRun.soundOf(file: File, label: String) =
    loudness(file, cancelled, { status(label, it) }, minutes = DECODE_MINUTES)

private fun ToolRun.skipMarkers(): String {
    val videos = files("files")
    if (videos.size < 2) throw IOException("Choose at least two episodes of the same season.")
    val sounds = videos.mapIndexed { i, file -> soundOf(file, "Listening to ${i + 1} of ${videos.size}") }
    if (cancelled()) return ""
    val notes = StringBuilder()
    videos.forEachIndexed { i, video ->
        status("Comparing ${video.name}", i.toFloat() / videos.size)
        val other = if (i + 1 < videos.size) i + 1 else i - 1
        val mine = sounds[i]
        val theirs = sounds[other]
        val length = probe(video).durationMs
        val intro = sharedSegment(mine.copyOf(minOf(mine.size, TEN_MINUTES)), theirs.copyOf(minOf(theirs.size, TEN_MINUTES)))?.first
        val tailStart = maxOf(0, mine.size - TEN_MINUTES)
        val credits = sharedSegment(
            mine.copyOfRange(tailStart, mine.size), theirs.copyOfRange(maxOf(0, theirs.size - TEN_MINUTES), theirs.size),
        )?.first?.let { Span(it.startMs + tailStart * 10L, it.endMs + tailStart * 10L) }
        val marks = sortedMapOf(0L to "Episode")
        intro?.let { marks[it.startMs] = "Intro"; marks[it.endMs] = "Episode" }
        credits?.takeIf { intro == null || it.startMs > intro.endMs }?.let {
            marks[it.startMs] = "Credits"
            if (length - it.endMs > 3000) marks[it.endMs] = "Preview"
        }
        if (marks.size == 1) {
            notes.append("${video.name}: nothing shared found\n")
            return@forEachIndexed
        }
        val chapters = File(work, "marks.txt").apply {
            writeText(marks.entries.mapIndexed { n, (ms, name) ->
                "CHAPTER%02d=%s\nCHAPTER%02dNAME=%s\n".format(n + 1, chapterTime(ms), n + 1, name)
            }.joinToString(""))
        }
        val out = out("${video.base()} markers.mkv")
        mkvmerge("-o", out.absolutePath, "--no-chapters", "--chapters", chapters.absolutePath, video.absolutePath)
        notes.append(video.name).append(": ")
            .append(intro?.let { "intro ${formatDuration(it.startMs)}–${formatDuration(it.endMs)} " }.orEmpty())
            .append(credits?.let { "credits ${formatDuration(it.startMs)}" }.orEmpty())
            .append('\n').append(keep(out)).append('\n')
        out.delete()
    }
    return notes.toString().trim()
}

private fun ToolRun.appendFix(): String {
    val parts = files("files").sortedBy { it.name.lowercase() }
    if (parts.size < 2) throw IOException("Choose two or more parts.")
    val notes = StringBuilder()
    parts.forEach { part ->
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(part.absolutePath)
            val lengths = (0 until extractor.trackCount).mapNotNull {
                val f = extractor.getTrackFormat(it)
                if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000 else null
            }
            if (lengths.size > 1 && lengths.max() - lengths.min() > 100) {
                notes.append("${part.name}: tracks differ by ${lengths.max() - lengths.min()} ms\n")
            }
        } finally {
            extractor.release()
        }
    }
    val out = out("${parts[0].base()} appended.mkv")
    val args = mutableListOf("-o", out.absolutePath, "--append-mode", if (text("mode") == "Per track (no gaps)") "track" else "file")
    args += parts[0].absolutePath
    parts.drop(1).forEach { args += listOf("+", it.absolutePath) }
    status("Appending")
    mkvmerge(args)
    return notes.toString() + keep(out)
}

private fun ToolRun.bulkTags(): String {
    val uris = uris("files")
    if (uris.isEmpty()) throw IOException("Choose files first.")
    val tags = File(work, "tags.xml").apply {
        writeText(tagXml(mapOf("GENRE" to text("genre"), "DATE_RELEASED" to text("year"), "COMMENT" to text("comment"))))
    }
    val notes = StringBuilder()
    uris.forEachIndexed { i, uri ->
        if (cancelled()) return notes.toString()
        status("File ${i + 1} of ${uris.size}", i.toFloat() / uris.size)
        val source = copy(uri)
        val title = templateName(text("title").ifEmpty { "{name}" }, source.name).substringBeforeLast('.')
        val out = out("${source.base()}.mkv")
        val args = mutableListOf("-o", out.absolutePath, "--title", title)
        if (listOf("genre", "year", "comment").any { text(it).isNotEmpty() }) args += listOf("--global-tags", tags.absolutePath)
        if (on("clear")) args += "--no-global-tags"
        args += source.absolutePath
        mkvmerge(args)
        notes.append(keep(out)).append('\n')
        source.delete()
        out.delete()
    }
    return notes.toString().trim()
}

private fun ToolRun.nfoFiles(): String {
    val uris = uris("files")
    if (uris.isEmpty()) throw IOException("Choose files first.")
    val notes = StringBuilder()
    uris.forEachIndexed { i, uri ->
        if (cancelled()) return notes.toString()
        status("File ${i + 1} of ${uris.size}", i.toFloat() / uris.size)
        val source = copy(uri)
        val info = identify(source)
        val picture = probe(source)
        val episode = episodeOf(source.name).takeIf { text("type") == "TV episode" }
        val show = text("show").ifEmpty { templateName("{show}", source.name).substringBeforeLast('.') }
        val title = if (episode != null) "$show - Episode ${episode.number}" else show
        val out = out("${source.base()}.nfo")
        out.writeText(
            nfo(show, title, episode?.season, episode?.number, text("year"), text("plot"), picture.width, picture.height,
                info.tracks.filter { it.type == "audio" }.map { it.language ?: "und" }),
        )
        notes.append(keep(out)).append('\n')
        source.delete()
    }
    return notes.toString().trim()
}

private fun ToolRun.splitSize(): String {
    val source = file("video")
    val megabytes = text("size").toIntOrNull()?.takeIf { it >= 10 } ?: throw IOException("Enter a size of at least 10 MB.")
    val folder = File(work, "parts").apply { mkdirs() }
    status("Splitting")
    mkvmerge("-o", File(folder, "${source.base()} part.mkv").absolutePath, "--split", "size:${megabytes}M", source.absolutePath)
    val parts = folder.listFiles().orEmpty().sortedBy { it.name }
    val notes = parts.joinToString("\n") { "${formatBytes(it.length())}: " + keep(it) }
    return "$notes\nCuts fall on keyframes, so a part can be slightly over."
}

// ---- subtitles ----

private fun field(boundary: String, name: String, value: String) =
    "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"

private fun ToolRun.recognise(chunk: File, key: String): JSONObject {
    val url = text("server").trimEnd('/') + "/audio/transcriptions"
    if (!url.startsWith("https://")) throw IOException("The service address must start with https://")
    val boundary = "muxen${System.nanoTime()}"
    val head = StringBuilder(field(boundary, "model", text("model")) + field(boundary, "response_format", "verbose_json"))
    if (text("language").isNotEmpty()) head.append(field(boundary, "language", text("language")))
    head.append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"sound.flac\"\r\nContent-Type: audio/flac\r\n\r\n")
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.doOutput = true
    connection.connectTimeout = 20_000
    connection.readTimeout = 300_000
    connection.setRequestProperty("Authorization", "Bearer $key")
    connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
    connection.setChunkedStreamingMode(1 shl 16)
    connection.outputStream.use { out ->
        out.write(head.toString().toByteArray())
        chunk.inputStream().use { it.copyTo(out) }
        out.write("\r\n--$boundary--\r\n".toByteArray())
    }
    val code = connection.responseCode
    if (code !in 200..299) {
        val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        throw IOException("The speech service answered $code. ${detail.take(200)}")
    }
    return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
}

private fun ToolRun.transcribe(): String {
    val source = file("video")
    val key = secret("sttKey")
    if (key.isEmpty()) throw IOException("Add your speech service API key.")
    val cues = ArrayList<Cue>()
    val rate = 16_000
    val chunk = File(work, "sound.flac")
    var stream = chunk.outputStream().buffered()
    var writer = FlacWriter(stream, rate, 1)
    var filled = 0L
    var sent = 0L
    var at = 0.0
    fun flush() {
        writer.finish()
        stream.close()
        if (filled > rate / 2) {
            val offset = sent * 1000 / rate
            status("Writing subtitles from ${formatDuration(offset)}")
            val segments = recognise(chunk, key).optJSONArray("segments")
                ?: throw IOException("This model gives no timings. Use a whisper model.")
            for (i in 0 until segments.length()) {
                val s = segments.getJSONObject(i)
                val text = s.getString("text").trim()
                if (text.isNotEmpty()) {
                    cues.add(Cue(offset + (s.getDouble("start") * 1000).toLong(), offset + (s.getDouble("end") * 1000).toLong(), text))
                }
            }
        }
        sent += filled
        filled = 0
    }
    decodeAudio(source, cancelled) { pcm, channels, sourceRate, part ->
        val frames = pcm.size / channels
        val step = sourceRate.toDouble() / rate
        val mono = ShortArray((((frames - at) / step).toInt() + 2).coerceAtLeast(0))
        var n = 0
        while (at < frames) {
            val frame = at.toInt()
            var sum = 0
            for (c in 0 until channels) sum += pcm[frame * channels + c]
            mono[n++] = (sum / channels).toShort()
            at += step
        }
        at -= frames
        writer.write(mono.copyOf(n))
        filled += n
        if (filled >= rate * 600L) {
            flush()
            stream = chunk.outputStream().buffered()
            writer = FlacWriter(stream, rate, 1)
        }
        status("Listening", part)
        true
    }
    if (cancelled()) return ""
    flush()
    if (cues.isEmpty()) throw IOException("No speech was found.")
    return "${cues.size} lines.\n" + writeSub("${source.base()}.srt", toSrt(cues))
}

private fun ToolRun.proofread(): String {
    val sub = file("subtitle")
    val cues = cuesOf(sub)
    val settings = TranslateSettings.load(context.getSharedPreferences("settings", 0))
    if (settings.key.isBlank()) throw IOException("Add your AI key on the Translate screen first.")
    val fixed = cues.map { it.text }.toMutableList()
    val changes = StringBuilder()
    var count = 0
    cues.indices.chunked(40).forEach { batch ->
        if (cancelled()) return ""
        status("Checking line ${batch.first() + 1} of ${cues.size}", batch.first().toFloat() / cues.size)
        val lines = JSONArray()
        batch.forEach { lines.put(cues[it].text) }
        val reply = askModel(
            settings,
            "These subtitle lines were read from video by OCR. Fix only reading mistakes: wrong or missing characters, " +
                "punctuation and spacing. Do not translate, rephrase or merge lines. Reply with only a JSON array of " +
                "exactly ${batch.size} strings.\n$lines",
        )
        val answer = runCatching { JSONArray(reply.substring(reply.indexOf('['), reply.lastIndexOf(']') + 1)) }.getOrNull()
        if (answer == null || answer.length() != batch.size) return@forEach
        batch.forEachIndexed { n, i ->
            val better = answer.getString(n)
            if (better.isNotBlank() && better != cues[i].text) {
                if (count++ < 30) changes.append("${cues[i].text} → $better\n")
                fixed[i] = better
            }
        }
    }
    if (cancelled()) return ""
    val saved = writeSub("${sub.base()}.proofread.srt", toSrt(cues.mapIndexed { i, c -> c.copy(text = fixed[i]) }))
    return "$count lines changed.\n$saved\n\n$changes".trim()
}

private fun ToolRun.sideBySide(): String {
    val original = cuesOf(file("original"))
    val translation = file("translation")
    val cues = cuesOf(translation)
    // Lines are paired by the time they share.
    val matched = cues.map { cue ->
        original.filter { it.startMs < cue.endMs && it.endMs > cue.startMs }
            .filter { minOf(it.endMs, cue.endMs) - maxOf(it.startMs, cue.startMs) > (cue.endMs - cue.startMs) / 3 }
            .joinToString(" ") { it.text }
    }
    PairEditor.open(translation.base(), matched, cues)
    return "Opened the editor."
}

private class Sign(val text: String, val x: Int, val y: Int, val start: Long, var end: Long)

private fun ToolRun.signs(): String {
    val uri = uris("video").firstOrNull() ?: throw IOException("Choose a video.")
    val name = nameOf(uri).substringBeforeLast('.')
    val step = (number("step", 1.0) * 1000).toLong().coerceIn(250, 5000)
    val done = ArrayList<Sign>()
    var active = ArrayList<Sign>()
    var shown = 0L
    OnnxOcr(context).use { ocr ->
        // The bottom quarter is left out: that is where dialogue subtitles sit.
        decodeBand(context, uri, 0f, 0.75f, step, cancelled) { time, frame, duration ->
            val next = ArrayList<Sign>()
            ocr.detect(frame).take(12).forEach { box ->
                val reading = ocr.recognize(frame.crop(box))
                val text = reading.text.trim()
                if (text.length < 2 || reading.confidence < 0.75f) return@forEach
                val x = (box.left + box.right) * 320 / frame.width
                val y = (box.top + box.bottom) * 135 / frame.height
                val same = active.firstOrNull { it.text == text && kotlin.math.abs(it.x - x) < 40 && kotlin.math.abs(it.y - y) < 30 }
                if (same != null) {
                    active.remove(same)
                    same.end = time + step
                    next.add(same)
                } else {
                    next.add(Sign(text, x, y, time, time + step))
                }
            }
            done.addAll(active)
            active = next
            if (System.currentTimeMillis() - shown > 800) {
                shown = System.currentTimeMillis()
                status("Reading signs", if (duration > 0) time.toFloat() / duration else null)
            }
        }
    }
    done.addAll(active)
    if (cancelled()) return ""
    if (done.isEmpty()) throw IOException("No signs or titles were found.")
    val head = toAss(emptyList())
    val events = done.sortedBy { it.start }.joinToString("") {
        "Dialogue: 0,${assTime(it.start)},${assTime(it.end)},Default,,0,0,0,,{\\an5\\pos(${it.x},${it.y})}${it.text.replace("{", "(").replace("}", ")")}\n"
    }
    return "${done.size} signs.\n" + writeSub("$name.signs.ass", head + events)
}

private fun ToolRun.convertSubs(): String {
    val source = file("subtitle")
    val content = readSub(source)
    val cues = when (source.extension.lowercase()) {
        "ttml", "xml", "dfxp" -> ttmlCues(content)
        "ass", "ssa" -> assCues(content)
        else -> parseCues(content)
    }
    if (cues.isEmpty()) throw IOException("No subtitle lines found.")
    val kind = text("to")
    val result = when (kind) {
        "ASS" -> toAss(cues)
        "VTT" -> toVtt(cues)
        "TTML" -> toTtml(cues)
        else -> toSrt(cues)
    }
    return "${cues.size} lines.\n" + writeSub("${source.base()}.${kind.lowercase()}", result)
}

private fun ToolRun.shrinkFonts(): String {
    val source = file("video")
    val info = identify(source)
    val fonts = info.attachments.filter { it.fileName.substringAfterLast('.').lowercase() in listOf("ttf", "otf", "ttc") }
    if (fonts.isEmpty()) throw IOException("This file has no attached fonts.")
    val text = StringBuilder()
    info.tracks.filter { it.type == "subtitles" }.forEachIndexed { i, track ->
        val extracted = File(work, "sub$i.txt")
        status("Reading subtitle ${i + 1}")
        mkvextract(source, "tracks", listOf("${track.id}:${extracted.absolutePath}"))
        text.append(decodeSubtitle(extracted.readBytes()))
    }
    if (text.isEmpty()) throw IOException("There are no text subtitles to say which letters are needed.")
    if (needsShaping(text.toString())) throw IOException("These subtitles use a script that needs the whole font.")
    // Upper and lower case can both be forced by a style.
    val letters = text.toString().let { it + it.uppercase() + it.lowercase() }
    val folder = File(work, "fonts").apply { mkdirs() }
    var before = 0L
    var after = 0L
    val targets = fonts.mapIndexed { i, font -> "${font.extractId}:${File(folder, "$i").absolutePath}" }
    mkvextract(source, "attachments", targets)
    val out = out("${source.base()} small fonts.mkv")
    val args = mutableListOf("-o", out.absolutePath, "--no-attachments", source.absolutePath)
    // Other attachments, such as cover art, are carried over too.
    val others = info.attachments - fonts.toSet()
    val otherFiles = others.indices.map { File(folder, "other$it") }
    if (others.isNotEmpty()) mkvextract(source, "attachments", others.indices.map { "${others[it].extractId}:${otherFiles[it].absolutePath}" })
    fun attach(file: File, name: String, type: String) {
        args += listOf("--attachment-name", name, "--attachment-mime-type", type, "--attach-file", file.absolutePath)
    }
    fonts.forEachIndexed { i, font ->
        status("Shrinking ${font.fileName}", i.toFloat() / fonts.size)
        val file = File(folder, "$i")
        val original = file.readBytes()
        val small = subsetFont(original, letters)?.takeIf { it.size < original.size }
        before += original.size
        after += (small ?: original).size
        small?.let { file.writeBytes(it) }
        attach(file, font.fileName, font.contentType)
    }
    others.forEachIndexed { i, item -> attach(otherFiles[i], item.fileName, item.contentType) }
    mkvmerge(args)
    return "Fonts: ${formatBytes(before)} → ${formatBytes(after)}\n" + keep(out)
}

// ---- picture ----

private fun settings(
    quality: Int = 75, fromUs: Long = 0, toUs: Long = Long.MAX_VALUE,
    mirror: Boolean = false, flip: Boolean = false, delogo: IntArray? = null,
) = EncodeSettings(
    MediaFormat.MIMETYPE_VIDEO_AVC, quality, 0, 4320, IntArray(4), false, 0, null, 0, 1f, fromUs, toUs, mirror, flip, delogo,
)

private fun ToolRun.reencode(source: File, chosen: EncodeSettings, name: String): String {
    val picture = File(work, "video.mp4")
    val start = encodeFiltered(source, picture, chosen, cancelled) { status("Encoding", it) }
    if (cancelled()) return ""
    val out = out(name)
    rejoin(picture, source, start, null, out)
    return keep(out)
}

private fun isKeyframeAt(source: File, atUs: Long): Boolean {
    if (atUs == 0L) return true
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source.absolutePath)
        extractor.selectTrack(extractor.firstTrack("video/") ?: return false)
        extractor.seekTo(atUs + 20_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        return kotlin.math.abs(extractor.sampleTime - atUs) <= 20_000
    } finally {
        extractor.release()
    }
}

private fun ToolRun.exactCut(): String {
    val source = file("video")
    val from = parseClock(text("start")) ?: throw IOException("Write the start as 00:01:30.500")
    val to = parseClock(text("end")) ?: throw IOException("Write the end as 00:02:00.000")
    if (to <= from) throw IOException("The end must be after the start.")
    val range = splitParts(listOf(Span(from, to)))
    val out = out("${source.base()} cut.mkv")
    // A cut that already starts on a keyframe needs no re-encoding at all.
    if (isKeyframeAt(source, from * 1000)) {
        status("Cutting without re-encoding")
        mkvmerge("-o", out.absolutePath, "--split", range, source.absolutePath)
        return "The start is a keyframe, so nothing was re-encoded.\n" + keep(out)
    }
    val picture = File(work, "video.mp4")
    encodeFiltered(source, picture, settings(85, from * 1000, to * 1000), cancelled) { status("Encoding the selection", it) }
    if (cancelled()) return ""
    val rest = File(work, "rest.mka")
    status("Cutting the sound")
    if (identify(source).tracks.any { it.type != "video" }) {
        mkvmerge("-o", rest.absolutePath, "--split", range, "--no-video", source.absolutePath)
    }
    val sound = if (rest.exists()) listOf(rest.absolutePath) else emptyList()
    mkvmerge(listOf("-o", out.absolutePath, picture.absolutePath) + sound)
    return "Cut at the exact frame. The selection was re-encoded to H.264.\n" + keep(out)
}

private fun ToolRun.toSdr(): String {
    val source = file("video")
    if (!probe(source).hdr) throw IOException("This video is not HDR.")
    if (Build.VERSION.SDK_INT < 31) throw IOException("HDR conversion needs Android 12 or later.")
    return reencode(source, settings(80), "${source.base()} SDR.mkv") + "\nThe phone's decoder does the tone mapping, so check the colours."
}

/** Copies the streams into an MP4 that says which way up to show the picture. */
private fun ToolRun.turn(source: File, degrees: Int, out: File) {
    val extractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
        extractor.setDataSource(source.absolutePath)
        val writer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = writer
        val tracks = HashMap<Int, Int>()
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
            tracks[i] = runCatching { writer.addTrack(format) }.getOrElse {
                throw IOException("MP4 cannot hold ${mime.substringAfter('/')}. Convert it first.")
            }
            extractor.selectTrack(i)
        }
        writer.setOrientationHint(degrees)
        writer.start()
        val buffer = java.nio.ByteBuffer.allocate(16 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (!cancelled()) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val key = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            info.set(0, size, extractor.sampleTime.coerceAtLeast(0), key)
            writer.writeSampleData(tracks.getValue(extractor.sampleTrackIndex), buffer, info)
            extractor.advance()
        }
        writer.stop()
    } finally {
        runCatching { muxer?.release() }
        extractor.release()
    }
}

private fun ToolRun.rotate(): String {
    val source = file("video")
    return when (val action = text("turn")) {
        "Mirror left to right", "Flip upside down" -> reencode(
            source, settings(80, mirror = action.startsWith("Mirror"), flip = action.startsWith("Flip")),
            "${source.base()} flipped.mkv",
        ) + "\nMirroring cannot be done without re-encoding."
        else -> {
            val out = out("${source.base()} rotated.mp4")
            status("Rotating")
            turn(source, text("turn").filter { it.isDigit() }.toIntOrNull() ?: 90, out)
            "No re-encoding. Subtitles are not carried into MP4.\n" + keep(out)
        }
    }
}

private fun boxOf(text: String): IntArray? {
    if (text.isBlank()) return null
    val numbers = text.split(',', ' ').filter { it.isNotBlank() }.map { it.toIntOrNull() ?: -1 }
    if (numbers.size != 4 || numbers.any { it < 0 }) throw IOException("Write the logo area as left,top,width,height in pixels.")
    return numbers.toIntArray()
}

private fun ToolRun.seasonClean(): String {
    val videos = files("files")
    val logo = boxOf(text("logo"))
    val intro = on("intro")
    if (!intro && logo == null) throw IOException("Turn on intro removal or give a logo area.")
    if (intro && videos.size < 2) throw IOException("Finding the intro needs at least two episodes.")
    val sounds = if (intro) videos.mapIndexed { i, file -> soundOf(file, "Listening to ${i + 1} of ${videos.size}") } else emptyList()
    val notes = StringBuilder()
    videos.forEachIndexed { i, video ->
        if (cancelled()) return notes.toString()
        var current = video
        var note = ""
        if (intro) {
            val other = if (i + 1 < videos.size) i + 1 else i - 1
            val found = sharedSegment(
                sounds[i].copyOf(minOf(sounds[i].size, TEN_MINUTES)), sounds[other].copyOf(minOf(sounds[other].size, TEN_MINUTES)),
            )?.first
            if (found != null) {
                val cut = File(work, "cut$i.mkv")
                val length = probe(video).durationMs
                status("Removing the intro from ${video.name}")
                mkvmerge("-o", cut.absolutePath, "--split", splitParts(keptParts(listOf(found), length)), video.absolutePath)
                current = cut
                note = "intro ${formatDuration(found.startMs)}–${formatDuration(found.endMs)} removed. "
            } else {
                note = "no intro found. "
            }
        }
        val out = out("${video.base()} clean.mkv")
        if (logo != null) {
            val picture = File(work, "video.mp4")
            val start = encodeFiltered(current, picture, settings(80, delogo = logo), cancelled) { status("Removing the logo: ${video.name}", it) }
            if (cancelled()) return notes.toString()
            rejoin(picture, current, start, null, out)
        } else {
            mkvmerge("-o", out.absolutePath, current.absolutePath)
        }
        notes.append(video.name).append(": ").append(note).append('\n').append(keep(out)).append('\n')
        out.delete()
    }
    return notes.toString().trim()
}

private fun ToolRun.clipMaker(): String {
    val source = file("video")
    val from = parseClock(text("start")) ?: throw IOException("Write the start as 00:01:30")
    val seconds = number("length", 5.0).coerceIn(1.0, 60.0)
    if (text("kind") == "Video clip") {
        val out = out("${source.base()} clip.mkv")
        status("Cutting the clip")
        mkvmerge("-o", out.absolutePath, "--split", splitParts(listOf(Span(from, from + (seconds * 1000).toLong()))), source.absolutePath)
        return "Cut at keyframes, without re-encoding.\n" + keep(out)
    }
    val width = number("width", 360.0).toInt().coerceIn(120, 640)
    val fps = 10
    val count = (seconds.coerceAtMost(15.0) * fps).toInt()
    val out = out("${source.base()}.gif")
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(source.absolutePath)
        out.outputStream().buffered().use { stream ->
            var writer: GifWriter? = null
            var height = 0
            for (i in 0 until count) {
                if (cancelled()) return ""
                status("Frame ${i + 1} of $count", i.toFloat() / count)
                val frame = reader.getFrameAtTime((from + i * 1000L / fps) * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                if (writer == null) {
                    height = (width.toLong() * frame.height / frame.width).toInt()
                    writer = GifWriter(stream, width, height, 100 / fps)
                }
                val scaled = Bitmap.createScaledBitmap(frame, width, height, true)
                val pixels = IntArray(width * height)
                scaled.getPixels(pixels, 0, width, 0, 0, width, height)
                writer.frame(pixels)
            }
            (writer ?: throw IOException("No frames at that time.")).finish()
        }
    } finally {
        runCatching { reader.release() }
    }
    return "${formatBytes(out.length())}\n" + keep(out)
}

// ---- audio ----

private fun ToolRun.spectrogram(): String {
    val source = file("video")
    val size = 2048
    val columns = ArrayList<FloatArray>()
    val block = FloatArray(size)
    var filled = 0
    var sampleRate = 48_000
    var peaks = FloatArray(size / 2) { -200f }
    var skip = 0
    decodeAudio(source, cancelled) { pcm, channels, rate, _ ->
        sampleRate = rate
        var i = 0
        while (i + channels <= pcm.size && columns.size < 4000) {
            if (skip > 0) {
                skip--
            } else {
                block[filled++] = pcm[i] / 32768f
                if (filled == size) {
                    val column = spectrum(block)
                    for (k in peaks.indices) peaks[k] = maxOf(peaks[k], column[k])
                    columns.add(column)
                    filled = 0
                    // One window every eighth of a second is plenty for the picture.
                    skip = maxOf(0, rate / 8 - size)
                }
            }
            i += channels
        }
        status("Analysing", columns.size / 4000f)
        columns.size < 4000
    }
    if (cancelled()) return ""
    if (columns.isEmpty()) throw IOException("No sound could be read.")
    val width = 1200
    val height = 512
    val graph = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val top = peaks.max()
    val colour = FloatArray(3)
    for (x in 0 until width) {
        val column = columns[x * columns.size / width]
        for (y in 0 until height) {
            val level = ((column[(height - 1 - y) * column.size / height] - top + 100) / 100).coerceIn(0f, 1f)
            colour[0] = 260f - 220f * level
            colour[1] = 0.9f
            colour[2] = level
            graph.setPixel(x, y, Color.HSVToColor(colour))
        }
    }
    val cutoff = cutoffHz(peaks, sampleRate)
    val canvas = Canvas(graph)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.WHITE; textSize = 22f }
    val y = height - height * cutoff * 2f / sampleRate
    canvas.drawLine(0f, y, width.toFloat(), y, paint)
    canvas.drawText("%.1f kHz".format(cutoff / 1000.0), 8f, maxOf(22f, y - 6f), paint)
    val out = out("${source.base()} spectrum.png")
    savePng(graph, out)
    show(out)
    val verdict = when {
        cutoff < 16_500 -> "Sound stops early, typical of 128 kb/s or lower, even if the file claims more."
        cutoff < 19_500 -> "Typical of a medium-rate lossy source."
        else -> "Full range: consistent with a high quality source."
    }
    return "Highest frequency: %.1f kHz. $verdict This is a hint, not proof.\n".format(cutoff / 1000.0) + keep(out)
}

private fun ToolRun.silenceTool(): String {
    val source = file("video")
    val sound = soundOf(source, "Listening")
    if (cancelled()) return ""
    val length = sound.size * 10L
    val quiet = silences(sound, number("level", -45.0), (number("shortest", 2.0) * 1000).toLong())
    if (quiet.isEmpty()) return "No silence that long was found."
    val list = quiet.take(40).joinToString("\n") { "${chapterTime(it.startMs)} – ${chapterTime(it.endMs)}" }
    val cut = when (text("action")) {
        "Trim the ends" -> quiet.filter { it.startMs == 0L || it.endMs >= length - 100 }
        "Remove all silence" -> quiet
        else -> return "${quiet.size} silent parts:\n$list"
    }
    if (cut.isEmpty()) return "The file does not start or end with silence."
    val kept = keptParts(cut, length)
    if (kept.isEmpty()) throw IOException("The whole file is silent.")
    if (kept.size > 200) throw IOException("Too many cuts. Raise the shortest silence.")
    val out = out("${source.base()} trimmed.mkv")
    status("Cutting")
    mkvmerge("-o", out.absolutePath, "--split", splitParts(kept), source.absolutePath)
    return "${cut.size} silent parts removed (video cuts land on keyframes).\n" + keep(out)
}

private fun ToolRun.speed(): String {
    val source = file("video")
    val speed = text("speed").removeSuffix("×").toDoubleOrNull() ?: 1.25
    val hasVideo = identify(source).tracks.any { it.type == "video" }
    val sound = File(work, "speed.m4a")
    var stretch: TimeStretch? = null
    var encoder: Packed? = null
    var channelCount = 2
    try {
        decodeAudio(source, cancelled) { pcm, channels, rate, part ->
            val current = stretch ?: TimeStretch(2, 48_000, speed).also {
                stretch = it
                channelCount = channels
                encoder = Packed(sound, false, 48_000, 2, 192_000)
            }
            // Mixed to stereo at 48 kHz, which every phone can encode.
            val frames = pcm.size / channels
            val out = ShortArray((frames.toLong() * 48_000 / rate).toInt() * 2)
            for (i in 0 until out.size / 2) {
                val at = minOf(frames - 1, (i.toLong() * rate / 48_000).toInt()) * channels
                val centre = if (channels >= 6) 0.7f * pcm[at + 2] else 0f
                for (side in 0..1) {
                    val value = pcm[at + minOf(side, channels - 1)] + centre
                    out[i * 2 + side] = value.toInt().coerceIn(-32768, 32767).toShort()
                }
            }
            val done = current.process(out)
            if (done.isNotEmpty()) encoder!!.write(done, false)
            status("Changing the speed", part)
            true
        }
        if (cancelled()) return ""
        (encoder ?: throw IOException("No audio could be read.")).finish()
    } finally {
        encoder?.release()
    }
    if (!hasVideo) {
        val out = out("${source.base()} ${speed}x.m4a")
        sound.copyTo(out)
        return "$channelCount channels in, stereo out.\n" + keep(out)
    }
    // Picture and subtitles keep their frames and only get new times.
    val ratio = "${Math.round(1000 / speed)}/1000"
    val tracks = identify(source).tracks.filter { it.type != "audio" }
    val out = out("${source.base()} ${speed}x.mkv")
    val args = mutableListOf("-o", out.absolutePath, "--no-audio", "--no-chapters")
    tracks.forEach { args += listOf("--sync", "${it.id}:0,$ratio") }
    args += source.absolutePath
    args += sound.absolutePath
    status("Retiming the picture")
    mkvmerge(args)
    return "Speed ${speed}x with the pitch kept. Audio is stereo AAC.\n" + keep(out)
}

// ---- library ----

private fun ToolRun.season(): String {
    val uris = uris("files")
    if (uris.isEmpty()) throw IOException("Choose the episodes of a season.")
    val found = uris.mapIndexed { i, uri ->
        if (cancelled()) return ""
        status("Reading ${i + 1} of ${uris.size}", i.toFloat() / uris.size)
        val source = copy(uri)
        val tracks = identify(source).tracks
        val height = probe(source).height
        source.delete()
        EpisodeFile(
            source.name, height, tracks.firstOrNull { it.type == "video" }?.let { codecKey(it.codecName) }.orEmpty(),
            tracks.filter { it.type == "audio" }.map { it.language ?: "und" },
            tracks.filter { it.type == "subtitles" }.map { it.language ?: "und" },
        )
    }
    return seasonReport(found)
}

/** Size and a hash of the first and last megabyte, read in place. */
private fun ToolRun.fingerprint(uri: Uri): Pair<Long, String> {
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open ${nameOf(uri)}")
    ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
        val channel = stream.channel
        val size = channel.size()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = java.nio.ByteBuffer.allocate(1 shl 20)
        for (start in listOf(0L, maxOf(0L, size - (1 shl 20)))) {
            buffer.clear()
            channel.position(start)
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
            buffer.flip()
            digest.update(buffer)
        }
        return size to digest.digest().joinToString("") { "%02x".format(it) }
    }
}

private fun ToolRun.duplicates(): String {
    val uris = uris("files")
    if (uris.size < 2) throw IOException("Choose two or more files.")
    val prints = uris.mapIndexed { i, uri ->
        status("Checking ${i + 1} of ${uris.size}", i.toFloat() / uris.size)
        nameOf(uri) to fingerprint(uri)
    }
    val same = prints.groupBy { it.second }.values.filter { it.size > 1 }
    val episodes = prints.groupBy { episodeOf(it.first) to templateName("{show}", it.first).lowercase() }
        .filter { it.key.first != null && it.value.map { file -> file.second }.distinct().size > 1 }.values
    val out = StringBuilder()
    same.forEach { group ->
        out.append("Same file (${formatBytes(group[0].second.first)}):\n")
        group.forEach { out.append("  ${it.first}\n") }
    }
    episodes.forEach { group ->
        out.append("Same episode, different files:\n")
        group.forEach { out.append("  ${it.first} (${formatBytes(it.second.first)})\n") }
    }
    return out.toString().trim().ifEmpty { "No duplicates." }
}

private fun ToolRun.server(): String {
    val address = text("address").ifEmpty { throw IOException("Enter the server address.") }
    val user = text("user")
    val password = secret("serverPassword")
    val path = text("path")
    val action = text("action")
    val ftp = text("type") == "FTP"
    fun sizeNote(done: Long, total: Long) = status("${formatBytes(done)} of ${formatBytes(total)}", if (total > 0) done.toFloat() / total else null)
    var last = 0L
    fun moved(total: Long): (Long) -> Unit = { done ->
        if (cancelled()) throw IOException("Cancelled")
        if (System.currentTimeMillis() - last > 500) {
            last = System.currentTimeMillis()
            sizeNote(done, total)
        }
    }
    val host = address.removePrefix("ftp://").trimEnd('/')
    val link = if (ftp) Ftp(host.substringBefore(':'), host.substringAfter(':', "21").toInt(), user, password) else null
    val dav = if (ftp) null else Dav(address, user, password)
    try {
        status("Connecting")
        return when (action) {
            "Download a file" -> {
                if (path.isEmpty()) throw IOException("Enter the file's path.")
                val out = out(sanitizeFileName(path.substringAfterLast('/')))
                out.outputStream().use { to -> link?.download(path, to, moved(0)) ?: dav!!.download(path, to, moved(0)) }
                keep(out)
            }
            "Upload a file" -> {
                val file = file("file")
                val target = (path.trimEnd('/') + "/" + file.name).trimStart('/')
                file.inputStream().use { from ->
                    link?.upload(target, from, moved(file.length())) ?: dav!!.upload(target, from, file.length(), moved(file.length()))
                }
                "Uploaded to $target"
            }
            else -> {
                val entries = link?.list(path) ?: dav!!.list(path)
                entries.sortedWith(compareBy({ !it.folder }, { it.name.lowercase() }))
                    .joinToString("\n") { if (it.folder) "📁 ${it.name}/" else "${it.name}  (${formatBytes(it.size)})" }
                    .ifEmpty { "The folder is empty." }
            }
        }
    } finally {
        link?.close()
    }
}

private fun ToolRun.toDrive(): String {
    val uri = uris("file").firstOrNull() ?: throw IOException("Choose a file first.")
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "file"
    val send = Intent(Intent.ACTION_SEND).setType("*/*").setPackage("com.google.android.apps.docs")
        .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, name)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(name, uri)
    try {
        context.startActivity(send)
    } catch (e: Exception) {
        throw IOException("Google Drive is not installed, or could not be opened.")
    }
    return "Handed $name to the Google Drive app. Choose the folder there."
}

val PRO_TOOLS: List<Tool> = listOf(
    Tool("compat", PLAY, "Will it play?", "Check a file against TVs and players", "Check", listOf(
        input("Video"), choice("device", "Device", "All devices", *DEVICES.map { it.name }.toTypedArray()),
    )) { compatible() },
    Tool("editions", PLAY, "Editions and ordered chapters", "Several cuts in one file, linked endings", "Write", listOf(
        input("Video"),
        line("editions", "One edition per line: Name: 00:00-01:30 Opening; @1 00:00-01:30 Ending", lines = 5),
        Field("linked", "Linked files for @1, @2…", Kind.FILES, optional = true),
        flag("ordered", "Ordered (play only these parts, in this order)", true),
    )) { editions() },
    Tool("skips", PLAY, "Skip markers", "Find intros and credits, add chapters", "Find", listOf(
        many("Two or more episodes of one season"),
    )) { skipMarkers() },
    Tool("append", PLAY, "Append with gap fix", "Join parts without silent gaps", "Join", listOf(
        many("Parts, joined in name order"), choice("mode", "Timing", "Per track (no gaps)", "Per file (keep gaps)"),
    )) { appendFix() },
    Tool("tags", PLAY, "Bulk tag editor", "Titles and tags for many files", "Apply", listOf(
        many("Files"), line("title", "Title template", "{show} - S{s}E{e}"), line("genre", "Genre", optional = true),
        line("year", "Year", optional = true), line("comment", "Comment", optional = true),
        flag("clear", "Remove old tags first"),
    )) { bulkTags() },
    Tool("nfo", PLAY, "NFO for Plex and Jellyfin", "A details file for each video", "Create", listOf(
        many("Videos"), choice("type", "Type", "TV episode", "Movie"), line("show", "Show or film name", optional = true),
        line("year", "Year", optional = true), line("plot", "Description", optional = true, lines = 3),
    )) { nfoFiles() },
    Tool("splitsize", PLAY, "Split by size", "Fit upload limits", "Split", listOf(
        input("Video"), line("size", "Largest part in MB", "1950"),
    )) { splitSize() },

    Tool("transcribe", SUB, "Speech to subtitles", "Sends the sound to your speech service", "Transcribe", listOf(
        input("Video or audio"), line("server", "Service address", "https://api.groq.com/openai/v1"),
        line("model", "Model", "whisper-large-v3"), line("key", "API key (remembered)", optional = true),
        line("language", "Language code, for example ja (optional)", optional = true),
    )) { transcribe() },
    Tool("proof", SUB, "AI proofreading", "Fix OCR mistakes with your AI key", "Proofread", listOf(
        input("Subtitle file", "subtitle"),
    )) { proofread() },
    Tool("sidebyside", SUB, "Side-by-side editor", "Original and translation together", "Open", listOf(
        input("Original subtitles", "original"), input("Translated subtitles", "translation"),
    )) { sideBySide() },
    Tool("signs", SUB, "Signs and titles", "Read on-screen text into positioned .ass", "Extract", listOf(
        input("Video"), choice("step", "Look every", "1 s", "0.5 s", "2 s"),
    )) { signs() },
    Tool("subconvert", SUB, "Subtitle converter", "SRT, ASS, VTT and TTML", "Convert", listOf(
        input("Subtitle file", "subtitle"), choice("to", "Convert to", "SRT", "ASS", "VTT", "TTML"),
    )) { convertSubs() },
    Tool("fontsmall", SUB, "Shrink fonts", "Keep only the letters the subtitles use", "Shrink", listOf(
        input("MKV with fonts"),
    )) { shrinkFonts() },

    Tool("exact", PIC, "Exact trim", "Cut at any frame", "Cut", listOf(
        input("Video"), line("start", "Start", "00:00:10.000"), line("end", "End", "00:01:00.000"),
    )) { exactCut() },
    Tool("sdr", PIC, "HDR to SDR", "For screens without HDR", "Convert", listOf(input("HDR video"))) { toSdr() },
    Tool("rotate", PIC, "Rotate and flip", "Rotate without re-encoding", "Apply", listOf(
        input("Video"), choice("turn", "Change", "Rotate 90°", "Rotate 180°", "Rotate 270°", "Mirror left to right", "Flip upside down"),
    )) { rotate() },
    Tool("seasonclean", PIC, "Season intro and logo remover", "Every episode in one go", "Clean", listOf(
        many("Episodes"), flag("intro", "Remove the intro", true),
        line("logo", "Logo area: left,top,width,height in pixels", optional = true),
    )) { seasonClean() },
    Tool("gif", PIC, "GIF and clip maker", "A short moment to share", "Make", listOf(
        input("Video"), choice("kind", "Make", "GIF", "Video clip"), line("start", "Start", "00:00:10"),
        line("length", "Length in seconds (GIF up to 15)", "5"), choice("width", "GIF width", "360", "240", "480"),
    )) { clipMaker() },

    Tool("spectrum", CHECK, "Spectrogram", "Spot fake high bit rates", "Analyse", listOf(input("Audio or video"))) { spectrogram() },
    Tool("silence", PIC, "Silence finder", "Find, trim or remove silence", "Run", listOf(
        input("Audio or video"), choice("action", "Action", "List only", "Trim the ends", "Remove all silence"),
        line("level", "Quieter than (dB)", "-45"), line("shortest", "For at least (seconds)", "2"),
    )) { silenceTool() },
    Tool("speed", PIC, "Speed change", "Faster or slower, same pitch", "Change", listOf(
        input("Audio or video"), choice("speed", "Speed", "1.25×", "1.1×", "1.5×", "2.0×", "0.75×", "0.9×"),
    )) { speed() },

    Tool("season", LIB, "Season report", "Missing episodes and odd ones out", "Report", listOf(many("Episodes"))) { season() },
    Tool("dupes", LIB, "Duplicate finder", "Same file or same episode twice", "Find", listOf(many("Files"))) { duplicates() },
    Tool("server", LIB, "WebDAV and FTP", "List, download and upload", "Go", listOf(
        choice("type", "Type", "WebDAV", "FTP"), line("address", "Address, for example 192.168.1.5:8080/dav"),
        line("user", "User name", optional = true), line("key", "Password (remembered)", optional = true),
        choice("action", "Action", "List a folder", "Download a file", "Upload a file"),
        line("path", "Folder or file path", optional = true), Field("file", "File to upload", Kind.FILE, optional = true),
    )) { server() },
    Tool("drive", LIB, "Send to Google Drive", "Upload with the Drive app", "Send", listOf(input("File", "file"))) { toDrive() },
)
