package app.spillway.design.components

import app.spillway.design.tr
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.icons.RelayIcons
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii

/**
 * A primary destination. [badge] counts things that are waiting for the user; [pulse] is a counter –
 * bump it to flash the destination once (e.g. a slip was just forwarded to Dispatch).
 */
data class RelayDestination(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val badge: Int = 0,
    val pulse: Int = 0,
)

/**
 * The bottom bar: four destinations split two-and-two around the capture key, so recording is one
 * thumb-reach away on every primary screen.
 */
@Composable
fun RelayNavBar(
    destinations: List<RelayDestination>,
    selected: String,
    onSelect: (String) -> Unit,
    onCapture: () -> Unit,
    modifier: Modifier = Modifier,
    captureLabel: String = "Capture",
) {
    val c = Relay.colors
    Column(modifier.fillMaxWidth().background(c.paper).windowInsetsPadding(WindowInsets.navigationBars)) {
        Hairline(color = if (c.highContrast) c.edge else c.rule)
        Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.CenterVertically) {
            val half = destinations.size / 2
            destinations.take(half).forEach { NavItem(it, it.key == selected, onSelect) }
            CaptureKey(onCapture, captureLabel, Modifier.weight(1f))
            destinations.drop(half).forEach { NavItem(it, it.key == selected, onSelect) }
        }
    }
}

@Composable
private fun RowScope.NavItem(d: RelayDestination, selected: Boolean, onSelect: (String) -> Unit) {
    val c = Relay.colors
    val flash = remember { Animatable(0f) }
    val motion = Relay.motion
    LaunchedEffect(d.pulse) {
        if (d.pulse > 0 && !motion.reduced) {
            repeat(2) { flash.animateTo(1f, motion.spec(140)); flash.animateTo(0f, motion.spec(220)) }
        }
    }
    val spoken = d.label + if (d.badge > 0) ", ${d.badge} waiting" else ""
    Column(
        Modifier.weight(1f).heightIn(min = Grid.touch).fillMaxWidth()
            .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(d.key) })
            .semantics { contentDescription = spoken },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.width(32.dp).height(2.dp).background(if (selected) c.ink else c.delegation.copy(alpha = flash.value)))
        Spacer(Modifier.height(Grid.x2))
        Box {
            Icon(d.icon, null, Modifier.size(24.dp), tint = if (selected) c.ink else c.inkMuted)
            if (d.badge > 0) CappedFontScale(1.3f) {
                Text(
                    if (d.badge > 99) "99+" else d.badge.toString(),
                    Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-6).dp).background(c.ink, Radii.slip).padding(horizontal = 4.dp),
                    style = Relay.type.monoLabel, color = c.paper,
                )
            }
        }
        Spacer(Modifier.height(Grid.x1))
        CappedFontScale(1.3f) { MonoLabel(d.label, color = if (selected) c.ink else c.inkMuted) }
    }
}

/** Limits text scaling for fixed-height chrome (the nav bar); content screens are never capped. */
@Composable
fun CappedFontScale(max: Float, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    if (d.fontScale <= max) content()
    else CompositionLocalProvider(LocalDensity provides Density(d.density, max), content = content)
}

/** The signal-yellow record key in the middle of the bar. */
@Composable
fun CaptureKey(onClick: () -> Unit, label: String, modifier: Modifier = Modifier) {
    val c = Relay.colors
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(c.signal).border(2.dp, c.ink, CircleShape)
                .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { Icon(RelayIcons.Mic, null, Modifier.size(26.dp), tint = c.onSignal) }
    }
}

/**
 * Header for a primary destination: big Space Grotesk title, a mono line underneath (date, counts),
 * and trailing controls.
 */
@Composable
fun DestinationHeader(title: String, meta: String?, modifier: Modifier = Modifier, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(start = Grid.gutter, end = Grid.x1, top = Grid.x4, bottom = Grid.x2),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(title), Modifier.semantics { heading() }, style = Relay.type.display, color = Relay.colors.ink)
            if (meta != null) MonoText(meta, Modifier.padding(top = Grid.x1))
        }
        if (trailing != null) Row(verticalAlignment = Alignment.CenterVertically, content = trailing)
    }
}

/** Header for a secondary screen: back key, title, optional mono reference, trailing controls. */
@Composable
fun RelayTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, ref: String? = null, actions: (@Composable RowScope.() -> Unit)? = null) {
    val c = Relay.colors
    Column(modifier.fillMaxWidth().background(c.paper).windowInsetsPadding(WindowInsets.statusBars)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Grid.x1), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) RelayIconButton(RelayIcons.Back, "Back", onBack) else Spacer(Modifier.width(Grid.x3))
            Column(Modifier.weight(1f).padding(horizontal = Grid.x1)) {
                Text(tr(title), Modifier.semantics { heading() }, style = Relay.type.headline, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (ref != null) MonoLabel(ref)
            }
            if (actions != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End, content = actions)
        }
        Hairline()
    }
}
