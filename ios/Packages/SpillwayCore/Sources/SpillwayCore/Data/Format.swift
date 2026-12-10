// Port of app/data/Format.kt.

/// Calm, plain wording. No "overdue!!!", no red counters – just when things are.
/// The interface is English only, so dates are written in English too instead of mixing languages.
public enum Format {
    /// English wording, but the phone's own 12- or 24-hour habit (the app sets this at launch).
    public static var uses24h = true

    public static let dayFull = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
    public static let dayShort = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]
    public static let monthShort = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]

    private static func two(_ n: Int) -> String { n < 10 ? "0\(n)" : "\(n)" }

    public static func time(_ t: LocalTime) -> String {
        if uses24h { return "\(two(t.hour)):\(two(t.minute))" }
        let h = t.hour % 12 == 0 ? 12 : t.hour % 12
        return "\(h):\(two(t.minute)) \(t.hour < 12 ? "AM" : "PM")"
    }

    /// "Wed 10 Dec"
    public static func date(_ d: LocalDate) -> String { "\(dayShort[d.dayOfWeek - 1]) \(d.day) \(monthShort[d.month - 1])" }

    public static func whenShort(_ at: Instant, _ now: Instant, _ zone: ZoneId) -> String {
        let d = at.atZone(zone), today = now.atZone(zone).date
        let t = time(d.time)
        if d.date == today { return "today \(t)" }
        if d.date == today.plusDays(1) { return "tomorrow \(t)" }
        if d.date > today && d.date < today.plusDays(7) { return "\(dayFull[d.date.dayOfWeek - 1]) \(t)" }
        return "\(date(d.date)) \(t)"
    }

    public static func deadline(_ d: Deadline, _ today: LocalDate) -> String {
        func day(_ date: LocalDate) -> String {
            date == today ? "today" : date == today.plusDays(1) ? "tomorrow" : Format.date(date)
        }
        let range = d.endDate.map { " – \(day($0))" } ?? ""
        let at = d.time.map { " at \(time($0))" } ?? d.notBefore.map { " (from \(time($0)))" } ?? ""
        return "\(day(d.date))\(range)\(at)"
    }

    /// How long ago, as a whole phrase ("just now", "5 min ago").
    public static func ago(_ from: Instant, _ now: Instant) -> String {
        let d = Duration.between(from, now)
        if d.toMinutes < 1 { return "just now" }
        if d.toHours < 1 { return "\(d.toMinutes) min ago" }
        if d.toDays < 1 { return "\(d.toHours) h ago" }
        return "\(d.toDays) d ago"
    }

    public static func interval(_ d: Duration) -> String { "every " + ReminderEngine.human(d) }

    public static func recurrence(_ r: RecurrenceRule) -> String {
        if let phrase = r.phrase { return phrase }
        let n = r.interval == 1 ? "" : "\(r.interval) "
        switch r.frequency {
        case .DAILY: return r.interval == 1 ? "every day" : "every \(n)days"
        case .WEEKLY:
            let days = r.byDays.filter { (1...7).contains($0) }.map { dayShort[$0 - 1] }.joined(separator: ", ")
            return "every \(n)week" + (days.isEmpty ? "" : " on \(days)")
        case .MONTHLY: return "every \(n)month"
        case .YEARLY: return "every \(n)year"
        }
    }
}

public extension SlipTask {
    /// The title as lists show it: a shopping slip carries its progress, e.g. "Shopping (2/5)".
    var shownTitle: String { checklist.isEmpty ? title : "\(title) (\(checklist.filter(\.done).count)/\(checklist.count))" }
}
