package app.spillway.automation

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.spillway.AppGraph
import app.spillway.SpillwayApp
import app.spillway.core.automation.Digest
import app.spillway.core.automation.DigestItem
import app.spillway.core.model.Assignee
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.reminder.TaskView
import app.spillway.data.SaveSummary
import app.spillway.notifications.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.TimeUnit

/**
 * The three scheduled summaries. Inexact alarms (no exact-alarm budget spent): they may arrive a few
 * minutes late, which is fine for a summary. Each one re-arms itself after running and on every tick.
 */
class Routines(private val context: Context, private val graph: AppGraph) {
    enum class Kind { BRIEFING, CARRY_OVER, WEEKLY }

    private val am = context.getSystemService(AlarmManager::class.java)
    private val prefs = context.getSharedPreferences("routines", Context.MODE_PRIVATE)

    private fun pending(kind: Kind) = PendingIntent.getBroadcast(
        context, 20 + kind.ordinal, Intent(context, RoutineReceiver::class.java).setAction(RoutineReceiver.ACTION).putExtra(RoutineReceiver.EXTRA_KIND, kind.name),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun enabled(kind: Kind) = graph.settings.current.automation.let {
        when (kind) { Kind.BRIEFING -> it.morningBriefing; Kind.CARRY_OVER -> it.eveningCarryOver; Kind.WEEKLY -> it.weeklyReview }
    }

    /** Next time [kind] should run, in the user's waking window. */
    fun nextAt(kind: Kind, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): Instant {
        val w = graph.settings.current.reminders.wakingHours
        val today = now.atZone(zone).toLocalDate()
        fun on(date: LocalDate): Instant = when (kind) {
            Kind.BRIEFING -> w.startOn(date, zone)
            Kind.CARRY_OVER -> date.atTime(w.end).atZone(zone).toInstant().minus(Duration.ofMinutes(30))
            Kind.WEEKLY -> date.atTime(w.end).atZone(zone).toInstant().minus(Duration.ofHours(3)).let { maxOf(it, w.startOn(date, zone)) }
        }
        if (kind == Kind.WEEKLY) {
            var d = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
            if (!on(d).isAfter(now)) d = d.plusWeeks(1)
            return on(d)
        }
        return on(today).takeIf { it.isAfter(now) } ?: on(today.plusDays(1))
    }

    fun schedule() {
        for (k in Kind.entries) {
            val pi = pending(k)
            if (!enabled(k)) { am.cancel(pi); continue }
            am.setWindow(AlarmManager.RTC_WAKEUP, nextAt(k).toEpochMilli(), TimeUnit.MINUTES.toMillis(10), pi)
        }
    }

    suspend fun run(kind: Kind) {
        val now = Instant.now(); val zone = ZoneId.systemDefault()
        val stamp = now.atZone(zone).toLocalDate().toString()
        // Once per day (per week for the review), even if Android delivers the alarm twice.
        if (prefs.getString(kind.name, null) == stamp || !enabled(kind)) { schedule(); return }
        prefs.edit().putString(kind.name, stamp).apply()
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
        when (kind) {
            Kind.BRIEFING -> {
                val items = digestItems(now)
                Digest.morning(items) { it.atZone(zone).format(timeFmt) }?.let { graph.notifier.summary(Notifier.ID_BRIEFING, it, silent = false) }
            }
            Kind.CARRY_OVER -> {
                val moved = graph.tasks.carryOverToTomorrow()
                Digest.carryOver(moved)?.let { graph.notifier.summary(Notifier.ID_CARRY, it, silent = true) }
            }
            Kind.WEEKLY -> {
                val (done, added) = graph.tasks.weekCounts(now.minus(Duration.ofDays(7)))
                graph.notifier.summary(Notifier.ID_WEEKLY, Digest.weekly(done, added, digestItems(now), graph.settings.current.reminders.stuckAfter), silent = true)
            }
        }
        schedule()
    }

    private suspend fun digestItems(now: Instant): List<DigestItem> = graph.tasks.snapshot()
        .filter { (it.occurrence.status == OccurrenceStatus.OPEN || it.occurrence.status == OccurrenceStatus.IN_PROGRESS) && it.occurrence.assignee == Assignee.USER }
        .map {
            DigestItem(
                it.task.title, it.dueAt, overdue = it.dueAt?.isBefore(now) == true, today = it.view == TaskView.TODAY,
                pushedBack = it.occurrence.snoozeCount + it.occurrence.skipAheadCount,
            )
        }
}

class RoutineReceiver : BroadcastReceiver() {
    companion object { const val ACTION = "app.spillway.ROUTINE"; const val EXTRA_KIND = "kind" }

    override fun onReceive(context: Context, intent: Intent) {
        val kind = runCatching { Routines.Kind.valueOf(intent.getStringExtra(EXTRA_KIND)!!) }.getOrNull() ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try { SpillwayApp.graph(context).routines.run(kind) } finally { pending.finish() }
        }
    }
}

/** "Am I in a meeting right now?" from the phone's calendars. Read-only; nothing leaves the phone. */
class CalendarBusy(private val context: Context) {
    fun allowed() = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** End of the busy, timed event happening at [now], or null. All-day and "free" events don't count. */
    fun busyUntil(now: Instant): Instant? {
        if (!allowed()) return null
        val t = now.toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, t - 1)
            android.content.ContentUris.appendId(it, t + 1)
        }.build()
        val cols = arrayOf(
            CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.AVAILABILITY, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
        )
        var end: Long? = null
        context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val begin = c.getLong(0); val e = c.getLong(1)
                if (c.getInt(2) != 0) continue
                if (c.getInt(3) == CalendarContract.Events.AVAILABILITY_FREE) continue
                if (c.getInt(4) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                if (begin <= t && e > t) end = maxOf(end ?: 0L, e)
            }
        }
        return end?.let(Instant::ofEpochMilli)
    }
}

/** After a dictation is filed: offer repeats and prepare message drafts, in the background. */
class AfterFiling(private val graph: AppGraph) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun handle(summary: SaveSummary) {
        summary.repeats.forEach { (task, s) -> graph.notifier.repeatOffer(task, s) }
        if (graph.settings.current.automation.prepareDrafts) {
            val wanted = summary.created.filter { app.spillway.core.automation.MessageDrafter.targetOf(it) != null }
            if (wanted.isNotEmpty()) scope.launch { prepareDrafts(wanted.map { it.id }) }
        }
    }

    private suspend fun prepareDrafts(taskIds: List<String>) {
        val slot = graph.models.draftSlot
        try {
            val a = slot.acquire()
            if (a !is app.spillway.core.capture.Acquired.Ready) return
            for (id in taskIds) {
                val item = graph.tasks.snapshot().firstOrNull { it.task.id == id } ?: continue
                runCatching { a.model.draft(item.task) }.getOrNull()?.let { graph.tasks.setPreparedDraft(id, it) }
            }
        } finally {
            slot.release()
        }
    }
}

/** Daily encrypted backup to Downloads/Spillway Backups. */
class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    companion object {
        fun ensure(context: Context, on: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!on) { wm.cancelUniqueWork("daily-backup"); return }
            wm.enqueueUniquePeriodicWork("daily-backup", ExistingPeriodicWorkPolicy.KEEP, PeriodicWorkRequestBuilder<BackupWorker>(1, TimeUnit.DAYS).build())
        }
    }

    override suspend fun doWork(): Result {
        val g = SpillwayApp.graph(applicationContext)
        if (!g.settings.current.automation.dailyBackup) return Result.success()
        return if (runCatching { g.backups.backupNow() }.isSuccess) Result.success() else Result.retry()
    }
}
