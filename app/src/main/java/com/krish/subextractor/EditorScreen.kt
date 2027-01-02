// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.ui.components.FilePreview
import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.Button
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.Cue
import com.krish.subextractor.core.decodeSubtitle
import com.krish.subextractor.core.parseCues
import com.krish.subextractor.core.shiftCues
import com.krish.subextractor.core.timestamp
import com.krish.subextractor.core.toSrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

data class EditorState(
    val open: Boolean = false,
    val name: String = "",
    val srt: String = "",
    val video: String? = null,
    val cues: List<Cue> = emptyList(),
    val selected: Int = -1,
    val changed: Boolean = false,
    /** Start times of lines the reader was unsure about. */
    val doubtful: Set<Long> = emptySet(),
)

object Editor {
    val state = MutableStateFlow(EditorState())

    fun open(context: Context, name: String, srt: String, video: String?) {
        val app = context.applicationContext
        thread {
            val cues = runCatching {
                parseCues(decodeSubtitle(app.contentResolver.openInputStream(Uri.parse(srt))!!.use { it.readBytes() }))
            }.getOrDefault(emptyList())
            if (cues.isEmpty()) {
                android.os.Handler(app.mainLooper).post {
                    Toast.makeText(app, "No .srt lines could be read from this file", Toast.LENGTH_SHORT).show()
                }
            } else {
                state.value = EditorState(true, name, srt, video, cues, doubtful = Doubts.load(app, srt))
            }
        }
    }

    fun close() = state.update { EditorState() }
    fun select(index: Int) = state.update { it.copy(selected = if (it.selected == index) -1 else index) }
    fun setVideo(uri: String) = state.update { it.copy(video = uri) }

    fun change(index: Int, cue: Cue) = state.update { s ->
        s.copy(cues = s.cues.mapIndexed { i, old -> if (i == index) cue else old }, changed = true)
    }

    fun delete(index: Int) = state.update { s -> s.copy(cues = s.cues.filterIndexed { i, _ -> i != index }, selected = -1, changed = true) }

    fun shift(byMs: Long) = state.update { it.copy(cues = shiftCues(it.cues, byMs), changed = true) }

    fun save(context: Context, target: String): Boolean = runCatching {
        val bytes = toSrt(state.value.cues).toByteArray()
        context.contentResolver.openOutputStream(Uri.parse(target), "wt")!!.use { it.write(bytes) }
        state.update { it.copy(changed = false) }
    }.isSuccess
}

private fun frameAt(context: Context, video: String, ms: Long): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, Uri.parse(video))
        retriever.getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
    } catch (e: Exception) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

/** Fix reading mistakes next to the video picture of each line. */
@Composable
fun EditorDialog() {
    val state by Editor.state.collectAsState()
    val context = LocalContext.current
    var leaving by remember { mutableStateOf(false) }
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Editor.setVideo(uri.toString())
    }
    val saveCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-subrip")) { uri ->
        if (uri != null) {
            val ok = Editor.save(context, uri.toString())
            Toast.makeText(context, if (ok) "Saved" else "Could not save", Toast.LENGTH_SHORT).show()
        }
    }
    if (!state.open) return
    val close: () -> Unit = {
        if (state.changed) leaving = true else Editor.close()
    }

    FullPage(state.name, onClose = close) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { pickVideo.launch(arrayOf("video/*", "application/octet-stream")) }) {
                Text(if (state.video == null) "Choose video" else "Change video")
            }
            TextButton(onClick = { Editor.shift(-100) }) { Text("All −0.1s") }
            TextButton(onClick = { Editor.shift(100) }) { Text("All +0.1s") }
        }
        state.video?.let { FilePreview(android.net.Uri.parse(it), large = false) }
        LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(state.cues) { index, cue ->
                Surface(
                    onClick = { Editor.select(index) },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${timestamp(cue.startMs)} → ${timestamp(cue.endMs)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (cue.startMs in state.doubtful) {
                            Text("Check this line", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                        }
                        if (state.selected != index) {
                            Text(cue.text)
                        } else {
                            val video = state.video
                            if (video != null) {
                                val middle = (cue.startMs + cue.endMs) / 2
                                val picture by produceState<Bitmap?>(null, video, middle) {
                                    value = withContext(Dispatchers.IO) { frameAt(context, video, middle) }
                                }
                                val shown = picture
                                if (shown != null) {
                                    Image(shown.asImageBitmap(), "Video frame", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
                                } else {
                                    Text("Loading the picture… (choose the video again if it stays)", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            OutlinedTextField(cue.text, { Editor.change(index, cue.copy(text = it)) }, modifier = Modifier.fillMaxWidth())
                            Row {
                                TextButton(onClick = { Editor.change(index, cue.copy(startMs = (cue.startMs - 100).coerceAtLeast(0))) }) { Text("Start −") }
                                TextButton(onClick = { Editor.change(index, cue.copy(startMs = cue.startMs + 100)) }) { Text("Start +") }
                                TextButton(onClick = { Editor.change(index, cue.copy(endMs = (cue.endMs - 100).coerceAtLeast(0))) }) { Text("End −") }
                                TextButton(onClick = { Editor.change(index, cue.copy(endMs = cue.endMs + 100)) }) { Text("End +") }
                            }
                            TextButton(onClick = { Editor.delete(index) }) { Text("Delete line") }
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                if (Editor.save(context, state.srt)) {
                    Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
                } else {
                    saveCopy.launch(state.name.substringBeforeLast('.') + ".srt")
                }
            },
            enabled = state.changed,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        ) { Text("Save") }
    }

    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text("Discard changes?") },
            confirmButton = { TextButton(onClick = { leaving = false; Editor.close() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Keep editing") } },
        )
    }
}
