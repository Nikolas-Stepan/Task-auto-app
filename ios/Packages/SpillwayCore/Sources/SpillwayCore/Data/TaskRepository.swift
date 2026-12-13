// Port of app/data/TaskRepository.kt. Storage is behind `TaskStore` (SQLite on the phone, memory in tests).
import Foundation

/// The original words, kept even after tasks are edited or deleted.
public struct CaptureRecord: Codable, Hashable, Identifiable, Sendable {
    public var id: String
    public var transcript: String
    public var editedTranscript: String?
    public var extractor: String
    public var sttEngine: String?
    public var createdAt: Instant
    public var notes: String?
    public init(id: String, transcript: String, editedTranscript: String? = nil, extractor: String, sttEngine: String? = nil, createdAt: Instant, notes: String? = nil) {
        self.id = id; self.transcript = transcript; self.editedTranscript = editedTranscript; self.extractor = extractor
        self.sttEngine = sttEngine; self.createdAt = createdAt; self.notes = notes
    }
}

/// Rows the repository needs. Implementations must make `transaction` atomic (all writes or none).
public protocol TaskStore: AnyObject {
    func transaction<T>(_ body: () throws -> T) throws -> T
    func upsertTask(_ t: SlipTask) throws
    func upsertOccurrence(_ o: Occurrence) throws
    func deleteOccurrence(_ id: String) throws
    func insertEvents(_ e: [TaskEvent]) throws
    func upsertCapture(_ c: CaptureRecord) throws
    func task(_ id: String) throws -> SlipTask?
    func allTasks() throws -> [SlipTask]
    func occurrence(_ id: String) throws -> Occurrence?
    func occurrencesFor(_ taskId: String) throws -> [Occurrence]
    /// OPEN, IN_PROGRESS and AI_WORKING.
    func activeOccurrences() throws -> [Occurrence]
    /// Active ones plus those completed at or after `completedSince`; nil = every occurrence.
    func occurrences(completedSince: Instant?) throws -> [Occurrence]
    /// Newest first; nil = every event.
    func events(taskId: String?) throws -> [TaskEvent]
    func capture(_ id: String) throws -> CaptureRecord?
    /// Newest first.
    func captures() throws -> [CaptureRecord]
}

public final class InMemoryTaskStore: TaskStore {
    private var tasks = [String: SlipTask](), occs = [String: Occurrence](), evts = [String: TaskEvent](), caps = [String: CaptureRecord]()
    public init() {}
    public func transaction<T>(_ body: () throws -> T) throws -> T {
        let saved = (tasks, occs, evts, caps)
        do { return try body() } catch { (tasks, occs, evts, caps) = saved; throw error }
    }
    public func upsertTask(_ t: SlipTask) { tasks[t.id] = t }
    public func upsertOccurrence(_ o: Occurrence) { occs[o.id] = o }
    public func deleteOccurrence(_ id: String) { occs[id] = nil }
    public func insertEvents(_ e: [TaskEvent]) { for x in e { evts[x.id] = x } }
    public func upsertCapture(_ c: CaptureRecord) { caps[c.id] = c }
    public func task(_ id: String) -> SlipTask? { tasks[id] }
    public func allTasks() -> [SlipTask] { Array(tasks.values) }
    public func occurrence(_ id: String) -> Occurrence? { occs[id] }
    public func occurrencesFor(_ taskId: String) -> [Occurrence] { occs.values.filter { $0.taskId == taskId } }
    public func activeOccurrences() -> [Occurrence] { occs.values.filter { !$0.status.isTerminal } }
    public func occurrences(completedSince: Instant?) -> [Occurrence] {
        guard let since = completedSince else { return Array(occs.values) }
        return occs.values.filter { !$0.status.isTerminal || ($0.completedAt.map { $0 >= since } ?? false) }
    }
    public func events(taskId: String?) -> [TaskEvent] {
        evts.values.filter { taskId == nil || $0.taskId == taskId }.sorted { $0.at > $1.at }
    }
    public func capture(_ id: String) -> CaptureRecord? { caps[id] }
    public func captures() -> [CaptureRecord] { caps.values.sorted { $0.createdAt > $1.createdAt } }
}

public struct TaskItem: Hashable, Identifiable, Sendable {
    public var task: SlipTask
    public var occurrence: Occurrence
    public var view: TaskView?
    public var dueAt: Instant?
    public var id: String { occurrence.id }
}

public enum TaskAction: Sendable {
    case start, later, skipAhead(SkipTarget?), done, cancel
    case overrideNext(Instant)
    case changeInterval(ReminderPolicy)
    case undo(Undo)

    /// Restores `previous` (the snapshot before an action) and removes what the action created.
    public struct Undo: Hashable, Sendable {
        public var previous: Occurrence
        public var createdOccurrenceId: String?
        public var label: String
        public var createdTaskId: String?
    }
}

public struct ActResult: Sendable {
    public var message: String
    public var undo: TaskAction.Undo?
    public var occurrence: Occurrence
}

/// What filing a dictation did: new slips, slips it updated instead of duplicating, and repeat offers.
public struct SaveSummary: Sendable {
    public var created: [SlipTask]
    public var merged: [SlipTask]
    public var repeats: [(task: SlipTask, suggestion: RepeatDetector.Suggestion)]
    public var all: [SlipTask] { created + merged }
}

/// Everything needed to rebuild the desk.
public struct BackupRows: Codable, Sendable {
    public var tasks: [SlipTask], occurrences: [Occurrence], events: [TaskEvent], captures: [CaptureRecord]
    public init(tasks: [SlipTask], occurrences: [Occurrence], events: [TaskEvent], captures: [CaptureRecord]) {
        self.tasks = tasks; self.occurrences = occurrences; self.events = events; self.captures = captures
    }
}

/// All task state changes go through here: `ReminderEngine` decides, this class persists atomically and tells
/// listeners (notification rescheduling, widgets). A lock plus optimistic versions stop races between a
/// notification button, a widget and the open app from applying the same action twice.
public final class TaskRepository {
    private let store: TaskStore
    private let settings: SettingsStore
    private let clock: () -> Instant
    private let zone: () -> ZoneId
    private let newId: () -> String
    private let lock = NSRecursiveLock()

    /// Called after every committed change (set by the app: reschedule notifications, refresh widgets).
    public var onChanged: () -> Void = {}
    /// When a calendar event is on right now: when it ends (nil = free or unknown).
    public var busyUntil: (Instant) -> Instant? = { _ in nil }

    public init(_ store: TaskStore, _ settings: SettingsStore, clock: @escaping () -> Instant = { Instant(date: Date()) },
                zone: @escaping () -> ZoneId = { ZoneId.systemDefault }, newId: @escaping () -> String = { UUID().uuidString.lowercased() }) {
        self.store = store; self.settings = settings; self.clock = clock; self.zone = zone; self.newId = newId
    }

    public func engine() -> ReminderEngine { ReminderEngine(settings: settings.current.reminders, ids: newId) }

    private func locked<T>(_ body: () throws -> T) rethrows -> T { lock.lock(); defer { lock.unlock() }; return try body() }
    /// One atomic write, then the change callback (outside the lock, so listeners may read).
    private func write<T>(notify: @escaping (T) -> Bool = { _ in true }, _ body: () throws -> T) throws -> T {
        let result = try locked { try store.transaction(body) }
        if notify(result) { onChanged() }
        return result
    }

    private func persist(_ t: Transition) throws {
        try store.upsertOccurrence(t.occurrence)
        if let created = t.created { try store.upsertOccurrence(created) }
        if !t.events.isEmpty { try store.insertEvents(t.events) }
    }

    private func item(_ t: SlipTask, _ o: Occurrence, _ now: Instant, _ z: ZoneId, _ engine: ReminderEngine) -> TaskItem {
        TaskItem(task: t, occurrence: o, view: TaskViews(engine).viewOf(t, o, now, z), dueAt: engine.dueInstant(t, o, z))
    }

    // MARK: read

    /// Active slips plus the ones completed in the last 14 days (the Completed view).
    public func items(includeHistory: Bool = false) throws -> [TaskItem] {
        try locked {
            let now = clock(), z = zone(), engine = engine()
            let byId = Dictionary(uniqueKeysWithValues: try store.allTasks().filter { !$0.archived }.map { ($0.id, $0) })
            return try store.occurrences(completedSince: includeHistory ? nil : now.minus(.ofDays(14))).compactMap { o in
                byId[o.taskId].map { item($0, o, now, z, engine) }
            }
        }
    }

    public func taskWithOccurrences(_ taskId: String) throws -> (SlipTask, [Occurrence])? {
        try locked { try store.task(taskId).map { ($0, try store.occurrencesFor(taskId).sorted { $0.sequence < $1.sequence }) } }
    }

    public func history(_ taskId: String) throws -> [TaskEvent] { try locked { try store.events(taskId: taskId) } }
    public func capture(_ id: String) throws -> CaptureRecord? { try locked { try store.capture(id) } }
    /// Original transcripts, newest first (Archive).
    public func captures() throws -> [CaptureRecord] { try locked { try store.captures() } }
    public func taskCountFor(captureId: String) throws -> Int { try locked { try store.allTasks().filter { $0.captureId == captureId }.count } }

    public func item(occurrenceId: String) throws -> TaskItem? {
        try locked {
            guard let o = try store.occurrence(occurrenceId), let t = try store.task(o.taskId) else { return nil }
            return item(t, o, clock(), zone(), engine())
        }
    }

    public func nextReminderAt() throws -> Instant? {
        try locked {
            try store.activeOccurrences().filter { $0.status != .AI_WORKING }.compactMap(\.nextReminderAt).min()
        }
    }

    /// Every open reminder still to come, soonest first (iOS schedules these ahead as local notifications).
    public func upcomingReminders() throws -> [TaskItem] {
        try locked {
            let now = clock(), z = zone(), engine = engine()
            let tasks = Dictionary(uniqueKeysWithValues: try store.allTasks().map { ($0.id, $0) })
            return try store.activeOccurrences().filter { $0.status != .AI_WORKING && $0.nextReminderAt != nil }
                .compactMap { o in tasks[o.taskId].flatMap { $0.archived ? nil : item($0, o, now, z, engine) } }
                .sorted { $0.occurrence.nextReminderAt! < $1.occurrence.nextReminderAt! }
        }
    }

    /// Open items whose reminder has fired (the due queue), most pressing first.
    public func dueQueue() throws -> [TaskItem] {
        try locked {
            let now = clock(), z = zone(), engine = engine()
            let tasks = Dictionary(uniqueKeysWithValues: try store.allTasks().map { ($0.id, $0) })
            return try store.activeOccurrences().compactMap { o -> TaskItem? in
                guard let t = tasks[o.taskId], o.status == .OPEN, engine.isDue(o, now) || o.lastRemindedAt != nil else { return nil }
                return item(t, o, now, z, engine)
            }.sorted { ($0.occurrence.nextReminderAt ?? .max) < ($1.occurrence.nextReminderAt ?? .max) }
        }
    }

    /// Counts for the Sunday review: (done, added).
    public func weekCounts(since: Instant) throws -> (Int, Int) {
        try locked {
            let done = try store.events(taskId: nil).filter { $0.at >= since && $0.type == .COMPLETED }.count
            let added = try store.allTasks().filter { $0.createdAt >= since && !$0.archived }.count
            return (done, added)
        }
    }

    // MARK: capture → tasks

    /// Saves reviewed drafts. Task ids are the drafts' ids, so pressing Save twice upserts the same rows instead
    /// of creating duplicates.
    @discardableResult
    public func saveCapture(_ capture: CaptureRecord, _ drafts: [DraftTask]) throws -> SaveSummary {
        let now = clock(), z = zone(), engine = engine(), auto = settings.current.automation
        let summary: SaveSummary = try write {
            try store.upsertCapture(capture)
            let all = try store.allTasks()
            // Open slips a new item could belong to (only ones with an active occurrence).
            var open = !auto.mergeDuplicates ? [] : try all.filter { t in
                try !t.archived && store.occurrencesFor(t.id).contains { !$0.status.isTerminal }
            }
            var created = [SlipTask](), merged = [SlipTask]()
            for d in drafts {
                if try store.task(d.localId) != nil { continue } // already saved
                if auto.mergeDuplicates, let target = Merging.targetFor(d, open) {
                    let m = Merging.merge(target, d)
                    try store.upsertTask(m)
                    try retime(m, now, z, "Said again – added to this slip")
                    if let i = open.firstIndex(where: { $0.id == m.id }) { open[i] = m }
                    merged.removeAll { $0.id == m.id }; merged.append(m)
                    continue
                }
                var reminder = d.reminder ?? engine.defaultPolicy(d.deadline?.value, now, z)
                if let alert = d.alert { reminder.alert = alert }
                let task = SlipTask(
                    id: d.localId, title: d.title.trimmed, notes: d.notes, category: d.category ?? Sourced(.OTHER, .DEFAULT),
                    urgency: d.urgency ?? Sourced(.NORMAL, .DEFAULT), deadline: d.deadline, recurrence: d.recurrence,
                    recurrenceUnspecified: d.recurrenceUnspecified, reminder: reminder, people: d.people, purchase: d.purchase,
                    clarifications: d.clarifications, createdAt: now, captureId: capture.id, checklist: d.checklist
                )
                try store.upsertTask(task)
                try persist(engine.createFirstOccurrence(task, now, z))
                created.append(task)
                if auto.mergeDuplicates { open.append(task) }
            }
            var repeats = [(task: SlipTask, suggestion: RepeatDetector.Suggestion)]()
            if auto.spotRepeats {
                let today = now.atZone(z).date, offered = settings.repeatOffered
                let history = all.map { ($0.title, $0.createdAt.atZone(z).date) }
                for t in created where t.recurrence == nil && t.checklist.isEmpty && !offered.contains(key(t.title)) {
                    if let s = RepeatDetector.suggest(t.title, history, today) { repeats.append((t, s)) }
                }
            }
            return SaveSummary(created: created, merged: merged, repeats: repeats)
        }
        if !summary.repeats.isEmpty { settings.repeatOffered = settings.repeatOffered.union(summary.repeats.map { key($0.task.title) }) }
        return summary
    }

    private func key(_ title: String) -> String { TextMatch.tokens(title).sorted().joined(separator: " ") }

    /// Re-times reminders after an edit – only if the user hasn't been reminded yet or set an override.
    private func retime(_ task: SlipTask, _ now: Instant, _ z: ZoneId, _ detail: String?) throws {
        let engine = engine()
        for o in try store.occurrencesFor(task.id) where !o.status.isTerminal {
            var r = o
            if o.reminderCount == 0 && !o.nextReminderIsOverride && o.status == .OPEN {
                r.nextReminderAt = engine.firstReminderFor(task, o, now, z); r.version += 1
            }
            try persist(Transition(r, [TaskEvent(id: newId(), taskId: task.id, occurrenceId: o.id, type: .EDITED, at: now, detail: detail, newReminderAt: r.nextReminderAt)]))
        }
    }

    /// Ticks a list item. Ticking the last one completes the slip: then the result carries the completing action
    /// (with its Undo).
    public func toggleCheck(_ taskId: String, _ index: Int) throws -> (message: String, completed: ActResult?)? {
        let step: (String, Occurrence?)? = try write(notify: { $0 != nil }) {
            guard var t = try store.task(taskId), t.checklist.indices.contains(index) else { return nil }
            if t.checklist.allSatisfy(\.done), try !store.occurrencesFor(taskId).contains(where: { !$0.status.isTerminal }) { return ("This list is finished", nil) }
            t.checklist[index].done.toggle()
            try store.upsertTask(t)
            let last = t.checklist.allSatisfy(\.done) ? try store.occurrencesFor(taskId).first { !$0.status.isTerminal } : nil
            return ("\(t.checklist.filter(\.done).count) of \(t.checklist.count) ticked", last)
        }
        guard let (message, last) = step else { return nil }
        if let last, let done = try act(last.id, .done) { return ("All ticked – done", done) }
        return (message, nil)
    }

    /// Turns a one-off slip into a repeating one (from the "you add this every week" offer).
    public func makeRecurring(_ taskId: String, _ frequency: Frequency, _ interval: Int) throws {
        let now = clock(), today = now.atZone(zone()).date
        try write {
            guard var t = try store.task(taskId) else { return }
            let rule = RecurrenceRule(frequency: frequency, interval: interval, time: t.deadline?.value.time, startDate: today)
            t.recurrence = Sourced(rule, .USER_EDITED); t.recurrenceUnspecified = false
            try store.upsertTask(t)
            for var o in try store.occurrencesFor(taskId) where !o.status.isTerminal && o.occurrenceDate == nil {
                o.occurrenceDate = today; o.version += 1
                let detail = "Now repeats \(RecurrenceCalculator.describe(rule).lowercased())"
                try persist(Transition(o, [TaskEvent(id: newId(), taskId: taskId, occurrenceId: o.id, type: .EDITED, at: now, detail: detail)]))
            }
        }
    }

    /// Stores a message the on-device AI prepared for this slip.
    public func setPreparedDraft(_ taskId: String, _ draft: PreparedDraft?) throws {
        try write {
            guard var t = try store.task(taskId) else { return }
            t.preparedDraft = draft
            try store.upsertTask(t)
        }
    }

    /// End of day: everything still waiting for today moves its next reminder to tomorrow morning. Returns the titles.
    public func carryOverToTomorrow() throws -> [String] {
        let now = clock(), z = zone(), engine = engine()
        let tomorrow = settings.current.reminders.wakingHours.startOn(now.atZone(z).date.plusDays(1), z)
        return try write(notify: { !$0.isEmpty }) {
            let tasks = Dictionary(uniqueKeysWithValues: try store.allTasks().map { ($0.id, $0) })
            return try store.activeOccurrences().compactMap { o -> String? in
                guard let t = tasks[o.taskId], o.status == .OPEN, o.assignee == .USER, !t.archived, t.reminder.respectQuietHours,
                      t.reminder.alert != .ALARM, let next = o.nextReminderAt, next < tomorrow else { return nil }
                try persist(engine.carryToTomorrow(o, now, z))
                return t.title
            }
        }
    }

    public func exportRows() throws -> BackupRows {
        try locked {
            BackupRows(tasks: try store.allTasks(), occurrences: try store.occurrences(completedSince: nil),
                       events: try store.events(taskId: nil), captures: try store.captures())
        }
    }

    /// Restores a backup on top of what is here (same ids are replaced, nothing is deleted). Returns the task count.
    @discardableResult
    public func importRows(_ rows: BackupRows) throws -> Int {
        try write {
            for c in rows.captures { try store.upsertCapture(c) }
            for t in rows.tasks { try store.upsertTask(t) }
            for o in rows.occurrences { try store.upsertOccurrence(o) }
            try store.insertEvents(rows.events)
            return rows.tasks.count
        }
    }

    /// Manual task (no capture).
    public func addTask(_ task: SlipTask) throws {
        try write {
            try store.upsertTask(task)
            try persist(engine().createFirstOccurrence(task, clock(), zone()))
        }
    }

    /// Edits a task definition.
    public func updateTask(_ task: SlipTask) throws {
        try write {
            try store.upsertTask(task)
            try retime(task, clock(), zone(), nil)
        }
    }

    public func archiveTask(_ taskId: String) throws { try write { try withdraw(taskId, clock()) } }

    /// Takes back everything one dictation filed (Undo after filing). Returns how many slips were withdrawn.
    @discardableResult
    public func withdrawCapture(_ captureId: String) throws -> Int {
        let now = clock()
        return try write {
            let tasks = try store.allTasks().filter { $0.captureId == captureId && !$0.archived }
            for t in tasks { try withdraw(t.id, now) }
            return tasks.count
        }
    }

    /// Archives a task and cancels what is still open on it.
    private func withdraw(_ taskId: String, _ now: Instant) throws {
        guard var t = try store.task(taskId) else { return }
        t.archived = true
        try store.upsertTask(t)
        for o in try store.occurrencesFor(taskId) where !o.status.isTerminal { try persist(engine().cancel(o, now)) }
    }

    // MARK: actions

    /// Applies `action`. With `expectedVersion` (from a notification/widget), a stale action is ignored and nil is
    /// returned – e.g. "Done" tapped on a notification after the task was already completed in the app.
    @discardableResult
    public func act(_ occurrenceId: String, _ action: TaskAction, expectedVersion: Int64? = nil) throws -> ActResult? {
        let now = clock(), z = zone(), engine = engine()
        return try write(notify: { $0 != nil }) { () -> ActResult? in
            guard let o = try store.occurrence(occurrenceId), expectedVersion == nil || o.version == expectedVersion,
                  var t = try store.task(o.taskId) else { return nil }
            let tr: Transition
            do {
                switch action {
                case .start: tr = try engine.start(t, o, now, z)
                case .later: tr = try engine.snooze(t, o, now, z)
                case .skipAhead(let target): tr = try engine.skipAhead(t, o, now, z, target)
                case .done: tr = try engine.complete(t, o, now, z)
                case .cancel: tr = try engine.cancel(o, now)
                case .overrideNext(let at): tr = try engine.overrideNextReminder(o, at, now)
                case .changeInterval(let policy):
                    let (nt, r) = engine.changeInterval(t, o, policy, now, z)
                    t = nt; try store.upsertTask(nt); tr = r
                case .undo(let u):
                    if let id = u.createdOccurrenceId { try store.deleteOccurrence(id) }
                    tr = engine.undo(previous: u.previous, current: o, now, what: u.label)
                }
            } catch is IllegalTransition { return nil }
            try persist(tr)
            if case .undo(let u) = action, let id = u.createdTaskId { try withdraw(id, now) }
            var label = describe(action, tr, now, z)
            var undo: TaskAction.Undo? = TaskAction.Undo(previous: o, createdOccurrenceId: tr.created?.id, label: label, createdTaskId: nil)
            switch action {
            case .undo, .changeInterval: undo = nil
            case .done:
                // "Ask Peter for the invoice" done → check back in a few days.
                if settings.current.automation.followUps, let f = FollowUps.forCompleted(t) {
                    let days = Int(f.after.toDays), date = now.atZone(z).date.plusDays(days)
                    let deadline = Sourced(Deadline(date: date, phrase: "in \(days) days"), .AI_SUGGESTED)
                    let ft = SlipTask(id: newId(), title: f.title, category: Sourced(.MESSAGE, .AI_SUGGESTED), deadline: deadline,
                                      reminder: engine.defaultPolicy(deadline.value, now, z), people: [Sourced(f.person, .AI_SUGGESTED)],
                                      createdAt: now, followUpOf: t.id)
                    try store.upsertTask(ft)
                    try persist(engine.createFirstOccurrence(ft, now, z))
                    label += " · I'll check back with \(f.person) on \(Format.dayFull[date.dayOfWeek - 1])"
                    undo?.label = label; undo?.createdTaskId = ft.id
                }
            default: break
            }
            return ActResult(message: label, undo: undo, occurrence: tr.occurrence)
        }
    }

    private func describe(_ a: TaskAction, _ tr: Transition, _ now: Instant, _ z: ZoneId) -> String {
        let next = tr.occurrence.nextReminderAt.map { Format.whenShort($0, now, z) }
        switch a {
        case .start: return "In progress – we'll check in later"
        case .later: return "Later" + (next.map { " · \($0)" } ?? "")
        case .skipAhead: return "Skipped ahead" + (next.map { " to \($0)" } ?? "")
        case .done: return tr.created != nil ? "Done – next one is scheduled" : "Done"
        case .cancel: return "Removed"
        case .overrideNext: return "Next reminder " + (next ?? "cleared")
        case .changeInterval: return "Reminder frequency updated"
        case .undo: return "Undone"
        }
    }

    // MARK: reminders

    /// Runs when a reminder comes due, at launch and on time changes. Idempotent:
    ///  1. rolls missed recurring occurrences forward (no backlog),
    ///  2. records each due reminder once (a late wake-up fires one reminder, not one per missed interval),
    ///  3. returns what to post.
    public func processDue() throws -> NotificationPlan {
        let now = clock(), z = zone(), engine = engine(), reminders = settings.current.reminders
        // In a meeting? Hold ordinary reminders until it ends (alarms still ring).
        let busy = settings.current.automation.calendarAware
            ? busyUntil(now).flatMap { $0 > now && $0 < now.plus(.ofHours(4)) ? $0 : nil } : nil
        let plan: NotificationPlan = try write(notify: { !$0.isEmpty }) {
            let tasks = Dictionary(uniqueKeysWithValues: try store.allTasks().map { ($0.id, $0) })
            for o in try store.activeOccurrences() {
                if let t = tasks[o.taskId], let tr = engine.rollForwardIfMissed(t, o, now, z) { try persist(tr) }
            }
            var due = [DueItem]()
            for o in try store.activeOccurrences() where o.status != .AI_WORKING {
                guard let t = tasks[o.taskId], let at = o.nextReminderAt, at <= now else { continue }
                if let busy, reminders.alertFor(t, dueAt: engine.dueInstant(t, o, z), now: now) != .ALARM {
                    try persist(engine.holdUntil(o, busy, now, "Held during a calendar event"))
                    continue
                }
                let tr = try engine.onReminderShown(t, o, now, z)
                try persist(tr)
                due.append(DueItem(t, tr.occurrence, engine.dueInstant(t, tr.occurrence, z)))
            }
            let last = settings.lastAudibleAt > 0 ? Instant.ofEpochMilli(settings.lastAudibleAt) : nil
            let p = NotificationPlanner.plan(due, now: now, lastAudibleAt: last, settings: reminders)
            // The "you keep pushing this back" question is asked once per occurrence. Not a version bump:
            // the notification being posted carries the current version for its buttons.
            for id in p.stuck {
                if var o = try store.occurrence(id) { o.stuckPromptedAt = now; try store.upsertOccurrence(o) }
            }
            return p
        }
        if plan.alerted { settings.lastAudibleAt = now.epochMilli }
        return plan
    }

    /// After a time-zone change: keep absolute times but move reminders out of the new quiet hours.
    public func realignForZone() throws {
        let z = zone(), engine = engine()
        try write {
            let tasks = Dictionary(uniqueKeysWithValues: try store.allTasks().map { ($0.id, $0) })
            for o in try store.activeOccurrences() {
                guard let t = tasks[o.taskId] else { continue }
                let aligned = engine.realignForZone(t, o, z)
                if aligned != o { try store.upsertOccurrence(aligned) }
            }
        }
    }

    // MARK: AI hand-off

    public func delegated(_ occurrenceId: String, jobId: String) throws {
        try applySimple(occurrenceId) { _, o in try self.engine().delegateToAi(o, jobId: jobId, self.clock()) }
    }
    public func aiNeedsInput(_ occurrenceId: String, question: String) throws {
        try applySimple(occurrenceId) { _, o in o.status == .AI_WORKING ? self.engine().aiNeedsInput(o, self.clock(), question: question) : nil }
    }
    public func aiResumed(_ occurrenceId: String, jobId: String) throws {
        try applySimple(occurrenceId) { _, o in
            o.status == .OPEN && o.activeJobId == jobId ? try self.engine().delegateToAi(o, jobId: jobId, self.clock()) : nil
        }
    }
    public func aiCompletedVerified(_ occurrenceId: String, detail: String) throws {
        try applySimple(occurrenceId) { t, o in
            o.status.isTerminal ? nil : try self.engine().complete(t, o, self.clock(), self.zone(), detail: detail)
        }
    }
    public func aiStopped(_ occurrenceId: String, failed: Bool, reason: String) throws {
        try applySimple(occurrenceId) { t, o in
            o.status.isTerminal ? nil : self.engine().aiStopped(t, o, self.clock(), self.zone(), failed: failed, reason: reason)
        }
    }

    private func applySimple(_ occurrenceId: String, _ f: (SlipTask, Occurrence) throws -> Transition?) throws {
        _ = try write(notify: { $0 }) { () -> Bool in
            guard let o = try store.occurrence(occurrenceId), let t = try store.task(o.taskId) else { return false }
            let tr: Transition?
            do { tr = try f(t, o) } catch is IllegalTransition { return false }
            guard let tr else { return false }
            try persist(tr)
            return true
        }
    }
}
