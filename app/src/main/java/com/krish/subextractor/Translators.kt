package com.krish.subextractor

import com.krish.subextractor.core.polishTranslation
import android.content.SharedPreferences
import com.krish.subextractor.core.TranslateError
import com.krish.subextractor.core.Translated
import com.krish.subextractor.core.translateInGroups
import com.krish.subextractor.core.translateWithContext
import com.krish.subextractor.core.withRetry
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

val TARGETS = listOf(
    "" to "Off",
    "en" to "English",
    "hi" to "Hindi",
    "bn" to "Bengali",
    "es" to "Spanish",
    "fr" to "French",
    "de" to "German",
    "pt" to "Portuguese",
    "ru" to "Russian",
    "ar" to "Arabic",
    "id" to "Indonesian",
    "zh-CN" to "Chinese (Simplified)",
    "ja" to "Japanese",
    "ko" to "Korean",
)

const val DEFAULT_MODEL = "gemini-3.8-flash"
const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai"

data class TranslateSettings(
    val target: String = "",
    val ai: Boolean = false,
    val key: String = "",
    val model: String = DEFAULT_MODEL,
    val baseUrl: String = DEFAULT_BASE_URL,
    /** Lines of "word=replacement", applied before translating. */
    val glossary: String = "",
    /** A second reading of the AI draft. */
    val polish: Boolean = false,
) {
    val targetName: String get() = TARGETS.firstOrNull { it.first == target }?.second ?: target

    fun save(prefs: SharedPreferences) = prefs.edit()
        .putString("target", target).putBoolean("ai", ai).putString("apiKey", key)
        .putString("model", model).putString("baseUrl", baseUrl).putBoolean("polish", polish).apply()

    companion object {
        fun load(prefs: SharedPreferences) = TranslateSettings(
            prefs.getString("target", "")!!,
            prefs.getBoolean("ai", false),
            prefs.getString("apiKey", "")!!,
            prefs.getString("model", DEFAULT_MODEL)!!,
            prefs.getString("baseUrl", DEFAULT_BASE_URL)!!,
            prefs.getString("glossary", "")!!,
            prefs.getBoolean("polish", false),
        )
    }
}

private fun post(url: String, contentType: String, body: String, key: String? = null): String {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.requestMethod = "POST"
        connection.connectTimeout = 20_000
        connection.readTimeout = 120_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", contentType)
        if (key != null) connection.setRequestProperty("Authorization", "Bearer $key")
        connection.outputStream.use { it.write(body.toByteArray()) }
        val code = connection.responseCode
        if (code !in 200..299) {
            val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val message = Regex("\"message\"\\s*:\\s*\"([^\"]{1,160})").find(detail)?.groupValues?.get(1)
            val wait = (connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 0L) * 1000
            throw TranslateError("Error $code${message?.let { ": $it" } ?: ""}", code == 429 || code >= 500, wait)
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    } catch (e: IOException) {
        throw TranslateError("Network error: ${e.message ?: e.javaClass.simpleName}", retry = true)
    } finally {
        connection.disconnect()
    }
}

/** Any OpenAI-compatible chat service; Gemini's by default. */
internal fun askModel(settings: TranslateSettings, prompt: String): String {
    val request = JSONObject()
        .put("model", settings.model.trim())
        .put(
            "messages",
            JSONArray()
                .put(JSONObject().put("role", "system").put("content", "You are a professional subtitle translator."))
                .put(JSONObject().put("role", "user").put("content", prompt)),
        )
    val reply = post(
        settings.baseUrl.trim().trimEnd('/') + "/chat/completions",
        "application/json", request.toString(), settings.key.trim(),
    )
    return runCatching {
        JSONObject(reply).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }.getOrElse { throw TranslateError("Unexpected reply from the translation service") }
}

/** Google's unofficial free endpoint: no key. */
private fun askGoogle(text: String, target: String): String {
    val reply = post(
        "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$target&dt=t",
        "application/x-www-form-urlencoded", "q=" + URLEncoder.encode(text, "UTF-8"),
    )
    return runCatching {
        val parts = JSONArray(reply).getJSONArray(0)
        (0 until parts.length()).joinToString("") { parts.getJSONArray(it).getString(0) }
    }.getOrElse { throw TranslateError("Unexpected reply from Google Translate") }
}

fun translate(
    input: List<String>,
    source: String,
    settings: TranslateSettings,
    cancelled: () -> Boolean,
    progress: (Int) -> Unit,
): Translated {
    // Fixed names are put in first, so every episode spells them the same way.
    val glossary = com.krish.subextractor.core.parseGlossary(settings.glossary)
    val lines = if (glossary.isEmpty()) input else input.map { com.krish.subextractor.core.applyGlossary(it, glossary) }
    // Lines you corrected before are used as they are; only the rest are sent.
    val known = lines.map { TranslationMemory.find(settings.target, it) }
    if (known.all { it == null }) return ask(lines, source, settings, cancelled, progress)
    val rest = lines.filterIndexed { i, _ -> known[i] == null }
    val done = if (rest.isEmpty()) Translated(emptyList(), 0) else ask(rest, source, settings, cancelled, progress)
    var next = 0
    return Translated(known.map { it ?: done.lines.getOrElse(next++) { "" } }, done.failed)
}

private fun ask(
    lines: List<String>,
    source: String,
    settings: TranslateSettings,
    cancelled: () -> Boolean,
    progress: (Int) -> Unit,
): Translated {
    if (settings.ai) {
        if (settings.key.isBlank()) throw TranslateError("Add an API key first")
        // With a second pass, each one fills half of the progress bar.
        val share = if (settings.polish) 2 else 1
        val draft = translateWithContext(lines, source, settings.targetName, { askModel(settings, it) }, cancelled, progress = { progress(it / share) })
        if (!settings.polish || cancelled()) return draft
        val better = polishTranslation(
            lines, draft.lines, settings.targetName, settings.glossary, { askModel(settings, it) }, cancelled,
            progress = { progress((lines.size + it) / 2) },
        )
        return Translated(better, draft.failed)
    }
    val out = translateInGroups(
        lines,
        { text -> withRetry(cancelled, { Thread.sleep(it) }, attempts = 4) { askGoogle(text, settings.target) } },
        cancelled, progress,
    )
    return Translated(out, 0)
}
