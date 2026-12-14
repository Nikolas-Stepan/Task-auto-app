package app.spillway.ui

import app.spillway.design.tr
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.agent.BRAVE_KEY_REF
import app.spillway.core.agent.BriefBuilder
import app.spillway.core.agent.OutcomeKind
import app.spillway.core.agent.PrivacyDisclosure
import app.spillway.data.TaskItem
import kotlinx.coroutines.launch

private fun outcomeChoice(o: OutcomeKind) = when (o) {
    OutcomeKind.RESEARCH_PLAN -> "Research and suggest a plan"
    OutcomeKind.SEND_MESSAGE -> "Write (and, with your OK, send) a message"
    OutcomeKind.CALENDAR_EVENT -> "Put it in the calendar"
    OutcomeKind.PURCHASE -> "Prepare an order (you complete payment)"
    OutcomeKind.GENERIC -> "Work it out and report back"
}

/**
 * "Do with AI". Shows the provider and how it is billed every time, and the privacy notice the first time each
 * provider is used. There is no automatic choice of provider and no fallback to another one.
 */
@Composable
fun DelegateSheet(item: TaskItem, onDismiss: () -> Unit, onStarted: (String) -> Unit, nav: NavController) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var providerId by remember { mutableStateOf(settings.defaultProviderId?.takeIf { id -> settings.providers.any { it.id == id } } ?: settings.providers.singleOrNull()?.id) }
    var outcome by remember { mutableStateOf(BriefBuilder.outcomeFor(item.task)) }
    var extra by remember { mutableStateOf("") }
    var showDisclosure by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val provider = settings.providers.firstOrNull { it.id == providerId }
    val hasKey = provider?.let { graph.secrets.has(it.credentialRef) } == true

    fun start() {
        val p = provider ?: return
        starting = true
        scope.launch {
            runCatching { graph.agentJobs.delegate(item, p.id, outcome, extra.ifBlank { null }) }
                .onSuccess { onStarted(it.id) }
                .onFailure { starting = false; error = "Couldn't start: ${it.message}" }
        }
    }

    val needed = when (outcome) {
        OutcomeKind.CALENDAR_EVENT -> arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        else -> emptyArray()
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { start() }
    fun go() {
        val missing = needed.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        // Denying is fine: the tool then reports "no access" to the AI, which asks you or works around it.
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray()) else start()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("Do with AI"), style = MaterialTheme.typography.titleLarge)
            Text(app.spillway.design.raw(item.task.title), style = MaterialTheme.typography.bodyLarge)

            if (settings.providers.isEmpty()) {
                Note("No AI provider is set up. Add one with your own API key – Spillway never picks or pays for one on its own.")
                Button(onClick = { onDismiss(); nav.navigate("providers") }, Modifier.padding(bottom = 16.dp)) { Text(tr("Set up a provider")) }
            } else if (showDisclosure && provider != null) {
                val search = if (graph.secrets.has(BRAVE_KEY_REF)) "Brave Search API" else null
                PrivacyDisclosure.build(provider, settings.policy, search).forEach { s ->
                    Text(tr(s.heading), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    s.lines.forEach { Text(tr("• $it"), style = MaterialTheme.typography.bodyMedium) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        graph.settings.update { it.copy(disclosureAccepted = it.disclosureAccepted + provider.id) }
                        showDisclosure = false
                        go()
                    }, enabled = !starting) { Text(tr("I understand – start")) }
                    TextButton(onClick = { showDisclosure = false }) { Text(tr("Back")) }
                }
            } else {
            Text(tr("Provider"), style = MaterialTheme.typography.titleSmall)
            settings.providers.forEach { p ->
                Row(
                    Modifier.fillMaxWidth().selectable(p.id == providerId, role = Role.RadioButton) { providerId = p.id },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(p.id == providerId, onClick = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(tr("${p.displayName} · ${p.model}"))
                        Note(p.billingLabel)
                    }
                }
            }
            if (provider != null && !hasKey) Note("No API key saved for ${provider.displayName}. Add it in Settings → AI providers.", attention = true)

            Text(tr("What should it do?"), style = MaterialTheme.typography.titleSmall)
            OutcomeKind.entries.forEach { o ->
                Row(Modifier.fillMaxWidth().selectable(o == outcome, role = Role.RadioButton) { outcome = o }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(o == outcome, onClick = null); Text(tr(outcomeChoice(o)), Modifier.padding(start = 8.dp))
                }
            }
            OutlinedTextField(extra, { extra = it }, Modifier.fillMaxWidth(), label = { Text(tr("Anything else it should know? (optional)")) })
            Text(tr("Task details to share"), style = MaterialTheme.typography.titleSmall)
            Text(app.spillway.design.raw(BriefBuilder.build(item.task, extra)), style = MaterialTheme.typography.bodyMedium)
            Note("The selected provider receives these details. Reminders pause while the job runs. Review messages and choose the recipient in your messaging app.")
            if (provider != null && provider.id in settings.disclosureAccepted) {
                TextButton(onClick = { showDisclosure = true }) { Text(tr("What leaves this phone")) }
            }
            error?.let { Note(it, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 16.dp)) {
                Button(
                    onClick = { if (provider!!.id in settings.disclosureAccepted) go() else showDisclosure = true },
                    enabled = provider != null && hasKey && !starting,
                ) { Text(tr(if (starting) "Starting…" else "Start")) }
                OutlinedButton(onClick = onDismiss) { Text(tr("Cancel")) }
            }
            }
        }
    }
}
