// SPDX-License-Identifier: GPL-2.0-or-later
// Subtitle clean-up, naming, checks and uploads. Plain Kotlin, so it is unit tested.
package com.krish.subextractor.core

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Base64
import kotlin.math.roundToLong

// ---- subtitle text ----

private val ADS = Regex(
    """(?i)(opensubtitles|subscene|yify|www\.\S+\.(com|net|org)|https?://|subtitles? (by|downloaded)|synced (and|&) corrected|advertise your|support us and)""",
)
private val HEARING = Regex("""\[[^\]\n]*]|\([^)\n]*\)|♪[^♪\n]*♪?|^\s*-?\s*[A-Z][A-Z .']{1,20}:\s*""", RegexOption.MULTILINE)

class CleanRules(
    val find: String = "",
    val replace: String = "",
    val regex: Boolean = false,
    val removeAds: Boolean = false,
    val removeHearing: Boolean = false,
)

fun cleanSubtitles(cues: List<Cue>, rules: CleanRules): List<Cue> {
    val pattern = if (rules.find.isEmpty()) null else {
        Regex(if (rules.regex) rules.find else Regex.escape(rules.find))
    }
    return cues.mapNotNull { cue ->
        var text = cue.text
        if (rules.removeAds && ADS.containsMatchIn(text)) return@mapNotNull null
        if (rules.removeHearing) text = text.replace(HEARING, "")
        if (pattern != null) {
            text = if (rules.regex) pattern.replace(text, rules.replace) else text.replace(rules.find, rules.replace)
        }
        text = text.lines().map { it.trim() }.filter { it.isNotEmpty() && it != "-" }.joinToString("\n")
        if (text.isEmpty()) null else cue.copy(text = text)
    }
}

private val SRT_TIME = Regex("""(\d{1,2}):(\d{2}):(\d{2})([,.])(\d{3})""")
private val ASS_EVENT = Regex("""^((?:Dialogue|Comment):\s*[^,]*,)([^,]+),([^,]+),""", RegexOption.MULTILINE)
private val ASS_TIME = Regex("""(\d+):(\d{2}):(\d{2})\.(\d{2})""")

/** Multiplies every time by [factor] and adds [shiftMs]. Styles and layout stay as they are. */
fun retime(content: String, extension: String, factor: Double, shiftMs: Long = 0): String =
    retimeEach(content, extension) { _, ms -> (ms * factor).roundToLong() + shiftMs }

/** Moves every time with [move], which is also told where the line it belongs to starts. */
fun retimeEach(content: String, extension: String, move: (start: Long, ms: Long) -> Long): String {
    fun moved(start: Long, ms: Long) = move(start, ms).coerceAtLeast(0)
    if (extension.lowercase() in listOf("ass", "ssa")) {
        fun read(text: String): Long? {
            val (h, min, s, cs) = ASS_TIME.matchEntire(text.trim())?.destructured ?: return null
            return h.toLong() * 3_600_000 + min.toLong() * 60_000 + s.toLong() * 1000 + cs.toLong() * 10
        }
        fun ass(start: Long?, text: String): String {
            val v = moved(start ?: return text, read(text) ?: return text)
            return "%d:%02d:%02d.%02d".format(v / 3_600_000, v / 60_000 % 60, v / 1000 % 60, v / 10 % 100)
        }
        return ASS_EVENT.replace(content) {
            val start = read(it.groupValues[2])
            "${it.groupValues[1]}${ass(start, it.groupValues[2])},${ass(start, it.groupValues[3])},"
        }
    }
    return content.lines().joinToString("\n") { line ->
        fun read(match: MatchResult): Long {
            val (h, m, s, _, ms) = match.destructured
            return h.toLong() * 3_600_000 + m.toLong() * 60_000 + s.toLong() * 1000 + ms.toLong()
        }
        if (!line.contains("-->")) line else SRT_TIME.replace(line) {
            val sep = it.groupValues[4]
            val v = moved(SRT_TIME.find(line)?.let(::read) ?: 0L, read(it))
            "%02d:%02d:%02d%s%03d".format(v / 3_600_000, v / 60_000 % 60, v / 1000 % 60, sep, v % 1000)
        }
    }
}

/** Puts the lines of [second] under those of [first] that are on screen at the same time. */
fun dualCues(first: List<Cue>, second: List<Cue>): List<Cue> {
    val used = BooleanArray(second.size)
    val joined = first.map { cue ->
        val under = second.indices.filter { i ->
            val other = second[i]
            val overlap = minOf(cue.endMs, other.endMs) - maxOf(cue.startMs, other.startMs)
            !used[i] && overlap * 2 > minOf(cue.endMs - cue.startMs, other.endMs - other.startMs)
        }
        under.forEach { used[it] = true }
        if (under.isEmpty()) cue else cue.copy(text = cue.text + "\n" + under.joinToString(" ") { second[it].text.replace('\n', ' ') })
    }
    return (joined + second.filterIndexed { i, _ -> !used[i] }).sortedBy { it.startMs }
}

/** Lines of "word=replacement". */
fun parseGlossary(text: String): List<Pair<String, String>> = text.lines().mapNotNull { line ->
    val at = line.indexOf('=')
    if (at <= 0) null else line.substring(0, at).trim().takeIf { it.isNotEmpty() }?.let { it to line.substring(at + 1).trim() }
}.sortedByDescending { it.first.length }

fun applyGlossary(line: String, glossary: List<Pair<String, String>>): String =
    glossary.fold(line) { text, (from, to) -> text.replace(from, to, ignoreCase = true) }

// ---- names ----

private val RESOLUTION = Regex("""(?i)(2160|1440|1080|720|576|480)[pi]""")
private val SHOW_END = Regex("""(?i)[ ._\-\[(]*(s\d{1,2}[ ._-]*e\d|(?<![a-z])(ep?|episode)[ ._-]*\d|\d{1,2}x\d{2}|-\s*\d{1,4}(?!\d)|\d{3,4}p).*$""")

/** Fills {show}, {s}, {e}, {res}, {name} from a file name. The extension is kept. */
fun templateName(template: String, fileName: String): String {
    val base = fileName.substringBeforeLast('.')
    val extension = fileName.substringAfterLast('.', "")
    val episode = episodeOf(fileName)
    val show = base.replace(Regex("""^\[[^]]*]\s*"""), "").replace(SHOW_END, "").replace('.', ' ').replace('_', ' ').trim()
    val result = template
        .replace("{show}", show.ifEmpty { base })
        .replace("{s}", "%02d".format(episode?.season ?: 1))
        .replace("{e}", episode?.let { "%02d".format(it.number) } ?: "00")
        .replace("{res}", RESOLUTION.find(base)?.value?.lowercase() ?: "")
        .replace("{name}", base)
        .replace(Regex("""\[\s*]|\(\s*\)"""), "")
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()
    return if (extension.isEmpty()) result else "$result.$extension"
}

// ---- fonts ----

/** Font names used by the styles and lines of an .ass file, without the leading "@". */
fun assFonts(content: String): Set<String> {
    val names = LinkedHashSet<String>()
    var column = 1
    content.lines().forEach { line ->
        if (line.startsWith("Format:") && line.contains("Fontname")) {
            column = line.substringAfter(':').split(',').indexOfFirst { it.trim() == "Fontname" }
        }
        if (line.startsWith("Style:")) line.substringAfter(':').split(',').getOrNull(column)?.let { names.add(it.trim().removePrefix("@")) }
    }
    Regex("""\\fn@?([^\\}]+)""").findAll(content).forEach { names.add(it.groupValues[1].trim()) }
    return names.filter { it.isNotEmpty() }.toSet()
}

/** Family and full names stored in a TrueType or OpenType file. */
fun fontNames(data: ByteArray): Set<String> {
    fun u16(at: Int) = ((data[at].toInt() and 255) shl 8) or (data[at + 1].toInt() and 255)
    fun u32(at: Int) = (u16(at) shl 16) or u16(at + 2)
    val names = LinkedHashSet<String>()
    runCatching {
        // A collection holds several fonts.
        val starts = if (String(data, 0, 4, Charsets.ISO_8859_1) == "ttcf") List(u32(8)) { u32(12 + it * 4) } else listOf(0)
        for (start in starts) {
            val table = (0 until u16(start + 4)).map { start + 12 + it * 16 }
                .firstOrNull { String(data, it, 4, Charsets.ISO_8859_1) == "name" } ?: continue
            val name = u32(table + 8)
            val strings = name + u16(name + 4)
            for (i in 0 until u16(name + 2)) {
                val record = name + 6 + i * 12
                if (u16(record + 6) !in listOf(1, 4, 16)) continue
                val charset = if (u16(record) == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE
                names.add(String(data, strings + u16(record + 10), u16(record + 8), charset))
            }
        }
    }
    return names
}

// ---- checks before muxing ----

class CheckTrack(val type: String, val codec: String, val language: String?, val isDefault: Boolean)

fun muxWarnings(tracks: List<CheckTrack>, attachments: Int): List<String> {
    val warnings = ArrayList<String>()
    if (tracks.none { it.type == "video" }) warnings.add("There is no video track.")
    if (tracks.none { it.type == "audio" }) warnings.add("There is no audio track.")
    for (type in listOf("video", "audio", "subtitles")) {
        if (tracks.count { it.type == type && it.isDefault } > 1) warnings.add("More than one $type track is marked default.")
    }
    tracks.forEachIndexed { i, track ->
        if (track.type != "video" && (track.language.isNullOrBlank() || track.language == "und")) {
            warnings.add("Track ${i + 1} (${track.type}) has no language.")
        }
    }
    val styled = tracks.any { it.codec.contains("ASS", true) || it.codec.contains("SSA", true) || it.codec.contains("SubStation", true) }
    if (styled && attachments == 0) warnings.add("Styled subtitles but no attached fonts.")
    return warnings
}

// ---- picture subtitles (Blu-ray .sup) ----

/** One subtitle picture. [gray] has one byte per pixel: brightness times opacity. */
class SupImage(val startMs: Long, val endMs: Long, val width: Int, val height: Int, val gray: ByteArray)

fun parsePgs(data: ByteArray): List<SupImage> {
    fun u8(at: Int) = data[at].toInt() and 255
    fun u16(at: Int) = (u8(at) shl 8) or u8(at + 1)
    val palettes = HashMap<Int, IntArray>()
    val objects = HashMap<Int, java.io.ByteArrayOutputStream>()
    val sizes = HashMap<Int, Pair<Int, Int>>()
    val out = ArrayList<SupImage>()
    var shown: SupImage? = null
    var showing = emptyList<Int>()
    var palette = 0
    var time = 0L
    var at = 0
    while (at + 13 <= data.size && data[at] == 'P'.code.toByte() && data[at + 1] == 'G'.code.toByte()) {
        val pts = ((u16(at + 2).toLong() shl 16) or u16(at + 4).toLong()) / 90
        val type = u8(at + 10)
        val size = u16(at + 11)
        val body = at + 13
        if (body + size > data.size) break
        when (type) {
            0x16 -> {
                time = pts
                palette = u8(body + 9)
                var p = body + 11
                showing = List(u8(body + 10)) {
                    val id = u16(p)
                    p += if (u8(p + 3) and 0x80 != 0) 16 else 8
                    id
                }
            }
            0x14 -> {
                val colors = palettes.getOrPut(u8(body)) { IntArray(256) }
                var p = body + 2
                while (p + 5 <= body + size) {
                    colors[u8(p)] = u8(p + 1) * u8(p + 4) / 255
                    p += 5
                }
            }
            0x15 -> {
                val id = u16(body)
                if (u8(body + 3) and 0x80 != 0) {
                    sizes[id] = u16(body + 7) to u16(body + 9)
                    objects[id] = java.io.ByteArrayOutputStream().also { it.write(data, body + 11, size - 11) }
                } else {
                    objects[id]?.write(data, body + 4, size - 4)
                }
            }
            0x80 -> {
                shown?.let { out.add(SupImage(it.startMs, time, it.width, it.height, it.gray)) }
                shown = null
                val parts = showing.mapNotNull { id ->
                    val (w, h) = sizes[id] ?: return@mapNotNull null
                    val rle = objects[id]?.toByteArray() ?: return@mapNotNull null
                    Triple(w, h, decodeRle(rle, w, h, palettes[palette] ?: IntArray(256)))
                }
                if (parts.isNotEmpty()) {
                    val width = parts.maxOf { it.first }
                    val height = parts.sumOf { it.second }
                    val gray = ByteArray(width * height)
                    var row = 0
                    for ((w, h, pixels) in parts) {
                        for (y in 0 until h) System.arraycopy(pixels, y * w, gray, (row + y) * width, w)
                        row += h
                    }
                    shown = SupImage(time, time + 4000, width, height, gray)
                }
            }
        }
        at = body + size
    }
    shown?.let { out.add(it) }
    return out
}

private fun decodeRle(data: ByteArray, width: Int, height: Int, colors: IntArray): ByteArray {
    val out = ByteArray(width * height)
    var i = 0
    var x = 0
    var y = 0
    fun next() = if (i < data.size) data[i++].toInt() and 255 else 0
    while (i < data.size && y < height) {
        var color = next()
        var run = 1
        if (color == 0) {
            val flags = next()
            run = flags and 0x3f
            if (flags and 0x40 != 0) run = (run shl 8) or next()
            color = if (flags and 0x80 != 0) next() else 0
            if (run == 0) {
                x = 0
                y++
                continue
            }
        }
        repeat(run) {
            if (x < width) out[y * width + x++] = colors[color].toByte()
        }
    }
    return out
}

// ---- matching sound ----

/** How sudden each 10 ms step of a loudness curve is; level differences between releases drop out. */
private fun edges(values: FloatArray): FloatArray {
    val logs = FloatArray(values.size) { kotlin.math.ln(1f + values[it] * 100f) }
    val mean = if (logs.isEmpty()) 0f else logs.average().toFloat()
    return FloatArray(logs.size) { logs[it] - mean }
}

private fun score(a: FloatArray, b: FloatArray, lag: Int): Double {
    var sum = 0.0
    var aa = 0.0
    var bb = 0.0
    var i = maxOf(0, -lag)
    val end = minOf(a.size, b.size - lag)
    var count = 0
    while (i < end) {
        val x = a[i]
        val y = b[i + lag]
        sum += x * y
        aa += x * x
        bb += y * y
        i++
        count++
    }
    if (count < 1000 || aa == 0.0 || bb == 0.0) return -1.0
    return sum / kotlin.math.sqrt(aa * bb)
}

class Match(val offsetMs: Long, val score: Double)

private fun bestLag(a: FloatArray, b: FloatArray, maxLag: Int): Pair<Int, Double> {
    var best = 0
    var bestScore = -2.0
    // Coarse steps first, then every step around the best one.
    var lag = -maxLag
    while (lag <= maxLag) {
        val s = score(a, b, lag)
        if (s > bestScore) {
            best = lag
            bestScore = s
        }
        lag += 5
    }
    for (near in best - 5..best + 5) {
        val s = score(a, b, near)
        if (s > bestScore) {
            best = near
            bestScore = s
        }
    }
    return best to bestScore
}

/** How much later the sound in [other] is than in [reference]; both hold one value per 10 ms. */
fun audioOffset(reference: FloatArray, other: FloatArray, maxMs: Long = 60_000): Match {
    val (lag, value) = bestLag(edges(reference), edges(other), (maxMs / 10).toInt())
    return Match(lag * 10L, value)
}

/** The shift that puts [cues] where the sound is loud. Positive means the subtitles must be later. */
fun subtitleOffset(sound: FloatArray, cues: List<Cue>, maxMs: Long = 60_000): Match {
    val speaking = FloatArray(sound.size)
    for (cue in cues) {
        for (i in (cue.startMs / 10).toInt() until minOf(sound.size.toLong(), cue.endMs / 10).toInt()) speaking[i] = 1f
    }
    val mean = if (speaking.isEmpty()) 0f else speaking.average().toFloat()
    for (i in speaking.indices) speaking[i] -= mean
    val (lag, value) = bestLag(speaking, edges(sound), (maxMs / 10).toInt())
    return Match(lag * 10L, value)
}

// ---- uploads ----

private fun send(connection: HttpURLConnection): String {
    val code = connection.responseCode
    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
    val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    if (code !in 200..299) throw IOException("Upload failed with error $code. ${text.take(200)}")
    return text
}

private fun copy(file: File, out: java.io.OutputStream, cancelled: () -> Boolean, progress: (Long) -> Unit) {
    file.inputStream().use { input ->
        val buffer = ByteArray(256 * 1024)
        var done = 0L
        while (true) {
            if (cancelled()) throw IOException("Cancelled")
            val n = input.read(buffer)
            if (n < 0) return
            out.write(buffer, 0, n)
            done += n
            progress(done)
        }
    }
}

private fun multipart(
    url: String, field: String, file: File, name: String, extra: Map<String, String>,
    cancelled: () -> Boolean, progress: (Long) -> Unit,
): Map<*, *> {
    val boundary = "muxen${System.nanoTime()}"
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.doOutput = true
    connection.requestMethod = "POST"
    connection.setChunkedStreamingMode(256 * 1024)
    connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
    connection.outputStream.use { out ->
        extra.forEach { (key, value) ->
            out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n".toByteArray())
        }
        val safe = name.replace("\"", "'")
        out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"$safe\"\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray())
        copy(file, out, cancelled, progress)
        out.write("\r\n--$boundary--\r\n".toByteArray())
    }
    return parseJson(send(connection)) as? Map<*, *> ?: throw IOException("The server sent an unreadable reply.")
}

fun uploadGofile(file: File, name: String, cancelled: () -> Boolean, progress: (Long) -> Unit): String {
    val reply = multipart("https://upload.gofile.io/uploadfile", "file", file, name, emptyMap(), cancelled, progress)
    return (reply["data"] as? Map<*, *>)?.get("downloadPage") as? String ?: throw IOException("GoFile refused the upload: ${reply["status"]}")
}

fun uploadPixeldrain(file: File, name: String, key: String, cancelled: () -> Boolean, progress: (Long) -> Unit): String {
    val path = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
    val connection = URL("https://pixeldrain.com/api/file/$path").openConnection() as HttpURLConnection
    connection.doOutput = true
    connection.requestMethod = "PUT"
    connection.setFixedLengthStreamingMode(file.length())
    connection.setRequestProperty("Authorization", "Basic " + Base64.getEncoder().encodeToString(":$key".toByteArray()))
    connection.outputStream.use { copy(file, it, cancelled, progress) }
    val id = (parseJson(send(connection)) as? Map<*, *>)?.get("id") ?: throw IOException("Pixeldrain gave no link.")
    return "https://pixeldrain.com/u/$id"
}

/** The official service takes 50 MB from a bot; a local Bot API server takes 2000 MB. */
fun telegramLimit(server: String) = if (server.isBlank()) 50L * 1000 * 1000 else 2000L * 1000 * 1000

private val RETRY_AFTER = Regex("retry after (\\d+)")

fun uploadTelegram(
    file: File, name: String, token: String, chat: String, cancelled: () -> Boolean, progress: (Long) -> Unit,
    server: String = "", text: String = "",
) {
    if (file.length() > telegramLimit(server)) throw IOException("$name is too large for this Telegram server.")
    val base = server.trim().trimEnd('/').ifEmpty { "https://api.telegram.org" }
    val extra = if (text.isEmpty()) mapOf("chat_id" to chat) else mapOf("chat_id" to chat, "caption" to text)
    var tries = 0
    while (true) {
        try {
            val reply = multipart("$base/bot$token/sendDocument", "document", file, name, extra, cancelled, progress)
            if (reply["ok"] != true) throw IOException("Telegram refused the file: ${reply["description"]}")
            return
        } catch (e: IOException) {
            // When too much is sent at once, Telegram says how long to wait.
            val seconds = RETRY_AFTER.find(e.message.orEmpty())?.groupValues?.get(1)?.toLongOrNull()
            if (seconds == null || seconds > 600 || ++tries > 3 || cancelled()) throw e
            Thread.sleep((seconds + 1) * 1000)
        }
    }
}
