package com.krish.subextractor.core

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/*
 * A clip cut out of a longer MP4 without re-encoding often keeps the frames before the cut and
 * only marks them as "do not show" in an edit list. Processing them would make the result longer.
 */

/** Hidden lead-in of the video track in microseconds; 0 when there is none or it is not an MP4. */
fun leadInUs(file: FileChannel): Long = runCatching {
    fun read(at: Long, size: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(size)
        while (buffer.hasRemaining()) check(file.read(buffer, at + buffer.position()) >= 0)
        buffer.flip()
        return buffer
    }

    /** The content ranges of the boxes called [name] between [from] and [to]. */
    fun boxes(from: Long, to: Long, name: String): List<Pair<Long, Long>> {
        val found = ArrayList<Pair<Long, Long>>()
        var at = from
        while (at + 8 <= to) {
            val head = read(at, 8)
            var size = head.int.toLong() and 0xFFFFFFFFL
            val type = String(ByteArray(4).also { head.get(it) }, Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) {
                size = read(at + 8, 8).long
                header = 16
            }
            if (size == 0L) size = to - at
            if (size < header || at + size > to) break
            if (type == name) found += (at + header) to (at + size)
            at += size
        }
        return found
    }

    fun first(range: Pair<Long, Long>, name: String) = boxes(range.first, range.second, name).firstOrNull()

    val movie = boxes(0, file.size(), "moov").firstOrNull() ?: return 0L
    for (track in boxes(movie.first, movie.second, "trak")) {
        val media = first(track, "mdia") ?: continue
        val handler = first(media, "hdlr") ?: continue
        if (String(read(handler.first + 8, 4).array(), Charsets.ISO_8859_1) != "vide") continue
        val header = first(media, "mdhd") ?: return 0L
        val long = read(header.first, 1).get().toInt() == 1
        val timescale = read(header.first + if (long) 20 else 12, 4).int.toLong()
        val list = first(track, "edts")?.let { first(it, "elst") } ?: return 0L
        val head = read(list.first, 8)
        val version = head.get().toInt()
        head.position(4)
        val count = head.int.coerceIn(0, 16)
        var at = list.first + 8
        repeat(count) {
            val start = if (version == 1) read(at + 8, 8).long else read(at + 4, 4).int.toLong()
            // -1 is an empty edit; the first real one says where showing begins.
            if (start >= 0) {
                val us = if (timescale > 0) start * 1_000_000 / timescale else 0L
                // Anything shorter is the normal small offset of the video format, not a cut.
                return if (us > 500_000) us else 0L
            }
            at += if (version == 1) 20 else 12
        }
        return 0L
    }
    0L
}.getOrDefault(0L)

/** Added to timestamps on the way through a decoder, so that none of them is negative. */
const val DECODER_SHIFT_US = 1_000_000_000L

/**
 * The time from which frames are shown, in the reader's own timestamps. Android normally applies
 * the edit list itself, so the lead-in has negative times; otherwise it has to be skipped by time.
 */
fun showFromUs(firstSampleUs: Long, leadInUs: Long): Long =
    if (firstSampleUs < -100_000) 0L else leadInUs
