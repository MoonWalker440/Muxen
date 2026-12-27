package com.krish.subextractor.core

import kotlin.math.abs

/** One plane of a picture (brightness or colour), row by row. */
class Plane(val width: Int, val height: Int, val data: ByteArray = ByteArray(width * height)) {
    fun at(i: Int) = data[i].toInt() and 255
}

/**
 * Which pixels of the brightness plane belong to the letters inside [boxes]. Subtitle letters
 * are bright, usually with a dark edge, so the bright pixels are taken and then grown to cover
 * the edge. When that picks almost nothing or almost everything, the whole box is used.
 */
fun textMask(luma: Plane, boxes: List<Box>): BooleanArray {
    val w = luma.width
    val h = luma.height
    val mask = BooleanArray(w * h)
    for (box in boxes) {
        val pad = maxOf(3, box.height / 8)
        val l = maxOf(0, box.left - pad)
        val t = maxOf(0, box.top - pad)
        val r = minOf(w, box.right + pad)
        val b = minOf(h, box.bottom + pad)
        if (r <= l || b <= t) continue
        var peak = 0
        for (y in t until b) for (x in l until r) peak = maxOf(peak, luma.at(y * w + x))
        val limit = maxOf(150, peak - 60)
        var bright = 0
        for (y in t until b) for (x in l until r) if (luma.at(y * w + x) >= limit) bright++
        val share = bright.toFloat() / ((r - l) * (b - t))
        if (share < 0.03f || share > 0.55f) {
            for (y in t until b) mask.fill(true, y * w + l, y * w + r)
            continue
        }
        val grow = maxOf(2, box.height / 10)
        for (y in t until b) for (x in l until r) {
            if (luma.at(y * w + x) < limit) continue
            for (yy in maxOf(0, y - grow)..minOf(h - 1, y + grow)) {
                mask.fill(true, yy * w + maxOf(0, x - grow), yy * w + minOf(w, x + grow + 1))
            }
        }
    }
    return mask
}

/** The mask for a colour plane of half the size: set when any of its four pixels is set. */
fun halfMask(mask: BooleanArray, width: Int, height: Int): BooleanArray {
    val hw = width / 2
    val out = BooleanArray(hw * (height / 2))
    for (y in 0 until height / 2) for (x in 0 until hw) {
        val i = 2 * y * width + 2 * x
        out[y * hw + x] = mask[i] || mask[i + 1] || mask[i + width] || mask[i + width + 1]
    }
    return out
}

/**
 * Fills the masked pixels from their surroundings: the picture is shrunk until the hole is gone,
 * then the holes are filled from each smaller copy on the way back up. Unmasked pixels are kept.
 */
fun fillHoles(plane: Plane, mask: BooleanArray) {
    val w = plane.width
    val h = plane.height
    if (w <= 1 && h <= 1) return
    if (mask.none { it }) return
    val sw = (w + 1) / 2
    val sh = (h + 1) / 2
    val small = Plane(sw, sh)
    val smallMask = BooleanArray(sw * sh)
    for (y in 0 until sh) for (x in 0 until sw) {
        var sum = 0
        var n = 0
        for (yy in 2 * y until minOf(h, 2 * y + 2)) for (xx in 2 * x until minOf(w, 2 * x + 2)) {
            val i = yy * w + xx
            if (!mask[i]) {
                sum += plane.at(i)
                n++
            }
        }
        if (n == 0) smallMask[y * sw + x] = true else small.data[y * sw + x] = (sum / n).toByte()
    }
    if (smallMask.all { it }) return // nothing to copy from
    fillHoles(small, smallMask)
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        if (!mask[i]) continue
        val fx = (x / 2f - 0.25f).coerceIn(0f, sw - 1f)
        val fy = (y / 2f - 0.25f).coerceIn(0f, sh - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = minOf(sw - 1, x0 + 1)
        val y1 = minOf(sh - 1, y0 + 1)
        val wx = fx - x0
        val wy = fy - y0
        val top = small.at(y0 * sw + x0) * (1 - wx) + small.at(y0 * sw + x1) * wx
        val bottom = small.at(y1 * sw + x0) * (1 - wx) + small.at(y1 * sw + x1) * wx
        plane.data[i] = (top * (1 - wy) + bottom * wy + 0.5f).toInt().toByte()
    }
}

/**
 * Removes letters from the subtitle area, frame after frame. It remembers the last background seen
 * at every pixel and puts it back while the picture around the letters has not changed. When it has
 * changed (moving camera, new scene) the gap is filled from its surroundings instead.
 */
class Eraser(private val width: Int, private val height: Int) {
    private val plate = Array(3) { i -> if (i == 0) Plane(width, height) else Plane(width / 2, height / 2) }
    private val known = Array(3) { i -> BooleanArray(plate[i].data.size) }

    /** Changes [y], [u] and [v] in place. */
    fun erase(y: Plane, u: Plane, v: Plane, boxes: List<Box>) {
        val mask = textMask(y, boxes)
        val half = halfMask(mask, width, height)
        val same = backgroundUnchanged(y, mask, boxes)
        arrayOf(y, u, v).forEachIndexed { n, plane ->
            val hole = if (n == 0) mask else half
            val old = plate[n]
            val seen = known[n]
            val left = BooleanArray(hole.size)
            for (i in hole.indices) {
                if (!hole[i]) {
                    old.data[i] = plane.data[i]
                    seen[i] = true
                } else if (same && seen[i]) {
                    plane.data[i] = old.data[i]
                } else {
                    left[i] = true
                    // The picture moved, so what was remembered here is out of date.
                    if (!same) seen[i] = false
                }
            }
            fillHoles(plane, left)
        }
    }

    /** Compares the unmasked pixels in and around the boxes with the remembered ones. */
    private fun backgroundUnchanged(y: Plane, mask: BooleanArray, boxes: List<Box>): Boolean {
        var difference = 0L
        var count = 0
        for (box in boxes) {
            val margin = maxOf(8, box.height / 2)
            for (yy in maxOf(0, box.top - margin) until minOf(height, box.bottom + margin) step 2) {
                for (xx in maxOf(0, box.left - margin) until minOf(width, box.right + margin) step 2) {
                    val i = yy * width + xx
                    if (mask[i] || !known[0][i]) continue
                    difference += abs(y.at(i) - plate[0].at(i))
                    count++
                }
            }
        }
        return count > 50 && difference < 6L * count
    }
}
