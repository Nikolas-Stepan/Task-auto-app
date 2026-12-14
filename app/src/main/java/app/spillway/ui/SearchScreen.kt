package app.spillway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import app.spillway.core.model.OccurrenceStatus
import app.spillway.core.model.isTerminal
import app.spillway.core.model.matchesSearch
import app.spillway.data.TaskItem
import app.spillway.data.shownTitle
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.MonoText
import app.spillway.design.components.RelayIconButton
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.SlipTitle
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SearchButton(nav: NavController) =
    RelayIconButton(RelayIcons.Search, "Search", { nav.navigate("search") { launchSingleTop = true } })

/** Search every saved slip, including completions outside the Desk's recent history window. */
@Composable
fun SearchScreen(nav: NavController) {
    val graph = LocalGraph.current
    val items by remember { graph.tasks.observeItems(includeHistory = true) }.collectAsStateWithLifecycle(emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { if (query.isBlank()) focus.requestFocus() }
    LaunchedEffect(query) { if (list.firstVisibleItemIndex > 0) list.scrollToItem(0) }
    val matches by produceState<List<TaskItem>>(emptyList(), items, query) {
        value = withContext(Dispatchers.Default) {
            items.filter { it.task.matchesSearch(query) }
                .sortedByDescending { it.occurrence.completedAt ?: it.task.createdAt }
        }
    }

    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()) {
        BackBar("Search", nav)
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = Grid.gutter, vertical = Grid.x2).focusRequester(focus),
            singleLine = true, label = { Text(tr("Search tasks, notes and lists")) },
            trailingIcon = if (query.isEmpty()) null else ({
                RelayIconButton(RelayIcons.Close, "Clear", { query = ""; focus.requestFocus() })
            }),
        )
        LazyColumn(
            state = list, contentPadding = PaddingValues(Grid.gutter),
            verticalArrangement = Arrangement.spacedBy(Grid.x3),
        ) {
            if (matches.isEmpty()) item { MonoText(if (query.isBlank()) "Nothing on the desk" else "No matches") }
            for (filed in listOf(false, true)) {
                val section = matches.filter { it.occurrence.status.isTerminal == filed }
                if (section.isEmpty()) continue
                item { SectionHeader(if (filed) "Filed" else "Open", count = section.size) }
                items(section, key = { it.occurrence.id }) { item ->
                    val o = item.occurrence
                    DispatchSlip(
                        kind = if (o.status == OccurrenceStatus.AI_WORKING) "Forwarded" else "Dispatch slip",
                        ref = item.ref(), status = { TaskStatusTag(item) },
                        onClick = { nav.navigate(Dest.occurrence(o.id)) }, onClickLabel = "Open slip",
                    ) {
                        SlipTitle(item.task.shownTitle)
                        val details = item.task.checklist.joinToString { it.text }.ifBlank { item.task.notes.orEmpty() }
                        if (details.isNotBlank()) Text(details, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        o.completedAt?.let { MonoText(app.spillway.data.Format.whenShort(it, java.time.Instant.now(), java.time.ZoneId.systemDefault())) }
                    }
                }
            }
        }
    }
}
