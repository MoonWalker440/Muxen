// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui.screens

import com.krish.subextractor.ui.components.FilePreview
import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.OutlinedButton
import com.krish.subextractor.ui.components.Button
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.krish.subextractor.engine.AttachmentInfo
import com.krish.subextractor.engine.EngineStatus
import com.krish.subextractor.engine.Identification
import androidx.compose.material3.TextButton
import com.krish.subextractor.LinkAction
import com.krish.subextractor.core.LinkFile
import com.krish.subextractor.engine.MediaInfoField
import com.krish.subextractor.engine.MediaInfoProbe
import com.krish.subextractor.engine.MediaInfoReport
import com.krish.subextractor.engine.MediaInfoSection
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.model.formatDuration
import com.krish.subextractor.ui.InspectUiState
import com.krish.subextractor.ui.components.Banner
import com.krish.subextractor.ui.components.HeroCard
import com.krish.subextractor.ui.components.EmptyStateCard
import com.krish.subextractor.ui.components.FeatureRow
import com.krish.subextractor.ui.components.InfoChip
import com.krish.subextractor.ui.components.LocalBottomDockInset
import com.krish.subextractor.ui.components.PillTabs
import com.krish.subextractor.ui.components.ScreenHeader
import com.krish.subextractor.ui.components.ScreenHorizontalPadding
import com.krish.subextractor.ui.components.SectionHeader
import com.krish.subextractor.ui.components.WorkbenchCard

/** Tab title for the native mkvinfo tree. It is added after the MediaInfo section tabs. */
private const val TREE_TAB = "Element tree"

@Composable
fun InspectScreen(
    state: InspectUiState,
    engine: EngineStatus,
    onPickFile: () -> Unit,
    onSetTab: (Int) -> Unit,
    onToLab: () -> Unit,
    onToExtract: () -> Unit,
    onCopyTree: () -> Unit,
    onPasteLink: () -> Unit,
    onRemote: (LinkFile, LinkAction) -> Unit,
) {
    val bottomInset = LocalBottomDockInset.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomInset + 28.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding).padding(top = 20.dp, bottom = 10.dp)) {
                ScreenHeader(title = "Inspect")
                if (state.info != null) {
                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(onClick = onPickFile) {
                        Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Inspect another file")
                    }
                    TextButton(onClick = onPasteLink) { Text("Paste a link") }
                }
            }
        }

        if (state.loading) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 56.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(modifier = Modifier.size(42.dp), strokeWidth = 4.dp)
                        Spacer(Modifier.height(16.dp))
                        Text("Reading ${state.loadingName ?: "file"}…", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(4.dp))
                        Text("One moment", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else if (state.error != null) {
            item {
                Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Banner(state.error, isError = true)
                    if (!engine.ready) Banner(engine.message ?: "The native engine is not ready.", isWarning = true)
                }
            }
        } else if (state.info == null) {
            item {
                Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    HeroCard(
                        icon = Icons.Rounded.Search,
                        title = "Look inside a file",
                        line = "Tracks, codecs, languages",
                        chips = listOf("MKV", "MP4", "WebM", "MOV", "AVI", "TS", "FLAC", "MP3"),
                        primaryLabel = "Choose file",
                        onPrimary = onPickFile,
                        secondaryLabel = "Paste a link",
                        onSecondary = onPasteLink,
                    )
                }
            }
        } else {
            val info = state.info
            val report = state.mediaInfo ?: MediaInfoProbe.fromIdentification(info)
            val kinds = report.kinds
            val tabs = kinds + TREE_TAB
            val tabIndex = state.tab.coerceIn(0, tabs.lastIndex)
            item {
                Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    FileInfoLine(info)
                    java.io.File(info.fileName).takeIf { it.isFile }?.let { FilePreview(android.net.Uri.fromFile(it)) }
                    if (info.errors.isNotEmpty()) Banner(info.errors.joinToString("\n"), isError = true)
                    if (info.warnings.isNotEmpty()) Banner(info.warnings.joinToString("\n"), isWarning = true)
                    if (!report.fromMediaInfo) {
                        Banner("MediaInfo is not available on this device. These details come from mkvmerge.", isWarning = true)
                    }
                    if (state.convertedWithFfmpeg) {
                        Banner("FFmpeg made a Matroska working copy of this ${info.containerType} file. Mux and Extract use that copy.", isWarning = false)
                    } else if (state.conversionError != null) {
                        Banner(state.conversionError, isWarning = true)
                    }
                    state.note?.let { Banner(it, isWarning = true) }
                    val remote = state.remote
                    if (remote != null) {
                        Button(onClick = { onRemote(remote, LinkAction.MUX) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                            Text("Download and mux")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(onClick = { onRemote(remote, LinkAction.EXTRACT) }, modifier = Modifier.weight(1f).height(48.dp)) {
                                Text("Extract", maxLines = 1)
                            }
                            FilledTonalButton(onClick = { onRemote(remote, LinkAction.AUDIO) }, modifier = Modifier.weight(1f).height(48.dp)) {
                                Text("Audio only", maxLines = 1)
                            }
                        }
                    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        FilledTonalButton(
                            onClick = onToLab,
                            enabled = state.conversionError == null || info.isMatroska,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Send to Mux", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onToExtract,
                            enabled = state.conversionError == null || info.isMatroska,
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Icon(Icons.Rounded.CallSplit, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Extract", maxLines = 1)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
            item { PillTabs(tabs = tabs, selectedIndex = tabIndex, onSelect = onSetTab) }
            item { Spacer(Modifier.height(6.dp)) }
            if (tabIndex == kinds.size) {
                treeItems(state.tree, state.treeError, onCopyTree)
            } else {
                sectionItems(report, kinds[tabIndex], info)
            }
        }
    }
}

/** Plain file line: name, container, title, duration and size. Kept flat, without a card. */
@Composable
private fun FileInfoLine(info: Identification) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(Icons.Rounded.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(info.fileName, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    info.containerType,
                    info.title?.takeIf { it.isNotBlank() }?.let { "“$it”" },
                    info.tracks.size.let { "$it ${if (it == 1) "track" else "tracks"}" },
                    info.durationMs?.let { formatDuration(it) },
                    info.sizeBytes?.let { formatBytes(it) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Shows every MediaInfo section of one kind, for example all "Video #1", "Video #2" cards. */
private fun LazyListScope.sectionItems(report: MediaInfoReport, kind: String, info: Identification) {
    val sections = report.sectionsOf(kind)
    if (sections.isEmpty()) {
        item {
            Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding).padding(top = 6.dp)) {
                Banner("No $kind section in this file.", isWarning = true)
            }
        }
    } else {
        items(sections.size) { index ->
            Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 6.dp)) {
                MediaInfoSectionCard(sections[index])
            }
        }
    }
    // MediaInfo does not list attachments. Keep them here so they can still be seen.
    if (kind == "Menu" && info.attachments.isNotEmpty()) {
        item {
            Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 6.dp)) {
                WorkbenchCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.AttachFile, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("Attachments (${info.attachments.size})", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        }
                        info.attachments.forEach { attachment -> AttachmentRow(attachment) }
                    }
                }
            }
        }
    }
}

/** One MediaInfo section in a card: heading with kind icon, then the MediaInfo rows in order. */
@Composable
private fun MediaInfoSectionCard(section: MediaInfoSection) {
    val (container, content) = sectionColors(section.kind)
    WorkbenchCard {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(container),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(sectionIcon(section.kind), contentDescription = null, tint = content, modifier = Modifier.size(18.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(section.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.height(2.dp))
            section.fields.forEach { field -> MediaInfoFieldRow(field) }
        }
    }
}

@Composable
private fun MediaInfoFieldRow(field: MediaInfoField) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            field.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(132.dp),
        )
        Text(
            field.value,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun sectionIcon(kind: String): ImageVector = when (kind) {
    "General" -> Icons.Rounded.Description
    "Video" -> Icons.Rounded.Movie
    "Audio" -> Icons.Rounded.MusicNote
    "Text" -> Icons.Rounded.Subtitles
    "Image" -> Icons.Rounded.Image
    "Menu" -> Icons.Rounded.MenuBook
    else -> Icons.Rounded.Extension
}

@Composable
private fun sectionColors(kind: String): Pair<Color, Color> {
    val c = MaterialTheme.colorScheme
    return when (kind) {
        "Video" -> c.tertiaryContainer to c.onTertiaryContainer
        "Audio" -> c.secondaryContainer to c.onSecondaryContainer
        "Text" -> c.primaryContainer to c.onPrimaryContainer
        else -> c.surfaceContainerHighest to c.onSurfaceVariant
    }
}

@Composable
private fun AttachmentRow(attachment: AttachmentInfo) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Description, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(attachment.fileName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(attachment.contentType, formatBytes(attachment.sizeBytes), attachment.description.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun LazyListScope.treeItems(tree: String?, treeError: String?, onCopy: () -> Unit) {
    item {
        Column(modifier = Modifier.padding(horizontal = ScreenHorizontalPadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (tree.isNullOrBlank()) {
                EmptyStateCard(
                    icon = Icons.Rounded.Terminal,
                    title = "No element tree",
                    body = treeError ?: "mkvinfo did not return any elements for this file.",
                    compact = true,
                )
            } else {
                SectionHeader(
                    title = "mkvinfo tree",
                    subtitle = "${tree.lines().size} elements shown. Tree mode stops at the first cluster, like mkvinfo on the desktop.",
                    trailing = {
                        TextButton(onClick = onCopy) { Text("Copy") }
                    },
                )
                Surface(shape = MaterialTheme.shapes.large, color = Color(0xFF0B1116), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = tree,
                        color = Color(0xFFDDF5B3),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(16.dp),
                    )
                }
            }
        }
    }
}
