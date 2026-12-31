// SPDX-License-Identifier: GPL-2.0-or-later
// GIF writing, speed change, spectrum and DVD subtitle pictures.
package com.krish.subextractor.core

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin

/** An animated GIF with a fixed 6x7x6 colour cube and ordered dithering. */
class GifWriter(private val out: OutputStream, private val width: Int, private val height: Int, private val delayCs: Int) {
    private val dither = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

    init {
        out.write("GIF89a".toByteArray())
        word(width)
        word(height)
        out.write(byteArrayOf(0xF7.toByte(), 0, 0))
        for (i in 0 until 256) {
            if (i < 252) {
                out.write(i / 42 * 255 / 5)
                out.write(i / 6 % 7 * 255 / 6)
                out.write(i % 6 * 255 / 5)
            } else repeat(3) { out.write(0) }
        }
        // Loop for ever.
        out.write(byteArrayOf(0x21, 0xFF.toByte(), 11))
        out.write("NETSCAPE2.0".toByteArray())
        out.write(byteArrayOf(3, 1, 0, 0, 0))
    }

    private fun word(v: Int) {
        out.write(v and 255)
        out.write(v shr 8 and 255)
    }

    fun frame(pixels: IntArray) {
        out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 0))
        word(delayCs)
        out.write(byteArrayOf(0, 0, 0x2C, 0, 0, 0, 0))
        word(width)
        word(height)
        out.write(0)
        val indexed = ByteArray(width * height) {
            val p = pixels[it]
            val d = dither[(it / width % 4) * 4 + it % width % 4]
            fun level(v: Int, steps: Int) = minOf(steps, (v * steps * 16 + d * 255 + 127) / (255 * 16))
            (level(p shr 16 and 255, 5) * 42 + level(p shr 8 and 255, 6) * 6 + level(p and 255, 5)).toByte()
        }
        lzw(indexed)
    }

    private fun lzw(data: ByteArray) {
        out.write(8)
        val bytes = ByteArrayOutputStream()
        var bits = 0
        var count = 0
        var size = 9
        fun put(code: Int) {
            bits = bits or (code shl count)
            count += size
            while (count >= 8) {
                bytes.write(bits and 255)
                bits = bits ushr 8
                count -= 8
            }
        }
        val table = HashMap<Int, Int>()
        var next = 258
        put(256)
        var prefix = data[0].toInt() and 255
        for (i in 1 until data.size) {
            val c = data[i].toInt() and 255
            val key = prefix shl 8 or c
            val found = table[key]
            if (found != null) {
                prefix = found
                continue
            }
            put(prefix)
            if (next < 4096) {
                table[key] = next
                if (next == 1 shl size && size < 12) size++
                next++
            } else {
                put(256)
                table.clear()
                next = 258
                size = 9
            }
            prefix = c
        }
        put(prefix)
        put(257)
        if (count > 0) bytes.write(bits and 255)
        val packed = bytes.toByteArray()
        var at = 0
        while (at < packed.size) {
            val n = minOf(255, packed.size - at)
            out.write(n)
            out.write(packed, at, n)
            at += n
        }
        out.write(0)
    }

    fun finish() = out.write(0x3B)
}

/** Changes speed without changing pitch, by overlapping short windows where they fit best (WSOLA). */
class TimeStretch(private val channels: Int, rate: Int, private val speed: Double) {
    private val window = (rate / 25) * 2
    private val hop = window / 2
    private val search = rate / 100
    private var input = ShortArray(0)
    private var at = 0.0
    private var previous = -1
    private val tail = DoubleArray(hop * channels)
    private val fade = DoubleArray(window) { 0.5 - 0.5 * cos(2 * PI * it / window) }

    /** Feeds interleaved samples and returns whatever is ready. */
    fun process(pcm: ShortArray): ShortArray {
        input += pcm
        val frames = input.size / channels
        val out = ArrayList<ShortArray>()
        while (true) {
            val ideal = at.toInt()
            if (ideal + search + window >= frames || (previous >= 0 && previous + hop + window >= frames)) break
            var start = ideal
            if (previous >= 0) {
                // Look for the window that best continues what was just written: every 8th place first,
                // then the places around the best one. Much faster than trying them all.
                val wanted = previous + hop
                fun score(candidate: Int, step: Int): Long {
                    var sum = 0L
                    var i = 0
                    while (i < hop) {
                        sum += input[(candidate + i) * channels] * input[(wanted + i) * channels]
                        i += step
                    }
                    return sum
                }
                val low = maxOf(0, ideal - search)
                var rough = low
                var best = Long.MIN_VALUE
                for (candidate in low..ideal + search step 8) {
                    val s = score(candidate, 8)
                    if (s > best) {
                        best = s
                        rough = candidate
                    }
                }
                best = Long.MIN_VALUE
                for (candidate in maxOf(low, rough - 7)..minOf(ideal + search, rough + 7)) {
                    val s = score(candidate, 4)
                    if (s > best) {
                        best = s
                        start = candidate
                    }
                }
            }
            val block = ShortArray(hop * channels)
            for (i in 0 until hop) {
                for (c in 0 until channels) {
                    val first = input[(start + i) * channels + c] * (if (previous < 0) 1.0 else fade[i])
                    block[i * channels + c] = (tail[i * channels + c] + first).toInt().coerceIn(-32768, 32767).toShort()
                    tail[i * channels + c] = input[(start + hop + i) * channels + c] * fade[hop + i]
                }
            }
            out.add(block)
            previous = start
            at += hop * speed
        }
        // Drop what no later window can need.
        val drop = minOf(maxOf(0, at.toInt() - search), if (previous < 0) 0 else previous)
        if (drop > 0) {
            input = input.copyOfRange(drop * channels, input.size)
            at -= drop
            previous -= drop
        }
        val result = ShortArray(out.sumOf { it.size })
        var n = 0
        out.forEach { it.copyInto(result, n); n += it.size }
        return result
    }
}

/** Loudness in dB of each frequency band, for one window of a power-of-two size. */
fun spectrum(samples: FloatArray): FloatArray {
    val n = samples.size
    require(n and (n - 1) == 0)
    val re = DoubleArray(n) { samples[it] * (0.5 - 0.5 * cos(2 * PI * it / n)) }
    val im = DoubleArray(n)
    var j = 0
    for (i in 1 until n) {
        var bit = n shr 1
        while (j and bit != 0) {
            j = j xor bit
            bit = bit shr 1
        }
        j = j or bit
        if (i < j) re[i] = re[j].also { re[j] = re[i] }
    }
    var len = 2
    while (len <= n) {
        val angle = -2 * PI / len
        for (i in 0 until n step len) {
            for (k in 0 until len / 2) {
                val wr = cos(angle * k)
                val wi = sin(angle * k)
                val a = i + k
                val b = a + len / 2
                val xr = re[b] * wr - im[b] * wi
                val xi = re[b] * wi + im[b] * wr
                re[b] = re[a] - xr
                im[b] = im[a] - xi
                re[a] += xr
                im[a] += xi
            }
        }
        len = len shl 1
    }
    return FloatArray(n / 2) { (10 / ln(10.0) * ln((re[it] * re[it] + im[it] * im[it]) / n + 1e-12)).toFloat() }
}

/** The highest frequency that still carries sound, from the loudest level seen in each band. */
fun cutoffHz(peaks: FloatArray, rate: Int): Int {
    val top = peaks.max()
    val last = peaks.indices.lastOrNull { peaks[it] > top - 70 } ?: 0
    return (last + 1) * rate / 2 / peaks.size
}

// ---- DVD subtitles ----

private fun byteAt(d: ByteArray, i: Int) = d[i].toInt() and 255
private fun wordAt(d: ByteArray, i: Int) = byteAt(d, i) shl 8 or byteAt(d, i + 1)

/** Collects the subtitle packet that starts at [from] out of the MPEG program stream. */
private fun spuAt(sub: ByteArray, from: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    var at = from
    var wanted = -1
    var stream = -1
    while (at + 6 <= sub.size && (wanted < 0 || out.size() < wanted)) {
        if (byteAt(sub, at) != 0 || byteAt(sub, at + 1) != 0 || byteAt(sub, at + 2) != 1) {
            at++
            continue
        }
        val code = byteAt(sub, at + 3)
        if (code == 0xBA) {
            if (at + 14 > sub.size) break
            at += 14 + (byteAt(sub, at + 13) and 7)
            continue
        }
        val length = wordAt(sub, at + 4)
        val end = minOf(sub.size, at + 6 + length)
        if (code == 0xBD && at + 9 < end) {
            val data = at + 9 + byteAt(sub, at + 8)
            if (data < end) {
                val id = byteAt(sub, data)
                if (stream < 0) stream = id
                if (id == stream) {
                    out.write(sub, data + 1, end - data - 1)
                    if (wanted < 0 && out.size() >= 2) wanted = wordAt(out.toByteArray(), 0)
                }
            }
        }
        at = end
    }
    val bytes = out.toByteArray()
    return if (wanted in 4..bytes.size) bytes.copyOf(wanted) else null
}

private fun decodeSpu(spu: ByteArray, startMs: Long, palette: IntArray, nextMs: Long?): SupImage? {
    var control = wordAt(spu, 2)
    var left = 0
    var right = -1
    var top = 0
    var bottom = -1
    var even = -1
    var odd = -1
    val colour = IntArray(4)
    val alpha = IntArray(4)
    var stop = 0L
    var guard = 0
    while (control + 4 <= spu.size && guard++ < 32) {
        val time = wordAt(spu, control) * 1024L / 90
        val next = wordAt(spu, control + 2)
        var i = control + 4
        while (i < spu.size) {
            val command = byteAt(spu, i++)
            if (command == 0xFF) break
            when (command) {
                0x02 -> stop = time
                0x03, 0x04 -> {
                    val target = if (command == 0x03) colour else alpha
                    target[3] = byteAt(spu, i) shr 4
                    target[2] = byteAt(spu, i) and 15
                    target[1] = byteAt(spu, i + 1) shr 4
                    target[0] = byteAt(spu, i + 1) and 15
                    i += 2
                }
                0x05 -> {
                    left = byteAt(spu, i) shl 4 or (byteAt(spu, i + 1) shr 4)
                    right = (byteAt(spu, i + 1) and 15) shl 8 or byteAt(spu, i + 2)
                    top = byteAt(spu, i + 3) shl 4 or (byteAt(spu, i + 4) shr 4)
                    bottom = (byteAt(spu, i + 4) and 15) shl 8 or byteAt(spu, i + 5)
                    i += 6
                }
                0x06 -> {
                    even = wordAt(spu, i)
                    odd = wordAt(spu, i + 2)
                    i += 4
                }
                0x07 -> i += wordAt(spu, i)
            }
        }
        if (next <= control) break
        control = next
    }
    val width = right - left + 1
    val height = bottom - top + 1
    if (even < 0 || width !in 1..1920 || height !in 1..1080) return null
    val gray = ByteArray(width * height)
    val offsets = intArrayOf(even * 2, odd * 2)
    for (field in 0..1) {
        var nibble = offsets[field]
        fun read(): Int {
            val at = nibble / 2
            val v = if (at < spu.size) byteAt(spu, at) else 0
            return (if (nibble++ % 2 == 0) v shr 4 else v) and 15
        }
        for (y in field until height step 2) {
            var x = 0
            while (x < width) {
                var v = read()
                if (v < 0x4) {
                    v = v shl 4 or read()
                    if (v < 0x10) {
                        v = v shl 4 or read()
                        if (v < 0x40) v = v shl 4 or read()
                    }
                }
                val index = v and 3
                val run = if (v shr 2 == 0) width - x else minOf(v shr 2, width - x)
                if (alpha[index] > 0) {
                    val rgb = palette.getOrElse(colour[index]) { 0 }
                    val luma = ((rgb shr 16 and 255) * 77 + (rgb shr 8 and 255) * 150 + (rgb and 255) * 29) shr 8
                    for (k in x until x + run) gray[y * width + k] = luma.toByte()
                }
                x += run
            }
            if (nibble % 2 == 1) nibble++
        }
    }
    val end = if (stop > 0) startMs + stop else nextMs ?: (startMs + 3000)
    return SupImage(startMs, end, width, height, gray)
}

/** The pictures of a VobSub pair: the .idx text and the .sub data. */
fun parseVobSub(idx: String, sub: ByteArray): List<SupImage> {
    val palette = Regex("""(?m)^palette:\s*(.+)$""").find(idx)?.groupValues?.get(1)
        ?.split(',')?.map { it.trim().toIntOrNull(16) ?: 0 }?.toIntArray() ?: IntArray(16) { it * 0x111111 }
    val entries = Regex("""(?m)^timestamp:\s*(\d+):(\d+):(\d+):(\d+),\s*filepos:\s*([0-9a-fA-F]+)""").findAll(idx).map {
        val (h, m, s, ms, pos) = it.destructured
        (((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + ms.toLong()) to pos.toLong(16).toInt()
    }.toList()
    return entries.mapIndexedNotNull { i, (time, position) ->
        if (position !in sub.indices) return@mapIndexedNotNull null
        runCatching { spuAt(sub, position)?.let { decodeSpu(it, time, palette, entries.getOrNull(i + 1)?.first) } }.getOrNull()
    }
}
