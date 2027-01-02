// SPDX-License-Identifier: GPL-2.0-or-later
// The workflow builder: tools run one after another, each on what the one before made.
package com.krish.subextractor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.krish.subextractor.core.CHAIN_STEPS
import com.krish.subextractor.core.ChainPool
import com.krish.subextractor.core.FileType
import com.krish.subextractor.core.brokenStep
import com.krish.subextractor.core.download
import com.krish.subextractor.core.resolveLink
import com.krish.subextractor.model.sanitizeFileName
import com.krish.subextractor.core.fileType
import com.krish.subextractor.ui.components.Button
import com.krish.subextractor.ui.components.FilePreview
import com.krish.subextractor.ui.components.OutlinedButton
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

const val WORKFLOW_ID = "workflow"

/** One step: a tool, and the saved preset it uses, or none for the last used settings. */
data class FlowStep(val tool: String, val preset: String = "")

object Workflows {
    /** The builder is open over whichever tab asked for it. */
    val open = MutableStateFlow(false)

    /** The file last chosen in the builder. */
    var input: String? = null

    /** The steps on screen, kept while the app stays open. */
    val steps = mutableStateListOf<FlowStep>()

    private fun prefs(context: Context) = context.getSharedPreferences("workflows", 0)

    fun encode(steps: List<FlowStep>): String =
        JSONArray().also { a -> steps.forEach { a.put(JSONObject().put("tool", it.tool).put("preset", it.preset)) } }.toString()

    fun decode(text: String): List<FlowStep> = runCatching {
        val a = JSONArray(text)
        (0 until a.length()).map { FlowStep(a.getJSONObject(it).getString("tool"), a.getJSONObject(it).optString("preset")) }
    }.getOrDefault(emptyList())

    fun saved(context: Context): Map<String, List<FlowStep>> =
        prefs(context).all.entries.sortedBy { it.key }.associate { it.key to decode(it.value as? String ?: "") }

    fun save(context: Context, name: String, steps: List<FlowStep>) = prefs(context).edit().putString(name, encode(steps)).apply()

    fun delete(context: Context, name: String) = prefs(context).edit().remove(name).apply()

    fun load(name: String, list: List<FlowStep>) {
        steps.clear()
        steps.addAll(list)
        open.value = true
    }
}

private fun toolOf(id: String) = TOOLS.firstOrNull { it.id == id }

/** A step's settings: the tool's defaults, then what was last used there, then the chosen preset. */
private fun settingsOf(context: Context, tool: Tool, preset: String): Map<String, String> {
    val stored = context.getSharedPreferences("tools", 0)
    val values = LinkedHashMap<String, String>()
    tool.fields.filter { it.kind != Kind.FILE && it.kind != Kind.FILES }.forEach {
        values[it.key] = stored.getString("${tool.id}.${it.key}", it.default) ?: it.default
    }
    Presets.load(context, tool.id)[preset]?.let { values.putAll(it) }
    return values
}

/** The starting file of a workflow that begins with a link. */
private fun ToolRun.downloaded(link: String): Uri {
    if (link.isEmpty()) throw IOException("Choose a file first.")
    status("Opening the link")
    val file = resolveLink(link).firstOrNull() ?: throw IOException("No file behind this link.")
    val target = File(File(work, "link").apply { mkdirs() }, sanitizeFileName(file.name))
    if (file.size > work.usableSpace - (200L shl 20)) throw IOException("Not enough free storage for ${file.name}.")
    var shown = 0L
    val done = download(file, target, cancelled) { bytes ->
        if (file.size > 0 && System.currentTimeMillis() - shown > 500) {
            shown = System.currentTimeMillis()
            status("Downloading ${file.name}", (bytes.toFloat() / file.size).coerceIn(0f, 1f))
        }
    }
    if (!done) throw IOException("Cancelled")
    return Uri.fromFile(target)
}

/** The whole chain as one job, so it gets the usual progress, notification and history. */
fun workflowTool(steps: List<FlowStep>): Tool = Tool(
    WORKFLOW_ID, "Workflow", "Workflow (${steps.size} steps)", "Steps run one after another", "Run", emptyList(), hidden = true,
) {
    val input = uris("input").firstOrNull() ?: downloaded(text("link"))
    val pool = ChainPool(listOf(fileType(nameOf(input)) to input))
    val report = StringBuilder()
    steps.forEachIndexed { i, step ->
        val tool = toolOf(step.tool) ?: throw IOException("Step ${i + 1} is no longer available.")
        val chain = CHAIN_STEPS.firstOrNull { it.tool == step.tool } ?: throw IOException("${tool.title} cannot be a step.")
        val files = pool.inputs(chain) ?: throw IOException("Step ${i + 1}, ${tool.title}, has no file of the kind it needs.\n\n$report")
        val child = child(settingsOf(context, tool, step.preset), files, "step$i", "${i + 1}/${steps.size} ${tool.title}")
        val text = try {
            tool.run(child)
        } catch (e: Exception) {
            throw IOException("Step ${i + 1}, ${tool.title}: ${e.message}\n\n$report", e)
        } finally {
            // Working copies of one step are not needed by the next.
            child.discard()
        }
        if (cancelled()) throw IOException("Cancelled")
        report.append("${i + 1}. ${tool.title}\n").append(text.trim()).append("\n\n")
        pool.add(child.saved.map { (name, uri) -> fileType(name) to uri })
    }
    report.toString().trim()
}

private fun nameFor(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull() ?: "file"

/** Starts from the chosen file, or from [link] when there is none. */
fun startWorkflow(context: Context, steps: List<FlowStep>, input: Uri?, link: String = "") {
    val values = mapOf("steps" to Workflows.encode(steps), "link" to link)
    ToolJobs.start(context, workflowTool(steps), values, mapOf("input" to listOfNotNull(input)))
}

@Composable
fun WorkflowDialog(askNotifications: () -> Unit) {
    val open by Workflows.open.collectAsState()
    if (!open) return
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val state by ToolJobs.state.collectAsState()
    val steps = Workflows.steps
    var input by remember { mutableStateOf(Workflows.input) }
    var link by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(-1) }
    var name by remember { mutableStateOf("") }
    var saved by remember { mutableStateOf(Workflows.saved(context)) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            input = uri.toString()
            Workflows.input = input
        }
    }

    FullPage("Workflow", onClose = { Workflows.open.value = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Each step works on what the one before it made. Tap a step to change it.", color = colors.onSurfaceVariant)
            if (saved.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    saved.forEach { (title, list) ->
                        InputChip(
                            selected = list == steps.toList(),
                            onClick = { Workflows.load(title, list); name = title; selected = -1 },
                            label = { Text(title) },
                            trailingIcon = {
                                TextButton(onClick = { Workflows.delete(context, title); saved = saved - title }) { Text("✕") }
                            },
                        )
                    }
                }
            }
            val uri = input?.let(Uri::parse)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AssistChip(onClick = { pick.launch(arrayOf("*/*")) }, label = { Text(if (uri == null) "Choose file" else "Change file") })
                steps.forEachIndexed { i, step ->
                    Text("→", color = colors.primary)
                    FilterChip(
                        selected = selected == i,
                        onClick = { selected = if (selected == i) -1 else i },
                        label = { Text(toolOf(step.tool)?.title ?: step.tool) },
                    )
                }
                Text("→", color = colors.primary)
                Box {
                    AssistChip(onClick = { adding = true }, label = { Text("+ Add step") })
                    DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                        CHAIN_STEPS.mapNotNull { toolOf(it.tool) }.forEach { tool ->
                            DropdownMenuItem(
                                text = { Text(tool.title) },
                                onClick = { steps.add(FlowStep(tool.id)); selected = -1; adding = false },
                            )
                        }
                    }
                }
            }
            steps.getOrNull(selected)?.let { step ->
                val presets = remember(step.tool) { Presets.load(context, step.tool).keys.toList() }
                Text("Settings of step ${selected + 1}", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    (listOf("") + presets).forEach { preset ->
                        FilterChip(
                            selected = step.preset == preset,
                            onClick = { steps[selected] = step.copy(preset = preset) },
                            label = { Text(preset.ifEmpty { "Last used" }) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { ToolJobs.openTool(step.tool) }) { Text("Edit in tool") }
                    TextButton(onClick = { steps.removeAt(selected); selected = -1 }) { Text("Remove step") }
                }
            }
            if (uri == null) {
                OutlinedTextField(link, { link = it.trim() }, label = { Text("Or start from a link") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            } else {
                FilePreview(uri)
                TextButton(onClick = { input = null; Workflows.input = null }) { Text("Remove file") }
            }

            val broken = uri?.let { brokenStep(fileType(remember(input) { nameFor(context, it) }), steps.map { s -> s.tool }) } ?: 0
            if (broken > 0) Text("Step $broken has no file of the kind it needs.", color = colors.error)
            val running = state.running == WORKFLOW_ID
            Button(
                onClick = { askNotifications(); startWorkflow(context, steps.toList(), uri, if (uri == null) link else "") },
                enabled = (uri != null || link.isNotEmpty()) && steps.isNotEmpty() && broken == 0 && state.running == null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (state.running != null && !running) "Another tool is running" else "Run ${steps.size} steps") }
            if (running) {
                val fraction = state.fraction
                if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.status, style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = ToolJobs::cancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            }
            if (state.tool == WORKFLOW_ID && state.result.isNotEmpty() && state.running == null) {
                SelectionContainer { Text(state.result, color = if (state.failed) colors.error else colors.onBackground) }
            }
            if (steps.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Workflow name") }, singleLine = true, modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            Workflows.save(context, name.trim(), steps.toList())
                            saved = Workflows.saved(context)
                        },
                        enabled = name.isNotBlank(),
                    ) { Text("Save") }
                }
            }
        }
    }
}
