package app.spillway.core.agent

import app.spillway.core.model.Category
import app.spillway.core.model.Provenance
import app.spillway.core.model.Task
import java.time.format.DateTimeFormatter

/** Turns a task into the brief the AI receives. Facts the user stated are kept apart from AI suggestions. */
object BriefBuilder {
    fun outcomeFor(task: Task): OutcomeKind = when {
        task.purchase != null -> OutcomeKind.PURCHASE
        task.category.value == Category.MESSAGE || task.category.value == Category.CALL -> OutcomeKind.SEND_MESSAGE
        task.category.value == Category.PLANNING || task.category.value == Category.SOCIAL -> OutcomeKind.RESEARCH_PLAN
        else -> OutcomeKind.GENERIC
    }

    fun build(task: Task, extraInstructions: String?): String = buildString {
        appendLine("Task: ${task.title}")
        // Never reopen the source capture. A single sentence can include unrelated tasks.
        val items = task.checklist.filterNot { it.done }
        if (items.isNotEmpty()) appendLine("Checklist: " + items.joinToString(", ") { it.text })
        task.notes?.let { appendLine("Notes: $it") }
        task.deadline?.let { d ->
            val v = d.value
            append("Deadline: ${v.date.format(DateTimeFormatter.ISO_LOCAL_DATE)}")
            v.time?.let { append(" ${it}") }
            v.endDate?.let { append(" – ${it}") }
            appendLine()
        }
        if (task.people.isNotEmpty()) appendLine("People mentioned: ${task.people.joinToString { it.value }}")
        task.purchase?.let { p ->
            val v = p.value
            appendLine("Purchase details the user gave: " + listOfNotNull(
                "quantity ${v.quantity}", v.unitPrice?.let { "unit price $it" }, v.item?.let { "item $it" },
                v.merchant?.let { "merchant $it" }, v.recipient?.let { "for $it" }, v.country?.let { "country $it" },
            ).joinToString(", "))
        }
        val open = task.clarifications.filter { it.answer == null }
        if (open.isNotEmpty()) appendLine("Still unclear (ask the user rather than guessing): " + open.joinToString(" | ") { it.question })
        task.clarifications.filter { it.answer != null }.forEach { appendLine("User clarified – ${it.question} → ${it.answer}") }
        if (task.category.provenance == Provenance.AI_SUGGESTED) appendLine("(Category ${task.category.value} is an on-device guess, not something the user said.)")
        extraInstructions?.takeIf { it.isNotBlank() }?.let { appendLine("Extra instructions from the user: $it") }
    }.trim().let(Redactor::redact)
}
