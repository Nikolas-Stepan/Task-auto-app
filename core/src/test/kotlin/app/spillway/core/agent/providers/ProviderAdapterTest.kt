package app.spillway.core.agent.providers

import app.spillway.core.agent.ChatItem
import app.spillway.core.agent.ProviderConfig
import app.spillway.core.agent.ProviderException
import app.spillway.core.agent.ProviderKind
import app.spillway.core.agent.ProviderRequest
import app.spillway.core.agent.StopKind
import app.spillway.core.agent.ToolResult
import app.spillway.core.agent.ToolSpec
import app.spillway.core.agent.tools.prop
import app.spillway.core.agent.tools.schema
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderAdapterTest {
    private val server = MockWebServer().apply { start() }
    @AfterTest fun stop() = server.shutdown()

    private val fetchSpec = ToolSpec("fetch_url", "Fetch a page", schema(listOf("url")) { prop("url", "string", "https URL") })
    private fun req(history: List<ChatItem>, search: Boolean = true) = ProviderRequest("SYSTEM", history, listOf(fetchSpec), nativeWebSearch = search)
    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `anthropic - tool use round trip, search sources, replay of raw assistant turn`() = runTest {
        val cfg = ProviderConfig("a", ProviderKind.ANTHROPIC, "Claude", "claude-opus-5-5", baseUrl = server.url("/").toString().trimEnd('/'), credentialRef = "k")
        val client = AnthropicOkHttpClient.builder().apiKey("test-key").baseUrl(cfg.baseUrl!!).maxRetries(0).build()
        val p = AnthropicProvider(cfg, { "test-key" }, refusalFallback = true, clientOverride = client)
        server.enqueue(json("""
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-opus-5-5","stop_reason":"tool_use","stop_sequence":null,
             "usage":{"input_tokens":12,"output_tokens":7},
             "content":[
               {"type":"text","text":"Let me check."},
               {"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{"query":"Budapest baths"}},
               {"type":"web_search_tool_result","tool_use_id":"srvtoolu_1","content":[{"type":"web_search_result","url":"https://example.org/baths","title":"Baths","encrypted_content":"abc","page_age":null}]},
               {"type":"tool_use","id":"toolu_1","name":"fetch_url","input":{"url":"https://example.org/baths"}}
             ]}
        """.trimIndent()))
        val turn = p.send(req(listOf(ChatItem.User("Plan a date"))))
        assertEquals(StopKind.TOOL_USE, turn.stop)
        assertEquals("Let me check.", turn.text)
        assertEquals("fetch_url", turn.toolCalls.single().name)
        assertEquals("https://example.org/baths", Json.parseToJsonElement(turn.toolCalls.single().argumentsJson).jsonObject["url"]!!.jsonPrimitive.content)
        assertEquals(listOf("https://example.org/baths"), turn.sources)
        assertEquals(12, turn.inputTokens)

        val first = server.takeRequest()
        assertEquals("/v1/messages", first.path)
        // The key travels only as an auth header (the SDK picks x-api-key or Authorization), never in the body.
        assertTrue(first.getHeader("x-api-key") == "test-key" || first.getHeader("Authorization") == "Bearer test-key")
        assertTrue(first.getHeader("anthropic-beta")!!.contains("server-side-fallback-2026-07-01"))
        val raw1 = first.body.readUtf8()
        assertFalse("test-key" in raw1)
        val body1 = Json.parseToJsonElement(raw1).jsonObject
        assertEquals("claude-opus-5-5", body1["model"]!!.jsonPrimitive.content)
        assertEquals("default", body1["fallbacks"]!!.jsonPrimitive.content)
        val toolTypes = body1["tools"]!!.jsonArray.map { it.jsonObject["type"]?.jsonPrimitive?.content ?: "custom" }
        assertTrue("web_search_20260318" in toolTypes)

        // Second turn: raw assistant content must be replayed verbatim, then our tool result.
        server.enqueue(json("""{"id":"msg_2","type":"message","role":"assistant","model":"claude-opus-5-5","stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1},"content":[{"type":"text","text":"Done"}]}"""))
        val history = listOf(
            ChatItem.User("Plan a date"),
            ChatItem.Assistant(turn.text, turn.toolCalls, turn.providerRaw),
            ChatItem.ToolResults(listOf(ToolResult("toolu_1", "Page text"))),
        )
        assertEquals(StopKind.END_TURN, p.send(req(history)).stop)
        val msgs = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["messages"]!!.jsonArray
        val assistantBlocks = msgs[1].jsonObject["content"]!!.jsonArray.map { it.jsonObject["type"]!!.jsonPrimitive.content }
        assertEquals(listOf("text", "server_tool_use", "web_search_tool_result", "tool_use"), assistantBlocks)
        val result = msgs[2].jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("tool_result", result["type"]!!.jsonPrimitive.content)
        assertEquals("toolu_1", result["tool_use_id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `anthropic - errors map to retryable or not`() = runTest {
        val cfg = ProviderConfig("a", ProviderKind.ANTHROPIC, "Claude", "claude-opus-5-5", credentialRef = "k")
        val client = AnthropicOkHttpClient.builder().apiKey("bad").baseUrl(server.url("/").toString().trimEnd('/')).maxRetries(0).build()
        val p = AnthropicProvider(cfg, { "bad" }, refusalFallback = false, clientOverride = client)
        server.enqueue(json("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""").setResponseCode(401))
        val e1 = assertFailsWith<ProviderException> { p.send(req(listOf(ChatItem.User("x")))) }
        assertFalse(e1.retryable)
        assertTrue(server.takeRequest().getHeader("anthropic-beta").isNullOrEmpty(), "fallback header only when enabled")
        server.enqueue(json("""{"type":"error","error":{"type":"overloaded_error","message":"busy"}}""").setResponseCode(529))
        assertTrue(assertFailsWith<ProviderException> { p.send(req(listOf(ChatItem.User("x")))) }.retryable)
    }

    @Test
    fun `openai responses - function calls, web search tool, stateless replay`() = runTest {
        val cfg = ProviderConfig("o", ProviderKind.OPENAI, "OpenAI", "gpt-test", baseUrl = server.url("/v1").toString(), credentialRef = "k")
        val p = OpenAiResponsesProvider(cfg, { "sk-test" })
        server.enqueue(json("""
            {"id":"resp_1","status":"completed","usage":{"input_tokens":20,"output_tokens":4},
             "output":[
              {"type":"web_search_call","id":"ws_1","status":"completed"},
              {"type":"message","id":"m1","role":"assistant","content":[{"type":"output_text","text":"Found it","annotations":[{"type":"url_citation","url":"https://example.org/a"}]}]},
              {"type":"function_call","id":"fc_1","call_id":"call_9","name":"fetch_url","arguments":"{\"url\":\"https://example.org/a\"}"}
             ]}
        """.trimIndent()))
        val t = p.send(req(listOf(ChatItem.User("hi"))))
        assertEquals(StopKind.TOOL_USE, t.stop)
        assertEquals("call_9", t.toolCalls.single().id)
        assertEquals(listOf("https://example.org/a"), t.sources)
        val r1 = server.takeRequest()
        assertEquals("/v1/responses", r1.path)
        assertEquals("Bearer sk-test", r1.getHeader("Authorization"))
        val b1 = Json.parseToJsonElement(r1.body.readUtf8()).jsonObject
        assertEquals(false, b1["store"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(b1["tools"]!!.jsonArray.any { it.jsonObject["type"]!!.jsonPrimitive.content == "web_search" })

        server.enqueue(json("""{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"ok"}]}]}"""))
        p.send(req(listOf(ChatItem.User("hi"), ChatItem.Assistant(t.text, t.toolCalls, t.providerRaw), ChatItem.ToolResults(listOf(ToolResult("call_9", "page"))))))
        val input = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject["input"]!!.jsonArray
        assertEquals(listOf("message", "web_search_call", "message", "function_call", "function_call_output"),
            input.map { it.jsonObject["type"]?.jsonPrimitive?.content ?: "message" })
    }

    @Test
    fun `xai chat completions - tool calls and no native search`() = runTest {
        val cfg = ProviderConfig("x", ProviderKind.XAI, "Grok", "grok-test", baseUrl = server.url("/v1").toString(), credentialRef = "k")
        val p = OpenAiCompatibleChatProvider(cfg, { "xai-test" })
        server.enqueue(json("""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"c1","type":"function","function":{"name":"fetch_url","arguments":"{\"url\":\"https://e.org\"}"}}]}}],"usage":{"prompt_tokens":3,"completion_tokens":2}}"""))
        val t = p.send(req(listOf(ChatItem.User("hi")), search = false))
        assertEquals(StopKind.TOOL_USE, t.stop)
        assertEquals("c1", t.toolCalls.single().id)
        val r = server.takeRequest()
        assertEquals("/v1/chat/completions", r.path)
        val b = Json.parseToJsonElement(r.body.readUtf8()).jsonObject
        assertEquals("system", b["messages"]!!.jsonArray[0].jsonObject["role"]!!.jsonPrimitive.content)
        server.enqueue(MockResponse().setResponseCode(429))
        assertTrue(assertFailsWith<ProviderException> { p.send(req(listOf(ChatItem.User("hi")), search = false)) }.retryable)
    }
}
