package app.spillway.core.extract

import app.spillway.core.model.Frequency
import app.spillway.core.model.Provenance
import kotlinx.coroutines.test.runTest
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleBasedExtractorTest {
    private val zone = ZoneId.of("Europe/Bratislava")
    // Wednesday 10 Dec 2025, 09:30
    private val now = ZonedDateTime.of(2025, 12, 10, 9, 30, 0, 0, zone).toInstant()
    private val ctx = ExtractionContext(now, zone)
    private val today = LocalDate.of(2025, 12, 10)

    private val example = "Order coffee, call Mum today, lock the door tonight, plan a date this weekend, and buy two €20 " +
        "Christmas gift cards—one for a Spanish retailer and one for a large bookstore in Slovakia."

    @Test
    fun `splits the brain dump into five tasks`() = runTest {
        val r = RuleBasedExtractor().extract(example, ctx)
        assertEquals(
            listOf("Order coffee", "Call Mum", "Lock the door", "Plan a date", "Buy two €20 Christmas gift cards"),
            r.tasks.map { it.title },
        )
    }

    @Test
    fun `does not invent deadlines`() = runTest {
        val t = RuleBasedExtractor().extract(example, ctx).tasks
        assertNull(t[0].deadline, "Order coffee has no stated deadline")
        assertTrue(t[0].recurrenceUnspecified)
        assertEquals(today, t[1].deadline!!.value.date)
        assertEquals(Provenance.USER_STATED, t[1].deadline!!.provenance)
        assertEquals("today", t[1].deadline!!.evidence)
        assertEquals(LocalTime.of(18, 0), t[2].deadline!!.value.notBefore)
        assertNull(t[2].deadline!!.value.time, "tonight is a part of day, not an invented time")
        assertEquals(LocalDate.of(2025, 12, 13), t[3].deadline!!.value.date)
        assertEquals(LocalDate.of(2025, 12, 14), t[3].deadline!!.value.endDate)
        assertTrue(t[3].recurrenceUnspecified, "plan a date: recurrence unspecified")
        assertNull(t[4].deadline, "'Christmas gift cards' is not a deadline")
    }

    @Test
    fun `gift cards keep amount and ask for the merchant`() = runTest {
        val gift = RuleBasedExtractor().extract(example, ctx).tasks[4]
        val p = assertNotNull(gift.purchase).value
        assertEquals(2, p.quantity)
        assertEquals(2000, p.unitPrice!!.amountMinor)
        assertEquals("EUR", p.unitPrice!!.currency)
        assertNull(p.merchant)
        assertTrue(gift.clarifications.any { it.field == "merchant" && "Spanish retailer" in it.question })
        assertTrue(gift.clarifications.any { it.field == "recipient" })
        assertTrue(gift.notes!!.contains("Spanish retailer"))
    }

    @Test
    fun `people are extracted from the transcript only`() = runTest {
        val t = RuleBasedExtractor().extract(example, ctx).tasks
        assertEquals(listOf("Mum"), t[1].people.map { it.value })
        assertTrue(t[0].people.isEmpty())
    }

    @Test
    fun `every Friday is weekly recurrence`() = runTest {
        val t = RuleBasedExtractor().extract("Plan a date every Friday", ctx).tasks.single()
        val r = assertNotNull(t.recurrence).value
        assertEquals(Frequency.WEEKLY, r.frequency)
        assertEquals(listOf(DayOfWeek.FRIDAY.value), r.byDays)
        assertEquals("Plan a date", t.title)
        assertEquals(false, t.recurrenceUnspecified)
    }

    @Test
    fun `next Friday asks for clarification`() = runTest {
        val t = RuleBasedExtractor().extract("Email the landlord next Friday", ctx).tasks.single()
        assertTrue(t.clarifications.any { it.field == "deadline" })
    }

    @Test
    fun `times and relative dates`() = runTest {
        val r = RuleBasedExtractor().extract("Call the dentist tomorrow at 3pm. Water the plants every Monday and Thursday at 7:30", ctx).tasks
        assertEquals(LocalDate.of(2025, 12, 11), r[0].deadline!!.value.date)
        assertEquals(LocalTime.of(15, 0), r[0].deadline!!.value.time)
        assertEquals("Call the dentist", r[0].title)
        val rule = r[1].recurrence!!.value
        assertEquals(listOf(1, 4), rule.byDays)
        assertEquals(LocalTime.of(7, 30), rule.time)
        assertNull(r[1].deadline)
    }

    @Test
    fun `filler words are removed`() = runTest {
        val r = RuleBasedExtractor().extract("I need to pay rent by Friday and also remember to text Anna Novak", ctx).tasks
        assertEquals(listOf("Pay rent", "Text Anna Novak"), r.map { it.title })
        assertEquals(listOf("Anna Novak"), r[1].people.map { it.value })
        assertEquals(LocalDate.of(2025, 12, 12), r[0].deadline!!.value.date)
    }
}
