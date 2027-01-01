// SPDX-License-Identifier: GPL-2.0-or-later
// Audio conversion with loudness control, 5.1 and lossless output.
package com.krish.subextractor

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import com.krish.subextractor.core.FlacWriter
import com.krish.subextractor.core.LoudnessMeter
import com.krish.subextractor.core.NOISE_RATE
import com.krish.subextractor.core.NoiseFilter
import com.krish.subextractor.core.loudnessGain
import com.krish.subextractor.core.mixChannels
import com.krish.subextractor.engine.ToolEngine
import java.io.File
import java.nio.ByteOrder

class AudioSettings(
    /** "AAC", "FLAC" or "Opus". */
    val codec: String,
    /** 1, 2 or 6; 0 keeps what the source has. */
    val channels: Int,
    val bitrate: Int,
    /** Loudness to aim for in LUFS, or null to leave it. */
    val target: Double?,
    val centre: Float,
    val rear: Float,
    /** Present when background noise is to be removed from speech. */
    val denoiser: com.krish.subextractor.core.NoiseNet? = null,
)

/** Changes the sample rate of interleaved sound, keeping the position between blocks. */
private class Rate(private val channels: Int, private val from: Int, private val to: Int) {
    private var at = 0.0

    fun run(pcm: ShortArray): ShortArray {
        if (from == to) return pcm
        val frames = pcm.size / channels
        val step = from.toDouble() / to
        val out = ShortArray((((frames - at) / step).toInt() + 2).coerceAtLeast(0) * channels)
        var n = 0
        while (at < frames) {
            val first = at.toInt()
            val next = minOf(first + 1, frames - 1)
            val t = at - first
            for (c in 0 until channels) {
                out[n++] = (pcm[first * channels + c] * (1 - t) + pcm[next * channels + c] * t).toInt().toShort()
            }
            at += step
        }
        at -= frames
        return out.copyOf(n)
    }
}

/** An AAC (.m4a) or Opus (.ogg) file being written by the phone's encoder. */
internal class Packed(file: File, opus: Boolean, private val rate: Int, private val channels: Int, bitrate: Int) {
    private val codec: MediaCodec
    private val muxer: MediaMuxer
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var frames = 0L

    init {
        val mime = if (opus) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC
        val format = MediaFormat.createAudioFormat(mime, rate, channels).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 96 * 1024)
            if (!opus) setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        }
        codec = MediaCodec.createEncoderByType(mime)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            error("This phone cannot encode $channels channel ${if (opus) "Opus" else "AAC"}. Try FLAC.")
        }
        muxer = MediaMuxer(
            file.absolutePath,
            if (opus) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
        )
    }

    fun write(pcm: ShortArray, end: Boolean) {
        var at = 0
        var waited = System.currentTimeMillis()
        while (at < pcm.size || end) {
            val i = codec.dequeueInputBuffer(5_000)
            if (i >= 0) {
                waited = System.currentTimeMillis()
                val buffer = codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder())
                buffer.clear()
                var n = minOf(buffer.remaining() / 2, pcm.size - at)
                n -= n % channels
                buffer.asShortBuffer().put(pcm, at, n)
                val last = end && at + n >= pcm.size
                codec.queueInputBuffer(i, 0, n * 2, frames * 1_000_000 / rate, if (last) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                at += n
                frames += n / channels
                if (last) return
            } else {
                check(System.currentTimeMillis() - waited < 20_000) { "The audio encoder stopped responding" }
            }
            drain(false)
        }
        drain(false)
    }

    private fun drain(toEnd: Boolean) {
        var idle = System.currentTimeMillis()
        while (true) {
            val o = codec.dequeueOutputBuffer(info, if (toEnd) 10_000L else 0L)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            } else if (o >= 0) {
                idle = System.currentTimeMillis()
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    muxer.writeSampleData(track, codec.getOutputBuffer(o)!!, info)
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

    fun finish() {
        write(ShortArray(0), true)
        drain(true)
        muxer.stop()
    }

    fun release() {
        runCatching { codec.stop() }
        codec.release()
        runCatching { muxer.release() }
    }
}

/** Loudness and noise work first, into FLAC, which FFmpeg then packs as Opus with all its channels. */
private fun surroundOpus(source: File, output: File, settings: AudioSettings, cancelled: () -> Boolean, progress: (Float, String) -> Unit): String {
    val middle = File(output.parentFile, output.nameWithoutExtension + ".middle.flac")
    try {
        val plain = AudioSettings("FLAC", settings.channels, 0, settings.target, settings.centre, settings.rear, settings.denoiser)
        val report = studioAudio(source, middle, plain, cancelled, progress)
        if (cancelled()) return ""
        progress(0f, "Writing Opus")
        ToolEngine.export(
            middle.absolutePath,
            listOf(
                "-map", "0:a", "-af", "aformat=channel_layouts=mono|stereo|5.1|7.1", "-c:a", "libopus",
                "-b:a", settings.bitrate.toString(), "-mapping_family", "1",
            ),
            output.absolutePath,
        )?.let { error("Could not write Opus: $it") }
        return report.replace(" FLAC.", " Opus.")
    } finally {
        middle.delete()
    }
}

/** Converts the first audio track. Returns a sentence about what was done. */
fun studioAudio(source: File, output: File, settings: AudioSettings, cancelled: () -> Boolean, progress: (Float, String) -> Unit): String {
    // The phone's Opus encoder stops at stereo, so anything that may be surround goes to libopus.
    if (settings.codec == "Opus" && settings.channels !in 1..2) return surroundOpus(source, output, settings, cancelled, progress)
    if (settings.codec == "Opus" && Build.VERSION.SDK_INT < 29) error("Opus needs Android 10 or later")
    var report = ""
    var gain = 1.0
    var shown = 0L
    fun tick(part: Float, text: String) {
        if (System.currentTimeMillis() - shown > 500) {
            shown = System.currentTimeMillis()
            progress(part, text)
        }
    }
    fun wanted(channels: Int) = if (settings.channels == 0) channels else settings.channels

    if (settings.target != null) {
        var meter: LoudnessMeter? = null
        decodeAudio(source, cancelled) { pcm, channels, rate, part ->
            val out = wanted(channels)
            val current = meter ?: LoudnessMeter(out, rate).also { meter = it }
            current.add(mixChannels(pcm, channels, out, settings.centre, settings.rear, 1.0))
            tick(part, "Measuring loudness")
            true
        }
        if (cancelled()) return ""
        val measured = meter?.integrated()
        if (measured != null) {
            gain = loudnessGain(measured, meter!!.peak, settings.target)
            val reached = measured + 20 * kotlin.math.log10(gain)
            report = "Loudness %.1f → %.1f LUFS. ".format(measured, reached)
        }
    }

    var packed: Packed? = null
    var flac: FlacWriter? = null
    var stream: java.io.OutputStream? = null
    var resampler: Rate? = null
    var outChannels = 0
    var filter: NoiseFilter? = null
    fun put(sound: ShortArray) {
        // With noise removal, loudness is applied to the cleaned sound.
        if (filter != null && gain != 1.0) {
            for (i in sound.indices) sound[i] = (sound[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
        }
        flac?.write(sound)
        packed?.write(sound, false)
    }
    try {
        decodeAudio(source, cancelled) { pcm, channels, rate, part ->
            if (resampler == null) {
                outChannels = wanted(channels)
                filter = settings.denoiser?.let { NoiseFilter(outChannels, it) }
                val outRate = when {
                    // The noise remover only knows 48 kHz.
                    filter != null -> NOISE_RATE
                    settings.codec == "FLAC" -> rate
                    settings.codec == "AAC" && rate in listOf(32000, 44100, 48000) -> rate
                    else -> 48000
                }
                resampler = Rate(outChannels, rate, outRate)
                if (settings.codec == "FLAC") {
                    val out = output.outputStream().buffered(1 shl 16)
                    stream = out
                    flac = FlacWriter(out, outRate, outChannels)
                } else {
                    val bitrate = if (outChannels >= 6) maxOf(settings.bitrate, 384_000) else settings.bitrate
                    packed = Packed(output, settings.codec == "Opus", outRate, outChannels, bitrate)
                }
            }
            val sound = resampler!!.run(
                mixChannels(pcm, channels, outChannels, settings.centre, settings.rear, if (filter == null) gain else 1.0),
            )
            put(filter?.feed(sound) ?: sound)
            tick(part, if (filter == null) "Converting the audio" else "Removing noise")
            true
        }
        if (cancelled()) return ""
        check(resampler != null) { "No audio could be read" }
        filter?.let { put(it.end()) }
        flac?.finish()
        packed?.finish()
    } finally {
        stream?.close()
        packed?.release()
    }
    val layout = when (outChannels) {
        1 -> "Mono"
        2 -> "Stereo"
        6 -> "5.1"
        else -> "$outChannels channels"
    }
    return report + "$layout ${settings.codec}." + if (filter != null) " Noise removed." else ""
}
