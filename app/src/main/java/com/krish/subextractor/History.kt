package com.krish.subextractor

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Entry(
    val id: Long,
    val name: String,
    val time: Long,
    val summary: String,
    val srt: String,
    val translated: String?,
    /** The video the subtitles came from, when known. */
    val video: String? = null,
)

/** Finished extractions, kept in a small file inside the app. */
object History {
    val list = MutableStateFlow<List<Entry>>(emptyList())
    private var loaded = false

    fun thumb(context: Context, id: Long) = File(context.filesDir, "thumbs/$id.jpg")

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "history.json"))

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        list.value = runCatching {
            val array = JSONArray(file(context).readFully().decodeToString())
            (0 until array.length()).map {
                val o = array.getJSONObject(it)
                Entry(
                    o.getLong("id"), o.getString("name"), o.getLong("time"), o.getString("summary"),
                    o.getString("srt"), o.optString("translated").ifEmpty { null },
                    o.optString("video").ifEmpty { null },
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun write(context: Context) {
        val array = JSONArray()
        list.value.forEach {
            array.put(
                JSONObject().put("id", it.id).put("name", it.name).put("time", it.time)
                    .put("summary", it.summary).put("srt", it.srt).put("translated", it.translated ?: "").put("video", it.video ?: ""),
            )
        }
        val target = file(context)
        val stream = target.startWrite()
        try {
            stream.write(array.toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
        }
    }

    @Synchronized
    fun add(context: Context, entry: Entry, picture: Bitmap?) {
        load(context)
        if (picture != null) {
            val out = thumb(context, entry.id)
            out.parentFile?.mkdirs()
            out.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        list.value = listOf(entry) + list.value
        write(context)
    }

    /** Removes the record only; the saved .srt files stay. */
    @Synchronized
    fun remove(context: Context, ids: Set<Long>) {
        load(context)
        ids.forEach { thumb(context, it).delete() }
        list.value = list.value.filterNot { it.id in ids }
        write(context)
    }
}
