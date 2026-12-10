package app.spillway.ui

import app.spillway.design.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.agent.AgentPolicy
import app.spillway.core.agent.CalendarMode
import app.spillway.core.agent.MessagingMode
import app.spillway.core.agent.PolicyEngine
import app.spillway.core.agent.PurchaseRule
import app.spillway.core.agent.ResearchMode
import app.spillway.core.model.Money

/**
 * Per-connection permissions. This screen is the only writer of [AgentPolicy]: there is no tool or prompt path
 * through which a model can change it, and approvals are tied to the exact action that was shown.
 */
@Composable
fun PoliciesScreen(nav: NavController) {
    val graph = LocalGraph.current
    val s by graph.settings.flow.collectAsStateWithLifecycle()
    val p = s.policy
    fun set(f: (AgentPolicy) -> AgentPolicy) = graph.settings.update { it.copy(policy = f(it.policy)) }
    var newRecipient by remember { mutableStateOf("") }
    var addingRule by remember { mutableStateOf(false) }

    Scaffold(topBar = { BackBar("AI permissions", nav) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Note("These rules decide what an AI job may do on its own. Anything outside them stops and shows you an approval card with the exact details. Nothing the AI says can change these settings.")

            SectionTitle("Research")
            Choice("Web research", p.research, ResearchMode.entries, { if (it == ResearchMode.AUTOMATIC) "Allowed" else "Off" }) { m -> set { it.copy(research = m) } }

            SectionTitle("Calendar")
            Choice("Creating events", p.calendar, CalendarMode.entries, {
                when (it) { CalendarMode.ALLOWED -> "Allowed"; CalendarMode.APPROVAL_REQUIRED -> "Ask me each time"; CalendarMode.OFF -> "Off" }
            }) { m -> set { it.copy(calendar = m) } }
            Note("Reading free/busy for the dates a job needs is part of the same connection; Android also asks for calendar permission.")

            SectionTitle("Messages")
            Choice("Sending", p.messaging.mode, MessagingMode.entries, {
                when (it) { MessagingMode.APPROVAL_REQUIRED -> "Ask me each time"; MessagingMode.ALLOW_LISTED -> "Allowed to the people below"; MessagingMode.OFF -> "Off (drafts only)" }
            }) { m -> set { it.copy(messaging = it.messaging.copy(mode = m)) } }
            if (p.messaging.mode == MessagingMode.ALLOW_LISTED) {
                p.messaging.allowedRecipients.forEach { r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr(r), Modifier.weight(1f))
                        TextButton(onClick = { set { it.copy(messaging = it.messaging.copy(allowedRecipients = it.messaging.allowedRecipients - r)) } }) { Text(tr("Remove")) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(newRecipient, { newRecipient = it }, Modifier.weight(1f), label = { Text(tr("Phone number or e-mail")) }, singleLine = true)
                    TextButton(enabled = newRecipient.isNotBlank(), onClick = {
                        val norm = PolicyEngine.normaliseAddress(newRecipient)
                        set { it.copy(messaging = it.messaging.copy(allowedRecipients = (it.messaging.allowedRecipients + norm).distinct())) }
                        newRecipient = ""
                    }) { Text(tr("Add")) }
                }
            }
            Note(if (s.smsSendingEnabled) "Direct SMS is on (Settings). Other channels open in your app for you to send."
                 else "Direct SMS is off (Settings), so messages always open in your app for you to press send.")

            SectionTitle("Purchases")
            ToggleRow("Let AI jobs prepare orders", p.purchases.enabled) { v -> set { it.copy(purchases = it.purchases.copy(enabled = v)) } }
            Note("Spillway never enters payment details. An order is handed to you on the merchant's own site; it only counts as done when you confirm it went through. Rules below skip the approval card for small, repeated orders – they never let the AI pay.")
            if (p.purchases.enabled) {
                p.purchases.rules.forEachIndexed { i, r ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("${r.merchant}: up to ${Money(r.maxTotalMinor, r.currency)} per order, ${r.maxOrders} order(s) per ${r.periodDays} day(s)"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = { set { it.copy(purchases = it.purchases.copy(rules = it.purchases.rules.filterIndexed { j, _ -> j != i })) } }) { Text(tr("Remove")) }
                    }
                }
                OutlinedButton(onClick = { addingRule = true }) { Text(tr("Add a merchant rule")) }
            }
            Note("Gift cards and other orders finish as “ordered – delivery not yet confirmed”. Spillway cannot see delivery or redemption, so it never reports them. Gift-card codes are removed from anything sent to the AI and from logs.", Modifier.padding(bottom = 24.dp))
        }
    }

    if (addingRule) RuleDialog(onDismiss = { addingRule = false }) { r ->
        set { it.copy(purchases = it.purchases.copy(rules = it.purchases.rules + r)) }; addingRule = false
    }
}

@Composable
private fun RuleDialog(onDismiss: () -> Unit, onAdd: (PurchaseRule) -> Unit) {
    var merchant by remember { mutableStateOf("") }
    var max by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("EUR") }
    var orders by remember { mutableStateOf("1") }
    var days by remember { mutableStateOf("30") }
    val maxMinor = max.replace(',', '.').toBigDecimalOrNull()?.movePointRight(2)?.toLong()?.takeIf { it > 0 }
    val ok = merchant.isNotBlank() && maxMinor != null && currency.trim().length == 3 && (orders.toIntOrNull() ?: 0) > 0 && (days.toIntOrNull() ?: 0) > 0
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(tr("Merchant rule")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(merchant, { merchant = it }, Modifier.fillMaxWidth(), label = { Text(tr("Merchant (as named in orders)")) }, singleLine = true)
                OutlinedTextField(max, { max = it }, Modifier.fillMaxWidth(), label = { Text(tr("Max per order, incl. fees")) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                OutlinedTextField(currency, { currency = it.uppercase().take(3) }, Modifier.fillMaxWidth(), label = { Text(tr("Currency (ISO code)")) }, singleLine = true)
                OutlinedTextField(orders, { orders = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(), label = { Text(tr("Max orders")) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(days, { days = it.filter(Char::isDigit) }, Modifier.fillMaxWidth(), label = { Text(tr("…per this many days")) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { onAdd(PurchaseRule(merchant.trim(), maxMinor!!, currency.trim(), orders.toInt(), days.toInt())) }) { Text(tr("Add")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr("Cancel")) } },
    )
}
