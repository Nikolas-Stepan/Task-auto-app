package app.spillway.core.extract

import app.spillway.core.inference.GenerationParams
import app.spillway.core.inference.GenerativeLlm
import app.spillway.core.model.Clarification
import app.spillway.core.model.Provenance
import app.spillway.core.model.Purchase
import app.spillway.core.model.Sourced
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class LlmTask(
    val title: String,
    val source: String,
    val `when`: String? = null,
    val repeat: String? = null,
    val people: List<String> = emptyList(),
    val merchant: String? = null,
    val recipient: String? = null,
    val amount: String? = null,
    val quantity: Int? = null,
    val constraints: List<String> = emptyList(),
    val questions: List<String> = emptyList(),
)

@Serializable
data class LlmOutput(val tasks: List<LlmTask>)

/**
 * Extraction with the local LLM. Falls back to the rule-based parser (and says so) if the model output
 * cannot be parsed. All facts are grounded by [ExtractionValidator].
 */
class LlmExtractor(
    private val llm: GenerativeLlm,
    private val fallback: RuleBasedExtractor = RuleBasedExtractor(),
    private val ids: () -> String = { UUID.randomUUID().toString() },
) : TaskExtractor {
    override val info = ExtractorInfo(ExtractorKind.LOCAL_LLM, "On-device AI (${llm.info.displayName})")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override suspend fun extract(transcript: String, ctx: ExtractionContext): ExtractionResult {
        if (transcript.isBlank()) return ExtractionResult(transcript, emptyList(), info)
        val gen = llm.generate(
            LlmExtractionPrompt.prompt(transcript, ctx.now, ctx.zone),
            GenerationParams(maxTokens = 160 + 140 * TaskSplitter.split(transcript).size.coerceIn(1, 12), grammar = LlmExtractionPrompt.GRAMMAR),
        )
        val parsed = parse(gen.text)
            ?: return fallback.extract(transcript, ctx).copy(warnings = listOf("The on-device AI returned unreadable output; used the basic parser instead."))
        val validator = ExtractionValidator(transcript, ctx, ids)
        val drafts = parsed.tasks.mapNotNull { validator.ground(it) }
        val warnings = validator.warnings.toMutableList()
        if (drafts.isEmpty()) {
            return fallback.extract(transcript, ctx).copy(warnings = warnings + "The on-device AI found no tasks; used the basic parser instead.")
        }
        return ExtractionResult(transcript, drafts, info, warnings)
    }

    fun parse(raw: String): LlmOutput? {
        val text = raw.substringAfter("</think>").trim()
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.decodeFromString(LlmOutput.serializer(), text.substring(start, end + 1)) }.getOrNull()
    }
}

/**
 * Keeps only what the user actually said. Every phrase the model copies must be present in the transcript;
 * structured values are then derived deterministically from those phrases.
 */
class ExtractionValidator(private val transcript: String, private val ctx: ExtractionContext, private val ids: () -> String) {
    val warnings = mutableListOf<String>()
    private val norm = normalise(transcript)

    fun present(phrase: String?): Boolean = phrase != null && phrase.isNotBlank() && normalise(phrase) in norm

    fun ground(t: LlmTask): DraftTask? {
        val title = t.title.trim().take(120)
        if (title.isEmpty()) return null
        val source = if (present(t.source)) t.source.trim() else {
            warnings += "\"$title\": source words not found in transcript"
            title
        }
        // Deadlines & recurrence: parse the copied phrase (if it is real), else nothing.
        val parser = TemporalParser(ctx.now, ctx.zone)
        val whenPhrase = t.`when`?.takeIf { present(it) }
        val repeatPhrase = t.repeat?.takeIf { present(it) }
        if (t.`when` != null && whenPhrase == null) warnings += "\"$title\": ignored a time the transcript doesn't contain (\"${t.`when`}\")"
        if (t.repeat != null && repeatPhrase == null) warnings += "\"$title\": ignored a repetition the transcript doesn't contain (\"${t.repeat}\")"
        val temporal = parser.parse(listOfNotNull(repeatPhrase, whenPhrase).joinToString(" "))
        val clar = temporal.clarifications.toMutableList()
        if (whenPhrase != null && temporal.deadline == null && temporal.recurrence == null) {
            clar += Clarification("deadline", "When exactly is \"$whenPhrase\"?")
        }
        val people = t.people.filter { present(it) }.distinct().map { Sourced(it.trim(), Provenance.USER_STATED, it.trim()) }
        val amount = t.amount?.takeIf { present(it) }?.let { AmountParser.find(it) }
        val merchant = t.merchant?.takeIf { present(it) }
        val recipient = t.recipient?.takeIf { present(it) }
        val quantity = t.quantity?.takeIf { q -> Regex("\\b$q\\b").containsMatchIn(source) || numberWord(q)?.let { Regex("\\b$it\\b", RegexOption.IGNORE_CASE).containsMatchIn(source) } == true }
        val purchase = if (amount != null || merchant != null) Sourced(
            Purchase(quantity = quantity ?: amount?.quantity ?: 1, unitPrice = amount?.unit, item = amount?.item, merchant = merchant, recipient = recipient,
                country = PeopleFinder.purchaseContext(source).country),
            Provenance.USER_STATED, listOfNotNull(t.amount, merchant).joinToString(", "),
        ) else null
        // The model's questions are suggestions; keep the deterministic purchase checks too.
        clar += t.questions.filter { it.isNotBlank() }.take(3).map { Clarification("other", it.trim()) }
        if (purchase != null && merchant == null && clar.none { it.field == "merchant" }) clar += Clarification("merchant", "Which shop or website?")
        return DraftTask(
            localId = ids(),
            title = title.replaceFirstChar { it.uppercase() },
            notes = (t.constraints.filter { it.isNotBlank() } + temporal.notes).joinToString("\n").ifBlank { null },
            sourceText = source,
            deadline = temporal.deadline?.let { Sourced(it, Provenance.USER_STATED, whenPhrase) },
            recurrence = temporal.recurrence?.let { Sourced(it, Provenance.USER_STATED, repeatPhrase) },
            recurrenceUnspecified = temporal.recurrence == null,
            people = people,
            purchase = purchase,
            constraints = t.constraints,
            clarifications = clar.distinctBy { it.question },
        )
    }

    companion object {
        fun normalise(s: String) = s.lowercase().replace(Regex("[\\s\\p{Punct}—–’‘“”]+"), " ").trim()
        private fun numberWord(n: Int) = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten").getOrNull(n)
    }
}
