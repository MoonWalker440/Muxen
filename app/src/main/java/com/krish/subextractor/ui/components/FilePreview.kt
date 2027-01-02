// SPDX-License-Identifier: GPL-2.0-or-later
// Shows a chosen file, so a wrong pick is seen before any work starts: picture, full name, length and size.
package com.krish.subextractor.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.krish.subextractor.Thumbnail
import com.krish.subextractor.Thumbs
import com.krish.subextractor.core.FileType
import com.krish.subextractor.core.decodeSubtitle
import com.krish.subextractor.core.fileType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private data class Facts(
    val name: String,
    val details: String = "",
    val picture: Bitmap? = null,
    val lines: String = "",
)

private fun nameAndSize(context: Context, uri: Uri): Pair<String, Long> {
    if (uri.scheme == "file") {
        val file = File(uri.path.orEmpty())
        return file.name to file.length()
    }
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null
        }
    }.getOrNull() ?: ((uri.lastPathSegment?.substringAfterLast('/') ?: "file") to 0L)
}

private fun readFacts(context: Context, uri: Uri): Facts {
    val (name, bytes) = nameAndSize(context, uri)
    val type = fileType(name)
    val details = ArrayList<String>()
    var lines = ""
    var picture: Bitmap? = null
    if (type == FileType.SUBTITLE) {
        // The first spoken lines tell one subtitle file from another.
        runCatching {
            context.contentResolver.openInputStream(uri)!!.use { input ->
                val head = ByteArray(16_000)
                var read = 0
                while (read < head.size) {
                    val n = input.read(head, read, head.size - read)
                    if (n < 0) break
                    read += n
                }
                lines = decodeSubtitle(head.copyOf(read)).lineSequence()
                    .mapNotNull { line ->
                        when {
                            line.startsWith("Dialogue:") -> line.split(",", limit = 10).getOrNull(9)
                            line.contains("-->") || line.trim().toIntOrNull() != null -> null
                            name.endsWith(".ass", true) || name.endsWith(".ssa", true) -> null
                            else -> line
                        }
                    }
                    .map { it.replace(Regex("""\{[^}]*\}|<[^>]*>"""), "").replace("\\N", " ").trim() }
                    .filter { it.isNotEmpty() && it != "WEBVTT" }
                    .take(3).joinToString("\n")
            }
        }
    } else if (type != FileType.OTHER || name.substringAfterLast('.', "").isEmpty()) {
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            if (ms > 0) {
                val s = ms / 1000
                details.add(if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60))
            }
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (width != null && height != null) details.add("$width×$height")
        }
        runCatching { retriever.release() }
        picture = Thumbs.load(context, uri)
    }
    if (bytes > 0) details.add(Formatter.formatShortFileSize(context, bytes))
    return Facts(name, details.joinToString(" · "), picture, lines)
}

private fun play(context: Context, uri: Uri) {
    // Only files handed over by another app can be handed on to a player.
    if (uri.scheme != "content") return
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(view) }
        .onFailure { Toast.makeText(context, "No video player found", Toast.LENGTH_SHORT).show() }
}

/** [large] shows a wide picture for a single file; otherwise a small row, for lists. */
@Composable
fun FilePreview(uri: Uri, large: Boolean = true) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val facts by produceState<Facts?>(null, uri) {
        value = withContext(Dispatchers.IO) { readFacts(context, uri) }
    }
    val found = facts ?: return
    val video = fileType(found.name) == FileType.VIDEO || (found.picture != null && fileType(found.name) != FileType.AUDIO)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        val text: @Composable () -> Unit = {
            Text(found.name, style = MaterialTheme.typography.titleSmall, maxLines = if (large) 4 else 2, overflow = TextOverflow.Ellipsis)
            if (found.details.isNotEmpty()) Text(found.details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            if (found.lines.isNotEmpty()) {
                Text(found.lines, style = MaterialTheme.typography.bodySmall, color = colors.primary, maxLines = if (large) 3 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (large && video) {
            Column(Modifier.clickable { play(context, uri) }.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Thumbnail(found.picture, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                text()
            }
        } else {
            Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (video) Thumbnail(found.picture, Modifier.size(width = 96.dp, height = 54.dp))
                Column(Modifier.weight(1f)) { text() }
            }
        }
    }
}
