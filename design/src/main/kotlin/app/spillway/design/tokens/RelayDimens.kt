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

/** Restrained radii: slips are paper, not pills. */
object Radii {
    val none = RoundedCornerShape(0.dp)
    val slip = RoundedCornerShape(2.dp)
    val control = RoundedCornerShape(4.dp)
}

val RelayShapes = Shapes(
    extraSmall = RoundedCornerShape(2.dp),
    small = RoundedCornerShape(2.dp),
    medium = RoundedCornerShape(4.dp),
    large = RoundedCornerShape(4.dp),
    extraLarge = RoundedCornerShape(4.dp),
)
