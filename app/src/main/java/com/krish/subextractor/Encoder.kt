// SPDX-License-Identifier: GPL-2.0-or-later
// Re-encodes the picture on the graphics chip: codec, quality, crop, resize, clean-up and logo.
package com.krish.subextractor

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.krish.subextractor.core.DECODER_SHIFT_US
import com.krish.subextractor.core.FrameClock
import com.krish.subextractor.core.leadInUs
import com.krish.subextractor.core.showFromUs
import com.krish.subextractor.core.upscaleSize
import com.krish.subextractor.core.maxQuantizer
import com.krish.subextractor.core.videoBitrate
import com.krish.subextractor.core.Zone
import com.krish.subextractor.core.zonePercent
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

class EncodeSettings(
    /** A MediaFormat video type. */
    val mime: String,
    /** 1 to 100, picks the bit rate when [bitrate] is 0. */
    val quality: Int,
    val bitrate: Int,
    val maxHeight: Int,
    /** Pixels removed: left, top, right, bottom. */
    val crop: IntArray,
    val deinterlace: Boolean,
    /** 0 off, 1 light, 2 strong. */
    val denoise: Int,
    val logo: Bitmap?,
    /** 0 top left, 1 top right, 2 bottom left, 3 bottom right. */
    val logoCorner: Int,
    val logoOpacity: Float,
    /** Only this stretch of the source is encoded. */
    val fromUs: Long = 0,
    val toUs: Long = Long.MAX_VALUE,
    val mirror: Boolean = false,
    val flip: Boolean = false,
    /** A logo to paint over: left, top, width, height in pixels. */
    val delogo: IntArray? = null,
    /** Frames per second as a fraction, or null to keep the source's. */
    val fps: Pair<Int, Int>? = null,
    /** A smaller picture is enlarged to [maxHeight] (as a 16:9 box). */
    val upscale: Boolean = false,
    /** 0 to 1, or null to sharpen only an enlarged picture. */
    val sharpen: Float? = 0f,
    /** Stretches that get more or less than the usual bit rate. */
    val zones: List<Zone> = emptyList(),
)

private const val VERTEX = """
attribute vec2 position;
attribute vec2 coordinate;
uniform mat4 transform;
varying vec2 at;
varying vec2 place;
void main() {
    place = coordinate;
    gl_Position = vec4(position, 0.0, 1.0);
    at = (transform * vec4(coordinate, 0.0, 1.0)).xy;
}
"""

private const val PICTURE = """
#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 at;
uniform samplerExternalOES picture;
uniform vec2 right;
uniform vec2 up;
uniform float blend;
uniform float denoise;
varying vec2 place;
uniform vec4 box;
uniform vec2 across;
uniform vec2 along;
uniform vec2 size;
uniform float cubic;
uniform float sharpen;

// Catmull-Rom over 4x4 source pixels, folded into 9 fetches by using the linear filter.
vec3 enlarged() {
    vec2 spot = place * size;
    vec2 base = floor(spot - 0.5) + 0.5;
    vec2 f = spot - base;
    vec2 w0 = f * (-0.5 + f * (1.0 - 0.5 * f));
    vec2 w1 = 1.0 + f * f * (-2.5 + 1.5 * f);
    vec2 w2 = f * (0.5 + f * (2.0 - 1.5 * f));
    vec2 w3 = f * f * (-0.5 + 0.5 * f);
    vec2 w12 = w1 + w2;
    // Offsets in source pixels from the point being drawn.
    vec2 near = base - 1.0 - spot;
    vec2 mid = base + w2 / w12 - spot;
    vec2 far = base + 2.0 - spot;
    vec3 sum = vec3(0.0);
    sum += texture2D(picture, at + near.x * right + near.y * up).rgb * w0.x * w0.y;
    sum += texture2D(picture, at + mid.x * right + near.y * up).rgb * w12.x * w0.y;
    sum += texture2D(picture, at + far.x * right + near.y * up).rgb * w3.x * w0.y;
    sum += texture2D(picture, at + near.x * right + mid.y * up).rgb * w0.x * w12.y;
    sum += texture2D(picture, at + mid.x * right + mid.y * up).rgb * w12.x * w12.y;
    sum += texture2D(picture, at + far.x * right + mid.y * up).rgb * w3.x * w12.y;
    sum += texture2D(picture, at + near.x * right + far.y * up).rgb * w0.x * w3.y;
    sum += texture2D(picture, at + mid.x * right + far.y * up).rgb * w12.x * w3.y;
    sum += texture2D(picture, at + far.x * right + far.y * up).rgb * w3.x * w3.y;
    return clamp(sum, 0.0, 1.0);
}

void main() {
    vec3 c = cubic > 0.5 ? enlarged() : texture2D(picture, at).rgb;
    if (place.x > box.x && place.x < box.z && place.y > box.y && place.y < box.w) {
        // Blend the pixels just outside the four edges, nearest counting most.
        vec4 far = vec4(place.x - box.x, box.z - place.x, place.y - box.y, box.w - place.y) + 0.001;
        vec4 weight = 1.0 / far;
        c = (weight.x * texture2D(picture, at - across * far.x).rgb
            + weight.y * texture2D(picture, at + across * far.y).rgb
            + weight.z * texture2D(picture, at - along * far.z).rgb
            + weight.w * texture2D(picture, at + along * far.w).rgb) / (weight.x + weight.y + weight.z + weight.w);
    }
    if (blend > 0.5) {
        c = 0.5 * c + 0.25 * (texture2D(picture, at + up).rgb + texture2D(picture, at - up).rgb);
    }
    if (denoise > 0.0) {
        vec3 sum = c;
        float total = 1.0;
        for (int x = -1; x <= 1; x++) {
            for (int y = -1; y <= 1; y++) {
                if (x == 0 && y == 0) continue;
                vec3 other = texture2D(picture, at + float(x) * right + float(y) * up).rgb;
                float weight = max(0.0, 1.0 - distance(other, c) / denoise);
                sum += other * weight;
                total += weight;
            }
        }
        c = sum / total;
    }
    if (sharpen > 0.0) {
        // Contrast-adaptive: strong edges get less, so they do not ring.
        vec3 n = texture2D(picture, at + up).rgb;
        vec3 s = texture2D(picture, at - up).rgb;
        vec3 e = texture2D(picture, at + right).rgb;
        vec3 w = texture2D(picture, at - right).rgb;
        vec3 low = min(c, min(min(n, s), min(e, w)));
        vec3 high = max(c, max(max(n, s), max(e, w)));
        vec3 room = sqrt(clamp(min(low, 1.0 - high) / max(high, vec3(0.001)), 0.0, 1.0));
        vec3 weight = -room * mix(0.125, 0.2, sharpen);
        c = clamp((c + (n + s + e + w) * weight) / (1.0 + 4.0 * weight), 0.0, 1.0);
    }
    gl_FragColor = vec4(c, 1.0);
}
"""

private const val LOGO = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 at;
uniform sampler2D picture;
uniform float opacity;
void main() {
    gl_FragColor = texture2D(picture, at) * opacity;
}
"""

private fun program(fragment: String): Int {
    val program = GLES20.glCreateProgram()
    for ((type, code) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to fragment)) {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, code)
        GLES20.glCompileShader(shader)
        GLES20.glAttachShader(program, shader)
    }
    GLES20.glLinkProgram(program)
    val linked = IntArray(1)
    GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
    check(linked[0] != 0) { "This phone's graphics chip rejected the filter: ${GLES20.glGetProgramInfoLog(program)}" }
    return program
}

private fun floats(vararg values: Float) =
    ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(values)
        position(0)
    }

private fun quad(program: Int, position: java.nio.FloatBuffer, coordinate: java.nio.FloatBuffer, transform: FloatArray) {
    val p = GLES20.glGetAttribLocation(program, "position")
    val c = GLES20.glGetAttribLocation(program, "coordinate")
    GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, position)
    GLES20.glEnableVertexAttribArray(p)
    GLES20.glVertexAttribPointer(c, 2, GLES20.GL_FLOAT, false, 0, coordinate)
    GLES20.glEnableVertexAttribArray(c)
    GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "transform"), 1, false, transform, 0)
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
}

/** The bit rate of the picture alone, measured at a few places. 0 when it cannot be told. */
private fun pictureRate(source: File, duration: Long): Long {
    if (duration <= 0 || Build.VERSION.SDK_INT < 28) return 0
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(source.absolutePath)
        extractor.selectTrack(extractor.firstTrack("video/") ?: return 0)
        var bytes = 0L
        var spanUs = 0L
        for (place in 1..8) {
            extractor.seekTo(duration * place / 9, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var first = Long.MAX_VALUE
            var last = Long.MIN_VALUE
            var frames = 0
            var sum = 0L
            while (frames < 240) {
                val size = extractor.sampleSize
                if (size < 0) break
                sum += size
                first = minOf(first, extractor.sampleTime)
                last = maxOf(last, extractor.sampleTime)
                frames++
                if (!extractor.advance()) break
            }
            if (frames > 1 && last > first) {
                bytes += sum
                spanUs += (last - first) * frames / (frames - 1)
            }
        }
        if (spanUs > 0) bytes * 8 * 1_000_000 / spanUs else 0
    } catch (e: Exception) {
        0
    } finally {
        extractor.release()
    }
}

/** Asks the chip to run as fast as it can, since nothing is being shown live. */
private fun MediaFormat.hurry() {
    setInteger(MediaFormat.KEY_PRIORITY, 1)
    setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
}

fun canEncode(mime: String) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
    codec.isEncoder && codec.supportedTypes.any { it.equals(mime, true) }
}

/**
 * Writes a video-only MP4 with the chosen settings. Returns the time of the first frame and whether
 * a hidden lead-in was cut, like [transcodeVideo].
 */
fun encodeFiltered(
    source: File, output: File, settings: EncodeSettings, cancelled: () -> Boolean, progress: (Float) -> Unit,
): Pair<Long, Boolean> {
    if (settings.mime == MediaFormat.MIMETYPE_VIDEO_AV1 && Build.VERSION.SDK_INT < 34) error("AV1 output needs Android 14 or later")
    check(canEncode(settings.mime)) { "This phone has no ${settings.mime.substringAfter('/').uppercase()} encoder" }

    val leadIn = FileInputStream(source).use { leadInUs(it.channel) }
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    var encoder: MediaCodec? = null
    var muxer: MediaMuxer? = null
    var texture: SurfaceTexture? = null
    var decoderSurface: Surface? = null
    var encoderSurface: Surface? = null
    var display = EGL14.EGL_NO_DISPLAY
    var context = EGL14.EGL_NO_CONTEXT
    var window = EGL14.EGL_NO_SURFACE
    val listener = HandlerThread("muxen-frames").apply { start() }
    try {
        extractor.setDataSource(source.absolutePath)
        val track = extractor.firstTrack("video/") ?: error("No video track")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        fun number(key: String, fallback: Int) = if (format.containsKey(key)) format.getInteger(key) else fallback
        val rotated = number("rotation-degrees", 0) % 180 != 0
        val width = number(if (rotated) MediaFormat.KEY_HEIGHT else MediaFormat.KEY_WIDTH, 0)
        val height = number(if (rotated) MediaFormat.KEY_WIDTH else MediaFormat.KEY_HEIGHT, 0)
        val (left, top, right, bottom) = settings.crop.map { it.coerceAtLeast(0) }
        val keptWidth = width - left - right
        val keptHeight = height - top - bottom
        check(keptWidth >= 64 && keptHeight >= 64) { "The crop leaves too little picture" }
        var outHeight = minOf(keptHeight, settings.maxHeight) and 1.inv()
        var outWidth = (keptWidth.toLong() * outHeight / keptHeight).toInt() and 1.inv()
        if (settings.upscale && settings.maxHeight < 4320) {
            val (boxed, tall) = upscaleSize(keptWidth, keptHeight, settings.maxHeight)
            if (tall > keptHeight) {
                outWidth = boxed
                outHeight = tall
            }
        }
        val enlarging = outHeight > keptHeight
        val sharpen = settings.sharpen ?: if (enlarging) 0.5f else 0f
        val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val sourceFps = number(MediaFormat.KEY_FRAME_RATE, 30).coerceIn(1, 240)
        val rate = settings.fps?.let { (num, den) -> Math.round(num.toFloat() / den) } ?: sourceFps.coerceAtMost(120)
        val clock = settings.fps?.let { (num, den) -> FrameClock(num, den, 1_000_000L / sourceFps) }
        // HDR is asked to come out of the decoder as ordinary SDR.
        val transfer = number(MediaFormat.KEY_COLOR_TRANSFER, 0)
        if (Build.VERSION.SDK_INT >= 31 && (transfer == MediaFormat.COLOR_TRANSFER_ST2084 || transfer == MediaFormat.COLOR_TRANSFER_HLG)) {
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }

        val enc = MediaCodec.createEncoderByType(settings.mime)
        encoder = enc
        val capabilities = enc.codecInfo.getCapabilitiesForType(settings.mime)
        val video = capabilities.videoCapabilities
        // Sizes the encoder cannot take come out broken, so both are rounded to what it asks for.
        outWidth -= outWidth % maxOf(2, video.widthAlignment)
        outHeight -= outHeight % maxOf(2, video.heightAlignment)
        check(!enlarging || video.isSizeSupported(outWidth, outHeight)) {
            "This phone cannot encode ${outWidth}x$outHeight in this codec. Try HEVC or a smaller resolution."
        }
        val sourceRate = pictureRate(source, duration).takeIf { it > 0 }
            // The whole file also holds sound, so only part of it is counted.
            ?: if (duration > 0) source.length() * 8 * 1_000_000 / duration * 8 / 10 else 0L
        val targetRate = if (settings.bitrate > 0) settings.bitrate else videoBitrate(
            outWidth, outHeight, minOf(rate, sourceFps), settings.quality, settings.mime != MediaFormat.MIMETYPE_VIDEO_AVC,
            // Enlarged pictures have more pixels but no more detail, so the rate grows slower.
            sourceRate, (outWidth.toDouble() * outHeight / (width.toDouble() * height)).let { if (it > 1) kotlin.math.sqrt(it) else it },
        )
        fun output(profile: Boolean) = MediaFormat.createVideoFormat(settings.mime, outWidth, outHeight).apply {
            if (profile) hurry()
            // Only for quality by choice: a typed bit rate is kept as typed.
            if (profile && Build.VERSION.SDK_INT >= 31 && settings.bitrate <= 0) {
                maxQuantizer(settings.quality)?.let { setInteger(MediaFormat.KEY_VIDEO_QP_MAX, it) }
            }
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_FRAME_RATE, rate)
            // Fewer full frames leave more of the bit rate for detail.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 5)
            // Constant quality is unreliable on many phones (blurry, stuttering video), so a bit rate is used.
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setInteger(MediaFormat.KEY_BIT_RATE, video.bitrateRange.clamp(targetRate))
            // Matching colour tags stop the picture looking washed out.
            setInteger(
                MediaFormat.KEY_COLOR_STANDARD,
                if (outHeight >= 720) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_NTSC,
            )
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            // Reordered frames upset the MP4 writer on some phones.
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (profile && settings.mime == MediaFormat.MIMETYPE_VIDEO_AVC) {
                capabilities.profileLevels.filter { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }
                    .maxByOrNull { it.level }?.let {
                        setInteger(MediaFormat.KEY_PROFILE, it.profile)
                        setInteger(MediaFormat.KEY_LEVEL, it.level)
                    }
            }
        }
        try {
            enc.configure(output(true), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            enc.reset()
            enc.configure(output(false), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        val input = enc.createInputSurface()
        encoderSurface = input
        enc.start()
        val writer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = writer

        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "No EGL display" }
        val wanted = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No EGL config" }
        context = EGL14.eglCreateContext(
            display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        window = EGL14.eglCreateWindowSurface(display, configs[0], input, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "Cannot draw to the encoder" }

        val picture = program(PICTURE)
        val logo = program(LOGO)
        val textures = IntArray(2)
        GLES20.glGenTextures(2, textures, 0)
        for ((id, target) in listOf(textures[0] to GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[1] to GLES20.GL_TEXTURE_2D)) {
            GLES20.glBindTexture(target, id)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        settings.logo?.let { GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, it, 0) }

        val frames = SurfaceTexture(textures[0])
        texture = frames
        val arrived = Semaphore(0)
        frames.setOnFrameAvailableListener({ arrived.release() }, Handler(listener.looper))
        val surface = Surface(frames)
        decoderSurface = surface
        val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder = dec
        format.setInteger("allow-frame-drop", 0)
        val plain = if (Build.VERSION.SDK_INT >= 29) MediaFormat(format) else format
        if (Build.VERSION.SDK_INT >= 29) format.hurry()
        try {
            dec.configure(format, surface, null, 0)
        } catch (e: Exception) {
            dec.reset()
            dec.configure(plain, surface, null, 0)
        }
        dec.start()

        val screen = floats(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        val l = left.toFloat() / width
        val r = 1f - right.toFloat() / width
        val b = bottom.toFloat() / height
        val t = 1f - top.toFloat() / height
        val x0 = if (settings.mirror) r else l
        val x1 = if (settings.mirror) l else r
        val y0 = if (settings.flip) t else b
        val y1 = if (settings.flip) b else t
        val kept = floats(x0, y0, x1, y0, x0, y1, x1, y1)
        // The logo's first row is its top, so it is read upside down.
        val whole = floats(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)
        val corner = settings.logo?.let {
            val w = 2f * 0.16f
            val h = w * outWidth / outHeight * it.height / it.width
            val x = if (settings.logoCorner % 2 == 0) -0.95f else 0.95f - w
            val y = if (settings.logoCorner < 2) 0.93f - h else -0.93f
            floats(x, y, x + w, y, x, y + h, x + w, y + h)
        }
        val identity = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        val transform = FloatArray(16)

        val info = MediaCodec.BufferInfo()
        val encoded = MediaCodec.BufferInfo()
        var outputTrack = -1
        var sent = 0
        var received = 0
        fun drain(toEnd: Boolean) {
            var idle = System.currentTimeMillis()
            while (true) {
                val o = enc.dequeueOutputBuffer(encoded, if (toEnd || sent - received > 16) 5_000L else 0L)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    outputTrack = writer.addTrack(enc.outputFormat)
                    writer.start()
                } else if (o >= 0) {
                    idle = System.currentTimeMillis()
                    if (encoded.size > 0 && encoded.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        writer.writeSampleData(outputTrack, enc.getOutputBuffer(o)!!, encoded)
                        received++
                    }
                    enc.releaseOutputBuffer(o, false)
                    if (encoded.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else if (!toEnd) {
                    return
                } else {
                    check(System.currentTimeMillis() - idle < 60_000) { "The video encoder did not finish" }
                }
            }
        }

        var percent = 100
        var inputDone = false
        var startUs = Long.MIN_VALUE
        var shown = 0L
        var idleSince = System.currentTimeMillis()
        val showFrom = showFromUs(extractor.sampleTime, leadIn)
        val hidden = leadIn > 0 || extractor.sampleTime < -100_000
        if (settings.fromUs > 0) extractor.seekTo(settings.fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        while (!cancelled()) {
            // Keep the decoder full: every free buffer is filled without waiting.
            while (!inputDone) {
                val i = dec.dequeueInputBuffer(0)
                if (i < 0) break
                val size = extractor.readSampleData(dec.getInputBuffer(i)!!, 0)
                if (size < 0) {
                    dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    dec.queueInputBuffer(i, 0, size, extractor.sampleTime + DECODER_SHIFT_US, 0)
                    extractor.advance()
                }
            }
            val o = dec.dequeueOutputBuffer(info, 10_000)
            if (o < 0) {
                check(System.currentTimeMillis() - idleSince < 20_000) { "The video decoder stopped responding" }
                continue
            }
            idleSince = System.currentTimeMillis()
            val time = info.presentationTimeUs - DECODER_SHIFT_US
            val wantedFrame = info.size > 0 && (!hidden || time >= showFrom - 20_000) &&
                time >= settings.fromUs && time < settings.toUs
            // When this frame is shown in the result, and how often.
            var slots = emptyList<Long>()
            if (wantedFrame) {
                if (startUs == Long.MIN_VALUE) startUs = time
                val at = if (hidden || settings.fromUs > 0) maxOf(0L, time - startUs) else time
                slots = clock?.take(at) ?: listOf(at)
            }
            dec.releaseOutputBuffer(o, slots.isNotEmpty())
            if (slots.isNotEmpty()) {
                check(arrived.tryAcquire(5, TimeUnit.SECONDS)) { "A decoded frame did not arrive" }
                frames.updateTexImage()
                frames.getTransformMatrix(transform)
                for (at in slots) {
                    val now = zonePercent(settings.zones, at / 1000)
                    if (now != percent) {
                        percent = now
                        enc.setParameters(android.os.Bundle().apply {
                            putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, video.bitrateRange.clamp((targetRate.toLong() * now / 100).toInt()))
                        })
                    }
                    GLES20.glViewport(0, 0, outWidth, outHeight)
                    GLES20.glDisable(GLES20.GL_BLEND)
                    GLES20.glUseProgram(picture)
                    GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                    GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textures[0])
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(picture, "right"), transform[0] / width, transform[1] / width)
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(picture, "up"), transform[4] / height, transform[5] / height)
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(picture, "blend"), if (settings.deinterlace) 1f else 0f)
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(picture, "denoise"), floatArrayOf(0f, 0.08f, 0.18f)[settings.denoise])
                    val box = settings.delogo
                    if (box == null) GLES20.glUniform4f(GLES20.glGetUniformLocation(picture, "box"), 2f, 2f, 2f, 2f)
                    else GLES20.glUniform4f(
                        GLES20.glGetUniformLocation(picture, "box"), box[0].toFloat() / width, 1f - (box[1] + box[3]).toFloat() / height,
                        (box[0] + box[2]).toFloat() / width, 1f - box[1].toFloat() / height,
                    )
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(picture, "across"), transform[0], transform[1])
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(picture, "along"), transform[4], transform[5])
                    GLES20.glUniform2f(GLES20.glGetUniformLocation(picture, "size"), width.toFloat(), height.toFloat())
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(picture, "cubic"), if (enlarging) 1f else 0f)
                    GLES20.glUniform1f(GLES20.glGetUniformLocation(picture, "sharpen"), sharpen)
                    quad(picture, screen, kept, transform)
                    if (corner != null) {
                        GLES20.glEnable(GLES20.GL_BLEND)
                        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
                        GLES20.glUseProgram(logo)
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[1])
                        GLES20.glUniform1f(GLES20.glGetUniformLocation(logo, "opacity"), settings.logoOpacity)
                        quad(logo, corner, whole, identity)
                    }
                    EGLExt.eglPresentationTimeANDROID(display, window, at * 1000)
                    check(EGL14.eglSwapBuffers(display, window)) { "The encoder refused a frame" }
                    sent++
                    drain(false)
                }
                if (System.currentTimeMillis() - shown > 1000) {
                    shown = System.currentTimeMillis()
                    if (duration > 0) progress((slots.last().toFloat() / duration).coerceIn(0f, 1f))
                    // The job may have been paused in there.
                    idleSince = System.currentTimeMillis()
                }
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || time >= settings.toUs) break
        }
        if (!cancelled()) {
            check(sent > 0) { "No frames could be read" }
            enc.signalEndOfInputStream()
            drain(true)
            writer.stop()
        }
        return maxOf(0L, startUs) to hidden
    } finally {
        runCatching { decoder?.stop() }
        decoder?.release()
        runCatching { encoder?.stop() }
        encoder?.release()
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
        }
        decoderSurface?.release()
        encoderSurface?.release()
        texture?.release()
        runCatching { muxer?.release() }
        extractor.release()
        listener.quitSafely()
    }
}
