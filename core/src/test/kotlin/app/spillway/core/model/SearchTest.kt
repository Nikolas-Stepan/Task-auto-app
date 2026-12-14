package app.spillway.core.model

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SearchTest {
    private val slip = Task(
        id = "private-id", title = "Shopping at Lidl", notes = "Saturday",
        category = Sourced(Category.ERRAND, Provenance.DEFAULT),
        reminder = ReminderPolicy(Duration.ofDays(1), ReminderPreset.DAILY),
        createdAt = Instant.EPOCH, people = listOf(Sourced("Élodie", Provenance.USER_STATED)),
        checklist = listOf(CheckItem("Oat milk"), CheckItem("Crème fraîche"), CheckItem("りんご")),
    )

    @Test fun multiFieldSearch() {
        assertTrue(slip.matchesSearch(" MILK    lidl  Saturday "))
        assertTrue(slip.matchesSearch("creme elodie"))
        assertTrue(slip.matchesSearch("りんご"))
        assertTrue(slip.matchesSearch(""))
        assertFalse(slip.matchesSearch("milk apples"))
        assertFalse(slip.matchesSearch("private-id"))
    }
}
