package com.krish.subextractor.core

/**
 * Turns the text detector's probability map into line boxes. Subtitles are horizontal,
 * so upright rectangles are enough and OpenCV is not needed.
 */
fun boxesFromMap(
    prob: FloatArray, width: Int, height: Int,
    threshold: Float = 0.2f, boxThreshold: Float = 0.45f, unclip: Float = 1.4f,
): List<Box> {
    val seen = BooleanArray(width * height)
    val stack = IntArray(width * height)
    val found = ArrayList<Box>()
    for (start in 0 until width * height) {
        if (seen[start] || prob[start] <= threshold) continue
        var size = 0
        stack[size++] = start
        seen[start] = true
        var l = width
        var t = height
        var r = 0
        var b = 0
        var sum = 0f
        var n = 0
        while (size > 0) {
            val i = stack[--size]
            val x = i % width
            val y = i / width
            l = minOf(l, x); r = maxOf(r, x + 1); t = minOf(t, y); b = maxOf(b, y + 1)
            sum += prob[i]; n++
            for (dy in -1..1) for (dx in -1..1) {
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until width || ny !in 0 until height) continue
                val j = ny * width + nx
                if (!seen[j] && prob[j] > threshold) {
                    seen[j] = true
                    stack[size++] = j
                }
            }
        }
        val w = r - l
        val h = b - t
        val score = sum / n
        if (w < 4 || h < 4 || score < boxThreshold) continue
        // The model predicts a shrunken core of each line; grow it back.
        val d = (w * h * unclip / (2 * (w + h))).toInt()
        found += Box(maxOf(0, l - d), maxOf(0, t - d), minOf(width, r + d), minOf(height, b + d), score)
    }
    return mergeLines(found)
}

/** Joins pieces that sit on the same text line, ordered top to bottom. */
fun mergeLines(boxes: List<Box>): List<Box> {
    val lines = ArrayList<Box>()
    for (box in boxes.sortedBy { it.top + it.bottom }) {
        val last = lines.lastOrNull()
        val overlap = if (last == null) 0 else minOf(last.bottom, box.bottom) - maxOf(last.top, box.top)
        if (last != null && overlap > minOf(last.height, box.height) / 2) {
            lines[lines.lastIndex] = Box(
                minOf(last.left, box.left), minOf(last.top, box.top),
                maxOf(last.right, box.right), maxOf(last.bottom, box.bottom),
                maxOf(last.score, box.score),
            )
        } else {
            lines += box
        }
    }
    return lines
}

/** Reads the character_dict list from a PaddleOCR inference.yml. */
fun parseDictionary(yml: String): List<String> {
    val out = ArrayList<String>()
    var inside = false
    for (raw in yml.lineSequence()) {
        val line = raw.trimEnd('\r')
        if (!inside) {
            inside = line.trim() == "character_dict:"
            continue
        }
        // Do not use trim() on the value: some characters are themselves Unicode spaces.
        val item = line.trimStart(' ')
        if (!item.startsWith("- ")) break
        var v = item.substring(2)
        if (v.length >= 2 && v.first() == '\'' && v.last() == '\'') {
            v = v.substring(1, v.length - 1).replace("''", "'")
        } else if (v.length >= 2 && v.first() == '"' && v.last() == '"') {
            v = unescape(v.substring(1, v.length - 1))
        }
        out += v
    }
    return out
}

private fun unescape(s: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < s.length) {
        if (s[i] != '\\' || i + 1 >= s.length) {
            out.append(s[i++])
            continue
        }
        val c = s[i + 1]
        i += 2
        val digits = when (c) { 'x' -> 2; 'u' -> 4; 'U' -> 8; else -> 0 }
        if (digits > 0 && i + digits <= s.length) {
            out.appendCodePoint(s.substring(i, i + digits).toInt(16))
            i += digits
        } else {
            out.append(when (c) { 't' -> '\t'; 'n' -> '\n'; else -> c })
        }
    }
    return out.toString()
}

data class Reading(val text: String, val confidence: Float)

/** Greedy CTC decoding. Class 0 is blank, then the dictionary, then a space. */
fun ctcDecode(probs: FloatArray, steps: Int, classes: Int, dictionary: List<String>): Reading {
    require(classes == dictionary.size + 1 || classes == dictionary.size + 2) { "Model has $classes classes, dictionary has ${dictionary.size}" }
    val text = StringBuilder()
    var sum = 0f
    var count = 0
    var previous = 0
    for (t in 0 until steps) {
        val from = t * classes
        var best = 0
        for (c in 1 until classes) if (probs[from + c] > probs[from + best]) best = c
        if (best != 0 && best != previous) {
            text.append(if (best > dictionary.size) " " else dictionary[best - 1])
            sum += probs[from + best]
            count++
        }
        previous = best
    }
    return Reading(text.toString().trim(), if (count == 0) 0f else sum / count)
}
