package com.krish.subextractor.core

import kotlin.math.abs

/** Packed 0xRRGGBB pixels, row by row. */
class RgbImage(val width: Int, val height: Int, val pixels: IntArray = IntArray(width * height)) {
    fun crop(b: Box): RgbImage {
        val out = RgbImage(b.width, b.height)
        for (y in 0 until b.height) {
            System.arraycopy(pixels, (b.top + y) * width + b.left, out.pixels, y * b.width, b.width)
        }
        return out
    }

    fun gray(): ByteArray = ByteArray(width * height) {
        val p = pixels[it]
        ((((p shr 16) and 255) * 77 + ((p shr 8) and 255) * 150 + (p and 255) * 29) shr 8).toByte()
    }

    fun resize(w: Int, h: Int): RgbImage {
        if (w == width && h == height) return this
        val out = RgbImage(w, h)
        val sx = width.toFloat() / w
        val sy = height.toFloat() / h
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, height - 1f)
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, height - 1)
            val wy = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, width - 1f)
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, width - 1)
                val wx = fx - x0
                val a = pixels[y0 * width + x0]
                val b = pixels[y0 * width + x1]
                val c = pixels[y1 * width + x0]
                val d = pixels[y1 * width + x1]
                var v = 0
                for (shift in intArrayOf(16, 8, 0)) {
                    val top = ((a shr shift) and 255) * (1 - wx) + ((b shr shift) and 255) * wx
                    val bot = ((c shr shift) and 255) * (1 - wx) + ((d shr shift) and 255) * wx
                    v = v or ((top * (1 - wy) + bot * wy + 0.5f).toInt() shl shift)
                }
                out.pixels[y * w + x] = v
            }
        }
        return out
    }
}

data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int, val score: Float = 1f) {
    val width get() = right - left
    val height get() = bottom - top
}

/** True if any 16x16 tile differs noticeably. A tile test notices a short new line in a wide band. */
fun changed(a: ByteArray, b: ByteArray, width: Int, height: Int, threshold: Int = 8): Boolean {
    val tile = 16
    var ty = 0
    while (ty < height) {
        var tx = 0
        while (tx < width) {
            var sum = 0
            var n = 0
            for (y in ty until minOf(ty + tile, height)) {
                for (x in tx until minOf(tx + tile, width)) {
                    val i = y * width + x
                    sum += abs((a[i].toInt() and 255) - (b[i].toInt() and 255))
                    n++
                }
            }
            if (sum > threshold * n) return true
            tx += tile
        }
        ty += tile
    }
    return false
}

/** Mean SSIM over 8x8 windows of two equal-sized grayscale images. */
fun ssim(a: ByteArray, b: ByteArray, width: Int, height: Int): Double {
    val c1 = 6.5025
    val c2 = 58.5225
    var total = 0.0
    var windows = 0
    var wy = 0
    while (wy < height) {
        var wx = 0
        while (wx < width) {
            var sa = 0.0
            var sb = 0.0
            var saa = 0.0
            var sbb = 0.0
            var sab = 0.0
            var n = 0
            for (y in wy until minOf(wy + 8, height)) {
                for (x in wx until minOf(wx + 8, width)) {
                    val p = (a[y * width + x].toInt() and 255).toDouble()
                    val q = (b[y * width + x].toInt() and 255).toDouble()
                    sa += p; sb += q; saa += p * p; sbb += q * q; sab += p * q; n++
                }
            }
            val ma = sa / n
            val mb = sb / n
            val va = saa / n - ma * ma
            val vb = sbb / n - mb * mb
            val cov = sab / n - ma * mb
            total += (2 * ma * mb + c1) * (2 * cov + c2) / ((ma * ma + mb * mb + c1) * (va + vb + c2))
            windows++
            wx += 8
        }
        wy += 8
    }
    return if (windows == 0) 0.0 else total / windows
}
