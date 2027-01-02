package com.krish.subextractor.core

/*
 * Context-aware subtitle translation for language models. The design follows
 * rockbenben/subtitle-translator (MIT): timings never leave the phone, every line
 * carries a number, neighbouring lines are sent for context only, and lines that
 * do not come back cleanly are asked again in smaller groups.
 */

/** [retry] is true for errors that may pass if the request is sent again later. */
class TranslateError(message: String, val retry: Boolean = false, val waitMs: Long = 0) : Exception(message)

data class Translated(val lines: List<String>, val failed: Int)

private val TAGGED = Regex("""\[TRANSLATE_(\d+)]([\s\S]*?)\[/TRANSLATE_\1]""")

fun buildPrompt(lines: List<String>, from: Int, to: Int, source: String, target: String, context: Int = 3): String {
    val count = to - from
    val body = buildString {
        for (i in maxOf(0, from - context) until from) append("[CONTEXT]").append(lines[i]).append("[/CONTEXT]\n")
        for (i in from until to) {
            val n = i - from
            append("[TRANSLATE_").append(n).append(']').append(lines[i]).append("[/TRANSLATE_").append(n).append("]\n")
        }
        for (i in to until minOf(lines.size, to + context)) append("[CONTEXT]").append(lines[i]).append("[/CONTEXT]\n")
    }
    return """Translate these $source video subtitles into $target.
The text was read from the video by OCR, so fix obvious recognition mistakes from context.
Translate only the lines inside [TRANSLATE_X] tags. [CONTEXT] lines are there for understanding only.
Reply with all $count tagged lines, numbered 0 to ${count - 1}, as [TRANSLATE_X]translation[/TRANSLATE_X].
Never merge or split lines, even when a sentence runs across several of them. Add nothing else.

$body"""
}

/** Returns one entry per requested line; null where the reply cannot be trusted. */
fun parseReply(reply: String, count: Int): List<String?> {
    val out = arrayOfNulls<String>(count)
    var past = false
    for (match in TAGGED.findAll(reply)) {
        val n = match.groupValues[1].toIntOrNull() ?: continue
        val text = match.groupValues[2].trim()
        if (n in 0 until count) {
            if (out[n] == null && text.isNotEmpty()) out[n] = text
        } else if (n == count) {
            past = true
        }
    }
    // Numbered from 1 instead of 0: every line would sit one timing late.
    if (count > 1 && past && out[0] == null) return List(count) { null }
    // A missing line often means its text was merged into the line before it.
    val missing = out.map { it == null }
    for (i in 1 until count) if (missing[i]) out[i - 1] = null
    return out.toList()
}

fun <T> withRetry(cancelled: () -> Boolean, sleep: (Long) -> Unit, attempts: Int = 5, call: () -> T): T {
    var attempt = 1
    while (true) {
        try {
            return call()
        } catch (e: TranslateError) {
            if (!e.retry || attempt >= attempts) throw e
            var left = if (e.waitMs > 0) e.waitMs.coerceAtMost(60_000) else 4_000L * attempt
            while (left > 0 && !cancelled()) {
                sleep(minOf(left, 500))
                left -= 500
            }
            if (cancelled()) throw e
            attempt++
        }
    }
}

fun translateWithContext(
    lines: List<String>,
    source: String,
    target: String,
    ask: (String) -> String,
    cancelled: () -> Boolean = { false },
    sleep: (Long) -> Unit = { Thread.sleep(it) },
    progress: (Int) -> Unit = {},
    batch: Int = 20,
): Translated {
    val out = arrayOfNulls<String>(lines.size)
    var failed = 0
    var start = 0
    while (start < lines.size && !cancelled()) {
        val end = minOf(start + batch, lines.size)
        for (size in listOf(batch, 5, 1)) {
            var i = start
            while (i < end && !cancelled()) {
                if (out[i] != null) {
                    i++
                    continue
                }
                var j = i + 1
                while (j < end && j - i < size && out[j] == null) j++
                val reply = withRetry(cancelled, sleep) { ask(buildPrompt(lines, i, j, source, target)) }
                parseReply(reply, j - i).forEachIndexed { n, text -> if (text != null) out[i + n] = text }
                i = j
            }
        }
        failed += (start until end).count { out[it] == null }
        if (!cancelled() && (0 until end).all { out[it] == null }) {
            throw TranslateError("The model's replies could not be read. Try another model.")
        }
        start = end
        progress(end)
    }
    return Translated(lines.indices.map { out[it] ?: lines[it] }, failed)
}

/** Formatting a line must keep: ASS blocks and markup tags. */
private val FORMATTING = Regex("""\{[^{}]*\}|<[^<>]*>|\\[Nnh]""")

private fun formatting(line: String) = FORMATTING.findAll(line).map { it.value }.sorted().toList()

/**
 * A second reading of a finished draft, with the neighbouring lines and fixed names, to mend pronouns,
 * honorifics and tense. A line keeps its draft when the reply is unclear, fails, or loses formatting.
 */
fun polishTranslation(
    source: List<String>,
    draft: List<String>,
    target: String,
    glossary: String,
    ask: (String) -> String,
    cancelled: () -> Boolean = { false },
    sleep: (Long) -> Unit = { Thread.sleep(it) },
    progress: (Int) -> Unit = {},
    batch: Int = 20,
): List<String> {
    val out = draft.toMutableList()
    var start = 0
    while (start < source.size && !cancelled()) {
        val end = minOf(start + batch, source.size)
        val body = buildString {
            for (i in maxOf(0, start - 3) until start) append("[CONTEXT]").append(out[i]).append("[/CONTEXT]\n")
            for (i in start until end) {
                append("[SOURCE_").append(i - start).append(']').append(source[i]).append("[/SOURCE_").append(i - start).append("]\n")
                append("[TRANSLATE_").append(i - start).append(']').append(draft[i]).append("[/TRANSLATE_").append(i - start).append("]\n")
            }
        }
        val names = if (glossary.isBlank()) "" else "Spell these names this way (original=wanted):\n${glossary.trim()}\n"
        val prompt = """Below are video subtitles with a draft translation into $target.
Improve the draft: fix pronouns, honorifics, tense and names so the lines agree with each other.
Keep every tag such as {\an8}, <i> or \N exactly. Leave a good line as it is.
Reply with all ${end - start} lines, numbered 0 to ${end - start - 1}, as [TRANSLATE_X]text[/TRANSLATE_X]. Add nothing else.
$names
$body"""
        val reply = try {
            parseReply(withRetry(cancelled, sleep) { ask(prompt) }, end - start)
        } catch (e: TranslateError) {
            emptyList()
        }
        reply.forEachIndexed { n, text ->
            if (text != null && formatting(text) == formatting(draft[start + n])) out[start + n] = text
        }
        start = end
        progress(end)
    }
    return out
}

/**
 * For services without context tags: sends several subtitles at once, one per line. A group
 * whose reply does not have the same number of lines is asked again one by one.
 */
fun translateInGroups(
    lines: List<String>,
    ask: (String) -> String,
    cancelled: () -> Boolean = { false },
    progress: (Int) -> Unit = {},
): List<String> {
    val flat = lines.map { it.replace('\n', ' ') }
    val out = ArrayList<String>(lines.size)
    var start = 0
    while (start < flat.size && !cancelled()) {
        var end = start + 1
        var length = flat[start].length
        while (end < flat.size && end - start < 40 && length + flat[end].length < 1500) length += flat[end++].length
        val reply = ask(flat.subList(start, end).joinToString("\n")).trimEnd('\n').split('\n')
        if (reply.size == end - start) {
            out += reply.map { it.trim() }
        } else {
            for (i in start until end) {
                if (cancelled()) break
                out += ask(flat[i])
            }
        }
        start = end
        progress(out.size)
    }
    return out + lines.drop(out.size)
}
