package app.spillway.core.time

import kotlinx.serialization.Serializable
import app.spillway.core.model.LocalTimeSerializer
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The window in which reminders may fire. Everything outside it is quiet hours.
 * Supports windows that cross midnight (e.g. 10:00–01:00).
 */
@Serializable
data class WakingHours(
    @Serializable(with = LocalTimeSerializer::class) val start: LocalTime = LocalTime.of(8, 0),
    @Serializable(with = LocalTimeSerializer::class) val end: LocalTime = LocalTime.of(22, 0),
) {
    init {
        require(start != end) { "Waking hours must not be empty" }
    }

    private val crossesMidnight get() = end < start

    fun contains(t: LocalTime): Boolean =
        if (!crossesMidnight) t >= start && t < end else t >= start || t < end

    fun isAwake(instant: Instant, zone: ZoneId): Boolean = contains(instant.atZone(zone).toLocalTime())

    /**
     * Returns [instant] if it falls inside waking hours, otherwise the next waking-window start.
     * DST-safe: the start is resolved with ZonedDateTime (a non-existent local time moves forward).
     */
    fun nextAwake(instant: Instant, zone: ZoneId): Instant {
        val z = instant.atZone(zone)
        if (contains(z.toLocalTime())) return instant
        val today = z.toLocalDate()
        val startToday = ZonedDateTime.of(today, start, zone).toInstant()
        return if (startToday.isAfter(instant)) startToday
        else ZonedDateTime.of(today.plusDays(1), start, zone).toInstant()
    }

    /** Start of the waking window on [date] in [zone]. */
    fun startOn(date: LocalDate, zone: ZoneId): Instant = ZonedDateTime.of(date, start, zone).toInstant()
}
