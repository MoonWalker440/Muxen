// SPDX-License-Identifier: GPL-2.0-or-later
package com.krish.subextractor

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

/** Saved sets of choices, per tool. */
private object Presets {
    private fun prefs(context: Context) = context.getSharedPreferences("presets", 0)

    fun load(context: Context, tool: String): Map<String, Map<String, String>> = runCatching {
        val all = JSONObject(prefs(context).getString(tool, null) ?: return defaults(tool))
        all.keys().asSequence().associateWith { name ->
            val values = all.getJSONObject(name)
            values.keys().asSequence().associateWith { values.getString(it) }
        }
    }.getOrDefault(emptyMap())

    private fun defaults(tool: String) = if (tool != "preset") emptyMap() else mapOf(
        "Japanese audio + English subs" to mapOf("audio" to "jpn", "subs" to "eng", "name" to "{name}"),
    )

    fun save(context: Context, tool: String, presets: Map<String, Map<String, String>>) {
        val all = JSONObject()
        presets.forEach { (name, values) -> all.put(name, JSONObject(values)) }
        prefs(context).edit().putString(tool, all.toString()).apply()
    }
}

/** Keys and tokens stay out of presets. */
private fun remembered(field: Field) = field.kind != Kind.FILE && field.kind != Kind.FILES && field.key != "key"

@Composable
fun ToolsDialog(askNotifications: () -> Unit) {
    val state by ToolJobs.state.collectAsState()
    if (!state.open) return
    val tool = TOOLS.firstOrNull { it.id == state.tool }
    FullPage(
        tool?.title ?: "All tools",
        onClose = ToolJobs::hide,
        onBack = if (tool != null) ({ ToolJobs.choose(null) }) else null,
    ) {
        BoxWithConstraints {
            if (maxWidth >= 600.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(0.42f)) { ToolList(state) }
                    Column(Modifier.weight(0.58f)) {
                        if (tool != null) key(tool.id) { ToolPage(tool, state, askNotifications) }
                        else Text("Choose a tool on the left.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                Column {
                    if (tool == null) ToolList(state) else key(tool.id) { ToolPage(tool, state, askNotifications) }
                }
            }
        }
    }
}

/** Kept outside the screen, so the list is where you left it when you come back from a tool. */
private object ListPlace {
    var query by mutableStateOf("")
    val scroll = ScrollState(0)
}

@Composable
private fun ToolList(state: ToolState) {
    val context = LocalContext.current
    val favourites by Favourites.ids.collectAsState()
    var folder by remember { mutableStateOf(SaveFolder.name(context)) }
    LaunchedEffect(Unit) { Favourites.load(context) }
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
        if (uri != null) toast(runCatching { Backup.read(context, uri); "Settings restored" }.getOrElse { "Could not restore this file" })
    }

    OutlinedTextField(
        ListPlace.query,
        { ListPlace.query = it },
        label = { Text("Search tools") },
        singleLine = true,
        trailingIcon = if (ListPlace.query.isEmpty()) null else ({ TextButton(onClick = { ListPlace.query = "" }) { Text("✕") } }),
        modifier = Modifier.fillMaxWidth(),
    )
    val words = ListPlace.query.trim().split(' ').filter { it.isNotEmpty() }
    val shown = TOOLS.filterNot { it.hidden }.filter { tool -> words.all { "${tool.title} ${tool.line} ${tool.group}".contains(it, ignoreCase = true) } }

    Column(Modifier.verticalScroll(ListPlace.scroll).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val pinned = shown.filter { it.id in favourites }.map { "Favourites" to it }
        val rest = shown.filter { it.id !in favourites }.map { it.group to it }
        (pinned + rest).groupBy({ it.first }, { it.second }).forEach { (group, tools) ->
            Text(group, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
            tools.forEach { tool ->
                Surface(
                    onClick = { ToolJobs.choose(tool.id) },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(tool.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (state.running == tool.id) "Running…" else tool.line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { Favourites.toggle(context, tool.id) }) {
                            Icon(
                                if (tool.id in favourites) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                contentDescription = if (tool.id in favourites) "Remove from favourites" else "Add to favourites",
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        if (shown.isEmpty()) Text("No tool matches.", color = MaterialTheme.colorScheme.onSurfaceVariant)

        Text("Saving and backup", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
        Text("Results are saved to: $folder")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Change folder") }
            TextButton(onClick = {
                SaveFolder.reset(context)
                folder = SaveFolder.name(context)
            }) { Text("Use default") }
        }
        NotifySettings()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { backUp.launch("muxen-settings.json") }) { Text("Back up settings") }
            OutlinedButton(onClick = { restore.launch(arrayOf("*/*")) }) { Text("Restore") }
        }
    }
}

@Composable
private fun ToolPage(tool: Tool, state: ToolState, askNotifications: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val values = remember {
        val stored = context.getSharedPreferences("tools", 0)
        mutableStateMapOf<String, String>().apply {
            tool.fields.filter(::remembered).forEach { put(it.key, stored.getString("${tool.id}.${it.key}", it.default)!!) }
            if (tool.id == "glossary") put("names", context.getSharedPreferences("settings", 0).getString("glossary", "")!!)
        }
    }
    val files = remember { mutableStateMapOf<String, List<Uri>>() }
    var presets by remember { mutableStateOf(Presets.load(context, tool.id)) }
    var presetName by remember { mutableStateOf("") }

    LaunchedEffect(Shortcuts.preset) {
        presets[Shortcuts.preset]?.let { values.putAll(it) }
        if (Shortcuts.preset != null) Shortcuts.preset = null
    }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(tool.line, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = {
            val preset = presets.entries.firstOrNull { entry -> entry.value.all { values[it.key] == it.value } }?.key
            if (!Shortcuts.pin(context, tool, preset)) {
                Toast.makeText(context, "Your launcher does not allow shortcuts", Toast.LENGTH_SHORT).show()
            }
        }) { Text("Add to Home screen") }
        if (presets.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { (name, saved) ->
                    InputChip(
                        selected = saved.all { values[it.key] == it.value },
                        onClick = { values.putAll(saved) },
                        label = { Text(name) },
                        trailingIcon = {
                            TextButton(onClick = {
                                presets = presets - name
                                Presets.save(context, tool.id, presets)
                            }) { Text("✕") }
                        },
                    )
                }
            }
        }
        tool.fields.forEach { field ->
            if (field.showIf == null || values[field.showIf] == "true") FieldInput(field, values, files)
        }
        val ready = tool.fields.all {
            it.optional || when (it.kind) {
                Kind.FILE, Kind.FILES -> !files[it.key].isNullOrEmpty()
                else -> true
            }
        }
        Button(
            onClick = {
                askNotifications()
                val store = context.getSharedPreferences("tools", 0).edit()
                tool.fields.filter(::remembered).forEach { store.putString("${tool.id}.${it.key}", values[it.key]) }
                store.apply()
                ToolJobs.start(context, tool, values.toMap(), files.toMap())
            },
            enabled = ready && state.running == null,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (state.running != null && state.running != tool.id) "Another tool is running" else tool.button) }

        if (state.running == tool.id) {
            val fraction = state.fraction
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(state.status, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = ToolJobs::cancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
        }
        if (state.failed && state.running == null) {
            Button(onClick = { ErrorReport.copy(context) }, modifier = Modifier.fillMaxWidth()) { Text("Copy error report") }
        }
        if (state.result.isNotEmpty() && state.running == null) {
            SelectionContainer {
                Text(
                    state.result,
                    color = if (state.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(state.result)) }) { Text("Copy") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        // A very long report would be too big to hand to another app.
                        .putExtra(Intent.EXTRA_TEXT, state.result.take(100_000))
                    context.startActivity(Intent.createChooser(send, "Share"))
                }) { Text("Share") }
            }
        }
        state.image?.takeIf { state.running == null }?.let { path ->
            val picture = remember(path, state.result) { BitmapFactory.decodeFile(path)?.asImageBitmap() }
            if (picture != null) Image(picture, contentDescription = null, modifier = Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
        }
        JobFiles(tool, values, files)
        if (tool.fields.any { it.kind == Kind.CHOICE || it.kind == Kind.TOGGLE || tool.id == "preset" || tool.id == "rename" }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(presetName, { presetName = it }, label = { Text("Preset name") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = {
                        val keep = tool.fields.filter(::remembered).associate { it.key to values[it.key].orEmpty() }
                        presets = presets + (presetName.trim() to keep)
                        Presets.save(context, tool.id, presets)
                        presetName = ""
                    },
                    enabled = presetName.isNotBlank(),
                ) { Text("Save preset") }
            }
        }
    }
}

@Composable
private fun FieldInput(field: Field, values: MutableMap<String, String>, files: MutableMap<String, List<Uri>>) {
    val context = LocalContext.current
    when (field.kind) {
        Kind.FILE, Kind.FILES -> {
            fun picked(uris: List<Uri>) {
                if (uris.isEmpty()) return
                // Renaming needs to write to the chosen file.
                uris.forEach {
                    runCatching {
                        context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                files[field.key] = uris
            }
            val one = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked(listOfNotNull(it)) }
            val many = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }
            val chosen = files[field.key].orEmpty()
            OutlinedButton(
                onClick = { if (field.kind == Kind.FILE) one.launch(arrayOf("*/*")) else many.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                val names = chosen.map { uri -> uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "file" }
                Text(
                    when {
                        chosen.isEmpty() -> field.label + if (field.optional) " (optional)" else ""
                        chosen.size == 1 -> "${field.label}: ${names[0]}"
                        else -> "${field.label}: ${chosen.size} files"
                    },
                    maxLines = 2,
                )
            }
        }
        Kind.TEXT -> OutlinedTextField(
            values[field.key].orEmpty(), { values[field.key] = it },
            label = { Text(field.label) },
            singleLine = field.lines == 1,
            minLines = field.lines,
            modifier = Modifier.fillMaxWidth(),
        )
        Kind.CHOICE -> Column {
            Text(field.label, style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                field.options.forEach { option ->
                    FilterChip(selected = values[field.key] == option, onClick = { values[field.key] = option }, label = { Text(option) })
                }
            }
        }
        Kind.TOGGLE -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(field.label, modifier = Modifier.weight(1f))
            Switch(values[field.key] == "true", { values[field.key] = it.toString() })
        }
    }
}

/** The choices and chosen files of a job, saved so that it can be run again later. */
@Composable
private fun JobFiles(tool: Tool, values: MutableMap<String, String>, files: MutableMap<String, List<Uri>>) {
    val context = LocalContext.current
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val saved = JSONObject().put("tool", tool.id)
            val options = JSONObject()
            tool.fields.filter(::remembered).forEach { options.put(it.key, values[it.key].orEmpty()) }
            val chosen = JSONObject()
            files.forEach { (key, uris) -> chosen.put(key, JSONArray().also { a -> uris.forEach { a.put(it.toString()) } }) }
            saved.put("values", options).put("files", chosen)
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(saved.toString(2).toByteArray()) }
        }.onSuccess { toast("Job saved") }.onFailure { toast("Could not save the job") }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val saved = JSONObject(context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.decodeToString())
            require(saved.getString("tool") == tool.id) { "This job file is for another tool" }
            val options = saved.getJSONObject("values")
            options.keys().forEach { values[it] = options.getString(it) }
            val chosen = saved.getJSONObject("files")
            chosen.keys().forEach { key ->
                val uris = chosen.getJSONArray(key)
                files[key] = (0 until uris.length()).map { Uri.parse(uris.getString(it)) }
            }
        }.onSuccess { toast("Job loaded") }.onFailure { toast(it.message ?: "Could not load the job") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { save.launch("${tool.id}.muxjob.json") }) { Text("Save job file") }
        TextButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Load job file") }
    }
}
