// SPDX-License-Identifier: GPL-2.0-or-later
// Reading only parts of a remote file: media headers and ZIP/TAR listings.
package com.krish.subextractor.core

import java.io.File
import java.io.RandomAccessFile

/** Reads [length] bytes at [offset]. It may return fewer bytes at the end of the file. */
fun interface RangeReader {
    fun read(offset: Long, length: Int): ByteArray
}

data class ArchiveEntry(
    val name: String,
    val size: Long,
    val packedSize: Long,
    /** ZIP: position of the local header. TAR: position of the file data. */
    val offset: Long,
    val zip: Boolean,
    val deflated: Boolean = false,
    /** Not null when this app cannot read the entry. */
    val blocked: String? = null,
)

const val HEAD_BYTES = 6 * 1024 * 1024
private const val TAIL_BYTES = 2 * 1024 * 1024
private const val WHOLE_BYTES = 12L * 1024 * 1024
private const val MOOV_LIMIT = 64L * 1024 * 1024
private const val STEP = 1024 * 1024
private const val MAX_ENTRIES = 500

private fun ByteArray.u8(at: Int) = this[at].toInt() and 0xff
private fun ByteArray.le16(at: Int) = u8(at) or (u8(at + 1) shl 8)
private fun ByteArray.le32(at: Int) = le16(at).toLong() or (le16(at + 2).toLong() shl 16)
private fun ByteArray.le64(at: Int) = le32(at) or (le32(at + 4) shl 32)
private fun ByteArray.be32(at: Int) = (u8(at).toLong() shl 24) or (u8(at + 1).toLong() shl 16) or
    (u8(at + 2).toLong() shl 8) or u8(at + 3).toLong()

private fun copyRange(reader: RangeReader, out: RandomAccessFile, offset: Long, length: Long) {
    var at = offset
    val end = offset + length
    while (at < end) {
        val bytes = reader.read(at, minOf(STEP.toLong(), end - at).toInt())
        if (bytes.isEmpty()) return
        out.seek(at)
        out.write(bytes)
        at += bytes.size
    }
}

/**
 * Writes a file as long as the remote one that holds only the parts a media parser needs.
 * The rest stays empty (sparse), so it takes almost no storage. [seekable] is false when
 * only the start of the file can be read.
 */
fun writeSample(reader: RangeReader, size: Long, out: File, seekable: Boolean = true) {
    RandomAccessFile(out, "rw").use { file ->
        file.setLength(size)
        if (size <= WHOLE_BYTES && seekable) {
            copyRange(reader, file, 0, size)
            return
        }
        if (!seekable) {
            // One request: this source can only be read from its start.
            file.write(reader.read(0, minOf(size, if (size <= WHOLE_BYTES) WHOLE_BYTES else HEAD_BYTES.toLong()).toInt()))
            return
        }
        val head = minOf(size, HEAD_BYTES.toLong())
        copyRange(reader, file, 0, head)
        if (size <= head) return
        val first = ByteArray(8)
        file.seek(0)
        file.readFully(first)
        if (String(first, 4, 4, Charsets.ISO_8859_1) == "ftyp") {
            copyMp4Index(reader, file, size)
        } else {
            val tail = minOf(size - head, TAIL_BYTES.toLong())
            copyRange(reader, file, size - tail, tail)
        }
    }
}

/** MP4 and MOV keep their track list in "moov", often after all the video data. */
private fun copyMp4Index(reader: RangeReader, file: RandomAccessFile, size: Long) {
    var at = 0L
    var boxes = 0
    while (at + 8 <= size && boxes++ < 64) {
        val header = reader.read(at, minOf(16L, size - at).toInt())
        if (header.size < 8) return
        var length = header.be32(0)
        if (length == 1L && header.size >= 16) length = (header.be32(8) shl 32) or header.be32(12)
        if (length == 0L) length = size - at
        if (length < 8 || length > size - at) return
        file.seek(at)
        file.write(header)
        if (String(header, 4, 4, Charsets.ISO_8859_1) == "moov") {
            copyRange(reader, file, at, minOf(length, MOOV_LIMIT))
        }
        at += length
    }
}

fun archiveKind(name: String): String? = when (name.substringAfterLast('.', "").lowercase()) {
    "zip" -> "zip"
    "tar" -> "tar"
    else -> null
}

fun listArchive(reader: RangeReader, size: Long, kind: String): List<ArchiveEntry> =
    if (kind == "zip") listZip(reader, size) else listTar(reader, size)

private fun listZip(reader: RangeReader, size: Long): List<ArchiveEntry> {
    val tailLength = minOf(size, 70_000L).toInt()
    val tailStart = size - tailLength
    val tail = reader.read(tailStart, tailLength)
    var end = tail.size - 22
    while (end >= 0 && tail.le32(end) != 0x06054b50L) end--
    require(end >= 0) { "This ZIP file has no index at its end." }
    var count = tail.le16(end + 10).toLong()
    var length = tail.le32(end + 12)
    var start = tail.le32(end + 16)
    if (end >= 20 && tail.le32(end - 20) == 0x07064b50L) {
        val record = reader.read(tail.le64(end - 12), 56)
        require(record.size >= 56 && record.le32(0) == 0x06064b50L) { "The ZIP64 index is damaged." }
        count = record.le64(32)
        length = record.le64(40)
        start = record.le64(48)
    }
    require(length in 0..(8L * 1024 * 1024) && start >= 0 && start + length <= size) { "The ZIP index is too large or damaged." }
    val index = reader.read(start, length.toInt())
    val entries = ArrayList<ArchiveEntry>()
    var at = 0
    var seen = 0L
    while (seen++ < count && entries.size < MAX_ENTRIES && at + 46 <= index.size && index.le32(at) == 0x02014b50L) {
        val flags = index.le16(at + 8)
        val method = index.le16(at + 10)
        var packed = index.le32(at + 20)
        var plain = index.le32(at + 24)
        val nameLength = index.le16(at + 28)
        val extraLength = index.le16(at + 30)
        val commentLength = index.le16(at + 32)
        var header = index.le32(at + 42)
        if (at + 46 + nameLength + extraLength > index.size) break
        val name = String(index, at + 46, nameLength, Charsets.UTF_8)
        var extra = at + 46 + nameLength
        val extraEnd = extra + extraLength
        while (extra + 4 <= extraEnd) {
            val id = index.le16(extra)
            val dataLength = index.le16(extra + 2)
            if (id == 1) {
                var field = extra + 4
                val fieldEnd = minOf(field + dataLength, extraEnd)
                if (plain == 0xffffffffL && field + 8 <= fieldEnd) { plain = index.le64(field); field += 8 }
                if (packed == 0xffffffffL && field + 8 <= fieldEnd) { packed = index.le64(field); field += 8 }
                if (header == 0xffffffffL && field + 8 <= fieldEnd) header = index.le64(field)
            }
            extra += 4 + dataLength
        }
        at += 46 + nameLength + extraLength + commentLength
        if (name.endsWith("/")) continue
        val blocked = when {
            flags and 1 != 0 -> "Password protected"
            method != 0 && method != 8 -> "Unsupported compression"
            else -> null
        }
        entries.add(ArchiveEntry(name, plain, packed, header, zip = true, deflated = method == 8, blocked = blocked))
    }
    return entries
}

/** Position of a ZIP entry's data, read from its local header. */
fun zipDataOffset(reader: RangeReader, entry: ArchiveEntry): Long {
    val header = reader.read(entry.offset, 30)
    require(header.size == 30 && header.le32(0) == 0x04034b50L) { "The ZIP entry header is damaged." }
    return entry.offset + 30 + header.le16(26) + header.le16(28)
}

private fun tarText(block: ByteArray, at: Int, length: Int): String {
    var end = at
    while (end < at + length && block[end] != 0.toByte()) end++
    return String(block, at, end - at, Charsets.UTF_8)
}

private fun tarNumber(block: ByteArray, at: Int, length: Int): Long {
    if (block.u8(at) and 0x80 != 0) {
        var value = (block.u8(at) and 0x7f).toLong()
        for (i in at + 1 until at + length) value = (value shl 8) or block.u8(i).toLong()
        return value
    }
    return tarText(block, at, length).trim().toLongOrNull(8) ?: 0L
}

private fun listTar(reader: RangeReader, size: Long): List<ArchiveEntry> {
    val entries = ArrayList<ArchiveEntry>()
    var at = 0L
    var longName: String? = null
    var headers = 0
    while (at + 512 <= size && entries.size < MAX_ENTRIES && headers++ < 1500) {
        val block = reader.read(at, 512)
        if (block.size < 512 || block[0] == 0.toByte()) break
        val length = tarNumber(block, 124, 12)
        val data = at + 512
        require(length >= 0 && length <= size - data) { "This TAR file is damaged or cut short." }
        when (block[156].toInt().toChar()) {
            'L' -> longName = String(reader.read(data, minOf(length, 4096L).toInt()), Charsets.UTF_8).trimEnd('\u0000')
            'x' -> {
                val text = String(reader.read(data, minOf(length, 65536L).toInt()), Charsets.UTF_8)
                longName = Regex("""\d+ path=([^\n]*)\n""").find(text)?.groupValues?.get(1) ?: longName
            }
            '0', '\u0000', '7' -> {
                val prefix = if (tarText(block, 257, 5) == "ustar") tarText(block, 345, 155) else ""
                val short = tarText(block, 0, 100)
                val name = longName ?: if (prefix.isEmpty()) short else "$prefix/$short"
                entries.add(ArchiveEntry(name, length, length, data, zip = false))
                longName = null
            }
            else -> longName = null
        }
        at = data + (length + 511) / 512 * 512
    }
    return entries
}
