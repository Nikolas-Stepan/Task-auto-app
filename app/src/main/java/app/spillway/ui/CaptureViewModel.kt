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
            recognizer.start(graph.settings.current.speechLanguage) { ev ->
                when (ev) {
                    is SystemRecognizer.Event.Partial -> _ui.update { it.copy(partial = ev.text) }
                    is SystemRecognizer.Event.Final -> {
                        val text = (ev.text.ifBlank { _ui.value.partial }).trim()
                        _ui.update { it.copy(phase = CapturePhase.EDITING, originalTranscript = text, transcript = text, sttEngine = "Android on-device speech recognition", partial = "") }
                        recognizer.stop()
                    }
                    is SystemRecognizer.Event.Error -> {
                        val partial = _ui.value.partial
                        _ui.update { it.copy(phase = CapturePhase.EDITING, originalTranscript = partial, transcript = partial, message = ev.message) }
                        recognizer.stop()
                    }
                }
            }
            true
        } else {
            _ui.update { it.copy(phase = CapturePhase.EDITING, message = "No speech model installed yet – type your thoughts, or download one in Models.") }
            false
        }
    }

    fun stopRecording() {
        if (_ui.value.usingSystemRecognizer) { recognizer.finish(); return }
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
