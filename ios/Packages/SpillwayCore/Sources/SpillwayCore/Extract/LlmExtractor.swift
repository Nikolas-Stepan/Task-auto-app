// Port of core/extract/LlmExtractor.kt.
import Foundation

public struct LlmTask: Codable, Hashable, Sendable {
    public var title: String
    public var source: String
    public var when: String?
    public var `repeat`: String?
    public var people: [String]
    public var merchant: String?
    public var recipient: String?
    public var amount: String?
    public var quantity: Int?
    public var constraints: [String]
    public var questions: [String]

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        title = try c.decode(String.self, forKey: .title)
        source = try c.decode(String.self, forKey: .source)
        when = try c.decodeIfPresent(String.self, forKey: .when)
        `repeat` = try c.decodeIfPresent(String.self, forKey: .repeat)
        people = try c.decodeIfPresent([String].self, forKey: .people) ?? []
        merchant = try c.decodeIfPresent(String.self, forKey: .merchant)
        recipient = try c.decodeIfPresent(String.self, forKey: .recipient)
        amount = try c.decodeIfPresent(String.self, forKey: .amount)
        quantity = try c.decodeIfPresent(Int.self, forKey: .quantity)
        constraints = try c.decodeIfPresent([String].self, forKey: .constraints) ?? []
        questions = try c.decodeIfPresent([String].self, forKey: .questions) ?? []
    }
}

public struct LlmOutput: Codable, Hashable, Sendable { public var tasks: [LlmTask] }

/// Extraction with the local LLM. Falls back to the rule-based parser (and says so) if the model output
/// cannot be parsed. All facts are grounded by `ExtractionValidator`.
public struct LlmExtractor: TaskExtractor {
    let llm: any GenerativeLlm
    let fallback: RuleBasedExtractor
    let ids: @Sendable () -> String
    public let info: ExtractorInfo

    public init(_ llm: any GenerativeLlm, fallback: RuleBasedExtractor = RuleBasedExtractor(),
                ids: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() }) {
        self.llm = llm; self.fallback = fallback; self.ids = ids
        info = ExtractorInfo(.LOCAL_LLM, "On-device AI (\(llm.info.displayName))")
    }

    public func extract(_ transcript: String, _ ctx: ExtractionContext) async throws -> ExtractionResult {
        if transcript.isBlank { return ExtractionResult(transcript: transcript, tasks: [], extractor: info) }
        let validator = ExtractionValidator(transcript, ctx, ids)
        var warnings = [String](), llmTasks = [LlmTask](), unreadable = 0
        let chunks = Self.chunks(transcript)
        for chunk in chunks {
            let gen = try await llm.generate(LlmExtractionPrompt.prompt(chunk, ctx.now, ctx.zone),
                                             GenerationParams(maxTokens: Self.outputBudget(chunk), grammar: LlmExtractionPrompt.grammar))
            guard let parsed = Self.parse(gen.text) else { unreadable += 1; continue }
            if parsed.truncated { warnings.append("The on-device AI ran out of room part-way; the rest was split by the basic parser.") }
            llmTasks += parsed.output.tasks
        }
        if unreadable == chunks.count {
            return await fallback.extract(transcript, ctx).with { $0.warnings = ["The on-device AI returned unreadable output; used the basic parser instead."] }
        }
        // Ground every task, and undo merges of clearly separate actions ("call the bank and pay the rent").
        var drafts = [DraftTask]()
        for t in llmTasks {
            let pieces = validator.present(t.source) ? TaskSplitter.split(t.source) : []
            if pieces.count > 1 { drafts += pieces.map { fallback.draftFromSegment($0, ctx) } }
            else if let d = validator.ground(t) { drafts.append(d) }
        }
        warnings += validator.warnings
        // Anything said that no task covers is added by the basic parser, so nothing is silently dropped.
        let missed = Self.uncovered(transcript, drafts.map(\.sourceText))
        if !missed.isEmpty {
            drafts += missed.map { fallback.draftFromSegment($0, ctx) }
            warnings.append(missed.count == 1 ? "Added 1 slip the on-device AI missed – check it." : "Added \(missed.count) slips the on-device AI missed – check them.")
        }
        if drafts.isEmpty {
            let all = warnings + ["The on-device AI found no tasks; used the basic parser instead."]
            return await fallback.extract(transcript, ctx).with { $0.warnings = all }
        }
        // Keep the order things were said in (stable for equal positions).
        let order = ExtractionValidator.normalise(transcript)
        func position(_ d: DraftTask) -> Int {
            order.range(of: ExtractionValidator.normalise(d.sourceText)).map { order.distance(from: order.startIndex, to: $0.lowerBound) } ?? Int.max
        }
        let sorted = drafts.enumerated().map { (position($0.element), $0.offset, $0.element) }.sorted { ($0.0, $0.1) < ($1.0, $1.1) }.map(\.2)
        var seen = Set<String>()
        return ExtractionResult(transcript: transcript, tasks: sorted, extractor: info, warnings: warnings.filter { seen.insert($0).inserted })
    }

    public struct Parsed: Hashable, Sendable { public let output: LlmOutput, truncated: Bool }

    static func decode<T: Decodable>(_ type: T.Type, _ chars: ArraySlice<Character>) -> T? {
        try? JSONDecoder().decode(type, from: Data(String(chars).utf8))
    }

    /// Reads the model's JSON. If generation stopped part-way, the complete task objects are still kept
    /// (the grammar guarantees each completed object is well-formed).
    public static func parse(_ raw: String) -> Parsed? {
        let afterThink = raw.range(of: "</think>").map { String(raw[$0.upperBound...]) } ?? raw
        let text = Array(afterThink.trimmed)
        guard let start = text.firstIndex(of: "{") else { return nil }
        if let end = text.lastIndex(of: "}"), end > start, let out = decode(LlmOutput.self, text[start...end]) { return Parsed(output: out, truncated: false) }
        // Salvage: decode each complete {...} inside the "tasks" array.
        guard let arr = text[start...].firstIndex(of: "[") else { return nil }
        var tasks = [LlmTask](), depth = 0, inStr = false, esc = false, objStart = -1
        scan: for i in (arr + 1)..<text.count {
            let c = text[i]
            if inStr {
                if esc { esc = false } else if c == "\\" { esc = true } else if c == "\"" { inStr = false }
                continue
            }
            switch c {
            case "\"": inStr = true
            case "{": if depth == 0 { objStart = i }; depth += 1
            case "}":
                depth -= 1
                if depth == 0 && objStart >= 0 {
                    if let t = decode(LlmTask.self, text[objStart...i]) { tasks.append(t) }
                    objStart = -1
                }
            case "]": if depth == 0 { break scan }
            default: break
            }
        }
        return tasks.isEmpty ? nil : Parsed(output: LlmOutput(tasks: tasks), truncated: true)
    }

    /// Characters per model call; longer dictations are sent in sentence-aligned pieces.
    public static let chunkChars = 900
    static let sentenceGap = Rx("(?<=[.!?;])\\s+")

    /// Output room for a piece of transcript: ~90 tokens per task, generously estimated from its length.
    public static func outputBudget(_ chunk: String) -> Int {
        let likelyTasks = max(TaskSplitter.split(chunk).count, chunk.words.count / 5, 1)
        return min(max(200 + 95 * likelyTasks, 500), 2400)
    }

    public static func chunks(_ transcript: String) -> [String] {
        let text = TaskSplitter.spaces.replace(transcript, " ").trimmed
        if text.count <= chunkChars { return [text] }
        // Sentence boundaries first; a run-on sentence (no punctuation) is cut between task segments.
        let units = sentenceGap.split(text).flatMap { $0.count <= chunkChars ? [$0] : TaskSplitter.splitKeepingWords($0) }
        var out = [String](), cur = ""
        for u in units {
            if !cur.isEmpty && cur.count + 1 + u.count > chunkChars { out.append(cur); cur = "" }
            if !cur.isEmpty { cur += " " }
            cur += u
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }

    static let stop: Set<String> = ["the", "a", "an", "to", "and", "for", "of", "on", "in", "at", "my", "i", "me", "it", "is", "be", "need", "have", "also", "then", "with", "about", "by", "this", "that", "some", "up"]
    static func content(_ s: String) -> [String] {
        ExtractionValidator.normalise(s).split(separator: " ").map(String.init).filter { $0.count > 1 && !stop.contains($0) }
    }

    /// Segments of the transcript whose words appear in none of the tasks.
    public static func uncovered(_ transcript: String, _ sources: [String]) -> [String] {
        let covered = Set(sources.flatMap(content))
        return TaskSplitter.split(transcript).filter { seg in
            let words = content(seg)
            return words.count >= 2 && words.filter(covered.contains).count * 2 < words.count
        }
    }
}

/// Keeps only what the user actually said. Every phrase the model copies must be present in the transcript;
/// structured values are then derived deterministically from those phrases.
public final class ExtractionValidator {
    public private(set) var warnings = [String]()
    let ctx: ExtractionContext, ids: () -> String, norm: String

    public init(_ transcript: String, _ ctx: ExtractionContext, _ ids: @escaping () -> String) {
        self.ctx = ctx; self.ids = ids; norm = Self.normalise(transcript)
    }

    public func present(_ phrase: String?) -> Bool {
        guard let phrase, !phrase.isBlank else { return false }
        return norm.contains(Self.normalise(phrase))
    }

    public func ground(_ t: LlmTask) -> DraftTask? {
        let title = String(t.title.trimmed.prefix(120))
        if title.isEmpty { return nil }
        let source: String
        if present(t.source) { source = t.source.trimmed } else {
            warnings.append("\"\(title)\": source words not found in transcript")
            source = title
        }
        // Deadlines & recurrence: parse the copied phrase (if it is real), else nothing.
        let whenPhrase = present(t.when) ? t.when : nil
        let repeatPhrase = present(t.repeat) ? t.repeat : nil
        if let w = t.when, whenPhrase == nil { warnings.append("\"\(title)\": ignored a time the transcript doesn't contain (\"\(w)\")") }
        if let r = t.repeat, repeatPhrase == nil { warnings.append("\"\(title)\": ignored a repetition the transcript doesn't contain (\"\(r)\")") }
        let temporal = TemporalParser(now: ctx.now, zone: ctx.zone).parse([repeatPhrase, whenPhrase].compactMap { $0 }.joined(separator: " "))
        var clar = temporal.clarifications
        if let whenPhrase, temporal.deadline == nil, temporal.recurrence == nil {
            clar.append(Clarification(field: "deadline", question: "When exactly is \"\(whenPhrase)\"?"))
        }
        var seenPeople = Set<String>()
        let people = t.people.filter { present($0) && seenPeople.insert($0).inserted }.map { Sourced($0.trimmed, .USER_STATED, $0.trimmed) }
        let amount = present(t.amount) ? t.amount.flatMap(AmountParser.find) : nil
        let merchant = present(t.merchant) ? t.merchant : nil
        let recipient = present(t.recipient) ? t.recipient : nil
        let quantity = t.quantity.flatMap { q -> Int? in
            if Rx("\\b\(q)\\b").containsMatchIn(source) { return q }
            if let w = Self.numberWord(q), Rx("\\b\(w)\\b", ignoreCase: true).containsMatchIn(source) { return q }
            return nil
        }
        let purchase: Sourced<Purchase>? = amount != nil || merchant != nil
            ? Sourced(Purchase(quantity: quantity ?? amount?.quantity ?? 1, unitPrice: amount?.unit, item: amount?.item, merchant: merchant, recipient: recipient,
                               country: PeopleFinder.purchaseContext(source).country), .USER_STATED, [t.amount, merchant].compactMap { $0 }.joined(separator: ", "))
            : nil
        // The model's questions are suggestions; keep the deterministic purchase checks too.
        clar += t.questions.filter { !$0.isBlank }.prefix(3).map { Clarification(field: "other", question: $0.trimmed) }
        if purchase != nil && merchant == nil && !clar.contains(where: { $0.field == "merchant" }) {
            clar.append(Clarification(field: "merchant", question: "Which shop or website?"))
        }
        let notes = (t.constraints.filter { !$0.isBlank } + temporal.notes).joined(separator: "\n")
        var seen = Set<String>()
        return DraftTask(
            localId: ids(),
            title: title.capitalizedFirst,
            notes: notes.isBlank ? nil : notes,
            sourceText: source,
            deadline: temporal.deadline.map { Sourced($0, .USER_STATED, whenPhrase) },
            recurrence: temporal.recurrence.map { Sourced($0, .USER_STATED, repeatPhrase) },
            recurrenceUnspecified: temporal.recurrence == nil,
            people: people,
            purchase: purchase,
            constraints: t.constraints,
            clarifications: clar.filter { seen.insert($0.question).inserted }
        )
    }

    /// Whitespace, ASCII punctuation and typographic dashes/quotes collapse to one space.
    static let separators = Rx("[\\s\\x21-\\x2F\\x3A-\\x40\\x5B-\\x60\\x7B-\\x7E—–’‘“”]+")
    public static func normalise(_ s: String) -> String { separators.replace(s.lowercased(), " ").trimmed }
    static func numberWord(_ n: Int) -> String? {
        let words = ["zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"]
        return words.indices.contains(n) ? words[n] : nil
    }
}
