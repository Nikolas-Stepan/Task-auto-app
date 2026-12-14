package app.spillway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.model.Assignee
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.reminder.TaskView
import app.spillway.data.TaskItem
import app.spillway.design.components.DestinationHeader
import app.spillway.design.components.EmptyState
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.SectionHeader
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Schedule sections. Each slip is in exactly one. */
private enum class Lane(val title: String) { UPCOMING("Upcoming"), DEFERRED("Deferred"), STANDING("Standing orders") }

private fun lane(i: TaskItem): Lane? {
    val o = i.occurrence
    if (o.status != OccurrenceStatus.OPEN || o.assignee != Assignee.USER) return null
    if (i.view != TaskView.UPCOMING && i.view != TaskView.RECURRING) return null
    return when {
        o.snoozeCount + o.skipAheadCount > 0 || o.nextReminderIsOverride -> Lane.DEFERRED
        i.task.recurrence != null -> Lane.STANDING
        else -> Lane.UPCOMING
    }
}

/**
 * Schedule: what comes after today. Upcoming slips grouped by day, deferred dispatches (moved by you)
 * and standing orders (recurring tasks), each labelled with its own deadline, reminder and repeat lines.
 */
@Composable
fun ScheduleScreen(nav: NavController) {
    val graph = LocalGraph.current
    val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
    val now = Instant.now(); val zone = ZoneId.systemDefault()
    val byLane = items.groupBy(::lane)
    val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", app.spillway.data.Format.locale)
    // A deadline without a time is due at the END of its day (next midnight): step back so it is listed on its own day.
    fun day(i: TaskItem): LocalDate? = (i.dueAt?.let { due ->
        if (i.task.deadline?.value?.time == null) due.minusSeconds(1) else due
    } ?: i.occurrence.nextReminderAt)?.atZone(zone)?.toLocalDate()
    val order = compareBy<TaskItem>({ it.dueAt ?: it.occurrence.nextReminderAt ?: Instant.MAX }, { it.task.title })

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Grid.gutter, end = Grid.gutter, bottom = Grid.x16), verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
        item(key = "header") {
            DestinationHeader("Schedule", "${byLane[Lane.UPCOMING].orEmpty().size} UPCOMING · ${byLane[Lane.DEFERRED].orEmpty().size} DEFERRED · ${byLane[Lane.STANDING].orEmpty().size} STANDING") { SearchButton(nav) }
        }
        if (byLane.keys.none { it != null }) item(key = "empty") {
            EmptyState("Nothing scheduled ahead", "Slips with a later deadline or reminder, deferred slips and repeating tasks appear here.", icon = RelayIcons.Schedule)
        }

        val upcoming = byLane[Lane.UPCOMING].orEmpty().sortedWith(order)
        if (upcoming.isNotEmpty()) {
            item(key = "h-up") { SectionHeader(Lane.UPCOMING.title, Modifier.animateItem(), count = upcoming.size) }
            upcoming.groupBy(::day).forEach { (d, list) ->
                item(key = "d-$d") { MonoLabel(d?.format(dayFmt) ?: "No date", Modifier.animateItem()) }
                items(list, key = { it.occurrence.id }) { i ->
                    TaskSlip(i, now, zone, null, onOpen = { nav.navigate(Dest.occurrence(i.occurrence.id)) }, modifier = Modifier.animateItem(), compact = true)
                }
            }
        }
        for (l in listOf(Lane.DEFERRED, Lane.STANDING)) {
            val list = byLane[l].orEmpty().sortedWith(order)
            if (list.isEmpty()) continue
            item(key = "h-$l") { SectionHeader(l.title, Modifier.animateItem(), count = list.size) }
            items(list, key = { it.occurrence.id }) { i ->
                TaskSlip(i, now, zone, null, onOpen = { nav.navigate(Dest.occurrence(i.occurrence.id)) }, modifier = Modifier.animateItem(), compact = l != Lane.STANDING)
            }
        }
    }
}
