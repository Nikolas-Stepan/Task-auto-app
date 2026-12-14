package app.spillway.widgets

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import app.spillway.R
import app.spillway.SpillwayApp
import app.spillway.audio.AudioCapture
import app.spillway.audio.ContinuousDictation
import app.spillway.core.capture.CapturePipeline
import app.spillway.core.extract.ExtractionContext
import app.spillway.data.CaptureEntity
import app.spillway.notifications.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** What the capture widget shows. Kept in a tiny prefs file so the widget can be redrawn at any time. */
object WidgetCaptureState {
    enum class Phase { READY, RECORDING, PROCESSING, FILED, PROBLEM }
    data class State(
        val phase: Phase = Phase.READY,
        /** SystemClock.elapsedRealtime() when recording started (the widget's Chronometer base). */
        val startedAt: Long = 0,
        val captureId: String? = null,
        val count: Int = 0,
        val titles: List<String> = emptyList(),
        val message: String? = null,
        val at: Long = 0,
    )

    private fun prefs(c: Context) = c.getSharedPreferences("widget_capture", Context.MODE_PRIVATE)

    fun get(c: Context): State = prefs(c).run {
        State(
            phase = runCatching { Phase.valueOf(getString("phase", null) ?: "READY") }.getOrDefault(Phase.READY),
            startedAt = getLong("startedAt", 0), captureId = getString("captureId", null), count = getInt("count", 0),
            titles = getString("titles", null)?.split('\n')?.filter { it.isNotBlank() }.orEmpty(),
            message = getString("message", null), at = getLong("at", 0),
        )
    }

    fun set(c: Context, s: State) {
        prefs(c).edit()
            .putString("phase", s.phase.name).putLong("startedAt", s.startedAt).putString("captureId", s.captureId)
            .putInt("count", s.count).putString("titles", s.titles.joinToString("\n")).putString("message", s.message)
            .putLong("at", System.currentTimeMillis())
            .commit()
        WidgetUpdater.requestUpdate(c)
    }

    /** A process killed mid-recording must not leave the widget stuck on "recording". */
    fun sanitize(c: Context, serviceRunning: Boolean): State {
        val s = get(c)
        return if ((s.phase == Phase.RECORDING || s.phase == Phase.PROCESSING) && !serviceRunning) State() else s
    }
}

/**
 * Dictation that happens entirely from the widget: tap to record, tap again to stop. The recording is
 * transcribed and split on the phone, the slips are filed straight onto the desk, and the widget shows
 * what was filed with an Undo. Runs as a microphone foreground service (Android allows starting one from
 * a widget tap); the ongoing notification shows it is listening and has its own Stop.
 */
class WidgetCaptureService : Service() {
    companion object {
        const val ACTION_TOGGLE = "app.spillway.widget.CAPTURE_TOGGLE"
        const val ACTION_CANCEL = "app.spillway.widget.CAPTURE_CANCEL"
        private const val NOTIF_ID = 4242
        @Volatile var running = false
            private set

        fun intent(context: Context, action: String): PendingIntent = PendingIntent.getForegroundService(
            context, action.hashCode(), Intent(context, WidgetCaptureService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /** Recording in the background needs the microphone permission (asked in the app) and a speech engine. */
        fun canRunFromWidget(context: Context): Boolean {
            val g = SpillwayApp.graph(context)
            if (!AudioCapture(context).hasPermission()) return false
            if (!androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
            val whisper = g.settings.current.activeSpeechModelId?.let { id -> g.models.spec(id)?.let { g.models.downloader.installed(it) } } != null
            return whisper || (g.settings.current.allowSystemRecognizer && ContinuousDictation(context).isAvailable())
        }

        private const val MAX_SECONDS = 600
    }

    private val graph by lazy { SpillwayApp.graph(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var audio: AudioCapture? = null
    private var dictation: ContinuousDictation? = null
    private var work: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() { super.onCreate(); running = true }

    override fun onDestroy() {
        running = false
        audio?.cancel(); dictation?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val phase = WidgetCaptureState.get(this).phase
        // Every start must promptly become a foreground service.
        val ok = runCatching {
            startForeground(NOTIF_ID, notification(if (phase == WidgetCaptureState.Phase.PROCESSING) "Sorting into slips…" else "Listening… tap Stop when you're done"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        }.isSuccess
        if (!ok) { problem("Open Spillway and allow the microphone, then try again."); return START_NOT_STICKY }
        when (intent?.action) {
            ACTION_TOGGLE -> when {
                audio != null || dictation?.isActive == true -> stopAndFile()
                work?.isActive == true -> Unit // already sorting the last one
                else -> if (canRunFromWidget(this)) startRecording()
                else problem("Open Spillway to check microphone, notifications and speech recognition.")
            }
            ACTION_CANCEL -> { audio?.cancel(); audio = null; dictation?.cancel(); WidgetCaptureState.set(this, WidgetCaptureState.State()); finish() }
            else -> if (work?.isActive != true && audio == null && dictation?.isActive != true) finish()
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String): Notification =
        Notification.Builder(this, Notifier.CH_AI_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(getColor(R.color.notif_accent))
            .setContentTitle("Spillway – dictation")
            .setContentText(text)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", intent(this, ACTION_TOGGLE)).build())
            .addAction(Notification.Action.Builder(null, "Cancel", intent(this, ACTION_CANCEL)).build())
            .build()

    private fun startRecording() {
        val settings = graph.settings.current
        val whisper = settings.activeSpeechModelId?.let { id -> graph.models.spec(id)?.let { graph.models.downloader.installed(it) } } != null
        val started = if (whisper) {
            AudioCapture(this, MAX_SECONDS).let { a -> a.start(scope).also { if (it) audio = a } }
        } else {
            val d = ContinuousDictation(this).also { dictation = it }
            d.start(settings.speechLanguage, onPartial = {}, onDone = { text, error -> fileText(text, "Android on-device speech recognition", error) })
            true
        }
        if (!started) { problem("Couldn't open the microphone."); return }
        if (settings.haptics) graph.haptics.confirm()
        WidgetCaptureState.set(this, WidgetCaptureState.State(WidgetCaptureState.Phase.RECORDING, startedAt = SystemClock.elapsedRealtime()))
        // The recorder stops itself at the limit; file what was said rather than wait forever.
        scope.launch { delay(MAX_SECONDS * 1000L); if (audio != null || dictation?.isActive == true) stopAndFile() }
    }

    private fun stopAndFile() {
        if (graph.settings.current.haptics) graph.haptics.confirm()
        WidgetCaptureState.set(this, WidgetCaptureState.State(WidgetCaptureState.Phase.PROCESSING))
        notify("Sorting into slips…")
        dictation?.let { it.finish(); return } // delivers to fileText()
        val a = audio ?: return
        audio = null
        val pcm = a.stop()
        if (pcm.size < 16_000 / 2) { problem("That was very short – nothing to file."); return }
        work = scope.launch {
            val p = graph.pipeline()
            when (val r = withContext(Dispatchers.Default) { p.transcribe(pcm, graph.settings.current.speechLanguage) {} }) {
                is CapturePipeline.TranscribeResult.Text -> file(p, r.text, r.report.engine)
                is CapturePipeline.TranscribeResult.NoModel -> problem(r.reason)
            }
        }
    }

    private fun fileText(text: String, engine: String, error: String?) {
        dictation = null
        if (error != null && text.isBlank()) { problem(error); return }
        work = scope.launch { file(graph.pipeline(), text, engine) }
    }

    private suspend fun file(p: CapturePipeline, text: String, engine: String) {
        if (text.isBlank()) { problem("Didn't catch any words."); return }
        val outcome = withContext(Dispatchers.Default) { p.extract(text, ExtractionContext(Instant.now(), ZoneId.systemDefault())) {} }
        val drafts = outcome.extraction.tasks.filter { it.title.isNotBlank() }
        val captureId = UUID.randomUUID().toString()
        val summary = graph.tasks.saveCaptureDetailed(
            CaptureEntity(
                id = captureId, transcript = text, editedTranscript = null,
                extractor = outcome.extraction.extractor.label, sttEngine = engine,
                createdAt = System.currentTimeMillis(),
                notes = (listOf("Filed from the widget without review.") + outcome.notices).joinToString("\n"),
            ),
            drafts,
        )
        graph.afterFiling.handle(summary)
        // Merged items count as filed; they're shown as "added to" the slip they joined.
        val titles = summary.created.map { it.title } + summary.merged.map { "Added to ${it.title}" }
        WidgetCaptureState.set(
            this,
            if (titles.isEmpty()) WidgetCaptureState.State(WidgetCaptureState.Phase.PROBLEM, captureId = captureId, message = "Heard you, but found no tasks. Open the transcript to file it by hand.")
            else WidgetCaptureState.State(WidgetCaptureState.Phase.FILED, captureId = captureId, count = titles.size, titles = titles),
        )
        finish()
    }

    private fun problem(message: String) {
        WidgetCaptureState.set(this, WidgetCaptureState.State(WidgetCaptureState.Phase.PROBLEM, message = message))
        finish()
    }

    private fun notify(text: String) =
        getSystemService(android.app.NotificationManager::class.java).notify(NOTIF_ID, notification(text))

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
}
