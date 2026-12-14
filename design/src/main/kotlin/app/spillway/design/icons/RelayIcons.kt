package app.spillway.design.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Relay's geometric icon set: 24-unit grid, 2-unit strokes, square caps, mitred joins – drawn like
 * labels on instrument panels, not friendly blobs. Icons are tinted by the caller (Icon(tint = …)).
 */
object RelayIcons {
    val Search by lazy {
        icon("Search") {
            stroke { circle(10f, 10f, 6.5f); moveTo(15f, 15f); lineTo(21f, 21f) }
        }
    }

    val Mic by lazy {
        icon("Mic") {
            stroke { moveTo(9f, 6f); arcToRelative(3f, 3f, 0f, false, true, 6f, 0f); verticalLineTo(12f); arcToRelative(3f, 3f, 0f, false, true, -6f, 0f); close() }
            stroke { moveTo(5.5f, 11f); arcToRelative(6.5f, 6.5f, 0f, false, false, 13f, 0f); moveTo(12f, 17.5f); verticalLineTo(21f); moveTo(8.5f, 21f); horizontalLineTo(15.5f) }
        }
    }
    val Stop by lazy { icon("Stop") { fill { moveTo(6f, 6f); horizontalLineTo(18f); verticalLineTo(18f); horizontalLineTo(6f); close() } } }
    val Record by lazy { icon("Record") { fill { circle(12f, 12f, 6.5f) } } }
    val Play by lazy { icon("Play") { fill { moveTo(7f, 4.5f); lineTo(19.5f, 12f); lineTo(7f, 19.5f); close() } } }

    /** Desk: an in-tray with stacked paper. */
    val Desk by lazy {
        icon("Desk") {
            stroke { moveTo(3f, 13f); horizontalLineTo(8f); lineTo(9.5f, 16f); horizontalLineTo(14.5f); lineTo(16f, 13f); horizontalLineTo(21f); verticalLineTo(20f); horizontalLineTo(3f); close() }
            stroke { moveTo(6f, 9f); horizontalLineTo(18f); moveTo(8f, 5f); horizontalLineTo(16f) }
        }
    }
    /** Schedule: a calendar leaf. */
    val Schedule by lazy {
        icon("Schedule") {
            stroke { moveTo(3f, 5f); horizontalLineTo(21f); verticalLineTo(21f); horizontalLineTo(3f); close(); moveTo(3f, 10f); horizontalLineTo(21f); moveTo(8f, 2.5f); verticalLineTo(6.5f); moveTo(16f, 2.5f); verticalLineTo(6.5f) }
            fill { moveTo(13f, 14f); horizontalLineTo(17f); verticalLineTo(18f); horizontalLineTo(13f); close() }
        }
    }
    /** Dispatch: a slip leaving through a slot. */
    val Dispatch by lazy {
        icon("Dispatch") {
            stroke { moveTo(2.5f, 12f); horizontalLineTo(16f); moveTo(11f, 7f); lineTo(16f, 12f); lineTo(11f, 17f); moveTo(20.5f, 4f); verticalLineTo(20f) }
        }
    }
    /** Archive: a drawer. */
    val Archive by lazy {
        icon("Archive") {
            stroke { moveTo(3f, 4f); horizontalLineTo(21f); verticalLineTo(8f); horizontalLineTo(3f); close(); moveTo(4.5f, 8f); verticalLineTo(20f); horizontalLineTo(19.5f); verticalLineTo(8f); moveTo(9.5f, 12f); horizontalLineTo(14.5f) }
        }
    }
    val Check by lazy { icon("Check") { stroke { moveTo(4.5f, 12.5f); lineTo(9.5f, 17.5f); lineTo(19.5f, 6.5f) } } }
    /** Defer: back into the queue. */
    val Defer by lazy {
        icon("Defer") {
            stroke { moveTo(9f, 3f); lineTo(5f, 7f); lineTo(9f, 11f); moveTo(5f, 7f); horizontalLineTo(15f); arcToRelative(5f, 5f, 0f, false, true, 0f, 10f); horizontalLineTo(8f) }
        }
    }
    /** Skip ahead: two chevrons to a bar. */
    val SkipAhead by lazy {
        icon("SkipAhead") { stroke { moveTo(4f, 6f); lineTo(10f, 12f); lineTo(4f, 18f); moveTo(11f, 6f); lineTo(17f, 12f); lineTo(11f, 18f); moveTo(20.5f, 5f); verticalLineTo(19f) } }
    }
    /** Forward to the AI. */
    val Forward by lazy {
        icon("Forward") { stroke { moveTo(3f, 11f); lineTo(21f, 3.5f); lineTo(14f, 21f); lineTo(11f, 13f); close(); moveTo(11f, 13f); lineTo(21f, 3.5f) } }
    }
    val Settings by lazy {
        icon("Settings") {
            stroke { moveTo(3f, 6f); horizontalLineTo(21f); moveTo(3f, 12f); horizontalLineTo(21f); moveTo(3f, 18f); horizontalLineTo(21f) }
            fill {
                moveTo(7f, 3.5f); horizontalLineTo(11f); verticalLineTo(8.5f); horizontalLineTo(7f); close()
                moveTo(14f, 9.5f); horizontalLineTo(18f); verticalLineTo(14.5f); horizontalLineTo(14f); close()
                moveTo(5f, 15.5f); horizontalLineTo(9f); verticalLineTo(20.5f); horizontalLineTo(5f); close()
            }
        }
    }
    val Close by lazy { icon("Close") { stroke { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f) } } }
    val Back by lazy { icon("Back") { stroke { moveTo(20f, 12f); horizontalLineTo(5f); moveTo(11f, 6f); lineTo(5f, 12f); lineTo(11f, 18f) } } }
    val Plus by lazy { icon("Plus") { stroke { moveTo(12f, 5f); verticalLineTo(19f); moveTo(5f, 12f); horizontalLineTo(19f) } } }
    val Lock by lazy {
        icon("Lock") { stroke { moveTo(5f, 11f); horizontalLineTo(19f); verticalLineTo(20.5f); horizontalLineTo(5f); close(); moveTo(8f, 11f); verticalLineTo(8f); arcToRelative(4f, 4f, 0f, false, true, 8f, 0f); verticalLineTo(11f); moveTo(12f, 14.5f); verticalLineTo(17f) } }
    }
    val Alert by lazy {
        icon("Alert") {
            stroke { moveTo(12f, 3f); lineTo(21.5f, 20f); horizontalLineTo(2.5f); close(); moveTo(12f, 9f); verticalLineTo(13.5f) }
            fill { moveTo(11f, 15.5f); horizontalLineTo(13f); verticalLineTo(17.5f); horizontalLineTo(11f); close() }
        }
    }
    /** Standing order (recurrence). */
    val Repeat by lazy {
        icon("Repeat") {
            stroke {
                moveTo(4f, 11f); verticalLineTo(9f); arcToRelative(3f, 3f, 0f, false, true, 3f, -3f); horizontalLineTo(19f); moveTo(16f, 3f); lineTo(19f, 6f); lineTo(16f, 9f)
                moveTo(20f, 13f); verticalLineTo(15f); arcToRelative(3f, 3f, 0f, false, true, -3f, 3f); horizontalLineTo(5f); moveTo(8f, 15f); lineTo(5f, 18f); lineTo(8f, 21f)
            }
        }
    }
    /** Redelivery notice (reminder). */
    val Bell by lazy {
        icon("Bell") { stroke { moveTo(6f, 17f); verticalLineTo(11f); arcToRelative(6f, 6f, 0f, false, true, 12f, 0f); verticalLineTo(17f); moveTo(3.5f, 17f); horizontalLineTo(20.5f); moveTo(10f, 20.5f); horizontalLineTo(14f) } }
    }
    val Edit by lazy { icon("Edit") { stroke { moveTo(4f, 20f); verticalLineTo(16f); lineTo(15.5f, 4.5f); lineTo(19.5f, 8.5f); lineTo(8f, 20f); close(); moveTo(12.5f, 7.5f); lineTo(16.5f, 11.5f) } } }
    val Receipt by lazy {
        icon("Receipt") { stroke { moveTo(6f, 3f); horizontalLineTo(18f); verticalLineTo(21f); lineTo(15f, 19f); lineTo(12f, 21f); lineTo(9f, 19f); lineTo(6f, 21f); close(); moveTo(9f, 8f); horizontalLineTo(15f); moveTo(9f, 12f); horizontalLineTo(15f) } }
    }
    val Transcript by lazy { icon("Transcript") { stroke { moveTo(4f, 6f); horizontalLineTo(20f); moveTo(4f, 10f); horizontalLineTo(20f); moveTo(4f, 14f); horizontalLineTo(20f); moveTo(4f, 18f); horizontalLineTo(13f) } } }
    val Keyboard by lazy {
        icon("Keyboard") {
            stroke { moveTo(2.5f, 6f); horizontalLineTo(21.5f); verticalLineTo(18f); horizontalLineTo(2.5f); close(); moveTo(7f, 14.5f); horizontalLineTo(17f) }
            fill { for (x in listOf(5.5f, 9.5f, 13.5f, 17.5f)) { moveTo(x - 1f, 8.5f); horizontalLineTo(x + 1f); verticalLineTo(10.5f); horizontalLineTo(x - 1f); close() } }
        }
    }
    val More by lazy { icon("More") { fill { circle(5f, 12f, 1.75f); circle(12f, 12f, 1.75f); circle(19f, 12f, 1.75f) } } }
    val Clock by lazy { icon("Clock") { stroke { circle(12f, 12f, 9f); moveTo(12f, 7f); verticalLineTo(12f); lineTo(15.5f, 14f) } } }
    val Person by lazy { icon("Person") { stroke { circle(12f, 8f, 4f); moveTo(4f, 21f); arcToRelative(8f, 7f, 0f, false, true, 16f, 0f) } } }
    val Info by lazy {
        icon("Info") {
            stroke { circle(12f, 12f, 9f); moveTo(12f, 11f); verticalLineTo(17f) }
            fill { moveTo(11f, 7f); horizontalLineTo(13f); verticalLineTo(9f); horizontalLineTo(11f); close() }
        }
    }
}

private class IconScope(val builder: ImageVector.Builder) {
    fun stroke(block: PathBuilder.() -> Unit) {
        builder.path(
            fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Square, strokeLineJoin = StrokeJoin.Miter, pathBuilder = block,
        )
    }
    fun fill(block: PathBuilder.() -> Unit) {
        builder.path(fill = SolidColor(Color.Black), pathBuilder = block)
    }
}

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcToRelative(r, r, 0f, true, true, 2 * r, 0f)
    arcToRelative(r, r, 0f, true, true, -2 * r, 0f)
    close()
}

private fun icon(name: String, block: IconScope.() -> Unit): ImageVector {
    val b = ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
    IconScope(b).block()
    return b.build()
}
