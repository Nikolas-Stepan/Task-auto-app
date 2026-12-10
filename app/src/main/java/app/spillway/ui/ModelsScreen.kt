package app.spillway.ui

import app.spillway.design.tr
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.decision.LinearDecisionClassifier
import app.spillway.core.models.ChecksumSource
import app.spillway.core.models.ModelRole
import app.spillway.core.models.ModelSpec
import app.spillway.models.ModelState

private fun roleTitle(r: ModelRole) = when (r) {
    ModelRole.SPEECH_TO_TEXT -> "Speech to text"
    ModelRole.TASK_LLM -> "Task splitting"
    ModelRole.DECISION -> "Decisions"
}

/** Every model, with an honest state. Nothing is downloaded without a tap. */
@Composable
fun ModelsScreen(nav: NavController) {
    val graph = LocalGraph.current
    val context = LocalContext.current
    val states by remember { graph.models.states() }.collectAsStateWithLifecycle(emptyMap())
    var specs by remember { mutableStateOf(graph.models.specs()) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<ModelSpec?>(null) }
    var confirmUnverified by remember { mutableStateOf<ModelSpec?>(null) }
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)

    Scaffold(topBar = { BackBar("Models", nav) { TextButton(onClick = { adding = true }) { Text(tr("Add")) } } }) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Note("Free space: ${size(graph.models.freeBytes())} · RAM: ${graph.models.totalRamMb()} MB. Models load one at a time, only while they're needed, and are released straight after.")
            }
            ModelRole.entries.forEach { role ->
                item { SectionTitle(roleTitle(role)) }
                if (role == ModelRole.DECISION) item {
                    val c = remember { LinearDecisionClassifier.bundled() }
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(tr(c.info.displayName), style = MaterialTheme.typography.titleMedium)
                            Text(tr("Built in · ready"), color = MaterialTheme.colorScheme.primary)
                            Note(c.disclosure)
                            Note("Laya was the requested decision model. It is not shipped: see docs/MODELS.md for the exact blocker. This classifier is a small linear model, not an LLM.")
                        }
                    }
                }
                items(specs.filter { it.role == role }, key = { it.id }) { spec ->
                    ModelCard(spec, states[spec.id], ::size,
                        onDownload = { if (spec.checksum == null && spec.checksumSource == ChecksumSource.USER) confirmUnverified = spec else graph.models.download(spec) },
                        onCancel = { graph.models.cancel(spec) },
                        onDelete = { confirmDelete = spec },
                        onActivate = { graph.models.activate(spec) })
                }
            }
        }
    }

    if (adding) AddModelDialog(onDismiss = { adding = false }) { role, url, sha ->
        runCatching { graph.models.addCustom(role, url, sha) }.onSuccess { specs = graph.models.specs(); adding = false }
    }
    confirmDelete?.let { spec ->
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text(tr("Delete ${spec.displayName}?")) },
            text = { Text(tr("Frees about ${size(spec.approxBytes)}. You can download it again later.")) },
            confirmButton = { TextButton(onClick = { graph.models.delete(spec); confirmDelete = null }) { Text(tr("Delete")) } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(tr("Keep")) } })
    }
    confirmUnverified?.let { spec ->
        AlertDialog(onDismissRequest = { confirmUnverified = null }, title = { Text(tr("No checksum")) },
            text = { Text(tr("You didn't give a SHA-256 for this file, so Spillway can't verify it. It will be marked “unverified”. Download anyway?")) },
            confirmButton = { TextButton(onClick = { graph.models.download(spec, allowUnverified = true); confirmUnverified = null }) { Text(tr("Download")) } },
            dismissButton = { TextButton(onClick = { confirmUnverified = null }) { Text(tr("Cancel")) } })
    }
}

@Composable
private fun ModelCard(
    spec: ModelSpec, state: ModelState?, size: (Long) -> String,
    onDownload: () -> Unit, onCancel: () -> Unit, onDelete: () -> Unit, onActivate: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr(spec.displayName + if (spec.recommended) " · recommended" else ""), style = MaterialTheme.typography.titleMedium)
            Note(spec.description)
            Note("${spec.runtime} · about ${size(spec.approxBytes)} on disk · ~${spec.estimatedRamMb} MB RAM while loaded (estimate)")
            Note("Licence: ${spec.license.name}" + (spec.license.notes?.let { " – $it" } ?: ""))
            Note(when (spec.checksumSource) {
                ChecksumSource.PINNED -> "Checked against a pinned ${spec.checksum?.algorithm?.name ?: "hash"} after download."
                ChecksumSource.HUGGING_FACE_LFS -> "Checked against the SHA-256 Hugging Face publishes for the file."
                ChecksumSource.USER -> if (spec.checksum != null) "Checked against the SHA-256 you entered." else "No checksum – will be marked unverified."
            })
            spec.notes?.let { Note(it) }
            when (state) {
                null -> Note("Checking…")
                is ModelState.Unsupported -> Note("Not supported on this phone: ${state.reason}", attention = true)
                is ModelState.NotInstalled -> {
                    Text(tr("Not installed"), style = MaterialTheme.typography.labelLarge)
                    Button(onClick = onDownload) { Text(tr(if (state.partialBytes > 0) "Resume (${size(state.partialBytes)} done)" else "Download")) }
                }
                is ModelState.Downloading -> {
                    val total = state.total
                    if (total != null) LinearProgressIndicator(progress = { (state.done.toFloat() / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Note("Downloading ${size(state.done)}" + (total?.let { " of ${size(it)}" } ?: "") + " – continues in the background and resumes if interrupted.")
                    OutlinedButton(onClick = onCancel) { Text(tr("Pause / cancel")) }
                }
                ModelState.Verifying -> { LinearProgressIndicator(Modifier.fillMaxWidth()); Note("Verifying checksum…") }
                is ModelState.Installed -> {
                    Text(
                        (if (state.active) "Installed · in use" else "Installed") + if (!state.info.verified) " · unverified" else " · verified",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                    )
                    Note("${size(state.info.sizeBytes)} on disk")
                    state.loadError?.let { Note("Failed to load last time: $it", color = MaterialTheme.colorScheme.error) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!state.active && spec.role != ModelRole.DECISION) Button(onClick = onActivate) { Text(tr("Use this")) }
                        OutlinedButton(onClick = onDelete) { Text(tr("Delete")) }
                    }
                }
                is ModelState.Failed -> {
                    Note("Download failed: ${state.message}", color = MaterialTheme.colorScheme.error)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onDownload) { Text(tr(if (state.partialBytes > 0) "Retry (resumes)" else "Retry")) }
                        if (state.partialBytes > 0) OutlinedButton(onClick = onDelete) { Text(tr("Discard partial file")) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddModelDialog(onDismiss: () -> Unit, onAdd: (ModelRole, String, String?) -> Unit) {
    var role by remember { mutableStateOf(ModelRole.TASK_LLM) }
    var url by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    val shaOk = sha.isBlank() || Regex("^[0-9a-fA-F]{64}$").matches(sha.trim())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Add a model by URL")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("Role", role, listOf(ModelRole.SPEECH_TO_TEXT, ModelRole.TASK_LLM), ::roleTitle) { role = it }
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text(tr("https:// URL of a .gguf or ggml .bin")) }, singleLine = true)
                OutlinedTextField(sha, { sha = it }, Modifier.fillMaxWidth(), label = { Text(tr("SHA-256 (recommended)")) }, singleLine = true, isError = !shaOk)
                Note("Speech models must be whisper.cpp ggml files; task models must be GGUF chat models (Qwen3-style chat template).")
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(role, url.trim(), sha.trim().ifBlank { null }) }, enabled = url.trim().startsWith("https://") && shaOk) { Text(tr("Add")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
