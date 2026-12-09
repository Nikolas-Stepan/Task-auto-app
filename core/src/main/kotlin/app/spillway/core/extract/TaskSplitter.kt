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
    )

    private val fillers = listOf(
        "i need to", "i have to", "i've got to", "i gotta", "i must", "i should", "i want to", "i'd like to",
        "need to", "have to", "got to", "gotta", "must", "should", "remember to", "don't forget to", "dont forget to",
        "remind me to", "make sure to", "make sure i", "please", "also", "and then", "then", "and", "oh", "um", "uh", "so",
        "okay", "ok", "plus", "maybe", "i also need to", "also need to", "let's", "lets",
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

    fun split(transcript: String): List<String> {
        val text = transcript.replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return emptyList()
        // 1. Hard boundaries: sentence ends and semicolons / newlines.
        val sentences = text.split(Regex("(?<=[.!?;])\\s+|\\n+")).map { it.trim().trimEnd('.', '!', ';') }.filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        for (sentence in sentences) {
            // 2. Soft boundaries: commas and conjunctions, only if followed by an action.
            val raw = sentence.split(Regex(",\\s*|\\s+(?=(?:and|then|also|plus)\\s)"))
            // Bare conjunction pieces ("and" in "and also …") belong to the following piece.
            val pieces = mutableListOf<String>()
            var carry = ""
            for (r in raw) {
                if (r.trim().lowercase() in setOf("and", "then", "also", "plus")) { carry += r.trim() + " "; continue }
                pieces += carry + r
                carry = ""
            }
            var current = StringBuilder()
            for (piece in pieces) {
                val p = piece.trim()
                if (p.isEmpty()) continue
                if (current.isEmpty()) { current.append(p); continue }
                if (startsWithAction(p)) {
                    out += current.toString()
                    current = StringBuilder(p)
                } else {
                    // Re-attach with the separator it most likely had.
                    val sep = if (p.lowercase().matches(Regex("^(and|then|also|plus)\\b.*"))) " " else ", "
                    current.append(sep).append(p)
                }
            }
            if (current.isNotEmpty()) out += current.toString()
        }
        return out.map { stripFillers(it) }.filter { it.isNotBlank() }
    }
}
