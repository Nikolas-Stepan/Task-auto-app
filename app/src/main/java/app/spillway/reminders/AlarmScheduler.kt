package app.spillway.reminders

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * One alarm for the earliest pending reminder. Android timing limits (documented in docs/REMINDERS.md):
 *  - With "Alarms & reminders" allowed, setExactAndAllowWhileIdle fires on time even in Doze
 *    (but at most about once per 9 minutes per app while idle).
 *  - Without it, setAndAllowWhileIdle may be delayed by several minutes in Doze.
 *  - Force-stopping the app or aggressive vendor battery savers can cancel alarms; a 15-minute
 *    WorkManager sweep re-arms them and posts anything that was missed (late reminders are shown once).
 */
class AlarmScheduler(private val context: Context) {
    private val am = context.getSystemService(AlarmManager::class.java)

    fun canScheduleExact(): Boolean = am.canScheduleExactAlarms()

    private fun pending(): PendingIntent = PendingIntent.getBroadcast(
        context, 1, Intent(context, ReminderAlarmReceiver::class.java).setAction(ReminderAlarmReceiver.ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(at: Instant?) {
        val pi = pending()
        if (at == null) { am.cancel(pi); return }
        val t = at.toEpochMilli().coerceAtLeast(System.currentTimeMillis() + 1_000)
        if (canScheduleExact()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
    }

    fun ensureSweep() {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            "reminder-sweep", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ReminderSweepWorker>(15, TimeUnit.MINUTES).build(),
        )
    }
}
