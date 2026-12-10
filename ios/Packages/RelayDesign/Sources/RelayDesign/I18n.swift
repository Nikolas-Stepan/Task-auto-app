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
    private static var templates: [(NSRegularExpression, String, [Int])] = [] // pattern, translation, kind of each gap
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
        var found: [(Int, NSRegularExpression, String, [Int])] = []
        for (key, value) in table where !value.isEmpty {
            if key.contains("{}") {
                // A pattern with almost no fixed words ("{} – {}") would also match what people wrote themselves.
                guard key.replacingOccurrences(of: "{}", with: "").filter(\.isLetter).count >= 3 else { continue }
                let parts = key.components(separatedBy: "{}")
                let pattern = "^" + parts.map(NSRegularExpression.escapedPattern(for:)).joined(separator: "(.*?)") + "$"
                if let re = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive, .dotMatchesLineSeparators]) {
                    found.append((key.count - 2 * (parts.count - 1), re, value, gapKinds(parts)))
                }
            } else { exact[key.lowercased()] = value }
        }
        // As written wins, so "Every day" and "every day" each keep their own.
        for (key, value) in table where !value.isEmpty && !key.contains("{}") { exact[key] = value }
        templates = found.sorted { $0.0 > $1.0 }.map { ($0.1, $0.2, $0.3) } // the most specific wording wins
    }

    /// 1 = a gap in “quotes” holds a person's own words and is shown as written; 2 = a gap glued to a word
    /// ("slip{}", "{}{} notice") holds an English ending such as "s" or "nd", which a translation drops; 0 = the rest.
    static func gapKinds(_ parts: [String]) -> [Int] {
        (0..<max(0, parts.count - 1)).map { i in
            let before = parts[i]
            if before.hasSuffix("“") { return 1 }
            if before.last?.isLetter == true || (before.isEmpty && i > 0) { return 2 }
            return 0
        }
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
        let locale = Locale(identifier: language) // Turkish capitals: i → İ
        var out = s
        var found = false
        let asWritten = exact[s]
        if let hit = asWritten ?? exact[s.lowercased()] {
            out = hit; found = true
        } else {
            let range = NSRange(s.startIndex..., in: s)
            for (re, value, kinds) in templates {
                guard let m = re.firstMatch(in: s, range: range) else { continue }
                var gaps: [String] = []
                for i in 1..<m.numberOfRanges {
                    let text = Range(m.range(at: i), in: s).map { String(s[$0]).trimmingCharacters(in: .whitespacesAndNewlines) } ?? ""
                    switch i - 1 < kinds.count ? kinds[i - 1] : 0 {
                    case 1: gaps.append(text)
                    case 2: gaps.append(text.count <= 2 && text.allSatisfy(\.isLetter) ? "" : translate(text))
                    default: gaps.append(translate(text))
                    }
                }
                // Filled piece by piece, so a gap that itself contains "{}" cannot swallow the next one.
                let pieces = value.components(separatedBy: "{}")
                out = pieces.enumerated().map { i, piece in piece + (i < pieces.count - 1 && i < gaps.count ? gaps[i] : "") }.joined()
                found = true
                break
            }
        }
        if found {
            if shouting { out = out.uppercased(with: locale) }
            // "Every 3 days" found under the key "every {}days" keeps its capital.
            else if asWritten == nil, s.first?.isUppercase == true, out.first?.isLowercase == true {
                out = out.prefix(1).capitalized(with: locale) + out.dropFirst()
            }
        }
        if cache.count < 4000 { cache[s] = out }
        return out
    }
}

/// The text in the device language, or unchanged when there is no translation.
public func tr(_ s: String) -> String { I18n.tr(s) }
