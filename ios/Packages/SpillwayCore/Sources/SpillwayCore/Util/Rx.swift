import Foundation

/// A Kotlin-`Regex` look-alike over NSRegularExpression (same ICU engine on iOS and Linux).
/// All offsets are UTF-16 code units, exactly like Kotlin string indices, so spans port unchanged.
public struct Rx: @unchecked Sendable {
    let re: NSRegularExpression

    /// Patterns are compile-time constants; a bad one is a programming error.
    public init(_ pattern: String, ignoreCase: Bool = false) {
        re = try! NSRegularExpression(pattern: pattern, options: ignoreCase ? [.caseInsensitive] : [])
    }

    public struct Match: Sendable {
        /// UTF-16 offsets of the whole match, end exclusive.
        public let start: Int, end: Int
        /// Group 0 is the whole match; a group that did not take part is "".
        public let groupValues: [String]
        /// UTF-16 start offsets per group, nil when the group did not take part.
        public let groupStarts: [Int?]
        public var value: String { groupValues[0] }
    }

    private func match(_ r: NSTextCheckingResult, _ ns: NSString) -> Match {
        var values = [String](), starts = [Int?]()
        for i in 0..<r.numberOfRanges {
            let g = r.range(at: i)
            if g.location == NSNotFound { values.append(""); starts.append(nil) } else { values.append(ns.substring(with: g)); starts.append(g.location) }
        }
        return Match(start: r.range.location, end: r.range.location + r.range.length, groupValues: values, groupStarts: starts)
    }

    public func find(_ s: String, from: Int = 0) -> Match? {
        let ns = NSString(string: s)
        guard from <= ns.length else { return nil }
        return re.firstMatch(in: s, range: NSRange(location: from, length: ns.length - from)).map { match($0, ns) }
    }

    public func findAll(_ s: String) -> [Match] {
        let ns = NSString(string: s)
        return re.matches(in: s, range: NSRange(location: 0, length: ns.length)).map { match($0, ns) }
    }

    public func containsMatchIn(_ s: String) -> Bool { find(s) != nil }

    /// True when the whole string matches.
    public func matches(_ s: String) -> Bool {
        let len = NSString(string: s).length
        guard let r = re.firstMatch(in: s, options: [.anchored], range: NSRange(location: 0, length: len)) else { return false }
        return r.range.length == len
    }

    /// Replaces every match with the literal `replacement`.
    public func replace(_ s: String, _ replacement: String) -> String {
        re.stringByReplacingMatches(in: s, range: NSRange(location: 0, length: NSString(string: s).length),
                                    withTemplate: NSRegularExpression.escapedTemplate(for: replacement))
    }

    /// Like Kotlin's `split`: empty pieces are kept, including a trailing one.
    public func split(_ s: String) -> [String] {
        let ns = NSString(string: s)
        var out = [String](), last = 0
        for m in re.matches(in: s, range: NSRange(location: 0, length: ns.length)) where m.range.length > 0 {
            out.append(ns.substring(with: NSRange(location: last, length: m.range.location - last)))
            last = m.range.location + m.range.length
        }
        out.append(ns.substring(from: last))
        return out
    }

    /// `words` as one alternation, longest first, with any run of spaces allowed between words.
    public static func alternation(_ words: [String]) -> String {
        words.sorted { $0.count > $1.count }
            .map { NSRegularExpression.escapedPattern(for: $0).replacingOccurrences(of: " ", with: "\\s+") }
            .joined(separator: "|")
    }
}

extension String {
    /// Kotlin `trim()`.
    var trimmed: String { trimmingCharacters(in: .whitespacesAndNewlines) }
    var trimmedStart: String { String(drop(while: { $0.isWhitespace })) }
    func trimStart(_ chars: Set<Character>) -> String { String(drop(while: { chars.contains($0) })) }
    func trimEnd(_ chars: Set<Character>) -> String {
        var s = Substring(self)
        while let l = s.last, chars.contains(l) { s.removeLast() }
        return String(s)
    }
    /// Kotlin `substring(start, end)` in UTF-16 offsets.
    func sub(_ start: Int, _ end: Int? = nil) -> String {
        let ns = NSString(string: self)
        let e = min(end ?? ns.length, ns.length), s = max(0, min(start, e))
        return ns.substring(with: NSRange(location: s, length: e - s))
    }
    var utf16Length: Int { NSString(string: self).length }
    var isBlank: Bool { allSatisfy(\.isWhitespace) }
    /// Words separated by any whitespace, empties dropped.
    var words: [String] { split(whereSeparator: \.isWhitespace).map(String.init) }
    var capitalizedFirst: String { isEmpty ? self : prefix(1).uppercased() + dropFirst() }
}
