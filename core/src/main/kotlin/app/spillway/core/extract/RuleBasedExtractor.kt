package app.spillway.core.extract

import app.spillway.core.model.Clarification
import app.spillway.core.model.Provenance
import app.spillway.core.model.Purchase
import app.spillway.core.model.Sourced
import java.util.UUID

/**
 * Offline fallback that needs no model: deterministic splitting + parsing.
 * Shown in the UI as "Basic parser (no AI model)". Every extracted fact is grounded in the transcript.
 */
class RuleBasedExtractor(private val ids: () -> String = { UUID.randomUUID().toString() }) : TaskExtractor {
    override val info = ExtractorInfo(ExtractorKind.RULES, "Basic parser (no AI model)")

    override suspend fun extract(transcript: String, ctx: ExtractionContext): ExtractionResult {
        val segments = TaskSplitter.split(transcript)
        val tasks = segments.map { draftFromSegment(it, ctx) }
        val warnings = if (tasks.isEmpty() && transcript.isNotBlank()) listOf("No tasks recognised – add them manually.") else emptyList()
        return ExtractionResult(transcript, tasks, info, warnings)
    }

    fun draftFromSegment(segment: String, ctx: ExtractionContext, title: String? = null): DraftTask {
        val temporal = TemporalParser(ctx.now, ctx.zone).parse(segment)
        val amount = AmountParser.find(segment)
        val people = PeopleFinder.people(segment)
        val purchaseInfo = PeopleFinder.purchaseContext(segment)
        val clarifications = temporal.clarifications.toMutableList()

        var purchase: Sourced<Purchase>? = null
        val isPurchase = amount != null || PeopleFinder.isPurchaseVerb(segment)
        if (isPurchase && amount != null) {
            purchase = Sourced(
                Purchase(
                    quantity = amount.quantity ?: 1,
                    unitPrice = amount.unit,
                    item = amount.item,
                    merchant = purchaseInfo.namedMerchant,
                    recipient = purchaseInfo.recipient,
                    country = purchaseInfo.country,
                ),
                Provenance.USER_STATED, amount.span.text,
            )
        }
        if (isPurchase) {
            if (purchaseInfo.namedMerchant == null) {
                val described = purchaseInfo.merchantDescriptions
                clarifications += if (described.isNotEmpty())
                    Clarification("merchant", "Which exact shop do you mean by ${described.joinToString(" and ") { "\"$it\"" }}?")
                else Clarification("merchant", "Which shop or website should this be bought from?")
            }
            if (amount == null && (purchaseInfo.namedMerchant == null || purchaseInfo.isGift)) clarifications += Clarification("amount", "What budget or amount?")
            if (purchaseInfo.isGift && purchaseInfo.recipient == null) clarifications += Clarification("recipient", "Who is it for?")
        }

        val (cleanTitle, notes) = TitleMaker.make(segment, temporal.spans, temporal.recurrence != null)
        val noteLines = listOfNotNull(notes) + temporal.notes
        return DraftTask(
            localId = ids(),
            title = title ?: cleanTitle,
            notes = noteLines.joinToString("\n").ifBlank { null },
            sourceText = segment,
            deadline = temporal.deadline?.let { Sourced(it, Provenance.USER_STATED, temporal.deadlineEvidence?.text) },
            recurrence = temporal.recurrence?.let { Sourced(it, Provenance.USER_STATED, temporal.recurrenceEvidence?.text) },
            recurrenceUnspecified = temporal.recurrence == null,
            people = people.map { Sourced(it, Provenance.USER_STATED, it) },
            purchase = purchase,
            clarifications = clarifications.distinctBy { it.question },
        )
    }
}

/** Builds a short title by removing the time phrases (they are shown as structured fields instead). */
object TitleMaker {
    fun make(segment: String, spans: List<Span>, hasRecurrence: Boolean): Pair<String, String?> {
        var text = segment
        // Cut detail after a dash or colon into notes: "buy gift cards—one for X and one for Y".
        var notes: String? = null
        Regex("\\s*[—–:]\\s*|\\s+-\\s+").find(text)?.let { m ->
            if (m.range.first > 8) {
                notes = text.substring(m.range.last + 1).trim().ifEmpty { null }
                text = text.substring(0, m.range.first)
            }
        }
        for (s in spans.sortedByDescending { it.start }) {
            if (s.end <= text.length) text = text.removeRange(s.start, s.end)
        }
        text = text.replace(Regex("\\s+(on|by|at|this|for|before|until|in)\\s*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s{2,}"), " ").trim().trimEnd(',', '.', ';', ' ')
        if (text.isBlank()) text = segment
        if (text.length > 80) {
            notes = listOfNotNull(text, notes).joinToString(" — ")
            text = text.take(77).substringBeforeLast(' ') + "…"
        }
        return text.replaceFirstChar { it.uppercase() } to notes
    }
}

data class PurchaseContext(
    val namedMerchant: String?,
    val merchantDescriptions: List<String>,
    val recipient: String?,
    val country: String?,
    val isGift: Boolean,
)

object PeopleFinder {
    private val kin = setOf(
        "mum", "mom", "mother", "dad", "father", "mam", "mama", "papa", "grandma", "grandpa", "granny", "nan", "nana",
        "sister", "brother", "wife", "husband", "partner", "girlfriend", "boyfriend", "son", "daughter", "aunt", "uncle",
        "cousin", "boss", "landlord", "doctor", "dentist", "neighbour", "neighbor", "friend",
    )
    private val contactVerbs = "call|ring|phone|text|message|email|e-mail|whatsapp|meet|visit|ask|tell|remind|thank|congratulate|invite|contact|write to|reply to|talk to|see"
    private val countries = mapOf(
        "spanish" to "ES", "spain" to "ES", "slovak" to "SK", "slovakia" to "SK", "czech" to "CZ", "german" to "DE",
        "germany" to "DE", "austrian" to "AT", "austria" to "AT", "hungarian" to "HU", "hungary" to "HU", "french" to "FR",
        "france" to "FR", "italian" to "IT", "italy" to "IT", "uk" to "GB", "british" to "GB", "polish" to "PL", "poland" to "PL",
    )
    private val purchaseVerbs = Regex("\\b(buy|order|purchase|get me|pick up|book|pay for|top up)\\b", RegexOption.IGNORE_CASE)

    fun isPurchaseVerb(s: String) = purchaseVerbs.containsMatchIn(s) && !Regex("\\border (?:a |an )?(?:taxi|uber)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)

    fun people(segment: String): List<String> {
        val out = linkedSetOf<String>()
        val re = Regex("\\b(?:$contactVerbs)\\s+(?:my\\s+|the\\s+)?([A-Za-z][\\w'’-]*(?:\\s+[A-Z][\\w'’-]*)?)", RegexOption.IGNORE_CASE)
        for (m in re.findAll(segment)) {
            val candidate = m.groupValues[1]
            val firstWord = candidate.split(' ').first()
            if (firstWord.lowercase() in kin) out += firstWord
            else if (firstWord.first().isUpperCase() && firstWord.lowercase() !in setOf("the", "a", "an", "about", "back")) {
                // Keep a following capitalised surname ("Anna Novak"), drop lower-case words.
                val parts = candidate.split(' ').takeWhile { it.first().isUpperCase() }
                out += parts.joinToString(" ")
            }
        }
        // Recipients: "for Mum", "for Anna's birthday".
        Regex("\\bfor (?:my\\s+)?([A-Z][\\w-]+|${kin.joinToString("|")})(?:'s)?\\b").findAll(segment).forEach { m ->
            val w = m.groupValues[1]
            if (w.lowercase() in kin || (w.first().isUpperCase() && w.lowercase() !in countries && w.lowercase() !in setOf("christmas", "easter"))) out += w
        }
        return out.toList()
    }

    fun purchaseContext(segment: String): PurchaseContext {
        val lower = segment.lowercase()
        val isGift = Regex("\\b(gift|present|voucher|birthday)\\b").containsMatchIn(lower)
        // Named merchant: "from Amazon", "at Zara" (capitalised).
        val named = Regex("\\b(?:from|at|on)\\s+([A-Z][\\w&'.-]+(?:\\s+[A-Z][\\w&'.-]+)?)").find(segment)?.groupValues?.get(1)
            ?.takeIf { it.lowercase() !in countries && !it.lowercase().matches(Regex("monday|tuesday|wednesday|thursday|friday|saturday|sunday|christmas")) }
        // Descriptions like "a Spanish retailer", "a large bookstore in Slovakia".
        val desc = Regex("\\b(?:for|from|at)\\s+(an?\\s+[a-z ]*?(?:retailer|shop|store|bookstore|bookshop|website|merchant|supermarket|brand|restaurant)(?:\\s+in\\s+[A-Z][a-z]+)?)", RegexOption.IGNORE_CASE)
            .findAll(segment).map { it.groupValues[1].trim() }.toList()
        val country = countries.entries.firstOrNull { Regex("\\b${it.key}\\b").containsMatchIn(lower) }?.value
        val recipient = Regex("\\bfor (?:my\\s+)?(${kin.joinToString("|")}|[A-Z][a-z]+)(?:'s)?\\b").findAll(segment)
            .map { it.groupValues[1] }
            .firstOrNull { it.lowercase() !in countries && it.lowercase() !in setOf("christmas", "easter", "a", "an") }
        return PurchaseContext(named, desc, recipient, country, isGift)
    }
}
