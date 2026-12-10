import Foundation

// Port of core/reminder/ReminderEngine.kt.

/// Result of applying an action: the updated occurrence, history events and possibly a follow-up occurrence.
public struct Transition: Hashable, Sendable {
    public var occurrence: Occurrence
    public var events: [TaskEvent]
    public var created: Occurrence?
    public init(_ occurrence: Occurrence, _ events: [TaskEvent], _ created: Occurrence? = nil) {
        self.occurrence = occurrence; self.events = events; self.created = created
    }
}

public struct IllegalTransition: Error, CustomStringConvertible {
    public let description: String
    public init(_ message: String) { description = message }
}

/// Pure reminder semantics. Keeps four things separate:
///  - the task deadline – never changed by postponing;
///  - the reminder frequency;
///  - the recurrence of the task itself;
///  - the next-reminder override.
public struct ReminderEngine {
    public let settings: ReminderSettings
    private let ids: () -> String

    public init(settings: ReminderSettings, ids: @escaping () -> String = { UUID().uuidString.lowercased() }) {
        self.settings = settings; self.ids = ids
    }

    private var waking: WakingHours { settings.wakingHours }

    // MARK: helpers

    public func deadlineZone(_ deadline: Deadline, _ deviceZone: ZoneId) -> ZoneId {
        deadline.zoneId.flatMap { ZoneId($0) } ?? deviceZone
    }

    /// The instant a deadline expires. Date-only deadlines end at the end of the (last) day.
    public func deadlineInstant(_ deadline: Deadline, _ deviceZone: ZoneId) -> Instant {
        let zone = deadlineZone(deadline, deviceZone), date = deadline.endDate ?? deadline.date
        if let time = deadline.time { return ZonedDateTime.of(date, time, zone).instant }
        return ZonedDateTime.of(date.plusDays(1), .midnight, zone).instant
    }

    /// When an occurrence is due: the occurrence date (+ rule time) for recurring tasks, else the deadline.
    public func dueInstant(_ task: SlipTask, _ occ: Occurrence, _ zone: ZoneId) -> Instant? {
        if let rule = task.recurrence?.value, let date = occ.occurrenceDate {
            if let time = rule.time { return ZonedDateTime.of(date, time, zone).instant }
            return ZonedDateTime.of(date.plusDays(1), .midnight, zone).instant
        }
        return task.deadline.map { deadlineInstant($0.value, zone) }
    }

    private func align(_ task: SlipTask, _ candidate: Instant, _ zone: ZoneId) -> Instant {
        task.reminder.respectQuietHours ? waking.nextAwake(candidate, zone) : candidate
    }

    private func event(_ occ: Occurrence, _ type: EventType, _ now: Instant, _ detail: String? = nil, next: Instant? = nil) -> TaskEvent {
        TaskEvent(id: ids(), taskId: occ.taskId, occurrenceId: occ.id, type: type, at: now, detail: detail, newReminderAt: next)
    }

    /// Kotlin's `copy(...).bump()`: apply the change and raise the version.
    private func bumped(_ occ: Occurrence, _ change: (inout Occurrence) -> Void) -> Occurrence {
        var o = occ; change(&o); o.version += 1; return o
    }

    private func requireActive(_ occ: Occurrence) throws {
        if occ.status.isTerminal { throw IllegalTransition("Occurrence \(occ.id) is already \(occ.status.rawValue)") }
    }

    // MARK: creation

    /// Suggested default reminder policy when the user/AI did not choose one.
    public func defaultPolicy(_ deadline: Deadline?, _ now: Instant, _ zone: ZoneId) -> ReminderPolicy {
        let today = now.atZone(zone).date
        let preset = deadline == nil ? settings.undatedPreset : deadline!.date <= today ? settings.dueTodayPreset : settings.datedPreset
        return ReminderPolicy(interval: preset.defaultInterval, preset: preset)
    }

    /// Creates the first occurrence for a newly saved task.
    public func createFirstOccurrence(_ task: SlipTask, _ now: Instant, _ zone: ZoneId) -> Transition {
        let today = now.atZone(zone).date
        var occ = Occurrence(id: ids(), taskId: task.id, sequence: 0,
                             occurrenceDate: (task.recurrence?.value).map { RecurrenceCalculator.firstOnOrAfter($0, today) })
        let first = firstReminderFor(task, occ, now, zone)
        occ.nextReminderAt = first
        return Transition(occ, [event(occ, .CREATED, now, next: first)])
    }

    /// First reminder rules:
    ///  - timed deadline / timed recurrence: `leadBeforeTimedDeadline` before it;
    ///  - due today without a time: one interval from now;
    ///  - dated in the future: the morning of the day before (or the day itself if that is tomorrow);
    ///  - undated: one interval from now.
    /// Always shifted out of quiet hours, and never in the past.
    public func firstReminderFor(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId) -> Instant {
        let today = now.atZone(zone).date
        let soon = align(task, now.plus(task.reminder.interval), zone)
        var date: LocalDate?, time: LocalTime?, z = zone
        if let rule = task.recurrence?.value, let d = occ.occurrenceDate {
            date = d; time = rule.time
        } else if let dl = task.deadline?.value {
            date = dl.date; time = dl.time; z = deadlineZone(dl, zone)
        }
        guard let date else { return soon }
        if let time {
            let at = ZonedDateTime.of(date, time, z).instant
            let lead = at.minus(settings.leadBeforeTimedDeadline)
            if lead > now { return align(task, lead, zone) }
            // Deadline is imminent: remind before it if possible, otherwise soon.
            if at > now.plusSeconds(60) { return max(min(soon, at.minusSeconds(60)), now.plusSeconds(60)) }
            return soon
        }
        if date <= today { return soon }
        let firstDay = max(today.plusDays(1), date.minusDays(1))
        return align(task, waking.startOn(firstDay, z), zone)
    }

    // MARK: reminder delivery

    /// Due for a reminder now (with a small batching window so near-simultaneous reminders share one alert).
    public func isDue(_ occ: Occurrence, _ now: Instant) -> Bool {
        guard !occ.status.isTerminal, occ.status != .AI_WORKING, let next = occ.nextReminderAt else { return false }
        return next <= now.plus(settings.batchWindow)
    }

    /// Called when a reminder is actually shown. A late delivery produces exactly one reminder,
    /// not one per missed interval; the next one is scheduled one interval after *now*.
    public func onReminderShown(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId) throws -> Transition {
        try requireActive(occ)
        let interval = occ.status == .IN_PROGRESS ? settings.inProgressCheckIn : task.reminder.interval
        let next = align(task, now.plus(interval), zone)
        let updated = bumped(occ) {
            $0.lastRemindedAt = now; $0.firstReminderAt = occ.firstReminderAt ?? now
            $0.reminderCount += 1; $0.nextReminderAt = next; $0.nextReminderIsOverride = false
        }
        return Transition(updated, [event(occ, .REMINDED, now, next: next)])
    }

    // MARK: user actions

    /// "Later": remind again after the normal interval. Deadline is untouched.
    public func snooze(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId) throws -> Transition {
        try requireActive(occ)
        let next = align(task, now.plus(task.reminder.interval), zone)
        let updated = bumped(occ) {
            if occ.status == .IN_PROGRESS { $0.status = .OPEN }
            $0.nextReminderAt = next; $0.nextReminderIsOverride = false; $0.snoozeCount += 1
            $0.firstReminderAt = occ.firstReminderAt ?? now; $0.lastDeferredAt = now
        }
        return Transition(updated, [event(occ, .SNOOZED, now, "Later: \(ReminderEngine.human(task.reminder.interval))", next: next)])
    }

    public func skipAheadTarget(_ task: SlipTask, _ now: Instant, _ zone: ZoneId, _ target: SkipTarget? = nil) -> Instant {
        let today = now.atZone(zone).date
        switch target ?? settings.skipAhead.targetFor(task.reminder.interval) {
        case .tomorrowMorning: return waking.startOn(today.plusDays(1), zone)
        case .hours(let h): return align(task, now.plus(.ofHours(h)), zone)
        case .days(let d): return waking.startOn(today.plusDays(Int(d)), zone)
        }
    }

    /// "Skip ahead": a deliberate larger postponement. Tracked separately from snoozes.
    public func skipAhead(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId, _ target: SkipTarget? = nil) throws -> Transition {
        try requireActive(occ)
        // The usual target must never bring the reminder closer: if it is earlier than the one already
        // planned, go to the morning after the planned one – unless that passes a deadline the planned
        // reminder was still ahead of; then the planned one stays. A target the person picked is used as picked.
        var next = skipAheadTarget(task, now, zone, target)
        let due = dueInstant(task, occ, zone)
        if target == nil, let planned = occ.nextReminderAt, next < planned {
            let after = waking.startOn(planned.atZone(zone).date.plusDays(1), zone)
            if let due, planned <= due, after > due { next = planned } else { next = after }
        }
        let pastDue = due.map { next > $0 } ?? false
        let updated = bumped(occ) {
            if occ.status == .IN_PROGRESS { $0.status = .OPEN }
            $0.nextReminderAt = next; $0.nextReminderIsOverride = false; $0.skipAheadCount += 1
            $0.firstReminderAt = occ.firstReminderAt ?? now; $0.lastDeferredAt = now
        }
        let note = pastDue ? " (after the due time – deadline unchanged)" : ""
        return Transition(updated, [event(occ, .SKIPPED_AHEAD, now, "Skip ahead\(note)", next: next)])
    }

    /// Holds a due reminder until `until` (e.g. the end of a calendar event). Not the user's deferral:
    /// Later/Skip counts and the deadline are untouched.
    public func holdUntil(_ occ: Occurrence, _ until: Instant, _ now: Instant, _ reason: String) throws -> Transition {
        try requireActive(occ)
        return Transition(bumped(occ) { $0.nextReminderAt = until }, [event(occ, .DEFERRED_BY_QUIET_HOURS, now, reason, next: until)])
    }

    /// End-of-day carry-over: the next reminder moves to tomorrow's first waking minute; the deadline stays.
    public func carryToTomorrow(_ occ: Occurrence, _ now: Instant, _ zone: ZoneId) throws -> Transition {
        try requireActive(occ)
        let at = waking.startOn(now.atZone(zone).date.plusDays(1), zone)
        let updated = bumped(occ) { $0.nextReminderAt = at; $0.nextReminderIsOverride = false }
        return Transition(updated, [event(occ, .DEFERRED_BY_QUIET_HOURS, now, "Carried to tomorrow morning", next: at)])
    }

    /// User picked an exact time for the next reminder. One-shot: the normal cadence resumes afterwards.
    public func overrideNextReminder(_ occ: Occurrence, _ at: Instant, _ now: Instant) throws -> Transition {
        try requireActive(occ)
        let updated = bumped(occ) { $0.nextReminderAt = at; $0.nextReminderIsOverride = true; $0.lastDeferredAt = now }
        return Transition(updated, [event(occ, .OVERRIDE_SET, now, next: at)])
    }

    /// "I'll do it now". Reminders pause until a gentle check-in.
    public func start(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId) throws -> Transition {
        try requireActive(occ)
        if occ.status == .AI_WORKING { throw IllegalTransition("AI is working on this task") }
        let next = align(task, now.plus(settings.inProgressCheckIn), zone)
        let updated = bumped(occ) {
            $0.status = .IN_PROGRESS; $0.assignee = .USER; $0.startedAt = now
            $0.nextReminderAt = next; $0.nextReminderIsOverride = false
        }
        return Transition(updated, [event(occ, .STARTED, now, next: next)])
    }

    /// Done (directly, or from in-progress). For recurring tasks this creates only the *next* occurrence.
    public func complete(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId, detail: String? = nil) throws -> Transition {
        try requireActive(occ)
        let updated = bumped(occ) {
            $0.status = .DONE; $0.completedAt = now; $0.nextReminderAt = nil
            $0.nextReminderIsOverride = false; $0.activeJobId = nil
        }
        var events = [event(occ, .COMPLETED, now, detail)]
        let next = nextOccurrenceAfter(task, occ, now, zone)
        if let next { events.append(event(next, .CREATED, now, "Next occurrence", next: next.nextReminderAt)) }
        return Transition(updated, events, next)
    }

    public func cancel(_ occ: Occurrence, _ now: Instant) throws -> Transition {
        try requireActive(occ)
        return Transition(bumped(occ) { $0.status = .CANCELLED; $0.nextReminderAt = nil }, [event(occ, .CANCELLED, now)])
    }

    /// Undo restores the exact previous snapshot (with a newer version so stale writers lose).
    public func undo(previous: Occurrence, current: Occurrence, _ now: Instant, what: String) -> Transition {
        let restored = previous.with { $0.version = current.version + 1 }
        return Transition(restored, [event(current, .UNDONE, now, "Undo: \(what)", next: restored.nextReminderAt)])
    }

    /// Change the reminder frequency. Re-times the next reminder unless the user set an explicit override.
    public func changeInterval(_ task: SlipTask, _ occ: Occurrence, _ newPolicy: ReminderPolicy, _ now: Instant, _ zone: ZoneId) -> (SlipTask, Transition) {
        let newTask = task.with { $0.reminder = newPolicy }
        let next = occ.nextReminderIsOverride || occ.status.isTerminal ? occ.nextReminderAt : align(newTask, now.plus(newPolicy.interval), zone)
        let updated = bumped(occ) { $0.nextReminderAt = next }
        return (newTask, Transition(updated, [event(occ, .REMINDER_INTERVAL_CHANGED, now, ReminderEngine.human(newPolicy.interval), next: next)]))
    }

    // MARK: AI delegation

    public func delegateToAi(_ occ: Occurrence, jobId: String, _ now: Instant) throws -> Transition {
        try requireActive(occ)
        let updated = bumped(occ) {
            $0.status = .AI_WORKING; $0.assignee = .AI; $0.activeJobId = jobId
            $0.nextReminderAt = nil; $0.nextReminderIsOverride = false
        }
        return Transition(updated, [event(occ, .DELEGATED_TO_AI, now, jobId)])
    }

    /// The agent needs the user: hand the task back with an immediate reminder.
    public func aiNeedsInput(_ occ: Occurrence, _ now: Instant, question: String) -> Transition {
        Transition(bumped(occ) { $0.status = .OPEN; $0.nextReminderAt = now }, [event(occ, .AI_NEEDS_INPUT, now, question, next: now)])
    }

    /// Agent failed or was cancelled: the task returns to the user and ordinary reminders resume.
    public func aiStopped(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId, failed: Bool, reason: String) -> Transition {
        let next = align(task, now.plus(.ofMinutes(1)), zone)
        let updated = bumped(occ) { $0.status = .OPEN; $0.assignee = .USER; $0.activeJobId = nil; $0.nextReminderAt = next }
        return Transition(updated, [event(occ, failed ? .AI_FAILED : .AI_CANCELLED, now, reason, next: next)])
    }

    // MARK: recurrence

    /// Next occurrence after `occ` is resolved, never in the past and never duplicating an existing date.
    public func nextOccurrenceAfter(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId) -> Occurrence? {
        guard let rule = task.recurrence?.value else { return nil }
        let today = now.atZone(zone).date
        let after = occ.occurrenceDate ?? today.minusDays(1)
        let date = RecurrenceCalculator.firstOnOrAfter(rule, max(after.plusDays(1), today))
        var base = Occurrence(id: ids(), taskId: task.id, sequence: occ.sequence + 1, occurrenceDate: date)
        base.nextReminderAt = firstReminderFor(task, base, now, zone)
        return base
    }

    /// Missed-occurrence handling (idempotent; run on every tick and app start).
    /// ROLL_FORWARD: once a later occurrence date has arrived, the open one is closed as MISSED and a single
    /// new occurrence is created for the most recent date – skipped dates are counted in one MISSED event.
    /// KEEP_UNTIL_DONE: nothing happens; the open occurrence keeps reminding.
    public func rollForwardIfMissed(_ task: SlipTask, _ open: Occurrence, _ now: Instant, _ zone: ZoneId) -> Transition? {
        guard let rule = task.recurrence?.value, rule.missedPolicy != .KEEP_UNTIL_DONE else { return nil }
        if open.status.isTerminal || open.status == .AI_WORKING || open.status == .IN_PROGRESS { return nil }
        guard let date = open.occurrenceDate else { return nil }
        let today = now.atZone(zone).date
        var latest: LocalDate?, skipped = 0
        var d = RecurrenceCalculator.nextAfter(rule, date)
        while d <= today {
            if latest != nil { skipped += 1 }
            latest = d
            let n = RecurrenceCalculator.nextAfter(rule, d)
            if n <= d { break } // a rule that cannot advance must not loop forever
            d = n
        }
        guard let latest else { return nil }
        let missed = bumped(open) { $0.status = .MISSED; $0.nextReminderAt = nil }
        var created = Occurrence(id: ids(), taskId: task.id, sequence: open.sequence + 1 + skipped, occurrenceDate: latest)
        created.nextReminderAt = firstReminderFor(task, created, now, zone)
        let detail = skipped == 0 ? "Missed \(date)" : "Missed \(date) and \(skipped) later occurrence(s)"
        return Transition(missed, [event(open, .MISSED, now, detail), event(created, .CREATED, now, "Next occurrence", next: created.nextReminderAt)], created)
    }

    /// After a time-zone change: keep absolute instants but push any reminder that now lands in quiet hours.
    public func realignForZone(_ task: SlipTask, _ occ: Occurrence, _ zone: ZoneId) -> Occurrence {
        guard let next = occ.nextReminderAt, !occ.nextReminderIsOverride, task.reminder.respectQuietHours else { return occ }
        let aligned = waking.nextAwake(next, zone)
        return aligned == next ? occ : bumped(occ) { $0.nextReminderAt = aligned }
    }

    public static func human(_ d: Duration) -> String {
        if d.toDays >= 1, d.toHours % 24 == 0 { return d.toDays == 1 ? "1 day" : "\(d.toDays) days" }
        if d.toHours >= 1, d.toMinutes % 60 == 0 { return d.toHours == 1 ? "1 hour" : "\(d.toHours) hours" }
        return "\(d.toMinutes) min"
    }
}
