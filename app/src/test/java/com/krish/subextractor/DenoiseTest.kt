// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.core.Fft
import com.krish.subextractor.core.NoiseAnswer
import com.krish.subextractor.core.NoiseFilter
import com.krish.subextractor.core.NoiseNet
import com.krish.subextractor.core.noiseBands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class DenoiseTest {
    /** Says every frame is already clean, so the sound must come back unchanged. */
    private val clean = NoiseNet { _, _, frames ->
        NoiseAnswer(FloatArray(frames * 32) { 1f }, FloatArray(frames * 96 * 10), FloatArray(frames) { 40f })
    }

    @Test
    fun transformAndBack() {
        val re = DoubleArray(960) { sin(it * 0.37) + (it % 7) }
        val (a, b) = Fft(960).run(re, DoubleArray(960), false)
        assertEquals(re.sum(), a[0], 1e-6)
        val (back, _) = Fft(960).run(a, b, true)
        for (i in re.indices) assertEquals(re[i], back[i] / 960, 1e-9)
    }

    @Test
    fun bandsCoverEveryBin() {
        assertEquals(481, noiseBands().sum())
        assertEquals(32, noiseBands().size)
    }

    @Test
    fun cleanSoundSurvivesChunking() {
        val sound = ShortArray(70_000 * 2) { (8000 * sin(2 * PI * 440 * (it / 2) / 48000)).toInt().toShort() }
        val filter = NoiseFilter(2, clean, chunk = 24_000, overlap = 4_800)
        var out = ShortArray(0)
        for (from in sound.indices step 3_000) out += filter.feed(sound.copyOfRange(from, minOf(from + 3_000, sound.size)))
        out += filter.end()
        assertEquals(sound.size, out.size)
        assertTrue(sound.indices.all { abs(sound[it] - out[it]) <= 2 })
    }
}

class ShotsTest {
    @Test
    fun trackChoiceAndSizes() {
        val languages = listOf(listOf("jpn", "ja"), listOf("eng", "en-US"))
        assertEquals(0, com.krish.subextractor.core.subtitleChoice("", languages))
        assertEquals(1, com.krish.subextractor.core.subtitleChoice("2", languages))
        assertEquals(1, com.krish.subextractor.core.subtitleChoice("en", languages))
        assertEquals(null, com.krish.subextractor.core.subtitleChoice("fre", languages))
        assertEquals(3840 to 2160, com.krish.subextractor.core.upscaleSize(1920, 1080, 2160))
        assertEquals(3840 to 1600, com.krish.subextractor.core.upscaleSize(1920, 800, 2160))
        assertEquals(1440 to 2560, com.krish.subextractor.core.upscaleSize(1080, 1920, 1440))
        assertEquals(listOf(25L, 50L, 75L), com.krish.subextractor.core.shotTargets(100, 3))
    }
}
