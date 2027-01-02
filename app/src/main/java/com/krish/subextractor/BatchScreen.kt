// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.ui.components.FilePreview
import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.Button
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.isSubtitleName
import com.krish.subextractor.core.isVideoName
import com.krish.subextractor.core.matchSubtitles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class BatchState(val open: Boolean = false, val files: List<Pair<String, String>> = emptyList())

object Batch {
    val state = MutableStateFlow(BatchState())

    fun show() = state.update { it.copy(open = true) }
    fun hide() = state.update { it.copy(open = false) }
    fun clear() = state.update { it.copy(files = emptyList()) }

    fun add(context: Context, uris: List<Uri>) {
        val added = uris.map { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            uri.toString() to name
        }
        state.update { it.copy(files = (it.files + added).distinctBy { file -> file.first }) }
    }
}

/** Pick many videos and subtitles; they are paired by name and muxed one after another. */
@Composable
fun BatchDialog(askNotifications: () -> Unit) {
    val state by Batch.state.collectAsState()
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { Batch.add(context, it) }
    if (!state.open) return

    val videos = state.files.filter { isVideoName(it.second) }.sortedBy { it.second.lowercase() }
    val subtitles = state.files.filter { isSubtitleName(it.second) }.sortedBy { it.second.lowercase() }
    val matches = matchSubtitles(videos.map { it.second }, subtitles.map { it.second })
    val pairs = videos.indices.filter { matches[it].isNotEmpty() }
    val used = matches.flatten().toSet()

    FullPage("Batch mux", onClose = Batch::hide) {
        FilledTonalButton(onClick = { pick.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("Add videos and subtitles")
        }
        LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(videos.indices.toList()) { i ->
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        FilePreview(Uri.parse(videos[i].first), large = false)
                        if (matches[i].isEmpty()) {
                            Text("No subtitle matched, so this is skipped", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        } else {
                            matches[i].forEach { Text("+ " + subtitles[it].second, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
            }
            items(subtitles.indices.filter { it !in used }) { i ->
                Text("Not matched: ${subtitles[i].second}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (state.files.isNotEmpty()) {
            FilledTonalButton(onClick = Batch::clear, modifier = Modifier.fillMaxWidth()) { Text("Clear list") }
        }
        Button(
            onClick = {
                askNotifications()
                Queue.add(
                    context,
                    pairs.map { i ->
                        QueueItem(
                            Queue.nextId(), videos[i].second, LinkAction.BATCH,
                            video = videos[i].first, subtitles = matches[i].map { subtitles[it] },
                        )
                    },
                )
                Batch.clear()
                Batch.hide()
                Links.back()
                Links.show()
            },
            enabled = pairs.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).height(48.dp),
        ) { Text("Mux ${pairs.size} ${if (pairs.size == 1) "video" else "videos"}") }
    }
}
