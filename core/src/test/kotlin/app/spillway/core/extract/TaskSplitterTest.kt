package app.spillway.core.extract

import kotlin.test.Test
import kotlin.test.assertEquals

/** Long spoken lists must become one task per item, with or without punctuation. */
class TaskSplitterTest {
    private fun assertSplit(transcript: String, vararg expectedStarts: String) {
        val got = TaskSplitter.split(transcript)
        assertEquals(expectedStarts.size, got.size, "got: $got")
        expectedStarts.zip(got).forEach { (e, g) -> assert(g.lowercase().startsWith(e.lowercase())) { "expected '$e…' but got '$g' in $got" } }
    }

    @Test fun `seven items from a punctuated Whisper transcript`() = assertSplit(
        "Okay, so I need to call the dentist. Renew my passport. Pick up the dry cleaning and pay the electricity bill. " +
            "Then email Martin about the invoice. Groceries for the weekend. Oh and book a table for Saturday, and water the plants.",
        "call the dentist", "renew my passport", "pick up the dry cleaning", "pay the electricity bill",
        "email Martin", "groceries for the weekend", "book a table", "water the plants",
    )

    @Test fun `seven items with no punctuation at all, as Android's recogniser returns them`() = assertSplit(
        "I need to call the dentist I have to renew my passport also pick up the dry cleaning and pay the electricity bill " +
            "then email Martin about the invoice don't forget to get groceries for the weekend and book a table for Saturday",
        "call the dentist", "renew my passport", "pick up the dry cleaning", "pay the electricity bill",
        "email Martin", "get groceries", "book a table",
    )

    @Test fun `numbered lists`() = assertSplit(
        "first call the bank second cancel the gym membership third order new contact lenses",
        "call the bank", "cancel the gym membership", "order new contact lenses",
    )

    @Test fun `cues that are not new items stay put`() {
        assertSplit("buy milk next Friday at 5", "buy milk next Friday at 5")
        assertSplit("buy a second charger for the car", "buy a second charger")
        assertSplit("call the plumber because I need to fix the sink", "call the plumber because")
        assertSplit("buy two gift cards, one for Anna and one for Peter", "buy two gift cards")
        assertSplit("go and pick up the kids", "go and pick up the kids")
    }

    @Test fun `joined-back pieces keep the original words`() {
        assertEquals(listOf("buy milk next Friday at 5"), TaskSplitter.split("buy milk next Friday at 5"))
    }
}
