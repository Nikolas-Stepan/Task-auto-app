package app.spillway.core.reminder

import app.spillway.core.model.AlertStyle
import app.spillway.core.model.Occurrence
import app.spillway.core.model.Task
import app.spillway.core.model.Urgency
import java.time.Instant

data class DueItem(val task: Task, val occurrence: Occurrence, val dueAt: Instant?)

/** What to post for one batch of due reminders. */
data class NotificationPlan(
    /** Shown as individual notifications with actions (Doing now / Later / Skip ahead / Done). */
    val individual: List<DueItem>,
    /** Folded into the group summary ("+N more – open the queue"). */
    val summarised: List<DueItem>,
    /** Whether this batch may make a sound/vibration. */
    val audible: Boolean,
    /** Ring like an alarm and take over the screen until answered. Never capped or silenced. */
    val alarms: List<DueItem> = emptyList(),
    /** Occurrence ids in [individual] that drop down as a banner with sound, whatever [audible] says. */
    val popups: Set<String> = emptySet(),
    /** Occurrence ids pushed back so often that this notice asks whether to split, drop or hand them off (once). */
    val stuck: Set<String> = emptySet(),
) {
    val isEmpty get() = individual.isEmpty() && summarised.isEmpty() && alarms.isEmpty()
    /** Something in this batch made a sound. */
    val alerted get() = audible || alarms.isNotEmpty() || popups.isNotEmpty()
}

/** Prevents notification floods: caps individual notifications and rate-limits audible alerts. */
object NotificationPlanner {
    fun plan(items: List<DueItem>, now: Instant, lastAudibleAt: Instant?, settings: ReminderSettings): NotificationPlan {
        val styles = items.associate { it.occurrence.id to settings.alertFor(it.task, it.dueAt, now) }
        val alarms = items.filter { styles[it.occurrence.id] == AlertStyle.ALARM }
        val rest = items - alarms.toSet()
        val sorted = rest.sortedWith(
            compareByDescending<DueItem> { styles[it.occurrence.id] == AlertStyle.POPUP }
                .thenByDescending { it.task.urgency.value == Urgency.HIGH }
                .thenBy { it.dueAt ?: Instant.MAX }
                .thenBy { it.occurrence.nextReminderAt ?: Instant.MAX },
        )
        val n = settings.maxIndividualNotifications.coerceAtLeast(1)
        val audible = rest.isNotEmpty() && (lastAudibleAt == null || !lastAudibleAt.plus(settings.minAudibleGap).isAfter(now))
        val individual = sorted.take(n)
        val popups = individual.filter { styles[it.occurrence.id] == AlertStyle.POPUP }.map { it.occurrence.id }.toSet()
        val stuck = (individual + alarms).filter {
            it.occurrence.stuckPromptedAt == null && it.occurrence.snoozeCount + it.occurrence.skipAheadCount >= settings.stuckAfter
        }.map { it.occurrence.id }.toSet()
        return NotificationPlan(individual, sorted.drop(n), audible, alarms, popups, stuck)
    }
}
