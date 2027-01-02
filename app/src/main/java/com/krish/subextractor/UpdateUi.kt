// SPDX-License-Identifier: GPL-2.0-or-later
// The update strip above the bottom bar, and the choices in Settings.
package com.krish.subextractor

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.krish.subextractor.ui.components.OutlinedButton

/** Shown only when there is something to download or install. */
@Composable
fun UpdateStrip() {
    val state by Updater.state.collectAsState()
    val info = state.found ?: return
    if (state.dismissed) return
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val text = when {
                    state.downloading -> "Downloading ${Updater.label(info)} • ${(state.progress * 100).toInt()}%"
                    state.ready != null -> "${Updater.label(info)} is ready"
                    else -> "${Updater.label(info)} is available"
                }
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (state.downloading) {
                    TextButton(onClick = { Updater.cancelled = true }) { Text("Cancel") }
                } else {
                    TextButton(onClick = { Updater.state.value = state.copy(dismissed = true) }) { Text("Later") }
                    TextButton(onClick = { if (state.ready != null) Updater.install(context) else Updater.download(context) }) {
                        Text(if (state.ready != null) "Install" else "Download")
                    }
                }
            }
            if (state.message.isNotEmpty()) {
                Text(state.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (state.downloading) {
                LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 4.dp))
            }
        }
    }
}

@Composable
fun UpdateSettings() {
    val context = LocalContext.current
    val state by Updater.state.collectAsState()
    var beta by remember { mutableStateOf(Updater.beta(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val build = if (BuildConfig.CI_RUN > 0) " • build ${BuildConfig.CI_RUN}" else ""
    Text("Installed: ${Updater.installedName(context)}$build", style = MaterialTheme.typography.bodyMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(false to "Stable", true to "Beta").forEach { (value, name) ->
            FilterChip(
                selected = beta == value,
                onClick = {
                    beta = value
                    Updater.setBeta(context, value)
                    if (value && Build.VERSION.SDK_INT >= 33 &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                label = { Text(name) },
            )
        }
    }
    Text(
        if (beta) "Every passed build from GitHub Actions. You get a notification, usually within a few hours."
        else "Only published releases.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (state.message.isNotEmpty()) Text(state.message, style = MaterialTheme.typography.bodySmall)
    state.found?.let { Text("${Updater.label(it)} is available below.", style = MaterialTheme.typography.bodySmall) }
    OutlinedButton(
        onClick = {
            Updater.state.value = state.copy(dismissed = false)
            Updater.checkInBackground(context)
        },
        enabled = !state.checking && !state.downloading,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (state.checking) "Checking…" else "Check for updates") }
}
