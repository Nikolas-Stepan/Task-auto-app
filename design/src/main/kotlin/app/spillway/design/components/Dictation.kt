package app.spillway.design.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii
import kotlin.math.max
import kotlin.math.min

enum class DeckState { READY, RECORDING, PROCESSING }

/** "00:42" + tenths, the way a dictation counter reads. */
fun deckTime(ms: Long): Pair<String, String> {
    val s = ms / 1000
    return "%02d:%02d".format(s / 60, s % 60) to ".${(ms % 1000) / 100}"
}

/**
 * The capture instrument: a lit recording lamp, an oversized counter, a live waveform from recent input
 * levels, and two large mechanical keys. Signal yellow marks recording; red is never used here.
 *
 * Purely presentational: the caller owns the recorder and passes state, elapsed time and levels (0..1).
 */
@Composable
fun DictationDeck(
    state: DeckState,
    elapsedMs: Long,
    levels: List<Float>,
    status: String,
    onRecord: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
    engine: String? = null,
    onCancel: (() -> Unit)? = null,
    secondaryKey: (@Composable () -> Unit)? = null,
) {
    val c = Relay.colors
    Column(modifier.fillMaxWidth().background(c.paperRaised, Radii.slip).border(1.dp, c.rule, Radii.slip).padding(Grid.x4)) {
        RecordingLamp(state)
        // Own line, may wrap: beside the lamp it was cut off on phones and at large font sizes.
        if (engine != null) { Spacer(Modifier.height(Grid.x1)); MonoLabel(engine, maxLines = 2) }
        Spacer(Modifier.height(Grid.x4))
        DeckCounter(elapsedMs, state)
        Spacer(Modifier.height(Grid.x3))
        Waveform(levels, state, Modifier.fillMaxWidth().height(88.dp))
        Spacer(Modifier.height(Grid.x3))
        Text(
            status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = Relay.type.bodySmall, color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(Grid.x5))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top) {
            Box(Modifier.width(88.dp), contentAlignment = Alignment.Center) {
                if (onCancel != null && state != DeckState.READY) TransportKey(RelayIcons.Close, "Discard", onCancel, size = 64.dp, fill = Color.Transparent, ink = c.ink, ring = c.edge)
            }
            when (state) {
                DeckState.READY -> TransportKey(RelayIcons.Record, "Record", onRecord, size = 96.dp, fill = c.signal, ink = c.onSignal, ring = c.ink)
                DeckState.RECORDING -> TransportKey(RelayIcons.Stop, "Stop", onStop, size = 96.dp, fill = c.ink, ink = c.paper, ring = c.ink)
                DeckState.PROCESSING -> TransportKey(RelayIcons.Stop, "Working", {}, size = 96.dp, fill = c.paperSunken, ink = c.inkMuted, ring = c.rule, enabled = false)
            }
            Box(Modifier.width(88.dp))
        }
        // Full width under the keys: in the 88 dp side slot its label wrapped to "Typ e …".
        if (secondaryKey != null && (onCancel == null || state == DeckState.READY)) {
            Spacer(Modifier.height(Grid.x4))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { secondaryKey() }
        }
    }
}

/** The lamp: lit (signal) while recording, hollow when ready, half when processing. */
@Composable
fun RecordingLamp(state: DeckState, modifier: Modifier = Modifier) {
    val c = Relay.colors
    val pulse = if (state == DeckState.RECORDING && !Relay.motion.reduced) {
        val t = rememberInfiniteTransition(label = "lamp")
        val a by t.animateFloat(1f, 0.45f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "lamp")
        a
    } else 1f
    val (word, spoken) = when (state) {
        DeckState.READY -> "Ready" to "Ready to record"
        DeckState.RECORDING -> "Recording" to "Recording"
        DeckState.PROCESSING -> "Processing" to "Processing the recording"
    }
    Row(modifier.semantics(mergeDescendants = true) { stateDescription = spoken; liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(14.dp)) {
            val r = size.minDimension / 2
            when (state) {
                DeckState.RECORDING -> { drawCircle(c.signal.copy(alpha = pulse), r); drawCircle(c.ink, r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx())) }
                DeckState.READY -> drawCircle(c.ink, r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                DeckState.PROCESSING -> {
                    drawArc(c.ink, 90f, 180f, true)
                    drawCircle(c.ink, r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                }
            }
        }
        Spacer(Modifier.width(Grid.x2))
        MonoLabel(word, color = c.ink)
    }
}

/** The oversized counter. Shrinks only if the font scale would push it off the deck. */
@Composable
fun DeckCounter(elapsedMs: Long, state: DeckState, modifier: Modifier = Modifier) {
    val (main, tenths) = deckTime(elapsedMs)
    val base = Relay.type.timer
    BoxWithConstraints(modifier.fillMaxWidth().semantics(mergeDescendants = true) { contentDescription = "Elapsed ${elapsedMs / 1000} seconds" }) {
        val density = LocalDensity.current
        // Plex Mono advance ≈ 0.6 em; "00:00.0" is 7 glyphs (tenths at 45%).
        val fitPx = with(density) { maxWidth.toPx() } / (5.9f * 0.6f)
        val wantPx = with(density) { base.fontSize.toPx() }
        val sizeSp = with(density) { min(wantPx, fitPx).toSp() }
        Row(verticalAlignment = Alignment.Bottom) {
            Text(main, style = base.copy(fontSize = sizeSp, lineHeight = sizeSp), color = if (state == DeckState.READY) Relay.colors.inkMuted else Relay.colors.ink, maxLines = 1, softWrap = false)
            Text(tenths, Modifier.padding(bottom = (sizeSp.value * 0.12f).dp), style = base.copy(fontSize = sizeSp * 0.45f, lineHeight = sizeSp * 0.45f), color = Relay.colors.inkMuted, maxLines = 1, softWrap = false)
        }
    }
}

/**
 * Bars for the most recent input levels, newest on the right, mirrored about a centre rule. When not
 * recording, a dotted centre rule shows the idle line.
 */
@Composable
fun Waveform(levels: List<Float>, state: DeckState, modifier: Modifier = Modifier) {
    val c = Relay.colors
    Canvas(modifier.background(c.paper).semantics { contentDescription = if (state == DeckState.RECORDING) "Input level" else "" }) {
        val mid = size.height / 2
        val bar = 3.dp.toPx(); val gap = 2.dp.toPx()
        val n = max(1, (size.width / (bar + gap)).toInt())
        drawLine(c.rule, Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx(), pathEffect = if (state == DeckState.RECORDING) null else PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
        val recent = levels.takeLast(n)
        val color = if (state == DeckState.RECORDING) c.ink else c.inkMuted
        recent.forEachIndexed { i, l ->
            val x = size.width - (recent.size - i) * (bar + gap)
            val h = (l.coerceIn(0f, 1f) * (size.height - 4.dp.toPx())).coerceAtLeast(1.dp.toPx())
            drawRect(color, Offset(x, mid - h / 2), androidx.compose.ui.geometry.Size(bar, h))
        }
    }
}

/** A large round mechanical key with a mono caption underneath. */
@Composable
fun TransportKey(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 96.dp,
    fill: Color,
    ink: Color,
    ring: Color,
    enabled: Boolean = true,
) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(size).clip(CircleShape).background(fill).border(2.dp, ring, CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(size * 0.34f).alpha(if (enabled) 1f else 0.6f), tint = ink)
        }
        Spacer(Modifier.height(Grid.x2))
        MonoLabel(label, color = Relay.colors.ink)
    }
}

