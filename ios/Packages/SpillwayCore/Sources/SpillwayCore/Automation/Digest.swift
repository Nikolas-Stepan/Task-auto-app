// Port of core/automation/Digest.kt.

/// One slip as the daily and weekly summaries see it.
public struct DigestItem: Hashable, Sendable {
    public let title: String, dueAt: Instant?, overdue: Bool, today: Bool
    /// Later + Skip ahead presses on the current occurrence.
    public let pushedBack: Int
    public init(_ title: String, _ dueAt: Instant?, overdue: Bool, today: Bool, pushedBack: Int) {
        self.title = title; self.dueAt = dueAt; self.overdue = overdue; self.today = today; self.pushedBack = pushedBack
    }
}

public struct DigestText: Hashable, Sendable { public let title: String, body: String, lines: [String] }

/// Text for the morning briefing, the end-of-day carry-over and the Sunday review.
public enum Digest {
    static func list(_ titles: [String], max: Int = 3) -> String {
        titles.count <= max ? titles.joined(separator: ", ") : titles.prefix(max).joined(separator: ", ") + " +\(titles.count - max) more"
    }

    public static func morning(_ items: [DigestItem], timeOf: (Instant) -> String) -> DigestText? {
        let overdue = items.filter(\.overdue)
        let today = items.enumerated().filter { $0.element.today && !$0.element.overdue }
            .sorted { ($0.element.dueAt ?? .max, $0.offset) < ($1.element.dueAt ?? .max, $1.offset) }.map(\.element)
        if overdue.isEmpty && today.isEmpty { return nil }
        let title = [today.isEmpty ? nil : "\(today.count) today", overdue.isEmpty ? nil : "\(overdue.count) overdue"].compactMap { $0 }.joined(separator: " · ")
        let body: String
        if let first = today.first(where: { $0.dueAt != nil }), let at = first.dueAt { body = "First: \(first.title) at \(timeOf(at))" }
        else { body = list((overdue + today).map(\.title)) }
        let lines = overdue.map { "Overdue · \($0.title)" } + today.map { s in s.dueAt.map { "\(timeOf($0)) · \(s.title)" } ?? s.title }
        return DigestText(title: "Good morning – \(title)", body: body, lines: lines)
    }

    public static func carryOver(_ moved: [String]) -> DigestText? {
        if moved.isEmpty { return nil }
        return DigestText(title: "Carried to tomorrow morning: \(moved.count)", body: list(moved) + ". Reminders stop for tonight; deadlines are unchanged.", lines: moved)
    }

    /// `stuckAfter`: pushed back this many times counts as stuck.
    public static func weekly(done: Int, added: Int, open: [DigestItem], stuckAfter: Int) -> DigestText {
        let stuck = open.enumerated().filter { $0.element.pushedBack >= stuckAfter }
            .sorted { ($1.element.pushedBack, $0.offset) < ($0.element.pushedBack, $1.offset) }.map(\.element)
        let overdue = open.filter(\.overdue)
        var parts = [String]()
        if !overdue.isEmpty { parts.append("\(overdue.count) overdue") }
        if !stuck.isEmpty { parts.append("\(stuck.count) keep getting pushed back – drop or hand off: \(list(stuck.map(\.title), max: 2))") }
        if parts.isEmpty { parts.append("\(open.count) still open. Nothing stuck.") }
        let lines = stuck.map { "Pushed back \($0.pushedBack)× · \($0.title)" } + overdue.filter { !stuck.contains($0) }.map { "Overdue · \($0.title)" }
        return DigestText(title: "This week: \(done) done, \(added) added", body: parts.joined(separator: ". "), lines: lines)
    }
}
