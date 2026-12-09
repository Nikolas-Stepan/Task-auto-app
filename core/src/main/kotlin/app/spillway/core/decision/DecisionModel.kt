package app.spillway.core.decision

import app.spillway.core.inference.EngineInfo
import app.spillway.core.model.Category
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Urgency
import kotlinx.serialization.Serializable

/** Role 3: the small decision model. Separate from [app.spillway.core.inference.GenerativeLlm] by design. */
interface DecisionModel {
    val info: EngineInfo
    /** Human-readable provenance shown in Settings (e.g. that this is a fallback for Laya). */
    val disclosure: String
    fun decide(input: DecisionInput): Decision
}

@Serializable
enum class RecurrenceHint { ONE_OFF, OFTEN_RECURRING }

data class DecisionInput(
    val title: String,
    val sourceText: String,
    val deadlineDaysAway: Int?,
    val hasTime: Boolean,
    val partOfDay: Boolean,
    val isRecurring: Boolean,
    val hasAmount: Boolean,
    val hasNamedMerchant: Boolean,
    val hasPeople: Boolean,
    val openQuestions: Int,
)

data class Scored<T>(val value: T, val confidence: Float)

data class Decision(
    val category: Scored<Category>,
    val urgency: Scored<Urgency>,
    /** A *suggestion* only – recurrence is never applied unless the user said so or accepts it. */
    val recurrenceHint: Scored<RecurrenceHint>,
    val reminderPreset: Scored<ReminderPreset>,
    val needsClarification: Scored<Boolean>,
)
