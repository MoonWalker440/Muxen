// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.OutlinedButton
import com.krish.subextractor.ui.components.Button
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.krish.subextractor.core.LinkFile
import com.krish.subextractor.core.archiveKind
import com.krish.subextractor.model.formatBytes

/** A full-screen page with a title bar, used by the link, batch and editor screens. */
@Composable
fun FullPage(title: String, onClose: () -> Unit, onBack: (() -> Unit)? = null, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Dialog(
        onDismissRequest = { (onBack ?: onClose)() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 20.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back") }
                    Text(title, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close") }
                }
                content()
            }
        }
    }
}

/** The "paste a link" page and the download queue. [askNotifications] runs before queueing. */
@Composable
fun LinkDialog(askNotifications: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { Queue.load(context) }
    val state by Links.state.collectAsState()
    val queue by Queue.items.collectAsState()
    if (!state.open) return
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    val deeper = state.tracks != null || (state.selected != null && (state.files.size > 1 || state.archive != null)) || state.archive != null
    val start: (List<LinkFile>, LinkAction) -> Unit = { files, action ->
        askNotifications()
        Links.start(context, files, action)
    }

    FullPage("From a link", onClose = Links::hide, onBack = if (deeper) Links::back else null) {
        OutlinedTextField(
            value = state.url,
            onValueChange = Links::setUrl,
            label = { Text("Links (one per line)") },
            maxLines = 4,
            trailingIcon = {
                IconButton(onClick = {
                    clipboard.getText()?.let { pasted ->
                        Links.setUrl(if (state.url.isBlank()) pasted.text.trim() else state.url.trimEnd() + "\n" + pasted.text.trim())
                    }
                }) { Icon(Icons.Rounded.ContentPaste, "Paste") }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            Button(
                onClick = Links::openLink,
                enabled = state.url.isNotBlank() && state.busy == null,
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("Open") }
            if (state.url.isNotEmpty()) TextButton(onClick = { Links.setUrl("") }) { Text("Clear") }
        }
        state.busy?.let {
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(12.dp))
                Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        state.error?.let { Text(it, color = colors.error, maxLines = 6, modifier = Modifier.padding(bottom = 8.dp)) }
        state.message?.let { Text(it, color = colors.primary, modifier = Modifier.padding(bottom = 8.dp)) }

        val selected = state.selected
        val tracks = state.tracks
        val space = Arrangement.spacedBy(8.dp)
        val wide = Modifier.fillMaxWidth().height(48.dp)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = space) {
            if (selected != null && tracks != null) {
                item { Text("Choose audio and subtitles", style = MaterialTheme.typography.titleMedium) }
                itemsIndexed(tracks) { index, pick ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = index in state.pickedTracks, onCheckedChange = { Links.pickTrack(index) })
                        Text(pick.label)
                    }
                }
                item {
                    Button(
                        onClick = {
                            askNotifications()
                            Links.start(context, listOf(selected), LinkAction.KEEP, tracks.filterIndexed { i, _ -> i in state.pickedTracks })
                        },
                        modifier = wide,
                    ) { Text(if (state.pickedTracks.isEmpty()) "Download video only" else "Download video with these tracks") }
                }
                item { Text("MP4: only the video and ticked tracks are downloaded. MKV: the whole file is read, but only your choice is saved.", style = MaterialTheme.typography.bodySmall) }
                item {
                    FilledTonalButton(
                        onClick = {
                            askNotifications()
                            Links.start(context, listOf(selected), LinkAction.TRACKS, tracks.filterIndexed { i, _ -> i in state.pickedTracks })
                        },
                        enabled = state.pickedTracks.isNotEmpty(),
                        modifier = wide,
                    ) { Text("Extract the ticked tracks only") }
                }
            } else if (selected != null) {
                item { LinkRow(selected.name, selected.size, archiveKind(selected.name) != null, onClick = null) }
                val ready = state.busy == null
                if (archiveKind(selected.name) != null && selected.start == 0L) {
                    item { Button(onClick = { Links.browse(selected) }, enabled = ready, modifier = wide) { Text("Look inside") } }
                } else {
                    item { Button(onClick = { Links.inspect(context, selected) }, enabled = ready, modifier = wide) { Text("Inspect without downloading") } }
                    item { FilledTonalButton(onClick = { Links.loadTracks(context, selected) }, enabled = ready, modifier = wide) { Text("Choose audio and subtitles") } }
                    item { FilledTonalButton(onClick = { start(listOf(selected), LinkAction.VIDEO) }, enabled = ready, modifier = wide) { Text("Save video only (no audio or subtitles)") } }
                    item { Text("Video or audio only: MP4 downloads just that part. MKV still has to be read in full, but only the part you chose is kept.", style = MaterialTheme.typography.bodySmall) }
                    item { FilledTonalButton(onClick = { start(listOf(selected), LinkAction.AUDIO) }, enabled = ready, modifier = wide) { Text("Save audio only") } }
                    item { FilledTonalButton(onClick = { start(listOf(selected), LinkAction.MUX) }, enabled = ready, modifier = wide) { Text("Download and mux") } }
                    item { FilledTonalButton(onClick = { start(listOf(selected), LinkAction.EXTRACT) }, enabled = ready, modifier = wide) { Text("Download and extract") } }
                    item { PipelineBox(ready) { start(listOf(selected), LinkAction.PIPELINE) } }
                }
                item { OutlinedButton(onClick = { start(listOf(selected), LinkAction.SAVE) }, enabled = ready, modifier = wide) { Text("Save file to Downloads") } }
                if (selected.start == 0L && archiveKind(selected.name) == null) {
                    item { OutlinedButton(onClick = { Links.hide(); Player.open(selected.url, selected.headers, null) }, modifier = wide) { Text("Play preview") } }
                }
            } else if (state.archive != null) {
                if (state.entries.isEmpty()) item { Text("This archive has no files.") }
                items(state.entries) { entry ->
                    LinkRow(entry.name, entry.size, archive = false, note = entry.blocked) { Links.selectEntry(entry) }
                }
            } else if (state.files.isNotEmpty()) {
                itemsIndexed(state.files) { index, file ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = index in state.checked, onCheckedChange = { Links.check(index) })
                        LinkRow(file.name, file.size, archiveKind(file.name) != null) { Links.select(file) }
                    }
                }
                val chosen = state.files.filterIndexed { i, _ -> i in state.checked }
                item { Text("${chosen.size} selected", style = MaterialTheme.typography.titleMedium) }
                item { Button(onClick = { start(chosen, LinkAction.SAVE) }, enabled = chosen.isNotEmpty(), modifier = wide) { Text("Queue: save to Downloads") } }
                item { FilledTonalButton(onClick = { start(chosen, LinkAction.VIDEO) }, enabled = chosen.isNotEmpty(), modifier = wide) { Text("Queue: save video only") } }
                item { FilledTonalButton(onClick = { start(chosen, LinkAction.AUDIO) }, enabled = chosen.isNotEmpty(), modifier = wide) { Text("Queue: save audio only") } }
                item { FilledTonalButton(onClick = { start(chosen, LinkAction.MUX) }, enabled = chosen.isNotEmpty(), modifier = wide) { Text("Queue: download for mux") } }
                item { PipelineBox(chosen.isNotEmpty()) { start(chosen, LinkAction.PIPELINE) } }
            } else {
                item { QueueRules() }
                queueItems(queue, context, askNotifications)
            }
        }
    }
}

/** The one-tap pipeline button with its translation language. */
@Composable
private fun PipelineBox(enabled: Boolean, onStart: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", 0) }
    var settings by remember { mutableStateOf(TranslateSettings.load(prefs)) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Subtitles → translate → mux back", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TARGETS.filter { it.first.isNotEmpty() }.forEach { (code, label) ->
                    FilterChip(
                        selected = settings.target == code,
                        onClick = {
                            settings = settings.copy(target = code)
                            settings.save(prefs)
                        },
                        label = { Text(label) },
                    )
                }
            }
            Button(onClick = onStart, enabled = enabled && settings.target.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text("Run pipeline")
            }
        }
    }
}

@Composable
private fun QueueRules() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", 0) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("wifiOnly" to "Wi-Fi only", "nightOnly" to "Night only (12–7 am)").forEach { (key, label) ->
            var on by remember { mutableStateOf(prefs.getBoolean(key, false)) }
            FilterChip(selected = on, onClick = { on = !on; prefs.edit().putBoolean(key, on).apply() }, label = { Text(label) })
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.queueItems(
    queue: List<QueueItem>,
    context: android.content.Context,
    askNotifications: () -> Unit,
) {
    if (queue.isEmpty()) return
    item {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Queue", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { Queue.pauseAll(context) }) { Text("Pause all") }
            TextButton(onClick = { askNotifications(); Queue.resumeAll(context) }) { Text("Resume all") }
        }
    }
    items(queue, key = { it.id }) { entry ->
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text(entry.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    entry.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.status == ItemStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (entry.status == ItemStatus.RUNNING) {
                    val progress = entry.progress
                    val bar = Modifier.fillMaxWidth().padding(top = 8.dp)
                    if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = bar) else LinearProgressIndicator(bar)
                }
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    when (entry.status) {
                        ItemStatus.RUNNING, ItemStatus.WAITING -> TextButton(onClick = { Queue.pause(context, entry.id) }) { Text("Pause") }
                        ItemStatus.PAUSED -> TextButton(onClick = { askNotifications(); Queue.resume(context, entry.id) }) { Text("Resume") }
                        ItemStatus.FAILED -> TextButton(onClick = { askNotifications(); Queue.resume(context, entry.id) }) { Text("Retry") }
                        ItemStatus.READY -> TextButton(onClick = { Queue.open(context, entry.id) }) { Text("Open") }
                        ItemStatus.DONE -> Unit
                    }
                    TextButton(onClick = { Queue.remove(context, entry.id) }) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
private fun LinkRow(name: String, size: Long, archive: Boolean, note: String? = null, onClick: (() -> Unit)?) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
        onClick = { onClick?.invoke() },
        enabled = onClick != null,
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (archive) Icons.Rounded.FolderZip else Icons.Rounded.InsertDriveFile,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val line = note ?: if (size >= 0) formatBytes(size) else "Size unknown"
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
