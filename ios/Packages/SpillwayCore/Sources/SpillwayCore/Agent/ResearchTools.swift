// Port of core/agent/tools/ResearchTools.kt, over an injected HTTP transport so it runs in tests and on Linux.
import Foundation

public struct HttpRequest: Sendable {
    public var method: String, url: String, headers: [String: String], body: String?
    public init(_ method: String = "GET", _ url: String, headers: [String: String] = [:], body: String? = nil) {
        self.method = method; self.url = url; self.headers = headers; self.body = body
    }
}

public struct HttpResponse: Sendable {
    public let status: Int, body: String
    public init(_ status: Int, _ body: String) { self.status = status; self.body = body }
    public var ok: Bool { (200..<300).contains(status) }
}

/// The app supplies a URLSession-backed one. Must throw `NetworkError` for connection problems.
public typealias HttpSend = (HttpRequest) async throws -> HttpResponse

/// Fetches a public web page as plain text (for opening hours, prices, terms).
public struct FetchUrlTool: AgentTool {
    let http: HttpSend, maxChars: Int
    public init(_ http: @escaping HttpSend, maxChars: Int = 12_000) { self.http = http; self.maxChars = maxChars }

    public let spec = ToolSpec(
        "fetch_url", "Fetch a public https web page and return its text (truncated). Use to verify opening hours, dates, prices and terms.",
        schema(["url"], ["url": prop("string", "https URL")]))
    public let sideEffect = false
    public func propose(_ args: JSON) async throws -> ProposedAction? { .research(query: try args.str("url")) }

    static let privateHost = Rx("^(0|10|127|169\\.254|192\\.168|172\\.(1[6-9]|2\\d|3[01]))\\.")

    public func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        let url = try args.str("url")
        guard let parts = URLComponents(string: url), let scheme = parts.scheme, let host = parts.host?.lowercased(), !host.isEmpty else {
            throw ToolArgumentError("Invalid URL")
        }
        guard scheme.lowercased() == "https" else { throw ToolArgumentError("Only https URLs are fetched") }
        // A colon means an IPv6 literal; none of those are public pages a task needs.
        if host == "localhost" || host.contains(":") || Self.privateHost.containsMatchIn(host) { throw ToolArgumentError("Private addresses are not fetched") }
        let r = try await http(HttpRequest("GET", url, headers: ["User-Agent": "Spillway/1.0 (task assistant)"]))
        guard r.ok else { return ToolOutcome(.FAILED, "HTTP \(r.status) for \(url)") }
        let text = String(Self.htmlToText(r.body).prefix(maxChars))
        return ToolOutcome(.SUCCEEDED, "URL: \(url)\n\(text)", externalRef: url, evidence: .RESEARCH, userNote: "Read \(host)")
    }

    public static func htmlToText(_ html: String) -> String {
        var s = Rx("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>").replace(html, " ")
        s = Rx("(?i)<br\\s*/?>|</p>|</li>|</h\\d>|</tr>").replace(s, "\n")
        s = Rx("<[^>]+>").replace(s, " ")
        for (entity, char) in [("&nbsp;", " "), ("&amp;", "&"), ("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&#39;", "'")] {
            s = s.replacingOccurrences(of: entity, with: char)
        }
        s = Rx("[ \\t]+").replace(s, " ")
        return Rx("\\n\\s*\\n+").replace(s, "\n").trimmed
    }
}

/// Web search through the Brave Search API (needs the user's own key). Used for providers without
/// provider-native web search (xAI chat completions, custom endpoints).
public struct BraveSearchTool: AgentTool {
    let http: HttpSend, apiKey: () -> String?, baseUrl: String
    public init(_ http: @escaping HttpSend, apiKey: @escaping () -> String?, baseUrl: String = "https://api.search.brave.com") {
        self.http = http; self.apiKey = apiKey; self.baseUrl = baseUrl
    }

    public let spec = ToolSpec("web_search", "Search the web. Returns titles, URLs and snippets.", schema(["query"], ["query": prop("string", "Search query")]))
    public let sideEffect = false
    public func propose(_ args: JSON) async throws -> ProposedAction? { .research(query: try args.str("query")) }

    public func execute(_ args: JSON, _ idempotencyKey: String, _ ctx: ToolContext) async throws -> ToolOutcome {
        let query = try args.str("query")
        guard let key = apiKey() else { return ToolOutcome(.FAILED, "Web search is not set up (no search API key).") }
        // Spelled out: CharacterSet.alphanumerics also lets non-ASCII letters through unencoded.
        let unreserved = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~")
        let q = query.addingPercentEncoding(withAllowedCharacters: unreserved) ?? ""
        let r = try await http(HttpRequest("GET", "\(baseUrl)/res/v1/web/search?q=\(q)&count=8", headers: ["X-Subscription-Token": key, "Accept": "application/json"]))
        guard r.ok else { return ToolOutcome(.FAILED, "Search failed: HTTP \(r.status)") }
        let results = (JSON.parse(r.body)?["web"]?["results"]?.array ?? []).map { o in
            "\(o["title"]?.content ?? "")\n\(o["url"]?.content ?? "")\n\(o["description"]?.content ?? "")"
        }.joined(separator: "\n\n")
        return ToolOutcome(.SUCCEEDED, results.isBlank ? "No results." : results, evidence: .RESEARCH, userNote: "Searched: \(query)")
    }
}
