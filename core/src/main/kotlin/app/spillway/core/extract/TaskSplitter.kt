package app.spillway.core.extract

/**
 * Splits a natural brain dump into one segment per task.
 * Splits on sentence punctuation, and on commas / "and" / "then" / "also" only when the next words start a new
 * action ("call", "buy", "lock" …). Fragments that do not start an action stay attached to the previous task,
 * so "two gift cards—one for X and one for Y" remains one task.
 */
object TaskSplitter {
    val actionVerbs = setOf(
        "add", "answer", "apply", "arrange", "ask", "back", "bake", "book", "bring", "buy", "call", "cancel", "change",
        "charge", "check", "choose", "clean", "clear", "collect", "confirm", "cook", "do", "download", "drop", "email",
        "feed", "file", "fill", "find", "finish", "fix", "follow", "get", "give", "go", "grab", "invite", "iron", "lock",
        "look", "mail", "make", "meet", "message", "move", "order", "organise", "organize", "pack", "pay", "phone", "pick",
        "plan", "post", "prepare", "print", "put", "read", "register", "remember", "renew", "repair", "replace",
        "reply", "research", "reserve", "return", "review", "ring", "schedule", "sell", "send", "set", "share", "sign",
        "sort", "start", "submit", "take", "talk", "tell", "text", "thank", "tidy", "top", "transfer", "update", "upload",
        "visit", "wash", "water", "whatsapp", "wish", "write", "learn", "practise", "practice", "exercise", "walk", "run",
        "unlock", "turn", "switch", "empty", "vacuum", "hoover", "shop", "plant", "mow", "cut", "print", "scan", "sign",
        "renew", "submit", "call", "contact", "remind", "congratulate", "cancel", "subscribe", "unsubscribe", "investigate",
        "attend", "see", "hand", "fetch", "rent", "try", "decide", "study", "train", "install", "hang", "wrap", "load",
        "unload", "remove", "delete", "sweep", "mop", "dust", "fold", "refill", "measure", "compare", "deposit",
        "withdraw", "claim", "respond", "watch", "listen", "edit", "draft", "design", "create", "build", "publish",
        "record", "translate", "drive", "fly", "prep", "defrost", "feed", "walk", "bathe", "vaccinate", "inform",
        "notify", "forward", "pickup", "drop-off", "photograph", "frame", "service", "inspect", "test", "verify",
    )

    /**
     * Phrases that announce a new item by themselves, even without punctuation or a known verb. Transcripts
     * from Android's recogniser have no punctuation at all, so these are the main boundaries there.
     */
    private val strongCues = listOf(
        "i need to", "i have to", "i've got to", "i gotta", "i must", "i should", "i want to", "i also need to",
        "i also have to", "i still need to", "i still have to", "also need to", "don't forget to", "dont forget to",
        "remind me to", "make sure to", "make sure i", "after that", "another thing", "one more thing", "oh and",
        "firstly", "secondly", "thirdly", "number one", "number two", "number three", "number four", "number five",
        "number six", "number seven", "number eight",
    )
    /** Words that start a new item only when an action follows ("next, call…" but not "next Friday"). */
    private val weakCues = listOf(
        "and then", "and also", "and", "then", "also", "plus", "next", "first", "second", "third", "fourth",
        "fifth", "sixth", "seventh", "lastly", "finally",
    )
    private fun alt(words: List<String>) = words.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it).replace(" ", "\\E\\s+\\Q") }
    private val softBoundary = Regex("\\s+(?=(?:" + alt(strongCues + weakCues) + ")[\\s,])", RegexOption.IGNORE_CASE)
    /** A clause that is the reason or condition of the previous one ("… because I need to …") is not a new item. */
    private val subordinate = Regex("\\b(because|cause|so that|since|as|when|if|until|before|after|that|which|where|while|or|but)\\s*$", RegexOption.IGNORE_CASE)

    fun startsWithCue(s: String): Boolean {
        val l = s.trim().lowercase().replace(Regex("^(and|so|oh|okay|ok)\\s+"), "")
        return strongCues.any { l.startsWith("$it ") || l.startsWith("$it,") } && l.split(Regex("\\s+")).size >= 3
    }

    private val fillers = listOf(
        "i need to", "i have to", "i've got to", "i gotta", "i must", "i should", "i want to", "i'd like to",
        "need to", "have to", "got to", "gotta", "must", "should", "remember to", "don't forget to", "dont forget to",
        "remind me to", "make sure to", "make sure i", "please", "also", "and then", "then", "and", "oh", "um", "uh", "so",
        "okay", "ok", "plus", "maybe", "i also need to", "also need to", "let's", "lets",
        "i also have to", "i still need to", "i still have to", "after that", "next", "another thing is",
        "another thing", "one more thing", "firstly", "secondly", "thirdly", "first", "second", "third", "fourth",
        "fifth", "sixth", "seventh", "lastly", "finally", "number one", "number two", "number three",
        "number four", "number five", "number six", "number seven", "i want to", "i've got to",
    ).sortedByDescending { it.length }

    /** Strips leading filler words ("I need to", "also", "and") – returns the remainder and the stripped prefix length. */
    fun stripFillers(s: String): String {
        var t = s.trim().trimStart(',', ';', '.', '-', '—', '–', ' ')
        var changed = true
        while (changed) {
            changed = false
            val lower = t.lowercase()
            for (f in fillers) {
                if (lower.startsWith("$f ") || lower == f || lower.startsWith("$f,")) {
                    t = t.substring(f.length).trim().trimStart(',', ' ')
                    changed = true
                    break
                }
            }
        }
        return t
    }

    fun startsWithAction(s: String): Boolean {
        val first = stripFillers(s).lowercase().split(Regex("[^a-z']+")).firstOrNull { it.isNotEmpty() } ?: return false
        return first in actionVerbs
    }

    fun split(transcript: String): List<String> = splitKeepingWords(transcript).map { stripFillers(it) }.filter { it.isNotBlank() }

    /** Like [split], but each segment keeps its exact words (filler included) – used to cut long transcripts. */
    fun splitKeepingWords(transcript: String): List<String> {
        val text = transcript.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return emptyList()
        // 1. Hard boundaries: sentence ends and semicolons / newlines.
        val sentences = text.split(Regex("(?<=[.!?;])\\s+|\\n+")).map { it.trim().trimEnd('.', '!', ';') }.filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        for (sentence in sentences) {
            // 2. Soft boundaries: commas, conjunctions and spoken cues – each piece keeps the separator it had,
            //    so a piece that is joined back reproduces the original words exactly.
            val pieces = mutableListOf<Pair<String, String>>() // (separator before, text)
            sentence.split(Regex(",\\s*")).forEachIndexed { ci, clause ->
                clause.split(softBoundary).forEachIndexed { i, part ->
                    pieces += (if (i > 0) " " else if (ci > 0) ", " else "") to part
                }
            }
            var current = StringBuilder()
            var carry = ""
            for ((sep0, piece) in pieces) {
                // A bare connective ("and" before "also …") belongs to the piece that follows it.
                if (piece.trim().lowercase().matches(Regex("(and|then|also|plus|so|oh)(\\s+(and|then|also|plus))*"))) {
                    carry += (if (carry.isEmpty()) sep0 else " ") + piece.trim() + " "; continue
                }
                val sep = if (carry.isNotEmpty()) carry.substringBefore(carry.trimStart()).ifEmpty { sep0 } else sep0
                val p = (carry.trimStart() + piece.trim()).trim()
                carry = ""
                if (p.isEmpty()) continue
                if (current.isEmpty()) { current.append(p); continue }
                val prev = current.toString()
                val newItem = (startsWithCue(p) || startsWithAction(p)) &&
                    // A lone word ("go" in "go and buy milk") never becomes its own task.
                    stripFillers(prev).split(Regex("\\s+")).count { it.isNotBlank() } >= 2 &&
                    !subordinate.containsMatchIn(prev)
                if (newItem) {
                    out += prev
                    current = StringBuilder(p)
                } else {
                    current.append(sep.ifEmpty { " " }).append(p)
                }
            }
            if (current.isNotEmpty()) out += current.toString()
        }
        return out.filter { it.isNotBlank() }
    }
}
