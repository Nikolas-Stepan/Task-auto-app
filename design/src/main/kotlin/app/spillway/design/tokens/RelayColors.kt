package app.spillway.design.tokens

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Relay colour roles. Each status colour has exactly one meaning everywhere in the app:
 *
 *  - [signal]      attention that is not a problem: recording, "needs your authorisation", the capture key.
 *                  Used as a FILL with [onSignal] text – never as text on paper (too little contrast).
 *  - [completion]  done, and verified done. Nothing turns green on a claim alone.
 *  - [delegation]  forwarded to the AI / owned by the AI.
 *  - [exception]   a real problem: blocked, failed, refused. Never used for "late" or "overdue" –
 *                  being behind is not an error and is shown in neutral ink.
 *
 * [rule] is for decorative separators only (perforations, hairlines). Anything interactive draws its
 * boundary with [edge], which meets the 3:1 non-text contrast requirement.
 */
@Immutable
data class RelayColors(
    val paper: Color,
    val paperRaised: Color,
    val paperSunken: Color,
    val ink: Color,
    val inkMuted: Color,
    val rule: Color,
    val edge: Color,
    val signal: Color,
    val onSignal: Color,
    val completion: Color,
    val delegation: Color,
    val exception: Color,
    /** Text/icon colour on a [completion], [delegation] or [exception] fill. */
    val onStatus: Color,
    val isDark: Boolean,
    val highContrast: Boolean = false,
) {
    companion object {
        val Light = RelayColors(
            paper = Color(0xFFF2EFE6),
            paperRaised = Color(0xFFFAF8F2),
            paperSunken = Color(0xFFEBE7DC),
            ink = Color(0xFF222521),
            inkMuted = Color(0xFF55584F),
            rule = Color(0xFFC8C2B2),
            edge = Color(0xFF7A766B),
            signal = Color(0xFFEDB735),
            onSignal = Color(0xFF222521),
            completion = Color(0xFF38684C),
            delegation = Color(0xFF2956A3),
            exception = Color(0xFFB84639),
            onStatus = Color(0xFFFAF8F2),
            isDark = false,
        )

        /** Charcoal rather than black; the status hues are lifted so they stay readable as text. */
        val Dark = RelayColors(
            paper = Color(0xFF1C1D1B),
            paperRaised = Color(0xFF262724),
            paperSunken = Color(0xFF141513),
            ink = Color(0xFFECE8DD),
            inkMuted = Color(0xFFA8A59B),
            rule = Color(0xFF3D3E39),
            edge = Color(0xFF8C897F),
            signal = Color(0xFFF0C04F),
            onSignal = Color(0xFF1C1D1B),
            completion = Color(0xFF7DBB95),
            delegation = Color(0xFF8FB0EC),
            exception = Color(0xFFEE9384),
            onStatus = Color(0xFF1C1D1B),
            isDark = true,
        )

        /** Muted text becomes full ink and separators become visible edges. */
        fun highContrast(base: RelayColors) = base.copy(
            inkMuted = base.ink,
            rule = base.edge,
            edge = base.ink,
            paperRaised = base.paper,
            paperSunken = base.paper,
            highContrast = true,
        )
    }
}

/** Maps Relay roles onto Material 3 so stock M3 widgets (dialogs, pickers, text fields) inherit the identity. */
fun RelayColors.toMaterial(): ColorScheme {
    val base = if (isDark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = ink, onPrimary = paper,
        primaryContainer = signal, onPrimaryContainer = onSignal,
        inversePrimary = paper,
        secondary = delegation, onSecondary = onStatus,
        secondaryContainer = paperSunken, onSecondaryContainer = ink,
        tertiary = completion, onTertiary = onStatus,
        tertiaryContainer = paperSunken, onTertiaryContainer = ink,
        background = paper, onBackground = ink,
        surface = paper, onSurface = ink,
        surfaceVariant = paperSunken, onSurfaceVariant = inkMuted,
        surfaceTint = Color.Transparent,
        inverseSurface = ink, inverseOnSurface = paper,
        error = exception, onError = onStatus,
        errorContainer = paperSunken, onErrorContainer = exception,
        outline = edge, outlineVariant = rule,
        scrim = Color(0x99000000),
        surfaceBright = paperRaised, surfaceDim = paperSunken,
        surfaceContainerLowest = paperRaised, surfaceContainerLow = paperRaised,
        surfaceContainer = paperRaised, surfaceContainerHigh = paperRaised, surfaceContainerHighest = paperSunken,
    )
}
