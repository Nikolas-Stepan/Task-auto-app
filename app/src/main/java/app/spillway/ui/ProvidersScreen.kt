package app.spillway.ui

import app.spillway.design.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.agent.BRAVE_KEY_REF
import app.spillway.core.agent.ProviderConfig
import app.spillway.core.agent.ProviderKind
import java.util.UUID

private fun kindLabel(k: ProviderKind) = when (k) {
    ProviderKind.ANTHROPIC -> "Anthropic (Claude)"
    ProviderKind.OPENAI -> "OpenAI"
    ProviderKind.XAI -> "xAI (Grok)"
    ProviderKind.OPENAI_COMPATIBLE -> "OpenAI-compatible endpoint"
}

/**
 * API keys only. Anthropic does not allow Claude subscription logins in third-party apps; OpenAI's "Sign in with
 * ChatGPT" and xAI subscription access are not implemented in this build (see docs/AGENT.md). Spillway never
 * scrapes sessions or cookies.
 */
@Composable
fun ProvidersScreen(nav: NavController) {
    val graph = LocalGraph.current
    val s by graph.settings.flow.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var replacingKey by remember { mutableStateOf<ProviderConfig?>(null) }
    var removing by remember { mutableStateOf<ProviderConfig?>(null) }
    var braveDialog by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) } // key status lives outside settings

    Scaffold(topBar = { BackBar("AI providers", nav) { TextButton(onClick = { adding = true }) { Text(tr("Add")) } } }) { pad ->
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Note("Bring your own API key. Usage is billed by that provider to your account. Spillway never switches to another provider or a paid fallback on its own. Keys are encrypted with the Android Keystore and never put in prompts or logs.")
            }
            if (s.providers.isEmpty()) item { Note("No providers yet.") }
            items(s.providers, key = { it.id }) { p ->
                val hasKey = remember(refresh, p.id) { graph.secrets.has(p.credentialRef) }
                val hint = remember(refresh, p.id) { graph.secrets.hint(p.credentialRef) }
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tr(p.displayName + if (p.id == s.defaultProviderId) " · default" else ""), style = MaterialTheme.typography.titleMedium)
                        Note("${kindLabel(p.kind)} · model ${p.model}" + (p.baseUrl?.let { " · $it" } ?: ""))
                        Note(p.billingLabel)
                        Note(if (hasKey) "Key saved (…${hint ?: ""})" else "No key saved", attention = !hasKey)
                        if (p.kind == ProviderKind.ANTHROPIC) ToggleRow("Server-side refusal fallback (same key and billing)", s.anthropicRefusalFallback) { v ->
                            graph.settings.update { it.copy(anthropicRefusalFallback = v) }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (p.id != s.defaultProviderId) OutlinedButton(onClick = { graph.settings.update { it.copy(defaultProviderId = p.id) } }) { Text(tr("Make default")) }
                            OutlinedButton(onClick = { replacingKey = p }) { Text(tr(if (hasKey) "Replace key" else "Add key")) }
                            OutlinedButton(onClick = { removing = p }) { Text(tr("Remove")) }
                        }
                    }
                }
            }
            item { SectionTitle("Web search for providers without their own") }
            item {
                val hasBrave = remember(refresh) { graph.secrets.has(BRAVE_KEY_REF) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Note("Anthropic and OpenAI search with their own tools. For xAI and compatible endpoints, a Brave Search API key lets jobs search the web (billed by Brave). Without one, those jobs can only open pages you or the AI already know.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { braveDialog = true }) { Text(tr(if (hasBrave) "Replace Brave key" else "Add Brave key")) }
                        if (hasBrave) TextButton(onClick = { graph.secrets.remove(BRAVE_KEY_REF); refresh++ }) { Text(tr("Remove")) }
                    }
                }
            }
        }
    }

    if (adding) AddProviderDialog(onDismiss = { adding = false }) { cfg, key ->
        graph.secrets.put(cfg.credentialRef, key)
        graph.settings.update { it.copy(providers = it.providers + cfg, defaultProviderId = it.defaultProviderId ?: cfg.id) }
        adding = false; refresh++
    }
    replacingKey?.let { p ->
        KeyDialog("API key for ${p.displayName}", onDismiss = { replacingKey = null }) { k -> graph.secrets.put(p.credentialRef, k); replacingKey = null; refresh++ }
    }
    if (braveDialog) KeyDialog("Brave Search API key", onDismiss = { braveDialog = false }) { k -> graph.secrets.put(BRAVE_KEY_REF, k); braveDialog = false; refresh++ }
    removing?.let { p ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(tr("Remove ${p.displayName}?")) },
            text = { Text(tr("Its key is deleted from this phone. Jobs that use it will stop with an error instead of switching to another provider.")) },
            confirmButton = { TextButton(onClick = {
                graph.secrets.remove(p.credentialRef)
                graph.settings.update { st -> st.copy(providers = st.providers.filter { it.id != p.id }, defaultProviderId = st.defaultProviderId.takeIf { it != p.id }, disclosureAccepted = st.disclosureAccepted - p.id) }
                removing = null; refresh++
            }) { Text(tr("Remove")) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(tr("Keep")) } })
    }
}

@Composable
private fun AddProviderDialog(onDismiss: () -> Unit, onAdd: (ProviderConfig, String) -> Unit) {
    var kind by remember { mutableStateOf(ProviderKind.ANTHROPIC) }
    var name by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("claude-opus-5-5") }
    var baseUrl by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    val needsUrl = kind == ProviderKind.OPENAI_COMPATIBLE
    val customEndpoint = needsUrl || (kind == ProviderKind.XAI && baseUrl.isNotBlank())
    val urlOk = !customEndpoint || runCatching {
        val uri = java.net.URI(baseUrl.trim())
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null
    }.getOrDefault(false)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Add AI provider")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Choice("Provider", kind, ProviderKind.entries, ::kindLabel) { k ->
                    kind = k
                    // Only Anthropic gets a pre-filled model id; for the others, copy the id from the provider's docs.
                    model = if (k == ProviderKind.ANTHROPIC) "claude-opus-5-5" else ""
                }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(tr("Name (optional)")) }, singleLine = true)
                OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text(tr("Model id")) }, singleLine = true)
                if (kind == ProviderKind.OPENAI_COMPATIBLE || kind == ProviderKind.XAI) OutlinedTextField(baseUrl, { baseUrl = it }, Modifier.fillMaxWidth(),
                    label = { Text(tr(if (needsUrl) "Base URL (https://…/v1)" else "Base URL (blank = https://api.x.ai/v1)")) }, singleLine = true, isError = !urlOk)
                OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text(tr("API key")) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                Note("Billed per use by the provider. A Claude, ChatGPT or Grok subscription is not used here – only the API key you enter.")
            }
        },
        confirmButton = {
            TextButton(enabled = model.isNotBlank() && key.isNotBlank() && urlOk, onClick = {
                val id = UUID.randomUUID().toString()
                onAdd(ProviderConfig(
                    id = id, kind = kind, displayName = name.trim().ifBlank { kindLabel(kind) }, model = model.trim(),
                    baseUrl = baseUrl.trim().trimEnd('/').takeIf { customEndpoint }, credentialRef = "provider.$id",
                ), key.trim())
            }) { Text(tr("Save")) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}

@Composable
private fun KeyDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var key by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(tr(title)) },
        text = {
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text(tr("Key")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
        },
        confirmButton = { TextButton(enabled = key.isNotBlank(), onClick = { onSave(key.trim()) }) { Text(tr("Save")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
