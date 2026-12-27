package com.krish.subextractor

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.krish.subextractor.core.DECODER_SHIFT_US
import com.krish.subextractor.core.RgbImage
import com.krish.subextractor.core.leadInUs
import com.krish.subextractor.core.showFromUs
import java.io.FileInputStream

private const val FORMAT_P010 = 54 // ImageFormat.YCBCR_P010, a constant since API 29

/**
 * Decodes a video and hands over the subtitle band (fractions of the displayed height)
 * about every [stepMs]. Uses the phone's decoder, so formats are limited to what it plays.
 */
fun decodeBand(
    context: Context, uri: Uri, top: Float, bottom: Float, stepMs: Long,
    cancelled: () -> Boolean,
    onFrame: (timeMs: Long, frame: RgbImage, durationMs: Long) -> Unit,
): Long {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: error("No video track")
        extractor.selectTrack(track)
        // Frames hidden by the file's edit list would push every subtitle late.
        val leadIn = context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { leadInUs(it.channel) }
        } ?: 0L
        val firstSample = extractor.sampleTime
        val showFrom = showFromUs(firstSample, leadIn)
        val hidden = leadIn > 0 || firstSample < -100_000
        val format = extractor.getTrackFormat(track)
        val rotation = if (format.containsKey("rotation-degrees")) format.getInteger("rotation-degrees") else 0
        val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            format.getLong(MediaFormat.KEY_DURATION) / 1000
        } else 0L
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        codec = decoder
        decoder.configure(format, null, null, 0)
        decoder.start()

        val info = MediaCodec.BufferInfo()
        val converter = BandConverter()
        var inputDone = false
        var firstUs = Long.MIN_VALUE
        var nextMs = 0L
        var lastMs = 0L
        var idleSince = System.currentTimeMillis()
        while (!cancelled()) {
            if (!inputDone) {
                val i = decoder.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(i)!!, 0)
                    if (size < 0) {
                        decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        decoder.queueInputBuffer(i, 0, size, extractor.sampleTime + DECODER_SHIFT_US, 0)
                        extractor.advance()
                    }
                }
            }
            val o = decoder.dequeueOutputBuffer(info, 10_000)
            if (o < 0) {
                check(System.currentTimeMillis() - idleSince < 20_000) { "The video decoder stopped responding" }
                continue
            }
            val time = info.presentationTimeUs - DECODER_SHIFT_US
            if (info.size > 0 && (!hidden || time >= showFrom - 20_000)) {
                if (firstUs == Long.MIN_VALUE) firstUs = time
                lastMs = (time - firstUs) / 1000
                if (lastMs >= nextMs) {
                    val image = decoder.getOutputImage(o) ?: error("This decoder gives no readable frames")
                    val frame = image.use { converter.convert(it, rotation, top, bottom) }
                    onFrame(lastMs, frame, durationMs)
                    nextMs = (lastMs / stepMs + 1) * stepMs
                }
            }
            decoder.releaseOutputBuffer(o, false)
            idleSince = System.currentTimeMillis()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        return lastMs
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}

/** YUV to RGB for the band only, applying rotation and limiting the width to 1280. */
private class BandConverter {
    private val planes = Array(3) { ByteArray(0) }

    fun convert(image: Image, rotation: Int, top: Float, bottom: Float): RgbImage {
        val crop = image.cropRect
        val w = crop.width()
        val h = crop.height()
        val sideways = rotation == 90 || rotation == 270
        val shownW = if (sideways) h else w
        val shownH = if (sideways) w else h
        val y0 = (shownH * top).toInt().coerceIn(0, shownH - 2)
        val y1 = (shownH * bottom).toInt().coerceIn(y0 + 2, shownH)
        val scale = minOf(1f, 1280f / shownW)
        val out = RgbImage((shownW * scale).toInt(), maxOf(32, ((y1 - y0) * scale).toInt()))

        for (i in 0..2) {
            val buffer = image.planes[i].buffer
            buffer.rewind()
            if (planes[i].size < buffer.remaining()) planes[i] = ByteArray(buffer.remaining())
            buffer.get(planes[i], 0, buffer.remaining())
        }
        val yp = image.planes[0]
        val up = image.planes[1]
        val vp = image.planes[2]
        val high = if (image.format == FORMAT_P010) 1 else 0 // keep the top 8 of 10 bits

        for (oy in 0 until out.height) {
            val dy = (y0 + (oy * (y1 - y0).toLong() / out.height).toInt()).coerceAtMost(shownH - 1)
            for (ox in 0 until out.width) {
                val dx = (ox * shownW.toLong() / out.width).toInt()
                var sx = dx
                var sy = dy
                when (rotation) {
                    90 -> { sx = dy; sy = h - 1 - dx }
                    180 -> { sx = w - 1 - dx; sy = h - 1 - dy }
                    270 -> { sx = w - 1 - dy; sy = dx }
                }
                sx += crop.left
                sy += crop.top
                val l = (planes[0][sy * yp.rowStride + sx * yp.pixelStride + high].toInt() and 255) - 16
                val u = (planes[1][sy / 2 * up.rowStride + sx / 2 * up.pixelStride + high].toInt() and 255) - 128
                val v = (planes[2][sy / 2 * vp.rowStride + sx / 2 * vp.pixelStride + high].toInt() and 255) - 128
                val base = 298 * l + 128
                val r = ((base + 459 * v) shr 8).coerceIn(0, 255)
                val g = ((base - 55 * u - 136 * v) shr 8).coerceIn(0, 255)
                val b = ((base + 541 * u) shr 8).coerceIn(0, 255)
                out.pixels[oy * out.width + ox] = (r shl 16) or (g shl 8) or b
            }
        }
        return out
    }
}
