package app.spillway.reminders

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.spillway.SpillwayApp
import app.spillway.core.model.isTerminal
import app.spillway.data.TaskAction
import app.spillway.data.TaskItem
import app.spillway.design.Relay
import app.spillway.design.components.ButtonKind
import app.spillway.design.components.MonoLabel
import app.spillway.design.components.MonoText
import app.spillway.design.components.Perforation
import app.spillway.design.components.RelayButton
import app.spillway.design.components.ToneGlyph
import app.spillway.design.components.Tone
import app.spillway.design.components.refNumber
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.notifications.Notifier
import app.spillway.ui.MainActivity
import app.spillway.ui.SpillwayTheme
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/**
 * The "alarm" reminder style: a full-screen slip that shows over the lock screen and over whatever
 * is open, ringing until one of the four answers is given. Launched by the alarm notification's
 * full-screen intent; several alarms at once queue up here one after another.
 */
class ReminderAlarmActivity : ComponentActivity() {
    companion object {
        const val EXTRA_OCC = "occurrenceId"
        fun intent(context: Context, occId: String): Intent =
            Intent(context, ReminderAlarmActivity::class.java).putExtra(EXTRA_OCC, occId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }

    private val queue = mutableStateListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enqueue(intent)
        val graph = SpillwayApp.graph(this)
        setContent {
            val settings by graph.settings.flow.collectAsStateWithLifecycle()
            SpillwayTheme(settings) {
                val occId = queue.firstOrNull()
                LaunchedEffect(occId) { if (occId == null) finish() }
                if (occId != null) AlarmSlip(occId, remaining = queue.size - 1, onAnswered = { queue.remove(occId) })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        enqueue(intent)
    }

    private fun enqueue(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_OCC) ?: return
        if (id !in queue) queue.add(id)
    }

    @Composable
    private fun AlarmSlip(occId: String, remaining: Int, onAnswered: () -> Unit) {
        val graph = remember { SpillwayApp.graph(this) }
        val scope = rememberCoroutineScope()
        var item by remember(occId) { mutableStateOf<TaskItem?>(null) }
        var loaded by remember(occId) { mutableStateOf(false) }
        LaunchedEffect(occId) {
            item = graph.tasks.item(occId)
            loaded = true
        }
        // Already answered elsewhere (notification, widget, the app): nothing to ring for.
        LaunchedEffect(loaded, item) {
            if (loaded && (item == null || item!!.occurrence.status.isTerminal)) { graph.notifier.cancelTask(occId); onAnswered() }
        }
        val slip = item ?: run { Box(Modifier.fillMaxSize().background(Relay.colors.paper)); return }

        fun answer(action: TaskAction) = scope.launch {
            graph.tasks.act(occId, action, slip.occurrence.version)
            graph.notifier.cancelTask(occId)
            if (graph.settings.current.haptics) graph.haptics.confirm()
            onAnswered()
        }

        val c = Relay.colors
        Column(
            Modifier.fillMaxSize().background(c.paper).safeDrawingPadding().padding(Grid.x6),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ToneGlyph(Tone.SIGNAL, size = 12.dp)
                    Spacer(Modifier.width(Grid.x2))
                    MonoLabel("Redelivery notice", color = c.ink)
                    Spacer(Modifier.weight(1f))
                    MonoText(refNumber('D', occId))
                }
                Perforation()
                Text(
                    slip.task.title, style = Relay.type.display, color = c.ink,
                    modifier = Modifier.semantics { heading() },
                )
                MonoText(Notifier.metaLine(slip.task, slip.occurrence, slip.dueAt, Instant.now(), ZoneId.systemDefault()), color = c.ink)
                if (remaining > 0) MonoText("+$remaining more after this one")
            }
            Column(verticalArrangement = Arrangement.spacedBy(Grid.x3)) {
                RelayButton("Start now", { answer(TaskAction.Start) }, Modifier.fillMaxWidth().height(64.dp), kind = ButtonKind.SIGNAL, icon = RelayIcons.Play)
                Row(horizontalArrangement = Arrangement.spacedBy(Grid.x3)) {
                    RelayButton("Later", { answer(TaskAction.Later) }, Modifier.weight(1f).height(56.dp), kind = ButtonKind.SECONDARY, icon = RelayIcons.Defer)
                    RelayButton("Skip ahead", { answer(TaskAction.SkipAhead()) }, Modifier.weight(1f).height(56.dp), kind = ButtonKind.SECONDARY, icon = RelayIcons.SkipAhead)
                }
                RelayButton("Done", { answer(TaskAction.Done) }, Modifier.fillMaxWidth().height(56.dp), kind = ButtonKind.PRIMARY, icon = RelayIcons.Check)
                RelayButton("Open the slip", {
                    // Opening the app needs the phone unlocked; the ring stops either way.
                    graph.notifier.silence(occId)
                    getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this@ReminderAlarmActivity, null)
                    startActivity(Intent(this@ReminderAlarmActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        .putExtra(Notifier.EXTRA_OPEN_OCC, occId))
                    onAnswered()
                }, Modifier.fillMaxWidth(), kind = ButtonKind.QUIET)
            }
        }
    }
}
