package com.example.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Checks Android's system reduced-motion / animator duration preference safely.
 * Returns true if animations should be minimized or replaced with calm crossfades.
 */
fun isReducedMotionPreferred(context: Context): Boolean {
    return runCatching {
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1.0f
        )
        scale <= 0.01f
    }.getOrDefault(false)
}

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { isReducedMotionPreferred(context) }
}

/**
 * Reusable motion language factory synchronized with SuperMixedMotionTokens.
 */
object SuperMixedMotion {

    fun panelEnter(motion: SuperMixedMotionTokens, reducedMotion: Boolean): EnterTransition {
        if (reducedMotion) return fadeIn(tween(durationMillis = motion.microDurationMs))
        return fadeIn(
            animationSpec = tween(durationMillis = motion.standardDurationMs, easing = motion.standardEasing)
        ) + expandVertically(
            animationSpec = tween(durationMillis = motion.standardDurationMs, easing = motion.standardEasing)
        )
    }

    fun panelExit(motion: SuperMixedMotionTokens, reducedMotion: Boolean): ExitTransition {
        if (reducedMotion) return fadeOut(tween(durationMillis = motion.microDurationMs))
        return fadeOut(
            animationSpec = tween(durationMillis = motion.microDurationMs, easing = motion.decelerateEasing)
        ) + shrinkVertically(
            animationSpec = tween(durationMillis = motion.standardDurationMs, easing = motion.decelerateEasing)
        )
    }

    fun cardEnter(motion: SuperMixedMotionTokens, reducedMotion: Boolean): EnterTransition {
        if (reducedMotion) return fadeIn(tween(motion.microDurationMs))
        return fadeIn(
            tween(motion.standardDurationMs, easing = motion.standardEasing)
        ) + slideInVertically(
            animationSpec = tween(motion.standardDurationMs, easing = motion.standardEasing),
            initialOffsetY = { it / 6 }
        ) + scaleIn(
            initialScale = 0.96f,
            animationSpec = tween(motion.standardDurationMs, easing = motion.standardEasing)
        )
    }

    fun cardExit(motion: SuperMixedMotionTokens, reducedMotion: Boolean): ExitTransition {
        if (reducedMotion) return fadeOut(tween(motion.microDurationMs))
        return fadeOut(
            tween(motion.microDurationMs)
        ) + slideOutVertically(
            animationSpec = tween(motion.microDurationMs),
            targetOffsetY = { it / 6 }
        )
    }

    fun workspaceSwitch(
        toPreview: Boolean,
        motion: SuperMixedMotionTokens,
        reducedMotion: Boolean
    ): ContentTransform {
        if (reducedMotion) {
            return fadeIn(tween(motion.microDurationMs)) togetherWith fadeOut(tween(motion.microDurationMs))
        }
        val enterSlide = slideInHorizontally(
            animationSpec = tween(motion.standardDurationMs, easing = motion.standardEasing)
        ) { width -> if (toPreview) width / 5 else -width / 5 }
        val exitSlide = slideOutHorizontally(
            animationSpec = tween(motion.microDurationMs, easing = motion.decelerateEasing)
        ) { width -> if (toPreview) -width / 6 else width / 6 }
        return (fadeIn(tween(motion.standardDurationMs)) + enterSlide) togetherWith
            (fadeOut(tween(motion.microDurationMs)) + exitSlide)
    }
}

/**
 * Tactile spring scale micro-interaction on press, interrupt-safe and reduced-motion aware.
 */
fun Modifier.tactilePressScale(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f
): Modifier = composed {
    val reducedMotion = rememberReducedMotion()
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) pressedScale else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 540f),
        label = "tactile_press_scale"
    )
    this
        .pointerInput(enabled) {
            if (!enabled) {
                pressed = false
                return@pointerInput
            }
            detectTapGestures(
                onPress = {
                    pressed = true
                    tryAwaitRelease()
                    pressed = false
                }
            )
        }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}

/**
 * Accessible status dot that pulses gently ONLY while actively running and reduced-motion is off.
 * Immediately stops pulsing in queued, waiting, completed, failed, or cancelled states.
 */
@Composable
fun AnimatedStatusDot(
    color: Color,
    isPulsing: Boolean,
    accessibilityLabel: String,
    dotSize: Dp = 8.dp,
    modifier: Modifier = Modifier
) {
    val reducedMotion = rememberReducedMotion()
    val animatedColor by animateColorAsState(
        targetValue = color,
        animationSpec = tween(durationMillis = 220),
        label = "status_dot_color"
    )
    val shouldAnimate = isPulsing && !reducedMotion

    val pulseAlpha: Float
    val haloScale: Float
    if (shouldAnimate) {
        val infinite = rememberInfiniteTransition(label = "status_dot_pulse")
        val p by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "status_dot_phase"
        )
        pulseAlpha = 0.42f * (1f - p)
        haloScale = 1f + (0.95f * p)
    } else {
        pulseAlpha = 0f
        haloScale = 1f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(dotSize + 6.dp)
            .semantics { contentDescription = accessibilityLabel }
    ) {
        if (pulseAlpha > 0.01f) {
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .graphicsLayer {
                        scaleX = haloScale
                        scaleY = haloScale
                    }
                    .clip(CircleShape)
                    .background(animatedColor.copy(alpha = pulseAlpha))
            )
        }
        Box(
            modifier = Modifier
                .size(dotSize)
                .clip(CircleShape)
                .background(animatedColor)
        )
    }
}
