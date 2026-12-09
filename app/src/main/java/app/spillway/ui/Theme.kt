package app.spillway.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.spillway.AppGraph
import app.spillway.data.ThemeMode

/* A calm palette: deep water teal on warm paper, no alarm reds. */
private val Light = lightColorScheme(
    primary = Color(0xFF2F6F73), onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E7E6), onPrimaryContainer = Color(0xFF0F2E30),
    secondary = Color(0xFF6B6F58), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9E6D7), onSecondaryContainer = Color(0xFF2A2B1F),
    tertiary = Color(0xFF8A6A4F), tertiaryContainer = Color(0xFFF2E3D5),
    background = Color(0xFFF6F4EF), onBackground = Color(0xFF1C2B2D),
    surface = Color(0xFFFBFAF7), onSurface = Color(0xFF1C2B2D),
    surfaceVariant = Color(0xFFE7E9E4), onSurfaceVariant = Color(0xFF4C5A5B),
    surfaceContainer = Color(0xFFF1F0EA), surfaceContainerHigh = Color(0xFFEAE9E3),
    outline = Color(0xFF9AA6A5), error = Color(0xFF9C4A3C),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8FCBC9), onPrimary = Color(0xFF0B3335),
    primaryContainer = Color(0xFF1F4F52), onPrimaryContainer = Color(0xFFD7E7E6),
    secondary = Color(0xFFC8C9B0), secondaryContainer = Color(0xFF3D3F30), onSecondaryContainer = Color(0xFFE9E6D7),
    tertiary = Color(0xFFE0C2A6), tertiaryContainer = Color(0xFF4A3828),
    background = Color(0xFF141B1C), onBackground = Color(0xFFE2E8E7),
    surface = Color(0xFF182021), onSurface = Color(0xFFE2E8E7),
    surfaceVariant = Color(0xFF263031), onSurfaceVariant = Color(0xFFB4C1C0),
    surfaceContainer = Color(0xFF1D2627), surfaceContainerHigh = Color(0xFF243031),
    outline = Color(0xFF6C7A79), error = Color(0xFFE2A598),
)

private val Type = Typography(
    headlineSmall = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Medium, lineHeight = 30.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Medium, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    labelMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp),
)

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("No graph") }

@Composable
fun SpillwayTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) { ThemeMode.SYSTEM -> isSystemInDarkTheme(); ThemeMode.LIGHT -> false; ThemeMode.DARK -> true }
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        typography = Type,
        shapes = Shapes(medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp)),
        content = content,
    )
}
