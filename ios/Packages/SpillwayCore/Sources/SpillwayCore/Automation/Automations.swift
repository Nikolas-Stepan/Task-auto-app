// Port of core/automation/Automations.kt.
// Small, deterministic automations that run on the phone without any extra buttons. Each one is a pure
// function so it can be tested; the app decides when to call it.
import Foundation

extension Rx {
    /// The match when the whole string matches (patterns used with this are anchored with ^…$).
    func matchEntire(_ s: String) -> Match? { find(s).flatMap { $0.start == 0 && $0.end == s.utf16Length ? $0 : nil } }
}

/// Loose "is this the same task?" matching on content words.
public enum TextMatch {
    static let stop: Set<String> = [
        "the", "a", "an", "to", "my", "for", "and", "of", "on", "in", "at", "with", "some", "me", "i", "need",
        "remember", "please", "up", "it", "this", "that", "our", "your", "his", "her", "their", "again", "also",
        "today", "tomorrow", "tonight", "later", "soon", "go", "do", "make", "sure", "about", "from", "by",
        "before", "after", "so", "if", "be", "is", "are", "was", "will", "can", "could", "should", "just",
    ]
    static let notWord = Rx("[^\\p{L}\\p{N}]+")

    static func stem(_ w: String) -> String {
        if w.count > 5 && w.hasSuffix("ing") { return String(w.dropLast(3)) }
        if w.count > 4 && w.hasSuffix("ies") { return String(w.dropLast(3)) + "y" }
        if w.count > 4 && w.hasSuffix("es") && !w.hasSuffix("ses") { return String(w.dropLast(2)) }
        if w.count > 3 && w.hasSuffix("s") && !w.hasSuffix("ss") { return String(w.dropLast(1)) }
        return w
    }

    public static func tokens(_ s: String) -> Set<String> {
        Set(notWord.split(s.lowercased()).filter { $0.count > 1 && !stop.contains($0) }.map(stem))
    }

    public static func similarity(_ a: String, _ b: String) -> Double {
        let ta = tokens(a), tb = tokens(b)
        if ta.isEmpty || tb.isEmpty { return 0 }
        return Double(ta.intersection(tb).count) / Double(ta.union(tb).count)
    }

    /// Same task said differently: "call mum" ~ "call mum about dinner", but not "call mum" ~ "call dad".
    public static func sameTask(_ a: String, _ b: String) -> Bool {
        let ta = tokens(a), tb = tokens(b)
        if ta.isEmpty || tb.isEmpty { return false }
        let (small, large) = ta.count <= tb.count ? (ta, tb) : (tb, ta)
        if small.count >= 2 && small.isSubset(of: large) && large.count - small.count <= 1 { return true }
        return similarity(a, b) >= 0.75
    }
}

/// Things said out loud that set urgency or how hard the reminder interrupts.
public enum SpokenCues {
    static let alarm = Rx("\\b(set (?:an|a|the) alarm|with an alarm|as an alarm|alarm me|ring me|wake me(?: up)?|make (?:it|sure it) rings?|" +
        "remind me loud(?:ly)?|loud reminder|(?:don't|dont|do not) let me forget)\\b", ignoreCase: true)
    static let popup = Rx("\\bpop[- ]?up\\b", ignoreCase: true)
    static let low = Rx("\\b(no rush|not urgent|low priority|whenever i can|whenever you can|no hurry)\\b", ignoreCase: true)
    static let urgent = Rx("\\b(urgent(?:ly)?|asap|as soon as possible|right away|immediately|top priority|high priority|" +
        "(?:really|very|super) important|critical)\\b", ignoreCase: true)
    static let titleLead = Rx("^(?:set (?:an|a) alarm (?:to|for)|alarm me to|ring me to|wake me up to)\\s+", ignoreCase: true)

    public static func apply(_ d: DraftTask) -> DraftTask {
        let text = d.sourceText.isBlank ? d.title : d.sourceText
        var out = d
        if alarm.containsMatchIn(text) { out.alert = .ALARM } else if popup.containsMatchIn(text) { out.alert = .POPUP }
        if let hit = low.find(text) { out.urgency = Sourced(.LOW, .USER_STATED, hit.value) }
        else if let hit = urgent.find(text) { out.urgency = Sourced(.HIGH, .USER_STATED, hit.value) }
        let cleaned = titleLead.replace(out.title, "")
        if cleaned != out.title && !cleaned.isBlank { out.title = cleaned.capitalizedFirst }
        return out
    }
}

/// "Buy milk … buy eggs … buy batteries" → one shopping slip with a checklist.
public enum ShoppingGrouper {
    static let buyVerb = Rx("^(?:buy|order)\\s+(?:some\\s+|more\\s+|a\\s+|an\\s+|the\\s+|new\\s+)?(.+)$", ignoreCase: true)
    static let anyVerb = Rx("^(?:buy|order|get|grab|pick up|pickup)\\s+(?:some\\s+|more\\s+|a\\s+|an\\s+|the\\s+|new\\s+)?(.+?)(?:\\s+(?:at|from)\\s+.+)?$", ignoreCase: true)
    static let atShop = Rx("\\s(?:at|from)\\s+(?:the\\s+)?([^,]+?)\\s*\\.?$", ignoreCase: true)
    // "at the weekend", "at lunch", "at 5", "from home" are times or places, not shops.
    static let notAShop = Rx("^(?:weekend|night|lunch(?:time)?|noon|midnight|home|work|the latest|latest|last|once|some point|end\\b|\\d)", ignoreCase: true)
    static let itemGap = Rx(",\\s*(?:and\\s+)?|\\s+and\\s+")

    /// A plain item to buy: no price, no recipient, no set time, nothing recurring, no people involved.
    public static func isListItem(_ d: DraftTask) -> Bool {
        let p = d.purchase?.value
        if p?.unitPrice != nil || p?.recipient != nil { return false }
        if d.deadline?.value.time != nil || d.recurrence != nil || !d.people.isEmpty || !d.checklist.isEmpty { return false }
        if d.alert != nil { return false }
        return buyVerb.matches(d.title.trimmed) || (d.category?.value == .PURCHASE && anyVerb.matches(d.title.trimmed))
    }

    public static func itemText(_ d: DraftTask) -> String {
        let t = d.title.trimmed
        let raw = anyVerb.matchEntire(t)?.groupValues[1] ?? d.purchase?.value.item ?? t
        return raw.trimmed.trimEnd([".", ","]).capitalizedFirst
    }

    /// The shop: from the extractor, else "… at Lidl" / "… from the market" at the end of the title.
    public static func merchantOf(_ d: DraftTask) -> String? {
        if let m = d.purchase?.value.merchant?.trimmed, !m.isEmpty { return m }
        guard let shop = atShop.find(d.title.trimmed)?.groupValues[1].trimmed, !shop.isEmpty, !notAShop.containsMatchIn(shop) else { return nil }
        return shop.capitalizedFirst
    }

    /// The items in one "buy …": "milk, eggs and bread" is three. Only split when there is a comma, so
    /// "salt and vinegar crisps" or "fish and chips" stay one item.
    public static func itemsOf(_ d: DraftTask) -> [String] {
        let text = itemText(d)
        if !text.contains(",") { return [text] }
        return itemGap.split(text).map { s -> String in
            let t = s.trimmed
            return (t.hasPrefix("some ") ? String(t.dropFirst(5)) : t).trimmed.trimEnd(["."])
        }.filter { !$0.isEmpty }.map(\.capitalizedFirst)
    }

    public static func listTitle(_ merchant: String?) -> String { merchant.map { "Shopping at \($0)" } ?? "Shopping" }

    /// Groups two or more plain items (per shop) into one list slip, keeping the order things were said.
    public static func group(_ drafts: [DraftTask], _ newId: () -> String) -> [DraftTask] {
        func key(_ d: DraftTask) -> String { merchantOf(d)?.lowercased() ?? "" } // "" = no shop named
        let groups = Dictionary(grouping: drafts.filter(isListItem), by: key).filter { $0.value.reduce(0) { $0 + itemsOf($1).count } >= 2 }
        if groups.isEmpty { return drafts }
        var out = [DraftTask](), emitted = Set<String>()
        for d in drafts {
            guard isListItem(d), let members = groups[key(d)], let first = members.first else { out.append(d); continue }
            guard emitted.insert(key(d)).inserted else { continue }
            // A tick-box grocery list has no single budget: drop the per-item "What budget or amount?".
            var seenQ = Set<String>(), seenItem = Set<String>()
            let questions = members.flatMap(\.clarifications).filter { $0.field != "amount" && seenQ.insert($0.question).inserted }
            out.append(first.with {
                $0.localId = newId()
                $0.title = listTitle(merchantOf(first))
                $0.sourceText = members.map(\.sourceText).joined(separator: " ")
                $0.checklist = members.flatMap(itemsOf).filter { seenItem.insert($0.lowercased()).inserted }.map { CheckItem(text: $0) }
                $0.deadline = members.compactMap(\.deadline).min { $0.value.date < $1.value.date }
                $0.category = Sourced(.PURCHASE, first.category?.provenance ?? .AI_SUGGESTED)
                $0.urgency = members.compactMap(\.urgency).max { $0.value < $1.value } ?? first.urgency
                $0.purchase = nil
                $0.clarifications = questions
                $0.needsClarification = !questions.isEmpty
            })
        }
        return out
    }
}

/// Something added again and again on a regular rhythm → offer to make it repeat.
public enum RepeatDetector {
    public struct Suggestion: Hashable, Sendable {
        public let frequency: Frequency, interval: Int, times: Int
        public var label: String {
            if frequency == .DAILY { return "every day" }
            if frequency == .WEEKLY { return interval == 1 ? "every week" : "every \(interval) weeks" }
            return "every month"
        }
    }

    /// `history`: titles and the dates they were added (earlier tasks, done or not).
    public static func suggest(_ title: String, _ history: [(String, LocalDate)], _ today: LocalDate) -> Suggestion? {
        let dates = Array(Set(history.filter { TextMatch.sameTask($0.0, title) }.map(\.1) + [today]).sorted().suffix(4))
        if dates.count < 3 { return nil }
        let gaps = zip(dates, dates.dropFirst()).map { $0.daysUntil($1) }
        func all(_ r: ClosedRange<Int>) -> Bool { gaps.allSatisfy(r.contains) }
        if all(1...1) { return Suggestion(frequency: .DAILY, interval: 1, times: dates.count) }
        if all(6...8) { return Suggestion(frequency: .WEEKLY, interval: 1, times: dates.count) }
        if all(13...15) { return Suggestion(frequency: .WEEKLY, interval: 2, times: dates.count) }
        if all(27...33) { return Suggestion(frequency: .MONTHLY, interval: 1, times: dates.count) }
        return nil
    }
}

/// "Ask Peter for the invoice" done → a check-back a few days later.
public enum FollowUps {
    public struct Spec: Hashable, Sendable { public let title: String, after: Duration, person: String }
    static let ask = Rx("^(?:ask|request|chase|remind)\\s+(.+?)\\s+(for|to send(?: me)?|to give(?: me)?|to return|to pay(?: me)?(?: back)?|about)\\s+(.+)$", ignoreCase: true)
    static let send = Rx("^(?:email|e-mail|text|message|write to|send (?:an email|a message|a text) to)\\s+(.+?)\\s+(?:about|regarding|re|asking (?:about|for))\\s+(.+)$", ignoreCase: true)

    public static func forCompleted(_ task: SlipTask, after: Duration = .ofDays(3)) -> Spec? {
        if task.followUpOf != nil || task.recurrence != nil { return nil }
        let t = task.title.trimmed.trimEnd([".", "!", "?"])
        if let m = ask.matchEntire(t) {
            let person = m.groupValues[1].trimmed, how = m.groupValues[2].lowercased(), thing = m.groupValues[3].trimmed
            if person.split(separator: " ", omittingEmptySubsequences: false).count > 4 { return nil }
            let title = how.hasPrefix("to return") ? "Check if \(person) returned \(thing)"
                : how.hasPrefix("to pay") ? "Check if \(person) paid \(thing)"
                : how == "about" ? "Check for \(person)'s answer about \(thing)"
                : "Check if \(person) sent \(thing)"
            return Spec(title: title, after: after, person: person)
        }
        if let m = send.matchEntire(t) {
            let person = m.groupValues[1].trimmed, thing = m.groupValues[2].trimmed
            if person.split(separator: " ", omittingEmptySubsequences: false).count > 4 { return nil }
            return Spec(title: "Check for \(person)'s reply about \(thing)", after: after, person: person)
        }
        return nil
    }
}

/// Saying something that is already on the desk updates that slip instead of adding a copy.
public enum Merging {
    /// The open slip `d` belongs to, if any: a shopping list for list items, else the same task said again.
    public static func targetFor(_ d: DraftTask, _ open: [SlipTask]) -> SlipTask? {
        if !d.checklist.isEmpty || ShoppingGrouper.isListItem(d) {
            let wanted = (d.checklist.isEmpty ? ShoppingGrouper.listTitle(ShoppingGrouper.merchantOf(d)) : d.title).lowercased()
            if let list = open.first(where: { !$0.checklist.isEmpty && $0.title.lowercased() == wanted }) { return list }
            if !d.checklist.isEmpty { return nil }
        }
        return open.first { $0.checklist.isEmpty && $0.recurrence == nil && TextMatch.sameTask($0.title, d.title) }
    }

    /// Folds `d` into `t`: new list items appended, a stated deadline wins, urgency only goes up, extra words kept in notes.
    public static func merge(_ t: SlipTask, _ d: DraftTask) -> SlipTask {
        let incoming = !d.checklist.isEmpty ? d.checklist : !t.checklist.isEmpty ? ShoppingGrouper.itemsOf(d).map { CheckItem(text: $0) } : []
        var have = Set(t.checklist.map { $0.text.lowercased() })
        let source = d.sourceText.trimmed
        let extra = t.checklist.isEmpty && !source.isEmpty && source.lowercased() != t.title.lowercased() ? source : nil
        var seenPeople = Set<String>()
        return t.with {
            $0.checklist = t.checklist + incoming.filter { have.insert($0.text.lowercased()).inserted }
            if let dl = d.deadline, t.deadline == nil || dl.provenance == .USER_STATED { $0.deadline = dl }
            if let u = d.urgency, u.value > t.urgency.value { $0.urgency = u }
            if let extra, !(t.notes?.contains(extra) ?? false) {
                $0.notes = (t.notes ?? "").isBlank ? "Also said: \(extra)" : "\(t.notes ?? "")\nAlso said: \(extra)"
            }
            $0.people = (t.people + d.people).filter { seenPeople.insert($0.value.lowercased()).inserted }
            if let alert = d.alert { $0.reminder.alert = alert }
        }
    }
}
