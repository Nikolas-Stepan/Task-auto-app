package app.spillway.ui

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.matchParentSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.spillway.core.model.Provenance
import kotlinx.coroutines.launch
import kotlin.math.abs

/** True when the user turned animations off in Android's accessibility/developer settings. */
@Composable
fun reduceMotion(): Boolean {
    val ctx = LocalContext.current
    return remember { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/**
 * Swipe right = "I'll do it now", swipe left = "Later". Restrained: the card follows the finger, a label is
 * revealed underneath, one optional haptic tick at the threshold, and it settles back. Every swipe also has
 * a button and an accessibility action, so gestures are never the only way.
 */
@Composable
fun SwipeableCard(
    enabled: Boolean,
    haptics: Boolean,
    onRight: () -> Unit,
    onLeft: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val offset = remember { Animatable(0f) }
    var width by remember { mutableStateOf(1f) }
    var crossed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val still = reduceMotion()
    val threshold = 0.33f
    val right by rememberUpdatedState(onRight)
    val left by rememberUpdatedState(onLeft)

    Box(
        modifier
            .onSizeChanged { width = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                customActions = listOf(
                    CustomAccessibilityAction("I'll do it now") { onRight(); true },
                    CustomAccessibilityAction("Later") { onLeft(); true },
                )
            },
    ) {
        val progress = offset.value / width
        val showRight = progress > 0.02f
        val showLeft = progress < -0.02f
        if (showRight || showLeft) {
            Row(
                Modifier.matchParentSize().clip(RoundedCornerShape(18.dp))
                    .background(if (showRight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (showRight) Arrangement.Start else Arrangement.End,
            ) {
                Icon(if (showRight) Icons.Outlined.PlayArrow else Icons.Outlined.Schedule, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (showRight) "I'll do it now" else "Later", style = MaterialTheme.typography.labelMedium)
            }
        }
        Box(
            Modifier
                .graphicsLayer { translationX = offset.value }
                .then(if (!enabled) Modifier else Modifier.pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            val p = offset.value / width
                            scope.launch {
                                when {
                                    p > threshold -> right()
                                    p < -threshold -> left()
                                }
                                if (still) offset.snapTo(0f) else offset.animateTo(0f, tween(180))
                                crossed = false
                            }
                        },
                        onDragCancel = { scope.launch { offset.snapTo(0f); crossed = false } },
                    ) { change, drag ->
                        change.consume()
                        scope.launch {
                            offset.snapTo((offset.value + drag).coerceIn(-width * 0.6f, width * 0.6f))
                            val over = abs(offset.value / width) > threshold
                            if (over != crossed) {
                                crossed = over
                                if (over && haptics) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        }
                    }
                }),
        ) { content() }
    }
}

/** "You said" vs "Suggested" – the user can always see where a value came from. */
@Composable
fun ProvenanceTag(p: Provenance) {
    val (text, color) = when (p) {
        Provenance.USER_STATED -> "you said" to MaterialTheme.colorScheme.primary
        Provenance.USER_EDITED -> "you set" to MaterialTheme.colorScheme.primary
        Provenance.AI_SUGGESTED -> "suggested" to MaterialTheme.colorScheme.tertiary
        Provenance.DEFAULT -> "default" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = RoundedCornerShape(8.dp), color = color.copy(alpha = 0.12f)) {
        Text(text, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
fun Note(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) =
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = color)

@Composable
fun InfoCard(title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (action != null) Box(Modifier.padding(top = 8.dp)) { action() }
        }
    }
}

@Composable
fun BackBar(title: String, nav: androidx.navigation.NavController, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}) {
    androidx.compose.material3.TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            androidx.compose.material3.IconButton(onClick = { nav.popBackStack() }) {
                Icon(androidx.compose.material.icons.Icons.AutoMirrored.Outlined.ArrowBack, "Back")
            }
        },
        actions = actions,
    )
}
