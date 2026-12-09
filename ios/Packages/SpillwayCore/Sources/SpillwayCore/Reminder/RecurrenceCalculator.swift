// Port of core/reminder/RecurrenceCalculator.kt.

/// Computes the local dates on which a recurring task occurs. Pure calendar math; no time zones involved.
public enum RecurrenceCalculator {
    static let dayNames = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]

    /// The first occurrence date that is on or after `from`.
    public static func firstOnOrAfter(_ rule: RecurrenceRule, _ from: LocalDate) -> LocalDate {
        var candidate = max(from, rule.startDate)
        // Bounded search: at most a few years of candidates for any sane rule.
        for _ in 0..<2000 {
            if matches(rule, candidate) { return candidate }
            candidate = candidate.plusDays(1)
        }
        // shortcut: a rule that never matches (e.g. byDays outside 1...7) repeats from the search start, not a crash.
        return max(from, rule.startDate)
    }

    /// The first occurrence date strictly after `date`.
    public static func nextAfter(_ rule: RecurrenceRule, _ date: LocalDate) -> LocalDate { firstOnOrAfter(rule, date.plusDays(1)) }

    public static func matches(_ rule: RecurrenceRule, _ date: LocalDate) -> Bool {
        if date < rule.startDate { return false }
        let interval = max(rule.interval, 1), start = rule.startDate
        switch rule.frequency {
        case .DAILY:
            return start.daysUntil(date) % interval == 0
        case .WEEKLY:
            let days = rule.byDays.isEmpty ? [start.dayOfWeek] : rule.byDays
            guard days.contains(date.dayOfWeek) else { return false }
            return start.previousOrSame(1).daysUntil(date.previousOrSame(1)) / 7 % interval == 0
        case .MONTHLY:
            let months = (date.year - start.year) * 12 + date.month - start.month
            guard months % interval == 0 else { return false }
            // Clamp the 31st to the last day of shorter months.
            return date.day == min(start.day, date.lengthOfMonth)
        case .YEARLY:
            guard (date.year - start.year) % interval == 0 else { return false }
            return date.month == start.month && date.day == min(start.day, date.lengthOfMonth)
        }
    }

    public static func describe(_ rule: RecurrenceRule) -> String {
        let every = rule.interval <= 1 ? "Every" : "Every \(rule.interval)"
        let base: String
        switch rule.frequency {
        case .DAILY: base = rule.interval <= 1 ? "Every day" : "\(every) days"
        case .WEEKLY:
            let days = (rule.byDays.isEmpty ? [rule.startDate.dayOfWeek] : rule.byDays).sorted()
                .filter { (1...7).contains($0) }.map { dayNames[$0 - 1] }.joined(separator: ", ")
            base = rule.interval <= 1 ? "Every \(days)" : "\(every) weeks on \(days)"
        case .MONTHLY: base = rule.interval <= 1 ? "Monthly on day \(rule.startDate.day)" : "\(every) months"
        case .YEARLY: base = "Yearly"
        }
        return rule.time.map { "\(base) at \($0)" } ?? base
    }
}
