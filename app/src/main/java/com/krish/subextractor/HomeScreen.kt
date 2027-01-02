// SPDX-License-Identifier: GPL-2.0-or-later
// The Home tab: search, start from a file or a link, and the six groups of tools.
package com.krish.subextractor

import com.krish.subextractor.ui.components.FilePreview
import com.krish.subextractor.ui.components.OutlinedButton
import com.krish.subextractor.ui.components.Button
import android.content.Context
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.BorderStroke
import android.widget.Toast
import android.speech.RecognizerIntent
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.FileType
import com.krish.subextractor.core.Hub
import com.krish.subextractor.core.fileType
import com.krish.subextractor.core.hubOf
import com.krish.subextractor.core.quickActions
import com.krish.subextractor.engine.MediaInfoProbe
import com.krish.subextractor.engine.MediaInfoReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The tools a user can see. */
internal fun listedTools() = TOOLS.filterNot { it.hidden }

internal fun hubIcon(hub: Hub): ImageVector = when (hub) {
    Hub.MUX -> Icons.Rounded.Tune
    Hub.SUBTITLES -> Icons.Rounded.Subtitles
    Hub.VIDEO -> Icons.Rounded.Movie
    Hub.AUDIO -> Icons.Rounded.GraphicEq
    Hub.LINKS -> Icons.Rounded.Link
    Hub.CHECKS -> Icons.Rounded.Verified
}

private fun displayName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

/** A few words on each track, read in place without copying the file. */
private fun trackSummary(context: Context, uri: Uri, name: String): List<String> {
    val report: MediaInfoReport = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { MediaInfoProbe.read("/proc/self/fd/${it.fd}", name) }
    }.getOrNull() ?: return emptyList()

    fun words(kind: String, label: String): List<String> {
        val found = ArrayList<String>()
        for (section in report.sectionsOf(kind)) {
            section.fields.firstOrNull { it.label == label }?.let { found.add(it.value) }
        }
        return found
    }

    val lines = ArrayList<String>()
    val format = words("Video", "Format").firstOrNull()
    if (format != null) {
        val height = words("Video", "Height").firstOrNull().orEmpty().filter { it.isDigit() }
        lines.add("Video: $format" + if (height.isEmpty()) "" else " ${height}p")
    }
    val audio = words("Audio", "Format")
    if (audio.isNotEmpty()) {
        val named = words("Audio", "Language").ifEmpty { audio }
        lines.add("Audio: " + named.distinct().take(3).joinToString("/"))
    }
    val subs = words("Text", "Format")
    if (subs.isNotEmpty()) lines.add("Subs: ${subs.size} ${subs.distinct().take(2).joinToString("/")}")
    return lines
}

private fun actionLabel(action: String) = when (action) {
    "@inspect" -> "Inspect"
    "@mux" -> "Mux"
    "@subs" -> "OCR subtitles"
    else -> TOOLS.firstOrNull { it.id == action }?.title ?: action
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    onMenu: () -> Unit,
    onSearch: (String) -> Unit,
    onSettings: () -> Unit,
    onHub: (Hub) -> Unit,
    onPasteLink: () -> Unit,
    onBatch: () -> Unit,
    onInspect: (Uri) -> Unit,
    onMux: (Uri) -> Unit,
    onSubtitles: (Uri, String) -> Unit,
    onOcr: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val favourites by Favourites.ids.collectAsState()
    val records by TaskLog.list.collectAsState()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        Favourites.load(context)
        withContext(Dispatchers.IO) { TaskLog.load(context) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            chosen = uri.toString()
        }
    }
    val tools = listedTools()
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val speak = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let(onSearch)
    }
    val clipboard = LocalClipboardManager.current
    // The clipboard is only read when the button is tapped.
    fun openCopied() {
        val links = Regex("""https?://\S+""").findAll(clipboard.getText()?.text.orEmpty()).map { it.value }.toList()
        if (links.isEmpty()) return toast("No link in the clipboard")
        Links.back()
        Links.setUrl(links.joinToString("\n"))
        Links.show()
        Links.openLink()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMenu) { Icon(Icons.Rounded.Menu, "Menu") }
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text("Muxen", style = MaterialTheme.typography.headlineSmall)
                Text("Master your media. Own every detail", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings") }
        }

        Box {
            Surface(
                onClick = { onSearch("") },
                shape = CircleShape,
                color = colors.surfaceContainer,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Row(Modifier.padding(start = 18.dp, top = 6.dp, bottom = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Search, null, tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Search tools or tags…", color = colors.onSurfaceVariant, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        runCatching { speak.launch(ask) }.onFailure { toast("This phone has no voice input") }
                    }) { Icon(Icons.Rounded.Mic, "Search by voice", tint = colors.onSurfaceVariant) }
                }
            }
            Surface(
                shape = CircleShape,
                color = colors.surfaceContainerHigh,
                border = BorderStroke(1.dp, colors.outline),
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 44.dp),
            ) {
                Text("${tools.size} tools", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp))
            }
        }
        // Starred tools first, then the last ones used.
        val quick = (favourites.toList().sorted() + records.mapNotNull { it.tool }).distinct()
            .mapNotNull { id -> tools.firstOrNull { it.id == id } }.take(6)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            quick.forEach { tool -> AssistChip(onClick = { ToolJobs.openTool(tool.id) }, label = { Text(tool.title) }) }
            AssistChip(onClick = onOcr, label = { Text("Hard-sub OCR") })
            AssistChip(onClick = { Workflows.open.value = true }, label = { Text("Workflow") })
        }

        Panel(tinted = true) {
            val uri = chosen?.let(Uri::parse)
            if (uri == null) {
                Text("Start with a file or a link", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StartButton("Open file", Icons.Rounded.FolderOpen, Modifier.weight(1f).fillMaxHeight()) { pick.launch(arrayOf("*/*")) }
                    StartButton("Paste link", Icons.Rounded.Link, Modifier.weight(1f).fillMaxHeight(), onClick = onPasteLink)
                    StartButton("Copied URL", Icons.Rounded.ContentPaste, Modifier.weight(1f).fillMaxHeight(), "opens at once", ::openCopied)
                }
                Button(onClick = onBatch, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Repeat, null)
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text("Batch mux a season")
                        Text("Many files or episodes", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                    }
                }
                Surface(onClick = onPasteLink, shape = MaterialTheme.shapes.medium, color = colors.surfaceContainerHigh, border = cardBorder()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Bolt, null, tint = colors.primary)
                        Text(
                            "Link → Translate subtitles → Mux", style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                        )
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = colors.onSurfaceVariant)
                    }
                }
            } else {
                val name = displayName(context, uri)
                val type = fileType(name)
                val summary by produceState(emptyList<String>(), chosen) {
                    value = withContext(Dispatchers.IO) { trackSummary(context, uri, name) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Selected file", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { chosen = null }) { Icon(Icons.Rounded.Close, "Remove file") }
                }
                FilePreview(uri)
                if (summary.isNotEmpty()) {
                    Text(summary.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = colors.primary)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    quickActions(type).forEach { action ->
                        AssistChip(
                            onClick = {
                                when (action) {
                                    "@inspect" -> onInspect(uri)
                                    "@mux" -> onMux(uri)
                                    "@subs" -> onSubtitles(uri, name)
                                    else -> ToolJobs.openWith(action, uri, type == FileType.SUBTITLE)
                                }
                            },
                            label = { Text(actionLabel(action)) },
                        )
                    }
                }
            }
        }

        Hub.entries.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { hub ->
                    Surface(
                        onClick = { onHub(hub) },
                        shape = MaterialTheme.shapes.large,
                        color = colors.surfaceContainer,
                        border = cardBorder(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(hubIcon(hub), null, tint = colors.primary)
                            Text(hub.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                            Text("${tools.count { hubOf(it.id) == hub }} tools", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                            Text(hub.line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 2, minLines = 2)
                        }
                    }
                }
            }
        }
    }
}

/** One of the three equal ways to start, drawn small enough to sit side by side. */
@Composable
private fun StartButton(label: String, icon: ImageVector, modifier: Modifier, note: String? = null, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null)
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
}
