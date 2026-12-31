package com.krish.subextractor

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.util.Log
import android.view.Surface
import androidx.documentfile.provider.DocumentFile
import com.krish.subextractor.core.Box
import com.krish.subextractor.core.DECODER_SHIFT_US
import com.krish.subextractor.core.leadInUs
import com.krish.subextractor.core.showFromUs
import com.krish.subextractor.core.Eraser
import com.krish.subextractor.core.Plane
import com.krish.subextractor.core.RgbImage
import com.krish.subextractor.engine.ToolEngine
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val P010 = 54 // ImageFormat.YCBCR_P010

/** The text detector runs on every SAMPLE-th frame. */
private const val SAMPLE = 6

/** A decoded frame kept in memory until the text positions around it are known. */
internal class Picture(width: Int, height: Int) {
    var timeUs = 0L
    val planes = arrayOf(Plane(width, height), Plane(width / 2, height / 2), Plane(width / 2, height / 2))
}

/**
 * Writes a copy of the video without the burned-in subtitles in the chosen area. The picture is
 * encoded again as H.264; audio, subtitle tracks, chapters and fonts are copied unchanged.
 * Returns the name of the new file, or null when cancelled.
 */
fun removeSubtitles(
    context: Context, job: Job, folder: Uri, cancelled: () -> Boolean, progress: (Float, String) -> Unit,
): String? {
    // A folder of its own: the app clears its other working folders when it is reopened.
    val work = File(context.filesDir, "erase")
    work.deleteRecursively()
    check(work.mkdirs()) { "Cannot create a working folder" }
    try {
        progress(0f, "Copying the video")
        val source = File(work, "source")
        context.contentResolver.openInputStream(job.uri)!!.use { input ->
            source.outputStream().use { input.copyTo(it, 1 shl 18) }
        }
        if (cancelled()) return null

        val leadIn = FileInputStream(source).use { leadInUs(it.channel) }
        var hidden = false
        val video = File(work, "video.mp4")
        val startUs = OnnxOcr(context).use { ocr ->
            var result = 0L
            var failure: EncoderFailure? = null
            for (encoder in encoders()) {
                video.delete()
                failure = try {
                    val done = eraseInto(ocr, encoder, source, video, job.top, job.bottom, leadIn, cancelled, progress)
                    result = done.first
                    hidden = done.second
                    null
                } catch (e: EncoderFailure) {
                    Log.e("SubExtractor", "Encoder failed", e)
                    progress(0f, "Trying another encoder")
                    e
                }
                if (failure == null) break
            }
            failure?.let { throw it }
            result
        }
        if (cancelled()) return null

        progress(0.97f, "Adding the sound back")
        val merged = File(work, "result.mkv")
        val args = mutableListOf("mkvmerge", "-o", merged.absolutePath)
        if (!hidden && startUs >= 1000) args += listOf("--sync", "0:${startUs / 1000}")
        args += video.absolutePath
        if (!hidden) {
            args += listOf("--no-video", source.absolutePath)
        } else if (hasAudio(source)) {
            // The sound has the same hidden lead-in, so it is cut to the same start.
            val audio = File(work, "audio.mka")
            val error = ToolEngine.trimAudio(source.absolutePath, audio.absolutePath)
            check(error == null) { "Could not cut the sound: $error" }
            args += audio.absolutePath
        }
        val result = ToolEngine.runBlockingCommand(args, timeoutSeconds = 3600)
        // mkvmerge exits with 1 for warnings only.
        check((result.exitCode == 0 || result.exitCode == 1) && merged.length() > 0) {
            "Could not add the sound back: ${result.output.takeLast(200)}"
        }
        source.delete()
        video.delete()

        progress(0.98f, "Saving")
        val target = DocumentFile.fromTreeUri(context, folder) ?: error("Cannot open the chosen folder")
        val base = job.name.substringBeforeLast('.') + " (no subs)"
        val name = generateSequence(0) { it + 1 }
            .map { if (it == 0) "$base.mkv" else "$base $it.mkv" }
            .first { target.findFile(it) == null }
        val file = target.createFile("video/x-matroska", name) ?: error("Cannot create a file in the chosen folder")
        context.contentResolver.openOutputStream(file.uri)!!.use { out -> merged.inputStream().use { it.copyTo(out, 1 shl 18) } }
        return file.name ?: name
    } finally {
        work.deleteRecursively()
    }
}

private fun hasAudio(source: File): Boolean {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(source.absolutePath)
        (0 until extractor.trackCount).any {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
    } finally {
        extractor.release()
    }
}

/** Decodes, erases and encodes the picture. Returns the time of the first frame and whether a hidden lead-in was cut. */
private fun eraseInto(
    ocr: OnnxOcr, encoder: String?, source: File, output: File, top: Float, bottom: Float,
    leadIn: Long, cancelled: () -> Boolean, progress: (Float, String) -> Unit,
): Pair<Long, Boolean> {
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    var writer: Writer? = null
    try {
        extractor.setDataSource(source.absolutePath)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        } ?: error("No video track")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        fun number(key: String, fallback: Int) = if (format.containsKey(key)) format.getInteger(key) else fallback
        check(number("rotation-degrees", 0) == 0) { "Rotated (portrait phone) videos are not supported yet" }
        val transfer = number(MediaFormat.KEY_COLOR_TRANSFER, 0)
        check(transfer != MediaFormat.COLOR_TRANSFER_ST2084 && transfer != MediaFormat.COLOR_TRANSFER_HLG) {
            "HDR videos are not supported yet"
        }
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val rate = number(MediaFormat.KEY_FRAME_RATE, 30).coerceIn(1, 120)
        // About the quality of the original, with some room for the second encoding.
        val bitrate = if (durationUs > 0) {
            (source.length() * 8 * 1_000_000 / durationUs * 12 / 10).coerceIn(2_000_000, 24_000_000).toInt()
        } else 8_000_000

        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder = dec
        dec.configure(format, null, null, 0)
        dec.start()

        val info = MediaCodec.BufferInfo()
        val pending = ArrayList<Picture>()
        val spare = ArrayList<Picture>()
        var previous = emptyList<Box>()
        var area: Area? = null
        var frames = 0
        var startUs = Long.MIN_VALUE
        var inputDone = false
        var shown = 0L
        var idleSince = System.currentTimeMillis()
        val showFrom = showFromUs(extractor.sampleTime, leadIn)
        // True when the file starts with frames that players do not show.
        val hidden = leadIn > 0 || extractor.sampleTime < -100_000

        fun flush(boxes: List<Box>) {
            for (picture in pending) {
                area!!.erase(picture, boxes)
                writer!!.write(picture)
                spare.add(picture)
            }
            pending.clear()
        }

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
                val picture = image.use {
                    check(it.format != P010) { "10-bit videos are not supported yet" }
                    val width = it.cropRect.width() and 1.inv()
                    val height = it.cropRect.height() and 1.inv()
                    if (area == null) {
                        area = Area(width, height, top, bottom)
                        writer = Writer(encoder, output, width, height, rate, bitrate, format)
                    }
                    (spare.removeLastOrNull() ?: Picture(width, height)).also { target -> copyOut(it, target) }
                }
                if (startUs == Long.MIN_VALUE) startUs = time
                // A trimmed clip starts at zero, like its cut sound.
                picture.timeUs = if (hidden) maxOf(0L, time - startUs) else time
                if (frames % SAMPLE == 0) {
                    // Frames between two samples get the text positions of both, so a line
                    // that has just appeared or is about to go is not missed.
                    val boxes = area!!.detect(ocr, picture)
                    flush((previous + boxes).distinct())
                    previous = boxes
                }
                pending.add(picture)
                frames++
                if (System.currentTimeMillis() - shown > 1000) {
                    shown = System.currentTimeMillis()
                    val part = if (durationUs > 0) (picture.timeUs.toFloat() / durationUs).coerceIn(0f, 1f) else 0f
                    progress(part * 0.96f, "Erasing: ${(part * 100).toInt()}%")
                }
            }
            dec.releaseOutputBuffer(o, false)
            idleSince = System.currentTimeMillis()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        if (!cancelled()) {
            check(frames > 0) { "No frames could be read" }
            flush(previous)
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

/** The subtitle band of a frame: rows [first] until [first] + [height], both even. */
private class Area(private val width: Int, fullHeight: Int, top: Float, bottom: Float) {
    private val first = ((fullHeight * top).toInt() and 1.inv()).coerceIn(0, fullHeight - 32)
    private val height = (((fullHeight * bottom).toInt() - first) and 1.inv()).coerceIn(32, fullHeight - first)
    private val eraser = Eraser(width, height)
    private val y = Plane(width, height)
    private val u = Plane(width / 2, height / 2)
    private val v = Plane(width / 2, height / 2)
    private val parts = arrayOf(y, u, v)

    private fun load(picture: Picture) = parts.forEachIndexed { i, part ->
        val row = if (i == 0) first else first / 2
        System.arraycopy(picture.planes[i].data, row * part.width, part.data, 0, part.data.size)
    }

    fun erase(picture: Picture, boxes: List<Box>) {
        load(picture)
        eraser.erase(y, u, v, boxes)
        parts.forEachIndexed { i, part ->
            val row = if (i == 0) first else first / 2
            System.arraycopy(part.data, 0, picture.planes[i].data, row * part.width, part.data.size)
        }
    }

    /** Text boxes in the band, in full-size band pixels. */
    fun detect(ocr: OnnxOcr, picture: Picture): List<Box> {
        load(picture)
        val scale = minOf(1f, 1280f / width)
        val small = RgbImage((width * scale).toInt(), maxOf(32, (height * scale).toInt()))
        for (oy in 0 until small.height) {
            val sy = (oy * height / small.height).coerceAtMost(height - 1)
            for (ox in 0 until small.width) {
                val sx = (ox * width / small.width).coerceAtMost(width - 1)
                val l = 298 * (y.at(sy * width + sx) - 16) + 128
                val c = sy / 2 * (width / 2) + sx / 2
                val cb = u.at(c) - 128
                val cr = v.at(c) - 128
                val r = ((l + 459 * cr) shr 8).coerceIn(0, 255)
                val g = ((l - 55 * cb - 136 * cr) shr 8).coerceIn(0, 255)
                val b = ((l + 541 * cb) shr 8).coerceIn(0, 255)
                small.pixels[oy * small.width + ox] = (r shl 16) or (g shl 8) or b
            }
        }
        val sx = width.toFloat() / small.width
        val sy = height.toFloat() / small.height
        return ocr.detect(small).map {
            Box((it.left * sx).toInt(), (it.top * sy).toInt(), (it.right * sx).toInt(), (it.bottom * sy).toInt(), it.score)
        }
    }
}

internal fun copyOut(image: Image, picture: Picture) {
    val crop = image.cropRect
    picture.planes.forEachIndexed { i, plane ->
        val from = image.planes[i]
        val buffer: ByteBuffer = from.buffer
        val left = if (i == 0) crop.left else crop.left / 2
        val top = if (i == 0) crop.top else crop.top / 2
        for (row in 0 until plane.height) {
            val start = (top + row) * from.rowStride + left * from.pixelStride
            val to = row * plane.width
            if (from.pixelStride == 1) {
                buffer.position(start)
                buffer.get(plane.data, to, plane.width)
            } else {
                for (x in 0 until plane.width) plane.data[to + x] = buffer.get(start + x * from.pixelStride)
            }
        }
    }
}

/** Encoding failed; the caller may try another encoder. */
internal class EncoderFailure(val encoder: String, cause: Throwable) :
    Exception("Video encoder $encoder failed: ${cause.message ?: cause.javaClass.simpleName}", cause)

/** The phone's usual H.264 encoder first (null), then Android's software ones. */
internal fun encoders(): List<String?> = listOf<String?>(null) +
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { codec ->
        codec.isEncoder && codec.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } &&
            (codec.name.startsWith("c2.android.") || codec.name.startsWith("OMX.google."))
    }.map { it.name }

private const val EGL_RECORDABLE_ANDROID = 0x3142

private const val VERTEX = """
attribute vec2 position;
attribute vec2 coordinate;
varying vec2 at;
void main() {
    gl_Position = vec4(position, 0.0, 1.0);
    at = coordinate;
}
"""

private const val FRAGMENT = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 at;
uniform sampler2D planeY;
uniform sampler2D planeU;
uniform sampler2D planeV;
uniform vec2 scale;
uniform float black;
uniform vec4 matrix;
void main() {
    float y = (texture2D(planeY, at).r - black) * scale.x;
    float u = (texture2D(planeU, at).r - 0.50196) * scale.y;
    float v = (texture2D(planeV, at).r - 0.50196) * scale.y;
    gl_FragColor = vec4(y + matrix.x * v, y - matrix.y * u - matrix.z * v, y + matrix.w * u, 1.0);
}
"""

/**
 * H.264 encoder writing a video-only MP4. Frames are drawn onto the encoder's input surface with
 * OpenGL, so the app never has to guess how a phone lays out the encoder's memory.
 */
internal class Writer(
    preferred: String?, file: File, private val width: Int, private val height: Int,
    rate: Int, bitrate: Int, source: MediaFormat,
) {
    private var encoder: MediaCodec? = null
    var name = preferred ?: "H.264"
        private set
    private var muxer: MediaMuxer? = null
    private var surface: Surface? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private val textures = IntArray(3)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var sent = 0
    private var received = 0
    private var lastOutput = System.currentTimeMillis()
    private var upload = ByteBuffer.allocateDirect(width * height)
    // Kept here because OpenGL reads the corners from this memory at every frame.
    private val quad = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer()

    init {
        try {
            open(preferred, file, rate, bitrate, source)
        } catch (e: Exception) {
            release()
            throw EncoderFailure(name, e)
        }
    }

    private fun open(preferred: String?, file: File, rate: Int, bitrate: Int, source: MediaFormat) {
        val codec = if (preferred == null) MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        else MediaCodec.createByCodecName(preferred)
        encoder = codec
        name = codec.name

        fun number(key: String) = if (source.containsKey(key)) source.getInteger(key) else 0
        // The colours are converted here and back by the encoder, so both must use the same rule.
        val standard = number(MediaFormat.KEY_COLOR_STANDARD).takeIf { it != 0 }
            ?: if (height >= 720) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_NTSC
        val full = number(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL

        val limits = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, limits.bitrateRange.clamp(bitrate))
            setInteger(MediaFormat.KEY_FRAME_RATE, rate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, standard)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = codec.createInputSurface()
        codec.start()
        muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        openGl(standard == MediaFormat.COLOR_STANDARD_BT709, full)
    }

    private fun openGl(bt709: Boolean, full: Boolean) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "No EGL display" }
        val wanted = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No EGL config" }
        val es2 = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, es2, 0)
        window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "Cannot draw to the encoder" }

        val program = GLES20.glCreateProgram()
        for ((type, code) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, code)
            GLES20.glCompileShader(shader)
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { "Drawing program failed: ${GLES20.glGetProgramInfoLog(program)}" }
        GLES20.glUseProgram(program)

        // x, y on screen, then x, y in the picture (its first row is the top).
        val corners = floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f)
        quad.put(corners)
        listOf("position", "coordinate").forEachIndexed { i, attribute ->
            val location = GLES20.glGetAttribLocation(program, attribute)
            quad.position(i * 2)
            GLES20.glVertexAttribPointer(location, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(location)
        }

        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glGenTextures(3, textures, 0)
        listOf("planeY", "planeU", "planeV").forEachIndexed { i, plane ->
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[i])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, plane), i)
        }
        GLES20.glUniform2f(
            GLES20.glGetUniformLocation(program, "scale"),
            if (full) 1f else 255f / 219f, if (full) 1f else 255f / 224f,
        )
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "black"), if (full) 0f else 16f / 255f)
        val matrix = GLES20.glGetUniformLocation(program, "matrix")
        if (bt709) GLES20.glUniform4f(matrix, 1.5748f, 0.1873f, 0.4681f, 1.8556f)
        else GLES20.glUniform4f(matrix, 1.402f, 0.3441f, 0.7141f, 1.772f)
        GLES20.glViewport(0, 0, width, height)
    }

    fun write(picture: Picture) {
        try {
            drain(false)
            picture.planes.forEachIndexed { i, plane ->
                // A smaller output still gets full-size planes; OpenGL scales them down.
                if (upload.capacity() < plane.data.size) upload = ByteBuffer.allocateDirect(plane.data.size)
                upload.clear()
                upload.put(plane.data)
                upload.flip()
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + i)
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, plane.width, plane.height, 0,
                    GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, upload,
                )
            }
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, window, picture.timeUs * 1000)
            check(EGL14.eglSwapBuffers(display, window)) { "The encoder refused a frame" }
            sent++
            check(sent - received < 60 || System.currentTimeMillis() - lastOutput < 20_000) {
                "The video encoder stopped responding"
            }
        } catch (e: Exception) {
            throw EncoderFailure(name, e)
        }
    }

    fun finish() {
        try {
            encoder!!.signalEndOfInputStream()
            drain(true)
            muxer!!.stop()
        } catch (e: Exception) {
            throw EncoderFailure(name, e)
        }
    }

    private fun drain(toEnd: Boolean) {
        val codec = encoder!!
        val output = muxer!!
        if (toEnd) lastOutput = System.currentTimeMillis()
        while (true) {
            // Wait a moment when the encoder is falling behind.
            val o = codec.dequeueOutputBuffer(info, if (toEnd || sent - received > 8) 10_000L else 0L)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = output.addTrack(codec.outputFormat)
                output.start()
            } else if (o >= 0) {
                lastOutput = System.currentTimeMillis()
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    output.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
                    received++
                }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (!toEnd) {
                return
            } else {
                check(System.currentTimeMillis() - lastOutput < 60_000) { "The video encoder did not finish" }
            }
        }
    }

    fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            display = EGL14.EGL_NO_DISPLAY
        }
        runCatching { encoder?.stop() }
        encoder?.release()
        encoder = null
        surface?.release()
        surface = null
        runCatching { muxer?.release() }
        muxer = null
    }
}
