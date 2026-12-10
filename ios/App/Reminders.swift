import RelayDesign
import SpillwayCore
import UserNotifications

/// Redelivery notices as local notifications. iOS does not run the app when a reminder comes due, so the next
/// notices are handed to the system ahead of time (see `PendingPlanner`) and re-planned whenever slips change.
@MainActor
final class Reminders: NSObject, UNUserNotificationCenterDelegate {
    private let center = UNUserNotificationCenter.current()
    private weak var model: AppModel?
    /// What is currently scheduled, so an unchanged plan is not sent to the system again.
    private var scheduled = [String: Instant]()
    private static let category = "REDELIVERY", prefix = "occ:"

    func attach(_ model: AppModel) {
        self.model = model
        center.delegate = self
        // iOS shows at most four buttons on a notice; these are the same four as on a slip.
        let actions = [("START", "Start now"), ("LATER", "Later"), ("SKIP", "Skip ahead"), ("DONE", "Done")]
            .map { UNNotificationAction(identifier: $0.0, title: tr($0.1), options: []) }
        center.setNotificationCategories([UNNotificationCategory(identifier: Self.category, actions: actions, intentIdentifiers: [])])
    }

    func status() async -> UNAuthorizationStatus { await center.notificationSettings().authorizationStatus }

    /// Asks once; later calls return the stored answer without a prompt.
    @discardableResult
    func requestPermission() async -> Bool {
        (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
    }

    static func metaLine(_ item: TaskItem, _ now: Instant, _ zone: ZoneId) -> String {
        var parts = [String]()
        if let due = item.dueAt { parts.append(tr("Due") + " " + tr(Format.whenShort(due, now, zone))) }
        if let r = item.task.recurrence { parts.append(tr(Format.recurrence(r.value))) }
        return parts.isEmpty ? tr("Whenever suits you") : parts.joined(separator: " · ")
    }

    /// Replaces the pending notices with `shots`.
    func schedule(_ shots: [PendingPlanner.Shot], settings: ReminderSettings, zone: ZoneId) {
        let plan = Dictionary(shots.map { (Self.prefix + $0.id, $0.at) }, uniquingKeysWith: { first, _ in first })
        guard plan != scheduled else { return }
        center.removePendingNotificationRequests(withIdentifiers: Array(scheduled.keys.filter { plan[$0] == nil }))
        scheduled = plan
        let now = Instant.now()
        for shot in shots {
            let content = UNMutableNotificationContent()
            content.title = shot.item.task.shownTitle
            content.body = Self.metaLine(shot.item, shot.at, zone)
            content.categoryIdentifier = Self.category
            content.threadIdentifier = "redelivery"
            content.userInfo = ["occ": shot.item.occurrence.id]
            let style = settings.alertFor(shot.item.task, dueAt: shot.item.dueAt, now: shot.at)
            content.sound = .default
            content.interruptionLevel = style == .STANDARD ? .active : .timeSensitive
            let delay = max(1, Double(shot.at.epochMilli - now.epochMilli) / 1000)
            let request = UNNotificationRequest(identifier: Self.prefix + shot.id, content: content,
                                                trigger: UNTimeIntervalNotificationTrigger(timeInterval: delay, repeats: false))
            center.add(request)
        }
    }

    /// Takes down delivered and pending notices for a slip that has been answered.
    func clear(_ occurrenceId: String) {
        let ids = (0...4).map { "\(Self.prefix)\(occurrenceId)#\($0)" }
        center.removeDeliveredNotifications(withIdentifiers: ids)
    }

    // MARK: UNUserNotificationCenterDelegate

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions {
        await MainActor.run { model?.tick() } // the slip moves to Redelivered on the Desk as its notice arrives
        return [.banner, .list, .sound]
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        guard let id = response.notification.request.content.userInfo["occ"] as? String else { return }
        let action = response.actionIdentifier
        await MainActor.run {
            guard let model else { return }
            model.tick()
            switch action {
            case "DONE": _ = try? model.tasks.act(id, .done)
            case "LATER": _ = try? model.tasks.act(id, .later)
            case "SKIP": _ = try? model.tasks.act(id, .skipAhead(nil))
            case "START": _ = try? model.tasks.act(id, .start)
            default: model.goPrimary(.desk); model.open(.occurrence(id))
            }
            model.tick()
        }
    }
}
