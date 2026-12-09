package app.spillway.core.reminder

import app.spillway.core.model.Frequency
import app.spillway.core.model.RecurrenceRule
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** Computes the local dates on which a recurring task occurs. Pure calendar math; no time zones involved. */
object RecurrenceCalculator {

    /** The first occurrence date that is on or after [from]. */
    fun firstOnOrAfter(rule: RecurrenceRule, from: LocalDate): LocalDate {
        var candidate = if (from.isBefore(rule.startDate)) rule.startDate else from
        // Bounded search: at most a few years of candidates for any sane rule.
        repeat(2000) {
            if (matches(rule, candidate)) return candidate
            candidate = candidate.plusDays(1)
        }
        error("No occurrence found for $rule within search window")
    }

    /** The first occurrence date strictly after [date]. */
    fun nextAfter(rule: RecurrenceRule, date: LocalDate): LocalDate = firstOnOrAfter(rule, date.plusDays(1))

    fun matches(rule: RecurrenceRule, date: LocalDate): Boolean {
        if (date.isBefore(rule.startDate)) return false
        val interval = rule.interval.coerceAtLeast(1)
        return when (rule.frequency) {
            Frequency.DAILY -> ChronoUnit.DAYS.between(rule.startDate, date) % interval == 0L
            Frequency.WEEKLY -> {
                val days = rule.byDays.ifEmpty { listOf(rule.startDate.dayOfWeek.value) }
                if (date.dayOfWeek.value !in days) return false
                val weekStart = rule.startDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val thisWeek = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                ChronoUnit.WEEKS.between(weekStart, thisWeek) % interval == 0L
            }
            Frequency.MONTHLY -> {
                val months = ChronoUnit.MONTHS.between(rule.startDate.withDayOfMonth(1), date.withDayOfMonth(1))
                if (months % interval != 0L) return false
                // Clamp the 31st to the last day of shorter months.
                val wanted = minOf(rule.startDate.dayOfMonth, date.lengthOfMonth())
                date.dayOfMonth == wanted
            }
            Frequency.YEARLY -> {
                val years = date.year - rule.startDate.year
                if (years % interval != 0) return false
                val wantedDay = minOf(rule.startDate.dayOfMonth, date.lengthOfMonth())
                date.month == rule.startDate.month && date.dayOfMonth == wantedDay
            }
        }
    }

    fun describe(rule: RecurrenceRule): String {
        val every = if (rule.interval <= 1) "Every" else "Every ${rule.interval}"
        val base = when (rule.frequency) {
            Frequency.DAILY -> if (rule.interval <= 1) "Every day" else "$every days"
            Frequency.WEEKLY -> {
                val days = rule.byDays.ifEmpty { listOf(rule.startDate.dayOfWeek.value) }
                    .sorted().joinToString(", ") { DayOfWeek.of(it).name.lowercase().replaceFirstChar(Char::uppercase) }
                if (rule.interval <= 1) "Every $days" else "$every weeks on $days"
            }
            Frequency.MONTHLY -> if (rule.interval <= 1) "Monthly on day ${rule.startDate.dayOfMonth}" else "$every months"
            Frequency.YEARLY -> "Yearly"
        }
        return if (rule.time != null) "$base at ${rule.time}" else base
    }
}
