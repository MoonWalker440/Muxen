package com.krish.subextractor.core

private fun isHangul(c: Char) = c in '\uAC00'..'\uD7A3' || c in '\u1100'..'\u11FF' || c in '\u3130'..'\u318F'
private fun isKana(c: Char) = c in '\u3041'..'\u30FA'
private fun isHan(c: Char) = c in '\u3400'..'\u9FFF'

private fun mostlyHangul(text: String): Boolean {
    val letters = text.count { it.isLetter() }
    return letters > 0 && text.count(::isHangul) * 2 >= letters
}

/** Names the language of the finished subtitles from the characters in them. */
fun languageOf(text: String): String {
    val hangul = text.count(::isHangul)
    val kana = text.count(::isKana)
    val han = text.count(::isHan)
    return when {
        hangul > han + kana && hangul > 0 -> "Korean"
        kana > 0 && kana * 10 >= han -> "Japanese"
        han > 0 -> "Chinese"
        else -> "English / Latin"
    }
}

/**
 * Tries both recognition models on each line and keeps the better reading. After eight
 * lines that nearly all agree, only that model is used for the rest of the video.
 */
class AutoReader(
    private val main: (RgbImage) -> Reading,
    private val korean: (RgbImage) -> Reading,
) {
    private val votes = ArrayList<Boolean>() // true = Korean
    private var locked: Boolean? = null

    fun read(line: RgbImage): Reading {
        locked?.let { return if (it) korean(line) else main(line) }
        val a = main(line)
        val b = korean(line)
        val useKorean = mostlyHangul(b.text) && b.confidence >= a.confidence
        val best = if (useKorean) b else a
        if (best.confidence >= 0.8f && best.text.length >= 2) {
            votes += useKorean
            val recent = votes.takeLast(8)
            if (recent.size == 8) {
                val count = recent.count { it }
                if (count >= 7) locked = true else if (count <= 1) locked = false
            }
        }
        return best
    }
}
