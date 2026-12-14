package app.spillway.ui

import app.spillway.design.raw
import app.spillway.design.tr
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import app.spillway.data.shownTitle
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextDecoration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.model.Assignee
import app.spillway.core.model.DraftChannel
import app.spillway.core.model.PreparedDraft
import app.spillway.core.model.Task
import app.spillway.core.model.EventType
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.TaskEvent
import app.spillway.core.model.isTerminal
import app.spillway.core.reminder.SkipTarget
import app.spillway.data.Format
import app.spillway.data.TaskAction
import app.spillway.data.TaskItem
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.ConfirmationStamp
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.FieldRow
import app.spillway.design.components.MonoText
import app.spillway.design.components.Notice
import app.spillway.design.components.RelayButton
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.SlipActions
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.Tone
import app.spillway.design.components.TrackEvent
import app.spillway.design.components.TrackRow
import app.spillway.design.components.TrackState
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** One slip in full: every field with its origin, the actions, the original words and the delivery history. */
@Composable
fun TaskDetailScreen(nav: NavController, occurrenceId: String, openIntent: String? = null) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val haptics = Relay.haptics
    val reduced = Relay.motion.reduced
    val actions = remember(haptics, reduced) { DeskActions(scope, snackbar, graph, haptics, reduced) }
    val settings by graph.settings.flow.collectAsStateWithLifecycle()

    val initial by produceState<TaskItem?>(null, occurrenceId) { value = graph.tasks.item(occurrenceId) }
    val taskId = initial?.task?.id
    val live by remember(taskId) { taskId?.let { graph.tasks.observeTask(it) } ?: emptyFlow() }.collectAsStateWithLifecycle(null)
    val history by remember(taskId) { taskId?.let { graph.tasks.observeHistory(it) } ?: emptyFlow() }.collectAsStateWithLifecycle(emptyList())
    val transcript by produceState<String?>(null, initial?.task?.captureId) {
        value = initial?.task?.captureId?.let { graph.tasks.capture(it) }?.let { it.editedTranscript ?: it.transcript }
    }

    var editing by remember { mutableStateOf<TaskFields?>(null) }
    var overrideOpen by remember { mutableStateOf(false) }
    var skipMenu by remember { mutableStateOf(false) }
    var confirmArchive by remember { mutableStateOf(false) }
    var delegating by remember { mutableStateOf<TaskItem?>(null) }

    val task = live?.first ?: initial?.task
    val occ = live?.second?.firstOrNull { it.id == occurrenceId } ?: initial?.occurrence
    // If this occurrence has ended (e.g. a recurring one rolled over), point at the open one.
    val openOcc = live?.second?.firstOrNull { !it.status.isTerminal }
    val now = Instant.now(); val zone = ZoneId.systemDefault()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            BackBar(if (task?.recurrence != null) "Standing order" else "Dispatch slip", nav, ref = occ?.let { refNumberFor(it.id) })
            if (task == null || occ == null) {
                Note(if (initial == null) "Loading…" else "This slip no longer exists.", Modifier.padding(Grid.x6))
                return@Column
            }
            val item = TaskItem(task, occ, null, null)
            val actionable = !occ.status.isTerminal && occ.status != OccurrenceStatus.AI_WORKING
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Grid.gutter, end = Grid.gutter, top = Grid.x2, bottom = Grid.x16), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
                item(key = "slip") {
                    Box {
                        DispatchSlip(
                            kind = statusLine(occ.status), ref = item.ref(),
                            tone = if (occ.status == OccurrenceStatus.AI_WORKING || occ.assignee == Assignee.AI) Tone.DELEGATION else null,
                            status = { TaskStatusTag(item) },
                            stub = if (!actionable) null else ({
                                SlipActions {
                                    RelayButton("Done", { actions.done(item) }, Modifier.weight(1f), ButtonKind.CONFIRM, RelayIcons.Check)
                                    if (occ.status == OccurrenceStatus.OPEN) RelayButton("Start now", { actions.start(item) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Play)
                                    RelayButton(if (occ.status == OccurrenceStatus.IN_PROGRESS) "Not now" else "Later", { actions.later(item) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Defer)
                                    Box {
                                        RelayButton("Skip ahead", { skipMenu = true }, kind = ButtonKind.SECONDARY, icon = RelayIcons.SkipAhead)
                                        DropdownMenu(skipMenu, { skipMenu = false }) {
                                            DropdownMenuItem({ Text(tr("Default (" + skipLabel(settings.reminders.skipAhead.targetFor(task.reminder.interval)) + ")")) }, { skipMenu = false; actions.skipAhead(item) })
                                            listOf(SkipTarget.Hours(3), SkipTarget.TomorrowMorning, SkipTarget.Days(3), SkipTarget.Days(7)).forEach { t ->
                                                DropdownMenuItem({ Text(tr(skipLabel(t))) }, { skipMenu = false; actions.skipAhead(item, t) })
                                            }
                                        }
                                    }
                                    RelayButton("Remind me at…", { overrideOpen = true }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Bell)
                                    if (occ.status == OccurrenceStatus.OPEN) RelayButton("Forward to AI", { delegating = item }, kind = ButtonKind.DELEGATE, icon = RelayIcons.Forward)
                                }
                            }),
                        ) {
                            SlipTitle(task.shownTitle, maxLines = 6)
                            task.notes?.let { Text(raw(it), style = Relay.type.bodySmall, color = Relay.colors.ink) }
                            TaskSlipFields(item, now, zone)
                            FieldRow("Interval", Format.interval(task.reminder.interval).replaceFirstChar { it.uppercase() } + if (task.reminder.respectQuietHours) " · waking hours" else "", origin = task.reminder.provenance.origin())
                            if (occ.assignee == Assignee.USER && occ.status != OccurrenceStatus.AI_WORKING) FieldRow("Owner", "You")
                        }
                        actions.stamps[occ.id]?.let { st -> ConfirmationStamp(st.text, Modifier.align(Alignment.TopEnd).padding(top = Grid.x10, end = Grid.x4), st.tone) }
                    }
                }
                if (actionable) item(key = "rule") { MonoText("Later and Skip ahead move only the next notice. The deadline changes only if you edit it.") }
                if (occ.id != openOcc?.id && openOcc != null) item(key = "current") {
                    RelayButton("Open the current occurrence", { nav.navigate(Dest.occurrence(openOcc.id)) }, kind = ButtonKind.QUIET, icon = RelayIcons.Repeat)
                }
                if (occ.status == OccurrenceStatus.AI_WORKING) item(key = "fwd") {
                    Notice("Notices are paused while the AI works on this, until it finishes or needs you.", tone = Tone.DELEGATION, title = "Forwarded",
                        action = occ.activeJobId?.let { id -> { RelayButton("Open tracking", { nav.navigate(Dest.job(id)) }, kind = ButtonKind.QUIET, icon = RelayIcons.Dispatch) } })
                }

                if (task.checklist.isNotEmpty()) {
                    item(key = "h-list") { SectionHeader("List · ${task.checklist.count { it.done }} of ${task.checklist.size}") }
                    items(task.checklist.size, key = { "chk-$it" }) { i ->
                        val c = task.checklist[i]
                        Row(
                            // One named tick box per row, at full touch height (was an unnamed 45 dp row).
                            Modifier.fillMaxWidth().defaultMinSize(minHeight = Grid.touch).toggleable(c.done, enabled = actionable, role = androidx.compose.ui.semantics.Role.Checkbox) {
                                haptics.tick()
                                scope.launch {
                                    val (msg, done) = graph.tasks.toggleCheck(task.id, i) ?: return@launch
                                    val undo = done?.undo
                                    snackbar.currentSnackbarData?.dismiss()
                                    if (done != null) graph.notifier.cancelTask(done.occurrence.id)
                                    if (undo == null) snackbar.showSnackbar(tr(msg))
                                    else if (snackbar.showSnackbar(tr(msg), actionLabel = tr("Undo"), duration = androidx.compose.material3.SnackbarDuration.Long) == androidx.compose.material3.SnackbarResult.ActionPerformed)
                                        graph.tasks.act(done.occurrence.id, undo)
                                }
                            }.padding(vertical = Grid.x1),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = c.done, onCheckedChange = null, enabled = actionable)
                            Text(
                                c.text, style = Relay.type.body, color = if (c.done) Relay.colors.inkMuted else Relay.colors.ink,
                                textDecoration = if (c.done) TextDecoration.LineThrough else null,
                            )
                        }
                    }
                }
                task.followUpOf?.let {
                    item(key = "followup") { MonoText("A check-back on an earlier slip you marked done.") }
                }
                val pushedBack = occ.snoozeCount + occ.skipAheadCount
                if (actionable && occ.status == OccurrenceStatus.OPEN && (openIntent == "split" || pushedBack >= settings.reminders.stuckAfter)) item(key = "stuck") {
                    Notice(
                        "Pushed back $pushedBack times. Smaller steps are easier to start – or let it go, or let the AI take it.",
                        tone = Tone.DEFERRED, title = "Stuck?",
                        action = {
                            SlipActions {
                                RelayButton("Dictate smaller steps", { nav.navigate(Dest.capture(true)) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Mic)
                                RelayButton("Drop it", {
                                    scope.launch { graph.tasks.act(occ.id, TaskAction.Cancel); nav.popBackStack() }
                                }, kind = ButtonKind.QUIET, icon = RelayIcons.Close)
                                RelayButton("Forward to AI", { delegating = item }, kind = ButtonKind.DELEGATE, icon = RelayIcons.Forward)
                            }
                        },
                    )
                }
                task.preparedDraft?.let { d ->
                    if (actionable) item(key = "draft") { PreparedDraftNotice(task, d, snackbar) }
                }

                item(key = "h-details") { SectionHeader("Details") }
                item(key = "details") {
                    val e = editing
                    if (e == null) {
                        SlipActions {
                            RelayButton("Edit", { editing = task.fields() }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Edit)
                            RelayButton("Remove slip", { confirmArchive = true }, kind = ButtonKind.QUIET, icon = RelayIcons.Close)
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
                            TaskFieldsEditor(e, onChange = { editing = it }) { task.reminder }
                            SlipActions {
                                RelayButton("Save changes", {
                                    val updated = task.withFields(e)
                                    scope.launch {
                                        if (updated.reminder != task.reminder) openOcc?.let { graph.tasks.act(it.id, TaskAction.ChangeInterval(updated.reminder)) }
                                        graph.tasks.updateTask(updated)
                                        editing = null
                                    }
                                }, Modifier.weight(1f), enabled = e.title.isNotBlank())
                                RelayButton("Cancel", { editing = null }, kind = ButtonKind.QUIET)
                            }
                        }
                    }
                }

                transcript?.let { t ->
                    item(key = "h-said") { SectionHeader("What you said") }
                    item(key = "said") { Text(raw("“$t”"), style = Relay.type.body, color = Relay.colors.inkMuted) }
                }

                item(key = "h-history") { SectionHeader("Delivery record") }
                item(key = "counts") {
                    val o = openOcc ?: occ
                    MonoText("NOTICES ${o.reminderCount} · LATER ${o.snoozeCount} · SKIP AHEAD ${o.skipAheadCount}")
                }
                if (history.isEmpty()) item(key = "nohist") { MonoText("Nothing yet.") }
                val sorted = history.sortedByDescending { it.at }
                items(sorted.size, key = { "ev-" + sorted[it].id }) { i -> HistoryRow(sorted[i], now, zone, first = i == 0, last = i == sorted.lastIndex) }
            }
        }
        RelaySnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    if (overrideOpen && occ != null && task != null) {
        val next = occ.nextReminderAt?.atZone(zone)
        PickDateTime(next?.toLocalDate(), next?.toLocalTime(), onDismiss = { overrideOpen = false }) { d, t ->
            overrideOpen = false
            actions.remindAt(TaskItem(task, occ, null, null), ZonedDateTime.of(d, t, zone).toInstant())
        }
    }
    if (confirmArchive && task != null) AlertDialog(
        onDismissRequest = { confirmArchive = false },
        title = { Text(tr("Remove this slip?")) },
        text = { Text(tr("Notices stop and it leaves your lists. Its record is kept.")) },
        confirmButton = { TextButton(onClick = { confirmArchive = false; scope.launch { graph.tasks.archiveTask(task.id); nav.popBackStack() } }) { Text(tr("Remove")) } },
        dismissButton = { TextButton(onClick = { confirmArchive = false }) { Text(tr("Keep")) } },
    )
    delegating?.let { d ->
        DelegateSheet(d, onDismiss = { delegating = null }, onStarted = { jobId -> delegating = null; actions.forwarded(d); nav.navigate(Dest.job(jobId)) }, nav = nav)
    }
    LaunchedEffect(Unit) { graph.notifier.cancelTask(occurrenceId) }
    // From the "Hand to AI" button on a stuck-task notification: open the forward sheet straight away.
    var autoDelegated by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(openIntent, task?.id, occ?.status) {
        if (openIntent == "delegate" && !autoDelegated && task != null && occ?.status == OccurrenceStatus.OPEN) {
            autoDelegated = true; delegating = TaskItem(task, occ, null, null)
        }
    }
}

private fun refNumberFor(occurrenceId: String) = app.spillway.design.components.refNumber('D', occurrenceId)

private fun historyState(t: EventType) = when (t) {
    EventType.COMPLETED -> TrackState.VERIFIED
    EventType.AI_FAILED -> TrackState.FAILED
    EventType.AI_NEEDS_INPUT -> TrackState.AWAITING_YOU
    EventType.CREATED, EventType.EDITED, EventType.STARTED, EventType.SNOOZED, EventType.SKIPPED_AHEAD,
    EventType.OVERRIDE_SET, EventType.UNDONE, EventType.REOPENED, EventType.CANCELLED, EventType.REMINDER_INTERVAL_CHANGED -> TrackState.YOU
    else -> TrackState.NOTE
}

fun skipLabel(t: SkipTarget) = when (t) {
    SkipTarget.TomorrowMorning -> "tomorrow morning"
    is SkipTarget.Hours -> if (t.hours == 1L) "1 hour" else "${t.hours} hours"
    is SkipTarget.Days -> if (t.days == 1L) "1 day" else "${t.days} days"
}

private fun statusLine(s: OccurrenceStatus) = when (s) {
    OccurrenceStatus.OPEN -> "Open"
    OccurrenceStatus.IN_PROGRESS -> "You're on it"
    OccurrenceStatus.AI_WORKING -> "AI is working on it"
    OccurrenceStatus.DONE -> "Done"
    OccurrenceStatus.MISSED -> "This occurrence passed – the next one took over"
    OccurrenceStatus.CANCELLED -> "Removed"
}

@Composable
private fun HistoryRow(ev: TaskEvent, now: Instant, zone: ZoneId, first: Boolean, last: Boolean) {
    val label = when (ev.type) {
        EventType.CREATED -> "Created"
        EventType.REMINDED -> "Notice delivered"
        EventType.SNOOZED -> "Deferred (Later)"
        EventType.SKIPPED_AHEAD -> "Deferred (Skip ahead)"
        EventType.OVERRIDE_SET -> "Next reminder set by you"
        EventType.STARTED -> "Started"
        EventType.COMPLETED -> "Done"
        EventType.REOPENED -> "Reopened"
        EventType.MISSED -> "Passed without being done"
        EventType.CANCELLED -> "Removed"
        EventType.UNDONE -> "Undone"
        EventType.DELEGATED_TO_AI -> "Forwarded to AI"
        EventType.AI_NEEDS_INPUT -> "AI needs your input"
        EventType.AI_FAILED -> "AI couldn't finish"
        EventType.AI_COMPLETED -> "Forwarded work returned"
        EventType.AI_CANCELLED -> "AI job cancelled"
        EventType.EDITED -> "Edited"
        EventType.REMINDER_INTERVAL_CHANGED -> "Reminder frequency changed"
        EventType.DEFERRED_BY_QUIET_HOURS -> if (ev.detail == null) "Held until waking hours" else "Held back"
    }
    val extra = listOfNotNull(ev.detail, ev.newReminderAt?.let { "next notice " + Format.whenShort(it, now, zone) }).joinToString(" · ")
    TrackRow(TrackEvent(Format.whenShort(ev.at, now, zone), label, historyState(ev.type), extra.ifEmpty { null }), first = first, last = last)
}

/**
 * A message the on-device AI wrote in advance. Nothing is sent from here: the buttons open your own
 * Messages/Email app with the words filled in, and you press send there (or don't).
 */
@Composable
private fun PreparedDraftNotice(task: Task, d: PreparedDraft, snackbar: SnackbarHostState) {
    val context = LocalContext.current
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val phone = d.recipient?.takeIf { r -> r.count { it.isDigit() } >= 5 && r.all { it.isDigit() || it in "+ -()" } }?.filter { it.isDigit() || it == '+' }
    val email = d.recipient?.takeIf { Regex("""[^@\s]+@[^@\s]+\.[a-zA-Z]{2,}""").matches(it) }
    fun open() {
        val i = when (d.channel) {
            DraftChannel.SMS -> android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:" + (phone ?: ""))).putExtra("sms_body", d.body)
            DraftChannel.EMAIL -> android.content.Intent(android.content.Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:" + (email ?: "")))
                .putExtra(android.content.Intent.EXTRA_SUBJECT, task.title).putExtra(android.content.Intent.EXTRA_TEXT, d.body)
            DraftChannel.MESSAGE -> android.content.Intent.createChooser(
                android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, d.body), "Send with…",
            )
        }
        runCatching { context.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { scope.launch { snackbar.showSnackbar("No app here can send that – use Copy") } }
    }
    val to = d.recipient?.let { " to $it" } ?: ""
    Notice(
        "“${d.body}”", tone = Tone.DELEGATION, title = "Draft ready$to · written on this phone",
        action = {
            SlipActions {
                RelayButton(if (d.channel == DraftChannel.EMAIL) "Open in Email" else if (d.channel == DraftChannel.SMS) "Open in Messages" else "Send with…", ::open, kind = ButtonKind.SECONDARY, icon = RelayIcons.Forward)
                RelayButton("Copy", {
                    context.getSystemService(android.content.ClipboardManager::class.java)
                        ?.setPrimaryClip(android.content.ClipData.newPlainText("Draft", d.body))
                    scope.launch { snackbar.showSnackbar("Copied") }
                }, kind = ButtonKind.QUIET, icon = RelayIcons.Receipt)
                RelayButton("Discard", { scope.launch { graph.tasks.setPreparedDraft(task.id, null) } }, kind = ButtonKind.QUIET, icon = RelayIcons.Close)
            }
        },
    )
}
