import RelayDesign
import Contacts
import EventKit
import Foundation
import SpillwayCore
import UIKit
import UserNotifications

let braveKeyRef = "search.brave"

/// AI jobs and their write-ahead action ledger, in the same SQLite file as the slips.
final class SQLiteJobStore: JobStore, @unchecked Sendable {
    private let rows: RowStore
    init(_ rows: RowStore) { self.rows = rows }

    func load(_ id: String) throws -> AgentJob? { try rows.get(AgentJob.self, "job", id) }

    func save(_ job: AgentJob) throws {
        try rows.transaction {
            if let cur = try rows.get(AgentJob.self, "job", job.id), cur.version != job.version - 1 {
                throw ConcurrentModification("job \(job.id): stored v\(cur.version), writing v\(job.version)")
            }
            try rows.put("job", job.id, k1: job.occurrenceId, k2: job.state.rawValue, n: job.updatedAtEpochMs, job)
        }
    }

    func all() -> [AgentJob] { (try? rows.query(AgentJob.self, "job", "1 ORDER BY n DESC")) ?? [] }
    func ledger(_ key: String) throws -> ActionRecord? { try rows.get(ActionRecord.self, "ledger", key) }
    func putLedger(_ record: ActionRecord) throws { try rows.put("ledger", record.key, k1: record.jobId, k2: record.tool, n: record.updatedAtEpochMs, record) }
    func ledgerForJob(_ jobId: String) throws -> [ActionRecord] { try rows.query(ActionRecord.self, "ledger", "k1 = ?", [jobId]) }
    func successfulPurchases() throws -> [ActionRecord] {
        try rows.query(ActionRecord.self, "ledger", "k2 = ?", ["checkout_order"]).filter { $0.status == .SUCCEEDED }
    }
}

/// The phone talks to the provider directly; there is no Spillway server in between.
let httpSend: HttpSend = { request in
    guard let url = URL(string: request.url) else { throw ProviderError("Bad address: \(request.url)", retryable: false) }
    var r = URLRequest(url: url, timeoutInterval: 180)
    r.httpMethod = request.method
    request.headers.forEach { r.setValue($0.value, forHTTPHeaderField: $0.key) }
    r.httpBody = request.body.map { Data($0.utf8) }
    do {
        let (data, response) = try await URLSession.shared.data(for: r)
        return HttpResponse((response as? HTTPURLResponse)?.statusCode ?? 0, String(decoding: data, as: UTF8.self))
    } catch { throw NetworkError(error.localizedDescription) }
}

// MARK: tools that act on this iPhone

private func parseLocal(_ s: String, _ field: String) throws -> Date {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = .current
    for format in ["yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd'T'HH:mm:ss"] {
        f.dateFormat = format
        if let d = f.date(from: s) { return d }
    }
    throw ToolArgumentError("\(field) must be a local date-time like 2025-12-13T19:00")
}

private func localText(_ d: Date) -> String {
    let f = DateFormatter()
    f.locale = Locale(identifier: "en_US_POSIX"); f.dateFormat = "yyyy-MM-dd'T'HH:mm"
    return f.string(from: d)
}

private var calendarAllowed: Bool { EKEventStore.authorizationStatus(for: .event) == .fullAccess }

/// Free/busy for a time range. Titles are included only for the requested range.
struct ReadCalendarTool: AgentTool {
    let store: EKEventStore
    let spec = ToolSpec("read_calendar", "List the user's calendar events between two local date-times (ISO, e.g. 2025-12-13T00:00).",
                        schema(["from", "to"], ["from": prop("string", "Start, local ISO date-time"), "to": prop("string", "End, local ISO date-time")]))
    let sideEffect = false
    func propose(_ args: JSON) async throws -> ProposedAction? { .readCalendar(from: try args.str("from"), to: try args.str("to")) }

    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        guard calendarAllowed else { return ToolOutcome(.FAILED, "Calendar access is not granted. Ask the user about their availability instead.") }
        let from = try parseLocal(try args.str("from"), "from"), to = try parseLocal(try args.str("to"), "to")
        guard to > from, to.timeIntervalSince(from) <= 62 * 86_400 else { throw ToolArgumentError("Range must be positive and at most 62 days") }
        let rows = store.events(matching: store.predicateForEvents(withStart: from, end: to, calendars: nil)).sorted { $0.startDate < $1.startDate }.prefix(80).map { e in
            (e.isAllDay ? "all day \(localText(e.startDate).prefix(10))" : "\(localText(e.startDate)) – \(localText(e.endDate))") + ": " + (e.title ?? "(busy)")
        }
        return ToolOutcome(.SUCCEEDED, rows.isEmpty ? "No events in that range." : rows.joined(separator: "\n"), evidence: .RESEARCH)
    }
}

/// Creates an event and remembers which one belongs to the idempotency key, so a retry after a crash finds the
/// event instead of creating a duplicate. The result is verified by reading the event back.
struct CreateCalendarEventTool: AgentTool {
    let store: EKEventStore
    let spec = ToolSpec("create_calendar_event", "Add an event to the user's calendar. Times are local ISO date-times.",
                        schema(["title", "start", "end"], [
                            "title": prop("string", "Event title"), "start": prop("string", "Start, local ISO date-time"), "end": prop("string", "End, local ISO date-time"),
                            "location": prop("string", "Optional location"), "description": prop("string", "Optional notes, may include source links"),
                            "calendar": prop("string", "Optional calendar name"),
                        ]))
    let sideEffect = true
    func propose(_ args: JSON) async throws -> ProposedAction? {
        .createCalendarEvent(title: try args.str("title"), start: try args.str("start"), end: try args.str("end"), location: args.optStr("location"), calendar: args.optStr("calendar"))
    }

    private func existing(_ key: String) -> EKEvent? {
        UserDefaults.standard.string(forKey: "calendar-event." + key).flatMap { store.event(withIdentifier: $0) }
    }

    private func verified(_ e: EKEvent) -> ToolOutcome {
        ToolOutcome(.SUCCEEDED, "Calendar event created and verified.", externalRef: "calendar-event:\(e.eventIdentifier ?? "")",
                    evidence: .CALENDAR_EVENT_VERIFIED, userNote: "Added to your calendar")
    }

    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        guard calendarAllowed else { return ToolOutcome(.FAILED, "Calendar access is not granted.") }
        if let e = existing(idempotencyKey) { return verified(e) }
        let start = try parseLocal(try args.str("start"), "start"), end = try parseLocal(try args.str("end"), "end")
        guard end > start else { throw ToolArgumentError("end must be after start") }
        let wanted = args.optStr("calendar")?.lowercased()
        let writable = store.calendars(for: .event).filter(\.allowsContentModifications)
        guard let calendar = writable.first(where: { $0.title.lowercased() == wanted }) ?? store.defaultCalendarForNewEvents ?? writable.first else {
            return ToolOutcome(.FAILED, "No writable calendar on this iPhone.")
        }
        let event = EKEvent(eventStore: store)
        event.calendar = calendar
        event.title = try args.str("title")
        event.startDate = start; event.endDate = end
        event.location = args.optStr("location")
        event.notes = (args.optStr("description") ?? "") + "\n\nAdded by Spillway"
        do { try store.save(event, span: .thisEvent, commit: true) } catch { throw NetworkError("The calendar did not confirm the event: \(error.localizedDescription)") }
        UserDefaults.standard.set(event.eventIdentifier, forKey: "calendar-event." + idempotencyKey)
        guard let saved = existing(idempotencyKey) else { throw NetworkError("Event not found after saving") }
        return verified(saved)
    }

    func reconcile(_ idempotencyKey: String, _ args: JSON) async throws -> ToolOutcome? {
        guard calendarAllowed else { return nil }
        return existing(idempotencyKey).map(verified) ?? ToolOutcome(.FAILED, "Not created")
    }
}

struct FindContactTool: AgentTool {
    let spec = ToolSpec("find_contact", "Look up a person in the user's contacts by name. Returns phone numbers and e-mail addresses.",
                        schema(["name"], ["name": prop("string", "Name as the user said it, e.g. 'Mum' or 'Anna'")]))
    let sideEffect = false
    func propose(_ args: JSON) async throws -> ProposedAction? { nil }

    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        let q = try args.str("name")
        guard CNContactStore.authorizationStatus(for: .contacts) == .authorized else {
            return ToolOutcome(.FAILED, "Contacts access is not granted. Ask the user for the number or address.")
        }
        let keys = [CNContactFormatter.descriptorForRequiredKeys(for: .fullName), CNContactPhoneNumbersKey as CNKeyDescriptor, CNContactEmailAddressesKey as CNKeyDescriptor]
        let found = (try? CNContactStore().unifiedContacts(matching: CNContact.predicateForContacts(matchingName: q), keysToFetch: keys)) ?? []
        var out = [String](), names = Set<String>()
        for c in found {
            let name = CNContactFormatter.string(from: c, style: .fullName) ?? q
            for p in c.phoneNumbers where out.count < 12 { out.append("\(name) – phone \(p.value.stringValue)"); names.insert(name) }
            for e in c.emailAddresses where out.count < 12 { out.append("\(name) – email \(e.value)"); names.insert(name) }
        }
        if out.isEmpty { return ToolOutcome(.SUCCEEDED, "No contact matches \"\(q)\". Ask the user.") }
        return ToolOutcome(.SUCCEEDED, out.joined(separator: "\n") + (names.count > 1 ? "\nSeveral people match – ask the user which one." : ""))
    }
}

private let messageSchema = schema(["channel", "recipient_name", "address", "body"], [
    "channel": prop("string", "sms, email or whatsapp"), "recipient_name": prop("string", "Who it is for"),
    "address": prop("string", "Phone number or e-mail"), "body": prop("string", "Message text"),
])

/// Writes a message draft. Nothing is sent.
struct DraftMessageTool: AgentTool {
    let spec = ToolSpec("draft_message", "Prepare a message draft for the user to review. Does NOT send anything.", messageSchema)
    let sideEffect = false
    func propose(_ args: JSON) async throws -> ProposedAction? { nil }
    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        ToolOutcome(.SUCCEEDED, "Draft saved (not sent): to \(try args.str("recipient_name")) via \(try args.str("channel")): \(try args.str("body"))",
                    externalRef: "draft:\(idempotencyKey.suffix(12))", evidence: .MESSAGE_DRAFT, userNote: "Draft ready – not sent")
    }
}

/// Hands a message to the user's own app (Messages, Mail, WhatsApp). The user presses send there and confirms
/// here; only then does it count as sent. An iPhone app cannot send a text by itself, so this is the only way.
struct HandOffMessageTool: AgentTool {
    static let name = "hand_off_message"
    let spec = ToolSpec(HandOffMessageTool.name, "Open the user's messaging app with the message filled in, for them to send. This is the only way to send a message.", messageSchema)
    let sideEffect = true
    func propose(_ args: JSON) async throws -> ProposedAction? { nil } // the user is the one who sends
    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        let channel = try args.str("channel")
        _ = try args.str("address"); _ = try args.str("body")
        return ToolOutcome(.UNKNOWN, "Handed to the user to send via \(channel).", userNote: "Ready to send in your \(channel) app",
                           needsUserConfirmation: "Open the message to \(try args.str("recipient_name")), send it, then confirm here. Did you send it?",
                           evidenceIfConfirmed: .MESSAGE_SENT_USER_CONFIRMED)
    }

    /// The link that opens the message, ready to send, in the user's own app.
    static func link(_ argumentsJson: String) -> URL? {
        guard let args = try? JSONDecoder().decode(JSON.self, from: Data(argumentsJson.utf8)),
              let channel = args.optStr("channel")?.lowercased(), let address = args.optStr("address"), let body = args.optStr("body") else { return nil }
        var parts = URLComponents()
        switch channel {
        case "email":
            parts.scheme = "mailto"; parts.path = address; parts.queryItems = [URLQueryItem(name: "body", value: body)]
        case "whatsapp":
            parts.scheme = "https"; parts.host = "wa.me"; parts.path = "/" + address.filter(\.isNumber); parts.queryItems = [URLQueryItem(name: "text", value: body)]
        default:
            parts.scheme = "sms"; parts.path = address.filter { !$0.isWhitespace }; parts.queryItems = [URLQueryItem(name: "body", value: body)]
        }
        return parts.url
    }
}

// MARK: running jobs

/// Durable AI jobs: Queued → Working → Needs input / Completed / Failed / Cancelled. Every step is stored, and the
/// slip's reminders stay paused while the AI works.
///
/// shortcut: iOS gives a backgrounded app about half a minute, so a job only makes progress while Spillway is open
/// or just closed; it picks up where it stopped on the next open. Move the run into a BGProcessingTask if that hurts.
@MainActor
final class Dispatch: ObservableObject {
    @Published private(set) var jobs: [AgentJob] = []
    /// Job ids with a run in flight, so one job is never run twice at once.
    @Published private(set) var running = Set<String>()

    private let store: SQLiteJobStore?
    private weak var model: AppModel?
    private let events = EKEventStore()

    init(_ rows: RowStore?, _ model: AppModel) {
        store = rows.map(SQLiteJobStore.init)
        self.model = model
        reload()
    }

    var available: Bool { store != nil }
    func reload() { jobs = store?.all() ?? [] }
    func job(_ id: String) -> AgentJob? { jobs.first { $0.id == id } }
    /// The latest job for a slip.
    func job(occurrenceId: String) -> AgentJob? { jobs.first { $0.occurrenceId == occurrenceId } }
    func ledger(_ key: String) -> ActionRecord? { try? store?.ledger(key) }

    func config(_ id: String) -> ProviderConfig? { model?.settings.providers.first { $0.id == id } }

    private func provider(_ id: String) -> (any LlmProvider)? {
        guard let cfg = config(id), let key = SecretStore.get(cfg.credentialRef), !key.isEmpty else { return nil }
        switch cfg.kind {
        case .ANTHROPIC: return AnthropicProvider(cfg, apiKey: { key }, http: httpSend, refusalFallback: model?.settings.anthropicRefusalFallback ?? true)
        case .OPENAI: return OpenAiResponsesProvider(cfg, apiKey: { key }, http: httpSend)
        case .XAI: return OpenAiCompatibleChatProvider(cfg, apiKey: { key }, http: httpSend)
        case .OPENAI_COMPATIBLE: return (cfg.baseUrl ?? "").isEmpty ? nil : OpenAiCompatibleChatProvider(cfg, apiKey: { key }, http: httpSend)
        }
    }

    private func runner() -> AgentRunner? {
        guard let store, let model else { return nil }
        let settings = model.settingsStore
        var tools: [any AgentTool] = [FetchUrlTool(httpSend)]
        if SecretStore.get(braveKeyRef) != nil { tools.append(BraveSearchTool(httpSend, apiKey: { SecretStore.get(braveKeyRef) })) }
        tools += [ReadPreferencesTool { settings.current.preferences }, ReadCalendarTool(store: events), CreateCalendarEventTool(store: events),
                  FindContactTool(), DraftMessageTool(), HandOffMessageTool(), PrepareOrderTool(), CheckoutOrderTool()]
        // Looked up on the main actor before the run starts; the runner calls this from its own task.
        let providers = Dictionary(uniqueKeysWithValues: settings.current.providers.compactMap { cfg in provider(cfg.id).map { (cfg.id, $0) } })
        return AgentRunner(store: store, providers: { providers[$0] }, tools: tools, policy: { settings.current.policy })
    }

    /// Only the sentence(s) this slip came from, not the whole brain dump.
    private func sourceText(_ item: TaskItem) -> String? {
        guard let model, let id = item.task.captureId, let cap = try? model.tasks.capture(id) else { return nil }
        let words = item.task.title.lowercased().split { !$0.isLetter && !$0.isNumber }.filter { $0.count > 3 }
        let sentences = (cap.editedTranscript ?? cap.transcript).split(omittingEmptySubsequences: true) { ".!?".contains($0) }
        let hits = sentences.filter { s in words.contains { s.lowercased().contains($0) } }.map { $0.trimmingCharacters(in: .whitespaces) }
        return hits.isEmpty ? nil : hits.joined(separator: ". ")
    }

    /// Creates the job, pauses the slip's reminders and starts work. The caller has shown the privacy notice.
    @discardableResult
    func delegate(_ item: TaskItem, providerId: String, extraInstructions: String?) async -> AgentJob? {
        guard let r = runner(), let model else { return nil }
        let brief = BriefBuilder.build(item.task, sourceText: sourceText(item), extraInstructions: extraInstructions)
        let job = r.newJob(taskId: item.task.id, occurrenceId: item.occurrence.id, title: item.task.title, brief: brief,
                           outcome: BriefBuilder.outcomeFor(item.task), providerId: providerId)
        do {
            try await r.enqueue(job)
            try model.tasks.delegated(item.occurrence.id, jobId: job.id)
        } catch { model.show("Couldn't forward the slip. \(error)"); return nil }
        reload()
        start(job.id)
        return job
    }

    /// Runs the job until it finishes or needs the user. Temporary provider trouble is retried with the same provider.
    func start(_ jobId: String) {
        guard !running.contains(jobId), let r = runner(), let store else { return }
        running.insert(jobId)
        let background = UIApplication.shared.beginBackgroundTask(withName: "ai-job")
        Task {
            defer { running.remove(jobId); UIApplication.shared.endBackgroundTask(background) }
            for attempt in 0..<4 {
                do { after(try await r.run(jobId)); return }
                catch let e as ProviderError where e.retryable && attempt < 3 { try? await Task.sleep(nanoseconds: UInt64(10 << attempt) * 1_000_000_000) }
                catch let e as NetworkError where attempt < 3 { _ = e; try? await Task.sleep(nanoseconds: UInt64(10 << attempt) * 1_000_000_000) }
                catch is ConcurrentModification {
                    // The user acted on the job meanwhile (cancel/answer); the latest state wins.
                    if let j = try? store.load(jobId) { after(j) }
                    return
                } catch {
                    if let j = try? store.load(jobId), !j.state.isTerminal {
                        let failed = j.with { $0.state = .FAILED; $0.failure = "The AI provider couldn't be reached: \(error)"; $0.version += 1; $0.updatedAtEpochMs = Instant.now().epochMilli }
                        try? store.save(failed)
                        after(failed)
                    }
                    return
                }
            }
        }
    }

    private func act(_ jobId: String, _ change: (AgentRunner) async throws -> AgentJob) async {
        guard let r = runner() else { return }
        do { after(try await change(r)); start(jobId) } catch { model?.show("That didn't go through. \(error)"); reload() }
    }

    func answer(_ jobId: String, _ text: String) async { await act(jobId) { try await $0.answer(jobId, text) } }
    func decide(_ jobId: String, approve: Bool) async { await act(jobId) { try await $0.decide(jobId, approve: approve) } }
    func confirmOutcome(_ jobId: String, happened: Bool) async { await act(jobId) { try await $0.confirmOutcome(jobId, happened: happened, reference: nil) } }

    func cancel(_ jobId: String) async {
        guard let r = runner() else { return }
        do { after(try await r.cancel(jobId)) } catch { model?.show("Couldn't cancel. \(error)") }
    }

    /// After a launch: carry on with jobs that were cut off mid-run.
    func resumeRunnable() {
        for j in jobs where (j.state == .QUEUED || j.state == .WORKING) && j.pending == nil { start(j.id) }
    }

    /// Keeps the slip in step with the job and tells the user when they are needed.
    private func after(_ job: AgentJob) {
        reload()
        guard let model else { return }
        var notice: String?
        do {
            switch job.state {
            case .NEEDS_INPUT:
                try model.tasks.aiNeedsInput(job.occurrenceId, question: "AI needs you: \(job.taskTitle)")
                notice = "Needs your say-so"
            case .QUEUED, .WORKING: try model.tasks.aiResumed(job.occurrenceId, jobId: job.id)
            case .COMPLETED:
                if let r = job.result, r.verified {
                    try model.tasks.aiCompletedVerified(job.occurrenceId, detail: r.statusNote ?? "Completed by AI")
                    notice = "Done and verified"
                } else {
                    try model.tasks.aiNeedsInput(job.occurrenceId, question: "AI finished – check the result and mark done")
                    notice = "Finished – check the result"
                }
            case .FAILED:
                try model.tasks.aiStopped(job.occurrenceId, failed: true, reason: job.failure ?? "AI job failed")
                notice = "Couldn't be completed"
            case .CANCELLED: try model.tasks.aiStopped(job.occurrenceId, failed: false, reason: "You cancelled the AI job")
            }
        } catch {} // the slip was removed meanwhile; the job record still shows what happened
        model.tick()
        if let notice, UIApplication.shared.applicationState != .active {
            let content = UNMutableNotificationContent()
            content.title = job.taskTitle; content.body = tr("Dispatch: \(notice)")
            content.sound = .default; content.threadIdentifier = "dispatch"
            content.userInfo = ["occ": job.occurrenceId]
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "job:" + job.id, content: content, trigger: nil))
        }
    }
}
