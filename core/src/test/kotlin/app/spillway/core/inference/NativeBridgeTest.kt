package app.spillway.core.inference

import app.spillway.core.extract.ExtractionContext
import app.spillway.core.extract.ExtractionValidator
import app.spillway.core.extract.LlmExtractionPrompt
import app.spillway.core.extract.LlmExtractor
import app.spillway.core.inference.jni.LlamaCppLlm
import app.spillway.core.inference.jni.WhisperCppStt
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.ZoneId
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Exercises the real JNI libraries built for the host. Skipped unless the build passes
 * -Pspillway.nativeDir, -Pspillway.testGguf, -Pspillway.testWhisper and -Pspillway.testWav (see docs/STATUS.md).
 * The models have random weights: these tests check plumbing, grammar enforcement, cancellation and
 * error handling – not transcription or extraction quality.
 */
class NativeBridgeTest {
    private val gguf = System.getProperty("spillway.test.gguf")?.let(::File)
    private val whisperModel = System.getProperty("spillway.test.whisper")?.let(::File)
    private val wav = System.getProperty("spillway.test.wav")?.let(::File)
    private var llm: LlamaCppLlm? = null
    @AfterTest fun free() { llm?.close() }

    private fun llm(): LlamaCppLlm {
        assumeTrue(gguf?.isFile == true && System.getProperty("spillway.native.dir") != null, "native test inputs not configured")
        return LlamaCppLlm.load(gguf!!, "tiny", "Tiny test model", contextTokens = 2048, threads = 2).also { llm = it }
    }

    @Test fun `grammar forces the output even from a random model`() = runBlocking {
        val m = llm()
        println("model: " + m.description)
        repeat(3) { seed ->
            val g = m.generate("<|im_start|>user\nyes or no?<|im_end|>\n<|im_start|>assistant\n",
                GenerationParams(maxTokens = 8, temperature = 1.0f, grammar = "root ::= \"yes\" | \"no\"", seed = seed))
            assertTrue(g.text == "yes" || g.text == "no", "got '${g.text}'")
            assertTrue(g.stats.promptTokens > 5)
        }
    }

    @Test fun `extraction grammar output is either grounded or rejected - never invented`() = runBlocking {
        val m = llm()
        val transcript = "Order coffee, call Mum today."
        val zone = ZoneId.of("Europe/Bratislava")
        val ctx = ExtractionContext(Instant.parse("2025-12-10T08:30:00Z"), zone)
        val raw = m.generate(LlmExtractionPrompt.prompt(transcript, ctx.now, ctx.zone), GenerationParams(maxTokens = 200, temperature = 0.7f, grammar = LlmExtractionPrompt.GRAMMAR))
        println("tokens: prompt ${raw.stats.promptTokens} in ${raw.stats.promptMs} ms, generated ${raw.stats.generatedTokens} in ${raw.stats.generateMs} ms")
        assertTrue(raw.text.startsWith("{"), raw.text.take(80))
        val r = LlmExtractor(m).extract(transcript, ctx)
        r.tasks.forEach { t ->
            val v = ExtractionValidator(transcript, ctx) { "x" }
            assertTrue(t.deadline == null || v.present(t.deadline!!.evidence), "deadline must come from the transcript")
            t.people.forEach { p -> assertTrue(v.present(p.value)) }
        }
    }

    @Test fun `cancellation stops generation and the model stays usable`() = runBlocking {
        val m = llm()
        val job = async { m.generate("<|im_start|>user\ntalk<|im_end|>\n", GenerationParams(maxTokens = 1500, temperature = 1.0f)) }
        delay(30)
        job.cancel()
        assertTrue(runCatching { job.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        val again = m.generate("hi", GenerationParams(maxTokens = 4, temperature = 0f))
        assertTrue(again.stats.generatedTokens in 0..4)
    }

    @Test fun `errors are explicit`() = runBlocking {
        val m = llm()
        assertFailsWith<IllegalArgumentException> { m.generate("hi", GenerationParams(maxTokens = 4, grammar = "root ::= (")) }
        assertFailsWith<IllegalArgumentException> { m.generate("word ".repeat(3000), GenerationParams(maxTokens = 4)) }
        val junk = File.createTempFile("broken", ".gguf").apply { writeText("not a model"); deleteOnExit() }
        assertFailsWith<IOException> { LlamaCppLlm.load(junk, "junk", "junk") }
        Unit
    }

    @Test fun `whisper transcribes 16 kHz audio through the bridge`() = runBlocking {
        assumeTrue(whisperModel?.isFile == true && wav?.isFile == true && System.getProperty("spillway.native.dir") != null, "whisper test inputs not configured")
        val stt = WhisperCppStt.load(whisperModel!!, "tiny-test", "Whisper test model")
        try {
            val pcm = readWav16kMono(wav!!)
            val r = stt.transcribe(pcm, "en")
            println("whisper: audio ${r.stats.audioMs} ms, took ${r.stats.generateMs} ms, text='${r.text.take(60)}'")
            assertEquals(pcm.size / 16L, r.stats.audioMs)
            assertEquals("en", r.language)
        } finally {
            stt.close()
        }
    }

    private fun readWav16kMono(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= b.limit()) {
            val id = String(ByteArray(4) { b.get(pos + it) }, Charsets.US_ASCII)
            val len = b.getInt(pos + 4)
            if (id == "fmt ") {
                assertEquals(1, b.getShort(pos + 10).toInt(), "mono"); assertEquals(16000, b.getInt(pos + 12), "16 kHz")
            }
            if (id == "data") return FloatArray(len / 2) { b.getShort(pos + 8 + it * 2) / 32768f }
            pos += 8 + len + (len and 1)
        }
        error("no data chunk")
    }
}
