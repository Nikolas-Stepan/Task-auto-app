package app.spillway.design.components

import app.spillway.design.raw
import app.spillway.design.tr
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii

/**
 * States of a tracking event. VERIFIED is the only green node and must only be used when the app holds
 * evidence (a returned event id, a sent-message confirmation, the user's explicit confirmation).
 * A claim by the model without evidence is UNVERIFIED.
 */
enum class TrackState(val word: String) {
    DONE("Done"),
    CURRENT("In progress"),
    AWAITING_YOU("Needs you"),
    BLOCKED("Blocked"),
    FAILED("Failed"),
    VERIFIED("Verified"),
    UNVERIFIED("Not verified"),
    NOTE("Note"),
    YOU("You"),
}

data class TrackEvent(
    val time: String,
    val title: String,
    val state: TrackState,
    val detail: String? = null,
    val evidence: List<String> = emptyList(),
)

/** A whole timeline in a Column. Inside a LazyColumn, emit [TrackRow]s instead. */
@Composable
fun TrackingTimeline(events: List<TrackEvent>, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        events.forEachIndexed { i, e -> TrackRow(e, first = i == 0, last = i == events.lastIndex) }
    }
}

/**
 * One event: mono time, a node on a vertical spine, title, optional detail and evidence lines.
 * The spine is solid through completed history and dashed after the current event.
 */
@Composable
fun TrackRow(event: TrackEvent, first: Boolean, last: Boolean, modifier: Modifier = Modifier) {
    val c = Relay.colors
    val pulse = if (event.state == TrackState.CURRENT && !Relay.motion.reduced) {
        val t = rememberInfiniteTransition(label = "node")
        val a by t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "node")
        a
    } else 1f
    Row(
        modifier.fillMaxWidth().height(IntrinsicSize.Min)
            .semantics(mergeDescendants = true) { contentDescription = tr("${event.state.word}. ${event.title}. ${event.detail.orEmpty()} ${event.time}" )},
    ) {
        MonoText(event.time, Modifier.width(52.dp).padding(top = 2.dp), maxLines = 1)
        Box(Modifier.width(28.dp).fillMaxHeight()) {
            Canvas(Modifier.fillMaxHeight().width(28.dp)) {
                val x = size.width / 2
                val nodeY = 10.dp.toPx()
                val sw = 1.5.dp.toPx()
                if (!first) drawLine(c.edge, Offset(x, 0f), Offset(x, nodeY), sw)
                if (!last) drawLine(
                    c.edge, Offset(x, nodeY), Offset(x, size.height), sw,
                    pathEffect = if (event.state == TrackState.CURRENT || event.state == TrackState.AWAITING_YOU) PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())) else null,
                )
                val r = 6.dp.toPx()
                val tl = Offset(x - r, nodeY - r); val sz = Size(2 * r, 2 * r)
                // Paper behind each node so the spine doesn't show through hollow ones.
                drawRect(c.paper, tl, sz)
                when (event.state) {
                    TrackState.DONE -> drawRect(c.ink, tl, sz)
                    TrackState.YOU -> drawCircle(c.ink, r, Offset(x, nodeY))
                    TrackState.NOTE -> drawCircle(c.inkMuted, r - sw / 2, Offset(x, nodeY), style = Stroke(sw))
                    TrackState.CURRENT -> { drawCircle(c.delegation.copy(alpha = pulse), r, Offset(x, nodeY)); drawCircle(c.delegation, r + 3.dp.toPx(), Offset(x, nodeY), style = Stroke(sw)) }
                    TrackState.AWAITING_YOU -> { drawRect(c.signal, tl, sz); drawRect(c.ink, tl, sz, style = Stroke(sw)) }
                    TrackState.BLOCKED, TrackState.FAILED -> drawPath(Path().apply { moveTo(x, nodeY - r); lineTo(x + r, nodeY + r); lineTo(x - r, nodeY + r); close() }, c.exception)
                    TrackState.VERIFIED -> {
                        drawRect(c.completion, tl, sz)
                        drawPath(Path().apply { moveTo(x - r * 0.55f, nodeY); lineTo(x - r * 0.1f, nodeY + r * 0.45f); lineTo(x + r * 0.6f, nodeY - r * 0.45f) }, c.onStatus, style = Stroke(sw))
                    }
                    TrackState.UNVERIFIED -> drawRect(c.ink, tl, sz, style = Stroke(sw, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 2.dp.toPx()))))
                }
            }
        }
        Column(Modifier.weight(1f).padding(start = Grid.x2, bottom = if (last) 0.dp else Grid.x4), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLabel(
                    event.state.word,
                    color = when (event.state) {
                        TrackState.BLOCKED, TrackState.FAILED -> c.exception
                        TrackState.VERIFIED -> c.completion
                        TrackState.CURRENT -> c.delegation
                        else -> c.inkMuted
                    },
                )
            }
            Text(tr(event.title), style = Relay.type.body, color = c.ink)
            event.detail?.let { Text(tr(it), style = Relay.type.bodySmall, color = c.inkMuted) }
            event.evidence.forEach { ev -> EvidenceLine(ev) }
        }
    }
}

/**
 * An authorisation slip: the exact action the AI wants to take, field by field, with Approve/Decline.
 * The values shown are the values that will be used; nothing here is editable by the model afterwards.
 */
@Composable
fun AuthorisationSlip(
    title: String,
    fields: List<Pair<String, String>>,
    reason: String,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
    ref: String? = null,
    warning: String? = null,
    busy: Boolean = false,
    approveLabel: String = "Authorise exactly this",
) {
    DispatchSlip(
        kind = "Authorisation slip", ref = ref, tone = Tone.SIGNAL, modifier = modifier,
        status = { StatusTag("Needs you", Tone.SIGNAL) },
        stub = {
            SlipActions {
                RelayButton(approveLabel, onApprove, Modifier.weight(1f), ButtonKind.PRIMARY, RelayIcons.Lock, enabled = !busy)
                RelayButton("Decline", onDecline, kind = ButtonKind.SECONDARY, enabled = !busy)
            }
        },
    ) {
        SlipTitle(title)
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(Grid.x1)) {
                fields.forEach { (k, v) -> FieldRow(k, v, verbatim = true) } // exactly what will be used
            }
        }
        if (warning != null) Notice(warning, tone = Tone.EXCEPTION, title = "Check")
        Text(tr("Why you're asked: $reason"), style = Relay.type.bodySmall, color = Relay.colors.inkMuted)
    }
}

/**
 * The result of forwarded work. Only a verified result is a "confirmation receipt" with a green stamp;
 * an unverified one is drawn with a dashed frame and says so in words.
 */
@Composable
fun ConfirmationReceipt(
    title: String,
    summary: String,
    verified: Boolean,
    evidence: List<String>,
    issued: String,
    modifier: Modifier = Modifier,
    ref: String? = null,
    statusNote: String? = null,
    stamp: Boolean = true,
) {
    val c = Relay.colors
    val frame = if (verified) Modifier.border(1.dp, c.completion, Radii.tag) else Modifier.drawBehind {
        drawRect(c.edge, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))))
    }
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().background(c.paperRaised, Radii.slip).then(frame).padding(Grid.x4), verticalArrangement = Arrangement.spacedBy(Grid.x2)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLabel(if (verified) "Confirmation receipt" else "Result · not verified", Modifier.weight(1f), color = if (verified) c.completion else c.ink)
                if (ref != null) MonoLabel(ref)
            }
            SlipTitle(title)
            if (statusNote != null) MonoText(statusNote.uppercase(), color = c.ink)
            SelectionContainer { Text(raw(summary), style = Relay.type.body, color = c.ink) }
            Hairline()
            if (evidence.isEmpty()) {
                Text(
                    if (verified) "Verified." else "No evidence was returned. Check this yourself before relying on it.",
                    style = Relay.type.bodySmall, color = c.ink,
                )
            } else {
                MonoLabel("Evidence")
                evidence.forEach { EvidenceLine(it) }
            }
            MonoText("Issued $issued")
        }
        if (verified && stamp) ConfirmationStamp("Verified", Modifier.align(Alignment.BottomEnd).padding(bottom = Grid.x3, end = Grid.x4), Tone.COMPLETION, animate = false)
    }
}

