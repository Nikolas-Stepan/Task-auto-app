// Port of core/agent/Policy.kt.
import Foundation

/// User-defined permissions per connection. Stored by the app from Settings only – there is no tool, prompt or
/// model output path that can write a policy (see `PolicyEngine`).
public struct AgentPolicy: Codable, Hashable, With, Sendable {
    public var research: ResearchMode
    public var calendar: CalendarMode
    public var messaging: MessagingPolicy
    public var purchases: PurchasePolicy
    public init(research: ResearchMode = .AUTOMATIC, calendar: CalendarMode = .APPROVAL_REQUIRED, messaging: MessagingPolicy = MessagingPolicy(), purchases: PurchasePolicy = PurchasePolicy()) {
        self.research = research; self.calendar = calendar; self.messaging = messaging; self.purchases = purchases
    }
}

public enum ResearchMode: String, Codable, Sendable { case AUTOMATIC, OFF }
public enum CalendarMode: String, Codable, Sendable { case ALLOWED, APPROVAL_REQUIRED, OFF }
public enum MessagingMode: String, Codable, Sendable { case APPROVAL_REQUIRED, ALLOW_LISTED, OFF }

public struct MessagingPolicy: Codable, Hashable, With, Sendable {
    public var mode: MessagingMode
    /// Normalised phone numbers / e-mail addresses that may be messaged without approval (mode ALLOW_LISTED).
    public var allowedRecipients: [String]
    public init(mode: MessagingMode = .APPROVAL_REQUIRED, allowedRecipients: [String] = []) { self.mode = mode; self.allowedRecipients = allowedRecipients }
}

public struct PurchasePolicy: Codable, Hashable, With, Sendable {
    public var enabled: Bool
    public var rules: [PurchaseRule]
    public init(enabled: Bool = false, rules: [PurchaseRule] = []) { self.enabled = enabled; self.rules = rules }
}

/// Purchases within one rule may proceed without a per-order approval. Everything else needs approval.
public struct PurchaseRule: Codable, Hashable, Sendable {
    public var merchant: String, maxTotalMinor: Int64, currency: String, maxOrders: Int, periodDays: Int
    public init(merchant: String, maxTotalMinor: Int64, currency: String, maxOrders: Int, periodDays: Int) {
        self.merchant = merchant; self.maxTotalMinor = maxTotalMinor; self.currency = currency; self.maxOrders = maxOrders; self.periodDays = periodDays
    }
}

/// A side effect the agent wants to perform, described exactly as it would happen.
public enum ProposedAction: Codable, Hashable, Sendable {
    case research(query: String)
    case readCalendar(from: String, to: String)
    case createCalendarEvent(title: String, start: String, end: String, location: String?, calendar: String?)
    case sendMessage(channel: String, recipientName: String, recipientAddress: String, body: String)
    case purchase(merchant: String, items: [String], total: Money, fees: Money?, delivery: String)
}

public struct ApprovalField: Codable, Hashable, Sendable {
    public let label: String, value: String
    public init(_ label: String, _ value: String) { self.label = label; self.value = value }
}

/// Exactly what the user is asked to approve.
public struct ApprovalCard: Codable, Hashable, Sendable {
    public let title: String, fields: [ApprovalField], warning: String?
    public init(_ title: String, _ fields: [ApprovalField], warning: String? = nil) { self.title = title; self.fields = fields; self.warning = warning }
}

public enum PolicyDecision: Hashable, Sendable {
    case allow
    case needsApproval(card: ApprovalCard, reason: String)
    case deny(reason: String)
}

/// Past successful purchases, used for frequency limits.
public struct PastPurchase: Hashable, Sendable {
    public let merchant: String, total: Money, atEpochMs: Int64
    public init(merchant: String, total: Money, atEpochMs: Int64) { self.merchant = merchant; self.total = total; self.atEpochMs = atEpochMs }
}

public enum PolicyEngine {
    public static func normaliseAddress(_ a: String) -> String {
        let t = a.trimmed.lowercased()
        return t.contains("@") ? t : t.filter { $0.isASCII && $0.isNumber || $0 == "+" }
    }

    public static func evaluate(_ action: ProposedAction, _ policy: AgentPolicy, pastPurchases: [PastPurchase] = [], nowMs: Int64 = Instant.now().epochMilli) -> PolicyDecision {
        switch action {
        case .research:
            return policy.research == .AUTOMATIC ? .allow : .deny(reason: "Web research is turned off in Settings.")
        case .readCalendar:
            return policy.calendar == .OFF ? .deny(reason: "Calendar access is turned off.") : .allow
        case .createCalendarEvent:
            switch policy.calendar {
            case .OFF: return .deny(reason: "Calendar access is turned off.")
            case .ALLOWED: return .allow
            case .APPROVAL_REQUIRED: return .needsApproval(card: card(action), reason: "Calendar changes need your approval.")
            }
        case .sendMessage(_, let name, let address, _):
            switch policy.messaging.mode {
            case .OFF: return .deny(reason: "Sending messages is turned off.")
            case .APPROVAL_REQUIRED: return .needsApproval(card: card(action), reason: "Sending messages needs your approval.")
            case .ALLOW_LISTED:
                let allowed = policy.messaging.allowedRecipients.map(normaliseAddress)
                return allowed.contains(normaliseAddress(address)) ? .allow : .needsApproval(card: card(action), reason: "\(name) is not on your allowed-recipients list.")
            }
        case .purchase(let merchant, _, let total, let fees, _):
            let p = policy.purchases, c = card(action)
            if !p.enabled { return .needsApproval(card: c, reason: "Purchases always need your approval (no purchase limits set).") }
            let sum = total.amountMinor + (fees?.currency == total.currency ? fees?.amountMinor ?? 0 : 0)
            guard let rule = p.rules.first(where: { $0.merchant.lowercased() == merchant.lowercased() && $0.currency == total.currency }) else {
                return .needsApproval(card: c, reason: "\(merchant) in \(total.currency) is not covered by your purchase limits.")
            }
            if let fees, fees.currency != total.currency { return .needsApproval(card: c, reason: "Fees are in a different currency.") }
            if sum > rule.maxTotalMinor {
                return .needsApproval(card: c, reason: "Total exceeds your \(Money(amountMinor: rule.maxTotalMinor, currency: rule.currency)) limit for \(rule.merchant).")
            }
            let since = nowMs - Int64(rule.periodDays) * 86_400_000
            let count = pastPurchases.filter { $0.merchant.lowercased() == rule.merchant.lowercased() && $0.atEpochMs >= since }.count
            if count >= rule.maxOrders {
                return .needsApproval(card: c, reason: "You allowed \(rule.maxOrders) order(s) per \(rule.periodDays) days at \(rule.merchant); this would exceed it.")
            }
            return .allow
        }
    }

    public static func card(_ a: ProposedAction) -> ApprovalCard {
        switch a {
        case .createCalendarEvent(let title, let start, let end, let location, let calendar):
            var fields = [ApprovalField("Event", title), ApprovalField("Starts", start), ApprovalField("Ends", end)]
            if let location { fields.append(ApprovalField("Location", location)) }
            if let calendar { fields.append(ApprovalField("Calendar", calendar)) }
            return ApprovalCard("Add to calendar", fields)
        case .sendMessage(let channel, let name, let address, let body):
            return ApprovalCard("Send message", [ApprovalField("To", "\(name) (\(address))"), ApprovalField("Via", channel), ApprovalField("Message", body)])
        case .purchase(let merchant, let items, let total, let fees, let delivery):
            var fields = [ApprovalField("Merchant", merchant), ApprovalField("Items", items.joined(separator: "\n")), ApprovalField("Total", total.description)]
            if let fees { fields.append(ApprovalField("Fees", fees.description)) }
            fields.append(ApprovalField("Delivery", delivery))
            return ApprovalCard("Approve purchase", fields, warning: "Spillway cannot pay for you. Approving opens the merchant's checkout for you to complete.")
        case .research(let query): return ApprovalCard("Web research", [ApprovalField("Query", query)])
        case .readCalendar(let from, let to): return ApprovalCard("Read calendar", [ApprovalField("From", from), ApprovalField("To", to)])
        }
    }
}
