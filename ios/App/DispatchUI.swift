import RelayDesign
import SpillwayCore
import SwiftUI

private extension JobState {
    var label: String {
        switch self {
        case .QUEUED: return "Queued"
        case .WORKING: return "In transit"
        case .NEEDS_INPUT: return "Needs you"
        case .COMPLETED: return "Delivered"
        case .FAILED: return "Returned"
        case .CANCELLED: return "Cancelled"
        }
    }

    var tone: Tone {
        switch self {
        case .QUEUED, .WORKING: return .delegation
        case .NEEDS_INPUT: return .signal
        case .COMPLETED: return .completion
        case .FAILED: return .exception
        case .CANCELLED: return .neutral
        }
    }
}

/// A labelled text box in the app's style.
struct LabeledField: View {
    let label: String
    @Binding var text: String
    var prompt = ""
    var secure = false
    @Environment(\.relayColors) private var c

    var body: some View {
        VStack(alignment: .leading, spacing: Grid.x1) {
            MonoLabel(label)
            Group {
                if secure { SecureField(prompt, text: $text) } else { TextField(prompt, text: $text, axis: .vertical).lineLimit(1...6) }
            }
            .relay(.body, c.ink).autocorrectionDisabled(secure).textInputAutocapitalization(secure ? .never : .sentences)
            .padding(Grid.x3).frame(minHeight: Grid.touch)
            .background(c.paperRaised, in: RoundedRectangle(cornerRadius: Radii.control, style: .continuous))
            .overlay { RoundedRectangle(cornerRadius: Radii.control, style: .continuous).strokeBorder(c.rule, lineWidth: 1) }
            .accessibilityLabel(label)
        }
    }
}

/// Dispatch: slips handed to an AI provider, with every step and anything that needs the user's say-so.
struct DispatchScreen: View {
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var dispatch: Dispatch

    var body: some View {
        let jobs = dispatch.jobs
        let needs = jobs.filter { $0.state == .NEEDS_INPUT }, moving = jobs.filter { $0.state == .QUEUED || $0.state == .WORKING }
        let closed = jobs.filter(\.state.isTerminal)
        SlipPage {
            DestinationHeader(title: "Dispatch", status: "\(moving.count) in transit · \(needs.count) need\(needs.count == 1 ? "s" : "") you") {
                RelayIconButton("key", "AI providers") { model.open(.providers) }
            }
            if jobs.isEmpty {
                EmptyState("Nothing forwarded", model.settings.providers.isEmpty
                    ? "Connect an AI provider with your own key, then open a slip and choose Hand to AI. Every step is tracked here, and nothing is sent or bought without your say-so."
                    : "Open a slip and choose Hand to AI. Every step is tracked here, with anything that needs your say-so.", icon: "paperplane") {
                    if model.settings.providers.isEmpty { RelayButton("Connect a provider", kind: .secondary, icon: "key") { model.open(.providers) } }
                }
            }
            list("Needs you", needs)
            list("In transit", moving)
            list("Closed", closed)
        }
    }

    @ViewBuilder private func list(_ title: String, _ jobs: [AgentJob]) -> some View {
        if !jobs.isEmpty {
            SectionHeader(title, count: jobs.count)
            ForEach(jobs) { job in
                DispatchSlip("Forwarded", ref: refNumber("J", job.id), tone: job.state.tone, tapLabel: "Open \(job.taskTitle)", onTap: { model.open(.job(job.id)) }) {
                    StatusTag(job.state.label, job.state.tone)
                } content: {
                    SlipTitle(job.taskTitle)
                    MonoText(dispatch.config(job.providerId)?.displayName ?? "Provider removed")
                    if let last = job.steps.last { MonoText(last.text, lines: 2) }
                }
            }
        }
    }
}

/// One forwarded slip: what the AI did, what it asks, and what came back.
struct JobScreen: View {
    let jobId: String
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var dispatch: Dispatch
    @Environment(\.relayColors) private var c
    @Environment(\.openURL) private var openURL
    @State private var answer = ""

    var body: some View {
        VStack(spacing: 0) {
            BackBar("Forwarded slip")
            SlipPage {
                if let job = dispatch.job(jobId) { content(job) } else { EmptyState("Not found", "This job is no longer stored.", icon: "questionmark") }
            }
        }
    }

    @ViewBuilder private func content(_ job: AgentJob) -> some View {
        DispatchSlip("Forwarded", ref: refNumber("J", job.id), tone: job.state.tone) {
            StatusTag(job.state.label, job.state.tone)
        } content: {
            SlipTitle(job.taskTitle, lines: 6)
            FieldRow("Carrier", dispatch.config(job.providerId)?.displayName ?? "Provider removed")
            FieldRow("Started", Format.whenShort(Instant(epochMilli: job.createdAtEpochMs), model.now, model.zone))
            if job.inputTokens + job.outputTokens > 0 { FieldRow("Usage", "\(job.inputTokens + job.outputTokens) tokens") }
        }
        .padding(.top, Grid.x3)

        if dispatch.running.contains(job.id) {
            HStack(spacing: Grid.x2) { ProgressView().tint(c.ink); MonoText("Working. You can leave this screen.") }
        }
        if let pending = job.pending { ask(job, pending) }
        if let failure = job.failure { Notice(failure, tone: .exception, title: "Returned") }
        if let result = job.result { outcome(result) }

        if !job.state.isTerminal {
            SlipActions {
                if job.pending == nil && !dispatch.running.contains(job.id) {
                    RelayButton("Carry on", kind: .secondary, icon: "play") { dispatch.start(job.id) }
                }
                RelayButton("Cancel the job", kind: .destructive, icon: "xmark") { Task { await dispatch.cancel(job.id) } }
            }
            MonoText("Cancelling hands the slip back to you. Anything already done stays done and is listed below.")
        }

        SectionHeader("Route", count: job.steps.count)
        ForEach(Array(job.steps.enumerated()), id: \.offset) { _, step in
            HStack(alignment: .firstTextBaseline, spacing: Grid.x2) {
                MonoLabel(Format.time(Instant(epochMilli: step.atEpochMs).atZone(model.zone).time))
                Text(tr(step.text)).relay(.bodySmall, step.kind == .ERROR || step.kind == .BLOCKER ? c.exception : c.ink)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        if !job.sources.isEmpty {
            SectionHeader("Sources", count: job.sources.count)
            ForEach(job.sources, id: \.self) { link($0) }
        }
        RelayButton("Open the slip", kind: .quiet, icon: "doc.plaintext") { model.open(.occurrence(job.occurrenceId)) }
    }

    @ViewBuilder private func link(_ text: String) -> some View {
        if let url = URL(string: text), url.scheme?.hasPrefix("http") == true {
            Button { openURL(url) } label: { Text(tr(text)).relay(.bodySmall, c.ink).underline().multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading) }
                .buttonStyle(.plain).frame(minHeight: Grid.touch).accessibilityHint(tr("Opens in the browser"))
        } else {
            Text(tr(text)).relay(.bodySmall, c.inkMuted)
        }
    }

    @ViewBuilder private func ask(_ job: AgentJob, _ pending: PendingInput) -> some View {
        switch pending {
        case .question(_, let question):
            Notice(question, tone: .signal, title: "The AI asks")
            LabeledField(label: "Your answer", text: $answer)
            RelayButton("Send answer", icon: "arrow.up") {
                let text = answer.trimmed
                guard !text.isEmpty else { return }
                answer = ""
                Task { await dispatch.answer(job.id, text) }
            }
        case .approval(_, _, let card, let reason):
            DispatchSlip("Approval needed", tone: .signal) {
                SlipTitle(card.title, lines: 4)
                ForEach(card.fields, id: \.self) { FieldRow($0.label, $0.value, verbatim: true) } // exactly what will be used
                MonoText(reason)
                if let warning = card.warning { Notice(warning, tone: .exception) }
            } stub: {
                SlipActions {
                    RelayButton("Approve", kind: .confirm, icon: "checkmark") { Task { await dispatch.decide(job.id, approve: true) } }
                    RelayButton("Decline", kind: .secondary, icon: "xmark") { Task { await dispatch.decide(job.id, approve: false) } }
                }
            }
            MonoText("Nothing happens until you approve. Declining tells the AI to find another way or stop.")
        case .confirmOutcome(_, let actionKey, let question):
            Notice(question, tone: .signal, title: "Did it happen?")
            SlipActions {
                if let record = dispatch.ledger(actionKey), record.tool == HandOffMessageTool.name, let url = HandOffMessageTool.link(record.argumentsJson) {
                    RelayButton("Open the message", icon: "square.and.pencil") { openURL(url) }
                }
                RelayButton("Yes, it did", kind: .confirm, icon: "checkmark") { Task { await dispatch.confirmOutcome(job.id, happened: true) } }
                RelayButton("No", kind: .secondary, icon: "xmark") { Task { await dispatch.confirmOutcome(job.id, happened: false) } }
            }
        }
    }

    @ViewBuilder private func outcome(_ result: JobResult) -> some View {
        SectionHeader(result.verified ? "Delivered and verified" : "Result – not verified")
        Text(verbatim: result.summary).relay(.body, c.ink).textSelection(.enabled)
        if !result.verified { Notice("The AI could not prove this was done. Check it, then mark the slip done yourself.", tone: .signal) }
        ForEach(result.evidence, id: \.self) { EvidenceLine($0) }
        ForEach(result.artifacts, id: \.self) { a in
            SectionHeader(a.title)
            Text(verbatim: a.content).relay(.bodySmall, c.ink).textSelection(.enabled)
            ForEach(a.links, id: \.self) { link($0) }
        }
    }
}

/// Before a slip is forwarded: who gets it, what they will see, and anything to add.
struct DelegateScreen: View {
    let occurrenceId: String
    @EnvironmentObject private var model: AppModel
    @EnvironmentObject private var dispatch: Dispatch
    @Environment(\.relayColors) private var c
    @State private var providerId: String?
    @State private var extra = ""
    @State private var sending = false

    var body: some View {
        let providers = model.settings.providers
        let chosen = providers.first { $0.id == (providerId ?? model.settings.defaultProviderId) } ?? providers.first
        VStack(spacing: 0) {
            BackBar("Hand to AI")
            SlipPage {
                if let item = model.items.first(where: { $0.occurrence.id == occurrenceId }) {
                    SlipTitle(item.task.title, lines: 4).padding(.top, Grid.x3)
                    if !dispatch.available {
                        Notice("Spillway's storage isn't available, so jobs can't be tracked right now.", tone: .exception)
                    } else if let chosen {
                        if providers.count > 1 {
                            HStack {
                                Text(tr("Provider")).relay(.body, c.ink).frame(maxWidth: .infinity, alignment: .leading)
                                Picker(tr("Provider"), selection: Binding(get: { chosen.id }, set: { providerId = $0 })) {
                                    ForEach(providers) { Text(tr($0.displayName)).tag($0.id) }
                                }
                            }
                            .frame(minHeight: Grid.touch)
                        }
                        LabeledField(label: "Anything to add (optional)", text: $extra, prompt: "e.g. somewhere quiet, under 40 €")
                        SectionHeader("Task details to share")
                        Text(verbatim: BriefBuilder.build(item.task, extraInstructions: extra.trimmed))
                            .relay(.bodySmall, c.ink).frame(maxWidth: .infinity, alignment: .leading)
                        SectionHeader("What leaves this iPhone")
                        ForEach(PrivacyDisclosure.build(chosen, model.settings.policy, searchProvider: SecretStore.get(braveKeyRef) == nil ? nil : "Brave Search"), id: \.self) { section in
                            MonoLabel(section.heading)
                            ForEach(section.lines, id: \.self) { Text(tr("· " + $0)).relay(.bodySmall, c.ink).frame(maxWidth: .infinity, alignment: .leading) }
                        }
                        MonoText("Reminders for this slip pause while the AI works. \(chosen.billingLabel).")
                        RelayButton(sending ? "Forwarding…" : "Forward to \(chosen.displayName)", kind: .delegate, icon: "paperplane") { forward(item, chosen) }
                            .disabled(sending)
                    } else {
                        Notice("Connect an AI provider with your own key first. Spillway has no server and no account: your iPhone talks to the provider directly.", title: "No provider yet")
                        RelayButton("Connect a provider", icon: "key") { model.open(.providers) }
                    }
                } else {
                    EmptyState("Slip not found", "It may have been removed.", icon: "questionmark")
                }
            }
        }
    }

    private func forward(_ item: TaskItem, _ provider: ProviderConfig) {
        sending = true
        Task {
            // Asked here, where it is clear why: the AI can look at the calendar only on this iPhone.
            if model.settings.policy.calendar != .OFF { _ = await model.calendar.request() }
            model.update { $0.disclosureAccepted.insert(provider.id) }
            let job = await dispatch.delegate(item, providerId: provider.id, extraInstructions: extra.trimmed.isEmpty ? nil : extra.trimmed)
            sending = false
            if let job {
                model.path.removeLast()
                model.open(.job(job.id))
            }
        }
    }
}

/// Settings › AI providers: keys, what the AI may do, and what it may know about the user.
struct ProvidersScreen: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.relayColors) private var c
    @State private var kind = ProviderKind.ANTHROPIC
    @State private var modelName = "claude-opus-5-5"
    @State private var baseUrl = ""
    @State private var key = ""
    @State private var braveKey = ""
    @State private var hasBrave = SecretStore.get(braveKeyRef) != nil

    private func name(_ k: ProviderKind) -> String {
        switch k {
        case .ANTHROPIC: return "Anthropic (Claude)"
        case .OPENAI: return "OpenAI"
        case .XAI: return "xAI (Grok)"
        case .OPENAI_COMPATIBLE: return "Other (OpenAI-compatible)"
        }
    }

    var body: some View {
        VStack(spacing: 0) {
            BackBar("AI providers")
            SlipPage {
                Notice("Spillway has no server. Keys are kept in this iPhone's Keychain and are sent only to the provider they belong to. Usage is billed by that provider.", title: "Your own key")

                SectionHeader("Connected", count: model.settings.providers.count)
                ForEach(model.settings.providers) { p in
                    DispatchSlip(p.vendor, tone: p.id == model.settings.defaultProviderId ? .delegation : .neutral) {
                        if p.id == model.settings.defaultProviderId { StatusTag("Default", .delegation) }
                    } content: {
                        SlipTitle(p.displayName)
                        MonoText("\(p.model) · \(p.billingLabel)")
                    } stub: {
                        SlipActions {
                            if p.id != model.settings.defaultProviderId {
                                RelayButton("Make default", kind: .secondary) { model.update { $0.defaultProviderId = p.id } }
                            }
                            RelayButton("Disconnect", kind: .destructive, icon: "trash") {
                                SecretStore.put(p.credentialRef, nil)
                                model.update { s in
                                    s.providers.removeAll { $0.id == p.id }
                                    if s.defaultProviderId == p.id { s.defaultProviderId = s.providers.first?.id }
                                }
                            }
                        }
                    }
                }

                SectionHeader("Connect a provider")
                HStack {
                    Text(tr("Provider")).relay(.body, c.ink).frame(maxWidth: .infinity, alignment: .leading)
                    Picker(tr("Provider"), selection: $kind) { ForEach(ProviderKind.allCases, id: \.self) { Text(tr(name($0))).tag($0) } }
                }
                .frame(minHeight: Grid.touch)
                .onChange(of: kind) { _, k in modelName = k == .ANTHROPIC ? "claude-opus-5-5" : "" }
                LabeledField(label: "Model", text: $modelName, prompt: "The model's id, as the provider writes it")
                if kind == .OPENAI_COMPATIBLE { LabeledField(label: "Address", text: $baseUrl, prompt: "https://…/v1") }
                LabeledField(label: "API key", text: $key, prompt: "Paste the key", secure: true)
                RelayButton("Connect", icon: "key") { connect() }
                    .disabled(key.trimmed.isEmpty || modelName.trimmed.isEmpty || (kind == .OPENAI_COMPATIBLE && !baseUrl.trimmed.hasPrefix("https://")))

                SectionHeader("What the AI may do")
                ToggleRow("Look things up on the web", isOn: Binding(get: { model.settings.policy.research == .AUTOMATIC }, set: { on in model.update { $0.policy.research = on ? .AUTOMATIC : .OFF } }),
                          detail: "Opening hours, prices, options. Your slip's wording is part of the search.")
                ToggleRow("Calendar", isOn: Binding(get: { model.settings.policy.calendar != .OFF }, set: { on in model.update { $0.policy.calendar = on ? .APPROVAL_REQUIRED : .OFF } }),
                          detail: "Read when you are free; adding an event always asks you first.")
                ToggleRow("Messages", isOn: Binding(get: { model.settings.policy.messaging.mode != .OFF }, set: { on in model.update { $0.policy.messaging.mode = on ? .APPROVAL_REQUIRED : .OFF } }),
                          detail: "The AI writes the message and opens it in your own app. You press send.")
                MonoText("Buying is off. Spillway on iPhone never pays for anything.")

                SectionHeader("Web search")
                if hasBrave {
                    SettingRow("Brave Search", value: "Connected")
                    RelayButton("Remove the search key", kind: .quiet, icon: "trash") { SecretStore.put(braveKeyRef, nil); hasBrave = false }
                } else {
                    MonoText("Optional. Claude and OpenAI search by themselves; other providers need a Brave Search key to search the web.")
                    LabeledField(label: "Brave Search key", text: $braveKey, prompt: "Paste the key", secure: true)
                    RelayButton("Save the search key", kind: .secondary) {
                        if SecretStore.put(braveKeyRef, braveKey.trimmed) { hasBrave = true; braveKey = "" }
                    }
                    .disabled(braveKey.trimmed.isEmpty)
                }

                SectionHeader("About you")
                MonoText("Shared with the AI only when a job asks for it, e.g. to suggest somewhere nearby.")
                LabeledField(label: "Home city", text: pref(\.homeCity))
                LabeledField(label: "Usual budget", text: pref(\.dateBudget), prompt: "e.g. 50 € for a dinner")
                LabeledField(label: "Food needs", text: pref(\.dietary), prompt: "e.g. vegetarian")
            }
        }
    }

    private func pref(_ key: WritableKeyPath<UserPreferences, String?>) -> Binding<String> {
        Binding(get: { model.settings.preferences[keyPath: key] ?? "" }, set: { v in model.update { $0.preferences[keyPath: key] = v.isEmpty ? nil : v } })
    }

    private func connect() {
        let id = UUID().uuidString.lowercased(), ref = "provider." + id
        guard SecretStore.put(ref, key.trimmed) else { model.show("The Keychain refused to store the key."); return }
        let config = ProviderConfig(id: id, kind: kind, displayName: "\(name(kind)) · \(modelName.trimmed)", model: modelName.trimmed,
                                    baseUrl: kind == .OPENAI_COMPATIBLE ? baseUrl.trimmed : nil, credentialRef: ref)
        model.update { s in
            s.providers.append(config)
            if s.defaultProviderId == nil { s.defaultProviderId = id }
        }
        key = ""
        model.show("Connected \(config.displayName)")
    }
}
