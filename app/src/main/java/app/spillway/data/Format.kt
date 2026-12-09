package app.spillway.data

import app.spillway.core.model.Deadline
import app.spillway.core.model.Frequency
import app.spillway.core.model.RecurrenceRule
import app.spillway.core.reminder.ReminderEngine
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** Calm, plain wording. No "overdue!!!", no red counters – just when things are. */
object Format {
    private val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    private val date = DateTimeFormatter.ofPattern("EEE d MMM")

    fun whenShort(at: Instant, now: Instant, zone: ZoneId): String {
        val d = at.atZone(zone)
        val today = now.atZone(zone).toLocalDate()
        val t = d.toLocalTime().format(time)
        return when (d.toLocalDate()) {
            today -> "today $t"
            today.plusDays(1) -> "tomorrow $t"
            else -> if (d.toLocalDate().isBefore(today.plusDays(7))) "${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())} $t"
            else "${d.toLocalDate().format(date)} $t"
        }
    }

    fun deadline(d: Deadline, today: LocalDate): String {
        val day = when (d.date) {
            today -> "today"
            today.plusDays(1) -> "tomorrow"
            else -> d.date.format(date)
        }
        val range = d.endDate?.let { " – ${if (it == today.plusDays(1)) "tomorrow" else it.format(date)}" } ?: ""
        val at = d.time?.let { " at ${it.format(time)}" } ?: d.notBefore?.let { " (from ${it.format(time)})" } ?: ""
        return "$day$range$at"
    }

    fun since(from: Instant, now: Instant): String {
        val d = Duration.between(from, now)
        return when {
            d.toMinutes() < 1 -> "just now"
            d.toHours() < 1 -> "${d.toMinutes()} min"
            d.toDays() < 1 -> "${d.toHours()} h"
            else -> "${d.toDays()} d"
        }
    }

    fun interval(d: Duration) = "every " + ReminderEngine.human(d)

    fun recurrence(r: RecurrenceRule): String {
        r.phrase?.let { return it }
        val every = if (r.interval == 1) "" else "${r.interval} "
        return when (r.frequency) {
            Frequency.DAILY -> if (r.interval == 1) "every day" else "every ${every}days"
            Frequency.WEEKLY -> "every ${every}week" + if (r.byDays.isNotEmpty()) " on " + r.byDays.joinToString { java.time.DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, Locale.getDefault()) } else ""
            Frequency.MONTHLY -> "every ${every}month"
            Frequency.YEARLY -> "every ${every}year"
        }
    }
}

/** The title as lists show it: a shopping slip carries its progress, e.g. "Shopping (2/5)". */
val app.spillway.core.model.Task.shownTitle: String
    get() = if (checklist.isEmpty()) title else "$title (${checklist.count { it.done }}/${checklist.size})"
