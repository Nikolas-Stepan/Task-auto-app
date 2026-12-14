package app.spillway.ui

import app.spillway.design.tr
import app.spillway.data.shownTitle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.spillway.AppGraph
import app.spillway.core.model.Assignee
import app.spillway.core.model.OccurrenceStatus
import app.spillway.data.Format
import app.spillway.data.TaskAction
import app.spillway.data.TaskItem
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.ConfirmationStamp
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.FieldRow
import app.spillway.design.components.Notice
import app.spillway.design.components.Origin
import app.spillway.design.components.RelayButton
import app.spillway.design.components.RelayIconButton
import app.spillway.design.components.SlipActions
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.StatusTag
import app.spillway.design.components.SwipeAction
import app.spillway.design.components.SwipeSlip
import app.spillway.design.components.Tone
import app.spillway.design.components.refNumber
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.RelayHaptics
import app.spillway.core.reminder.SkipTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A stamp shown on a slip for a moment after an action. */
data class SlipStamp(val text: String, val tone: Tone)

fun TaskItem.ref() = refNumber('D', occurrence.id)

private fun ordinal(n: Int) = n.toString() + when { n % 100 in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

/**
 * Runs task actions so the result is visible before the list rearranges: a slip that leaves (done,
 * forwarded) is stamped and kept on screen for a moment as a "ghost", a deferred slip carries its
 * redelivery stamp while it slides to its new place in the queue. Every action offers Undo.
 */
@Stable
class DeskActions(
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val graph: AppGraph,
    private val haptics: RelayHaptics,
    private val reduced: Boolean,
) {
    /** Stamps currently shown, by occurrence id. */
    val stamps = mutableStateMapOf<String, SlipStamp>()
    /** Slips that have left their list but are still shown (with their stamp) until the stamp has been seen. */
    val ghosts = mutableStateMapOf<String, TaskItem>()

    private val landMs get() = if (reduced) 0L else 450L
    private val holdMs get() = if (reduced) 700L else 650L

    fun done(item: TaskItem) = leave(item, SlipStamp("Done", Tone.COMPLETION), TaskAction.Done)

    fun later(item: TaskItem) = moveInQueue(item, TaskAction.Later)
    fun skipAhead(item: TaskItem, target: SkipTarget? = null) = moveInQueue(item, TaskAction.SkipAhead(target))
    /** An explicit "remind me at" – also a deferral, so it carries the redelivery stamp. */
    fun remindAt(item: TaskItem, at: Instant) = moveInQueue(item, TaskAction.OverrideNext(at))
    fun start(item: TaskItem) = plain(item, TaskAction.Start)

    /** Called after a job has been created for the slip: it is stamped and leaves for Dispatch. */
    fun forwarded(item: TaskItem) {
        val id = item.occurrence.id
        ghosts[id] = item
        stamps[id] = SlipStamp("Forwarded", Tone.DELEGATION)
        haptics.confirm()
        scope.launch { delay(landMs + holdMs); clear(id) }
    }

    private fun leave(item: TaskItem, stamp: SlipStamp, action: TaskAction) {
        val id = item.occurrence.id
        ghosts[id] = item
        stamps[id] = stamp
        scope.launch {
            val r = graph.tasks.act(id, action, item.occurrence.version)
            if (r == null) { clear(id); haptics.reject(); snackbar.showSnackbar("That slip changed meanwhile – nothing was done."); return@launch }
            haptics.confirm()
            graph.notifier.cancelTask(id)
            launch { delay(holdMs); clear(id) }
            offerUndo(id, r.message, r.undo)
        }
    }

    private fun moveInQueue(item: TaskItem, action: TaskAction) {
        val id = item.occurrence.id
        scope.launch {
            val r = graph.tasks.act(id, action, item.occurrence.version)
            if (r == null) { haptics.reject(); return@launch }
            haptics.tick()
            graph.notifier.cancelTask(id)
            val at = r.occurrence.nextReminderAt
            ghosts[id] = item.copy(occurrence = r.occurrence)
            stamps[id] = SlipStamp(if (at != null) "Redeliver " + Format.whenShort(at, Instant.now(), ZoneId.systemDefault()) else "Deferred", Tone.DEFERRED)
            launch { delay(landMs + holdMs + 400); clear(id) }
            offerUndo(id, r.message, r.undo)
        }
    }

    private fun plain(item: TaskItem, action: TaskAction) {
        scope.launch {
            val r = graph.tasks.act(item.occurrence.id, action, item.occurrence.version) ?: run { haptics.reject(); return@launch }
            haptics.confirm()
            graph.notifier.cancelTask(item.occurrence.id)
            offerUndo(item.occurrence.id, r.message, r.undo)
        }
    }

    private fun clear(id: String) { stamps.remove(id); ghosts.remove(id) }

    private suspend fun offerUndo(id: String, message: String, undo: TaskAction.Undo?) {
        if (undo == null) { snackbar.showSnackbar(message, duration = SnackbarDuration.Short); return }
        snackbar.currentSnackbarData?.dismiss()
        val res = snackbar.showSnackbar(tr(message), actionLabel = tr("Undo"), duration = SnackbarDuration.Long)
        if (res == SnackbarResult.ActionPerformed) { clear(id); graph.tasks.act(id, undo) }
    }
}

/**
 * Merges live items with ghosts (slips that just left) so they stay in place while their stamp shows.
 * Keep the original section visible even when the completed occurrence remains in the history query.
 */
fun withGhosts(live: List<TaskItem>, ghosts: Map<String, TaskItem>, belongs: (TaskItem) -> Boolean): List<TaskItem> {
    return live.filter { it.occurrence.id !in ghosts } + ghosts.values.filter(belongs)
}

/** The fields of a task slip. Deadline, reminder, recurrence and owner are always separate, labelled lines. */
@Composable
fun TaskSlipFields(item: TaskItem, now: Instant, zone: ZoneId, compact: Boolean = false) {
    val o = item.occurrence; val t = item.task
    val today = LocalDate.now(zone)
    t.deadline?.let { FieldRow("Due", Format.deadline(it.value, today).replaceFirstChar { c -> c.uppercase() }, origin = it.provenance.origin()) }
    when {
        o.status == OccurrenceStatus.AI_WORKING || o.assignee == Assignee.AI -> FieldRow("Reminds", "Paused while forwarded")
        o.status == OccurrenceStatus.DONE -> o.completedAt?.let { FieldRow("Done", Format.whenShort(it, now, zone).replaceFirstChar { c -> c.uppercase() }) }
        o.status == OccurrenceStatus.IN_PROGRESS -> {
            o.startedAt?.let { FieldRow("Started", "${Format.since(it, now)} ago") }
            o.nextReminderAt?.let { FieldRow("Reminds", "Check-in " + Format.whenShort(it, now, zone), origin = if (o.nextReminderIsOverride) Origin.SET_BY_YOU else null) }
        }
        o.nextReminderAt != null -> FieldRow(
            "Reminds",
            "Next: " + Format.whenShort(o.nextReminderAt!!, now, zone) + if (compact) "" else " · " + Format.interval(t.reminder.interval),
            origin = if (o.nextReminderIsOverride) Origin.SET_BY_YOU else t.reminder.provenance.origin(),
        )
    }
    t.recurrence?.let { FieldRow("Repeats", Format.recurrence(it.value).replaceFirstChar { c -> c.uppercase() }, origin = it.provenance.origin()) }
    if (o.assignee == Assignee.AI || o.status == OccurrenceStatus.AI_WORKING) FieldRow("Owner", "AI – forwarded", valueColor = Relay.colors.delegation)
    if (!compact) {
        if (t.people.isNotEmpty()) FieldRow("People", t.people.joinToString { it.value }, origin = t.people.first().provenance.origin(), verbatim = true)
        t.purchase?.value?.unitPrice?.let { FieldRow("Amount", it.toString(), origin = t.purchase!!.provenance.origin()) }
        t.clarifications.firstOrNull { it.answer == null }?.let { Notice(it.question, tone = Tone.SIGNAL, title = "Question") }
    }
}

/** The status word for a slip header. Neutral wording – being reminded again is not a failure. */
@Composable
fun TaskStatusTag(item: TaskItem) {
    val o = item.occurrence
    when {
        o.status == OccurrenceStatus.DONE -> StatusTag("Done", Tone.COMPLETION)
        o.status == OccurrenceStatus.AI_WORKING -> StatusTag("Forwarded", Tone.DELEGATION)
        o.status == OccurrenceStatus.IN_PROGRESS -> StatusTag("In hand", Tone.NEUTRAL)
        o.snoozeCount + o.skipAheadCount > 0 -> StatusTag("Deferred ×${o.snoozeCount + o.skipAheadCount}", Tone.DEFERRED)
        o.reminderCount > 0 -> StatusTag(ordinal(o.reminderCount) + " notice", Tone.NEUTRAL)
    }
}

/**
 * A task as a dispatch slip, with optional swipe (start / later) and its button equivalents in the stub.
 * [actions] null → no stub (read-only lists such as Schedule and Archive).
 */
@Composable
fun TaskSlip(
    item: TaskItem,
    now: Instant,
    zone: ZoneId,
    stamp: SlipStamp?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    actions: (DeskActions)? = null,
    onForward: (() -> Unit)? = null,
) {
    val o = item.occurrence
    val open = o.status == OccurrenceStatus.OPEN && o.assignee == Assignee.USER
    val inHand = o.status == OccurrenceStatus.IN_PROGRESS
    val live = stamp == null && actions != null && (open || inHand)
    val slip = @Composable {
        Box {
            DispatchSlip(
                kind = if (item.task.recurrence != null) "Standing order" else "Dispatch slip",
                ref = item.ref(),
                tone = if (o.status == OccurrenceStatus.AI_WORKING || o.assignee == Assignee.AI) Tone.DELEGATION else null,
                status = { TaskStatusTag(item) },
                onClick = onOpen, onClickLabel = "Open slip",
                stub = if (!live) null else ({ SlipStub(item, actions!!, onForward) }),
            ) {
                SlipTitle(item.task.shownTitle)
                TaskSlipFields(item, now, zone, compact)
            }
            if (stamp != null) ConfirmationStamp(stamp.text, Modifier.align(Alignment.TopEnd).padding(top = Grid.x10, end = Grid.x4), stamp.tone)
        }
    }
    if (!live) Box(modifier) { slip() }
    else SwipeSlip(
        start = if (open) SwipeAction("Start now", RelayIcons.Play, Tone.NEUTRAL) { actions!!.start(item) } else null,
        end = SwipeAction(if (inHand) "Not now" else "Later", RelayIcons.Defer, Tone.DEFERRED) { actions!!.later(item) },
        modifier = modifier,
    ) { slip() }
}

@Composable
private fun SlipStub(item: TaskItem, actions: DeskActions, onForward: (() -> Unit)?) {
    val inHand = item.occurrence.status == OccurrenceStatus.IN_PROGRESS
    var menu by remember { mutableStateOf(false) }
    SlipActions {
        RelayButton("Done", { actions.done(item) }, Modifier.weight(1f), ButtonKind.CONFIRM, RelayIcons.Check)
        RelayButton(if (inHand) "Not now" else "Later", { actions.later(item) }, kind = ButtonKind.SECONDARY, icon = RelayIcons.Defer)
        if (onForward != null) RelayIconButton(RelayIcons.Forward, "Forward to AI", onForward, tint = Relay.colors.delegation)
        Box {
            RelayIconButton(RelayIcons.More, "More actions", { menu = true })
            DropdownMenu(menu, { menu = false }) {
                if (!inHand) DropdownMenuItem(text = { Text(tr("Start now")) }, onClick = { menu = false; actions.start(item) })
                DropdownMenuItem(text = { Text(tr("Skip ahead")) }, onClick = { menu = false; actions.skipAhead(item) })
            }
        }
    }
}

