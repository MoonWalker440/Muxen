// SPDX-License-Identifier: GPL-2.0-or-later
// The Tools and Presets tabs, tool search, the side menu and the running-job strip.
package com.krish.subextractor

import com.krish.subextractor.ui.components.OutlinedButton
import android.widget.Toast
import com.krish.subextractor.core.timeLeft
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.Hub
import com.krish.subextractor.core.hubOf
import com.krish.subextractor.core.isHeavy
import com.krish.subextractor.core.needsInternet
import com.krish.subextractor.job.JobManager
import com.krish.subextractor.job.JobStatus
import com.krish.subextractor.ui.theme.Accent
import com.krish.subextractor.ui.theme.AccentColor
import com.krish.subextractor.ui.theme.Status
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun cardBorder() = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

/** The one card style of these screens: flat, with a thin border. */
@Composable
internal fun Panel(tinted: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        // A tinted panel takes a little of the accent, to mark the place to start.
        color = if (tinted) colors.primary.copy(alpha = 0.08f).compositeOver(colors.surfaceContainer) else colors.surfaceContainer,
        border = if (tinted) BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)) else cardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** Kept outside the screen, so the list is where you left it. */
object ToolsPlace {
    var hub by mutableStateOf<Hub?>(null)
    val list = LazyListState()
}

private fun matches(tool: Tool, query: String) = query.trim().split(' ').filter { it.isNotEmpty() }
    .all { "${tool.title} ${tool.line} ${tool.group} ${hubOf(tool.id).title}".contains(it, ignoreCase = true) }

@Composable
private fun ToolRow(tool: Tool, starred: Boolean?, running: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = MaterialTheme.shapes.large, color = colors.surfaceContainer, border = cardBorder(), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val heavy = isHeavy(tool.id)
            Icon(
                if (heavy) Icons.Rounded.LocalFireDepartment else Icons.Rounded.Bolt,
                contentDescription = if (heavy) "Heavy work" else "Fast",
                tint = if (heavy) Status.Heavy else Status.Fast,
                modifier = Modifier.size(20.dp),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(tool.title, style = MaterialTheme.typography.titleMedium)
                Text(if (running) "Running…" else tool.line, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (needsInternet(tool.id)) {
                Icon(Icons.Rounded.Language, "Needs internet", tint = Status.Online, modifier = Modifier.size(18.dp))
            }
            if (starred != null) {
                IconButton(onClick = { Favourites.toggle(context, tool.id) }) {
                    Icon(
                        if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = if (starred) "Remove from favourites" else "Add to favourites",
                        tint = colors.primary,
                    )
                }
            } else {
                Spacer(Modifier.width(10.dp))
            }
        }
    }
}

@Composable
fun ToolsScreen() {
    val context = LocalContext.current
    val favourites by Favourites.ids.collectAsState()
    val state by ToolJobs.state.collectAsState()
    LaunchedEffect(Unit) { Favourites.load(context) }
    val hub = ToolsPlace.hub
    // Starred tools come first; the rest keep the order of their group.
    val shown = listedTools().filter { hub == null || hubOf(it.id) == hub }
        .sortedWith(compareBy<Tool> { it.id !in favourites }.thenBy { hubOf(it.id) })

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(selected = hub == null, onClick = { ToolsPlace.hub = null }, label = { Text("All (${listedTools().size})") })
            Hub.entries.forEach {
                FilterChip(selected = hub == it, onClick = { ToolsPlace.hub = it }, label = { Text(it.title) })
            }
        }
        LazyColumn(state = ToolsPlace.list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(shown, key = { it.id }) { tool ->
                ToolRow(tool, tool.id in favourites, state.running == tool.id) { ToolJobs.openTool(tool.id) }
            }
        }
    }
}

/** Full-screen search over every tool. */
@Composable
fun SearchDialog(initial: String, onClose: () -> Unit) {
    var query by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    FullPage("Search", onClose = onClose) {
        OutlinedTextField(
            query,
            { query = it },
            label = { Text("Tool name or what it does") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().focusRequester(focus).padding(bottom = 8.dp),
        )
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        val found = listedTools().filter { matches(it, query) }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(found, key = { it.id }) { tool ->
                ToolRow(tool, null, false) {
                    onClose()
                    ToolJobs.openTool(tool.id)
                }
            }
            if (found.isEmpty()) item { Text("No tool matches.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Saved choices, where results go, and backup. */
@Composable
fun PresetsScreen() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var version by remember { mutableStateOf(0) }
    var folder by remember { mutableStateOf(SaveFolder.name(context)) }
    val saved = remember(version) {
        listedTools().flatMap { tool -> Presets.load(context, tool.id).keys.map { tool to it } }
    }
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { SaveFolder.choose(context, uri) }.onFailure { toast("This folder cannot be used") }
            folder = SaveFolder.name(context)
        }
    }
    val backUp = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) toast(runCatching { Backup.write(context, uri); "Settings saved" }.getOrElse { it.message ?: "Could not save" })
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            toast(runCatching { Backup.read(context, uri); "Settings restored" }.getOrElse { "Could not restore this file" })
            version++
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Presets", style = MaterialTheme.typography.headlineSmall)
        Panel {
            if (saved.isEmpty()) Text("Save a preset at the bottom of any tool page.", color = colors.onSurfaceVariant)
            saved.forEachIndexed { i, (tool, name) ->
                if (i > 0) HorizontalDivider()
                Column(
                    Modifier.fillMaxWidth().clickable {
                        Shortcuts.preset = name
                        ToolJobs.openTool(tool.id)
                    }.padding(vertical = 6.dp),
                ) {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Text(tool.title, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        val flows = remember(version) { Workflows.saved(context) }
        Panel {
            Column(Modifier.fillMaxWidth().clickable { Workflows.open.value = true }.padding(vertical = 6.dp)) {
                Text("Workflows", style = MaterialTheme.typography.titleSmall)
                Text("Chain tools step by step", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            flows.forEach { (name, steps) ->
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().clickable { Workflows.load(name, steps) }.padding(vertical = 6.dp)) {
                    Text(name, style = MaterialTheme.typography.titleSmall)
                    Text("${steps.size} steps", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
        Panel {
            Text("Results are saved to: $folder")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Change folder") }
                TextButton(onClick = {
                    SaveFolder.reset(context)
                    folder = SaveFolder.name(context)
                }) { Text("Use default") }
            }
        }
        Panel { NotifySettings() }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { backUp.launch("muxen-settings.json") }) { Text("Back up") }
            OutlinedButton(onClick = { restore.launch(arrayOf("*/*")) }) { Text("Restore") }
        }
    }
}

/** Shortcuts only; the tools themselves live on their own tab. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppDrawer(open: Boolean, onPurge: () -> Unit, onSettings: () -> Unit, onAbout: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    var purged by remember { mutableStateOf(0) }
    var size by remember { mutableStateOf("") }
    LaunchedEffect(open, purged) {
        if (!open) return@LaunchedEffect
        // Clearing runs in the background, so the size is read a moment later.
        if (purged > 0) kotlinx.coroutines.delay(800)
        size = withContext(Dispatchers.IO) {
            val bytes = context.cacheDir.walkBottomUp().filter(File::isFile).sumOf { it.length() }
            android.text.format.Formatter.formatShortFileSize(context, bytes)
        }
    }

    @Composable
    fun item(label: String, action: () -> Unit) = NavigationDrawerItem(
        label = { Text(label) },
        selected = false,
        onClick = {
            onClose()
            action()
        },
        modifier = Modifier.padding(horizontal = 12.dp),
    )

    ModalDrawerSheet {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
            Text("Muxen", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp))
            item("Workflow builder") { Workflows.open.value = true }
            item("Wi-Fi drop") { WifiDrop.open.value = true }
            item("Name glossary") { ToolJobs.openTool("glossary") }
            item("Font finder") { ToolJobs.openTool("fonts") }
            item("Feeds and link lists") { ToolJobs.openTool("feed") }
            HorizontalDivider(Modifier.padding(horizontal = 28.dp, vertical = 12.dp))
            Row(Modifier.padding(horizontal = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Temporary files: $size", modifier = Modifier.weight(1f))
                TextButton(onClick = { onPurge(); purged++ }) { Text("Clear") }
            }
            FlowRow(Modifier.padding(horizontal = 28.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentColor.entries.forEach {
                    FilterChip(selected = Accent.chosen == it, onClick = { Accent.set(context, it) }, label = { Text(it.label) })
                }
            }
            Text(
                "Accent for the AMOLED theme", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 28.dp),
            )
            HorizontalDivider(Modifier.padding(horizontal = 28.dp, vertical = 12.dp))
            item("Settings", onSettings)
            item("About", onAbout)
        }
    }
}

private data class Running(val title: String, val status: String, val fraction: Float?, val canPause: Boolean)

@Composable
private fun runningJobs(): List<Running> {
    val tool by ToolJobs.state.collectAsState()
    val mux by JobManager.status.collectAsState()
    val extracting by Jobs.list.collectAsState()
    val extractRunning by Jobs.running.collectAsState()
    return listOfNotNull(
        tool.running?.let { Running(tool.title, tool.status, tool.fraction, true) },
        (mux as? JobStatus.Running)?.let { Running(it.title, it.detail, it.progress, false) },
        extracting.firstOrNull { extractRunning && it.active }?.let { Running(it.name, it.status, it.progress, false) },
    )
}

/** How many jobs run right now, for the bottom bar. */
@Composable
fun runningCount(): Int = runningJobs().size

/** What is running now, shown above the bottom bar on every page but Tasks. */
@Composable
fun RunningStrip(onClick: () -> Unit) {
    val job = runningJobs().firstOrNull() ?: return
    val paused by Guard.paused.collectAsState()
    val start = remember(job.title) { System.currentTimeMillis() to (job.fraction ?: 0f) }
    val fraction = job.fraction
    val details = listOfNotNull(
        job.title,
        job.status + if (fraction != null) " (${(fraction * 100).toInt()}%)" else "",
        fraction?.let { timeLeft(System.currentTimeMillis() - start.first, start.second, it) }?.takeIf { it.isNotEmpty() && !paused },
    ).joinToString(" • ")
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = cardBorder(),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column {
            Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.HourglassEmpty, null, modifier = Modifier.size(18.dp))
                Text(
                    details, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 12.dp),
                )
                if (job.canPause) {
                    IconButton(onClick = { Guard.paused.value = !paused }) {
                        Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (paused) "Resume" else "Pause")
                    }
                }
            }
            val bar = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 6.dp)
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = bar) else LinearProgressIndicator(bar)
        }
    }
}
