// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.IOException
import java.security.MessageDigest

class Saved(val place: String, val uri: String)

/** Copies [file] to Download/Muxen. */
fun publishFile(context: Context, file: File, name: String): Saved {
    // Music and video apps find a file by its type, not by its name.
    val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"
    val chosen = context.getSharedPreferences("settings", 0).getString("outputTree", null)
    if (chosen != null) {
        // If the chosen folder is gone, the file still goes to Downloads below.
        var created: DocumentFile? = null
        try {
            val folder = DocumentFile.fromTreeUri(context, Uri.parse(chosen)) ?: throw IOException("No folder")
            val target = folder.createFile(type, name) ?: throw IOException("No file")
            created = target
            (context.contentResolver.openOutputStream(target.uri) ?: throw IOException("No stream")).use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
            }
            return Saved(folder.name ?: "chosen folder", target.uri.toString())
        } catch (e: Exception) {
            created?.delete()
        }
    }
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Muxen")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create the file in Downloads.")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("Could not write to Downloads.")).use { out ->
                file.inputStream().use { it.copyTo(out, 256 * 1024) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return Saved("Download/Muxen", uri.toString())
    }
    // Android 9: the public folder needs the storage permission.
    val shared = runCatching {
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Muxen")
        folder.mkdirs()
        val out = File(folder, name)
        file.copyTo(out, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(out.absolutePath), null, null)
        Saved("Download/Muxen", Uri.fromFile(out).toString())
    }.getOrNull()
    if (shared != null) return shared
    val folder = context.getExternalFilesDir(null) ?: context.filesDir
    val out = file.copyTo(File(folder, name), overwrite = true)
    return Saved(folder.absolutePath, Uri.fromFile(out).toString())
}

/** Remembers which saved subtitle lines the reader was unsure about, for the editor. */
object Doubts {
    private fun file(context: Context, srt: String) = File(
        File(context.filesDir, "doubts").apply { mkdirs() },
        MessageDigest.getInstance("SHA-1").digest(srt.toByteArray()).joinToString("") { "%02x".format(it) },
    )

    fun save(context: Context, srt: String, cues: List<com.krish.subextractor.core.Cue>) {
        runCatching { file(context, srt).writeText(cues.filter { it.confidence < 0.85f }.joinToString("\n") { it.startMs.toString() }) }
    }

    fun load(context: Context, srt: String): Set<Long> = runCatching {
        file(context, srt).readLines().mapNotNull { it.toLongOrNull() }.toSet()
    }.getOrDefault(emptySet())
}
