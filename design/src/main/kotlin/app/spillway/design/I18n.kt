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
    private var templates: List<Pair<Regex, String>> = emptyList()
    private val cache = HashMap<String, String>()
    var language = "en"; private set

    /** Loads the table for the device language from the app's assets. English needs none. */
    fun load(context: Context) {
        val code = Locale.getDefault().language.lowercase().let { if (it == "iw") "he" else it }
        if (code == "en") return
        val text = runCatching { context.assets.open("i18n/$code.json").bufferedReader().use { it.readText() } }.getOrNull() ?: return
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        install(json.keys().asSequence().associateWith { json.optString(it) }, code)
    }

    @Synchronized fun install(table: Map<String, String>, code: String) {
        language = code; cache.clear()
        val live = table.filterValues { it.isNotEmpty() }
        val plain = live.filterKeys { "{}" !in it }
        exact = plain.mapKeys { it.key.lowercase() } + plain // as written first, so "Every day" and "every day" each keep their own
        // A pattern with almost no fixed words ("{} – {}") would also match what people wrote themselves.
        templates = live.filterKeys { "{}" in it && it.replace("{}", "").count(Char::isLetter) >= 3 }.entries
            .sortedByDescending { it.key.replace("{}", "").length } // the most specific wording wins
            .map { (k, v) -> Regex("^" + k.split("{}").joinToString("(.+?)") { Regex.escape(it) } + "$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)) to v }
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
        var out = s
        val hit = exact[s] ?: exact[s.lowercase()]
        if (hit != null) out = if (shouting) hit.uppercase() else hit
        else for ((re, value) in templates) {
            val m = re.matchEntire(s) ?: continue
            var filled = value
            for (gap in m.groupValues.drop(1)) filled = filled.replaceFirst("{}", translate(gap.trim()))
            out = if (shouting) filled.uppercase() else filled
            break
        }
        if (cache.size < 4000) cache[s] = out
        return out
    }
}

/** The text in the device language, or unchanged when there is no translation. */
fun tr(s: String): String = I18n.tr(s)

/** Marks a person's own words (a slip title, a transcript): shown as written, never translated. */
fun raw(s: String): String = s
