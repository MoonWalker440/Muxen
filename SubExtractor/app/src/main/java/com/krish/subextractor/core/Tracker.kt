package com.krish.subextractor.core

import kotlin.math.abs

interface Ocr {
    fun detect(frame: RgbImage): List<Box>
    fun recognize(line: RgbImage): Reading
}

/**
 * Follows VideOCR's idea: skip unchanged frames, find text before reading it, group the
 * frames that show the same line, and read only the best few of each group.
 */
class Tracker(private val ocr: Ocr, private val minConfidence: Float = 0.6f) {
    private class Sample(val score: Float, val lines: List<RgbImage>)
    private class Segment(val start: Long, val boxes: List<Box>, val reference: List<ByteArray>) {
        val samples = ArrayList<Sample>()
    }

    private var lastGray: ByteArray? = null
    private var segment: Segment? = null
    val cues = ArrayList<Cue>()

    fun feed(timeMs: Long, frame: RgbImage) {
        val gray = frame.gray()
        val before = lastGray
        if (before != null && before.size == gray.size && !changed(before, gray, frame.width, frame.height)) return
        lastGray = gray

        val boxes = ocr.detect(frame)
        if (boxes.isEmpty()) {
            close(timeMs)
            return
        }
        val current = segment
        if (current != null && sameText(current, frame, boxes)) {
            add(current, frame, current.boxes, boxes)
        } else {
            close(timeMs)
            val next = Segment(timeMs, boxes, boxes.map { frame.crop(it).gray() })
            add(next, frame, boxes, boxes)
            segment = next
        }
    }

    fun finish(endMs: Long) = close(endMs)

    private fun sameText(s: Segment, frame: RgbImage, boxes: List<Box>): Boolean {
        if (s.boxes.size != boxes.size) return false
        return s.boxes.indices.all { i ->
            val a = s.boxes[i]
            val b = boxes[i]
            val slack = maxOf(8, a.height / 3)
            abs(a.left - b.left) <= slack && abs(a.right - b.right) <= slack &&
                abs(a.top - b.top) <= slack && abs(a.bottom - b.bottom) <= slack &&
                ssim(s.reference[i], frame.crop(a).gray(), a.width, a.height) > 0.85
        }
    }

    private fun add(s: Segment, frame: RgbImage, crop: List<Box>, detected: List<Box>) {
        val score = detected.map { it.score }.average().toFloat()
        if (s.samples.size == 3 && score <= s.samples.minOf { it.score }) return
        s.samples += Sample(score, crop.map { frame.crop(it) })
        if (s.samples.size > 3) s.samples.remove(s.samples.minBy { it.score })
    }

    private fun close(endMs: Long) {
        val s = segment ?: return
        segment = null
        val readings = s.samples.map { sample ->
            val lines = sample.lines.map { ocr.recognize(it) }
                .filter { it.confidence >= minConfidence && it.text.isNotBlank() }
            Reading(
                lines.joinToString("\n") { it.text },
                if (lines.isEmpty()) 0f else lines.map { it.confidence }.average().toFloat(),
            )
        }.filter { it.text.isNotEmpty() }
        if (readings.isEmpty()) return
        // Most frequent reading wins; confidence breaks ties.
        val best = readings.groupBy { it.text }.values.maxWith(
            compareBy<List<Reading>> { it.size }.thenBy { g -> g.maxOf { it.confidence } },
        )
        cues += Cue(s.start, endMs, best.first().text, best.maxOf { it.confidence })
    }
}
