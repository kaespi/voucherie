package app.voucherie

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.voucherie.core.Reminder
import app.voucherie.core.Reminders
import app.voucherie.core.Repository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.TimeUnit

/** Decides once a day which coupons need a reminder. */
class ReminderScheduler(private val context: Context, private val repository: Repository, private val settings: Settings) {
    private val mutex = Mutex()

    fun createChannel() {
        val channel = NotificationChannel(CHANNEL, context.localized().getString(R.string.channel_expiry), NotificationManager.IMPORTANCE_DEFAULT)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun canNotify(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    /** Sets the alarm for the next check. Android may delay it by some minutes, which is fine here. */
    fun scheduleNext(now: ZonedDateTime = ZonedDateTime.now()) {
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (!settings.reminders.enabled) return alarms.cancel(intent)
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, Reminders.nextCheck(settings.reminders, now).toInstant().toEpochMilli(), intent)
    }

    /**
     * Posts what is due. Safe to call at any time: nothing is sent twice, and nothing before the
     * chosen time of day. Called by the alarm, but also after a restart, sync or when the app opens,
     * so that a reminder still arrives if the phone was off or suppressed the alarm.
     */
    suspend fun check(now: ZonedDateTime = ZonedDateTime.now()) = mutex.withLock {
        if (now.toLocalTime() < settings.reminders.time || !canNotify()) return@withLock
        repository.load()
        val coupons = repository.state.first { it.loaded }.coupons
        val handled = Reminders.prune(settings.handledReminders, coupons).toMutableSet()
        for (reminder in Reminders.due(coupons, settings.reminders, now.toLocalDate(), handled)) {
            post(reminder)
            handled += reminder.handled
        }
        settings.handledReminders = handled
    }

    private fun post(reminder: Reminder) {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val id = reminder.coupon.id
        val open = PendingIntent.getActivity(
            context, id.hashCode(), Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_COUPON, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val date = reminder.coupon.data.expiryDate!!.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
        // On the lock screen only the fact that something expires is visible, not what.
        val lockScreen = builder().setContentTitle(context.localized().getString(R.string.reminder_hidden)).build()
        val notification = builder()
            .setContentTitle(reminder.coupon.data.title)
            .setContentText(
                when (reminder.daysLeft) {
                    0 -> context.localized().getString(R.string.reminder_today)
                    1 -> context.localized().getString(R.string.reminder_tomorrow)
                    else -> context.localized().getString(R.string.reminder_days, reminder.daysLeft, date)
                },
            )
            .setContentIntent(open).setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(lockScreen)
            .build()
        NotificationManagerCompat.from(context).notify(id, 1, notification)
    }

    private fun builder() = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
        .setColor(context.getColor(R.color.ic_launcher_background)).setCategory(Notification.CATEGORY_REMINDER)

    companion object {
        const val CHANNEL = "expiry"
    }
}

/** Woken by the daily alarm, and by everything that makes Android forget or shift alarms. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.voucherie
        app.reminders.scheduleNext()
        val pending = goAsync()
        app.scope.launch {
            try {
                app.reminders.check()
            } finally {
                pending.finish()
            }
        }
    }
}

/** Synchronises in the background, so that coupons shared by others also trigger reminders here. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.voucherie
        val complete = app.repository.sync()
        app.reminders.check()
        val signedIn = app.repository.state.value.account?.signedOut == false
        return if (complete || !signedIn || runAttemptCount >= 5) Result.success() else Result.retry()
    }

    companion object {
        private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** Uploads changes as soon as there is a connection. */
        fun requestNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("sync-now", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun setPeriodic(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) {
                manager.cancelUniqueWork("sync-periodic")
                return
            }
            val request = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(online).build()
            manager.enqueueUniquePeriodicWork("sync-periodic", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
