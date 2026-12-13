import RelayDesign
import SpillwayCore
import SwiftUI

enum CapturePhase { case idle, recording, transcribing, extracting, review, saved }

/// App-scoped so a capture survives moving between the capture and review screens.
@MainActor
final class CaptureModel: ObservableObject {
    @Published var phase = CapturePhase.idle
    @Published var transcript = ""
    @Published var typing = false
    @Published var drafts: [DraftTask] = []
    @Published var outcome: CaptureOutcome?
    @Published var message: String?
    @Published var startedAt: Date?
    /// Draft ids open for editing on the review screen.
    @Published var editing = Set<String>()
    let dictation = Dictation()

    private var captureId = UUID().uuidString.lowercased()
    /// What the speech engine produced – kept as the original even if the user edits it.
    private var originalTranscript = ""
    private(set) var sttEngine: String?

    func reset() {
        dictation.cancel()
        phase = .idle; transcript = ""; typing = false; drafts = []; outcome = nil; message = nil; startedAt = nil; editing = []
        captureId = UUID().uuidString.lowercased(); originalTranscript = ""; sttEngine = nil
    }

    private func pipeline(_ model: AppModel) -> CapturePipeline {
        let s = model.settings
        let decision: ModelSlot<any DecisionModel>? = s.useDecisionModel ? (try? LinearDecisionClassifier.bundled()).map { m in ModelSlot<any DecisionModel>(acquire: { .ready(m) }) } : nil
        return CapturePipeline(stt: model.models.speechSlot, llmExtractor: model.models.extractorSlot, decision: decision,
                               engine: model.tasks.engine(), groupShopping: s.automation.groupShopping)
    }

    /// Whisper mode: the recording is transcribed after Stop, on this iPhone.
    private func transcribe(_ model: AppModel) async {
        let requestID = captureId
        let audio = dictation.takeSamples()
        startedAt = nil
        guard audio.count > 16000 / 2 else { phase = .idle; typing = true; message = "That was too short to hear. Try again or type."; return }
        phase = .transcribing
        var text = "", problem: String?
        do {
            switch try await pipeline(model).transcribe(audio, languageHint: model.settings.speechLanguage) {
            case .text(let heard, let report):
                guard requestID == captureId else { return }
                text = heard; sttEngine = report.engine
            case .noModel(let why): problem = why
            }
        } catch { problem = "The speech model couldn't transcribe that. \(error)" }
        guard requestID == captureId else { return }
        phase = .idle
        originalTranscript = text; transcript = text
        message = problem ?? (text.isBlank ? "Didn't catch any words. Try again or type." : nil)
        if text.isBlank { typing = true; sttEngine = nil }
    }

    func record(_ model: AppModel) async {
        let requestID = captureId
        let language = model.settings.speechLanguage, whisper = model.models.speechSlot != nil
        message = nil
        guard await dictation.requestPermissions(speech: !whisper) else {
            typing = true
            message = "Microphone or speech recognition access is off. You can type instead, or allow both in Settings → Spillway."
            return
        }
        guard requestID == captureId else { return }
        if !whisper, let reason = dictation.unavailableReason(language) {
            typing = true; message = reason + " Or download a speech model in Settings › On-device models."
            return
        }
        do {
            try dictation.start(language: language, whisper: whisper) { [weak self] text, problem in
                guard let self, self.captureId == requestID else { return }
                if whisper { Task { await self.transcribe(model) }; return }
                self.phase = .idle; self.startedAt = nil
                self.originalTranscript = text; self.transcript = text
                self.sttEngine = text.isBlank ? nil : "iPhone on-device speech recognition"
                self.message = problem ?? (text.isBlank ? "Didn't catch any words. Try again or type." : nil)
                if text.isBlank { self.typing = true }
            }
            phase = .recording; startedAt = Date(); typing = false
            RelayHaptics.confirm()
        } catch {
            typing = true
            message = "Couldn't open the microphone. You can type instead."
        }
    }

    func stop() { RelayHaptics.tick(); dictation.finish() }

    func cancelRecording() { dictation.cancel(); phase = .idle; startedAt = nil }

    /// Sorts the transcript into draft slips. Nothing is stored until `file`.
    func extract(_ model: AppModel) async {
        let text = transcript.trimmed
        let requestID = captureId
        guard !text.isEmpty, phase != .extracting else { return }
        phase = .extracting; message = nil
        let result = await pipeline(model).extract(text, ExtractionContext(now: .now(), zone: model.zone))
        guard requestID == captureId, phase == .extracting else { return }
        outcome = result; drafts = result.extraction.tasks; editing = []
        phase = .review
        model.open(.review)
    }

    /// Text handed over from the share sheet or a shortcut lands in the capture box, to be checked like any other.
    func takeShared(_ model: AppModel) {
        let shared = Shared.takeQueued()
        guard !shared.isEmpty, phase == .idle || phase == .saved else { shared.forEach(Shared.queue); return }
        if phase == .saved { reset() }
        transcript = ([transcript.trimmed] + shared).filter { !$0.isEmpty }.joined(separator: "\n")
        typing = true
        model.path = []; model.tab = .desk
        model.open(.capture)
    }

    func addBlankDraft() {
        let d = DraftTask(localId: UUID().uuidString.lowercased(), title: "", sourceText: "")
        drafts.append(d); editing.insert(d.localId)
    }

    func file(_ model: AppModel) {
        guard phase != .saved else { return } // a second tap does nothing
        let keep = drafts.filter { !$0.title.isBlank }
        phase = .saved
        let original = originalTranscript.isBlank ? transcript : originalTranscript
        let capture = CaptureRecord(
            id: captureId, transcript: original, editedTranscript: transcript != original ? transcript : nil,
            extractor: outcome?.extraction.extractor.label ?? "manual", sttEngine: sttEngine, createdAt: .now(),
            notes: outcome.flatMap { $0.notices.isEmpty ? nil : $0.notices.joined(separator: "\n") }
        )
        do {
            let summary = try model.tasks.saveCapture(capture, keep)
            model.repeatOffers += summary.repeats.map { RepeatOffer(task: $0.task, suggestion: $0.suggestion) }
            model.refresh()
            let ids = Set(summary.all.map(\.id)), n = summary.all.count
            // Say where the slips went: a slip due later is in Schedule, not on today's Desk.
            let onDesk = model.items.filter { ids.contains($0.task.id) && ($0.view == .TODAY || $0.occurrence.status == .IN_PROGRESS) }.count
            var text = n == 1 ? "Filed 1 slip" : "Filed \(n) slips"
            if !summary.merged.isEmpty { text += " (\(summary.merged.count) added to a slip you already had)" }
            if onDesk < n { text += onDesk == 0 ? " · in Schedule" : " · \(onDesk) on the Desk, \(n - onDesk) in Schedule" }
            let id = captureId
            model.show(text, undo: summary.created.isEmpty ? nil : { [weak model] in
                _ = try? model?.tasks.withdrawCapture(id)
                model?.refresh()
            })
            RelayHaptics.confirm()
            reset()
            model.goPrimary(.desk)
            model.askForNotices()
        } catch {
            phase = .review
            message = "Couldn't file the slips. \(error)"
        }
    }
}

/// The dictation deck: record → correct the transcript → make slips. Typing is always available.
struct CaptureScreen: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var capture: CaptureModel
    @Environment(\.relayColors) private var c
    @FocusState private var focused: Bool

    private var status: String {
        switch capture.phase {
        case .recording: return "Listening"
        case .transcribing: return "Writing down what you said"
        case .extracting: return "Sorting into slips"
        default: return capture.transcript.isBlank ? "Ready" : "Ready – check the transcript"
        }
    }

    var body: some View {
        let recording = capture.phase == .recording, busy = capture.phase == .extracting || capture.phase == .transcribing
        let hasText = !capture.transcript.isBlank
        let editor = !recording && !busy && (hasText || capture.typing)
        VStack(spacing: 0) {
            BackBar(title: "Incoming dispatch") {
                if capture.phase != .idle || hasText || capture.typing { RelayButton("Start over", kind: .quiet) { capture.reset() } }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: Grid.x4) {
                    if !editor { Deck(status: status, recording: recording, busy: busy) }
                    if !recording && !busy && !editor {
                        SlipActions {
                            RelayButton(hasText ? "Record again" : "Record", kind: hasText || capture.typing ? .secondary : .signal, icon: "mic.fill") {
                                focused = false
                                Task { await capture.record(model) }
                            }
                            RelayButton("Type instead", kind: .secondary, icon: "keyboard") { capture.typing = true; focused = true }
                        }
                    }
                    if recording {
                        SlipActions {
                            RelayButton("Stop", kind: .primary, icon: "stop.fill") { capture.stop() }
                            RelayButton("Cancel", kind: .quiet) { capture.cancelRecording() }
                        }
                        MonoText("Cancel discards the recording. Audio never leaves this iPhone.")
                    }
                    if busy { MonoText(capture.phase == .transcribing ? "Transcribing on this iPhone. Nothing is sent anywhere." : "Nothing is filed until you check the slips.") }
                    if editor {
                        VStack(alignment: .leading, spacing: Grid.x1) {
                            MonoLabel(capture.sttEngine != nil ? "Transcript" : "Write what's on your mind")
                            TextField(tr("Call the dentist tomorrow, buy milk and eggs…"), text: $capture.transcript, axis: .vertical)
                                .relay(.body, c.ink).lineLimit(6...).focused($focused)
                                .padding(Grid.x4).background(c.paperRaised, in: RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
                                .overlay { RoundedRectangle(cornerRadius: Radii.control, style: .continuous).strokeBorder(focused ? c.ink : c.rule, lineWidth: focused ? 2 : 1) }
                                .accessibilityLabel(tr("Transcript"))
                                .onAppear { if capture.typing && !hasText { focused = true } }
                                // Also on the keyboard: on an iPad its shortcut bar can sit over the button below.
                                .toolbar {
                                    ToolbarItemGroup(placement: .keyboard) {
                                        Spacer()
                                        Button(tr("Make slips")) { focused = false; Task { await capture.extract(model) } }.disabled(!hasText)
                                    }
                                }
                        }
                        if let engine = capture.sttEngine {
                            MonoText("Heard with \(engine). Correct anything it got wrong – the original is kept in Archive.")
                        }
                    }
                    if let message = capture.message { Notice(message, tone: .signal) }
                }
                .padding(Grid.gutter).frame(maxWidth: 720).frame(maxWidth: .infinity)
            }
            .scrollDismissesKeyboard(.interactively)
            // Outside the scrolling area, so the keyboard never covers Make slips.
            if editor {
                Hairline()
                RelayButton("Make slips", icon: "doc.plaintext") { focused = false; Task { await capture.extract(model) } }
                    .disabled(!hasText).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, Grid.gutter).padding(.vertical, Grid.x2)
            }
        }
        .onDisappear {
            if capture.phase == .recording { capture.cancelRecording() }
            if capture.phase == .extracting { capture.phase = .idle }
        }
    }
}

/// Lamp, counter and level meter.
private struct Deck: View {
    let status: String, recording: Bool, busy: Bool
    @EnvironmentObject private var capture: CaptureModel
    @Environment(\.relayColors) private var c

    private func counter(_ now: Date) -> String {
        let s = Int(capture.startedAt.map { now.timeIntervalSince($0) } ?? 0)
        return String(format: "%02d:%02d", s / 60, s % 60)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: Grid.x2) {
            HStack(spacing: Grid.x2) {
                ToneGlyph(recording ? .signal : busy ? .delegation : .neutral, size: 12)
                MonoLabel(status, color: c.ink, lines: 2)
                if busy { ProgressView().tint(c.ink) }
            }
            .accessibilityElement(children: .combine)
            TimelineView(.periodic(from: .now, by: 0.5)) { tick in
                Text(tr(counter(tick.date))).relay(.timer, recording ? c.ink : c.inkMuted).lineLimit(1).minimumScaleFactor(0.4)
                    .accessibilityLabel(recording ? "Recording time \(counter(tick.date))" : "Not recording")
            }
            LevelMeter(dictation: capture.dictation, recording: recording)
        }
        .padding(Grid.x4).frame(maxWidth: .infinity, alignment: .leading)
        .background(c.paperSunken, in: RoundedRectangle(cornerRadius: Radii.slip, style: .continuous))
    }
}

private struct LevelMeter: View {
    @ObservedObject var dictation: Dictation
    let recording: Bool
    @Environment(\.relayColors) private var c

    var body: some View {
        VStack(alignment: .leading, spacing: Grid.x2) {
            HStack(spacing: 3) {
                ForEach(0..<24, id: \.self) { i in
                    Rectangle().fill(recording && Float(i) / 24 < dictation.level ? c.ink : c.rule).frame(height: 10)
                }
            }
            .accessibilityHidden(true)
            if recording && !dictation.partial.isEmpty { Text(verbatim: dictation.partial).relay(.body, c.inkMuted) }
        }
    }
}

// MARK: Review

/// The sorting table: one editable slip per task found. Each value shows where it came from – your words (solid),
/// a suggestion (dashed) or a default (plain). Nothing is stored until "File".
struct ReviewScreen: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var capture: CaptureModel
    @Environment(\.relayColors) private var c
    @State private var showTranscript = false

    var body: some View {
        let count = capture.drafts.filter { !$0.title.isBlank }.count
        // Open slips a new item would be added to instead of becoming a duplicate.
        let open = model.settings.automation.mergeDuplicates
            ? Array(Dictionary(model.items.filter { !$0.occurrence.status.isTerminal }.map { ($0.task.id, $0.task) }, uniquingKeysWith: { a, _ in a }).values) : []
        // Finished in the last day: said again, it becomes a new slip, and the review says so.
        let finished = model.items.filter { $0.occurrence.completedAt.map { $0 > model.now.minus(.ofHours(24)) } ?? false }.map(\.task)
        VStack(spacing: 0) {
            BackBar("Sort the slips")
            SlipPage {
                VStack(alignment: .leading, spacing: Grid.x2) {
                    if let ex = capture.outcome?.extraction.extractor {
                        MonoText(ex.kind == .LOCAL_LLM ? "Sorted on this iPhone · \(ex.label)" : "Sorted by the basic parser (no AI model)")
                    }
                    // The "AI is off" notice repeats the line above when the basic parser did the sorting.
                    ForEach(((capture.outcome?.notices ?? []) + (capture.outcome?.extraction.warnings ?? [])).filter { !$0.contains("basic parser") }, id: \.self) { Notice($0, tone: .signal) }
                    RelayButton(showTranscript ? "Hide transcript" : "Show transcript", kind: .quiet, icon: "text.quote") { showTranscript.toggle() }
                    if showTranscript {
                        Text(verbatim: capture.transcript).relay(.bodySmall, c.inkMuted)
                        VStack(alignment: .leading, spacing: Grid.x1) {
                            HStack(spacing: Grid.x2) { OriginMark(.stated); MonoText("from your words") }
                            HStack(spacing: Grid.x2) { OriginMark(.suggested); MonoText("a guess – check it") }
                            HStack(spacing: Grid.x2) { OriginMark(.default); MonoText("standard setting") }
                        }
                        .accessibilityElement(children: .combine)
                    }
                    if let message = capture.message { Notice(message, tone: .exception) }
                }
                .padding(.top, Grid.x3)
                if capture.drafts.isEmpty { Notice("No tasks found in that. Add a slip by hand, or go back and edit the transcript.") }
                // Bound by id, not by position: a position-based binding traps when a slip being edited is removed
                // or the list is emptied by filing (the crash the testers hit in round 1).
                ForEach(capture.drafts) { d in
                    let id = d.localId
                    let binding = Binding<DraftTask>(get: { capture.drafts.first { $0.localId == id } ?? d },
                                             set: { new in if let i = capture.drafts.firstIndex(where: { $0.localId == id }) { capture.drafts[i] = new } })
                    DraftSlip(draft: binding, n: (capture.drafts.firstIndex { $0.localId == d.localId } ?? 0) + 1, of: capture.drafts.count,
                              joins: Merging.targetFor(d, open)?.title, again: Merging.targetFor(d, finished)?.title)
                }
            }
            Hairline()
            SlipActions {
                RelayButton("Add slip", kind: .secondary, icon: "plus") { capture.addBlankDraft() }
                RelayButton(count == 1 ? "File 1 slip" : "File \(count) slips", icon: "checkmark") { capture.file(model) }
                    .disabled(count == 0 || capture.phase == .saved)
            }
            .padding(.horizontal, Grid.gutter).padding(.vertical, Grid.x2)
            .background(c.paper)
        }
    }
}

private struct DraftSlip: View {
    @Binding var draft: DraftTask
    let n: Int, of: Int, joins: String?, again: String?
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var capture: CaptureModel
    @Environment(\.relayColors) private var c

    var body: some View {
        let d = draft, editing = capture.editing.contains(d.localId)
        let today = model.now.atZone(model.zone).date
        DispatchSlip("Slip \(n) of \(of)", tone: d.needsClarification ? .signal : nil) {
            if d.needsClarification { StatusTag("Check this", .signal) } else if d.sourceText.isBlank { StatusTag("By hand", .neutral) }
        } content: {
            if !d.sourceText.isBlank {
                MonoLabel("You said")
                Text(verbatim: "“\(d.sourceText)”").relay(.bodySmall, c.inkMuted)
            }
            if editing {
                FieldsEditor(title: $draft.title, notes: $draft.notes, deadline: $draft.deadline, reminder: $draft.reminder, recurrence: $draft.recurrence)
            } else {
                SlipTitle(d.title.isBlank ? "Untitled – press Edit" : d.title)
                if let joins {
                    Notice("You already have “\(joins)”. Filing adds this to it instead of making a second slip.", tone: .deferred, title: "Already on your desk")
                } else if let again {
                    Notice("You finished “\(again)” in the last day. Filing this makes a new slip.", tone: .deferred, title: "Done earlier")
                }
                if !d.checklist.isEmpty {
                    FieldRow("List", "\(d.checklist.count) items", origin: .suggested)
                    ForEach(d.checklist, id: \.self) { Text(verbatim: "☐  " + $0.text).relay(.bodySmall, c.ink) }
                }
                if let alert = d.alert { FieldRow("Alert", alertLabel(alert), origin: .stated) }
                if let due = d.deadline { FieldRow("Due", Format.deadline(due.value, today).capitalizedFirst, origin: due.provenance.origin) }
                else { FieldRow("Due", "No deadline", origin: .default) }
                if let r = d.reminder { FieldRow("Reminds", Format.interval(r.interval).capitalizedFirst, origin: r.provenance.origin) }
                if let r = d.recurrence { FieldRow("Repeats", Format.recurrence(r.value).capitalizedFirst, origin: r.provenance.origin) }
                else { FieldRow("Repeats", "Once", origin: d.recurrenceUnspecified ? .default : .stated) }
                if let k = d.category { FieldRow("Kind", k.value.rawValue.prettyEnum, origin: k.provenance.origin) }
                if let first = d.people.first { FieldRow("People", d.people.map(\.value).joined(separator: ", "), origin: first.provenance.origin, verbatim: true) }
                if !d.constraints.isEmpty { FieldRow("Conditions", d.constraints.joined(separator: "; "), verbatim: true) }
                ForEach(d.clarifications.filter { $0.answer == nil }, id: \.self) { Notice($0.question, tone: .signal, title: "Open question – fix it in Edit") }
            }
        } stub: {
            SlipActions {
                RelayButton(editing ? "Done editing" : "Edit", kind: editing ? .primary : .secondary, icon: "pencil") {
                    capture.editing.formSymmetricDifference([d.localId])
                }
                RelayButton("Remove", kind: .quiet, icon: "xmark") { capture.drafts.removeAll { $0.localId == d.localId } }
            }
            .padding(.top, Grid.x1)
        }
    }
}

// MARK: Editor

private struct Repeat: Hashable { var frequency: Frequency?, interval = 1 }

/// Edits what a slip says: task, deadline, reminder rhythm, repetition and notes. Anything changed here is
/// marked "Set by you".
struct FieldsEditor: View {
    @Binding var title: String
    @Binding var notes: String?
    @Binding var deadline: Sourced<Deadline>?
    @Binding var reminder: ReminderPolicy?
    @Binding var recurrence: Sourced<RecurrenceRule>?
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c

    private var today: LocalDate { model.now.atZone(model.zone).date }

    private func field(_ label: String, _ text: Binding<String>, prompt: String) -> some View {
        VStack(alignment: .leading, spacing: Grid.x1) {
            MonoLabel(label)
            TextField(prompt, text: text, axis: .vertical).relay(.body, c.ink).lineLimit(1...6)
                .padding(Grid.x3).frame(minHeight: Grid.touch).background(c.paper, in: RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: Radii.control, style: .continuous).strokeBorder(c.rule, lineWidth: 1) }
                .accessibilityLabel(label)
        }
    }

    private func setDeadline(_ change: (inout Deadline) -> Void) {
        var d = deadline?.value ?? Deadline(date: today)
        change(&d)
        d.phrase = nil
        deadline = Sourced(d, .USER_EDITED)
    }

    var body: some View {
        let hasDue = Binding(get: { deadline != nil }, set: { on in if on { setDeadline { _ in } } else { deadline = nil } })
        let hasTime = Binding(get: { deadline?.value.time != nil }, set: { on in setDeadline { $0.time = on ? LocalTime(9, 0) : nil } })
        let date = Binding<Date>(
            get: { ZonedDateTime.of(deadline?.value.date ?? today, deadline?.value.time ?? LocalTime(12, 0), model.zone).instant.date },
            set: { picked in
                let z = Instant(date: picked).atZone(model.zone)
                setDeadline { $0.date = z.date; if $0.time != nil { $0.time = LocalTime(z.time.hour, z.time.minute) }; $0.endDate = nil }
            })
        let preset = Binding<ReminderPreset?>(get: { reminder?.preset }, set: { p in
            reminder = p.map { ReminderPolicy(interval: $0.defaultInterval, preset: $0, provenance: .USER_EDITED, alert: reminder?.alert) }
        })
        let rep = Binding<Repeat>(get: { Repeat(frequency: recurrence?.value.frequency, interval: recurrence?.value.interval ?? 1) }, set: { r in
            recurrence = r.frequency.map {
                Sourced(RecurrenceRule(frequency: $0, interval: r.interval, time: deadline?.value.time, startDate: deadline?.value.date ?? today), .USER_EDITED)
            }
        })
        VStack(alignment: .leading, spacing: Grid.x3) {
            field("Task", $title, prompt: "What needs doing")
            Toggle(isOn: hasDue) { MonoLabel("Has a deadline", color: c.ink) }.tint(c.completion)
            if deadline != nil {
                DatePicker(selection: date, displayedComponents: deadline?.value.time != nil ? [.date, .hourAndMinute] : [.date]) { MonoLabel("Due", color: c.ink) }
                Toggle(isOn: hasTime) { MonoLabel("At a set time", color: c.ink) }.tint(c.completion)
            }
            HStack {
                MonoLabel("Remind", color: c.ink).frame(maxWidth: .infinity, alignment: .leading)
                Picker(tr("Remind"), selection: preset) {
                    Text(tr("Usual")).tag(ReminderPreset?.none)
                    ForEach(ReminderPreset.allCases.filter { $0 != .CUSTOM }, id: \.self) { Text(tr($0.rawValue.prettyEnum)).tag(ReminderPreset?.some($0)) }
                }
            }
            HStack {
                MonoLabel("Repeat", color: c.ink).frame(maxWidth: .infinity, alignment: .leading)
                Picker(tr("Repeat"), selection: rep) {
                    Text(tr("One-off")).tag(Repeat())
                    Text(tr("Every day")).tag(Repeat(frequency: .DAILY))
                    Text(tr("Every week")).tag(Repeat(frequency: .WEEKLY))
                    Text(tr("Every 2 weeks")).tag(Repeat(frequency: .WEEKLY, interval: 2))
                    Text(tr("Every month")).tag(Repeat(frequency: .MONTHLY))
                    Text(tr("Every year")).tag(Repeat(frequency: .YEARLY))
                    // Keeps an unusual rhythm someone dictated selectable instead of silently changing it.
                    if let r = recurrence?.value, ![1, 2].contains(r.interval) || (r.interval == 2 && r.frequency != .WEEKLY) {
                        Text(tr(Format.recurrence(r).capitalizedFirst)).tag(Repeat(frequency: r.frequency, interval: r.interval))
                    }
                }
            }
            field("Notes", Binding(get: { notes ?? "" }, set: { notes = $0.isBlank ? nil : $0 }), prompt: "Anything else worth keeping")
        }
        .tint(c.ink)
    }
}
