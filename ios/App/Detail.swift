import RelayDesign
import SpillwayCore
import SwiftUI
import UniformTypeIdentifiers

extension String {
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
}

private func eventLabel(_ e: TaskEvent) -> String {
    switch e.type {
    case .CREATED: return "Created"
    case .REMINDED: return "Notice delivered"
    case .SNOOZED: return "Deferred (Later)"
    case .SKIPPED_AHEAD: return "Deferred (Skip ahead)"
    case .OVERRIDE_SET: return "Next reminder set by you"
    case .STARTED: return "Started"
    case .COMPLETED: return "Done"
    case .REOPENED: return "Reopened"
    case .MISSED: return "Passed without being done"
    case .CANCELLED: return "Removed"
    case .UNDONE: return "Undone"
    case .EDITED: return "Edited"
    case .REMINDER_INTERVAL_CHANGED: return "Reminder frequency changed"
    case .DEFERRED_BY_QUIET_HOURS: return "Held until waking hours"
    default: return e.type.rawValue.prettyEnum
    }
}

/// One slip in full: its fields, every action as a button, its list, what was said and its delivery record.
struct TaskDetailScreen: View {
    let occurrenceId: String
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c
    @Environment(\.dismiss) private var dismiss
    @State private var editing: SlipTask?
    @State private var confirmRemove = false
    @State private var picking = false
    @State private var remindAt = Date()

    /// Live from the lists when it is there; otherwise straight from storage (older, removed or archived slips).
    private var item: TaskItem? {
        model.items.first { $0.occurrence.id == occurrenceId } ?? (try? model.tasks.item(occurrenceId: occurrenceId))
    }

    var body: some View {
        VStack(spacing: 0) {
            BackBar("Dispatch slip")
            if let item {
                SlipPage { content(item) }
            } else {
                SlipPage { EmptyState("This slip no longer exists.", "It may have been removed on another screen.").padding(.top, Grid.x4) }
            }
        }
        .confirmationDialog("Remove this slip?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button(tr("Remove"), role: .destructive) { if let item { model.remove(item); dismiss() } }
            Button(tr("Keep"), role: .cancel) {}
        } message: { Text(tr("Notices stop and it leaves your lists. Its record is kept.")) }
        .sheet(isPresented: $picking) {
            VStack(alignment: .leading, spacing: Grid.x4) {
                Text(tr("Remind me at…")).relay(.title, c.ink).accessibilityAddTraits(.isHeader)
                DatePicker(tr("Remind me at"), selection: $remindAt, in: Date()...).datePickerStyle(.graphical).labelsHidden()
                SlipActions {
                    RelayButton("Set reminder", icon: "bell") { picking = false; if let item { model.remindAt(item, Instant(date: remindAt)) } }
                    RelayButton("Cancel", kind: .quiet) { picking = false }
                }
            }
            .padding(Grid.gutter).tint(c.ink).presentationDetents([.large])
        }
    }

    @ViewBuilder private func content(_ item: TaskItem) -> some View {
        let o = item.occurrence, t = item.task
        let mine = o.assignee == .USER, open = o.status == .OPEN && mine, inHand = o.status == .IN_PROGRESS
        let pushedBack = o.snoozeCount + o.skipAheadCount
        DispatchSlip(t.recurrence != nil ? "Standing order" : "Dispatch slip", ref: item.ref, tone: item.isForwarded ? .delegation : nil) {
            TaskStatusTag(item: item)
        } content: {
            if let draft = editing {
                let bind = Binding(get: { editing ?? draft }, set: { editing = $0 })
                FieldsEditor(title: bind.title, notes: bind.notes, deadline: bind.deadline,
                             reminder: Binding(get: { bind.wrappedValue.reminder }, set: { if let r = $0 { bind.wrappedValue.reminder = r } }),
                             recurrence: bind.recurrence)
                SlipActions {
                    RelayButton("Save changes", icon: "checkmark") {
                        if var changed = editing, !changed.title.isBlank {
                            changed.title = changed.title.trimmed
                            if changed.recurrence != nil { changed.recurrenceUnspecified = false }
                            do { try model.tasks.updateTask(changed); model.show("Saved") } catch { model.show("Couldn't save. \(error)") }
                            model.refresh()
                        }
                        editing = nil
                    }
                    RelayButton("Discard", kind: .quiet) { editing = nil }
                }
            } else {
                SlipTitle(t.title, lines: 8)
                if let notes = t.notes, !notes.isBlank { Text(verbatim: notes).relay(.bodySmall, c.inkMuted) }
                TaskSlipFields(item: item, now: model.now, zone: model.zone)
                if let stamp = model.stamps[o.id] { ConfirmationStamp(stamp.text, tone: stamp.tone).frame(maxWidth: .infinity, alignment: .trailing) }
            }
        }
        .padding(.top, Grid.x3)

        if t.followUpOf != nil { MonoText("A check-back on an earlier slip you marked done.") }

        if !t.checklist.isEmpty {
            SectionHeader("List · \(t.checklist.filter(\.done).count) of \(t.checklist.count)")
            ForEach(Array(t.checklist.enumerated()), id: \.offset) { i, check in
                Button {
                    if let r = try? model.tasks.toggleCheck(t.id, i) { model.show(r.message); RelayHaptics.tick() }
                    model.refresh()
                } label: {
                    HStack(spacing: Grid.x3) {
                        Image(systemName: check.done ? "checkmark.square.fill" : "square").font(.system(size: 22)).foregroundStyle(check.done ? c.completion : c.ink)
                        Text(verbatim: check.text).relay(.body, check.done ? c.inkMuted : c.ink).strikethrough(check.done).multilineTextAlignment(.leading)
                    }
                    .frame(maxWidth: .infinity, minHeight: Grid.touch, alignment: .leading).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(check.text).accessibilityValue(check.done ? "ticked" : "not ticked").accessibilityAddTraits(.isButton)
            }
        }

        if (open || inHand) && editing == nil && model.stamps[o.id] == nil {
            if pushedBack >= 3 {
                Notice("Pushed back \(pushedBack) times. Smaller steps are easier to start – or let it go.", tone: .deferred, title: "Stuck?")
            }
            SlipActions {
                RelayButton("Done", kind: .confirm, icon: "checkmark") { model.done(item) }
                if open { RelayButton("Start now", kind: .secondary, icon: "play") { model.start(item) } }
                RelayButton(inHand ? "Not now" : "Later", kind: .secondary, icon: "clock.arrow.circlepath") { model.later(item) }
                RelayButton("Skip ahead", kind: .secondary, icon: "forward") { model.skipAhead(item) }
                RelayButton("Remind me at…", kind: .secondary, icon: "bell") {
                    remindAt = (o.nextReminderAt ?? model.now.plus(.ofHours(1))).date
                    picking = true
                }
                if open { RelayButton("Hand to AI", kind: .delegate, icon: "paperplane") { model.open(.delegate(o.id)) } }
                RelayButton("Edit", kind: .secondary, icon: "pencil") { editing = t }
                RelayButton("Remove slip", kind: .destructive, icon: "trash") { confirmRemove = true }
            }
            MonoText("Later and Skip ahead move only the next notice. The deadline changes only if you edit it.")
        }

        if let job = model.dispatch.job(occurrenceId: o.id) {
            RelayButton(item.isForwarded ? "Follow the AI job" : "See the AI job", kind: item.isForwarded ? .delegate : .quiet, icon: "paperplane") { model.open(.job(job.id)) }
        }

        if let id = t.captureId, let cap = try? model.tasks.capture(id) {
            SectionHeader("What you said")
            Text(verbatim: cap.editedTranscript ?? cap.transcript).relay(.bodySmall, c.inkMuted).textSelection(.enabled)
        }

        SectionHeader("Delivery record")
        MonoLabel("Notices \(o.reminderCount) · Later \(o.snoozeCount) · Skip ahead \(o.skipAheadCount)")
        let events = (try? model.tasks.history(t.id)) ?? []
        if events.isEmpty { MonoText("Nothing yet.") }
        ForEach(events) { e in
            VStack(alignment: .leading, spacing: 2) {
                MonoText(Format.whenShort(e.at, model.now, model.zone).capitalizedFirst)
                Text(tr(eventLabel(e) + (e.detail.map { " – \($0)" } ?? ""))).relay(.bodySmall, c.ink)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
        }
    }
}

// MARK: Settings

struct SettingsScreen: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c

    @State private var recoveryCode: String?
    @State private var pickingBackup = false
    @State private var restoreURL: URL?
    @State private var restoreCode = ""
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dynamicTypeSize) private var typeSize

    /// A time-of-day setting as the Date a DatePicker wants.
    private func time(_ key: WritableKeyPath<AppSettings, LocalTime>) -> Binding<Date> {
        let today = model.now.atZone(model.zone).date
        return Binding(get: { ZonedDateTime.of(today, model.settings[keyPath: key], model.zone).instant.date }, set: { picked in
            let t = Instant(date: picked).atZone(model.zone).time
            model.update { $0[keyPath: key] = LocalTime(t.hour, t.minute) }
        })
    }

    private func toggle(_ title: String, _ detail: String? = nil, _ key: WritableKeyPath<AppSettings, Bool>) -> some View {
        ToggleRow(title, isOn: Binding(get: { model.settings[keyPath: key] }, set: { v in model.update { $0[keyPath: key] = v } }), detail: detail)
    }

    var body: some View {
        VStack(spacing: 0) {
            BackBar("Settings")
            SlipPage {
                SectionHeader("Appearance")
                // Side by side the picker was squeezed to one letter per line at the largest text sizes.
                (typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading)) : AnyLayout(HStackLayout())) {
                    Text(tr("Theme")).relay(.body, c.ink).frame(maxWidth: .infinity, alignment: .leading)
                    Picker(tr("Theme"), selection: Binding(get: { model.settings.theme }, set: { v in model.update { $0.theme = v } })) {
                        Text(tr("Match the device")).tag(ThemeMode.SYSTEM)
                        Text(tr("Light")).tag(ThemeMode.LIGHT)
                        Text(tr("Dark")).tag(ThemeMode.DARK)
                    }
                }
                .frame(minHeight: Grid.touch)
                Hairline()
                toggle("High contrast", "Stronger text and lines.", \.highContrast)
                toggle("Reduce motion", "Stamps and slips appear without movement.", \.reduceMotion)
                toggle("Haptics", "A tap when a slip is filed or stamped.", \.haptics)

                SectionHeader("Reminders")
                DatePicker(selection: time(\.reminders.wakingHours.start), displayedComponents: .hourAndMinute) {
                    Text(tr("Day starts")).relay(.body, c.ink)
                }
                .frame(minHeight: Grid.touch)
                DatePicker(selection: time(\.reminders.wakingHours.end), displayedComponents: .hourAndMinute) {
                    Text(tr("Day ends")).relay(.body, c.ink)
                }
                .frame(minHeight: Grid.touch)
                MonoText("Slips only remind you between these times, unless a slip is set to ring anyway.")
                Hairline()

                SectionHeader("Automations")
                toggle("Morning briefing", "One notice at the start of your day with what is on the desk.", \.automation.morningBriefing)
                toggle("Evening carry-over", "What is still waiting at the end of the day moves to tomorrow morning.", \.automation.eveningCarryOver)
                toggle("Sunday review", "A weekly count of what was done and what keeps being pushed back.", \.automation.weeklyReview)
                ToggleRow("Hold notices during calendar events", isOn: Binding(get: { model.settings.automation.calendarAware && model.calendar.allowed }, set: { on in
                    model.update { $0.automation.calendarAware = on }
                    if on { Task { if await !model.calendar.request() { model.show("Calendar access is off – allow it in iPhone Settings › Spillway.") } } }
                }), detail: "Reads your calendar on this iPhone to see when you are busy. Nothing is sent anywhere.")
                toggle("Merge duplicates", "Saying something that is already on the desk updates that slip.", \.automation.mergeDuplicates)
                toggle("Group shopping", "Plain “buy …” items become one list you can tick off.", \.automation.groupShopping)
                toggle("Spot repeats", "Offer to make a slip repeat when you keep adding it.", \.automation.spotRepeats)
                toggle("Follow-ups", "After “ask Peter for …” is done, check back in a few days.", \.automation.followUps)

                SectionHeader("On-device models")
                SettingRow("Speech to text", value: model.models.active(.SPEECH_TO_TEXT)?.displayName ?? "iPhone's own recogniser")
                SettingRow("Sorting into slips", value: model.settings.useLocalLlm ? model.models.active(.TASK_LLM)?.displayName ?? "Basic parser" : "Basic parser")
                RelayButton("Manage models", kind: .secondary, icon: "cpu") { model.open(.models) }

                SectionHeader("AI providers")
                SettingRow("Connected", value: model.settings.providers.isEmpty ? "None" : "\(model.settings.providers.count)")
                RelayButton("Manage providers", kind: .secondary, icon: "key") { model.open(.providers) }

                SectionHeader("Backups")
                toggle("Daily backup", "An encrypted copy of your slips, kept in Files › On My iPhone › Spillway.", \.automation.dailyBackup)
                SettingRow("Last backup", value: Backups.lastBackupAt.map { Format.whenShort(Instant(date: $0), model.now, model.zone) } ?? "Never")
                SlipActions {
                    RelayButton("Back up now", kind: .secondary, icon: "arrow.down.doc") {
                        do { try Backups.backupNow(model.tasks, zone: model.zone); model.show("Backup saved") } catch { model.show("Backup failed. \(error)") }
                    }
                    RelayButton(recoveryCode == nil ? "Show recovery code" : "Hide recovery code", kind: .quiet) {
                        if recoveryCode != nil { recoveryCode = nil }
                        else {
                            do { recoveryCode = try Backups.recoveryCode() }
                            catch { model.show("\(error)") }
                        }
                    }
                    RelayButton("Restore…", kind: .secondary, icon: "arrow.up.doc") { pickingBackup = true }
                }
                if let recoveryCode {
                    Notice("Write this down. A backup can only be opened with it.", tone: .signal, title: "Recovery code")
                    Text(verbatim: recoveryCode).relay(.mono, c.ink).textSelection(.enabled).privacySensitive()
                }
                SectionHeader("About")
                MonoText("Spillway " + (Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""))
                MonoText("No account required. AI providers are optional.")
                Link(tr("Privacy policy"), destination: URL(string: "https://github.com/Nikolas-Stepan/Task-auto-app/blob/HEAD/PRIVACY.md")!)
                    .frame(minHeight: Grid.touch)
            }
            .onChange(of: scenePhase) { _, phase in if phase != .active { recoveryCode = nil } }
            .fileImporter(isPresented: $pickingBackup, allowedContentTypes: [.data]) { result in
                switch result {
                case .success(let url):
                    restoreCode = ""
                    restoreURL = url
                case .failure(let error): model.show(error.localizedDescription)
                }
            }
            .alert(tr("Restore this backup?"), isPresented: Binding(
                get: { restoreURL != nil },
                set: { if !$0 { restoreURL = nil; restoreCode = "" } }
            ), presenting: restoreURL) { url in
                SecureField(tr("Recovery code"), text: $restoreCode).textInputAutocapitalization(.characters)
                Button(tr("Restore")) {
                    let access = url.startAccessingSecurityScopedResource()
                    defer { if access { url.stopAccessingSecurityScopedResource() } }
                    do {
                        let n = try Backups.restore(url, code: restoreCode, into: model.tasks)
                        model.tick()
                        model.show(n == 1 ? "Restored 1 slip" : "Restored \(n) slips")
                    } catch { model.show("\(error)") }
                }
                .disabled(Backups.normalise(restoreCode).count != 20)
                Button(tr("Cancel"), role: .cancel) {}
            } message: { url in
                Text(verbatim: url.lastPathComponent + "\n" + tr("Slips in the backup are added back; anything with the same id is replaced. Nothing here is deleted."))
            }
            .tint(c.ink)
        }
    }
}
