// SPDX-License-Identifier: GPL-2.0-or-later

package com.krish.subextractor

import android.text.format.DateUtils
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AssistChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Link
import com.krish.subextractor.ui.AppDestination
import com.krish.subextractor.ui.components.ScreenHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Start page: the three tools and the latest subtitles. */
@Composable
fun HomeScreen(onOpen: (AppDestination) -> Unit, onPasteLink: () -> Unit, onBatch: () -> Unit, onTools: () -> Unit) {
    val context = LocalContext.current
    val entries by History.list.collectAsState()
    val favourites by Favourites.ids.collectAsState()
    LaunchedEffect(Unit) { Favourites.load(context) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { History.load(context) } }
    val colors = MaterialTheme.colorScheme

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenHeader("Muxen", subtitle = "Your video toolbox")
        Spacer(Modifier.height(4.dp))
        ToolCard(
            Icons.Rounded.Subtitles, "Extract subtitles", "Extract, erase or translate",
            colors.primaryContainer, colors.onPrimaryContainer,
            Modifier.fillMaxWidth().height(180.dp),
        ) { onOpen(AppDestination.Subtitles) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolCard(
                Icons.Rounded.Tune, "Mux", "Merge and edit",
                colors.secondaryContainer, colors.onSecondaryContainer,
                Modifier.weight(1f).height(160.dp),
            ) { onOpen(AppDestination.Lab) }
            ToolCard(
                Icons.Rounded.Search, "Inspect", "File details",
                colors.tertiaryContainer, colors.onTertiaryContainer,
                Modifier.weight(1f).height(160.dp),
            ) { onOpen(AppDestination.Inspect) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolCard(
                Icons.Rounded.Link, "From a link", "Links and queue",
                colors.surfaceContainerHigh, colors.onSurface,
                Modifier.weight(1f).height(160.dp), onPasteLink,
            )
            ToolCard(
                Icons.Rounded.LibraryAdd, "Batch mux", "Whole season",
                colors.surfaceContainerHigh, colors.onSurface,
                Modifier.weight(1f).height(160.dp), onBatch,
            )
        }
        ToolCard(
            Icons.Rounded.Build, "All tools", "${TOOLS.size} tools: sync, convert, clean, upload",
            colors.secondaryContainer, colors.onSecondaryContainer,
            Modifier.fillMaxWidth().height(140.dp), onTools,
        )
        if (favourites.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TOOLS.filter { it.id in favourites }.forEach { tool ->
                    AssistChip(onClick = { ToolJobs.openTool(tool.id) }, label = { Text(tool.title) })
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = TaskLog::show, modifier = Modifier.weight(1f)) { Text("Tasks") }
            OutlinedButton(onClick = { ErrorReport.copy(context) }, modifier = Modifier.weight(1f)) { Text("Error report") }
        }
        if (entries.isNotEmpty()) {
            Text("Recent", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            entries.sortedByDescending { it.time }.take(3).forEach { entry ->
                Surface(
                    onClick = { onOpen(AppDestination.History) },
                    shape = MaterialTheme.shapes.large,
                    color = colors.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.History, contentDescription = null, tint = colors.primary)
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(entry.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                DateUtils.getRelativeTimeSpanString(entry.time).toString(),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCard(
    icon: ImageVector,
    title: String,
    line: String,
    container: Color,
    content: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.extraLarge, color = container, contentColor = content, modifier = modifier) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(40.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(line, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
