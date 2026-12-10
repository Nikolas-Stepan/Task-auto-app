/// iOS cannot run the app when a reminder comes due, so notices are scheduled ahead with the system. This decides
/// which ones: every open slip's next notice first, then follow-up notices at the slip's own rhythm, until the
/// system's limit on pending notifications is reached.
public enum PendingPlanner {
    public struct Shot: Hashable, Sendable {
        public let item: TaskItem
        public let at: Instant
        /// 0 = the next notice; 1… = a follow-up in case the earlier ones go unanswered.
        public let index: Int
        public var id: String { "\(item.occurrence.id)#\(index)" }
    }

    /// `items` must each have a next reminder (see `TaskRepository.upcomingReminders`). A reminder already past
    /// is sent a few seconds from `now`. Follow-ups stay inside waking hours unless the slip ignores them.
    public static func plan(_ items: [TaskItem], now: Instant, zone: ZoneId, settings: ReminderSettings, cap: Int = 48, followUps: Int = 2) -> [Shot] {
        let soonest = items.sorted { ($0.occurrence.nextReminderAt ?? .max) < ($1.occurrence.nextReminderAt ?? .max) }.prefix(cap)
        var shots = soonest.compactMap { i in i.occurrence.nextReminderAt.map { Shot(item: i, at: max($0, now.plusSeconds(5)), index: 0) } }
        guard followUps > 0 else { return shots }
        for k in 1...followUps {
            for first in shots where first.index == 0 {
                if shots.count >= cap { return shots.sorted { $0.at < $1.at } }
                let t = first.item.task, o = first.item.occurrence
                let interval = o.status == .IN_PROGRESS ? settings.inProgressCheckIn : t.reminder.interval
                let at = first.at.plus(Duration(seconds: interval.seconds * Int64(k)))
                if t.reminder.respectQuietHours && !settings.wakingHours.isAwake(at, zone) { continue }
                shots.append(Shot(item: first.item, at: at, index: k))
            }
        }
        return shots.sorted { $0.at < $1.at }
    }
}
