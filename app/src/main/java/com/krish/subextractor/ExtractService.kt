package com.krish.subextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.documentfile.provider.DocumentFile
import com.krish.subextractor.core.languageOf
import com.krish.subextractor.core.toSrt
import kotlin.concurrent.thread

/** Works through the queue one video at a time, also while the screen is off. */
class ExtractService : Service() {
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
        val erase = intent.getBooleanExtra(EXTRA_ERASE, false)
        val speed = Speed.valueOf(intent.getStringExtra(EXTRA_SPEED) ?: Speed.BALANCED.name)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Extraction", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(
            this, 1, notification("Starting", erase = erase),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        if (worker == null) {
            cancelled = false
            Jobs.running.value = true
            val again = Intent(intent)
            worker = thread { work(folder, speed, erase, manager, again) }
        }
        return START_NOT_STICKY
    }

    private fun work(folder: Uri, speed: Speed, erase: Boolean, manager: NotificationManager, again: Intent) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "subextractor:work")
        lock.acquire((if (erase) 12 else 6) * 60 * 60 * 1000L)
        try {
            val settings = TranslateSettings.load(getSharedPreferences("settings", 0))
            val queue = Jobs.list.value.filterNot { it.done }
            for ((index, job) in queue.withIndex()) {
                if (cancelled) break
                val picture = Thumbs.load(this, job.uri)
                manager.notify(1, notification("${index + 1} of ${queue.size}: ${job.name}", picture, erase))
                Jobs.change(job.id) { it.copy(active = true) }
                try {
                    if (erase) erase(job, folder) else process(job, folder, speed, settings, picture)
                } catch (e: Throwable) {
                    Log.e("SubExtractor", "Failed: ${job.name}", e)
                    Jobs.change(job.id) { it.copy(status = "Failed: ${e.message ?: e.javaClass.simpleName}") }
                } finally {
                    Jobs.change(job.id) { it.copy(active = false) }
                }
                Jobs.list.value.firstOrNull { it.id == job.id }?.let { end ->
                    val kind = if (erase) "Erase" else "Extract"
                    TaskLog.add(
                        this,
                        TaskRecord(0, "$kind: ${job.name}", System.currentTimeMillis(), end.done, end.status),
                        if (end.done) null else { context -> context.startForegroundService(Intent(again)) },
                    )
                }
            }
        } finally {
            if (lock.isHeld) lock.release()
            Jobs.running.value = false
            worker = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun erase(job: Job, folder: Uri) {
        val name = removeSubtitles(this, job, folder, { cancelled }) { part, status ->
            Jobs.change(job.id) { it.copy(progress = part, status = status) }
        }
        Jobs.change(job.id) {
            if (name == null) it.copy(status = "Cancelled", progress = 0f)
            else it.copy(status = "Saved $name", progress = 1f, done = true)
        }
    }

    /** A name that does not overwrite an earlier result and still ends in .srt. */
    private fun freeName(folder: DocumentFile, base: String): String =
        generateSequence(0) { it + 1 }
            .map { if (it == 0) "$base.srt" else "$base ($it).srt" }
            .first { folder.findFile(it) == null }

    private fun process(job: Job, folder: Uri, speed: Speed, settings: TranslateSettings, picture: Bitmap?) {
        Jobs.change(job.id) { it.copy(status = "Loading models", progress = 0f) }
        val read = readHardsubs(this, job.uri, job.top, job.bottom, speed.stepMs, { cancelled }) { part, found ->
            Jobs.change(job.id) { it.copy(progress = part, status = "$found subtitles so far") }
        }
        if (read == null) {
            Jobs.change(job.id) { it.copy(status = "Cancelled", progress = 0f) }
            return
        }
        val result = read.result
        val cues = result.cues
        if (cues.isEmpty()) {
            Jobs.change(job.id) { it.copy(status = "No subtitles found. Check the subtitle area.", progress = 1f) }
            return
        }
        val target = DocumentFile.fromTreeUri(this, folder) ?: error("Cannot open the chosen folder")
        val base = job.name.substringBeforeLast('.')
        val file = save(target, base, toSrt(cues))
        Doubts.save(this, file.uri.toString(), cues)
        val language = languageOf(cues.joinToString("") { it.text })
        val summary = "Saved ${file.name}\n$language · ${cues.size} subtitles from ${read.pieces} pieces " +
            "(${result.merged} repeats joined, ${result.dropped} removed)"

        // The original is already on disk, so a translation problem loses nothing.
        var translated: DocumentFile? = null
        var note = ""
        if (settings.target.isNotEmpty() && !cancelled) {
            Jobs.change(job.id) { it.copy(status = "Translating to ${settings.targetName}", progress = 0f) }
            try {
                val out = translate(cues.map { it.text }, language, settings, { cancelled }) { count ->
                    Jobs.change(job.id) {
                        it.copy(status = "Translating $count of ${cues.size}", progress = count.toFloat() / cues.size)
                    }
                }
                if (cancelled) {
                    note = "\nTranslation cancelled"
                } else {
                    val lines = cues.mapIndexed { i, cue -> cue.copy(text = out.lines[i]) }
                    translated = save(target, "$base.${settings.target}", toSrt(lines))
                    note = "\n${settings.targetName}: ${translated.name}"
                    if (out.failed > 0) note += " (${out.failed} lines left untranslated)"
                }
            } catch (e: Exception) {
                Log.e("SubExtractor", "Translation failed: ${job.name}", e)
                note = "\nTranslation failed. ${e.message ?: e.javaClass.simpleName}"
            }
        }
        History.add(
            this,
            Entry(
                System.currentTimeMillis(), job.name, System.currentTimeMillis(), summary + note,
                file.uri.toString(), translated?.uri?.toString(), job.uri.toString(),
            ),
            picture,
        )
        Jobs.change(job.id) { it.copy(status = summary + note, progress = 1f, done = true) }
    }

    private fun save(folder: DocumentFile, base: String, text: String): DocumentFile {
        val file = folder.createFile("application/octet-stream", freeName(folder, base))
            ?: error("Cannot create a file in the chosen folder")
        contentResolver.openOutputStream(file.uri)!!.use { it.write(text.toByteArray()) }
        return file
    }

    private fun notification(text: String, picture: Bitmap? = null, erase: Boolean = false): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setLargeIcon(picture)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(if (erase) "Erasing subtitles" else "Extracting subtitles")
        .setContentText(text)
        .setOngoing(true)
        .build()

    // Android 15 limits this kind of service to a few hours a day.
    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelled = true
        stopSelf()
    }

    companion object {
        const val ACTION_CANCEL = "cancel"
        const val EXTRA_FOLDER = "folder"
        const val EXTRA_SPEED = "speed"
        const val EXTRA_ERASE = "erase"
        private const val CHANNEL = "extract"
    }
}
