package app.spillway.ui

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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.model.EventType
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.TaskEvent
import app.spillway.core.model.isTerminal
import app.spillway.core.reminder.SkipTarget
import app.spillway.data.Format
import app.spillway.data.TaskAction
import app.spillway.data.TaskItem
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Opened from a card or a notification. Shows everything about one occurrence and its task. */
@Composable
fun TaskDetailScreen(nav: NavController, occurrenceId: String) {
    val graph = LocalGraph.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val actions = remember { Actions(scope, snackbar, graph) }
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

    Scaffold(topBar = { BackBar(task?.title ?: "Task", nav) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        if (task == null || occ == null) {
            Note(if (initial == null) "Loading…" else "This task no longer exists.", Modifier.padding(pad).padding(24.dp))
            return@Scaffold
        }
        val item = TaskItem(task, occ, null, null)
        LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(task.title, style = MaterialTheme.typography.headlineSmall)
                    task.notes?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Note(statusLine(occ.status))
                    cardMeta(item, now, zone).forEach { Note(it) }
                    Note("Reminders " + Format.interval(task.reminder.interval) + if (task.reminder.respectQuietHours) ", waking hours only" else "")
                    Note("Assigned to " + if (occ.assignee == app.spillway.core.model.Assignee.AI) "AI" else "you")
                    if (occ.id != openOcc?.id && openOcc != null) TextButton(onClick = { nav.navigate("occ/${openOcc.id}") }) { Text("Open the current occurrence") }
                }
            }
            if (!occ.status.isTerminal && occ.status != OccurrenceStatus.AI_WORKING) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (occ.status == OccurrenceStatus.OPEN) FilledTonalButton(onClick = { actions.run(item, TaskAction.Start) }) { Text("I'll do it now") }
                    FilledTonalButton(onClick = { actions.run(item, TaskAction.Done) }) { Text("Done") }
                    OutlinedButton(onClick = { actions.run(item, TaskAction.Later) }) { Text("Later") }
                    androidx.compose.foundation.layout.Box {
                        OutlinedButton(onClick = { skipMenu = true }) { Text("Skip ahead…") }
                        DropdownMenu(skipMenu, { skipMenu = false }) {
                            DropdownMenuItem({ Text("Default (" + skipLabel(settings.reminders.skipAhead.targetFor(task.reminder.interval)) + ")") }, { skipMenu = false; actions.run(item, TaskAction.SkipAhead()) })
                            listOf(SkipTarget.Hours(3), SkipTarget.TomorrowMorning, SkipTarget.Days(3), SkipTarget.Days(7)).forEach { t ->
                                DropdownMenuItem({ Text(skipLabel(t)) }, { skipMenu = false; actions.run(item, TaskAction.SkipAhead(t)) })
                            }
                        }
                    }
                    OutlinedButton(onClick = { overrideOpen = true }) { Text("Remind me at…") }
                    if (occ.status == OccurrenceStatus.OPEN) OutlinedButton(onClick = { delegating = item }) { Text("Do with AI") }
                }
                Note("Later and Skip ahead move only the next reminder. The deadline never changes unless you edit it.", Modifier.padding(top = 4.dp))
            }
            if (occ.status == OccurrenceStatus.AI_WORKING) item {
                Note("AI is working on this – reminders are paused until it finishes or needs you.")
                occ.activeJobId?.let { id -> Button(onClick = { nav.navigate("job/$id") }) { Text("Open AI job") } }
            }

            item { SectionTitle("Details") }
            item {
                val e = editing
                if (e == null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { editing = task.fields() }) { Text("Edit") }
                        OutlinedButton(onClick = { confirmArchive = true }) { Text("Remove task") }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TaskFieldsEditor(e, onChange = { editing = it }) { task.reminder }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                val updated = task.withFields(e)
                                scope.launch {
                                    if (updated.reminder != task.reminder) openOcc?.let { graph.tasks.act(it.id, TaskAction.ChangeInterval(updated.reminder)) }
                                    graph.tasks.updateTask(updated)
                                    editing = null
                                }
                            }, enabled = e.title.isNotBlank()) { Text("Save changes") }
                            TextButton(onClick = { editing = null }) { Text("Cancel") }
                        }
                    }
                }
            }

            transcript?.let { t ->
                item { SectionTitle("What you said") }
                item { Text("“$t”", style = MaterialTheme.typography.bodyMedium) }
            }

            item { SectionTitle("History") }
            item {
                val o = openOcc ?: occ
                Note("Later: ${o.snoozeCount} · Skip ahead: ${o.skipAheadCount} · Reminders sent: ${o.reminderCount}")
            }
            if (history.isEmpty()) item { Note("Nothing yet.") }
            items(history.sortedByDescending { it.at }, key = { it.id }) { ev -> HistoryRow(ev, now, zone) }
        }
    }

    if (overrideOpen && occ != null) {
        val next = occ.nextReminderAt?.atZone(ZoneId.systemDefault())
        PickDateTime(next?.toLocalDate(), next?.toLocalTime(), onDismiss = { overrideOpen = false }) { d, t ->
            overrideOpen = false
            val at = ZonedDateTime.of(d, t, ZoneId.systemDefault()).toInstant()
            actions.run(TaskItem(task!!, occ, null, null), TaskAction.OverrideNext(at))
        }
    }
    if (confirmArchive && task != null) AlertDialog(
        onDismissRequest = { confirmArchive = false },
        title = { Text("Remove this task?") },
        text = { Text("Reminders stop and it leaves your lists. Its history is kept.") },
        confirmButton = { TextButton(onClick = { confirmArchive = false; scope.launch { graph.tasks.archiveTask(task.id); nav.popBackStack() } }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = { confirmArchive = false }) { Text("Keep") } },
    )
    delegating?.let { DelegateSheet(it, onDismiss = { delegating = null }, onStarted = { jobId -> delegating = null; nav.navigate("job/$jobId") }, nav = nav) }
    LaunchedEffect(Unit) { graph.notifier.cancelTask(occurrenceId) }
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
private fun HistoryRow(ev: TaskEvent, now: Instant, zone: ZoneId) {
    val label = when (ev.type) {
        EventType.CREATED -> "Created"
        EventType.REMINDED -> "Reminded"
        EventType.SNOOZED -> "Later"
        EventType.SKIPPED_AHEAD -> "Skipped ahead"
        EventType.OVERRIDE_SET -> "Next reminder set by you"
        EventType.STARTED -> "Started"
        EventType.COMPLETED -> "Done"
        EventType.REOPENED -> "Reopened"
        EventType.MISSED -> "Passed without being done"
        EventType.CANCELLED -> "Removed"
        EventType.UNDONE -> "Undone"
        EventType.DELEGATED_TO_AI -> "Handed to AI"
        EventType.AI_NEEDS_INPUT -> "AI needs your input"
        EventType.AI_FAILED -> "AI couldn't finish"
        EventType.AI_COMPLETED -> "AI finished (verified)"
        EventType.AI_CANCELLED -> "AI job cancelled"
        EventType.EDITED -> "Edited"
        EventType.REMINDER_INTERVAL_CHANGED -> "Reminder frequency changed"
        EventType.DEFERRED_BY_QUIET_HOURS -> "Held until waking hours"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label + " · " + Format.whenShort(ev.at, now, zone), style = MaterialTheme.typography.bodyMedium)
        val extra = listOfNotNull(ev.detail, ev.newReminderAt?.let { "next reminder " + Format.whenShort(it, now, zone) }).joinToString(" · ")
        if (extra.isNotEmpty()) Note(extra)
    }
}
