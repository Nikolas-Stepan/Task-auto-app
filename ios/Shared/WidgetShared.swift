import Foundation
import SpillwayCore

/// What the app and its extensions (widgets, share sheet) have in common: where the slips are stored, a small
/// summary of the Desk for the widgets to draw, and the queue of text handed over from other apps.
enum Shared {
    static let group = "group.app.spillway"
    static var defaults: UserDefaults { UserDefaults(suiteName: group) ?? .standard }

    static func databasePath() -> String {
        let fm = FileManager.default
        let dir = fm.containerURL(forSecurityApplicationGroupIdentifier: group) ?? fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("spillway.db").path
    }

    // MARK: text handed over from the share sheet or a shortcut

    private static let pendingKey = "share.pending"

    static func queue(_ text: String) {
        let clean = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !clean.isEmpty else { return }
        defaults.set((defaults.stringArray(forKey: pendingKey) ?? []) + [clean], forKey: pendingKey)
    }

    /// Everything queued since the app last looked; empties the queue.
    static func takeQueued() -> [String] {
        let all = defaults.stringArray(forKey: pendingKey) ?? []
        if !all.isEmpty { defaults.removeObject(forKey: pendingKey) }
        return all
    }
}

/// The Desk as the widgets show it. Written by the app whenever slips change.
struct DeskSnapshot: Codable, Equatable {
    struct Row: Codable, Equatable, Identifiable {
        let id: String, title: String, meta: String
    }

    var rows: [Row] = []
    var open = 0

    private static let key = "widget.desk"

    static func load() -> DeskSnapshot {
        Shared.defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(DeskSnapshot.self, from: $0) } ?? DeskSnapshot()
    }

    /// Returns true when the stored summary changed (the widgets then need redrawing).
    @discardableResult
    func save() -> Bool {
        guard self != Self.load() else { return false }
        Shared.defaults.set(try? JSONEncoder().encode(self), forKey: Self.key)
        return true
    }

    /// Open slips that are the user's to do, the most pressing first.
    static func build(_ items: [TaskItem], now: Instant, zone: ZoneId) -> DeskSnapshot {
        let mine = items.filter { ($0.occurrence.status == .OPEN || $0.occurrence.status == .IN_PROGRESS) && $0.occurrence.assignee == .USER }
            .sorted { ($0.dueAt ?? $0.occurrence.nextReminderAt ?? .max) < ($1.dueAt ?? $1.occurrence.nextReminderAt ?? .max) }
        let rows = mine.prefix(8).map { i in
            Row(id: i.occurrence.id, title: i.task.shownTitle, meta: i.dueAt.map { "Due " + Format.whenShort($0, now, zone) } ?? "Whenever suits you")
        }
        return DeskSnapshot(rows: Array(rows), open: mine.count)
    }
}
