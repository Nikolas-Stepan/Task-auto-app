package app.spillway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.extract.ExtractorKind
import java.time.Instant
import java.time.ZoneId

/** Editable task cards. Nothing is stored until "Save". The original transcript is kept with the tasks. */
@Composable
fun ReviewScreen(nav: NavController, vm: CaptureViewModel) {
    val graph = LocalGraph.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    var showTranscript by rememberSaveable { mutableStateOf(false) }
    val outcome = ui.outcome

    Scaffold(
        topBar = { BackBar("Review tasks", nav) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { vm.addBlankDraft() }) { Icon(Icons.Outlined.Add, null); Text(" Add task") }
                    val count = ui.drafts.count { it.title.isNotBlank() }
                    Button(
                        onClick = { vm.save { nav.popBackStack("home", inclusive = false) } },
                        enabled = count > 0 && ui.phase != CapturePhase.SAVED,
                        modifier = Modifier.weight(1f),
                    ) { Text(if (count == 1) "Save 1 task" else "Save $count tasks") }
                }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    outcome?.extraction?.extractor?.let { ex ->
                        Note(
                            if (ex.kind == ExtractorKind.LOCAL_LLM) "Split on this phone by ${ex.label}."
                            else "Split by the basic rule-based parser (${ex.label}). Check the cards carefully.",
                        )
                    }
                    outcome?.decisionEngine?.let { Note("Reminder suggestions: ${it.displayName}.") }
                    outcome?.notices?.forEach { Note(it, color = MaterialTheme.colorScheme.tertiary) }
                    outcome?.extraction?.warnings?.forEach { Note(it, color = MaterialTheme.colorScheme.tertiary) }
                    Note("“you said” = taken from your words. “suggested” = a guess you can change. Nothing was invented for blanks.")
                    TextButton(onClick = { showTranscript = !showTranscript }) { Text(if (showTranscript) "Hide transcript" else "Show transcript") }
                    if (showTranscript) Text(ui.transcript, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (ui.drafts.isEmpty()) item { Note("No tasks found in that. Add one manually, or go back and edit the transcript.") }
            items(ui.drafts, key = { it.localId }) { d ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (d.sourceText.isNotBlank()) Note("From: “${d.sourceText}”", Modifier.weight(1f)) else Note("Added by you", Modifier.weight(1f))
                            IconButton(onClick = { vm.removeDraft(d.localId) }) { Icon(Icons.Outlined.Delete, "Remove this task") }
                        }
                        TaskFieldsEditor(d.fields(), onChange = { vm.updateDraft(d.withFields(it)) }) {
                            graph.tasks.engine().defaultPolicy(d.deadline?.value, Instant.now(), ZoneId.systemDefault())
                        }
                        if (d.constraints.isNotEmpty()) Note("Constraints: " + d.constraints.joinToString("; "), Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }
}
