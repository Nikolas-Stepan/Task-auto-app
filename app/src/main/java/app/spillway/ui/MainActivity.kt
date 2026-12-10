package app.spillway.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.spillway.SpillwayApp
import app.spillway.core.agent.JobState
import app.spillway.core.model.isRedelivered
import app.spillway.design.Relay
import app.spillway.design.components.RelayDestination
import app.spillway.design.components.RelayNavBar
import app.spillway.design.icons.RelayIcons
import app.spillway.entry.ShareActivity
import app.spillway.notifications.Notifier
import app.spillway.widgets.WidgetUpdater
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface Deeplink {
    data object Capture : Deeplink
    data class Occurrence(val id: String, val intent: String? = null) : Deeplink
    data class Shared(val text: String) : Deeplink
    data class Job(val id: String) : Deeplink
    data object Queue : Deeplink
}

/** Routes. The four primary destinations carry the bottom bar; everything else is a pushed screen. */
object Dest {
    const val DESK = "desk"
    const val SCHEDULE = "schedule"
    const val DISPATCH = "dispatch"
    const val ARCHIVE = "archive"
    val primary = setOf(DESK, SCHEDULE, DISPATCH, ARCHIVE)
    fun capture(auto: Boolean = true) = "capture?auto=$auto"
    fun occurrence(id: String, intent: String? = null) = "occ/$id" + (intent?.let { "?intent=$it" } ?: "")
    fun job(id: String) = "job/$id"
}

/** Shell-level signals screens can raise, e.g. "a slip was just forwarded" (pulses Dispatch). */
class ShellSignals {
    val dispatchPulse = mutableIntStateOf(0)
    fun forwarded() { dispatchPulse.intValue++ }
}

val LocalShell = staticCompositionLocalOf { ShellSignals() }

/** Switch between primary destinations without stacking them. */
fun NavController.goPrimary(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

class MainActivity : ComponentActivity() {
    private val deeplink = MutableStateFlow<Deeplink?>(null)
    private val captureVm: CaptureViewModel by viewModels()
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handle(intent)
        val graph = SpillwayApp.graph(this)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !graph.settings.current.onboardingDone) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            graph.settings.update { it.copy(onboardingDone = true) }
        }
        setContent {
            val settings by graph.settings.flow.collectAsStateWithLifecycle()
            val dark = isDark(settings.theme)
            LaunchedEffect(dark) {
                // Status/navigation bar icons follow the app's theme, not just the system's.
                val style = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT) else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            CompositionLocalProvider(LocalGraph provides graph, LocalShell provides remember { ShellSignals() }) {
                SpillwayTheme(settings) { Shell() }
            }
        }
    }

    @Composable
    private fun Shell() {
        val graph = LocalGraph.current
        val nav = rememberNavController()
        val link by deeplink.collectAsStateWithLifecycle()
        LaunchedEffect(link) {
            when (val l = link) {
                Deeplink.Capture -> nav.navigate(Dest.capture(true))
                is Deeplink.Occurrence -> nav.navigate(Dest.occurrence(l.id, l.intent))
                is Deeplink.Shared -> {
                    // Shared words open in the capture screen for a look first; "Make slips" files them.
                    captureVm.reset(); captureVm.editTranscript(l.text)
                    nav.navigate(Dest.capture(false))
                }
                is Deeplink.Job -> nav.navigate(Dest.job(l.id))
                Deeplink.Queue -> nav.goPrimary(Dest.DESK)
                null -> Unit
            }
            deeplink.value = null
        }
        val entry by nav.currentBackStackEntryAsState()
        val route = entry?.destination?.route
        val items by remember { graph.tasks.observeItems() }.collectAsStateWithLifecycle(emptyList())
        val jobs by remember { graph.agentJobs.observeAll() }.collectAsStateWithLifecycle(emptyList())
        val shell = LocalShell.current
        val waiting = items.count { it.occurrence.isRedelivered }
        val needsYou = jobs.count { it.state == JobState.NEEDS_INPUT }

        Scaffold(
            containerColor = Relay.colors.paper,
            contentWindowInsets = WindowInsets(0),
            bottomBar = {
                if (route in Dest.primary) RelayNavBar(
                    destinations = listOf(
                        RelayDestination(Dest.DESK, "Desk", RelayIcons.Desk, badge = waiting),
                        RelayDestination(Dest.SCHEDULE, "Schedule", RelayIcons.Schedule),
                        RelayDestination(Dest.DISPATCH, "Dispatch", RelayIcons.Dispatch, badge = needsYou, pulse = shell.dispatchPulse.intValue),
                        RelayDestination(Dest.ARCHIVE, "Archive", RelayIcons.Archive),
                    ),
                    selected = route ?: Dest.DESK,
                    onSelect = { nav.goPrimary(it) },
                    onCapture = { nav.navigate(Dest.capture(true)) },
                    captureLabel = "Capture a dispatch",
                )
            },
        ) { pad ->
            NavHost(nav, startDestination = Dest.DESK, 
                // One readable column on tablets instead of slips stretched across the whole screen.
                modifier = Modifier.padding(pad).consumeWindowInsets(pad).fillMaxWidth()
                    .wrapContentWidth(androidx.compose.ui.Alignment.CenterHorizontally).widthIn(max = 720.dp),
            ) {
                composable(Dest.DESK) { DeskScreen(nav) }
                composable(Dest.SCHEDULE) { ScheduleScreen(nav) }
                composable(Dest.DISPATCH) { DispatchScreen(nav) }
                composable(Dest.ARCHIVE) { ArchiveScreen(nav) }
                composable("capture?auto={auto}", arguments = listOf(navArgument("auto") { type = NavType.BoolType; defaultValue = false })) {
                    CaptureScreen(nav, captureVm, autoStart = it.arguments?.getBoolean("auto") == true)
                }
                composable("review") { ReviewScreen(nav, captureVm) }
                composable("occ/{id}?intent={intent}", arguments = listOf(navArgument("intent") { type = NavType.StringType; nullable = true; defaultValue = null })) {
                    TaskDetailScreen(nav, occurrenceId = it.arguments?.getString("id")!!, openIntent = it.arguments?.getString("intent"))
                }
                composable("job/{id}") { JobDetailScreen(nav, jobId = it.arguments?.getString("id")!!) }
                composable("settings") { SettingsScreen(nav) }
                composable("models") { ModelsScreen(nav) }
                composable("providers") { ProvidersScreen(nav) }
                composable("policies") { PoliciesScreen(nav) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        WidgetUpdater.requestUpdate(this)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        deeplink.value = when {
            intent.getBooleanExtra(WidgetUpdater.EXTRA_START_CAPTURE, false) -> Deeplink.Capture
            intent.getStringExtra(ShareActivity.EXTRA_SHARED_TEXT) != null -> Deeplink.Shared(intent.getStringExtra(ShareActivity.EXTRA_SHARED_TEXT)!!)
            intent.getStringExtra(Notifier.EXTRA_OPEN_OCC) != null -> Deeplink.Occurrence(intent.getStringExtra(Notifier.EXTRA_OPEN_OCC)!!, intent.getStringExtra(Notifier.EXTRA_OPEN_INTENT))
            intent.getStringExtra(Notifier.EXTRA_OPEN_JOB) != null -> Deeplink.Job(intent.getStringExtra(Notifier.EXTRA_OPEN_JOB)!!)
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_QUEUE, false) -> Deeplink.Queue
            else -> null
        }
        intent.removeExtra(WidgetUpdater.EXTRA_START_CAPTURE)
        intent.removeExtra(Notifier.EXTRA_OPEN_OCC)
        intent.removeExtra(Notifier.EXTRA_OPEN_INTENT)
        intent.removeExtra(ShareActivity.EXTRA_SHARED_TEXT)
        intent.removeExtra(Notifier.EXTRA_OPEN_JOB)
        intent.removeExtra(Notifier.EXTRA_OPEN_QUEUE)
    }
}
