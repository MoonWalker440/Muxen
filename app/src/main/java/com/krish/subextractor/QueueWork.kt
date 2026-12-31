// SPDX-License-Identifier: GPL-2.0-or-later
// What each kind of queue item does.
package com.krish.subextractor

import android.content.Context
import android.net.Uri
import com.krish.subextractor.core.LinkException
import com.krish.subextractor.core.LinkFile
import com.krish.subextractor.core.Mp4Index
import com.krish.subextractor.core.decodeSubtitle
import com.krish.subextractor.core.download
import com.krish.subextractor.core.fetchParts
import com.krish.subextractor.core.planParts
import com.krish.subextractor.core.languageOf
import com.krish.subextractor.core.languageTag
import com.krish.subextractor.core.mergeRanges
import com.krish.subextractor.core.parseCues
import com.krish.subextractor.core.pipeFile
import com.krish.subextractor.core.probe
import com.krish.subextractor.core.readMp4Index
import com.krish.subextractor.core.reader
import com.krish.subextractor.core.toSrt
import com.krish.subextractor.core.writeSample
import com.krish.subextractor.data.FileStager
import com.krish.subextractor.engine.CommandBuilder
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.model.sanitizeFileName
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

class Outcome(val status: ItemStatus, val text: String, val readyPath: String? = null)

class QueueWork(
    private val context: Context,
    private val item: QueueItem,
    private val cancelled: () -> Boolean,
    private val report: (Float?, String) -> Unit,
) {
    private val root = Queue.folder(context)
    private val work = File(root, "work_${item.id}")

    fun run(): Outcome {
        if (!ToolEngine.probe().ready) throw IOException("The native engine is not ready.")
        work.deleteRecursively()
        work.mkdirs()
        try {
            return when (item.action) {
                LinkAction.BATCH -> batchMux()
                LinkAction.TRACKS -> extractTracks(source(), item.picks)
                LinkAction.AUDIO -> extractTracks(source(), null)
                LinkAction.VIDEO -> videoFromLink(source())
                LinkAction.KEEP -> videoFromLink(source())
                else -> downloadThen()
            }
        } finally {
            work.deleteRecursively()
        }
    }

    private fun paused() = Outcome(ItemStatus.PAUSED, "Paused")

    private fun source(): LinkFile {
        val file = item.file ?: throw IOException("This item has no link.")
        return if (file.size < 0 && !file.deflated && file.start == 0L) probe(file.url, file.headers, file.name) else file
    }

    private fun needSpace(bytes: Long) {
        if (bytes > root.usableSpace - 50L * 1024 * 1024) {
            throw IOException("Not enough free storage. ${formatBytes(bytes)} is needed.")
        }
    }

    private fun progress(label: String, done: Long, size: Long) {
        val fraction = if (size > 0) (done.toFloat() / size).coerceIn(0f, 1f) else null
        report(fraction ?: 0f, "$label ${formatBytes(done)}" + if (size > 0) " of ${formatBytes(size)}" else "")
    }

    private fun downloadThen(): Outcome {
        val file = source()
        val part = File(root, "${item.id}.part")
        needSpace(if (file.size > 0) file.size - part.length() else 0L)
        if (!download(file, part, cancelled) { progress("Downloading", it, file.size) }) return paused()
        val done = File(root, "ready_${item.id}").apply { mkdirs() }.resolve(item.name)
        if (!part.renameTo(done)) throw IOException("Could not keep the downloaded file.")
        try {
            return when (item.action) {
                LinkAction.SAVE -> {
                    report(null, "Saving")
                    val saved = publish(done, item.name)
                    done.parentFile?.deleteRecursively()
                    Outcome(ItemStatus.DONE, "Saved to ${saved.place}")
                }
                LinkAction.PIPELINE -> pipeline(done)
                LinkAction.VIDEO, LinkAction.KEEP -> keepOnly(done)
                else -> Outcome(ItemStatus.READY, "Downloaded. Tap Open.", done.absolutePath)
            }
        } catch (e: Exception) {
            // Keep the download so that trying again does not fetch it twice.
            if (done.isFile) done.renameTo(part)
            throw e
        }
    }

    /** The picture and the chosen tracks, as FFmpeg "-map" values. Fonts go with subtitles. */
    private fun keptMaps(fonts: Boolean): List<String> =
        listOf("0:V") + item.picks.map { "0:${if (it.type == "audio") "a" else "s"}:${it.index}" } +
            if (fonts && item.picks.any { it.type != "audio" }) listOf("0:t?") else emptyList()

    /** The same choice, made on a file that had to be downloaded whole. */
    private fun keepOnly(video: File): Outcome {
        report(null, "Writing the chosen tracks")
        needSpace(video.length() + 20L * 1024 * 1024)
        val result = File(work, videoName())
        ToolEngine.copyStreams(video.absolutePath, keptMaps(video.extension.lowercase() == "mkv"), result.absolutePath)
            ?.let { throw IOException(it) }
        report(null, "Saving")
        val saved = publish(result, result.name)
        video.parentFile?.deleteRecursively()
        return Outcome(ItemStatus.DONE, "Saved to ${saved.place}")
    }

    private fun videoName() = item.name.substringBeforeLast('.') +
        (if (item.picks.isEmpty()) " (video only).mkv" else " (chosen tracks).mkv")

    private fun index(file: LinkFile): Mp4Index? {
        if (!file.ranges || file.deflated || file.size <= 0) return null
        report(null, "Reading the track list")
        return readMp4Index(file.reader(), file.size)
    }

    /**
     * Saves the picture, plus any chosen tracks, without keeping the whole file. From MP4 only
     * those bytes are downloaded. Other files are read once and the rest is thrown away.
     */
    private fun videoFromLink(file: LinkFile): Outcome {
        val result = File(work, videoName())
        // A download that an older version left behind is used as it is.
        if (File(root, "${item.id}.part").isFile) return downloadThen()
        val index = index(file)
        if (index != null) {
            if (index.video().isEmpty()) throw IOException("This file has no video track.")
            val chosen = index.video() + item.picks.map {
                (if (it.type == "audio") index.audio() else index.subtitles()).getOrNull(it.index)
                    ?: throw IOException("A chosen track was not found in the file.")
            }
            val wanted = mergeRanges(chosen.flatMap { it.ranges }, 0)
            val sparse = fetch(file, wanted, if (item.picks.isEmpty()) "video only" else "chosen tracks") ?: return paused()
            report(null, "Writing the video")
            ToolEngine.copyStreams(sparse.absolutePath, keptMaps(false), result.absolutePath)?.let { throw IOException(it) }
            dropFetched()
        } else {
            needSpace(if (file.size > 0) file.size else 200L * 1024 * 1024)
            var read = 0L
            val error = ToolEngine.copyStreamsFrom(keptMaps(true), result.absolutePath) { sink ->
                pipeFile(file, sink, cancelled) {
                    read = it
                    progress("Keeping your tracks, read", it, file.size)
                }
            }
            if (cancelled()) return paused()
            if (error != null) {
                // Some files cannot be read as a stream. Fall back only if little data was used.
                if (read < 64L * 1024 * 1024) return downloadThen()
                throw IOException("Could not separate the tracks while streaming: $error")
            }
        }
        report(null, "Saving")
        val saved = publish(result, result.name)
        return Outcome(ItemStatus.DONE, "Saved to ${saved.place}")
    }

    private fun sparseFile() = File(root, "${item.id}.sparse.mp4")

    private fun dropFetched() {
        sparseFile().delete()
        File(root, "${item.id}.sparse.done").delete()
    }

    /**
     * Downloads only [wanted] into a file that is otherwise empty apart from the file's index.
     * Returns null when paused; the next run continues from there.
     */
    private fun fetch(file: LinkFile, wanted: List<LongRange>, what: String): File? {
        val sparse = sparseFile()
        val record = File(root, "${item.id}.sparse.done")
        val parts = planParts(wanted)
        val bytes = parts.sumOf { it.last - it.first + 1 }
        if (!sparse.isFile || sparse.length() != file.size) {
            record.delete()
            needSpace(bytes * 2 + 80L * 1024 * 1024)
            writeSample(file.reader(), file.size, sparse)
        }
        val onBytes = { done: Long ->
            progress("Downloading $what (file is ${formatBytes(file.size)}):", done, bytes)
        }
        try {
            if (!fetchParts(file, parts, sparse, record, cancelled, 4, onBytes)) return null
        } catch (e: LinkException) {
            // Some hosts refuse several connections at once.
            Thread.sleep(5000)
            if (!fetchParts(file, parts, sparse, record, cancelled, 1, onBytes)) return null
        }
        return sparse
    }

    /**
     * Saves only the chosen tracks of a linked file. [picks] null means all audio.
     * MP4 keeps just those tracks' bytes; other files are passed through FFmpeg while downloading.
     */
    private fun extractTracks(file: LinkFile, picks: List<TrackPick>?): Outcome {
        val joined = File(work, "tracks.mkv")
        val wantsAllAudio = picks == null
        fun maps(chosen: List<TrackPick>?) =
            chosen?.map { "0:${if (it.type == "audio") "a" else "s"}:${it.index}" } ?: listOf("0:a")

        val index = index(file)
        if (index != null) {
            val chosen = if (wantsAllAudio) {
                index.audio()
            } else {
                picks!!.map {
                    (if (it.type == "audio") index.audio() else index.subtitles()).getOrNull(it.index)
                        ?: throw IOException("A chosen track was not found in the file.")
                }
            }
            if (chosen.isEmpty()) throw IOException("This file has no audio track.")
            val wanted = mergeRanges(chosen.flatMap { it.ranges }, 0)
            val sparse = fetch(file, wanted, if (wantsAllAudio) "audio only" else "chosen tracks") ?: return paused()
            report(null, "Writing the tracks")
            ToolEngine.copyStreams(sparse.absolutePath, maps(picks), joined.absolutePath)?.let { throw IOException(it) }
            dropFetched()
        } else {
            needSpace(200L * 1024 * 1024)
            ToolEngine.copyStreamsFrom(maps(picks), joined.absolutePath) { sink ->
                pipeFile(file, sink, cancelled) { progress("Streaming", it, file.size) }
            }?.let {
                if (cancelled()) return paused()
                throw IOException("Could not extract while streaming: $it. Use \"Download and extract\" instead.")
            }
            if (cancelled()) return paused()
        }
        report(null, "Saving")
        val places = split(joined, item.name, File(work, "out")).map { playable(it) }.map { publish(it, it.name).place }
        return Outcome(ItemStatus.DONE, "${places.size} ${if (places.size == 1) "file" else "files"} saved to ${places.firstOrNull()}")
    }

    /** Raw AAC is put in an .m4a so that players can seek in it, where the engine can do that. */
    private fun playable(track: File): File {
        if (track.extension != "aac") return track
        val m4a = File(track.parentFile, track.nameWithoutExtension + ".m4a")
        val failed = ToolEngine.copyStreams(track.absolutePath, listOf("0:a"), m4a.absolutePath) != null
        return if (failed || m4a.length() == 0L) track else m4a
    }

    /** Turns each track of a Matroska file into its own file, such as .srt or .aac. */
    private fun split(input: File, name: String, out: File): List<File> {
        out.mkdirs()
        val info = ToolEngine.identify(input.absolutePath, name)
        val plan = CommandBuilder.planExtraction(info, name, info.tracks.map { it.id }.toSet(), emptySet(), emptySet(), false, false)
        if (plan.isEmpty()) throw IOException("There was nothing to extract.")
        val args = listOf(CommandBuilder.MKVEXTRACT) + CommandBuilder.buildExtractCommand(input.absolutePath, plan, out.absolutePath)
        val result = ToolEngine.runBlockingCommand(args, timeoutSeconds = 1800)
        val files = plan.map { File(out, it.displayName) }.filter { it.isFile && it.length() > 0 }
        if (result.exitCode !in 0..1 || files.isEmpty()) throw IOException("mkvextract could not write the tracks.")
        return files
    }

    private fun mux(output: File, video: File, extra: List<String>) {
        val args = listOf(CommandBuilder.MKVMERGE, "-o", output.absolutePath, video.absolutePath) + extra
        val result = ToolEngine.runBlockingCommand(args, timeoutSeconds = 3600)
        // Exit code 1 means warnings only.
        if (result.exitCode !in 0..1 || !output.isFile) {
            throw IOException(result.output.lineSequence().lastOrNull { it.isNotBlank() } ?: "mkvmerge failed.")
        }
    }

    private fun subtitleArgs(file: File, language: String?, title: String, first: Boolean): List<String> = buildList {
        if (language != null) addAll(listOf("--language", "0:$language"))
        addAll(listOf("--track-name", "0:$title", "--default-track", "0:${if (first) "yes" else "no"}"))
        if (file.extension.lowercase() != "sup") addAll(listOf("--sub-charset", "0:UTF-8"))
        add(file.absolutePath)
    }

    /** Subtitles from the video (its own track, else read from the picture), translated and muxed back. */
    private fun pipeline(video: File): Outcome {
        val settings = TranslateSettings.load(context.getSharedPreferences("settings", 0))
        if (settings.target.isEmpty()) throw IOException("Choose a translation language first.")
        val base = item.name.substringBeforeLast('.')
        report(null, "Looking for subtitles")
        val tracks = ToolEngine.identify(video.absolutePath, item.name).tracks.filter { it.type == "subtitles" }
        // Picture subtitles (PGS, VobSub) cannot be translated as text.
        val textTrack = tracks.indexOfFirst { track ->
            listOf("SubRip", "SRT", "SubStation", "ASS", "SSA", "Timed", "WebVTT", "tx3g").any {
                track.codec.contains(it, ignoreCase = true) || track.codecName.contains(it, ignoreCase = true)
            }
        }
        val original = File(work, "$base.original.srt")
        var cues = emptyList<com.krish.subextractor.core.Cue>()
        if (textTrack >= 0) {
            val joined = File(work, "sub.mkv")
            ToolEngine.copyStreams(video.absolutePath, listOf("0:s:$textTrack"), joined.absolutePath)?.let { throw IOException(it) }
            val extracted = split(joined, "$base.mkv", File(work, "sub")).first()
            val text = decodeSubtitle(extracted.readBytes())
            cues = if (extracted.extension.lowercase() in listOf("ass", "ssa")) {
                com.krish.subextractor.core.assCues(text)
            } else {
                parseCues(text)
            }
        }
        if (cues.isEmpty()) {
            val read = readHardsubs(context, Uri.fromFile(video), 0.70f, 1.0f, Speed.BALANCED.stepMs, cancelled) { part, found ->
                report(part, "Reading subtitles: $found so far")
            } ?: return keepForLater(video)
            cues = read.result.cues
        }
        if (cues.isEmpty()) throw IOException("No subtitles were found in this video.")
        original.writeText(toSrt(cues))
        val language = languageOf(cues.joinToString("") { it.text })
        val out = translate(cues.map { it.text }, language, settings, cancelled) { count ->
            report(count.toFloat() / cues.size, "Translating $count of ${cues.size}")
        }
        if (cancelled()) return keepForLater(video)
        val translated = File(work, "$base.${settings.target}.srt")
        translated.writeText(toSrt(cues.mapIndexed { i, cue -> cue.copy(text = out.lines[i]) }))
        report(null, "Muxing")
        needSpace(video.length() + 20L * 1024 * 1024)
        val result = File(work, "$base.mkv")
        val code = mapOf("Korean" to "ko", "Japanese" to "ja", "Chinese" to "zh")[language]
        mux(
            result, video,
            subtitleArgs(translated, settings.target, settings.targetName, true) +
                subtitleArgs(original, code, "Original", false),
        )
        val savedVideo = publish(result, result.name)
        val savedSubtitle = publish(translated, translated.name)
        val now = System.currentTimeMillis()
        var summary = "${result.name}\n${cues.size} subtitles translated to ${settings.targetName}"
        if (out.failed > 0) summary += " (${out.failed} left untranslated)"
        History.add(context, Entry(now, item.name, now, summary, savedSubtitle.uri, null, savedVideo.uri), null)
        video.parentFile?.deleteRecursively()
        return Outcome(ItemStatus.DONE, "Saved to ${savedVideo.place}")
    }

    /** Paused half way: the download goes back to being a finished .part file. */
    private fun keepForLater(video: File): Outcome {
        video.renameTo(File(root, "${item.id}.part"))
        return paused()
    }

    private fun batchMux(): Outcome {
        val stager = FileStager(context)
        val staged = ArrayList<String>()
        try {
            fun stage(uri: String) = File(stager.stage(Uri.parse(uri)).path.also { staged.add(it) })
            report(null, "Copying")
            val video = stage(item.video ?: throw IOException("No video."))
            val extra = item.subtitles.flatMapIndexed { index, (uri, name) ->
                val file = stage(uri)
                val language = languageTag(name)
                subtitleArgs(file, language, language?.uppercase() ?: "Subtitle ${index + 1}", index == 0)
            }
            if (cancelled()) return paused()
            report(null, "Muxing")
            needSpace(video.length() * 2)
            val output = File(work, sanitizeFileName(item.name.substringBeforeLast('.')) + ".mkv")
            mux(output, video, extra)
            report(null, "Saving")
            val saved = publish(output, output.name)
            return Outcome(ItemStatus.DONE, "Saved to ${saved.place}")
        } finally {
            staged.forEach { stager.deleteQuietly(it) }
        }
    }

    private fun publish(file: File, name: String) = publishFile(context, file, name)
}
