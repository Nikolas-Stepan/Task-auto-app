package app.spillway.core.decision

import app.spillway.core.model.Category
import app.spillway.core.model.ReminderPreset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Held-out evaluation: hand-written phrasings that do not appear in the templated training data.
 * Prints measured accuracy (reported in docs/MODELS.md) and guards against regressions.
 */
class DecisionClassifierTest {
    private val model = LinearDecisionClassifier.bundled()

    private fun input(title: String, days: Int? = null, time: Boolean = false, recurring: Boolean = false, people: Boolean = false, amount: Boolean = false, q: Int = 0) =
        DecisionInput(title, title, days, time, false, recurring, amount, false, people, q)

    private val heldOut: List<Pair<DecisionInput, Category>> = listOf(
        input("Ring Aunt Maria", 0, people = true) to Category.CALL,
        input("Phone the council about parking") to Category.CALL,
        input("Call the electrician", 1) to Category.CALL,
        input("Text Lukas the address", people = true) to Category.MESSAGE,
        input("Email the teacher", 2, people = true) to Category.MESSAGE,
        input("Reply to the WhatsApp from Zuzana", people = true) to Category.MESSAGE,
        input("Pick up the dry cleaning", 1) to Category.ERRAND,
        input("Return the parcel to the post office") to Category.ERRAND,
        input("Buy coffee beans", amount = true) to Category.PURCHASE,
        input("Order a birthday cake") to Category.PURCHASE,
        input("Buy train tickets to Prague", 3) to Category.PURCHASE,
        input("Take the recycling out", 0) to Category.HOME,
        input("Clean the fridge") to Category.HOME,
        input("Water the balcony plants", recurring = true) to Category.HOME,
        input("Plan the anniversary dinner", 5) to Category.PLANNING,
        input("Organise a trip to Budapest") to Category.PLANNING,
        input("Meet Petra for lunch", 2, people = true) to Category.SOCIAL,
        input("Prepare slides for the client meeting", 1) to Category.WORK,
        input("Review the contract draft") to Category.WORK,
        input("Book a physio appointment") to Category.HEALTH,
        input("Go swimming", recurring = true) to Category.HEALTH,
        input("Pay the water bill", 3) to Category.FINANCE,
        input("Transfer rent to the landlord", 2) to Category.FINANCE,
        input("Lock the front door", 0) to Category.HOME,
    )

    @Test
    fun `held-out category accuracy`() {
        val correct = heldOut.count { (i, c) -> model.decide(i).category.value == c }
        val acc = correct.toDouble() / heldOut.size
        val misses = heldOut.filter { (i, c) -> model.decide(i).category.value != c }
            .joinToString { (i, c) -> "${i.title}: got ${model.decide(i).category.value}, want $c" }
        println("DecisionClassifier held-out category accuracy: $correct/${heldOut.size} = ${"%.2f".format(acc)}; misses: $misses")
        assertTrue(acc >= 0.75, "accuracy $acc too low; misses: $misses")
    }

    @Test
    fun `reminder preset follows product rules`() {
        assertEquals(ReminderPreset.EVERY_30_MIN, model.decide(input("Call Mum", 0, people = true)).reminderPreset.value)
        val far = model.decide(input("Renew the car insurance", 20)).reminderPreset.value
        assertTrue(far == ReminderPreset.EVERY_3_DAYS || far == ReminderPreset.DAILY, "got $far")
    }

    @Test
    fun `open questions force clarification and recurrence is only a hint`() {
        val d = model.decide(input("Buy a gift card", amount = true, q = 1))
        assertEquals(true, d.needsClarification.value)
        val plants = model.decide(input("Water the plants"))
        assertEquals(RecurrenceHint.OFTEN_RECURRING, plants.recurrenceHint.value)
    }

    @Test
    fun `classifier is not an LLM`() {
        assertEquals(app.spillway.core.inference.EngineKind.DECISION_CLASSIFIER, model.info.kind)
        assertTrue(model.disclosure.contains("Fallback for the Laya"))
    }
}
