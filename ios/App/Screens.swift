import RelayDesign
import SpillwayCore
import SwiftUI

// MARK: Shell

/// The four primary destinations carry the bottom bar; everything else is a pushed screen.
struct Shell: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c

    var body: some View {
        NavigationStack(path: $model.path) {
            Group {
                switch model.tab {
                case .desk: DeskScreen()
                case .schedule: ScheduleScreen()
                case .dispatch: DispatchScreen()
                case .archive: ArchiveScreen()
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                VStack(spacing: 0) { ToastBar(); NavBar() }.animation(.spring(response: 0.35, dampingFraction: 0.8), value: model.toast?.id)
            }
            .background(PageBackground())
            .toolbar(.hidden, for: .navigationBar)
            .navigationDestination(for: Route.self) { route in
                Group {
                    switch route {
                    case .capture: CaptureScreen()
                    case .review: ReviewScreen()
                    case .occurrence(let id): TaskDetailScreen(occurrenceId: id)
                    case .settings: SettingsScreen()
                    case .search: SearchScreen()
                    case .models: ModelsScreen().environmentObject(model.models)
                    case .providers: ProvidersScreen()
                    case .job(let id): JobScreen(jobId: id)
                    case .delegate(let id): DelegateScreen(occurrenceId: id)
                    }
                }
                .safeAreaInset(edge: .bottom, spacing: 0) { ToastBar() }
                .background(PageBackground())
                .toolbar(.hidden, for: .navigationBar)
            }
        }
        .tint(c.ink)
    }
}

/// The page behind every screen: paper that deepens slightly towards the bottom, so raised cards read as raised.
struct PageBackground: View {
    @Environment(\.relayColors) private var c
    var body: some View { LinearGradient(colors: [c.paper, c.paperSunken], startPoint: .top, endPoint: .bottom).ignoresSafeArea() }
}

/// Sits above the bottom bar instead of floating over the slips, so it never covers a button.
struct ToastBar: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c

    var body: some View {
        if let toast = model.toast {
            // With an Undo, the whole bar is the button: a near miss used to open the slip behind it.
            Button { toast.undo?(); if toast.undo != nil { model.toast = nil } } label: {
                HStack(spacing: Grid.x3) {
                    Text(tr(toast.message)).relay(.bodySmall, c.paper).multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                    if toast.undo != nil {
                        Text(tr("Undo")).relay(.label, c.ink).padding(.horizontal, Grid.x4)
                            .frame(minWidth: 88, minHeight: Grid.touch).background(c.paper, in: Capsule())
                    }
                }
                .padding(.leading, Grid.x4).padding(.trailing, Grid.x2).padding(.vertical, Grid.x2)
                .frame(minHeight: Grid.touch)
                .background(c.ink, in: RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(toast.undo == nil ? tr(toast.message) : tr("Undo") + ". " + tr(toast.message))
            .shadow(color: .black.opacity(0.22), radius: 12, x: 0, y: 5)
            .padding(.horizontal, Grid.x4).padding(.bottom, Grid.x2)
            .frame(maxWidth: 720)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }
}

private struct NavBar: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c

    private func item(_ tab: Tab, _ name: String, _ icon: String, badge: Int = 0) -> some View {
        let on = model.tab == tab
        return Button { model.goPrimary(tab) } label: {
            VStack(spacing: 3) {
                ZStack(alignment: .topTrailing) {
                    Image(systemName: icon).symbolVariant(on ? .fill : .none).font(.system(size: 20, weight: on ? .semibold : .regular))
                    if badge > 0 {
                        Text(tr("\(badge)")).font(.system(size: 11, weight: .bold)).foregroundStyle(c.onSignal)
                            .padding(.horizontal, 4).background(c.signal, in: Capsule()).offset(x: 12, y: -6)
                    }
                }
                Text(tr(name)).font(.system(size: 10, weight: on ? .bold : .medium)).lineLimit(1).minimumScaleFactor(0.7)
            }
            .foregroundStyle(on ? c.ink : c.inkMuted)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(on ? c.ink.opacity(0.08) : .clear, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(tr(name) + (badge > 0 ? tr(", \(badge) waiting") : ""))
        .accessibilityAddTraits(on ? .isSelected : [])
    }

    var body: some View {
        let waiting = model.items.filter(\.occurrence.isRedelivered).count
        let shape = RoundedRectangle(cornerRadius: 30, style: .continuous)
        HStack(spacing: 2) {
            item(.desk, "Desk", "tray.full", badge: waiting)
            item(.schedule, "Schedule", "calendar")
            // The capture key is the one thing that glows: it is what the app is for.
            Button { model.open(.capture) } label: {
                Image(systemName: "mic.fill").font(.system(size: 24, weight: .semibold)).foregroundStyle(c.onSignal)
                    .frame(width: 64, height: 64)
                    .background(LinearGradient(colors: [c.signal, Color(hex: 0xF0922E)], startPoint: .topLeading, endPoint: .bottomTrailing), in: Circle())
                    .overlay { Circle().strokeBorder(c.highContrast ? c.ink : .white.opacity(0.4), lineWidth: 1) }
                    .shadow(color: c.signal.opacity(c.highContrast ? 0 : 0.6), radius: 12, x: 0, y: 6)
            }
            .buttonStyle(PressStyle()).offset(y: -16).padding(.horizontal, Grid.x1)
            .accessibilityLabel(tr("Capture")).accessibilityHint(tr("Say or type what is on your mind"))
            item(.dispatch, "Dispatch", "paperplane")
            item(.archive, "Archive", "archivebox")
        }
        .padding(.horizontal, 6).padding(.vertical, 6)
        .background(c.highContrast ? AnyShapeStyle(c.paperRaised) : AnyShapeStyle(.regularMaterial), in: shape)
        .overlay { shape.strokeBorder(c.highContrast ? c.edge : c.rule.opacity(0.5), lineWidth: 1) }
        .shadow(color: .black.opacity(c.highContrast ? 0 : 0.14), radius: 18, x: 0, y: 8)
        .padding(.horizontal, Grid.x4).padding(.top, 18).padding(.bottom, Grid.x1)
        .frame(maxWidth: 560)
        // The bar keeps its shape at the largest text sizes; every destination also has a VoiceOver name.
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }
}

/// Today at a glance: how much of the day's work is done.
private struct DayProgress: View {
    let done: Int, total: Int
    @Environment(\.relayColors) private var c
    @Environment(\.relayReduceMotion) private var reduceMotion

    var body: some View {
        let fraction = total == 0 ? 0 : Double(done) / Double(total), left = total - done
        HStack(spacing: Grid.x4) {
            ZStack {
                Circle().stroke(c.paper.opacity(0.18), lineWidth: 8)
                Circle().trim(from: 0, to: fraction).stroke(c.signal, style: StrokeStyle(lineWidth: 8, lineCap: .round)).rotationEffect(.degrees(-90))
                Text(tr("\(Int((fraction * 100).rounded()))%")).font(.system(size: 15, weight: .bold, design: .rounded)).foregroundStyle(c.paper)
            }
            .frame(width: 64, height: 64).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(tr(left == 0 ? "All clear for today" : "\(done) of \(total) done today")).relay(.title, c.paper)
                Text(tr(left == 0 ? "Everything for today is done." : done == 0 ? "Start with the easiest one." : left == 1 ? "One to go." : "\(left) to go."))
                    .relay(.bodySmall, c.paper.opacity(0.75))
            }
            Spacer(minLength: 0)
        }
        .padding(Grid.x5)
        .background(c.ink, in: RoundedRectangle(cornerRadius: Radii.slip, style: .continuous))
        .shadow(color: .black.opacity(c.highContrast ? 0 : 0.18), radius: 14, x: 0, y: 8)
        .accessibilityElement(children: .combine)
        .animation(RelayMotion.spec(0.4, reduced: reduceMotion), value: fraction)
    }
}

// MARK: Desk

/// Where a slip sits on the Desk. Each occurrence is in at most one section.
private enum DeskSection: String, CaseIterable {
    case redelivered = "Redelivered", inHand = "In hand", today = "Today"

    static func of(_ i: TaskItem) -> DeskSection? {
        let o = i.occurrence
        if o.status == .IN_PROGRESS { return .inHand }
        if o.isRedelivered { return .redelivered }
        if i.view == .TODAY && o.assignee == .USER { return .today }
        return nil
    }
}

/// Desk: today's work. Redelivered slips (reminders that have fired and are waiting), work in hand, and the rest
/// of today. Finished slips leave the desk with a stamp.
struct DeskScreen: View {
    @EnvironmentObject private var capture: CaptureModel
    @EnvironmentObject private var model: AppModel

    private func sorted(_ section: DeskSection, _ list: [TaskItem]) -> [TaskItem] {
        switch section {
        case .redelivered: return list.sorted { ($0.occurrence.lastRemindedAt ?? .max) < ($1.occurrence.lastRemindedAt ?? .max) }
        case .inHand: return list.sorted { ($0.occurrence.startedAt ?? .max) < ($1.occurrence.startedAt ?? .max) }
        case .today:
            return list.sorted {
                ($0.dueAt ?? .max, $0.occurrence.nextReminderAt ?? .max) < ($1.dueAt ?? .max, $1.occurrence.nextReminderAt ?? .max)
            }
        }
    }

    var body: some View {
        // A ghost keeps the section it had when its action ran, so the stamp lands where the slip was.
        let shown = model.withGhosts { DeskSection.of($0) != nil }
        let bySection = Dictionary(grouping: shown) { DeskSection.of($0) ?? .today }
        let upNext = model.items.filter { DeskSection.of($0) == nil && $0.occurrence.status == .OPEN && $0.occurrence.assignee == .USER && ($0.view == .UPCOMING || $0.view == .RECURRING) }
            .sorted { ($0.occurrence.nextReminderAt ?? $0.dueAt ?? .max) < ($1.occurrence.nextReminderAt ?? $1.dueAt ?? .max) }
        let later = upNext.count
        // The header counts what is really open; a slip showing its DONE stamp is no longer counted.
        let live = model.items.filter { DeskSection.of($0) != nil }
        let inHand = live.filter { DeskSection.of($0) == .inHand }.count
        let today = model.now.atZone(model.zone).date
        SlipPage {
            DestinationHeader(title: "Desk", status: "\(Format.date(today)) · " + (live.isEmpty && later > 0 ? "\(later) coming up" : "\(live.count - inHand) open · \(inHand) in hand")) {
                HStack(spacing: 0) {
                    RelayIconButton("magnifyingglass", "Search") { model.open(.search) }
                    RelayIconButton("gearshape", "Settings") { model.open(.settings) }
                }
            }
            let doneToday = model.items.filter { $0.occurrence.status == .DONE && $0.occurrence.completedAt.map { $0.atZone(model.zone).date == today } == true }.count
            if doneToday + live.count > 0 { DayProgress(done: doneToday, total: doneToday + live.count) }
            if let problem = model.storageProblem { Notice(problem, tone: .exception, title: "Storage") }
            if model.noticesDenied && model.items.contains(where: { !$0.occurrence.status.isTerminal }) {
                Notice("Notifications are off for Spillway, so slips can't remind you. They still wait here.", tone: .signal, title: "Notices are off") {
                    RelayButton("Open iPhone Settings", kind: .secondary, icon: "gearshape") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                }
            }
            ForEach(model.repeatOffers) { offer in
                Notice("You've added “\(offer.task.title)” \(offer.suggestion.times) times, about \(offer.suggestion.label).", tone: .deferred, title: "Make it repeat?") {
                    SlipActions {
                        RelayButton("Repeat \(offer.suggestion.label)", kind: .secondary, icon: "repeat") {
                            try? model.tasks.makeRecurring(offer.task.id, offer.suggestion.frequency, offer.suggestion.interval)
                            model.repeatOffers.removeAll { $0.id == offer.id }
                            model.show("“\(offer.task.title)” now repeats \(offer.suggestion.label)")
                        }
                        RelayButton("No thanks", kind: .quiet) { model.repeatOffers.removeAll { $0.id == offer.id } }
                    }
                }
            }
            if shown.isEmpty {
                if later > 0 {
                    // Freshly filed slips are mostly for later; showing the next few here means filing never looks lost.
                    Notice("Nothing is due today. These are next – you can still do them now.", title: "Coming up")
                    ForEach(upNext.prefix(3)) { TaskSlip(item: $0, actions: true) }
                    if later > 3 {
                        RelayButton("See all \(later) in Schedule", kind: .secondary, icon: "calendar") { model.goPrimary(.schedule) }
                    }
                } else {
                    EmptyState("What’s on your mind?", "Type or say a few things at once. Check each task before saving it.") {
                        SlipActions {
                            RelayButton("Type a list", kind: .signal, icon: "keyboard") {
                                capture.typing = true
                                model.open(.capture)
                            }
                            RelayButton("Capture", kind: .secondary, icon: "mic.fill") { model.open(.capture) }
                        }
                    }
                }
            }
            ForEach(DeskSection.allCases, id: \.self) { section in
                let list = sorted(section, bySection[section] ?? [])
                if !list.isEmpty {
                    SectionHeader(section.rawValue, count: list.count)
                    ForEach(list) { TaskSlip(item: $0, actions: true) }
                }
            }
            // The next few stay in sight under today's slips, so deferring one never seems to hide the rest.
            let next = upNext.filter { item in !shown.contains { $0.id == item.id } }.prefix(3)
            if !shown.isEmpty, !next.isEmpty {
                SectionHeader("Coming up", count: later)
                ForEach(Array(next)) { TaskSlip(item: $0, actions: true) }
            }
        }
        .animation(RelayMotion.spec(RelayMotion.slide, reduced: model.settings.reduceMotion), value: shown.map(\.id))
    }
}

// MARK: Schedule

/// Schedule sections. Each slip is in exactly one.
private enum Lane: String {
    case upcoming = "Upcoming", deferred = "Deferred", standing = "Standing orders"

    static func of(_ i: TaskItem) -> Lane? {
        let o = i.occurrence
        guard o.status == .OPEN, o.assignee == .USER, i.view == .UPCOMING || i.view == .RECURRING else { return nil }
        if o.snoozeCount + o.skipAheadCount > 0 || o.nextReminderIsOverride { return .deferred }
        return i.task.recurrence != nil ? .standing : .upcoming
    }
}

/// Schedule: what comes after today. Upcoming slips grouped by day, deferred dispatches (moved by you) and
/// standing orders (recurring tasks).
struct ScheduleScreen: View {
    @EnvironmentObject private var model: AppModel

    private func key(_ i: TaskItem) -> Instant { i.dueAt ?? i.occurrence.nextReminderAt ?? .max }
    /// A deadline without a time is due at the END of its day (next midnight): step back so it is listed on its own day.
    private func day(_ i: TaskItem) -> LocalDate? { (i.dueAt.map { i.task.deadline?.value.time == nil ? $0.minusSeconds(1) : $0 } ?? i.occurrence.nextReminderAt)?.atZone(model.zone).date }

    var body: some View {
        let byLane = Dictionary(grouping: model.items.filter { Lane.of($0) != nil }) { Lane.of($0)! }
        let order: (TaskItem, TaskItem) -> Bool = { (key($0), $0.task.title) < (key($1), $1.task.title) }
        let upcoming = (byLane[.upcoming] ?? []).sorted(by: order)
        let days = Dictionary(grouping: upcoming, by: day)
        SlipPage {
            DestinationHeader("Schedule", "\(upcoming.count) upcoming · \(byLane[.deferred]?.count ?? 0) deferred · \(byLane[.standing]?.count ?? 0) standing")
            if byLane.isEmpty {
                EmptyState("Nothing scheduled ahead", "Slips with a later deadline or reminder, deferred slips and repeating tasks appear here.", icon: "calendar")
            }
            if !upcoming.isEmpty {
                SectionHeader(Lane.upcoming.rawValue, count: upcoming.count)
                ForEach(days.keys.sorted { ($0 ?? .init(epochDay: .max)) < ($1 ?? .init(epochDay: .max)) }, id: \.self) { d in
                    MonoLabel(d.map(Format.date) ?? "No date")
                    ForEach(days[d] ?? []) { TaskSlip(item: $0, compact: true) }
                }
            }
            ForEach([Lane.deferred, .standing], id: \.self) { lane in
                let list = (byLane[lane] ?? []).sorted(by: order)
                if !list.isEmpty {
                    SectionHeader(lane.rawValue, count: list.count)
                    ForEach(list) { TaskSlip(item: $0, compact: lane != .standing) }
                }
            }
        }
    }
}

// MARK: Archive

private enum Drawer: String, CaseIterable { case filed = "Filed", receipts = "Receipts", transcripts = "Transcripts" }

/// Archive: completed slips, receipts for forwarded work and the original transcripts.
struct ArchiveScreen: View {
    @EnvironmentObject private var dispatch: Dispatch
    @State private var history: [TaskItem] = []
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c
    @State private var drawer = Drawer.filed
    @State private var expanded = Set<String>()

    private func stamp(_ at: Instant) -> String {
        let z = at.atZone(model.zone)
        return "\(Format.date(z.date)) · \(Format.time(z.time))"
    }

    var body: some View {
        let receipts = dispatch.jobs.filter { $0.result != nil && $0.state.isTerminal }
        let filed = history.filter { $0.occurrence.status == .DONE }
            .sorted { ($0.occurrence.completedAt ?? .epoch) > ($1.occurrence.completedAt ?? .epoch) }
        SlipPage {
            DestinationHeader(title: "Archive", status: "\(filed.count) filed · \(model.captures.count) transcripts") {
                RelayIconButton("magnifyingglass", "Search") { model.open(.search) }
            }
            .onAppear { history = (try? model.tasks.items(includeHistory: true)) ?? model.items }
            .onChange(of: model.items) { _, items in history = (try? model.tasks.items(includeHistory: true)) ?? items }
            // A row of mutually exclusive drawers with full-height targets.
            HStack(spacing: 0) {
                ForEach(Drawer.allCases, id: \.self) { d in
                    Button { drawer = d } label: {
                        MonoLabel(d.rawValue, color: d == drawer ? c.paper : c.ink)
                            .frame(maxWidth: .infinity, minHeight: Grid.touch).background(d == drawer ? c.ink : .clear).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain).accessibilityAddTraits(d == drawer ? .isSelected : [])
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: Radii.control, style: .continuous).strokeBorder(c.edge, lineWidth: 1) }
            switch drawer {
            case .filed:
                if filed.isEmpty {
                    EmptyState("Nothing filed yet", "Slips you mark done are filed here, with when they were done and who did them.", icon: "archivebox")
                } else {
                    ForEach(filed) { i in
                        DispatchSlip(i.occurrence.assignee == .AI ? "Filed · forwarded" : "Filed", ref: i.ref, tone: .completion,
                                     onTap: { model.open(.occurrence(i.occurrence.id)) }) { StatusTag("Done", .completion) } content: {
                            SlipTitle(i.task.title, lines: 2)
                            if let at = i.occurrence.completedAt { FieldRow("Done", stamp(at)) }
                            FieldRow("Done by", i.occurrence.assignee == .AI ? "Forwarded – see Receipts" : "You")
                        }
                    }
                }
            case .receipts:
                if receipts.isEmpty {
                    EmptyState("No receipts", "When forwarded work comes back, its receipt is kept here with the evidence for what was done.", icon: "doc.text")
                }
                ForEach(receipts) { job in
                    DispatchSlip("Forwarded", ref: refNumber("J", job.id), tone: .delegation,
                                 onTap: { model.open(.job(job.id)) }) {
                        SlipTitle(job.taskTitle)
                        if let result = job.result {
                            MonoText(result.verified ? "Delivered and verified" : "Result – not verified")
                            Text(verbatim: result.summary).relay(.bodySmall, c.ink).lineLimit(4)
                        }
                    }
                }
            case .transcripts:
                if model.captures.isEmpty {
                    EmptyState("No transcripts", "What you dictate is kept here word for word, next to the slips it became.", icon: "text.quote")
                }
                ForEach(model.captures) { cap in
                    let open = expanded.contains(cap.id)
                    DispatchSlip("Incoming dispatch", ref: refNumber("C", cap.id), tapLabel: open ? "Collapses the transcript" : "Shows the full transcript",
                                 onTap: { expanded.formSymmetricDifference([cap.id]) }) {
                        MonoText(stamp(cap.createdAt) + " · " + (cap.sttEngine ?? "typed"))
                        Text(verbatim: cap.editedTranscript ?? cap.transcript).relay(.body, c.ink).lineLimit(open ? nil : 3).multilineTextAlignment(.leading)
                        if open {
                            if let edited = cap.editedTranscript, edited != cap.transcript {
                                MonoLabel("As heard")
                                Text(verbatim: cap.transcript).relay(.bodySmall, c.inkMuted).multilineTextAlignment(.leading)
                            }
                            FieldRow("Read by", cap.extractor)
                            if let n = try? model.tasks.taskCountFor(captureId: cap.id) { FieldRow("Became", n == 1 ? "1 slip" : "\(n) slips") }
                        }
                    }
                }
            }
        }
    }
}

// MARK: Dispatch

