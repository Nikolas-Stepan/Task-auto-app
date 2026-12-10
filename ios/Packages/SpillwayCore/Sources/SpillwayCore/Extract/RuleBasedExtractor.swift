// Port of core/extract/RuleBasedExtractor.kt.
import Foundation

/// Offline fallback that needs no model: deterministic splitting + parsing.
/// Shown in the UI as "Basic parser (no AI model)". Every extracted fact is grounded in the transcript.
public struct RuleBasedExtractor: TaskExtractor {
    let ids: @Sendable () -> String
    public let info = ExtractorInfo(.RULES, "Basic parser (no AI model)")

    public init(ids: @escaping @Sendable () -> String = { UUID().uuidString.lowercased() }) { self.ids = ids }

    public func extract(_ transcript: String, _ ctx: ExtractionContext) async -> ExtractionResult {
        let tasks = TaskSplitter.split(transcript).map { draftFromSegment($0, ctx) }
        let warnings = tasks.isEmpty && !transcript.isBlank ? ["No tasks recognised – add them manually."] : []
        return ExtractionResult(transcript: transcript, tasks: tasks, extractor: info, warnings: warnings)
    }

    public func draftFromSegment(_ segment: String, _ ctx: ExtractionContext, title: String? = nil) -> DraftTask {
        let temporal = TemporalParser(now: ctx.now, zone: ctx.zone).parse(segment)
        let amount = AmountParser.find(segment)
        let people = PeopleFinder.people(segment)
        let info = PeopleFinder.purchaseContext(segment)
        var clarifications = temporal.clarifications
        var purchase: Sourced<Purchase>?
        let isPurchase = amount != nil || PeopleFinder.isPurchaseVerb(segment)
        if let amount {
            purchase = Sourced(Purchase(quantity: amount.quantity ?? 1, unitPrice: amount.unit, item: amount.item, merchant: info.namedMerchant,
                                        recipient: info.recipient, country: info.country), .USER_STATED, amount.span.text)
        }
        if isPurchase {
            if info.namedMerchant == nil {
                let described = info.merchantDescriptions
                clarifications.append(described.isEmpty
                    ? Clarification(field: "merchant", question: "Which shop or website should this be bought from?")
                    : Clarification(field: "merchant", question: "Which exact shop do you mean by \(described.map { "\"\($0)\"" }.joined(separator: " and "))?"))
            }
            if amount == nil && (info.namedMerchant == nil || info.isGift) { clarifications.append(Clarification(field: "amount", question: "What budget or amount?")) }
            if info.isGift && info.recipient == nil { clarifications.append(Clarification(field: "recipient", question: "Who is it for?")) }
        }
        let (cleanTitle, notes) = TitleMaker.make(segment, temporal.spans, temporal.recurrence != nil)
        let noteText = ([notes].compactMap { $0 } + temporal.notes).joined(separator: "\n")
        var seen = Set<String>()
        return DraftTask(
            localId: ids(),
            title: title ?? cleanTitle,
            notes: noteText.isBlank ? nil : noteText,
            sourceText: segment,
            deadline: temporal.deadline.map { Sourced($0, .USER_STATED, temporal.deadlineEvidence?.text) },
            recurrence: temporal.recurrence.map { Sourced($0, .USER_STATED, temporal.recurrenceEvidence?.text) },
            recurrenceUnspecified: temporal.recurrence == nil,
            people: people.map { Sourced($0, .USER_STATED, $0) },
            purchase: purchase,
            clarifications: clarifications.filter { seen.insert($0.question).inserted }
        )
    }
}

/// Builds a short title by removing the time phrases (they are shown as structured fields instead).
public enum TitleMaker {
    static let detail = Rx("\\s*[—–:]\\s*|\\s+-\\s+")
    static let danglingWord = Rx("\\s+(on|by|at|this|for|before|until|in)\\s*$", ignoreCase: true)
    static let doubleSpace = Rx("\\s{2,}")

    public static func make(_ segment: String, _ spans: [Span], _ hasRecurrence: Bool) -> (title: String, notes: String?) {
        var text = segment
        // Cut detail after a dash or colon into notes: "buy gift cards—one for X and one for Y".
        var notes: String?
        if let m = detail.find(text), m.start > 8 {
            let rest = text.sub(m.end).trimmed
            notes = rest.isEmpty ? nil : rest
            text = text.sub(0, m.start)
        }
        for s in spans.sorted(by: { $0.start > $1.start }) where s.end <= text.utf16Length {
            text = text.sub(0, s.start) + text.sub(s.end)
        }
        text = doubleSpace.replace(danglingWord.replace(text, ""), " ").trimmed.trimEnd([",", ".", ";", " "])
        if text.isBlank { text = segment }
        if text.count > 80 {
            notes = [text, notes].compactMap { $0 }.joined(separator: " — ")
            let head = String(text.prefix(77))
            text = (head.lastIndex(of: " ").map { String(head[..<$0]) } ?? head) + "…"
        }
        return (text.capitalizedFirst, notes)
    }
}

public struct PurchaseContext: Hashable, Sendable {
    public let namedMerchant: String?
    public let merchantDescriptions: [String]
    public let recipient: String?
    public let country: String?
    public let isGift: Bool
}

public enum PeopleFinder {
    static let kinList = [
        "mum", "mom", "mother", "dad", "father", "mam", "mama", "papa", "grandma", "grandpa", "granny", "nan", "nana",
        "sister", "brother", "wife", "husband", "partner", "girlfriend", "boyfriend", "son", "daughter", "aunt", "uncle",
        "cousin", "boss", "landlord", "doctor", "dentist", "neighbour", "neighbor", "friend",
    ]
    static let kin = Set(kinList)
    static let contactVerbs = "call|ring|phone|text|message|email|e-mail|whatsapp|meet|visit|ask|tell|remind|thank|congratulate|invite|contact|write to|reply to|talk to|see"
    static let countryList: [(String, String)] = [
        ("spanish", "ES"), ("spain", "ES"), ("slovak", "SK"), ("slovakia", "SK"), ("czech", "CZ"), ("german", "DE"),
        ("germany", "DE"), ("austrian", "AT"), ("austria", "AT"), ("hungarian", "HU"), ("hungary", "HU"), ("french", "FR"),
        ("france", "FR"), ("italian", "IT"), ("italy", "IT"), ("uk", "GB"), ("british", "GB"), ("polish", "PL"), ("poland", "PL"),
    ]
    static let countries = Dictionary(uniqueKeysWithValues: countryList)
    static let purchaseVerbs = Rx("\\b(buy|order|purchase|get me|pick up|book|pay for|top up)\\b", ignoreCase: true)
    static let taxi = Rx("\\border (?:a |an )?(?:taxi|uber)\\b", ignoreCase: true)
    static let contact = Rx("\\b(?:\(contactVerbs))\\s+(?:my\\s+|the\\s+)?([A-Za-z][\\w'’-]*(?:\\s+[A-Z][\\w'’-]*)?)", ignoreCase: true)
    static let forSomeone = Rx("\\bfor (?:my\\s+)?([A-Z][\\w-]+|\(kinList.joined(separator: "|")))(?:'s)?\\b")
    static let gift = Rx("\\b(gift|present|voucher|birthday)\\b")
    static let namedMerchant = Rx("\\b(?:from|at|on)\\s+([A-Z][\\w&'.-]+(?:\\s+[A-Z][\\w&'.-]+)?)")
    static let notAMerchant = Rx("monday|tuesday|wednesday|thursday|friday|saturday|sunday|christmas")
    static let merchantDescription = Rx("\\b(?:for|from|at)\\s+(an?\\s+[a-z ]*?(?:retailer|shop|store|bookstore|bookshop|website|merchant|supermarket|brand|restaurant)(?:\\s+in\\s+[A-Z][a-z]+)?)", ignoreCase: true)
    static let recipient = Rx("\\bfor (?:my\\s+)?(\(kinList.joined(separator: "|"))|[A-Z][a-z]+)(?:'s)?\\b")
    static let countryRes = countryList.map { (Rx("\\b\($0.0)\\b"), $0.1) }

    public static func isPurchaseVerb(_ s: String) -> Bool { purchaseVerbs.containsMatchIn(s) && !taxi.containsMatchIn(s) }

    static func startsUpper(_ s: String) -> Bool { s.first?.isUppercase ?? false }

    public static func people(_ segment: String) -> [String] {
        var out = [String]()
        func add(_ s: String) { if !s.isEmpty && !out.contains(s) { out.append(s) } }
        for m in contact.findAll(segment) {
            let parts = m.groupValues[1].words
            guard let first = parts.first else { continue }
            if kin.contains(first.lowercased()) { add(first) }
            else if startsUpper(first) && !["the", "a", "an", "about", "back"].contains(first.lowercased()) {
                // Keep a following capitalised surname ("Anna Novak"), drop lower-case words.
                add(parts.prefix(while: startsUpper).joined(separator: " "))
            }
        }
        // Recipients: "for Mum", "for Anna's birthday".
        for m in forSomeone.findAll(segment) {
            let w = m.groupValues[1], l = w.lowercased()
            if kin.contains(l) || (startsUpper(w) && countries[l] == nil && !["christmas", "easter"].contains(l)) { add(w) }
        }
        return out
    }

    public static func purchaseContext(_ segment: String) -> PurchaseContext {
        let lower = segment.lowercased()
        // Named merchant: "from Amazon", "at Zara" (capitalised).
        let named = namedMerchant.find(segment).map { $0.groupValues[1] }
            .flatMap { countries[$0.lowercased()] == nil && !notAMerchant.matches($0.lowercased()) ? $0 : nil }
        // Descriptions like "a Spanish retailer", "a large bookstore in Slovakia".
        let described = merchantDescription.findAll(segment).map { $0.groupValues[1].trimmed }
        let who = recipient.findAll(segment).map { $0.groupValues[1] }
            .first { countries[$0.lowercased()] == nil && !["christmas", "easter", "a", "an"].contains($0.lowercased()) }
        return PurchaseContext(namedMerchant: named, merchantDescriptions: described, recipient: who,
                               country: countryRes.first { $0.0.containsMatchIn(lower) }?.1, isGift: gift.containsMatchIn(lower))
    }
}
