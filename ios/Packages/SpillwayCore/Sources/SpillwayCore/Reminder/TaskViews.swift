// Port of core/reminder/TaskViews.kt and NotificationPlanner.kt.

public enum TaskView: Sendable { case TODAY, UPCOMING, RECURRING, IN_PROGRESS, AI_JOBS, COMPLETED }

/// Assigns occurrences to the app's list views. One occurrence can appear in at most one primary view.
public struct TaskViews {
    let engine: ReminderEngine
    public init(_ engine: ReminderEngine) { self.engine = engine }

    public func viewOf(_ task: SlipTask, _ occ: Occurrence, _ now: Instant, _ zone: ZoneId) -> TaskView? {
        switch occ.status {
        case .DONE: return .COMPLETED
        case .MISSED, .CANCELLED: return nil
        case .IN_PROGRESS: return .IN_PROGRESS
        case .AI_WORKING: return .AI_JOBS
        case .OPEN:
            if occ.assignee == .AI { return .AI_JOBS }
            let endOfToday = now.atZone(zone).date.plusDays(1).atStartOfDay(zone).instant
            let due = engine.dueInstant(task, occ, zone), reminder = occ.nextReminderAt
            let today = (due.map { $0 <= endOfToday } ?? false) || (reminder.map { $0 < endOfToday } ?? false) || (due == nil && reminder == nil)
            return today ? .TODAY : task.recurrence != nil ? .RECURRING : .UPCOMING
        }
    }

    /// The queue of due cards, most pressing first.
    public func dueQueue(_ items: [(SlipTask, Occurrence)], _ now: Instant) -> [(SlipTask, Occurrence)] {
        items.filter { engine.isDue($0.1, now) }.sorted { ($0.1.nextReminderAt ?? .max) < ($1.1.nextReminderAt ?? .max) }
    }
}

extension Instant {
    /// Sorts "no time" last.
    public static let max = Instant(epochMilli: .max)
    public static let epoch = Instant(epochMilli: 0)
}

public struct DueItem: Hashable, Sendable {
    public var task: SlipTask
    public var occurrence: Occurrence
    public var dueAt: Instant?
    public init(_ task: SlipTask, _ occurrence: Occurrence, _ dueAt: Instant?) { self.task = task; self.occurrence = occurrence; self.dueAt = dueAt }
}

/// What to post for one batch of due reminders.
public struct NotificationPlan: Sendable {
    /// Shown as individual notifications with actions (Start now / Later / Skip ahead / Done).
    public var individual: [DueItem]
    /// Folded into the group summary ("+N more – open the queue").
    public var summarised: [DueItem]
    /// Whether this batch may make a sound.
    public var audible: Bool
    /// Ring like an alarm until answered. Never capped or silenced.
    public var alarms: [DueItem] = []
    /// Occurrence ids in `individual` that drop down as a banner with sound, whatever `audible` says.
    public var popups: Set<String> = []
    /// Occurrence ids pushed back so often that this notice asks whether to split, drop or hand them off (once).
    public var stuck: Set<String> = []

    public var isEmpty: Bool { individual.isEmpty && summarised.isEmpty && alarms.isEmpty }
    /// Something in this batch made a sound.
    public var alerted: Bool { audible || !alarms.isEmpty || !popups.isEmpty }
}

/// Prevents notification floods: caps individual notifications and rate-limits audible alerts.
public enum NotificationPlanner {
    public static func plan(_ items: [DueItem], now: Instant, lastAudibleAt: Instant?, settings: ReminderSettings) -> NotificationPlan {
        func style(_ i: DueItem) -> AlertStyle { settings.alertFor(i.task, dueAt: i.dueAt, now: now) }
        let alarms = items.filter { style($0) == .ALARM }
        let rest = items.filter { style($0) != .ALARM }
        // Pop-ups first, then high urgency, then by due time, then by reminder time. Index keeps the sort stable.
        let sorted = rest.enumerated().sorted { a, b in
            let ka = (style(a.element) == .POPUP ? 0 : 1, a.element.task.urgency.value == .HIGH ? 0 : 1, a.element.dueAt ?? .max, a.element.occurrence.nextReminderAt ?? .max, a.offset)
            let kb = (style(b.element) == .POPUP ? 0 : 1, b.element.task.urgency.value == .HIGH ? 0 : 1, b.element.dueAt ?? .max, b.element.occurrence.nextReminderAt ?? .max, b.offset)
            return ka < kb
        }.map(\.element)
        let n = max(settings.maxIndividualNotifications, 1)
        let audible = !rest.isEmpty && (lastAudibleAt.map { $0.plus(settings.minAudibleGap) <= now } ?? true)
        let individual = Array(sorted.prefix(n))
        let popups = Set(individual.filter { style($0) == .POPUP }.map(\.occurrence.id))
        let stuck = Set((individual + alarms).filter {
            $0.occurrence.stuckPromptedAt == nil && $0.occurrence.snoozeCount + $0.occurrence.skipAheadCount >= settings.stuckAfter
        }.map(\.occurrence.id))
        return NotificationPlan(individual: individual, summarised: Array(sorted.dropFirst(n)), audible: audible, alarms: alarms, popups: popups, stuck: stuck)
    }
}
