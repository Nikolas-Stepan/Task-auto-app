package app.spillway.core.agent.providers

import app.spillway.core.agent.AssistantTurn
import app.spillway.core.agent.ChatItem
import app.spillway.core.agent.LlmProvider
import app.spillway.core.agent.ProviderConfig
import app.spillway.core.agent.ProviderException
import app.spillway.core.agent.ProviderRequest
import app.spillway.core.agent.StopKind
import app.spillway.core.agent.ToolCall
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.core.jsonMapper
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicRetryableException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.WebSearchTool20260318
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Claude via the official Anthropic Java SDK (Messages API, manual tool loop so every call passes the policy gate).
 * Assistant turns are persisted as the SDK's own MessageParam JSON and replayed unchanged, which keeps
 * server-tool blocks (web search) and thinking blocks valid across process restarts.
 */
class AnthropicProvider(
    override val config: ProviderConfig,
    private val apiKey: () -> String,
    /** Server-side refusal fallback (beta) – keeps the same provider and API key. */
    private val refusalFallback: Boolean = true,
    clientOverride: AnthropicClient? = null,
) : LlmProvider {
    private val client: AnthropicClient by lazy {
        clientOverride ?: AnthropicOkHttpClient.builder().apiKey(apiKey()).apply { config.baseUrl?.let { baseUrl(it) } }.build()
    }
    private val mapper = jsonMapper()

    fun buildParams(req: ProviderRequest): MessageCreateParams {
        val b = MessageCreateParams.builder()
            .model(config.model)
            .maxTokens(16000L)
            .system(req.system)
        for (item in req.history) when (item) {
            is ChatItem.User -> b.addUserMessage(item.text)
            is ChatItem.Assistant ->
                if (item.providerRaw != null) b.addMessage(mapper.readValue(item.providerRaw, MessageParam::class.java))
                else b.addAssistantMessage(item.text.ifBlank { "(no text)" })
            is ChatItem.ToolResults -> b.addUserMessageOfContentBlockParams(item.results.map { r ->
                ContentBlockParam.ofToolResult(
                    ToolResultBlockParam.builder().toolUseId(r.callId).content(r.content).isError(r.isError).build(),
                )
            })
        }
        for (spec in req.tools) {
            val props = Tool.InputSchema.Properties.builder()
            (spec.inputSchema["properties"] as? JsonObject)?.forEach { (k, v) -> props.putAdditionalProperty(k, JsonValue.from(v.toPlain())) }
            val required = (spec.inputSchema["required"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
            b.addTool(
                Tool.builder().name(spec.name).description(spec.description)
                    .inputSchema(Tool.InputSchema.builder().properties(props.build()).required(required).build())
                    .build(),
            )
        }
        if (req.nativeWebSearch) b.addTool(WebSearchTool20260318.builder().maxUses(5L).build())
        req.containerId?.let { b.container(it) }
        if (refusalFallback) {
            b.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            b.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }
        return b.build()
    }

    override suspend fun send(request: ProviderRequest): AssistantTurn = withContext(Dispatchers.IO) {
        val msg = try {
            client.messages().create(buildParams(request))
        } catch (e: UnauthorizedException) {
            throw ProviderException("Anthropic rejected the API key (401). Update it in Settings → AI providers.", retryable = false, e)
        } catch (e: PermissionDeniedException) {
            throw ProviderException("Anthropic denied access to model ${config.model}.", retryable = false, e)
        } catch (e: RateLimitException) {
            throw ProviderException("Anthropic rate limit – will retry later.", retryable = true, e)
        } catch (e: OverloadedException) {
            throw ProviderException("Anthropic is overloaded – will retry later.", retryable = true, e)
        } catch (e: InternalServerException) {
            throw ProviderException("Anthropic server error – will retry later.", retryable = true, e)
        } catch (e: AnthropicServiceException) {
            throw ProviderException("Anthropic error ${e.statusCode()}: ${e.message}", retryable = false, e)
        } catch (e: AnthropicIoException) {
            throw ProviderException("Network problem reaching Anthropic – will retry.", retryable = true, e)
        } catch (e: AnthropicRetryableException) {
            throw ProviderException("Temporary Anthropic error – will retry.", retryable = true, e)
        }
        toTurn(msg)
    }

    fun toTurn(msg: Message): AssistantTurn {
        val text = msg.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n").trim()
        val calls = msg.content().mapNotNull { b -> b.toolUse().orElse(null) }.map { t ->
            ToolCall(t.id(), t.name(), mapper.writeValueAsString(t._input()))
        }
        val sources = msg.content().mapNotNull { b -> b.webSearchToolResult().orElse(null) }
            .flatMap { r -> r.content().resultBlocks().orElse(emptyList()).map { it.url() } }
        val stop = when (msg.stopReason().orElse(null)) {
            StopReason.END_TURN, StopReason.STOP_SEQUENCE -> StopKind.END_TURN
            StopReason.TOOL_USE -> StopKind.TOOL_USE
            StopReason.PAUSE_TURN -> StopKind.PAUSED
            StopReason.MAX_TOKENS -> StopKind.MAX_TOKENS
            StopReason.REFUSAL -> StopKind.REFUSAL
            else -> StopKind.OTHER
        }
        return AssistantTurn(
            text = text, toolCalls = calls, stop = stop,
            providerRaw = mapper.writeValueAsString(msg.toParam()),
            sources = sources.distinct(),
            containerId = msg.container().map { it.id() }.orElse(null),
            inputTokens = msg.usage().inputTokens(), outputTokens = msg.usage().outputTokens(),
        )
    }
}
