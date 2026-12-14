package app.spillway.design.components

import app.spillway.design.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii

enum class ButtonKind {
    /** Ink-filled: the one main action in a group. */
    PRIMARY,
    /** Outlined. */
    SECONDARY,
    /** Text only. */
    QUIET,
    /** Signal-yellow fill: capture/record. */
    SIGNAL,
    /** Blue: forwarding to the AI. */
    DELEGATE,
    /** Green: marks something done. */
    CONFIRM,
    /** Outlined in exception red: stop, delete, revoke. */
    DESTRUCTIVE,
}

/** A flat, 48dp-minimum button. Every gesture in Relay has one of these as its equivalent. */
@Composable
fun RelayButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.PRIMARY,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val c = Relay.colors
    val (bg, fg, border) = when (kind) {
        ButtonKind.PRIMARY -> Triple(c.ink, c.paper, null)
        ButtonKind.SECONDARY -> Triple(Color.Transparent, c.ink, c.edge)
        ButtonKind.QUIET -> Triple(Color.Transparent, c.ink, null)
        ButtonKind.SIGNAL -> Triple(c.signal, c.onSignal, null)
        ButtonKind.DELEGATE -> Triple(c.delegation, c.onStatus, null)
        ButtonKind.CONFIRM -> Triple(c.completion, c.onStatus, null)
        ButtonKind.DESTRUCTIVE -> Triple(Color.Transparent, c.exception, c.exception)
    }
    Row(
        modifier
            .defaultMinSize(minHeight = Grid.touch, minWidth = Grid.touch)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(Radii.control)
            .background(bg)
            .then(if (border != null) Modifier.border(1.dp, border, Radii.control) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (kind == ButtonKind.QUIET) Grid.x3 else Grid.x4, vertical = Grid.x2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp), tint = fg)
            Spacer(Modifier.width(Grid.x2))
        }
        Text(tr(text), style = Relay.type.label, color = fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A 48dp icon-only control. [description] is required: it is what TalkBack reads. */
@Composable
fun RelayIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = Relay.colors.ink, enabled: Boolean = true) {
    Box(
        modifier.size(Grid.touch).clip(Radii.control).clickable(enabled = enabled, role = Role.Button, onClickLabel = tr(description), onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, tr(description), Modifier.size(24.dp).alpha(if (enabled) 1f else 0.4f), tint = tint)
    }
}
