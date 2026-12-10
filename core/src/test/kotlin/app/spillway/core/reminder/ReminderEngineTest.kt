package app.spillway.core.reminder

import app.spillway.core.model.isRedelivered
import app.spillway.core.model.AlertStyle
import app.spillway.core.model.Urgency
import app.spillway.core.model.Category
import app.spillway.core.model.Deadline
import app.spillway.core.model.EventType
import app.spillway.core.model.Frequency
import app.spillway.core.model.MissedPolicy
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.Provenance
import app.spillway.core.model.RecurrenceRule
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Sourced
import app.spillway.core.model.Task
import app.spillway.core.time.WakingHours
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReminderEngineTest {
    private val zone = ZoneId.of("Europe/Bratislava")
    private var n = 0
    private val engine = ReminderEngine(ReminderSettings(wakingHours = WakingHours(LocalTime.of(8, 0), LocalTime.of(22, 0)))) { "id${n++}" }

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, z: ZoneId = zone): Instant = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, z).toInstant()
    private fun Instant.local(z: ZoneId = zone) = atZone(z).toLocalDateTime()

    private fun task(
        deadline: Deadline? = null,
        recurrence: RecurrenceRule? = null,
        preset: ReminderPreset = ReminderPreset.EVERY_30_MIN,
    ) = Task(
        id = "t", title = "Call Mum", category = Sourced(Category.CALL, Provenance.AI_SUGGESTED),
        deadline = deadline?.let { Sourced(it, Provenance.USER_STATED, "today") },
        recurrence = recurrence?.let { Sourced(it, Provenance.USER_STATED) },
        recurrenceUnspecified = recurrence == null,
        reminder = ReminderPolicy(preset.defaultInterval, preset), createdAt = Instant.EPOCH,
    )

    @Test
    fun `due today reminds every 30 minutes and snooze keeps the deadline`() {
        val now = at(2025, 12, 10, 9, 0)
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val created = engine.createFirstOccurrence(t, now, zone).occurrence
        assertEquals(at(2025, 12, 10, 9, 30), created.nextReminderAt)
        val shown = engine.onReminderShown(t, created, created.nextReminderAt!!, zone).occurrence
        val snoozed = engine.snooze(t, shown, at(2025, 12, 10, 9, 31), zone)
        assertEquals(at(2025, 12, 10, 10, 1), snoozed.occurrence.nextReminderAt)
        assertEquals(1, snoozed.occurrence.snoozeCount)
        assertEquals(0, snoozed.occurrence.skipAheadCount)
        assertEquals(LocalDate.of(2025, 12, 10), t.deadline!!.value.date, "deadline untouched")
        assertEquals(EventType.SNOOZED, snoozed.events.single().type)
    }

    @Test
    fun `a delivered notice is waiting until the user defers it, and waiting again after the next notice`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val created = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        assertFalse(created.isRedelivered, "nothing delivered yet")
        val shown = engine.onReminderShown(t, created, at(2025, 12, 10, 9, 30), zone).occurrence
        assertTrue(shown.isRedelivered)
        val later = engine.snooze(t, shown, at(2025, 12, 10, 9, 31), zone).occurrence
        assertFalse(later.isRedelivered, "deferred by the user")
        val again = engine.onReminderShown(t, later, at(2025, 12, 10, 10, 1), zone).occurrence
        assertTrue(again.isRedelivered)
        val skipped = engine.skipAhead(t, again, at(2025, 12, 10, 10, 2), zone).occurrence
        assertFalse(skipped.isRedelivered)
        val overridden = engine.overrideNextReminder(engine.onReminderShown(t, skipped, at(2025, 12, 11, 8, 0), zone).occurrence, at(2025, 12, 11, 15, 0), at(2025, 12, 11, 8, 5)).occurrence
        assertFalse(overridden.isRedelivered)
        val started = engine.start(t, engine.onReminderShown(t, overridden, at(2025, 12, 11, 15, 0), zone).occurrence, at(2025, 12, 11, 15, 1), zone).occurrence
        assertFalse(started.isRedelivered, "in progress is not waiting")
    }

    @Test
    fun `snooze into quiet hours moves to next morning`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val occ = engine.createFirstOccurrence(t, at(2025, 12, 10, 21, 0), zone).occurrence
        val s = engine.snooze(t, occ, at(2025, 12, 10, 21, 45), zone).occurrence
        assertEquals(at(2025, 12, 11, 8, 0), s.nextReminderAt)
    }

    @Test
    fun `skip ahead presets - sub-daily goes to tomorrow morning, daily goes three days`() {
        val now = at(2025, 12, 10, 14, 0)
        val half = task(preset = ReminderPreset.EVERY_30_MIN)
        val o1 = engine.createFirstOccurrence(half, now, zone).occurrence
        val s1 = engine.skipAhead(half, o1, now, zone).occurrence
        assertEquals(at(2025, 12, 11, 8, 0), s1.nextReminderAt)
        assertEquals(1, s1.skipAheadCount); assertEquals(0, s1.snoozeCount)

        val daily = task(preset = ReminderPreset.DAILY)
        val o2 = engine.createFirstOccurrence(daily, now, zone).occurrence
        assertEquals(at(2025, 12, 13, 8, 0), engine.skipAhead(daily, o2, now, zone).occurrence.nextReminderAt)
        // Custom preset chosen by the user.
        assertEquals(at(2025, 12, 14, 8, 0), engine.skipAhead(daily, o2, now, zone, SkipTarget.Days(4)).occurrence.nextReminderAt)
    }

    @Test
    fun `skip ahead past the deadline does not move the deadline`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 10, 0), zone).occurrence
        val tr = engine.skipAhead(t, o, at(2025, 12, 10, 10, 0), zone)
        assertTrue(tr.events.single().detail!!.contains("deadline unchanged"))
        assertEquals(LocalDate.of(2025, 12, 10), t.deadline!!.value.date)
    }

    @Test
    fun `completing one weekly occurrence creates only the next one`() {
        val rule = RecurrenceRule(Frequency.WEEKLY, byDays = listOf(5), startDate = LocalDate.of(2025, 12, 10))
        val t = task(recurrence = rule, preset = ReminderPreset.DAILY)
        val now = at(2025, 12, 10, 9, 0) // Wednesday
        val first = engine.createFirstOccurrence(t, now, zone).occurrence
        assertEquals(LocalDate.of(2025, 12, 12), first.occurrenceDate)
        val done = engine.complete(t, first, at(2025, 12, 12, 19, 0), zone)
        assertEquals(OccurrenceStatus.DONE, done.occurrence.status)
        val next = assertNotNull(done.created)
        assertEquals(LocalDate.of(2025, 12, 19), next.occurrenceDate)
        assertEquals(OccurrenceStatus.OPEN, next.status)
        assertEquals(0, next.snoozeCount)
    }

    @Test
    fun `early completion does not duplicate the same date`() {
        val rule = RecurrenceRule(Frequency.WEEKLY, byDays = listOf(5), startDate = LocalDate.of(2025, 12, 10))
        val t = task(recurrence = rule)
        val first = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        val next = engine.complete(t, first, at(2025, 12, 11, 9, 0), zone).created!!
        assertEquals(LocalDate.of(2025, 12, 19), next.occurrenceDate)
    }

    @Test
    fun `missed occurrences roll forward into a single open occurrence`() {
        val rule = RecurrenceRule(Frequency.DAILY, startDate = LocalDate.of(2025, 12, 1))
        val t = task(recurrence = rule, preset = ReminderPreset.HOURLY)
        val first = engine.createFirstOccurrence(t, at(2025, 12, 1, 9, 0), zone).occurrence
        // Nothing happens until the next date arrives.
        assertNull(engine.rollForwardIfMissed(t, first, at(2025, 12, 1, 23, 0), zone))
        // Five days later: one MISSED event (with a count), exactly one new open occurrence for today.
        val tr = assertNotNull(engine.rollForwardIfMissed(t, first, at(2025, 12, 6, 9, 0), zone))
        assertEquals(OccurrenceStatus.MISSED, tr.occurrence.status)
        assertEquals(LocalDate.of(2025, 12, 6), tr.created!!.occurrenceDate)
        assertTrue(tr.events.first().detail!!.contains("4 later"))
        // Idempotent for the new one.
        assertNull(engine.rollForwardIfMissed(t, tr.created!!, at(2025, 12, 6, 12, 0), zone))
    }

    @Test
    fun `keep-until-done never rolls forward`() {
        val rule = RecurrenceRule(Frequency.DAILY, startDate = LocalDate.of(2025, 12, 1), missedPolicy = MissedPolicy.KEEP_UNTIL_DONE)
        val t = task(recurrence = rule)
        val first = engine.createFirstOccurrence(t, at(2025, 12, 1, 9, 0), zone).occurrence
        assertNull(engine.rollForwardIfMissed(t, first, at(2025, 12, 9, 9, 0), zone))
        // Completing late yields the next *future-or-today* date, not a backlog.
        assertEquals(LocalDate.of(2025, 12, 9), engine.complete(t, first, at(2025, 12, 9, 9, 0), zone).created!!.occurrenceDate)
    }

    @Test
    fun `timed deadline is reminded lead time before`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10), LocalTime.of(17, 0)))
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        assertEquals(at(2025, 12, 10, 16, 45), o.nextReminderAt)
    }

    @Test
    fun `future dated task starts the morning before`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 14)), preset = ReminderPreset.HOURLY)
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        assertEquals(at(2025, 12, 13, 8, 0), o.nextReminderAt)
    }

    @Test
    fun `daylight saving spring forward keeps waking start in local time`() {
        // Europe: 30 March 2025 clocks jump 02:00 -> 03:00.
        val t = task(preset = ReminderPreset.HOURLY)
        val o = engine.createFirstOccurrence(t, at(2025, 3, 29, 21, 30), zone).occurrence
        val next = engine.skipAhead(t, o, at(2025, 3, 29, 21, 30), zone, SkipTarget.TomorrowMorning).occurrence.nextReminderAt!!
        assertEquals(LocalTime.of(8, 0), next.local().toLocalTime())
        assertEquals(LocalDate.of(2025, 3, 30), next.local().toLocalDate())
        // 30-minute snoozes across the transition are absolute durations.
        val nightOwl = ReminderEngine(ReminderSettings(wakingHours = WakingHours(LocalTime.of(0, 0), LocalTime.of(23, 59))))
        val t2 = task(preset = ReminderPreset.EVERY_30_MIN)
        val o2 = nightOwl.createFirstOccurrence(t2, at(2025, 3, 30, 1, 45), zone).occurrence
        val s = nightOwl.snooze(t2, o2, at(2025, 3, 30, 1, 45), zone).occurrence
        assertEquals(Duration.ofMinutes(30), Duration.between(at(2025, 3, 30, 1, 45), s.nextReminderAt))
        assertEquals(LocalTime.of(3, 15), s.nextReminderAt!!.local().toLocalTime())
    }

    @Test
    fun `daylight saving fall back`() {
        // 26 Oct 2025: 03:00 -> 02:00. Waking start 08:00 local is unaffected; the day is 25 h long.
        val t = task(preset = ReminderPreset.HOURLY)
        val o = engine.createFirstOccurrence(t, at(2025, 10, 25, 12, 0), zone).occurrence
        val next = engine.skipAhead(t, o, at(2025, 10, 25, 12, 0), zone, SkipTarget.TomorrowMorning).occurrence.nextReminderAt!!
        assertEquals(at(2025, 10, 26, 8, 0), next)
        assertEquals(Duration.ofHours(21), Duration.between(at(2025, 10, 25, 12, 0), next))
    }

    @Test
    fun `waking hours across midnight`() {
        val w = WakingHours(LocalTime.of(10, 0), LocalTime.of(1, 0))
        assertTrue(w.contains(LocalTime.of(0, 30)))
        assertTrue(!w.contains(LocalTime.of(3, 0)))
        assertEquals(at(2025, 12, 10, 10, 0), w.nextAwake(at(2025, 12, 10, 3, 0), zone))
        assertEquals(at(2025, 12, 11, 0, 30), w.nextAwake(at(2025, 12, 11, 0, 30), zone))
    }

    @Test
    fun `time zone change realigns reminders that land in the new night`() {
        val t = task(preset = ReminderPreset.HOURLY)
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 14, 0), zone).occurrence // 15:00 Bratislava
        val tokyo = ZoneId.of("Asia/Tokyo") // 15:00 CET = 23:00 Tokyo → quiet
        val moved = engine.realignForZone(t, o, tokyo)
        assertEquals(LocalTime.of(8, 0), moved.nextReminderAt!!.atZone(tokyo).toLocalTime())
        // Floating deadline follows the device zone.
        val floating = Deadline(LocalDate.of(2025, 12, 10))
        assertEquals(ZonedDateTime.of(2025, 12, 11, 0, 0, 0, 0, tokyo).toInstant(), engine.deadlineInstant(floating, tokyo))
    }

    @Test
    fun `late alarm produces one reminder not a flood`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        // Delivered 3 hours late (Doze): one REMINDED event, next in 30 minutes from now.
        val tr = engine.onReminderShown(t, o, at(2025, 12, 10, 12, 30), zone)
        assertEquals(1, tr.events.size)
        assertEquals(at(2025, 12, 10, 13, 0), tr.occurrence.nextReminderAt)
    }

    @Test
    fun `in progress pauses reminders until check-in, AI pauses entirely`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        val started = engine.start(t, o, at(2025, 12, 10, 9, 5), zone).occurrence
        assertEquals(OccurrenceStatus.IN_PROGRESS, started.status)
        assertEquals(at(2025, 12, 10, 10, 5), started.nextReminderAt)
        val ai = engine.delegateToAi(o, "job1", at(2025, 12, 10, 9, 5)).occurrence
        assertNull(ai.nextReminderAt)
        assertTrue(!engine.isDue(ai, at(2025, 12, 11, 9, 0)))
        assertFailsWith<IllegalTransition> { engine.start(t, ai, at(2025, 12, 10, 9, 6), zone) }
        val back = engine.aiStopped(t, ai, at(2025, 12, 10, 10, 0), zone, failed = true, reason = "network").occurrence
        assertEquals(OccurrenceStatus.OPEN, back.status)
        assertNotNull(back.nextReminderAt)
    }

    @Test
    fun `undo restores previous state with a newer version`() {
        val t = task(Deadline(LocalDate.of(2025, 12, 10)))
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        val done = engine.complete(t, o, at(2025, 12, 10, 9, 10), zone).occurrence
        val undone = engine.undo(o, done, at(2025, 12, 10, 9, 11), "Done").occurrence
        assertEquals(OccurrenceStatus.OPEN, undone.status)
        assertTrue(undone.version > done.version)
        assertFailsWith<IllegalTransition> { engine.snooze(t, done, at(2025, 12, 10, 9, 12), zone) }
    }

    @Test
    fun `override is one-shot and survives an interval change`() {
        val t = task(preset = ReminderPreset.HOURLY)
        val o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9, 0), zone).occurrence
        val ov = engine.overrideNextReminder(o, at(2025, 12, 10, 18, 0), at(2025, 12, 10, 9, 1)).occurrence
        val (_, changed) = engine.changeInterval(t, ov, ReminderPolicy(Duration.ofMinutes(30), ReminderPreset.EVERY_30_MIN), at(2025, 12, 10, 9, 2), zone)
        assertEquals(at(2025, 12, 10, 18, 0), changed.occurrence.nextReminderAt)
        val shown = engine.onReminderShown(t, changed.occurrence, at(2025, 12, 10, 18, 0), zone).occurrence
        assertEquals(false, shown.nextReminderIsOverride)
    }

    @Test
    fun `notification planner caps and rate limits`() {
        val s = ReminderSettings()
        val items = (1..6).map { DueItem(task(), engine.createFirstOccurrence(task(), at(2025, 12, 10, 9, it), zone).occurrence, null) }
        val p = NotificationPlanner.plan(items, at(2025, 12, 10, 10, 0), at(2025, 12, 10, 9, 55), s)
        assertEquals(3, p.individual.size); assertEquals(3, p.summarised.size)
        assertEquals(false, p.audible)
        assertEquals(true, NotificationPlanner.plan(items, at(2025, 12, 10, 10, 0), at(2025, 12, 10, 9, 45), s).audible)
    }

    @Test
    fun `alarm reminders are never capped or silenced and popups always alert`() {
        val s = ReminderSettings()
        fun item(minute: Int, t: Task) = DueItem(t, engine.createFirstOccurrence(t, at(2025, 12, 10, 9, minute), zone).occurrence, null)
        val alarm = task().let { it.copy(reminder = it.reminder.copy(alert = AlertStyle.ALARM)) }
        val urgent = task().copy(urgency = Sourced(Urgency.HIGH, Provenance.USER_EDITED))
        val items = (1..5).map { item(it, task()) } + item(6, alarm) + item(7, urgent)
        // Rang 5 minutes ago: ordinary reminders are silent this time.
        val p = NotificationPlanner.plan(items, at(2025, 12, 10, 10, 0), at(2025, 12, 10, 9, 55), s)
        assertEquals(listOf(alarm.id), p.alarms.map { it.task.id })
        assertEquals(false, p.audible)
        assertEquals(urgent.id, p.individual.first().task.id)          // urgent pop-up goes first
        assertEquals(setOf(p.individual.first().occurrence.id), p.popups)
        assertEquals(3, p.individual.size); assertEquals(3, p.summarised.size)
        assertTrue(p.alerted)
        // A task's own choice beats the urgency default.
        val calm = urgent.copy(reminder = urgent.reminder.copy(alert = AlertStyle.STANDARD))
        assertEquals(AlertStyle.STANDARD, s.alertFor(calm))
        assertEquals(AlertStyle.ALARM, s.copy(alertStyle = AlertStyle.ALARM).alertFor(urgent))
    }

    @Test fun `skip ahead never brings the reminder closer but a picked target is used as picked`() {
        val t = task(preset = ReminderPreset.HOURLY)
        val o = engine.createFirstOccurrence(t, at(2025, 11, 25, 12, 0), zone).occurrence.copy(nextReminderAt = at(2025, 11, 28, 12, 0))
        assertEquals(at(2025, 11, 29, 8, 0), engine.skipAhead(t, o, at(2025, 11, 25, 12, 0), zone).occurrence.nextReminderAt)
        assertEquals(at(2025, 11, 26, 8, 0), engine.skipAhead(t, o, at(2025, 11, 25, 12, 0), zone, SkipTarget.TomorrowMorning).occurrence.nextReminderAt)
    }
}
