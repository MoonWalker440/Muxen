package com.krish.subextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.documentfile.provider.DocumentFile
import com.krish.subextractor.core.decodeSubtitle
import com.krish.subextractor.core.languageOf
import com.krish.subextractor.core.parseSubtitle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.concurrent.thread

data class SubFile(
    val id: Long,
    val uri: Uri,
    val name: String,
    val status: String = "Ready",
    val progress: Float = 0f,
    val done: Boolean = false,
)

/** State shared by the screen and the translation service. */
object SubFiles {
    val list = MutableStateFlow<List<SubFile>>(emptyList())
    val running = MutableStateFlow(false)

    fun change(id: Long, edit: (SubFile) -> SubFile) =
        list.update { files -> files.map { if (it.id == id) edit(it) else it } }
}

/** Translates whole subtitle files, also while the app is in the background. */
class TranslateService : Service() {
    @Volatile private var cancelled = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled = true
            if (worker == null) stopSelf()
            return START_NOT_STICKY
        }
        val folder = intent?.getStringExtra(EXTRA_FOLDER)?.let(Uri::parse)
        if (folder == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Translation", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, 2, notification("Starting"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (worker == null) {
            cancelled = false
            SubFiles.running.value = true
            val again = Intent(intent)
            worker = thread { work(folder, again) }
        }
        return START_NOT_STICKY
    }

    private fun work(folder: Uri, again: Intent) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subextractor:translate")
        lock.acquire(3 * 60 * 60 * 1000L)
        try {
            val settings = TranslateSettings.load(getSharedPreferences("settings", 0))
            val manager = getSystemService(NotificationManager::class.java)
            for (file in SubFiles.list.value.filterNot { it.done }) {
                if (cancelled) break
                manager.notify(2, notification(file.name))
                try {
                    process(file, folder, settings)
                } catch (e: Exception) {
                    Log.e("SubExtractor", "Translation failed: ${file.name}", e)
                    SubFiles.change(file.id) {
                        it.copy(status = "Failed: ${e.message ?: e.javaClass.simpleName}", progress = 0f)
                    }
                }
                SubFiles.list.value.firstOrNull { it.id == file.id }?.let { end ->
                    TaskLog.add(
                        this,
                        TaskRecord(0, "Translate: ${file.name}", System.currentTimeMillis(), end.done, end.status),
                        if (end.done) null else { context -> context.startForegroundService(Intent(again)) },
                    )
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
            SubFiles.running.value = false
            worker = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun process(file: SubFile, folder: Uri, settings: TranslateSettings) {
        TranslationMemory.load(this)
        SubFiles.change(file.id) { it.copy(status = "Reading", progress = 0f) }
        val bytes = contentResolver.openInputStream(file.uri)!!.use { it.readBytes() }
        check(bytes.size < 10_000_000) { "This file is too large to be a subtitle file" }
        val extension = file.name.substringAfterLast('.', "srt").lowercase()
        val doc = parseSubtitle(decodeSubtitle(bytes), extension)
        check(doc.texts.isNotEmpty()) { "No subtitle text found in this file" }
        val total = doc.texts.size
        val source = languageOf(doc.texts.joinToString(""))
        val out = translate(doc.texts, source, settings, { cancelled }) { count ->
            SubFiles.change(file.id) { it.copy(status = "Translating $count of $total", progress = count.toFloat() / total) }
        }
        if (cancelled) {
            SubFiles.change(file.id) { it.copy(status = "Cancelled", progress = 0f) }
            return
        }
        val target = DocumentFile.fromTreeUri(this, folder) ?: error("Cannot open the chosen folder")
        val base = file.name.substringBeforeLast('.') + ".${settings.target}"
        val name = generateSequence(0) { it + 1 }
            .map { if (it == 0) "$base.$extension" else "$base ($it).$extension" }
            .first { target.findFile(it) == null }
        val saved = target.createFile("application/octet-stream", name) ?: error("Cannot create a file in the chosen folder")
        contentResolver.openOutputStream(saved.uri)!!.use { it.write(doc.render(out.lines).toByteArray()) }
        var summary = "Saved $name\n$total lines into ${settings.targetName}"
        if (out.failed > 0) summary += " (${out.failed} left untranslated)"
        val now = System.currentTimeMillis()
        History.add(this, Entry(now, file.name, now, summary, saved.uri.toString(), null), null)
        SubFiles.change(file.id) { it.copy(status = summary, progress = 1f, done = true) }
    }

    private fun notification(text: String): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("Translating subtitles")
        .setContentText(text)
        .setOngoing(true)
        .build()

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopSelf()
    }

    companion object {
        const val ACTION_CANCEL = "cancel"
        const val EXTRA_FOLDER = "folder"
        private const val CHANNEL = "translate"
    }
}
