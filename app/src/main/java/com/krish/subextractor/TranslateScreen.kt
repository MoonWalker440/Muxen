package com.krish.subextractor

import com.krish.subextractor.ui.components.FilePreview
import com.krish.subextractor.ui.components.FilledTonalButton
import com.krish.subextractor.ui.components.OutlinedButton
import com.krish.subextractor.ui.components.Button
import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.krish.subextractor.ui.components.EmptyStateCard
import com.krish.subextractor.ui.components.ScreenHeader
import com.krish.subextractor.ui.components.ScreenHorizontalPadding
import kotlinx.coroutines.flow.update

/** Translates .srt, .vtt, .ass and .ssa files that already exist. */
@Composable
fun TranslateFiles(modes: @Composable () -> Unit) {
    val context = LocalContext.current
    val files by SubFiles.list.collectAsState()
    val running by SubFiles.running.collectAsState()
    val prefs = remember { context.getSharedPreferences("settings", 0) }
    var folder by remember { mutableStateOf(prefs.getString("folder", null)) }
    var translation by remember { mutableStateOf(TranslateSettings.load(prefs)) }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        var id = System.currentTimeMillis()
        val added = uris.mapNotNull { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: return@mapNotNull null
            if (name.substringAfterLast('.').lowercase() !in listOf("srt", "vtt", "ass", "ssa")) return@mapNotNull null
            SubFile(id++, uri, name)
        }
        SubFiles.list.update { it + added }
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
        val intent = Intent(context, TranslateService::class.java)
        if (running) {
            context.startService(intent.setAction(TranslateService.ACTION_CANCEL))
        } else {
            intent.putExtra(TranslateService.EXTRA_FOLDER, folder)
            ContextCompat.startForegroundService(context, intent)
            if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        topBar = {
            ScreenHeader(
                "Subtitles", subtitle = "Translate subtitle files",
                modifier = Modifier.padding(horizontal = ScreenHorizontalPadding, vertical = 12.dp),
            )
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp)) {
                    val hint = when {
                        folder == null -> "Choose a save folder to start"
                        translation.target.isEmpty() -> "Choose a language to start"
                        else -> null
                    }
                    if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = { startOrCancel() },
                        enabled = running || (hint == null && files.any { !it.done }),
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) { Text(if (running) "Cancel" else "Translate") }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { modes() }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = { pickFiles.launch(arrayOf("*/*")) },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text("Add files", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { pickFolder.launch(null) },
                        enabled = !running,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (folder == null) "Save folder" else "Change folder") }
                }
            }
            item {
                TranslationCard(translation, !running) {
                    // A new language means every file can be translated again.
                    if (it.target != translation.target) {
                        SubFiles.list.update { all -> all.map { f -> f.copy(done = false, status = "Ready", progress = 0f) } }
                    }
                    translation = it
                    it.save(prefs)
                }
            }
            if (files.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Default.Add,
                        title = "No files yet",
                        body = ".srt, .vtt, .ass or .ssa",
                        compact = true,
                    )
                }
            }
            items(files, key = { it.id }) { file ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(file.status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(
                                onClick = { SubFiles.list.update { all -> all.filterNot { it.id == file.id } } },
                                enabled = !running,
                            ) { Icon(Icons.Default.Delete, "Remove") }
                        }
                        FilePreview(file.uri, large = false)
                        if (file.progress > 0f) LinearProgressIndicator(progress = { file.progress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
