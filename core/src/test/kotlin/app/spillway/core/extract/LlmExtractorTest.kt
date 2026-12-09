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

    private fun t(title: String, source: String) =
        """{"title":"$title","source":"$source","when":null,"repeat":null,"people":[],"merchant":null,"recipient":null,"amount":null,"quantity":null,"constraints":[],"questions":[]}"""

    private val seven = "I need to call the dentist I have to renew my passport also pick up the dry cleaning and pay the electricity bill " +
        "then email Martin about the invoice don't forget to get groceries for the weekend and book a table for Saturday"

    @Test fun `output room grows with the dictation, not with a rough guess`() = runTest {
        val llm = FakeLlm("""{"tasks":[${t("Call the dentist", "call the dentist")}]}""")
        LlmExtractor(llm).extract(seven, ctx)
        assertTrue(llm.lastParams!!.maxTokens >= 7 * 90, "budget was ${llm.lastParams!!.maxTokens}")
    }

    @Test fun `an answer cut off part-way keeps the finished tasks and adds the rest`() = runTest {
        val cut = """{"tasks":[${t("Call the dentist", "call the dentist")},${t("Renew passport", "renew my passport")},{"title":"Pick up dry cl"""
        val r = LlmExtractor(FakeLlm(cut)).extract(seven, ctx)
        assertEquals(ExtractorKind.LOCAL_LLM, r.extractor.kind)
        assertEquals(7, r.tasks.size, r.tasks.map { it.title }.toString())
        assertEquals("Call the dentist", r.tasks[0].title)
        assertTrue(r.warnings.any { "missed" in it })
    }

    @Test fun `separate actions merged by the model are split again`() = runTest {
        val merged = """{"tasks":[${t("Errands", "call the bank and pay the rent")},${t("Gift cards", "buy two gift cards, one for Anna and one for Peter")}]}"""
        val r = LlmExtractor(FakeLlm(merged)).extract("Call the bank and pay the rent. Buy two gift cards, one for Anna and one for Peter.", ctx)
        assertEquals(listOf("Call the bank", "Pay the rent", "Gift cards"), r.tasks.map { it.title })
    }

    @Test fun `nothing said is dropped when the model skips an item`() = runTest {
        val r = LlmExtractor(FakeLlm("""{"tasks":[${t("Call Mum", "call Mum")}]}""")).extract("Call Mum. Renew the car insurance.", ctx)
        assertEquals(2, r.tasks.size)
        assertTrue(r.tasks[1].title.startsWith("Renew the car insurance"))
    }

    @Test fun `long dictations are sent in pieces that fit`() {
        val long = (1..40).joinToString(" ") { "Call person number $it about the project update." }
        val chunks = LlmExtractor.chunks(long)
        assertTrue(chunks.size > 1 && chunks.all { it.length <= LlmExtractor.CHUNK_CHARS })
        assertEquals(long, chunks.joinToString(" "))
    }
}
