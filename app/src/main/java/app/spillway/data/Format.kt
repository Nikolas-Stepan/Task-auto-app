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
    /** The interface is English only, so dates are written in English too instead of mixing languages. */
    val locale: Locale = Locale.ENGLISH
    /** English wording, but the phone's own 12- or 24-hour habit. */
    val time: DateTimeFormatter = run {
        val p = java.time.format.DateTimeFormatterBuilder.getLocalizedDateTimePattern(null, FormatStyle.SHORT, java.time.chrono.IsoChronology.INSTANCE, Locale.getDefault())
        DateTimeFormatter.ofPattern(if ('a' in p) "h:mm a" else "HH:mm", locale)
    }
    private val date = DateTimeFormatter.ofPattern("EEE d MMM", locale)

    fun whenShort(at: Instant, now: Instant, zone: ZoneId): String {
        val d = at.atZone(zone)
        val today = now.atZone(zone).toLocalDate()
        val t = d.toLocalTime().format(time)
        return when (d.toLocalDate()) {
            today -> "today $t"
            today.plusDays(1) -> "tomorrow $t"
            else -> if (d.toLocalDate().isBefore(today.plusDays(7))) "${d.dayOfWeek.getDisplayName(TextStyle.FULL, locale)} $t"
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
            Frequency.WEEKLY -> "every ${every}week" + if (r.byDays.isNotEmpty()) " on " + r.byDays.joinToString { java.time.DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale) } else ""
            Frequency.MONTHLY -> "every ${every}month"
            Frequency.YEARLY -> "every ${every}year"
        }
    }
}

/** The title as lists show it: a shopping slip carries its progress, e.g. "Shopping (2/5)". */
val app.spillway.core.model.Task.shownTitle: String
    get() = if (checklist.isEmpty()) title else "$title (${checklist.count { it.done }}/${checklist.size})"
