package app.spillway.core.agent

import kotlinx.serialization.Serializable

@Serializable
enum class JobState { QUEUED, WORKING, NEEDS_INPUT, COMPLETED, FAILED, CANCELLED }

val JobState.isTerminal get() = this == JobState.COMPLETED || this == JobState.FAILED || this == JobState.CANCELLED

/** What the task must achieve for the job to count as done – decides the evidence the verifier needs. */
@Serializable
enum class OutcomeKind { RESEARCH_PLAN, SEND_MESSAGE, CALENDAR_EVENT, PURCHASE, GENERIC }

@Serializable
data class JobStep(val atEpochMs: Long, val kind: StepKind, val text: String)

@Serializable
enum class StepKind { INFO, TOOL, RESULT, BLOCKER, ERROR, USER }

@Serializable
sealed interface PendingInput {
    val toolCallId: String
    @Serializable data class Question(override val toolCallId: String, val question: String) : PendingInput
    @Serializable data class Approval(override val toolCallId: String, val actionKey: String, val card: ApprovalCard, val reason: String) : PendingInput
    /** An external action whose result is unknown and could not be reconciled automatically. */
    @Serializable data class ConfirmOutcome(override val toolCallId: String, val actionKey: String, val question: String) : PendingInput
}

@Serializable
data class Artifact(val title: String, val content: String, val links: List<String> = emptyList())

@Serializable
data class JobResult(
    val summary: String,
    val verified: Boolean,
    val evidence: List<String>,
    val artifacts: List<Artifact> = emptyList(),
    /** E.g. "Draft prepared – not sent", "Ordered – not yet delivered". */
    val statusNote: String? = null,
)

@Serializable
data class AgentJob(
    val id: String,
    val taskId: String,
    val occurrenceId: String,
    val taskTitle: String,
    val taskBrief: String,
    val outcome: OutcomeKind,
    val providerId: String,
    val state: JobState = JobState.QUEUED,
    val steps: List<JobStep> = emptyList(),
    val conversation: List<ChatItem> = emptyList(),
    val pending: PendingInput? = null,
    /** User decisions on approval cards, keyed by action idempotency key. */
    val approvals: Map<String, Boolean> = emptyMap(),
    /** User answers to ask_user calls, keyed by tool-call id. */
    val answers: Map<String, String> = emptyMap(),
    val result: JobResult? = null,
    val failure: String? = null,
    val turns: Int = 0,
    val containerId: String? = null,
    /** Source links returned by provider-native web search. */
    val sources: List<String> = emptyList(),
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val version: Long = 0,
)

/** One external side effect, recorded *before* it is attempted (write-ahead) so retries never repeat it blindly. */
@Serializable
data class ActionRecord(
    val key: String,
    val jobId: String,
    val tool: String,
    val argumentsJson: String,
    val status: ActionStatus,
    val resultJson: String? = null,
    /** External reference returned by the service (event id, message id, order number). */
    val externalRef: String? = null,
    val evidenceKind: EvidenceKind? = null,
    /** For actions handed to the user: evidence recorded once they confirm. */
    val confirmEvidence: EvidenceKind? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

@Serializable
enum class ActionStatus { PENDING, SUCCEEDED, FAILED, UNKNOWN }

@Serializable
enum class EvidenceKind {
    RESEARCH, CALENDAR_EVENT_VERIFIED, MESSAGE_SENT_CONFIRMED, MESSAGE_SENT_USER_CONFIRMED, MESSAGE_DRAFT, ORDER_PREPARED, ORDER_CONFIRMED_BY_USER,
}

interface JobStore {
    suspend fun load(id: String): AgentJob?
    /** Optimistic concurrency: fails if the stored version differs from job.version - 1. */
    suspend fun save(job: AgentJob)
    suspend fun ledger(key: String): ActionRecord?
    suspend fun putLedger(record: ActionRecord)
    suspend fun ledgerForJob(jobId: String): List<ActionRecord>
    suspend fun successfulPurchases(): List<ActionRecord>
}

class ConcurrentModification(message: String) : IllegalStateException(message)

class InMemoryJobStore : JobStore {
    private val jobs = mutableMapOf<String, AgentJob>()
    private val ledger = linkedMapOf<String, ActionRecord>()
    override suspend fun load(id: String) = synchronized(this) { jobs[id] }
    override suspend fun save(job: AgentJob) = synchronized(this) {
        val cur = jobs[job.id]
        if (cur != null && cur.version != job.version - 1) throw ConcurrentModification("job ${job.id}: stored v${cur.version}, writing v${job.version}")
        jobs[job.id] = job
    }
    override suspend fun ledger(key: String) = synchronized(this) { ledger[key] }
    override suspend fun putLedger(record: ActionRecord) = synchronized(this) { ledger[record.key] = record }
    override suspend fun ledgerForJob(jobId: String) = synchronized(this) { ledger.values.filter { it.jobId == jobId } }
    override suspend fun successfulPurchases() = synchronized(this) { ledger.values.filter { it.tool == "checkout_order" && it.status == ActionStatus.SUCCEEDED } }
}
