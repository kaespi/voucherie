package app.voucherie

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.voucherie.core.Release
import app.voucherie.core.ReleaseSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Keeps the app up to date with the releases on GitHub. Android only accepts an update signed with the same key. */
class Updates(private val context: Context, private val settings: Settings, private val source: ReleaseSource) {
    private val mutex = Mutex()
    private val folder = File(context.cacheDir, "update")
    val installed: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private val mutableAvailable = MutableStateFlow(settings.availableUpdate?.takeIf { it.isNewerThan(installed) })

    /** A newer version, once it has been found. */
    val available: StateFlow<Release?> = mutableAvailable

    /** What to do if an installation started by the user fails. */
    var onFailure: () -> Unit = {}

    /** Android closes the app when it installs an update. This prevents it while somebody is in the middle of something. */
    var inUse: () -> Boolean = { false }

    /** Android 12 and newer install updates without asking, but only after the user has allowed the app to install apps. */
    val canInstallSilently get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && context.packageManager.canRequestPackageInstalls()

    fun createChannel() {
        val channel = NotificationChannel(CHANNEL, context.localized().getString(R.string.channel_updates), NotificationManager.IMPORTANCE_LOW)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun schedule() {
        val debuggable = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 // signed with another key
        UpdateWorker.setPeriodic(context, settings.autoUpdate && !debuggable)
    }

    /** @return the newer version, if there is one */
    suspend fun check(): Release? = mutex.withLock {
        val release = withContext(Dispatchers.IO) { source.latest() }?.takeIf { it.isNewerThan(installed) }
        if (release == null) withContext(Dispatchers.IO) { folder.deleteRecursively() }
        settings.availableUpdate = release
        mutableAvailable.value = release
        release
    }

    /**
     * Installs the update without anybody noticing, or tells the user if Android wants to ask them.
     * @return false if it should be tried again soon
     */
    suspend fun installInBackground(): Boolean {
        val release = check() ?: return true
        // Not at the expense of the user's data plan. The app still shows that there is an update.
        if (context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered) return true
        val file = download(release)
        if (!canInstallSilently) {
            notifyReady(release)
            return true
        }
        return withContext(Dispatchers.Main) {
            if (inUse()) return@withContext false
            install(file, background = true)
            true
        }
    }

    /** Started by the user, who is asked by Android if necessary. */
    suspend fun installNow() {
        val release = check() ?: return // there may be an even newer one by now
        install(download(release), background = false)
    }

    private suspend fun download(release: Release): File = mutex.withLock {
        withContext(Dispatchers.IO) {
            // The checksum in the name, in case the file of a release is replaced
            val file = File(folder, listOfNotNull("voucherie", release.version, release.sha256).joinToString("-") + ".apk")
            if (!file.exists()) {
                folder.deleteRecursively()
                folder.mkdirs()
                source.download(release, file)
            }
            val info = context.packageManager.getPackageArchiveInfo(file.path, 0)
            val current = context.packageManager.getPackageInfo(context.packageName, 0)
            if (info?.packageName != context.packageName || PackageInfoCompat.getLongVersionCode(info) <= PackageInfoCompat.getLongVersionCode(current)) {
                file.delete()
                throw UpdateFailed()
            }
            file
        }
    }

    private suspend fun install(file: File, background: Boolean) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } } // remains of earlier attempts
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(file.length())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("voucherie", 0, file.length()).use { output ->
                    file.inputStream().use { it.copyTo(output) }
                    session.fsync(output)
                }
                // Android adds the result, so the intent has to be mutable. It names its receiver and cannot be redirected.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = Intent(context, UpdateReceiver::class.java).putExtra(UpdateReceiver.BACKGROUND, background)
                session.commit(PendingIntent.getBroadcast(context, id, result, mutable or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Only once for each version. */
    fun notifyReady(release: Release) {
        if (settings.notifiedUpdate == release.version) return
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_UPDATE, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.ic_launcher_background))
            .setContentTitle(context.localized().getString(R.string.update_available, release.version)).setContentText(context.localized().getString(R.string.update_tap))
            .setContentIntent(open).setAutoCancel(true).build()
        NotificationManagerCompat.from(context).notify("update", 1, notification)
        settings.notifiedUpdate = release.version
    }

    companion object {
        const val CHANNEL = "updates"

        /** How long after leaving the app it may be closed, for example while a document is viewed in another app. */
        private const val AWAY_MS = 10 * 60_000L
        fun awayLongEnough(leftAt: Long?) = leftAt != null && SystemClock.elapsedRealtime() - leftAt >= AWAY_MS
    }
}

class UpdateFailed : IOException("The update cannot be installed")

/** Receives from Android what became of an installation. After a success, the old app no longer runs to learn about it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.voucherie
        val background = intent.getBooleanExtra(BACKGROUND, true)
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            PackageInstaller.STATUS_PENDING_USER_ACTION -> if (background) {
                val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
                runCatching { context.packageManager.packageInstaller.abandonSession(session) }
                app.updates.available.value?.let(app.updates::notifyReady)
            } else {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            else -> if (!background) app.updates.onFailure()
        }
    }

    companion object {
        const val BACKGROUND = "background"
    }
}

class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        if (applicationContext.voucherie.updates.installInBackground()) Result.success() else Result.retry()
    } catch (_: IOException) {
        Result.success() // next time
    }

    companion object {
        fun setPeriodic(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) {
                manager.cancelUniqueWork("update")
                return
            }
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.MINUTES).build()
            manager.enqueueUniquePeriodicWork("update", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
