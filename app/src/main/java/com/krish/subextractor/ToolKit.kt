// SPDX-License-Identifier: GPL-2.0-or-later
// Every extra tool is a list of fields and a function; one screen and one service run them all.
package com.krish.subextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.model.sanitizeFileName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

enum class Kind { FILE, FILES, TEXT, CHOICE, TOGGLE }

class Field(
    val key: String,
    val label: String,
    val kind: Kind,
    val options: List<String> = emptyList(),
    val default: String = "",
    val optional: Boolean = false,
    val lines: Int = 1,
    /** The key of a switch that has to be on for this field to show. */
    val showIf: String? = null,
)

class Tool(
    val id: String,
    val group: String,
    val title: String,
    val line: String,
    val button: String,
    val fields: List<Field>,
    /** Started by a screen, so it is not listed. */
    val hidden: Boolean = false,
    val run: ToolRun.() -> String,
)

/** What a running tool can use. */
class ToolRun(
    val context: Context,
    private val values: Map<String, String>,
    private val picked: Map<String, List<Uri>>,
    val work: File,
    val cancelled: () -> Boolean,
    private val report: (Float?, String) -> Unit,
) {
    private var copies = 0

    /** A picture to show under the result. */
    var image: String? = null
        private set

    fun show(picture: File) {
        val kept = File(context.filesDir, "shown.png")
        picture.copyTo(kept, overwrite = true)
        image = kept.absolutePath
    }

    fun status(text: String, fraction: Float? = null) {
        report(fraction, text)
        Guard.wait(context, cancelled) { report(fraction, it) }
    }

    fun text(key: String) = values[key].orEmpty().trim()

    fun on(key: String) = values[key] == "true"

    fun uris(key: String): List<Uri> = picked[key].orEmpty()

    fun nameOf(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    /** A working copy of a picked file, under its own name. */
    fun copy(uri: Uri): File {
        val name = nameOf(uri)
        val out = File(File(work, "in${copies++}").apply { mkdirs() }, sanitizeFileName(name))
        status("Reading $name")
        val total = runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize }
        }.getOrNull() ?: -1L
        var done = 0L
        var shown = 0L
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open $name")
        input.use { from ->
            out.outputStream().use { to ->
                val buffer = ByteArray(1 shl 18)
                while (true) {
                    if (cancelled()) throw IOException("Cancelled")
                    val n = from.read(buffer)
                    if (n < 0) break
                    to.write(buffer, 0, n)
                    done += n
                    if (total > 0 && System.currentTimeMillis() - shown > 500) {
                        shown = System.currentTimeMillis()
                        status("Reading $name", (done.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
        }
        return out
    }

    fun file(key: String): File = copy(uris(key).firstOrNull() ?: throw IOException("Choose a file first."))

    fun files(key: String): List<File> = uris(key).map { copy(it) }

    fun out(name: String): File = File(File(work, "out").apply { mkdirs() }, name)

    /** What this run saved, as (name, address), for a following workflow step. */
    val saved = ArrayList<Pair<String, Uri>>()

    fun publish(file: File, name: String = file.name): String {
        status("Saving $name")
        val done = publishFile(context, file, name)
        saved.add(name to Uri.parse(done.uri))
        return "${done.place}/$name"
    }

    /** A run of another tool inside this one, with its own working folder. */
    fun child(values: Map<String, String>, files: Map<String, List<Uri>>, folder: String, label: String): ToolRun =
        ToolRun(context, values, files, File(work, folder).apply { mkdirs() }, cancelled) { fraction, text ->
            report(fraction, "$label: $text")
        }

    fun discard() {
        work.deleteRecursively()
    }

    fun mkvmerge(vararg args: String) = mkvmerge(args.toList())

    fun mkvmerge(args: List<String>) {
        engine()
        val result = ToolEngine.runBlockingCommand(listOf("mkvmerge") + args, timeoutSeconds = 3600)
        // mkvmerge exits with 1 for warnings only.
        if (result.exitCode != 0 && result.exitCode != 1) throw IOException(result.output.takeLast(300))
    }

    fun mkvextract(source: File, mode: String, targets: List<String>) {
        engine()
        val result = ToolEngine.runBlockingCommand(
            listOf("mkvextract", source.absolutePath, mode) + targets, timeoutSeconds = 3600,
        )
        if (result.exitCode != 0 && result.exitCode != 1) throw IOException(result.output.takeLast(300))
    }

    private fun engine() {
        if (!ToolEngine.probe().ready) throw IOException("The native engine is not ready.")
    }

    fun identify(file: File) = run {
        engine()
        ToolEngine.identify(file.absolutePath, file.name, file.length())
    }
}

data class ToolState(
    val open: Boolean = false,
    val tool: String? = null,
    val running: String? = null,
    /** The name of the running job. */
    val title: String = "",
    val fraction: Float? = null,
    val status: String = "",
    val result: String = "",
    val failed: Boolean = false,
    val image: String? = null,
)

object ToolJobs {
    val state = MutableStateFlow(ToolState())
    @Volatile var stop = false
    var pending: Triple<Tool, Map<String, String>, Map<String, List<Uri>>>? = null

    /** A file picked on the Home screen, waiting for the tool page that opens next. */
    private var picked: Pair<Uri, Boolean>? = null

    fun openWith(id: String, uri: Uri, subtitle: Boolean) {
        picked = uri to subtitle
        openTool(id)
    }

    /** The field the picked file belongs in: a subtitle field for a subtitle, otherwise the first file field. */
    fun takeFile(tool: Tool): Pair<String, Uri>? {
        val (uri, subtitle) = picked ?: return null
        picked = null
        val fields = tool.fields.filter { it.kind == Kind.FILE || it.kind == Kind.FILES }
        val field = fields.firstOrNull { subtitle && it.key.startsWith("sub") } ?: fields.firstOrNull() ?: return null
        return field.key to uri
    }

    fun openTool(id: String) {
        state.update { it.copy(open = true) }
        choose(id)
    }
    fun hide() = state.update { it.copy(open = false, tool = if (it.running == null) null else it.tool) }
    fun choose(id: String?) = state.update {
        it.copy(tool = id, result = if (id == it.tool) it.result else "", failed = false,
            image = if (id == it.tool) it.image else null)
    }

    fun start(context: Context, tool: Tool, values: Map<String, String>, files: Map<String, List<Uri>>) {
        if (state.value.running != null) return
        stop = false
        Guard.paused.value = false
        pending = Triple(tool, values, files)
        state.update { it.copy(running = tool.id, title = tool.title, fraction = null, status = "Starting", result = "", failed = false, image = null) }
        context.startForegroundService(Intent(context, ToolService::class.java))
    }

    fun cancel() {
        stop = true
    }
}

class ToolService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Tools", NotificationManager.IMPORTANCE_LOW))
        startForeground(4, notification("Working"))
        val job = ToolJobs.pending
        ToolJobs.pending = null
        if (job == null) {
            if (ToolJobs.state.value.running == null) stopSelf()
            return START_NOT_STICKY
        }
        val (tool, values, files) = job
        thread {
            val lock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "muxen:tools")
            lock.acquire(4 * 60 * 60 * 1000L)
            val work = File(filesDir, "tools")
            var shown = 0L
            var result: String
            var failed = false
            var detail = ""
            var image: String? = null
            try {
                work.deleteRecursively()
                work.mkdirs()
                val run = ToolRun(applicationContext, values, files, work, { ToolJobs.stop }) { fraction, text ->
                    ToolJobs.state.update { it.copy(fraction = fraction, status = text) }
                    if (System.currentTimeMillis() - shown > 1000) {
                        shown = System.currentTimeMillis()
                        getSystemService(NotificationManager::class.java).notify(4, notification("${tool.title}: $text"))
                    }
                }
                result = tool.run(run)
                image = run.image
                if (ToolJobs.stop) result = "Cancelled."
            } catch (e: Throwable) {
                failed = true
                detail = e.stackTraceToString().take(4000)
                result = if (ToolJobs.stop) "Cancelled." else e.message ?: e.javaClass.simpleName
            } finally {
                work.deleteRecursively()
                if (lock.isHeld) lock.release()
            }
            TaskLog.add(
                applicationContext,
                TaskRecord(
                    0, tool.title, System.currentTimeMillis(), !failed && !ToolJobs.stop, result, tool.id, values,
                    files.mapValues { entry -> entry.value.map { it.toString() } }, detail,
                ),
            )
            ToolJobs.state.update { it.copy(running = null, fraction = null, status = "", result = result, failed = failed, image = image) }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    // Android 15 limits how long this kind of service may run.
    override fun onTimeout(startId: Int, fgsType: Int) {
        ToolJobs.stop = true
        stopSelf()
    }

    private fun notification(text: String): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("Muxen")
        .setContentText(text)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .build()

    private companion object {
        const val CHANNEL = "tools"
    }
}
