package app.spillway.core.model

import java.text.Normalizer

private val accents = Regex("\\p{M}+")
private val spaces = Regex("\\s+")

private fun String.searchKey(): String =
    Normalizer.normalize(lowercase(), Normalizer.Form.NFD).replace(accents, "")

/** Each term can match a different field. Only inspect the slip, never unrelated parts of a shared transcript. */
fun Task.matchesSearch(query: String): Boolean {
    if (query.isBlank()) return true
    val fields = buildList {
        add(title)
        notes?.let(::add)
        addAll(checklist.map { it.text })
        addAll(people.map { it.value })
        purchase?.value?.merchant?.let(::add)
    }.joinToString(" ").searchKey()
    return query.trim().searchKey().split(spaces).all { it in fields }
}
