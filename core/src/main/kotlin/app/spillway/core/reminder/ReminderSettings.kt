package app.spillway.core.reminder

import app.spillway.core.model.AlertStyle
import app.spillway.core.model.DurationSerializer
import app.spillway.core.model.Task
import app.spillway.core.model.Urgency
import app.spillway.core.model.ReminderPreset
import app.spillway.core.time.WakingHours
import kotlinx.serialization.Serializable
import java.time.Duration
import java.time.Instant

/** Where a "Skip ahead" lands. User-customisable per interval bracket. */
@Serializable
sealed interface SkipTarget {
    /** Start of tomorrow's waking window. */
    @Serializable
    data object TomorrowMorning : SkipTarget

    @Serializable
    data class Hours(val hours: Long) : SkipTarget

    /** N days later, at the start of the waking window. */
    @Serializable
    data class Days(val days: Long) : SkipTarget
}

@Serializable
data class SkipAheadPresets(
    /** Reminder intervals shorter than a day (30 min, hourly, 3 h). Default: tomorrow morning. */
    val subDaily: SkipTarget = SkipTarget.TomorrowMorning,
    /** Daily-ish intervals (1 day up to < 1 week). Default: three days later. */
    val daily: SkipTarget = SkipTarget.Days(3),
    /** Weekly or longer intervals. Default: one week later. */
    val weeklyOrLonger: SkipTarget = SkipTarget.Days(7),
) {
    fun targetFor(interval: Duration): SkipTarget = when {
        interval < Duration.ofDays(1) -> subDaily
        interval < Duration.ofDays(7) -> daily
        else -> weeklyOrLonger
    }
}

@Serializable
data class ReminderSettings(
    val wakingHours: WakingHours = WakingHours(),
    val skipAhead: SkipAheadPresets = SkipAheadPresets(),
    /** After "I'll do it now", check back after this long. */
    @Serializable(with = DurationSerializer::class) val inProgressCheckIn: Duration = Duration.ofMinutes(60),
    /** Remind this long before a deadline that has a specific time. */
    @Serializable(with = DurationSerializer::class) val leadBeforeTimedDeadline: Duration = Duration.ofMinutes(15),
    val dueTodayPreset: ReminderPreset = ReminderPreset.EVERY_30_MIN,
    val datedPreset: ReminderPreset = ReminderPreset.HOURLY,
    val undatedPreset: ReminderPreset = ReminderPreset.DAILY,
    /** Never make an audible alert more often than this; later ones are delivered silently into the group. */
    @Serializable(with = DurationSerializer::class) val minAudibleGap: Duration = Duration.ofMinutes(10),
    /** Reminders due within this window are delivered together in one batch (fewer wake-ups). */
    @Serializable(with = DurationSerializer::class) val batchWindow: Duration = Duration.ofMinutes(2),
    /** At most this many individual notifications; the rest are summarised. */
    val maxIndividualNotifications: Int = 3,
    /** How ordinary reminders interrupt. */
    val alertStyle: AlertStyle = AlertStyle.STANDARD,
    /** How reminders for high-urgency tasks interrupt. */
    val urgentAlertStyle: AlertStyle = AlertStyle.POPUP,
    /** An alarm rings for at most this long, then stays as a silent notice. */
    @Serializable(with = DurationSerializer::class) val alarmRingFor: Duration = Duration.ofMinutes(2),
    /** Tasks with a set time get louder as it approaches: pop-up in the last 3 hours, alarm in the last hour. */
    val escalateNearDeadline: Boolean = true,
    /** After this many Later / Skip ahead presses a slip counts as stuck (one prompt, weekly review). */
    val stuckAfter: Int = 5,
) {
    /**
     * The task's own choice wins; otherwise the default for its urgency (never weaker than the ordinary
     * style), raised as a timed deadline approaches.
     */
    fun alertFor(task: Task, dueAt: Instant? = null, now: Instant? = null): AlertStyle {
        task.reminder.alert?.let { return it }
        val base = if (task.urgency.value == Urgency.HIGH) maxOf(alertStyle, urgentAlertStyle) else alertStyle
        val timed = task.deadline?.value?.time != null || task.recurrence?.value?.time != null
        if (!escalateNearDeadline || !timed || dueAt == null || now == null) return base
        val left = Duration.between(now, dueAt)
        val raised = when {
            left.isNegative -> AlertStyle.POPUP          // overdue: hard to miss, but no endless ringing
            left <= Duration.ofHours(1) -> AlertStyle.ALARM
            left <= Duration.ofHours(3) -> AlertStyle.POPUP
            else -> AlertStyle.STANDARD
        }
        return maxOf(base, raised)
    }
}
