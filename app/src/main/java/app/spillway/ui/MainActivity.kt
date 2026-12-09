package app.spillway.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.spillway.SpillwayApp
import app.spillway.notifications.Notifier
import app.spillway.widgets.WidgetUpdater
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface Deeplink {
    data object Capture : Deeplink
    data class Occurrence(val id: String) : Deeplink
    data class Job(val id: String) : Deeplink
    data object Queue : Deeplink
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
            CompositionLocalProvider(LocalGraph provides graph) {
                SpillwayTheme(settings.theme) {
                    val nav = rememberNavController()
                    val link by deeplink.collectAsStateWithLifecycle()
                    LaunchedEffect(link) {
                        when (val l = link) {
                            Deeplink.Capture -> nav.navigate("capture?auto=true")
                            is Deeplink.Occurrence -> nav.navigate("occ/${l.id}")
                            is Deeplink.Job -> nav.navigate("job/${l.id}")
                            Deeplink.Queue -> nav.navigate("queue")
                            null -> Unit
                        }
                        deeplink.value = null
                    }
                    NavHost(nav, startDestination = "home") {
                        composable("home") { HomeScreen(nav) }
                        composable("queue") { QueueScreen(nav) }
                        composable("capture?auto={auto}", arguments = listOf(navArgument("auto") { type = NavType.BoolType; defaultValue = false })) {
                            CaptureScreen(nav, captureVm, autoStart = it.arguments?.getBoolean("auto") == true)
                        }
                        composable("review") { ReviewScreen(nav, captureVm) }
                        composable("occ/{id}") { TaskDetailScreen(nav, occurrenceId = it.arguments?.getString("id")!!) }
                        composable("jobs") { JobsScreen(nav) }
                        composable("job/{id}") { JobDetailScreen(nav, jobId = it.arguments?.getString("id")!!) }
                        composable("settings") { SettingsScreen(nav) }
                        composable("models") { ModelsScreen(nav) }
                        composable("providers") { ProvidersScreen(nav) }
                        composable("policies") { PoliciesScreen(nav) }
                    }
                }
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
            intent.getStringExtra(Notifier.EXTRA_OPEN_OCC) != null -> Deeplink.Occurrence(intent.getStringExtra(Notifier.EXTRA_OPEN_OCC)!!)
            intent.getStringExtra(Notifier.EXTRA_OPEN_JOB) != null -> Deeplink.Job(intent.getStringExtra(Notifier.EXTRA_OPEN_JOB)!!)
            intent.getBooleanExtra(Notifier.EXTRA_OPEN_QUEUE, false) -> Deeplink.Queue
            else -> null
        }
        intent.removeExtra(WidgetUpdater.EXTRA_START_CAPTURE)
        intent.removeExtra(Notifier.EXTRA_OPEN_OCC)
        intent.removeExtra(Notifier.EXTRA_OPEN_JOB)
        intent.removeExtra(Notifier.EXTRA_OPEN_QUEUE)
    }
}
