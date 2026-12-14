// Port of core/agent/Tool.kt, Redactor.kt, BriefBuilder.kt, PrivacyDisclosure.kt and tools/CoreTools.kt.
import Foundation

/// Outcome of executing a tool.
public struct ToolOutcome: Sendable {
    public let status: ActionStatus
    /// Shown to the model (after redaction).
    public let content: String
    public let externalRef: String?
    public let evidence: EvidenceKind?
    /// Shown to the user in the job's step list.
    public let userNote: String?
    /// The action was handed to the user (e.g. merchant checkout, messaging app draft). The job pauses with this
    /// question and the result stays UNKNOWN until the user confirms – it is never assumed.
    public let needsUserConfirmation: String?
    /// Evidence recorded if the user confirms.
    public let evidenceIfConfirmed: EvidenceKind?

    public init(_ status: ActionStatus, _ content: String, externalRef: String? = nil, evidence: EvidenceKind? = nil, userNote: String? = nil,
                needsUserConfirmation: String? = nil, evidenceIfConfirmed: EvidenceKind? = nil) {
        self.status = status; self.content = content; self.externalRef = externalRef; self.evidence = evidence; self.userNote = userNote
        self.needsUserConfirmation = needsUserConfirmation; self.evidenceIfConfirmed = evidenceIfConfirmed
    }
}

public struct ToolContext: Sendable {
    public let jobId: String, taskTitle: String, nowMs: Int64
    public init(jobId: String, taskTitle: String, nowMs: Int64) { self.jobId = jobId; self.taskTitle = taskTitle; self.nowMs = nowMs }
}

/// A capability the agent can use. Side-effecting tools describe what they would do (`propose`) so the
/// `PolicyEngine` can decide, and must be able to look up a previous attempt by idempotency key (`reconcile`).
public protocol AgentTool {
    var spec: ToolSpec { get }
    /// True if calling it changes something outside the app (message, event, order).
    var sideEffect: Bool { get }
    /// Validates arguments and describes the action. Return nil only for tools that need no policy check.
    func propose(_ args: JSON) async throws -> ProposedAction?
    /// Throw `NetworkError` when the call may or may not have gone through.
    func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome
    /// Looks for the result of an earlier attempt with this key (e.g. a calendar event tagged with it).
    /// Return nil when the service offers no way to check – the runner then asks the user instead of retrying.
    func reconcile(_ idempotencyKey: String, _ args: JSON) async throws -> ToolOutcome?
}

extension AgentTool {
    public func reconcile(_ idempotencyKey: String, _ args: JSON) async throws -> ToolOutcome? { nil }
}

public struct ToolArgumentError: Error, CustomStringConvertible, Sendable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var description: String { message }
}

extension Rx {
    /// Replaces every match with what `transform` returns for it.
    func replace(_ s: String, _ transform: (Match) -> String) -> String {
        var out = "", last = 0
        for m in findAll(s) { out += s.sub(last, m.start) + transform(m); last = m.end }
        return out + s.sub(last)
    }
}

/// Removes secrets that should never reach a cloud prompt or a log line.
public enum Redactor {
    static let apiKey = Rx("\\b(sk-(?:ant-)?[A-Za-z0-9_-]{16,}|xai-[A-Za-z0-9]{16,}|AIza[0-9A-Za-z_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,})\\b")
    static let cardCandidate = Rx("\\b(?:\\d[ -]?){13,19}\\b")
    static let redemptionCode = Rx("\\b(redemption|gift ?card|voucher|claim|pin)\\s*(code|pin|number)?\\s*[:#]?\\s*([A-Z0-9]{4,}(?:[- ][A-Z0-9]{3,}){1,5}|[A-Z0-9]{10,})\\b", ignoreCase: true)
    static let bearer = Rx("(authorization:\\s*bearer\\s+)[^\\s]+", ignoreCase: true)

    public static func redact(_ text: String) -> String {
        var t = apiKey.replace(text, "[REDACTED KEY]")
        t = bearer.replace(t) { $0.groupValues[1] + "[REDACTED]" }
        t = cardCandidate.replace(t) { m in luhn(m.value.filter { $0.isASCII && $0.isNumber }) ? "[REDACTED CARD]" : m.value }
        t = redemptionCode.replace(t) { m in
            let code = m.groupValues[3]
            return (m.value.hasSuffix(code) ? String(m.value.dropLast(code.count)) : m.value) + "[REDACTED CODE]"
        }
        return t
    }

    public static func luhn(_ digits: String) -> Bool {
        guard (13...19).contains(digits.count) else { return false }
        var sum = 0
        for (i, c) in digits.reversed().enumerated() {
            var d = c.wholeNumberValue ?? 0
            if i % 2 == 1 { d *= 2; if d > 9 { d -= 9 } }
            sum += d
        }
        return sum % 10 == 0
    }
}

/// Turns a task into the brief the AI receives. Facts the user stated are kept apart from AI suggestions.
public enum BriefBuilder {
    public static func outcomeFor(_ task: SlipTask) -> OutcomeKind {
        if task.purchase != nil { return .PURCHASE }
        switch task.category.value {
        case .MESSAGE, .CALL: return .SEND_MESSAGE
        case .PLANNING, .SOCIAL: return .RESEARCH_PLAN
        default: return .GENERIC
        }
    }

    public static func build(_ task: SlipTask, extraInstructions: String?) -> String {
        var lines = ["Task: \(task.title)"]
        let items = task.checklist.filter { !$0.done }
        if !items.isEmpty { lines.append("Checklist: " + items.map(\.text).joined(separator: ", ")) }
        if let notes = task.notes { lines.append("Notes: \(notes)") }
        if let v = task.deadline?.value {
            var line = "Deadline: \(v.date)"
            if let time = v.time { line += " \(time)" }
            if let end = v.endDate { line += " – \(end)" }
            lines.append(line)
        }
        if !task.people.isEmpty { lines.append("People mentioned: " + task.people.map(\.value).joined(separator: ", ")) }
        if let v = task.purchase?.value {
            var parts = ["quantity \(v.quantity)"]
            if let x = v.unitPrice { parts.append("unit price \(x)") }
            if let x = v.item { parts.append("item \(x)") }
            if let x = v.merchant { parts.append("merchant \(x)") }
            if let x = v.recipient { parts.append("for \(x)") }
            if let x = v.country { parts.append("country \(x)") }
            lines.append("Purchase details the user gave: " + parts.joined(separator: ", "))
        }
        let open = task.clarifications.filter { $0.answer == nil }
        if !open.isEmpty { lines.append("Still unclear (ask the user rather than guessing): " + open.map(\.question).joined(separator: " | ")) }
        for c in task.clarifications { if let answer = c.answer { lines.append("User clarified – \(c.question) → \(answer)") } }
        if task.category.provenance == .AI_SUGGESTED { lines.append("(Category \(task.category.value.rawValue) is an on-device guess, not something the user said.)") }
        if let extra = extraInstructions, !extra.isBlank { lines.append("Extra instructions from the user: \(extra)") }
        return Redactor.redact(lines.joined(separator: "\n").trimmed)
    }
}

/// Shown before the FIRST delegation to each provider, and available any time from the job screen.
/// Built from the actual provider config and policy so it can't drift from what the code does.
public enum PrivacyDisclosure {
    public struct Section: Hashable, Sendable { public let heading: String, lines: [String] }

    public static func build(_ provider: ProviderConfig, _ policy: AgentPolicy, searchProvider: String?) -> [Section] {
        let vendor = provider.vendor
        var leaves = [
            "The selected task details shown before forwarding, including any notes, open checklist items and extra instructions.",
            "Your answers to the AI's questions while the job runs.",
            "Results of tools the AI uses (web pages it reads, calendar free/busy you allow, drafts it writes).",
        ]
        if policy.calendar != .OFF { leaves.append("Calendar events in the date range the AI asks for (titles and times), only for jobs that need them.") }
        leaves.append("Names and addresses you include in task details or replies. Spillway does not read your contacts.")
        let never = [
            "Your API keys (they are sent only as an authentication header to \(vendor), never inside a prompt).",
            "Your recovery code and saved provider keys are kept out of the brief. Never type passwords, card numbers or codes in a task or reply.",
            "Your microphone recordings and unrelated captures.",
        ]
        var whereTo = ["\(provider.displayName) – \(vendor), model \(provider.model). Billing: \(provider.billingLabel)."]
        if provider.supportsNativeWebSearch && policy.research == .AUTOMATIC { whereTo.append("Web searches run inside \(vendor)'s own search tool.") }
        if let searchProvider { whereTo.append("Web searches the app runs itself go to \(searchProvider) with your key.") }
        whereTo.append("Web pages the AI opens are fetched directly from this phone.")
        if provider.kind == .ANTHROPIC {
            whereTo.append("If Claude declines a request, Anthropic may answer it with another of its own models under the same key and billing (server-side fallback). You can turn this off in the provider settings.")
        }
        return [
            Section(heading: "What leaves this phone", lines: leaves),
            Section(heading: "Where it goes", lines: whereTo),
            Section(heading: "What never leaves", lines: never),
            Section(heading: "What stays in your control", lines: [
                "You review messages in your messaging app and finish purchases with the seller. Calendar actions follow your permissions.",
                "Nothing switches to a different paid provider without you choosing it.",
                "Spillway has no server of its own: jobs run on this phone and talk to the provider directly.",
            ]),
        ]
    }
}

/// Small JSON-schema builders for tool specs.
public func schema(_ required: [String], _ properties: [String: JSON]) -> JSON {
    ["type": "object", "properties": .object(properties), "required": .array(required.map(JSON.string)), "additionalProperties": false]
}
public func prop(_ type: String, _ description: String) -> JSON { ["type": .string(type), "description": .string(description)] }
public func arrayProp(_ itemType: String, _ description: String) -> JSON {
    ["type": "array", "items": ["type": .string(itemType)], "description": .string(description)]
}

/// The two control tools handled by the runner itself.
public enum ControlTools {
    public static let askUserName = "ask_user"
    public static let completeTaskName = "complete_task"
    public static let askUser = ToolSpec(
        askUserName,
        "Ask the user a question when information is missing or ambiguous (which contact, which shop, budget…). The job pauses until they answer.",
        schema(["question"], ["question": prop("string", "One clear question.")]))
    public static let completeTask = ToolSpec(
        completeTaskName,
        "Finish the job. Only call when the agreed scope is done. List the external references (event ids, message ids, order numbers) produced by tools in this job – they are verified. Never claim things that tools did not confirm.",
        schema(["summary", "references", "artifacts"], [
            "summary": prop("string", "What was done, plainly. Distinguish drafted from sent, ordered from delivered."),
            "references": arrayProp("string", "External references returned by tools (may be empty)."),
            "artifacts": [
                "type": "array",
                "description": "Deliverables such as an itinerary, with source links.",
                "items": schema(["title", "content", "links"], [
                    "title": prop("string", "Title"), "content": prop("string", "Content (plain text / markdown)"), "links": arrayProp("string", "Source URLs"),
                ]),
            ],
        ]))
}

public struct UserPreferences: Codable, Hashable, With, Sendable {
    public var homeCity: String?
    public var dateBudget: String?
    public var interests: [String] = []
    public var travelRadiusKm: Int?
    public var dietary: String?
    public var languages: [String] = []
    public var giftDeliveryEmail: String?
    public init() {}
}

/// Read-only access to the preferences the user saved in Settings.
public struct ReadPreferencesTool: AgentTool {
    let prefs: () -> UserPreferences
    public init(_ prefs: @escaping () -> UserPreferences) { self.prefs = prefs }
    public let spec = ToolSpec("read_preferences", "Read the user's saved preferences (home city, budget, interests, travel radius, dietary needs).", schema([], [:]))
    public let sideEffect = false
    public func propose(_ args: JSON) async throws -> ProposedAction? { nil }
    public func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return ToolOutcome(.SUCCEEDED, String(decoding: try encoder.encode(prefs()), as: UTF8.self), userNote: "Read your saved preferences")
    }
}

private let orderProperties: [String: JSON] = [
    "merchant": prop("string", "Merchant name"),
    "merchant_url": prop("string", "Checkout or product URL on the merchant's own site"),
    "items": arrayProp("string", "Exact line items, e.g. '1 × €20 e-gift card'"),
    "currency": prop("string", "ISO currency code"),
    "total_minor": prop("integer", "Total in minor units (cents)"),
    "fees_minor": prop("integer", "Fees in minor units, 0 if none"),
    "delivery": prop("string", "Delivery method and destination, e.g. 'e-mail to anna@example.com'"),
]

/// Prepares an exact order (no side effect). Merchant, items, amounts and delivery must be explicit;
/// the result is shown to the user and becomes the input for `CheckoutOrderTool`.
public struct PrepareOrderTool: AgentTool {
    public init() {}
    public let spec = ToolSpec(
        "prepare_order",
        "Prepare an exact order for the user's review. Use only facts the user gave or you verified from the merchant's site (cite the URL). Include regional redemption restrictions in notes.",
        schema(["merchant", "merchant_url", "items", "currency", "total_minor", "delivery", "notes"],
               orderProperties.merging(["notes": prop("string", "Terms, country restrictions, validity")]) { $1 }))
    public let sideEffect = false
    public func propose(_ args: JSON) async throws -> ProposedAction? { nil }
    public func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        guard let total = args["total_minor"]?.long else { throw ToolArgumentError("total_minor must be an integer") }
        let merchant = try args.str("merchant"), currency = try args.str("currency"), delivery = try args.str("delivery")
        let order = "Order prepared (not placed): \(merchant) – \(args.strList("items").joined(separator: "; ")) – " +
            "\(Money(amountMinor: total, currency: currency)) – delivery: \(delivery)"
        return ToolOutcome(.SUCCEEDED, order, externalRef: String("draft-\(idempotencyKey)".prefix(40)), evidence: .ORDER_PREPARED, userNote: order)
    }
}

/// Places an order. No merchant offers this app an order API, so checkout is always handed to the user:
/// the policy check and approval card still apply, and the result is recorded only when the user confirms
/// and supplies the merchant's order number.
public struct CheckoutOrderTool: AgentTool {
    public init() {}
    static let isoCurrency = Rx("[A-Z]{3}")
    public let spec = ToolSpec(
        "checkout_order",
        "Request checkout of a prepared order. The user completes payment and authentication on the merchant's site; you will receive the order number they report.",
        schema(["merchant", "merchant_url", "items", "currency", "total_minor", "delivery"], orderProperties))
    public let sideEffect = true
    public func propose(_ args: JSON) async throws -> ProposedAction? {
        let currency = try args.str("currency").uppercased()
        if !Self.isoCurrency.matches(currency) { throw ToolArgumentError("currency must be an ISO code") }
        guard let total = args["total_minor"]?.long, total > 0 else { throw ToolArgumentError("total_minor must be a positive integer") }
        let fees = args["fees_minor"]?.long.flatMap { $0 > 0 ? Money(amountMinor: $0, currency: currency) : nil }
        let items = args.strList("items")
        if items.isEmpty { throw ToolArgumentError("items empty") }
        let merchant = try args.str("merchant"), delivery = try args.str("delivery")
        return .purchase(merchant: merchant, items: items, total: Money(amountMinor: total, currency: currency), fees: fees, delivery: delivery)
    }
    public func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        let url = try args.str("merchant_url"), merchant = try args.str("merchant")
        if !url.hasPrefix("https://") { throw ToolArgumentError("merchant_url must be an https URL") }
        return ToolOutcome(
            .UNKNOWN, "Checkout handed to the user at \(url). Awaiting their confirmation and order number.",
            userNote: "Open \(url) to pay – Spillway never handles payment details",
            needsUserConfirmation: "Complete the order at \(merchant) (\(url)). Did it go through? Enter the order number from the confirmation.",
            evidenceIfConfirmed: .ORDER_CONFIRMED_BY_USER)
    }
}
