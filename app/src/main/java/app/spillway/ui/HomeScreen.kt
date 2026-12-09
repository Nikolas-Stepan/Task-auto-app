package app.spillway.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FastForward
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.model.Assignee
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.reminder.TaskView
import app.spillway.data.Format
import app.spillway.data.TaskAction
import app.spillway.data.TaskItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private val tabs = listOf(
    TaskView.TODAY to "Today", TaskView.UPCOMING to "Upcoming", TaskView.RECURRING to "Recurring",
    TaskView.IN_PROGRESS to "In progress", TaskView.AI_JOBS to "AI jobs", TaskView.COMPLETED to "Completed",
)

/** Runs an action and offers Undo in a snackbar. */
class Actions(private val scope: CoroutineScope, private val snackbar: SnackbarHostState, private val graph: app.spillway.AppGraph) {
    fun run(item: TaskItem, action: TaskAction) {
        scope.launch {
            val r = graph.tasks.act(item.occurrence.id, action) ?: return@launch
            if (graph.settings.current.haptics) graph.haptics.confirm()
            graph.notifier.cancelTask(item.occurrence.id)
            val undo = r.undo ?: run { snackbar.showSnackbar(r.message, duration = SnackbarDuration.Short); return@launch }
            val res = snackbar.showSnackbar(r.message, actionLabel = "Undo", duration = SnackbarDuration.Long)
            if (res == SnackbarResult.ActionPerformed) graph.tasks.act(item.occurrence.id, undo)
        }
    }
}

@Composable
fun HomeScreen(nav: NavController) {
    val graph = LocalGraph.current
    val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(0) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val actions = remember { Actions(scope, snackbar, graph) }
    var delegating by remember { mutableStateOf<TaskItem?>(null) }
    val now = Instant.now(); val zone = ZoneId.systemDefault()
    val dueCount = items.count { it.occurrence.status == OccurrenceStatus.OPEN && it.occurrence.lastRemindedAt != null && it.occurrence.assignee == Assignee.USER }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Spillway") },
                actions = {
                    if (dueCount > 0) TextButton(onClick = { nav.navigate("queue") }) {
                        Icon(Icons.Outlined.NotificationsActive, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("$dueCount waiting")
                    }
                    IconButton(onClick = { nav.navigate("jobs") }) { Icon(Icons.Outlined.SmartToy, "AI jobs") }
                    IconButton(onClick = { nav.navigate("settings") }) { Icon(Icons.Outlined.Settings, "Settings") }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { nav.navigate("capture?auto=true") },
                icon = { Icon(Icons.Outlined.Mic, null) },
                text = { Text("Capture") },
                modifier = Modifier.height(64.dp),
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 12.dp) {
                tabs.forEachIndexed { i, (view, label) ->
                    val n = items.count { it.view == view }
                    Tab(selected = tab == i, onClick = { tab = i }, text = { Text(if (n > 0 && view != TaskView.COMPLETED) "$label · $n" else label) })
                }
            }
            val view = tabs[tab].first
            val list = items.filter { it.view == view }.let { l ->
                when (view) {
                    TaskView.COMPLETED -> l.sortedByDescending { it.occurrence.completedAt }
                    else -> l.sortedWith(compareBy<TaskItem>({ it.dueAt ?: Instant.MAX }, { it.occurrence.nextReminderAt ?: Instant.MAX }))
                }
            }
            if (list.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Note(when (view) {
                        TaskView.TODAY -> "Nothing for today. When something's on your mind, tap Capture and just talk."
                        TaskView.UPCOMING -> "Nothing scheduled ahead."
                        TaskView.RECURRING -> "No repeating tasks yet."
                        TaskView.IN_PROGRESS -> "Swipe a card right (or tap \"Now\") when you start something."
                        TaskView.AI_JOBS -> "Tasks you hand to an AI show up here."
                        TaskView.COMPLETED -> "Finished tasks from the last two weeks appear here."
                    })
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(list, key = { it.occurrence.id }) { item ->
                        TaskCard(item, now, zone, settings.haptics, actions, onOpen = { nav.navigate("occ/${item.occurrence.id}") }, onAi = { delegating = item })
                    }
                }
            }
        }
    }
    delegating?.let { DelegateSheet(it, onDismiss = { delegating = null }, onStarted = { jobId -> delegating = null; nav.navigate("job/$jobId") }, nav = nav) }
}

@Composable
fun TaskCard(item: TaskItem, now: Instant, zone: ZoneId, haptics: Boolean, actions: Actions, onOpen: () -> Unit, onAi: () -> Unit) {
    val o = item.occurrence; val t = item.task
    val active = o.status == OccurrenceStatus.OPEN || o.status == OccurrenceStatus.IN_PROGRESS
    SwipeableCard(
        enabled = o.status == OccurrenceStatus.OPEN, haptics = haptics,
        onRight = { actions.run(item, TaskAction.Start) }, onLeft = { actions.run(item, TaskAction.Later) },
    ) {
        Surface(Modifier.fillMaxWidth().clickable(onClick = onOpen), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface, tonalElevation = 1.dp) {
            Column(Modifier.padding(16.dp)) {
                Text(t.title, style = MaterialTheme.typography.titleMedium)
                val meta = cardMeta(item, now, zone)
                if (meta.isNotEmpty()) Note(meta.joinToString("\n"), Modifier.padding(top = 4.dp))
                if (t.clarifications.any { it.answer == null }) {
                    Note("Open question: " + t.clarifications.first { it.answer == null }.question, Modifier.padding(top = 4.dp), MaterialTheme.colorScheme.tertiary)
                }
                if (active) FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (o.status == OccurrenceStatus.OPEN) {
                        FilledTonalButton(onClick = { actions.run(item, TaskAction.Start) }) { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.size(4.dp)); Text("Now") }
                        OutlinedButton(onClick = { actions.run(item, TaskAction.Later) }) { Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp)); Spacer(Modifier.size(4.dp)); Text("Later") }
                        OutlinedButton(onClick = { actions.run(item, TaskAction.SkipAhead()) }) { Icon(Icons.Outlined.FastForward, null, Modifier.size(18.dp)); Spacer(Modifier.size(4.dp)); Text("Skip ahead") }
                        OutlinedButton(onClick = onAi) { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.size(4.dp)); Text("Do with AI") }
                    }
                    FilledTonalButton(onClick = { actions.run(item, TaskAction.Done) }) { Icon(Icons.Outlined.Check, null, Modifier.size(18.dp)); Spacer(Modifier.size(4.dp)); Text("Done") }
                    if (o.status == OccurrenceStatus.IN_PROGRESS) OutlinedButton(onClick = { actions.run(item, TaskAction.Later) }) { Text("Not now") }
                }
                if (o.status == OccurrenceStatus.AI_WORKING) AssistChip(onClick = onOpen, label = { Text("AI is working – reminders paused") }, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

fun cardMeta(item: TaskItem, now: Instant, zone: ZoneId): List<String> {
    val o = item.occurrence; val t = item.task
    val today = LocalDate.now(zone)
    return buildList {
        t.deadline?.let { add("Due " + Format.deadline(it.value, today)) }
        when {
            o.status == OccurrenceStatus.AI_WORKING -> add("Assigned to AI")
            o.status == OccurrenceStatus.DONE -> o.completedAt?.let { add("Done " + Format.whenShort(it, now, zone)) }
            o.nextReminderAt != null -> add("Next reminder " + Format.whenShort(o.nextReminderAt!!, now, zone) + if (o.nextReminderIsOverride) " (set by you)" else "")
        }
        t.recurrence?.let { add("Repeats " + Format.recurrence(it.value)) }
        val moved = buildList {
            if (o.snoozeCount > 0) add("later ×${o.snoozeCount}")
            if (o.skipAheadCount > 0) add("skipped ahead ×${o.skipAheadCount}")
        }
        if (moved.isNotEmpty()) add(moved.joinToString(" · ").replaceFirstChar { it.uppercase() })
        o.firstReminderAt?.takeIf { o.reminderCount > 0 && !it.isAfter(now) }?.let { add("First reminder ${Format.since(it, now)} ago") }
        if (o.status == OccurrenceStatus.IN_PROGRESS) o.startedAt?.let { add("Started ${Format.since(it, now)} ago") }
    }
}

@Composable
fun QueueScreen(nav: NavController) {
    val graph = LocalGraph.current
    val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val actions = remember { Actions(scope, snackbar, graph) }
    var delegating by remember { mutableStateOf<TaskItem?>(null) }
    val queue = items.filter { it.occurrence.status == OccurrenceStatus.OPEN && it.occurrence.lastRemindedAt != null && it.occurrence.assignee == Assignee.USER }
        .sortedBy { it.occurrence.lastRemindedAt }
    val now = Instant.now(); val zone = ZoneId.systemDefault()
    Scaffold(topBar = { BackBar("Waiting for you", nav) }, snackbarHost = { SnackbarHost(snackbar) }) { pad ->
        if (queue.isEmpty()) Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Note("All caught up.") }
        else LazyColumn(Modifier.padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Note("One at a time is fine. Each card has Now, Later, Skip ahead, AI and Done.") }
            items(queue, key = { it.occurrence.id }) { item ->
                TaskCard(item, now, zone, settings.haptics, actions, onOpen = { nav.navigate("occ/${item.occurrence.id}") }, onAi = { delegating = item })
            }
        }
    }
    delegating?.let { DelegateSheet(it, onDismiss = { delegating = null }, onStarted = { jobId -> delegating = null; nav.navigate("job/$jobId") }, nav = nav) }
}
