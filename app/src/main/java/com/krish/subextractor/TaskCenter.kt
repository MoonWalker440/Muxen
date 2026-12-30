// SPDX-License-Identifier: GPL-2.0-or-later
// One place for running and finished jobs, and the error report.
package com.krish.subextractor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.krish.subextractor.job.JobManager
import com.krish.subextractor.job.JobStatus
import com.krish.subextractor.log.AppLog
import com.krish.subextractor.log.CrashLogger
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class TaskRecord(
    val id: Long,
    val title: String,
    val time: Long,
    val ok: Boolean,
    val message: String,
    /** Set for tools, so that they can be run again even after a restart. */
    val tool: String? = null,
    val values: Map<String, String> = emptyMap(),
    val files: Map<String, List<String>> = emptyMap(),
    /** Technical detail for the error report. */
    val detail: String = "",
)

/** Finished jobs, newest first. */
object TaskLog {
    val list = MutableStateFlow<List<TaskRecord>>(emptyList())
    val open = MutableStateFlow(false)
    private var loaded = false
    private var lastId = 0L

    /** Retry actions that only work while the app stays open. */
    private val retries = HashMap<Long, (Context) -> Unit>()

    private fun file(context: Context) = File(context.filesDir, "tasks.json")

    fun show() {
        open.value = true
    }

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        list.value = runCatching {
            val array = JSONArray(file(context).readText())
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val values = o.getJSONObject("values")
                val files = o.getJSONObject("files")
                TaskRecord(
                    o.getLong("id"), o.getString("title"), o.getLong("time"), o.getBoolean("ok"), o.getString("message"),
                    o.getString("tool").ifEmpty { null },
                    values.keys().asSequence().associateWith { values.getString(it) },
                    files.keys().asSequence().associateWith { key ->
                        val uris = files.getJSONArray(key)
                        (0 until uris.length()).map { uris.getString(it) }
                    },
                    o.getString("detail"),
                )
            }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun add(context: Context, record: TaskRecord, retry: ((Context) -> Unit)? = null) {
        load(context)
        lastId = maxOf(System.currentTimeMillis(), lastId + 1)
        val stored = record.copy(id = lastId)
        if (retry != null) retries[lastId] = retry
        list.value = (listOf(stored) + list.value).take(50)
        save(context)
        Notify.finished(context, stored)
    }

    @Synchronized
    fun clear(context: Context) {
        list.value = emptyList()
        retries.clear()
        save(context)
    }

    private fun save(context: Context) {
        val array = JSONArray()
        list.value.forEach { r ->
            val values = JSONObject()
            r.values.forEach { (key, value) -> if (key != "key") values.put(key, value) }
            val files = JSONObject()
            r.files.forEach { (key, uris) -> files.put(key, JSONArray().also { a -> uris.forEach { a.put(it) } }) }
            array.put(
                JSONObject().put("id", r.id).put("title", r.title).put("time", r.time).put("ok", r.ok)
                    .put("message", r.message.take(2000)).put("tool", r.tool ?: "")
                    .put("values", values).put("files", files).put("detail", r.detail.take(4000)),
            )
        }
        runCatching { file(context).writeText(array.toString()) }
    }

    fun canRetry(record: TaskRecord) = record.tool != null || retries.containsKey(record.id)

    fun retry(context: Context, record: TaskRecord) {
        val tool = TOOLS.firstOrNull { it.id == record.tool }
        if (tool == null) {
            retries[record.id]?.invoke(context)
            return
        }
        if (ToolJobs.state.value.running != null) {
            Toast.makeText(context, "Another tool is running", Toast.LENGTH_SHORT).show()
            return
        }
        ToolJobs.openTool(tool.id)
        ToolJobs.start(context, tool, record.values, record.files.mapValues { entry -> entry.value.map { android.net.Uri.parse(it) } })
        open.value = false
    }
}

object ErrorReport {
    fun build(context: Context): String {
        TaskLog.load(context)
        Queue.load(context)
        return buildString {
            appendLine("=== Muxen error report ===")
            appendLine("App: v${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            val failed = TaskLog.list.value.filterNot { it.ok }.take(5)
            val queue = Queue.items.value.filter { it.status == ItemStatus.FAILED }
            if (failed.isEmpty() && queue.isEmpty()) appendLine("\nNo failed jobs recorded.")
            failed.forEach { appendLine("\n## ${it.title}\n${it.message}\n${it.detail}") }
            queue.forEach { appendLine("\n## Download: ${it.name}\n${it.text}") }
            CrashLogger.pendingCrash(context)?.let { appendLine("\n## Last crash\n$it") }
            val log = AppLog.exportText()
            if (log.isNotEmpty()) appendLine("\n## Log\n" + log.takeLast(30_000))
        }.take(90_000)
    }

    fun copy(context: Context) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Muxen error report", build(context)))
        Toast.makeText(context, "Error report copied. Paste it in the chat.", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun TaskCard(title: String, message: String, failed: Boolean = false, fraction: Float? = null, running: Boolean = false, actions: @Composable () -> Unit = {}) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            Text(
                message, style = MaterialTheme.typography.bodySmall, maxLines = 4,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (running) {
                val bar = Modifier.fillMaxWidth().padding(top = 8.dp)
                if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = bar) else LinearProgressIndicator(bar)
            }
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) { actions() }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun TasksDialog() {
    val open by TaskLog.open.collectAsState()
    if (!open) return
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        TaskLog.load(context)
        Queue.load(context)
    }
    val records by TaskLog.list.collectAsState()
    val tool by ToolJobs.state.collectAsState()
    val queue by Queue.items.collectAsState()
    val extracting by Jobs.list.collectAsState()
    val extractRunning by Jobs.running.collectAsState()
    val translating by SubFiles.list.collectAsState()
    val translateRunning by SubFiles.running.collectAsState()
    val mux by JobManager.status.collectAsState()

    FullPage("Tasks", onClose = { TaskLog.open.value = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { ErrorReport.copy(context) }) { Text("Copy error report") }
                if (records.isNotEmpty()) TextButton(onClick = { TaskLog.clear(context) }) { Text("Clear history") }
            }
            Heading("Now")
            var any = false
            TOOLS.firstOrNull { it.id == tool.running }?.let {
                any = true
                TaskCard(it.title, tool.status, fraction = tool.fraction, running = true) {
                    TextButton(onClick = ToolJobs::cancel) { Text("Cancel") }
                }
            }
            (mux as? JobStatus.Running)?.let {
                any = true
                TaskCard(it.title, it.detail, fraction = it.progress, running = true) {
                    TextButton(onClick = JobManager::cancel) { Text("Cancel") }
                }
            }
            if (extractRunning) {
                extracting.filterNot { it.done }.forEach {
                    any = true
                    TaskCard(it.name, it.status, fraction = it.progress, running = it.active)
                }
            }
            if (translateRunning) {
                translating.filterNot { it.done }.forEach {
                    any = true
                    TaskCard(it.name, it.status, fraction = it.progress, running = it.progress > 0f)
                }
            }
            queue.filter { it.status != ItemStatus.DONE }.forEach { item ->
                any = true
                TaskCard(
                    item.name, item.text, failed = item.status == ItemStatus.FAILED,
                    fraction = item.progress, running = item.status == ItemStatus.RUNNING,
                ) {
                    when (item.status) {
                        ItemStatus.RUNNING, ItemStatus.WAITING -> TextButton(onClick = { Queue.pause(context, item.id) }) { Text("Pause") }
                        ItemStatus.PAUSED -> TextButton(onClick = { Queue.resume(context, item.id) }) { Text("Resume") }
                        ItemStatus.FAILED -> TextButton(onClick = { Queue.resume(context, item.id) }) { Text("Retry") }
                        ItemStatus.READY -> TextButton(onClick = {
                            Queue.open(context, item.id)
                            TaskLog.open.value = false
                        }) { Text("Open") }
                        ItemStatus.DONE -> Unit
                    }
                    TextButton(onClick = { Queue.remove(context, item.id) }) { Text("Remove") }
                }
            }
            if (!any) Text("Nothing is running.", color = MaterialTheme.colorScheme.onSurfaceVariant)

            Heading("Finished")
            queue.filter { it.status == ItemStatus.DONE }.forEach { item ->
                TaskCard(item.name, item.text) {
                    TextButton(onClick = { Queue.remove(context, item.id) }) { Text("Remove") }
                }
            }
            records.forEach { record ->
                val when_ = DateUtils.getRelativeTimeSpanString(record.time).toString()
                TaskCard(record.title, "$when_ · ${record.message}", failed = !record.ok) {
                    if (TaskLog.canRetry(record)) {
                        TextButton(onClick = { TaskLog.retry(context, record) }) { Text(if (record.ok) "Run again" else "Retry") }
                    }
                }
            }
        }
    }
}
