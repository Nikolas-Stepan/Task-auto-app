// Port of core/extract/TemporalParser.kt.
import Foundation

public struct TemporalResult: Hashable, With, Sendable {
    public var deadline: Deadline?
    public var deadlineEvidence: Span?
    public var recurrence: RecurrenceRule?
    public var recurrenceEvidence: Span?
    public var clarifications: [Clarification] = []
    public var notes: [String] = []
    public var spans: [Span] { [deadlineEvidence, recurrenceEvidence].compactMap { $0 } }
}

/// Deterministic English date/time/recurrence parser. Only interprets words that are actually present;
/// it never invents a deadline. Ambiguous phrases produce a `Clarification` instead of a guess.
public struct TemporalParser {
    let now: Instant, zone: ZoneId, today: LocalDate

    public init(now: Instant, zone: ZoneId) {
        self.now = now; self.zone = zone; today = now.atZone(zone).toLocalDate()
    }

    static let dayNames = ["monday": 1, "tuesday": 2, "wednesday": 3, "thursday": 4, "friday": 5, "saturday": 6, "sunday": 7]
    static let months = [
        "january": 1, "jan": 1, "february": 2, "feb": 2, "march": 3, "mar": 3, "april": 4, "apr": 4, "may": 5,
        "june": 6, "jun": 6, "july": 7, "jul": 7, "august": 8, "aug": 8, "september": 9, "sep": 9, "sept": 9,
        "october": 10, "oct": 10, "november": 11, "nov": 11, "december": 12, "dec": 12,
    ]
    static let numberWords = [
        "a": 1, "an": 1, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6,
        "seven": 7, "eight": 8, "nine": 9, "ten": 10, "twelve": 12, "fifteen": 15, "twenty": 20,
        "thirty": 30, "other": 2, "couple of": 2, "few": 3,
    ]
    static func alt(_ keys: Dictionary<String, Int>.Keys) -> String { keys.sorted { ($0.count, $1) > ($1.count, $0) }.joined(separator: "|") }
    static let dayRe = alt(dayNames.keys), monthRe = alt(months.keys), numRe = "\\d+|" + alt(numberWords.keys)

    static let reDay = Rx(dayRe)
    static let reRecur: [Rx] = [
        Rx("\\b(?:every|each) (?:week ?day|weekday)s?\\b|\\b(?:on )?weekdays\\b"),
        Rx("\\b(?:every|each) ((?:\(dayRe))(?:(?:,? and |, | & |,)(?:\(dayRe)))*)\\b"),
        Rx("\\bon ((?:\(dayRe))s)\\b"),
        Rx("\\bevery (\(numRe)) (day|week|month|year)s?\\b"),
        Rx("\\b(?:every|each) (morning|evening|night|day)\\b|\\bdaily\\b|\\bnightly\\b"),
        Rx("\\b(?:every|each) (week|month|year)\\b|\\b(weekly|monthly|yearly|annually)\\b"),
    ]
    static let reTime = Rx("\\bat (\\d{1,2})(?::(\\d{2}))? ?(am|pm|a\\.m\\.|p\\.m\\.)?(?!\\d)|\\bat (noon|midday|midnight)\\b|\\b(\\d{1,2})(?::(\\d{2}))? ?(am|pm)\\b|\\b(\\d{1,2}):(\\d{2})\\b")
    static let reDate: [Rx] = [
        Rx("\\bin (\(numRe)) (minute|min|hour|day|week)s?\\b"),
        Rx("\\b(?:the )?day after tomorrow\\b"),
        Rx("\\btomorrow(?: (morning|afternoon|evening|night))?\\b"),
        Rx("\\btonight\\b|\\bthis (evening|afternoon|morning)\\b|\\blater today\\b|\\btoday\\b"),
        Rx("\\b(?:this|the) weekend\\b"),
        Rx("\\bnext weekend\\b"),
        Rx("\\b(?:this|by the end of the|end of the|by end of) week\\b"),
        Rx("\\bnext week\\b"),
        Rx("\\bnext (\(dayRe))\\b"),
        Rx("\\b(?:on |by |this |before )?(\(dayRe))\\b(?! ?s\\b)"),
        Rx("\\b(?:on |by |before )?(?:the )?(\\d{1,2})(?:st|nd|rd|th)?(?: of)? (\(monthRe))\\b"),
        Rx("\\b(?:on |by |before )?(\(monthRe)) (\\d{1,2})(?:st|nd|rd|th)?\\b"),
        Rx("\\b(?:by|before|until) (christmas eve|christmas|new year'?s eve)\\b"),
    ]

    private func num(_ s: String) -> Int? { Int(s.trimmed) ?? Self.numberWords[s.trimmed] }

    private struct D { var date: LocalDate; var end: LocalDate? = nil; var notBefore: LocalTime? = nil }

    public func parse(_ text: String) -> TemporalResult {
        // Keep indices aligned with the original text: lower-case unit by unit (the patterns are ASCII).
        let lower = String(decoding: text.utf16.map { (65...90).contains($0) ? $0 + 32 : $0 }, as: UTF16.self)
        var result = TemporalResult()
        var clar = [Clarification](), notes = [String]()
        func span(_ m: Rx.Match) -> Span { Span(m.start, m.end, text.sub(m.start, m.end)) }
        let dayNames = Self.dayNames, months = Self.months

        // ------------------------------------------------ recurrence
        let recurrenceBuilders: [(Rx.Match) -> RecurrenceRule?] = [
            { _ in RecurrenceRule(frequency: .WEEKLY, interval: 1, byDays: [1, 2, 3, 4, 5], startDate: today) },
            { m in
                var days = [Int]()
                for d in Self.reDay.findAll(m.groupValues[1]) { if let v = dayNames[d.value], !days.contains(v) { days.append(v) } }
                return RecurrenceRule(frequency: .WEEKLY, interval: 1, byDays: days, startDate: today)
            },
            { m in dayNames[String(m.groupValues[1].dropLast())].map { RecurrenceRule(frequency: .WEEKLY, interval: 1, byDays: [$0], startDate: today) } },
            { m in RecurrenceRule(frequency: freqOf(m.groupValues[2]), interval: num(m.groupValues[1]) ?? 1, startDate: today) },
            { m in
                let pod = m.groupValues.count > 1 ? m.groupValues[1] : ""
                if pod == "morning" { notes.append("Every morning") } else if pod == "evening" || pod == "night" { notes.append("Every evening") }
                return RecurrenceRule(frequency: .DAILY, interval: 1, startDate: today)
            },
            { m in RecurrenceRule(frequency: freqOf(m.groupValues[1].isEmpty ? m.groupValues[2] : m.groupValues[1]), interval: 1, startDate: today) },
        ]
        for (re, build) in zip(Self.reRecur, recurrenceBuilders) {
            guard let m = re.find(lower), let rule = build(m) else { continue }
            let s = span(m)
            result.recurrence = rule.with { $0.phrase = s.text }
            result.recurrenceEvidence = s
            break
        }

        // ------------------------------------------------ explicit time of day
        var time: LocalTime?, timeSpan: Span?
        func hm(_ h: Int, _ m: String, _ ampm: String, _ phrase: String) -> LocalTime? {
            let minute = Int(m) ?? 0
            if minute > 59 || h > 23 { return nil }
            var hour = h
            if ampm.hasPrefix("p") && h < 12 { hour = h + 12 }
            else if ampm.hasPrefix("a") && h == 12 { hour = 0 }
            else if ampm.isEmpty && (1...6).contains(h) { notes.append("Assumed \"\(phrase)\" means \(h) pm"); hour = h + 12 }
            return LocalTime.of(hour, minute)
        }
        if let m = Self.reTime.find(lower) {
            let g = m.groupValues, s = span(m)
            var parsed: LocalTime?
            if !g[4].isEmpty { parsed = g[4] == "midnight" ? LocalTime.of(23, 59) : .noon }
            else if !g[1].isEmpty { parsed = hm(Int(g[1])!, g[2], g[3], s.text) }
            else if !g[5].isEmpty { parsed = hm(Int(g[5])!, g[6], g[7], s.text) }
            else if !g[8].isEmpty { parsed = hm(Int(g[8])!, g[9], "", s.text) }
            if let parsed { time = parsed; timeSpan = s }
        }

        // ------------------------------------------------ dates / relative days
        let dateBuilders: [(Rx.Match) -> D?] = [
            { m in
                let n = num(m.groupValues[1]) ?? 1
                switch m.groupValues[2] {
                case "minute", "min", "hour":
                    let t = now.plus(m.groupValues[2] == "hour" ? .ofHours(Int64(n)) : .ofMinutes(Int64(n))).atZone(zone)
                    time = LocalTime.of(t.time.hour, t.time.minute)
                    return D(date: t.date)
                case "day": return D(date: today.plusDays(n))
                default: return D(date: today.plusWeeks(n))
                }
            },
            { _ in D(date: today.plusDays(2)) },
            { m in D(date: today.plusDays(1), notBefore: partOfDay(m.groupValues[1])) },
            { m in
                if m.value == "tonight" { return D(date: today, notBefore: LocalTime.of(18, 0)) }
                if !m.groupValues[1].isEmpty { return D(date: today, notBefore: partOfDay(m.groupValues[1])) }
                return D(date: today)
            },
            { _ in
                let sat = today.dayOfWeek == 7 ? today : today.nextOrSame(6)
                return D(date: sat, end: sat.nextOrSame(7))
            },
            { _ in
                let coming = today.next(6), sat = [6, 7].contains(today.dayOfWeek) ? coming : coming.plusWeeks(1)
                return D(date: sat, end: sat.plusDays(1))
            },
            { _ in D(date: today.nextOrSame(7)) },
            { _ in let mon = today.next(1); return D(date: mon, end: mon.plusDays(6)) },
            { m in
                guard let dow = dayNames[m.groupValues[1]] else { return nil }
                let coming = today.next(dow), following = coming.plusWeeks(1)
                // "next Friday" is genuinely ambiguous when the coming Friday is in the same week.
                if coming.isBefore(today.next(1)) {
                    clar.append(Clarification(field: "deadline", question: "By \"\(m.value)\", do you mean \(fmt(coming)) or \(fmt(following))?"))
                }
                return D(date: coming)
            },
            { m in dayNames[m.groupValues[1]].map { D(date: today.nextOrSame($0)) } },
            { m in months[m.groupValues[2]].flatMap { dateOf($0, Int(m.groupValues[1])!) }.map { D(date: $0) } },
            { m in months[m.groupValues[1]].flatMap { dateOf($0, Int(m.groupValues[2])!) }.map { D(date: $0) } },
            { m in
                let d: LocalDate?
                switch m.groupValues[1] {
                case "christmas": d = dateOf(12, 25)
                case "christmas eve": d = dateOf(12, 24)
                default: d = dateOf(12, 31)
                }
                return d.map { D(date: m.value.hasPrefix("before") ? $0.minusDays(1) : $0) }
            },
        ]
        let recurrenceEvidence = result.recurrenceEvidence
        for (re, build) in zip(Self.reDate, dateBuilders) {
            guard let match = re.findAll(lower).first(where: { mm in recurrenceEvidence.map { !($0.start..<$0.end).contains(mm.start) } ?? true }) else { continue }
            let s = span(match)
            guard let d = build(match) else { continue }
            let explicitTime = time
            result.deadline = Deadline(date: d.date, time: explicitTime, zoneId: nil, phrase: s.text.trimmed, endDate: d.end, notBefore: explicitTime == nil ? d.notBefore : nil)
            result.deadlineEvidence = timeSpan.map { merge(s, $0, text) } ?? s
            break
        }
        if result.deadline == nil, let t = time, let ts = timeSpan, result.recurrence == nil {
            // "at 5pm" alone: today if still ahead, otherwise tomorrow.
            let date = now.atZone(zone).toLocalTime().isBefore(t) ? today : today.plusDays(1)
            result.deadline = Deadline(date: date, time: t, zoneId: nil, phrase: ts.text)
            result.deadlineEvidence = ts
        }
        if let r = result.recurrence, let ev = result.recurrenceEvidence, let t = time, let ts = timeSpan {
            result.recurrence = r.with { $0.time = t }
            result.recurrenceEvidence = merge(ev, ts, text)
            if result.deadline?.date == today && result.deadlineEvidence == ts { result.deadline = nil; result.deadlineEvidence = nil }
        }
        // A weekly rule anchored on its weekday starts at the first matching date.
        if let r = result.recurrence {
            let start = result.deadline?.date ?? today
            result.recurrence = r.with { $0.startDate = start }
        }
        result.clarifications = clar
        result.notes = notes
        return result
    }

    private func merge(_ a: Span, _ b: Span, _ text: String) -> Span {
        let s = min(a.start, b.start), e = max(a.end, b.end)
        // Only merge when the two are adjacent-ish ("tomorrow at 5pm"); otherwise keep the first.
        return e - s <= a.text.utf16Length + b.text.utf16Length + 4 ? Span(s, e, text.sub(s, e)) : a
    }

    private func freqOf(_ w: String) -> Frequency {
        switch w {
        case "day", "daily": return .DAILY
        case "week", "weekly": return .WEEKLY
        case "month", "monthly": return .MONTHLY
        default: return .YEARLY
        }
    }

    private func partOfDay(_ s: String) -> LocalTime? {
        switch s {
        case "morning": return LocalTime.of(8, 0)
        case "afternoon": return LocalTime.of(12, 0)
        case "evening", "night": return LocalTime.of(18, 0)
        default: return nil
        }
    }

    private func dateOf(_ month: Int, _ day: Int) -> LocalDate? {
        // Like java.time: 29 February only exists in the years that have it.
        guard day >= 1, day <= LocalDate.lengthOfMonth(today.year, month) else { return nil }
        let thisYear = LocalDate(today.year, month, day)
        guard thisYear.isBefore(today) else { return thisYear }
        return day <= LocalDate.lengthOfMonth(today.year + 1, month) ? LocalDate(today.year + 1, month, day) : nil
    }

    static let shortDays = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"]
    static let shortMonths = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
    private func fmt(_ d: LocalDate) -> String { "\(Self.shortDays[d.dayOfWeek - 1]) \(d.day) \(Self.shortMonths[d.month - 1])" }
}
