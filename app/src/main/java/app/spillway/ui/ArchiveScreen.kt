package app.spillway.ui

import app.spillway.design.raw
import app.spillway.design.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.agent.JobState
import app.spillway.core.model.Assignee
import app.spillway.core.model.OccurrenceStatus
import app.spillway.data.CaptureEntity
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.ConfirmationReceipt
import app.spillway.design.components.DestinationHeader
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.EmptyState
import app.spillway.design.components.FieldRow
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.MonoText
import app.spillway.design.components.RelayButton
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.StatusTag
import app.spillway.design.components.Tone
import app.spillway.design.components.refNumber
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class Drawer(val label: String) { FILED("Filed"), RECEIPTS("Receipts"), TRANSCRIPTS("Transcripts") }

private val filedFmt = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", app.spillway.data.Format.locale)

/**
 * Archive: completed slips, receipts for forwarded work and the original transcripts. Receipts keep the
 * verified / not-verified distinction: only results the app could check carry the VERIFIED stamp.
 */
@Composable
fun ArchiveScreen(nav: NavController) {
    val graph = LocalGraph.current
    var drawer by rememberSaveable { mutableStateOf(Drawer.FILED) }
    val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
    val jobs by remember { graph.agentJobs.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val captures by remember { graph.tasks.observeCaptures() }.collectAsStateWithLifecycle(emptyList())
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val zone = ZoneId.systemDefault()
    val now = Instant.now()

    val filed = items.filter { it.occurrence.status == OccurrenceStatus.DONE }
        .sortedByDescending { it.occurrence.completedAt }
    val closedJobs = jobs.filter { it.state == JobState.COMPLETED || it.state == JobState.FAILED || it.state == JobState.CANCELLED }
        .sortedByDescending { it.updatedAtEpochMs }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Grid.gutter, end = Grid.gutter, bottom = Grid.x16), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
        item(key = "header") { DestinationHeader("Archive", "${filed.size} FILED · ${closedJobs.count { it.result != null }} RECEIPTS · ${captures.size} TRANSCRIPTS") }
        item(key = "drawers") { DrawerSelector(drawer) { drawer = it } }

        when (drawer) {
            Drawer.FILED -> {
                if (filed.isEmpty()) item(key = "e-filed") {
                    EmptyState("Nothing filed yet", "Slips you mark done are filed here, with when they were done and who did them.", icon = RelayIcons.Archive)
                } else {
                    items(filed, key = { "f-" + it.occurrence.id }) { i ->
                        val o = i.occurrence
                        DispatchSlip(
                            kind = if (o.assignee == Assignee.AI) "Filed · forwarded" else "Filed",
                            ref = i.ref(), tone = Tone.COMPLETION, modifier = Modifier.animateItem(),
                            status = { StatusTag("Done", Tone.COMPLETION) },
                            onClick = { nav.navigate(Dest.occurrence(o.id)) }, onClickLabel = "Open slip",
                        ) {
                            SlipTitle(i.task.title, maxLines = 2)
                            o.completedAt?.let { FieldRow("Done", it.atZone(zone).format(filedFmt)) }
                            FieldRow("Done by", if (o.assignee == Assignee.AI) "Forwarded – see Receipts" else "You")
                        }
                    }
                    item(key = "f-note") { MonoText("Showing the last 14 days. Older history stays on each task.") }
                }
            }

            Drawer.RECEIPTS -> {
                if (closedJobs.isEmpty()) item(key = "e-rec") {
                    EmptyState("No receipts", "When forwarded work comes back, its receipt is kept here with the evidence for what was done.", icon = RelayIcons.Receipt)
                }
                items(closedJobs, key = { "r-" + it.id }) { j ->
                    val r = j.result
                    Column(Modifier.animateItem(), verticalArrangement = Arrangement.spacedBy(Grid.x1)) {
                        if (r != null) ConfirmationReceipt(
                            title = j.taskTitle, summary = r.summary, verified = r.verified, evidence = r.evidence,
                            issued = trackTime(j.updatedAtEpochMs, zone), ref = j.receiptRef(), statusNote = r.statusNote,
                        ) else DispatchSlip(
                            kind = "Closed dispatch", ref = j.ref(), tone = stateTone(j),
                            status = { StatusTag(stateLabel(j.state), stateTone(j)) },
                        ) {
                            SlipTitle(j.taskTitle, maxLines = 2)
                            j.failure?.let { Text(tr(it), style = Relay.type.bodySmall, color = Relay.colors.ink) }
                            FieldRow("Closed", trackTime(j.updatedAtEpochMs, zone))
                        }
                        val provider = settings.providers.firstOrNull { it.id == j.providerId }?.displayName
                        RelayButton("Tracking" + (provider?.let { " · $it" } ?: ""), { nav.navigate(Dest.job(j.id)) }, kind = ButtonKind.QUIET, icon = RelayIcons.Dispatch)
                    }
                }
            }

            Drawer.TRANSCRIPTS -> {
                if (captures.isEmpty()) item(key = "e-tr") {
                    EmptyState("No transcripts", "What you dictate is kept here word for word, next to the slips it became.", icon = RelayIcons.Transcript)
                }
                items(captures, key = { "t-" + it.id }) { c ->
                    TranscriptSlip(c, expanded[c.id] == true, zone, Modifier.animateItem()) { expanded[c.id] = expanded[c.id] != true }
                }
            }
        }
    }
}

@Composable
private fun TranscriptSlip(c: CaptureEntity, open: Boolean, zone: ZoneId, modifier: Modifier, onToggle: () -> Unit) {
    val text = c.editedTranscript ?: c.transcript
    val graph = LocalGraph.current
    val count by produceState<Int?>(null, c.id) { value = graph.tasks.taskCountFor(c.id) }
    DispatchSlip(
        kind = "Incoming dispatch", ref = refNumber('C', c.id), modifier = modifier,
        onClick = onToggle, onClickLabel = if (open) "Collapse transcript" else "Show full transcript",
    ) {
        MonoText(Instant.ofEpochMilli(c.createdAt).atZone(zone).format(filedFmt) + " · " + (c.sttEngine ?: "typed"))
        Text(raw(text), style = Relay.type.body, color = Relay.colors.ink, maxLines = if (open) Int.MAX_VALUE else 3)
        if (open) {
            if (c.editedTranscript != null && c.editedTranscript != c.transcript) {
                SectionHeader("As heard")
                SelectionContainer { Text(raw(c.transcript), style = Relay.type.bodySmall, color = Relay.colors.inkMuted) }
            }
            FieldRow("Read by", c.extractor)
            count?.let { FieldRow("Became", if (it == 1) "1 slip" else "$it slips") }
        }
    }
}

/** A row of mutually exclusive drawers: a radio group with 48dp targets, not decorative tabs. */
@Composable
private fun DrawerSelector(selected: Drawer, onSelect: (Drawer) -> Unit) {
    val c = Relay.colors
    Row(Modifier.fillMaxWidth().border(1.dp, c.edge, Radii.control).selectableGroup()) {
        Drawer.entries.forEach { d ->
            val on = d == selected
            Box(
                Modifier.weight(1f).heightIn(min = Grid.touch)
                    .then(if (on) Modifier.background(c.ink) else Modifier)
                    .selectable(on, role = Role.Tab, onClick = { onSelect(d) }),
                contentAlignment = Alignment.Center,
            ) { MonoLabel(d.label, color = if (on) c.paper else c.ink) }
        }
    }
}
