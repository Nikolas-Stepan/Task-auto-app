package app.spillway.core.agent

import kotlinx.serialization.json.JsonObject

/** Outcome of executing a tool. */
data class ToolOutcome(
    val status: ActionStatus,
    /** Shown to the model (after redaction). */
    val content: String,
    val externalRef: String? = null,
    val evidence: EvidenceKind? = null,
    /** Shown to the user in the job's step list. */
    val userNote: String? = null,
    /**
     * The action was handed to the user (e.g. merchant checkout, messaging app draft). The job pauses with this
     * question and the result stays UNKNOWN until the user confirms – it is never assumed.
     */
    val needsUserConfirmation: String? = null,
    /** Evidence recorded if the user confirms. */
    val evidenceIfConfirmed: EvidenceKind? = null,
)

data class ToolContext(val jobId: String, val taskTitle: String, val nowMs: Long)

/**
 * A capability the agent can use. Side-effecting tools describe what they would do ([propose]) so the
 * [PolicyEngine] can decide, and must be able to look up a previous attempt by idempotency key ([reconcile]).
 */
interface AgentTool {
    val spec: ToolSpec
    /** True if calling it changes something outside the app (message, event, order). */
    val sideEffect: Boolean

    /** Validates arguments and describes the action. Return null only for tools that need no policy check. */
    suspend fun propose(args: JsonObject): ProposedAction?

    suspend fun execute(args: JsonObject, idempotencyKey: String, ctx: ToolContext): ToolOutcome

    /**
     * Looks for the result of an earlier attempt with this key (e.g. a calendar event tagged with it).
     * Return null when the service offers no way to check – the runner then asks the user instead of retrying.
     */
    suspend fun reconcile(idempotencyKey: String, args: JsonObject): ToolOutcome? = null
}

class ToolArgumentException(message: String) : IllegalArgumentException(message)
