package app.spillway.core.extract

import app.spillway.core.model.Category
import app.spillway.core.model.Clarification
import app.spillway.core.model.Deadline
import app.spillway.core.model.Purchase
import app.spillway.core.model.RecurrenceRule
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.Sourced
import app.spillway.core.model.Urgency
import kotlinx.serialization.Serializable

/** An editable task card produced from a transcript, before the user saves it. */
@Serializable
data class DraftTask(
    val localId: String,
    val title: String,
    val notes: String? = null,
    /** The words of the transcript this task came from. */
    val sourceText: String,
    val deadline: Sourced<Deadline>? = null,
    val recurrence: Sourced<RecurrenceRule>? = null,
    /** Nothing was said about repetition (we show "one-off unless you say otherwise"). */
    val recurrenceUnspecified: Boolean = true,
    val people: List<Sourced<String>> = emptyList(),
    val purchase: Sourced<Purchase>? = null,
    val constraints: List<String> = emptyList(),
    val clarifications: List<Clarification> = emptyList(),
    // Filled by the decision model (always AI_SUGGESTED unless the user edits them).
    val category: Sourced<Category>? = null,
    val urgency: Sourced<Urgency>? = null,
    val reminder: ReminderPolicy? = null,
    val needsClarification: Boolean = clarifications.isNotEmpty(),
    /** Set when several spoken items were grouped into one list slip (e.g. shopping). */
    val checklist: List<app.spillway.core.model.CheckItem> = emptyList(),
    /** Alert style the user asked for out loud ("set an alarm"). */
    val alert: app.spillway.core.model.AlertStyle? = null,
)

@Serializable
enum class ExtractorKind { LOCAL_LLM, RULES }

@Serializable
data class ExtractorInfo(val kind: ExtractorKind, val label: String)

@Serializable
data class ExtractionResult(
    val transcript: String,
    val tasks: List<DraftTask>,
    val extractor: ExtractorInfo,
    val warnings: List<String> = emptyList(),
)

interface TaskExtractor {
    val info: ExtractorInfo
    suspend fun extract(transcript: String, ctx: ExtractionContext): ExtractionResult
}

data class ExtractionContext(val now: java.time.Instant, val zone: java.time.ZoneId)
