// SPDX-License-Identifier: GPL-2.0-or-later
// Favourite tools, the save folder, and backup of settings.
package com.krish.subextractor

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private fun settings(context: Context) = context.getSharedPreferences("settings", 0)

object Favourites {
    val ids = MutableStateFlow<Set<String>>(emptySet())

    fun load(context: Context) {
        ids.value = settings(context).getStringSet("favourites", emptySet()).orEmpty().toSet()
    }

    fun toggle(context: Context, id: String) {
        ids.value = if (id in ids.value) ids.value - id else ids.value + id
        settings(context).edit().putStringSet("favourites", ids.value).apply()
    }
}

/** Where finished files go. Empty means Download/Muxen. */
object SaveFolder {
    fun name(context: Context): String = settings(context).getString("outputTree", null)
        ?.let { DocumentFile.fromTreeUri(context, Uri.parse(it))?.name } ?: "Download/Muxen"

    fun choose(context: Context, tree: Uri) {
        context.contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        settings(context).edit().putString("outputTree", tree.toString()).apply()
    }

    fun reset(context: Context) = settings(context).edit().remove("outputTree").apply()
}

/** Presets, glossary, favourites and choices as one file. Keys, tokens and folders are left out. */
object Backup {
    private val FILES = listOf("settings", "presets", "tools", "workflows")
    private val SKIP = setOf("key", "pixeldrainKey", "botToken", "tmdbKey", "sttKey", "serverPassword", "outputTree")

    private fun secret(name: String) = name in SKIP || name.endsWith(".key")

    fun write(context: Context, target: Uri) {
        val all = JSONObject().put("app", "muxen")
        for (file in FILES) {
            val out = JSONObject()
            context.getSharedPreferences(file, 0).all.forEach { (name, value) ->
                if (secret(name) || value == null) return@forEach
                val type = when (value) {
                    is String -> "s"
                    is Boolean -> "b"
                    is Int -> "i"
                    is Long -> "l"
                    is Float -> "f"
                    is Set<*> -> "set"
                    else -> return@forEach
                }
                val stored: Any = if (value is Set<*>) JSONArray().also { a -> value.forEach { a.put(it) } } else value
                out.put(name, JSONObject().put("t", type).put("v", stored))
            }
            all.put(file, out)
        }
        val stream = context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("Cannot write the file.")
        stream.use { it.write(all.toString(2).toByteArray()) }
    }

    fun read(context: Context, source: Uri) {
        val bytes = context.contentResolver.openInputStream(source)?.use { it.readBytes() } ?: throw IOException("Cannot read the file.")
        val all = JSONObject(bytes.decodeToString())
        if (all.optString("app") != "muxen") throw IOException("This is not a Muxen backup.")
        for (file in FILES) {
            val saved = all.optJSONObject(file) ?: continue
            val editor = context.getSharedPreferences(file, 0).edit()
            saved.keys().asSequence().filterNot { secret(it) }.forEach { name ->
                val entry = saved.getJSONObject(name)
                when (entry.getString("t")) {
                    "s" -> editor.putString(name, entry.getString("v"))
                    "b" -> editor.putBoolean(name, entry.getBoolean("v"))
                    "i" -> editor.putInt(name, entry.getInt("v"))
                    "l" -> editor.putLong(name, entry.getLong("v"))
                    "f" -> editor.putFloat(name, entry.getDouble("v").toFloat())
                    "set" -> {
                        val values = entry.getJSONArray("v")
                        editor.putStringSet(name, (0 until values.length()).map { values.getString(it) }.toSet())
                    }
                }
            }
            editor.apply()
        }
        Favourites.load(context)
    }
}
