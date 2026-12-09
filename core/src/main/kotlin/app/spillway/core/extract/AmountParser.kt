package app.spillway.core.extract

import app.spillway.core.model.Money

data class AmountMatch(val quantity: Int?, val unit: Money, val span: Span, val item: String?)

/** Finds explicit money amounts ("€20", "20 euros", "two $15 gift cards"). Never guesses a currency. */
object AmountParser {
    private val symbols = mapOf("€" to "EUR", "$" to "USD", "£" to "GBP", "kč" to "CZK", "zł" to "PLN", "chf" to "CHF")
    private val words = mapOf(
        "euro" to "EUR", "euros" to "EUR", "eur" to "EUR", "dollar" to "USD", "dollars" to "USD", "usd" to "USD",
        "pound" to "GBP", "pounds" to "GBP", "gbp" to "GBP", "crowns" to "CZK", "czk" to "CZK", "koruna" to "CZK",
        "zloty" to "PLN", "pln" to "PLN", "francs" to "CHF",
    )
    private val qtyWords = mapOf(
        "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6,
        "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "a couple of" to 2, "couple of" to 2,
    )
    private val qty = "(?:(\\d{1,3})|(" + qtyWords.keys.sortedByDescending { it.length }.joinToString("|") + "))\\s+(?:x\\s+)?"
    private val num = "(\\d+(?:[.,]\\d{1,2})?)"
    private val sym = "(€|\\$|£)"
    private val word = "(" + words.keys.sortedByDescending { it.length }.joinToString("|") + ")"

    private val reSymbolFirst = Regex("(?:$qty)?$sym\\s?$num(?:\\s+([a-z][a-z -]{0,40}?))?(?=$|[,.;—–-]|\\s(?:one|for|from|at|and|to|by|this|today|tomorrow)\\b)", RegexOption.IGNORE_CASE)
    private val reWordAfter = Regex("(?:$qty)?$num\\s?$word\\b(?:\\s+(?:worth of\\s+)?([a-z][a-z -]{0,40}?))?(?=$|[,.;—–-]|\\s(?:one|for|from|at|and|to|by|this|today|tomorrow)\\b)", RegexOption.IGNORE_CASE)

    fun find(text: String): AmountMatch? {
        reSymbolFirst.find(text)?.let { m ->
            val q = m.groupValues[1].toIntOrNull() ?: qtyWords[m.groupValues[2].lowercase()]
            val cur = symbols.getValue(m.groupValues[3])
            return AmountMatch(q, Money(minor(m.groupValues[4]), cur), span(text, m), m.groupValues[5].trim().ifEmpty { null })
        }
        reWordAfter.find(text)?.let { m ->
            val q = m.groupValues[1].toIntOrNull() ?: qtyWords[m.groupValues[2].lowercase()]
            val cur = words.getValue(m.groupValues[4].lowercase())
            return AmountMatch(q, Money(minor(m.groupValues[3]), cur), span(text, m), m.groupValues[5].trim().ifEmpty { null })
        }
        return null
    }

    private fun span(text: String, m: MatchResult) = Span(m.range.first, m.range.last + 1, text.substring(m.range.first, m.range.last + 1))

    private fun minor(s: String): Long {
        val norm = s.replace(',', '.')
        val parts = norm.split('.')
        val whole = parts[0].toLong()
        val frac = parts.getOrNull(1)?.padEnd(2, '0')?.take(2)?.toLong() ?: 0
        return whole * 100 + frac
    }
}
