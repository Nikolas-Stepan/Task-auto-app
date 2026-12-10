package app.spillway.design.components

import app.spillway.design.tr
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import app.spillway.design.Relay
import androidx.compose.ui.unit.dp
import app.spillway.design.tokens.Grid

/** A settings line: title, optional explanation, optional value or control at the end. */
@Composable
fun SettingRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().defaultMinSize(minHeight = Grid.touch + Grid.x2)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(vertical = Grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(tr(title), style = Relay.type.body, color = Relay.colors.ink)
            if (detail != null) Text(tr(detail), style = Relay.type.bodySmall, color = Relay.colors.inkMuted)
        }
        if (value != null) { Spacer(Modifier.width(Grid.x3)); MonoText(value, color = Relay.colors.ink, maxLines = 2) }
        if (trailing != null) { Spacer(Modifier.width(Grid.x3)); trailing() }
    }
    Hairline()
}

/** A switch line; the whole row toggles, and TalkBack reads it as one switch. */
@Composable
fun ToggleRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true) {
    val c = Relay.colors
    Row(
        modifier.fillMaxWidth().defaultMinSize(minHeight = Grid.touch + Grid.x2)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = Grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(tr(title), style = Relay.type.body, color = c.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(tr(detail), style = Relay.type.bodySmall, color = c.inkMuted)
        }
        Spacer(Modifier.width(Grid.x3))
        Switch(
            checked = checked, onCheckedChange = null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.paper, checkedTrackColor = c.ink, checkedBorderColor = c.ink,
                uncheckedThumbColor = c.edge, uncheckedTrackColor = c.paperSunken, uncheckedBorderColor = c.edge,
            ),
        )
    }
    Hairline()
}

