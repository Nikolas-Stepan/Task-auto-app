package app.spillway.core.reminder

import app.spillway.core.model.Assignee
import app.spillway.core.model.Occurrence
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.Task
import java.time.Instant
import java.time.ZoneId

enum class TaskView { TODAY, UPCOMING, RECURRING, IN_PROGRESS, AI_JOBS, COMPLETED }

/** Assigns occurrences to the app's list views. One occurrence can appear in at most one primary view. */
class TaskViews(private val engine: ReminderEngine) {
    fun viewOf(task: Task, occ: Occurrence, now: Instant, zone: ZoneId): TaskView? {
        return when (occ.status) {
            OccurrenceStatus.DONE -> TaskView.COMPLETED
            OccurrenceStatus.MISSED, OccurrenceStatus.CANCELLED -> null
            OccurrenceStatus.IN_PROGRESS -> TaskView.IN_PROGRESS
            OccurrenceStatus.AI_WORKING -> TaskView.AI_JOBS
            OccurrenceStatus.OPEN -> {
                if (occ.assignee == Assignee.AI) return TaskView.AI_JOBS
                val endOfToday = now.atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant()
                val due = engine.dueInstant(task, occ, zone)
                val reminder = occ.nextReminderAt
                val today = (due != null && !due.isAfter(endOfToday)) || (reminder != null && reminder.isBefore(endOfToday)) ||
                    (due == null && reminder == null)
                when {
                    today -> TaskView.TODAY
                    task.recurrence != null -> TaskView.RECURRING
                    else -> TaskView.UPCOMING
                }
            }
        }
    }

    /** The queue of due cards, most pressing first. */
    fun dueQueue(items: List<Pair<Task, Occurrence>>, now: Instant): List<Pair<Task, Occurrence>> =
        items.filter { (_, o) -> engine.isDue(o, now) }.sortedBy { it.second.nextReminderAt }
}
