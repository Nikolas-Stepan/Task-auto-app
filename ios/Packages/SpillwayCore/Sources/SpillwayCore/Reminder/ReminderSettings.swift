// Port of core/reminder/ReminderSettings.kt.

/// Where a "Skip ahead" lands. User-customisable per interval bracket.
public enum SkipTarget: Codable, Hashable, Sendable {
    /// Start of tomorrow's waking window.
    case tomorrowMorning
    case hours(Int64)
    /// N days later, at the start of the waking window.
    case days(Int64)
}

public struct SkipAheadPresets: Codable, Hashable, With, Sendable {
    /// Reminder intervals shorter than a day (30 min, hourly, 3 h). Default: tomorrow morning.
    public var subDaily: SkipTarget
    /// Daily-ish intervals (1 day up to < 1 week). Default: three days later.
    public var daily: SkipTarget
    /// Weekly or longer intervals. Default: one week later.
    public var weeklyOrLonger: SkipTarget
    public init(subDaily: SkipTarget = .tomorrowMorning, daily: SkipTarget = .days(3), weeklyOrLonger: SkipTarget = .days(7)) {
        self.subDaily = subDaily; self.daily = daily; self.weeklyOrLonger = weeklyOrLonger
    }
    public func targetFor(_ interval: Duration) -> SkipTarget {
        interval < .ofDays(1) ? subDaily : interval < .ofDays(7) ? daily : weeklyOrLonger
    }
}

public struct ReminderSettings: Codable, Hashable, With, Sendable {
    public var wakingHours = WakingHours()
    public var skipAhead = SkipAheadPresets()
    /// After "I'll do it now", check back after this long.
    public var inProgressCheckIn = Duration.ofMinutes(60)
    /// Remind this long before a deadline that has a specific time.
    public var leadBeforeTimedDeadline = Duration.ofMinutes(15)
    public var dueTodayPreset = ReminderPreset.EVERY_30_MIN
    public var datedPreset = ReminderPreset.HOURLY
    public var undatedPreset = ReminderPreset.DAILY
    /// Never make an audible alert more often than this; later ones are delivered silently into the group.
    public var minAudibleGap = Duration.ofMinutes(10)
    /// Reminders due within this window are delivered together in one batch.
    public var batchWindow = Duration.ofMinutes(2)
    /// At most this many individual notifications; the rest are summarised.
    public var maxIndividualNotifications = 3
    /// How ordinary reminders interrupt.
    public var alertStyle = AlertStyle.STANDARD
    /// How reminders for high-urgency tasks interrupt.
    public var urgentAlertStyle = AlertStyle.POPUP
    /// An alarm rings for at most this long, then stays as a silent notice.
    public var alarmRingFor = Duration.ofMinutes(2)
    /// Tasks with a set time get louder as it approaches: pop-up in the last 3 hours, alarm in the last hour.
    public var escalateNearDeadline = true
    /// After this many Later / Skip ahead presses a slip counts as stuck (one prompt, weekly review).
    public var stuckAfter = 5

    public init() {}

    /// Settings saved by an older build may lack newer keys: every key falls back to its default.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self), d = ReminderSettings()
        wakingHours = try c.value(.wakingHours, default: d.wakingHours)
        skipAhead = try c.value(.skipAhead, default: d.skipAhead)
        inProgressCheckIn = try c.value(.inProgressCheckIn, default: d.inProgressCheckIn)
        leadBeforeTimedDeadline = try c.value(.leadBeforeTimedDeadline, default: d.leadBeforeTimedDeadline)
        dueTodayPreset = try c.value(.dueTodayPreset, default: d.dueTodayPreset)
        datedPreset = try c.value(.datedPreset, default: d.datedPreset)
        undatedPreset = try c.value(.undatedPreset, default: d.undatedPreset)
        minAudibleGap = try c.value(.minAudibleGap, default: d.minAudibleGap)
        batchWindow = try c.value(.batchWindow, default: d.batchWindow)
        maxIndividualNotifications = try c.value(.maxIndividualNotifications, default: d.maxIndividualNotifications)
        alertStyle = try c.value(.alertStyle, default: d.alertStyle)
        urgentAlertStyle = try c.value(.urgentAlertStyle, default: d.urgentAlertStyle)
        alarmRingFor = try c.value(.alarmRingFor, default: d.alarmRingFor)
        escalateNearDeadline = try c.value(.escalateNearDeadline, default: d.escalateNearDeadline)
        stuckAfter = try c.value(.stuckAfter, default: d.stuckAfter)
    }

    /// The task's own choice wins; otherwise the default for its urgency (never weaker than the ordinary
    /// style), raised as a timed deadline approaches.
    public func alertFor(_ task: SlipTask, dueAt: Instant? = nil, now: Instant? = nil) -> AlertStyle {
        if let own = task.reminder.alert { return own }
        let base = task.urgency.value == .HIGH ? max(alertStyle, urgentAlertStyle) : alertStyle
        let timed = task.deadline?.value.time != nil || task.recurrence?.value.time != nil
        guard escalateNearDeadline, timed, let dueAt, let now else { return base }
        let left = Duration.between(now, dueAt)
        let raised: AlertStyle =
            left.isNegative ? .POPUP // overdue: hard to miss, but no endless ringing
            : left <= .ofHours(1) ? .ALARM
            : left <= .ofHours(3) ? .POPUP
            : .STANDARD
        return max(base, raised)
    }
}
