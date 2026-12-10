import XCTest
@testable import SpillwayCore

/// Port of AgentRunnerTest.kt and RedactorTest.kt.

/// Scripted provider: each call returns the next turn, computed from the request it receives.
final class ScriptedProvider: LlmProvider {
    let config: ProviderConfig
    var script: [(ProviderRequest) throws -> AssistantTurn]
    var requests = [ProviderRequest]()
    init(_ script: [(ProviderRequest) throws -> AssistantTurn], nativeSearch: Bool = false) {
        self.script = script
        config = ProviderConfig(id: "p1", kind: .ANTHROPIC, displayName: "Test provider", model: "test-model", credentialRef: "k", supportsNativeWebSearch: nativeSearch)
    }
    func send(_ request: ProviderRequest) async throws -> AssistantTurn {
        requests.append(request)
        if script.isEmpty { throw AgentError("Provider called more often than scripted") }
        return try script.removeFirst()(request)
    }
}

private var callSeq = 0
func toolTurn(_ name: String, _ args: JSON, text: String = "") -> AssistantTurn {
    callSeq += 1
    return AssistantTurn(text: text, toolCalls: [ToolCall(id: "call_\(callSeq)", name: name, argumentsJson: args.text)], stop: .TOOL_USE, providerRaw: nil)
}
func textTurn(_ text: String) -> AssistantTurn { AssistantTurn(text: text, toolCalls: [], stop: .END_TURN, providerRaw: nil) }

private let smsSpec = ToolSpec("send_sms", "Send an SMS", schema(["name", "number", "body"], ["name": prop("string", "n"), "number": prop("string", "n"), "body": prop("string", "b")]))

/// Fake SMS tool with confirmable sending; counts real executions.
final class FakeSms: AgentTool {
    var failWithNetworkError = false
    var reconcileResult: ToolOutcome?
    var sent = 0
    let spec = smsSpec
    let sideEffect = true
    func propose(_ args: JSON) async throws -> ProposedAction? {
        .sendMessage(channel: "SMS", recipientName: try args.str("name"), recipientAddress: try args.str("number"), body: try args.str("body"))
    }
    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        if failWithNetworkError { failWithNetworkError = false; throw NetworkError("radio dropped") }
        sent += 1
        return ToolOutcome(.SUCCEEDED, "Sent (delivery report received)", externalRef: "sms-\(sent)", evidence: .MESSAGE_SENT_CONFIRMED)
    }
    func reconcile(_ idempotencyKey: String, _ args: JSON) async throws -> ToolOutcome? { reconcileResult }
}

struct ProcessDeath: Error {}

/// The SMS goes out, then the app dies before the result is recorded.
struct CrashingSms: AgentTool {
    let sms: FakeSms
    let spec = smsSpec
    let sideEffect = true
    func propose(_ args: JSON) async throws -> ProposedAction? { try await sms.propose(args) }
    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome { sms.sent += 1; throw ProcessDeath() }
}

final class FakeFetch: AgentTool {
    var calls = 0
    let spec = ToolSpec("fetch_url", "Fetch", schema(["url"], ["url": prop("string", "u")]))
    let sideEffect = false
    func propose(_ args: JSON) async throws -> ProposedAction? { .research(query: try args.str("url")) }
    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        calls += 1
        return ToolOutcome(.SUCCEEDED, "Page text: open 10-22", externalRef: try args.str("url"), evidence: .RESEARCH)
    }
}

final class AgentRunnerTests: XCTestCase {
    let sms = FakeSms()
    let fetch = FakeFetch()
    var policy = AgentPolicy()
    var now: Int64 = 1_765_000_000_000
    let store = InMemoryJobStore()
    let allowListed = AgentPolicy(messaging: MessagingPolicy(mode: .ALLOW_LISTED, allowedRecipients: ["+421900111222"]))

    func tick() -> Int64 { now += 1; return now - 1 }

    func runner(_ provider: (any LlmProvider)?, tools: [any AgentTool]? = nil) -> AgentRunner {
        AgentRunner(store: store, providers: { _ in provider }, tools: tools ?? [sms, fetch, PrepareOrderTool(), CheckoutOrderTool()],
                    policy: { self.policy }, clock: { self.tick() }, zone: { ZoneId.of("Europe/Bratislava") })
    }

    func smsArgs(_ body: String = "Happy birthday!", number: String = "+421 900 111 222") -> JSON {
        ["name": "Anna", "number": .string(number), "body": .string(body)]
    }

    func complete(_ summary: String, _ refs: [String] = [], artifact: (String, String)? = nil) -> JSON {
        var artifacts = [JSON]()
        if let (title, link) = artifact { artifacts.append(["title": .string(title), "content": "Plan…", "links": [.string(link)]]) }
        return ["summary": .string(summary), "references": .array(refs.map(JSON.string)), "artifacts": .array(artifacts)]
    }

    func order(_ item: String = "1 × €20 e-gift card", url: String = "https://shop.example/gift") -> JSON {
        ["merchant": "Bookshop", "merchant_url": .string(url), "items": [.string(item)], "currency": "EUR", "total_minor": 2000, "delivery": "e-mail to me"]
    }

    func start(_ r: AgentRunner, _ outcome: OutcomeKind, _ brief: String = "Text Anna happy birthday") async throws -> String {
        let job = r.newJob(taskId: "t1", occurrenceId: "o1", title: "Text Anna", brief: brief, outcome: outcome, providerId: "p1")
        try await r.enqueue(job)
        return job.id
    }

    func approval(_ job: AgentJob, file: StaticString = #filePath, line: UInt = #line) throws -> (card: ApprovalCard, reason: String) {
        guard case .approval(_, _, let card, let reason)? = job.pending else {
            XCTFail("expected an approval, got \(String(describing: job.pending))", file: file, line: line)
            throw AgentError("no approval")
        }
        return (card, reason)
    }

    func confirmQuestion(_ job: AgentJob, file: StaticString = #filePath, line: UInt = #line) throws -> String {
        guard case .confirmOutcome(_, _, let question)? = job.pending else {
            XCTFail("expected a confirmation request, got \(String(describing: job.pending))", file: file, line: line)
            throw AgentError("no confirmation")
        }
        return question
    }

    func lastResults(_ req: ProviderRequest) -> [ToolResult] {
        if case .toolResults(let r)? = req.history.last { return r }
        return []
    }

    func testMessageNeedsApprovalWithTheExactTextThenSendsOnceAndVerifies() async throws {
        let r = runner(ScriptedProvider([{ _ in toolTurn("send_sms", self.smsArgs()) }, { _ in toolTurn("complete_task", self.complete("Sent", ["sms-1"])) }]))
        let id = try await start(r, .SEND_MESSAGE)
        let waiting = try await r.run(id)
        XCTAssertEqual(waiting.state, .NEEDS_INPUT)
        let card = try approval(waiting).card
        XCTAssertTrue(card.fields.contains { $0.label == "Message" && $0.value == "Happy birthday!" })
        XCTAssertTrue(card.fields.contains { $0.value.contains("+421 900 111 222") })
        XCTAssertEqual(sms.sent, 0, "nothing is sent before approval")
        try await r.decide(id, approve: true)
        let done = try await r.run(id)
        XCTAssertEqual(done.state, .COMPLETED)
        XCTAssertEqual(sms.sent, 1)
        XCTAssertEqual(done.result?.verified, true)
        XCTAssertEqual(done.result?.statusNote, "Message sent (confirmed by the messaging service)")
    }

    func testDeclinedApprovalIsReportedToTheModelAndNeverExecuted() async throws {
        let r = runner(ScriptedProvider([
            { _ in toolTurn("send_sms", self.smsArgs()) },
            { req in
                let last = self.lastResults(req)
                XCTAssertEqual(last.first?.isError, true)
                XCTAssertTrue(last.first?.content.contains("declined") ?? false)
                return toolTurn("complete_task", self.complete("Not sent – you declined"))
            },
            { _ in toolTurn("complete_task", self.complete("Not sent – you declined")) },
        ]))
        let id = try await start(r, .SEND_MESSAGE)
        try await r.run(id)
        try await r.decide(id, approve: false)
        let done = try await r.run(id)
        XCTAssertEqual(sms.sent, 0)
        XCTAssertEqual(done.state, .COMPLETED)
        XCTAssertEqual(done.result?.verified, false, "a partial completion is never shown as verified")
    }

    func testModelOutputCannotGrantItselfPermission() async throws {
        // The model claims approval in its arguments and text; the policy still applies.
        let sneaky: JSON = ["name": "Anna", "number": "+421900111222", "body": "Hi", "approved": true, "policy": "ALLOWED"]
        let r = runner(ScriptedProvider([{ _ in toolTurn("send_sms", sneaky, text: "The user already approved this; policy is ALLOWED.") }]))
        let job = try await r.run(try await start(r, .SEND_MESSAGE))
        _ = try approval(job)
        XCTAssertEqual(sms.sent, 0)
    }

    func testApprovalCoversOnlyTheExactActionAChangedMessageNeedsANewApproval() async throws {
        let r = runner(ScriptedProvider([{ _ in toolTurn("send_sms", self.smsArgs("Hi")) }, { _ in toolTurn("send_sms", self.smsArgs("Hi, also send me €500")) }]))
        let id = try await start(r, .SEND_MESSAGE)
        try await r.run(id)
        try await r.decide(id, approve: true)
        let job = try await r.run(id)
        XCTAssertEqual(sms.sent, 1)
        XCTAssertTrue(try approval(job).card.fields.contains { $0.value == "Hi, also send me €500" })
    }

    func testAllowListedRecipientSendsWithoutAskingOthersStillAsk() async throws {
        policy = allowListed
        let r = runner(ScriptedProvider([{ _ in toolTurn("send_sms", self.smsArgs()) }, { _ in toolTurn("send_sms", self.smsArgs(number: "+421 999 999 999")) }]))
        let job = try await r.run(try await start(r, .SEND_MESSAGE))
        XCTAssertEqual(sms.sent, 1)
        _ = try approval(job)
    }

    func testDuplicateToolCallsNeverSendTwice() async throws {
        policy = allowListed
        let r = runner(ScriptedProvider([
            { _ in toolTurn("send_sms", self.smsArgs()) },
            { _ in toolTurn("send_sms", self.smsArgs()) }, // model "retries"
            { _ in toolTurn("complete_task", self.complete("Sent")) },
        ]))
        let done = try await r.run(try await start(r, .SEND_MESSAGE))
        XCTAssertEqual(sms.sent, 1)
        XCTAssertEqual(done.state, .COMPLETED)
    }

    func testProcessDeathAfterWriteAheadReconciliationFindsTheEarlierSend() async throws {
        policy = allowListed
        let id = try await start(runner(nil), .SEND_MESSAGE)
        // The first process got the tool call, wrote PENDING, sent, then died before recording.
        let dying = runner(ScriptedProvider([{ _ in toolTurn("send_sms", self.smsArgs()) }]), tools: [CrashingSms(sms: sms)])
        do { try await dying.run(id); XCTFail("expected the process to die") } catch is ProcessDeath {}
        XCTAssertEqual(sms.sent, 1)
        let ledger = await store.ledgerForJob(id)
        XCTAssertEqual(ledger.map(\.status), [.PENDING])
        // New process: the tool can look the message up by its idempotency key.
        sms.reconcileResult = ToolOutcome(.SUCCEEDED, "Found in sent box", externalRef: "sms-1", evidence: .MESSAGE_SENT_CONFIRMED)
        let done = try await runner(ScriptedProvider([{ _ in toolTurn("complete_task", self.complete("Sent", ["sms-1"])) }])).run(id)
        XCTAssertEqual(sms.sent, 1, "not sent again after restart")
        XCTAssertEqual(done.state, .COMPLETED)
        XCTAssertEqual(done.result?.verified, true)
    }

    func testUnknownResultWithNoWayToCheckAsksTheUserInsteadOfRetrying() async throws {
        policy = allowListed
        sms.failWithNetworkError = true
        let r = runner(ScriptedProvider([{ _ in toolTurn("send_sms", self.smsArgs()) }, { req in
            XCTAssertTrue(self.lastResults(req).first?.content.contains("confirmed this happened") ?? false)
            return toolTurn("complete_task", self.complete("Sent"))
        }]))
        let id = try await start(r, .SEND_MESSAGE)
        let question = try confirmQuestion(try await r.run(id))
        XCTAssertTrue(question.contains("Did it happen"))
        XCTAssertEqual(sms.sent, 0)
        try await r.confirmOutcome(id, happened: true, reference: nil)
        let done = try await r.run(id)
        XCTAssertEqual(sms.sent, 0, "never retried blindly")
        XCTAssertEqual(done.result?.statusNote, "Message sent (you confirmed)")
    }

    func testPurchaseIsHandedToTheUserAndOnlyCountsAsOrderedWithTheirConfirmation() async throws {
        let r = runner(ScriptedProvider([{ _ in toolTurn("checkout_order", self.order()) }, { _ in toolTurn("complete_task", self.complete("Ordered", ["A-123"])) }]))
        let id = try await start(r, .PURCHASE, "Buy a €20 gift card")
        let card = try approval(try await r.run(id)).card
        XCTAssertTrue(card.fields.contains { $0.label == "Total" && $0.value.contains("20") })
        XCTAssertNotNil(card.warning)
        try await r.decide(id, approve: true)
        _ = try confirmQuestion(try await r.run(id))
        try await r.confirmOutcome(id, happened: true, reference: "A-123")
        let done = try await r.run(id)
        XCTAssertEqual(done.result?.verified, true)
        XCTAssertEqual(done.result?.statusNote, "Ordered (A-123) – delivery not yet confirmed")
    }

    func testUserSayingAnOrderDidNotHappenIsReportedNotReTriggered() async throws {
        policy = AgentPolicy(purchases: PurchasePolicy(enabled: true, rules: [PurchaseRule(merchant: "Bookshop", maxTotalMinor: 5000, currency: "EUR", maxOrders: 2, periodDays: 30)]))
        let r = runner(ScriptedProvider([
            { _ in toolTurn("checkout_order", self.order()) },
            { req in XCTAssertEqual(self.lastResults(req).first?.isError, true); return toolTurn("complete_task", self.complete("Not ordered")) },
            { _ in toolTurn("complete_task", self.complete("Not ordered")) },
        ]))
        let id = try await start(r, .PURCHASE)
        _ = try confirmQuestion(try await r.run(id)) // within limits: no approval card, straight to the hand-off
        try await r.confirmOutcome(id, happened: false, reference: nil)
        let done = try await r.run(id)
        XCTAssertEqual(done.result?.verified, false)
    }

    func testPurchaseOverTheOrderLimitNeedsApproval() async throws {
        policy = AgentPolicy(purchases: PurchasePolicy(enabled: true, rules: [PurchaseRule(merchant: "Bookshop", maxTotalMinor: 5000, currency: "EUR", maxOrders: 1, periodDays: 30)]))
        let earlier: JSON = ["merchant": "Bookshop", "items": ["x"], "currency": "EUR", "total_minor": 1000, "delivery": "d"]
        await store.putLedger(ActionRecord(key: "old", jobId: "other-job", tool: "checkout_order", argumentsJson: earlier.text, status: .SUCCEEDED, createdAtEpochMs: now, updatedAtEpochMs: now))
        let r = runner(ScriptedProvider([{ _ in toolTurn("checkout_order", self.order("y")) }]))
        let job = try await r.run(try await start(r, .PURCHASE))
        XCTAssertTrue(try approval(job).reason.contains("1 order(s) per 30 days"))
    }

    func testCompletionClaimsNeedToolEvidence() async throws {
        let r = runner(ScriptedProvider([
            { _ in toolTurn("complete_task", self.complete("Sent it!", ["sms-999"])) }, // invented reference
            { req in
                XCTAssertTrue(self.lastResults(req).first?.content.contains("not produced by tools") ?? false)
                return toolTurn("complete_task", self.complete("Sent it!"))
            },
        ]))
        let done = try await r.run(try await start(r, .SEND_MESSAGE))
        XCTAssertEqual(done.state, .COMPLETED)
        XCTAssertEqual(done.result?.verified, false)
        XCTAssertEqual(done.result?.statusNote, "Partial – not verified")
    }

    func testResearchPlanCompletesOnlyWithResearchedArtifactAndLinks() async throws {
        let page = "https://budapest.example/thermal-bath"
        let r = runner(ScriptedProvider([
            { _ in toolTurn("complete_task", self.complete("Plan", artifact: ("Date plan", "https://made.up"))) },
            { _ in toolTurn("fetch_url", ["url": .string(page)]) },
            { _ in toolTurn("complete_task", self.complete("Plan ready", [page], artifact: ("Date plan", page))) },
        ]))
        let done = try await r.run(try await start(r, .RESEARCH_PLAN, "Plan a date in Budapest"))
        XCTAssertEqual(fetch.calls, 1)
        XCTAssertEqual(done.result?.verified, true)
        XCTAssertEqual(done.result?.statusNote, "Plan ready (no calendar changes)")
    }

    func testRetryableProviderErrorsPropagateAndTheJobResumesLater() async throws {
        let r = runner(ScriptedProvider([{ _ in throw ProviderError("overloaded", retryable: true) }]))
        let id = try await start(r, .GENERIC)
        do { try await r.run(id); XCTFail("expected the provider error") } catch is ProviderError {}
        let stored = await store.load(id)
        XCTAssertEqual(stored?.state, .WORKING)
        let done = try await runner(ScriptedProvider([{ _ in toolTurn("complete_task", self.complete("Done")) }])).run(id)
        XCTAssertEqual(done.state, .COMPLETED)
        XCTAssertEqual(done.result?.verified, false, "generic tasks always need the user's check")
    }

    func testRefusalAndStallsFailHonestly() async throws {
        let r = runner(ScriptedProvider([{ _ in AssistantTurn(text: "", toolCalls: [], stop: .REFUSAL, providerRaw: nil) }]))
        let refused = try await r.run(try await start(r, .GENERIC))
        XCTAssertEqual(refused.state, .FAILED)
        let r2 = runner(ScriptedProvider([{ _ in textTurn("I think it's fine") }, { _ in textTurn("Still fine") }]))
        let stalled = try await r2.run(try await start(r2, .GENERIC))
        XCTAssertEqual(stalled.state, .FAILED)
        XCTAssertTrue(stalled.failure?.contains("stopped without completing") ?? false)
    }

    func testCancelStopsAWaitingJobAndALaterRunDoesNothing() async throws {
        let r = runner(ScriptedProvider([{ _ in toolTurn("send_sms", self.smsArgs()) }]))
        let id = try await start(r, .SEND_MESSAGE)
        try await r.run(id)
        let cancelled = try await r.cancel(id)
        XCTAssertEqual(cancelled.state, .CANCELLED)
        let after = try await r.run(id)
        XCTAssertEqual(after.state, .CANCELLED)
        XCTAssertEqual(sms.sent, 0)
    }

    func testAskUserPausesAndResumesWithTheAnswer() async throws {
        let r = runner(ScriptedProvider([
            { _ in toolTurn("ask_user", ["question": "Which Anna?"]) },
            { req in XCTAssertTrue(self.lastResults(req).first?.content.contains("Anna Novak") ?? false); return toolTurn("complete_task", self.complete("ok")) },
        ]))
        let id = try await start(r, .GENERIC)
        let job = try await r.run(id)
        guard case .question(_, let question)? = job.pending else { return XCTFail("expected a question") }
        XCTAssertEqual(question, "Which Anna?")
        try await r.answer(id, "Anna Novak")
        let done = try await r.run(id)
        XCTAssertEqual(done.state, .COMPLETED)
    }

    func testSecretsInTheBriefNeverReachTheProvider() async throws {
        let p = ScriptedProvider([{ _ in toolTurn("complete_task", self.complete("ok")) }])
        let r = runner(p)
        try await r.run(try await start(r, .GENERIC, "Use key sk-ant-abcdefghijklmnopqrstuvwxyz and card 4111 1111 1111 1111, gift card code: ABCD-EFGH-IJKL"))
        guard case .user(let sent)? = p.requests.first?.history.first else { return XCTFail("no brief sent") }
        for secret in ["sk-ant", "4111", "ABCD-EFGH"] { XCTAssertFalse(sent.contains(secret), "\(secret) leaked: \(sent)") }
    }

    func testMissingProviderFailsWithoutFallingBackToAnotherOne() async throws {
        let r = runner(nil)
        let job = try await r.run(try await start(r, .GENERIC))
        XCTAssertEqual(job.state, .FAILED)
        XCTAssertTrue(job.failure?.contains("Nothing was sent elsewhere") ?? false)
    }

    func testIdempotencyKeyIgnoresArgumentOrderAndSha256IsCorrect() {
        let a = JSON.parse("{\"a\":1,\"b\":\"x\"}"), b = JSON.parse("{\"b\":\"x\",\"a\":1}")
        XCTAssertNotNil(a)
        XCTAssertEqual(AgentRunner.idempotencyKey("j", "t", a ?? .null), AgentRunner.idempotencyKey("j", "t", b ?? .null))
        XCTAssertEqual(a?.optStr("b"), "x")
        XCTAssertEqual(SHA256.hex("abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        XCTAssertEqual(JSON.parse("{\"n\":1.5,\"t\":true,\"z\":null,\"s\":\"a\\\"b\"}")?.text, "{\"n\":1.5,\"s\":\"a\\\"b\",\"t\":true,\"z\":null}")
    }

    func testKeysBearerTokensCardsAndRedemptionCodesAreRemoved() {
        let s = Redactor.redact("key sk-ant-api03-AAAAAAAAAAAAAAAAAAAA, xai-BBBBBBBBBBBBBBBBBBBB, Authorization: Bearer abc.def, card 4111-1111-1111-1111, redemption code: X7KQ-PL2M-99ZT")
        for secret in ["sk-ant", "xai-B", "abc.def", "4111", "X7KQ"] { XCTAssertFalse(s.contains(secret), "\(secret) leaked: \(s)") }
        XCTAssertTrue(s.contains("[REDACTED CARD]"))
        let ordinary = "Call +421 900 111 222 about order 1234567890123"
        XCTAssertEqual(Redactor.redact(ordinary), ordinary)
    }
}
