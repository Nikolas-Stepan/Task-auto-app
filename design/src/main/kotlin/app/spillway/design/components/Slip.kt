package app.spillway.design.components

import app.spillway.design.raw
import app.spillway.design.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii

/**
 * Where a value on a slip came from. The rule is visual and consistent:
 * solid = from you, dashed = suggested by Spillway, nothing = a default.
 */
enum class Origin(val label: String, val spoken: String) {
    STATED("You said", "you said this"),
    SET_BY_YOU("Set by you", "you set this"),
    SUGGESTED("Suggested", "suggested by Spillway – check it"),
    DEFAULT("Default", "a default"),
}

/** The small origin mark shown at the end of a field. */
@Composable
fun OriginMark(origin: Origin, modifier: Modifier = Modifier) {
    val c = Relay.colors
    val base = modifier.padding(start = Grid.x2)
    when (origin) {
        Origin.STATED -> MonoLabel(origin.label, base.border(1.dp, c.ink, Radii.tag).padding(horizontal = 5.dp, vertical = 2.dp), c.ink)
        Origin.SET_BY_YOU -> MonoLabel(origin.label, base.background(c.ink, Radii.tag).padding(horizontal = 5.dp, vertical = 2.dp), c.paper)
        Origin.SUGGESTED -> MonoLabel(
            origin.label,
            base.drawBehind {
                drawRect(c.ink, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))))
            }.padding(horizontal = 5.dp, vertical = 2.dp),
            c.ink,
        )
        Origin.DEFAULT -> MonoLabel(origin.label, base.padding(horizontal = 5.dp, vertical = 2.dp), c.inkMuted)
    }
}

/**
 * One labelled line on a slip: DUE, REMINDS, REPEATS, OWNER, … The labels are fixed words so the
 * difference between a deadline, a reminder and a recurrence is never left to an icon.
 * A leading bar repeats the origin rule (solid / dashed / none) next to the value itself.
 */
@Composable
fun FieldRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    origin: Origin? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    valueColor: Color = Relay.colors.ink,
    verbatim: Boolean = false, // the value is someone's own words: shown as written, never translated
) {
    val c = Relay.colors
    val shown = if (verbatim) value else tr(value)
    val base = modifier
        .fillMaxWidth()
        .then(if (onClick != null) Modifier.defaultMinSize(minHeight = Grid.touch).clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) { contentDescription = tr("$label: $value" + (origin?.let { ", ${it.spoken}" } ?: "") )}
        .padding(vertical = Grid.x1)
    if (largeText()) {
        // At large font scales the label sits above the value so neither is truncated.
        Column(base) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLabel(label, Modifier.weight(1f, fill = false), maxLines = 2)
                if (origin != null) OriginMark(origin)
            }
            Row(Modifier.height(IntrinsicSize.Min)) {
                OriginBar(origin)
                Spacer(Modifier.width(Grid.x2))
                Text(shown, Modifier.weight(1f), style = Relay.type.body, color = valueColor)
            }
        }
        return
    }
    Row(base.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        MonoLabel(label, Modifier.width(76.dp))
        OriginBar(origin)
        Spacer(Modifier.width(Grid.x2))
        Text(shown, Modifier.weight(1f), style = Relay.type.body, color = valueColor, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (origin != null) OriginMark(origin)
    }
}

/** The 2dp bar beside a value: solid for the user's own values, dashed for suggestions, none for defaults. */
@Composable
private fun OriginBar(origin: Origin?) {
    val c = Relay.colors
    Box(Modifier.width(2.dp).fillMaxHeight().padding(vertical = 2.dp).drawBehind {
            when (origin) {
                Origin.STATED, Origin.SET_BY_YOU -> drawRect(c.ink)
                Origin.SUGGESTED -> drawLine(
                    c.ink, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = size.width,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())),
                )
                else -> Unit
            }
        })
}

/**
 * A dispatch slip: the unit of work on every list. Flat paper, hairline border, a mono header with the
 * slip's kind and reference, an optional tone strip on the leading edge (who owns it / what it needs),
 * and an optional stub below a perforation for its actions.
 *
 * [notch] is the background the slip sits on (for the perforation's punched holes).
 */
@Composable
fun DispatchSlip(
    kind: String,
    modifier: Modifier = Modifier,
    ref: String? = null,
    tone: Tone? = null,
    status: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    notch: Color = Relay.colors.paper,
    stub: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = Relay.colors
    Column(
        modifier.fillMaxWidth().shadow(if (c.highContrast) 0.dp else 6.dp, Radii.slip).clip(Radii.slip).background(c.paperRaised)
            .border(1.dp, if (c.highContrast) c.edge else c.rule.copy(alpha = 0.5f), Radii.slip),
    ) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            if (tone != null) Box(Modifier.width(4.dp).fillMaxHeight().background(tone.mark()))
            Column(
                Modifier.weight(1f)
                    .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier)
                    .padding(start = Grid.x4, end = Grid.x4, top = Grid.x3, bottom = Grid.x3),
                verticalArrangement = Arrangement.spacedBy(Grid.x2),
            ) {
                if (largeText()) {
                    MonoLabel(kind, maxLines = 2)
                    if (status != null || ref != null) Row(verticalAlignment = Alignment.CenterVertically) {
                        if (status != null) { status(); Spacer(Modifier.width(Grid.x2)) }
                        if (ref != null) MonoLabel(ref)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoLabel(kind, Modifier.weight(1f))
                        if (status != null) { status(); Spacer(Modifier.width(Grid.x2)) }
                        if (ref != null) MonoLabel(ref)
                    }
                }
                content()
            }
        }
        if (stub != null) {
            Perforation(notch = notch, line = if (c.highContrast) c.edge else c.rule)
            Column(Modifier.fillMaxWidth().padding(start = Grid.x3, end = Grid.x3, bottom = Grid.x3), verticalArrangement = Arrangement.spacedBy(Grid.x2), content = stub)
        }
    }
}

/** True when the user's font scale is large enough that side-by-side layouts should stack. */
@Composable
@ReadOnlyComposable
fun largeText(): Boolean = LocalDensity.current.fontScale >= 1.3f

/** The action strip of a slip stub. Wraps onto further lines instead of squeezing labels. */
@Composable
fun SlipActions(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Grid.x2), verticalArrangement = Arrangement.spacedBy(Grid.x2), content = content)
}

/** The headline of a slip. */
@Composable
fun SlipTitle(text: String, modifier: Modifier = Modifier, maxLines: Int = 3) {
    Text(raw(text), modifier, style = Relay.type.title, color = Relay.colors.ink, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}
