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
        val validator = ExtractionValidator(transcript, ctx, ids)
        val warnings = mutableListOf<String>()
        val llmTasks = mutableListOf<LlmTask>()
        var unreadable = 0
        val chunks = chunks(transcript)
        for (chunk in chunks) {
            val gen = llm.generate(
                LlmExtractionPrompt.prompt(chunk, ctx.now, ctx.zone),
                GenerationParams(maxTokens = outputBudget(chunk), grammar = LlmExtractionPrompt.GRAMMAR),
            )
            val parsed = parse(gen.text)
            if (parsed == null) { unreadable++; continue }
            if (parsed.truncated) warnings += "The on-device AI ran out of room part-way; the rest was split by the basic parser."
            llmTasks += parsed.output.tasks
        }
        if (unreadable == chunks.size) {
            return fallback.extract(transcript, ctx).copy(warnings = listOf("The on-device AI returned unreadable output; used the basic parser instead."))
        }

        // Ground every task, and undo merges of clearly separate actions ("call the bank and pay the rent").
        val drafts = mutableListOf<DraftTask>()
        for (t in llmTasks) {
            val pieces = if (validator.present(t.source)) TaskSplitter.split(t.source) else emptyList()
            if (pieces.size > 1) drafts += pieces.map { fallback.draftFromSegment(it, ctx) }
            else validator.ground(t)?.let { drafts += it }
        }
        warnings += validator.warnings

        // Anything said that no task covers is added by the basic parser, so nothing is silently dropped.
        val missed = uncovered(transcript, drafts.map { it.sourceText })
        if (missed.isNotEmpty()) {
            drafts += missed.map { fallback.draftFromSegment(it, ctx) }
            warnings += if (missed.size == 1) "Added 1 slip the on-device AI missed – check it." else "Added ${missed.size} slips the on-device AI missed – check them."
        }
        if (drafts.isEmpty()) {
            return fallback.extract(transcript, ctx).copy(warnings = warnings + "The on-device AI found no tasks; used the basic parser instead.")
        }
        // Keep the order things were said in.
        val order = ExtractionValidator.normalise(transcript)
        drafts.sortBy { d -> order.indexOf(ExtractionValidator.normalise(d.sourceText)).let { if (it < 0) Int.MAX_VALUE else it } }
        return ExtractionResult(transcript, drafts, info, warnings.distinct())
    }

    data class Parsed(val output: LlmOutput, val truncated: Boolean)

    /**
     * Reads the model's JSON. If generation stopped part-way, the complete task objects are still kept
     * (the grammar guarantees each completed object is well-formed).
     */
    fun parse(raw: String): Parsed? {
        val text = raw.substringAfter("</think>").trim()
        val start = text.indexOf('{'); if (start < 0) return null
        val end = text.lastIndexOf('}')
        if (end > start) runCatching { json.decodeFromString(LlmOutput.serializer(), text.substring(start, end + 1)) }.getOrNull()?.let { return Parsed(it, false) }
        // Salvage: decode each complete {...} inside the "tasks" array.
        val arr = text.indexOf('[', start).takeIf { it >= 0 } ?: return null
        val tasks = mutableListOf<LlmTask>()
        var depth = 0; var inStr = false; var esc = false; var objStart = -1
        for (i in arr + 1 until text.length) {
            val c = text[i]
            if (inStr) { if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false; continue }
            when (c) {
                '"' -> inStr = true
                '{' -> { if (depth == 0) objStart = i; depth++ }
                '}' -> { depth--; if (depth == 0 && objStart >= 0) {
                    runCatching { json.decodeFromString(LlmTask.serializer(), text.substring(objStart, i + 1)) }.getOrNull()?.let { tasks += it }
                    objStart = -1
                } }
                ']' -> if (depth == 0) break
            }
        }
        return if (tasks.isEmpty()) null else Parsed(LlmOutput(tasks), true)
    }

    companion object {
        /** Characters per model call; longer dictations are sent in sentence-aligned pieces. */
        const val CHUNK_CHARS = 900

        /** Output room for a piece of transcript: ~90 tokens per task, generously estimated from its length. */
        fun outputBudget(chunk: String): Int {
            val words = chunk.trim().split(Regex("\\s+")).size
            val likelyTasks = maxOf(TaskSplitter.split(chunk).size, words / 5, 1)
            return (200 + 95 * likelyTasks).coerceIn(500, 2400)
        }

        fun chunks(transcript: String): List<String> {
            val text = transcript.replace(Regex("\\s+"), " ").trim()
            if (text.length <= CHUNK_CHARS) return listOf(text)
            // Sentence boundaries first; a run-on sentence (no punctuation) is cut between task segments.
            val units = text.split(Regex("(?<=[.!?;])\\s+")).flatMap { s -> if (s.length <= CHUNK_CHARS) listOf(s) else TaskSplitter.splitKeepingWords(s) }
            val out = mutableListOf<String>(); val cur = StringBuilder()
            for (u in units) {
                if (cur.isNotEmpty() && cur.length + 1 + u.length > CHUNK_CHARS) { out += cur.toString(); cur.clear() }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(u)
            }
            if (cur.isNotEmpty()) out += cur.toString()
            return out
        }

        private val stop = setOf("the", "a", "an", "to", "and", "for", "of", "on", "in", "at", "my", "i", "me", "it", "is", "be", "need", "have", "also", "then", "with", "about", "by", "this", "that", "some", "up")
        private fun content(s: String) = ExtractionValidator.normalise(s).split(' ').filter { it.length > 1 && it !in stop }

        /** Segments of the transcript whose words appear in none of the tasks. */
        fun uncovered(transcript: String, sources: List<String>): List<String> {
            val covered = sources.flatMap { content(it) }.toHashSet()
            return TaskSplitter.split(transcript).filter { seg ->
                val words = content(seg)
                words.size >= 2 && words.count { it in covered } * 2 < words.size
            }
        }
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
