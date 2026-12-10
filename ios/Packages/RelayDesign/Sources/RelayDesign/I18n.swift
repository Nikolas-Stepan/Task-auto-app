import Foundation

/// Translates what the app shows. The English text is the key, so call sites stay readable and a missing
/// translation simply shows English. Tables live in `/i18n/<language>.json`, shared with the Android app.
///
/// A key may hold `{}` gaps for the parts that change ("File {} slips"); what fills a gap is translated too.
/// shortcut: no plural forms – translations are worded to read right with any number; move to the platform's
/// plural rules if that wording ever reads badly.
public enum I18n {
    private static let lock = NSLock()
    private static var loaded = false
    private static var exact: [String: String] = [:]                 // lowercased key → translation
    private static var templates: [(NSRegularExpression, String)] = []
    private static var cache: [String: String] = [:]
    public private(set) static var language = "en"

    /// Installs a table directly (tests) or, with nil, the one for the device language.
    public static func load(_ table: [String: String]? = nil, language code: String? = nil) {
        lock.lock(); defer { lock.unlock() }
        loaded = true; exact = [:]; templates = []; cache = [:]; language = "en"
        var table = table, code = code
        if table == nil {
            for tag in Locale.preferredLanguages {
                let c = String(tag.prefix(2)).lowercased()
                if c == "en" { break }
                if let url = Bundle.main.url(forResource: c, withExtension: "json", subdirectory: "i18n"),
                   let data = try? Data(contentsOf: url),
                   let t = try? JSONSerialization.jsonObject(with: data) as? [String: String] { table = t; code = c; break }
            }
        }
        guard let table else { return }
        language = code ?? "xx"
        var found: [(Int, NSRegularExpression, String)] = []
        for (key, value) in table where !value.isEmpty {
            if key.contains("{}") {
                // A pattern with almost no fixed words ("{} – {}") would also match what people wrote themselves.
                guard key.replacingOccurrences(of: "{}", with: "").filter(\.isLetter).count >= 3 else { continue }
                let pattern = "^" + key.components(separatedBy: "{}").map(NSRegularExpression.escapedPattern(for:)).joined(separator: "(.+?)") + "$"
                if let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive, .dotMatchesLineSeparators]) {
                    found.append((key.count - 2 * (key.components(separatedBy: "{}").count - 1), re, value))
                }
            } else { exact[key.lowercased()] = value }
        }
        // As written wins, so "Every day" and "every day" each keep their own.
        for (key, value) in table where !value.isEmpty && !key.contains("{}") { exact[key] = value }
        templates = found.sorted { $0.0 > $1.0 }.map { ($0.1, $0.2) } // the most specific wording wins
    }

    public static func tr(_ s: String) -> String {
        if !loaded { load() }
        lock.lock(); defer { lock.unlock() }
        // Keys are stored trimmed; pieces like " · default" keep their own spacing.
        let core = s.trimmingCharacters(in: .whitespacesAndNewlines)
        guard core.count != s.count, !core.isEmpty, let r = s.range(of: core) else { return translate(s) }
        return String(s[..<r.lowerBound]) + translate(core) + String(s[r.upperBound...])
    }

    private static func translate(_ s: String) -> String {
        guard !exact.isEmpty || !templates.isEmpty, s.count <= 400, s.rangeOfCharacter(from: .letters) != nil else { return s }
        if let hit = cache[s] { return hit }
        let shouting = s == s.uppercased() && s != s.lowercased()
        var out = s
        if let hit = exact[s] ?? exact[s.lowercased()] {
            out = shouting ? hit.uppercased() : hit
        } else {
            let range = NSRange(s.startIndex..., in: s)
            for (re, value) in templates {
                guard let m = re.firstMatch(in: s, range: range) else { continue }
                var filled = value
                for i in 1..<m.numberOfRanges {
                    guard let r = Range(m.range(at: i), in: s), let gap = filled.range(of: "{}") else { continue }
                    filled.replaceSubrange(gap, with: translate(String(s[r])))
                }
                out = shouting ? filled.uppercased() : filled
                break
            }
        }
        if cache.count < 4000 { cache[s] = out }
        return out
    }
}

/// The text in the device language, or unchanged when there is no translation.
public func tr(_ s: String) -> String { I18n.tr(s) }
