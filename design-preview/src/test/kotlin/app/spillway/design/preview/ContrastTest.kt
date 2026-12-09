package app.spillway.design.preview

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.spillway.design.components.refNumber
import app.spillway.design.tokens.RelayColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** WCAG 2.2 contrast checks for every text/background pair the components actually use. */
class ContrastTest {
    private fun ratio(a: Color, b: Color): Double {
        val (hi, lo) = listOf(a.luminance().toDouble(), b.luminance().toDouble()).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private val themes = listOf(
        "light" to RelayColors.Light,
        "dark" to RelayColors.Dark,
        "light-hc" to RelayColors.highContrast(RelayColors.Light),
        "dark-hc" to RelayColors.highContrast(RelayColors.Dark),
    )

    @Test fun `body and status text reach 4_5 to 1 on every paper surface`() {
        for ((name, c) in themes) for ((surfaceName, surface) in listOf("paper" to c.paper, "raised" to c.paperRaised)) {
            for ((role, fg) in listOf("ink" to c.ink, "inkMuted" to c.inkMuted, "completion" to c.completion, "delegation" to c.delegation, "exception" to c.exception)) {
                val r = ratio(fg, surface)
                assertTrue(r >= 4.5, "$name: $role on $surfaceName is %.2f:1".format(r))
            }
        }
    }

    @Test fun `sunken surfaces carry ink text`() {
        for ((name, c) in themes) for ((role, fg) in listOf("ink" to c.ink, "inkMuted" to c.inkMuted)) {
            val r = ratio(fg, c.paperSunken)
            assertTrue(r >= 4.5, "$name: $role on sunken is %.2f:1".format(r))
        }
    }

    @Test fun `text on filled controls reaches 4_5 to 1`() {
        for ((name, c) in themes) {
            val pairs = listOf(
                "onSignal/signal" to ratio(c.onSignal, c.signal),
                "paper/ink (primary button)" to ratio(c.paper, c.ink),
                "onStatus/completion" to ratio(c.onStatus, c.completion),
                "onStatus/delegation" to ratio(c.onStatus, c.delegation),
                "onStatus/exception" to ratio(c.onStatus, c.exception),
            )
            for ((label, r) in pairs) assertTrue(r >= 4.5, "$name: $label is %.2f:1".format(r))
        }
    }

    @Test fun `interactive boundaries reach 3 to 1`() {
        for ((name, c) in themes) for (bg in listOf(c.paper, c.paperRaised)) {
            val r = ratio(c.edge, bg)
            assertTrue(r >= 3.0, "$name: edge is %.2f:1".format(r))
        }
    }

    @Test fun `signal is never used as text on paper - it is a fill`() {
        // Documented rule: in light mode yellow on paper is ~1.6:1, so components must only use it as a fill.
        assertTrue(ratio(RelayColors.Light.signal, RelayColors.Light.paper) < 3.0)
        assertTrue(ratio(RelayColors.Light.onSignal, RelayColors.Light.signal) >= 7.0)
    }

    @Test fun `the brief's palette is used verbatim in light mode`() {
        val c = RelayColors.Light
        assertEquals(Color(0xFFF2EFE6), c.paper)
        assertEquals(Color(0xFF222521), c.ink)
        assertEquals(Color(0xFFEDB735), c.signal)
        assertEquals(Color(0xFF38684C), c.completion)
        assertEquals(Color(0xFF2956A3), c.delegation)
        assertEquals(Color(0xFFB84639), c.exception)
    }

    @Test fun `reference numbers are stable and shaped`() {
        val a = refNumber('D', "occurrence-123")
        assertEquals(a, refNumber('D', "occurrence-123"))
        assertTrue(Regex("D-[0-9A-F]{4}-[0-9A-F]{2}").matches(a), a)
        assertTrue(a != refNumber('D', "occurrence-124"))
    }
}
