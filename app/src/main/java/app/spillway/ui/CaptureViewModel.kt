package app.spillway.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.spillway.SpillwayApp
import app.spillway.audio.AudioCapture
import app.spillway.audio.SystemRecognizer
import app.spillway.core.capture.CapturePipeline
import app.spillway.core.capture.CaptureOutcome
import app.spillway.core.capture.Stage
import app.spillway.core.extract.DraftTask
import app.spillway.core.extract.ExtractionContext
import app.spillway.data.CaptureEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

enum class CapturePhase { IDLE, RECORDING, TRANSCRIBING, EDITING, EXTRACTING, REVIEW, SAVED }

data class CaptureUi(
    val phase: CapturePhase = CapturePhase.IDLE,
    val captureId: String = UUID.randomUUID().toString(),
    /** What the speech engine produced – kept as the original even if the user edits it. */
    val originalTranscript: String = "",
    val transcript: String = "",
    val sttEngine: String? = null,
    val usingSystemRecognizer: Boolean = false,
    val partial: String = "",
    val stage: Stage? = null,
    val outcome: CaptureOutcome? = null,
    val drafts: List<DraftTask> = emptyList(),
    val message: String? = null,
)

/** Activity-scoped so the capture survives navigating between the capture and review screens. */
class CaptureViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = SpillwayApp.graph(app)
    val audio = AudioCapture(app)
    private val recognizer = SystemRecognizer(app)
    private val _ui = MutableStateFlow(CaptureUi())
    val ui: StateFlow<CaptureUi> = _ui
    private var work: Job? = null
    private var pipeline: CapturePipeline? = null

    fun reset() { cancel(); _ui.value = CaptureUi() }

    fun speechEngineReady(): Boolean = graph.settings.current.activeSpeechModelId?.let { id -> graph.models.spec(id)?.let { graph.models.downloader.installed(it) } } != null

    fun systemRecognizerAvailable() = graph.settings.current.allowSystemRecognizer && recognizer.isAvailable()

    /** Starts recording with Whisper if installed, else Android's on-device recogniser if allowed. */
    fun startRecording(): Boolean {
        if (!audio.hasPermission()) { _ui.update { it.copy(message = "Microphone permission is needed to record.") }; return false }
        return if (speechEngineReady()) {
            val ok = audio.start(viewModelScope)
            if (ok) _ui.update { it.copy(phase = CapturePhase.RECORDING, usingSystemRecognizer = false, message = null) }
            else _ui.update { it.copy(message = "Couldn't open the microphone.") }
            ok
        } else if (systemRecognizerAvailable()) {
            _ui.update { it.copy(phase = CapturePhase.RECORDING, usingSystemRecognizer = true, partial = "", message = null) }
            heard.clear(); stopRequested = false
            listen()
            true
        } else {
            _ui.update { it.copy(phase = CapturePhase.EDITING, message = "No speech model installed yet – type your thoughts, or download one in Models.") }
            false
        }
    }

    /*
     * Android's recogniser ends a session at the first pause. While the user hasn't pressed Stop, each
     * finished piece is kept and listening restarts, so a long list isn't cut off after the first items.
     * Pieces are joined as sentences, which also gives the task splitter clear boundaries.
     */
    private val heard = mutableListOf<String>()
    private var stopRequested = false

    private fun joined(extra: String = ""): String =
        (heard + extra.trim()).filter { it.isNotBlank() }.joinToString(" ") { p -> p.trim().let { if (it.last() in ".!?") it else "$it." } }

    private fun listen() {
        recognizer.start(graph.settings.current.speechLanguage) { ev ->
            when (ev) {
                is SystemRecognizer.Event.Partial -> _ui.update { it.copy(partial = (heard + ev.text).joinToString(" ")) }
                is SystemRecognizer.Event.Final -> {
                    if (ev.text.isNotBlank()) heard += ev.text.trim()
                    if (stopRequested) finishSystemRecognition(null) else relisten()
                }
                is SystemRecognizer.Event.Error -> when {
                    ev.silence && !stopRequested -> relisten()          // a pause: keep listening
                    ev.silence -> finishSystemRecognition(null)
                    else -> finishSystemRecognition(ev.message)
                }
            }
        }
    }

    /** Restarts outside the recogniser's own callback (it is destroyed and recreated). */
    private fun relisten() = viewModelScope.launch {
        if (_ui.value.phase != CapturePhase.RECORDING) return@launch
        if (stopRequested) finishSystemRecognition(null) else listen()
    }

    private fun finishSystemRecognition(message: String?) {
        recognizer.stop()
        val text = joined()
        _ui.update {
            it.copy(phase = CapturePhase.EDITING, originalTranscript = text, transcript = text, partial = "",
                sttEngine = if (text.isNotBlank()) "Android on-device speech recognition" else null,
                message = message ?: if (text.isBlank()) "Didn't catch any words. Try again or type." else null)
        }
    }

    fun stopRecording() {
        if (_ui.value.usingSystemRecognizer) {
            stopRequested = true; recognizer.finish()
            // If Stop lands between two listening sessions no final result comes; don't hang on "recording".
            viewModelScope.launch {
                delay(2500)
                if (_ui.value.phase == CapturePhase.RECORDING && _ui.value.usingSystemRecognizer) finishSystemRecognition(null)
            }
            return
        }
        val pcm = audio.stop()
        if (pcm.size < 16_000 / 2) { _ui.update { it.copy(phase = CapturePhase.EDITING, message = "That was very short – nothing to transcribe.") }; return }
        _ui.update { it.copy(phase = CapturePhase.TRANSCRIBING) }
        work = viewModelScope.launch {
            val p = graph.pipeline().also { pipeline = it }
            when (val r = p.transcribe(pcm, graph.settings.current.speechLanguage) { s -> _ui.update { it.copy(stage = s) } }) {
                is CapturePipeline.TranscribeResult.Text -> _ui.update {
                    it.copy(phase = CapturePhase.EDITING, originalTranscript = r.text, transcript = r.text, sttEngine = r.report.engine,
                        message = if (r.text.isBlank()) "Didn't catch any words. Try again or type." else null)
                }
                is CapturePipeline.TranscribeResult.NoModel -> _ui.update { it.copy(phase = CapturePhase.EDITING, message = r.reason) }
            }
        }
    }

    fun cancel() {
        work?.cancel()
        if (audio.isRecording) audio.cancel()
        stopRequested = true; heard.clear()
        recognizer.stop()
        _ui.update { if (it.phase == CapturePhase.RECORDING || it.phase == CapturePhase.TRANSCRIBING) it.copy(phase = CapturePhase.IDLE) else it }
    }

    fun editTranscript(text: String) = _ui.update { it.copy(transcript = text, phase = if (it.phase == CapturePhase.IDLE) CapturePhase.EDITING else it.phase) }

    fun extract(onDone: () -> Unit) {
        val text = _ui.value.transcript.trim()
        if (text.isEmpty()) return
        _ui.update { it.copy(phase = CapturePhase.EXTRACTING, message = null) }
        work = viewModelScope.launch {
            val p = pipeline ?: graph.pipeline()
            val outcome = p.extract(text, ExtractionContext(Instant.now(), ZoneId.systemDefault())) { s -> _ui.update { it.copy(stage = s) } }
            _ui.update { it.copy(phase = CapturePhase.REVIEW, outcome = outcome, drafts = outcome.extraction.tasks) }
            onDone()
        }
    }

    fun updateDraft(d: DraftTask) = _ui.update { s -> s.copy(drafts = s.drafts.map { if (it.localId == d.localId) d else it }) }
    fun removeDraft(id: String) = _ui.update { s -> s.copy(drafts = s.drafts.filterNot { it.localId == id }) }
    /** Adds an empty slip and returns its id (so the screen can open it for editing). */
    fun addBlankDraft(): String {
        val id = UUID.randomUUID().toString()
        _ui.update { s -> s.copy(drafts = s.drafts + DraftTask(id, "", sourceText = "")) }
        return id
    }

    fun save(onSaved: () -> Unit) {
        val s = _ui.value
        if (s.phase == CapturePhase.SAVED) return // a second tap does nothing
        val drafts = s.drafts.filter { it.title.isNotBlank() }
        _ui.update { it.copy(phase = CapturePhase.SAVED) }
        viewModelScope.launch {
            graph.tasks.saveCapture(
                CaptureEntity(
                    id = s.captureId, transcript = s.originalTranscript.ifBlank { s.transcript },
                    editedTranscript = s.transcript.takeIf { it != s.originalTranscript && s.originalTranscript.isNotBlank() },
                    extractor = s.outcome?.extraction?.extractor?.label ?: "manual", sttEngine = s.sttEngine,
                    createdAt = System.currentTimeMillis(), notes = s.outcome?.notices?.joinToString("\n")?.ifBlank { null },
                ),
                drafts,
            )
            onSaved()
            _ui.value = CaptureUi()
        }
    }
}
