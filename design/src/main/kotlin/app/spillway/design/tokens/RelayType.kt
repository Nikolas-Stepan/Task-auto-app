package app.spillway.design.tokens

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * The three families. The Android build supplies the bundled Space Grotesk / Inter / IBM Plex Mono
 * (see `relayFonts()` in src/android); the defaults here are only a fallback.
 */
@Immutable
data class RelayFonts(
    val display: FontFamily = FontFamily.SansSerif,
    val body: FontFamily = FontFamily.SansSerif,
    val mono: FontFamily = FontFamily.Monospace,
)

/**
 * Every size is in sp so it follows the system font scale. Display = Space Grotesk, body = Inter,
 * metadata (references, timestamps, field labels) = IBM Plex Mono.
 */
@Immutable
data class RelayType(
    /** The dictation timer. Callers shrink it to fit at very large font scales. */
    val timer: TextStyle,
    val display: TextStyle,
    val headline: TextStyle,
    val title: TextStyle,
    val body: TextStyle,
    val bodySmall: TextStyle,
    val label: TextStyle,
    val mono: TextStyle,
    /** Uppercase field labels and reference numbers. */
    val monoLabel: TextStyle,
    val stamp: TextStyle,
) {
    companion object {
        fun from(f: RelayFonts) = RelayType(
            timer = TextStyle(fontFamily = f.mono, fontWeight = FontWeight.Medium, fontSize = 64.sp, lineHeight = 68.sp, letterSpacing = (-0.02).em),
            display = TextStyle(fontFamily = f.display, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 36.sp, letterSpacing = (-0.01).em),
            headline = TextStyle(fontFamily = f.display, fontWeight = FontWeight.Bold, fontSize = 24.sp, lineHeight = 28.sp),
            title = TextStyle(fontFamily = f.display, fontWeight = FontWeight.Medium, fontSize = 18.sp, lineHeight = 23.sp),
            body = TextStyle(fontFamily = f.body, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp),
            bodySmall = TextStyle(fontFamily = f.body, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
            label = TextStyle(fontFamily = f.body, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.01.em),
            mono = TextStyle(fontFamily = f.mono, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
            monoLabel = TextStyle(fontFamily = f.mono, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.08.em),
            stamp = TextStyle(fontFamily = f.display, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 20.sp, letterSpacing = 0.12.em),
        )
    }
}

fun RelayType.toMaterial(): Typography = Typography(
    displayLarge = display.copy(fontSize = 44.sp, lineHeight = 48.sp),
    displayMedium = display.copy(fontSize = 38.sp, lineHeight = 42.sp),
    displaySmall = display,
    headlineLarge = headline.copy(fontSize = 28.sp, lineHeight = 32.sp),
    headlineMedium = headline.copy(fontSize = 26.sp, lineHeight = 30.sp),
    headlineSmall = headline,
    titleLarge = title.copy(fontSize = 22.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
    titleMedium = title,
    titleSmall = title.copy(fontSize = 16.sp, lineHeight = 21.sp),
    bodyLarge = body,
    bodyMedium = body.copy(fontSize = 15.sp, lineHeight = 22.sp),
    bodySmall = bodySmall,
    labelLarge = label,
    labelMedium = label.copy(fontSize = 13.sp, lineHeight = 17.sp),
    labelSmall = monoLabel,
)
