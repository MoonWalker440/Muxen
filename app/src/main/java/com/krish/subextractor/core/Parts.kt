// SPDX-License-Identifier: GPL-2.0-or-later
// Track file extensions, and fetching only the parts of a remote file that are wanted.
package com.krish.subextractor.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** [codec] is a Matroska codec id ("A_AAC") or the short name mkvmerge prints ("AAC"). */
fun trackExtension(type: String, codec: String): String {
    val c = codec.uppercase()
    fun has(vararg keys: String) = keys.any { it in c }
    return when (type) {
        "video" -> when {
            has("ISO/AVC", "AVC/", "H.264") -> "h264"
            has("ISO/HEVC", "HEVC", "H.265") -> "h265"
            has("VP8", "VP9", "AV1") -> "ivf"
            has("MPEG4/ISO", "MPEG-4P2") -> "m4v"
            has("MPEG2", "MPEG-1/2") -> "m2v"
            has("MPEG1") -> "m1v"
            has("THEORA") -> "ogv"
            has("PRORES") -> "mov"
            else -> "bin"
        }
        "audio" -> when {
            has("AAC") -> "aac"
            has("EAC3", "E-AC-3") -> "eac3"
            has("AC3", "AC-3") -> "ac3"
            has("TRUEHD", "A_MLP") || c == "MLP" -> "thd"
            has("DTS") -> "dts"
            has("FLAC") -> "flac"
            has("OPUS") -> "opus"
            has("VORBIS") -> "ogg"
            has("MPEG/L3", "MP3") -> "mp3"
            has("MPEG/L2", "MP2") -> "mp2"
            has("PCM") -> "pcm"
            has("ALAC") -> "caf"
            has("WAVPACK") -> "wv"
            else -> "bin"
        }
        "subtitles" -> when {
            has("UTF8", "SUBRIP", "SRT") -> "srt"
            has("ASS", "SSA", "SUBSTATION") -> "ass"
            has("WEBVTT") -> "vtt"
            has("PGS") -> "sup"
            has("VOBSUB", "DVBSUB") -> "sub"
            has("TEXT", "TIMED", "TX3G") -> "txt"
            else -> "bin"
        }
        else -> "bin"
    }
}

/**
 * The requests needed to fetch [wanted]. Gaps under [gap] bytes are read through, more when there
 * would otherwise be over [maxRequests] requests, and long stretches are cut at [piece] bytes.
 */
fun planParts(wanted: List<LongRange>, gap: Long = 64L * 1024, maxRequests: Int = 4000, piece: Long = 8L * 1024 * 1024): List<LongRange> {
    var merged = mergeRanges(wanted, gap)
    if (merged.size > maxRequests) {
        val gaps = (1 until merged.size).map { merged[it].first - merged[it - 1].last }.sorted()
        merged = mergeRanges(merged, gaps[merged.size - maxRequests - 1])
    }
    return merged.flatMap { range ->
        generateSequence(range.first) { it + piece }.takeWhile { it <= range.last }
            .map { it..minOf(range.last, it + piece - 1) }.toList()
    }
}

/**
 * Fetches [parts] of [file] into [target] at their own places, several at a time. Finished parts
 * are listed in [record], so that a later call only fetches the rest.
 * Returns false when [cancelled] turns true.
 */
fun fetchParts(
    file: LinkFile, parts: List<LongRange>, target: File, record: File, cancelled: () -> Boolean,
    threads: Int = 4, onBytes: (Long) -> Unit,
): Boolean {
    val finished = if (record.isFile) record.readLines().mapNotNull { it.toIntOrNull() }.toHashSet() else hashSetOf()
    val total = AtomicLong(finished.sumOf { i -> parts.getOrNull(i)?.let { it.last - it.first + 1 } ?: 0L })
    val queue = parts.indices.filterNot { it in finished }
    val next = AtomicInteger()
    val failure = AtomicReference<Throwable>()
    val reader = file.reader()
    val lock = Any()
    val workers = List(minOf(threads, queue.size)) {
        thread {
            try {
                RandomAccessFile(target, "rw").use { out ->
                    while (failure.get() == null && !cancelled()) {
                        val index = queue.getOrNull(next.getAndIncrement()) ?: break
                        val part = parts[index]
                        val length = (part.last - part.first + 1).toInt()
                        var attempts = 0
                        while (true) {
                            try {
                                val data = reader.read(part.first, length)
                                if (data.size != length) throw IOException("The download ended early.")
                                out.seek(part.first)
                                out.write(data)
                                break
                            } catch (e: LinkException) {
                                throw e
                            } catch (e: IOException) {
                                if (++attempts > 4) throw LinkException("Download failed: ${e.message ?: "connection lost"}")
                                Thread.sleep(1500L * attempts)
                            }
                        }
                        synchronized(lock) { record.appendText("$index\n") }
                        onBytes(total.addAndGet(length.toLong()))
                    }
                }
            } catch (e: Throwable) {
                failure.compareAndSet(null, e)
            }
        }
    }
    workers.forEach { it.join() }
    failure.get()?.let { throw it }
    return !cancelled()
}

/** "23.976 film" → 24000/1001. Null keeps the source's own frame rate. */
fun frameRate(label: String): Pair<Int, Int>? = when (val number = label.substringBefore(' ')) {
    "23.976" -> 24_000 to 1001
    "29.97" -> 30_000 to 1001
    "59.94" -> 60_000 to 1001
    else -> number.toIntOrNull()?.let { it to 1 }
}

/**
 * Places source frames on an even grid of [num]/[den] frames a second: a source frame fills no
 * slot (it is dropped), one, or several (it is repeated).
 */
class FrameClock(private val num: Int, private val den: Int, private val sourceFrameUs: Long) {
    private var base = Long.MIN_VALUE
    private var next = 0L

    /** The output times that the source frame shown at [atUs] has to fill. */
    fun take(atUs: Long): List<Long> {
        if (base == Long.MIN_VALUE) base = atUs
        val out = ArrayList<Long>(2)
        while (true) {
            val slot = base + next * 1_000_000L * den / num
            if (slot >= atUs + sourceFrameUs / 2) return out
            out.add(slot)
            next++
        }
    }
}
