// Port of core/agent/providers/*.kt. All three speak plain HTTPS through the injected transport.
import Foundation

private func uniqued(_ items: [String]) -> [String] {
    var seen = Set<String>()
    return items.filter { seen.insert($0).inserted }
}

private func deliver(_ http: HttpSend, _ request: HttpRequest, vendor: String) async throws -> HttpResponse {
    do { return try await http(request) } catch is NetworkError {
        throw ProviderError("Network problem reaching \(vendor) – will retry.", retryable: true)
    }
}

/// Claude via the Messages API (there is no official Swift SDK). Manual tool loop so every call passes the policy gate.
/// Assistant turns are persisted as the API's own message JSON and replayed unchanged, which keeps
/// server-tool blocks (web search) and thinking blocks valid across process restarts.
public struct AnthropicProvider: LlmProvider {
    public let config: ProviderConfig
    let apiKey: () -> String, http: HttpSend
    /// Server-side refusal fallback (beta) – keeps the same provider and API key.
    let refusalFallback: Bool

    public init(_ config: ProviderConfig, apiKey: @escaping () -> String, http: @escaping HttpSend, refusalFallback: Bool = true) {
        self.config = config; self.apiKey = apiKey; self.http = http; self.refusalFallback = refusalFallback
    }

    public func buildBody(_ req: ProviderRequest) -> JSON {
        var messages = [JSON]()
        for item in req.history {
            switch item {
            case .user(let text): messages.append(["role": "user", "content": .string(text)])
            case .assistant(let text, _, let raw, _):
                messages.append(raw.flatMap(JSON.parse) ?? ["role": "assistant", "content": .string(text.isBlank ? "(no text)" : text)])
            case .toolResults(let results):
                messages.append(["role": "user", "content": .array(results.map {
                    ["type": "tool_result", "tool_use_id": .string($0.callId), "content": .string($0.content), "is_error": .bool($0.isError)]
                })])
            }
        }
        var tools: [JSON] = req.tools.map { ["name": .string($0.name), "description": .string($0.description), "input_schema": $0.inputSchema] }
        if req.nativeWebSearch { tools.append(["type": "web_search_20260209", "name": "web_search", "max_uses": 5]) }
        var body: [String: JSON] = ["model": .string(config.model), "max_tokens": 16000, "system": .string(req.system), "messages": .array(messages)]
        if !tools.isEmpty { body["tools"] = .array(tools) }
        if let container = req.containerId { body["container"] = .string(container) }
        if refusalFallback { body["fallbacks"] = "default" }
        return .object(body)
    }

    public func send(_ request: ProviderRequest) async throws -> AssistantTurn {
        var headers = ["x-api-key": apiKey(), "anthropic-version": "2026-10-21", "content-type": "application/json"]
        if refusalFallback { headers["anthropic-beta"] = "server-side-fallback-2026-07-01" }
        let base = (config.baseUrl ?? "https://api.anthropic.com").trimEnd(["/"])
        let r = try await deliver(http, HttpRequest("POST", "\(base)/v1/messages", headers: headers, body: buildBody(request).text), vendor: "Anthropic")
        let root = JSON.parse(r.body)
        switch r.status {
        case 200..<300: break
        case 401: throw ProviderError("Anthropic rejected the API key (401). Update it in Settings → AI providers.", retryable: false)
        case 403: throw ProviderError("Anthropic denied access to model \(config.model).", retryable: false)
        case 429: throw ProviderError("Anthropic rate limit – will retry later.", retryable: true)
        case 529: throw ProviderError("Anthropic is overloaded – will retry later.", retryable: true)
        case 500...: throw ProviderError("Anthropic server error – will retry later.", retryable: true)
        default:
            let detail = root?["error"]?["message"]?.content ?? String(r.body.prefix(300))
            throw ProviderError("Anthropic error \(r.status): \(detail)", retryable: false)
        }
        guard let root else { throw ProviderError("Anthropic sent an unreadable reply – will retry.", retryable: true) }
        return toTurn(root)
    }

    public func toTurn(_ msg: JSON) -> AssistantTurn {
        let content = msg["content"]?.array ?? []
        let text = content.filter { $0["type"]?.content == "text" }.compactMap { $0["text"]?.content }.joined(separator: "\n").trimmed
        let calls: [ToolCall] = content.filter { $0["type"]?.content == "tool_use" }.compactMap { b in
            guard let id = b["id"]?.content, let name = b["name"]?.content else { return nil }
            return ToolCall(id: id, name: name, argumentsJson: (b["input"] ?? [:]).text)
        }
        // On a search error `content` is an object, not a list, so `.array` skips it.
        let sources = content.filter { $0["type"]?.content == "web_search_tool_result" }
            .flatMap { $0["content"]?.array ?? [] }.compactMap { $0["url"]?.content }
        let stop: StopKind
        switch msg["stop_reason"]?.content {
        case "end_turn", "stop_sequence": stop = .END_TURN
        case "tool_use": stop = .TOOL_USE
        case "pause_turn": stop = .PAUSED
        case "max_tokens": stop = .MAX_TOKENS
        case "refusal": stop = .REFUSAL
        default: stop = .OTHER
        }
        let raw: JSON = ["role": "assistant", "content": .array(content)]
        return AssistantTurn(text: text, toolCalls: calls, stop: stop, providerRaw: raw.text, sources: uniqued(sources),
                             containerId: msg["container"]?["id"]?.content,
                             inputTokens: msg["usage"]?["input_tokens"]?.long ?? 0, outputTokens: msg["usage"]?["output_tokens"]?.long ?? 0)
    }
}

private func postJson(_ http: HttpSend, _ url: String, _ key: String, _ body: JSON, vendor: String) async throws -> JSON {
    let request = HttpRequest("POST", url, headers: ["Authorization": "Bearer \(key)", "Content-Type": "application/json"], body: body.text)
    let r = try await deliver(http, request, vendor: vendor)
    if r.status == 401 { throw ProviderError("\(vendor) rejected the API key (401). Update it in Settings → AI providers.", retryable: false) }
    if r.status == 403 { throw ProviderError("\(vendor) denied access (403).", retryable: false) }
    if r.status == 429 || r.status >= 500 { throw ProviderError("\(vendor) temporarily unavailable (\(r.status)) – will retry.", retryable: true) }
    if !r.ok { throw ProviderError("\(vendor) error \(r.status): \(r.body.prefix(300))", retryable: false) }
    guard let root = JSON.parse(r.body), root.isObject else { throw ProviderError("\(vendor) sent an unreadable reply – will retry.", retryable: true) }
    return root
}

private func resultText(_ r: ToolResult) -> JSON { .string(r.isError ? "ERROR: \(r.content)" : r.content) }

/// OpenAI Responses API (function tools + built-in web_search). Runs statelessly (`store: false`): the
/// output items of each turn are persisted and sent back as input, so no server-side state is required.
public struct OpenAiResponsesProvider: LlmProvider {
    public let config: ProviderConfig
    let apiKey: () -> String, http: HttpSend

    public init(_ config: ProviderConfig, apiKey: @escaping () -> String, http: @escaping HttpSend) {
        self.config = config; self.apiKey = apiKey; self.http = http
    }

    public func buildBody(_ req: ProviderRequest) -> JSON {
        var input = [JSON]()
        for item in req.history {
            switch item {
            case .user(let text): input.append(["role": "user", "content": .string(text)])
            case .assistant(let text, _, let raw, _):
                if let items = raw.flatMap(JSON.parse)?.array { input += items } else { input.append(["role": "assistant", "content": .string(text)]) }
            case .toolResults(let results):
                input += results.map { ["type": "function_call_output", "call_id": .string($0.callId), "output": resultText($0)] }
            }
        }
        var tools: [JSON] = req.tools.map {
            ["type": "function", "name": .string($0.name), "description": .string($0.description), "parameters": $0.inputSchema]
        }
        if req.nativeWebSearch { tools.append(["type": "web_search"]) }
        return ["model": .string(config.model), "instructions": .string(req.system), "store": false, "input": .array(input), "tools": .array(tools)]
    }

    public func send(_ request: ProviderRequest) async throws -> AssistantTurn {
        let base = (config.baseUrl ?? "https://api.openai.com/v1").trimEnd(["/"])
        return parse(try await postJson(http, "\(base)/responses", apiKey(), buildBody(request), vendor: "OpenAI"))
    }

    public func parse(_ root: JSON) -> AssistantTurn {
        let output = root["output"]?.array ?? []
        var lines = [String](), calls = [ToolCall](), sources = [String](), refused = false
        for o in output {
            switch o["type"]?.content {
            case "message":
                for c in o["content"]?.array ?? [] {
                    if let t = c["text"]?.content { lines.append(t) }
                    if c["type"]?.content == "refusal" { refused = true }
                    sources += (c["annotations"]?.array ?? []).compactMap { $0["url"]?.content }
                }
            case "function_call":
                if let id = o["call_id"]?.content, let name = o["name"]?.content {
                    calls.append(ToolCall(id: id, name: name, argumentsJson: o["arguments"]?.content ?? "{}"))
                }
            default: break
            }
        }
        let stop: StopKind
        if refused { stop = .REFUSAL }
        else if !calls.isEmpty { stop = .TOOL_USE }
        else if root["status"]?.content == "incomplete" && root["incomplete_details"]?["reason"]?.content == "max_output_tokens" { stop = .MAX_TOKENS }
        else { stop = .END_TURN }
        return AssistantTurn(text: lines.joined(separator: "\n").trimmed, toolCalls: calls, stop: stop, providerRaw: JSON.array(output).text,
                             sources: uniqued(sources),
                             inputTokens: root["usage"]?["input_tokens"]?.long ?? 0, outputTokens: root["usage"]?["output_tokens"]?.long ?? 0)
    }
}

/// Chat Completions-compatible endpoints: xAI (https://api.x.ai/v1) and other compatible APIs.
/// No provider-native search here – research uses the app's own search/fetch tools.
public struct OpenAiCompatibleChatProvider: LlmProvider {
    public let config: ProviderConfig
    let apiKey: () -> String, http: HttpSend

    public init(_ config: ProviderConfig, apiKey: @escaping () -> String, http: @escaping HttpSend) {
        self.config = config; self.apiKey = apiKey; self.http = http
    }

    public func buildBody(_ req: ProviderRequest) -> JSON {
        var messages: [JSON] = [["role": "system", "content": .string(req.system)]]
        for item in req.history {
            switch item {
            case .user(let text): messages.append(["role": "user", "content": .string(text)])
            case .assistant(let text, _, let raw, _):
                messages.append(raw.flatMap(JSON.parse) ?? ["role": "assistant", "content": .string(text)])
            case .toolResults(let results):
                messages += results.map { ["role": "tool", "tool_call_id": .string($0.callId), "content": resultText($0)] }
            }
        }
        var body: [String: JSON] = ["model": .string(config.model), "messages": .array(messages)]
        if !req.tools.isEmpty {
            body["tools"] = .array(req.tools.map {
                ["type": "function", "function": ["name": .string($0.name), "description": .string($0.description), "parameters": $0.inputSchema]]
            })
        }
        return .object(body)
    }

    public func send(_ request: ProviderRequest) async throws -> AssistantTurn {
        let base = (config.baseUrl ?? "https://api.x.ai/v1").trimEnd(["/"])
        return try parse(try await postJson(http, "\(base)/chat/completions", apiKey(), buildBody(request), vendor: config.vendor))
    }

    public func parse(_ root: JSON) throws -> AssistantTurn {
        guard let choice = root["choices"]?.array?.first, let message = choice["message"], message.isObject else {
            throw ProviderError("Empty response", retryable: true)
        }
        let calls: [ToolCall] = (message["tool_calls"]?.array ?? []).compactMap { c in
            guard let id = c["id"]?.content, let name = c["function"]?["name"]?.content else { return nil }
            return ToolCall(id: id, name: name, argumentsJson: c["function"]?["arguments"]?.content ?? "{}")
        }
        let stop: StopKind
        switch choice["finish_reason"]?.content {
        case "tool_calls": stop = .TOOL_USE
        case "length": stop = .MAX_TOKENS
        case "content_filter": stop = .REFUSAL
        default: stop = calls.isEmpty ? .END_TURN : .TOOL_USE
        }
        return AssistantTurn(text: (message["content"]?.content ?? "").trimmed, toolCalls: calls, stop: stop, providerRaw: message.text,
                             inputTokens: root["usage"]?["prompt_tokens"]?.long ?? 0, outputTokens: root["usage"]?["completion_tokens"]?.long ?? 0)
    }
}
