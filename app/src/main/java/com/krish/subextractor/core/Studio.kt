// SPDX-License-Identifier: GPL-2.0-or-later
// Logic for the studio tools. Plain Kotlin, so it is unit tested.
package com.krish.subextractor.core

import java.io.OutputStream
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.tan

// ---- times ----

fun chapterTime(ms: Long) = "%02d:%02d:%02d.%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

/** A chapter file in the simple format mkvmerge reads. */
fun simpleChapters(starts: List<Long>): String = starts.mapIndexed { i, ms ->
    val n = "%02d".format(i + 1)
    "CHAPTER$n=${chapterTime(ms)}\nCHAPTER${n}NAME=Chapter ${i + 1}\n"
}.joinToString("")

// ---- Blu-ray playlist ----

class Playlist(val clips: List<String>, val chapters: List<Long>)

/** Reads the clip order and chapter marks of an .mpls file. */
fun parseMpls(data: ByteArray): Playlist {
    fun u8(at: Int) = data[at].toInt() and 255
    fun u16(at: Int) = (u8(at) shl 8) or u8(at + 1)
    fun u32(at: Int) = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
    require(data.size > 20 && String(data, 0, 4, Charsets.US_ASCII) == "MPLS") { "This is not a Blu-ray playlist." }
    val list = u32(8).toInt()
    val marks = u32(12).toInt()
    val clips = ArrayList<String>()
    val inTimes = ArrayList<Long>()
    val starts = ArrayList<Long>()
    var total = 0L
    var at = list + 10
    repeat(u16(list + 6)) {
        val length = u16(at)
        clips.add(String(data, at + 2, 5, Charsets.US_ASCII) + ".m2ts")
        // Times count at 45 kHz.
        val begin = u32(at + 14)
        val end = u32(at + 18)
        inTimes.add(begin)
        starts.add(total)
        total += end - begin
        at += length + 2
    }
    val chapters = ArrayList<Long>()
    if (marks > 0 && marks + 6 <= data.size) {
        var mark = marks + 6
        repeat(u16(marks + 4)) {
            val type = u8(mark + 1)
            val item = u16(mark + 2)
            if (type == 1 && item < clips.size) chapters.add((starts[item] + u32(mark + 4) - inTimes[item]) / 45)
            mark += 14
        }
    }
    return Playlist(clips, chapters)
}

// ---- command line ----

/** Splits typed options like a shell, keeping quoted text together. */
fun splitArgs(text: String): List<String> {
    val out = ArrayList<String>()
    val word = StringBuilder()
    var quote: Char? = null
    var has = false
    for (c in text) {
        when {
            quote != null -> if (c == quote) quote = null else word.append(c)
            c == '"' || c == '\'' -> {
                quote = c
                has = true
            }
            c.isWhitespace() -> if (word.isNotEmpty() || has) {
                out.add(word.toString())
                word.clear()
                has = false
            }
            else -> word.append(c)
        }
    }
    require(quote == null) { "A quote is not closed." }
    if (word.isNotEmpty() || has) out.add(word.toString())
    return out
}

// ---- subtitle editing ----

fun splitCue(cues: List<Cue>, index: Int): List<Cue> {
    val cue = cues[index]
    val lines = cue.text.split('\n')
    val (first, second) = if (lines.size > 1) {
        lines.take((lines.size + 1) / 2).joinToString("\n") to lines.drop((lines.size + 1) / 2).joinToString("\n")
    } else {
        val middle = cue.text.length / 2
        val space = cue.text.indices.filter { cue.text[it] == ' ' }.minByOrNull { abs(it - middle) }
        val cut = space ?: middle
        cue.text.substring(0, cut).trim() to cue.text.substring(cut).trim()
    }
    if (first.isEmpty() || second.isEmpty()) return cues
    val at = cue.startMs + (cue.endMs - cue.startMs) * first.length / (first.length + second.length)
    return cues.take(index) + cue.copy(endMs = at, text = first) + cue.copy(startMs = at, text = second) + cues.drop(index + 1)
}

fun mergeCues(cues: List<Cue>, index: Int): List<Cue> {
    if (index + 1 >= cues.size) return cues
    val a = cues[index]
    val b = cues[index + 1]
    val joined = a.copy(endMs = maxOf(a.endMs, b.endMs), text = a.text + "\n" + b.text)
    return cues.take(index) + joined + cues.drop(index + 2)
}

/** Exchanges the words of two lines; their times stay. */
fun swapText(cues: List<Cue>, a: Int, b: Int): List<Cue> {
    if (a !in cues.indices || b !in cues.indices) return cues
    return cues.mapIndexed { i, cue -> if (i == a) cue.copy(text = cues[b].text) else if (i == b) cue.copy(text = cues[a].text) else cue }
}

private fun isWide(c: Char) = c.code in 0x2E80..0x9FFF || c.code in 0xAC00..0xD7AF || c.code in 0xFF00..0xFF60

/** What makes a line hard to read, or an empty list. */
fun cueWarnings(cue: Cue, next: Cue?): List<String> {
    val out = ArrayList<String>()
    val seconds = (cue.endMs - cue.startMs) / 1000.0
    val letters = cue.text.filterNot { it == '\n' }
    val wide = letters.count { isWide(it) } > letters.length / 2
    val speed = if (seconds > 0) letters.length / seconds else 999.0
    if (speed > if (wide) 9 else 21) out.add("too fast (${speed.roundToInt()} characters a second)")
    val longest = cue.text.split('\n').maxOf { it.length }
    if (longest > if (wide) 18 else 42) out.add("line too long ($longest)")
    if (cue.text.count { it == '\n' } > 1) out.add("more than two lines")
    if (seconds < 0.7) out.add("shown too briefly")
    if (seconds > 7) out.add("shown too long")
    if (next != null && next.startMs < cue.endMs) out.add("overlaps the next line")
    return out
}

/** The linear change that puts two chosen times where they belong. */
fun twoPoint(cues: List<Cue>, old1: Long, new1: Long, old2: Long, new2: Long): List<Cue> {
    require(old2 != old1) { "Choose two different lines." }
    val factor = (new2 - new1).toDouble() / (old2 - old1)
    require(factor > 0.5 && factor < 2.0) { "These two points do not fit together." }
    fun move(t: Long) = (new1 + (t - old1) * factor).roundToLong().coerceAtLeast(0)
    return cues.map { it.copy(startMs = move(it.startMs), endMs = move(it.endMs)) }
}

/** Moves line starts and ends onto a scene change that is at most [withinMs] away. */
fun snapToScenes(cues: List<Cue>, scenes: List<Long>, withinMs: Long = 300): List<Cue> {
    fun snap(t: Long) = scenes.minByOrNull { abs(it - t) }?.takeIf { abs(it - t) <= withinMs } ?: t
    return cues.map {
        val start = snap(it.startMs)
        val end = snap(it.endMs)
        if (end > start) it.copy(startMs = start, endMs = end) else it
    }
}

// ---- styled subtitles ----

class AssStyle(val name: String, val fields: LinkedHashMap<String, String>)

fun assStyles(content: String): List<AssStyle> {
    var format = emptyList<String>()
    var inside = false
    val out = ArrayList<AssStyle>()
    content.lines().forEach { line ->
        val text = line.trim()
        if (text.startsWith("[")) inside = text.contains("Styles", ignoreCase = true)
        if (!inside) return@forEach
        if (text.startsWith("Format:")) format = text.substringAfter(':').split(',').map { it.trim() }
        if (text.startsWith("Style:")) {
            val values = text.substringAfter(':').trim().split(',')
            val fields = LinkedHashMap<String, String>()
            format.forEachIndexed { i, key -> fields[key] = values.getOrElse(i) { "" } }
            fields["Name"]?.let { out.add(AssStyle(it, fields)) }
        }
    }
    return out
}

fun replaceAssStyle(content: String, name: String, fields: Map<String, String>): String =
    content.lines().joinToString("\n") { line ->
        val values = line.substringAfter(':').trim().split(',')
        if (line.trim().startsWith("Style:") && values.first() == name) {
            "Style: " + fields.values.joinToString(",") { it.replace(",", " ") }
        } else line.trimEnd('\r')
    }

private val OVERRIDES = Regex("""\{[^}]*\}""")

/**
 * Puts [tags] at the start of every line that uses [style] (all lines when null). With [karaoke],
 * each word (or character, for text without spaces) lights up in turn.
 */
fun assEffect(content: String, style: String?, tags: String, karaoke: Boolean): String {
    fun time(text: String): Long {
        val m = Regex("""(\d+):(\d{2}):(\d{2})\.(\d{2})""").matchEntire(text.trim()) ?: return 0
        val (h, min, s, cs) = m.destructured
        return h.toLong() * 360_000 + min.toLong() * 6000 + s.toLong() * 100 + cs.toLong()
    }
    return content.lines().joinToString("\n") { raw ->
        val line = raw.trimEnd('\r')
        if (!line.startsWith("Dialogue:")) return@joinToString line
        val parts = line.substringAfter(':').trim().split(',', limit = 10)
        if (parts.size < 10 || (style != null && parts[3] != style)) return@joinToString line
        var text = parts[9]
        if (karaoke) {
            val plain = text.replace(OVERRIDES, "")
            val length = (time(parts[2]) - time(parts[1])).coerceAtLeast(1)
            val pieces = if (plain.contains(' ')) Regex("""\S+\s*""").findAll(plain).map { it.value }.toList()
            else plain.map { it.toString() }
            val letters = pieces.sumOf { it.length }.coerceAtLeast(1)
            var done = 0
            text = pieces.joinToString("") { piece ->
                val from = length * done / letters
                done += piece.length
                "{\\k${length * done / letters - from}}$piece"
            }
        }
        val head = if (tags.isEmpty()) "" else "{$tags}"
        "Dialogue: " + parts.take(9).joinToString(",") + "," + head + text
    }
}

// ---- picture ----

/** How different two frames are, from 0 to 1, by their brightness spread. */
fun sceneDifference(a: IntArray, b: IntArray): Double {
    var sum = 0L
    var totalA = 0L
    var totalB = 0L
    for (i in a.indices) {
        totalA += a[i]
        totalB += b[i]
    }
    if (totalA == 0L || totalB == 0L) return 0.0
    for (i in a.indices) sum += abs(a[i] * totalB - b[i] * totalA)
    return sum.toDouble() / (2.0 * totalA * totalB)
}

fun brightnessSpread(pixels: IntArray): IntArray {
    val bins = IntArray(32)
    for (p in pixels) {
        val y = ((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8
        bins[y shr 3]++
    }
    return bins
}

/** Structural similarity of two brightness pictures of the same size, 1.0 when identical. */
fun ssim(a: IntArray, b: IntArray, width: Int, height: Int): Double {
    val c1 = (0.01 * 255).pow(2)
    val c2 = (0.03 * 255).pow(2)
    var total = 0.0
    var blocks = 0
    var y = 0
    while (y + 8 <= height) {
        var x = 0
        while (x + 8 <= width) {
            var sa = 0.0
            var sb = 0.0
            var aa = 0.0
            var bb = 0.0
            var ab = 0.0
            for (j in y until y + 8) for (i in x until x + 8) {
                val p = a[j * width + i].toDouble()
                val q = b[j * width + i].toDouble()
                sa += p
                sb += q
                aa += p * p
                bb += q * q
                ab += p * q
            }
            val ma = sa / 64
            val mb = sb / 64
            val va = aa / 64 - ma * ma
            val vb = bb / 64 - mb * mb
            val cov = ab / 64 - ma * mb
            total += ((2 * ma * mb + c1) * (2 * cov + c2)) / ((ma * ma + mb * mb + c1) * (va + vb + c2))
            blocks++
            x += 8
        }
        y += 8
    }
    return if (blocks == 0) 0.0 else total / blocks
}

fun psnr(a: IntArray, b: IntArray): Double {
    var error = 0.0
    for (i in a.indices) {
        val d = (a[i] - b[i]).toDouble()
        error += d * d
    }
    return if (error == 0.0) 99.0 else 10 * log10(255.0 * 255.0 * a.size / error)
}

/** Columns and rows of black bars: left, top, right, bottom in pixels. */
fun blackBars(pixels: IntArray, width: Int, height: Int): IntArray {
    fun dark(p: Int) = (p shr 16 and 255) < 28 && (p shr 8 and 255) < 28 && (p and 255) < 28
    fun row(y: Int) = (0 until width).count { dark(pixels[y * width + it]) } > width * 0.98
    fun column(x: Int) = (0 until height).count { dark(pixels[it * width + x]) } > height * 0.98
    var top = 0
    while (top < height / 3 && row(top)) top++
    var bottom = 0
    while (bottom < height / 3 && row(height - 1 - bottom)) bottom++
    var left = 0
    while (left < width / 3 && column(left)) left++
    var right = 0
    while (right < width / 3 && column(width - 1 - right)) right++
    return intArrayOf(left, top, right, bottom)
}

// ---- loudness (EBU R128) ----

private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    fun run(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = x
        y2 = y1
        y1 = y
        return y
    }
}

/** The two "K" filters of the loudness standard, for any sample rate. */
private fun kFilters(rate: Int): Pair<Biquad, Biquad> {
    var k = tan(Math.PI * 1681.974450955533 / rate)
    var q = 0.7071752369554196
    val vh = 10.0.pow(3.999843853973347 / 20)
    val vb = vh.pow(0.4996667741545416)
    var a0 = 1 + k / q + k * k
    val shelf = Biquad(
        (vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0,
        2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0,
    )
    k = tan(Math.PI * 38.13547087602444 / rate)
    q = 0.5003270373238773
    a0 = 1 + k / q + k * k
    return shelf to Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
}

/** Measures integrated loudness and the highest sample of interleaved 16-bit sound. */
class LoudnessMeter(private val channels: Int, rate: Int) {
    private val filters = List(channels) { kFilters(rate) }
    private val step = rate / 10
    private val steps = ArrayList<Double>()
    private var sum = 0.0
    private var count = 0
    var peak = 0.0
        private set

    fun add(pcm: ShortArray) {
        var i = 0
        while (i + channels <= pcm.size) {
            for (c in 0 until channels) {
                val x = pcm[i + c] / 32768.0
                if (abs(x) > peak) peak = abs(x)
                // In 5.1 the bass channel is left out and the rear ones count more.
                val weight = if (channels >= 6) (if (c == 3) 0.0 else if (c >= 4) 1.41 else 1.0) else 1.0
                val y = filters[c].second.run(filters[c].first.run(x))
                sum += weight * y * y
            }
            if (++count == step) {
                steps.add(sum / step)
                sum = 0.0
                count = 0
            }
            i += channels
        }
    }

    /** Loudness in LUFS, or null for silence. */
    fun integrated(): Double? {
        val blocks = (0..steps.size - 4).map { i -> (steps[i] + steps[i + 1] + steps[i + 2] + steps[i + 3]) / 4 }
        fun level(power: Double) = -0.691 + 10 * log10(power)
        val loud = blocks.filter { it > 0 && level(it) > -70 }
        if (loud.isEmpty()) return null
        val gate = level(loud.average()) - 10
        return level(loud.filter { level(it) > gate }.average())
    }
}

/** The gain that reaches [target] LUFS without pushing the peak past -1 dB. */
fun loudnessGain(measured: Double, peak: Double, target: Double): Double {
    val wanted = 10.0.pow((target - measured) / 20)
    return if (peak > 0) minOf(wanted, 0.891 / peak) else wanted
}

// ---- channel mixing ----

/**
 * Turns [channels] into 1, 2 or 6 output channels. Order is front left, front right, centre,
 * bass, rear left, rear right. [centre] and [rear] are how much of them goes into stereo.
 */
fun mixChannels(pcm: ShortArray, channels: Int, out: Int, centre: Float, rear: Float, gain: Double): ShortArray {
    if (channels == out && gain == 1.0) return pcm
    val frames = pcm.size / channels
    val result = ShortArray(frames * out)
    for (f in 0 until frames) {
        val base = f * channels
        fun input(c: Int) = if (c < channels) pcm[base + c].toFloat() else 0f
        fun put(c: Int, value: Float) {
            result[f * out + c] = (value * gain).toInt().coerceIn(-32768, 32767).toShort()
        }
        if (channels == out) {
            for (c in 0 until out) put(c, input(c))
            continue
        }
        val left: Float
        val right: Float
        if (channels >= 6) {
            val scale = 1f / (1f + centre + rear)
            left = (input(0) + centre * input(2) + rear * input(4)) * scale
            right = (input(1) + centre * input(2) + rear * input(5)) * scale
        } else {
            left = input(0)
            right = if (channels > 1) input(1) else input(0)
        }
        when (out) {
            1 -> put(0, (left + right) / 2)
            2 -> {
                put(0, left)
                put(1, right)
            }
            // Stereo stays in the front pair; nothing is invented for the other speakers.
            else -> for (c in 0 until out) put(c, if (channels >= out) input(c) else if (c == 0) left else if (c == 1) right else 0f)
        }
    }
    return result
}

// ---- FLAC ----

/** A small lossless FLAC writer (fixed predictors and Rice coding), 16-bit, up to 8 channels. */
class FlacWriter(private val out: OutputStream, private val rate: Int, private val channels: Int) {
    private val block = 4096
    private val pending = ShortArray(block * channels)
    private var filled = 0
    private var frame = 0

    private val bytes = java.io.ByteArrayOutputStream()
    private var bits = 0L
    private var used = 0

    init {
        require(channels in 1..8) { "FLAC holds up to 8 channels." }
        out.write("fLaC".toByteArray())
        out.write(byteArrayOf(0x80.toByte(), 0, 0, 34))
        put(block.toLong(), 16)
        put(block.toLong(), 16)
        put(0, 24)
        put(0, 24)
        put(rate.toLong(), 20)
        put(channels - 1L, 3)
        put(15, 5)
        // The total length and checksum are optional; zero means unknown.
        put(0, 36)
        repeat(4) { put(0, 32) }
        flushBytes()
    }

    private fun put(value: Long, count: Int) {
        for (i in count - 1 downTo 0) {
            bits = (bits shl 1) or ((value shr i) and 1)
            if (++used == 8) {
                bytes.write(bits.toInt())
                bits = 0
                used = 0
            }
        }
    }

    private fun flushBytes() {
        bytes.writeTo(out)
        bytes.reset()
    }

    fun write(pcm: ShortArray) {
        var at = 0
        while (at < pcm.size) {
            val n = minOf(pcm.size - at, pending.size - filled)
            System.arraycopy(pcm, at, pending, filled, n)
            filled += n
            at += n
            if (filled == pending.size) encode()
        }
    }

    fun finish() {
        if (filled >= channels) encode()
        out.flush()
    }

    private fun crc(data: ByteArray, width: Int, polynomial: Int): Int {
        var crc = 0
        val top = 1 shl (width - 1)
        val mask = (1 shl width) - 1
        for (b in data) {
            crc = crc xor ((b.toInt() and 255) shl (width - 8))
            repeat(8) { crc = (if (crc and top != 0) (crc shl 1) xor polynomial else crc shl 1) and mask }
        }
        return crc
    }

    private fun encode() {
        val size = filled / channels
        put(0x3FFE, 14)
        put(0, 2)
        put(7, 4) // block size follows as 16 bits
        put(0, 4) // rate is in the stream header
        put((channels - 1).toLong(), 4)
        put(4, 3) // 16 bits
        put(0, 1)
        // The frame number, written like a UTF-8 character.
        val n = frame++
        if (n < 0x80) {
            put(n.toLong(), 8)
        } else {
            val extra = if (n < 0x800) 1 else if (n < 0x10000) 2 else if (n < 0x200000) 3 else if (n < 0x4000000) 4 else 5
            put(((0xFF shl (7 - extra)) and 0xFF or (n shr (6 * extra))).toLong(), 8)
            for (i in extra - 1 downTo 0) put((0x80 or ((n shr (6 * i)) and 0x3F)).toLong(), 8)
        }
        put((size - 1).toLong(), 16)
        put(crc(bytes.toByteArray(), 8, 0x07).toLong(), 8)
        for (c in 0 until channels) subframe(IntArray(size) { pending[it * channels + c].toInt() })
        if (used != 0) put(0, 8 - used)
        put(crc(bytes.toByteArray(), 16, 0x8005).toLong(), 16)
        flushBytes()
        filled = 0
    }

    private fun subframe(x: IntArray) {
        var order = 0
        var residual = x
        var best = x.sumOf { abs(it.toLong()) }
        var current = x
        for (o in 1..minOf(4, x.size - 1)) {
            current = IntArray(current.size) { if (it < o) current[it] else current[it] - current[it - 1] }
            // current[i] for i >= o is the o-th difference.
            val cost = (o until current.size).sumOf { abs(current[it].toLong()) }
            if (cost < best) {
                best = cost
                order = o
                residual = current
            }
        }
        put(0, 1)
        put((8 + order).toLong(), 6)
        put(0, 1)
        for (i in 0 until order) put(x[i].toLong() and 0xFFFF, 16)
        val folded = LongArray(x.size - order) {
            val v = residual[order + it].toLong()
            if (v >= 0) v shl 1 else (-v shl 1) - 1
        }
        val mean = if (folded.isEmpty()) 0.0 else folded.average()
        val k = if (mean < 1) 0 else (ln(mean) / ln(2.0)).toInt().coerceIn(0, 14)
        put(0, 2)
        put(0, 4)
        put(k.toLong(), 4)
        for (v in folded) {
            var quotient = v shr k
            while (quotient >= 32) {
                put(0, 32)
                quotient -= 32
            }
            put(1, quotient.toInt() + 1)
            if (k > 0) put(v and ((1L shl k) - 1), k)
        }
    }
}
