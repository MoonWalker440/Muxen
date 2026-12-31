// SPDX-License-Identifier: GPL-2.0-or-later
// The "paste a link" state, the download queue and the service that works through it.
package com.krish.subextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.AtomicFile
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.krish.subextractor.core.ArchiveEntry
import com.krish.subextractor.core.HEAD_BYTES
import com.krish.subextractor.core.LinkFile
import com.krish.subextractor.core.archiveKind
import com.krish.subextractor.core.listArchive
import com.krish.subextractor.core.probe
import com.krish.subextractor.core.reader
import com.krish.subextractor.core.resolveLink
import com.krish.subextractor.core.writeSample
import com.krish.subextractor.core.zipDataOffset
import com.krish.subextractor.engine.ToolEngine
import com.krish.subextractor.engine.TrackInfo
import com.krish.subextractor.log.AppLog
import com.krish.subextractor.model.sanitizeFileName
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

enum class LinkAction(val title: String) {
    INSPECT("Inspect"), MUX("Download"), EXTRACT("Download"), AUDIO("Audio only"), SAVE("Save"),
    TRACKS("Extract tracks"), PIPELINE("Subtitle pipeline"), BATCH("Batch mux"), VIDEO("Video only"),
    KEEP("Video with chosen tracks")
}

/** A file the screens still have to open. */
data class LinkResult(val action: LinkAction, val path: String, val name: String, val source: LinkFile?)

/** One track chosen for extraction. [index] counts tracks of the same [type] from 0. */
data class TrackPick(val type: String, val index: Int, val label: String)

enum class ItemStatus { WAITING, RUNNING, PAUSED, DONE, READY, FAILED }

data class QueueItem(
    val id: Long,
    val name: String,
    val action: LinkAction,
    val file: LinkFile? = null,
    val picks: List<TrackPick> = emptyList(),
    /** Batch mux only: the video and subtitle documents on this phone. */
    val video: String? = null,
    val subtitles: List<Pair<String, String>> = emptyList(),
    val status: ItemStatus = ItemStatus.WAITING,
    val progress: Float? = null,
    val text: String = "Waiting",
    /** A downloaded file that waits to be opened. */
    val readyPath: String? = null,
    /** Open the result as soon as it is ready. */
    val autoOpen: Boolean = false,
)

data class LinkState(
    val open: Boolean = false,
    val url: String = "",
    val busy: String? = null,
    val error: String? = null,
    val message: String? = null,
    val files: List<LinkFile> = emptyList(),
    val checked: Set<Int> = emptySet(),
    val selected: LinkFile? = null,
    val archive: LinkFile? = null,
    val entries: List<ArchiveEntry> = emptyList(),
    /** Tracks of [selected], once read, for choosing what to extract. */
    val tracks: List<TrackPick>? = null,
    val pickedTracks: Set<Int> = emptySet(),
    val result: LinkResult? = null,
)

/** The download queue. It is kept on disk so that it survives closing the app. */
object Queue {
    val items = MutableStateFlow<List<QueueItem>>(emptyList())
    private var loaded = false
    private val ids = AtomicLong(System.currentTimeMillis())

    /** True when the Wi-Fi and night rules let downloads run now. */
    fun allowed(context: Context): Boolean {
        val prefs = context.getSharedPreferences("settings", 0)
        if (prefs.getBoolean("nightOnly", false) && java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) >= 7) return false
        if (!prefs.getBoolean("wifiOnly", false)) return true
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        return manager.activeNetwork != null && !manager.isActiveNetworkMetered
    }

    /** The last download handed to the screens, which is no longer in [items]. */
    @Volatile var opened: QueueItem? = null

    /** Set to stop the running item: its id. */
    @Volatile var stopId = 0L

    fun nextId() = ids.incrementAndGet()

    fun folder(context: Context) = File(context.filesDir, "links").apply { mkdirs() }

    private fun store(context: Context) = AtomicFile(File(context.filesDir, "queue.json"))

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val saved = runCatching {
            val array = JSONArray(store(context).readFully().decodeToString())
            (0 until array.length()).map { fromJson(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        items.update { current ->
            saved.map {
                if (it.status == ItemStatus.RUNNING || it.status == ItemStatus.WAITING) {
                    it.copy(status = ItemStatus.PAUSED, text = "Paused", autoOpen = false)
                } else {
                    it.copy(autoOpen = false)
                }
            } + current
        }
    }

    @Synchronized
    fun save(context: Context) {
        val array = JSONArray()
        items.value.forEach { array.put(toJson(it)) }
        val target = store(context)
        val stream = target.startWrite()
        try {
            stream.write(array.toString().toByteArray())
            target.finishWrite(stream)
        } catch (e: Exception) {
            target.failWrite(stream)
        }
    }

    fun change(id: Long, edit: (QueueItem) -> QueueItem) = items.update { list -> list.map { if (it.id == id) edit(it) else it } }

    fun add(context: Context, added: List<QueueItem>) {
        load(context)
        items.update { it + added }
        save(context)
        start(context)
    }

    private fun start(context: Context) =
        ContextCompat.startForegroundService(context, Intent(context, LinkService::class.java))

    fun pause(context: Context, id: Long) {
        val item = items.value.firstOrNull { it.id == id } ?: return
        if (item.status == ItemStatus.RUNNING) {
            stopId = id
        } else if (item.status == ItemStatus.WAITING) {
            change(id) { it.copy(status = ItemStatus.PAUSED, text = "Paused") }
        }
        save(context)
    }

    fun resume(context: Context, id: Long) {
        if (stopId == id) stopId = 0
        change(id) {
            if (it.status == ItemStatus.PAUSED || it.status == ItemStatus.FAILED) it.copy(status = ItemStatus.WAITING, text = "Waiting") else it
        }
        save(context)
        start(context)
    }

    fun pauseAll(context: Context) = items.value.forEach { pause(context, it.id) }

    fun resumeAll(context: Context) = items.value
        .filter { it.status == ItemStatus.PAUSED || it.status == ItemStatus.FAILED }
        .forEach { resume(context, it.id) }

    fun remove(context: Context, id: Long) {
        val item = items.value.firstOrNull { it.id == id } ?: return
        if (item.status == ItemStatus.RUNNING) stopId = id
        items.update { list -> list.filterNot { it.id == id } }
        deleteFiles(context, item)
        save(context)
    }

    fun deleteFiles(context: Context, item: QueueItem) {
        File(folder(context), "${item.id}.part").delete()
        File(folder(context), "${item.id}.sparse.mp4").delete()
        File(folder(context), "${item.id}.sparse.done").delete()
        File(folder(context), "work_${item.id}").deleteRecursively()
        File(folder(context), "ready_${item.id}").deleteRecursively()
    }

    /** Hands a finished download to the screens and takes it off the queue. */
    fun open(context: Context, id: Long) {
        val item = items.value.firstOrNull { it.id == id && it.status == ItemStatus.READY } ?: return
        val path = item.readyPath ?: return
        opened = item
        items.update { list -> list.filterNot { it.id == id } }
        save(context)
        Links.state.update { it.copy(result = LinkResult(item.action, path, item.name, item.file), open = false) }
    }

    private fun toJson(item: QueueItem): JSONObject {
        val o = JSONObject()
            .put("id", item.id).put("name", item.name).put("action", item.action.name)
            .put("status", item.status.name).put("text", item.text)
            .put("video", item.video ?: "").put("ready", item.readyPath ?: "")
        item.file?.let { f ->
            val headers = JSONObject()
            f.headers.forEach { (key, value) -> headers.put(key, value) }
            o.put(
                "file",
                JSONObject().put("url", f.url).put("name", f.name).put("size", f.size).put("headers", headers)
                    .put("ranges", f.ranges).put("start", f.start).put("deflated", f.deflated).put("packed", f.packedSize),
            )
        }
        o.put("picks", JSONArray().also { a -> item.picks.forEach { a.put(JSONObject().put("t", it.type).put("i", it.index).put("l", it.label)) } })
        o.put("subs", JSONArray().also { a -> item.subtitles.forEach { a.put(JSONObject().put("u", it.first).put("n", it.second)) } })
        return o
    }

    private fun fromJson(o: JSONObject): QueueItem {
        val file = o.optJSONObject("file")?.let { f ->
            val h = f.getJSONObject("headers")
            LinkFile(
                f.getString("url"), f.getString("name"), f.getLong("size"),
                h.keys().asSequence().associateWith { h.getString(it) },
                f.getBoolean("ranges"), f.getLong("start"), f.getBoolean("deflated"), f.getLong("packed"),
            )
        }
        val picks = o.getJSONArray("picks")
        val subs = o.getJSONArray("subs")
        return QueueItem(
            o.getLong("id"), o.getString("name"), LinkAction.valueOf(o.getString("action")), file,
            (0 until picks.length()).map { picks.getJSONObject(it).let { p -> TrackPick(p.getString("t"), p.getInt("i"), p.getString("l")) } },
            o.optString("video").ifEmpty { null },
            (0 until subs.length()).map { subs.getJSONObject(it).let { s -> s.getString("u") to s.getString("n") } },
            ItemStatus.valueOf(o.getString("status")), null, o.getString("text"),
            o.optString("ready").ifEmpty { null },
        )
    }
}

/** Everything about the "paste a link" screen. */
object Links {
    val state = MutableStateFlow(LinkState())

    /** Raised to drop the reply of an earlier request. */
    @Volatile private var generation = 0

    fun show() = state.update { it.copy(open = true, message = null) }

    fun hide() {
        generation++
        state.update { it.copy(open = false, busy = null) }
    }

    fun setUrl(url: String) = state.update { it.copy(url = url) }

    fun back() {
        generation++
        state.update {
            when {
                it.tracks != null -> it.copy(tracks = null, error = null, busy = null)
                it.selected != null -> it.copy(selected = null, error = null, message = null, busy = null)
                else -> it.copy(files = emptyList(), checked = emptySet(), archive = null, entries = emptyList(), error = null, message = null, busy = null)
            }
        }
    }

    private fun ask(label: String, work: () -> (LinkState) -> LinkState) {
        val mine = ++generation
        state.update { it.copy(busy = label, error = null, message = null) }
        thread {
            val change = try {
                work()
            } catch (e: Throwable) {
                AppLog.log("Link", "$label failed: ${e.javaClass.simpleName}: ${e.message}")
                val text = e.message?.takeIf { e is java.io.IOException || e is IllegalArgumentException } ?: "Could not read this link."
                ({ s: LinkState -> s.copy(error = text) })
            }
            if (mine == generation) state.update { change(it).copy(busy = null) }
        }
    }

    /** Opens one link, or several separated by spaces or new lines. */
    fun openLink() {
        val urls = state.value.url.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (urls.isEmpty()) return
        state.update { it.copy(files = emptyList(), checked = emptySet(), selected = null, archive = null, entries = emptyList(), tracks = null) }
        ask(if (urls.size == 1) "Opening link" else "Opening ${urls.size} links") {
            val files = ArrayList<LinkFile>()
            val failed = ArrayList<String>()
            for (url in urls) {
                try {
                    files.addAll(resolveLink(url))
                } catch (e: java.io.IOException) {
                    if (urls.size == 1) throw e
                    failed.add("$url: ${e.message}")
                }
            }
            ({ s: LinkState ->
                s.copy(
                    files = files,
                    checked = if (files.size > 1) files.indices.toSet() else emptySet(),
                    selected = files.singleOrNull(),
                    error = failed.joinToString("\n").ifEmpty { null },
                )
            })
        }
    }

    fun select(file: LinkFile) = state.update { it.copy(selected = file, tracks = null, error = null, message = null) }

    fun check(index: Int) = state.update { it.copy(checked = if (index in it.checked) it.checked - index else it.checked + index) }

    fun browse(archive: LinkFile) = ask("Reading the archive index") {
        val file = if (archive.size < 0) probe(archive.url, archive.headers, archive.name) else archive
        if (!file.ranges || file.size <= 0) throw java.io.IOException("This server does not allow reading parts of a file. Save it instead.")
        val entries = listArchive(file.reader(), file.size, archiveKind(file.name) ?: "zip")
        ({ s: LinkState -> s.copy(archive = file, entries = entries, selected = null) })
    }

    fun selectEntry(entry: ArchiveEntry) {
        val archive = state.value.archive ?: return
        ask("Opening ${entry.name.substringAfterLast('/')}") {
            entry.blocked?.let { throw java.io.IOException("$it, so this file cannot be read.") }
            val start = if (entry.zip) zipDataOffset(archive.reader(), entry) else entry.offset
            val file = archive.copy(
                name = entry.name.substringAfterLast('/'),
                size = entry.size,
                start = start,
                deflated = entry.deflated,
                packedSize = entry.packedSize,
            )
            ({ s: LinkState -> s.copy(selected = file, tracks = null) })
        }
    }

    /** Writes a sparse copy holding the track list of [file] and returns it with the full details. */
    private fun sample(context: Context, file: LinkFile): Pair<File, LinkFile> {
        val full = if (file.size < 0 && !file.deflated && file.start == 0L) probe(file.url, file.headers, file.name) else file
        if (full.size <= 0) throw java.io.IOException("The server does not say how large this file is. Save it first.")
        val dir = File(context.cacheDir, "link").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val sample = File(dir, sanitizeFileName(full.name))
        // A packed ZIP entry is unpacked from its start, so only the beginning is read.
        writeSample(full.reader(), full.size, sample, seekable = full.ranges && !full.deflated)
        return sample to full
    }

    /** Reads only the parts of the file that describe its tracks. */
    fun inspect(context: Context, file: LinkFile) {
        val app = context.applicationContext
        ask("Reading media details") {
            val (sample, full) = sample(app, file)
            val partial = (!full.ranges || full.deflated) && full.size > HEAD_BYTES
            val result = LinkResult(LinkAction.INSPECT, sample.absolutePath, sample.name, full)
            ({ s: LinkState ->
                s.copy(result = result, open = false, message = if (partial) "Only the start of the file could be read." else null)
            })
        }
    }

    /** Lists the audio and subtitle tracks so that the user can choose some. */
    fun loadTracks(context: Context, file: LinkFile) {
        val app = context.applicationContext
        state.update { it.copy(open = true, selected = file, tracks = null) }
        ask("Reading the track list") {
            val (sample, full) = sample(app, file)
            val tracks = try {
                ToolEngine.inspect(sample.absolutePath, sample.name, sample.length(), withTree = false).info.tracks
            } finally {
                sample.delete()
            }
            val picks = picksOf(tracks)
            if (picks.isEmpty()) throw java.io.IOException("No audio or subtitle track was found.")
            ({ s: LinkState -> s.copy(selected = full, tracks = picks, pickedTracks = emptySet()) })
        }
    }

    fun picksOf(tracks: List<TrackInfo>): List<TrackPick> = listOf("audio", "subtitles").flatMap { type ->
        tracks.filter { it.type == type }.mapIndexed { index, track ->
            val detail = listOfNotNull(track.codecName, track.language, track.name).joinToString(" · ")
            TrackPick(type, index, "${if (type == "audio") "Audio" else "Subtitle"} ${index + 1}: $detail")
        }
    }

    fun pickTrack(index: Int) = state.update {
        it.copy(pickedTracks = if (index in it.pickedTracks) it.pickedTracks - index else it.pickedTracks + index)
    }

    /** Adds [files] to the queue. A single file opens by itself when it is ready. */
    fun start(context: Context, files: List<LinkFile>, action: LinkAction, picks: List<TrackPick> = emptyList()) {
        val single = files.size == 1 && Queue.items.value.none { it.status == ItemStatus.RUNNING || it.status == ItemStatus.WAITING }
        state.update { it.copy(open = true, selected = null, tracks = null, files = emptyList(), checked = emptySet(), archive = null, entries = emptyList(), error = null, message = null) }
        Queue.add(context, files.map { QueueItem(Queue.nextId(), sanitizeFileName(it.name), action, it, picks, autoOpen = single) })
    }

    fun consumeResult() = state.update { it.copy(result = null) }
}

/** Works through the queue one item at a time, also while the app is in the background. */
class LinkService : Service() {
    private var worker: Thread? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, ID, notification("Starting", null),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        Queue.load(this)
        if (worker == null) startWorker()
        return START_NOT_STICKY
    }

    private fun startWorker() {
        worker = thread {
            val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "muxen:queue")
            lock.acquire(6 * 60 * 60 * 1000L)
            try {
                while (true) {
                    val item = Queue.items.value.firstOrNull { it.status == ItemStatus.WAITING } ?: break
                    if (item.action != LinkAction.BATCH && !Queue.allowed(this)) {
                        Queue.change(item.id) { it.copy(text = "Waiting for Wi-Fi or night time") }
                        Thread.sleep(30_000)
                        continue
                    }
                    run(item)
                }
            } finally {
                if (lock.isHeld) lock.release()
                // Checked on the main thread so that a new item cannot slip in between.
                main.post {
                    worker = null
                    if (Queue.items.value.any { it.status == ItemStatus.WAITING }) {
                        startWorker()
                    } else {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun run(item: QueueItem) {
        val manager = getSystemService(NotificationManager::class.java)
        Queue.stopId = 0
        Queue.change(item.id) { it.copy(status = ItemStatus.RUNNING, progress = null, text = "Starting") }
        var last = 0L
        val work = QueueWork(
            this, item,
            cancelled = { Queue.stopId == item.id || (item.action != LinkAction.BATCH && !Queue.allowed(this)) },
            report = { fraction, text ->
                val now = System.currentTimeMillis()
                if (now - last > 500 || fraction == null) {
                    last = now
                    Queue.change(item.id) { it.copy(progress = fraction, text = text) }
                    manager.notify(ID, notification("${item.name} · $text", fraction))
                }
            },
        )
        try {
            val outcome = work.run()
            Queue.change(item.id) { it.copy(status = outcome.status, progress = null, text = outcome.text, readyPath = outcome.readyPath) }
            if (outcome.status == ItemStatus.READY && item.autoOpen) Queue.open(this, item.id)
        } catch (e: Throwable) {
            if (Queue.stopId != item.id) {
                AppLog.log("Link", "${item.action} failed: ${e.javaClass.simpleName}: ${e.message}")
                Queue.change(item.id) { it.copy(status = ItemStatus.FAILED, progress = null, text = e.message ?: "Failed") }
            }
        }
        if (Queue.stopId == item.id) {
            // Stopped by the user: paused items keep their partial download, removed ones do not.
            if (Queue.items.value.any { it.id == item.id }) {
                Queue.change(item.id) { it.copy(status = ItemStatus.PAUSED, progress = null, text = "Paused") }
            } else {
                Queue.deleteFiles(this, item)
            }
        }
        // Stopped by the Wi-Fi or night rule: it starts again by itself.
        if (Queue.stopId != item.id && Queue.items.value.any { it.id == item.id && it.status == ItemStatus.PAUSED }) {
            Queue.change(item.id) { it.copy(status = ItemStatus.WAITING, text = "Waiting") }
        }
        Queue.save(this)
        record(item.id)
    }

    /** Puts a finished or failed item into History. */
    private fun record(id: Long) {
        val end = Queue.items.value.firstOrNull { it.id == id }
            ?: Queue.opened?.takeIf { it.id == id } ?: return
        if (end.status != ItemStatus.DONE && end.status != ItemStatus.FAILED && end.status != ItemStatus.READY) return
        val ok = end.status != ItemStatus.FAILED
        TaskLog.add(
            this,
            TaskRecord(0, "${end.action.title}: ${end.name}", System.currentTimeMillis(), ok, end.text),
            if (ok) null else { context -> Queue.resume(context, id) },
        )
    }

    private fun notification(text: String, fraction: Float?): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Muxen queue")
            .setContentText(text)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    // Android 15 limits this kind of service to a few hours a day.
    override fun onTimeout(startId: Int, fgsType: Int) {
        Queue.pauseAll(this)
        stopSelf()
    }

    companion object {
        private const val CHANNEL = "links"
        private const val ID = 3
    }
}
