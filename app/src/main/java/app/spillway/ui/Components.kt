package app.spillway.ui

import app.spillway.design.tr
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import app.spillway.core.model.Provenance
import app.spillway.design.Relay
import app.spillway.design.components.DispatchSlip
import app.spillway.design.components.Origin
import app.spillway.design.components.OriginMark
import app.spillway.design.components.RelayTopBar
import app.spillway.design.components.SectionHeader
import app.spillway.design.components.SlipTitle
import app.spillway.design.components.ToneGlyph
import app.spillway.design.components.Tone
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii

/*
 * Thin app-side adapters over the Relay design system. Screens keep using these names; the look comes
 * entirely from app.spillway.design.
 */

fun Provenance.origin(): Origin = when (this) {
    Provenance.USER_STATED -> Origin.STATED
    Provenance.USER_EDITED -> Origin.SET_BY_YOU
    Provenance.AI_SUGGESTED -> Origin.SUGGESTED
    Provenance.DEFAULT -> Origin.DEFAULT
}

/** Where a value came from: solid = you, dashed = suggested, plain = default. */
@Composable
fun ProvenanceTag(p: Provenance) = OriginMark(p.origin())

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) = SectionHeader(text, modifier)

/**
 * Secondary text. [attention] adds a signal glyph and full-ink text for things the user should look at
 * (a missing key, a denied permission) – attention, not alarm.
 */
@Composable
fun Note(text: String, modifier: Modifier = Modifier, color: Color = Relay.colors.inkMuted, attention: Boolean = false) {
    if (!attention) {
        Text(tr(text), modifier, style = Relay.type.bodySmall, color = color)
    } else {
        Row(modifier, verticalAlignment = Alignment.Top) {
            ToneGlyph(Tone.SIGNAL, Modifier.padding(top = 5.dp), size = 9.dp)
            Spacer(Modifier.width(Grid.x2))
            Text(tr(text), style = Relay.type.bodySmall, color = Relay.colors.ink)
        }
    }
}

@Composable
fun InfoCard(title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    DispatchSlip(kind = "Note", modifier = modifier) {
        SlipTitle(title)
        Text(tr(body), style = Relay.type.bodySmall, color = Relay.colors.inkMuted)
        if (action != null) action()
    }
}

@Composable
fun BackBar(title: String, nav: NavController, ref: String? = null, actions: @Composable RowScope.() -> Unit = {}) =
    RelayTopBar(title, onBack = { nav.popBackStack() }, ref = ref, actions = actions)

/** Undo bar: ink slip with paper text and a signal-coloured action. */
@Composable
fun RelaySnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    // Clear of the gesture bar / tablet taskbar, where a tap on Undo hit the dock instead.
    SnackbarHost(state, modifier.navigationBarsPadding()) { data ->
        Snackbar(
            data, Modifier.padding(Grid.x3), shape = Radii.control,
            containerColor = Relay.colors.ink, contentColor = Relay.colors.paper,
            actionColor = Relay.colors.signal, actionContentColor = Relay.colors.signal,
        )
    }
}
