// Port of core/agent/AgentRunner.kt.
import Foundation

public struct AgentError: Error, CustomStringConvertible, Sendable {
    public let description: String
    public init(_ message: String) { description = message }
}

/// Durable agent loop. Every step is persisted before the next one starts, so a killed app resumes exactly
/// where it stopped. Side effects go through a write-ahead `ActionRecord` ledger keyed by an idempotency key:
/// a retried call never repeats a confirmed action, and an action with an unknown result is reconciled (or
/// the user is asked) instead of being retried blindly.
public final class AgentRunner {
    public static let nudge = "[Spillway]"

    let store: any JobStore
    let providers: (String) -> (any LlmProvider)?
    let tools: [(name: String, tool: any AgentTool)]
    let policy: () -> AgentPolicy
    let clock: () -> Int64
    let zone: () -> ZoneId
    let maxTurns: Int
    let maxPauseResumes: Int

    public init(store: any JobStore, providers: @escaping (String) -> (any LlmProvider)?, tools: [any AgentTool], policy: @escaping () -> AgentPolicy,
                clock: @escaping () -> Int64 = { Instant.now().epochMilli }, zone: @escaping () -> ZoneId = { ZoneId(timeZone: .current) },
                maxTurns: Int = 24, maxPauseResumes: Int = 5) {
        self.store = store; self.providers = providers; self.tools = tools.map { ($0.spec.name, $0) }; self.policy = policy
        self.clock = clock; self.zone = zone; self.maxTurns = maxTurns; self.maxPauseResumes = maxPauseResumes
    }

    private func toolNamed(_ name: String) -> (any AgentTool)? { tools.first { $0.name == name }?.tool }

    // ------------------------------------------------------------------ lifecycle

    public func newJob(taskId: String, occurrenceId: String, title: String, brief: String, outcome: OutcomeKind, providerId: String) -> AgentJob {
        let now = clock()
        return AgentJob(id: UUID().uuidString.lowercased(), taskId: taskId, occurrenceId: occurrenceId, taskTitle: title, taskBrief: brief,
                        outcome: outcome, providerId: providerId, createdAtEpochMs: now, updatedAtEpochMs: now).with {
            $0.conversation = [.user(Redactor.redact(brief))]
            $0.steps = [JobStep(now, .INFO, "Queued")]
        }
    }

    @discardableResult
    public func enqueue(_ job: AgentJob) async throws -> AgentJob { try await store.save(job); return job }

    private func save(_ job: AgentJob) async throws -> AgentJob {
        let next = job.with { $0.version += 1; $0.updatedAtEpochMs = clock() }
        try await store.save(next)
        return next
    }

    private func step(_ job: AgentJob, _ kind: StepKind, _ text: String) -> AgentJob {
        job.with { $0.steps.append(JobStep(clock(), kind, Redactor.redact(text))) }
    }

    private func require(_ jobId: String) async throws -> AgentJob {
        guard let job = try await store.load(jobId) else { throw AgentError("No job \(jobId)") }
        return job
    }

    @discardableResult
    public func cancel(_ jobId: String) async throws -> AgentJob {
        let job = try await require(jobId)
        if job.state.isTerminal { return job }
        return try await save(step(job.with { $0.state = .CANCELLED; $0.pending = nil }, .INFO, "Cancelled by you"))
    }

    @discardableResult
    public func answer(_ jobId: String, _ text: String) async throws -> AgentJob {
        let job = try await require(jobId)
        guard case .question(let callId, _)? = job.pending else { throw AgentError("Job is not waiting for an answer") }
        let answered = job.with { $0.answers[callId] = Redactor.redact(text); $0.pending = nil; $0.state = .QUEUED }
        return try await save(step(answered, .USER, "You answered: \(text)"))
    }

    @discardableResult
    public func decide(_ jobId: String, approve: Bool) async throws -> AgentJob {
        let job = try await require(jobId)
        guard case .approval(_, let key, let card, _)? = job.pending else { throw AgentError("Job is not waiting for an approval") }
        let decided = job.with { $0.approvals[key] = approve; $0.pending = nil; $0.state = .QUEUED }
        return try await save(step(decided, .USER, approve ? "You approved: \(card.title)" : "You declined: \(card.title)"))
    }

    /// The user reports whether a handed-off / uncertain action actually happened (with the service's reference).
    @discardableResult
    public func confirmOutcome(_ jobId: String, happened: Bool, reference: String?) async throws -> AgentJob {
        let job = try await require(jobId)
        guard case .confirmOutcome(_, let key, _)? = job.pending else { throw AgentError("Job is not waiting for a confirmation") }
        guard let rec = try await store.ledger(key) else { throw AgentError("No action \(key)") }
        let trimmedRef = reference?.trimmed ?? ""
        let ref: String? = trimmedRef.isEmpty ? nil : trimmedRef
        let confirmed = "The user confirmed this happened" + (ref.map { ". Reference: \($0)" } ?? ".")
        try await store.putLedger(rec.with {
            $0.status = happened ? .SUCCEEDED : .FAILED
            $0.externalRef = ref ?? rec.externalRef
            $0.evidenceKind = happened ? rec.confirmEvidence ?? rec.evidenceKind : rec.evidenceKind
            $0.resultJson = happened ? confirmed : "The user reports this did NOT happen."
            $0.updatedAtEpochMs = clock()
        })
        let note = happened ? "You confirmed it happened" + (ref.map { " (\($0))" } ?? "") : "You said it did not happen"
        return try await save(step(job.with { $0.pending = nil; $0.state = .QUEUED }, .USER, note))
    }

    // ------------------------------------------------------------------ main loop

    private enum CallResult {
        case done(ToolResult, String?)
        case pause(PendingInput, String)
        case finish(JobResult)
    }

    private func fail(_ job: AgentJob, _ failure: String, _ note: String) async throws -> AgentJob {
        try await save(step(job.with { $0.state = .FAILED; $0.failure = failure }, .ERROR, note))
    }

    /// Runs until the job completes, fails, needs input or is cancelled. Throws a retryable `ProviderError` for the scheduler to back off.
    @discardableResult
    public func run(_ jobId: String) async throws -> AgentJob {
        var job = try await require(jobId)
        if job.state.isTerminal || job.pending != nil { return job }
        guard let provider = providers(job.providerId) else {
            return try await fail(job, "The AI provider used for this job is no longer connected. Nothing was sent elsewhere.", "Provider disconnected")
        }
        if job.state != .WORKING {
            job = try await save(step(job.with { $0.state = .WORKING }, .INFO, "Working with \(provider.config.displayName)"))
        }
        var pauseResumes = 0
        while true {
            if try await isCancelled(job.id) { return try await require(job.id) }
            if case .assistant(let text, let calls, _, let paused)? = job.conversation.last {
                if !calls.isEmpty {
                    var results = [ToolResult](), notes = [String]()
                    for call in calls {
                        switch try await handleCall(job, call) {
                        case .done(let result, let note):
                            results.append(result)
                            if let note { notes.append(note) }
                        case .pause(let pending, let note):
                            for n in notes { job = step(job, .TOOL, n) }
                            return try await save(step(job.with { $0.state = .NEEDS_INPUT; $0.pending = pending }, .BLOCKER, note))
                        case .finish(let result):
                            let note = result.statusNote ?? (result.verified ? "Completed and verified" : "Finished – needs your confirmation")
                            return try await save(step(job.with { $0.state = .COMPLETED; $0.result = result; $0.pending = nil }, .RESULT, note))
                        }
                    }
                    for n in notes { job = step(job, .TOOL, n) }
                    job = try await save(job.with { $0.conversation.append(.toolResults(results)) })
                    continue
                }
                if !paused {
                    // The model stopped without finishing. Nudge once, then give the task back to the user.
                    let nudged = job.conversation.suffix(3).contains { item in
                        if case .user(let t) = item { return t.hasPrefix(Self.nudge) }
                        return false
                    }
                    if nudged {
                        return try await fail(job, "The AI stopped without completing the task: \(text.prefix(300))", "Stopped without completing")
                    }
                    let reminder = "\(Self.nudge) Call \(ControlTools.completeTaskName) if the agreed scope is done, or \(ControlTools.askUserName) if you need something."
                    job = try await save(job.with { $0.conversation.append(.user(reminder)) })
                    continue
                }
                pauseResumes += 1
                if pauseResumes > maxPauseResumes { return try await fail(job, "The provider kept pausing its turn.", "Provider paused repeatedly") }
            }
            if job.turns >= maxTurns {
                return try await fail(job, "Stopped after \(maxTurns) steps without finishing. Progress so far is kept.", "Step limit reached")
            }
            let request = ProviderRequest(
                system: systemPrompt(job), history: job.conversation, tools: toolSpecs(provider),
                nativeWebSearch: provider.config.supportsNativeWebSearch && policy().research == .AUTOMATIC, containerId: job.containerId)
            let turn: AssistantTurn
            do { turn = try await provider.send(request) } catch let e as ProviderError {
                if e.retryable { throw e }
                return try await fail(job, e.message, e.message)
            }
            if turn.stop == .REFUSAL { return try await fail(job, "The provider declined this request.", "Declined by provider") }
            let containerId = turn.containerId ?? job.containerId
            var next = job.with {
                $0.conversation.append(.assistant(text: turn.text, toolCalls: turn.toolCalls, providerRaw: turn.providerRaw, paused: turn.stop == .PAUSED))
                $0.turns += 1
                $0.containerId = containerId
                for s in turn.sources where !$0.sources.contains(s) { $0.sources.append(s) }
                $0.inputTokens += turn.inputTokens
                $0.outputTokens += turn.outputTokens
            }
            if !turn.text.isBlank { next = step(next, .INFO, String(turn.text.prefix(240))) }
            if !turn.sources.isEmpty { next = step(next, .TOOL, "Searched the web (\(turn.sources.count) sources)") }
            job = try await save(next)
        }
    }

    private func isCancelled(_ jobId: String) async throws -> Bool { try await store.load(jobId)?.state == .CANCELLED }

    private func toolSpecs(_ provider: any LlmProvider) -> [ToolSpec] {
        let research = policy().research == .AUTOMATIC
        let nativeSearch = provider.config.supportsNativeWebSearch
        let own = tools.map { $0.tool.spec }
            .filter { research || !["web_search", "fetch_url"].contains($0.name) }
            // Provider-native search replaces our search tool.
            .filter { !(nativeSearch && $0.name == "web_search") }
        return [ControlTools.askUser, ControlTools.completeTask] + own
    }

    private func handleCall(_ job: AgentJob, _ call: ToolCall) async throws -> CallResult {
        if call.name == ControlTools.askUserName {
            if let answer = job.answers[call.id] { return .done(ToolResult(call.id, "User answered: \(answer)"), nil) }
            let q = parseArgs(call)?.optStr("question") ?? "The AI needs more information."
            return .pause(.question(toolCallId: call.id, question: q), "Question for you: \(q)")
        }
        if call.name == ControlTools.completeTaskName { return try await verifyCompletion(job, call) }
        guard let tool = toolNamed(call.name) else { return .done(ToolResult(call.id, "Unknown tool \(call.name)", isError: true), nil) }
        guard let args = parseArgs(call) else { return .done(ToolResult(call.id, "Arguments were not valid JSON.", isError: true), nil) }
        let key = Self.idempotencyKey(job.id, call.name, args)
        if let existing = try await store.ledger(key) {
            switch existing.status {
            case .SUCCEEDED:
                return .done(ToolResult(call.id, existing.resultJson ?? "Already done."), nil)
            case .PENDING, .UNKNOWN:
                if existing.confirmEvidence != nil {
                    // Handed to the user; still waiting for their confirmation.
                    let question = existing.resultJson ?? "Did this happen?"
                    return .pause(.confirmOutcome(toolCallId: call.id, actionKey: key, question: question), "Waiting for your confirmation")
                }
                // Crash or connection loss mid-action: investigate before any retry.
                let reconciled: ToolOutcome? = (try? await tool.reconcile(key, args)) ?? nil
                if let r = reconciled, r.status == .SUCCEEDED {
                    let content = Redactor.redact(r.content)
                    try await store.putLedger(existing.with {
                        $0.status = .SUCCEEDED; $0.resultJson = content; $0.externalRef = r.externalRef; $0.evidenceKind = r.evidence; $0.updatedAtEpochMs = clock()
                    })
                    return .done(ToolResult(call.id, content), "Confirmed an earlier attempt: \(describe(call.name))")
                }
                if tool.sideEffect && reconciled == nil {
                    let q = "Spillway lost track of \"\(describe(call.name))\" mid-way. Did it happen? (It will not be retried until you say.)"
                    let evidence = evidenceForUnknown(call.name)
                    try await store.putLedger(existing.with {
                        $0.status = .UNKNOWN; $0.confirmEvidence = evidence; $0.resultJson = q; $0.updatedAtEpochMs = clock()
                    })
                    return .pause(.confirmOutcome(toolCallId: call.id, actionKey: key, question: q), "Unknown result – needs your check")
                }
                // Reconciliation proved it did not happen (or the tool has no side effect): safe to retry.
            case .FAILED:
                if existing.confirmEvidence != nil {
                    // The user said a handed-off action did not happen: report it, never re-trigger it silently.
                    return .done(ToolResult(call.id, existing.resultJson ?? "The user reports this did NOT happen.", isError: true), nil)
                }
            }
        }
        let proposed: ProposedAction?
        do { proposed = try await tool.propose(args) } catch let e as ToolArgumentError {
            return .done(ToolResult(call.id, "Invalid arguments: \(e.message)", isError: true), nil)
        }
        if let proposed {
            var past = [PastPurchase]()
            if let checkout = toolNamed("checkout_order") {
                for rec in try await store.successfulPurchases() {
                    guard let recArgs = JSON.parse(rec.argumentsJson) else { continue }
                    let earlier: ProposedAction? = (try? await checkout.propose(recArgs)) ?? nil
                    if case .purchase(let merchant, _, let total, _, _)? = earlier {
                        past.append(PastPurchase(merchant: merchant, total: total, atEpochMs: rec.updatedAtEpochMs))
                    }
                }
            }
            switch PolicyEngine.evaluate(proposed, policy(), pastPurchases: past, nowMs: clock()) {
            case .deny(let reason):
                return .done(ToolResult(call.id, "Not permitted: \(reason)", isError: true), nil)
            case .needsApproval(let card, let reason):
                guard let approved = job.approvals[key] else {
                    return .pause(.approval(toolCallId: call.id, actionKey: key, card: card, reason: reason), "Needs your approval: \(card.title)")
                }
                if !approved {
                    return .done(ToolResult(call.id, "The user declined this action. Do not retry it; continue without it or ask what to do.", isError: true), nil)
                }
            case .allow:
                break
            }
        }
        if try await isCancelled(job.id) { return .done(ToolResult(call.id, "Job cancelled", isError: true), nil) }
        let now = clock()
        let record = ActionRecord(key: key, jobId: job.id, tool: call.name, argumentsJson: args.text, status: .PENDING, createdAtEpochMs: now, updatedAtEpochMs: now)
        try await store.putLedger(record) // write-ahead
        let outcome: ToolOutcome
        do {
            outcome = try await tool.execute(args, key, ToolContext(jobId: job.id, taskTitle: job.taskTitle, nowMs: now))
        } catch let e as ToolArgumentError {
            try await store.putLedger(record.with { $0.status = .FAILED; $0.resultJson = e.message; $0.updatedAtEpochMs = clock() })
            return .done(ToolResult(call.id, "Invalid arguments: \(e.message)", isError: true), nil)
        } catch let e as NetworkError {
            if !tool.sideEffect {
                try await store.putLedger(record.with { $0.status = .FAILED; $0.resultJson = e.message; $0.updatedAtEpochMs = clock() })
                return .done(ToolResult(call.id, "Network error: \(e.message)", isError: true), nil)
            }
            // Result unknown: leave UNKNOWN; the next pass reconciles or asks the user.
            try await store.putLedger(record.with { $0.status = .UNKNOWN; $0.resultJson = e.message; $0.updatedAtEpochMs = clock() })
            return try await handleCall(job, call)
        }
        let content = Redactor.redact(outcome.content)
        if let question = outcome.needsUserConfirmation {
            try await store.putLedger(record.with {
                $0.status = .UNKNOWN; $0.resultJson = question; $0.externalRef = outcome.externalRef
                $0.confirmEvidence = outcome.evidenceIfConfirmed ?? outcome.evidence; $0.updatedAtEpochMs = clock()
            })
            return .pause(.confirmOutcome(toolCallId: call.id, actionKey: key, question: question), outcome.userNote ?? "Handed to you")
        }
        try await store.putLedger(record.with {
            $0.status = outcome.status; $0.resultJson = content; $0.externalRef = outcome.externalRef; $0.evidenceKind = outcome.evidence; $0.updatedAtEpochMs = clock()
        })
        return .done(ToolResult(call.id, content, isError: outcome.status == .FAILED), outcome.userNote ?? describe(call.name))
    }

    private func verifyCompletion(_ job: AgentJob, _ call: ToolCall) async throws -> CallResult {
        guard let args = parseArgs(call) else { return .done(ToolResult(call.id, "Arguments were not valid JSON.", isError: true), nil) }
        let summary = args.optStr("summary") ?? ""
        let refs = args.strList("references")
        let artifacts: [Artifact] = (args["artifacts"]?.array ?? []).filter(\.isObject).map {
            Artifact(title: $0.optStr("title") ?? "Result", content: Redactor.redact($0.optStr("content") ?? ""), links: $0.strList("links"))
        }
        let ok = try await store.ledgerForJob(job.id).filter { $0.status == .SUCCEEDED }
        let bogus = refs.filter { r in !ok.contains { $0.externalRef == r } && !job.sources.contains(r) }
        let attempts = job.conversation.filter { item in
            if case .assistant(_, let calls, _, _) = item { return calls.contains { $0.name == ControlTools.completeTaskName } }
            return false
        }.count
        if !bogus.isEmpty && attempts <= 1 {
            let message = "These references were not produced by tools in this job: \(bogus.joined(separator: ", ")). Only list references that tools returned."
            return .done(ToolResult(call.id, message, isError: true), nil)
        }
        func has(_ k: EvidenceKind) -> Bool { ok.contains { $0.evidenceKind == k } }
        let evidence: [String] = ok.compactMap { r in r.externalRef.map { "\(r.tool): \($0)" } }
        let linked = artifacts.flatMap(\.links) + job.sources
        let researched = has(.RESEARCH) || !job.sources.isEmpty
        var verified = false
        var note: String?
        var missing: String?
        switch job.outcome {
        case .SEND_MESSAGE:
            if has(.MESSAGE_SENT_CONFIRMED) { verified = true; note = "Message sent (confirmed by the messaging service)" }
            else if has(.MESSAGE_SENT_USER_CONFIRMED) { verified = true; note = "Message sent (you confirmed)" }
            else if has(.MESSAGE_DRAFT) { note = "Draft prepared – not sent" }
            else { missing = "No message was sent or drafted by a tool." }
        case .CALENDAR_EVENT:
            if has(.CALENDAR_EVENT_VERIFIED) { verified = true; note = "Calendar event created and verified" }
            else { missing = "No calendar event was created and verified." }
        case .PURCHASE:
            if let order = ok.last(where: { $0.evidenceKind == .ORDER_CONFIRMED_BY_USER }) {
                verified = true
                note = "Ordered (\(order.externalRef ?? "no reference")) – delivery not yet confirmed"
            } else if has(.ORDER_PREPARED) { note = "Order prepared – not placed" }
            else { missing = "No order was prepared or confirmed." }
        case .RESEARCH_PLAN:
            if !artifacts.isEmpty && !linked.isEmpty && researched {
                verified = true
                note = has(.CALENDAR_EVENT_VERIFIED) ? "Plan ready, calendar updated" : "Plan ready (no calendar changes)"
            } else { missing = "A plan needs at least one artifact with source links, based on research done in this job." }
        case .GENERIC:
            note = "Finished by the AI – please check and mark done"
        }
        if let missing, attempts <= 1 {
            let message = "Cannot complete yet: \(missing) Do the missing step, ask the user, or call complete_task again to report partial progress honestly."
            return .done(ToolResult(call.id, message, isError: true), nil)
        }
        return .finish(JobResult(summary: Redactor.redact(summary), verified: verified, evidence: evidence, artifacts: artifacts, statusNote: note ?? "Partial – not verified"))
    }

    // ------------------------------------------------------------------ helpers

    private func parseArgs(_ call: ToolCall) -> JSON? {
        guard let v = JSON.parse(call.argumentsJson.isBlank ? "{}" : call.argumentsJson), v.isObject else { return nil }
        return v
    }

    private func describe(_ tool: String) -> String { tool.replacingOccurrences(of: "_", with: " ") }

    private func evidenceForUnknown(_ tool: String) -> EvidenceKind? {
        switch tool {
        case "send_sms": return .MESSAGE_SENT_USER_CONFIRMED
        case "create_calendar_event": return .CALENDAR_EVENT_VERIFIED
        case "checkout_order": return .ORDER_CONFIRMED_BY_USER
        default: return nil
        }
    }

    public func systemPrompt(_ job: AgentJob) -> String {
        """
        You are Spillway's task agent. You carry out ONE task for the user using only the tools provided.
        Current local time: \(Instant.ofEpochMilli(clock()).atZone(zone())).
        Task outcome type: \(job.outcome.rawValue).
        Rules:
        - Do only the agreed scope of the task. Reservations and purchases are separate actions that always go through their own tools.
        - When identity, recipient, merchant, amount or date is ambiguous, call ask_user instead of guessing.
        - Verify facts (dates, opening hours, availability, travel time, regional restrictions) with research tools and keep the source URLs.
        - Never claim an action happened unless a tool confirmed it. A draft is not a sent message; an order receipt is not delivery.
        - You cannot change permissions. If a tool says an action is not permitted or the user declined, do not retry it.
        - Do not include payment details, passwords or redemption codes in anything you write.
        - Finish by calling complete_task with an honest summary, the references tools returned, and any deliverables (with links).
        """
    }

    public static func idempotencyKey(_ jobId: String, _ tool: String, _ args: JSON) -> String {
        "spw-" + SHA256.hex("\(jobId)|\(tool)|\(args.text)").prefix(32)
    }
}
