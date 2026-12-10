package app.spillway

import android.app.Application
import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import app.spillway.agent.AgentJobs
import app.spillway.agent.ProviderRegistry
import app.spillway.automation.AfterFiling
import app.spillway.automation.BackupWorker
import app.spillway.automation.Backups
import app.spillway.automation.CalendarBusy
import app.spillway.automation.Routines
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

    val backups = Backups(app, tasks, secrets)
    val routines = Routines(app, this)
    val afterFiling = AfterFiling(this)
    private val calendar = CalendarBusy(app)

    fun pipeline() = CapturePipeline(
        models.speechSlot, models.llmSlot, models.decisionSlot, tasks.engine(),
        groupShopping = settings.current.automation.groupShopping,
    )

    /** Re-arm everything that depends on settings: summaries and the daily backup. */
    fun applyAutomationSettings() {
        routines.schedule()
        BackupWorker.ensure(app, settings.current.automation.dailyBackup)
    }

    init {
        tasks.busyUntil = { now -> if (settings.current.automation.calendarAware) calendar.busyUntil(now) else null }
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
        routines.schedule()
        WidgetUpdater.update(app)
    }
}

class SpillwayApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.locales[0].language != app.spillway.design.I18n.language) app.spillway.design.I18n.load(this)
    }

    override fun onCreate() {
        super.onCreate()
        app.spillway.design.I18n.load(this)
        graph = AppGraph(this)
        graph.notifier.createChannels()
        graph.alarms.ensureSweep()
        graph.applyAutomationSettings()
        publishShortcuts()
        graph.scope.launch {
            graph.tick()
            graph.agentJobs.resumeRunnable()
        }
    }

    /** Long-press the app icon → "Dictate". Dynamic so it follows the debug/release package name. */
    private fun publishShortcuts() = runCatching {
        val sm = getSystemService(android.content.pm.ShortcutManager::class.java) ?: return@runCatching
        val dictate = android.content.pm.ShortcutInfo.Builder(this, "dictate")
            .setShortLabel(getString(R.string.shortcut_dictate))
            .setLongLabel(getString(R.string.shortcut_dictate_long))
            .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_mic))
            .setIntent(android.content.Intent(this, app.spillway.entry.QuickDictateActivity::class.java).setAction(android.content.Intent.ACTION_VIEW))
            .build()
        sm.dynamicShortcuts = listOf(dictate)
    }

    companion object {
        fun graph(context: Context): AppGraph = (context.applicationContext as SpillwayApp).graph
    }
}
