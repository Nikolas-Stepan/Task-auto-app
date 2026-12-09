package app.spillway.core.reminder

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
)

/** Prevents notification floods: caps individual notifications and rate-limits audible alerts. */
object NotificationPlanner {
    fun plan(items: List<DueItem>, now: Instant, lastAudibleAt: Instant?, settings: ReminderSettings): NotificationPlan {
        val sorted = items.sortedWith(
            compareByDescending<DueItem> { it.task.urgency.value == Urgency.HIGH }
                .thenBy { it.dueAt ?: Instant.MAX }
                .thenBy { it.occurrence.nextReminderAt ?: Instant.MAX },
        )
        val n = settings.maxIndividualNotifications.coerceAtLeast(1)
        val audible = items.isNotEmpty() && (lastAudibleAt == null || !lastAudibleAt.plus(settings.minAudibleGap).isAfter(now))
        return NotificationPlan(sorted.take(n), sorted.drop(n), audible)
    }
}
