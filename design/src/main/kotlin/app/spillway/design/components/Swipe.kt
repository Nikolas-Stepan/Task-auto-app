package app.spillway.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.tokens.Grid
import app.spillway.design.tokens.Radii
import kotlinx.coroutines.launch
import kotlin.math.abs

/** One side of a swipe: what is revealed underneath and what happens when the threshold is passed. */
class SwipeAction(val label: String, val icon: ImageVector, val tone: Tone, val onTrigger: () -> Unit)

/**
 * A slip that can be pushed sideways. The slip follows the finger over a revealed label; past one third
 * of its width a single haptic tick marks the point of commitment; released there, the slip slides off
 * and the action runs, otherwise it springs back. The same actions are always offered as accessibility
 * actions, and callers must also show them as buttons – a gesture is never the only way.
 *
 * [start] is revealed when pushing towards the end (a right swipe in LTR); [end] the opposite.
 */
@Composable
fun SwipeSlip(
    start: SwipeAction?,
    end: SwipeAction?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val offset = remember { Animatable(0f) }
    var width by remember { mutableFloatStateOf(1f) }
    var armed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptics = Relay.haptics
    val motion = Relay.motion
    val startNow by rememberUpdatedState(start)
    val endNow by rememberUpdatedState(end)
    val threshold = 1f / 3f

    Box(
        modifier
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                customActions = listOfNotNull(
                    start?.let { a -> CustomAccessibilityAction(a.label) { a.onTrigger(); true } },
                    end?.let { a -> CustomAccessibilityAction(a.label) { a.onTrigger(); true } },
                )
            },
    ) {
        val p = offset.value / width
        val shown = when { p > 0.02f -> start; p < -0.02f -> end; else -> null }
        if (shown != null) {
            val committed = abs(p) > threshold
            val bg = if (committed) shown.tone.mark() else Relay.colors.paperSunken
            val fg = when {
                !committed -> shown.tone.ink()
                shown.tone == Tone.SIGNAL -> Relay.colors.onSignal
                shown.tone == Tone.NEUTRAL || shown.tone == Tone.DEFERRED -> Relay.colors.paper
                else -> Relay.colors.onStatus
            }
            Row(
                Modifier.matchParentSize().background(bg, Radii.slip).padding(horizontal = Grid.x5),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (p > 0) Arrangement.Start else Arrangement.End,
            ) {
                Icon(shown.icon, null, Modifier.size(20.dp), tint = fg)
                Spacer(Modifier.width(Grid.x2))
                MonoLabel(shown.label, color = fg)
            }
        }
        Box(
            Modifier
                .graphicsLayer { translationX = offset.value }
                .then(
                    if (!enabled || (start == null && end == null)) Modifier
                    else Modifier.pointerInput(start != null, end != null) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                val f = offset.value / width
                                val action = when { f > threshold -> startNow; f < -threshold -> endNow; else -> null }
                                scope.launch {
                                    if (action != null) {
                                        haptics.confirm()
                                        offset.animateTo(if (f > 0) width else -width, motion.spec(motion.slide))
                                        action.onTrigger()
                                        offset.snapTo(0f)
                                    } else {
                                        offset.animateTo(0f, motion.spec(motion.quick * 2))
                                    }
                                    armed = false
                                }
                            },
                            onDragCancel = { scope.launch { offset.animateTo(0f, motion.spec(motion.quick)); armed = false } },
                        ) { change, drag ->
                            change.consume()
                            scope.launch {
                                val min = if (endNow != null) -width * 0.7f else 0f
                                val max = if (startNow != null) width * 0.7f else 0f
                                offset.snapTo((offset.value + drag).coerceIn(min, max))
                                val over = abs(offset.value / width) > threshold
                                if (over != armed) { armed = over; if (over) haptics.tick() }
                            }
                        }
                    },
                ),
        ) { content() }
    }
}
