package app.spillway.core.inference.jni

import app.spillway.core.inference.EngineInfo
import app.spillway.core.inference.EngineKind
import app.spillway.core.inference.Generation
import app.spillway.core.inference.GenerationParams
import app.spillway.core.inference.GenerativeLlm
import app.spillway.core.inference.InferenceStats
import app.spillway.core.inference.SpeechToText
import app.spillway.core.inference.Transcription
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Loads the JNI libraries. On Android they come from the APK (System.loadLibrary); on a desktop JVM
 * (tests) set -Dspillway.native.dir to the directory holding the host-built .so files.
 */
object NativeLibraries {
    private val loaded = mutableSetOf<String>()

    @Synchronized
    fun load(name: String) {
        if (name in loaded) return
        val dir = System.getProperty("spillway.native.dir")
        try {
            if (dir != null) System.load(File(dir, System.mapLibraryName(name)).absolutePath) else System.loadLibrary(name)
        } catch (e: UnsatisfiedLinkError) {
            throw UnsupportedOperationException("Native library $name is not available on this device (${e.message})", e)
        }
        loaded += name
    }
}

object LlamaNative {
    @JvmStatic external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long
    @JvmStatic external fun nativeDescribe(handle: Long): String
    @JvmStatic external fun nativeGenerate(
        handle: Long, prompt: String, maxTokens: Int, temperature: Float, grammar: String?, seed: Int,
        stops: Array<String>?, statsOut: LongArray,
    ): ByteArray
    @JvmStatic external fun nativeCancel(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
}

object WhisperNative {
    @JvmStatic external fun nativeLoad(path: String): Long
    @JvmStatic external fun nativeTranscribe(handle: Long, pcm: FloatArray, language: String?, nThreads: Int, prompt: String?, statsOut: LongArray): ByteArray
    @JvmStatic external fun nativeLastLanguage(handle: Long): String
    @JvmStatic external fun nativeCancel(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
}

/** Big cores only: on a 10-core Exynos 2400e, 4 threads beat 8+ because little cores stall the matmuls. */
fun defaultThreads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

/** Runs a blocking native call; coroutine cancellation asks the native side to stop at the next token. */
private suspend fun <T> cancellableNative(cancel: () -> Unit, block: () -> T): T = withContext(Dispatchers.Default) {
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        try {
            cont.resume(block())
        } catch (e: java.util.concurrent.CancellationException) {
            cont.cancel(e)
        } catch (e: Throwable) {
            cont.resumeWithException(e)
        }
    }
}

/** llama.cpp model held in memory until [close]. Not thread-safe across concurrent generations (serialised natively). */
class LlamaCppLlm private constructor(private var handle: Long, override val info: EngineInfo, val description: String, private val loadMs: Long) :
    GenerativeLlm, AutoCloseable {

    companion object {
        /** @throws IOException if the file can't be loaded, UnsupportedOperationException if the native library is missing. */
        fun load(model: File, modelId: String, displayName: String, contextTokens: Int = 4096, threads: Int = defaultThreads()): LlamaCppLlm {
            NativeLibraries.load("spillway_llama")
            if (!model.isFile) throw IOException("Model file missing: ${model.name}")
            val t0 = System.nanoTime()
            val h = LlamaNative.nativeLoad(model.absolutePath, contextTokens, threads)
            val ms = (System.nanoTime() - t0) / 1_000_000
            return LlamaCppLlm(h, EngineInfo("llama.cpp:$modelId", displayName, EngineKind.LLAMA_CPP, modelId), LlamaNative.nativeDescribe(h), ms)
        }
    }

    override suspend fun generate(prompt: String, params: GenerationParams): Generation {
        val h = handle.takeIf { it != 0L } ?: throw IllegalStateException("Model was unloaded")
        val stats = LongArray(5)
        val bytes = cancellableNative({ LlamaNative.nativeCancel(h) }) {
            LlamaNative.nativeGenerate(h, prompt, params.maxTokens, params.temperature, params.grammar, params.seed,
                params.stop.toTypedArray().takeIf { it.isNotEmpty() }, stats)
        }
        return Generation(
            bytes.toString(Charsets.UTF_8),
            InferenceStats(loadMs = loadMs, promptTokens = stats[0].toInt(), generatedTokens = stats[1].toInt(), promptMs = stats[2], generateMs = stats[3]),
        )
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) { LlamaNative.nativeFree(handle); handle = 0 }
    }
}

class WhisperCppStt private constructor(private var handle: Long, override val info: EngineInfo, private val loadMs: Long) : SpeechToText, AutoCloseable {
    companion object {
        fun load(model: File, modelId: String, displayName: String): WhisperCppStt {
            NativeLibraries.load("spillway_whisper")
            if (!model.isFile) throw IOException("Model file missing: ${model.name}")
            val t0 = System.nanoTime()
            val h = WhisperNative.nativeLoad(model.absolutePath)
            return WhisperCppStt(h, EngineInfo("whisper.cpp:$modelId", displayName, EngineKind.WHISPER_CPP, modelId), (System.nanoTime() - t0) / 1_000_000)
        }
    }

    /** Optional vocabulary hint (names of people/places the user uses often) – improves spelling, never adds text. */
    var vocabularyHint: String? = null

    override suspend fun transcribe(pcm16k: FloatArray, languageHint: String?): Transcription {
        val h = handle.takeIf { it != 0L } ?: throw IllegalStateException("Model was unloaded")
        val stats = LongArray(4)
        val bytes = cancellableNative({ WhisperNative.nativeCancel(h) }) {
            WhisperNative.nativeTranscribe(h, pcm16k, languageHint, defaultThreads(), vocabularyHint, stats)
        }
        return Transcription(
            bytes.toString(Charsets.UTF_8).trim(), WhisperNative.nativeLastLanguage(h).ifBlank { null },
            InferenceStats(loadMs = loadMs, promptMs = 0, generateMs = stats[1], audioMs = stats[0]),
        )
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) { WhisperNative.nativeFree(handle); handle = 0 }
    }
}
