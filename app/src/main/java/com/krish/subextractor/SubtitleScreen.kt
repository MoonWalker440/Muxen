@file:OptIn(ExperimentalMaterial3Api::class)

package com.krish.subextractor

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Switch
import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.OutlinedButton
import com.krish.subextractor.ui.components.Button
import android.Manifest
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.krish.subextractor.ui.components.ScreenHeader
import com.krish.subextractor.ui.components.ScreenHorizontalPadding
import androidx.compose.material3.TextButton
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.krish.subextractor.ui.components.EmptyStateCard
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

@Composable
fun SubtitleScreen() {
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val erase = mode == 1
    val busy by Jobs.running.collectAsState()
    val modes: @Composable () -> Unit = {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Extract", "Erase", "Translate").forEachIndexed { i, label ->
                SegmentedButton(
                    selected = mode == i,
                    onClick = {
                        if (mode != i) {
                            // Finished videos can be run again in the other mode.
                            if (!busy && i < 2) Jobs.list.update { all -> all.map { it.copy(done = false, status = "Ready", progress = 0f) } }
                            mode = i
                        }
                    },
                    enabled = !busy,
                    shape = SegmentedButtonDefaults.itemShape(i, 3),
                ) { Text(label, maxLines = 1) }
            }
        }
    }
    if (mode == 2) {
        TranslateFiles(modes)
        return
    }
    val context = LocalContext.current
    val jobs by Jobs.list.collectAsState()
    val running by Jobs.running.collectAsState()
    val prefs = remember { context.getSharedPreferences("settings", 0) }
    var folder by remember { mutableStateOf(prefs.getString("folder", null)) }
    var speed by rememberSaveable { mutableStateOf(Speed.BALANCED) }
    var translation by remember { mutableStateOf(TranslateSettings.load(prefs)) }

    val pickVideos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        var id = System.currentTimeMillis()
        val added = uris.map { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "video"
            Job(id++, uri, name)
        }
        Jobs.list.update { it + added }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            prefs.edit().putString("folder", uri.toString()).apply()
            folder = uri.toString()
        }
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    fun startOrCancel() {
        val intent = Intent(context, ExtractService::class.java)
        if (running) {
            context.startService(intent.setAction(ExtractService.ACTION_CANCEL))
        } else {
            intent.putExtra(ExtractService.EXTRA_FOLDER, folder)
            intent.putExtra(ExtractService.EXTRA_SPEED, speed.name)
            intent.putExtra(ExtractService.EXTRA_ERASE, erase)
            ContextCompat.startForegroundService(context, intent)
            if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            ScreenHeader(
                "Subtitles", subtitle = if (erase) "Remove burned-in text" else "Burned-in text to .srt",
                modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 12.dp),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp)) {
                    jobs.firstOrNull { it.active }?.let { NowExtracting(it) }
                    if (folder == null) Text("Choose a save folder to start", style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = { startOrCancel() },
                        enabled = running || (folder != null && jobs.any { !it.done }),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        ButtonLabel(
                            if (running) Icons.Default.Close else Icons.Default.PlayArrow,
                            if (running) "Cancel" else if (erase) "Erase subtitles" else "Extract subtitles",
                        )
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { pickVideos.launch(arrayOf("video/*")) },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { ButtonLabel(Icons.Default.Add, "Add videos") }
                    OutlinedButton(
                        onClick = { pickFolder.launch(null) },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (folder == null) "Save folder" else "Change folder") }
                }
            }
            item { modes() }
            if (erase) {
                item {
                    Text(
                        "Makes a new MKV copy. Slow, and busy backgrounds may show smudges. Try a short clip first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                item {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Speed.entries.forEachIndexed { i, s ->
                            SegmentedButton(
                                selected = speed == s,
                                onClick = { speed = s },
                                enabled = !running,
                                shape = SegmentedButtonDefaults.itemShape(i, Speed.entries.size),
                            ) { Text(s.label, maxLines = 1) }
                        }
                    }
                }
                item {
                    TranslationCard(translation, !running) {
                        translation = it
                        it.save(prefs)
                    }
                }
            }
            if (jobs.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.PlayArrow,
                        title = "No videos yet",
                        body = "Add one or several at once.",
                        compact = true,
                    )
                }
            }
            items(jobs, key = { it.id }) { JobCard(it, running) }
        }
    }
}

@Composable
private fun ButtonLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.size(ButtonDefaults.IconSize))
    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
    Text(text, maxLines = 1)
}

@Composable
fun Thumbnail(bitmap: Bitmap?, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun videoThumb(uri: Uri): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState(Thumbs.cached(uri), uri) {
        value = withContext(Dispatchers.IO) { Thumbs.load(context, uri) }
    }
    return bitmap
}

@Composable
private fun NowExtracting(job: Job) {
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Thumbnail(videoThumb(job.uri), Modifier.size(width = 80.dp, height = 48.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(job.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                job.status.substringBefore('\n'), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            )
            LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}

@Composable
private fun <T> Dropdown(label: String, options: List<Pair<T, String>>, selected: T, enabled: Boolean, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text("$label: ${options.firstOrNull { it.first == selected }?.second}", maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { onPick(value); open = false })
            }
        }
    }
}

@Composable
internal fun TranslationCard(settings: TranslateSettings, enabled: Boolean, onChange: (TranslateSettings) -> Unit) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Translation", style = MaterialTheme.typography.titleMedium)
            Dropdown("Translate to", TARGETS, settings.target, enabled) { onChange(settings.copy(target = it)) }
            if (settings.target.isEmpty()) return@Column
            Dropdown(
                "Using",
                listOf(false to "Google (free, no key)", true to "AI with context (best)"),
                settings.ai, enabled,
            ) { onChange(settings.copy(ai = it)) }
            if (!settings.ai) {
                Text(
                    "Free and quick. It is an unofficial service and may stop working.",
                    style = MaterialTheme.typography.bodySmall,
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Second pass")
                    Text("Checks names, pronouns and tense again. Twice the requests.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(settings.polish, { onChange(settings.copy(polish = it)) }, enabled = enabled)
            }
            OutlinedTextField(
                value = settings.key,
                onValueChange = { onChange(settings.copy(key = it)) },
                label = { Text("API key (Gemini: aistudio.google.com)") },
                singleLine = true,
                enabled = enabled,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide model settings" else "Model settings") }
            if (advanced) {
                OutlinedTextField(
                    value = settings.model,
                    onValueChange = { onChange(settings.copy(model = it)) },
                    label = { Text("Model") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = settings.baseUrl,
                    onValueChange = { onChange(settings.copy(baseUrl = it)) },
                    label = { Text("Server (OpenAI-compatible)") },
                    singleLine = true,
                    enabled = enabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun JobCard(job: Job, running: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    ElevatedCard(
        Modifier.fillMaxWidth(),
        colors = if (job.active) {
            CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
        } else {
            CardDefaults.elevatedCardColors()
        },
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                val haptics = LocalHapticFeedback.current
                Thumbnail(
                    videoThumb(job.uri),
                    Modifier.fillMaxWidth().height(150.dp).combinedClickable(
                        enabled = !running,
                        onClick = { open = !open },
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            Jobs.list.update { all -> all.filterNot { it.id == job.id } }
                        },
                    ),
                )
                if (job.active) {
                    Surface(
                        Modifier.align(Alignment.TopStart).padding(8.dp),
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.primary,
                    ) { Text("Working now", Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium) }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(job.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(job.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = { Jobs.list.update { all -> all.filterNot { it.id == job.id } } },
                    enabled = !running,
                ) { Icon(Icons.Default.Delete, "Remove") }
            }
            if (job.progress > 0f) LinearProgressIndicator(progress = { job.progress }, modifier = Modifier.fillMaxWidth())
            if (job.done) {
                FilledTonalButton(
                    onClick = { Jobs.change(job.id) { it.copy(done = false, status = "Ready", progress = 0f) } },
                    enabled = !running,
                ) { Text("Run again") }
            }
            OutlinedButton(onClick = { open = !open }, enabled = !running) {
                Text(if (open) "Hide subtitle area" else "Set subtitle area")
            }
            if (open && !running) AreaPicker(job)
        }
    }
}

@Composable
private fun AreaPicker(job: Job) {
    var position by remember { mutableFloatStateOf(0.3f) }
    var shown by remember { mutableFloatStateOf(0.3f) }
    val preview by produceFrame(job.uri, shown)

    preview?.let { bitmap ->
        Box(Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height)) {
            Image(bitmap.asImageBitmap(), "Video preview", Modifier.matchParentSize())
            Canvas(Modifier.matchParentSize()) {
                drawRect(
                    Color(0x5500E5FF),
                    topLeft = Offset(0f, size.height * job.top),
                    size = Size(size.width, size.height * (job.bottom - job.top)),
                )
            }
        }
    }
    Text("Move to a moment with a subtitle")
    Slider(value = position, onValueChange = { position = it }, onValueChangeFinished = { shown = position })
    Text("Drag both ends so the box covers the subtitles")
    RangeSlider(
        value = job.top..job.bottom,
        onValueChange = { r ->
            if (r.endInclusive - r.start >= 0.08f) {
                Jobs.change(job.id) { it.copy(top = r.start, bottom = r.endInclusive, done = false) }
            }
        },
    )
    TextButton(onClick = {
        Jobs.list.update { all -> all.map { it.copy(top = job.top, bottom = job.bottom, done = false) } }
    }) { Text("Use this area for all videos") }
}

@Composable
private fun produceFrame(uri: Uri, position: Float): State<Bitmap?> {
    val context = LocalContext.current
    return produceState<Bitmap?>(null, uri, position) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
                    retriever.getFrameAtTime((ms * position).toLong() * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                } finally {
                    retriever.release()
                }
            }.getOrNull()
        }
    }
}
