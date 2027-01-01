// SPDX-License-Identifier: GPL-2.0-or-later
// Keyframe screenshots with subtitles, and everything a release page needs from one video.
package com.krish.subextractor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.krish.subextractor.core.Cue
import com.krish.subextractor.core.shotTargets
import com.krish.subextractor.core.subtitleChoice
import com.krish.subextractor.core.trackExtension
import com.krish.subextractor.engine.TrackInfo
import com.krish.subextractor.model.formatDuration
import java.io.File
import java.io.IOException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private fun Bitmap.withLine(text: String): Bitmap {
    val picture = copy(Bitmap.Config.ARGB_8888, true)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = picture.height * 0.055f }
    fun layout(p: TextPaint) = StaticLayout.Builder.obtain(text, 0, text.length, p, picture.width * 9 / 10)
        .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
    val fill = layout(TextPaint(paint).apply { color = Color.WHITE })
    val edge = layout(TextPaint(paint).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = paint.textSize / 8
    })
    val canvas = Canvas(picture)
    canvas.translate(picture.width / 20f, (picture.height - fill.height - picture.height / 25f).coerceAtLeast(0f))
    edge.draw(canvas)
    fill.draw(canvas)
    return picture
}

/** A subtitle track of [source] as timed lines. */
private fun ToolRun.trackCues(source: File, track: TrackInfo): List<Cue> {
    val extension = trackExtension("subtitles", track.codec)
    if (extension !in listOf("srt", "ass", "vtt")) {
        throw IOException("That subtitle track is made of pictures. Choose a text track or a subtitle file.")
    }
    val out = File(work, "shots.$extension")
    mkvextract(source, "tracks", listOf("${track.id}:${out.absolutePath}"))
    return cuesOf(out)
}

/** The video as Matroska, which the extraction tools need. */
private fun ToolRun.asMatroska(source: File): File {
    if (identify(source).isMatroska) return source
    status("Preparing the file")
    val out = File(work, "source.mkv")
    mkvmerge("-o", out.absolutePath, source.absolutePath)
    return out
}

private fun ToolRun.shotCues(source: File): Pair<List<Cue>, String> {
    uris("subtitle").firstOrNull()?.let { return cuesOf(copy(it)) to "with your subtitle file" }
    val wanted = text("track")
    if (wanted.equals("none", true)) return emptyList<Cue>() to "without subtitles"
    val matroska = asMatroska(source)
    val tracks = identify(matroska).subtitleTracks
    if (tracks.isEmpty() && (wanted.isEmpty() || wanted == "1")) return emptyList<Cue>() to "without subtitles (the video has none)"
    val index = subtitleChoice(wanted, tracks.map { listOfNotNull(it.language, it.languageIetf) })
        ?: throw IOException(
            "No subtitle track \"$wanted\". This video has: " +
                tracks.mapIndexed { i, t -> "${i + 1} ${t.displayLanguage}" }.joinToString().ifEmpty { "none" },
        )
    val track = tracks[index]
    return trackCues(matroska, track) to "with subtitle track ${index + 1} (${track.displayLanguage})"
}

/**
 * Full-size pictures taken on keyframes, spread over the video. Where subtitles are chosen, a
 * nearby keyframe with a line on screen is preferred.
 */
private fun ToolRun.keyframeShots(source: File, cues: List<Cue>, count: Int): List<File> {
    val extractor = MediaExtractor()
    val retriever = MediaMetadataRetriever()
    val made = ArrayList<File>()
    try {
        extractor.setDataSource(source.absolutePath)
        extractor.selectTrack(extractor.firstTrack("video/") ?: throw IOException("No video track."))
        retriever.setDataSource(context, Uri.fromFile(source))
        val length = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        val used = HashSet<Long>()
        fun line(us: Long) = cues.filter { us / 1000 >= it.startMs && us / 1000 < it.endMs }
        val targets = shotTargets(length, count)
        targets.forEachIndexed { i, target ->
            if (cancelled()) return made
            status("Screenshot ${i + 1} of ${targets.size}", i.toFloat() / targets.size)
            extractor.seekTo(target * 1000, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            var time = extractor.sampleTime.coerceAtLeast(0)
            if (cues.isNotEmpty()) {
                var at = time
                var tries = 0
                while (line(at).isEmpty() && tries++ < 20) {
                    extractor.seekTo(at + 1, MediaExtractor.SEEK_TO_NEXT_SYNC)
                    val next = extractor.sampleTime
                    if (next <= at) break
                    at = next
                }
                if (line(at).isNotEmpty()) time = at
            }
            if (!used.add(time)) return@forEachIndexed
            val frame = retriever.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return@forEachIndexed
            val text = line(time).joinToString("\n") { it.text }
            val stamp = formatDuration(time / 1000).replace(':', '.')
            val file = out("${source.base()} shot ${"%02d".format(made.size + 1)} at $stamp.png")
            savePng(if (text.isEmpty()) frame else frame.withLine(text), file)
            made.add(file)
        }
    } finally {
        extractor.release()
        runCatching { retriever.release() }
    }
    return made
}

private fun ToolRun.shotCount() = text("count").substringBefore(' ').toIntOrNull() ?: 4

private fun ToolRun.screenshots(): String {
    val source = file("video")
    val (cues, how) = shotCues(source)
    val shots = keyframeShots(source, cues, shotCount())
    if (cancelled()) return ""
    if (shots.isEmpty()) throw IOException("This phone cannot read pictures from this video.")
    show(shots.first())
    val saved = shots.joinToString("\n") { publish(it) }
    return "${shots.size} screenshots $how.\nSaved to:\n$saved"
}

private fun safe(text: String) = text.replace(Regex("[^A-Za-z0-9_-]"), "").take(12).ifEmpty { "und" }

private fun ToolRun.releasePack(): String {
    val source = file("video")
    val matroska = asMatroska(source)
    val info = identify(matroska)
    val files = ArrayList<Pair<String, File>>()
    val notes = ArrayList<String>()
    val folder = File(work, "pack").apply { mkdirs() }

    val subtitles = info.subtitleTracks.map { track ->
        val extension = trackExtension("subtitles", track.codec)
        track to File(folder, "subtitle ${track.id} ${safe(track.displayLanguage)}.$extension")
    }
    if (subtitles.isNotEmpty()) {
        status("Extracting subtitles")
        mkvextract(matroska, "tracks", subtitles.map { "${it.first.id}:${it.second.absolutePath}" })
        // VobSub writes an .idx beside the .sub, so everything with the name is taken.
        folder.listFiles().orEmpty().filter { it.name.startsWith("subtitle ") }.sorted()
            .forEach { files.add("subtitles/${it.name}" to it) }
    }
    notes.add("${subtitles.size} subtitle tracks")

    val fonts = info.attachments.map { it to File(folder, "attachment ${it.extractId}") }
    if (fonts.isNotEmpty() && !cancelled()) {
        status("Extracting fonts and attachments")
        mkvextract(matroska, "attachments", fonts.map { "${it.first.extractId}:${it.second.absolutePath}" })
        val used = HashSet<String>()
        fonts.forEach { (attachment, file) ->
            // The name comes from inside the video, so it must not be able to leave the folder.
            var name = attachment.fileName.replace('\\', '/').substringAfterLast('/').ifBlank { file.name }
            if (name == "." || name == ".." || !used.add(name.lowercase())) name = "${attachment.extractId} ${file.name}"
            if (file.isFile) files.add("attachments/$name" to file)
        }
    }
    notes.add("${fonts.size} fonts and attachments")

    var chapterCount = 0
    if (info.chapters.isNotEmpty() && !cancelled()) {
        status("Extracting chapters")
        val chapters = File(folder, "chapters.xml")
        mkvextract(matroska, "chapters", listOf(chapters.absolutePath))
        if (chapters.length() > 0) {
            files.add(chapters.name to chapters)
            chapterCount = chapters.readText().split("<ChapterAtom>").size - 1
        }
    }
    notes.add("$chapterCount chapters")

    if (info.audioTracks.isNotEmpty() && !cancelled()) {
        status("Extracting audio")
        val audio = File(folder, "audio.mka")
        mkvmerge(
            "-o", audio.absolutePath, "--no-video", "--no-subtitles", "--no-buttons",
            "--no-attachments", "--no-chapters", matroska.absolutePath,
        )
        files.add(audio.name to audio)
    }
    notes.add("${info.audioTracks.size} audio tracks")

    if (info.videoTracks.isNotEmpty() && !cancelled()) {
        // A problem with pictures should not lose everything already extracted.
        val taken = runCatching {
            val (cues, how) = shotCues(source)
            val shots = keyframeShots(source, cues, shotCount())
            shots.forEach { files.add("screenshots/${it.name}" to it) }
            "${shots.size} screenshots $how"
        }
        notes.add(taken.getOrElse { "No screenshots: ${it.message}" })
    }
    if (cancelled()) return ""
    if (files.isEmpty()) throw IOException("Nothing could be taken from this video.")

    val summary = notes.joinToString("\n") { "• $it" }
    status("Packing")
    val zip = out("${source.base()} release pack.zip")
    ZipOutputStream(zip.outputStream().buffered(1 shl 16)).use { to ->
        // Sound and pictures are already compressed, so speed matters more than size.
        to.setLevel(Deflater.BEST_SPEED)
        files.forEach { (name, file) ->
            to.putNextEntry(ZipEntry(name))
            file.inputStream().use { it.copyTo(to, 1 shl 16) }
            to.closeEntry()
        }
    }
    return "$summary\nSaved to " + publish(zip)
}

private fun shotFields() = listOf(
    Field("video", "Video", Kind.FILE),
    Field("track", "Subtitle track on screenshots: number, language (eng) or none", Kind.TEXT, default = "1"),
    Field("subtitle", "Or use this subtitle file", Kind.FILE, optional = true),
    Field("count", "Screenshots", Kind.CHOICE, options = listOf("4", "2", "6", "9", "12"), default = "4"),
)

val PACK_TOOLS: List<Tool> = listOf(
    Tool("release", "Muxing", "Release pack", "Subtitles, fonts, chapters, audio and screenshots", "Make pack", shotFields()) {
        releasePack()
    },
    Tool("shots", "Video and audio", "Keyframe screenshots", "Full size, with the subtitle track you pick", "Take", shotFields()) {
        screenshots()
    },
)
