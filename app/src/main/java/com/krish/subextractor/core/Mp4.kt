// SPDX-License-Identifier: GPL-2.0-or-later
// Finds where the data of each MP4 track is, so that only chosen tracks have to be kept.
package com.krish.subextractor.core

class Mp4Track(val id: Long, val handler: String, val ranges: List<LongRange>)

/** [chapterIds] are text tracks that only hold chapter names. */
class Mp4Index(val tracks: List<Mp4Track>, val chapterIds: Set<Long>) {
    fun video() = tracks.filter { it.handler == "vide" }
    fun audio() = tracks.filter { it.handler == "soun" }
    fun subtitles() = tracks.filter { it.handler in SUBTITLE_HANDLERS && it.id !in chapterIds }
}

private val SUBTITLE_HANDLERS = setOf("sbtl", "text", "subt", "clcp")

private class Box4(val type: String, val start: Int, val end: Int)

private fun ByteArray.int(at: Int): Long = ((this[at].toLong() and 255) shl 24) or ((this[at + 1].toLong() and 255) shl 16) or
    ((this[at + 2].toLong() and 255) shl 8) or (this[at + 3].toLong() and 255)

private fun ByteArray.long(at: Int) = (int(at) shl 32) or int(at + 4)

private fun boxes(data: ByteArray, from: Int, to: Int): List<Box4> {
    val out = ArrayList<Box4>()
    var at = from
    while (at + 8 <= to) {
        var size = data.int(at)
        var header = 8
        if (size == 1L && at + 16 <= to) {
            size = data.long(at + 8)
            header = 16
        }
        if (size == 0L) size = (to - at).toLong()
        if (size < header || at + size > to) break
        out.add(Box4(String(data, at + 4, 4, Charsets.ISO_8859_1), at + header, at + size.toInt()))
        at += size.toInt()
    }
    return out
}

private fun List<Box4>.first(type: String) = firstOrNull { it.type == type }

/** Returns null for files this cannot read: not MP4, fragmented, or with a damaged index. */
fun readMp4Index(reader: RangeReader, size: Long): Mp4Index? {
    var at = 0L
    var count = 0
    while (at + 8 <= size && count++ < 64) {
        val header = reader.read(at, minOf(16L, size - at).toInt())
        if (header.size < 8) return null
        var length = header.int(0)
        var skip = 8
        if (length == 1L && header.size >= 16) {
            length = header.long(8)
            skip = 16
        }
        if (length == 0L) length = size - at
        if (length < skip || length > size - at) return null
        val type = String(header, 4, 4, Charsets.ISO_8859_1)
        if (at == 0L && type != "ftyp") return null
        if (type == "moov") {
            if (length > 64L * 1024 * 1024) return null
            val moov = reader.read(at + skip, (length - skip).toInt())
            return runCatching { parseMoov(moov) }.getOrNull()
        }
        at += length
    }
    return null
}

private fun parseMoov(data: ByteArray): Mp4Index? {
    val tracks = ArrayList<Mp4Track>()
    val chapters = HashSet<Long>()
    for (trak in boxes(data, 0, data.size).filter { it.type == "trak" }) {
        val inside = boxes(data, trak.start, trak.end)
        val tkhd = inside.first("tkhd") ?: return null
        val id = data.int(tkhd.start + if (data[tkhd.start].toInt() == 1) 20 else 12)
        inside.first("tref")?.let { tref ->
            boxes(data, tref.start, tref.end).first("chap")?.let { chap ->
                var i = chap.start
                while (i + 4 <= chap.end) {
                    chapters.add(data.int(i))
                    i += 4
                }
            }
        }
        val mdia = inside.first("mdia")?.let { boxes(data, it.start, it.end) } ?: return null
        val hdlr = mdia.first("hdlr") ?: return null
        val handler = String(data, hdlr.start + 8, 4, Charsets.ISO_8859_1)
        val minf = mdia.first("minf")?.let { boxes(data, it.start, it.end) } ?: return null
        val stbl = minf.first("stbl")?.let { boxes(data, it.start, it.end) } ?: return null
        val stsz = stbl.first("stsz") ?: return null
        val stsc = stbl.first("stsc") ?: return null
        val stco = stbl.first("stco")
        val offsets = stco ?: stbl.first("co64") ?: return null
        val fixed = data.int(stsz.start + 4)
        val samples = data.int(stsz.start + 8).toInt()
        val chunks = data.int(offsets.start + 4).toInt()
        if (samples <= 0 || chunks <= 0) return null
        val runs = data.int(stsc.start + 4).toInt()
        val ranges = ArrayList<LongRange>()
        var sample = 0
        var run = 0
        for (chunk in 1..chunks) {
            while (run + 1 < runs && data.int(stsc.start + 8 + (run + 1) * 12) <= chunk) run++
            val inChunk = data.int(stsc.start + 8 + run * 12 + 4).toInt()
            var bytes = 0L
            repeat(inChunk) {
                if (sample < samples) {
                    bytes += if (fixed != 0L) fixed else data.int(stsz.start + 12 + sample * 4)
                    sample++
                }
            }
            val offset = if (stco != null) data.int(offsets.start + 8 + (chunk - 1) * 4) else data.long(offsets.start + 8 + (chunk - 1) * 8)
            if (bytes > 0) ranges.add(offset until offset + bytes)
        }
        tracks.add(Mp4Track(id, handler, ranges))
    }
    return Mp4Index(tracks, chapters)
}

/** Sorts [ranges] and joins those closer than [gap] bytes. */
fun mergeRanges(ranges: List<LongRange>, gap: Long): List<LongRange> {
    val out = ArrayList<LongRange>()
    for (range in ranges.sortedBy { it.first }) {
        val last = out.lastOrNull()
        if (last != null && range.first - last.last <= gap) {
            out[out.lastIndex] = last.first..maxOf(last.last, range.last)
        } else {
            out.add(range)
        }
    }
    return out
}
