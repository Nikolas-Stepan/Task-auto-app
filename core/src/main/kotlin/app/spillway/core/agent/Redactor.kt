package app.spillway.core.agent

/** Removes secrets that should never reach a cloud prompt or a log line. */
object Redactor {
    private val apiKey = Regex("\\b(sk-(?:ant-)?[A-Za-z0-9_-]{16,}|xai-[A-Za-z0-9]{16,}|AIza[0-9A-Za-z_-]{20,}|gh[pousr]_[A-Za-z0-9]{20,})\\b")
    private val cardCandidate = Regex("\\b(?:\\d[ -]?){13,19}\\b")
    private val redemptionCode = Regex("(?i)\\b(redemption|gift ?card|voucher|claim|pin)\\s*(code|pin|number)?\\s*[:#]?\\s*([A-Z0-9]{4,}(?:[- ][A-Z0-9]{3,}){1,5}|[A-Z0-9]{10,})\\b")
    private val bearer = Regex("(?i)(authorization:\\s*bearer\\s+)[^\\s]+")

    fun redact(text: String): String {
        var t = apiKey.replace(text, "[REDACTED KEY]")
        t = bearer.replace(t) { it.groupValues[1] + "[REDACTED]" }
        t = cardCandidate.replace(t) { m -> if (luhn(m.value.filter(Char::isDigit))) "[REDACTED CARD]" else m.value }
        t = redemptionCode.replace(t) { m -> m.value.removeSuffix(m.groupValues[3]) + "[REDACTED CODE]" }
        return t
    }

    fun luhn(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        digits.reversed().forEachIndexed { i, c ->
            var d = c - '0'
            if (i % 2 == 1) { d *= 2; if (d > 9) d -= 9 }
            sum += d
        }
        return sum % 10 == 0
    }
}
