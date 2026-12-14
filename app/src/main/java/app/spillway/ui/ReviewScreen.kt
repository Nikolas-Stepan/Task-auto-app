package app.spillway.ui

import app.spillway.design.raw
import app.spillway.design.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.extract.DraftTask
import app.spillway.core.extract.ExtractorKind
import app.spillway.data.Format
import app.spillway.core.automation.Merging
import app.spillway.core.model.isTerminal
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.FieldRow
import app.spillway.design.components.Hairline
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.MonoText
import app.spillway.design.components.Notice
import app.spillway.design.components.Origin
import app.spillway.design.components.OriginMark
import app.spillway.design.components.RelayButton
import app.spillway.design.components.SlipActions
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.StatusTag
import app.spillway.design.components.Tone
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The sorting table: one editable slip per task the model found. Each value shows where it came from –
 * your words (solid), a suggestion (dashed) or a default (plain). Nothing is stored until "File".
 */
@Composable
fun ReviewScreen(nav: NavController, vm: CaptureViewModel) {
    val graph = LocalGraph.current
    val ui by vm.ui.collectAsStateWithLifecycle()
    val shell = LocalShell.current
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showTranscript by rememberSaveable { mutableStateOf(false) }
    val editing = remember { mutableStateMapOf<String, Boolean>() }
    val outcome = ui.outcome
    val zone = ZoneId.systemDefault()
    val count = ui.drafts.count { it.title.isNotBlank() }
    val saved = ui.phase == CapturePhase.SAVED
    // Open slips a new item would be added to instead of becoming a duplicate.
    val open by produceState(emptyList<app.spillway.core.model.Task>()) {
        value = if (!graph.settings.current.automation.mergeDuplicates) emptyList() else graph.tasks.snapshot()
            .filter { !it.occurrence.status.isTerminal && !it.task.archived }.map { it.task }.distinctBy { it.id }
    }
    // Finished in the last day: said again, it becomes a new slip, and the review says so.
    val finished by produceState(emptyList<app.spillway.core.model.Task>()) {
        val since = java.time.Instant.now().minusSeconds(86_400)
        value = graph.tasks.snapshot().filter { it.occurrence.completedAt?.isAfter(since) == true }.map { it.task }.distinctBy { it.id }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        BackBar("Sort the slips", nav)
        LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(Grid.gutter), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
            item(key = "about") {
                Column(verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
                    if (outcome?.extraction?.extractor?.kind == ExtractorKind.RULES) {
                        MonoText("Sorted by the basic rule parser · check each slip")
                    } else outcome?.extraction?.extractor?.let { MonoText("Sorted on this phone · ${it.label}") }
                    ui.message?.let { Notice(it, tone = Tone.EXCEPTION) }
                    outcome?.extraction?.warnings?.distinct()?.forEach { Notice(it, tone = Tone.SIGNAL) }
                    RelayButton(if (showTranscript) "Hide transcript" else "Show transcript", { showTranscript = !showTranscript }, kind = ButtonKind.QUIET, icon = RelayIcons.Transcript)
                    if (showTranscript) {
                        Text(raw(ui.transcript), style = Relay.type.bodySmall, color = Relay.colors.inkMuted)
                        outcome?.decisionEngine?.let { MonoText("Reminder suggestions · ${it.displayName}") }
                        outcome?.notices?.distinct()?.forEach { Notice(it, tone = Tone.SIGNAL) }
                        OriginLegend()
                    }
                }
            }
            if (ui.drafts.isEmpty()) item(key = "none") {
                Notice("No tasks found in that. Add a slip by hand, or go back and edit the transcript.")
            }
            itemsIndexed(ui.drafts, key = { _, d -> d.localId }) { i, d ->
                DraftSlip(
                    d, i + 1, ui.drafts.size, editing[d.localId] == true, zone, Modifier.animateItem(),
                    joins = remember(d, open) { Merging.targetFor(d, open)?.title },
                    again = remember(d, finished) { Merging.targetFor(d, finished)?.title },
                    onToggleEdit = { editing[d.localId] = editing[d.localId] != true },
                    onRemove = { vm.removeDraft(d.localId) },
                ) {
                    // Feed the IME synchronously, including rapid edits skipped by StateFlow collection.
                    var fields by remember(d.localId) { mutableStateOf(d.fields()) }
                    TaskFieldsEditor(fields, onChange = { fields = it; vm.updateDraft(d.withFields(it)) }) {
                        graph.tasks.engine().defaultPolicy(d.deadline?.value, Instant.now(), zone)
                    }
                }
            }
        }
        Hairline()
        SlipActions(Modifier.background(Relay.colors.paper).navigationBarsPadding().padding(Grid.gutter)) {
            RelayButton("Add slip", {
                editing[vm.addBlankDraft()] = true
                scope.launch { list.animateScrollToItem(vm.ui.value.drafts.size) }
            }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Plus)
            RelayButton(
                if (count == 1) "File 1 slip" else "File $count slips",
                { vm.save { message ->
                    shell.filingMessage.value = message
                    nav.popBackStack(Dest.DESK, inclusive = false)
                } },
                Modifier.weight(1f), enabled = count > 0 && !saved, icon = RelayIcons.Check,
            )
        }
    }
}

/** How to read the marks on a slip. */
@Composable
private fun OriginLegend() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Grid.x3), verticalArrangement = Arrangement.spacedBy(Grid.x1)) {
        listOf(Origin.STATED to "from your words", Origin.SUGGESTED to "a guess – check it", Origin.DEFAULT to "standard setting").forEach { (o, what) ->
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(Grid.x1), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { OriginMark(o); MonoText(what) }
        }
    }
}

@Composable
private fun DraftSlip(
    d: DraftTask, n: Int, of: Int, editing: Boolean, zone: ZoneId, modifier: Modifier,
    joins: String? = null,
    again: String? = null,
    onToggleEdit: () -> Unit, onRemove: () -> Unit, editor: @Composable () -> Unit,
) {
    val today = LocalDate.now(zone)
    var expanded by rememberSaveable(d.localId) { mutableStateOf(false) }
    DispatchSlip(
        kind = "Slip $n of $of", modifier = modifier,
        tone = if (d.needsClarification) Tone.SIGNAL else null,
        status = { if (d.needsClarification) StatusTag("Question", Tone.SIGNAL) else if (d.sourceText.isBlank()) StatusTag("By hand", Tone.NEUTRAL) },
        stub = {
            SlipActions {
                RelayButton(if (editing) "Done editing" else "Edit", onToggleEdit, kind = if (editing) ButtonKind.PRIMARY else ButtonKind.SECONDARY, icon = RelayIcons.Edit)
                if (!editing) RelayButton(if (expanded) "Less" else "Details", { expanded = !expanded }, kind = ButtonKind.QUIET)
                RelayButton("Remove", onRemove, kind = ButtonKind.QUIET)
            }
        },
    ) {
        if ((editing || expanded) && d.sourceText.isNotBlank()) {
            MonoLabel("You said")
            Text(raw("“${d.sourceText}”"), style = Relay.type.bodySmall, color = Relay.colors.inkMuted)
        }
        if (editing) { editor(); return@DispatchSlip }
        SlipTitle(d.title.ifBlank { "Untitled – tap Edit" })
        d.notes?.takeIf { it.isNotBlank() }?.let { Text(raw(it), style = Relay.type.bodySmall, color = Relay.colors.inkMuted, maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) }
        joins?.let { Notice("You already have “$it”. Filing adds this to it instead of making a second slip.", tone = Tone.DEFERRED, title = "Already on your desk") }
            ?: again?.let { Notice("You finished “$it” in the last day. Filing this makes a new slip.", tone = Tone.DEFERRED, title = "Done earlier") }
        if (d.checklist.isNotEmpty()) {
            FieldRow("List", d.checklist.joinToString(" · ") { it.text }, verbatim = true)
        }
        d.alert?.let { FieldRow("Alert", alertLabel(it), origin = Origin.STATED) }
        d.deadline?.let { FieldRow("Due", Format.deadline(it.value, today).replaceFirstChar { c -> c.uppercase() }, origin = it.provenance.origin()) }
        if (expanded && d.deadline == null) FieldRow("Due", "No deadline", origin = Origin.DEFAULT)
        d.reminder?.let { FieldRow("Reminds", Format.interval(it.interval).replaceFirstChar { c -> c.uppercase() }, origin = it.provenance.origin()) }
        d.recurrence?.let { FieldRow("Repeats", Format.recurrence(it.value).replaceFirstChar { c -> c.uppercase() }, origin = it.provenance.origin()) }
        if (expanded && d.recurrence == null) FieldRow("Repeats", if (d.recurrenceUnspecified) "Once – nothing said about repeating" else "Once", origin = if (d.recurrenceUnspecified) Origin.DEFAULT else Origin.STATED)
        if (expanded) FieldRow("Owner", "You")
        if (expanded) d.category?.let { FieldRow("Kind", it.value.name.prettyEnum(), origin = it.provenance.origin()) }
        if (expanded && d.people.isNotEmpty()) FieldRow("People", d.people.joinToString { it.value }, origin = d.people.first().provenance.origin(), verbatim = true)
        d.purchase?.value?.unitPrice?.let { FieldRow("Amount", it.toString(), origin = d.purchase!!.provenance.origin()) }
        if (d.constraints.isNotEmpty()) FieldRow("Conditions", d.constraints.joinToString("; "), verbatim = true)
        d.clarifications.filter { it.answer == null }.forEach { Notice(it.question, tone = Tone.SIGNAL, title = "Question – answer in Edit") }
    }
}
