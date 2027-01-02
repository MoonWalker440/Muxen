// SPDX-License-Identifier: GPL-2.0-or-later
// Reads GitHub's answers to find a newer Muxen: releases for stable, Actions builds for beta.
package com.krish.subextractor.core

/**
 * A build that can be downloaded. [sha256] is GitHub's own checksum of the file at [url];
 * [zipped] means the APK sits inside a zip. [build] is the Actions run number, 0 for a release.
 */
data class UpdateInfo(
    val version: String,
    val build: Long,
    val url: String,
    val sha256: String,
    val size: Long,
    val zipped: Boolean,
)

/** True when dotted version [a] is above [b]; "v" and other text around the numbers is ignored. */
fun newerVersion(a: String, b: String): Boolean {
    val x = Regex("\\d+").findAll(a).map { it.value.toLong() }.toList()
    val y = Regex("\\d+").findAll(b).map { it.value.toLong() }.toList()
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0L }.compareTo(y.getOrElse(i) { 0L })
        if (d != 0) return d > 0
    }
    return false
}

private fun checksum(value: Any?) = (value as? String).orEmpty().removePrefix("sha256:").lowercase()

/** From .../releases/latest. Null when the release has no APK. */
fun parseRelease(json: String): UpdateInfo? {
    val release = parseJson(json) as? Map<*, *> ?: return null
    val tag = release["tag_name"] as? String ?: return null
    val apk = (release["assets"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        .firstOrNull { (it["name"] as? String).orEmpty().endsWith(".apk", true) } ?: return null
    return UpdateInfo(
        tag.removePrefix("v"), 0, apk["browser_download_url"] as? String ?: return null,
        checksum(apk["digest"]), apk["size"] as? Long ?: -1, false,
    )
}

/** An Actions run that passed. */
data class BuildRun(val id: Long, val number: Long, val title: String)

fun parseRuns(json: String): List<BuildRun> =
    ((parseJson(json) as? Map<*, *>)?.get("workflow_runs") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>().mapNotNull {
        if (it["conclusion"] != "success") return@mapNotNull null
        BuildRun(
            it["id"] as? Long ?: return@mapNotNull null,
            it["run_number"] as? Long ?: return@mapNotNull null,
            it["display_title"] as? String ?: "",
        )
    }.sortedByDescending { it.number }

/** The APK artifact of [run], or null when it was deleted or has expired. */
fun parseArtifact(json: String, run: BuildRun, repo: String): UpdateInfo? {
    val artifact = ((parseJson(json) as? Map<*, *>)?.get("artifacts") as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
        .firstOrNull { it["name"] == "Muxen-apk" && it["expired"] != true } ?: return null
    // GitHub only gives artifact files to signed-in users; nightly.link passes them on for public
    // repositories. The checksum comes from GitHub itself, so a changed file is refused.
    return UpdateInfo(
        run.title, run.number, "https://nightly.link/$repo/actions/runs/${run.id}/Muxen-apk.zip",
        checksum(artifact["digest"]), artifact["size_in_bytes"] as? Long ?: -1, true,
    )
}
