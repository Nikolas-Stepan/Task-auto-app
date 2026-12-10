package app.spillway.design

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/**
 * Translates what the app shows. The English text is the key, so call sites stay readable and a missing
 * translation simply shows English. Tables live in `/i18n/<language>.json`, shared with the iPhone app.
 *
 * A key may hold `{}` gaps for the parts that change ("File {} slips"); what fills a gap is translated too.
 * shortcut: no plural forms – translations are worded to read right with any number; move to Android plural
 * resources if that wording ever reads badly.
 */
object I18n {
    private var exact: Map<String, String> = emptyMap()             // lowercased key → translation
    private var templates: List<Triple<Regex, String, List<Int>>> = emptyList() // pattern, translation, kind of each gap
    private val cache = HashMap<String, String>()
    var language = "en"; private set

    /** Loads the table for the device language from the app's assets. English needs none. */
    fun load(context: Context) {
        val code = Locale.getDefault().language.lowercase().let { if (it == "iw") "he" else it }
        // An empty table also clears the previous language after the device language changes.
        val json = if (code == "en") null else runCatching {
            JSONObject(context.assets.open("i18n/$code.json").bufferedReader().use { it.readText() })
        }.getOrNull()
        if (json == null) install(emptyMap(), "en") else install(json.keys().asSequence().associateWith { json.optString(it) }, code)
    }

    @Synchronized fun install(table: Map<String, String>, code: String) {
        language = code; cache.clear()
        val live = table.filterValues { it.isNotEmpty() }
        val plain = live.filterKeys { "{}" !in it }
        exact = plain.mapKeys { it.key.lowercase() } + plain // as written first, so "Every day" and "every day" each keep their own
        // A pattern with almost no fixed words ("{} – {}") would also match what people wrote themselves.
        templates = live.filterKeys { "{}" in it && it.replace("{}", "").count(Char::isLetter) >= 3 }.entries
            .sortedByDescending { it.key.replace("{}", "").length } // the most specific wording wins
            .map { (k, v) ->
                val parts = k.split("{}")
                Triple(Regex("^" + parts.joinToString("(.*?)") { Regex.escape(it) } + "$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), v, gapKinds(parts))
            }
    }

    /**
     * 1 = a gap in “quotes” holds a person's own words and is shown as written; 2 = a gap glued to a word
     * ("slip{}", "{}{} notice") holds an English ending such as "s" or "nd", which a translation drops; 0 = the rest.
     */
    internal fun gapKinds(parts: List<String>): List<Int> = (0 until parts.size - 1).map { i ->
        val before = parts[i]
        when {
            before.endsWith("“") -> 1
            before.lastOrNull()?.isLetter() == true || (before.isEmpty() && i > 0) -> 2
            else -> 0
        }
    }

    /** Keys are stored trimmed; pieces like " · default" keep their own spacing. */
    fun tr(s: String): String {
        val core = s.trim()
        if (core.length == s.length || core.isEmpty()) return translate(s)
        val at = s.indexOf(core)
        return s.substring(0, at) + translate(core) + s.substring(at + core.length)
    }

    @Synchronized private fun translate(s: String): String {
        if ((exact.isEmpty() && templates.isEmpty()) || s.length > 400 || s.none { it.isLetter() }) return s
        cache[s]?.let { return it }
        val shouting = s == s.uppercase() && s != s.lowercase()
        val locale = Locale(language) // Turkish capitals: i → İ
        var out = s
        val asWritten = exact[s]
        val hit = asWritten ?: exact[s.lowercase()]
        if (hit != null) out = hit
        else for ((re, value, kinds) in templates) {
            val m = re.matchEntire(s) ?: continue
            val gaps = m.groupValues.drop(1).mapIndexed { i, g ->
                val text = g.trim()
                when (kinds.getOrElse(i) { 0 }) {
                    1 -> text
                    2 -> if (text.length <= 2 && text.all(Char::isLetter)) "" else translate(text)
                    else -> translate(text)
                }
            }
            // Filled piece by piece, so a gap that itself contains "{}" cannot swallow the next one.
            out = value.split("{}").let { v -> v.mapIndexed { i, piece -> piece + if (i < v.size - 1) gaps.getOrElse(i) { "" } else "" }.joinToString("") }
            break
        }
        if (out !== s) {
            if (shouting) out = out.uppercase(locale)
            // "Every 3 days" found under the key "every {}days" keeps its capital.
            else if (asWritten == null && s.first().isUpperCase() && out.firstOrNull()?.isLowerCase() == true) out = out.replaceFirstChar { it.titlecase(locale) }
        }
        if (cache.size < 4000) cache[s] = out
        return out
    }
}

/** The text in the device language, or unchanged when there is no translation. */
fun tr(s: String): String = I18n.tr(s)

/** Marks a person's own words (a slip title, a transcript): shown as written, never translated. */
fun raw(s: String): String = s
