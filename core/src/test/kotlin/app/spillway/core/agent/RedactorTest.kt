package app.spillway.core.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RedactorTest {
    @Test fun `keys, bearer tokens, cards and redemption codes are removed`() {
        val s = Redactor.redact("key sk-ant-api03-AAAAAAAAAAAAAAAAAAAA, xai-BBBBBBBBBBBBBBBBBBBB, Authorization: Bearer abc.def, card 4111-1111-1111-1111, redemption code: X7KQ-PL2M-99ZT")
        listOf("sk-ant", "xai-B", "abc.def", "4111", "X7KQ").forEach { assertFalse(it in s, "$it leaked: $s") }
        assertTrue("[REDACTED CARD]" in s)
    }
    @Test fun `ordinary numbers are kept`() {
        assertEquals("Call +421 900 111 222 about order 1234567890123", Redactor.redact("Call +421 900 111 222 about order 1234567890123"))
    }
}
