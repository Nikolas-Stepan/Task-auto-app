package app.spillway.core.automation

import app.spillway.core.extract.DraftTask
import app.spillway.core.model.AlertStyle
import app.spillway.core.model.Category
import app.spillway.core.model.CheckItem
import app.spillway.core.model.Frequency
import app.spillway.core.model.Provenance
import app.spillway.core.model.Sourced
import app.spillway.core.model.Task
import app.spillway.core.model.Urgency
import java.time.Duration
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/*
 * Small, deterministic automations that run on the phone without any extra buttons. Each one is a pure
 * function so it can be tested; the app decides when to call it.
 */

/** Loose "is this the same task?" matching on content words. */
object TextMatch {
    private val stop = setOf(
        "the", "a", "an", "to", "my", "for", "and", "of", "on", "in", "at", "with", "some", "me", "i", "need",
        "remember", "please", "up", "it", "this", "that", "our", "your", "his", "her", "their", "again", "also",
        "today", "tomorrow", "tonight", "later", "soon", "go", "do", "make", "sure", "about", "from", "by",
        "before", "after", "so", "if", "be", "is", "are", "was", "will", "can", "could", "should", "just",
    )

    private fun stem(w: String): String = when {
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 4 && w.endsWith("es") && !w.endsWith("ses") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    fun tokens(s: String): Set<String> =
        s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 && it !in stop }.map(::stem).toSet()

    fun similarity(a: String, b: String): Double {
        val ta = tokens(a); val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0.0
        return (ta intersect tb).size.toDouble() / (ta union tb).size
    }

    /** Same task said differently: "call mum" ~ "call mum about dinner", but not "call mum" ~ "call dad". */
    fun sameTask(a: String, b: String): Boolean {
        val ta = tokens(a); val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return false
        val (small, large) = if (ta.size <= tb.size) ta to tb else tb to ta
        if (small.size >= 2 && large.containsAll(small) && large.size - small.size <= 1) return true
        return similarity(a, b) >= 0.75
    }
}

/** Things said out loud that set urgency or how hard the reminder interrupts. */
object SpokenCues {
    private val alarm = Regex(
        "\\b(set (?:an|a|the) alarm|with an alarm|as an alarm|alarm me|ring me|wake me(?: up)?|make (?:it|sure it) rings?|" +
            "remind me loud(?:ly)?|loud reminder|(?:don't|dont|do not) let me forget)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val popup = Regex("\\bpop[- ]?up\\b", RegexOption.IGNORE_CASE)
    private val low = Regex("\\b(no rush|not urgent|low priority|whenever i can|whenever you can|no hurry)\\b", RegexOption.IGNORE_CASE)
    private val urgent = Regex(
        "\\b(urgent(?:ly)?|asap|as soon as possible|right away|immediately|top priority|high priority|" +
            "(?:really|very|super) important|critical)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val titleLead = Regex("^(?:set (?:an|a) alarm (?:to|for)|alarm me to|ring me to|wake me up to)\\s+", RegexOption.IGNORE_CASE)

    fun apply(d: DraftTask): DraftTask {
        val text = d.sourceText.ifBlank { d.title }
        var out = d
        alarm.find(text)?.let { out = out.copy(alert = AlertStyle.ALARM) }
            ?: popup.find(text)?.let { out = out.copy(alert = AlertStyle.POPUP) }
        val lowHit = low.find(text)
        val urgentHit = if (lowHit == null) urgent.find(text) else null
        when {
            lowHit != null -> out = out.copy(urgency = Sourced(Urgency.LOW, Provenance.USER_STATED, lowHit.value))
            urgentHit != null -> out = out.copy(urgency = Sourced(Urgency.HIGH, Provenance.USER_STATED, urgentHit.value))
        }
        val cleaned = out.title.replace(titleLead, "")
        if (cleaned != out.title && cleaned.isNotBlank()) out = out.copy(title = cleaned.replaceFirstChar { it.uppercase() })
        return out
    }
}

/** "Buy milk … buy eggs … buy batteries" → one shopping slip with a checklist. */
object ShoppingGrouper {
    private val buyVerb = Regex("^(?:buy|order)\\s+(?:some\\s+|more\\s+|a\\s+|an\\s+|the\\s+|new\\s+)?(.+)$", RegexOption.IGNORE_CASE)
    private val anyVerb = Regex(
        "^(?:buy|order|get|grab|pick up|pickup)\\s+(?:some\\s+|more\\s+|a\\s+|an\\s+|the\\s+|new\\s+)?(.+?)(?:\\s+(?:at|from)\\s+.+)?$",
        RegexOption.IGNORE_CASE,
    )

    /** A plain item to buy: no price, no recipient, no set time, nothing recurring, no people involved. */
    fun isListItem(d: DraftTask): Boolean {
        val p = d.purchase?.value
        if (p?.unitPrice != null || p?.recipient != null) return false
        if (d.deadline?.value?.time != null || d.recurrence != null || d.people.isNotEmpty() || d.checklist.isNotEmpty()) return false
        if (d.alert != null) return false
        return buyVerb.matches(d.title.trim()) || (d.category?.value == Category.PURCHASE && anyVerb.matches(d.title.trim()))
    }

    fun itemText(d: DraftTask): String {
        val t = d.title.trim()
        val raw = anyVerb.matchEntire(t)?.groupValues?.get(1) ?: d.purchase?.value?.item ?: t
        return raw.trim().trimEnd('.', ',').replaceFirstChar { it.uppercase() }
    }

    private val atShop = Regex("\\s(?:at|from)\\s+(?:the\\s+)?([^,]+?)\\s*\\.?$", RegexOption.IGNORE_CASE)

    /** The shop: from the extractor, else "… at Lidl" / "… from the market" at the end of the title. */
    fun merchantOf(d: DraftTask): String? = d.purchase?.value?.merchant?.trim()?.takeIf { it.isNotEmpty() }
        ?: atShop.find(d.title.trim())?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() && !notAShop.containsMatchIn(it) }?.replaceFirstChar { it.uppercase() }

    // "at the weekend", "at lunch", "at 5", "from home" are times or places, not shops.
    private val notAShop = Regex(
        "^(?:weekend|night|lunch(?:time)?|noon|midnight|home|work|the latest|latest|last|once|some point|end\\b|\\d)",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The items in one "buy …": "milk, eggs and bread" is three. Only split when there is a comma, so
     * "salt and vinegar crisps" or "fish and chips" stay one item.
     */
    fun itemsOf(d: DraftTask): List<String> {
        val text = itemText(d)
        if (!text.contains(',')) return listOf(text)
        return text.split(Regex(",\\s*(?:and\\s+)?|\\s+and\\s+"))
            .map { it.trim().removePrefix("some ").trim().trimEnd('.') }
            .filter { it.isNotEmpty() }
            .map { it.replaceFirstChar { c -> c.uppercase() } }
    }

    fun listTitle(merchant: String?) = if (merchant == null) "Shopping" else "Shopping at $merchant"

    /** Groups two or more plain items (per shop) into one list slip, keeping the order things were said. */
    fun group(drafts: List<DraftTask>, newId: () -> String): List<DraftTask> {
        val groups = drafts.filter(::isListItem).groupBy { merchantOf(it)?.lowercase() }.filterValues { m -> m.sumOf { itemsOf(it).size } >= 2 }
        if (groups.isEmpty()) return drafts
        val out = mutableListOf<DraftTask>()
        val emitted = mutableSetOf<String?>()
        for (d in drafts) {
            val key = if (isListItem(d)) merchantOf(d)?.lowercase() else null
            val members = if (isListItem(d)) groups[key] else null
            if (members == null) { out += d; continue }
            if (key in emitted) continue
            emitted += key
            val first = members.first()
            val deadline = members.mapNotNull { it.deadline }.minByOrNull { it.value.date }
            // A tick-box grocery list has no single budget: drop the per-item "What budget or amount?".
            val questions = members.flatMap { it.clarifications }.filter { it.field != "amount" }.distinctBy { it.question }
            out += first.copy(
                localId = newId(),
                title = listTitle(merchantOf(first)),
                sourceText = members.joinToString(" ") { it.sourceText },
                checklist = members.flatMap(::itemsOf).distinctBy { it.lowercase() }.map { CheckItem(it) },
                deadline = deadline,
                category = Sourced(Category.PURCHASE, first.category?.provenance ?: Provenance.AI_SUGGESTED),
                urgency = members.mapNotNull { it.urgency }.maxByOrNull { it.value.ordinal } ?: first.urgency,
                purchase = null,
                clarifications = questions,
                needsClarification = questions.isNotEmpty(),
            )
        }
        return out
    }
}

/** Something added again and again on a regular rhythm → offer to make it repeat. */
object RepeatDetector {
    data class Suggestion(val frequency: Frequency, val interval: Int, val times: Int) {
        val label: String get() = when {
            frequency == Frequency.DAILY -> "every day"
            frequency == Frequency.WEEKLY && interval == 1 -> "every week"
            frequency == Frequency.WEEKLY -> "every $interval weeks"
            else -> "every month"
        }
    }

    /** [history]: titles and the dates they were added (earlier tasks, done or not). */
    fun suggest(title: String, history: List<Pair<String, LocalDate>>, today: LocalDate): Suggestion? {
        val dates = (history.filter { TextMatch.sameTask(it.first, title) }.map { it.second } + today)
            .distinct().sorted().takeLast(4)
        if (dates.size < 3) return null
        val gaps = dates.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b) }
        return when {
            gaps.all { it == 1L } && dates.size >= 3 -> Suggestion(Frequency.DAILY, 1, dates.size)
            gaps.all { it in 6L..8L } -> Suggestion(Frequency.WEEKLY, 1, dates.size)
            gaps.all { it in 13L..15L } -> Suggestion(Frequency.WEEKLY, 2, dates.size)
            gaps.all { it in 27L..33L } -> Suggestion(Frequency.MONTHLY, 1, dates.size)
            else -> null
        }
    }
}

/** "Ask Peter for the invoice" done → a check-back a few days later. */
object FollowUps {
    data class Spec(val title: String, val after: Duration, val person: String)

    private val ask = Regex(
        "^(?:ask|request|chase|remind)\\s+(.+?)\\s+(for|to send(?: me)?|to give(?: me)?|to return|to pay(?: me)?(?: back)?|about)\\s+(.+)$",
        RegexOption.IGNORE_CASE,
    )
    private val send = Regex(
        "^(?:email|e-mail|text|message|write to|send (?:an email|a message|a text) to)\\s+(.+?)\\s+(?:about|regarding|re|asking (?:about|for))\\s+(.+)$",
        RegexOption.IGNORE_CASE,
    )

    fun forCompleted(task: Task, after: Duration = Duration.ofDays(3)): Spec? {
        if (task.followUpOf != null || task.recurrence != null) return null
        val t = task.title.trim().trimEnd('.', '!', '?')
        ask.matchEntire(t)?.let { m ->
            val person = m.groupValues[1].trim(); val how = m.groupValues[2].lowercase(); val thing = m.groupValues[3].trim()
            if (person.split(' ').size > 4) return null
            val title = when {
                how.startsWith("to return") -> "Check if $person returned $thing"
                how.startsWith("to pay") -> "Check if $person paid $thing"
                how == "about" -> "Check for $person's answer about $thing"
                else -> "Check if $person sent $thing"
            }
            return Spec(title, after, person)
        }
        send.matchEntire(t)?.let { m ->
            val person = m.groupValues[1].trim(); val thing = m.groupValues[2].trim()
            if (person.split(' ').size > 4) return null
            return Spec("Check for $person's reply about $thing", after, person)
        }
        return null
    }
}

/** Saying something that is already on the desk updates that slip instead of adding a copy. */
object Merging {
    /** The open slip [d] belongs to, if any: a shopping list for list items, else the same task said again. */
    fun targetFor(d: DraftTask, open: List<Task>): Task? {
        if (d.checklist.isNotEmpty() || ShoppingGrouper.isListItem(d)) {
            val wanted = if (d.checklist.isNotEmpty()) d.title else ShoppingGrouper.listTitle(ShoppingGrouper.merchantOf(d))
            open.firstOrNull { it.checklist.isNotEmpty() && it.title.equals(wanted, ignoreCase = true) }?.let { return it }
            if (d.checklist.isNotEmpty()) return null
        }
        return open.firstOrNull { it.checklist.isEmpty() && it.recurrence == null && TextMatch.sameTask(it.title, d.title) }
    }

    /** Folds [d] into [t]: new list items appended, a stated deadline wins, urgency only goes up, extra words kept in notes. */
    fun merge(t: Task, d: DraftTask): Task {
        val incoming = when {
            d.checklist.isNotEmpty() -> d.checklist
            t.checklist.isNotEmpty() -> ShoppingGrouper.itemsOf(d).map { CheckItem(it) }
            else -> emptyList()
        }
        val have = t.checklist.map { it.text.lowercase() }.toMutableSet()
        val checklist = t.checklist + incoming.filter { have.add(it.text.lowercase()) }
        val deadline = d.deadline?.takeIf { t.deadline == null || it.provenance == Provenance.USER_STATED } ?: t.deadline
        val urgency = d.urgency?.takeIf { it.value.ordinal > t.urgency.value.ordinal } ?: t.urgency
        val extra = d.sourceText.trim().takeIf { t.checklist.isEmpty() && it.isNotEmpty() && !it.equals(t.title, ignoreCase = true) }
        val notes = when {
            extra == null || t.notes?.contains(extra) == true -> t.notes
            t.notes.isNullOrBlank() -> "Also said: $extra"
            else -> t.notes + "\nAlso said: $extra"
        }
        return t.copy(
            checklist = checklist, deadline = deadline, urgency = urgency, notes = notes,
            people = (t.people + d.people).distinctBy { it.value.lowercase() },
            reminder = d.alert?.let { t.reminder.copy(alert = it) } ?: t.reminder,
        )
    }
}
