package app.spillway.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.RemoteViews
import app.spillway.R
import app.spillway.core.agent.AgentJob
import app.spillway.core.agent.JobState
import app.spillway.core.agent.PendingInput
import app.spillway.core.reminder.DueItem
import app.spillway.core.reminder.NotificationPlan
import app.spillway.data.Format
import app.spillway.reminders.ActionReceiver
import app.spillway.ui.MainActivity
import java.time.Instant
import java.time.ZoneId

class Notifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    companion object {
        const val CH_REMINDERS = "reminders"
        const val CH_REMINDERS_QUIET = "reminders_quiet"
        const val CH_AI_ATTENTION = "ai_attention"
        const val CH_AI_PROGRESS = "ai_progress"
        const val CH_DOWNLOADS = "downloads"
        const val GROUP = "app.spillway.reminders"
        const val SUMMARY_ID = 1
        const val EXTRA_OPEN_OCC = "open_occurrence"
        const val EXTRA_OPEN_JOB = "open_job"
        const val EXTRA_OPEN_QUEUE = "open_queue"
    }

    fun createChannels() {
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_REMINDERS, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Gentle nudges for your tasks"
            },
            NotificationChannel(CH_REMINDERS_QUIET, "Reminders (silent)", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Used when several reminders arrive close together, so your phone isn't buzzing constantly"
            },
            NotificationChannel(CH_AI_ATTENTION, "AI needs you", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Approvals, questions and confirmations for AI jobs"
            },
            NotificationChannel(CH_AI_PROGRESS, "AI progress", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(CH_DOWNLOADS, "Model downloads", NotificationManager.IMPORTANCE_LOW),
        ))
    }

    fun canPost(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED && nm.areNotificationsEnabled()

    private fun openIntent(code: Int, build: Intent.() -> Unit): PendingIntent = PendingIntent.getActivity(
        context, code, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP).apply(build),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun actionIntent(occId: String, version: Long, kind: String): PendingIntent = PendingIntent.getBroadcast(
        context, (occId + kind).hashCode(),
        Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.ACTION)
            .putExtra(ActionReceiver.EXTRA_OCC, occId).putExtra(ActionReceiver.EXTRA_VERSION, version).putExtra(ActionReceiver.EXTRA_KIND, kind),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun meta(item: DueItem, now: Instant, zone: ZoneId): String = buildList {
        item.dueAt?.let { add("Due " + Format.whenShort(it, now, zone)) }
        item.task.recurrence?.let { add(Format.recurrence(it.value)) }
        item.occurrence.firstReminderAt?.let { if (item.occurrence.reminderCount > 1) add("first reminder ${Format.since(it, now)} ago") }
    }.joinToString(" · ").ifEmpty { "Whenever suits you" }

    fun post(plan: NotificationPlan, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        if (!canPost()) return
        val channel = if (plan.audible) CH_REMINDERS else CH_REMINDERS_QUIET
        for (item in plan.individual) {
            val occ = item.occurrence
            val m = meta(item, now, zone)
            val big = RemoteViews(context.packageName, R.layout.notif_actions).apply {
                setTextViewText(R.id.n_title, item.task.title)
                setTextViewText(R.id.n_meta, m)
                setOnClickPendingIntent(R.id.n_now, actionIntent(occ.id, occ.version, ActionReceiver.NOW))
                setOnClickPendingIntent(R.id.n_later, actionIntent(occ.id, occ.version, ActionReceiver.LATER))
                setOnClickPendingIntent(R.id.n_skip, actionIntent(occ.id, occ.version, ActionReceiver.SKIP))
                setOnClickPendingIntent(R.id.n_done, actionIntent(occ.id, occ.version, ActionReceiver.DONE))
            }
            val n = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(item.task.title)
                .setContentText(m)
                .setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomBigContentView(big)
                // All four actions live in the expanded view (Android only displays three standard action buttons).
                .setContentIntent(openIntent(occ.id.hashCode()) { putExtra(EXTRA_OPEN_OCC, occ.id) })
                .setGroup(GROUP)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle("Spillway reminder").build())
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build()
            nm.notify(occ.id, 0, n)
        }
        val all = plan.individual + plan.summarised
        if (all.isNotEmpty()) {
            val style = Notification.InboxStyle()
            plan.individual.forEach { style.addLine(it.task.title) }
            if (plan.summarised.isNotEmpty()) style.setSummaryText("+${plan.summarised.size} more – open the queue")
            val summary = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("${all.size} reminder${if (all.size == 1) "" else "s"}")
                .setContentText(if (plan.summarised.isEmpty()) "Tap to open" else "+${plan.summarised.size} more in the queue")
                .setStyle(style)
                .setGroup(GROUP).setGroupSummary(true)
                .setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
                .setContentIntent(openIntent(SUMMARY_ID) { putExtra(EXTRA_OPEN_QUEUE, true) })
                .setOnlyAlertOnce(!plan.audible)
                .setAutoCancel(true)
                .build()
            nm.notify(SUMMARY_ID, summary)
        }
    }

    fun cancelTask(occurrenceId: String) = nm.cancel(occurrenceId, 0)

    fun job(job: AgentJob) {
        if (!canPost()) return
        val tag = "job:${job.id}"
        val (channel, title, text) = when {
            job.state == JobState.NEEDS_INPUT -> when (val p = job.pending) {
                is PendingInput.Approval -> Triple(CH_AI_ATTENTION, "Approve? ${p.card.title}", "${job.taskTitle} – ${p.reason}")
                is PendingInput.Question -> Triple(CH_AI_ATTENTION, "Question about ${job.taskTitle}", p.question)
                is PendingInput.ConfirmOutcome -> Triple(CH_AI_ATTENTION, "Did it go through?", p.question)
                null -> Triple(CH_AI_ATTENTION, job.taskTitle, "Needs you")
            }
            job.state == JobState.COMPLETED -> Triple(CH_AI_ATTENTION, job.taskTitle, job.result?.statusNote ?: "Finished")
            job.state == JobState.FAILED -> Triple(CH_AI_ATTENTION, "AI couldn't finish: ${job.taskTitle}", job.failure ?: "Back on your list")
            job.state == JobState.WORKING -> Triple(CH_AI_PROGRESS, "Working on ${job.taskTitle}", job.steps.lastOrNull()?.text ?: "")
            else -> { nm.cancel(tag, 0); return }
        }
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openIntent(tag.hashCode()) { putExtra(EXTRA_OPEN_JOB, job.id) })
            .setOngoing(job.state == JobState.WORKING)
            .setOnlyAlertOnce(true)
            .setAutoCancel(job.state != JobState.WORKING)
            .build()
        nm.notify(tag, 0, n)
    }

    fun downloadNotification(title: String, done: Long, total: Long?): Notification =
        Notification.Builder(context, CH_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (total != null && total > 0) "${done * 100 / total}%" else "${done / (1024 * 1024)} MB")
            .setProgress(100, if (total != null && total > 0) (done * 100 / total).toInt() else 0, total == null)
            .setOngoing(true)
            .build()
}
