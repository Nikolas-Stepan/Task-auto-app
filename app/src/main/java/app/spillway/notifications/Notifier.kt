package app.spillway.notifications

import app.spillway.data.shownTitle
import app.spillway.design.tr
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.widget.RemoteViews
import app.spillway.R
import app.spillway.core.agent.AgentJob
import app.spillway.core.agent.JobState
import app.spillway.core.agent.PendingInput
import app.spillway.core.reminder.DueItem
import app.spillway.core.model.Occurrence
import app.spillway.core.model.Task
import app.spillway.core.reminder.NotificationPlan
import app.spillway.data.Format
import app.spillway.design.components.refNumber
import app.spillway.reminders.ActionReceiver
import app.spillway.reminders.ReminderAlarmActivity
import app.spillway.ui.MainActivity
import app.spillway.core.model.isTerminal
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

class Notifier(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    companion object {
        /** The app's own sentences among job notice texts; everything else there is the AI's wording. */
        private val FIXED_JOB_TEXT = setOf("Open the receipt to check the result.", "The slip is back on your desk")
        const val CH_REMINDERS = "reminders"
        const val CH_REMINDERS_QUIET = "reminders_quiet"
        const val CH_POPUP = "reminders_popup"
        const val CH_ALARM = "reminders_alarm"
        const val CH_SUMMARIES = "summaries"
        const val CH_SUGGESTIONS = "suggestions"
        const val CH_AI_ATTENTION = "ai_attention"
        const val CH_AI_PROGRESS = "ai_progress"
        const val CH_DOWNLOADS = "downloads"
        const val GROUP = "app.spillway.reminders"
        const val SUMMARY_ID = 1
        const val EXTRA_OPEN_OCC = "open_occurrence"
        const val EXTRA_OPEN_JOB = "open_job"
        const val EXTRA_OPEN_QUEUE = "open_queue"
        /** With EXTRA_OPEN_OCC: what to show on arrival ("split", "delegate"). */
        const val EXTRA_OPEN_INTENT = "open_intent"
        const val ID_BRIEFING = 11; const val ID_CARRY = 12; const val ID_WEEKLY = 13; const val ID_BACKUP = 14

        fun metaLine(task: Task, occ: Occurrence, dueAt: Instant?, now: Instant, zone: ZoneId): String = buildList {
            dueAt?.let { add(tr("Due") + " " + tr(Format.whenShort(it, now, zone))) }
            task.recurrence?.let { add(tr(Format.recurrence(it.value))) }
            occ.firstReminderAt?.let { if (occ.reminderCount > 1) add(tr("first reminder ${Format.since(it, now)} ago")) }
        }.joinToString(" · ").ifEmpty { tr("Whenever suits you") }
    }

    fun createChannels() {
        nm.createNotificationChannels(listOf(
            NotificationChannel(CH_REMINDERS, tr("Redelivery notices"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = tr("Gentle nudges for your tasks")
            },
            NotificationChannel(CH_REMINDERS_QUIET, tr("Redelivery notices (silent)"), NotificationManager.IMPORTANCE_LOW).apply {
                description = tr("Used when several reminders arrive close together, so your phone isn't buzzing constantly")
            },
            NotificationChannel(CH_POPUP, tr("Redelivery notices – pop-up"), NotificationManager.IMPORTANCE_HIGH).apply {
                description = tr("Drops down over whatever you're doing, with sound, every time")
            },
            NotificationChannel(CH_ALARM, tr("Redelivery notices – alarm"), NotificationManager.IMPORTANCE_HIGH).apply {
                description = tr("Rings like an alarm clock and fills the screen until you answer")
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            },
            NotificationChannel(CH_SUMMARIES, tr("Daily and weekly summaries"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = tr("Morning briefing, evening carry-over and the Sunday review")
            },
            NotificationChannel(CH_SUGGESTIONS, tr("Suggestions"), NotificationManager.IMPORTANCE_LOW).apply {
                description = tr("Quiet offers, e.g. to make something you add every week repeat by itself")
            },
            NotificationChannel(CH_AI_ATTENTION, tr("Dispatch – needs you"), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = tr("Approvals, questions and confirmations for AI jobs")
            },
            NotificationChannel(CH_AI_PROGRESS, tr("Dispatch – in transit"), NotificationManager.IMPORTANCE_LOW),
            NotificationChannel(CH_DOWNLOADS, tr("Model downloads"), NotificationManager.IMPORTANCE_LOW),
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

    private fun meta(item: DueItem, now: Instant, zone: ZoneId): String = metaLine(item.task, item.occurrence, item.dueAt, now, zone)

    /** Whether alarm reminders may take over the screen (Android 14+ lets the user switch this off per app). */
    fun canUseFullScreen(): Boolean = Build.VERSION.SDK_INT < 34 || nm.canUseFullScreenIntent()

    fun post(plan: NotificationPlan, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        if (!canPost()) return
        val quietChannel = if (plan.audible) CH_REMINDERS else CH_REMINDERS_QUIET
        plan.alarms.forEach { alarm(it, now, zone) }
        for (item in plan.individual) {
            val occ = item.occurrence
            val channel = if (occ.id in plan.popups) CH_POPUP else quietChannel
            if (occ.id in plan.stuck) { stuck(item, channel, plan.popups.contains(occ.id)); continue }
            val m = meta(item, now, zone)
            val big = RemoteViews(context.packageName, R.layout.notif_actions).apply {
                setTextViewText(R.id.n_title, item.task.shownTitle)
                setTextViewText(R.id.n_meta, m)
                setTextViewText(R.id.n_ref, noticeLine(occ.id, occ.reminderCount))
                setOnClickPendingIntent(R.id.n_now, actionIntent(occ.id, occ.version, ActionReceiver.NOW))
                setOnClickPendingIntent(R.id.n_later, actionIntent(occ.id, occ.version, ActionReceiver.LATER))
                setOnClickPendingIntent(R.id.n_skip, actionIntent(occ.id, occ.version, ActionReceiver.SKIP))
                setOnClickPendingIntent(R.id.n_done, actionIntent(occ.id, occ.version, ActionReceiver.DONE))
            }
            val n = Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(context.getColor(R.color.notif_accent))
                .setSubText(noticeLine(occ.id, occ.reminderCount))
                .setContentTitle(item.task.shownTitle)
                .setContentText(m)
                .setStyle(Notification.DecoratedCustomViewStyle())
                .setCustomBigContentView(big)
                // A pop-up banner carries the four buttons too, so it can be answered without opening anything.
                .apply { if (occ.id in plan.popups) setCustomHeadsUpContentView(big) }
                // All four actions live in the expanded view (Android only displays three standard action buttons).
                .setContentIntent(openIntent(occ.id.hashCode()) { putExtra(EXTRA_OPEN_OCC, occ.id) })
                // Pop-ups stay out of the group so Android shows each one as its own banner.
                .apply { if (occ.id !in plan.popups) setGroup(GROUP) }
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_notification).setContentTitle(tr("Redelivery notice")).build())
                // A pop-up re-alerts on every reminder; the others make a sound once at most.
                .setOnlyAlertOnce(occ.id !in plan.popups)
                .setAutoCancel(true)
                .build()
            nm.notify(occ.id, 0, n)
        }
        val grouped = plan.individual.filter { it.occurrence.id !in plan.popups }
        val all = grouped + plan.summarised
        if (all.isNotEmpty()) {
            val style = Notification.InboxStyle()
            grouped.forEach { style.addLine(it.task.shownTitle) }
            if (plan.summarised.isNotEmpty()) style.setSummaryText("+${plan.summarised.size} more – open the desk")
            val summary = Notification.Builder(context, quietChannel)
                .setSmallIcon(R.drawable.ic_notification)
                .setColor(context.getColor(R.color.notif_accent))
                .setContentTitle(tr("${all.size} slip${if (all.size == 1) "" else "s"} on your desk"))
                .setContentText(tr(if (plan.summarised.isEmpty()) "Tap to open the desk" else "+${plan.summarised.size} more on the desk"))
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

    private fun openOcc(occId: String, intent: String?) = openIntent((occId + (intent ?: "")).hashCode()) {
        putExtra(EXTRA_OPEN_OCC, occId); intent?.let { putExtra(EXTRA_OPEN_INTENT, it) }
    }

    /** Pushed back many times: asked once whether to split it, drop it or hand it to the AI. */
    private fun stuck(item: DueItem, channel: String, popup: Boolean) {
        val occ = item.occurrence
        val times = occ.snoozeCount + occ.skipAheadCount
        val text = tr("Pushed back $times times. Split it into smaller steps, drop it, or hand it to the AI?")
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notif_accent))
            .setSubText(noticeLine(occ.id, occ.reminderCount))
            .setContentTitle(item.task.shownTitle)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openOcc(occ.id, null))
            .addAction(Notification.Action.Builder(null, tr("Split it"), openOcc(occ.id, "split")).build())
            .addAction(standardAction(occ, ActionReceiver.DROP, tr("Drop it")))
            .addAction(Notification.Action.Builder(null, tr("Hand to AI"), openOcc(occ.id, "delegate")).build())
            .apply { if (!popup) setGroup(GROUP) }
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
        nm.notify(occ.id, 0, n)
    }

    /** Morning briefing, evening carry-over, Sunday review: one quiet-ish notice each. */
    fun summary(id: Int, d: app.spillway.core.automation.DigestText, silent: Boolean) {
        if (!canPost()) return
        val style = Notification.InboxStyle().setBigContentTitle(tr(d.title))
        d.lines.take(6).forEach { style.addLine(if (" · " in it) tr(it) else it) } // a bare line is a slip title, shown as written
        if (d.lines.size > 6) style.setSummaryText(tr("+${d.lines.size - 6} more on the desk"))
        val n = Notification.Builder(context, CH_SUMMARIES)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notif_accent))
            .setContentTitle(tr(d.title))
            .setContentText(tr(d.body))
            .setStyle(if (d.lines.isEmpty()) Notification.BigTextStyle().bigText(tr(d.body)) else style)
            .setContentIntent(openIntent(100 + id) { putExtra(EXTRA_OPEN_QUEUE, true) })
            .setOnlyAlertOnce(silent)
            // The platform Builder has no setSilent; this is what NotificationCompat.setSilent does on API 26+.
            .apply { if (silent) setGroup("silent").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY) }
            .setAutoCancel(true)
            .build()
        nm.notify(id, n)
    }

    /** "You add this every week – make it repeat?" One quiet offer per task, with the one-tap answer. */
    fun repeatOffer(task: app.spillway.core.model.Task, s: app.spillway.core.automation.RepeatDetector.Suggestion) {
        if (!canPost()) return
        val make = PendingIntent.getBroadcast(
            context, ("rep" + task.id).hashCode(),
            Intent(context, ActionReceiver::class.java).setAction(ActionReceiver.ACTION)
                .putExtra(ActionReceiver.EXTRA_KIND, ActionReceiver.MAKE_RECURRING).putExtra(ActionReceiver.EXTRA_TASK, task.id)
                .putExtra(ActionReceiver.EXTRA_FREQ, s.frequency.name).putExtra(ActionReceiver.EXTRA_INTERVAL, s.interval)
                .putExtra(ActionReceiver.EXTRA_OCC, "-"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CH_SUGGESTIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notif_accent))
            .setContentTitle(tr("Make “${task.title}” repeat ${s.label}?"))
            .setContentText(tr("You've added it ${s.times} times, about ${s.label}."))
            .addAction(Notification.Action.Builder(null, tr("Repeat ${s.label}"), make).build())
            .setContentIntent(openIntent(("repo" + task.id).hashCode()) { putExtra(EXTRA_OPEN_QUEUE, true) })
            .setAutoCancel(true)
            .build()
        nm.notify("repeat:${task.id}", 0, n)
    }

    fun cancelTag(tag: String) = nm.cancel(tag, 0)

    private fun standardAction(occ: Occurrence, kind: String, label: String) =
        Notification.Action.Builder(null, label, actionIntent(occ.id, occ.version, kind)).build()

    /**
     * Alarm style: rings on the alarm stream and repeats until answered (or [ReminderSettings.alarmRingFor]
     * passes), and opens [ReminderAlarmActivity] full screen when the phone is locked or idle. While the
     * phone is in use Android shows it as a banner that stays until one of its buttons is pressed.
     */
    private fun alarm(item: DueItem, now: Instant, zone: ZoneId) {
        val occ = item.occurrence
        val m = meta(item, now, zone)
        val full = PendingIntent.getActivity(
            context, ("alarm" + occ.id).hashCode(), ReminderAlarmActivity.intent(context, occ.id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val ringFor = app.spillway.SpillwayApp.graph(context).settings.current.reminders.alarmRingFor
        val n = Notification.Builder(context, CH_ALARM)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notif_accent))
            .setSubText(noticeLine(occ.id, occ.reminderCount))
            .setContentTitle(item.task.shownTitle)
            .setContentText(m)
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(standardAction(occ, ActionReceiver.DONE, tr("Done")))
            .addAction(standardAction(occ, ActionReceiver.LATER, tr("Later")))
            .addAction(standardAction(occ, ActionReceiver.NOW, tr("Start now")))
            .setDeleteIntent(actionIntent(occ.id, occ.version, ActionReceiver.SILENCE))
            .setTimeoutAfter(ringFor.toMillis())
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(context, CH_ALARM).setSmallIcon(R.drawable.ic_notification).setContentTitle(tr("Redelivery notice")).build())
            .setOngoing(true)
            .build()
        n.flags = n.flags or Notification.FLAG_INSISTENT
        nm.notify(occ.id, 0, n)
    }

    /**
     * Stops an alarm ringing but keeps the slip in the shade as an ordinary, silent notice
     * (after the ring time runs out, or when the alarm is swiped away or opened).
     */
    fun silence(occurrenceId: String) {
        val graph = app.spillway.SpillwayApp.graph(context)
        graph.scope.launch {
            val item = graph.tasks.item(occurrenceId) ?: return@launch
            if (item.occurrence.status.isTerminal) { cancelTask(occurrenceId); return@launch }
            post(NotificationPlan(listOf(DueItem(item.task, item.occurrence, item.dueAt)), emptyList(), audible = false))
        }
    }

    /** "D-4F2A-91 · 2nd notice" – the slip's reference, shared with the app and widgets. */
    private fun noticeLine(occId: String, count: Int): String {
        val ref = refNumber('D', occId)
        if (count <= 1) return ref
        val suffix = when { count % 100 in 11..13 -> "th"; count % 10 == 1 -> "st"; count % 10 == 2 -> "nd"; count % 10 == 3 -> "rd"; else -> "th" }
        return "$ref · $count$suffix notice"
    }

    fun job(job: AgentJob) {
        if (!canPost()) return
        val tag = "job:${job.id}"
        val (channel, title, text) = when {
            job.state == JobState.NEEDS_INPUT -> when (val p = job.pending) {
                is PendingInput.Approval -> Triple(CH_AI_ATTENTION, "Authorisation needed: ${p.card.title}", "${job.taskTitle} – ${p.reason}")
                is PendingInput.Question -> Triple(CH_AI_ATTENTION, "Question about ${job.taskTitle}", p.question)
                is PendingInput.ConfirmOutcome -> Triple(CH_AI_ATTENTION, "Did it go through?", p.question)
                null -> Triple(CH_AI_ATTENTION, "AI needs you: ${job.taskTitle}", "")
            }
            // Only a verified result is called "verified"; anything else says plainly that it was not checked.
            job.state == JobState.COMPLETED -> Triple(
                CH_AI_ATTENTION,
                if (job.result?.verified == true) "Returned · verified: ${job.taskTitle}" else "Returned · not verified: ${job.taskTitle}",
                job.result?.statusNote ?: job.result?.summary ?: "Open the receipt to check the result.",
            )
            job.state == JobState.FAILED -> Triple(CH_AI_ATTENTION, "Couldn't finish: ${job.taskTitle}", job.failure ?: "The slip is back on your desk")
            job.state == JobState.WORKING -> Triple(CH_AI_PROGRESS, "In transit: ${job.taskTitle}", job.steps.lastOrNull()?.text ?: "")
            else -> { nm.cancel(tag, 0); return }
        }
        val body = if (text in FIXED_JOB_TEXT) tr(text) else text
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(context.getColor(R.color.notif_accent_dispatch))
            .setSubText(refNumber('J', job.id))
            // The text is the AI's or the person's own wording; only fixed app sentences in it have a translation.
            .setContentTitle(tr(title)).setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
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
