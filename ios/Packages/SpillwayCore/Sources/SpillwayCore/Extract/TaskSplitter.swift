// Port of core/extract/TaskSplitter.kt.

/// Splits a natural brain dump into one segment per task.
/// Splits on sentence punctuation, and on commas / "and" / "then" / "also" only when the next words start a new
/// action ("call", "buy", "lock" …). Fragments that do not start an action stay attached to the previous task,
/// so "two gift cards—one for X and one for Y" remains one task.
public enum TaskSplitter {
    public static let actionVerbs: Set<String> = [
        "add", "answer", "apply", "arrange", "ask", "back", "bake", "book", "bring", "buy", "call", "cancel", "change",
        "charge", "check", "choose", "clean", "clear", "collect", "confirm", "cook", "do", "download", "drop", "email",
        "feed", "file", "fill", "find", "finish", "fix", "follow", "get", "give", "go", "grab", "invite", "iron", "lock",
        "look", "mail", "make", "meet", "message", "move", "order", "organise", "organize", "pack", "pay", "phone", "pick",
        "plan", "post", "prepare", "print", "put", "read", "register", "remember", "renew", "repair", "replace",
        "reply", "research", "reserve", "return", "review", "ring", "schedule", "sell", "send", "set", "share", "sign",
        "sort", "start", "submit", "take", "talk", "tell", "text", "thank", "tidy", "top", "transfer", "update", "upload",
        "visit", "wash", "water", "whatsapp", "wish", "write", "learn", "practise", "practice", "exercise", "walk", "run",
        "unlock", "turn", "switch", "empty", "vacuum", "hoover", "shop", "plant", "mow", "cut", "scan",
        "contact", "remind", "congratulate", "subscribe", "unsubscribe", "investigate",
        "attend", "see", "hand", "fetch", "rent", "try", "decide", "study", "train", "install", "hang", "wrap", "load",
        "unload", "remove", "delete", "sweep", "mop", "dust", "fold", "refill", "measure", "compare", "deposit",
        "withdraw", "claim", "respond", "watch", "listen", "edit", "draft", "design", "create", "build", "publish",
        "record", "translate", "drive", "fly", "prep", "defrost", "bathe", "vaccinate", "inform",
        "notify", "forward", "pickup", "drop-off", "photograph", "frame", "service", "inspect", "test", "verify",
    ]

    /// Phrases that announce a new item by themselves, even without punctuation or a known verb. Transcripts
    /// from the system recogniser often have no punctuation at all, so these are the main boundaries there.
    static let strongCues = [
        "i need to", "i have to", "i've got to", "i gotta", "i must", "i should", "i want to", "i also need to",
        "i also have to", "i still need to", "i still have to", "also need to", "don't forget to", "dont forget to",
        "remind me to", "make sure to", "make sure i", "after that", "another thing", "one more thing", "oh and",
        "firstly", "secondly", "thirdly", "number one", "number two", "number three", "number four", "number five",
        "number six", "number seven", "number eight",
    ]

    /// Words that start a new item only when an action follows ("next, call…" but not "next Friday").
    static let weakCues = [
        "and then", "and also", "and", "then", "also", "plus", "next", "first", "second", "third", "fourth",
        "fifth", "sixth", "seventh", "lastly", "finally",
    ]

    static let softBoundary = Rx("\\s+(?=(?:" + Rx.alternation(strongCues + weakCues) + ")[\\s,])", ignoreCase: true)
    /// A clause that is the reason or condition of the previous one ("… because I need to …") is not a new item.
    static let subordinate = Rx("\\b(because|cause|so that|since|as|when|if|until|before|after|that|which|where|while|or|but)\\s*$", ignoreCase: true)
    static let leadIn = Rx("^(and|so|oh|okay|ok)\\s+")
    static let spaces = Rx("\\s+")
    static let sentenceEnd = Rx("(?<=[.!?;])\\s+|\\n+")
    static let comma = Rx(",\\s*")
    static let bareConnective = Rx("(and|then|also|plus|so|oh)(\\s+(and|then|also|plus))*")
    static let nonWord = Rx("[^a-z']+")

    public static func startsWithCue(_ s: String) -> Bool {
        let l = leadIn.replace(s.trimmed.lowercased(), "")
        return strongCues.contains { l.hasPrefix("\($0) ") || l.hasPrefix("\($0),") } && l.words.count >= 3
    }

    static let fillers = [
        "i need to", "i have to", "i've got to", "i gotta", "i must", "i should", "i want to", "i'd like to",
        "need to", "have to", "got to", "gotta", "must", "should", "remember to", "don't forget to", "dont forget to",
        "remind me to", "make sure to", "make sure i", "please", "also", "and then", "then", "and", "oh", "um", "uh", "so",
        "okay", "ok", "plus", "maybe", "i also need to", "also need to", "let's", "lets",
        "i also have to", "i still need to", "i still have to", "after that", "next", "another thing is",
        "another thing", "one more thing", "firstly", "secondly", "thirdly", "first", "second", "third", "fourth",
        "fifth", "sixth", "seventh", "lastly", "finally", "number one", "number two", "number three",
        "number four", "number five", "number six", "number seven",
    ].sorted { $0.count > $1.count }

    /// Strips leading filler words ("I need to", "also", "and").
    public static func stripFillers(_ s: String) -> String {
        var t = s.trimmed.trimStart([",", ";", ".", "-", "—", "–", " "])
        var changed = true
        while changed {
            changed = false
            let lower = t.lowercased()
            for f in fillers where lower.hasPrefix("\(f) ") || lower == f || lower.hasPrefix("\(f),") {
                t = String(t.dropFirst(f.count)).trimmed.trimStart([",", " "])
                changed = true
                break
            }
        }
        return t
    }

    public static func startsWithAction(_ s: String) -> Bool {
        guard let first = nonWord.split(stripFillers(s).lowercased()).first(where: { !$0.isEmpty }) else { return false }
        return actionVerbs.contains(first)
    }

    public static func split(_ transcript: String) -> [String] {
        splitKeepingWords(transcript).map(stripFillers).filter { !$0.isBlank }
    }

    /// Like `split`, but each segment keeps its exact words (filler included) – used to cut long transcripts.
    public static func splitKeepingWords(_ transcript: String) -> [String] {
        let text = spaces.replace(transcript, " ").trimmed
        if text.isEmpty { return [] }
        // 1. Hard boundaries: sentence ends and semicolons / newlines.
        let sentences = sentenceEnd.split(text).map { $0.trimmed.trimEnd([".", "!", ";"]) }.filter { !$0.isBlank }
        var out = [String]()
        for sentence in sentences {
            // 2. Soft boundaries: commas, conjunctions and spoken cues – each piece keeps the separator it had,
            //    so a piece that is joined back reproduces the original words exactly.
            var pieces = [(sep: String, text: String)]()
            for (ci, clause) in comma.split(sentence).enumerated() {
                for (i, part) in softBoundary.split(clause).enumerated() {
                    pieces.append((i > 0 ? " " : ci > 0 ? ", " : "", part))
                }
            }
            var current = "", carry = ""
            for (sep0, piece) in pieces {
                // A bare connective ("and" before "also …") belongs to the piece that follows it.
                if bareConnective.matches(piece.trimmed.lowercased()) {
                    carry += (carry.isEmpty ? sep0 : " ") + piece.trimmed + " "
                    continue
                }
                var sep = sep0
                if !carry.isEmpty {
                    let lead = String(carry.prefix(carry.count - carry.trimmedStart.count))
                    if !lead.isEmpty { sep = lead }
                }
                let p = (carry.trimmedStart + piece.trimmed).trimmed
                carry = ""
                if p.isEmpty { continue }
                if current.isEmpty { current = p; continue }
                let newItem = (startsWithCue(p) || startsWithAction(p)) &&
                    // A lone word ("go" in "go and buy milk") never becomes its own task.
                    stripFillers(current).words.count >= 2 &&
                    !subordinate.containsMatchIn(current)
                if newItem {
                    out.append(current)
                    current = p
                } else {
                    current += (sep.isEmpty ? " " : sep) + p
                }
            }
            if !current.isEmpty { out.append(current) }
        }
        return out.filter { !$0.isBlank }
    }
}
