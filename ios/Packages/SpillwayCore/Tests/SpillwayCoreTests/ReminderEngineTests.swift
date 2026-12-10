import XCTest
@testable import SpillwayCore

/// Port of ReminderEngineTest.kt, test for test.
final class ReminderEngineTests: XCTestCase {
    let zone = ZoneId.of("Europe/Bratislava")
    var n = 0
    lazy var engine = ReminderEngine(settings: ReminderSettings()) { [unowned self] in self.n += 1; return "id\(self.n)" }

    func at(_ y: Int, _ mo: Int, _ d: Int, _ h: Int, _ mi: Int = 0, _ z: ZoneId? = nil) -> Instant {
        ZonedDateTime.of(LocalDate(y, mo, d), LocalTime(h, mi), z ?? zone).instant
    }

    func task(_ deadline: Deadline? = nil, recurrence: RecurrenceRule? = nil, preset: ReminderPreset = .EVERY_30_MIN, id: String = "t") -> SlipTask {
        SlipTask(id: id, title: "Call Mum", category: Sourced(.CALL, .AI_SUGGESTED),
                 deadline: deadline.map { Sourced($0, .USER_STATED, "today") },
                 recurrence: recurrence.map { Sourced($0, .USER_STATED) }, recurrenceUnspecified: recurrence == nil,
                 reminder: ReminderPolicy(interval: preset.defaultInterval, preset: preset), createdAt: .epoch)
    }
    func dec10() -> Deadline { Deadline(date: LocalDate(2025, 12, 10)) }

    func testDueTodayRemindsEvery30MinutesAndSnoozeKeepsTheDeadline() throws {
        let now = at(2025, 12, 10, 9), t = task(dec10())
        let created = engine.createFirstOccurrence(t, now, zone).occurrence
        XCTAssertEqual(created.nextReminderAt, at(2025, 12, 10, 9, 30))
        let shown = try engine.onReminderShown(t, created, created.nextReminderAt!, zone).occurrence
        let snoozed = try engine.snooze(t, shown, at(2025, 12, 10, 9, 31), zone)
        XCTAssertEqual(snoozed.occurrence.nextReminderAt, at(2025, 12, 10, 10, 1))
        XCTAssertEqual(snoozed.occurrence.snoozeCount, 1)
        XCTAssertEqual(snoozed.occurrence.skipAheadCount, 0)
        XCTAssertEqual(t.deadline!.value.date, LocalDate(2025, 12, 10))
        XCTAssertEqual(snoozed.events.map(\.type), [.SNOOZED])
    }

    func testADeliveredNoticeIsWaitingUntilTheUserDefersIt() throws {
        let t = task(dec10())
        let created = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence
        XCTAssertFalse(created.isRedelivered)
        let shown = try engine.onReminderShown(t, created, at(2025, 12, 10, 9, 30), zone).occurrence
        XCTAssertTrue(shown.isRedelivered)
        let later = try engine.snooze(t, shown, at(2025, 12, 10, 9, 31), zone).occurrence
        XCTAssertFalse(later.isRedelivered)
        let again = try engine.onReminderShown(t, later, at(2025, 12, 10, 10, 1), zone).occurrence
        XCTAssertTrue(again.isRedelivered)
        let skipped = try engine.skipAhead(t, again, at(2025, 12, 10, 10, 2), zone).occurrence
        XCTAssertFalse(skipped.isRedelivered)
        let reshown = try engine.onReminderShown(t, skipped, at(2025, 12, 11, 8), zone).occurrence
        let overridden = try engine.overrideNextReminder(reshown, at(2025, 12, 11, 15), at(2025, 12, 11, 8, 5)).occurrence
        XCTAssertFalse(overridden.isRedelivered)
        let started = try engine.start(t, try engine.onReminderShown(t, overridden, at(2025, 12, 11, 15), zone).occurrence, at(2025, 12, 11, 15, 1), zone).occurrence
        XCTAssertFalse(started.isRedelivered)
    }

    func testSnoozeIntoQuietHoursMovesToNextMorning() throws {
        let t = task(dec10())
        let occ = engine.createFirstOccurrence(t, at(2025, 12, 10, 21), zone).occurrence
        XCTAssertEqual(try engine.snooze(t, occ, at(2025, 12, 10, 21, 45), zone).occurrence.nextReminderAt, at(2025, 12, 11, 8))
    }

    func testSkipAheadPresets() throws {
        let now = at(2025, 12, 10, 14)
        let half = task(preset: .EVERY_30_MIN)
        let s1 = try engine.skipAhead(half, engine.createFirstOccurrence(half, now, zone).occurrence, now, zone).occurrence
        XCTAssertEqual(s1.nextReminderAt, at(2025, 12, 11, 8))
        XCTAssertEqual(s1.skipAheadCount, 1); XCTAssertEqual(s1.snoozeCount, 0)
        let daily = task(preset: .DAILY)
        let o2 = engine.createFirstOccurrence(daily, now, zone).occurrence
        XCTAssertEqual(try engine.skipAhead(daily, o2, now, zone).occurrence.nextReminderAt, at(2025, 12, 13, 8))
        XCTAssertEqual(try engine.skipAhead(daily, o2, now, zone, .days(4)).occurrence.nextReminderAt, at(2025, 12, 14, 8))
    }

    func testSkipAheadPastTheDeadlineDoesNotMoveTheDeadline() throws {
        let t = task(dec10())
        let o = engine.createFirstOccurrence(t, at(2025, 12, 10, 10), zone).occurrence
        let tr = try engine.skipAhead(t, o, at(2025, 12, 10, 10), zone)
        XCTAssertTrue(tr.events[0].detail!.contains("deadline unchanged"))
        XCTAssertEqual(t.deadline!.value.date, LocalDate(2025, 12, 10))
    }

    func testCompletingOneWeeklyOccurrenceCreatesOnlyTheNextOne() throws {
        let t = task(recurrence: RecurrenceRule(frequency: .WEEKLY, byDays: [5], startDate: LocalDate(2025, 12, 10)), preset: .DAILY)
        let first = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence // Wednesday
        XCTAssertEqual(first.occurrenceDate, LocalDate(2025, 12, 12))
        let done = try engine.complete(t, first, at(2025, 12, 12, 19), zone)
        XCTAssertEqual(done.occurrence.status, .DONE)
        let next = try XCTUnwrap(done.created)
        XCTAssertEqual(next.occurrenceDate, LocalDate(2025, 12, 19))
        XCTAssertEqual(next.status, .OPEN)
        XCTAssertEqual(next.snoozeCount, 0)
    }

    func testEarlyCompletionDoesNotDuplicateTheSameDate() throws {
        let t = task(recurrence: RecurrenceRule(frequency: .WEEKLY, byDays: [5], startDate: LocalDate(2025, 12, 10)))
        let first = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence
        XCTAssertEqual(try engine.complete(t, first, at(2025, 12, 11, 9), zone).created?.occurrenceDate, LocalDate(2025, 12, 19))
    }

    func testMissedOccurrencesRollForwardIntoASingleOpenOccurrence() throws {
        let t = task(recurrence: RecurrenceRule(frequency: .DAILY, startDate: LocalDate(2025, 12, 1)), preset: .HOURLY)
        let first = engine.createFirstOccurrence(t, at(2025, 12, 1, 9), zone).occurrence
        XCTAssertNil(engine.rollForwardIfMissed(t, first, at(2025, 12, 1, 23), zone))
        let tr = try XCTUnwrap(engine.rollForwardIfMissed(t, first, at(2025, 12, 6, 9), zone))
        XCTAssertEqual(tr.occurrence.status, .MISSED)
        XCTAssertEqual(tr.created?.occurrenceDate, LocalDate(2025, 12, 6))
        XCTAssertTrue(tr.events[0].detail!.contains("4 later"))
        XCTAssertNil(engine.rollForwardIfMissed(t, tr.created!, at(2025, 12, 6, 12), zone))
    }

    func testKeepUntilDoneNeverRollsForward() throws {
        let t = task(recurrence: RecurrenceRule(frequency: .DAILY, startDate: LocalDate(2025, 12, 1), missedPolicy: .KEEP_UNTIL_DONE))
        let first = engine.createFirstOccurrence(t, at(2025, 12, 1, 9), zone).occurrence
        XCTAssertNil(engine.rollForwardIfMissed(t, first, at(2025, 12, 9, 9), zone))
        XCTAssertEqual(try engine.complete(t, first, at(2025, 12, 9, 9), zone).created?.occurrenceDate, LocalDate(2025, 12, 9))
    }

    func testTimedDeadlineIsRemindedLeadTimeBefore() {
        let t = task(Deadline(date: LocalDate(2025, 12, 10), time: LocalTime(17, 0)))
        XCTAssertEqual(engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence.nextReminderAt, at(2025, 12, 10, 16, 45))
    }

    func testFutureDatedTaskStartsTheMorningBefore() {
        let t = task(Deadline(date: LocalDate(2025, 12, 14)), preset: .HOURLY)
        XCTAssertEqual(engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence.nextReminderAt, at(2025, 12, 13, 8))
    }

    func testDaylightSavingSpringForwardKeepsWakingStartInLocalTime() throws {
        // Europe: 30 March 2025 clocks jump 02:00 -> 03:00.
        let t = task(preset: .HOURLY)
        let o = engine.createFirstOccurrence(t, at(2025, 3, 29, 21, 30), zone).occurrence
        let next = try XCTUnwrap(try engine.skipAhead(t, o, at(2025, 3, 29, 21, 30), zone, .tomorrowMorning).occurrence.nextReminderAt)
        XCTAssertEqual(next.atZone(zone).time, LocalTime(8, 0))
        XCTAssertEqual(next.atZone(zone).date, LocalDate(2025, 3, 30))
        // 30-minute snoozes across the transition are absolute durations.
        var owl = ReminderSettings(); owl.wakingHours = WakingHours(start: LocalTime(0, 0), end: LocalTime(23, 59))
        let nightOwl = ReminderEngine(settings: owl), t2 = task(preset: .EVERY_30_MIN)
        let o2 = nightOwl.createFirstOccurrence(t2, at(2025, 3, 30, 1, 45), zone).occurrence
        let s = try XCTUnwrap(try nightOwl.snooze(t2, o2, at(2025, 3, 30, 1, 45), zone).occurrence.nextReminderAt)
        XCTAssertEqual(Duration.between(at(2025, 3, 30, 1, 45), s), .ofMinutes(30))
        XCTAssertEqual(s.atZone(zone).time, LocalTime(3, 15))
    }

    func testSkipAheadNeverBringsTheReminderCloser() throws {
        // An hourly slip already moved to the 28th: the usual target (tomorrow morning) would be sooner,
        // so it goes to the morning after the planned one. A target the person picks is used as picked.
        let t = task(preset: .HOURLY)
        var o = engine.createFirstOccurrence(t, at(2025, 11, 25, 12), zone).occurrence
        o.nextReminderAt = at(2025, 11, 28, 12)
        XCTAssertEqual(try engine.skipAhead(t, o, at(2025, 11, 25, 12), zone).occurrence.nextReminderAt, at(2025, 11, 29, 8))
        XCTAssertEqual(try engine.skipAhead(t, o, at(2025, 11, 25, 12), zone, .tomorrowMorning).occurrence.nextReminderAt, at(2025, 11, 26, 8))
    }

    func testDaylightSavingFallBack() throws {
        // 26 Oct 2025: 03:00 -> 02:00. Waking start 08:00 local is unaffected; the day is 25 h long.
        let t = task(preset: .HOURLY)
        let o = engine.createFirstOccurrence(t, at(2025, 10, 25, 12), zone).occurrence
        let next = try XCTUnwrap(try engine.skipAhead(t, o, at(2025, 10, 25, 12), zone, .tomorrowMorning).occurrence.nextReminderAt)
        XCTAssertEqual(next, at(2025, 10, 26, 8))
        XCTAssertEqual(Duration.between(at(2025, 10, 25, 12), next), .ofHours(21))
    }

    func testWakingHoursAcrossMidnight() {
        let w = WakingHours(start: LocalTime(10, 0), end: LocalTime(1, 0))
        XCTAssertTrue(w.contains(LocalTime(0, 30)))
        XCTAssertFalse(w.contains(LocalTime(3, 0)))
        XCTAssertEqual(w.nextAwake(at(2025, 12, 10, 3), zone), at(2025, 12, 10, 10))
        XCTAssertEqual(w.nextAwake(at(2025, 12, 11, 0, 30), zone), at(2025, 12, 11, 0, 30))
    }

    func testTimeZoneChangeRealignsRemindersThatLandInTheNewNight() {
        let t = task(preset: .HOURLY)
        let o = engine.createFirstOccurrence(t, at(2025, 12, 10, 14), zone).occurrence // 15:00 Bratislava
        let tokyo = ZoneId.of("Asia/Tokyo") // 15:00 CET = 23:00 Tokyo → quiet
        XCTAssertEqual(engine.realignForZone(t, o, tokyo).nextReminderAt?.atZone(tokyo).time, LocalTime(8, 0))
        // Floating deadline follows the device zone.
        XCTAssertEqual(engine.deadlineInstant(dec10(), tokyo), at(2025, 12, 11, 0, 0, tokyo))
    }

    func testLateDeliveryProducesOneReminderNotAFlood() throws {
        let t = task(dec10())
        let o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence
        let tr = try engine.onReminderShown(t, o, at(2025, 12, 10, 12, 30), zone)
        XCTAssertEqual(tr.events.count, 1)
        XCTAssertEqual(tr.occurrence.nextReminderAt, at(2025, 12, 10, 13))
    }

    func testInProgressPausesRemindersUntilCheckInAndAIPausesEntirely() throws {
        let t = task(dec10())
        let o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence
        let started = try engine.start(t, o, at(2025, 12, 10, 9, 5), zone).occurrence
        XCTAssertEqual(started.status, .IN_PROGRESS)
        XCTAssertEqual(started.nextReminderAt, at(2025, 12, 10, 10, 5))
        let ai = try engine.delegateToAi(o, jobId: "job1", at(2025, 12, 10, 9, 5)).occurrence
        XCTAssertNil(ai.nextReminderAt)
        XCTAssertFalse(engine.isDue(ai, at(2025, 12, 11, 9)))
        XCTAssertThrowsError(try engine.start(t, ai, at(2025, 12, 10, 9, 6), zone))
        let back = engine.aiStopped(t, ai, at(2025, 12, 10, 10), zone, failed: true, reason: "network").occurrence
        XCTAssertEqual(back.status, .OPEN)
        XCTAssertNotNil(back.nextReminderAt)
    }

    func testUndoRestoresPreviousStateWithANewerVersion() throws {
        let t = task(dec10())
        let o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence
        let done = try engine.complete(t, o, at(2025, 12, 10, 9, 10), zone).occurrence
        let undone = engine.undo(previous: o, current: done, at(2025, 12, 10, 9, 11), what: "Done").occurrence
        XCTAssertEqual(undone.status, .OPEN)
        XCTAssertGreaterThan(undone.version, done.version)
        XCTAssertThrowsError(try engine.snooze(t, done, at(2025, 12, 10, 9, 12), zone))
    }

    func testOverrideIsOneShotAndSurvivesAnIntervalChange() throws {
        let t = task(preset: .HOURLY)
        let o = engine.createFirstOccurrence(t, at(2025, 12, 10, 9), zone).occurrence
        let ov = try engine.overrideNextReminder(o, at(2025, 12, 10, 18), at(2025, 12, 10, 9, 1)).occurrence
        let changed = engine.changeInterval(t, ov, ReminderPolicy(interval: .ofMinutes(30), preset: .EVERY_30_MIN), at(2025, 12, 10, 9, 2), zone).1
        XCTAssertEqual(changed.occurrence.nextReminderAt, at(2025, 12, 10, 18))
        XCTAssertFalse(try engine.onReminderShown(t, changed.occurrence, at(2025, 12, 10, 18), zone).occurrence.nextReminderIsOverride)
    }

    func testNotificationPlannerCapsAndRateLimits() {
        let s = ReminderSettings()
        let items = (1...6).map { DueItem(task(), engine.createFirstOccurrence(task(), at(2025, 12, 10, 9, $0), zone).occurrence, nil) }
        let p = NotificationPlanner.plan(items, now: at(2025, 12, 10, 10), lastAudibleAt: at(2025, 12, 10, 9, 55), settings: s)
        XCTAssertEqual(p.individual.count, 3); XCTAssertEqual(p.summarised.count, 3)
        XCTAssertFalse(p.audible)
        XCTAssertTrue(NotificationPlanner.plan(items, now: at(2025, 12, 10, 10), lastAudibleAt: at(2025, 12, 10, 9, 45), settings: s).audible)
    }

    func testAlarmRemindersAreNeverCappedOrSilencedAndPopupsAlwaysAlert() {
        let s = ReminderSettings()
        func item(_ minute: Int, _ t: SlipTask) -> DueItem { DueItem(t, engine.createFirstOccurrence(t, at(2025, 12, 10, 9, minute), zone).occurrence, nil) }
        let alarm = task(id: "alarm").with { $0.reminder.alert = .ALARM }
        let urgent = task(id: "urgent").with { $0.urgency = Sourced(.HIGH, .USER_EDITED) }
        let items = (1...5).map { item($0, task()) } + [item(6, alarm), item(7, urgent)]
        // Rang 5 minutes ago: ordinary reminders are silent this time.
        let p = NotificationPlanner.plan(items, now: at(2025, 12, 10, 10), lastAudibleAt: at(2025, 12, 10, 9, 55), settings: s)
        XCTAssertEqual(p.alarms.map(\.task.id), ["alarm"])
        XCTAssertFalse(p.audible)
        XCTAssertEqual(p.individual.first?.task.id, "urgent") // urgent pop-up goes first
        XCTAssertEqual(p.popups, [p.individual[0].occurrence.id])
        XCTAssertEqual(p.individual.count, 3); XCTAssertEqual(p.summarised.count, 3)
        XCTAssertTrue(p.alerted)
        // A task's own choice beats the urgency default.
        XCTAssertEqual(s.alertFor(urgent.with { $0.reminder.alert = .STANDARD }), .STANDARD)
        XCTAssertEqual(s.with { $0.alertStyle = .ALARM }.alertFor(urgent), .ALARM)
    }
}
