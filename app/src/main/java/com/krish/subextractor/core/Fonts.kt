// SPDX-License-Identifier: GPL-2.0-or-later
// Makes a TrueType font smaller by emptying the outlines no subtitle uses. Glyph numbers stay the same.
package com.krish.subextractor.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Scripts that swap in other glyphs while shaping; their fonts are left whole. */
fun needsShaping(text: String) = text.any { it.code in 0x0590..0x109F || it.code in 0x1780..0x18AF || it.code in 0xFB1D..0xFEFF && it.code != 0xFEFF }

private class Table(val tag: String, val data: ByteArray)

/** Returns null when the font is not a plain TrueType font this can handle. */
fun subsetFont(font: ByteArray, text: String): ByteArray? = runCatching {
    val f = ByteBuffer.wrap(font)
    val version = f.getInt(0)
    if (version != 0x00010000 && version != 0x74727565) return null
    val count = f.getShort(4).toInt()
    val tables = (0 until count).map {
        val at = 12 + it * 16
        val offset = f.getInt(at + 8)
        Table(String(font, at, 4), font.copyOfRange(offset, offset + f.getInt(at + 12)))
    }
    fun table(tag: String) = tables.firstOrNull { it.tag == tag }?.data?.let { ByteBuffer.wrap(it) }
    val head = table("head") ?: return null
    val loca = table("loca") ?: return null
    val glyf = table("glyf") ?: return null
    val cmap = table("cmap") ?: return null
    val glyphs = table("maxp")!!.getShort(4).toInt() and 0xFFFF
    val long = head.getShort(50).toInt() == 1
    val offsets = IntArray(glyphs + 1) { if (long) loca.getInt(it * 4) else (loca.getShort(it * 2).toInt() and 0xFFFF) * 2 }

    fun u16(at: Int) = cmap.getShort(at).toInt() and 0xFFFF
    val wanted = text.codePoints().toArray().toMutableSet().apply { addAll(32..126) }
    val used = sortedSetOf(0)
    var mapped = false
    for (i in 0 until u16(2)) {
        val start = cmap.getInt(4 + i * 8 + 4)
        when (u16(start)) {
            4 -> {
                val segments = u16(start + 6) / 2
                val ends = start + 14
                val starts = ends + segments * 2 + 2
                val deltas = starts + segments * 2
                val ranges = deltas + segments * 2
                for (code in wanted) {
                    if (code > 0xFFFF) continue
                    val s = (0 until segments).firstOrNull { u16(ends + it * 2) >= code } ?: continue
                    val first = u16(starts + s * 2)
                    if (code < first) continue
                    val range = u16(ranges + s * 2)
                    val glyph = if (range == 0) (code + u16(deltas + s * 2)) and 0xFFFF else {
                        val raw = u16(ranges + s * 2 + range + (code - first) * 2)
                        if (raw == 0) 0 else (raw + u16(deltas + s * 2)) and 0xFFFF
                    }
                    used.add(glyph)
                }
                mapped = true
            }
            12 -> {
                for (g in 0 until cmap.getInt(start + 12)) {
                    val at = start + 16 + g * 12
                    val from = cmap.getInt(at)
                    val to = cmap.getInt(at + 4)
                    for (code in wanted) if (code in from..to) used.add(cmap.getInt(at + 8) + code - from)
                }
                mapped = true
            }
        }
    }
    if (!mapped) return null

    // Accented letters are often built from other glyphs, which must stay too.
    val queue = ArrayDeque(used.toList())
    while (queue.isNotEmpty()) {
        val g = queue.removeFirst()
        if (g >= glyphs || offsets[g + 1] - offsets[g] < 10) continue
        var at = offsets[g]
        if (glyf.getShort(at) >= 0) continue
        at += 10
        do {
            val flags = glyf.getShort(at).toInt() and 0xFFFF
            val part = glyf.getShort(at + 2).toInt() and 0xFFFF
            if (used.add(part)) queue.add(part)
            at += 4 + if (flags and 1 != 0) 4 else 2
            at += when {
                flags and 8 != 0 -> 2
                flags and 64 != 0 -> 4
                flags and 128 != 0 -> 8
                else -> 0
            }
        } while (flags and 32 != 0)
    }

    val newGlyf = ByteArrayOutputStream()
    val newLoca = ByteBuffer.allocate((glyphs + 1) * 4)
    val source = glyf.array()
    for (g in 0 until glyphs) {
        newLoca.putInt(g * 4, newGlyf.size())
        if (g in used) {
            newGlyf.write(source, offsets[g], offsets[g + 1] - offsets[g])
            while (newGlyf.size() % 4 != 0) newGlyf.write(0)
        }
    }
    newLoca.putInt(glyphs * 4, newGlyf.size())
    val newHead = head.array().copyOf()
    ByteBuffer.wrap(newHead).putShort(50, 1).putInt(8, 0)

    // A digital signature would no longer match.
    val written = tables.filter { it.tag != "DSIG" }.map {
        when (it.tag) {
            "glyf" -> Table(it.tag, newGlyf.toByteArray())
            "loca" -> Table(it.tag, newLoca.array())
            "head" -> Table(it.tag, newHead)
            else -> it
        }
    }
    fun sum(data: ByteArray): Int {
        var total = 0
        for (i in data.indices) total += (data[i].toInt() and 255) shl (24 - i % 4 * 8)
        return total
    }
    var offset = 12 + written.size * 16
    val start = ByteBuffer.allocate(offset)
    var power = 1
    var log = 0
    while (power * 2 <= written.size) {
        power *= 2
        log++
    }
    start.putInt(version).putShort(written.size.toShort()).putShort((power * 16).toShort())
        .putShort(log.toShort()).putShort((written.size * 16 - power * 16).toShort())
    for (t in written) {
        start.put(t.tag.toByteArray()).putInt(sum(t.data)).putInt(offset).putInt(t.data.size)
        offset += (t.data.size + 3) / 4 * 4
    }
    val out = ByteArrayOutputStream()
    out.write(start.array())
    var headAt = 0
    for (t in written) {
        if (t.tag == "head") headAt = out.size()
        out.write(t.data)
        while (out.size() % 4 != 0) out.write(0)
    }
    val bytes = out.toByteArray()
    ByteBuffer.wrap(bytes).putInt(headAt + 8, 0xB1B0AFBA.toInt() - sum(bytes))
    bytes
}.getOrNull()
