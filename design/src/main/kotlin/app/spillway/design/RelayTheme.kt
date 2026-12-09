package app.spillway.design

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import app.spillway.design.tokens.RelayColors
import app.spillway.design.tokens.RelayFonts
import app.spillway.design.tokens.RelayHaptics
import app.spillway.design.tokens.RelayMotion
import app.spillway.design.tokens.RelayShapes
import app.spillway.design.tokens.RelayType
import app.spillway.design.tokens.toMaterial

val LocalRelayColors = staticCompositionLocalOf { RelayColors.Light }
val LocalRelayType = staticCompositionLocalOf { RelayType.from(RelayFonts()) }
val LocalRelayMotion = staticCompositionLocalOf { RelayMotion(reduced = false) }
val LocalRelayHaptics = staticCompositionLocalOf<RelayHaptics> { RelayHaptics.None }

/** Accessors: `Relay.colors.ink`, `Relay.type.mono`, … */
object Relay {
    val colors: RelayColors @Composable @ReadOnlyComposable get() = LocalRelayColors.current
    val type: RelayType @Composable @ReadOnlyComposable get() = LocalRelayType.current
    val motion: RelayMotion @Composable @ReadOnlyComposable get() = LocalRelayMotion.current
    val haptics: RelayHaptics @Composable @ReadOnlyComposable get() = LocalRelayHaptics.current
}

/**
 * Root of the Relay design system. Also installs a matching Material 3 theme so stock M3 components
 * (dialogs, date pickers, text fields, switches) look like part of the same instrument.
 */
@Composable
fun RelayTheme(
    dark: Boolean,
    fonts: RelayFonts = RelayFonts(),
    highContrast: Boolean = false,
    reduceMotion: Boolean = false,
    haptics: RelayHaptics = RelayHaptics.None,
    content: @Composable () -> Unit,
) {
    val colors = remember(dark, highContrast) {
        val base = if (dark) RelayColors.Dark else RelayColors.Light
        if (highContrast) RelayColors.highContrast(base) else base
    }
    val type = remember(fonts) { RelayType.from(fonts) }
    val motion = remember(reduceMotion) { RelayMotion(reduceMotion) }
    MaterialTheme(colorScheme = colors.toMaterial(), typography = type.toMaterial(), shapes = RelayShapes) {
        CompositionLocalProvider(
            LocalRelayColors provides colors,
            LocalRelayType provides type,
            LocalRelayMotion provides motion,
            LocalRelayHaptics provides haptics,
            LocalContentColor provides colors.ink,
            LocalIndication provides ripple(color = colors.ink),
            LocalTextSelectionColors provides TextSelectionColors(colors.ink, colors.signal.copy(alpha = 0.45f)),
            content = content,
        )
    }
}
