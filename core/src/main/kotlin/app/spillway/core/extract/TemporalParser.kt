package app.spillway.core.extract

import app.spillway.core.model.Clarification
import app.spillway.core.model.Deadline
import app.spillway.core.model.Frequency
import app.spillway.core.model.RecurrenceRule
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** A span of the input that was understood, so it can be shown as evidence and removed from the title. */
data class Span(val start: Int, val end: Int, val text: String)

data class TemporalResult(
    val deadline: Deadline? = null,
    val deadlineEvidence: Span? = null,
    val recurrence: RecurrenceRule? = null,
    val recurrenceEvidence: Span? = null,
    val clarifications: List<Clarification> = emptyList(),
    val notes: List<String> = emptyList(),
) {
    val spans: List<Span> get() = listOfNotNull(deadlineEvidence, recurrenceEvidence)
}

/**
 * Deterministic English date/time/recurrence parser. Only interprets words that are actually present;
 * it never invents a deadline. Ambiguous phrases produce a [Clarification] instead of a guess.
 */
class TemporalParser(private val now: Instant, private val zone: ZoneId) {
    private val today: LocalDate = now.atZone(zone).toLocalDate()

    private val dayNames = mapOf(
        "monday" to DayOfWeek.MONDAY, "tuesday" to DayOfWeek.TUESDAY, "wednesday" to DayOfWeek.WEDNESDAY, "thursday" to DayOfWeek.THURSDAY, "friday" to DayOfWeek.FRIDAY, "saturday" to DayOfWeek.SATURDAY, "sunday" to DayOfWeek.SUNDAY, )
    private val months = mapOf(
        "january" to Month.JANUARY, "jan" to Month.JANUARY, "february" to Month.FEBRUARY, "feb" to Month.FEBRUARY,
        "march" to Month.MARCH, "mar" to Month.MARCH, "april" to Month.APRIL, "apr" to Month.APRIL, "may" to Month.MAY,
        "june" to Month.JUNE, "jun" to Month.JUNE, "july" to Month.JULY, "jul" to Month.JULY,
        "august" to Month.AUGUST, "aug" to Month.AUGUST, "september" to Month.SEPTEMBER, "sep" to Month.SEPTEMBER,
        "sept" to Month.SEPTEMBER, "october" to Month.OCTOBER, "oct" to Month.OCTOBER, "november" to Month.NOVEMBER,
        "nov" to Month.NOVEMBER, "december" to Month.DECEMBER, "dec" to Month.DECEMBER,
    )
    private val numberWords = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "twelve" to 12, "fifteen" to 15, "twenty" to 20,
        "thirty" to 30, "other" to 2, "couple of" to 2, "few" to 3,
    )

    private val dayRe = dayNames.keys.sortedByDescending { it.length }.joinToString("|")
    private val monthRe = months.keys.sortedByDescending { it.length }.joinToString("|")
    private val numRe = "\\d+|" + numberWords.keys.sortedByDescending { it.length }.joinToString("|")

    private fun Regex.find(text: String, lower: String): Pair<MatchResult, Span>? {
        val m = find(lower) ?: return null
        return m to Span(m.range.first, m.range.last + 1, text.substring(m.range.first, m.range.last + 1))
    }

    private fun num(s: String): Int? = s.trim().toIntOrNull() ?: numberWords[s.trim()]

    fun parse(text: String): TemporalResult {
        // Keep indices aligned with the original text: lower-case char by char.
        val lower = String(CharArray(text.length) { text[it].lowercaseChar() })
        var result = TemporalResult()
        val clar = mutableListOf<Clarification>()
        val notes = mutableListOf<String>()

        // ------------------------------------------------ recurrence
        val recurrencePatterns: List<Pair<Regex, (MatchResult) -> RecurrenceRule?>> = listOf(
            Regex("\\b(?:every|each) (?:week ?day|weekday)s?\\b|\\b(?:on )?weekdays\\b") to { _ ->
                RecurrenceRule(Frequency.WEEKLY, 1, listOf(1, 2, 3, 4, 5), startDate = today)
            },
            Regex("\\b(?:every|each) ((?:$dayRe)(?:(?:,? and |, | & |,)(?:$dayRe))*)\\b") to { m ->
                val days = Regex(dayRe).findAll(m.groupValues[1]).map { dayNames.getValue(it.value).value }.distinct().toList()
                RecurrenceRule(Frequency.WEEKLY, 1, days, startDate = today)
            },
            Regex("\\bon ((?:$dayRe)s)\\b") to { m ->
                RecurrenceRule(Frequency.WEEKLY, 1, listOf(dayNames.getValue(m.groupValues[1].dropLast(1)).value), startDate = today)
            },
            Regex("\\bevery ($numRe) (day|week|month|year)s?\\b") to { m ->
                val n = num(m.groupValues[1]) ?: 1
                RecurrenceRule(freqOf(m.groupValues[2]), n, startDate = today)
            },
            Regex("\\b(?:every|each) (morning|evening|night|day)\\b|\\bdaily\\b|\\bnightly\\b") to { m ->
                val pod = m.groupValues.getOrNull(1).orEmpty()
                RecurrenceRule(Frequency.DAILY, 1, time = null, startDate = today)
                    .also { if (pod == "morning") notes += "Every morning" else if (pod == "evening" || pod == "night") notes += "Every evening" }
            },
            Regex("\\b(?:every|each) (week|month|year)\\b|\\b(weekly|monthly|yearly|annually)\\b") to { m ->
                val w = m.groupValues[1].ifEmpty { m.groupValues[2] }
                RecurrenceRule(freqOf(w), 1, startDate = today)
            },
        )
        for ((re, build) in recurrencePatterns) {
            val (m, span) = re.find(text, lower) ?: continue
            val rule = build(m) ?: continue
            result = result.copy(recurrence = rule.copy(phrase = span.text), recurrenceEvidence = span)
            break
        }

        // ------------------------------------------------ explicit time of day
        var time: LocalTime? = null
        var timeSpan: Span? = null
        Regex("\\bat (\\d{1,2})(?::(\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.)?(?!\\d)|\\bat (noon|midday|midnight)\\b|\\b(\\d{1,2})(?::(\\d{2}))? ?(am|pm)\\b|\\b(\\d{1,2}):(\\d{2})\\b")
            .find(text, lower)?.let { (m, span) ->
                val g = m.groupValues
                val parsed: LocalTime? = when {
                    g[4].isNotEmpty() -> if (g[4] == "midnight") LocalTime.of(23, 59) else LocalTime.NOON
                    g[1].isNotEmpty() -> hm(g[1].toInt(), g[2], g[3], notes, span.text)
                    g[5].isNotEmpty() -> hm(g[5].toInt(), g[6], g[7], notes, span.text)
                    g[8].isNotEmpty() -> hm(g[8].toInt(), g[9], "", notes, span.text)
                    else -> null
                }
                if (parsed != null) { time = parsed; timeSpan = span }
            }

        // ------------------------------------------------ dates / relative days
        data class D(val date: LocalDate, val end: LocalDate? = null, val notBefore: LocalTime? = null)
        val datePatterns: List<Pair<Regex, (MatchResult) -> D?>> = listOf(
            Regex("\\bin ($numRe) (minute|min|hour|day|week)s?\\b") to { m ->
                val n = (num(m.groupValues[1]) ?: 1).toLong()
                when (m.groupValues[2]) {
                    "minute", "min" -> { val t = now.atZone(zone).plusMinutes(n); time = t.toLocalTime().withSecond(0).withNano(0); D(t.toLocalDate()) }
                    "hour" -> { val t = now.atZone(zone).plusHours(n); time = t.toLocalTime().withSecond(0).withNano(0); D(t.toLocalDate()) }
                    "day" -> D(today.plusDays(n))
                    else -> D(today.plusWeeks(n))
                }
            },
            Regex("\\b(?:the )?day after tomorrow\\b") to { _ -> D(today.plusDays(2)) },
            Regex("\\btomorrow(?: (morning|afternoon|evening|night))?\\b") to { m -> D(today.plusDays(1), notBefore = partOfDay(m.groupValues[1])) },
            Regex("\\btonight\\b|\\bthis (evening|afternoon|morning)\\b|\\blater today\\b|\\btoday\\b") to { m ->
                when {
                    m.value == "tonight" -> D(today, notBefore = LocalTime.of(18, 0))
                    m.groupValues[1].isNotEmpty() -> D(today, notBefore = partOfDay(m.groupValues[1]))
                    else -> D(today)
                }
            },
            Regex("\\b(?:this|the) weekend\\b") to { _ ->
                val sat = if (today.dayOfWeek == DayOfWeek.SUNDAY) today else today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
                D(sat, end = sat.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)))
            },
            Regex("\\bnext weekend\\b") to { _ ->
                val sat = today.with(TemporalAdjusters.next(DayOfWeek.SATURDAY)).let { if (today.dayOfWeek in setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)) it else it.plusWeeks(1) }
                D(sat, end = sat.plusDays(1))
            },
            Regex("\\b(?:this|by the end of the|end of the|by end of) week\\b") to { _ ->
                D(today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)))
            },
            Regex("\\bnext week\\b") to { _ ->
                val mon = today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)); D(mon, end = mon.plusDays(6))
            },
            Regex("\\bnext ($dayRe)\\b") to { m ->
                val dow = dayNames.getValue(m.groupValues[1])
                val coming = today.with(TemporalAdjusters.next(dow))
                val following = coming.plusWeeks(1)
                // "next Friday" is genuinely ambiguous when the coming Friday is in the same week.
                if (coming.isBefore(today.with(TemporalAdjusters.next(DayOfWeek.MONDAY)))) {
                    clar += Clarification("deadline", "By \"${m.value}\", do you mean ${fmt(coming)} or ${fmt(following)}?")
                }
                D(coming)
            },
            Regex("\\b(?:on |by |this |before )?($dayRe)\\b(?! ?s\\b)") to { m ->
                val dow = dayNames.getValue(m.groupValues[1])
                D(today.with(TemporalAdjusters.nextOrSame(dow)))
            },
            Regex("\\b(?:on |by |before )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)?(?: of)? ($monthRe)\\b") to { m ->
                dateOf(months.getValue(m.groupValues[2]), m.groupValues[1].toInt())
                    ?.let { D(it) }
            },
            Regex("\\b(?:on |by |before )?($monthRe) (\\d{1,2})(?:st|nd|rd|th)?\\b") to { m ->
                dateOf(months.getValue(m.groupValues[1]), m.groupValues[2].toInt())?.let { D(it) }
            },
            Regex("\\b(?:by|before|until) (christmas eve|christmas|new year'?s eve)\\b") to { m ->
                val d = when (m.groupValues[1]) {
                    "christmas" -> dateOf(Month.DECEMBER, 25)
                    "christmas eve" -> dateOf(Month.DECEMBER, 24)
                    else -> dateOf(Month.DECEMBER, 31)
                }
                d?.let { D(if (m.value.startsWith("before")) it.minusDays(1) else it) }
            },
        )
        val recurrenceRange = result.recurrenceEvidence?.let { it.start until it.end }
        for ((re, build) in datePatterns) {
            val match = re.findAll(lower).firstOrNull { mm -> recurrenceRange == null || mm.range.first !in recurrenceRange }
                ?: continue
            val span = Span(match.range.first, match.range.last + 1, text.substring(match.range.first, match.range.last + 1))
            val d = build(match) ?: continue
            val explicitTime = time
            val evidence = if (timeSpan != null) merge(span, timeSpan!!, text) else span
            result = result.copy(
                deadline = Deadline(d.date, explicitTime, null, span.text.trim(), d.end, if (explicitTime == null) d.notBefore else null),
                deadlineEvidence = evidence,
            )
            break
        }
        if (result.deadline == null && time != null && result.recurrence == null) {
            // "at 5pm" alone: today if still ahead, otherwise tomorrow.
            val t = time!!
            val date = if (now.atZone(zone).toLocalTime().isBefore(t)) today else today.plusDays(1)
            result = result.copy(deadline = Deadline(date, t, null, timeSpan!!.text), deadlineEvidence = timeSpan)
        }
        if (result.recurrence != null && time != null) {
            val ev = merge(result.recurrenceEvidence!!, timeSpan!!, text)
            result = result.copy(recurrence = result.recurrence!!.copy(time = time), recurrenceEvidence = ev)
            if (result.deadline?.date == today && result.deadlineEvidence == timeSpan) result = result.copy(deadline = null, deadlineEvidence = null)
        }
        // A weekly rule anchored on its weekday starts at the first matching date.
        result.recurrence?.let { r ->
            val start = result.deadline?.date ?: today
            result = result.copy(recurrence = r.copy(startDate = start))
        }
        return result.copy(clarifications = clar, notes = notes)
    }

    private fun merge(a: Span, b: Span, text: String): Span {
        val s = minOf(a.start, b.start); val e = maxOf(a.end, b.end)
        // Only merge when the two are adjacent-ish ("tomorrow at 5pm"); otherwise keep the first.
        return if (e - s <= a.text.length + b.text.length + 4) Span(s, e, text.substring(s, e)) else a
    }

    private fun freqOf(w: String) = when (w) {
        "day", "daily" -> Frequency.DAILY
        "week", "weekly" -> Frequency.WEEKLY
        "month", "monthly" -> Frequency.MONTHLY
        else -> Frequency.YEARLY
    }

    private fun partOfDay(s: String): LocalTime? = when (s) {
        "morning" -> LocalTime.of(8, 0)
        "afternoon" -> LocalTime.of(12, 0)
        "evening", "night" -> LocalTime.of(18, 0)
        else -> null
    }

    private fun hm(h: Int, m: String, ampm: String, notes: MutableList<String>, phrase: String): LocalTime? {
        val minute = m.toIntOrNull() ?: 0
        if (minute > 59 || h > 23) return null
        val hour = when {
            ampm.startsWith("p") && h < 12 -> h + 12
            ampm.startsWith("a") && h == 12 -> 0
            ampm.isEmpty() && h in 1..6 -> { notes += "Assumed \"$phrase\" means ${h} pm"; h + 12 }
            else -> h
        }
        return LocalTime.of(hour, minute)
    }

    private fun dateOf(month: Month, day: Int): LocalDate? {
        if (day < 1 || day > month.maxLength()) return null
        val thisYear = runCatching { LocalDate.of(today.year, month, day) }.getOrNull() ?: return null
        return if (thisYear.isBefore(today)) runCatching { LocalDate.of(today.year + 1, month, day) }.getOrNull() else thisYear
    }

    private fun fmt(d: LocalDate) = "${d.dayOfWeek.name.take(3).lowercase().replaceFirstChar(Char::uppercase)} ${d.dayOfMonth} ${d.month.name.take(3).lowercase().replaceFirstChar(Char::uppercase)}"
}
