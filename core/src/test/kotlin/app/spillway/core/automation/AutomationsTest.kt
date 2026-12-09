package app.spillway.core.automation

import app.spillway.core.capture.CapturePipeline
import app.spillway.core.extract.DraftTask
import app.spillway.core.extract.ExtractionContext
import app.spillway.core.model.AlertStyle
import app.spillway.core.model.Category
import app.spillway.core.model.Deadline
import app.spillway.core.model.Frequency
import app.spillway.core.model.Money
import app.spillway.core.model.Provenance
import app.spillway.core.model.Purchase
import app.spillway.core.model.ReminderPolicy
import app.spillway.core.model.ReminderPreset
import app.spillway.core.model.Sourced
import app.spillway.core.model.Task
import app.spillway.core.model.Urgency
import app.spillway.core.reminder.ReminderEngine
import app.spillway.core.reminder.ReminderSettings
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutomationsTest {
    private val zone = ZoneId.of("Europe/Prague")
    private val now = ZonedDateTime.of(2025, 12, 10, 9, 0, 0, 0, zone).toInstant()
    private var n = 0
    private fun d(title: String, source: String = title, category: Category? = null, purchase: Purchase? = null) =
        DraftTask("d${n++}", title, sourceText = source, category = category?.let { Sourced(it, Provenance.AI_SUGGESTED) },
            purchase = purchase?.let { Sourced(it, Provenance.USER_STATED) })

    private fun task(title: String, deadlineTime: LocalTime? = null, alert: AlertStyle? = null) = Task(
        id = "t", title = title, category = Sourced(Category.OTHER, Provenance.DEFAULT),
        deadline = deadlineTime?.let { Sourced(Deadline(LocalDate.of(2025, 12, 10), it), Provenance.USER_STATED) },
        reminder = ReminderPolicy(ReminderPreset.HOURLY.defaultInterval, ReminderPreset.HOURLY, alert = alert), createdAt = Instant.EPOCH,
    )

    @Test
    fun `same task said differently matches, different people do not`() {
        assertTrue(TextMatch.sameTask("Call Mum", "call mum about dinner"))
        assertTrue(TextMatch.sameTask("Pay the electricity bill", "pay electricity bill"))
        assertFalse(TextMatch.sameTask("Call Mum", "Call Dad"))
        assertFalse(TextMatch.sameTask("Buy milk", "Buy a new phone charger"))
    }

    @Test
    fun `spoken cues set alert style and urgency`() {
        val a = SpokenCues.apply(d("Set an alarm to take the pills", "set an alarm to take the pills at 8"))
        assertEquals(AlertStyle.ALARM, a.alert)
        assertEquals("Take the pills", a.title)
        val u = SpokenCues.apply(d("Pay rent", "pay rent, it's urgent"))
        assertEquals(Urgency.HIGH, u.urgency?.value); assertEquals(Provenance.USER_STATED, u.urgency?.provenance)
        val l = SpokenCues.apply(d("Fix the shelf", "fix the shelf, it's not urgent"))
        assertEquals(Urgency.LOW, l.urgency?.value)
        assertNull(SpokenCues.apply(d("Call Peter")).alert)
    }

    @Test
    fun `timed deadlines escalate to pop-up then alarm, unless the task says otherwise`() {
        val s = ReminderSettings()
        val due = ZonedDateTime.of(2025, 12, 10, 15, 0, 0, 0, zone).toInstant()
        val t = task("Dentist", LocalTime.of(15, 0))
        assertEquals(AlertStyle.STANDARD, s.alertFor(t, due, due.minusSeconds(5 * 3600)))
        assertEquals(AlertStyle.POPUP, s.alertFor(t, due, due.minusSeconds(2 * 3600)))
        assertEquals(AlertStyle.ALARM, s.alertFor(t, due, due.minusSeconds(30 * 60)))
        assertEquals(AlertStyle.POPUP, s.alertFor(t, due, due.plusSeconds(600)))
        assertEquals(AlertStyle.STANDARD, s.alertFor(task("Dentist", LocalTime.of(15, 0), AlertStyle.STANDARD), due, due.minusSeconds(60)))
        assertEquals(AlertStyle.STANDARD, s.copy(escalateNearDeadline = false).alertFor(t, due, due.minusSeconds(60)))
        assertEquals(AlertStyle.STANDARD, s.alertFor(task("Undated"), null, now))
    }

    @Test
    fun `plain buy items become one shopping list, gifts and other tasks stay separate`() {
        val drafts = listOf(
            d("Buy milk"), d("Call Mum"), d("Buy eggs"),
            d("Buy a gift card for Anna", purchase = Purchase(unitPrice = Money(5000, "EUR"), recipient = "Anna")),
            d("Get batteries", category = Category.PURCHASE),
            d("Pick up the kids", category = Category.SOCIAL),
        )
        val out = ShoppingGrouper.group(drafts) { "list" }
        assertEquals(listOf("Shopping", "Call Mum", "Buy a gift card for Anna", "Pick up the kids"), out.map { it.title })
        assertEquals(listOf("Milk", "Eggs", "Batteries"), out[0].checklist.map { it.text })
        assertEquals("list", out[0].localId)
        // One item alone is left as it is.
        assertEquals(listOf("Buy milk", "Call Mum"), ShoppingGrouper.group(listOf(d("Buy milk"), d("Call Mum"))) { "x" }.map { it.title })
    }

    @Test
    fun `the pipeline groups shopping and applies spoken cues with the basic parser`() = runBlocking {
        val p = CapturePipeline(null, null, null, ReminderEngine(ReminderSettings()))
        val out = p.extract("Buy milk. Buy eggs. Buy bread. Call the bank, it's urgent.", ExtractionContext(now, zone))
        val titles = out.extraction.tasks.map { it.title }
        assertEquals(2, titles.size, titles.toString())
        assertEquals(3, out.extraction.tasks.first { it.checklist.isNotEmpty() }.checklist.size)
        assertEquals(Urgency.HIGH, out.extraction.tasks.first { it.checklist.isEmpty() }.urgency?.value)
    }

    @Test
    fun `one buy with a comma list becomes a shopping list at that shop`() = runBlocking {
        val p = CapturePipeline(null, null, null, ReminderEngine(ReminderSettings()))
        val text = "buy milk, eggs and bread at Lidl, call mum tomorrow at 6pm, set an alarm to pay the rent on Friday at 9am, " +
            "ask Peter for the invoice, text Anna that I will be late"
        val tasks = p.extract(text, ExtractionContext(now, zone)).extraction.tasks
        assertEquals(5, tasks.size, tasks.map { it.title }.toString())
        val list = tasks.first { it.checklist.isNotEmpty() }
        assertEquals("Shopping at Lidl", list.title)
        assertEquals(listOf("Milk", "Eggs", "Bread"), list.checklist.map { it.text })
        assertEquals(AlertStyle.ALARM, tasks.first { it.title.contains("rent", ignoreCase = true) }.alert)
    }

    @Test
    fun `items without a comma, and times that look like shops, are left alone`() {
        fun d(t: String) = DraftTask("x", t, sourceText = t)
        assertEquals(listOf("Salt and vinegar crisps"), ShoppingGrouper.itemsOf(d("Buy salt and vinegar crisps")))
        assertNull(ShoppingGrouper.merchantOf(d("Buy a present for mum at the weekend")))
        assertEquals("Market", ShoppingGrouper.merchantOf(d("Buy apples from the market")))
    }

    @Test
    fun `a weekly rhythm is spotted after three times`() {
        val today = LocalDate.of(2025, 12, 10)
        val h = listOf("Water the plants" to today.minusDays(14), "water plants" to today.minusDays(7), "Call Mum" to today.minusDays(3))
        val s = RepeatDetector.suggest("Water plants", h, today)
        assertNotNull(s); assertEquals(Frequency.WEEKLY, s.frequency); assertEquals("every week", s.label)
        assertNull(RepeatDetector.suggest("Water plants", h.take(1), today))
        assertNull(RepeatDetector.suggest("Water plants", listOf("water plants" to today.minusDays(3), "water plants" to today.minusDays(11)), today))
    }

    @Test
    fun `asking someone for something gets a check-back`() {
        assertEquals("Check if Peter sent the invoice", FollowUps.forCompleted(task("Ask Peter for the invoice"))?.title)
        assertEquals("Check if Tom returned my drill", FollowUps.forCompleted(task("Ask Tom to return my drill"))?.title)
        assertEquals("Check for the landlord's reply about the boiler", FollowUps.forCompleted(task("Email the landlord about the boiler"))?.title)
        assertNull(FollowUps.forCompleted(task("Call Mum")))
        assertNull(FollowUps.forCompleted(task("Ask Peter for the invoice").copy(followUpOf = "x")))
    }

    @Test
    fun `digests summarise without noise`() {
        val items = listOf(
            DigestItem("Dentist", ZonedDateTime.of(2025, 12, 10, 15, 0, 0, 0, zone).toInstant(), overdue = false, today = true, pushedBack = 0),
            DigestItem("Tax return", null, overdue = true, today = false, pushedBack = 7),
            DigestItem("Gym", null, overdue = false, today = false, pushedBack = 1),
        )
        val m = Digest.morning(items) { "15:00" }!!
        assertEquals("Good morning – 1 today · 1 overdue", m.title)
        assertEquals("First: Dentist at 15:00", m.body)
        assertNull(Digest.morning(items.drop(2)) { "" })
        val w = Digest.weekly(done = 9, added = 12, open = items, stuckAfter = 5)
        assertEquals("This week: 9 done, 12 added", w.title)
        assertTrue("Tax return" in w.body)
        assertEquals(null, Digest.carryOver(emptyList()))
    }
}

class MergingTest {
    private fun task(title: String, checklist: List<String> = emptyList()) = Task(
        id = title, title = title, category = Sourced(Category.OTHER, Provenance.DEFAULT),
        reminder = ReminderPolicy(ReminderPreset.HOURLY.defaultInterval, ReminderPreset.HOURLY), createdAt = Instant.EPOCH,
        checklist = checklist.map { app.spillway.core.model.CheckItem(it) },
    )

    @Test
    fun `a repeated task updates the slip and a new buy item joins the shopping list`() {
        val open = listOf(task("Call Mum"), task("Shopping", listOf("Milk")))
        val again = DraftTask("x", "Call mum about Christmas", sourceText = "call mum about Christmas, it's urgent",
            urgency = Sourced(Urgency.HIGH, Provenance.USER_STATED))
        val t = Merging.targetFor(again, open)
        assertEquals("Call Mum", t?.title)
        val merged = Merging.merge(t!!, again)
        assertEquals(Urgency.HIGH, merged.urgency.value)
        assertEquals("Also said: call mum about Christmas, it's urgent", merged.notes)

        val eggs = DraftTask("y", "Buy eggs", sourceText = "buy eggs")
        val list = Merging.targetFor(eggs, open)
        assertEquals("Shopping", list?.title)
        assertEquals(listOf("Milk", "Eggs"), Merging.merge(list!!, eggs).checklist.map { it.text })
        assertNull(Merging.targetFor(DraftTask("z", "Call Dad", sourceText = "call dad"), open))
    }
}

class MessageDrafterTest {
    private fun task(title: String) = Task(
        id = "t", title = title, category = Sourced(Category.MESSAGE, Provenance.DEFAULT),
        reminder = ReminderPolicy(ReminderPreset.HOURLY.defaultInterval, ReminderPreset.HOURLY), createdAt = Instant.EPOCH,
    )

    @Test
    fun `only messages to someone get a draft, and only from the local model`() = runBlocking {
        assertEquals(app.spillway.core.model.DraftChannel.EMAIL, MessageDrafter.targetOf(task("Email the landlord about the boiler"))?.channel)
        assertEquals("Anna", MessageDrafter.targetOf(task("Text Anna about Saturday"))?.recipient)
        assertNull(MessageDrafter.targetOf(task("Pay rent")))
        val fake = object : app.spillway.core.inference.GenerativeLlm {
            override val info = app.spillway.core.inference.EngineInfo("x", "Local test model", app.spillway.core.inference.EngineKind.entries.first(), null)
            override suspend fun generate(prompt: String, params: app.spillway.core.inference.GenerationParams) =
                app.spillway.core.inference.Generation("\"Hi Anna, are we still on for Saturday?\"<|im_end|>", app.spillway.core.inference.InferenceStats())
        }
        val d = MessageDrafter(fake).draft(task("Text Anna about Saturday"))
        assertEquals("Hi Anna, are we still on for Saturday?", d?.body)
        assertEquals("Local test model", d?.engine)
    }
}
