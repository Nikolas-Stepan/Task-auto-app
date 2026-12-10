package app.spillway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.agent.JobState
import app.spillway.core.model.Assignee
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.isRedelivered
import app.spillway.core.reminder.TaskView
import app.spillway.data.TaskItem
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.DestinationHeader
import app.spillway.design.components.EmptyState
import app.spillway.design.components.Notice
import app.spillway.design.components.RelayButton
import app.spillway.design.components.RelayIconButton
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.Tone
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Where a slip sits on the Desk. Each occurrence is in at most one section. */
private enum class DeskSection(val title: String) { REDELIVERED("Redelivered"), IN_HAND("In hand"), TODAY("Today") }

private fun deskSection(i: TaskItem): DeskSection? {
    val o = i.occurrence
    return when {
        o.status == OccurrenceStatus.IN_PROGRESS -> DeskSection.IN_HAND
        o.isRedelivered -> DeskSection.REDELIVERED
        i.view == TaskView.TODAY && o.assignee == Assignee.USER -> DeskSection.TODAY
        else -> null
    }
}

/**
 * Desk: today's work. Redelivered slips (reminders that have fired and are waiting), work in hand, and
 * the rest of today. Forwarded and finished slips leave the desk with a stamp.
 */
@Composable
fun DeskScreen(nav: NavController) {
    val graph = LocalGraph.current
    val shell = LocalShell.current
    val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
    val jobs by remember { graph.agentJobs.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val haptics = Relay.haptics
    val reduced = Relay.motion.reduced
    val actions = remember(haptics, reduced) { DeskActions(scope, snackbar, graph, haptics, reduced) }
    var delegating by remember { mutableStateOf<TaskItem?>(null) }
    val now = Instant.now(); val zone = ZoneId.systemDefault()

    // withGhosts returns every live slip; only those with a desk section belong here.
    val shown = withGhosts(items, actions.ghosts) { deskSection(it) != null }.filter { deskSection(it) != null }
    val upNext = items.filter {
        deskSection(it) == null && it.occurrence.status == OccurrenceStatus.OPEN && it.occurrence.assignee == Assignee.USER &&
            (it.view == TaskView.UPCOMING || it.view == TaskView.RECURRING)
    }.sortedBy { it.occurrence.nextReminderAt ?: it.dueAt ?: Instant.MAX }
    val later = upNext.size
    val bySection = shown.groupBy { deskSection(it) }
    val needsYou = jobs.count { it.state == JobState.NEEDS_INPUT }
    val openCount = shown.count { deskSection(it) != DeskSection.IN_HAND }
    val inHand = bySection[DeskSection.IN_HAND].orEmpty().size

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Grid.gutter, end = Grid.gutter, bottom = Grid.x16), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
            item(key = "header") {
                DestinationHeader(
                    "Desk",
                    LocalDate.now(zone).format(DateTimeFormatter.ofPattern("EEE d MMM", app.spillway.data.Format.locale)).uppercase() + if (shown.isEmpty() && later > 0) " · $later COMING UP" else " · $openCount OPEN · $inHand IN HAND",
                ) { RelayIconButton(RelayIcons.Settings, "Settings", { nav.navigate("settings") }) }
            }
            if (needsYou > 0) item(key = "needs-you") {
                Notice(
                    if (needsYou == 1) "A forwarded dispatch is waiting for your answer or authorisation." else "$needsYou forwarded dispatches are waiting for your answer or authorisation.",
                    tone = Tone.SIGNAL, title = "Needs you",
                    action = { RelayButton("Open Dispatch", { nav.goPrimary(Dest.DISPATCH) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Dispatch) },
                )
            }
            if (shown.isEmpty()) item(key = "empty") {
                // Freshly filed slips are mostly for later; showing the next few below means filing never looks lost.
                if (later > 0) Notice(
                    "Nothing is due today. These are next – you can still do them now.", title = "Coming up",
                    action = if (later > 3) ({ RelayButton("See all $later in Schedule", { nav.goPrimary(Dest.SCHEDULE) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Schedule) }) else null,
                ) else EmptyState(
                    "Nothing on the desk",
                    "When something is on your mind, press the yellow key and talk. Slips appear here when they're due today.",
                )
            }
            if (shown.isEmpty()) slipSection("Next", upNext.take(3), now, zone, actions, nav) { delegating = it }
            DeskSection.entries.forEach { section ->
                val list = bySection[section].orEmpty().let { l ->
                    when (section) {
                        DeskSection.REDELIVERED -> l.sortedBy { it.occurrence.lastRemindedAt }
                        DeskSection.IN_HAND -> l.sortedBy { it.occurrence.startedAt }
                        DeskSection.TODAY -> l.sortedWith(compareBy<TaskItem>({ it.dueAt ?: Instant.MAX }, { it.occurrence.nextReminderAt ?: Instant.MAX }))
                    }
                }
                slipSection(section.title, list, now, zone, actions, nav) { delegating = it }
            }
            // The next few stay in sight under today's slips, so deferring one never seems to hide the rest.
            if (shown.isNotEmpty()) {
                val onDesk = shown.map { it.occurrence.id }.toSet()
                slipSection("Coming up", upNext.filter { it.occurrence.id !in onDesk }.take(3), now, zone, actions, nav) { delegating = it }
            }
        }
        RelaySnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    delegating?.let { item ->
        DelegateSheet(item, onDismiss = { delegating = null }, onStarted = { _ ->
            delegating = null
            actions.forwarded(item)
            shell.forwarded()
        }, nav = nav)
    }
}

private fun LazyListScope.slipSection(
    title: String, list: List<TaskItem>, now: Instant, zone: ZoneId, actions: DeskActions, nav: NavController, onForward: (TaskItem) -> Unit,
) {
    if (list.isEmpty()) return
    item(key = "h-$title") { SectionHeader(title, Modifier.animateItem(), count = list.size) }
    items(list, key = { it.occurrence.id }) { item ->
        TaskSlip(
            item, now, zone, actions.stamps[item.occurrence.id],
            onOpen = { nav.navigate(Dest.occurrence(item.occurrence.id)) },
            modifier = Modifier.animateItem(),
            actions = actions,
            onForward = { onForward(item) },
        )
    }
}
