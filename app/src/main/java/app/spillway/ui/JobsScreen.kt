package app.spillway.ui

import app.spillway.design.raw
import app.spillway.design.tr
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.agent.BRAVE_KEY_REF
import app.spillway.core.agent.ActionRecord
import app.spillway.core.agent.ActionStatus
import app.spillway.core.agent.AgentJob
import app.spillway.core.agent.JobState
import app.spillway.core.agent.OutcomeKind
import app.spillway.core.agent.PendingInput
import app.spillway.core.agent.PrivacyDisclosure
import app.spillway.core.agent.StepKind
import app.spillway.core.agent.isTerminal
import app.spillway.design.Relay
import app.spillway.design.components.AuthorisationSlip
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.ConfirmationReceipt
import app.spillway.design.components.DestinationHeader
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.EmptyState
import app.spillway.design.components.FieldRow
import app.spillway.design.components.MonoText
import app.spillway.design.components.Notice
import app.spillway.design.components.RelayButton
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.SlipActions
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.StatusTag
import app.spillway.design.components.Tone
import app.spillway.design.components.TrackEvent
import app.spillway.design.components.TrackRow
import app.spillway.design.components.TrackState
import app.spillway.design.components.refNumber
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun stateLabel(s: JobState) = when (s) {
    JobState.QUEUED -> "Queued"
    JobState.WORKING -> "In transit"
    JobState.NEEDS_INPUT -> "Needs you"
    JobState.COMPLETED -> "Returned"
    JobState.FAILED -> "Couldn't finish"
    JobState.CANCELLED -> "Stopped"
}

fun stateTone(j: AgentJob) = when (j.state) {
    JobState.NEEDS_INPUT -> Tone.SIGNAL
    JobState.QUEUED, JobState.WORKING -> Tone.DELEGATION
    JobState.FAILED -> Tone.EXCEPTION
    JobState.CANCELLED -> Tone.NEUTRAL
    // Returned work is only green when it was verified.
    JobState.COMPLETED -> if (j.result?.verified == true) Tone.COMPLETION else Tone.NEUTRAL
}

fun outcomeLabel(o: OutcomeKind) = when (o) {
    OutcomeKind.RESEARCH_PLAN -> "Research and plan"
    OutcomeKind.SEND_MESSAGE -> "Send a message"
    OutcomeKind.CALENDAR_EVENT -> "Calendar event"
    OutcomeKind.PURCHASE -> "Purchase"
    OutcomeKind.GENERIC -> "General task"
}

fun AgentJob.ref() = refNumber('J', id)
fun AgentJob.receiptRef() = refNumber('R', id)

private val hm = DateTimeFormatter.ofPattern("HH:mm")
private val dm = DateTimeFormatter.ofPattern("d MMM", app.spillway.data.Format.locale)
fun trackTime(ms: Long, zone: ZoneId): String {
    val t = Instant.ofEpochMilli(ms).atZone(zone)
    return if (t.toLocalDate() == LocalDate.now(zone)) t.format(hm) else t.format(dm)
}

/**
 * The job's tracking timeline: forwarded → recorded steps → where it stands now. The last node is
 * VERIFIED only when the result carries evidence the app checked; a finished but unverified job ends on
 * an UNVERIFIED node. Nothing is drawn as done before the step was recorded.
 */
fun trackEvents(j: AgentJob, providerName: String?, zone: ZoneId): List<TrackEvent> = buildList {
    add(TrackEvent(trackTime(j.createdAtEpochMs, zone), "Forwarded to ${providerName ?: "the AI"}", TrackState.YOU, "Outcome: " + outcomeLabel(j.outcome)))
    j.steps.forEach { s ->
        val state = when (s.kind) {
            StepKind.INFO, StepKind.TOOL, StepKind.RESULT -> TrackState.DONE
            StepKind.BLOCKER -> TrackState.BLOCKED
            StepKind.ERROR -> TrackState.FAILED
            StepKind.USER -> TrackState.YOU
        }
        add(TrackEvent(trackTime(s.atEpochMs, zone), s.text, state))
    }
    val at = trackTime(j.updatedAtEpochMs, zone)
    when (j.state) {
        JobState.QUEUED -> add(TrackEvent("—", "Queued – starts when the phone has network", TrackState.CURRENT))
        JobState.WORKING -> add(TrackEvent("now", "Working", TrackState.CURRENT))
        JobState.NEEDS_INPUT -> add(TrackEvent(at, when (j.pending) {
            is PendingInput.Approval -> "Waiting for your authorisation"
            is PendingInput.ConfirmOutcome -> "Waiting for you to confirm what happened"
            is PendingInput.Question -> "Waiting for your answer"
            null -> "Waiting for you"
        }, TrackState.AWAITING_YOU))
        JobState.COMPLETED -> {
            val r = j.result
            if (r?.verified == true) add(TrackEvent(at, "Outcome verified", TrackState.VERIFIED, r.statusNote, r.evidence))
            else add(TrackEvent(at, "Finished – not verified", TrackState.UNVERIFIED, r?.statusNote ?: "Check the result before relying on it."))
        }
        JobState.FAILED -> add(TrackEvent(at, "Couldn't finish", TrackState.FAILED, j.failure))
        JobState.CANCELLED -> add(TrackEvent(at, "Stopped by you", TrackState.NOTE))
    }
}

/** Dispatch: forwarded work – what needs you, what is in transit, what is blocked, what came back. */
@Composable
fun DispatchScreen(nav: NavController) {
    val graph = LocalGraph.current
    val jobs by remember { graph.agentJobs.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val zone = ZoneId.systemDefault()
    val weekAgo = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
    val needs = jobs.filter { it.state == JobState.NEEDS_INPUT }
    val transit = jobs.filter { it.state == JobState.WORKING || it.state == JobState.QUEUED }
    val blocked = jobs.filter { it.state == JobState.FAILED && it.updatedAtEpochMs > weekAgo }
    val returned = jobs.filter { it.state == JobState.COMPLETED && it.updatedAtEpochMs > weekAgo }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Grid.gutter, end = Grid.gutter, bottom = Grid.x16), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
        item(key = "header") { DestinationHeader("Dispatch", "${transit.size} IN TRANSIT · ${needs.size} NEED YOU · ${blocked.size} BLOCKED") }
        if (needs.isEmpty() && transit.isEmpty() && blocked.isEmpty() && returned.isEmpty()) item(key = "empty") {
            EmptyState(
                "Nothing forwarded",
                "Use the forward key on any slip to hand it to an AI. Its progress is tracked here, step by step, and nothing is marked done without evidence.",
                icon = RelayIcons.Dispatch,
            )
        }
        for ((title, list) in listOf("Needs you" to needs, "In transit" to transit, "Blocked" to blocked, "Returned this week" to returned)) {
            if (list.isEmpty()) continue
            item(key = "h-$title") { SectionHeader(title, Modifier.animateItem(), count = list.size) }
            items(list, key = { it.id }) { j ->
                val provider = settings.providers.firstOrNull { it.id == j.providerId }?.displayName
                DispatchSlip(
                    kind = "Forwarded dispatch", ref = j.ref(), tone = stateTone(j), modifier = Modifier.animateItem(),
                    status = { StatusTag(if (j.state == JobState.COMPLETED && j.result?.verified != true) "Not verified" else stateLabel(j.state), stateTone(j)) },
                    onClick = { nav.navigate(Dest.job(j.id)) }, onClickLabel = "Open tracking",
                ) {
                    SlipTitle(j.taskTitle)
                    FieldRow("Outcome", outcomeLabel(j.outcome))
                    FieldRow("Carrier", provider ?: "Provider removed")
                    TrackRow(trackEvents(j, provider, zone).last(), first = true, last = true)
                }
            }
        }
        item(key = "archive-note") { MonoText("Older results and stopped dispatches are in Archive.", Modifier.padding(top = Grid.x2)) }
    }
}

@Composable
fun JobDetailScreen(nav: NavController, jobId: String) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val job by remember(jobId) { graph.agentJobs.observe(jobId) }.collectAsStateWithLifecycle(null)
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val ledger by produceState<List<ActionRecord>>(emptyList(), job?.version) { value = graph.agentJobs.ledger(jobId) }
    var busy by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    fun act(block: suspend () -> Unit) { busy = true; scope.launch { runCatching { block() }; busy = false } }
    val zone = ZoneId.systemDefault()
    val haptics = Relay.haptics

    Column(Modifier.fillMaxSize()) {
        BackBar(job?.taskTitle ?: "Dispatch", nav, ref = job?.ref()) {
            RelayButton("Data", { showPrivacy = true }, kind = ButtonKind.QUIET)
        }
        val j = job
        if (j == null) { Note("Loading…", Modifier.padding(Grid.x6)); return@Column }
        val provider = settings.providers.firstOrNull { it.id == j.providerId }
        val events = trackEvents(j, provider?.displayName, zone)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(Grid.gutter), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
            item(key = "status") {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
                    Row { StatusTag(if (j.state == JobState.COMPLETED && j.result?.verified != true) "Returned · not verified" else stateLabel(j.state), stateTone(j)) }
                    MonoText(provider?.let { "${it.displayName} · ${it.model} · ${it.billingLabel}" } ?: "Provider removed")
                    if (j.inputTokens + j.outputTokens > 0) MonoText("Usage so far: ${j.inputTokens} in + ${j.outputTokens} out tokens (billed by the provider)")
                    RelayButton("Open the slip", { nav.navigate(Dest.occurrence(j.occurrenceId)) }, kind = ButtonKind.QUIET, icon = RelayIcons.Desk)
                }
            }

            j.pending?.let { p ->
                item(key = "pending") {
                    PendingSlip(
                        j, p, ledger, busy, context,
                        onAnswer = { a -> act { graph.agentJobs.answer(jobId, a) } },
                        onDecide = { ok -> if (ok) haptics.confirm() else haptics.reject(); act { graph.agentJobs.decide(jobId, ok) } },
                        onConfirm = { happened, ref -> act { graph.agentJobs.confirmOutcome(jobId, happened, ref) } },
                    )
                }
            }

            j.result?.let { r ->
                item(key = "receipt") {
                    ConfirmationReceipt(
                        title = r.statusNote ?: j.taskTitle, summary = r.summary, verified = r.verified, evidence = r.evidence,
                        issued = trackTime(j.updatedAtEpochMs, zone), ref = j.receiptRef(),
                    )
                }
                items(r.artifacts, key = { "a-" + it.title }) { a ->
                    DispatchSlip(kind = "Enclosure") {
                        SlipTitle(a.title)
                        SelectionContainer { Text(raw(a.content), style = Relay.type.bodySmall, color = Relay.colors.ink) }
                        a.links.forEach { l -> RelayButton(l, { openUrl(context, l) }, kind = ButtonKind.QUIET) }
                    }
                }
            }
            j.failure?.let { f -> item(key = "failure") { Notice(f, tone = Tone.EXCEPTION, title = "Couldn't finish") } }

            item(key = "h-track") { SectionHeader("Tracking", count = events.size) }
            items(events.size, key = { "e-$it" }) { i -> TrackRow(events[i], first = i == 0, last = i == events.lastIndex) }

            if (ledger.isNotEmpty()) {
                item(key = "h-ledger") { SectionHeader("Actions on record") }
                items(ledger, key = { "l-" + it.key }) { r -> LedgerRow(r) }
            }
            if (j.sources.isNotEmpty()) {
                item(key = "h-sources") { SectionHeader("Sources", count = j.sources.size) }
                items(j.sources, key = { "s-$it" }) { s -> RelayButton(s, { openUrl(context, s) }, kind = ButtonKind.QUIET) }
            }
            if (!j.state.isTerminal) item(key = "stop") {
                RelayButton("Stop this dispatch", { confirmCancel = true }, Modifier.padding(top = Grid.x4), ButtonKind.DESTRUCTIVE, enabled = !busy)
            }
        }
    }

    if (showPrivacy) {
        val p = settings.providers.firstOrNull { it.id == job?.providerId }
        AlertDialog(onDismissRequest = { showPrivacy = false }, confirmButton = { TextButton(onClick = { showPrivacy = false }) { Text(tr("Close")) } },
            title = { Text(tr("What leaves this phone")) },
            text = {
                LazyColumn { if (p == null) item { Text(tr("Provider removed.")) } else PrivacyDisclosure.build(p, settings.policy, if (graph.secrets.has(BRAVE_KEY_REF)) "Brave Search API" else null).forEach { s ->
                    item { Text(tr(s.heading), style = Relay.type.title, modifier = Modifier.padding(top = Grid.x2)) }
                    items(s.lines) { Text(tr("• $it"), style = Relay.type.bodySmall) }
                } }
            })
    }
    if (confirmCancel) AlertDialog(onDismissRequest = { confirmCancel = false },
        title = { Text(tr("Stop this dispatch?")) },
        text = { Text(tr("Anything already done (a sent message, a placed order) stays done. Reminders for the slip resume.")) },
        confirmButton = { TextButton(onClick = { confirmCancel = false; act { graph.agentJobs.cancel(jobId) } }) { Text(tr("Stop")) } },
        dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text(tr("Keep going")) } })
}

/** One side effect from the write-ahead ledger, with the evidence the app holds for it. */
@Composable
private fun LedgerRow(r: ActionRecord) {
    val tone = when (r.status) { ActionStatus.SUCCEEDED -> Tone.NEUTRAL; ActionStatus.FAILED -> Tone.EXCEPTION; ActionStatus.UNKNOWN -> Tone.SIGNAL; ActionStatus.PENDING -> Tone.DEFERRED }
    DispatchSlip(kind = r.tool.replace('_', ' '), status = { StatusTag(r.status.name.prettyEnum(), tone) }) {
        r.externalRef?.let { FieldRow("Reference", it, verbatim = true) }
        r.evidenceKind?.let { FieldRow("Evidence", it.name.prettyEnum()) }
        if (r.status == ActionStatus.UNKNOWN) Note("The result of this action is unknown – it will not be repeated automatically.", attention = true)
    }
}

/** What the job is waiting for: an answer, an authorisation, or confirmation of a hand-off. */
@Composable
private fun PendingSlip(
    j: AgentJob, p: PendingInput, ledger: List<ActionRecord>, busy: Boolean, context: Context,
    onAnswer: (String) -> Unit, onDecide: (Boolean) -> Unit, onConfirm: (Boolean, String?) -> Unit,
) {
    var text by remember(p.toolCallId) { mutableStateOf("") }
    when (p) {
        is PendingInput.Approval -> AuthorisationSlip(
            // Exact details from the tool call – the model cannot change them after you approve.
            title = p.card.title, fields = p.card.fields.map { it.label to it.value }, reason = p.reason,
            onApprove = { onDecide(true) }, onDecline = { onDecide(false) },
            ref = refNumber('A', p.toolCallId), warning = p.card.warning, busy = busy,
        )
        is PendingInput.Question -> DispatchSlip(
            kind = "Question from the carrier", ref = j.ref(), tone = Tone.SIGNAL, status = { StatusTag("Needs you", Tone.SIGNAL) },
            stub = { SlipActions { RelayButton("Send answer", { onAnswer(text.trim()) }, Modifier.weight(1f), enabled = text.isNotBlank() && !busy) } },
        ) {
            SlipTitle(p.question)
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(tr("Your answer")) })
        }
        is PendingInput.ConfirmOutcome -> DispatchSlip(
            kind = "Confirm what happened", ref = j.ref(), tone = Tone.SIGNAL, status = { StatusTag("Needs you", Tone.SIGNAL) },
            stub = {
                SlipActions {
                    RelayButton("Yes, it happened", { onConfirm(true, text.trim().ifBlank { null }) }, Modifier.weight(1f), enabled = !busy)
                    RelayButton("No", { onConfirm(false, null) }, kind = ButtonKind.SECONDARY, enabled = !busy)
                }
            },
        ) {
            SlipTitle(p.question)
            ledger.firstOrNull { it.key == p.actionKey }?.let { rec -> handOffIntent(rec)?.let { (label, intent) ->
                RelayButton(label, { startSafely(context, intent) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Forward)
            } }
            OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(tr("Reference (order number, optional)")) }, singleLine = true)
            Note("Don't enter card numbers or gift-card codes here – only the order or confirmation number.")
        }
    }
}

private val lenient = Json { ignoreUnknownKeys = true }

/** Builds the "open" button for hand-offs from the exact arguments recorded in the ledger. */
private fun handOffIntent(rec: ActionRecord): Pair<String, Intent>? {
    val args = runCatching { lenient.parseToJsonElement(rec.argumentsJson).jsonObject }.getOrNull() ?: return null
    fun s(k: String) = (args[k] as? JsonPrimitive)?.content.orEmpty()
    return when (rec.tool) {
        "checkout_order" -> s("merchant_url").takeIf { it.startsWith("https://") }?.let { "Open ${s("merchant")} checkout" to Intent(Intent.ACTION_VIEW, Uri.parse(it)) }
        "hand_off_message" -> messageIntent(args)?.let { "Open message to ${s("recipient_name")}" to it }
        else -> null
    }
}

private fun messageIntent(args: JsonObject): Intent? {
    fun s(k: String) = (args[k] as? JsonPrimitive)?.content.orEmpty()
    val body = s("body"); val address = s("address")
    return when (s("channel").lowercase()) {
        "sms" -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(address))).putExtra("sms_body", body)
        "email" -> Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(address))).putExtra(Intent.EXTRA_TEXT, body)
        "whatsapp" -> Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + address.filter(Char::isDigit) + "?text=" + Uri.encode(body)))
        else -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body)
    }
}

private fun startSafely(context: Context, intent: Intent) {
    try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { }
}

fun openUrl(context: Context, url: String) {
    if (url.startsWith("https://") || url.startsWith("http://")) startSafely(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}
