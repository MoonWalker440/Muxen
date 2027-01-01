// SPDX-License-Identifier: GPL-2.0-or-later
// Speech noise removal around the DeepFilterNet3 networks (H. Schröter, MIT / Apache-2.0).
// The signal processing follows libDF, by way of nextgenUp (Ripon Chandra Malo, MIT).
package com.krish.subextractor.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

const val NOISE_RATE = 48000
private const val SIZE = 960
private const val HOP = 480
private const val BANDS = 32
private const val BINS = SIZE / 2 + 1
private const val DEEP = 96
private const val ORDER = 5
private const val AHEAD = 2

/** What the three networks say about every frame. */
class NoiseAnswer(
    /** frames × 32 band gains. */
    val mask: FloatArray,
    /** frames × 96 bins × 5 taps × (real, imaginary). */
    val taps: FloatArray,
    /** Speech-to-noise estimate of each frame in dB. */
    val snr: FloatArray,
)

/** The networks. [bands] is frames × 32, [low] is all real parts then all imaginary parts, each frames × 96. */
fun interface NoiseNet {
    fun run(bands: FloatArray, low: FloatArray, frames: Int): NoiseAnswer
}

/** A transform of any length: halved while even, done directly once odd (960 = 64 × 15). */
class Fft(val size: Int) {
    private val cosines = DoubleArray(size) { cos(2 * PI * it / size) }
    private val sines = DoubleArray(size) { sin(2 * PI * it / size) }

    fun run(re: DoubleArray, im: DoubleArray, inverse: Boolean): Pair<DoubleArray, DoubleArray> {
        val outRe = DoubleArray(size)
        val outIm = DoubleArray(size)
        step(re, im, 0, 1, size, outRe, outIm, 0, if (inverse) 1.0 else -1.0)
        return outRe to outIm
    }

    private fun step(
        re: DoubleArray, im: DoubleArray, from: Int, stride: Int, n: Int,
        outRe: DoubleArray, outIm: DoubleArray, at: Int, sign: Double,
    ) {
        val turn = size / n
        if (n % 2 != 0) {
            for (k in 0 until n) {
                var a = 0.0
                var b = 0.0
                for (j in 0 until n) {
                    val w = (j * k % n) * turn
                    val x = re[from + j * stride]
                    val y = im[from + j * stride]
                    a += x * cosines[w] - y * sign * sines[w]
                    b += y * cosines[w] + x * sign * sines[w]
                }
                outRe[at + k] = a
                outIm[at + k] = b
            }
            return
        }
        val half = n / 2
        step(re, im, from, stride * 2, half, outRe, outIm, at, sign)
        step(re, im, from + stride, stride * 2, half, outRe, outIm, at + half, sign)
        for (k in 0 until half) {
            val c = cosines[k * turn]
            val s = sign * sines[k * turn]
            val x = outRe[at + half + k]
            val y = outIm[at + half + k]
            val a = x * c - y * s
            val b = y * c + x * s
            outRe[at + half + k] = outRe[at + k] - a
            outIm[at + half + k] = outIm[at + k] - b
            outRe[at + k] += a
            outIm[at + k] += b
        }
    }
}

/** Transform bins in each of the 32 hearing bands. */
fun noiseBands(): IntArray {
    fun erb(f: Double) = 9.265 * ln(1 + f / (24.7 * 9.265))
    fun hertz(e: Double) = 24.7 * 9.265 * (exp(e / 9.265) - 1)
    val step = erb(NOISE_RATE / 2.0) / BANDS
    val widths = IntArray(BANDS)
    var previous = 0
    var over = 0
    for (i in 1..BANDS) {
        val edge = (hertz(i * step) / (NOISE_RATE.toDouble() / SIZE)).roundToInt()
        var n = edge - previous - over
        if (n < 2) {
            over = 2 - n
            n = 2
        } else over = 0
        widths[i - 1] = n
        previous = edge
    }
    widths[BANDS - 1] += 1
    val extra = widths.sum() - BINS
    if (extra > 0) widths[BANDS - 1] -= extra
    return widths
}

/** Cleans one stretch of mono 48 kHz sound in -1..1. The result is as long as the input. */
fun denoiseChunk(sound: FloatArray, net: NoiseNet): FloatArray {
    val length = sound.size
    val padded = FloatArray(HOP + length + SIZE + AHEAD * HOP)
    sound.copyInto(padded, HOP)
    val frames = (padded.size - SIZE) / HOP + 1
    val window = DoubleArray(SIZE) {
        val s = sin(0.5 * PI * (it + 0.5) / HOP)
        sin(0.5 * PI * s * s)
    }
    val scale = 1.0 / (SIZE.toDouble() * SIZE / (2 * HOP))
    val fft = Fft(SIZE)
    val re = Array(frames) { DoubleArray(BINS) }
    val im = Array(frames) { DoubleArray(BINS) }
    val inRe = DoubleArray(SIZE)
    val inIm = DoubleArray(SIZE)
    for (t in 0 until frames) {
        for (i in 0 until SIZE) inRe[i] = padded[t * HOP + i] * window[i]
        val (a, b) = fft.run(inRe, inIm, false)
        for (k in 0 until BINS) {
            re[t][k] = a[k] * scale
            im[t][k] = b[k] * scale
        }
    }

    val widths = noiseBands()
    val bands = FloatArray(frames * BANDS)
    val low = FloatArray(2 * frames * DEEP)
    val mean = DoubleArray(BANDS) { -60.0 - 30.0 * it / (BANDS - 1) }
    val norm = DoubleArray(DEEP) { 1e-3 + (1e-4 - 1e-3) * it / (DEEP - 1) }
    for (t in 0 until frames) {
        var bin = 0
        for (band in 0 until BANDS) {
            var power = 0.0
            repeat(widths[band]) {
                power += re[t][bin] * re[t][bin] + im[t][bin] * im[t][bin]
                bin++
            }
            val db = 10 * log10(power / widths[band] + 1e-10)
            mean[band] = 0.99 * mean[band] + 0.01 * db
            bands[t * BANDS + band] = ((db - mean[band]) / 40.0).toFloat()
        }
        for (k in 0 until DEEP) {
            norm[k] = 0.99 * norm[k] + 0.01 * sqrt(re[t][k] * re[t][k] + im[t][k] * im[t][k])
            val by = sqrt(norm[k])
            low[t * DEEP + k] = (re[t][k] / by).toFloat()
            low[frames * DEEP + t * DEEP + k] = (im[t][k] / by).toFloat()
        }
    }
    val answer = net.run(bands, low, frames)

    val result = DoubleArray(padded.size)
    val outRe = DoubleArray(BINS)
    val outIm = DoubleArray(BINS)
    for (t in 0 until frames) {
        // The networks answer two frames ahead of the frame the answer is for.
        val k2 = minOf(t + AHEAD, frames - 1)
        val snr = answer.snr[k2]
        var bin = 0
        for (band in 0 until BANDS) {
            val gain = answer.mask[k2 * BANDS + band]
            repeat(widths[band]) {
                outRe[bin] = re[t][bin] * gain
                outIm[bin] = im[t][bin] * gain
                bin++
            }
        }
        if (snr <= 20f) {
            for (k in 0 until DEEP) {
                var a = 0.0
                var b = 0.0
                for (tap in 0 until ORDER) {
                    val other = t - AHEAD + tap
                    if (other < 0 || other >= frames) continue
                    val at = ((k2 * DEEP + k) * ORDER + tap) * 2
                    val cr = answer.taps[at]
                    val ci = answer.taps[at + 1]
                    a += cr * re[other][k] - ci * im[other][k]
                    b += cr * im[other][k] + ci * re[other][k]
                }
                outRe[k] = a
                outIm[k] = b
            }
        }
        if (snr > 30f) {
            re[t].copyInto(outRe)
            im[t].copyInto(outIm)
        } else if (snr < -10f) {
            outRe.fill(0.0)
            outIm.fill(0.0)
        }
        for (i in 0 until BINS) {
            inRe[i] = outRe[i]
            inIm[i] = outIm[i]
        }
        for (i in BINS until SIZE) {
            inRe[i] = outRe[SIZE - i]
            inIm[i] = -outIm[SIZE - i]
        }
        inIm[0] = 0.0
        inIm[HOP] = 0.0
        val (a, _) = fft.run(inRe, inIm, true)
        inIm.fill(0.0)
        for (i in 0 until SIZE) result[t * HOP + i] += a[i] * window[i]
    }
    return FloatArray(length) { result[HOP + it].toFloat() }
}

/**
 * Cleans interleaved 48 kHz sound as it streams past, a stretch at a time with the joins faded.
 * Every sample that goes in comes out, so the timing is unchanged.
 */
class NoiseFilter(
    private val channels: Int, private val net: NoiseNet,
    private val chunk: Int = 20 * NOISE_RATE, private val overlap: Int = NOISE_RATE,
) {
    private var held = ShortArray(chunk * channels)
    private var size = 0
    private var fade: Array<FloatArray>? = null

    fun feed(pcm: ShortArray): ShortArray {
        var out = ShortArray(0)
        var at = 0
        while (at < pcm.size) {
            val n = minOf(pcm.size - at, held.size - size)
            pcm.copyInto(held, size, at, at + n)
            size += n
            at += n
            if (size == held.size) out += clean(false)
        }
        return out
    }

    fun end(): ShortArray = if (size > 0) clean(true) else ShortArray(0)

    private fun clean(last: Boolean): ShortArray {
        val frames = size / channels
        val done = Array(channels) { c -> denoiseChunk(FloatArray(frames) { held[it * channels + c] / 32768f }, net) }
        fade?.let { tail ->
            for (c in 0 until channels) {
                val n = minOf(tail[c].size, frames)
                for (i in 0 until n) {
                    val t = (i + 1f) / (n + 1)
                    done[c][i] = tail[c][i] * (1 - t) + done[c][i] * t
                }
            }
        }
        val keep = if (last) frames else frames - overlap
        val out = ShortArray(keep * channels)
        for (c in 0 until channels) {
            for (i in 0 until keep) out[i * channels + c] = (done[c][i] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort()
        }
        if (last) {
            size = 0
            fade = null
        } else {
            fade = Array(channels) { done[it].copyOfRange(keep, frames) }
            held.copyInto(held, 0, keep * channels, size)
            size -= keep * channels
        }
        return out
    }
}
