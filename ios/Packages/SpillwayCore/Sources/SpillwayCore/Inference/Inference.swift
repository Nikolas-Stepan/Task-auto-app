// Port of core/inference/*.kt.
// The three local model roles have deliberately separate interfaces so a generative LLM can never be
// presented as (or silently substituted for) the decision model.

/// Role 1: on-device speech-to-text.
public protocol SpeechToText: Sendable {
    var info: EngineInfo { get }
    /// `pcm16k` is mono float PCM at 16 kHz in [-1, 1].
    func transcribe(_ pcm16k: [Float], languageHint: String?) async throws -> Transcription
}

public struct Transcription: Hashable, Sendable {
    public let text: String, language: String?, stats: InferenceStats
    public init(text: String, language: String?, stats: InferenceStats = InferenceStats()) { self.text = text; self.language = language; self.stats = stats }
}

/// Role 2: small generative LLM (task splitting, titles, extraction).
public protocol GenerativeLlm: Sendable {
    var info: EngineInfo { get }
    func generate(_ prompt: String, _ params: GenerationParams) async throws -> Generation
}

public struct GenerationParams: Hashable, Sendable {
    public var maxTokens: Int
    public var temperature: Float
    /// GBNF grammar constraining the output (llama.cpp).
    public var grammar: String?
    public var stop: [String]
    public var seed: Int
    public init(maxTokens: Int = 768, temperature: Float = 0.1, grammar: String? = nil, stop: [String] = [], seed: Int = 42) {
        self.maxTokens = maxTokens; self.temperature = temperature; self.grammar = grammar; self.stop = stop; self.seed = seed
    }
}

public struct Generation: Hashable, Sendable {
    public let text: String, stats: InferenceStats
    public init(_ text: String, _ stats: InferenceStats = InferenceStats()) { self.text = text; self.stats = stats }
}

public struct InferenceStats: Hashable, Sendable {
    public var loadMs: Int64 = 0
    public var promptTokens = 0
    public var generatedTokens = 0
    public var promptMs: Int64 = 0
    public var generateMs: Int64 = 0
    public var peakRssBytes: Int64 = 0
    /// Length of the transcribed audio (speech-to-text only).
    public var audioMs: Int64 = 0
    public init() {}
    public var tokensPerSecond: Double { generateMs > 0 ? Double(generatedTokens) * 1000 / Double(generateMs) : 0 }
}

/// What engine produced a result – shown in Settings → Models, not in everyday task flows.
public struct EngineInfo: Hashable, Sendable {
    public let id: String, displayName: String, kind: EngineKind, modelId: String?
    public init(_ id: String, _ displayName: String, _ kind: EngineKind, _ modelId: String?) { self.id = id; self.displayName = displayName; self.kind = kind; self.modelId = modelId }
}

public enum EngineKind: String, Codable, Sendable {
    case WHISPER_CPP, ANDROID_ON_DEVICE_RECOGNIZER, APPLE_ON_DEVICE_RECOGNIZER, LLAMA_CPP, DECISION_CLASSIFIER, RULES, REMOTE
}

public struct ModelUnavailableError: Error, CustomStringConvertible {
    public let state: String, description: String
    public init(state: String, _ message: String) { self.state = state; description = message }
}
