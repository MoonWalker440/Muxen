// SPDX-License-Identifier: GPL-2.0-or-later
// In-app updates: stable from GitHub releases, beta from the latest passed Actions build.
package com.krish.subextractor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.ServiceCompat
import com.krish.subextractor.core.UpdateInfo
import com.krish.subextractor.core.newerVersion
import com.krish.subextractor.core.parseArtifact
import com.krish.subextractor.core.parseRelease
import com.krish.subextractor.core.parseRuns
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

private const val REPO = "MoonWalker440/Muxen"
private const val CHANNEL = "updates"
private const val JOB = 4001
private const val NOTE_FOUND = 40
private const val NOTE_DOWNLOAD = 41
private const val NOTE_READY = 42

data class UpdateState(
    val checking: Boolean = false,
    val found: UpdateInfo? = null,
    val downloading: Boolean = false,
    val progress: Float = 0f,
    val ready: File? = null,
    /** The answer to the last check, or what went wrong. */
    val message: String = "",
    val dismissed: Boolean = false,
)

object Updater {
    val state = MutableStateFlow(UpdateState())

    @Volatile
    var cancelled = false

    private fun prefs(context: Context) = context.getSharedPreferences("updates", 0)

    fun beta(context: Context) = prefs(context).getBoolean("beta", false)

    fun setBeta(context: Context, beta: Boolean) {
        if (beta == beta(context)) return
        prefs(context).edit().putBoolean("beta", beta).remove("told").apply()
        cancelled = true
        state.value = UpdateState()
        schedule(context)
        checkInBackground(context)
    }

    fun installedName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    fun label(info: UpdateInfo) = if (info.build > 0) "Beta build ${info.build}" else "Muxen ${info.version}"

    /** Beta builds are watched in the background; Android decides the exact moment. */
    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!beta(context)) {
            jobs.cancel(JOB)
            return
        }
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(
            JobInfo.Builder(JOB, ComponentName(context, UpdateJob::class.java))
                .setPeriodic(60 * 60 * 1000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build(),
        )
    }

    private fun get(path: String): String {
        val connection = URL("https://api.github.com/repos/$REPO/$path").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "Muxen")
            val code = connection.responseCode
            if (code == 403 || code == 429) throw IOException("GitHub is limiting requests. Try again later.")
            if (code == 404) throw IOException("Nothing is published yet.")
            if (code !in 200..299) throw IOException("GitHub answered $code.")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** Blocking. Returns a newer build, or null with the reason in the state message. */
    fun check(context: Context): UpdateInfo? {
        val beta = beta(context)
        state.update { it.copy(checking = true, message = "") }
        var found: UpdateInfo? = null
        val message = try {
            if (beta) {
                val run = parseRuns(get("actions/workflows/build.yml/runs?branch=main&status=success&per_page=10")).firstOrNull()
                    ?: throw IOException("No passed build yet.")
                val info = parseArtifact(get("actions/runs/${run.id}/artifacts"), run, REPO)
                when {
                    run.number <= BuildConfig.CI_RUN -> "You have the latest beta build."
                    info == null -> "The file of build ${run.number} is no longer on GitHub."
                    else -> {
                        found = info
                        ""
                    }
                }
            } else {
                val info = parseRelease(get("releases/latest")) ?: throw IOException("The latest release has no APK.")
                val mine = installedName(context)
                when {
                    newerVersion(info.version, mine) -> {
                        found = info
                        ""
                    }
                    newerVersion(mine, info.version) ->
                        "You have $mine, newer than release ${info.version}. Android cannot install an older version over it."
                    else -> "You have the latest release."
                }
            }
        } catch (e: IOException) {
            e.message ?: "Could not check."
        }
        // The channel may have been switched while GitHub was answering.
        if (beta != beta(context)) return null
        state.update {
            val same = it.found?.sha256 == found?.sha256
            it.copy(checking = false, found = found, message = message, ready = if (same) it.ready else null,
                dismissed = same && it.dismissed)
        }
        return found
    }

    fun checkInBackground(context: Context) {
        val app = context.applicationContext
        thread { check(app) }
    }

    fun download(context: Context) {
        context.startForegroundService(Intent(context, UpdateService::class.java))
    }

    /** Downloads, checks against GitHub's checksum and unpacks. Returns the APK. */
    fun fetch(context: Context, info: UpdateInfo, progress: (Float) -> Unit): File {
        if (info.sha256.isEmpty()) throw IOException("GitHub gave no checksum for this file.")
        val dir = File(context.cacheDir, "update").apply {
            deleteRecursively()
            mkdirs()
        }
        if (info.size > 0 && dir.usableSpace < info.size * 3) throw IOException("Not enough free storage.")
        val file = File(dir, if (info.zipped) "build.zip" else "Muxen.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = URL(info.url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "Muxen")
            if (connection.responseCode !in 200..299) throw IOException("The download server answered ${connection.responseCode}.")
            val total = if (info.size > 0) info.size else connection.contentLengthLong
            var got = 0L
            var shown = -1
            connection.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        if (cancelled) throw IOException("Download cancelled.")
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        got += n
                        val percent = if (total > 0) (got * 100 / total).toInt().coerceAtMost(100) else 0
                        if (percent != shown) {
                            shown = percent
                            progress(percent / 100f)
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != info.sha256) {
            dir.deleteRecursively()
            throw IOException("The file does not match GitHub's checksum, so it was thrown away.")
        }
        if (!info.zipped) return file
        val apk = File(dir, "Muxen.apk")
        ZipInputStream(file.inputStream().buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: throw IOException("No APK in the build file.")
                if (!entry.name.endsWith(".apk", true)) continue
                apk.outputStream().use { zip.copyTo(it, 1 shl 16) }
                break
            }
        }
        file.delete()
        return apk
    }

    /** Why [apk] cannot replace this app, or null when it can. */
    @Suppress("DEPRECATION")
    fun refusal(context: Context, apk: File): String? {
        val manager = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val new = manager.getPackageArchiveInfo(apk.path, flags) ?: return "The file is not a readable APK."
        val old = manager.getPackageInfo(context.packageName, flags)
        fun signers(p: PackageInfo) = p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        return when {
            new.packageName != context.packageName -> "The file is a different app."
            signers(new) != null && signers(new) != signers(old) -> "The file is signed with a different key."
            new.longVersionCode < old.longVersionCode -> "It is older than the installed version, so Android will not install it."
            else -> null
        }
    }

    fun install(context: Context) {
        val apk = state.value.ready?.takeIf { it.isFile } ?: run {
            state.update { it.copy(ready = null) }
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            state.update { it.copy(message = "Allow Muxen to install apps, then press Install again.") }
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        val app = context.applicationContext
        thread {
            runCatching {
                val installer = app.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                params.setAppPackageName(app.packageName)
                val id = installer.createSession(params)
                installer.openSession(id).use { session ->
                    session.openWrite("muxen", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out, 1 shl 16) }
                        session.fsync(out)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(app, id, Intent(app, InstallReceiver::class.java), flags).intentSender)
                }
            }.onFailure { e -> state.update { it.copy(message = "Could not install: ${e.message}") } }
        }
    }

    private fun channel(context: Context): NotificationManager {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        return manager
    }

    fun note(context: Context, title: String): Notification.Builder {
        channel(context)
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentIntent(open)
            .setAutoCancel(true)
    }

    /** One notification for each new beta build. */
    fun tell(context: Context, info: UpdateInfo) {
        if (info.build <= 0 || prefs(context).getLong("told", 0) >= info.build) return
        val manager = channel(context)
        if (!manager.areNotificationsEnabled()) return
        val start = PendingIntent.getForegroundService(
            context, 1, Intent(context, UpdateService::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        manager.notify(
            NOTE_FOUND,
            note(context, "New beta build ${info.build}")
                .setContentText(info.version)
                .addAction(Notification.Action.Builder(null, "Download", start).build())
                .build(),
        )
        prefs(context).edit().putLong("told", info.build).apply()
    }
}

class UpdateJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        thread {
            if (Updater.beta(app)) Updater.check(app)?.let { Updater.tell(app, it) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

class UpdateService : Service() {
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ServiceCompat.startForeground(
            this, NOTE_DOWNLOAD, Updater.note(this, "Downloading update").build(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
        )
        getSystemService(NotificationManager::class.java).cancel(NOTE_FOUND)
        if (worker?.isAlive != true) {
            Updater.cancelled = false
            worker = thread { work() }
        }
        return START_NOT_STICKY
    }

    private fun work() {
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "muxen:update")
        lock.acquire(30 * 60 * 1000L)
        val manager = getSystemService(NotificationManager::class.java)
        try {
            // From the notification the app may just have started, so look again.
            val info = Updater.state.value.found ?: Updater.check(this) ?: return
            Updater.state.update { it.copy(downloading = true, progress = 0f, message = "", dismissed = false) }
            val apk = Updater.fetch(this, info) { fraction ->
                Updater.state.update { it.copy(progress = fraction) }
                val percent = (fraction * 100).toInt()
                manager.notify(NOTE_DOWNLOAD, Updater.note(this, "Downloading update").setProgress(100, percent, false).setOnlyAlertOnce(true).build())
            }
            Updater.refusal(this, apk)?.let {
                apk.delete()
                throw IOException(it)
            }
            Updater.state.update { it.copy(downloading = false, ready = apk) }
            manager.notify(NOTE_READY, Updater.note(this, "${Updater.label(info)} is ready").setContentText("Tap to open and install").build())
        } catch (e: Exception) {
            Updater.state.update { it.copy(downloading = false, message = e.message ?: "Download failed.") }
        } finally {
            if (lock.isHeld) lock.release()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }
}

/** Android answers here: first to ask the person, then with the result. */
class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let {
                runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> Updater.state.update {
                it.copy(message = "Not installed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
            }
        }
    }
}
