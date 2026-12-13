import Foundation
import RelayDesign
import SpillwayCore
import WidgetKit
import SwiftUI

enum Tab: Hashable { case desk, schedule, dispatch, archive }

enum Route: Hashable {
    case capture
    case review
    case occurrence(String)
    case settings
    case search
    case models
    case providers
    case job(String)
    case delegate(String)
}

/// A stamp shown on a slip for a moment after an action.
struct SlipStamp: Equatable {
    var text: String
    var tone: Tone
}

struct RepeatOffer: Identifiable {
    let task: SlipTask
    let suggestion: RepeatDetector.Suggestion
    var id: String { task.id }
}

/// A short message above the bottom bar, with Undo when the action can be taken back.
struct Toast: Identifiable {
    let id = UUID()
    var message: String
    var undo: (() -> Void)?
}

/// The app's object graph and the state every screen reads.
@MainActor
final class AppModel: ObservableObject {
    let settingsStore: SettingsStore
    let tasks: TaskRepository
    let reminders = Reminders()
    let calendar = CalendarBusy()
    private(set) lazy var routines = Routines(self)
    private(set) lazy var models = ModelManager(settingsStore)
    /// nil when storage could not be opened; AI jobs need it.
    private let rows: RowStore?
    private(set) lazy var dispatch = Dispatch(rows, self)
    static let uiTest = ProcessInfo.processInfo.arguments.contains("-uitest")

    @Published var settings: AppSettings
    @Published var items: [TaskItem] = []
    @Published var captures: [CaptureRecord] = []
    @Published var now = Instant.now()
    @Published var tab = Tab.desk
    @Published var path: [Route] = []
    @Published var toast: Toast?
    /// Stamps currently shown, by occurrence id.
    @Published var stamps: [String: SlipStamp] = [:]
    /// Slips that have left their list but stay on screen until their stamp has been seen.
    @Published var ghosts: [String: TaskItem] = [:]
    /// Something went wrong reading or writing the database; shown once at the top of the Desk.
    @Published var storageProblem: String?
    /// The user refused notifications: slips still work, but nothing can remind them.
    @Published var noticesDenied = false
    /// "You add this every week – make it repeat?" Offered once per task, on the Desk.
    @Published var repeatOffers: [RepeatOffer] = []

    var zone: ZoneId { .systemDefault }

    init() {
        let kv: KeyValueStore = Self.uiTest ? InMemoryKeyValueStore() : UserDefaultsStore(suite: "group.app.spillway")
        settingsStore = SettingsStore(kv)
        settings = settingsStore.current
        let store: TaskStore
        var problem: String?
        var opened: RowStore?
        do {
            let db = try RowStore(path: Self.uiTest ? NSTemporaryDirectory() + UUID().uuidString + ".db" : Self.databasePath())
            opened = db
            store = SQLiteTaskStore(db)
        } catch {
            // Keeps the app usable for this session; the Desk says nothing will be kept.
            store = InMemoryTaskStore()
            problem = "Spillway couldn't open its storage, so slips from this session won't be kept. \(error)"
        }
        rows = opened
        tasks = TaskRepository(store, settingsStore)
        storageProblem = problem
        Format.uses24h = !(DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: .current) ?? "").contains("a")
        settingsStore.onChange = { [weak self] s in Task { @MainActor in self?.apply(s) } }
        tasks.onChanged = { [weak self] in Task { @MainActor in self?.tick() } }
        tasks.busyUntil = { [calendar] in calendar.busyUntil($0) }
        apply(settings)
        reminders.attach(self)
        tick()
        dispatch.resumeRunnable()
    }

    /// The App Group container, so the widget and share extension see the same slips.
    private static func databasePath() -> String { Shared.databasePath() }

    /// Links from the widgets: spillway://capture and spillway://slip/<id>.
    func handle(_ url: URL) {
        guard url.scheme == "spillway" else { return }
        path = []; tab = .desk
        if url.host == "capture" { open(.capture) }
        else if url.host == "slip", let id = url.pathComponents.last, items.contains(where: { $0.occurrence.id == id }) { open(.occurrence(id)) }
    }

    private func apply(_ s: AppSettings) {
        settings = s
        RelayHaptics.enabled = s.haptics
    }

    func update(_ change: (inout AppSettings) -> Void) { settingsStore.update(change) }

    func refresh() {
        now = Instant.now()
        do {
            items = try tasks.items()
            captures = try tasks.captures()
        } catch { storageProblem = "Spillway couldn't read its storage. \(error)" }
    }

    /// Records reminders that have come due, refreshes the lists and re-plans the notices handed to iOS.
    func tick() {
        _ = try? tasks.processDue()
        refresh()
        let upcoming = (try? tasks.upcomingReminders()) ?? []
        reminders.schedule(PendingPlanner.plan(upcoming, now: .now(), zone: zone, settings: settings.reminders), settings: settings.reminders, zone: zone)
        routines.run()
        if !Self.uiTest, DeskSnapshot.build(items, now: now, zone: zone).save() { WidgetCenter.shared.reloadAllTimelines() }
        // One encrypted backup a day, made the first time the app runs that day.
        if settings.automation.dailyBackup, !items.isEmpty, !Self.uiTest,
           Backups.lastBackupAt.map({ !Calendar.current.isDateInToday($0) }) ?? true {
            _ = try? Backups.backupNow(tasks, zone: zone)
        }
        Task { noticesDenied = await reminders.status() == .denied }
    }

    /// Asked the first time slips are filed, when it is clear what the notices are for.
    func askForNotices() {
        guard !Self.uiTest else { return }
        Task { await reminders.requestPermission(); tick() }
    }

    func open(_ route: Route) { path.append(route) }
    func goPrimary(_ tab: Tab) { path.removeAll(); self.tab = tab }

    // MARK: slip actions – the result is visible before the list rearranges, and every action offers Undo.

    private var hold: Double { settings.reduceMotion ? 0.7 : 1.1 }

    func done(_ item: TaskItem) { perform(item, .done, stamp: { _ in SlipStamp(text: "Done", tone: .completion) }) }
    func start(_ item: TaskItem) { perform(item, .start, stamp: { _ in nil }) }
    func later(_ item: TaskItem) { perform(item, .later, stamp: redeliver) }
    func skipAhead(_ item: TaskItem, _ target: SkipTarget? = nil) { perform(item, .skipAhead(target), stamp: redeliver) }
    func remindAt(_ item: TaskItem, _ at: Instant) { perform(item, .overrideNext(at), stamp: redeliver) }
    func remove(_ item: TaskItem) { perform(item, .cancel, stamp: { _ in nil }) }

    private func redeliver(_ r: ActResult) -> SlipStamp? {
        SlipStamp(text: r.occurrence.nextReminderAt.map { "Redeliver " + Format.whenShort($0, Instant.now(), zone) } ?? "Deferred", tone: .deferred)
    }

    private func perform(_ item: TaskItem, _ action: TaskAction, stamp: (ActResult) -> SlipStamp?) {
        let id = item.occurrence.id
        guard let result = try? tasks.act(id, action) else {
            RelayHaptics.reject()
            toast = Toast(message: "That slip changed meanwhile – nothing was done.")
            refresh()
            return
        }
        RelayHaptics.confirm()
        reminders.clear(id)
        if let s = stamp(result) {
            ghosts[id] = item; stamps[id] = s // the slip as it was, so the stamp lands where it sat
            Task { [weak self, hold] in
                try? await Task.sleep(nanoseconds: UInt64(hold * 1_000_000_000))
                self?.clear(id)
            }
        }
        refresh()
        show("\(item.task.title) – \(tr(result.message))", undo: result.undo.map { u in { [weak self] in
            self?.clear(id)
            _ = try? self?.tasks.act(id, .undo(u))
            self?.refresh()
        } })
    }

    private func clear(_ id: String) { stamps[id] = nil; ghosts[id] = nil }

    func show(_ message: String, undo: (() -> Void)? = nil) {
        let t = Toast(message: message, undo: undo)
        toast = t
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: (undo == nil ? 3 : 10) * 1_000_000_000)
            if self?.toast?.id == t.id { self?.toast = nil }
        }
    }

    /// Live slips plus the ones that just left `belongs`' list, so they stay in place while their stamp shows.
    func withGhosts(_ belongs: (TaskItem) -> Bool) -> [TaskItem] {
        let live = items.filter { ghosts[$0.occurrence.id] == nil && belongs($0) }
        return live + ghosts.values
    }
}

extension Provenance {
    var origin: Origin {
        switch self {
        case .USER_STATED: return .stated
        case .USER_EDITED: return .setByYou
        case .AI_SUGGESTED: return .suggested
        case .DEFAULT: return .default
        }
    }
}

extension String {
    /// "EVERY_30_MIN" → "Every 30 min"
    var prettyEnum: String { lowercased().replacingOccurrences(of: "_", with: " ").capitalizedFirst }
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}

func alertLabel(_ a: AlertStyle) -> String {
    switch a {
    case .STANDARD: return "Notification"
    case .POPUP: return "Pop-up"
    case .ALARM: return "Alarm"
    }
}
