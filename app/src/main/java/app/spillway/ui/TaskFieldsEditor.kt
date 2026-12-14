package app.spillway.ui

import app.spillway.design.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.spillway.core.extract.DraftTask
import app.spillway.core.model.Category
import app.spillway.core.model.CheckItem
import androidx.compose.material3.IconButton
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import app.spillway.core.model.Clarification
import app.spillway.core.model.Deadline
import app.spillway.core.model.Frequency
import app.spillway.core.model.MissedPolicy
import app.spillway.core.model.Provenance
import app.spillway.core.model.Purchase
import app.spillway.core.model.RecurrenceRule
import app.spillway.core.model.AlertStyle
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Sourced
import app.spillway.core.model.Task
import app.spillway.core.reminder.ReminderEngine
import app.spillway.data.Format
import java.time.Duration
import java.time.LocalDate

/** The editable part of a task, shared by the review cards (drafts) and the task detail screen. */
data class TaskFields(
    val title: String,
    val notes: String?,
    val deadline: Sourced<Deadline>?,
    val recurrence: Sourced<RecurrenceRule>?,
    val recurrenceUnspecified: Boolean,
    val category: Sourced<Category>?,
    val reminder: ReminderPolicy?,
    val people: List<Sourced<String>>,
    val purchase: Sourced<Purchase>?,
    val clarifications: List<Clarification>,
    val checklist: List<CheckItem>,
)

fun DraftTask.fields() = TaskFields(
    title, notes, deadline, recurrence, recurrenceUnspecified, category,
    reminder?.let { r -> alert?.let { r.copy(alert = it) } ?: r }, // a spoken "set an alarm" shows in the editor
    people, purchase, clarifications, checklist,
)
fun DraftTask.withFields(f: TaskFields) = copy(
    alert = if (f.reminder != null) f.reminder.alert else alert,
    title = f.title, notes = f.notes, deadline = f.deadline, recurrence = f.recurrence, recurrenceUnspecified = f.recurrenceUnspecified,
    category = f.category, reminder = f.reminder, people = f.people, purchase = f.purchase, clarifications = f.clarifications,
    checklist = f.checklist.filter { it.text.isNotBlank() },
    needsClarification = f.clarifications.any { it.answer == null },
)
fun Task.fields() = TaskFields(title, notes, deadline, recurrence, recurrenceUnspecified, category, reminder, people, purchase, clarifications, checklist)
fun Task.withFields(f: TaskFields) = copy(
    title = f.title, notes = f.notes, deadline = f.deadline, recurrence = f.recurrence, recurrenceUnspecified = f.recurrenceUnspecified,
    category = f.category ?: category, reminder = f.reminder ?: reminder, people = f.people, purchase = f.purchase, clarifications = f.clarifications,
    checklist = f.checklist.filter { it.text.isNotBlank() },
)

private fun <T> edited(v: T, evidence: String? = null) = Sourced(v, Provenance.USER_EDITED, evidence)

/**
 * Every field shows where it came from (said by you / AI suggestion / default / edited by you).
 * Editing a field marks it USER_EDITED; nothing here ever upgrades an AI guess to "user stated".
 */
@Composable
fun TaskFieldsEditor(f: TaskFields, onChange: (TaskFields) -> Unit, defaultPolicy: () -> ReminderPolicy) {
    var pickDeadline by remember { mutableStateOf(false) }
    var pickDeadlineTime by remember { mutableStateOf(false) }
    var newPerson by remember { mutableStateOf("") }
    val today = LocalDate.now()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(f.title, { onChange(f.copy(title = it)) }, Modifier.fillMaxWidth(), label = { Text(tr("Task")) }, singleLine = true)
        OutlinedTextField(f.notes.orEmpty(), { onChange(f.copy(notes = it.ifBlank { null })) }, Modifier.fillMaxWidth(), label = { Text(tr("Notes")) })

        // Preserve the checked state when renaming an item. Blank rows never reach storage.
        val nextItem = remember { FocusRequester() }
        var focusNewItem by remember { mutableStateOf(false) }
        f.checklist.forEachIndexed { index, item ->
            val field = if (index == f.checklist.lastIndex) Modifier.focusRequester(nextItem) else Modifier
            OutlinedTextField(
                item.text,
                { text ->
                    val updated = f.checklist.toMutableList()
                    updated[index] = item.copy(text = text)
                    onChange(f.copy(checklist = updated))
                },
                Modifier.fillMaxWidth().then(field),
                label = { Text(tr("Item") + " " + (index + 1)) },
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { onChange(f.copy(checklist = f.checklist.toMutableList().apply { removeAt(index) })) }) {
                        Icon(Icons.Outlined.Close, tr("Remove") + " " + item.text.ifBlank { (index + 1).toString() })
                    }
                },
            )
        }
        TextButton(onClick = {
            focusNewItem = true
            onChange(f.copy(checklist = f.checklist + CheckItem("")))
        }) { Text(tr("Add checklist item")) }
        LaunchedEffect(f.checklist.size) {
            if (focusNewItem && f.checklist.isNotEmpty()) nextItem.requestFocus()
            focusNewItem = false
        }

        // Deadline
        EditorRow("Due", f.deadline?.provenance) {
            Text(tr(f.deadline?.let { Format.deadline(it.value, today) } ?: "No deadline"), Modifier.weight(1f))
        }
        // Buttons on their own wrapping line: beside the date they squeezed it to one letter per line at large font sizes.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { pickDeadline = true }) { Text(tr(if (f.deadline == null) "Add" else "Date")) }
            if (f.deadline != null) {
                TextButton(onClick = { pickDeadlineTime = true }) { Text(tr("Time")) }
                TextButton(onClick = { onChange(f.copy(deadline = null)) }) { Text(tr("Clear")) }
            }
        }

        // Recurrence (separate from reminders and deadline)
        EditorRow("Repeats", f.recurrence?.provenance) {
            Text(
                f.recurrence?.let { Format.recurrence(it.value) } ?: if (f.recurrenceUnspecified) "Not mentioned – one-off" else "One-off",
                Modifier.weight(1f),
            )
        }
        val rec = f.recurrence?.value
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("Repeat", rec?.frequency, listOf(null) + Frequency.entries, { it?.name?.prettyEnum() ?: "Never" }) { fr ->
                onChange(
                    if (fr == null) f.copy(recurrence = null, recurrenceUnspecified = false)
                    else f.copy(
                        recurrence = edited(rec?.copy(frequency = fr) ?: RecurrenceRule(fr, startDate = f.deadline?.value?.date ?: today)),
                        recurrenceUnspecified = false,
                    ),
                )
            }
            if (rec != null) {
                Choice("Every", rec.interval, (1..12).toList(), { it.toString() }) { n -> onChange(f.copy(recurrence = edited(rec.copy(interval = n)))) }
                Choice("If missed", rec.missedPolicy, MissedPolicy.entries, {
                    when (it) { MissedPolicy.ROLL_FORWARD -> "move on to the next"; MissedPolicy.KEEP_UNTIL_DONE -> "keep until done" }
                }) { m -> onChange(f.copy(recurrence = edited(rec.copy(missedPolicy = m)))) }
            }
        }

        // Category
        EditorRow("Category", f.category?.provenance) {
            Choice("Category", f.category?.value ?: Category.OTHER, Category.entries, { it.name.prettyEnum() }) { c -> onChange(f.copy(category = edited(c))) }
        }

        // Reminder frequency (how often to nag) – independent from the deadline.
        val policy = f.reminder ?: defaultPolicy()
        EditorRow("Reminders", f.reminder?.provenance ?: Provenance.DEFAULT) {
            Choice("Remind", policy.preset, ReminderPreset.entries.filter { it != ReminderPreset.CUSTOM }, { Format.interval(it.defaultInterval) }) { p ->
                onChange(f.copy(reminder = policy.copy(preset = p, interval = p.defaultInterval, provenance = Provenance.USER_EDITED)))
            }
            // How hard it interrupts: null keeps the user's default for the task's urgency.
            Choice("Alert", policy.alert, listOf(null) + AlertStyle.entries, { a -> a?.let(::alertLabel) ?: "Usual" }) { a ->
                onChange(f.copy(reminder = policy.copy(alert = a, provenance = Provenance.USER_EDITED)))
            }
        }
        Row(
            // The whole row is the switch, so a screen reader reads its label.
            Modifier.fillMaxWidth().toggleable(policy.respectQuietHours, role = androidx.compose.ui.semantics.Role.Switch) {
                onChange(f.copy(reminder = policy.copy(respectQuietHours = it, provenance = Provenance.USER_EDITED)))
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(tr("Only during waking hours"), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(policy.respectQuietHours, null)
        }

        // People / merchants
        EditorRow("People", null) {}
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            f.people.forEach { p ->
                // Tapping the chip removes it; the icon's description makes that clear to screen readers.
                InputChip(
                    selected = false, onClick = { onChange(f.copy(people = f.people - p)) },
                    label = { Text(tr(p.value + if (p.provenance == Provenance.AI_SUGGESTED) " (AI)" else "")) },
                    trailingIcon = { Icon(Icons.Outlined.Close, "Remove ${p.value}") },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(newPerson, { newPerson = it }, Modifier.weight(1f), label = { Text(tr("Add person")) }, singleLine = true)
            TextButton(onClick = { if (newPerson.isNotBlank()) { onChange(f.copy(people = f.people + edited(newPerson.trim()))); newPerson = "" } }) { Text(tr("Add")) }
        }

        // Purchase details (amount / currency / merchant)
        f.purchase?.let { pur ->
            val p = pur.value
            EditorRow("Purchase", pur.provenance) {
                Text(
                    listOfNotNull(
                        p.item?.let { "${p.quantity} × $it" },
                        p.unitPrice?.let { "at $it each" },
                        p.merchant?.let { "from $it" },
                        p.recipient?.let { "for $it" },
                    ).joinToString(" ").ifBlank { "Details not stated" },
                    Modifier.weight(1f),
                )
            }
            OutlinedTextField(p.merchant.orEmpty(), { onChange(f.copy(purchase = edited(p.copy(merchant = it.ifBlank { null })))) }, Modifier.fillMaxWidth(), label = { Text(tr("Merchant")) }, singleLine = true)
        }

        // Ambiguities: shown as questions, never silently resolved.
        f.clarifications.forEachIndexed { i, c ->
            Column(Modifier.padding(top = 4.dp)) {
                Note(c.question, attention = true)
                OutlinedTextField(c.answer.orEmpty(), { a ->
                    onChange(f.copy(clarifications = f.clarifications.toMutableList().also { it[i] = c.copy(answer = a.ifBlank { null }) }))
                }, Modifier.fillMaxWidth(), label = { Text(tr("Your answer (optional)")) })
            }
        }
    }

    if (pickDeadline) PickDate(f.deadline?.value?.date, onDismiss = { pickDeadline = false }) { d ->
        onChange(f.copy(deadline = edited(f.deadline?.value?.copy(date = d, endDate = null, phrase = null) ?: Deadline(d))))
    }
    if (pickDeadlineTime) PickTime(f.deadline?.value?.time, onDismiss = { pickDeadlineTime = false }, onPicked = { t ->
        f.deadline?.let { onChange(f.copy(deadline = edited(it.value.copy(time = t, phrase = null)))) }
    }, extraButton = {
        TextButton(onClick = { f.deadline?.let { onChange(f.copy(deadline = edited(it.value.copy(time = null)))) }; pickDeadlineTime = false }) { Text(tr("No time")) }
    })
}

@Composable
private fun EditorRow(label: String, provenance: Provenance?, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        app.spillway.design.components.MonoLabel(label, Modifier.padding(end = 4.dp), color = app.spillway.design.Relay.colors.ink)
        provenance?.let { ProvenanceTag(it) }
        content()
    }
}

/** Human description of a reminder interval, used in a few places. */
fun intervalLabel(d: Duration) = ReminderEngine.human(d)
