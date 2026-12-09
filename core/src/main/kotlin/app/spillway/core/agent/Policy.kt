package app.spillway.core.agent

import app.spillway.core.model.Money
import kotlinx.serialization.Serializable

/**
 * User-defined permissions per connection. Stored by the app from Settings only – there is no tool, prompt or
 * model output path that can write a policy (see [PolicyEngine]).
 */
@Serializable
data class AgentPolicy(
    val research: ResearchMode = ResearchMode.AUTOMATIC,
    val calendar: CalendarMode = CalendarMode.APPROVAL_REQUIRED,
    val messaging: MessagingPolicy = MessagingPolicy(),
    val purchases: PurchasePolicy = PurchasePolicy(),
)

@Serializable enum class ResearchMode { AUTOMATIC, OFF }
@Serializable enum class CalendarMode { ALLOWED, APPROVAL_REQUIRED, OFF }

@Serializable
data class MessagingPolicy(
    val mode: MessagingMode = MessagingMode.APPROVAL_REQUIRED,
    /** Normalised phone numbers / e-mail addresses that may be messaged without approval (mode ALLOW_LISTED). */
    val allowedRecipients: List<String> = emptyList(),
)

@Serializable enum class MessagingMode { APPROVAL_REQUIRED, ALLOW_LISTED, OFF }

@Serializable
data class PurchasePolicy(
    val enabled: Boolean = false,
    val rules: List<PurchaseRule> = emptyList(),
)

/** Purchases within one rule may proceed without a per-order approval. Everything else needs approval. */
@Serializable
data class PurchaseRule(
    val merchant: String,
    val maxTotalMinor: Long,
    val currency: String,
    val maxOrders: Int,
    val periodDays: Int,
)

/** A side effect the agent wants to perform, described exactly as it would happen. */
@Serializable
sealed interface ProposedAction {
    @Serializable data class Research(val query: String) : ProposedAction
    @Serializable data class ReadCalendar(val from: String, val to: String) : ProposedAction
    @Serializable data class CreateCalendarEvent(val title: String, val start: String, val end: String, val location: String?, val calendar: String?) : ProposedAction
    @Serializable data class SendMessage(val channel: String, val recipientName: String, val recipientAddress: String, val body: String) : ProposedAction
    @Serializable data class Purchase(
        val merchant: String, val items: List<String>, val total: Money, val fees: Money?, val delivery: String,
    ) : ProposedAction
}

@Serializable
data class ApprovalField(val label: String, val value: String)

/** Exactly what the user is asked to approve. */
@Serializable
data class ApprovalCard(val title: String, val fields: List<ApprovalField>, val warning: String? = null)

sealed interface PolicyDecision {
    data object Allow : PolicyDecision
    data class NeedsApproval(val card: ApprovalCard, val reason: String) : PolicyDecision
    data class Deny(val reason: String) : PolicyDecision
}

/** Past successful purchases, used for frequency limits. */
data class PastPurchase(val merchant: String, val total: Money, val atEpochMs: Long)

object PolicyEngine {
    fun normaliseAddress(a: String): String {
        val t = a.trim().lowercase()
        return if ('@' in t) t else t.filter { it.isDigit() || it == '+' }
    }

    fun evaluate(action: ProposedAction, policy: AgentPolicy, pastPurchases: List<PastPurchase> = emptyList(), nowMs: Long = System.currentTimeMillis()): PolicyDecision =
        when (action) {
            is ProposedAction.Research ->
                if (policy.research == ResearchMode.AUTOMATIC) PolicyDecision.Allow else PolicyDecision.Deny("Web research is turned off in Settings.")
            is ProposedAction.ReadCalendar ->
                if (policy.calendar == CalendarMode.OFF) PolicyDecision.Deny("Calendar access is turned off.") else PolicyDecision.Allow
            is ProposedAction.CreateCalendarEvent -> when (policy.calendar) {
                CalendarMode.OFF -> PolicyDecision.Deny("Calendar access is turned off.")
                CalendarMode.ALLOWED -> PolicyDecision.Allow
                CalendarMode.APPROVAL_REQUIRED -> PolicyDecision.NeedsApproval(card(action), "Calendar changes need your approval.")
            }
            is ProposedAction.SendMessage -> when (policy.messaging.mode) {
                MessagingMode.OFF -> PolicyDecision.Deny("Sending messages is turned off.")
                MessagingMode.APPROVAL_REQUIRED -> PolicyDecision.NeedsApproval(card(action), "Sending messages needs your approval.")
                MessagingMode.ALLOW_LISTED -> {
                    val allowed = policy.messaging.allowedRecipients.map(::normaliseAddress)
                    if (normaliseAddress(action.recipientAddress) in allowed) PolicyDecision.Allow
                    else PolicyDecision.NeedsApproval(card(action), "${action.recipientName} is not on your allowed-recipients list.")
                }
            }
            is ProposedAction.Purchase -> evaluatePurchase(action, policy.purchases, pastPurchases, nowMs)
        }

    private fun evaluatePurchase(a: ProposedAction.Purchase, p: PurchasePolicy, past: List<PastPurchase>, nowMs: Long): PolicyDecision {
        if (!p.enabled) return PolicyDecision.NeedsApproval(card(a), "Purchases always need your approval (no purchase limits set).")
        val total = a.total.amountMinor + (a.fees?.takeIf { it.currency == a.total.currency }?.amountMinor ?: 0)
        val rule = p.rules.firstOrNull { it.merchant.equals(a.merchant, ignoreCase = true) && it.currency == a.total.currency }
            ?: return PolicyDecision.NeedsApproval(card(a), "${a.merchant} in ${a.total.currency} is not covered by your purchase limits.")
        if (a.fees != null && a.fees.currency != a.total.currency) return PolicyDecision.NeedsApproval(card(a), "Fees are in a different currency.")
        if (total > rule.maxTotalMinor) return PolicyDecision.NeedsApproval(card(a), "Total exceeds your ${Money(rule.maxTotalMinor, rule.currency)} limit for ${rule.merchant}.")
        val since = nowMs - rule.periodDays * 86_400_000L
        val count = past.count { it.merchant.equals(rule.merchant, ignoreCase = true) && it.atEpochMs >= since }
        if (count >= rule.maxOrders) return PolicyDecision.NeedsApproval(card(a), "You allowed ${rule.maxOrders} order(s) per ${rule.periodDays} days at ${rule.merchant}; this would exceed it.")
        return PolicyDecision.Allow
    }

    fun card(a: ProposedAction): ApprovalCard = when (a) {
        is ProposedAction.CreateCalendarEvent -> ApprovalCard(
            "Add to calendar",
            listOfNotNull(ApprovalField("Event", a.title), ApprovalField("Starts", a.start), ApprovalField("Ends", a.end),
                a.location?.let { ApprovalField("Location", it) }, a.calendar?.let { ApprovalField("Calendar", it) }),
        )
        is ProposedAction.SendMessage -> ApprovalCard(
            "Send message",
            listOf(ApprovalField("To", "${a.recipientName} (${a.recipientAddress})"), ApprovalField("Via", a.channel), ApprovalField("Message", a.body)),
        )
        is ProposedAction.Purchase -> ApprovalCard(
            "Approve purchase",
            listOfNotNull(
                ApprovalField("Merchant", a.merchant), ApprovalField("Items", a.items.joinToString("\n")),
                ApprovalField("Total", a.total.toString()), a.fees?.let { ApprovalField("Fees", it.toString()) },
                ApprovalField("Delivery", a.delivery),
            ),
            warning = "Spillway cannot pay for you. Approving opens the merchant's checkout for you to complete.",
        )
        is ProposedAction.Research -> ApprovalCard("Web research", listOf(ApprovalField("Query", a.query)))
        is ProposedAction.ReadCalendar -> ApprovalCard("Read calendar", listOf(ApprovalField("From", a.from), ApprovalField("To", a.to)))
    }
}
