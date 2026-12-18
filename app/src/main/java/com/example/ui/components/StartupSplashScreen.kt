package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class StartupAnimationPhase {
    BRAND_ENTRY,
    CIRCULAR_ROTATION,
    FINAL_SETTLEMENT,
    BRAND_RECOGNITION,
    APPLICATION_REVEAL,
    COMPLETED
}

/**
 * Branded 5-phase startup launch sequence anchored strictly on the original application logo
 * (`R.drawable.img_super_mixed_logo`):
 * - Phase A: Brand Entry (controlled opacity & scale)
 * - Phase B: Circular Rotation (smooth 360° spin around exact center)
 * - Phase C: Final Settlement (controlled deceleration to upright rest, halo closes cleanly)
 * - Phase D: Brand Recognition (title + verified subtitle reveal)
 * - Phase E: Application Reveal (smooth fade transition into workspace)
 *
 * Respects reduced-motion accessibility and never imposes fake progress or blocks on offline AI providers.
 */
@Composable
fun BrandedStartupOverlay(
    isAppInitialized: Boolean,
    onRevealComplete: () -> Unit,
    modifier: Modifier = Modifier,
    forceReducedMotion: Boolean? = null
) {
    val tokens = SuperMixedDesign.tokens
    val systemReduced = rememberReducedMotion()
    val reducedMotion = forceReducedMotion ?: systemReduced
    val latestIsAppInitialized by rememberUpdatedState(isAppInitialized)
    val latestOnRevealComplete by rememberUpdatedState(onRevealComplete)

    var phase by remember { mutableStateOf(StartupAnimationPhase.BRAND_ENTRY) }

    val logoAlpha = remember { Animatable(0f) }
    val logoScale = remember { Animatable(if (reducedMotion) 0.96f else 0.84f) }
    val logoRotation = remember { Animatable(0f) }
    val haloAlpha = remember { Animatable(0f) }
    val arcSweep = remember { Animatable(0f) }
    val titleAlpha = remember { Animatable(0f) }
    val titleOffsetY = remember { Animatable(if (reducedMotion) 0f else 18f) }
    val containerAlpha = remember { Animatable(1f) }
    val containerScale = remember { Animatable(1f) }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            phase = StartupAnimationPhase.BRAND_ENTRY
            logoAlpha.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
            logoScale.animateTo(1f, tween(220, easing = FastOutSlowInEasing))
            phase = StartupAnimationPhase.BRAND_RECOGNITION
            titleAlpha.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            delay(260L)
        } else {
            // PHASE A — BRAND ENTRY
            phase = StartupAnimationPhase.BRAND_ENTRY
            val entryA = launch {
                logoAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(tokens.motion.splashEntryMs, easing = tokens.motion.decelerateEasing)
                )
            }
            val entryB = launch {
                logoScale.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(tokens.motion.splashEntryMs, easing = tokens.motion.standardEasing)
                )
            }
            val entryC = launch {
                haloAlpha.animateTo(
                    targetValue = 0.85f,
                    animationSpec = tween(tokens.motion.splashEntryMs)
                )
            }
            entryA.join()
            entryB.join()
            entryC.join()

            // PHASE B — CIRCULAR ROTATION
            phase = StartupAnimationPhase.CIRCULAR_ROTATION
            val rotationEasing = CubicBezierEasing(0.32f, 0.0f, 0.22f, 1.0f)
            val rotJob = launch {
                logoRotation.animateTo(
                    targetValue = 360f,
                    animationSpec = tween(tokens.motion.splashRotationMs, easing = rotationEasing)
                )
            }
            val arcJob = launch {
                arcSweep.animateTo(
                    targetValue = 300f,
                    animationSpec = tween(tokens.motion.splashRotationMs / 2, easing = FastOutSlowInEasing)
                )
                arcSweep.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(tokens.motion.splashRotationMs / 2, easing = tokens.motion.decelerateEasing)
                )
            }
            rotJob.join()
            arcJob.join()

            // PHASE C — FINAL SETTLEMENT (halo settles and stops cleanly, exact upright angle)
            phase = StartupAnimationPhase.FINAL_SETTLEMENT
            haloAlpha.animateTo(
                targetValue = 0f,
                animationSpec = tween(tokens.motion.splashSettleMs, easing = tokens.motion.decelerateEasing)
            )

            // PHASE D — BRAND RECOGNITION
            phase = StartupAnimationPhase.BRAND_RECOGNITION
            val tAlpha = launch {
                titleAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(tokens.motion.splashSettleMs, easing = tokens.motion.standardEasing)
                )
            }
            val tOffset = launch {
                titleOffsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(tokens.motion.splashSettleMs, easing = tokens.motion.standardEasing)
                )
            }
            tAlpha.join()
            tOffset.join()
            delay(280L)
        }

        // Wait if critical local initialization hasn't finished yet (never blocks on external APIs)
        while (!latestIsAppInitialized) {
            delay(40L)
        }

        // PHASE E — APPLICATION REVEAL
        phase = StartupAnimationPhase.APPLICATION_REVEAL
        val outAlpha = launch {
            containerAlpha.animateTo(
                targetValue = 0f,
                animationSpec = tween(tokens.motion.splashRevealMs, easing = tokens.motion.decelerateEasing)
            )
        }
        val outScale = launch {
            containerScale.animateTo(
                targetValue = if (reducedMotion) 1f else 1.03f,
                animationSpec = tween(tokens.motion.splashRevealMs, easing = tokens.motion.decelerateEasing)
            )
        }
        outAlpha.join()
        outScale.join()
        phase = StartupAnimationPhase.COMPLETED
        latestOnRevealComplete()
    }

    val backdropColor = Color(0xFF080E1A)
    val accentCyan = tokens.colors.primaryAccent
    val accentEmerald = tokens.colors.secondaryAccent

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = containerAlpha.value
                scaleX = containerScale.value
                scaleY = containerScale.value
            }
            .background(backdropColor)
            .statusBarsPadding()
            .semantics {
                contentDescription = "Super Mixed Multi Model startup animation, phase ${phase.name}"
            }
            .testTag("startup_splash_overlay"),
        contentAlignment = Alignment.Center
    ) {
        // Subtle ambient radial glow strictly synchronized with logo colors
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension * 0.42f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentCyan.copy(alpha = 0.14f * logoAlpha.value),
                        accentEmerald.copy(alpha = 0.06f * logoAlpha.value),
                        Color.Transparent
                    ),
                    center = center,
                    radius = radius
                ),
                center = center,
                radius = radius
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = tokens.spacing.xl)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(tokens.icons.splashLogo + 28.dp)
            ) {
                // Supporting orbital arc visible only during active rotation & settlement
                if (haloAlpha.value > 0.01f && !reducedMotion) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokeWidth = 2.5.dp.toPx()
                        val inset = strokeWidth * 2f
                        val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
                        drawArc(
                            brush = Brush.sweepGradient(
                                listOf(
                                    Color.Transparent,
                                    accentCyan.copy(alpha = haloAlpha.value),
                                    accentEmerald.copy(alpha = haloAlpha.value),
                                    Color.Transparent
                                )
                            ),
                            startAngle = logoRotation.value - 90f,
                            sweepAngle = arcSweep.value.coerceAtLeast(36f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                        )
                    }
                }

                Image(
                    painter = painterResource(id = R.drawable.img_super_mixed_logo),
                    contentDescription = stringResource(id = R.string.brand_header),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(tokens.icons.splashLogo)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            alpha = logoAlpha.value
                            scaleX = logoScale.value
                            scaleY = logoScale.value
                            rotationZ = if (reducedMotion) 0f else logoRotation.value
                        }
                        .clip(CircleShape)
                        .border(
                            width = 1.5.dp,
                            brush = Brush.linearGradient(
                                listOf(
                                    accentCyan.copy(alpha = 0.65f),
                                    accentEmerald.copy(alpha = 0.55f)
                                )
                            ),
                            shape = CircleShape
                        )
                        .testTag("startup_splash_logo")
                )
            }

            Spacer(modifier = Modifier.height(tokens.spacing.xl))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer {
                    alpha = titleAlpha.value
                    translationY = titleOffsetY.value
                }
            ) {
                Text(
                    text = stringResource(id = R.string.brand_header),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFF1F5F9),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("startup_splash_title")
                )
                Spacer(modifier = Modifier.height(tokens.spacing.sm))
                Surface(
                    color = Color(0xFF0D3554).copy(alpha = 0.72f),
                    shape = RoundedCornerShape(tokens.radii.pill),
                    modifier = Modifier.border(
                        width = 1.dp,
                        color = accentCyan.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(tokens.radii.pill)
                    )
                ) {
                    Text(
                        text = stringResource(id = R.string.zero_cost_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = accentCyan,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}
