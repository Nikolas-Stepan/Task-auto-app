package app.spillway.design.tokens

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable

/**
 * Motion is mechanical and short: things slide like paper and settle. When the system's animator scale
 * is 0 (or the user turns motion off in Spillway) every transition becomes an instant change.
 */
@Stable
class RelayMotion(val reduced: Boolean) {
    /** Paper leaving or returning to a stack. */
    val slide = 220
    /** The confirmation stamp landing. */
    val stamp = 260
    /** Small state changes (lamp, tag). */
    val quick = 120

    fun <T> spec(durationMs: Int, delayMs: Int = 0): AnimationSpec<T> =
        if (reduced) snap() else tween(durationMs, delayMs, Mechanical)

    companion object {
        /** Fast out, firm stop – like a carriage return. */
        val Mechanical = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    }
}

/**
 * Optional haptics. The app decides whether they are on (Settings → Haptics) and what they map to on the
 * device; components only say what happened.
 */
interface RelayHaptics {
    /** A swipe crossed its threshold. */
    fun tick()
    /** Something was committed: done, saved, approved. */
    fun confirm()
    /** Something was refused or could not happen. */
    fun reject()

    object None : RelayHaptics {
        override fun tick() = Unit
        override fun confirm() = Unit
        override fun reject() = Unit
    }
}
