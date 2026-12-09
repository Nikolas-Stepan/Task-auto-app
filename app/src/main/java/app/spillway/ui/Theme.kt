package app.spillway.ui

import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import app.spillway.AppGraph
import app.spillway.data.AppSettings
import app.spillway.data.ThemeMode
import app.spillway.design.RelayTheme
import app.spillway.design.relayFonts
import app.spillway.design.tokens.RelayHaptics

val LocalGraph = staticCompositionLocalOf<AppGraph> { error("No graph") }

@Composable
fun isDark(mode: ThemeMode): Boolean = when (mode) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/** True when the user turned animations off in Android's accessibility/developer settings. */
@Composable
fun reduceMotion(): Boolean {
    val ctx = LocalContext.current
    return remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** Spillway's identity: the Relay design system, fed from the user's settings. */
@Composable
fun SpillwayTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val view = LocalView.current
    val hapticsOn = rememberUpdatedState(settings.haptics)
    val haptics = remember(view) { ViewHaptics(view, hapticsOn) }
    val fonts = remember { relayFonts() }
    RelayTheme(
        dark = isDark(settings.theme),
        fonts = fonts,
        highContrast = settings.highContrast,
        reduceMotion = settings.reduceMotion || reduceMotion(),
        haptics = haptics,
        content = content,
    )
}

/** Maps Relay's haptic events onto the platform's semantic constants; silent when the user turned haptics off. */
private class ViewHaptics(private val view: View, private val on: State<Boolean>) : RelayHaptics {
    override fun tick() { if (on.value) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    override fun confirm() { if (on.value) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) }
    override fun reject() { if (on.value) view.performHapticFeedback(HapticFeedbackConstants.REJECT) }
}
