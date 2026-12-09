package app.spillway

import android.app.Application
import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import app.spillway.agent.AgentJobs
import app.spillway.agent.ProviderRegistry
import app.spillway.core.capture.CapturePipeline
import app.spillway.data.SecretStore
import app.spillway.data.SettingsStore
import app.spillway.data.SpillwayDatabase
import app.spillway.data.TaskRepository
import app.spillway.models.ModelManager
import app.spillway.notifications.Notifier
import app.spillway.reminders.AlarmScheduler
import app.spillway.widgets.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class Haptics(context: Context) {
    private val vibrator = context.getSystemService(Vibrator::class.java)
    fun confirm() { runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)) } }
}

/** Manual dependency graph – small enough not to need a DI framework. */
class AppGraph(val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val http = OkHttpClient()
    val db = SpillwayDatabase.open(app)
    val settings = SettingsStore(app)
    val secrets = SecretStore(app)
    val notifier = Notifier(app)
    val alarms = AlarmScheduler(app)
    val haptics = Haptics(app)
    val tasks = TaskRepository(db, settings)
    val models = ModelManager(app, settings, http)
    val providers = ProviderRegistry(settings, secrets, http)
    val agentJobs = AgentJobs(app, db, settings, secrets, providers, tasks, notifier, http)

    fun pipeline() = CapturePipeline(models.speechSlot, models.llmSlot, models.decisionSlot, tasks.engine())

    init {
        tasks.onChanged = {
            alarms.schedule(tasks.nextReminderAt())
            WidgetUpdater.update(app)
        }
    }

    /** Process due reminders, post notifications, re-arm the alarm. Safe to call any time. */
    suspend fun tick() {
        val plan = tasks.processDue()
        notifier.post(plan)
        alarms.schedule(tasks.nextReminderAt())
        WidgetUpdater.update(app)
    }
}

class SpillwayApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
        graph.notifier.createChannels()
        graph.alarms.ensureSweep()
        graph.scope.launch {
            graph.tick()
            graph.agentJobs.resumeRunnable()
        }
    }

    companion object {
        fun graph(context: Context): AppGraph = (context.applicationContext as SpillwayApp).graph
    }
}
