// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright (C) 2026 AnantoArafin

package com.krish.subextractor.ui.screens

import com.krish.subextractor.UpdateSettings
import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.OutlinedButton
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.krish.subextractor.engine.EngineStatus
import com.krish.subextractor.model.ThemeMode
import com.krish.subextractor.model.formatBytes
import com.krish.subextractor.ui.StorageUiState
import com.krish.subextractor.ui.components.Banner
import com.krish.subextractor.ui.components.DestinationRow
import com.krish.subextractor.ui.components.ScreenHeader
import com.krish.subextractor.ui.components.ScreenHorizontalPadding
import com.krish.subextractor.ui.components.SoftIconButton
import androidx.compose.material3.TextButton
import com.krish.subextractor.ui.components.ToggleRow
import com.krish.subextractor.ui.components.WorkbenchCard

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    themeMode: ThemeMode,
    onSetTheme: (ThemeMode) -> Unit,
    destinationSet: Boolean,
    destinationLabel: String,
    defaultFolderEnabled: Boolean,
    onSetDefaultFolder: (Boolean) -> Unit,
    onChooseDestination: () -> Unit,
    storage: StorageUiState,
    onRefreshStorage: () -> Unit,
    onClearStaging: () -> Unit,
    onClearCache: () -> Unit,
    notificationsAllowed: Boolean,
    notificationsEnabled: Boolean,
    onSetNotificationsEnabled: (Boolean) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    batteryOptimized: Boolean,
    onDisableBatteryOptimization: () -> Unit,
    engine: EngineStatus,
    onRefreshEngine: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    var showLicenses by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { onRefreshStorage() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(ScreenHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SoftIconButton(Icons.Rounded.ArrowBack, "Back", onBack)
            Spacer(Modifier.width(14.dp))
            ScreenHeader(title = "Settings")
        }
        Section("Theme") {
            ThemeMode.entries.forEach { mode ->
                Row(
                    Modifier.fillMaxWidth().clickable { onSetTheme(mode) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = mode == themeMode, onClick = { onSetTheme(mode) })
                    Spacer(Modifier.width(8.dp))
                    Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Section("Saving") {
            ToggleRow(
                title = "Always use one folder",
                subtitle = "Skip the folder question for muxing and extraction",
                icon = Icons.Rounded.Folder,
                checked = defaultFolderEnabled,
                onChange = onSetDefaultFolder,
            )
            DestinationRow(
                label = "Output folder",
                sublabel = if (destinationSet) destinationLabel else "Not chosen yet",
                isSet = destinationSet,
                onClick = onChooseDestination,
            )
            Text(
                "App storage: ${formatBytes(storage.totalBytes)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onClearStaging, modifier = Modifier.weight(1f)) { Text("Clear staged", maxLines = 1) }
                OutlinedButton(onClick = onClearCache, modifier = Modifier.weight(1f)) { Text("Clear cache", maxLines = 1) }
            }
        }
        Section("Background") {
            ToggleRow(
                title = "Notifications",
                subtitle = if (notificationsAllowed) "Tell me when a job finishes" else "Blocked in Android settings",
                icon = Icons.Rounded.Notifications,
                checked = notificationsAllowed && notificationsEnabled,
                onChange = { if (!notificationsAllowed) onOpenNotificationSettings() else onSetNotificationsEnabled(it) },
            )
            if (batteryOptimized) {
                Text(
                    "Android may stop long jobs while the screen is off.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = onDisableBatteryOptimization, modifier = Modifier.fillMaxWidth()) {
                    Text("Keep running in background")
                }
            }
        }
        Section("Engine") {
            Text(
                when {
                    engine.ready -> "Ready · MKVToolNix (${engine.toolCount} programs) and FFmpeg · ${engine.abi}"
                    !engine.checked -> "Checking…"
                    else -> "Not ready · ${engine.abi}"
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            val message = engine.message
            if (engine.checked && !engine.ready && message != null) Banner(message, isError = true)
            TextButton(onClick = onRefreshEngine) { Text("Check again") }
        }
        Section("Updates") { UpdateSettings() }
        Section("App") {
            Link("About Muxen", onOpenAbout)
            Link("Licences and source") { showLicenses = true }
        }
    }
    if (showLicenses) LicensesDialog(onClose = { showLicenses = false })
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    WorkbenchCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Link(text: String, onClick: () -> Unit) {
    Text(
        "$text  →",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
    )
}

@Composable
private fun LicensesDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val notice = remember {
        runCatching {
            val text = context.assets.open("NOTICE.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
            val gpl = context.assets.open("LICENSE").bufferedReader(Charsets.UTF_8).use { it.readText() }
            text + "\n\n" + gpl
        }.getOrElse { "The license text could not be read. Open the project repository to read it." }
    }
    val licenseNames = remember {
        runCatching { context.assets.list("licenses")?.sorted().orEmpty() }.getOrDefault(emptyList())
    }
    var openLicense by remember { mutableStateOf<String?>(null) }
    val openText = remember(openLicense) {
        openLicense?.let { name ->
            runCatching {
                context.assets.open("licenses/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrElse { "The license text could not be read." }
        }
    }
    Dialog(onDismissRequest = onClose) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    if (openLicense == null) "Licenses and source" else openLicense!!.removeSuffix(".txt"),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    if (openLicense == null) {
                        Text(
                            notice,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (licenseNames.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text("Full license texts", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
                            licenseNames.forEach { name ->
                                TextButton(onClick = { openLicense = name }) { Text(name.removeSuffix(".txt")) }
                            }
                        }
                    } else {
                        Text(
                            openText.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (openLicense != null) {
                        TextButton(onClick = { openLicense = null }) { Text("Back") }
                    }
                    TextButton(onClick = onClose) { Text("Close") }
                }
            }
        }
    }
}
