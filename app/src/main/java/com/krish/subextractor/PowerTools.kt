// SPDX-License-Identifier: GPL-2.0-or-later
// Retiming across releases, release checks, season loudness, link lists and archives.
package com.krish.subextractor

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.krish.subextractor.core.*
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.model.sanitizeFileName
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile

private fun one(label: String, key: String = "video") = Field(key, label, Kind.FILE)
private fun several(label: String, key: String = "files") = Field(key, label, Kind.FILES)
private fun typed(key: String, label: String, default: String = "", optional: Boolean = false, lines: Int = 1) =
    Field(key, label, Kind.TEXT, default = default, optional = optional, lines = lines)
private fun onOff(key: String, label: String, on: Boolean = false) = Field(key, label, Kind.TOGGLE, default = on.toString())

private const val HOURS = 180

private fun ToolRun.heard(uri: String, label: String): FloatArray {
    val file = file(uri)
    status(label)
    return try {
        loudness(file, cancelled, { status(label, it) }, minutes = HOURS)
    } finally {
        file.delete()
    }
}

private fun signedMs(ms: Long) = (if (ms > 0) "+" else "") + "%.3f s".format(ms / 1000.0)

private fun ToolRun.crossRetime(): String {
    val sub = file("subtitle")
    cuesOf(sub)
    val from = heard("video", "Listening to the old release")
    val to = heard("other", "Listening to the new release")
    if (cancelled()) return ""
    status("Matching")
    val found = segmentOffsets(from, to)
    if (found.none { it.sure }) throw IOException("The two releases could not be matched. Check that they hold the same episode.")
    val drift = fitDrift(found)
    val segments = mergeSegments(found)
    // A steady change of speed is applied smoothly; cuts and padding are applied piece by piece.
    val steady = drift.steady && kotlin.math.abs(drift.speed - 1) > 0.0002
    val fixed = if (steady) retime(readSub(sub), sub.extension, drift.speed, drift.shiftMs)
    else retimeEach(readSub(sub), sub.extension) { start, ms -> ms + offsetAt(segments, start) }
    val report = if (steady) "Speed ×%.5f, shift %s.".format(drift.speed, signedMs(drift.shiftMs))
    else segments.joinToString("\n") { "From ${chapterTime(it.startMs)}: ${signedMs(it.offsetMs)}" }
    val unsure = found.count { !it.sure }
    val warning = if (unsure > 0) "\n$unsure of ${found.size} pieces were hard to match. Check those parts." else ""
    return "$report$warning\n" + writeSub("${sub.base()}.retimed.${sub.extension}", fixed)
}

private fun ToolRun.driftFix(): String {
    val reference = file("video")
    val other = file("other")
    status("Listening to the first file")
    val a = loudness(reference, cancelled, { status("Listening to the first file", it) }, minutes = HOURS)
    status("Listening to the second file")
    val b = loudness(other, cancelled, { status("Listening to the second file", it) }, minutes = HOURS)
    if (cancelled()) return ""
    status("Matching")
    val found = segmentOffsets(a, b)
    if (found.none { it.sure }) throw IOException("The two sounds could not be matched.")
    val drift = fitDrift(found)
    if (!drift.steady) {
        return "The offset does not change steadily, so the releases are probably cut differently:\n" +
            mergeSegments(found).joinToString("\n") { "From ${chapterTime(it.startMs)}: ${signedMs(it.offsetMs)}" } +
            "\nUse \"Retime across releases\" for their subtitles."
    }
    val delay = Math.round(-drift.shiftMs / drift.speed)
    val stretch = 1 / drift.speed
    var report = "The second file is ${signedMs(drift.shiftMs)} at the start and runs at ×%.5f.\n".format(drift.speed) +
        "Its audio needs a delay of ${signedMs(delay)} and a stretch of ×%.5f.".format(stretch)
    if (on("add") && !cancelled()) {
        val out = out(reference.base() + " (added audio).mkv")
        status("Muxing")
        val sync = "-1:$delay,${Math.round(stretch * 1_000_000)}/1000000"
        mkvmerge(
            "-o", out.absolutePath, reference.absolutePath, "--no-video", "--no-subtitles", "--no-chapters",
            "--sync", sync, other.absolutePath,
        )
        report += "\nSaved to " + publish(out)
    }
    return report
}

private fun ToolRun.speechSnap(): String {
    val sub = file("subtitle")
    val cues = cuesOf(sub)
    val sound = heard("video", "Listening for speech")
    if (cancelled()) return ""
    val snapped = snapToSpeech(cues, sound)
    val moved = cues.indices.count { cues[it] != snapped[it] }
    return "$moved of ${cues.size} lines adjusted.\n" + writeSub("${sub.base()}.snapped.srt", toSrt(snapped))
}

private fun ToolRun.diff(): String {
    val old = file("subtitle")
    val new = file("second")
    val report = subtitleDiff(cuesOf(old), cuesOf(new))
    val out = out("${old.base()} changes.txt")
    out.writeText(report)
    val shown = if (report.length > 3000) report.take(3000) + "\n…" else report
    return "$shown\n\nSaved to " + publish(out)
}

private fun ToolRun.lint(): String {
    val rules = text("rules")
    context.getSharedPreferences("settings", 0).edit().putString("rules", rules).apply()
    val uris = uris("files")
    if (uris.isEmpty()) throw IOException("Choose files first.")
    val report = StringBuilder()
    uris.forEachIndexed { index, uri ->
        if (cancelled()) return report.toString()
        status("Checking ${index + 1} of ${uris.size}", index.toFloat() / uris.size)
        val source = copy(uri)
        val info = identify(source)
        val problems = lintRelease(
            rules, info.title.orEmpty(),
            info.tracks.map { LintTrack(it.type, it.codecName, it.language.orEmpty(), it.name.orEmpty(), it.defaultTrack, it.forcedTrack) },
        )
        report.append(source.name).append(": ").append(if (problems.isEmpty()) "passes" else "${problems.size} problems").append('\n')
        problems.forEach { report.append("  • ").append(it).append('\n') }
        if (on("strip")) {
            val out = out("${source.base()}.mkv")
            mkvmerge("-o", out.absolutePath, "--title", "", "--no-global-tags", "--no-track-tags", source.absolutePath)
            report.append("  Cleaned copy: ").append(publish(out)).append('\n')
            out.delete()
        }
        source.delete()
    }
    return report.toString().trim()
}

private fun ToolRun.releases(key: String): List<Release> = uris(key).map { uri ->
    val source = copy(uri)
    val info = identify(source)
    val extractor = MediaExtractor()
    var height = 0
    try {
        extractor.setDataSource(source.absolutePath)
        extractor.firstTrack("video/")?.let {
            val format = extractor.getTrackFormat(it)
            if (format.containsKey(MediaFormat.KEY_HEIGHT)) height = format.getInteger(MediaFormat.KEY_HEIGHT)
        }
    } catch (e: Exception) {
        // A picture this phone cannot read still has tracks to compare.
    } finally {
        extractor.release()
    }
    val seconds = maxOf(1L, (info.durationMs ?: 0L) / 1000)
    Release(
        source.name, height, source.length() * 8 / seconds,
        info.audioTracks.map { it.language ?: "und" }, info.subtitleTracks.map { it.language ?: "und" },
    ).also { source.delete() }
}

private fun ToolRun.upgrades(): String {
    status("Reading the current files")
    val old = releases("files")
    status("Reading the new files")
    val new = releases("new")
    if (old.isEmpty() || new.isEmpty()) throw IOException("Choose files on both sides.")
    return compareSets(old, new)
}

private fun ToolRun.seasonLoudness(): String {
    val uris = uris("files")
    if (uris.isEmpty()) throw IOException("Choose the episodes first.")
    val target = text("target").substringBefore(' ').toDoubleOrNull() ?: -16.0
    val apply = on("apply")
    val report = StringBuilder()
    uris.forEachIndexed { index, uri ->
        if (cancelled()) return report.toString()
        val label = "Episode ${index + 1} of ${uris.size}"
        val source = copy(uri)
        var meter: LoudnessMeter? = null
        decodeAudio(source, cancelled) { pcm, channels, rate, part ->
            (meter ?: LoudnessMeter(channels, rate).also { meter = it }).add(pcm)
            status("$label: measuring", part)
            true
        }
        val level = meter?.integrated()
        report.append(source.name).append(": ")
        if (level == null) report.append("silent") else {
            report.append("%.1f LUFS, peak %.1f dB".format(level, 20 * kotlin.math.log10(meter!!.peak.coerceAtLeast(1e-6))))
        }
        report.append('\n')
        if (apply && level != null && !cancelled()) {
            val sound = convertSound(source, AudioSettings("AAC", 0, 192_000, target, 0.7f, 0.7f), false) ?: return@forEachIndexed
            val out = out("${source.base()}.mkv")
            mkvmerge("-o", out.absolutePath, "--no-audio", source.absolutePath, sound.absolutePath)
            report.append("  Levelled copy: ").append(publish(out)).append('\n')
            out.delete()
        }
        source.delete()
    }
    return report.toString().trim()
}

private fun fetchText(url: String): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 20_000
    connection.readTimeout = 30_000
    if (connection.responseCode !in 200..299) throw IOException("The server answered with error ${connection.responseCode}.")
    return connection.inputStream.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (out.size() < 5 shl 20) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        out.toString("UTF-8")
    }
}

private fun ToolRun.feed(): String {
    val source = text("source")
    val links = if (source.startsWith("http") && source.lines().size == 1 && ' ' !in source) {
        status("Reading the list")
        feedLinks(fetchText(source))
    } else {
        feedLinks(source)
    }
    val filter = text("filter")
    val prefs = context.getSharedPreferences("settings", 0)
    val seen = prefs.getStringSet("feedSeen", emptySet())!!.toMutableSet()
    val wanted = links.filter { (filter.isEmpty() || it.contains(filter, true)) && (on("again") || it !in seen) }.take(50)
    if (wanted.isEmpty()) return "Nothing new: ${links.size} links found."
    val items = ArrayList<QueueItem>()
    val failed = StringBuilder()
    val action = if (text("keep") == "Audio only") LinkAction.AUDIO else LinkAction.SAVE
    wanted.forEachIndexed { i, link ->
        if (cancelled()) return ""
        status("Opening link ${i + 1} of ${wanted.size}", i.toFloat() / wanted.size)
        try {
            resolveLink(link).forEach { items.add(QueueItem(Queue.nextId(), sanitizeFileName(it.name), action, it)) }
            seen.add(link)
        } catch (e: IOException) {
            failed.append("\n• ").append(link).append(": ").append(e.message)
        }
    }
    if (items.isNotEmpty()) Queue.add(context, items)
    prefs.edit().putStringSet("feedSeen", seen).apply()
    return "${items.size} files added to the download queue." + if (failed.isNotEmpty()) "\nNot opened:$failed" else ""
}

private val WANTED = listOf("mkv", "mp4", "webm", "m4v", "mov", "avi", "ts", "srt", "ass", "ssa", "vtt", "sup", "idx", "sub", "ttf", "otf", "ttc", "mka", "aac", "flac", "opus", "ac3", "mp3")

private fun ToolRun.unzip(): String {
    val archive = file("archive")
    val report = StringBuilder()
    ZipFile(archive).use { zip ->
        val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
        // Lines of "name CRC32" (.sfv) or "SHA-256  name" (.sha256).
        val expected = HashMap<String, String>()
        entries.filter { it.name.endsWith(".sfv", true) || it.name.endsWith(".sha256", true) }.forEach { entry ->
            if (entry.size > 1 shl 20) return@forEach
            zip.getInputStream(entry).bufferedReader().forEachLine { line ->
                if (line.startsWith(";") || line.isBlank()) return@forEachLine
                val parts = line.trim()
                if (entry.name.endsWith(".sfv", true)) {
                    expected[parts.substringBeforeLast(' ').trim().substringAfterLast('/').lowercase()] = parts.substringAfterLast(' ').lowercase()
                } else {
                    expected[parts.substringAfter(' ').trim().removePrefix("*").substringAfterLast('/').lowercase()] = parts.substringBefore(' ').lowercase()
                }
            }
        }
        val used = HashSet<String>()
        val wanted = entries.filter { it.name.substringAfterLast('.').lowercase() in WANTED }
        if (wanted.isEmpty()) throw IOException("No video, audio, subtitle or font files in this archive.")
        wanted.forEachIndexed { i, entry ->
            if (cancelled()) return report.toString()
            // The name comes from inside the archive, so only its last part is used.
            var name = sanitizeFileName(entry.name.replace('\\', '/').substringAfterLast('/'))
            if (!used.add(name.lowercase())) name = "$i $name"
            status("Unpacking $name", i.toFloat() / wanted.size)
            if (entry.size > work.usableSpace - (100L shl 20)) throw IOException("Not enough free storage for $name.")
            val out = out(name)
            val crc = CRC32()
            val sha = MessageDigest.getInstance("SHA-256")
            zip.getInputStream(entry).use { input ->
                out.outputStream().use { to ->
                    val buffer = ByteArray(1 shl 18)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0 || cancelled()) break
                        to.write(buffer, 0, n)
                        crc.update(buffer, 0, n)
                        sha.update(buffer, 0, n)
                    }
                }
            }
            val want = expected[entry.name.substringAfterLast('/').lowercase()]
            val check = when {
                want == null -> ""
                want.length == 8 -> if (want == "%08x".format(crc.value)) ", CRC32 OK" else ", CRC32 DOES NOT MATCH"
                else -> if (want == sha.digest().joinToString("") { "%02x".format(it) }) ", SHA-256 OK" else ", SHA-256 DOES NOT MATCH"
            }
            report.append("$name (${formatBytes(out.length())}$check)\n")
            publish(out)
            out.delete()
        }
    }
    return report.toString() + "Saved to your results folder."
}

/** One attempt at one link: nothing of the source is stored, except the bytes an MP4 needs. */
private fun ToolRun.remuxOne(link: LinkFile): File {
    val file = if (link.size < 0 && !link.deflated && link.start == 0L) probe(link.url, link.headers, link.name) else link
    var audio: List<Int>? = null
    var subtitles: List<Int>? = null
    var mp4 = file.name.substringAfterLast('.').lowercase() in listOf("mp4", "m4v", "mov")
    val sample = File(work, "sample." + file.name.substringAfterLast('.', "mkv"))
    if (file.size > 0) {
        status("Reading the track list")
        writeSample(file.reader(), file.size, sample, seekable = file.ranges && !file.deflated)
        val info = identify(sample)
        mp4 = !info.isMatroska
        audio = tracksByLanguage(text("audio"), info.audioTracks.map { it.language ?: "und" })
        subtitles = tracksByLanguage(text("subs"), info.subtitleTracks.map { it.language ?: "und" })
    }
    // Without a size the track list cannot be read first, so everything is kept.
    val maps = listOf("0:V?") +
        (audio?.map { "0:a:$it" } ?: listOf("0:a?")) +
        (subtitles?.map { "0:s:$it" } ?: listOf("0:s?")) +
        (if (!mp4 && subtitles?.isEmpty() != true) listOf("0:t?") else emptyList())
    val added = files("extra").map { it.absolutePath }
    val out = out(sanitizeFileName(file.name.substringBeforeLast('.')) + " (remux).mkv")

    val index = if (mp4 && file.ranges && !file.deflated && file.size > 0) readMp4Index(file.reader(), file.size) else null
    if (index != null) {
        val chosen = index.video() + index.audio().filterIndexed { i, _ -> audio?.contains(i) != false } +
            index.subtitles().filterIndexed { i, _ -> subtitles?.contains(i) != false }
        val parts = planParts(mergeRanges(chosen.flatMap { it.ranges }, 0))
        val bytes = parts.sumOf { it.last - it.first + 1 }
        val sparse = File(work, "source.mp4")
        writeSample(file.reader(), file.size, sparse)
        val complete = fetchParts(file, parts, sparse, File(work, "source.done"), cancelled, 4) {
            status("Downloading ${formatBytes(it)} of ${formatBytes(bytes)}", it.toFloat() / maxOf(1, bytes))
        }
        if (!complete) throw IOException("Stopped.")
        val args = listOf("-map", "0:V?") + maps.filter { it.startsWith("0:a") || it.startsWith("0:s") }.flatMap { listOf("-map", it) }
        val inputs = added.flatMap { listOf("-i", it) } + args + added.indices.flatMap { listOf("-map", "${it + 1}") }
        status("Writing the file")
        ToolEngine.export(sparse.absolutePath, inputs + listOf("-c", "copy") + (0 until index.subtitles().indices.count { subtitles?.contains(it) != false }).flatMap { listOf("-c:s:$it", "srt") }, out.absolutePath)
            ?.let { throw IOException(it) }
        sparse.delete()
        return out
    }
    val error = ToolEngine.copyStreamsFrom(maps, out.absolutePath, added, textToSrt = if (mp4) subtitles?.size ?: 0 else 0) { sink ->
        pipeFile(file, sink, cancelled) {
            status("Read ${formatBytes(it)}" + if (file.size > 0) " of ${formatBytes(file.size)}" else "", if (file.size > 0) it.toFloat() / file.size else null)
        }
    }
    if (cancelled()) throw IOException("Stopped.")
    if (error != null) throw IOException("This file cannot be remuxed as a stream: $error")
    return out
}

private fun ToolRun.streamRemux(): String {
    val links = text("links").split(Regex("\\s+")).filter { it.isNotBlank() }
    if (links.isEmpty()) throw IOException("Paste a link first.")
    val headers = parseHeaders(text("headers"))
    var last: Exception? = null
    // Several links are mirrors of one file: the next is used when one fails.
    links.forEachIndexed { i, url ->
        if (cancelled()) return ""
        try {
            status("Opening link ${i + 1}")
            val found = if (headers.isEmpty()) resolveLink(url).first() else probe(url, headers)
            val out = remuxOne(found)
            val size = formatBytes(out.length())
            return "$size, without storing the source.\nSaved to " + publish(out)
        } catch (e: Exception) {
            if (cancelled()) return ""
            last = e
            work.listFiles().orEmpty().forEach { it.deleteRecursively() }
        }
    }
    throw IOException(last?.message ?: "No link worked.")
}

/** Sends [source] whole when it fits, otherwise in parts: playable pieces for video. */
internal fun ToolRun.sendToTelegram(
    source: File, token: String, chat: String, server: String, template: String, sent: (Long) -> Unit,
): String {
    val limit = telegramLimit(server)
    val video = source.extension.lowercase() in listOf("mkv", "mp4", "webm", "m4v", "mov", "avi", "ts")
    val parts: List<File> = if (source.length() <= limit) listOf(source) else {
        if (source.length() + (100L shl 20) > work.usableSpace) throw IOException("Not enough free storage to split the file.")
        status("Splitting")
        val folder = File(work, "parts").apply { mkdirs() }
        if (video) {
            // Cuts fall on keyframes, so some room is left under the limit.
            mkvmerge("-o", File(folder, source.nameWithoutExtension + ".mkv").absolutePath, "--split", "size:${limit * 9 / 10}", source.absolutePath)
        } else {
            source.inputStream().use { input ->
                val buffer = ByteArray(1 shl 18)
                var number = 0
                var room = 0L
                var out: java.io.OutputStream? = null
                try {
                    while (true) {
                        val n = input.read(buffer, 0, if (room > 0) minOf(buffer.size.toLong(), room).toInt() else buffer.size)
                        if (n < 0) break
                        if (room <= 0) {
                            out?.close()
                            out = File(folder, "${source.name}.%03d".format(++number)).outputStream()
                            room = limit
                        }
                        out!!.write(buffer, 0, n)
                        room -= n
                    }
                } finally {
                    out?.close()
                }
            }
        }
        folder.listFiles().orEmpty().sortedBy { it.name }
    }
    parts.forEachIndexed { i, part ->
        if (cancelled()) return "Stopped after $i of ${parts.size} parts."
        val crc = if (!template.contains("{crc32}")) "" else CRC32().let { sum ->
            part.inputStream().use { input ->
                val buffer = ByteArray(1 shl 18)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    sum.update(buffer, 0, n)
                }
            }
            "%08X".format(sum.value)
        }
        status("Sending part ${i + 1} of ${parts.size}")
        uploadTelegram(
            part, part.name, token, chat, cancelled, sent, server,
            caption(template, source.nameWithoutExtension, i + 1, parts.size, formatBytes(part.length()), crc),
        )
    }
    return "Sent ${parts.size} ${if (parts.size == 1) "file" else "parts"} to $chat."
}

private fun ToolRun.guardSettings(): String {
    val limit = text("limit").substringBefore(' ').toIntOrNull() ?: 0
    context.getSharedPreferences("settings", 0).edit()
        .putInt("heatLimit", limit).putBoolean("chargingOnly", on("charging")).apply()
    return "Saved. " + (if (limit == 0) "No heat limit" else "Tools pause at $limit °C") +
        if (on("charging")) " and run only while charging." else "."
}

private fun ToolRun.estimate(): String {
    val uris = uris("files")
    if (uris.isEmpty()) throw IOException("Choose files first.")
    val mime = if (text("codec") == "H.264") MediaFormat.MIMETYPE_VIDEO_AVC else MediaFormat.MIMETYPE_VIDEO_HEVC
    val height = text("height").removeSuffix("p").toIntOrNull() ?: 4320
    val lengths = uris.map { uri ->
        val copy = copy(uri)
        (identify(copy).durationMs ?: 0L).also { copy.delete() } to copy.name
    }
    val source = copy(uris.first())
    val clip = testClip(source).first
    val clipMs = identify(clip).durationMs ?: 30_000L
    val picture = File(work, "estimate.mp4")
    val settings = EncodeSettings(mime, text("quality").substringBefore(' ').toIntOrNull() ?: 60, 0, height, IntArray(4), false, 0, null, 0, 1f)
    val started = System.currentTimeMillis()
    encodeFiltered(clip, picture, settings, cancelled) { status("Trying the first ${clipMs / 1000} seconds", it) }
    if (cancelled()) return ""
    val took = System.currentTimeMillis() - started
    val total = lengths.sumOf { it.first }
    // The picture as measured, plus about 192 kb/s of sound.
    val bytes = picture.length() * total / clipMs + total / 1000 * 24_000
    val minutes = took * total / clipMs / 60_000
    return "${uris.size} files, ${chapterTime(total)} of video\nAbout ${formatBytes(bytes)} when done\n" +
        "About ${if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"} of encoding\n" +
        "Based on one sample from the first file, so treat it as a rough guide."
}

private fun ToolRun.translateSub(): String {
    val source = file("subtitle")
    val settings = TranslateSettings.load(context.getSharedPreferences("settings", 0))
    if (settings.target.isEmpty()) throw IOException("Choose a language once under Subtitles → Translate.")
    TranslationMemory.load(context)
    val extension = source.extension.lowercase().ifEmpty { "srt" }
    val doc = parseSubtitle(decodeSubtitle(source.readBytes()), extension)
    if (doc.texts.isEmpty()) throw IOException("No subtitle text found in ${source.name}.")
    val total = doc.texts.size
    val result = translate(doc.texts, languageOf(doc.texts.joinToString("")), settings, cancelled) {
        status("Translating $it of $total", it.toFloat() / total)
    }
    if (cancelled()) return ""
    val target = out("${source.nameWithoutExtension}.${settings.target}.$extension")
    target.writeText(doc.render(result.lines))
    val left = if (result.failed > 0) " (${result.failed} lines left untranslated)" else ""
    return "Saved to " + publish(target) + left
}

val POWER_TOOLS: List<Tool> = listOf(
    Tool("translatesub", "Subtitles", "Translate subtitles", "Uses the language set under Subtitles", "Translate", listOf(
        Field("subtitle", "Subtitle file", Kind.FILE),
    )) { translateSub() },
    Tool("estimate", "Video and audio", "Size and time estimate", "Before a long encode", "Estimate", listOf(
        several("Videos"), Field("codec", "Codec", Kind.CHOICE, listOf("HEVC", "H.264"), "HEVC"),
        Field("quality", "Quality", Kind.CHOICE, listOf("60 balanced", "45 small", "75 high", "90 very high"), "60 balanced"),
        Field("height", "Resolution", Kind.CHOICE, listOf("Keep", "1080p", "720p", "480p"), "Keep"),
    )) { estimate() },
    Tool("guard", "Files and sharing", "Heat and battery guard", "Pause tools when hot or unplugged", "Save", listOf(
        Field("limit", "Pause when the battery reaches", Kind.CHOICE, listOf("Off", "40 °C", "42 °C", "45 °C"), "42 °C"),
        onOff("charging", "Only run while charging"),
    )) { guardSettings() },
    Tool("streamremux", "Muxing", "Remux from a link", "Drop or add tracks without downloading the source first", "Remux", listOf(
        typed("links", "Direct link (more lines are mirrors)", lines = 2),
        typed("audio", "Audio languages to keep (all, none, jpn, eng)", "all"),
        typed("subs", "Subtitle languages to keep", "all"),
        Field("extra", "Subtitle or audio files to add", Kind.FILES, optional = true),
        typed("headers", "Headers, one per line (Cookie: …)", optional = true, lines = 2),
    )) { streamRemux() },
    Tool("crosstime", "Sync and timing", "Retime across releases", "Move subtitles to a release with other cuts", "Retime", listOf(
        one("Release the subtitles fit"), one("New release", "other"), one("Subtitle file", "subtitle"),
    )) { crossRetime() },
    Tool("drift", "Sync and timing", "Drift and speed finder", "Audio that slowly slides out of sync", "Analyse", listOf(
        one("Reference video"), one("Other release or audio", "other"), onOff("add", "Add its audio, corrected, to the reference"),
    )) { driftFix() },
    Tool("speechsnap", "Subtitles", "Snap to speech", "Move line edges to where voices start and stop", "Snap", listOf(
        one("Video"), one("Subtitle file", "subtitle"),
    )) { speechSnap() },
    Tool("subdiff", "Subtitles", "Compare subtitles", "What changed between two versions", "Compare", listOf(
        one("Old subtitle file", "subtitle"), one("New subtitle file", "second"),
    )) { diff() },
    Tool("lint", "Quality checks", "Release checker", "Your own rules for a finished file", "Check", listOf(
        several("Files"), typed("rules", "One rule per line", DEFAULT_RULES, lines = 7),
        onOff("strip", "Also save a copy without title and tags"),
    )) { lint() },
    Tool("upgrade", "Quality checks", "Upgrade or downgrade?", "Compare your files with a new release", "Compare", listOf(
        several("Files you have"), several("New files", "new"),
    )) { upgrades() },
    Tool("levels", "Video and audio", "Season loudness", "Measure every episode and level them", "Start", listOf(
        several("Episodes"), Field("target", "Target", Kind.CHOICE, listOf("-16 LUFS mobile", "-14 LUFS online", "-18 LUFS TV", "-23 LUFS broadcast"), "-16 LUFS mobile"),
        onOff("apply", "Save levelled copies"),
    )) { seasonLoudness() },
    Tool("feed", "Files and sharing", "Feed and link lists", "Queue everything new from RSS, a sitemap or a list", "Add to queue", listOf(
        typed("source", "Feed address, or links", lines = 4), typed("filter", "Only links containing", optional = true),
        Field("keep", "Download", Kind.CHOICE, listOf("Whole file", "Audio only"), "Whole file"),
        onOff("again", "Include links added before"),
    )) { feed() },
    Tool("unpack", "Files and sharing", "Unpack a ZIP", "Only media, subtitles and fonts, with checksums", "Unpack", listOf(
        one("ZIP archive", "archive"),
    )) { unzip() },
)
