// Port of core/extract/AmountParser.kt.
import Foundation

public struct AmountMatch: Hashable, Sendable {
    public let quantity: Int?, unit: Money, span: Span, item: String?
}

/// Finds explicit money amounts ("€20", "20 euros", "two $15 gift cards"). Never guesses a currency.
public enum AmountParser {
    static let symbols = ["€": "EUR", "$": "USD", "£": "GBP"]
    static let currencyWords = [
        "euro": "EUR", "euros": "EUR", "eur": "EUR", "dollar": "USD", "dollars": "USD", "usd": "USD",
        "pound": "GBP", "pounds": "GBP", "gbp": "GBP", "crowns": "CZK", "czk": "CZK", "koruna": "CZK",
        "zloty": "PLN", "pln": "PLN", "francs": "CHF",
    ]
    static let qtyWords = [
        "a": 1, "an": 1, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6,
        "seven": 7, "eight": 8, "nine": 9, "ten": 10, "a couple of": 2, "couple of": 2,
    ]
    static let qty = "(?:(\\d{1,3})|(" + qtyWords.keys.sorted { $0.count > $1.count }.joined(separator: "|") + "))\\s+(?:x\\s+)?"
    static let num = "(\\d+(?:[.,]\\d{1,2})?)"
    static let tail = "(?=$|[,.;—–-]|\\s(?:one|for|from|at|and|to|by|this|today|tomorrow)\\b)"
    static let reSymbolFirst = Rx("(?:\(qty))?(€|\\$|£)\\s?\(num)(?:\\s+([a-z][a-z -]{0,40}?))?\(tail)", ignoreCase: true)
    static let reWordAfter = Rx("(?:\(qty))?\(num)\\s?(" + currencyWords.keys.sorted { $0.count > $1.count }.joined(separator: "|")
        + ")\\b(?:\\s+(?:worth of\\s+)?([a-z][a-z -]{0,40}?))?\(tail)", ignoreCase: true)

    public static func find(_ text: String) -> AmountMatch? {
        func build(_ m: Rx.Match, amount: String, currency: String?) -> AmountMatch? {
            guard let currency else { return nil }
            let g = m.groupValues, item = g[5].trimmed
            return AmountMatch(quantity: Int(g[1]) ?? qtyWords[g[2].lowercased()], unit: Money(amountMinor: minor(amount), currency: currency),
                               span: Span(m.start, m.end, m.value), item: item.isEmpty ? nil : item)
        }
        if let m = reSymbolFirst.find(text), let r = build(m, amount: m.groupValues[4], currency: symbols[m.groupValues[3]]) { return r }
        if let m = reWordAfter.find(text), let r = build(m, amount: m.groupValues[3], currency: currencyWords[m.groupValues[4].lowercased()]) { return r }
        return nil
    }

    static func minor(_ s: String) -> Int64 {
        let parts = s.replacingOccurrences(of: ",", with: ".").split(separator: ".", omittingEmptySubsequences: false)
        let whole = Int64(parts[0]) ?? 0
        let frac = parts.count > 1 ? Int64((String(parts[1]) + "00").prefix(2)) ?? 0 : 0
        return whole * 100 + frac
    }
}
