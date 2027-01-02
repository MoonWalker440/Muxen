// SPDX-License-Identifier: GPL-2.0-or-later
// Which tools can follow one another, and which earlier file each of their inputs takes.
package com.krish.subextractor.core

/**
 * A tool that can be a workflow step. [needs] names its file inputs and the kinds of file each accepts,
 * in order of preference. [extras] are optional inputs that only take files made by earlier steps.
 */
class ChainStep(
    val tool: String,
    val needs: Map<String, List<FileType>>,
    val extras: Map<String, List<FileType>> = emptyMap(),
)

private val VIDEO = listOf(FileType.VIDEO)
private val SUB = listOf(FileType.SUBTITLE)
private val ANY = listOf(FileType.VIDEO, FileType.AUDIO, FileType.SUBTITLE, FileType.OTHER)

private fun video(tool: String) = ChainStep(tool, mapOf("video" to VIDEO))
private fun sub(tool: String) = ChainStep(tool, mapOf("subtitle" to SUB))
private fun both(tool: String) = ChainStep(tool, mapOf("video" to VIDEO, "subtitle" to SUB))

val CHAIN_STEPS: List<ChainStep> = listOf(
    video("trim"), video("exact"), video("rotate"), video("speed"), video("sdr"),
    video("encode"), video("compress"), video("mp4"),
    ChainStep("audio", mapOf("video" to listOf(FileType.VIDEO, FileType.AUDIO))),
    video("transcribe"),
    sub("translatesub"), sub("clean"), sub("subconvert"), sub("fps"),
    both("sync"), both("snap"), both("burn"),
    ChainStep("preset", mapOf("video" to VIDEO), mapOf("extra" to listOf(FileType.SUBTITLE, FileType.AUDIO))),
    ChainStep("fonts", mapOf("video" to VIDEO), mapOf("subtitle" to SUB)),
    video("fontsmall"),
    ChainStep("checksum", mapOf("file" to ANY)),
    ChainStep("upload", mapOf("file" to ANY)),
)

/** The files a workflow has in hand: the newest of each kind, and which of them a step made. */
class ChainPool<T>(start: List<Pair<FileType, T>>) {
    private val files = HashMap<FileType, List<T>>()
    private val made = HashSet<FileType>()
    private var newest: FileType? = null

    init {
        start.groupBy({ it.first }, { it.second }).forEach { (type, list) ->
            files[type] = list
            newest = type
        }
    }

    /** Files a step saved take the place of older ones of the same kind. */
    fun add(saved: List<Pair<FileType, T>>) {
        saved.groupBy({ it.first }, { it.second }).forEach { (type, list) ->
            files[type] = list
            made.add(type)
        }
        saved.lastOrNull()?.let { newest = it.first }
    }

    /** The inputs for [step], or null when a file it needs is not there. */
    fun inputs(step: ChainStep): Map<String, List<T>>? {
        val out = LinkedHashMap<String, List<T>>()
        for ((key, kinds) in step.needs) {
            // A step that takes anything gets the file made last.
            val kind = newest?.takeIf { kinds.size == ANY.size } ?: kinds.firstOrNull { it in files } ?: return null
            out[key] = files.getValue(kind).take(1)
        }
        for ((key, kinds) in step.extras) {
            val extra = kinds.filter { it in made }.flatMap { files.getValue(it) }
            if (extra.isNotEmpty()) out[key] = extra
        }
        return out
    }
}

/** The number (from 1) of the first step that cannot get its files, or 0 when the chain works from a [start] file. */
fun brokenStep(start: FileType, tools: List<String>): Int {
    val have = hashSetOf(start)
    tools.forEachIndexed { i, id ->
        val step = CHAIN_STEPS.firstOrNull { it.tool == id } ?: return i + 1
        if (step.needs.values.any { kinds -> kinds.none { it in have } }) return i + 1
        // These are the only steps that give a new kind of file.
        if (id == "transcribe") have.add(FileType.SUBTITLE)
        if (id == "audio") have.add(FileType.AUDIO)
    }
    return 0
}
