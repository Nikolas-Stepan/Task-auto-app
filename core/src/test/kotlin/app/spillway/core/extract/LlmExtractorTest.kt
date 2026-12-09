package app.spillway.core.extract

import app.spillway.core.inference.EngineInfo
import app.spillway.core.inference.EngineKind
import app.spillway.core.inference.Generation
import app.spillway.core.inference.GenerationParams
import app.spillway.core.inference.GenerativeLlm
import app.spillway.core.inference.InferenceStats
import app.spillway.core.model.Provenance
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeLlm(private val out: String) : GenerativeLlm {
    var lastParams: GenerationParams? = null
    override val info = EngineInfo("fake", "Fake LLM", EngineKind.LLAMA_CPP, "fake")
    override suspend fun generate(prompt: String, params: GenerationParams): Generation { lastParams = params; return Generation(out, InferenceStats()) }
}

class LlmExtractorTest {
    private val zone = ZoneId.of("Europe/Bratislava")
    private val ctx = ExtractionContext(ZonedDateTime.of(2025, 12, 10, 9, 30, 0, 0, zone).toInstant(), zone)

    @Test fun `hallucinated deadlines, people and merchants are dropped`() = runTest {
        val llm = FakeLlm("""<think>

</think>{"tasks":[{"title":"Order coffee","source":"order coffee","when":"tomorrow at 9","people":["Barista Bob"],"merchant":"Starbucks","questions":[]},
            {"title":"Call Mum","source":"call Mum today","when":"today","people":["Mum"],"questions":[]}]}""")
        val r = LlmExtractor(llm).extract("Order coffee, call Mum today.", ctx)
        assertEquals(ExtractorKind.LOCAL_LLM, r.extractor.kind)
        assertNotNull(llm.lastParams?.grammar, "output is grammar-constrained")
        val coffee = r.tasks[0]
        assertNull(coffee.deadline, "'tomorrow at 9' was never said")
        assertTrue(coffee.people.isEmpty())
        assertNull(coffee.purchase, "merchant was invented")
        assertTrue(r.warnings.any { "tomorrow at 9" in it })
        val mum = r.tasks[1]
        assertEquals(LocalDate.of(2025, 12, 10), mum.deadline!!.value.date)
        assertEquals(Provenance.USER_STATED, mum.deadline!!.provenance)
        assertEquals(listOf("Mum"), mum.people.map { it.value })
    }

    @Test fun `unreadable output falls back to the labelled basic parser`() = runTest {
        val r = LlmExtractor(FakeLlm("sorry I can't")).extract("Order coffee, call Mum today.", ctx)
        assertEquals(ExtractorKind.RULES, r.extractor.kind)
        assertTrue(r.warnings.single().contains("basic parser"))
        assertEquals(2, r.tasks.size)
    }
}
