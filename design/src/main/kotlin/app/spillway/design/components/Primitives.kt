package app.spillway.design.components

import app.spillway.design.tr
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii

/**
 * What a piece of status means. Every tone also has a distinct glyph shape, so meaning never rests on
 * colour alone.
 */
enum class Tone { NEUTRAL, SIGNAL, COMPLETION, DELEGATION, EXCEPTION, DEFERRED }

/** Colour for text/lines in this tone on paper. Signal is a fill colour, so its text reads in ink. */
@Composable
@ReadOnlyComposable
fun Tone.ink(): Color = when (this) {
    Tone.NEUTRAL, Tone.SIGNAL -> Relay.colors.ink
    Tone.DEFERRED -> Relay.colors.inkMuted
    Tone.COMPLETION -> Relay.colors.completion
    Tone.DELEGATION -> Relay.colors.delegation
    Tone.EXCEPTION -> Relay.colors.exception
}

/** Colour for marks, bars and fills in this tone. */
@Composable
@ReadOnlyComposable
fun Tone.mark(): Color = when (this) {
    Tone.SIGNAL -> Relay.colors.signal
    else -> ink()
}

/** A 1dp separator. */
@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = Relay.colors.rule) {
    Box(modifier.fillMaxWidth().height(Grid.hairline).background(color))
}

/**
 * The tear line between a slip and its stub: a dashed rule with punched half-holes at each edge.
 * [notch] should be the colour behind the slip so the holes read as cut-outs.
 */
@Composable
fun Perforation(modifier: Modifier = Modifier, notch: Color = Relay.colors.paper, line: Color = Relay.colors.rule) {
    Canvas(modifier.fillMaxWidth().height(12.dp)) {
        val y = size.height / 2
        val r = 5.dp.toPx()
        drawLine(
            line, Offset(r * 2, y), Offset(size.width - r * 2, y), strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
        )
        // Punched half-holes: filled with the background, rimmed so they read as cut-outs.
        drawCircle(notch, r, Offset(0f, y))
        drawCircle(notch, r, Offset(size.width, y))
        drawArc(line, -90f, 180f, false, Offset(-r, y - r), Size(2 * r, 2 * r), style = Stroke(1.dp.toPx()))
        drawArc(line, 90f, 180f, false, Offset(size.width - r, y - r), Size(2 * r, 2 * r), style = Stroke(1.dp.toPx()))
    }
}

/** Uppercase monospaced label: field names, section names, reference numbers. */
@Composable
fun MonoLabel(text: String, modifier: Modifier = Modifier, color: Color = Relay.colors.inkMuted, maxLines: Int = 1) {
    Text(tr(text.uppercase()), modifier, style = Relay.type.monoLabel, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** Monospaced metadata line (timestamps, engine names, token counts). */
@Composable
fun MonoText(text: String, modifier: Modifier = Modifier, color: Color = Relay.colors.inkMuted, maxLines: Int = Int.MAX_VALUE) {
    Text(tr(text), modifier, style = Relay.type.mono, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/**
 * A deterministic, human-readable reference for any id, e.g. "D-4F2A-91". Same id → same reference,
 * so a slip, its notification and its receipt all carry the same number.
 */
fun refNumber(prefix: Char, id: String): String {
    var h = 0x811C9DC5.toInt()
    for (c in id) { h = (h xor c.code) * 0x01000193 }
    val hex = (h.toLong() and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0')
    return "$prefix-${hex.substring(0, 4)}-${hex.substring(4, 6)}"
}

/** Section header: mono name, optional count, then a rule to the edge. Marked as a heading for TalkBack. */
@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, count: Int? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().padding(top = Grid.x6, bottom = Grid.x2).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonoLabel(if (count != null) "$title · $count" else title, color = Relay.colors.ink)
        Spacer(Modifier.width(Grid.x3))
        Hairline(Modifier.weight(1f), Relay.colors.rule)
        if (trailing != null) { Spacer(Modifier.width(Grid.x2)); trailing() }
    }
}

/** The glyph that accompanies a tone. */
@Composable
fun ToneGlyph(tone: Tone, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    val c = tone.mark()
    val ink = Relay.colors.ink
    Canvas(modifier.size(size)) { drawToneGlyph(tone, c, ink) }
}

internal fun DrawScope.drawToneGlyph(tone: Tone, c: Color, outline: Color) {
    val s = size.minDimension
    val sw = (s / 6f).coerceAtLeast(1.5f)
    when (tone) {
        Tone.NEUTRAL -> drawRect(c, style = Stroke(sw), topLeft = Offset(sw / 2, sw / 2), size = Size(s - sw, s - sw))
        Tone.SIGNAL -> { drawCircle(c, s / 2); drawCircle(outline, s / 2 - sw / 2, style = Stroke(sw / 1.5f)) }
        Tone.COMPLETION -> drawRect(c)
        Tone.DELEGATION -> drawPath(Path().apply { moveTo(0f, 0f); lineTo(s, s / 2); lineTo(0f, s); close() }, c)
        Tone.EXCEPTION -> drawPath(Path().apply { moveTo(s / 2, 0f); lineTo(s, s); lineTo(0f, s); close() }, c)
        Tone.DEFERRED -> drawCircle(c, s / 2 - sw / 2, style = Stroke(sw))
    }
}

/**
 * A small status tag: glyph + mono word. Signal tags are filled yellow with ink text; other tones are
 * outlined in their colour.
 */
@Composable
fun StatusTag(text: String, tone: Tone, modifier: Modifier = Modifier) {
    val filled = tone == Tone.SIGNAL
    Row(
        modifier
            .then(if (filled) Modifier.background(Relay.colors.signal, Radii.slip) else Modifier.border(1.dp, tone.ink(), Radii.slip))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToneGlyph(if (filled) Tone.NEUTRAL else tone, size = 8.dp)
        Spacer(Modifier.width(5.dp))
        MonoLabel(text, color = if (filled) Relay.colors.onSignal else tone.ink())
    }
}

/** A notice block with a tone bar on the leading edge. Use for engine notes, blockers, permission hints. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, tone: Tone = Tone.NEUTRAL, title: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(Radii.control).background(Relay.colors.paperRaised).border(1.dp, Relay.colors.rule, Radii.control)) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(tone.mark()))
        Column(Modifier.padding(Grid.x3).weight(1f), verticalArrangement = Arrangement.spacedBy(Grid.x1)) {
            if (title != null) Row(verticalAlignment = Alignment.CenterVertically) {
                ToneGlyph(tone, size = 9.dp); Spacer(Modifier.width(Grid.x2)); MonoLabel(title, color = tone.ink())
            }
            Text(tr(text), style = Relay.type.bodySmall, color = Relay.colors.ink)
            if (action != null) action()
        }
    }
}

/** A line of evidence: a drawn check (the mono face has no ✓ glyph) and the text. */
@Composable
fun EvidenceLine(text: String, modifier: Modifier = Modifier, color: Color = Relay.colors.ink) {
    Row(modifier, verticalAlignment = Alignment.Top) {
        Icon(RelayIcons.Check, null, Modifier.padding(top = 2.dp).size(13.dp), tint = color)
        Spacer(Modifier.width(Grid.x2))
        MonoText(text, color = color)
    }
}

/** An empty slip outline with a short, plain sentence. Never scolds. */
@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, icon: ImageVector = RelayIcons.Desk, action: (@Composable () -> Unit)? = null) {
    val rule = Relay.colors.edge
    Column(
        modifier.fillMaxWidth()
            .drawBehind {
                drawRect(rule, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
            }
            .padding(Grid.x6),
        verticalArrangement = Arrangement.spacedBy(Grid.x2),
    ) {
        Icon(icon, null, Modifier.size(28.dp), tint = Relay.colors.inkMuted)
        Text(tr(title), style = Relay.type.title, color = Relay.colors.ink)
        Text(tr(body), style = Relay.type.bodySmall, color = Relay.colors.inkMuted)
        if (action != null) Box(Modifier.padding(top = Grid.x2)) { action() }
    }
}
