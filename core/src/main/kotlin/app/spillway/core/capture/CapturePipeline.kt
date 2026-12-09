package app.spillway.core.capture

import app.spillway.core.automation.ShoppingGrouper
import app.spillway.core.automation.SpokenCues
import app.spillway.core.decision.DecisionInput
import app.spillway.core.decision.DecisionModel
import app.spillway.core.extract.DraftTask
import app.spillway.core.extract.ExtractionContext
import app.spillway.core.extract.ExtractionResult
import app.spillway.core.extract.RuleBasedExtractor
import app.spillway.core.extract.TaskExtractor
import app.spillway.core.inference.EngineInfo
import app.spillway.core.inference.InferenceStats
import app.spillway.core.inference.SpeechToText
import app.spillway.core.model.Provenance
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Sourced
import app.spillway.core.reminder.ReminderEngine
import java.time.temporal.ChronoUnit

/**
 * A model that is loaded only while a stage needs it. [acquire] loads (or returns null with a reason if it is
 * not installed / unsupported / fails to load); [release] frees its memory before the next stage starts.
 */
interface ModelSlot<T> {
    suspend fun acquire(): Acquired<T>
    suspend fun release()
}

sealed interface Acquired<out T> {
    data class Ready<T>(val model: T) : Acquired<T>
    data class Unavailable(val state: String, val reason: String) : Acquired<Nothing>
}

enum class Stage { TRANSCRIBING, EXTRACTING, DECIDING, DONE }

data class StageReport(val stage: Stage, val engine: String, val ms: Long, val note: String? = null, val stats: InferenceStats? = null)

data class CaptureOutcome(
    val transcript: String,
    val extraction: ExtractionResult,
    val reports: List<StageReport>,
    /** Shown to the user when something fell back (e.g. "On-device AI not installed – used the basic parser"). */
    val notices: List<String>,
    val decisionEngine: EngineInfo?,
)

/**
 * Speech → tasks, strictly one model at a time (8 GB phones cannot hold Whisper and a 1.7B LLM together
 * comfortably next to the UI). Every fallback is reported, never hidden.
 */
class CapturePipeline(
    private val stt: ModelSlot<SpeechToText>?,
    private val llmExtractor: ModelSlot<TaskExtractor>?,
    private val decision: ModelSlot<DecisionModel>?,
    private val engine: ReminderEngine,
    private val clock: () -> Long = System::currentTimeMillis,
    private val rules: TaskExtractor = RuleBasedExtractor(),
    /** Group plain "buy X" items into one shopping slip with a checklist. */
    private val groupShopping: Boolean = true,
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
) {
    sealed interface TranscribeResult {
        data class Text(val text: String, val report: StageReport) : TranscribeResult
        data class NoModel(val reason: String) : TranscribeResult
    }

    suspend fun transcribe(pcm16k: FloatArray, languageHint: String? = null, onStage: (Stage) -> Unit = {}): TranscribeResult {
        onStage(Stage.TRANSCRIBING)
        val slot = stt ?: return TranscribeResult.NoModel("No speech model is set up. Type your thoughts instead, or install one in Models.")
        val t0 = clock()
        try {
            return when (val a = slot.acquire()) {
                is Acquired.Unavailable -> TranscribeResult.NoModel("Speech model ${a.state}: ${a.reason}")
                is Acquired.Ready -> {
                    val r = a.model.transcribe(pcm16k, languageHint)
                    TranscribeResult.Text(r.text.trim(), StageReport(Stage.TRANSCRIBING, a.model.info.displayName, clock() - t0, stats = r.stats))
                }
            }
        } finally {
            slot.release()
        }
    }

    /** Transcript (spoken or typed, possibly edited) → editable draft cards. */
    suspend fun extract(transcript: String, ctx: ExtractionContext, onStage: (Stage) -> Unit = {}): CaptureOutcome {
        val notices = mutableListOf<String>()
        val reports = mutableListOf<StageReport>()

        onStage(Stage.EXTRACTING)
        var t0 = clock()
        val extraction = run {
            val slot = llmExtractor
            if (slot == null) {
                notices += "On-device AI is off – tasks were split by the basic parser."
                return@run rules.extract(transcript, ctx)
            }
            try {
                when (val a = slot.acquire()) {
                    is Acquired.Unavailable -> {
                        notices += "On-device AI ${a.state} (${a.reason}) – tasks were split by the basic parser."
                        rules.extract(transcript, ctx)
                    }
                    is Acquired.Ready -> runCatching { a.model.extract(transcript, ctx) }.getOrElse { e ->
                        notices += "On-device AI failed (${e.message ?: e::class.simpleName}) – tasks were split by the basic parser."
                        rules.extract(transcript, ctx)
                    }
                }
            } finally {
                slot.release()
            }
        }
        notices += extraction.warnings
        reports += StageReport(Stage.EXTRACTING, extraction.extractor.label, clock() - t0)

        onStage(Stage.DECIDING)
        t0 = clock()
        var decisionInfo: EngineInfo? = null
        val decided = decision?.let { slot ->
            try {
                when (val a = slot.acquire()) {
                    is Acquired.Unavailable -> { notices += "Decision model ${a.state} – categories and reminder suggestions use defaults."; null }
                    is Acquired.Ready -> { decisionInfo = a.model.info; extraction.tasks.map { applyDecision(it, a.model, ctx) } }
                }
            } finally {
                slot.release()
            }
        } ?: extraction.tasks.map { applyDefaults(it, ctx) }
        // What was said out loud ("urgent", "set an alarm") beats the model's guess.
        val cued = decided.map(SpokenCues::apply)
        val final = if (groupShopping) ShoppingGrouper.group(cued, newId) else cued
        if (final.size < cued.size) notices += "Grouped ${cued.size - final.size + final.count { it.checklist.isNotEmpty() }} items into a shopping list."
        reports += StageReport(Stage.DECIDING, decisionInfo?.displayName ?: "Defaults", clock() - t0)
        onStage(Stage.DONE)
        return CaptureOutcome(transcript, extraction.copy(tasks = final), reports, notices.distinct(), decisionInfo)
    }

    private fun applyDefaults(d: DraftTask, ctx: ExtractionContext) =
        d.copy(reminder = engine.defaultPolicy(d.deadline?.value, ctx.now, ctx.zone))

    private fun applyDecision(d: DraftTask, model: DecisionModel, ctx: ExtractionContext): DraftTask {
        val today = ctx.now.atZone(ctx.zone).toLocalDate()
        val dl = d.deadline?.value
        val dec = model.decide(
            DecisionInput(
                title = d.title, sourceText = d.sourceText,
                deadlineDaysAway = dl?.let { ChronoUnit.DAYS.between(today, it.date).toInt() },
                hasTime = dl?.time != null, partOfDay = dl?.notBefore != null,
                isRecurring = d.recurrence != null, hasAmount = d.purchase?.value?.unitPrice != null,
                hasNamedMerchant = d.purchase?.value?.merchant != null, hasPeople = d.people.isNotEmpty(),
                openQuestions = d.clarifications.size,
            ),
        )
        val fallback = engine.defaultPolicy(dl, ctx.now, ctx.zone)
        // A suggested reminder interval only replaces the default when the model is reasonably sure.
        val reminder = if (dec.reminderPreset.confidence >= 0.6f && dec.reminderPreset.value != ReminderPreset.CUSTOM) {
            ReminderPolicy(dec.reminderPreset.value.defaultInterval, dec.reminderPreset.value, Provenance.AI_SUGGESTED)
        } else fallback
        return d.copy(
            category = Sourced(dec.category.value, Provenance.AI_SUGGESTED, "confidence ${(dec.category.confidence * 100).toInt()}%"),
            urgency = Sourced(dec.urgency.value, Provenance.AI_SUGGESTED, "confidence ${(dec.urgency.confidence * 100).toInt()}%"),
            reminder = reminder,
            needsClarification = d.clarifications.isNotEmpty() || (dec.needsClarification.value && dec.needsClarification.confidence >= 0.7f),
        )
    }
}
