package app.spillway.reminders

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.spillway.SpillwayApp
import app.spillway.data.TaskAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/** Runs [block] off the main thread while keeping the broadcast alive (goAsync gives ~10 s). */
private fun BroadcastReceiver.async(block: suspend () -> Unit) {
    val pending = goAsync()
    receiverScope.launch {
        try { block() } finally { pending.finish() }
    }
}

class ReminderAlarmReceiver : BroadcastReceiver() {
    companion object { const val ACTION = "app.spillway.REMINDER_ALARM" }
    override fun onReceive(context: Context, intent: Intent) = async { SpillwayApp.graph(context).tick() }
}

/** Boot, app update, clock and time-zone changes, exact-alarm permission changes: re-arm everything. */
class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = async {
        val g = SpillwayApp.graph(context)
        if (intent.action == Intent.ACTION_TIMEZONE_CHANGED || intent.action == Intent.ACTION_TIME_CHANGED) g.tasks.realignForZone()
        g.tick()
        g.agentJobs.resumeRunnable()
    }
}

/** Notification and widget buttons. The occurrence version makes stale taps harmless. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION = "app.spillway.TASK_ACTION"
        const val EXTRA_OCC = "occurrenceId"
        const val EXTRA_VERSION = "version"
        const val EXTRA_KIND = "kind"
        const val NOW = "now"; const val LATER = "later"; const val SKIP = "skip"; const val DONE = "done"
        /** An alarm reminder timed out or was swiped away: stop ringing, keep the slip as a silent notice. */
        const val SILENCE = "silence"
    }

    override fun onReceive(context: Context, intent: Intent) = async {
        val g = SpillwayApp.graph(context)
        val occ = intent.getStringExtra(EXTRA_OCC) ?: return@async
        val version = intent.getLongExtra(EXTRA_VERSION, -1).takeIf { it >= 0 }
        if (intent.getStringExtra(EXTRA_KIND) == SILENCE) { g.notifier.silence(occ); return@async }
        val action = when (intent.getStringExtra(EXTRA_KIND)) {
            NOW -> TaskAction.Start
            LATER -> TaskAction.Later
            SKIP -> TaskAction.SkipAhead()
            DONE -> TaskAction.Done
            else -> return@async
        }
        g.tasks.act(occ, action, version)
        g.notifier.cancelTask(occ)
        if (g.settings.current.haptics) g.haptics.confirm()
    }
}

/** Safety net: re-arms the alarm and posts reminders an alarm failed to deliver. */
class ReminderSweepWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        SpillwayApp.graph(applicationContext).tick()
        return Result.success()
    }
}
