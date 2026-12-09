package app.spillway.core.automation

import java.time.Instant

/** One slip as the daily and weekly summaries see it. */
data class DigestItem(
    val title: String,
    val dueAt: Instant?,
    val overdue: Boolean,
    val today: Boolean,
    /** Later + Skip ahead presses on the current occurrence. */
    val pushedBack: Int,
)

data class DigestText(val title: String, val body: String, val lines: List<String>)

/** Text for the morning briefing, the end-of-day carry-over and the Sunday review. */
object Digest {
    private fun list(titles: List<String>, max: Int = 3): String =
        if (titles.size <= max) titles.joinToString(", ") else titles.take(max).joinToString(", ") + " +${titles.size - max} more"

    fun morning(items: List<DigestItem>, timeOf: (Instant) -> String): DigestText? {
        val overdue = items.filter { it.overdue }
        val today = items.filter { it.today && !it.overdue }.sortedBy { it.dueAt ?: Instant.MAX }
        if (overdue.isEmpty() && today.isEmpty()) return null
        val title = buildList {
            if (today.isNotEmpty()) add("${today.size} today")
            if (overdue.isNotEmpty()) add("${overdue.size} overdue")
        }.joinToString(" · ")
        val first = today.firstOrNull { it.dueAt != null }
        val body = buildString {
            if (first != null) append("First: ${first.title} at ${timeOf(first.dueAt!!)}") else append(list((overdue + today).map { it.title }))
        }
        val lines = overdue.map { "Overdue · ${it.title}" } + today.map { s -> s.dueAt?.let { "${timeOf(it)} · ${s.title}" } ?: s.title }
        return DigestText("Good morning – $title", body, lines)
    }

    fun carryOver(moved: List<String>): DigestText? {
        if (moved.isEmpty()) return null
        return DigestText(
            "Carried to tomorrow morning: ${moved.size}",
            list(moved) + ". Reminders stop for tonight; deadlines are unchanged.",
            moved,
        )
    }

    /** [stuckAfter]: pushed back this many times counts as stuck. */
    fun weekly(done: Int, added: Int, open: List<DigestItem>, stuckAfter: Int): DigestText {
        val stuck = open.filter { it.pushedBack >= stuckAfter }.sortedByDescending { it.pushedBack }
        val overdue = open.filter { it.overdue }
        val title = "This week: $done done, $added added"
        val body = buildList {
            if (overdue.isNotEmpty()) add("${overdue.size} overdue")
            if (stuck.isNotEmpty()) add("${stuck.size} keep getting pushed back – drop or hand off: ${list(stuck.map { it.title }, 2)}")
            if (isEmpty()) add("${open.size} still open. Nothing stuck.")
        }.joinToString(". ")
        val lines = stuck.map { "Pushed back ${it.pushedBack}× · ${it.title}" } + overdue.filter { it !in stuck }.map { "Overdue · ${it.title}" }
        return DigestText(title, body, lines)
    }
}
