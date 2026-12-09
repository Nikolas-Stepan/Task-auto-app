package app.spillway.core.agent

import app.spillway.core.agent.tools.ControlTools
import app.spillway.core.agent.tools.optStr
import app.spillway.core.agent.tools.strList
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Durable agent loop. Every step is persisted before the next one starts, so a killed process resumes exactly
 * where it stopped. Side effects go through a write-ahead [ActionRecord] ledger keyed by an idempotency key:
 * a retried call never repeats a confirmed action, and an action with an unknown result is reconciled (or
 * the user is asked) instead of being retried blindly.
 */
class AgentRunner(
    private val store: JobStore,
    private val providers: (String) -> LlmProvider?,
    tools: List<AgentTool>,
    private val policy: () -> AgentPolicy,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val maxTurns: Int = 24,
    private val maxPauseResumes: Int = 5,
) {
    private val tools = tools.associateBy { it.spec.name }
    private val json = Json { ignoreUnknownKeys = true }

    // ------------------------------------------------------------------ lifecycle

    fun newJob(taskId: String, occurrenceId: String, title: String, brief: String, outcome: OutcomeKind, providerId: String): AgentJob {
        val now = clock()
        return AgentJob(
            id = UUID.randomUUID().toString(), taskId = taskId, occurrenceId = occurrenceId, taskTitle = title, taskBrief = brief,
            outcome = outcome, providerId = providerId, conversation = listOf(ChatItem.User(Redactor.redact(brief))),
            steps = listOf(JobStep(now, StepKind.INFO, "Queued")), createdAtEpochMs = now, updatedAtEpochMs = now,
        )
    }

    suspend fun enqueue(job: AgentJob): AgentJob { store.save(job); return job }

    private suspend fun save(job: AgentJob): AgentJob {
        val next = job.copy(version = job.version + 1, updatedAtEpochMs = clock())
        store.save(next)
        return next
    }

    private fun AgentJob.step(kind: StepKind, text: String) = copy(steps = steps + JobStep(clock(), kind, Redactor.redact(text)))

    suspend fun cancel(jobId: String): AgentJob {
        val job = store.load(jobId) ?: error("No job $jobId")
        if (job.state.isTerminal) return job
        return save(job.copy(state = JobState.CANCELLED, pending = null).step(StepKind.INFO, "Cancelled by you"))
    }

    suspend fun answer(jobId: String, text: String): AgentJob {
        val job = store.load(jobId) ?: error("No job $jobId")
        val p = job.pending as? PendingInput.Question ?: error("Job is not waiting for an answer")
        return save(job.copy(answers = job.answers + (p.toolCallId to Redactor.redact(text)), pending = null, state = JobState.QUEUED).step(StepKind.USER, "You answered: $text"))
    }

    suspend fun decide(jobId: String, approve: Boolean): AgentJob {
        val job = store.load(jobId) ?: error("No job $jobId")
        val p = job.pending as? PendingInput.Approval ?: error("Job is not waiting for an approval")
        return save(job.copy(approvals = job.approvals + (p.actionKey to approve), pending = null, state = JobState.QUEUED)
            .step(StepKind.USER, if (approve) "You approved: ${p.card.title}" else "You declined: ${p.card.title}"))
    }

    /** The user reports whether a handed-off / uncertain action actually happened (with the service's reference). */
    suspend fun confirmOutcome(jobId: String, happened: Boolean, reference: String?): AgentJob {
        val job = store.load(jobId) ?: error("No job $jobId")
        val p = job.pending as? PendingInput.ConfirmOutcome ?: error("Job is not waiting for a confirmation")
        val rec = store.ledger(p.actionKey) ?: error("No action ${p.actionKey}")
        val ref = reference?.trim()?.takeIf { it.isNotEmpty() }
        store.putLedger(
            rec.copy(
                status = if (happened) ActionStatus.SUCCEEDED else ActionStatus.FAILED,
                externalRef = ref ?: rec.externalRef,
                evidenceKind = if (happened) rec.confirmEvidence ?: rec.evidenceKind else rec.evidenceKind,
                resultJson = if (happened) "The user confirmed this happened" + (ref?.let { ". Reference: $it" } ?: ".")
                else "The user reports this did NOT happen.",
                updatedAtEpochMs = clock(),
            ),
        )
        return save(job.copy(pending = null, state = JobState.QUEUED).step(StepKind.USER, if (happened) "You confirmed it happened${ref?.let { " ($it)" } ?: ""}" else "You said it did not happen"))
    }

    // ------------------------------------------------------------------ main loop

    private sealed interface CallResult {
        data class Done(val result: ToolResult, val note: String? = null) : CallResult
        data class Pause(val pending: PendingInput, val note: String) : CallResult
        data class Finish(val result: JobResult) : CallResult
    }

    /** Runs until the job completes, fails, needs input or is cancelled. Throws [ProviderException] (retryable) for the scheduler to back off. */
    suspend fun run(jobId: String): AgentJob {
        var job = store.load(jobId) ?: error("No job $jobId")
        if (job.state.isTerminal || job.pending != null) return job
        val provider = providers(job.providerId)
            ?: return save(job.copy(state = JobState.FAILED, failure = "The AI provider used for this job is no longer connected. Nothing was sent elsewhere.")
                .step(StepKind.ERROR, "Provider disconnected"))
        if (job.state != JobState.WORKING) job = save(job.copy(state = JobState.WORKING).step(StepKind.INFO, "Working with ${provider.config.displayName}"))

        var pauseResumes = 0
        while (true) {
            if (isCancelled(job.id)) return store.load(job.id)!!
            val last = job.conversation.last()
            if (last is ChatItem.Assistant && last.toolCalls.isNotEmpty()) {
                val results = mutableListOf<ToolResult>()
                val notes = mutableListOf<String>()
                for (call in last.toolCalls) {
                    when (val r = handleCall(job, call)) {
                        is CallResult.Done -> { results += r.result; r.note?.let(notes::add) }
                        is CallResult.Pause -> {
                            notes.forEach { job = job.step(StepKind.TOOL, it) }
                            return save(job.copy(state = JobState.NEEDS_INPUT, pending = r.pending).step(StepKind.BLOCKER, r.note))
                        }
                        is CallResult.Finish -> {
                            val note = r.result.statusNote ?: if (r.result.verified) "Completed and verified" else "Finished – needs your confirmation"
                            return save(job.copy(state = JobState.COMPLETED, result = r.result, pending = null).step(StepKind.RESULT, note))
                        }
                    }
                }
                notes.forEach { job = job.step(StepKind.TOOL, it) }
                job = save(job.copy(conversation = job.conversation + ChatItem.ToolResults(results)))
                continue
            }
            if (last is ChatItem.Assistant && !last.paused) {
                // The model stopped without finishing. Nudge once, then give the task back to the user.
                val nudged = job.conversation.takeLast(3).any { it is ChatItem.User && it.text.startsWith(NUDGE) }
                if (nudged) {
                    return save(job.copy(state = JobState.FAILED, failure = "The AI stopped without completing the task: ${last.text.take(300)}").step(StepKind.ERROR, "Stopped without completing"))
                }
                job = save(job.copy(conversation = job.conversation + ChatItem.User("$NUDGE Call ${ControlTools.COMPLETE_TASK} if the agreed scope is done, or ${ControlTools.ASK_USER} if you need something.")))
                continue
            }
            if (last is ChatItem.Assistant && last.paused && ++pauseResumes > maxPauseResumes) {
                return save(job.copy(state = JobState.FAILED, failure = "The provider kept pausing its turn.").step(StepKind.ERROR, "Provider paused repeatedly"))
            }
            if (job.turns >= maxTurns) {
                return save(job.copy(state = JobState.FAILED, failure = "Stopped after $maxTurns steps without finishing. Progress so far is kept.").step(StepKind.ERROR, "Step limit reached"))
            }
            val request = ProviderRequest(
                system = systemPrompt(job), history = job.conversation, tools = toolSpecs(provider),
                nativeWebSearch = provider.config.supportsNativeWebSearch && policy().research == ResearchMode.AUTOMATIC,
                containerId = job.containerId,
            )
            val turn = try {
                provider.send(request)
            } catch (e: ProviderException) {
                if (e.retryable) throw e
                return save(job.copy(state = JobState.FAILED, failure = e.message).step(StepKind.ERROR, e.message ?: "Provider error"))
            }
            if (turn.stop == StopKind.REFUSAL) {
                return save(job.copy(state = JobState.FAILED, failure = "The provider declined this request.").step(StepKind.ERROR, "Declined by provider"))
            }
            job = save(
                job.copy(
                    conversation = job.conversation + ChatItem.Assistant(turn.text, turn.toolCalls, turn.providerRaw, paused = turn.stop == StopKind.PAUSED),
                    turns = job.turns + 1, containerId = turn.containerId ?: job.containerId,
                    sources = (job.sources + turn.sources).distinct(),
                    inputTokens = job.inputTokens + turn.inputTokens, outputTokens = job.outputTokens + turn.outputTokens,
                ).let { j -> if (turn.text.isNotBlank()) j.step(StepKind.INFO, turn.text.take(240)) else j }
                    .let { j -> if (turn.sources.isNotEmpty()) j.step(StepKind.TOOL, "Searched the web (${turn.sources.size} sources)") else j },
            )
        }
    }

    private suspend fun isCancelled(jobId: String) = store.load(jobId)?.state == JobState.CANCELLED

    private fun toolSpecs(provider: LlmProvider): List<ToolSpec> {
        val research = policy().research == ResearchMode.AUTOMATIC
        return listOf(ControlTools.askUser, ControlTools.completeTask) + tools.values
            .filter { research || it.spec.name !in setOf("web_search", "fetch_url") }
            // Provider-native search replaces our search tool.
            .filter { !(provider.config.supportsNativeWebSearch && it.spec.name == "web_search") }
            .map { it.spec }
    }

    private suspend fun handleCall(job: AgentJob, call: ToolCall): CallResult {
        if (call.name == ControlTools.ASK_USER) {
            val answer = job.answers[call.id]
            if (answer != null) return CallResult.Done(ToolResult(call.id, "User answered: $answer"))
            val q = parseArgs(call)?.optStr("question") ?: "The AI needs more information."
            return CallResult.Pause(PendingInput.Question(call.id, q), "Question for you: $q")
        }
        if (call.name == ControlTools.COMPLETE_TASK) return verifyCompletion(job, call)

        val tool = tools[call.name] ?: return CallResult.Done(ToolResult(call.id, "Unknown tool ${call.name}", isError = true))
        val args = parseArgs(call) ?: return CallResult.Done(ToolResult(call.id, "Arguments were not valid JSON.", isError = true))
        val key = idempotencyKey(job.id, call.name, args)
        val existing = store.ledger(key)

        when (existing?.status) {
            ActionStatus.SUCCEEDED -> return CallResult.Done(ToolResult(call.id, existing.resultJson ?: "Already done."))
            ActionStatus.PENDING, ActionStatus.UNKNOWN -> {
                if (existing.confirmEvidence != null) {
                    // Handed to the user; still waiting for their confirmation.
                    return CallResult.Pause(PendingInput.ConfirmOutcome(call.id, key, existing.resultJson ?: "Did this happen?"), "Waiting for your confirmation")
                }
                // Crash or connection loss mid-action: investigate before any retry.
                val reconciled = runCatching { tool.reconcile(key, args) }.getOrNull()
                if (reconciled != null && reconciled.status == ActionStatus.SUCCEEDED) {
                    store.putLedger(existing.copy(status = ActionStatus.SUCCEEDED, resultJson = Redactor.redact(reconciled.content), externalRef = reconciled.externalRef, evidenceKind = reconciled.evidence, updatedAtEpochMs = clock()))
                    return CallResult.Done(ToolResult(call.id, Redactor.redact(reconciled.content)), "Confirmed an earlier attempt: ${describe(call.name)}")
                }
                if (tool.sideEffect && reconciled == null) {
                    val q = "Spillway lost track of \"${describe(call.name)}\" mid-way. Did it happen? (It will not be retried until you say.)"
                    store.putLedger(existing.copy(status = ActionStatus.UNKNOWN, confirmEvidence = evidenceForUnknown(call.name), resultJson = q, updatedAtEpochMs = clock()))
                    return CallResult.Pause(PendingInput.ConfirmOutcome(call.id, key, q), "Unknown result – needs your check")
                }
                // Reconciliation proved it did not happen (or the tool has no side effect): safe to retry.
            }
            ActionStatus.FAILED -> if (existing.confirmEvidence != null) {
                // The user said a handed-off action did not happen: report it, never re-trigger it silently.
                return CallResult.Done(ToolResult(call.id, existing.resultJson ?: "The user reports this did NOT happen.", isError = true))
            }
            null -> Unit
        }

        val proposed = try { tool.propose(args) } catch (e: ToolArgumentException) {
            return CallResult.Done(ToolResult(call.id, "Invalid arguments: ${e.message}", isError = true))
        }
        if (proposed != null) {
            val past = store.successfulPurchases().mapNotNull { rec ->
                runCatching { tools["checkout_order"]?.propose(json.parseToJsonElement(rec.argumentsJson).jsonObject) as? ProposedAction.Purchase }
                    .getOrNull()?.let { PastPurchase(it.merchant, it.total, rec.updatedAtEpochMs) }
            }
            when (val d = PolicyEngine.evaluate(proposed, policy(), past, clock())) {
                is PolicyDecision.Deny -> return CallResult.Done(ToolResult(call.id, "Not permitted: ${d.reason}", isError = true))
                is PolicyDecision.NeedsApproval -> when (job.approvals[key]) {
                    true -> Unit
                    false -> return CallResult.Done(ToolResult(call.id, "The user declined this action. Do not retry it; continue without it or ask what to do.", isError = true))
                    null -> return CallResult.Pause(PendingInput.Approval(call.id, key, d.card, d.reason), "Needs your approval: ${d.card.title}")
                }
                PolicyDecision.Allow -> Unit
            }
        }

        if (isCancelled(job.id)) return CallResult.Done(ToolResult(call.id, "Job cancelled", isError = true))
        val now = clock()
        val record = ActionRecord(key, job.id, call.name, canonical(args), ActionStatus.PENDING, createdAtEpochMs = now, updatedAtEpochMs = now)
        store.putLedger(record) // write-ahead
        val outcome = try {
            tool.execute(args, key, ToolContext(job.id, job.taskTitle, now))
        } catch (e: ToolArgumentException) {
            store.putLedger(record.copy(status = ActionStatus.FAILED, resultJson = e.message, updatedAtEpochMs = clock()))
            return CallResult.Done(ToolResult(call.id, "Invalid arguments: ${e.message}", isError = true))
        } catch (e: IOException) {
            if (!tool.sideEffect) {
                store.putLedger(record.copy(status = ActionStatus.FAILED, resultJson = e.message, updatedAtEpochMs = clock()))
                return CallResult.Done(ToolResult(call.id, "Network error: ${e.message}", isError = true))
            }
            // Result unknown: leave UNKNOWN; next pass reconciles or asks the user.
            store.putLedger(record.copy(status = ActionStatus.UNKNOWN, resultJson = e.message, updatedAtEpochMs = clock()))
            return handleCall(job, call)
        }
        val content = Redactor.redact(outcome.content)
        if (outcome.needsUserConfirmation != null) {
            store.putLedger(record.copy(status = ActionStatus.UNKNOWN, resultJson = outcome.needsUserConfirmation, externalRef = outcome.externalRef,
                confirmEvidence = outcome.evidenceIfConfirmed ?: outcome.evidence, updatedAtEpochMs = clock()))
            return CallResult.Pause(PendingInput.ConfirmOutcome(call.id, key, outcome.needsUserConfirmation), outcome.userNote ?: "Handed to you")
        }
        store.putLedger(record.copy(status = outcome.status, resultJson = content, externalRef = outcome.externalRef, evidenceKind = outcome.evidence, updatedAtEpochMs = clock()))
        return CallResult.Done(ToolResult(call.id, content, isError = outcome.status == ActionStatus.FAILED), outcome.userNote ?: describe(call.name))
    }

    private suspend fun verifyCompletion(job: AgentJob, call: ToolCall): CallResult {
        val args = parseArgs(call) ?: return CallResult.Done(ToolResult(call.id, "Arguments were not valid JSON.", isError = true))
        val summary = args.optStr("summary") ?: ""
        val refs = args.strList("references")
        val artifacts = (args["artifacts"] as? JsonArray).orEmpty().mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            Artifact(o.optStr("title") ?: "Result", Redactor.redact(o.optStr("content") ?: ""), o.strList("links"))
        }
        val records = store.ledgerForJob(job.id)
        val ok = records.filter { it.status == ActionStatus.SUCCEEDED }
        val bogus = refs.filter { r -> ok.none { it.externalRef == r } && r !in job.sources }
        val attempts = job.conversation.count { it is ChatItem.Assistant && it.toolCalls.any { c -> c.name == ControlTools.COMPLETE_TASK } }
        if (bogus.isNotEmpty() && attempts <= 1) {
            return CallResult.Done(ToolResult(call.id, "These references were not produced by tools in this job: ${bogus.joinToString()}. Only list references that tools returned.", isError = true))
        }
        val has = { k: EvidenceKind -> ok.any { it.evidenceKind == k } }
        val evidence = ok.mapNotNull { r -> r.externalRef?.let { "${r.tool}: $it" } }
        val linked = artifacts.flatMap { it.links } + job.sources
        val researched = has(EvidenceKind.RESEARCH) || job.sources.isNotEmpty()
        val (verified, note, missing) = when (job.outcome) {
            OutcomeKind.SEND_MESSAGE -> when {
                has(EvidenceKind.MESSAGE_SENT_CONFIRMED) -> Triple(true, "Message sent (confirmed by the messaging service)", null)
                has(EvidenceKind.MESSAGE_SENT_USER_CONFIRMED) -> Triple(true, "Message sent (you confirmed)", null)
                has(EvidenceKind.MESSAGE_DRAFT) -> Triple(false, "Draft prepared – not sent", null)
                else -> Triple(false, null, "No message was sent or drafted by a tool.")
            }
            OutcomeKind.CALENDAR_EVENT -> if (has(EvidenceKind.CALENDAR_EVENT_VERIFIED)) Triple(true, "Calendar event created and verified", null)
                else Triple(false, null, "No calendar event was created and verified.")
            OutcomeKind.PURCHASE -> when {
                has(EvidenceKind.ORDER_CONFIRMED_BY_USER) -> Triple(true, "Ordered (${ok.last { it.evidenceKind == EvidenceKind.ORDER_CONFIRMED_BY_USER }.externalRef ?: "no reference"}) – delivery not yet confirmed", null)
                has(EvidenceKind.ORDER_PREPARED) -> Triple(false, "Order prepared – not placed", null)
                else -> Triple(false, null, "No order was prepared or confirmed.")
            }
            OutcomeKind.RESEARCH_PLAN -> if (artifacts.isNotEmpty() && linked.isNotEmpty() && researched) {
                val cal = has(EvidenceKind.CALENDAR_EVENT_VERIFIED)
                Triple(true, if (cal) "Plan ready, calendar updated" else "Plan ready (no calendar changes)", null)
            } else Triple(false, null, "A plan needs at least one artifact with source links, based on research done in this job.")
            OutcomeKind.GENERIC -> Triple(false, "Finished by the AI – please check and mark done", null)
        }
        if (missing != null && attempts <= 1) {
            return CallResult.Done(ToolResult(call.id, "Cannot complete yet: $missing Do the missing step, ask the user, or call complete_task again to report partial progress honestly.", isError = true))
        }
        return CallResult.Finish(JobResult(Redactor.redact(summary), verified, evidence, artifacts, note ?: "Partial – not verified"))
    }

    // ------------------------------------------------------------------ helpers

    private fun parseArgs(call: ToolCall): JsonObject? =
        runCatching { json.parseToJsonElement(call.argumentsJson.ifBlank { "{}" }) as? JsonObject }.getOrNull()

    private fun describe(tool: String) = tool.replace('_', ' ')

    private fun evidenceForUnknown(tool: String) = when (tool) {
        "send_sms" -> EvidenceKind.MESSAGE_SENT_USER_CONFIRMED
        "create_calendar_event" -> EvidenceKind.CALENDAR_EVENT_VERIFIED
        "checkout_order" -> EvidenceKind.ORDER_CONFIRMED_BY_USER
        else -> null
    }

    fun systemPrompt(job: AgentJob): String {
        val now = Instant.ofEpochMilli(clock()).atZone(zone())
        return """
You are Spillway's task agent. You carry out ONE task for the user using only the tools provided.
Current local time: $now.
Task outcome type: ${job.outcome}.

Rules:
- Do only the agreed scope of the task. Reservations and purchases are separate actions that always go through their own tools.
- When identity, recipient, merchant, amount or date is ambiguous, call ask_user instead of guessing.
- Verify facts (dates, opening hours, availability, travel time, regional restrictions) with research tools and keep the source URLs.
- Never claim an action happened unless a tool confirmed it. A draft is not a sent message; an order receipt is not delivery.
- You cannot change permissions. If a tool says an action is not permitted or the user declined, do not retry it.
- Do not include payment details, passwords or redemption codes in anything you write.
- Finish by calling complete_task with an honest summary, the references tools returned, and any deliverables (with links).
""".trim()
    }

    companion object {
        const val NUDGE = "[Spillway]"

        fun canonical(e: JsonElement): String = when (e) {
            is JsonObject -> e.entries.sortedBy { it.key }.joinToString(",", "{", "}") { (k, v) -> JsonPrimitive(k).toString() + ":" + canonical(v) }
            is JsonArray -> e.joinToString(",", "[", "]") { canonical(it) }
            else -> e.toString()
        }

        fun idempotencyKey(jobId: String, tool: String, args: JsonObject): String {
            val d = MessageDigest.getInstance("SHA-256").digest("$jobId|$tool|${canonical(args)}".toByteArray())
            return "spw-" + d.take(16).joinToString("") { "%02x".format(it) }
        }
    }
}

