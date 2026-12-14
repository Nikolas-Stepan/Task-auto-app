package app.spillway.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.spillway.SpillwayApp
import app.spillway.audio.AudioCapture
import app.spillway.audio.ContinuousDictation
import app.spillway.core.capture.CapturePipeline
import app.spillway.core.capture.CaptureOutcome
import app.spillway.core.capture.Stage
import app.spillway.core.extract.DraftTask
import app.spillway.core.extract.ExtractionContext
import app.spillway.data.CaptureEntity
import kotlinx.coroutines.CancellationException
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
    private val dictation = ContinuousDictation(app)
    private val _ui = MutableStateFlow(CaptureUi())
    val ui: StateFlow<CaptureUi> = _ui
    private var work: Job? = null
    private var pipeline: CapturePipeline? = null

    fun reset() { cancel(); pipeline = null; _ui.value = CaptureUi() }

    override fun onCleared() {
        cancel()
        super.onCleared()
    }

    fun speechEngineReady(): Boolean = graph.settings.current.activeSpeechModelId?.let { id -> graph.models.spec(id)?.let { graph.models.downloader.installed(it) } } != null

    fun systemRecognizerAvailable() = graph.settings.current.allowSystemRecognizer && dictation.isAvailable()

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
            dictation.start(graph.settings.current.speechLanguage,
                onPartial = { p -> _ui.update { it.copy(partial = p) } },
                onDone = { text, error -> finishSystemRecognition(text, error) })
            true
        } else {
            _ui.update { it.copy(phase = CapturePhase.EDITING, message = "No speech model installed yet – type your thoughts, or download one in Models.") }
            false
        }
    }

    private fun finishSystemRecognition(text: String, message: String?) {
        _ui.update {
            it.copy(phase = CapturePhase.EDITING, originalTranscript = text, transcript = text, partial = "",
                sttEngine = if (text.isNotBlank()) "Android on-device speech recognition" else null,
                message = message ?: if (text.isBlank()) "Didn't catch any words. Try again or type." else null)
        }
    }

    fun stopRecording() {
        if (_ui.value.usingSystemRecognizer) { dictation.finish(); return }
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
        work = null
        if (audio.isRecording) audio.cancel()
        dictation.cancel()
        _ui.update {
            when (it.phase) {
                CapturePhase.EXTRACTING -> it.copy(phase = CapturePhase.EDITING, stage = null)
                CapturePhase.RECORDING, CapturePhase.TRANSCRIBING -> it.copy(phase = CapturePhase.IDLE, partial = "", usingSystemRecognizer = false)
                else -> it
            }
        }
    }

    fun editTranscript(text: String) = _ui.update {
        if (it.transcript == text) it
        else it.copy(transcript = text, phase = CapturePhase.EDITING, drafts = emptyList(), outcome = null)
    }

    /** Keep a note intact when the author doesn't want the parser to split a list. */
    fun keepAsOne(onDone: () -> Unit) {
        val s = _ui.value
        val text = s.transcript.trim()
        if (s.phase != CapturePhase.EDITING || text.isEmpty()) return
        val line = text.lineSequence().first().trim()
        val title = if (line.length <= 90) line else line.take(87).substringBeforeLast(' ') + "…"
        val notes = if (title == line) text.substringAfter('\n', "").trim() else text
        val draft = DraftTask(UUID.randomUUID().toString(), title, notes = notes.ifEmpty { null }, sourceText = text)
        _ui.value = s.copy(phase = CapturePhase.REVIEW, drafts = listOf(draft), outcome = null, message = null)
        onDone()
    }

    fun extract(onDone: () -> Unit) {
        val text = _ui.value.transcript.trim()
        if (text.isEmpty() || _ui.value.phase == CapturePhase.EXTRACTING) return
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

    fun save(onSaved: (String) -> Unit) {
        val s = _ui.value
        if (s.phase == CapturePhase.SAVED) return // a second tap does nothing
        val drafts = s.drafts.filter { it.title.isNotBlank() }
        if (drafts.isEmpty()) return
        _ui.update { it.copy(phase = CapturePhase.SAVED, message = null) }
        viewModelScope.launch {
            val summary = try {
                graph.tasks.saveCaptureDetailed(
                    CaptureEntity(
                        id = s.captureId, transcript = s.originalTranscript.ifBlank { s.transcript },
                        editedTranscript = s.transcript.takeIf { it != s.originalTranscript && s.originalTranscript.isNotBlank() },
                        extractor = s.outcome?.extraction?.extractor?.label ?: "manual", sttEngine = s.sttEngine,
                        createdAt = System.currentTimeMillis(), notes = s.outcome?.notices?.joinToString("\n")?.ifBlank { null },
                    ),
                    drafts,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(phase = CapturePhase.REVIEW, message = "Could not save your tasks. Check available storage and try again.") }
                return@launch
            }
            // Filing is already committed. A failed suggestion or notification must not cause a second save.
            runCatching { graph.afterFiling.handle(summary) }
            val message = if (summary.merged.isNotEmpty()) "Updated an existing slip" else if (summary.created.size == 1) "Filed 1 slip" else "Filed ${summary.created.size} slips"
            _ui.value = CaptureUi()
            pipeline = null
            onSaved(message)
        }
    }
}
