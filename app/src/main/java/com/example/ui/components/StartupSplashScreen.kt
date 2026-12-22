package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.BluishRainbowCyan
import com.example.ui.theme.BluishRainbowIndigo
import com.example.ui.theme.BluishRainbowLavender
import com.example.ui.theme.BluishRainbowRoyal
import com.example.ui.theme.BluishRainbowSky
import com.example.ui.theme.BluishRainbowViolet
import com.example.ui.theme.PureWhiteBackground
import com.example.ui.theme.RainbowBlue
import com.example.ui.theme.RainbowCyan
import com.example.ui.theme.RainbowGreen
import com.example.ui.theme.RainbowGreenDeep
import com.example.ui.theme.RainbowIndigo
import com.example.ui.theme.RainbowOrange
import com.example.ui.theme.RainbowRed
import com.example.ui.theme.RainbowViolet
import com.example.ui.theme.RainbowYellow
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class StartupAnimationPhase {
    BRAND_ENTRY,
    CIRCULAR_ROTATION,
    FINAL_SETTLEMENT,
    BRAND_RECOGNITION,
    APPLICATION_REVEAL,
    COMPLETED
}

/**
 * Pure Clean White (#FFFFFF) fluid 60fps+ Rainbow Aurora Orb / Morphing Spectrum Ring splash screen.
 * Preserves all phase milestones for non-blocking startup and reduced-motion accessibility.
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
    val titleAlpha = remember { Animatable(0f) }
    val titleOffsetY = remember { Animatable(if (reducedMotion) 0f else 18f) }
    val containerAlpha = remember { Animatable(1f) }
    val containerScale = remember { Animatable(1f) }

    val infiniteTransition = rememberInfiniteTransition(label = "rainbow_aurora_orb")
    val orbAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora_rotation"
    )
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora_morph_phase"
    )
    val breathScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "aurora_breath"
    )

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            phase = StartupAnimationPhase.BRAND_ENTRY
            logoAlpha.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            logoScale.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            phase = StartupAnimationPhase.BRAND_RECOGNITION
            titleAlpha.animateTo(1f, tween(200, easing = FastOutSlowInEasing))
            delay(200L)
        } else {
            // Phase A — Brand Entry (~350ms)
            phase = StartupAnimationPhase.BRAND_ENTRY
            val a1 = launch { logoAlpha.animateTo(1f, tween(350, easing = tokens.motion.decelerateEasing)) }
            val a2 = launch { logoScale.animateTo(1f, tween(350, easing = tokens.motion.standardEasing)) }
            a1.join()
            a2.join()

            // Phase B — Fluid Rainbow Aurora Orbit (~700ms)
            phase = StartupAnimationPhase.CIRCULAR_ROTATION
            delay(700L)

            // Phase C — Settle (~250ms)
            phase = StartupAnimationPhase.FINAL_SETTLEMENT
            delay(250L)

            // Phase D — Title & Creator Gradient Reveal (~450ms)
            phase = StartupAnimationPhase.BRAND_RECOGNITION
            val t1 = launch { titleAlpha.animateTo(1f, tween(350, easing = tokens.motion.standardEasing)) }
            val t2 = launch { titleOffsetY.animateTo(0f, tween(350, easing = tokens.motion.standardEasing)) }
            t1.join()
            t2.join()
            delay(220L)
        }

        while (!latestIsAppInitialized) {
            delay(40L)
        }

        // Phase E — Smooth Fade & Scale Reveal (~300ms)
        phase = StartupAnimationPhase.APPLICATION_REVEAL
        val out1 = launch { containerAlpha.animateTo(0f, tween(300, easing = tokens.motion.decelerateEasing)) }
        val out2 = launch { containerScale.animateTo(if (reducedMotion) 1f else 1.04f, tween(300, easing = tokens.motion.decelerateEasing)) }
        out1.join()
        out2.join()
        phase = StartupAnimationPhase.COMPLETED
        latestOnRevealComplete()
    }

    val sweepColors = remember {
        listOf(
            RainbowRed,
            RainbowOrange,
            RainbowYellow,
            RainbowGreen,
            RainbowCyan,
            RainbowIndigo,
            RainbowViolet,
            RainbowRed
        )
    }

    val titleRainbowBrush = remember {
        Brush.linearGradient(
            colors = listOf(
                RainbowRed,
                RainbowOrange,
                RainbowYellow,
                RainbowGreenDeep,
                RainbowBlue,
                RainbowIndigo,
                RainbowViolet
            )
        )
    }

    val creatorBluishRainbowBrush = remember {
        Brush.linearGradient(
            colors = listOf(
                BluishRainbowCyan,
                BluishRainbowSky,
                BluishRainbowRoyal,
                BluishRainbowIndigo,
                BluishRainbowViolet,
                BluishRainbowLavender
            )
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = containerAlpha.value
                scaleX = containerScale.value
                scaleY = containerScale.value
            }
            .background(PureWhiteBackground)
            .statusBarsPadding()
            .semantics {
                contentDescription = "Super Mixed Multi Model startup animation, phase ${phase.name}"
            }
            .testTag("startup_splash_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            // Fluid Rainbow Aurora Orb & Morphing Spectrum Ring
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(210.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = logoAlpha.value
                            val s = if (reducedMotion) 1f else breathScale
                            scaleX = s
                            scaleY = s
                        }
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val baseRadius = size.minDimension * 0.36f
                    val activeAngle = if (reducedMotion) 0f else orbAngle
                    val activeWave = if (reducedMotion) 0f else wavePhase

                    // Soft radial rainbow aura halo
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                RainbowCyan.copy(alpha = 0.22f),
                                RainbowViolet.copy(alpha = 0.14f),
                                RainbowOrange.copy(alpha = 0.08f),
                                Color.Transparent
                            ),
                            center = Offset(cx, cy),
                            radius = size.minDimension * 0.5f
                        ),
                        center = Offset(cx, cy),
                        radius = size.minDimension * 0.5f
                    )

                    // Morphing concentric rainbow ribbons (3 soft fluid petals)
                    repeat(3) { layerIdx ->
                        val ribbonPath = Path()
                        val steps = 72
                        val layerRadius = baseRadius + (layerIdx * 8.dp.toPx())
                        val amp = (5.5f + layerIdx * 2f).dp.toPx()
                        val freq = 3 + layerIdx
                        val phaseOffset = activeWave + layerIdx * 1.4f
                        for (i in 0..steps) {
                            val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
                            val wobble = sin(theta * freq + phaseOffset) * amp * (if (reducedMotion) 0.15f else 1f)
                            val r = layerRadius + wobble
                            val x = cx + cos(theta) * r
                            val y = cy + sin(theta) * r
                            if (i == 0) ribbonPath.moveTo(x, y) else ribbonPath.lineTo(x, y)
                        }
                        ribbonPath.close()
                        rotate(degrees = activeAngle * (if (layerIdx % 2 == 0) 1f else -0.7f), pivot = Offset(cx, cy)) {
                            drawPath(
                                path = ribbonPath,
                                brush = Brush.sweepGradient(colors = sweepColors, center = Offset(cx, cy)),
                                alpha = 0.34f - (layerIdx * 0.08f),
                                style = Stroke(width = (3.5f - layerIdx * 0.6f).dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }

                    // Primary vivid rotating sweep-gradient ring
                    rotate(degrees = activeAngle, pivot = Offset(cx, cy)) {
                        val ringStroke = 5.dp.toPx()
                        val ringDiameter = baseRadius * 2f + 2.dp.toPx()
                        drawArc(
                            brush = Brush.sweepGradient(colors = sweepColors, center = Offset(cx, cy)),
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(cx - ringDiameter / 2f, cy - ringDiameter / 2f),
                            size = Size(ringDiameter, ringDiameter),
                            style = Stroke(width = ringStroke, cap = StrokeCap.Round)
                        )
                    }
                }

                // Centered crisp app emblem
                Image(
                    painter = painterResource(id = R.drawable.img_super_mixed_logo),
                    contentDescription = stringResource(id = R.string.brand_header),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(104.dp)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            alpha = logoAlpha.value
                            scaleX = logoScale.value
                            scaleY = logoScale.value
                        }
                        .clip(CircleShape)
                        .background(PureWhiteBackground)
                        .border(
                            width = 3.dp,
                            color = PureWhiteBackground,
                            shape = CircleShape
                        )
                        .testTag("startup_splash_logo")
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // Exact Typography & Gradient Order
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer {
                    alpha = titleAlpha.value
                    translationY = titleOffsetY.value
                }
            ) {
                Text(
                    text = "SUPER MIXED MULTI MODEL",
                    style = TextStyle(
                        brush = titleRainbowBrush,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.2.sp,
                        textAlign = TextAlign.Center
                    ),
                    modifier = Modifier.testTag("startup_splash_title")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Created by Sandeep Bhattacharya",
                    style = TextStyle(
                        brush = creatorBluishRainbowBrush,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.3.sp,
                        textAlign = TextAlign.Center
                    ),
                    modifier = Modifier.testTag("startup_splash_creator")
                )
            }
        }
    }
}
