import XCTest
@testable import SpillwayCore

final class FakeHttp {
    var requests = [HttpRequest]()
    var reply: (HttpRequest) throws -> HttpResponse
    init(_ reply: @escaping (HttpRequest) throws -> HttpResponse) { self.reply = reply }
    var send: HttpSend { { req in self.requests.append(req); return try self.reply(req) } }
}

final class ProvidersTests: XCTestCase {
    let ctx = ToolContext(jobId: "j", taskTitle: "t", nowMs: 0)
    func config(_ kind: ProviderKind, baseUrl: String? = nil) -> ProviderConfig {
        ProviderConfig(id: "p", kind: kind, displayName: "P", model: "m-1", baseUrl: baseUrl, credentialRef: "k")
    }
    let request = ProviderRequest(
        system: "sys",
        history: [
            .user("hi"),
            .assistant(text: "", toolCalls: [], providerRaw: nil, paused: false),
            .toolResults([ToolResult("c1", "boom", isError: true)]),
        ],
        tools: [ToolSpec("fetch_url", "Fetch", schema(["url"], ["url": prop("string", "u")]))],
        nativeWebSearch: true, containerId: "cont-1")

    func providerError(_ body: () async throws -> AssistantTurn) async -> ProviderError? {
        do { _ = try await body(); return nil } catch { return error as? ProviderError }
    }

    // MARK: research tools

    func testHtmlToTextDropsScriptsAndTags() {
        let text = FetchUrlTool.htmlToText("<html><script>var a = '<p>';</script><h1>Open</h1><p>Mon&nbsp;9 &amp; Tue</p><STYLE>p{}</STYLE></html>")
        XCTAssertEqual(text, "Open\n Mon 9 & Tue")
    }

    func testFetchRefusesNonHttpsAndPrivateHosts() async {
        let http = FakeHttp { _ in HttpResponse(200, "x") }
        let tool = FetchUrlTool(http.send)
        for url in ["http://example.com", "https://localhost/a", "https://192.168.1.4/", "https://172.20.0.1/", "https://[::1]/", "not a url"] {
            do {
                _ = try await tool.execute(["url": .string(url)], "k", ctx)
                XCTFail("fetched \(url)")
            } catch { XCTAssertTrue(error is ToolArgumentError, url) }
        }
        XCTAssertTrue(http.requests.isEmpty)
    }

    func testFetchReturnsTruncatedTextAsResearchEvidence() async throws {
        let http = FakeHttp { _ in HttpResponse(200, "<p>Opening hours 9-17</p>") }
        let out = try await FetchUrlTool(http.send, maxChars: 13).execute(["url": "https://shop.example/hours"], "k", ctx)
        XCTAssertEqual(out.status, .SUCCEEDED)
        XCTAssertEqual(out.content, "URL: https://shop.example/hours\nOpening hours")
        XCTAssertEqual(out.evidence, .RESEARCH)
        XCTAssertEqual(out.userNote, "Read shop.example")
        let failing = FakeHttp { _ in HttpResponse(404, "") }
        let failed = try await FetchUrlTool(failing.send).execute(["url": "https://shop.example/x"], "k", ctx)
        XCTAssertEqual(failed.status, .FAILED)
    }

    func testBraveSearchNeedsKeyAndFormatsResults() async throws {
        let http = FakeHttp { _ in HttpResponse(200, #"{"web":{"results":[{"title":"T","url":"https://a.example","description":"D"}]}}"#) }
        let noKey = try await BraveSearchTool(http.send, apiKey: { nil }).execute(["query": "x"], "k", ctx)
        XCTAssertEqual(noKey.status, .FAILED)
        XCTAssertTrue(http.requests.isEmpty)
        let out = try await BraveSearchTool(http.send, apiKey: { "key" }).execute(["query": "cafés & bars+1"], "k", ctx)
        XCTAssertEqual(out.content, "T\nhttps://a.example\nD")
        XCTAssertEqual(http.requests.first?.url, "https://api.search.brave.com/res/v1/web/search?q=caf%C3%A9s%20%26%20bars%2B1&count=8")
        XCTAssertEqual(http.requests.first?.headers["X-Subscription-Token"], "key")
    }

    // MARK: Anthropic

    func testAnthropicBodyAndHeaders() async throws {
        let http = FakeHttp { _ in HttpResponse(200, #"{"content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn","usage":{"input_tokens":3,"output_tokens":4}}"#) }
        let turn = try await AnthropicProvider(config(.ANTHROPIC), apiKey: { "secret" }, http: http.send).send(request)
        XCTAssertEqual(turn.text, "ok")
        XCTAssertEqual(turn.stop, .END_TURN)
        XCTAssertEqual(turn.inputTokens, 3)
        let sent = try XCTUnwrap(http.requests.first)
        XCTAssertEqual(sent.url, "https://api.anthropic.com/v1/messages")
        XCTAssertEqual(sent.headers["x-api-key"], "secret")
        XCTAssertEqual(sent.headers["anthropic-beta"], "server-side-fallback-2026-07-01")
        let body = try XCTUnwrap(JSON.parse(sent.body ?? ""))
        XCTAssertEqual(body["model"], "m-1")
        XCTAssertEqual(body["fallbacks"], "default")
        XCTAssertEqual(body["container"], "cont-1")
        XCTAssertEqual(body["messages"]?.array?[1]["content"], "(no text)")
        XCTAssertEqual(body["messages"]?.array?[2]["content"]?.array?.first,
                       ["type": "tool_result", "tool_use_id": "c1", "content": "boom", "is_error": true])
        XCTAssertEqual(body["tools"]?.array?.first?["input_schema"]?["required"], ["url"])
        XCTAssertEqual(body["tools"]?.array?.last, ["type": "web_search_20260209", "name": "web_search", "max_uses": 5])
    }

    func testAnthropicTurnKeepsServerBlocksForReplay() throws {
        let reply = #"""
        {"content":[
          {"type":"server_tool_use","id":"s1","name":"web_search","input":{"query":"q"}},
          {"type":"web_search_tool_result","tool_use_id":"s1","content":[{"type":"web_search_result","url":"https://a.example","title":"A"},{"type":"web_search_result","url":"https://a.example","title":"A2"}]},
          {"type":"web_search_tool_result","tool_use_id":"s2","content":{"type":"web_search_tool_result_error","error_code":"max_uses_exceeded"}},
          {"type":"text","text":"Found it"},
          {"type":"tool_use","id":"t1","name":"fetch_url","input":{"url":"https://a.example"}}],
         "stop_reason":"tool_use","container":{"id":"cont-9"},"usage":{"input_tokens":1,"output_tokens":2}}
        """#
        let provider = AnthropicProvider(config(.ANTHROPIC), apiKey: { "k" }, http: FakeHttp { _ in HttpResponse(200, "") }.send, refusalFallback: false)
        let turn = provider.toTurn(try XCTUnwrap(JSON.parse(reply)))
        XCTAssertEqual(turn.stop, .TOOL_USE)
        XCTAssertEqual(turn.text, "Found it")
        XCTAssertEqual(turn.toolCalls, [ToolCall(id: "t1", name: "fetch_url", argumentsJson: #"{"url":"https://a.example"}"#)])
        XCTAssertEqual(turn.sources, ["https://a.example"])
        XCTAssertEqual(turn.containerId, "cont-9")
        // The stored turn is replayed as the assistant message, server blocks included.
        let replayed = provider.buildBody(ProviderRequest(
            system: "s", history: [.assistant(text: turn.text, toolCalls: turn.toolCalls, providerRaw: turn.providerRaw, paused: false)], tools: [], nativeWebSearch: false))
        XCTAssertEqual(replayed["messages"]?.array?.first?["role"], "assistant")
        XCTAssertEqual(replayed["messages"]?.array?.first?["content"]?.array?.count, 5)
        XCTAssertNil(replayed["tools"])
        XCTAssertNil(replayed["fallbacks"])
        XCTAssertEqual(provider.toTurn(["content": [], "stop_reason": "pause_turn"]).stop, .PAUSED)
        XCTAssertEqual(provider.toTurn(["content": [], "stop_reason": "refusal"]).stop, .REFUSAL)
    }

    func testAnthropicErrorsSayWhetherToRetry() async {
        for (status, retryable) in [(401, false), (403, false), (400, false), (429, true), (529, true), (500, true)] {
            let http = FakeHttp { _ in HttpResponse(status, #"{"error":{"message":"bad thing"}}"#) }
            let e = await providerError { try await AnthropicProvider(self.config(.ANTHROPIC), apiKey: { "k" }, http: http.send).send(self.request) }
            XCTAssertEqual(e?.retryable, retryable, "\(status)")
        }
        let bad = FakeHttp { _ in HttpResponse(400, #"{"error":{"message":"bad thing"}}"#) }
        let detail = await providerError { try await AnthropicProvider(self.config(.ANTHROPIC), apiKey: { "k" }, http: bad.send).send(self.request) }
        XCTAssertEqual(detail?.message, "Anthropic error 400: bad thing")
        let offline = FakeHttp { _ in throw NetworkError("offline") }
        let e = await providerError { try await AnthropicProvider(self.config(.ANTHROPIC), apiKey: { "k" }, http: offline.send).send(self.request) }
        XCTAssertEqual(e?.retryable, true)
    }

    // MARK: OpenAI

    func testOpenAiResponsesRoundTrip() async throws {
        let reply = #"""
        {"status":"completed","output":[
          {"type":"message","content":[{"type":"output_text","text":"Here","annotations":[{"url":"https://s.example"}]}]},
          {"type":"function_call","call_id":"c9","name":"fetch_url","arguments":"{\"url\":\"https://s.example\"}"}],
         "usage":{"input_tokens":5,"output_tokens":6}}
        """#
        let http = FakeHttp { _ in HttpResponse(200, reply) }
        let provider = OpenAiResponsesProvider(config(.OPENAI, baseUrl: "https://proxy.example/v1/"), apiKey: { "k" }, http: http.send)
        let turn = try await provider.send(request)
        XCTAssertEqual(http.requests.first?.url, "https://proxy.example/v1/responses")
        XCTAssertEqual(http.requests.first?.headers["Authorization"], "Bearer k")
        XCTAssertEqual(turn.stop, .TOOL_USE)
        XCTAssertEqual(turn.text, "Here")
        XCTAssertEqual(turn.sources, ["https://s.example"])
        XCTAssertEqual(turn.toolCalls.first?.argumentsJson, #"{"url":"https://s.example"}"#)
        XCTAssertEqual(turn.outputTokens, 6)
        let body = try XCTUnwrap(JSON.parse(http.requests.first?.body ?? ""))
        XCTAssertEqual(body["store"], false)
        XCTAssertEqual(body["input"]?.array?.last, ["type": "function_call_output", "call_id": "c1", "output": "ERROR: boom"])
        XCTAssertEqual(body["tools"]?.array?.last, ["type": "web_search"])
        // The output items of the turn go back as input on the next request.
        let next = provider.buildBody(ProviderRequest(
            system: "s", history: [.assistant(text: "", toolCalls: [], providerRaw: turn.providerRaw, paused: false)], tools: [], nativeWebSearch: false))
        XCTAssertEqual(next["input"]?.array?.count, 2)
        XCTAssertEqual(provider.parse(["output": [["type": "message", "content": [["type": "refusal", "refusal": "no"]]]]]).stop, .REFUSAL)
        XCTAssertEqual(provider.parse(["status": "incomplete", "incomplete_details": ["reason": "max_output_tokens"], "output": []]).stop, .MAX_TOKENS)
    }

    func testChatCompletionsRoundTripAndErrors() async throws {
        let reply = #"""
        {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
          "tool_calls":[{"id":"c1","type":"function","function":{"name":"web_search","arguments":"{\"query\":\"q\"}"}}]}}],
         "usage":{"prompt_tokens":7,"completion_tokens":8}}
        """#
        let http = FakeHttp { _ in HttpResponse(200, reply) }
        let provider = OpenAiCompatibleChatProvider(config(.XAI), apiKey: { "k" }, http: http.send)
        let turn = try await provider.send(request)
        XCTAssertEqual(http.requests.first?.url, "https://api.x.ai/v1/chat/completions")
        XCTAssertEqual(turn.stop, .TOOL_USE)
        XCTAssertEqual(turn.toolCalls, [ToolCall(id: "c1", name: "web_search", argumentsJson: #"{"query":"q"}"#)])
        XCTAssertEqual(turn.inputTokens, 7)
        let body = try XCTUnwrap(JSON.parse(http.requests.first?.body ?? ""))
        XCTAssertEqual(body["messages"]?.array?.first, ["role": "system", "content": "sys"])
        XCTAssertEqual(body["messages"]?.array?.last, ["role": "tool", "tool_call_id": "c1", "content": "ERROR: boom"])
        XCTAssertEqual(body["tools"]?.array?.first?["function"]?["name"], "fetch_url")
        XCTAssertThrowsError(try provider.parse(["choices": []]))

        for (status, retryable) in [(401, false), (403, false), (404, false), (429, true), (503, true)] {
            let failing = FakeHttp { _ in HttpResponse(status, "nope") }
            let e = await providerError { try await OpenAiCompatibleChatProvider(self.config(.XAI), apiKey: { "k" }, http: failing.send).send(self.request) }
            XCTAssertEqual(e?.retryable, retryable, "\(status)")
        }
    }
}
