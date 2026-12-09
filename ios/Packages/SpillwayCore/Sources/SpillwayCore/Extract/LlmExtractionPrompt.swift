// Port of core/extract/LlmExtractionPrompt.kt.

/// Prompt + grammar for the local LLM (Qwen3 chat format, thinking disabled).
/// The model only segments the transcript, writes titles and *copies* phrases; all dates, amounts and
/// recurrence are resolved deterministically by `TemporalParser`/`AmountParser` from the copied phrases,
/// and every phrase is checked against the transcript by `ExtractionValidator`.
public enum LlmExtractionPrompt {
    public static let system = """
    You turn a spoken brain dump into a list of separate tasks.
    Rules:
    - One entry for EVERY separate thing to do. A list of seven things gives seven tasks, even when they are said in one breath or joined by "and", "then" or "also".
    - Only keep words together when they describe the same single action: "buy two gift cards, one for Anna and one for Peter" is one task; "call the bank and pay the rent" is two.
    - "title": short imperative, max 8 words, no dates or times in it.
    - "source": copy the exact words of the transcript for this task only – never words from another task.
    - "when": copy the exact words that state a deadline or time ("today", "tonight", "by Friday at 5pm"), or null. Never invent one.
    - "repeat": copy the exact words stating repetition ("every Friday", "daily"), or null. Do not assume repetition.
    - "people": names or relations exactly as spoken (e.g. "Mum"), or [].
    - "merchant": a shop/brand name only if explicitly named, else null.
    - "recipient": who a purchase/gift is for, only if stated, else null.
    - "amount": the money words exactly as spoken (e.g. "€20"), else null. "quantity": a number if stated, else null.
    - "constraints": other explicit conditions (budget, place, language), copied briefly.
    - "questions": what must be clarified before this can be done (e.g. which shop), or [].
    Output JSON only, with the tasks in the order they were said.
    """

    static let dayNames = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"]
    static let monthNames = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"]

    public static func prompt(_ transcript: String, _ now: Instant, _ zone: ZoneId) -> String {
        let z = now.atZone(zone), d = z.date
        let date = "\(dayNames[d.dayOfWeek - 1]) \(d.day) \(monthNames[d.month - 1]) \(d.year), \(LocalTime(z.time.hour, z.time.minute))"
        let user = "Today is \(date).\nTranscript:\n\"\"\"\n\(transcript.trimmed)\n\"\"\"\n/no_think"
        // Qwen3 ChatML; an empty think block disables reasoning output.
        return "<|im_start|>system\n\(system)<|im_end|>\n<|im_start|>user\n\(user)<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n"
    }

    /// GBNF grammar (llama.cpp) guaranteeing the exact JSON shape.
    public static let grammar = #"""
    root ::= "{" ws "\"tasks\"" ws ":" ws "[" ws ( task ( ws "," ws task )* )? ws "]" ws "}"
    task ::= "{" ws "\"title\"" ws ":" ws string ws "," ws "\"source\"" ws ":" ws string ws "," ws "\"when\"" ws ":" ws nstring ws "," ws "\"repeat\"" ws ":" ws nstring ws "," ws "\"people\"" ws ":" ws strarr ws "," ws "\"merchant\"" ws ":" ws nstring ws "," ws "\"recipient\"" ws ":" ws nstring ws "," ws "\"amount\"" ws ":" ws nstring ws "," ws "\"quantity\"" ws ":" ws nint ws "," ws "\"constraints\"" ws ":" ws strarr ws "," ws "\"questions\"" ws ":" ws strarr ws "}"
    strarr ::= "[" ws ( string ( ws "," ws string )* )? ws "]"
    nstring ::= string | "null"
    nint ::= [0-9] [0-9]? | "null"
    string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" ( ["\\/bfnrt] | "u" [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] ) ){0,200} "\""
    ws ::= [ \t\n]{0,2}
    """#
}
