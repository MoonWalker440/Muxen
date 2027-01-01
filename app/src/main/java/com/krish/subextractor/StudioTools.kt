// SPDX-License-Identifier: GPL-2.0-or-later
// The studio tools: muxing, subtitle, video, audio and quality tools.
package com.krish.subextractor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.krish.subextractor.core.frameRate
import com.krish.subextractor.core.*
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.model.formatDuration
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val STUDIO = "Studios"
private const val MUX = "Muxing"
private const val VIDEO = "Video and audio"
private const val SUBS = "Subtitles"
private const val QUALITY = "Quality checks"

private fun ToolRun.saved(file: File) = "Saved to " + publish(file)

private fun seconds(text: String) = text.substringBefore(' ').toDoubleOrNull() ?: 0.0

// ---- muxing ----

private fun ToolRun.trackTable(): String {
    val uris = uris("files")
    val infos = uris.mapIndexed { i, uri ->
        status("Reading ${i + 1} of ${uris.size}", i.toFloat() / uris.size)
        val copy = copy(uri)
        identify(copy).also { copy.delete() }
    }
    TrackTable.open(uris, infos.map { info -> rowsOf(info.tracks.map { TrackSeen(it.type, it.codecName, it.language, it.name, it.defaultTrack, it.forcedTrack) }) })
    return "Opened the track table."
}

private fun ToolRun.copySetup(): String {
    val template = file("template")
    val info = identify(template)
    val plan = rowsOf(info.tracks.map { TrackSeen(it.type, it.codecName, it.language, it.name, it.defaultTrack, it.forcedTrack) })
    template.delete()
    return applyPlan(uris("files"), plan)
}

/** Rewrites every file with the same track settings, matched by type and position. */
private fun ToolRun.applyPlan(uris: List<Uri>, plan: List<TrackRow>): String {
    if (uris.isEmpty()) throw IOException("Choose files first.")
    val notes = StringBuilder()
    uris.forEachIndexed { index, uri ->
        if (cancelled()) return notes.toString()
        status("File ${index + 1} of ${uris.size}", index.toFloat() / uris.size)
        val source = copy(uri)
        val tracks = identify(source).tracks
        val args = ArrayList<String>()
        for (type in listOf("video", "audio", "subtitles")) {
            val mine = tracks.filter { it.type == type }
            val kept = ArrayList<Int>()
            mine.forEachIndexed { position, track ->
                val row = plan.firstOrNull { it.type == type && it.position == position }
                if (row == null || row.keep) kept.add(track.id)
                if (row != null && row.keep) {
                    if (row.language.isNotBlank()) args += listOf("--language", "${track.id}:${row.language.trim()}")
                    args += listOf("--track-name", "${track.id}:${row.name}")
                    args += listOf("--default-track-flag", "${track.id}:${if (row.isDefault) 1 else 0}")
                    args += listOf("--forced-display-flag", "${track.id}:${if (row.forced) 1 else 0}")
                }
            }
            if (type != "video" && kept.size < mine.size) {
                val option = if (type == "audio") "audio" else "subtitle"
                args += if (kept.isEmpty()) listOf("--no-${if (type == "audio") "audio" else "subtitles"}")
                else listOf("--$option-tracks", kept.joinToString(","))
            }
        }
        val out = out("${source.base()}.mkv")
        mkvmerge(listOf("-o", out.absolutePath) + args + source.absolutePath)
        notes.append(saved(out)).append('\n')
        source.delete()
        out.delete()
    }
    return notes.toString().trim()
}

private fun ToolRun.toMp4(): String {
    val source = file("video")
    val kind = text("kind").lowercase()
    val out = out("${source.base()}.$kind")
    val base = listOf("-map", "0:v", "-map", "0:a?")
    val tail = listOf("-movflags", "+faststart")
    status("Writing $kind")
    val withText = base + listOf("-map", "0:s?", "-c", "copy", "-c:s", "mov_text") + tail
    var note = ""
    if (ToolEngine.export(source.absolutePath, withText, out.absolutePath) != null) {
        ToolEngine.export(source.absolutePath, base + listOf("-c", "copy") + tail, out.absolutePath)
            ?.let { throw IOException("This file cannot go into $kind: $it") }
        note = "\nSubtitles could not be carried over to $kind."
    }
    return "Fast start is on.\n" + saved(out) + note
}

private fun ToolRun.bluray(): String {
    val picked = uris("files")
    val playlistUri = picked.firstOrNull { nameOf(it).endsWith(".mpls", true) }
        ?: throw IOException("Choose the .mpls playlist together with its .m2ts files.")
    val playlist = parseMpls(context.contentResolver.openInputStream(playlistUri)!!.use { it.readBytes() })
    val byName = picked.associateBy { nameOf(it).lowercase() }
    val missing = playlist.clips.filter { it.lowercase() !in byName }.distinct()
    if (missing.isNotEmpty()) throw IOException("Also choose these files: ${missing.joinToString()}")
    val clips = playlist.clips.map { copy(byName.getValue(it.lowercase())) }
    val out = out(nameOf(playlistUri).substringBeforeLast('.') + ".mkv")
    val args = mutableListOf("-o", out.absolutePath)
    if (playlist.chapters.size > 1) {
        val chapters = File(work, "chapters.txt").apply { writeText(simpleChapters(playlist.chapters)) }
        args += listOf("--chapters", chapters.absolutePath)
    }
    args += clips[0].absolutePath
    clips.drop(1).forEach { args += listOf("+", it.absolutePath) }
    status("Joining the disc clips")
    mkvmerge(args)
    return "${clips.size} clips, ${playlist.chapters.size} chapters.\n" + saved(out)
}

/** Times in the video where the picture changes completely. */
private fun ToolRun.scenes(video: File, stepMs: Long, threshold: Double): List<Long> {
    val out = ArrayList<Long>()
    var previous: IntArray? = null
    var shown = 0L
    decodeBand(context, Uri.fromFile(video), 0f, 1f, stepMs, cancelled) { time, frame, duration ->
        val now = brightnessSpread(frame.pixels)
        previous?.let { if (sceneDifference(it, now) > threshold) out.add(time) }
        previous = now
        if (System.currentTimeMillis() - shown > 700) {
            shown = System.currentTimeMillis()
            status("Looking for scene changes", if (duration > 0) time.toFloat() / duration else null)
        }
    }
    return out
}

private fun ToolRun.sceneChapters(): String {
    val source = file("video")
    val threshold = when (text("sensitivity")) {
        "Fewer" -> 0.55
        "More" -> 0.25
        else -> 0.4
    }
    val gap = (seconds(text("gap")) * 60_000).toLong()
    val starts = arrayListOf(0L)
    scenes(source, 500, threshold).forEach { if (it - starts.last() >= gap) starts.add(it) }
    if (cancelled()) return ""
    val chapters = File(work, "chapters.txt").apply { writeText(simpleChapters(starts)) }
    val out = out("${source.base()} chapters.mkv")
    status("Writing chapters")
    mkvmerge("-o", out.absolutePath, "--no-chapters", "--chapters", chapters.absolutePath, source.absolutePath)
    return "${starts.size} chapters:\n${starts.joinToString("\n") { formatDuration(it) }}\n" + saved(out)
}

private fun web(url: String, body: String? = null): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 20_000
    connection.readTimeout = 30_000
    connection.setRequestProperty("Accept", "application/json")
    if (body != null) {
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.outputStream.use { it.write(body.toByteArray()) }
    }
    val code = connection.responseCode
    if (code !in 200..299) throw IOException("The title service answered with error $code.")
    return connection.inputStream.bufferedReader().use { it.readText() }
}

private class Found(val title: String, val year: String, val cover: String)

private fun aniList(search: String): List<Found> {
    val query = "query(\$s:String){Page(perPage:5){media(search:\$s,type:ANIME){title{english romaji} seasonYear coverImage{large}}}}"
    val body = JSONObject().put("query", query).put("variables", JSONObject().put("s", search))
    val media = JSONObject(web("https://graphql.anilist.co", body.toString()))
        .getJSONObject("data").getJSONObject("Page").getJSONArray("media")
    return (0 until media.length()).map {
        val item = media.getJSONObject(it)
        val title = item.getJSONObject("title")
        val name = if (title.isNull("english")) title.getString("romaji") else title.getString("english")
        Found(name, if (item.isNull("seasonYear")) "" else item.getInt("seasonYear").toString(), item.getJSONObject("coverImage").getString("large"))
    }
}

private fun tmdb(search: String, key: String): List<Found> {
    val url = "https://api.themoviedb.org/3/search/multi?api_key=${URLEncoder.encode(key, "UTF-8")}&query=${URLEncoder.encode(search, "UTF-8")}"
    val results = JSONObject(web(url)).getJSONArray("results")
    return (0 until results.length()).mapNotNull {
        val item = results.getJSONObject(it)
        val title = item.optString("title").ifEmpty { item.optString("name") }
        if (title.isEmpty()) return@mapNotNull null
        val date = item.optString("release_date").ifEmpty { item.optString("first_air_date") }
        val poster = if (item.isNull("poster_path")) "" else "https://image.tmdb.org/t/p/w500" + item.optString("poster_path")
        Found(title, date.take(4), poster)
    }.take(5)
}

private fun ToolRun.titles(): String {
    val source = file("video")
    val search = text("search").ifEmpty { templateName("{show}", source.name).substringBeforeLast('.') }
    status("Searching for $search")
    val found = if (text("service") == "AniList") {
        aniList(search)
    } else {
        val prefs = context.getSharedPreferences("settings", 0)
        val key = text("key").ifEmpty { prefs.getString("tmdbKey", "")!! }
        if (key.isEmpty()) throw IOException("TMDB needs your own API key (themoviedb.org → settings → API).")
        prefs.edit().putString("tmdbKey", key).apply()
        tmdb(search, key)
    }
    val choice = (text("pick").toIntOrNull() ?: 1) - 1
    val best = found.getOrNull(choice) ?: throw IOException("Nothing found for \"$search\". Try another search.")
    val episode = episodeOf(source.name)
    val title = best.title + when {
        episode != null -> " - S%02dE%02d".format(episode.season ?: 1, episode.number)
        best.year.isNotEmpty() -> " (${best.year})"
        else -> ""
    }
    val out = out("${source.base()}.mkv")
    val args = mutableListOf("-o", out.absolutePath, "--title", title)
    if (best.cover.isNotEmpty()) {
        status("Getting the cover")
        val cover = File(work, "cover.jpg")
        URL(best.cover).openStream().use { input -> cover.outputStream().use { input.copyTo(it) } }
        args += listOf("--attachment-name", "cover.jpg", "--attachment-mime-type", "image/jpeg", "--attach-file", cover.absolutePath)
    }
    args += source.absolutePath
    mkvmerge(args)
    val others = found.mapIndexed { i, item -> "${i + 1}. ${item.title} ${item.year}" }.joinToString("\n")
    return "Title: $title\n${saved(out)}\n\nMatches (set \"Match number\" to choose another):\n$others"
}

private fun ToolRun.command(): String {
    val picked = uris("files")
    if (picked.isEmpty()) throw IOException("Choose files first.")
    val options = splitArgs(text("options"))
    options.firstOrNull { it == "-o" || it.startsWith("--output") || it.startsWith("@") }
        ?.let { throw IOException("\"$it\" is set by the app. Leave it out.") }
    val names = picked.map { nameOf(it) }
    val outName = names[0].substringBeforeLast('.') + " custom.mkv"
    fun quoted(value: String) = if (value.any { it.isWhitespace() }) "\"$value\"" else value
    val preview = "mkvmerge -o ${quoted(outName)} ${(options + names).joinToString(" ") { quoted(it) }}"
    if (on("preview")) return "$preview\n\nTurn \"Preview only\" off to run it."
    val sources = picked.map { copy(it) }
    val out = out(outName)
    status("Running mkvmerge")
    mkvmerge(listOf("-o", out.absolutePath) + options + sources.map { it.absolutePath })
    return "$preview\n" + saved(out)
}

// ---- studios ----

private fun ToolRun.subtitleStudio(): String {
    val video = uris("video").firstOrNull()
    val sub = file("subtitle")
    val cues = cuesOf(sub)
    var sound = FloatArray(0)
    if (video != null) {
        val copy = copy(video)
        status("Drawing the sound wave")
        sound = runCatching { loudness(copy, cancelled, { status("Drawing the sound wave", it) }, minutes = 180) }
            .getOrDefault(FloatArray(0))
        copy.delete()
    }
    Studio.open(sub.base(), video, cues, sound)
    return "Opened the subtitle studio."
}

private fun ToolRun.styleStudio(): String {
    val sub = file("subtitle")
    val content = readSub(sub)
    if (assStyles(content).isEmpty()) throw IOException("No styles found. Choose an .ass file.")
    StyleStudio.open(sub.base(), content)
    return "Opened the style editor."
}

private fun ToolRun.delayPreview(): String {
    val video = uris("video").firstOrNull() ?: throw IOException("Choose a video.")
    val other = uris("other").firstOrNull() ?: throw IOException("Choose a subtitle or audio file.")
    val name = nameOf(other)
    val isSub = name.substringAfterLast('.').lowercase() in listOf("srt", "ass", "ssa", "vtt")
    val cues = if (isSub) cuesOf(copy(other)) else emptyList()
    DelayScreen.open(video, other, isSub, cues)
    return "Opened the preview."
}

private fun ToolRun.compareView(): String {
    val a = uris("video").firstOrNull() ?: throw IOException("Choose two videos.")
    val b = uris("other").firstOrNull() ?: throw IOException("Choose two videos.")
    CompareScreen.open(a, b)
    return "Opened the comparison."
}

private fun ToolRun.snap(): String {
    val video = file("video")
    val sub = file("subtitle")
    val cues = cuesOf(sub)
    val found = scenes(video, 100, 0.35)
    if (cancelled()) return ""
    val snapped = snapToScenes(cues, found, 300)
    val moved = cues.indices.count { cues[it] != snapped[it] }
    return "${found.size} scene changes, $moved lines moved.\n" + writeSub("${sub.base()}.snapped.srt", toSrt(snapped))
}

// ---- video and audio ----

private fun ToolRun.encode(): String {
    var source = file("video")
    val fullName = source.base()
    // A device profile settles the codec, size, sound and container in one go.
    val profile = text("profile").substringBefore(' ')
    val codecName = when (profile) {
        "Discord", "TV" -> "H.264"
        "Android", "Apple", "Archive" -> "HEVC"
        else -> text("codec")
    }
    val heightLimit = when (profile) {
        "Discord" -> 720
        "Android", "Apple", "TV" -> 1080
        "Archive" -> null
        else -> text("height").substringBefore('p').toIntOrNull()
    }
    val mp4 = profile in listOf("Discord", "Apple", "TV")
    val zones = parseZones(text("zones")) ?: throw IOException("Write zones like 00:10:00-00:11:30=150, with 10 to 400 percent.")
    val mime = when (codecName) {
        "HEVC" -> MediaFormat.MIMETYPE_VIDEO_HEVC
        "AV1" -> MediaFormat.MIMETYPE_VIDEO_AV1
        else -> MediaFormat.MIMETYPE_VIDEO_AVC
    }
    val test = on("test")
    if (test) source = testClip(source).first
    var crop = text("crop").split(',', ' ').filter { it.isNotBlank() }.map { it.toIntOrNull() ?: throw IOException("Crop must be four numbers.") }
        .let { if (it.size == 4) it.toIntArray() else if (it.isEmpty()) IntArray(4) else throw IOException("Crop must be four numbers: left,top,right,bottom.") }
    var note = ""
    if (on("bars")) {
        status("Looking for black bars")
        // The smallest bars over several frames, so a dark scene does not cut off picture.
        val found = frames(context, source, 6).map { (_, picture) ->
            val pixels = IntArray(picture.width * picture.height)
            picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
            blackBars(pixels, picture.width, picture.height)
        }
        if (found.isNotEmpty()) crop = IntArray(4) { side -> found.minOf { it[side] } and 1.inv() }
        note = "\nCropped left ${crop[0]}, top ${crop[1]}, right ${crop[2]}, bottom ${crop[3]}."
    }
    val logo = uris("logo").firstOrNull()?.let { uri ->
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: throw IOException("The logo is not a picture.")
    }
    val settings = EncodeSettings(
        mime,
        if (profile == "Archive") 90 else text("quality").substringBefore(' ').toIntOrNull() ?: 60,
        ((text("bitrate").toDoubleOrNull() ?: 0.0) * 1_000_000).toInt(),
        heightLimit ?: 4320,
        crop,
        on("deinterlace"),
        listOf("Off", "Light", "Strong").indexOf(text("denoise")).coerceAtLeast(0),
        logo,
        listOf("Top left", "Top right", "Bottom left", "Bottom right").indexOf(text("corner")).coerceAtLeast(0),
        0.85f,
        fps = frameRate(text("fps")),
        // Only the named sizes enlarge; "Keep" never changes the size.
        upscale = text("height") != "Keep" && (profile.isEmpty() || profile == "Custom"),
        zones = zones,
        sharpen = when (text("sharpen")) {
            "Off" -> 0f
            "Light" -> 0.4f
            "Strong" -> 0.9f
            else -> null
        },
    )
    val sound = when {
        profile in listOf("Discord", "Android", "Apple", "TV") -> AudioSettings("AAC", 2, 192_000, null, 0.7f, 0.7f)
        on("audioOn") -> audioSettings("audioCodec", "audioBitrate")
        else -> null
    }
    if (sound?.codec == "Opus") {
        // Found out now rather than after a long encode.
        val wide = identify(source).tracks.any { it.type == "audio" && (it.properties["audio_channels"]?.toIntOrNull() ?: 2) > 2 }
        if (sound.channels !in 1..2 && (sound.channels != 0 || wide)) throw IOException("Opus needs Stereo or Mono here. Change \"Channels\".")
    }
    val picture = File(work, "video.mp4")
    val start = encodeFiltered(source, picture, settings, cancelled) { status("Encoding", it) }
    if (cancelled()) return ""
    val out = out("$fullName $codecName${if (test) " test" else ""}.mkv")
    val newSound = try {
        sound?.let { convertSound(source, it, start.second) }
    } finally {
        (sound?.denoiser as? Denoiser)?.close()
    }
    if (cancelled()) return ""
    rejoin(picture, source, start, newSound, out)
    var result = out
    if (mp4) {
        result = File(out.parentFile, out.nameWithoutExtension + ".mp4")
        status("Writing MP4")
        val tag = if (codecName == "HEVC") listOf("-tag:v", "hvc1") else emptyList()
        ToolEngine.export(
            out.absolutePath, listOf("-map", "0:V", "-map", "0:a?", "-c", "copy") + tag + listOf("-movflags", "+faststart"), result.absolutePath,
        )?.let { throw IOException("Could not write the MP4: $it") }
        note += "\nMP4 holds no subtitles here. Use the Archive profile or Custom to keep them."
    }
    return "${formatBytes(source.length())} → ${formatBytes(result.length())}\n" + saved(result) + note
}

private fun ToolRun.audioSettings(codecKey: String, bitrateKey: String) = AudioSettings(
    text(codecKey),
    when (text("channels")) {
        "Mono" -> 1
        "Stereo" -> 2
        "5.1" -> 6
        else -> 0
    },
    (text(bitrateKey).substringBefore(' ').toIntOrNull() ?: 192) * 1000,
    text("loudness").substringBefore(' ').toDoubleOrNull(),
    (text("centre").toFloatOrNull() ?: 0.7f).coerceIn(0f, 2f),
    (text("rear").toFloatOrNull() ?: 0.7f).coerceIn(0f, 2f),
    if (on("noise") && (codecKey == "codec" || on("audioOn"))) Denoiser(context) else null,
)

private fun audioExtension(codec: String) = when (codec) {
    "FLAC" -> "flac"
    "Opus" -> "ogg"
    else -> "m4a"
}

/**
 * Converts every audio track of [source] and returns them in one file, keeping languages and
 * names. Null when there is no audio. [cut] removes a hidden lead-in first, as for the picture.
 */
internal fun ToolRun.convertSound(source: File, settings: AudioSettings, cut: Boolean): File? {
    var input = source
    if (cut) {
        val trimmed = File(work, "cut.mka")
        ToolEngine.trimAudio(source.absolutePath, trimmed.absolutePath)?.let { throw IOException("Could not cut the sound: $it") }
        input = trimmed
    }
    val tracks = identify(input).tracks.filter { it.type == "audio" }
    if (tracks.isEmpty()) return null
    val args = mutableListOf<String>()
    tracks.forEachIndexed { i, track ->
        val label = if (tracks.size > 1) "Audio ${i + 1} of ${tracks.size}: " else "Audio: "
        val single = File(work, "sound$i.mka")
        ToolEngine.copyStreams(input.absolutePath, listOf("0:a:$i"), single.absolutePath)?.let { throw IOException(it) }
        val converted = File(work, "sound$i.${audioExtension(settings.codec)}")
        studioAudio(single, converted, settings, cancelled) { part, text -> status(label + text, part) }
        single.delete()
        if (cancelled()) return null
        track.language?.let { args += listOf("--language", "0:$it") }
        track.name?.let { args += listOf("--track-name", "0:$it") }
        args += listOf("--default-track", "0:${if (track.defaultTrack == true) "yes" else "no"}", converted.absolutePath)
    }
    val all = File(work, "newsound.mka")
    mkvmerge(listOf("-o", all.absolutePath) + args)
    return all
}

private fun ToolRun.audio(): String {
    val source = file("video")
    val codec = text("codec")
    val out = out("${source.base()}.${audioExtension(codec)}")
    val settings = audioSettings("codec", "bitrate")
    val done = try {
        studioAudio(source, out, settings, cancelled) { part, text -> status(text, part) }
    } finally {
        (settings.denoiser as? Denoiser)?.close()
    }
    if (cancelled()) return ""
    var result = "$done ${formatBytes(out.length())}\n" + saved(out)
    if (on("mux")) {
        val video = out("${source.base()} new audio.mkv")
        status("Putting it into the video")
        mkvmerge("-o", video.absolutePath, "--no-audio", source.absolutePath, out.absolutePath)
        result += "\n" + saved(video)
    }
    return result
}

// ---- quality ----

private fun ToolRun.damageScan(): String {
    val source = file("video")
    val problems = ArrayList<String>()
    status("Checking the container")
    identify(source).errors.forEach { problems.add(it) }
    val out = out("${source.base()} repaired.mkv")
    if (!ToolEngine.probe().ready) throw IOException("The native engine is not ready.")
    val result = ToolEngine.runBlockingCommand(listOf("mkvmerge", "-o", out.absolutePath, source.absolutePath), timeoutSeconds = 3600)
    result.output.lineSequence().filter { it.startsWith("Warning:") || it.startsWith("Error:") }.take(10).forEach { problems.add(it) }
    status("Checking the timing")
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source.absolutePath)
        for (i in 0 until extractor.trackCount) extractor.selectTrack(i)
        val last = HashMap<Int, Long>()
        val gaps = HashMap<Int, Int>()
        while (!cancelled()) {
            val track = extractor.sampleTrackIndex
            if (track < 0) break
            val time = extractor.sampleTime
            val isAudio = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            val before = last[track]
            if (isAudio && before != null && time - before > 1_000_000) gaps[track] = (gaps[track] ?: 0) + 1
            last[track] = time
            if (!extractor.advance()) break
        }
        gaps.forEach { (track, count) -> problems.add("Track ${track + 1}: $count gaps longer than a second in the sound.") }
        val ends = last.values
        if (ends.size > 1 && ends.max() - ends.min() > 10_000_000) problems.add("Some tracks end more than 10 seconds before others.")
    } catch (e: Exception) {
        problems.add("The phone cannot read this file: ${e.message}")
    } finally {
        extractor.release()
    }
    if (on("decode") && !cancelled()) {
        try {
            var frames = 0
            decodeBand(context, Uri.fromFile(source), 0f, 0.1f, 5000, cancelled) { time, _, duration ->
                frames++
                status("Playing through the picture", if (duration > 0) time.toFloat() / duration else null)
            }
            if (frames == 0) problems.add("No picture could be decoded.")
        } catch (e: Exception) {
            problems.add("Picture decoding failed: ${e.message}")
        }
    }
    if (cancelled()) return ""
    val report = if (problems.isEmpty()) "No damage found." else problems.distinct().joinToString("\n") { "• $it" }
    val fixed = if (on("repair") && out.length() > 0) "\nRemuxed copy (rebuilds the index and container):\n" + saved(out) else ""
    return report + fixed
}

private fun ToolRun.bitrateGraph(): String {
    val source = file("video")
    val seconds = ArrayList<Long>()
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(source.absolutePath)
        val track = extractor.firstTrack("video/") ?: throw IOException("No video track.")
        extractor.selectTrack(track)
        val buffer = java.nio.ByteBuffer.allocate(16 * 1024 * 1024)
        status("Measuring")
        while (!cancelled()) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val second = (extractor.sampleTime / 1_000_000).toInt().coerceIn(0, 86_400)
            while (seconds.size <= second) seconds.add(0L)
            seconds[second] = seconds[second] + size
            extractor.advance()
        }
    } finally {
        extractor.release()
    }
    if (seconds.isEmpty()) throw IOException("Nothing could be read.")
    val peak = seconds.max()
    val average = seconds.sum() / seconds.size
    fun mbit(bytes: Long) = "%.2f Mb/s".format(bytes * 8 / 1_000_000.0)
    val graph = Bitmap.createBitmap(1200, 600, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(graph)
    canvas.drawColor(Color.BLACK)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.rgb(140, 120, 255)
    for (x in 0 until 1200) {
        val from = x * seconds.size / 1200
        val to = maxOf(from + 1, (x + 1) * seconds.size / 1200)
        val value = (from until minOf(to, seconds.size)).maxOfOrNull { seconds[it] } ?: 0L
        canvas.drawLine(x.toFloat(), 600f, x.toFloat(), 600f - 540f * value / peak, paint)
    }
    paint.color = Color.WHITE
    paint.textSize = 28f
    val line = 600f - 540f * average / peak
    canvas.drawLine(0f, line, 1200f, line, paint)
    canvas.drawText("peak ${mbit(peak)}   average ${mbit(average)}   ${formatDuration(seconds.size * 1000L)}", 16f, 36f, paint)
    val out = out("${source.base()} bitrate.png")
    savePng(graph, out)
    show(out)
    return "Video bit rate: average ${mbit(average)}, peak ${mbit(peak)} at ${formatDuration(seconds.indexOf(peak) * 1000L)}.\n" + saved(out)
}

private fun grey(bitmap: Bitmap, width: Int, height: Int): IntArray {
    val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
    val pixels = IntArray(width * height)
    scaled.getPixels(pixels, 0, width, 0, 0, width, height)
    return IntArray(pixels.size) {
        val p = pixels[it]
        (Color.red(p) * 77 + Color.green(p) * 150 + Color.blue(p) * 29) shr 8
    }
}

private fun ToolRun.qualityScore(): String {
    val a = file("video")
    val b = file("other")
    val count = text("samples").toIntOrNull() ?: 20
    val first = MediaMetadataRetriever()
    val second = MediaMetadataRetriever()
    val scores = ArrayList<Triple<Long, Double, Double>>()
    try {
        first.setDataSource(a.absolutePath)
        second.setDataSource(b.absolutePath)
        val length = first.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        for (i in 1..count) {
            if (cancelled()) return ""
            status("Comparing frame $i of $count", i.toFloat() / count)
            val time = length * i / (count + 1)
            val x = first.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val y = second.getFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
            val width = minOf(960, x.width) and 7.inv()
            val height = (width.toLong() * x.height / x.width).toInt() and 7.inv()
            val p = grey(x, width, height)
            val q = grey(y, width, height)
            scores.add(Triple(time, ssim(p, q, width, height), psnr(p, q)))
        }
    } finally {
        runCatching { first.release() }
        runCatching { second.release() }
    }
    if (scores.isEmpty()) throw IOException("No frames could be compared.")
    val mean = scores.map { it.second }.average()
    val worst = scores.minBy { it.second }
    val verdict = when {
        mean > 0.98 -> "Looks practically identical."
        mean > 0.95 -> "Very close."
        mean > 0.90 -> "Visible differences in places."
        else -> "Clearly different."
    }
    return "SSIM %.4f, PSNR %.1f dB over %d frames.\n".format(mean, scores.map { it.third }.average(), scores.size) +
        "Weakest at ${formatDuration(worst.first)}: %.4f.\n".format(worst.second) + verdict +
        "\nBoth files must show the same cut of the video."
}

private fun pick(label: String, key: String = "video") = Field(key, label, Kind.FILE)

private fun toggle(key: String, label: String, on: Boolean = false) = Field(key, label, Kind.TOGGLE, default = on.toString())

private fun words(key: String, label: String, default: String = "", optional: Boolean = false) =
    Field(key, label, Kind.TEXT, default = default, optional = optional)

val STUDIO_TOOLS: List<Tool> = listOf(
    Tool("table", MUX, "Track table", "Edit the tracks of many files at once", "Open table", listOf(
        Field("files", "Files", Kind.FILES),
    )) { trackTable() },
    Tool("copysetup", MUX, "Copy track setup", "Give a season the same names, languages and flags", "Apply", listOf(
        pick("File that is already right", "template"), Field("files", "Files to change", Kind.FILES),
    )) { copySetup() },
    Tool("mp4", MUX, "To MP4 or MOV", "No re-encoding, with fast start", "Convert", listOf(
        pick("Video"), choice("kind", "Container", "MP4", "MOV"),
    )) { toMp4() },
    Tool("bluray", MUX, "Blu-ray playlist", "Join a disc's clips with chapters (unencrypted)", "Import", listOf(
        Field("files", "The .mpls and its .m2ts files", Kind.FILES),
    )) { bluray() },
    Tool("scenes", MUX, "Chapters from scenes", "Make chapters where the picture changes", "Make chapters", listOf(
        pick("Video"), choice("sensitivity", "How many", "Normal", "Fewer", "More"),
        choice("gap", "Shortest chapter", "3 minutes", "1 minutes", "5 minutes", "10 minutes"),
    )) { sceneChapters() },
    Tool("titles", MUX, "Titles and cover art", "From AniList or TMDB", "Search and tag", listOf(
        pick("Video"), choice("service", "Service", "AniList", "TMDB"),
        words("search", "Search (empty: from the file name)", optional = true), words("pick", "Match number", "1"),
        words("key", "TMDB API key (remembered)", optional = true),
    )) { titles() },
    Tool("command", MUX, "Custom mkvmerge", "See the command and add your own options", "Go", listOf(
        Field("files", "Input files", Kind.FILES), words("options", "Options, for example --title \"My film\"", optional = true),
        toggle("preview", "Preview only", true),
    )) { command() },
    Tool("delaylive", MUX, "Delay and stretch", "Adjust while watching", "Open preview", listOf(
        pick("Video"), Field("other", "Subtitle or audio file", Kind.FILE),
    )) { delayPreview() },

    Tool("studio", STUDIO, "Subtitle studio", "Wave timeline, split, merge, spelling, warnings", "Open studio", listOf(
        Field("video", "Video (for the sound wave)", Kind.FILE, optional = true), pick("Subtitle file", "subtitle"),
    )) { subtitleStudio() },
    Tool("styles", STUDIO, "Style editor", ".ass styles, position, fade and karaoke", "Open editor", listOf(
        pick(".ass file", "subtitle"),
    )) { styleStudio() },
    Tool("snap", SUBS, "Snap to scene changes", "Move line edges onto cuts", "Snap", listOf(
        pick("Video"), pick("Subtitle file", "subtitle"),
    )) { snap() },

    Tool("encode", VIDEO, "Video encoder", "H.264, HEVC or AV1, crop, clean-up, logo", "Encode", listOf(
        pick("Video"),
        choice("profile", "Made for", "Custom", "Discord and web", "Android phones", "Apple devices", "TV and Chromecast", "Archive (MKV)"),
        choice("codec", "Codec", "HEVC", "H.264", "AV1"),
        choice("quality", "Quality", "60 balanced", "45 small", "75 high", "90 very high"),
        words("bitrate", "Or a fixed bit rate in Mb/s", optional = true),
        choice("height", "Resolution", "Keep", "2160p (4K)", "1440p", "1080p", "720p", "480p"),
        choice("sharpen", "Sharpen", "Auto (when enlarging)", "Off", "Light", "Strong"),
        toggle("bars", "Remove black bars automatically"),
        words("crop", "Or crop: left,top,right,bottom", optional = true),
        toggle("deinterlace", "Deinterlace"), choice("denoise", "Noise reduction", "Off", "Light", "Strong"),
        Field("logo", "Logo picture", Kind.FILE, optional = true),
        choice("corner", "Logo position", "Top right", "Top left", "Bottom left", "Bottom right"),
        choice(
            "fps", "Frame rate", "Same as source", "23.976 film, anime", "24 cinema", "25 PAL TV", "29.97 NTSC TV",
            "30 web video", "50 PAL sport", "59.94 NTSC sport", "60 games, phones", "120 high refresh",
        ),
        words("zones", "Quality zones: 00:10:00-00:11:30=150 (percent)", optional = true),
        toggle("test", "Test on 30 seconds first"),
        toggle("audioOn", "Audio studio: change the audio too"),
        choice("audioCodec", "Audio codec", "AAC", "FLAC", "Opus").onlyIf("audioOn"),
        choice("channels", "Channels", "Keep", "Stereo", "5.1", "Mono").onlyIf("audioOn"),
        choice("audioBitrate", "Audio bitrate (not for FLAC)", "192 kb/s", "128 kb/s", "256 kb/s", "384 kb/s", "640 kb/s").onlyIf("audioOn"),
        choice("loudness", "Loudness", "Off", "-14 LUFS online", "-16 LUFS mobile", "-23 LUFS TV").onlyIf("audioOn"),
        toggle("noise", "Remove background noise (speech)").onlyIf("audioOn"),
        words("centre", "Stereo downmix: voice level", "0.7").onlyIf("audioOn"),
        words("rear", "Stereo downmix: rear level", "0.7").onlyIf("audioOn"),
    )) { encode() },
    Tool("audio", VIDEO, "Audio studio", "AAC, FLAC, Opus, 5.1 and loudness", "Convert", listOf(
        pick("Video or audio"), choice("codec", "Codec", "AAC", "FLAC", "Opus"),
        choice("channels", "Channels", "Stereo", "Keep", "5.1", "Mono"),
        choice("bitrate", "Bitrate (not for FLAC)", "192 kb/s", "128 kb/s", "256 kb/s", "384 kb/s", "640 kb/s"),
        choice("loudness", "Loudness", "Off", "-14 LUFS online", "-16 LUFS mobile", "-23 LUFS TV"),
        words("centre", "Stereo downmix: voice level", "0.7"), words("rear", "Stereo downmix: rear level", "0.7"),
        toggle("noise", "Remove background noise (speech; music gets cut too)"),
        toggle("mux", "Also put it into the video"),
    )) { audio() },

    Tool("damage", QUALITY, "Damage scan and repair", "Find broken files and remux them", "Scan", listOf(
        pick("Video"), toggle("decode", "Also decode the whole picture (slow)"), toggle("repair", "Save a remuxed copy", true),
    )) { damageScan() },
    Tool("bitrate", QUALITY, "Bitrate graph", "Video bit rate over time", "Draw", listOf(pick("Video"))) { bitrateGraph() },
    Tool("frames", QUALITY, "Frame comparison", "Two releases under one slider", "Open", listOf(
        pick("Release A"), pick("Release B", "other"),
    )) { compareView() },
    Tool("score", QUALITY, "Quality score", "SSIM and PSNR against the original", "Measure", listOf(
        pick("Original"), pick("Encoded copy", "other"), choice("samples", "Frames to check", "20", "50", "100"),
    )) { qualityScore() },

    Tool("tableapply", MUX, "Apply track table", "Rewrites the files with your track settings", "Apply again", listOf(
        Field("files", "Files", Kind.FILES), words("plan", "Track settings"),
    ), hidden = true) { applyPlan(uris("files"), planFromJson(text("plan"))) },
    Tool("delayapply", MUX, "Save delay", "Writes the delay you chose", "Save again", listOf(
        pick("Video"), Field("other", "Subtitle or audio file", Kind.FILE), words("delay", "Delay in ms"), words("factor", "Stretch"),
    ), hidden = true) { saveDelay() },
)

private fun ToolRun.saveDelay(): String {
    val delay = text("delay").toLongOrNull() ?: 0L
    val factor = text("factor").toDoubleOrNull() ?: 1.0
    val other = file("other")
    if (other.extension.lowercase() in listOf("srt", "ass", "ssa", "vtt")) {
        return writeSub("${other.base()}.synced.${other.extension}", retime(readSub(other), other.extension, factor, delay))
    }
    val source = file("video")
    val audio = identify(other).tracks.filter { it.type == "audio" }
    val out = out("${source.base()} synced audio.mkv")
    val args = mutableListOf("-o", out.absolutePath, source.absolutePath, "--no-video", "--no-subtitles", "--no-chapters")
    audio.forEach { args += listOf("--sync", "${it.id}:$delay,$factor") }
    args += other.absolutePath
    status("Muxing")
    mkvmerge(args)
    return saved(out)
}

// ---- the track table's data ----

class TrackSeen(val type: String, val codec: String, val language: String?, val name: String?, val isDefault: Boolean, val forced: Boolean)

/** The settings of one track, found by its type and its position among tracks of that type. */
data class TrackRow(
    val type: String,
    val position: Int,
    val codec: String,
    val language: String,
    val name: String,
    val isDefault: Boolean,
    val forced: Boolean,
    val keep: Boolean = true,
)

fun rowsOf(tracks: List<TrackSeen>): List<TrackRow> = listOf("video", "audio", "subtitles").flatMap { type ->
    tracks.filter { it.type == type }.mapIndexed { i, t ->
        TrackRow(type, i, t.codec, t.language.orEmpty(), t.name.orEmpty(), t.isDefault, t.forced)
    }
}

fun planToJson(rows: List<TrackRow>): String = JSONArray().also { array ->
    rows.forEach {
        array.put(
            JSONObject().put("t", it.type).put("p", it.position).put("l", it.language).put("n", it.name)
                .put("d", it.isDefault).put("f", it.forced).put("k", it.keep),
        )
    }
}.toString()

private fun planFromJson(text: String): List<TrackRow> {
    val array = JSONArray(text)
    return (0 until array.length()).map {
        val o = array.getJSONObject(it)
        TrackRow(o.getString("t"), o.getInt("p"), "", o.getString("l"), o.getString("n"), o.getBoolean("d"), o.getBoolean("f"), o.getBoolean("k"))
    }
}

private fun Field.onlyIf(key: String) = Field(this.key, label, kind, options, default, optional, lines, key)
