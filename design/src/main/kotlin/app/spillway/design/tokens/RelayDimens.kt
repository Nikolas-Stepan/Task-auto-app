package app.spillway.design.tokens

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** A 4dp grid. Layout uses these steps only. */
object Grid {
    val x1 = 4.dp
    val x2 = 8.dp
    val x3 = 12.dp
    val x4 = 16.dp
    val x5 = 20.dp
    val x6 = 24.dp
    val x8 = 32.dp
    val x10 = 40.dp
    val x12 = 48.dp
    val x16 = 64.dp

    /** Screen gutter. */
    val gutter = 16.dp
    val hairline = 1.dp

    /** Minimum interactive size (WCAG 2.5.8 / Android guidance). */
    val touch = 48.dp
}

/** Soft corners: slips are cards that sit above the page. `tag` is for small marks (status tags, stamps). */
object Radii {
    val none = RoundedCornerShape(0.dp)
    val slip = RoundedCornerShape(20.dp)
    val control = RoundedCornerShape(14.dp)
    val tag = RoundedCornerShape(7.dp)
}

val RelayShapes = Shapes(
    extraSmall = RoundedCornerShape(7.dp),
    small = RoundedCornerShape(7.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(20.dp),
)
