// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import android.content.Context
import android.net.Uri
import com.krish.subextractor.core.Cleaned
import com.krish.subextractor.core.RgbImage
import com.krish.subextractor.core.Tracker
import com.krish.subextractor.core.cleanUp
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private class Sample(val time: Long, val image: RgbImage?, val duration: Long)

/** [pieces] counts the readings before repeats were joined. */
class Hardsubs(val result: Cleaned, val pieces: Int)

/** Reads the burned-in subtitles of a video. Returns null when [cancelled]. */
fun readHardsubs(
    context: Context, uri: Uri, top: Float, bottom: Float, stepMs: Long,
    cancelled: () -> Boolean, onProgress: (fraction: Float, found: Int) -> Unit,
): Hardsubs? {
    OnnxOcr(context).use { ocr ->
        val tracker = Tracker(ocr)
        // The video is read on this thread and the text on another, so neither waits for the other.
        val frames = ArrayBlockingQueue<Sample>(4)
        val failure = AtomicReference<Throwable?>()
        val reader = thread {
            try {
                var shown = 0L
                while (true) {
                    val sample = frames.take()
                    val image = sample.image ?: break
                    if (cancelled()) continue
                    tracker.feed(sample.time, image)
                    if (System.currentTimeMillis() - shown > 500) {
                        shown = System.currentTimeMillis()
                        val part = if (sample.duration > 0) (sample.time.toFloat() / sample.duration).coerceIn(0f, 1f) else 0f
                        onProgress(part, cleanUp(tracker.cues).cues.size)
                    }
                }
            } catch (e: Throwable) {
                failure.set(e)
                while (frames.take().image != null) Unit // lets the decoder finish
            }
        }
        val end = try {
            decodeBand(context, uri, top, bottom, stepMs, { cancelled() || failure.get() != null }) { time, frame, duration ->
                frames.put(Sample(time, frame, duration))
            }
        } finally {
            frames.put(Sample(0L, null, 0L))
            reader.join()
        }
        failure.get()?.let { throw it }
        if (cancelled()) return null
        tracker.finish(end + stepMs)
        return Hardsubs(cleanUp(tracker.cues), tracker.cues.size)
    }
}
