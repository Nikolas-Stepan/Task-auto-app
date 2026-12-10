package app.spillway.core.reminder

import app.spillway.core.model.Assignee
import app.spillway.core.model.Deadline
import app.spillway.core.model.EventType
import app.spillway.core.model.MissedPolicy
import app.spillway.core.model.Occurrence
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.Task
import app.spillway.core.model.TaskEvent
import app.spillway.core.model.isTerminal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/** Result of applying an action: the updated occurrence, history events and possibly a follow-up occurrence. */
data class Transition(
    val occurrence: Occurrence,
    val events: List<TaskEvent>,
    val created: Occurrence? = null,
)

class IllegalTransition(message: String) : IllegalStateException(message)

/**
 * Pure reminder semantics. Keeps four things separate:
 *  - the task deadline ([Task.deadline]) – never changed by postponing;
 *  - the reminder frequency ([Task.reminder]);
 *  - the recurrence of the task itself ([Task.recurrence]);
 *  - the next-reminder override ([Occurrence.nextReminderIsOverride]).
 */
class ReminderEngine(
    val settings: ReminderSettings,
    private val ids: () -> String = { UUID.randomUUID().toString() },
) {
    private val waking get() = settings.wakingHours

    // ---------------------------------------------------------------- helpers

    fun deadlineZone(deadline: Deadline, deviceZone: ZoneId): ZoneId =
        deadline.zoneId?.let(ZoneId::of) ?: deviceZone

    /** The instant a deadline expires. Date-only deadlines end at the end of the (last) day. */
    fun deadlineInstant(deadline: Deadline, deviceZone: ZoneId): Instant {
        val zone = deadlineZone(deadline, deviceZone)
        val date = deadline.endDate ?: deadline.date
        return if (deadline.time != null) ZonedDateTime.of(date, deadline.time, zone).toInstant()
        else ZonedDateTime.of(date.plusDays(1), LocalTime.MIDNIGHT, zone).toInstant()
    }

    /** When an occurrence is due: the occurrence date (+ rule time) for recurring tasks, else the deadline. */
    fun dueInstant(task: Task, occ: Occurrence, zone: ZoneId): Instant? {
        val rule = task.recurrence?.value
        if (rule != null && occ.occurrenceDate != null) {
            return if (rule.time != null) ZonedDateTime.of(occ.occurrenceDate, rule.time, zone).toInstant()
            else ZonedDateTime.of(occ.occurrenceDate.plusDays(1), LocalTime.MIDNIGHT, zone).toInstant()
        }
        return task.deadline?.value?.let { deadlineInstant(it, zone) }
    }

    private fun align(task: Task, candidate: Instant, zone: ZoneId): Instant =
        if (task.reminder.respectQuietHours) waking.nextAwake(candidate, zone) else candidate

    private fun event(occ: Occurrence, type: EventType, now: Instant, detail: String? = null, next: Instant? = null) =
        TaskEvent(ids(), occ.taskId, occ.id, type, now, detail, next)

    private fun Occurrence.bump() = copy(version = version + 1)

    private fun requireActive(occ: Occurrence) {
        if (occ.status.isTerminal) throw IllegalTransition("Occurrence ${occ.id} is already ${occ.status}")
    }

    // ---------------------------------------------------------------- creation

    /** Suggested default reminder policy when the user/AI did not choose one. */
    fun defaultPolicy(deadline: Deadline?, now: Instant, zone: ZoneId): ReminderPolicy {
        val today = now.atZone(zone).toLocalDate()
        val preset = when {
            deadline == null -> settings.undatedPreset
            !deadline.date.isAfter(today) -> settings.dueTodayPreset
            else -> settings.datedPreset
        }
        return ReminderPolicy(preset.defaultInterval, preset)
    }

    /** Creates the first occurrence for a newly saved task. */
    fun createFirstOccurrence(task: Task, now: Instant, zone: ZoneId): Transition {
        val rule = task.recurrence?.value
        val today = now.atZone(zone).toLocalDate()
        val base = Occurrence(
            id = ids(), taskId = task.id, sequence = 0,
            occurrenceDate = rule?.let { RecurrenceCalculator.firstOnOrAfter(it, today) },
        )
        val first = firstReminderFor(task, base, now, zone)
        val occ = base.copy(nextReminderAt = first)
        return Transition(occ, listOf(event(occ, EventType.CREATED, now, next = first)))
    }

    /**
     * First reminder rules (documented in docs/REMINDERS.md):
     *  - timed deadline / timed recurrence: [ReminderSettings.leadBeforeTimedDeadline] before it;
     *  - due today without a time: one interval from now;
     *  - dated in the future: the morning of the day before (or the day itself if that is tomorrow);
     *  - undated: one interval from now.
     * Always shifted out of quiet hours, and never in the past.
     */
    fun firstReminderFor(task: Task, occ: Occurrence, now: Instant, zone: ZoneId): Instant {
        val interval = task.reminder.interval
        val today = now.atZone(zone).toLocalDate()
        val soon = align(task, now.plus(interval), zone)
        val rule = task.recurrence?.value
        val (date: LocalDate?, time: LocalTime?, z: ZoneId) = when {
            rule != null && occ.occurrenceDate != null -> Triple(occ.occurrenceDate, rule.time, zone)
            task.deadline != null -> task.deadline.value.let { Triple(it.date, it.time, deadlineZone(it, zone)) }
            else -> Triple(null, null, zone)
        }
        if (date == null) return soon
        if (time != null) {
            val at = ZonedDateTime.of(date, time, z).toInstant()
            val lead = at.minus(settings.leadBeforeTimedDeadline)
            return when {
                lead.isAfter(now) -> align(task, lead, zone)
                // Deadline is imminent: remind before it if possible, otherwise soon.
                at.isAfter(now.plusSeconds(60)) -> minOf(soon, at.minusSeconds(60)).coerceAtLeast(now.plusSeconds(60))
                else -> soon
            }
        }
        if (!date.isAfter(today)) return soon
        val firstDay = maxOf(today.plusDays(1), date.minusDays(1))
        return align(task, waking.startOn(firstDay, z), zone)
    }

    // ---------------------------------------------------------------- reminder delivery

    /** Due for a reminder now (with a small batching window so near-simultaneous reminders share one alert). */
    fun isDue(occ: Occurrence, now: Instant): Boolean =
        !occ.status.isTerminal && occ.status != OccurrenceStatus.AI_WORKING &&
            occ.nextReminderAt != null && !occ.nextReminderAt.isAfter(now.plus(settings.batchWindow))

    /**
     * Called when a reminder is actually shown. A late (Doze-delayed) alarm produces exactly one reminder,
     * not one per missed interval; the next one is scheduled one interval after *now*.
     */
    fun onReminderShown(task: Task, occ: Occurrence, now: Instant, zone: ZoneId): Transition {
        requireActive(occ)
        val interval = if (occ.status == OccurrenceStatus.IN_PROGRESS) settings.inProgressCheckIn else task.reminder.interval
        val next = align(task, now.plus(interval), zone)
        val updated = occ.copy(
            lastRemindedAt = now,
            firstReminderAt = occ.firstReminderAt ?: now,
            reminderCount = occ.reminderCount + 1,
            nextReminderAt = next,
            nextReminderIsOverride = false,
        ).bump()
        return Transition(updated, listOf(event(occ, EventType.REMINDED, now, next = next)))
    }

    // ---------------------------------------------------------------- user actions

    /** Swipe left / "Later": remind again after the normal interval. Deadline is untouched. */
    fun snooze(task: Task, occ: Occurrence, now: Instant, zone: ZoneId): Transition {
        requireActive(occ)
        val next = align(task, now.plus(task.reminder.interval), zone)
        val updated = occ.copy(
            status = if (occ.status == OccurrenceStatus.IN_PROGRESS) OccurrenceStatus.OPEN else occ.status,
            nextReminderAt = next, nextReminderIsOverride = false,
            snoozeCount = occ.snoozeCount + 1,
            firstReminderAt = occ.firstReminderAt ?: now,
            lastDeferredAt = now,
        ).bump()
        return Transition(updated, listOf(event(occ, EventType.SNOOZED, now, "Later: ${human(task.reminder.interval)}", next)))
    }

    fun skipAheadTarget(task: Task, now: Instant, zone: ZoneId, target: SkipTarget? = null): Instant {
        val t = target ?: settings.skipAhead.targetFor(task.reminder.interval)
        val today = now.atZone(zone).toLocalDate()
        return when (t) {
            SkipTarget.TomorrowMorning -> waking.startOn(today.plusDays(1), zone)
            is SkipTarget.Hours -> align(task, now.plus(Duration.ofHours(t.hours)), zone)
            is SkipTarget.Days -> waking.startOn(today.plusDays(t.days), zone)
        }
    }

    /** "Skip ahead": a deliberate larger postponement. Tracked separately from snoozes. */
    fun skipAhead(task: Task, occ: Occurrence, now: Instant, zone: ZoneId, target: SkipTarget? = null): Transition {
        requireActive(occ)
        // The usual target must never bring the reminder closer: if it is earlier than the one already
        // planned, go to the morning after the planned one – unless that passes a deadline the planned
        // reminder was still ahead of; then the planned one stays. A target the person picked is used as picked.
        val planned = occ.nextReminderAt
        val due = dueInstant(task, occ, zone)
        val next = skipAheadTarget(task, now, zone, target).let { t ->
            if (target != null || planned == null || !t.isBefore(planned)) return@let t
            val after = waking.startOn(planned.atZone(zone).toLocalDate().plusDays(1), zone)
            if (due != null && !planned.isAfter(due) && after.isAfter(due)) planned else after
        }
        val note = if (due != null && next.isAfter(due)) " (after the due time – deadline unchanged)" else ""
        val updated = occ.copy(
            status = if (occ.status == OccurrenceStatus.IN_PROGRESS) OccurrenceStatus.OPEN else occ.status,
            nextReminderAt = next, nextReminderIsOverride = false,
            skipAheadCount = occ.skipAheadCount + 1,
            firstReminderAt = occ.firstReminderAt ?: now,
            lastDeferredAt = now,
        ).bump()
        return Transition(updated, listOf(event(occ, EventType.SKIPPED_AHEAD, now, "Skip ahead$note", next)))
    }

    /**
     * Holds a due reminder until [until] (e.g. the end of a calendar event). Not the user's deferral:
     * Later/Skip counts and the deadline are untouched.
     */
    fun holdUntil(occ: Occurrence, until: Instant, now: Instant, reason: String): Transition {
        requireActive(occ)
        val updated = occ.copy(nextReminderAt = until).bump()
        return Transition(updated, listOf(event(occ, EventType.DEFERRED_BY_QUIET_HOURS, now, reason, until)))
    }

    /** End-of-day carry-over: the next reminder moves to tomorrow's first waking minute; the deadline stays. */
    fun carryToTomorrow(occ: Occurrence, now: Instant, zone: ZoneId): Transition {
        requireActive(occ)
        val at = waking.startOn(now.atZone(zone).toLocalDate().plusDays(1), zone)
        val updated = occ.copy(nextReminderAt = at, nextReminderIsOverride = false).bump()
        return Transition(updated, listOf(event(occ, EventType.DEFERRED_BY_QUIET_HOURS, now, "Carried to tomorrow morning", at)))
    }

    /** User picked an exact time for the next reminder. One-shot: the normal cadence resumes afterwards. */
    fun overrideNextReminder(occ: Occurrence, at: Instant, now: Instant): Transition {
        requireActive(occ)
        val updated = occ.copy(nextReminderAt = at, nextReminderIsOverride = true, lastDeferredAt = now).bump()
        return Transition(updated, listOf(event(occ, EventType.OVERRIDE_SET, now, null, at)))
    }

    /** Swipe right / "I'll do it now". Reminders pause until a gentle check-in. */
    fun start(task: Task, occ: Occurrence, now: Instant, zone: ZoneId): Transition {
        requireActive(occ)
        if (occ.status == OccurrenceStatus.AI_WORKING) throw IllegalTransition("AI is working on this task")
        val next = align(task, now.plus(settings.inProgressCheckIn), zone)
        val updated = occ.copy(
            status = OccurrenceStatus.IN_PROGRESS, assignee = Assignee.USER, startedAt = now,
            nextReminderAt = next, nextReminderIsOverride = false,
        ).bump()
        return Transition(updated, listOf(event(occ, EventType.STARTED, now, next = next)))
    }

    /** Done (directly, or from in-progress). For recurring tasks this creates only the *next* occurrence. */
    fun complete(task: Task, occ: Occurrence, now: Instant, zone: ZoneId, detail: String? = null): Transition {
        requireActive(occ)
        val updated = occ.copy(
            status = OccurrenceStatus.DONE, completedAt = now, nextReminderAt = null,
            nextReminderIsOverride = false, activeJobId = null,
        ).bump()
        val events = mutableListOf(event(occ, EventType.COMPLETED, now, detail))
        val next = nextOccurrenceAfter(task, occ, now, zone)
        if (next != null) events += event(next, EventType.CREATED, now, "Next occurrence", next.nextReminderAt)
        return Transition(updated, events, next)
    }

    fun cancel(occ: Occurrence, now: Instant): Transition {
        requireActive(occ)
        val updated = occ.copy(status = OccurrenceStatus.CANCELLED, nextReminderAt = null).bump()
        return Transition(updated, listOf(event(occ, EventType.CANCELLED, now)))
    }

    /** Undo restores the exact previous snapshot (with a newer version so stale writers lose). */
    fun undo(previous: Occurrence, current: Occurrence, now: Instant, what: String): Transition {
        val restored = previous.copy(version = current.version + 1)
        return Transition(restored, listOf(event(current, EventType.UNDONE, now, "Undo: $what", restored.nextReminderAt)))
    }

    /** Change the reminder frequency. Re-times the next reminder unless the user set an explicit override. */
    fun changeInterval(task: Task, occ: Occurrence, newPolicy: ReminderPolicy, now: Instant, zone: ZoneId): Pair<Task, Transition> {
        val newTask = task.copy(reminder = newPolicy)
        val next = if (occ.nextReminderIsOverride || occ.status.isTerminal) occ.nextReminderAt
        else align(newTask, now.plus(newPolicy.interval), zone)
        val updated = occ.copy(nextReminderAt = next).bump()
        return newTask to Transition(updated, listOf(event(occ, EventType.REMINDER_INTERVAL_CHANGED, now, human(newPolicy.interval), next)))
    }

    // ---------------------------------------------------------------- AI delegation

    fun delegateToAi(occ: Occurrence, jobId: String, now: Instant): Transition {
        requireActive(occ)
        val updated = occ.copy(
            status = OccurrenceStatus.AI_WORKING, assignee = Assignee.AI, activeJobId = jobId,
            nextReminderAt = null, nextReminderIsOverride = false,
        ).bump()
        return Transition(updated, listOf(event(occ, EventType.DELEGATED_TO_AI, now, jobId)))
    }

    /** The agent needs the user: hand the task back with an immediate reminder. */
    fun aiNeedsInput(occ: Occurrence, now: Instant, question: String): Transition {
        val updated = occ.copy(status = OccurrenceStatus.OPEN, nextReminderAt = now).bump()
        return Transition(updated, listOf(event(occ, EventType.AI_NEEDS_INPUT, now, question, now)))
    }

    /** Agent failed or was cancelled: the task returns to the user and ordinary reminders resume. */
    fun aiStopped(task: Task, occ: Occurrence, now: Instant, zone: ZoneId, failed: Boolean, reason: String): Transition {
        val next = align(task, now.plus(Duration.ofMinutes(1)), zone)
        val updated = occ.copy(
            status = OccurrenceStatus.OPEN, assignee = Assignee.USER, activeJobId = null, nextReminderAt = next,
        ).bump()
        return Transition(updated, listOf(event(occ, if (failed) EventType.AI_FAILED else EventType.AI_CANCELLED, now, reason, next)))
    }

    // ---------------------------------------------------------------- recurrence

    /** Next occurrence after [occ] is resolved, never in the past and never duplicating an existing date. */
    fun nextOccurrenceAfter(task: Task, occ: Occurrence, now: Instant, zone: ZoneId): Occurrence? {
        val rule = task.recurrence?.value ?: return null
        val today = now.atZone(zone).toLocalDate()
        val after = occ.occurrenceDate ?: today.minusDays(1)
        val from = maxOf(after.plusDays(1), today)
        val date = RecurrenceCalculator.firstOnOrAfter(rule, from)
        val base = Occurrence(id = ids(), taskId = task.id, sequence = occ.sequence + 1, occurrenceDate = date)
        return base.copy(nextReminderAt = firstReminderFor(task, base, now, zone))
    }

    /**
     * Missed-occurrence handling (idempotent; run on every alarm, app start and boot).
     * ROLL_FORWARD: once a later occurrence date has arrived, the open one is closed as MISSED and a single
     * new occurrence is created for the most recent date – skipped dates are counted in one MISSED event.
     * KEEP_UNTIL_DONE: nothing happens; the open occurrence keeps reminding.
     */
    fun rollForwardIfMissed(task: Task, open: Occurrence, now: Instant, zone: ZoneId): Transition? {
        val rule = task.recurrence?.value ?: return null
        if (rule.missedPolicy == MissedPolicy.KEEP_UNTIL_DONE) return null
        if (open.status.isTerminal || open.status == OccurrenceStatus.AI_WORKING || open.status == OccurrenceStatus.IN_PROGRESS) return null
        val date = open.occurrenceDate ?: return null
        val today = now.atZone(zone).toLocalDate()
        var latest: LocalDate? = null
        var skipped = 0
        var d = RecurrenceCalculator.nextAfter(rule, date)
        while (!d.isAfter(today)) {
            if (latest != null) skipped++
            latest = d
            d = RecurrenceCalculator.nextAfter(rule, d)
        }
        if (latest == null) return null
        val missed = open.copy(status = OccurrenceStatus.MISSED, nextReminderAt = null).bump()
        val base = Occurrence(id = ids(), taskId = task.id, sequence = open.sequence + 1 + skipped, occurrenceDate = latest)
        val created = base.copy(nextReminderAt = firstReminderFor(task, base, now, zone))
        val detail = if (skipped == 0) "Missed $date" else "Missed $date and $skipped later occurrence(s)"
        return Transition(
            missed,
            listOf(event(open, EventType.MISSED, now, detail), event(created, EventType.CREATED, now, "Next occurrence", created.nextReminderAt)),
            created,
        )
    }

    /** After a time-zone change: keep absolute instants but push any reminder that now lands in quiet hours. */
    fun realignForZone(task: Task, occ: Occurrence, zone: ZoneId): Occurrence {
        val next = occ.nextReminderAt ?: return occ
        if (occ.nextReminderIsOverride || !task.reminder.respectQuietHours) return occ
        val aligned = waking.nextAwake(next, zone)
        return if (aligned == next) occ else occ.copy(nextReminderAt = aligned).bump()
    }

    companion object {
        fun human(d: Duration): String = when {
            d.toDays() >= 1 && d.toHours() % 24 == 0L -> if (d.toDays() == 1L) "1 day" else "${d.toDays()} days"
            d.toHours() >= 1 && d.toMinutes() % 60 == 0L -> if (d.toHours() == 1L) "1 hour" else "${d.toHours()} hours"
            else -> "${d.toMinutes()} min"
        }
    }
}

private fun Instant.coerceAtLeast(other: Instant) = if (isBefore(other)) other else this
