// SPDX-License-Identifier: GPL-2.0-or-later
// The tools shown under "All tools".
package com.krish.subextractor

import com.krish.subextractor.core.splitPoints
import com.krish.subextractor.core.keepRanges
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import com.krish.subextractor.core.*
import com.krish.subextractor.engine.MediaInfoProbe
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.model.formatDuration
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.CRC32

private const val SYNC = "Sync and timing"
private const val MUX = "Muxing"
private const val VIDEO = "Video and audio"
private const val SUBS = "Subtitles"
private const val FILES = "Files and sharing"

internal fun video(label: String = "Video") = Field("video", label, Kind.FILE)

internal fun subtitle(key: String = "subtitle", label: String = "Subtitle file") = Field(key, label, Kind.FILE)

internal fun choice(key: String, label: String, vararg options: String) =
    Field(key, label, Kind.CHOICE, options.toList(), options[0])

internal fun File.base() = name.substringBeforeLast('.')

internal fun readSub(file: File) = decodeSubtitle(file.readBytes())

internal fun isAss(file: File) = file.extension.lowercase() in listOf("ass", "ssa")

internal fun cuesOf(file: File): List<Cue> {
    val cues = if (isAss(file)) assCues(readSub(file)) else parseCues(readSub(file))
    if (cues.isEmpty()) throw IOException("No subtitle lines found in ${file.name}. Use .srt, .vtt or .ass.")
    return cues
}

internal fun ToolRun.writeSub(name: String, text: String): String {
    val out = out(name)
    out.writeText(text)
    return "Saved to " + publish(out)
}

private fun signed(ms: Long) = if (ms >= 0) "+$ms ms" else "$ms ms"

private val AUDIO_CODES = mapOf(
    "ja" to "jpn", "en" to "eng", "zh" to "chi", "zho" to "chi", "ko" to "kor", "hi" to "hin",
    "bn" to "ben", "es" to "spa", "fr" to "fre", "de" to "ger", "pt" to "por", "ru" to "rus",
)

internal fun code(language: String) = language.lowercase().substringBefore('-').let { AUDIO_CODES[it] ?: it }

/** "--sync" options that move the audio of [source] by [ms]. */
private fun ToolRun.delayAudio(source: File, ms: Long): List<String> =
    identify(source).tracks.filter { it.type == "audio" }.flatMap { listOf("--sync", "${it.id}:$ms") }

// ---- muxing ----

private fun ToolRun.presetMux(): String {
    val source = file("video")
    val extras = files("extra")
    val info = identify(source)
    val notes = StringBuilder()
    val args = mutableListOf<String>()
    fun choose(type: String, key: String, option: String) {
        val wanted = text(key).split(',', ' ').filter { it.isNotBlank() }.map { code(it) }
        if (wanted.isEmpty()) return
        val tracks = info.tracks.filter { it.type == type }
        val kept = tracks.filter { code(it.language ?: "und") in wanted }
            .sortedBy { wanted.indexOf(code(it.language ?: "und")) }
        if (kept.isEmpty()) {
            if (tracks.isNotEmpty()) notes.append("\nNo ${wanted.joinToString()} $type track found, so all were kept.")
            return
        }
        args += listOf(option, kept.joinToString(",") { it.id.toString() })
        tracks.filter { it in kept }.forEach {
            args += listOf("--default-track-flag", "${it.id}:${if (it == kept.first()) 1 else 0}")
        }
    }
    choose("audio", "audio", "--audio-tracks")
    choose("subtitles", "subs", "--subtitle-tracks")
    val name = templateName(text("name").ifEmpty { "{name}" }, source.name).substringBeforeLast('.') + ".mkv"
    val out = out(name)
    args += source.absolutePath
    for (extra in extras) {
        languageTag(extra.name)?.let { args += listOf("--language", "0:${code(it)}") }
        args += extra.absolutePath
    }
    status("Muxing")
    mkvmerge(listOf("-o", out.absolutePath) + args)
    return "Saved to " + publish(out) + notes
}

/** Fonts inside [video] and the .ass tracks it carries, copied out to the work folder. */
private fun ToolRun.unpack(video: File): Pair<List<File>, List<File>> {
    val info = identify(video)
    val fonts = info.attachments.filter { it.fileName.substringAfterLast('.').lowercase() in listOf("ttf", "otf", "ttc") }
        .map { it.extractId to out("font${it.extractId}_${it.fileName.substringAfterLast('/')}") }
    if (fonts.isNotEmpty()) mkvextract(video, "attachments", fonts.map { "${it.first}:${it.second.absolutePath}" })
    val tracks = info.tracks.filter { it.type == "subtitles" && (it.codec.contains("ASS") || it.codec.contains("SSA") || it.codec.contains("SubStation")) }
        .map { it.id to File(work, "track${it.id}.ass") }
    if (tracks.isNotEmpty()) mkvextract(video, "tracks", tracks.map { "${it.first}:${it.second.absolutePath}" })
    return fonts.map { it.second } to tracks.map { it.second }
}

private fun needed(files: List<File>) = files.flatMap { assFonts(readSub(it)) }.toSet()

private fun namesIn(font: File) = fontNames(font.readBytes()).map { it.lowercase() }

private fun ToolRun.findFonts(): String {
    val source = file("video")
    val subs = files("subtitle")
    val offered = files("fonts")
    val (inside, tracks) = unpack(source)
    val wanted = needed(tracks + subs)
    if (wanted.isEmpty()) throw IOException("No styled (.ass) subtitles found, so no fonts are needed.")
    val have = inside.flatMap { namesIn(it) }.toSet()
    val missing = wanted.filter { it.lowercase() !in have }
    if (missing.isEmpty()) return "All ${wanted.size} fonts are already attached."
    status("Looking for fonts")
    val pool = offered + File("/system/fonts").listFiles().orEmpty()
    val found = LinkedHashMap<String, File>()
    val names = pool.associateWith { namesIn(it) }
    missing.forEach { font -> pool.firstOrNull { font.lowercase() in names.getValue(it) }?.let { found[font] = it } }
    val report = StringBuilder()
    missing.filter { it !in found }.forEach { report.append("\nStill missing: $it") }
    if (found.isEmpty() && subs.isEmpty()) {
        return "None of the missing fonts were found. Pick the font files and run again.$report"
    }
    val out = out(source.base() + ".mkv")
    val args = mutableListOf("-o", out.absolutePath, source.absolutePath)
    subs.forEach { args += it.absolutePath }
    for (font in found.values.distinct()) {
        val type = if (font.extension.lowercase() == "otf") "font/otf" else "font/ttf"
        args += listOf("--attachment-mime-type", type, "--attach-file", font.absolutePath)
    }
    mkvmerge(args)
    return "Attached: ${found.keys.joinToString().ifEmpty { "nothing new" }}\nSaved to ${publish(out)}$report"
}

private fun ToolRun.preCheck(): String {
    val sources = listOf(file("video")) + files("extra")
    status("Checking")
    val infos = sources.map { identify(it) }
    val tracks = infos.flatMapIndexed { i, info ->
        info.tracks.map {
            CheckTrack(it.type, it.codec, it.language ?: languageTag(sources[i].name), it.defaultTrack && info.isMatroska)
        }
    }
    val attachments = infos.sumOf { it.attachments.size }
    val warnings = muxWarnings(tracks, attachments).toMutableList()
    val (fonts, embedded) = unpack(sources[0])
    val wanted = needed(embedded + sources.filter { isAss(it) })
    val have = fonts.flatMap { namesIn(it) }.toSet()
    wanted.filter { it.lowercase() !in have }.forEach { warnings.add("Font not attached: $it") }
    return if (warnings.isEmpty()) "No problems found." else warnings.joinToString("\n") { "• $it" }
}

private fun ToolRun.rename(): String {
    val template = text("name").ifEmpty { throw IOException("Enter a name template.") }
    return uris("files").joinToString("\n") { uri ->
        val old = nameOf(uri)
        val new = templateName(template, old)
        if (new == old) return@joinToString "$old: unchanged"
        val renamed = runCatching { DocumentsContract.renameDocument(context.contentResolver, uri, new) != null }.getOrDefault(false)
        if (renamed) {
            "$old → $new"
        } else {
            // This place does not allow renaming, so a renamed copy is saved instead.
            val copy = copy(uri)
            "$old → copy at " + publish(copy, new).also { copy.delete() }
        }
    }.ifEmpty { throw IOException("Choose files first.") }
}

// ---- sync ----

private fun ToolRun.autoSync(): String {
    val source = file("video")
    val sub = file("subtitle")
    val cues = cuesOf(sub)
    status("Listening to the video")
    val sound = loudness(source, cancelled, { status("Listening to the video", it) })
    status("Matching speech")
    // Subtitles made for another frame rate also drift, so those rates are tried too.
    val plain = 1.0 to subtitleOffset(sound, cues)
    val others = listOf(25 / 23.976, 23.976 / 25, 24 / 23.976, 23.976 / 24).map { factor ->
        factor to subtitleOffset(sound, cues.map { it.copy(startMs = (it.startMs * factor).toLong(), endMs = (it.endMs * factor).toLong()) })
    }
    val best = others.maxBy { it.second.score }.takeIf { it.second.score > plain.second.score * 1.15 } ?: plain
    val (factor, match) = best
    if (match.score < 0.05) throw IOException("The speech could not be matched. Check that the subtitles belong to this video.")
    val fixed = retime(readSub(sub), sub.extension, factor, match.offsetMs)
    val note = if (factor == 1.0) "" else "\nFrame rate corrected (×%.4f).".format(factor)
    return "Shifted ${signed(match.offsetMs)}.$note\n" + writeSub("${sub.base()}.synced.${sub.extension}", fixed)
}

private fun ToolRun.findDelay(): String {
    val reference = file("video")
    val other = file("other")
    status("Listening to the first file")
    val a = loudness(reference, cancelled, { status("Listening to the first file", it) })
    status("Listening to the second file")
    val b = loudness(other, cancelled, { status("Listening to the second file", it) })
    val match = audioOffset(a, b)
    if (match.score < 0.15) throw IOException("The two sounds do not match closely enough.")
    val message = "The second file is ${signed(match.offsetMs)} compared with the first.\n" +
        "Use a delay of ${signed(-match.offsetMs)} on its audio and subtitles."
    if (!on("add")) return message
    status("Muxing")
    val out = out(reference.base() + " (added audio).mkv")
    mkvmerge(
        listOf("-o", out.absolutePath, reference.absolutePath, "--no-video", "--no-subtitles", "--no-chapters") +
            delayAudio(other, -match.offsetMs) + other.absolutePath,
    )
    return "$message\nSaved to ${publish(out)}"
}

private fun ToolRun.frameRate(): String {
    val sub = file("subtitle")
    val (from, to) = text("rate").split(" to ").map { it.toDouble() }
    val shift = text("shift").ifEmpty { "0" }.toLongOrNull() ?: throw IOException("The shift must be a number of milliseconds.")
    // The same frame at a faster rate comes up sooner.
    return writeSub("${sub.base()}.${text("rate").replace(" ", "")}.${sub.extension}", retime(readSub(sub), sub.extension, from / to, shift))
}

// ---- video and audio ----

private fun ToolRun.trim(): String {
    val source = file("video")
    val value = text("value").replace(" ", "")
    if (value.isEmpty()) throw IOException("Enter the times.")
    val split = when (text("mode")) {
        "Keep one part" -> "parts:" + (keepRanges(text("value")) ?: throw IOException("Enter a start and an end, like 00:00:01-00:00:13."))
        "Every N minutes" -> "duration:${(value.toDoubleOrNull() ?: throw IOException("Enter a number of minutes.")).times(60).toInt()}s"
        else -> "timestamps:" + (splitPoints(value) ?: throw IOException("Enter times like 00:10:00,00:20:00."))
    }
    val out = out("${source.base()} cut.mkv")
    status("Cutting")
    mkvmerge("-o", out.absolutePath, "--split", split, source.absolutePath)
    val parts = out.parentFile!!.listFiles().orEmpty().sortedBy { it.name }
    if (parts.isEmpty()) throw IOException("Nothing was cut. Check the times.")
    return "Cuts fall on keyframes.\n" + parts.joinToString("\n") { "Saved to " + publish(it) }
}

private fun ToolRun.join(): String {
    val parts = files("files").sortedBy { it.name.lowercase() }
    if (parts.size < 2) throw IOException("Choose at least two files.")
    val out = out("${parts[0].base()} joined.mkv")
    val args = mutableListOf("-o", out.absolutePath, parts[0].absolutePath)
    parts.drop(1).forEach { args += listOf("+", it.absolutePath) }
    status("Joining")
    mkvmerge(args)
    return "Joined in this order:\n${parts.joinToString("\n") { it.name }}\nSaved to ${publish(out)}"
}

internal fun frames(context: Context, file: File, count: Int): List<Pair<Long, Bitmap>> {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, Uri.fromFile(file))
        val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        (1..count).mapNotNull { i ->
            val time = length * i / (count + 1)
            retriever.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { time to it }
        }
    } finally {
        runCatching { retriever.release() }
    }
}

internal fun sheet(rows: List<List<Pair<String, Bitmap>>>, cell: Int): Bitmap {
    val first = rows.first().first().second
    val height = cell * first.height / first.width
    val columns = rows.maxOf { it.size }
    val out = Bitmap.createBitmap(columns * cell, rows.size * height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.BLACK)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = cell / 20f
        setShadowLayer(4f, 0f, 0f, Color.BLACK)
    }
    rows.forEachIndexed { y, row ->
        row.forEachIndexed { x, (label, picture) ->
            val scaled = Bitmap.createScaledBitmap(picture, cell, height, true)
            canvas.drawBitmap(scaled, (x * cell).toFloat(), (y * height).toFloat(), null)
            canvas.drawText(label, x * cell + 8f, (y + 1) * height - 8f, text)
        }
    }
    return out
}

internal fun savePng(bitmap: Bitmap, file: File) = file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }

private fun ToolRun.samples(): String {
    val source = file("video")
    val columns = text("grid").substringBefore('x').toInt()
    val rows = text("grid").substringAfter('x').toInt()
    status("Taking screenshots")
    val shots = frames(context, source, columns * rows).map { (ms, picture) -> formatDuration(ms) to picture }
    if (shots.isEmpty()) throw IOException("This phone cannot read pictures from this video.")
    val grid = out("${source.base()} screenshots.png")
    savePng(sheet(shots.chunked(columns), 480), grid)
    var report = "Saved to " + publish(grid)
    val seconds = text("seconds").toIntOrNull() ?: 0
    if (seconds > 0) {
        val length = identify(source).durationMs ?: 0L
        val start = (length * 3 / 10).coerceAtLeast(0)
        val out = out("${source.base()} sample.mkv")
        status("Cutting the sample")
        mkvmerge("-o", out.absolutePath, "--split", "parts:${clock(start)}-${clock(start + seconds * 1000)}", source.absolutePath)
        report += "\nSaved to " + publish(out)
    }
    return report
}

/** Puts a freshly encoded picture together with the sound and subtitles of [source]. */
internal fun ToolRun.rejoin(
    picture: File, source: File, start: Pair<Long, Boolean>, audio: File?, out: File,
) {
    val (startUs, hidden) = start
    val args = mutableListOf("-o", out.absolutePath)
    if (!hidden && startUs >= 1000) args += listOf("--sync", "0:${startUs / 1000}")
    args += picture.absolutePath
    args += "--no-video"
    var sound = audio
    // A hidden MP4 lead-in was cut from the picture, so the sound is cut the same way.
    if (hidden && sound == null && identify(source).tracks.any { it.type == "audio" }) {
        val trimmed = File(work, "audio.mka")
        com.krish.subextractor.engine.ToolEngine.trimAudio(source.absolutePath, trimmed.absolutePath)
            ?.let { throw IOException("Could not cut the sound: $it") }
        sound = trimmed
    }
    if (sound != null) args += "--no-audio"
    args += source.absolutePath
    sound?.let { args += it.absolutePath }
    status("Adding the sound back")
    mkvmerge(args)
}

private fun clock(ms: Long) = "%02d:%02d:%02d.%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

/** Thirty seconds from about a third of the way in, starting on a keyframe. Returns the clip and its start. */
internal fun ToolRun.testClip(source: File): Pair<File, Long> {
    val length = identify(source).durationMs ?: 0L
    var start = 0L
    if (length > 40_000) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source.absolutePath)
            (0 until extractor.trackCount)
                .firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                ?.let {
                    extractor.selectTrack(it)
                    extractor.seekTo(length * 300, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    start = (extractor.sampleTime / 1000).coerceAtLeast(0)
                }
        } finally {
            extractor.release()
        }
    }
    val folder = File(work, "clip").apply { mkdirs() }
    status("Cutting a 30 second test")
    mkvmerge("-o", File(folder, "clip.mkv").absolutePath, "--split", "parts:${clock(start)}-${clock(start + 30_000)}", source.absolutePath)
    val clip = folder.listFiles()?.firstOrNull() ?: throw IOException("Could not cut the test clip.")
    return clip to start
}

private fun ToolRun.compress(): String {
    var source = file("video")
    val fullName = source.base()
    val target = (text("size").toDoubleOrNull() ?: throw IOException("Enter the size in MB.")) * 1_000_000
    val seconds = (identify(source).durationMs ?: 0L) / 1000.0
    if (seconds <= 0) throw IOException("The length of this video is unknown.")
    if (target >= source.length()) throw IOException("The file is already ${formatBytes(source.length())}.")
    val total = target * 8 / seconds * 0.97
    val audioRate = if (total > 900_000) 128_000 else 64_000
    val videoRate = (total - audioRate).toInt()
    if (videoRate < 100_000) throw IOException("That size is too small for a video this long.")
    val height = when {
        videoRate < 500_000 -> 360
        videoRate < 1_200_000 -> 480
        videoRate < 2_800_000 -> 720
        else -> 1080
    }
    val test = on("test")
    if (test) source = testClip(source).first
    val audio = if (identify(source).tracks.any { it.type == "audio" }) {
        File(work, "small.m4a").also { out ->
            transcodeAudio(source, out, false, audioRate, cancelled) { status("Shrinking the sound", it) }
        }
    } else null
    if (cancelled()) return ""
    val picture = File(work, "video.mp4")
    val start = transcodeVideo(source, picture, videoRate, height, emptyList(), 0f, cancelled) { status("Compressing", it) }
    if (cancelled()) return ""
    val out = out("$fullName ${text("size")}MB${if (test) " test" else ""}.mkv")
    rejoin(picture, source, start, audio, out)
    return "Result: ${formatBytes(out.length())} (phone encoders are only roughly exact).\nSaved to ${publish(out)}"
}

private fun ToolRun.burn(): String {
    var source = file("video")
    var cues = cuesOf(file("subtitle"))
    val fullName = source.base()
    val test = on("test")
    if (test) {
        val (clip, start) = testClip(source)
        source = clip
        cues = shiftCues(cues, -start)
    }
    val scale = when (text("size")) {
        "Small" -> 0.04f
        "Large" -> 0.07f
        else -> 0.055f
    }
    val picture = File(work, "video.mp4")
    val start = transcodeVideo(source, picture, null, 2160, cues, scale, cancelled) { status("Burning subtitles", it) }
    if (cancelled()) return ""
    val out = out("$fullName (hardsub${if (test) " test" else ""}).mkv")
    rejoin(picture, source, start, null, out)
    return "Saved to " + publish(out)
}

// ---- subtitles ----

private fun ToolRun.clean(): String {
    val sub = file("subtitle")
    val rules = CleanRules(text("find"), text("replace"), on("regex"), on("ads"), on("hearing"))
    val cues = cuesOf(sub)
    val cleaned = cleanSubtitles(cues, rules)
    val changed = cues.size - cleaned.size
    val note = "$changed lines removed, ${cleaned.size} kept."
    // Editing only what is spoken keeps the styles of an .ass file.
    val text = if (isAss(sub)) {
        val doc = parseSubtitle(readSub(sub), sub.extension)
        doc.render(doc.texts.map { line -> cleanSubtitles(listOf(Cue(0, 1, line)), rules).firstOrNull()?.text ?: "" })
    } else {
        toSrt(cleaned)
    }
    val extension = if (isAss(sub)) sub.extension else "srt"
    return (if (isAss(sub)) "Cleaned.\n" else "$note\n") + writeSub("${sub.base()}.clean.$extension", text)
}

private fun ToolRun.dual(): String {
    val top = file("subtitle")
    val bottom = file("second")
    return writeSub("${top.base()}.dual.srt", toSrt(dualCues(cuesOf(top), cuesOf(bottom))))
}

private fun ToolRun.glossary(): String {
    val entries = parseGlossary(text("names"))
    context.getSharedPreferences("settings", 0).edit()
        .putString("glossary", entries.joinToString("\n") { "${it.first}=${it.second}" }).apply()
    return if (entries.isEmpty()) "The glossary is now empty." else "${entries.size} names saved. Translations will use them."
}

private fun ToolRun.pictureSubs(): String {
    val picked = files("subtitle")
    var source = picked.firstOrNull { it.extension.lowercase() in listOf("sup", "mkv", "mks", "idx", "sub") }
        ?: picked.firstOrNull() ?: throw IOException("Choose a file first.")
    val base = source.base()
    var type = source.extension.lowercase()
    var pair: Pair<File, File>? = null
    if (type == "idx" || type == "sub") {
        val idx = picked.firstOrNull { it.extension.equals("idx", true) }
        val sub = picked.firstOrNull { it.extension.equals("sub", true) }
        if (idx == null || sub == null) throw IOException("DVD subtitles need both files: .idx and .sub.")
        pair = idx to sub
    } else if (type != "sup") {
        val tracks = identify(source).tracks.filter { it.type == "subtitles" }
        val track = tracks.firstOrNull { it.codec.contains("PGS") || it.codec.contains("VobSub", true) }
            ?: throw IOException("No picture subtitle track found.")
        type = if (track.codec.contains("PGS")) "sup" else "idx"
        val extracted = File(work, if (type == "sup") "track.sup" else "track.sub")
        status("Extracting the track")
        mkvextract(source, "tracks", listOf("${track.id}:${extracted.absolutePath}"))
        if (type == "sup") source = extracted else pair = File(work, "track.idx") to extracted
    }
    if ((pair?.second ?: source).length() > 120_000_000) throw IOException("This subtitle file is too large.")
    val images = pair?.let { parseVobSub(it.first.readText(), it.second.readBytes()) } ?: parsePgs(source.readBytes())
    if (images.isEmpty()) throw IOException("No pictures found in this subtitle file.")
    val cues = ArrayList<Cue>()
    OnnxOcr(context).use { ocr ->
        images.forEachIndexed { i, image ->
            if (cancelled()) return ""
            status("Reading line ${i + 1} of ${images.size}", i.toFloat() / images.size)
            // A dark margin around the text helps the reader find it.
            val pad = 24
            val frame = RgbImage(maxOf(320, image.width + pad * 2), image.height + pad * 2)
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    val g = image.gray[y * image.width + x].toInt() and 255
                    frame.pixels[(y + pad) * frame.width + x + pad] = (g shl 16) or (g shl 8) or g
                }
            }
            val readings = ocr.detect(frame).sortedWith(compareBy({ it.top }, { it.left }))
                .map { ocr.recognize(frame.crop(it)) }
                .filter { it.text.isNotBlank() }
            if (readings.isNotEmpty()) {
                val text = readings.joinToString("\n") { it.text }
                cues.add(Cue(image.startMs, image.endMs, text, readings.minOf { it.confidence }))
            }
        }
    }
    if (cues.isEmpty()) throw IOException("No text could be read.")
    val out = out("$base.srt")
    val text = toSrt(cues)
    out.writeText(text)
    val saved = publishFile(context, out, out.name)
    Doubts.save(context, saved.uri, cues)
    History.add(context, Entry(System.currentTimeMillis(), out.name, System.currentTimeMillis(), "${cues.size} lines from pictures", saved.uri, null), null)
    return "${cues.size} lines read. Fix mistakes from History → Edit.\nSaved to ${saved.place}/${out.name}"
}

// ---- files ----

private fun ToolRun.play(): String {
    val source = uris("video").firstOrNull() ?: throw IOException("Choose a video first.")
    val cues = uris("subtitle").firstOrNull()?.let { cuesOf(copy(it)) }.orEmpty()
    Player.open(source.toString(), emptyMap(), cues)
    return "Opened in the player."
}

private fun ToolRun.upload(): String {
    val source = file("file")
    val prefs = context.getSharedPreferences("settings", 0)
    fun sent(done: Long) = status("Uploading ${formatBytes(done)} of ${formatBytes(source.length())}", done.toFloat() / maxOf(1, source.length()))
    return when (text("host")) {
        "GoFile" -> "Link:\n" + uploadGofile(source, source.name, cancelled, ::sent)
        "Pixeldrain" -> {
            val key = text("key").ifEmpty { prefs.getString("pixeldrainKey", "")!! }
            if (key.isEmpty()) throw IOException("Pixeldrain needs your API key (pixeldrain.com → account → API keys).")
            prefs.edit().putString("pixeldrainKey", key).apply()
            "Link:\n" + uploadPixeldrain(source, source.name, key, cancelled, ::sent)
        }
        else -> {
            val token = text("key").ifEmpty { prefs.getString("botToken", "")!! }
            val chat = text("chat")
            if (token.isEmpty() || chat.isEmpty()) throw IOException("Enter your bot token and the chat or channel id.")
            prefs.edit().putString("botToken", token).apply()
            val server = text("server")
            if (server.isNotEmpty() && !server.startsWith("http")) throw IOException("The server address must start with http:// or https://.")
            sendToTelegram(source, token, chat, server, text("caption"), ::sent)
        }
    }
}

internal fun ToolRun.report(source: File): String {
    val report = MediaInfoProbe.read(source.absolutePath, source.name) ?: throw IOException("MediaInfo could not read ${source.name}.")
    return report.sections.joinToString("\n\n") { section ->
        section.title + "\n" + section.fields.joinToString("\n") { "${it.label.padEnd(32)}: ${it.value}" }
    }
}

private fun ToolRun.mediaInfo(): String {
    val source = file("video")
    val text = report(source)
    val out = out("${source.base()} mediainfo.txt")
    out.writeText(text)
    return "Saved to ${publish(out)}\n\n$text"
}

private fun ToolRun.checksum(): String {
    val source = file("file")
    val crc = CRC32()
    val sha = if (text("kind") == "SHA-256") MessageDigest.getInstance("SHA-256") else null
    source.inputStream().use { input ->
        val buffer = ByteArray(1 shl 18)
        var done = 0L
        while (true) {
            if (cancelled()) return ""
            val n = input.read(buffer)
            if (n < 0) break
            sha?.update(buffer, 0, n) ?: crc.update(buffer, 0, n)
            done += n
            status("Checking", done.toFloat() / maxOf(1, source.length()))
        }
    }
    val value = sha?.digest()?.joinToString("") { "%02x".format(it) } ?: "%08X".format(crc.value)
    // Release names often carry their CRC, as in "[1A2B3C4D]".
    val expected = text("expected").ifEmpty {
        if (sha == null) Regex("""\[([0-9A-Fa-f]{8})]""").find(source.name)?.groupValues?.get(1).orEmpty() else ""
    }
    val verdict = when {
        expected.isEmpty() -> ""
        expected.equals(value, ignoreCase = true) -> "\nMatches. The file is intact."
        else -> "\nDOES NOT match the expected $expected."
    }
    return "${text("kind")}: $value$verdict"
}

private fun ToolRun.compare(): String {
    val both = listOf(file("video"), file("other"))
    val lines = StringBuilder()
    both.forEachIndexed { i, source ->
        val info = identify(source)
        val ms = info.durationMs ?: 0L
        lines.append("${"AB"[i]}: ${source.name}\n")
        lines.append("  ${formatBytes(source.length())}, ${formatDuration(ms)}")
        if (ms > 0) lines.append(", %.2f Mb/s".format(source.length() * 8.0 / ms / 1000))
        lines.append('\n')
        info.tracks.forEach {
            val size = it.properties["pixel_dimensions"]?.let { d -> " $d" }.orEmpty()
            lines.append("  ${it.type}: ${it.codecName.ifEmpty { it.codec }}$size ${it.language ?: ""}\n")
        }
        lines.append('\n')
    }
    status("Taking screenshots")
    val shots = both.map { frames(context, it, 3) }
    val rows = (0 until minOf(shots[0].size, shots[1].size)).map { i ->
        listOf("A ${formatDuration(shots[0][i].first)}" to shots[0][i].second, "B ${formatDuration(shots[1][i].first)}" to shots[1][i].second)
    }
    if (rows.isNotEmpty()) {
        val out = out("comparison.png")
        savePng(sheet(rows, 960), out)
        lines.append("Pictures saved to " + publish(out))
    }
    return lines.toString()
}

private val BASE_TOOLS: List<Tool> = listOf(
    Tool("preset", MUX, "Mux with a preset", "Keep the languages you like, in one tap", "Mux", listOf(
        video(), Field("extra", "Extra audio or subtitles", Kind.FILES, optional = true),
        Field("audio", "Audio languages to keep", Kind.TEXT, default = "jpn"),
        Field("subs", "Subtitle languages to keep", Kind.TEXT, default = "eng"),
        Field("name", "Output name", Kind.TEXT, default = "{name}"),
    )) { presetMux() },
    Tool("fonts", MUX, "Font finder", "Attach the fonts styled subtitles need", "Find and attach", listOf(
        video(), Field("subtitle", "Extra .ass files", Kind.FILES, optional = true),
        Field("fonts", "Your font files (.ttf, .otf)", Kind.FILES, optional = true),
    )) { findFonts() },
    Tool("check", MUX, "Pre-mux check", "Missing fonts, languages and default flags", "Check", listOf(
        video(), Field("extra", "Files to be added", Kind.FILES, optional = true),
    )) { preCheck() },
    Tool("rename", MUX, "Rename by template", "{show} {s} {e} {res} {name}", "Rename", listOf(
        Field("files", "Files", Kind.FILES),
        Field("name", "Template", Kind.TEXT, default = "{show} - S{s}E{e} [{res}]"),
    )) { rename() },
    Tool("sync", SYNC, "Auto sync subtitles", "Line them up with the speech", "Sync", listOf(
        video(), subtitle(),
    )) { autoSync() },
    Tool("delay", SYNC, "Audio delay finder", "Compare two releases", "Find delay", listOf(
        video("Reference video"), Field("other", "Other release or audio", Kind.FILE),
        Field("add", "Add its audio to the reference video", Kind.TOGGLE),
    )) { findDelay() },
    Tool("fps", SYNC, "Frame rate fix", "23.976, 24 and 25 fps", "Convert", listOf(
        subtitle(),
        choice("rate", "Made for → video is", "23.976 to 25", "25 to 23.976", "24 to 23.976", "23.976 to 24", "25 to 24", "24 to 25"),
        Field("shift", "Extra shift in ms", Kind.TEXT, default = "0"),
    )) { frameRate() },
    Tool("trim", VIDEO, "Trim and split", "No re-encoding, cuts at keyframes", "Cut", listOf(
        video(), choice("mode", "Mode", "Keep one part", "Every N minutes", "At these times"),
        Field("value", "Start-end, minutes, or split times", Kind.TEXT),
    )) { trim() },
    Tool("join", VIDEO, "Join files", "Parts or episodes, in name order", "Join", listOf(
        Field("files", "Files with the same codecs", Kind.FILES),
    )) { join() },
    Tool("samples", VIDEO, "Sample and screenshots", "Grid picture and a short clip", "Make", listOf(
        video(), choice("grid", "Grid", "3x3", "3x4", "4x4", "2x3"),
        Field("seconds", "Sample length in seconds (0 for none)", Kind.TEXT, default = "30"),
    )) { samples() },
    Tool("compress", VIDEO, "Compress to size", "For example 500 MB", "Compress", listOf(
        video(), Field("size", "Target size in MB", Kind.TEXT, default = "500"),
        Field("test", "Test on 30 seconds first", Kind.TOGGLE),
    )) { compress() },
    Tool("burn", VIDEO, "Burn in subtitles", "Draw them onto the picture", "Burn", listOf(
        video(), subtitle(), choice("size", "Text size", "Medium", "Small", "Large"),
        Field("test", "Test on 30 seconds first", Kind.TOGGLE),
    )) { burn() },
    Tool("clean", SUBS, "Find and clean", "Replace text, remove ads", "Clean", listOf(
        subtitle(), Field("find", "Find", Kind.TEXT, optional = true),
        Field("replace", "Replace with", Kind.TEXT, optional = true),
        Field("regex", "Find is a regular expression", Kind.TOGGLE),
        Field("ads", "Remove advert lines", Kind.TOGGLE, default = "true"),
        Field("hearing", "Remove [sounds] and speaker names", Kind.TOGGLE),
    )) { clean() },
    Tool("dual", SUBS, "Two languages", "One line above the other", "Combine", listOf(
        subtitle(label = "Top language"), subtitle("second", "Bottom language"),
    )) { dual() },
    Tool("glossary", SUBS, "Name glossary", "Same names in every episode", "Save", listOf(
        Field("names", "One per line: original=translation", Kind.TEXT, optional = true, lines = 8),
    )) { glossary() },
    Tool("pgs", SUBS, "Picture subtitles to .srt", "Blu-ray PGS and DVD VobSub", "Read", listOf(
        Field("subtitle", ".sup, MKV, or .idx with .sub", Kind.FILES),
    )) { pictureSubs() },
    Tool("play", FILES, "Player", "Preview a video with subtitles", "Play", listOf(
        video(), Field("subtitle", "Subtitle file", Kind.FILE, optional = true),
    )) { play() },
    Tool("upload", FILES, "Upload", "GoFile, Pixeldrain or Telegram", "Upload", listOf(
        Field("file", "File", Kind.FILE), choice("host", "Send to", "GoFile", "Pixeldrain", "Telegram"),
        Field("key", "Pixeldrain key or bot token (remembered)", Kind.TEXT, optional = true),
        Field("chat", "Telegram chat or @channel", Kind.TEXT, optional = true),
        Field("server", "Telegram: your local Bot API server (for files up to 2 GB)", Kind.TEXT, optional = true),
        Field("caption", "Telegram caption: {name} {part} {size} {crc32}", Kind.TEXT, default = "{name} {part}", optional = true),
    )) { upload() },
    Tool("mediainfo", FILES, "MediaInfo report", "Copy or share the full details", "Read", listOf(
        video("File"),
    )) { mediaInfo() },
    Tool("checksum", FILES, "Checksum", "CRC32 or SHA-256", "Verify", listOf(
        Field("file", "File", Kind.FILE), choice("kind", "Type", "CRC32", "SHA-256"),
        Field("expected", "Expected value", Kind.TEXT, optional = true),
    )) { checksum() },
    Tool("compare", FILES, "Compare releases", "Bitrate, tracks and picture", "Compare", listOf(
        video("Release A"), Field("other", "Release B", Kind.FILE),
    )) { compare() },
)

val TOOLS: List<Tool> by lazy { BASE_TOOLS + STUDIO_TOOLS + PRO_TOOLS + PACK_TOOLS + POWER_TOOLS }
