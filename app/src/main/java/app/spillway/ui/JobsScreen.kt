package app.spillway.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.agent.BRAVE_KEY_REF
import app.spillway.core.agent.ActionRecord
import app.spillway.core.agent.AgentJob
import app.spillway.core.agent.JobState
import app.spillway.core.agent.PendingInput
import app.spillway.core.agent.PrivacyDisclosure
import app.spillway.core.agent.StepKind
import app.spillway.core.agent.isTerminal
import app.spillway.data.Format
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.ZoneId

fun stateLabel(s: JobState) = when (s) {
    JobState.QUEUED -> "Queued"
    JobState.WORKING -> "Working"
    JobState.NEEDS_INPUT -> "Needs you"
    JobState.COMPLETED -> "Completed"
    JobState.FAILED -> "Couldn't finish"
    JobState.CANCELLED -> "Cancelled"
}

@Composable
fun JobsScreen(nav: NavController) {
    val graph = LocalGraph.current
    val jobs by remember { graph.agentJobs.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val now = Instant.now(); val zone = ZoneId.systemDefault()
    Scaffold(topBar = { BackBar("AI jobs", nav) }) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (jobs.isEmpty()) item { Note("No AI jobs yet. Use “Do with AI” on any task.") }
            val order = listOf(JobState.NEEDS_INPUT, JobState.WORKING, JobState.QUEUED, JobState.FAILED, JobState.COMPLETED, JobState.CANCELLED)
            items(jobs.sortedWith(compareBy<AgentJob> { order.indexOf(it.state) }.thenByDescending { it.updatedAtEpochMs }), key = { it.id }) { j ->
                Surface(Modifier.fillMaxWidth().clickable { nav.navigate("job/${j.id}") }, shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
                    Column(Modifier.padding(16.dp)) {
                        Text(j.taskTitle, style = MaterialTheme.typography.titleMedium)
                        Note(stateLabel(j.state) + " · " + Format.whenShort(Instant.ofEpochMilli(j.updatedAtEpochMs), now, zone))
                        j.result?.statusNote?.let { Note(it) }
                        if (j.state == JobState.NEEDS_INPUT) Note("Waiting for your answer or approval.", color = MaterialTheme.colorScheme.tertiary)
                    }
                }
            }
        }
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

    Scaffold(topBar = {
        BackBar("AI job", nav) { TextButton(onClick = { showPrivacy = true }) { Text("Data") } }
    }) { pad ->
        val j = job ?: run { Note("Loading…", Modifier.padding(pad).padding(24.dp)); return@Scaffold }
        val provider = settings.providers.firstOrNull { it.id == j.providerId }
        val now = Instant.now(); val zone = ZoneId.systemDefault()
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(j.taskTitle, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.clickable { nav.navigate("occ/${j.occurrenceId}") })
                    Text(stateLabel(j.state), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Note(provider?.let { "${it.displayName} · ${it.model} · ${it.billingLabel}" } ?: "Provider removed")
                    if (j.inputTokens + j.outputTokens > 0) Note("Usage so far: ${j.inputTokens} input + ${j.outputTokens} output tokens (billed by the provider).")
                    if (!j.state.isTerminal) OutlinedButton(onClick = { confirmCancel = true }, enabled = !busy) { Text("Stop this job") }
                }
            }

            // What the job is waiting for.
            j.pending?.let { p -> item { PendingCard(p, ledger, busy, context, onAnswer = { a -> act { graph.agentJobs.answer(jobId, a) } },
                onDecide = { ok -> act { graph.agentJobs.decide(jobId, ok) } },
                onConfirm = { happened, ref -> act { graph.agentJobs.confirmOutcome(jobId, happened, ref) } }) } }

            j.result?.let { r ->
                item { SectionTitle("Result") }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        r.statusNote?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
                        SelectionContainer { Text(r.summary) }
                        Note(if (r.verified) "Outcome verified." else "Not verified – check before relying on it.",
                            color = if (r.verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary)
                        if (r.evidence.isNotEmpty()) { Text("Evidence", style = MaterialTheme.typography.labelLarge); r.evidence.forEach { Note("• $it") } }
                    }
                }
                items(r.artifacts) { a ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(a.title, style = MaterialTheme.typography.titleSmall)
                            SelectionContainer { Text(a.content, style = MaterialTheme.typography.bodyMedium) }
                            a.links.forEach { l -> TextButton(onClick = { openUrl(context, l) }) { Text(l, maxLines = 1) } }
                        }
                    }
                }
            }
            j.failure?.let { f -> item { Note(f, color = MaterialTheme.colorScheme.error) } }

            if (j.sources.isNotEmpty()) {
                item { SectionTitle("Sources") }
                items(j.sources) { s -> TextButton(onClick = { openUrl(context, s) }) { Text(s, maxLines = 1) } }
            }

            if (ledger.isNotEmpty()) {
                item { SectionTitle("Actions") }
                items(ledger, key = { it.key }) { r ->
                    Note("${r.tool}: ${r.status.name.prettyEnum()}" + (r.externalRef?.let { " · ref $it" } ?: "") + (r.evidenceKind?.let { " · ${it.name.prettyEnum()}" } ?: ""))
                }
            }

            item { SectionTitle("Steps") }
            items(j.steps.asReversed()) { s ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(Format.whenShort(Instant.ofEpochMilli(s.atEpochMs), now, zone), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(end = 8.dp, top = 2.dp))
                    Text(s.text, style = MaterialTheme.typography.bodyMedium, color = when (s.kind) {
                        StepKind.ERROR -> MaterialTheme.colorScheme.error
                        StepKind.BLOCKER -> MaterialTheme.colorScheme.tertiary
                        StepKind.USER -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurface
                    })
                }
            }
        }
    }

    if (showPrivacy) {
        val p = settings.providers.firstOrNull { it.id == job?.providerId }
        AlertDialog(onDismissRequest = { showPrivacy = false }, confirmButton = { TextButton(onClick = { showPrivacy = false }) { Text("Close") } },
            title = { Text("What leaves this phone") },
            text = {
                LazyColumn { if (p == null) item { Text("Provider removed.") } else PrivacyDisclosure.build(p, settings.policy, if (graph.secrets.has(BRAVE_KEY_REF)) "Brave Search API" else null).forEach { s ->
                    item { Text(s.heading, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                    items(s.lines) { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                } }
            })
    }
    if (confirmCancel) AlertDialog(onDismissRequest = { confirmCancel = false },
        title = { Text("Stop this job?") },
        text = { Text("Anything already done (a sent message, a placed order) stays done. Reminders for the task resume.") },
        confirmButton = { TextButton(onClick = { confirmCancel = false; act { graph.agentJobs.cancel(jobId) } }) { Text("Stop") } },
        dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Keep going") } })
}

@Composable
private fun PendingCard(
    p: PendingInput, ledger: List<ActionRecord>, busy: Boolean, context: Context,
    onAnswer: (String) -> Unit, onDecide: (Boolean) -> Unit, onConfirm: (Boolean, String?) -> Unit,
) {
    var text by remember(p.toolCallId) { mutableStateOf("") }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (p) {
                is PendingInput.Question -> {
                    Text("The AI asks", style = MaterialTheme.typography.labelLarge)
                    Text(p.question, style = MaterialTheme.typography.bodyLarge)
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Your answer") })
                    Button(onClick = { onAnswer(text.trim()) }, enabled = text.isNotBlank() && !busy) { Text("Send answer") }
                }
                is PendingInput.Approval -> {
                    // Exact details from the tool call – the model cannot change them after you approve.
                    Text(p.card.title, style = MaterialTheme.typography.titleMedium)
                    p.card.fields.forEach { f ->
                        Column { Text(f.label, style = MaterialTheme.typography.labelMedium); SelectionContainer { Text(f.value, style = MaterialTheme.typography.bodyLarge) } }
                    }
                    p.card.warning?.let { Note(it, color = MaterialTheme.colorScheme.tertiary) }
                    Note("Why you're asked: ${p.reason}")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { onDecide(true) }, enabled = !busy) { Text("Approve exactly this") }
                        OutlinedButton(onClick = { onDecide(false) }, enabled = !busy) { Text("Decline") }
                    }
                }
                is PendingInput.ConfirmOutcome -> {
                    Text("Did it happen?", style = MaterialTheme.typography.labelLarge)
                    Text(p.question, style = MaterialTheme.typography.bodyLarge)
                    ledger.firstOrNull { it.key == p.actionKey }?.let { rec -> handOffIntent(rec)?.let { (label, intent) ->
                        OutlinedButton(onClick = { startSafely(context, intent) }) { Text(label) }
                    } }
                    OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Reference (order number, optional)") }, singleLine = true)
                    Note("Don't enter card numbers or gift-card codes here – only the order or confirmation number.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { onConfirm(true, text.trim().ifBlank { null }) }, enabled = !busy) { Text("Yes, it happened") }
                        OutlinedButton(onClick = { onConfirm(false, null) }, enabled = !busy) { Text("No") }
                    }
                }
            }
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
