// SPDX-License-Identifier: GPL-2.0-or-later
// Sound and picture work done with the phone's own decoders and encoders.
package com.krish.subextractor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.krish.subextractor.core.Cue
import com.krish.subextractor.core.DECODER_SHIFT_US
import com.krish.subextractor.core.leadInUs
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.core.showFromUs
import java.io.File
import java.io.FileInputStream
import java.nio.ByteOrder

internal fun MediaExtractor.firstTrack(prefix: String): Int? =
    (0 until trackCount).firstOrNull { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(prefix) == true }

private fun phoneDecodes(file: File): Boolean {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(file.absolutePath)
        val format = extractor.getTrackFormat(extractor.firstTrack("audio/") ?: return false)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            decoder.configure(format, null, null, 0)
            true
        } finally {
            decoder.release()
        }
    } catch (e: Exception) {
        false
    } finally {
        extractor.release()
    }
}

/** For DTS, AC-3, TrueHD and the like: a lossless copy made by FFmpeg that every phone can read. */
private fun softwareSound(file: File): File? {
    if (phoneDecodes(file)) return null
    val copy = File.createTempFile("sound", ".flac")
    val failed = ToolEngine.export(file.absolutePath, listOf("-map", "0:a:0", "-c:a", "flac", "-sample_fmt", "s16"), copy.absolutePath)
    if (failed == null) return copy
    copy.delete()
    return null
}

/** Decodes the first audio track. [onPcm] gets 16-bit samples, interleaved; return false to stop. */
internal fun decodeAudio(
    file: File, cancelled: () -> Boolean, startMs: Long = 0, onPcm: (pcm: ShortArray, channels: Int, rate: Int, part: Float) -> Boolean,
) {
    val helper = softwareSound(file)
    try {
        decodeDirect(helper ?: file, cancelled, startMs, onPcm)
    } finally {
        helper?.delete()
    }
}

private fun decodeDirect(
    file: File, cancelled: () -> Boolean, startMs: Long, onPcm: (pcm: ShortArray, channels: Int, rate: Int, part: Float) -> Boolean,
) {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(file.absolutePath)
        val track = extractor.firstTrack("audio/") ?: error("${file.name} has no audio this phone can read")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val decoder = try {
            MediaCodec.createDecoderByType(mime).also { it.configure(format, null, null, 0) }
        } catch (e: Exception) {
            error("This phone cannot decode ${mime.substringAfter('/')} audio")
        }
        codec = decoder
        if (startMs > 0) extractor.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var float = false
        var inputDone = false
        var idleSince = System.currentTimeMillis()
        while (!cancelled()) {
            // Every free input buffer is filled without waiting, which keeps the decoder busy.
            while (!inputDone) {
                val i = decoder.dequeueInputBuffer(0)
                if (i < 0) break
                val size = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                if (size < 0) {
                    decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    decoder.queueInputBuffer(i, 0, size, extractor.sampleTime.coerceAtLeast(0), 0)
                    extractor.advance()
                }
            }
            val o = decoder.dequeueOutputBuffer(info, 5_000)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val out = decoder.outputFormat
                channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                float = out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                continue
            }
            if (o < 0) {
                check(System.currentTimeMillis() - idleSince < 20_000) { "The audio decoder stopped responding" }
                continue
            }
            idleSince = System.currentTimeMillis()
            var more = true
            if (info.size > 0) {
                val buffer = decoder.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val pcm = if (float) {
                    val values = buffer.asFloatBuffer()
                    ShortArray(values.remaining()) { (values.get(it).coerceIn(-1f, 1f) * 32767).toInt().toShort() }
                } else {
                    val values = buffer.asShortBuffer()
                    ShortArray(values.remaining()).also { values.get(it) }
                }
                val part = if (duration > 0) (info.presentationTimeUs.toFloat() / duration).coerceIn(0f, 1f) else 0f
                more = onPcm(pcm, channels, rate, part)
            }
            decoder.releaseOutputBuffer(o, false)
            if (!more || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}

private fun lengthMs(file: File): Long {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(file.absolutePath)
        val track = extractor.firstTrack("audio/")
        val format = track?.let { extractor.getTrackFormat(it) }
        if (format != null && format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
    } catch (e: Exception) {
        0L
    } finally {
        extractor.release()
    }
}

/** One loudness value for every 10 ms of [minutes] of sound, starting at [startMs]. */
fun loudness(file: File, cancelled: () -> Boolean, progress: (Float) -> Unit, minutes: Int = 10, startMs: Long = 0): FloatArray {
    val out = FloatArray(minutes * 6000)
    var filled = 0
    var sum = 0.0
    var count = 0
    var shown = 0L
    // Progress is measured against what will really be read, not the largest amount allowed.
    val length = lengthMs(file) - startMs
    val expected = if (length > 0) minOf(out.size.toLong(), length / 10).coerceAtLeast(1) else out.size.toLong()
    decodeAudio(file, cancelled, startMs) { pcm, channels, rate, _ ->
        val window = rate / 100
        var i = 0
        while (i + channels <= pcm.size && filled < out.size) {
            val value = pcm[i] / 32768.0
            sum += value * value
            if (++count == window) {
                out[filled++] = kotlin.math.sqrt(sum / count).toFloat()
                sum = 0.0
                count = 0
            }
            i += channels
        }
        if (System.currentTimeMillis() - shown > 500) {
            shown = System.currentTimeMillis()
            progress((filled.toFloat() / expected).coerceAtMost(1f))
        }
        filled < out.size
    }
    return out.copyOf(filled)
}

/** Two channels at [target] samples a second, keeping the position between blocks. */
private class Resampler(private val target: Int) {
    private var at = 0.0

    fun run(pcm: ShortArray, channels: Int, rate: Int): ShortArray {
        val frames = pcm.size / channels
        fun sample(frame: Int, side: Int): Int {
            val base = frame * channels
            if (channels == 1) return pcm[base].toInt()
            // 5.1 and 7.1: the voice channel goes to both sides.
            if (channels >= 6) {
                return ((pcm[base + side] + 0.7f * pcm[base + 2] + 0.7f * pcm[base + 4 + side]) / 2.4f).toInt()
            }
            return pcm[base + side].toInt()
        }
        val step = rate.toDouble() / target
        val out = ShortArray((((frames - at) / step).toInt() + 2).coerceAtLeast(0) * 2)
        var n = 0
        while (at < frames) {
            val first = at.toInt()
            val next = minOf(first + 1, frames - 1)
            val t = at - first
            for (side in 0..1) out[n++] = (sample(first, side) * (1 - t) + sample(next, side) * t).toInt().toShort()
            at += step
        }
        at -= frames
        return out.copyOf(n)
    }
}

/** Writes the first audio track as stereo AAC (.m4a) or Opus (.ogg). */
fun transcodeAudio(source: File, output: File, opus: Boolean, bitrate: Int, cancelled: () -> Boolean, progress: (Float) -> Unit) {
    if (opus && Build.VERSION.SDK_INT < 29) error("Opus needs Android 10 or later")
    val mime = if (opus) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC
    var encoder: MediaCodec? = null
    var muxer: MediaMuxer? = null
    var track = -1
    var rate = 48000
    var frames = 0L
    var resampler: Resampler? = null
    val info = MediaCodec.BufferInfo()
    var shown = 0L

    fun drain(toEnd: Boolean) {
        val codec = encoder!!
        var idle = System.currentTimeMillis()
        while (true) {
            val o = codec.dequeueOutputBuffer(info, if (toEnd) 10_000L else 0L)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer!!.addTrack(codec.outputFormat)
                muxer!!.start()
            } else if (o >= 0) {
                idle = System.currentTimeMillis()
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    muxer!!.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (!toEnd) {
                return
            } else {
                check(System.currentTimeMillis() - idle < 30_000) { "The audio encoder did not finish" }
            }
        }
    }

    fun feed(pcm: ShortArray, end: Boolean) {
        val codec = encoder!!
        var at = 0
        var waited = System.currentTimeMillis()
        while (at < pcm.size || end) {
            val i = codec.dequeueInputBuffer(5_000)
            if (i >= 0) {
                waited = System.currentTimeMillis()
                val buffer = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                buffer.clear()
                val n = minOf(buffer.remaining() / 2, pcm.size - at) and 1.inv()
                buffer.asShortBuffer().put(pcm, at, n)
                val last = end && at + n >= pcm.size
                codec.queueInputBuffer(i, 0, n * 2, frames * 1_000_000 / rate, if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                at += n
                frames += n / 2
                if (last) return
            } else {
                check(System.currentTimeMillis() - waited < 20_000) { "The audio encoder stopped responding" }
            }
            drain(false)
        }
    }

    try {
        decodeAudio(source, cancelled) { pcm, channels, inputRate, part ->
            if (encoder == null) {
                rate = if (!opus && inputRate in listOf(32000, 44100, 48000)) inputRate else 48000
                val format = MediaFormat.createAudioFormat(mime, rate, 2).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                    if (!opus) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                }
                encoder = MediaCodec.createEncoderByType(mime).also {
                    it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    it.start()
                }
                muxer = MediaMuxer(
                    output.absolutePath,
                    if (opus) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                )
                resampler = Resampler(rate)
            }
            feed(resampler!!.run(pcm, channels, inputRate), false)
            drain(false)
            if (System.currentTimeMillis() - shown > 500) {
                shown = System.currentTimeMillis()
                progress(part)
            }
            true
        }
        if (cancelled()) return
        check(encoder != null) { "No audio could be read" }
        feed(ShortArray(0), true)
        drain(true)
        muxer!!.stop()
    } finally {
        runCatching { encoder?.stop() }
        encoder?.release()
        runCatching { muxer?.release() }
    }
}

/** Draws subtitle text onto the picture itself. */
private class TextBurner(private val width: Int, private val height: Int, cues: List<Cue>, scale: Float) {
    private val cues = cues.sortedBy { it.startMs }
    private val size = height * scale
    private var drawn: Cue? = null
    private var top = 0
    private var rows = 0
    private var luma = ByteArray(0)
    private var alpha = ByteArray(0)

    private fun render(cue: Cue) {
        fun layout(paint: TextPaint) = StaticLayout.Builder.obtain(cue.text, 0, cue.text.length, paint, width * 9 / 10)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size }
        val fill = layout(TextPaint(paint).apply { color = Color.WHITE })
        val edge = layout(TextPaint(paint).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = size / 8
        })
        rows = (fill.height + size / 4).toInt().coerceAtMost(height)
        top = (height - rows - height / 25).coerceAtLeast(0)
        val bitmap = Bitmap.createBitmap(width, rows, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.translate(width / 20f, size / 8)
        edge.draw(canvas)
        fill.draw(canvas)
        val pixels = IntArray(width * rows)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, rows)
        bitmap.recycle()
        luma = ByteArray(pixels.size) { (16 + Color.red(pixels[it]) * 219 / 255).toByte() }
        alpha = ByteArray(pixels.size) { Color.alpha(pixels[it]).toByte() }
    }

    fun draw(picture: Picture) {
        val ms = picture.timeUs / 1000
        val cue = cues.lastOrNull { it.startMs <= ms && ms < it.endMs } ?: return
        if (cue !== drawn) {
            render(cue)
            drawn = cue
        }
        val y = picture.planes[0].data
        val u = picture.planes[1].data
        val v = picture.planes[2].data
        for (row in 0 until rows) {
            for (x in 0 until width) {
                val from = row * width + x
                val a = alpha[from].toInt() and 255
                if (a == 0) continue
                val line = top + row
                val to = line * width + x
                y[to] = (((luma[from].toInt() and 255) * a + (y[to].toInt() and 255) * (255 - a)) / 255).toByte()
                if (x and 1 == 0 && line and 1 == 0) {
                    // Text is colourless.
                    val c = line / 2 * (width / 2) + x / 2
                    u[c] = ((128 * a + (u[c].toInt() and 255) * (255 - a)) / 255).toByte()
                    v[c] = ((128 * a + (v[c].toInt() and 255) * (255 - a)) / 255).toByte()
                }
            }
        }
    }
}

/**
 * Encodes the picture again as H.264 into a video-only MP4, optionally smaller and with [cues] drawn on it.
 * Returns the time of the first frame in microseconds and whether a hidden lead-in was cut.
 */
fun transcodeVideo(
    source: File, output: File, bitrate: Int?, maxHeight: Int, cues: List<Cue>, textScale: Float,
    cancelled: () -> Boolean, progress: (Float) -> Unit,
): Pair<Long, Boolean> {
    var failure: EncoderFailure? = null
    for (encoder in encoders()) {
        output.delete()
        try {
            return encodeOnce(encoder, source, output, bitrate, maxHeight, cues, textScale, cancelled, progress)
        } catch (e: EncoderFailure) {
            failure = e
        }
    }
    throw failure ?: IllegalStateException("No video encoder")
}

private fun encodeOnce(
    encoder: String?, source: File, output: File, bitrate: Int?, maxHeight: Int, cues: List<Cue>, textScale: Float,
    cancelled: () -> Boolean, progress: (Float) -> Unit,
): Pair<Long, Boolean> {
    val leadIn = FileInputStream(source).use { leadInUs(it.channel) }
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    var writer: Writer? = null
    try {
        extractor.setDataSource(source.absolutePath)
        val track = extractor.firstTrack("video/") ?: error("No video track")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        fun number(key: String, fallback: Int) = if (format.containsKey(key)) format.getInteger(key) else fallback
        check(number("rotation-degrees", 0) == 0) { "Rotated (portrait phone) videos are not supported yet" }
        val transfer = number(MediaFormat.KEY_COLOR_TRANSFER, 0)
        check(transfer != MediaFormat.COLOR_TRANSFER_ST2084 && transfer != MediaFormat.COLOR_TRANSFER_HLG) {
            "HDR videos are not supported yet"
        }
        val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val rate = number(MediaFormat.KEY_FRAME_RATE, 30).coerceIn(1, 120)
        val target = bitrate ?: if (duration > 0) {
            (source.length() * 8 * 1_000_000 / duration * 12 / 10).coerceIn(2_000_000, 24_000_000).toInt()
        } else 8_000_000
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder = dec
        dec.configure(format, null, null, 0)
        dec.start()

        val info = MediaCodec.BufferInfo()
        var picture: Picture? = null
        var burner: TextBurner? = null
        var startUs = Long.MIN_VALUE
        var inputDone = false
        var shown = 0L
        var idleSince = System.currentTimeMillis()
        val showFrom = showFromUs(extractor.sampleTime, leadIn)
        val hidden = leadIn > 0 || extractor.sampleTime < -100_000
        while (!cancelled()) {
            if (!inputDone) {
                val i = dec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val size = extractor.readSampleData(dec.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        dec.queueInputBuffer(i, 0, size, extractor.sampleTime + DECODER_SHIFT_US, 0)
                        extractor.advance()
                    }
                }
            }
            val o = dec.dequeueOutputBuffer(info, 10_000)
            if (o < 0) {
                check(System.currentTimeMillis() - idleSince < 20_000) { "The video decoder stopped responding" }
                continue
            }
            val time = info.presentationTimeUs - DECODER_SHIFT_US
            if (info.size > 0 && (!hidden || time >= showFrom - 20_000)) {
                val image = dec.getOutputImage(o) ?: error("This decoder gives no readable frames")
                val frame = image.use {
                    check(it.format != 54) { "10-bit videos are not supported yet" }
                    val width = it.cropRect.width() and 1.inv()
                    val height = it.cropRect.height() and 1.inv()
                    val current = picture ?: Picture(width, height).also { new ->
                        picture = new
                        val outHeight = minOf(height, maxHeight) and 1.inv()
                        val outWidth = (width.toLong() * outHeight / height).toInt() and 1.inv()
                        if (!format.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                            format.setInteger(
                                MediaFormat.KEY_COLOR_STANDARD,
                                if (height >= 720) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_NTSC,
                            )
                        }
                        writer = Writer(encoder, output, outWidth, outHeight, rate, target, format)
                        if (cues.isNotEmpty()) burner = TextBurner(width, height, cues, textScale)
                    }
                    copyOut(it, current)
                    current
                }
                if (startUs == Long.MIN_VALUE) startUs = time
                frame.timeUs = if (hidden) maxOf(0L, time - startUs) else time
                burner?.draw(frame)
                writer!!.write(frame)
                if (System.currentTimeMillis() - shown > 1000) {
                    shown = System.currentTimeMillis()
                    if (duration > 0) progress((frame.timeUs.toFloat() / duration).coerceIn(0f, 1f))
                }
            }
            dec.releaseOutputBuffer(o, false)
            idleSince = System.currentTimeMillis()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (!cancelled()) {
            check(writer != null) { "No frames could be read" }
            writer!!.finish()
        }
        return maxOf(0L, startUs) to hidden
    } finally {
        runCatching { decoder?.stop() }
        decoder?.release()
        writer?.release()
        extractor.release()
    }
}
