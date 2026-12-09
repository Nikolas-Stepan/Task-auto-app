package app.spillway.core.inference

/**
 * The three local model roles have deliberately separate interfaces so a generative LLM can never be
 * presented as (or silently substituted for) the decision model.
 */

/** Role 1: on-device speech-to-text. */
interface SpeechToText {
    val info: EngineInfo
    /** [pcm16k] is mono float PCM at 16 kHz in [-1, 1]. */
    suspend fun transcribe(pcm16k: FloatArray, languageHint: String? = null): Transcription
}

data class Transcription(val text: String, val language: String?, val stats: InferenceStats)

/** Role 2: small generative LLM (task splitting, titles, extraction). */
interface GenerativeLlm {
    val info: EngineInfo
    suspend fun generate(prompt: String, params: GenerationParams): Generation
}

data class GenerationParams(
    val maxTokens: Int = 768,
    val temperature: Float = 0.1f,
    /** GBNF grammar constraining the output (llama.cpp). */
    val grammar: String? = null,
    val stop: List<String> = emptyList(),
    val seed: Int = 42,
)

data class Generation(val text: String, val stats: InferenceStats)

data class InferenceStats(
    val loadMs: Long = 0,
    val promptTokens: Int = 0,
    val generatedTokens: Int = 0,
    val promptMs: Long = 0,
    val generateMs: Long = 0,
    val peakRssBytes: Long = 0,
    /** Length of the transcribed audio (speech-to-text only). */
    val audioMs: Long = 0,
) {
    val tokensPerSecond: Double get() = if (generateMs > 0) generatedTokens * 1000.0 / generateMs else 0.0
}

/** What engine produced a result – shown in Settings → Models, not in everyday task flows. */
data class EngineInfo(val id: String, val displayName: String, val kind: EngineKind, val modelId: String?)

enum class EngineKind {
    WHISPER_CPP, ANDROID_ON_DEVICE_RECOGNIZER, LLAMA_CPP, DECISION_CLASSIFIER, RULES, REMOTE,
}

class ModelUnavailableException(val state: String, message: String) : Exception(message)
