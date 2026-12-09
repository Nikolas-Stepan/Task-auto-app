package app.spillway.core.agent.tools

import app.spillway.core.agent.ActionStatus
import app.spillway.core.agent.AgentTool
import app.spillway.core.agent.EvidenceKind
import app.spillway.core.agent.ProposedAction
import app.spillway.core.agent.ToolArgumentException
import app.spillway.core.agent.ToolContext
import app.spillway.core.agent.ToolOutcome
import app.spillway.core.agent.ToolSpec
import app.spillway.core.model.Money
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Small JSON-schema builder for tool specs. */
fun schema(required: List<String>, block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties", block)
    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
    put("additionalProperties", false)
}

fun kotlinx.serialization.json.JsonObjectBuilder.prop(name: String, type: String, description: String) =
    putJsonObject(name) { put("type", type); put("description", description) }

fun kotlinx.serialization.json.JsonObjectBuilder.arrayProp(name: String, itemType: String, description: String) =
    putJsonObject(name) { put("type", "array"); putJsonObject("items") { put("type", itemType) }; put("description", description) }

fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    ?: throw ToolArgumentException("Missing required argument '$name'")

fun JsonObject.optStr(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
fun JsonObject.strList(name: String): List<String> = (this[name] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()

/** Names of the two control tools handled by the runner itself. */
object ControlTools {
    const val ASK_USER = "ask_user"
    const val COMPLETE_TASK = "complete_task"

    val askUser = ToolSpec(
        ASK_USER,
        "Ask the user a question when information is missing or ambiguous (which contact, which shop, budget…). The job pauses until they answer.",
        schema(listOf("question")) { prop("question", "string", "One clear question.") },
    )

    val completeTask = ToolSpec(
        COMPLETE_TASK,
        "Finish the job. Only call when the agreed scope is done. List the external references (event ids, message ids, order numbers) produced by tools in this job – they are verified. Never claim things that tools did not confirm.",
        schema(listOf("summary", "references", "artifacts")) {
            prop("summary", "string", "What was done, plainly. Distinguish drafted from sent, ordered from delivered.")
            arrayProp("references", "string", "External references returned by tools (may be empty).")
            putJsonObject("artifacts") {
                put("type", "array")
                put("description", "Deliverables such as an itinerary, with source links.")
                putJsonObject("items") {
                    put("type", "object")
                    putJsonObject("properties") {
                        prop("title", "string", "Title")
                        prop("content", "string", "Content (plain text / markdown)")
                        arrayProp("links", "string", "Source URLs")
                    }
                    putJsonArray("required") { add(JsonPrimitive("title")); add(JsonPrimitive("content")); add(JsonPrimitive("links")) }
                    put("additionalProperties", false)
                }
            }
        },
    )
}

@Serializable
data class UserPreferences(
    val homeCity: String? = null,
    val dateBudget: String? = null,
    val interests: List<String> = emptyList(),
    val travelRadiusKm: Int? = null,
    val dietary: String? = null,
    val languages: List<String> = emptyList(),
    val giftDeliveryEmail: String? = null,
)

/** Read-only access to the preferences the user saved in Settings. */
class ReadPreferencesTool(private val prefs: () -> UserPreferences) : AgentTool {
    override val spec = ToolSpec("read_preferences", "Read the user's saved preferences (home city, budget, interests, travel radius, dietary needs).", schema(emptyList()) {})
    override val sideEffect = false
    override suspend fun propose(args: JsonObject): ProposedAction? = null
    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext) =
        ToolOutcome(ActionStatus.SUCCEEDED, Json.encodeToString(UserPreferences.serializer(), prefs()), userNote = "Read your saved preferences")
}

/**
 * Prepares an exact order (no side effect). Merchant, items, amounts and delivery must be explicit;
 * the result is shown to the user and becomes the input for [CheckoutOrderTool].
 */
class PrepareOrderTool : AgentTool {
    override val spec = ToolSpec(
        "prepare_order",
        "Prepare an exact order for the user's review. Use only facts the user gave or you verified from the merchant's site (cite the URL). Include regional redemption restrictions in notes.",
        schema(listOf("merchant", "merchant_url", "items", "currency", "total_minor", "delivery", "notes")) {
            prop("merchant", "string", "Merchant name")
            prop("merchant_url", "string", "Checkout or product URL on the merchant's own site")
            arrayProp("items", "string", "Exact line items, e.g. '1 × €20 e-gift card'")
            prop("currency", "string", "ISO currency code")
            prop("total_minor", "integer", "Total in minor units (cents)")
            putJsonObject("fees_minor") { put("type", "integer"); put("description", "Fees in minor units, 0 if none") }
            prop("delivery", "string", "Delivery method and destination, e.g. 'e-mail to anna@example.com'")
            prop("notes", "string", "Terms, country restrictions, validity")
        },
    )
    override val sideEffect = false
    override suspend fun propose(args: JsonObject): ProposedAction? = null
    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome {
        val total = (args["total_minor"] as? JsonPrimitive)?.longOrNull ?: throw ToolArgumentException("total_minor must be an integer")
        val order = "Order prepared (not placed): ${args.str("merchant")} – ${args.strList("items").joinToString("; ")} – " +
            "${Money(total, args.str("currency"))} – delivery: ${args.str("delivery")}"
        return ToolOutcome(ActionStatus.SUCCEEDED, order, externalRef = "draft-$idempotencyKey".take(40), evidence = EvidenceKind.ORDER_PREPARED, userNote = order)
    }
}

/**
 * Places an order. No merchant offers this app an order API, so checkout is always handed to the user:
 * the policy check and approval card still apply, and the result is recorded only when the user confirms
 * and supplies the merchant's order number.
 */
class CheckoutOrderTool : AgentTool {
    override val spec = ToolSpec(
        "checkout_order",
        "Request checkout of a prepared order. The user completes payment and authentication on the merchant's site; you will receive the order number they report.",
        schema(listOf("merchant", "merchant_url", "items", "currency", "total_minor", "delivery")) {
            prop("merchant", "string", "Merchant name")
            prop("merchant_url", "string", "Merchant checkout URL")
            arrayProp("items", "string", "Exact line items")
            prop("currency", "string", "ISO currency code")
            prop("total_minor", "integer", "Total in minor units")
            putJsonObject("fees_minor") { put("type", "integer"); put("description", "Fees in minor units") }
            prop("delivery", "string", "Delivery method and destination")
        },
    )
    override val sideEffect = true

    override suspend fun propose(args: JsonObject): ProposedAction {
        val currency = args.str("currency").uppercase()
        if (!currency.matches(Regex("[A-Z]{3}"))) throw ToolArgumentException("currency must be an ISO code")
        val total = (args["total_minor"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: throw ToolArgumentException("total_minor must be a positive integer")
        val fees = (args["fees_minor"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
        return ProposedAction.Purchase(args.str("merchant"), args.strList("items").ifEmpty { throw ToolArgumentException("items empty") },
            Money(total, currency), fees?.let { Money(it, currency) }, args.str("delivery"))
    }

    override suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome {
        val url = args.str("merchant_url")
        if (!url.startsWith("https://")) throw ToolArgumentException("merchant_url must be an https URL")
        return ToolOutcome(
            ActionStatus.UNKNOWN,
            "Checkout handed to the user at $url. Awaiting their confirmation and order number.",
            userNote = "Open $url to pay – Spillway never handles payment details",
            needsUserConfirmation = "Complete the order at ${args.str("merchant")} ($url). Did it go through? Enter the order number from the confirmation.",
            evidenceIfConfirmed = EvidenceKind.ORDER_CONFIRMED_BY_USER,
        )
    }
}

internal fun JsonElement.asObjectOrEmpty(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
