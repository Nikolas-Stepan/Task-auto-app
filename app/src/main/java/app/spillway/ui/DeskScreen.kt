package app.spillway.ui

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.SlipActions
import app.spillway.design.tokens.Radii
import app.spillway.design.tr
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
import app.spillway.design.components.Notice
import app.spillway.design.components.RelayButton
import app.spillway.design.components.RelayIconButton
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.Tone
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
fun DeskScreen(nav: NavController, onExample: (String) -> Unit) {
    val graph = LocalGraph.current
    val shell = LocalShell.current
    val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
    val jobs by remember { graph.agentJobs.observeAll() }.collectAsStateWithLifecycle(emptyList())
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val filed by shell.filingMessage.collectAsStateWithLifecycle()
    LaunchedEffect(filed) {
        filed?.let {
            shell.filingMessage.value = null
            scope.launch { snackbar.showSnackbar(tr(it)) }
        }
    }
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
    val openCount = items.count { deskSection(it)?.let { section -> section != DeskSection.IN_HAND } == true }
    val inHand = items.count { deskSection(it) == DeskSection.IN_HAND }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Grid.gutter, end = Grid.gutter, bottom = Grid.x16), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
            item(key = "header") {
                DestinationHeader(
                    "Desk",
                    LocalDate.now(zone).format(DateTimeFormatter.ofPattern("EEE d MMM", app.spillway.data.Format.locale)).uppercase() + if (shown.isEmpty() && later > 0) " · $later COMING UP" else " · $openCount OPEN · $inHand IN HAND",
                ) {
                    if (items.isNotEmpty()) SearchButton(nav)
                    RelayIconButton(RelayIcons.Settings, "Settings", { nav.navigate("settings") })
                }
            }
            if (items.isNotEmpty()) item(key = "progress") { DeskProgress(items, nav, zone) }
            if (needsYou > 0) item(key = "needs-you") {
                Notice(
                    if (needsYou == 1) "A forwarded dispatch is waiting for your answer or authorisation." else "$needsYou forwarded dispatches are waiting for your answer or authorisation.",
                    tone = Tone.SIGNAL, title = "Needs you",
                    action = { RelayButton("Open Dispatch", { nav.goPrimary(Dest.DISPATCH) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Dispatch) },
                )
            }
            if (shown.isEmpty() && later == 0) item(key = "empty") {
                if (items.isEmpty()) WelcomeSlip(nav, onExample)
                else Notice("No tasks waiting on your desk.", title = "All clear", tone = Tone.NEUTRAL)
            }
            if (shown.isNotEmpty() || later > 0) item(key = "notifications") { ReminderOffer() }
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
            // Always show the first few upcoming slips, even with nothing due today.
            val onDesk = shown.map { it.occurrence.id }.toSet()
            slipSection("Coming up", upNext.filter { it.occurrence.id !in onDesk }.take(3), now, zone, actions, nav) { delegating = it }
            if (later > 3) item(key = "all-upcoming") {
                RelayButton("See all $later in Schedule", { nav.goPrimary(Dest.SCHEDULE) }, Modifier.fillMaxWidth(), kind = ButtonKind.SECONDARY, icon = RelayIcons.Schedule)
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

/** The first screen is usable offline, even if the user never grants a permission. */
@Composable
private fun WelcomeSlip(nav: NavController, onExample: (String) -> Unit) {
    val example = tr("Buy milk, call Sam tomorrow at 6pm, pay rent on Friday")
    val c = Relay.colors
    DispatchSlip(
        kind = "Spillway", tone = Tone.SIGNAL,
        stub = {
            RelayButton("Type a list", { nav.navigate(Dest.capture(false)) }, Modifier.fillMaxWidth(), ButtonKind.SIGNAL, RelayIcons.Keyboard)
            RelayButton("Dictate", { nav.navigate(Dest.capture(true)) }, Modifier.fillMaxWidth(), ButtonKind.SECONDARY, RelayIcons.Mic)
        },
    ) {
        Text(tr("What’s on your mind?"), style = Relay.type.headline, color = c.ink)
        Text(tr("Type or say a few things at once. Check each task before saving it."), style = Relay.type.body, color = c.inkMuted)
        Column(
            Modifier.fillMaxWidth().padding(vertical = Grid.x2).background(c.paper, Radii.control)
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = tr("Try this")) { onExample(example) }.padding(Grid.x3),
            verticalArrangement = Arrangement.spacedBy(Grid.x2),
        ) {
            MonoLabel("Try this")
            Text(example, style = Relay.type.body, color = c.ink)
        }
    }
}

@Composable
private fun DeskProgress(items: List<TaskItem>, nav: NavController, zone: ZoneId) {
    val today = LocalDate.now(zone)
    val done = items.count { it.occurrence.completedAt?.atZone(zone)?.toLocalDate() == today }
    val total = done + items.count { deskSection(it) != null }
    val c = Relay.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Grid.x3)) {
        if (total > 0) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
                MonoLabel("$done / $total · " + tr("Done"))
                Box(Modifier.fillMaxWidth().height(6.dp).background(c.rule, Radii.control)) {
                    Box(Modifier.fillMaxWidth(done.toFloat() / total).height(6.dp).background(c.completion, Radii.control))
                }
            }
        }
        RelayButton("Type a list", { nav.navigate(Dest.capture(false)) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Keyboard)
    }
}

@Composable
private fun ReminderOffer() {
    val context = LocalContext.current
    val graph = LocalGraph.current
    val settings by graph.settings.flow.collectAsStateWithLifecycle()
    var enabled by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        onPauseOrDispose { }
    }
    if (enabled || settings.onboardingDone || Build.VERSION.SDK_INT < 33) return
    fun dismiss() { graph.settings.update { it.copy(onboardingDone = true) } }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { dismiss() }
    Notice(
        "Turn on notifications to get reminders when Spillway is closed.",
        title = "Reminders", tone = Tone.SIGNAL,
        action = {
            SlipActions {
                RelayButton("Enable reminders", { permission.launch(android.Manifest.permission.POST_NOTIFICATIONS) }, icon = RelayIcons.Bell)
                RelayButton("Not now", ::dismiss, kind = ButtonKind.QUIET)
            }
        },
    )
}
