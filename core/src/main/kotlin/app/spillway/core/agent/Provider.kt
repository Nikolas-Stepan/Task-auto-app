package app.spillway.core.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Provider-neutral conversation, persisted with the job so work survives process death. */
@Serializable
sealed interface ChatItem {
    @Serializable @SerialName("user")
    data class User(val text: String) : ChatItem

    /** [providerRaw] is the provider's own JSON for this turn, replayed verbatim (server-tool blocks, reasoning items). */
    @Serializable @SerialName("assistant")
    data class Assistant(val text: String, val toolCalls: List<ToolCall>, val providerRaw: String? = null, val paused: Boolean = false) : ChatItem

    @Serializable @SerialName("tool_results")
    data class ToolResults(val results: List<ToolResult>) : ChatItem
}

@Serializable
data class ToolCall(val id: String, val name: String, val argumentsJson: String)

@Serializable
data class ToolResult(val callId: String, val content: String, val isError: Boolean = false)

@Serializable
data class ToolSpec(val name: String, val description: String, val inputSchema: JsonObject)

enum class StopKind { END_TURN, TOOL_USE, PAUSED, MAX_TOKENS, REFUSAL, OTHER }

data class AssistantTurn(
    val text: String,
    val toolCalls: List<ToolCall>,
    val stop: StopKind,
    val providerRaw: String?,
    val sources: List<String> = emptyList(),
    val containerId: String? = null,
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
)

data class ProviderRequest(
    val system: String,
    val history: List<ChatItem>,
    val tools: List<ToolSpec>,
    /** Provider-native web search (Anthropic server tool / OpenAI web_search) when research is allowed. */
    val nativeWebSearch: Boolean,
    val containerId: String? = null,
)

@Serializable
enum class ProviderKind { ANTHROPIC, OPENAI, XAI, OPENAI_COMPATIBLE }

/** How usage is paid for. Shown on every delegation screen; never switched silently. */
@Serializable
enum class BillingSource { API_KEY_PAY_AS_YOU_GO, SUBSCRIPTION }

@Serializable
data class ProviderConfig(
    val id: String,
    val kind: ProviderKind,
    val displayName: String,
    val model: String,
    val baseUrl: String? = null,
    /** Reference into secure storage – the key itself is never stored in config or logs. */
    val credentialRef: String,
    val billing: BillingSource = BillingSource.API_KEY_PAY_AS_YOU_GO,
    val supportsNativeWebSearch: Boolean = kind == ProviderKind.ANTHROPIC || kind == ProviderKind.OPENAI,
) {
    val billingLabel: String get() = when (billing) {
        BillingSource.API_KEY_PAY_AS_YOU_GO -> "API key – billed per use by ${vendor()}"
        BillingSource.SUBSCRIPTION -> "Subscription via ${vendor()}"
    }
    fun vendor() = when (kind) {
        ProviderKind.ANTHROPIC -> "Anthropic"
        ProviderKind.OPENAI -> "OpenAI"
        ProviderKind.XAI -> "xAI"
        ProviderKind.OPENAI_COMPATIBLE -> baseUrl?.substringAfter("://")?.substringBefore('/') ?: "custom endpoint"
    }
}

interface LlmProvider {
    val config: ProviderConfig
    suspend fun send(request: ProviderRequest): AssistantTurn
}

class ProviderException(message: String, val retryable: Boolean, cause: Throwable? = null) : Exception(message, cause)
