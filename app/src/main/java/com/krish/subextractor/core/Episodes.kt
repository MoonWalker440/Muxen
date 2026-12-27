// SPDX-License-Identifier: GPL-2.0-or-later
// Pairs episode videos with their subtitle files by name.
package com.krish.subextractor.core

data class Episode(val season: Int?, val number: Int)

private val SUBTITLE_TYPES = setOf("srt", "ass", "ssa", "vtt", "sup")
private val VIDEO_TYPES = setOf("mkv", "mp4", "webm", "mov", "avi", "ts", "m4v", "m2ts")

fun isSubtitleName(name: String) = name.substringAfterLast('.', "").lowercase() in SUBTITLE_TYPES
fun isVideoName(name: String) = name.substringAfterLast('.', "").lowercase() in VIDEO_TYPES

private val SEASON_EPISODE = Regex("""(?i)(?<![a-z])s(\d{1,2})[ ._-]*e(\d{1,4})""")
private val CROSS = Regex("""(?<![\dx])(\d{1,2})x(\d{2,3})(?!\d)""")
private val WORD = Regex("""(?i)(?<![a-z])(?:episode|ep|e)[ ._-]*(\d{1,4})(?!\d)""")
private val CHINESE = Regex("""第\s*(\d{1,4})\s*[话話集]""")
// Numbers that describe the picture or sound, not the episode.
private val NOISE = Regex("""(?i)\[[0-9a-f]{8}]|(?<![a-z0-9])(?:\d{3,4}[pi]|\d{3,4}x\d{3,4}|[hx]\.?26[45]|10-?bit|8-?bit|[257]\.1|(?:19|20)\d\d|v\d)(?![a-z0-9])""")
private val NUMBER = Regex("""(?<![a-zA-Z\d])(\d{1,4})(?![a-zA-Z\d])""")

fun episodeOf(name: String): Episode? {
    val base = name.substringBeforeLast('.')
    (SEASON_EPISODE.find(base) ?: CROSS.find(base))?.let {
        return Episode(it.groupValues[1].toInt(), it.groupValues[2].toInt())
    }
    (CHINESE.find(base) ?: WORD.find(base))?.let { return Episode(null, it.groupValues[1].toInt()) }
    val clean = base.replace(NOISE, " ")
    return NUMBER.findAll(clean).lastOrNull()?.let { Episode(null, it.groupValues[1].toInt()) }
}

/** For each video, the indexes in [subtitles] that belong to it. Unsure files are left out. */
fun matchSubtitles(videos: List<String>, subtitles: List<String>): List<List<Int>> {
    val found = List(videos.size) { ArrayList<Int>() }
    val bases = videos.map { it.substringBeforeLast('.').lowercase() }
    val episodes = videos.map { episodeOf(it) }
    subtitles.forEachIndexed { index, name ->
        val sub = name.substringBeforeLast('.').lowercase()
        var target = bases.indices
            .filter { sub == bases[it] || (sub.startsWith(bases[it]) && sub[bases[it].length] in ". _-[(") }
            .maxByOrNull { bases[it].length }
        if (target == null) {
            val episode = episodeOf(name.replace(LANGUAGE_SUFFIX, ""))
            if (episode != null) {
                target = episodes.indices.filter {
                    val other = episodes[it]
                    other != null && other.number == episode.number &&
                        (other.season == null || episode.season == null || other.season == episode.season)
                }.singleOrNull()
            }
        }
        if (target == null && videos.size == 1 && subtitles.size == 1) target = 0
        target?.let { found[it].add(index) }
    }
    return found
}

private val LANGUAGE_SUFFIX = Regex("""(?i)[._-](en|eng|english|zh|chi|zho|ja|jpn|ko|kor|hi|hin|bn|ben|es|spa|fr|de|pt|ru|ar|id)(?=\.[a-z]+$)""")

/** The language code written before the extension, as in "name.en.srt". */
fun languageTag(name: String): String? = LANGUAGE_SUFFIX.find(name)?.groupValues?.get(1)?.lowercase()
