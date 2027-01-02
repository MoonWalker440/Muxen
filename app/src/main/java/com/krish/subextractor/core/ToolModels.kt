// SPDX-License-Identifier: GPL-2.0-or-later
// How tools are grouped, badged and offered for a chosen file. Plain data, so it is tested on its own.
package com.krish.subextractor.core

enum class Hub(val title: String, val line: String) {
    MUX("Muxing and tracks", "Batch, fonts, chapters"),
    SUBTITLES("Subtitles", "OCR, translation, ASS/SRT"),
    VIDEO("Video and encoding", "Trim, target size, burn-in"),
    AUDIO("Audio and sync", "Delay finder, loudness"),
    LINKS("Links and sharing", "GoFile, Pixeldrain, Telegram"),
    CHECKS("Checks and reports", "MediaInfo, integrity, compare"),
}

/** "2m 10s left", from how far a job has come since it was first seen. Empty until that can be told. */
fun timeLeft(elapsedMs: Long, from: Float, now: Float): String {
    if (elapsedMs < 3_000 || now - from < 0.005f) return ""
    val seconds = (elapsedMs * (1f - now) / (now - from) / 1000).toLong()
    return when {
        seconds >= 3600 -> "${seconds / 3600}h ${seconds % 3600 / 60}m left"
        seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s left"
        else -> "${seconds}s left"
    }
}

private val HUB_IDS = mapOf(
    Hub.MUX to "preset fonts check rename table copysetup mp4 bluray scenes titles command editions skips append tags nfo splitsize release trim join season server unpack",
    Hub.SUBTITLES to "clean dual glossary pgs snap studio styles transcribe proof sidebyside signs subconvert fontsmall speechsnap subdiff crosstime sync fps translatesub",
    Hub.VIDEO to "samples compress burn encode exact sdr rotate seasonclean gif speed shots play guard estimate",
    Hub.AUDIO to "audio delay delaylive silence levels drift spectrum",
    Hub.LINKS to "upload streamremux feed drive",
    Hub.CHECKS to "mediainfo checksum compare damage bitrate frames score compat lint upgrade dupes",
).flatMap { (hub, ids) -> ids.split(' ').map { it to hub } }.toMap()

/** Every tool lands somewhere: an id that is not listed counts as muxing. */
fun hubOf(id: String): Hub = HUB_IDS[id] ?: Hub.MUX

private val HEAVY = "burn encode compress exact sdr rotate speed gif audio levels silence seasonclean transcribe pgs score".split(' ').toSet()
private val ONLINE = "upload titles transcribe proof streamremux feed drive server translatesub".split(' ').toSet()

/** Re-encodes or works through the whole picture or sound, so it takes a while. */
fun isHeavy(id: String) = id in HEAVY

fun needsInternet(id: String) = id in ONLINE

enum class FileType { VIDEO, SUBTITLE, AUDIO, OTHER }

fun fileType(name: String): FileType = when (name.substringAfterLast('.', "").lowercase()) {
    "mkv", "mp4", "m4v", "mov", "webm", "avi", "ts", "m2ts", "flv", "wmv", "mpg" -> FileType.VIDEO
    "srt", "ass", "ssa", "vtt", "sup", "sub", "idx" -> FileType.SUBTITLE
    "mka", "m4a", "aac", "mp3", "flac", "opus", "ogg", "wav", "ac3", "eac3", "dts", "thd" -> FileType.AUDIO
    else -> FileType.OTHER
}

/** One-tap actions for a chosen file: a tool id, or a screen written as "@name". */
fun quickActions(type: FileType): List<String> = when (type) {
    FileType.VIDEO -> listOf("@inspect", "@mux", "@subs", "encode", "compress", "trim", "audio", "upload")
    FileType.SUBTITLE -> listOf("studio", "styles", "clean", "dual", "sync", "subconvert", "fontsmall")
    FileType.AUDIO -> listOf("@inspect", "@mux", "audio", "upload")
    FileType.OTHER -> listOf("@inspect", "@mux", "checksum", "upload")
}

/**
 * The settings a tool page folds away. Files and the first [keep] other settings stay in view, a setting
 * that depends on a switch goes where the switch is, and nothing is folded for only one or two settings.
 */
fun advancedKeys(keys: List<String>, files: Set<String>, showIf: Map<String, String>, keep: Int = 3): Set<String> {
    val shown = keys.filter { it !in files && it !in showIf }.take(keep).toSet()
    val folded = keys.filter { it !in files && it !in shown && (showIf[it] == null || showIf[it] !in shown) }.toSet()
    return if (folded.size < 3) emptySet() else folded
}
