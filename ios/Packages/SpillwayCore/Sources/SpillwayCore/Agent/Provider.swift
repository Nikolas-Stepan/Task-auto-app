// Port of core/agent/Provider.kt.

/// Provider-neutral conversation, persisted with the job so work survives the app being killed.
public enum ChatItem: Codable, Hashable, Sendable {
    case user(String)
    /// `providerRaw` is the provider's own JSON for this turn, replayed verbatim (server-tool blocks, reasoning items).
    case assistant(text: String, toolCalls: [ToolCall], providerRaw: String?, paused: Bool)
    case toolResults([ToolResult])
}

public struct ToolCall: Codable, Hashable, Sendable {
    public let id: String, name: String, argumentsJson: String
    public init(id: String, name: String, argumentsJson: String) { self.id = id; self.name = name; self.argumentsJson = argumentsJson }
}

public struct ToolResult: Codable, Hashable, Sendable {
    public let callId: String, content: String, isError: Bool
    public init(_ callId: String, _ content: String, isError: Bool = false) { self.callId = callId; self.content = content; self.isError = isError }
}

public struct ToolSpec: Codable, Hashable, Sendable {
    public let name: String, description: String, inputSchema: JSON
    public init(_ name: String, _ description: String, _ inputSchema: JSON) { self.name = name; self.description = description; self.inputSchema = inputSchema }
}

public enum StopKind: Sendable { case END_TURN, TOOL_USE, PAUSED, MAX_TOKENS, REFUSAL, OTHER }

public struct AssistantTurn: Sendable {
    public let text: String, toolCalls: [ToolCall], stop: StopKind, providerRaw: String?
    public let sources: [String], containerId: String?, inputTokens: Int64, outputTokens: Int64
    public init(text: String, toolCalls: [ToolCall], stop: StopKind, providerRaw: String?, sources: [String] = [], containerId: String? = nil,
                inputTokens: Int64 = 0, outputTokens: Int64 = 0) {
        self.text = text; self.toolCalls = toolCalls; self.stop = stop; self.providerRaw = providerRaw
        self.sources = sources; self.containerId = containerId; self.inputTokens = inputTokens; self.outputTokens = outputTokens
    }
}

public struct ProviderRequest: Sendable {
    public let system: String, history: [ChatItem], tools: [ToolSpec]
    /// Provider-native web search (Anthropic server tool / OpenAI web_search) when research is allowed.
    public let nativeWebSearch: Bool
    public let containerId: String?
    public init(system: String, history: [ChatItem], tools: [ToolSpec], nativeWebSearch: Bool, containerId: String? = nil) {
        self.system = system; self.history = history; self.tools = tools; self.nativeWebSearch = nativeWebSearch; self.containerId = containerId
    }
}

public enum ProviderKind: String, Codable, CaseIterable, Sendable { case ANTHROPIC, OPENAI, XAI, OPENAI_COMPATIBLE }

/// How usage is paid for. Shown on every delegation screen; never switched silently.
public enum BillingSource: String, Codable, Sendable { case API_KEY_PAY_AS_YOU_GO, SUBSCRIPTION }

public struct ProviderConfig: Codable, Hashable, With, Identifiable, Sendable {
    public var id: String
    public var kind: ProviderKind
    public var displayName: String
    public var model: String
    public var baseUrl: String?
    /// Reference into the Keychain – the key itself is never stored in config or logs.
    public var credentialRef: String
    public var billing: BillingSource
    public var supportsNativeWebSearch: Bool

    public init(id: String, kind: ProviderKind, displayName: String, model: String, baseUrl: String? = nil, credentialRef: String,
                billing: BillingSource = .API_KEY_PAY_AS_YOU_GO, supportsNativeWebSearch: Bool? = nil) {
        self.id = id; self.kind = kind; self.displayName = displayName; self.model = model; self.baseUrl = baseUrl
        self.credentialRef = credentialRef; self.billing = billing
        self.supportsNativeWebSearch = supportsNativeWebSearch ?? (kind == .ANTHROPIC || kind == .OPENAI)
    }

    public var billingLabel: String {
        billing == .API_KEY_PAY_AS_YOU_GO ? "API key – billed per use by \(vendor)" : "Subscription via \(vendor)"
    }

    public var vendor: String {
        switch kind {
        case .ANTHROPIC: return "Anthropic"
        case .OPENAI: return "OpenAI"
        case .XAI: return "xAI"
        case .OPENAI_COMPATIBLE:
            guard let baseUrl else { return "custom endpoint" }
            let afterScheme = baseUrl.range(of: "://").map { String(baseUrl[$0.upperBound...]) } ?? baseUrl
            return afterScheme.split(separator: "/", omittingEmptySubsequences: false).first.map(String.init) ?? afterScheme
        }
    }
}

public protocol LlmProvider {
    var config: ProviderConfig { get }
    func send(_ request: ProviderRequest) async throws -> AssistantTurn
}

public struct ProviderError: Error, CustomStringConvertible, Sendable {
    public let message: String, retryable: Bool
    public init(_ message: String, retryable: Bool) { self.message = message; self.retryable = retryable }
    public var description: String { message }
}

/// A connection problem (no network, timeout, dropped link). Thrown by transports and by tools whose call may
/// or may not have gone through; anything else a tool throws is a bug and is not swallowed.
public struct NetworkError: Error, CustomStringConvertible, Sendable {
    public let message: String
    public init(_ message: String) { self.message = message }
    public var description: String { message }
}
