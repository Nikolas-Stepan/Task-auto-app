package app.spillway.core.agent.providers

import app.spillway.core.agent.AssistantTurn
import app.spillway.core.agent.ChatItem
import app.spillway.core.agent.LlmProvider
import app.spillway.core.agent.ProviderConfig
import app.spillway.core.agent.ProviderException
import app.spillway.core.agent.ProviderRequest
import app.spillway.core.agent.StopKind
import app.spillway.core.agent.ToolCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

private val JSON = "application/json".toMediaType()
private val json = Json { ignoreUnknownKeys = true }

private fun OkHttpClient.postJson(url: String, key: String, body: JsonObject, vendor: String): JsonObject {
    val req = Request.Builder().url(url).header("Authorization", "Bearer $key").post(body.toString().toRequestBody(JSON)).build()
    try {
        newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            when {
                r.code == 401 -> throw ProviderException("$vendor rejected the API key (401). Update it in Settings → AI providers.", retryable = false)
                r.code == 403 -> throw ProviderException("$vendor denied access (403).", retryable = false)
                r.code == 429 || r.code >= 500 -> throw ProviderException("$vendor temporarily unavailable (${r.code}) – will retry.", retryable = true)
                !r.isSuccessful -> throw ProviderException("$vendor error ${r.code}: ${text.take(300)}", retryable = false)
            }
            return json.parseToJsonElement(text).jsonObject
        }
    } catch (e: IOException) {
        throw ProviderException("Network problem reaching $vendor – will retry.", retryable = true, e)
    }
}

/**
 * OpenAI Responses API (function tools + built-in web_search). Runs statelessly (`store: false`): the
 * output items of each turn are persisted and sent back as input, so no server-side state is required.
 */
class OpenAiResponsesProvider(
    override val config: ProviderConfig,
    private val apiKey: () -> String,
    private val http: OkHttpClient = OkHttpClient(),
) : LlmProvider {
    private val base = (config.baseUrl ?: "https://api.openai.com/v1").trimEnd('/')

    fun buildBody(req: ProviderRequest): JsonObject = buildJsonObject {
        put("model", config.model)
        put("instructions", req.system)
        put("store", false)
        putJsonArray("input") {
            for (item in req.history) when (item) {
                is ChatItem.User -> addJsonObject { put("role", "user"); put("content", item.text) }
                is ChatItem.Assistant -> {
                    val raw = item.providerRaw?.let { json.parseToJsonElement(it).jsonArray }
                    if (raw != null) raw.forEach { add(it) } else addJsonObject { put("role", "assistant"); put("content", item.text) }
                }
                is ChatItem.ToolResults -> item.results.forEach { r ->
                    addJsonObject { put("type", "function_call_output"); put("call_id", r.callId); put("output", if (r.isError) "ERROR: ${r.content}" else r.content) }
                }
            }
        }
        putJsonArray("tools") {
            for (t in req.tools) addJsonObject {
                put("type", "function"); put("name", t.name); put("description", t.description); put("parameters", t.inputSchema)
            }
            if (req.nativeWebSearch) addJsonObject { put("type", "web_search") }
        }
    }

    override suspend fun send(request: ProviderRequest): AssistantTurn = withContext(Dispatchers.IO) {
        parse(http.postJson("$base/responses", apiKey(), buildBody(request), "OpenAI"))
    }

    fun parse(root: JsonObject): AssistantTurn {
        val output = root["output"]?.jsonArray ?: JsonArray(emptyList())
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        val sources = mutableListOf<String>()
        for (o in output.map { it.jsonObject }) when (o["type"]?.jsonPrimitive?.contentOrNull) {
            "message" -> o["content"]?.jsonArray?.forEach { c ->
                val co = c.jsonObject
                co["text"]?.jsonPrimitive?.contentOrNull?.let { text.appendLine(it) }
                co["annotations"]?.jsonArray?.forEach { a -> a.jsonObject["url"]?.jsonPrimitive?.contentOrNull?.let(sources::add) }
            }
            "function_call" -> calls += ToolCall(o.s("call_id")!!, o.s("name")!!, o.s("arguments") ?: "{}")
        }
        val status = root["status"]?.jsonPrimitive?.contentOrNull
        val incomplete = root["incomplete_details"]?.let { (it as? JsonObject)?.get("reason")?.jsonPrimitive?.contentOrNull }
        val refused = output.any { it.jsonObject["content"]?.jsonArray?.any { c -> c.jsonObject.s("type") == "refusal" } == true }
        val stop = when {
            refused -> StopKind.REFUSAL
            calls.isNotEmpty() -> StopKind.TOOL_USE
            status == "incomplete" && incomplete == "max_output_tokens" -> StopKind.MAX_TOKENS
            else -> StopKind.END_TURN
        }
        val usage = root["usage"] as? JsonObject
        return AssistantTurn(
            text.toString().trim(), calls, stop, providerRaw = output.toString(), sources = sources.distinct(),
            inputTokens = usage?.get("input_tokens")?.jsonPrimitive?.longOrNull ?: 0,
            outputTokens = usage?.get("output_tokens")?.jsonPrimitive?.longOrNull ?: 0,
        )
    }
}

/**
 * Chat Completions-compatible endpoints: xAI (https://api.x.ai/v1) and other compatible APIs.
 * No provider-native search here – research uses the app's own search/fetch tools.
 */
class OpenAiCompatibleChatProvider(
    override val config: ProviderConfig,
    private val apiKey: () -> String,
    private val http: OkHttpClient = OkHttpClient(),
) : LlmProvider {
    private val base = (config.baseUrl ?: "https://api.x.ai/v1").trimEnd('/')

    fun buildBody(req: ProviderRequest): JsonObject = buildJsonObject {
        put("model", config.model)
        putJsonArray("messages") {
            addJsonObject { put("role", "system"); put("content", req.system) }
            for (item in req.history) when (item) {
                is ChatItem.User -> addJsonObject { put("role", "user"); put("content", item.text) }
                is ChatItem.Assistant -> add(item.providerRaw?.let { json.parseToJsonElement(it) } ?: buildJsonObject {
                    put("role", "assistant"); put("content", item.text)
                })
                is ChatItem.ToolResults -> item.results.forEach { r ->
                    addJsonObject { put("role", "tool"); put("tool_call_id", r.callId); put("content", if (r.isError) "ERROR: ${r.content}" else r.content) }
                }
            }
        }
        if (req.tools.isNotEmpty()) putJsonArray("tools") {
            for (t in req.tools) addJsonObject {
                put("type", "function")
                putJsonObject("function") { put("name", t.name); put("description", t.description); put("parameters", t.inputSchema) }
            }
        }
    }

    override suspend fun send(request: ProviderRequest): AssistantTurn = withContext(Dispatchers.IO) {
        parse(http.postJson("$base/chat/completions", apiKey(), buildBody(request), config.vendor()))
    }

    fun parse(root: JsonObject): AssistantTurn {
        val choice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject ?: throw ProviderException("Empty response", retryable = true)
        val message = choice["message"]!!.jsonObject
        val calls = message["tool_calls"]?.let { it as? JsonArray }.orEmpty().map { c ->
            val o = c.jsonObject
            val f = o["function"]!!.jsonObject
            ToolCall(o.s("id")!!, f.s("name")!!, f.s("arguments") ?: "{}")
        }
        val stop = when (choice.s("finish_reason")) {
            "tool_calls" -> StopKind.TOOL_USE
            "length" -> StopKind.MAX_TOKENS
            "content_filter" -> StopKind.REFUSAL
            else -> if (calls.isNotEmpty()) StopKind.TOOL_USE else StopKind.END_TURN
        }
        val usage = root["usage"] as? JsonObject
        return AssistantTurn(
            message.s("content").orEmpty().trim(), calls, stop, providerRaw = message.toString(),
            inputTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.longOrNull ?: 0,
            outputTokens = usage?.get("completion_tokens")?.jsonPrimitive?.longOrNull ?: 0,
        )
    }
}

private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
