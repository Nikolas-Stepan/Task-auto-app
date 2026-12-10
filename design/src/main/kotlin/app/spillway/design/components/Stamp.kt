package app.spillway.design.components

import app.spillway.design.tr
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.spillway.design.Relay
import app.spillway.design.tokens.Radii
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * A rubber stamp: double-ruled frame, tilted, in the tone's colour. When [animate] is true it lands –
 * scales down from 1.5× and fades in over ~260 ms; with reduced motion it simply appears.
 *
 * Use COMPLETION only for work that is actually done/verified, DELEGATION for "forwarded",
 * DEFERRED for "redelivery booked".
 */
@Composable
fun ConfirmationStamp(text: String, modifier: Modifier = Modifier, tone: Tone = Tone.COMPLETION, animate: Boolean = true) {
    val motion = Relay.motion
    val color = tone.ink()
    val scale = remember { Animatable(if (animate && !motion.reduced) 1.5f else 1f) }
    val alpha = remember { Animatable(if (animate && !motion.reduced) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (animate && !motion.reduced) {
            coroutineScope {
                launch { alpha.animateTo(1f, motion.spec(motion.stamp / 2)) }
                launch { scale.animateTo(1f, motion.spec(motion.stamp)) }
            }
        }
    }
    Box(
        modifier
            .semantics { contentDescription = text; liveRegion = LiveRegionMode.Polite }
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value; this.alpha = alpha.value * 0.94f; rotationZ = -6f }
            .background(Relay.colors.paperRaised, Radii.tag)
            .border(2.dp, color, Radii.tag)
            .padding(3.dp)
            .drawBehind { drawRect(color, style = Stroke(1.dp.toPx())) }
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(tr(text.uppercase()), style = Relay.type.stamp, color = color, maxLines = 1, softWrap = false)
    }
}
