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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import java.util.concurrent.atomic.AtomicBoolean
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
 * Deterministic timeline constants for the 15.0-second cinematic startup sequence.
 */
object StartupSplashTimeline {
    const val BRAND_ENTRY_MS = 3_000L
    const val CIRCULAR_ROTATION_MS = 4_000L
    const val FINAL_SETTLEMENT_MS = 4_000L
    const val BRAND_RECOGNITION_MS = 3_200L
    const val APPLICATION_REVEAL_MS = 800L
    const val SKIP_PILL_DELAY_MS = 1_500L
    const val TOTAL_DURATION_MS =
        BRAND_ENTRY_MS + CIRCULAR_ROTATION_MS + FINAL_SETTLEMENT_MS + BRAND_RECOGNITION_MS + APPLICATION_REVEAL_MS
}

private data class OrbitalParticleSeed(
    val radiusFactor: Float,
    val angleOffsetRad: Float,
    val speedMultiplier: Float,
    val sizeDp: Float,
    val baseAlpha: Float,
    val colorIndex: Int,
    val wobblePhase: Float
)

/**
 * Cinema-grade 15.0-second hardware-accelerated volumetric lighting & multi-phase motion sequence.
 * Preserves exact brand assets, test tags, accessibility semantics, and reduced-motion fast exit.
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
    val hasCompleted = remember { AtomicBoolean(false) }

    var phase by remember { mutableStateOf(StartupAnimationPhase.BRAND_ENTRY) }
    var skipRequested by remember { mutableStateOf(false) }

    // Core choreography animatables (GPU-backed via graphicsLayer)
    val backdropReveal = remember { Animatable(if (reducedMotion) 1f else 0f) }
    val logoAlpha = remember { Animatable(0f) }
    val logoScale = remember { Animatable(if (reducedMotion) 0.96f else 0.62f) }
    val haloBloom = remember { Animatable(if (reducedMotion) 0.5f else 0f) }
    val orbitalEnergy = remember { Animatable(if (reducedMotion) 0.25f else 0f) }
    val ringPhaseLock = remember { Animatable(0f) }
    val borderShimmer = remember { Animatable(-1f) }
    val shockwave1 = remember { Animatable(0f) }
    val shockwave2 = remember { Animatable(0f) }
    val titleAlpha = remember { Animatable(0f) }
    val titleOffsetY = remember { Animatable(if (reducedMotion) 0f else 24f) }
    val titleSpacing = remember { Animatable(if (reducedMotion) 1.2f else 2.6f) }
    val creatorAlpha = remember { Animatable(0f) }
    val creatorOffsetY = remember { Animatable(if (reducedMotion) 0f else 12f) }
    val skipPillAlpha = remember { Animatable(0f) }
    val containerAlpha = remember { Animatable(1f) }
    val containerScale = remember { Animatable(1f) }

    val infiniteTransition = rememberInfiniteTransition(label = "super_mixed_cinematic_splash")
    val orbAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4_800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_rotation"
    )
    val rayAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "volumetric_ray_rotation"
    )
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "aurora_wave_phase"
    )
    val breathScale by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.055f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "halo_breath"
    )
    val shimmerDrift by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3_200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "typography_shimmer"
    )

    // Fade in subtle Skip pill after 1,500 ms (normal mode only)
    LaunchedEffect(reducedMotion, skipRequested) {
        if (!reducedMotion && !skipRequested) {
            delay(StartupSplashTimeline.SKIP_PILL_DELAY_MS)
            skipPillAlpha.animateTo(1f, tween(350, easing = FastOutSlowInEasing))
        } else if (skipRequested) {
            skipPillAlpha.animateTo(0f, tween(150))
        }
    }

    // Master 15,000 ms cinematic phase controller
    LaunchedEffect(reducedMotion, skipRequested) {
        if (hasCompleted.get()) return@LaunchedEffect

        if (skipRequested) {
            while (!latestIsAppInitialized) {
                delay(40L)
            }
            phase = StartupAnimationPhase.APPLICATION_REVEAL
            val outAlpha = launch { containerAlpha.animateTo(0f, tween(400, easing = tokens.motion.decelerateEasing)) }
            val outScale = launch { containerScale.animateTo(1.06f, tween(400, easing = tokens.motion.decelerateEasing)) }
            outAlpha.join()
            outScale.join()
            phase = StartupAnimationPhase.COMPLETED
            if (hasCompleted.compareAndSet(false, true)) {
                latestOnRevealComplete()
            }
            return@LaunchedEffect
        }

        if (reducedMotion) {
            phase = StartupAnimationPhase.BRAND_ENTRY
            val l1 = launch { logoAlpha.animateTo(1f, tween(200, easing = FastOutSlowInEasing)) }
            val l2 = launch { logoScale.animateTo(1f, tween(200, easing = FastOutSlowInEasing)) }
            l1.join()
            l2.join()

            phase = StartupAnimationPhase.BRAND_RECOGNITION
            val t1 = launch { titleAlpha.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
            val c1 = launch { creatorAlpha.animateTo(1f, tween(180, easing = FastOutSlowInEasing)) }
            t1.join()
            c1.join()
            delay(100L)

            while (!latestIsAppInitialized) {
                delay(40L)
            }
            phase = StartupAnimationPhase.APPLICATION_REVEAL
            containerAlpha.animateTo(0f, tween(220, easing = FastOutSlowInEasing))
            phase = StartupAnimationPhase.COMPLETED
            if (hasCompleted.compareAndSet(false, true)) {
                latestOnRevealComplete()
            }
            return@LaunchedEffect
        }

        // Phase 1: 0–3,000 ms — BRAND_ENTRY (Awakening & Volumetric Light)
        phase = StartupAnimationPhase.BRAND_ENTRY
        val p1 = launch {
            backdropReveal.animateTo(1f, tween(2_600, easing = FastOutSlowInEasing))
        }
        val p2 = launch {
            logoAlpha.animateTo(1f, tween(1_100, easing = tokens.motion.decelerateEasing))
        }
        val p3 = launch {
            logoScale.animateTo(1.03f, tween(1_400, easing = FastOutSlowInEasing))
            logoScale.animateTo(1f, tween(600, easing = tokens.motion.standardEasing))
        }
        val p4 = launch {
            haloBloom.animateTo(0.85f, tween(2_400, easing = FastOutSlowInEasing))
        }
        val p5 = launch {
            orbitalEnergy.animateTo(0.55f, tween(2_800, easing = FastOutSlowInEasing))
        }
        delay(StartupSplashTimeline.BRAND_ENTRY_MS)
        p1.join(); p2.join(); p3.join(); p4.join(); p5.join()

        // Phase 2: 3,000–7,000 ms — CIRCULAR_ROTATION (Neural Core & Orbital Energy Rings)
        phase = StartupAnimationPhase.CIRCULAR_ROTATION
        val energyJob = launch {
            orbitalEnergy.animateTo(1f, tween(1_400, easing = FastOutSlowInEasing))
        }
        val bloomJob = launch {
            haloBloom.animateTo(1f, tween(2_000, easing = FastOutSlowInEasing))
        }
        delay(StartupSplashTimeline.CIRCULAR_ROTATION_MS)
        energyJob.join(); bloomJob.join()

        // Phase 3: 7,000–11,000 ms — FINAL_SETTLEMENT (Precision Alignment & Metallic Light Sweep)
        phase = StartupAnimationPhase.FINAL_SETTLEMENT
        val lockJob = launch {
            ringPhaseLock.animateTo(1f, tween(2_200, easing = FastOutSlowInEasing))
        }
        val shimmerJob = launch {
            delay(350L)
            borderShimmer.snapTo(-1.2f)
            borderShimmer.animateTo(1.6f, tween(1_900, easing = FastOutSlowInEasing))
        }
        val ripple1Job = launch {
            delay(500L)
            shockwave1.snapTo(0f)
            shockwave1.animateTo(1f, tween(2_100, easing = tokens.motion.decelerateEasing))
        }
        val ripple2Job = launch {
            delay(1_150L)
            shockwave2.snapTo(0f)
            shockwave2.animateTo(1f, tween(2_100, easing = tokens.motion.decelerateEasing))
        }
        delay(StartupSplashTimeline.FINAL_SETTLEMENT_MS)
        lockJob.join(); shimmerJob.join(); ripple1Job.join(); ripple2Job.join()

        // Phase 4: 11,000–14,200 ms — BRAND_RECOGNITION (Cinematic Typography & Hold)
        phase = StartupAnimationPhase.BRAND_RECOGNITION
        val tAlphaJob = launch {
            titleAlpha.animateTo(1f, tween(850, easing = tokens.motion.standardEasing))
        }
        val tRiseJob = launch {
            titleOffsetY.animateTo(0f, tween(900, easing = FastOutSlowInEasing))
        }
        val tSpaceJob = launch {
            titleSpacing.animateTo(1.2f, tween(1_100, easing = FastOutSlowInEasing))
        }
        val cAlphaJob = launch {
            delay(480L)
            creatorAlpha.animateTo(1f, tween(820, easing = tokens.motion.standardEasing))
        }
        val cRiseJob = launch {
            delay(480L)
            creatorOffsetY.animateTo(0f, tween(850, easing = FastOutSlowInEasing))
        }
        delay(StartupSplashTimeline.BRAND_RECOGNITION_MS)
        tAlphaJob.join(); tRiseJob.join(); tSpaceJob.join(); cAlphaJob.join(); cRiseJob.join()

        // Hold only if app initialization is still finishing
        while (!latestIsAppInitialized) {
            delay(40L)
        }

        // Phase 5: 14,200–15,000 ms — APPLICATION_REVEAL (Seamless Portal Exit)
        phase = StartupAnimationPhase.APPLICATION_REVEAL
        val outAlpha = launch {
            containerAlpha.animateTo(
                0f,
                tween(StartupSplashTimeline.APPLICATION_REVEAL_MS.toInt(), easing = tokens.motion.decelerateEasing)
            )
        }
        val outScale = launch {
            containerScale.animateTo(
                1.06f,
                tween(StartupSplashTimeline.APPLICATION_REVEAL_MS.toInt(), easing = tokens.motion.decelerateEasing)
            )
        }
        outAlpha.join()
        outScale.join()
        phase = StartupAnimationPhase.COMPLETED
        if (hasCompleted.compareAndSet(false, true)) {
            latestOnRevealComplete()
        }
    }

    // Pre-allocated palettes, Paths, and deterministic orbital particle seeds (zero DrawScope allocations)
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
    val particleColors = remember {
        listOf(
            RainbowCyan,
            RainbowBlue,
            RainbowViolet,
            RainbowOrange,
            RainbowGreen,
            RainbowIndigo
        )
    }
    val titleColors = remember {
        listOf(
            RainbowRed,
            RainbowOrange,
            RainbowYellow,
            RainbowGreenDeep,
            RainbowBlue,
            RainbowIndigo,
            RainbowViolet
        )
    }
    val creatorColors = remember {
        listOf(
            BluishRainbowCyan,
            BluishRainbowSky,
            BluishRainbowRoyal,
            BluishRainbowIndigo,
            BluishRainbowViolet,
            BluishRainbowLavender
        )
    }
    val ribbonPaths = remember { List(3) { Path() } }
    val particles = remember {
        List(32) { i ->
            val t = i.toFloat() / 32f
            OrbitalParticleSeed(
                radiusFactor = 0.36f + ((i * 7) % 11) * 0.014f,
                angleOffsetRad = t * (2f * PI.toFloat()),
                speedMultiplier = if (i % 2 == 0) 0.85f + (i % 4) * 0.14f else -(0.65f + (i % 5) * 0.11f),
                sizeDp = 1.8f + (i % 4) * 0.9f,
                baseAlpha = 0.35f + ((i * 3) % 7) * 0.08f,
                colorIndex = i % 6,
                wobblePhase = i * 0.77f
            )
        }
    }

    val auraBackdropStart = remember { Color(0xFFEFF4FF) }
    val auraBackdropEdge = remember { Color(0xFFDBE4F8) }
    val titleShift = shimmerDrift * 240f
    val titleRainbowBrush = remember(titleShift) {
        Brush.linearGradient(
            colors = titleColors,
            start = Offset(-120f + titleShift, 0f),
            end = Offset(720f + titleShift, 0f)
        )
    }
    val creatorShift = shimmerDrift * 180f
    val creatorBluishRainbowBrush = remember(creatorShift) {
        Brush.linearGradient(
            colors = creatorColors,
            start = Offset(480f - creatorShift, 0f),
            end = Offset(-80f + creatorShift * 0.5f, 0f)
        )
    }

    val currentBgCenter = lerp(auraBackdropStart, PureWhiteBackground, backdropReveal.value)
    val currentBgEdge = lerp(auraBackdropEdge, Color(0xFFF7FAFF), backdropReveal.value)

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = containerAlpha.value
                scaleX = containerScale.value
                scaleY = containerScale.value
            }
            .background(
                brush = Brush.radialGradient(
                    colors = listOf(currentBgCenter, currentBgEdge, PureWhiteBackground)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .semantics {
                contentDescription = "Super Mixed Multi Model startup animation, phase ${phase.name}"
            }
            .testTag("startup_splash_overlay"),
        contentAlignment = Alignment.Center
    ) {
        // Full-bleed volumetric radial light rays backdrop (hardware Canvas)
        if (!reducedMotion) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = (0.28f + backdropReveal.value * 0.34f) * (1f - ringPhaseLock.value * 0.25f)
                    }
            ) {
                val cx = size.width / 2f
                val cy = size.height * 0.45f
                val maxR = size.maxDimension * 0.65f
                val rayCount = 12
                rotate(degrees = rayAngle, pivot = Offset(cx, cy)) {
                    for (r in 0 until rayCount) {
                        val a = r * (360f / rayCount)
                        val rayColor = if (r % 2 == 0) {
                            RainbowCyan.copy(alpha = 0.08f)
                        } else {
                            RainbowViolet.copy(alpha = 0.06f)
                        }
                        drawArc(
                            color = rayColor,
                            startAngle = a,
                            sweepAngle = 11f,
                            useCenter = true,
                            topLeft = Offset(cx - maxR, cy - maxR),
                            size = Size(maxR * 2f, maxR * 2f)
                        )
                    }
                }
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            // Multi-layered Volumetric Neural Core & Orbital Energy Rings
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(256.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = logoAlpha.value.coerceIn(0f, 1f)
                            val s = if (reducedMotion) 1f else (0.94f + haloBloom.value * 0.06f) * breathScale
                            scaleX = s
                            scaleY = s
                        }
                ) {
                    val cx = size.width / 2f
                    val cy = size.height / 2f
                    val minDim = size.minDimension
                    val baseRadius = minDim * 0.30f
                    val activeAngle = if (reducedMotion) 0f else orbAngle
                    val activeWave = if (reducedMotion) 0f else wavePhase
                    val lockFactor = ringPhaseLock.value
                    val energy = orbitalEnergy.value

                    // Deep volumetric radial bloom behind emblem
                    val haloRadius = minDim * (0.44f + haloBloom.value * 0.06f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                RainbowCyan.copy(alpha = 0.28f * haloBloom.value),
                                RainbowViolet.copy(alpha = 0.18f * haloBloom.value),
                                RainbowOrange.copy(alpha = 0.09f * haloBloom.value),
                                Color.Transparent
                            ),
                            center = Offset(cx, cy),
                            radius = haloRadius
                        ),
                        center = Offset(cx, cy),
                        radius = haloRadius
                    )

                    // 2 subtle outward shockwave ripples during FINAL_SETTLEMENT
                    if (!reducedMotion) {
                        val s1 = shockwave1.value
                        if (s1 > 0f && s1 < 1f) {
                            drawCircle(
                                color = RainbowCyan.copy(alpha = (1f - s1) * 0.42f),
                                radius = baseRadius + s1 * minDim * 0.22f,
                                center = Offset(cx, cy),
                                style = Stroke(width = (3.5f * (1f - s1)).coerceAtLeast(0.5f).dp.toPx())
                            )
                        }
                        val s2 = shockwave2.value
                        if (s2 > 0f && s2 < 1f) {
                            drawCircle(
                                color = RainbowViolet.copy(alpha = (1f - s2) * 0.36f),
                                radius = baseRadius + s2 * minDim * 0.24f,
                                center = Offset(cx, cy),
                                style = Stroke(width = (3.0f * (1f - s2)).coerceAtLeast(0.5f).dp.toPx())
                            )
                        }
                    }

                    // Inner precision ticks ring (counter-rotating)
                    val innerTickRadius = baseRadius * 0.87f
                    val tickCount = 36
                    val tickRot = if (reducedMotion) 0f else -activeAngle * 0.55f * (1f - lockFactor * 0.65f)
                    rotate(degrees = tickRot, pivot = Offset(cx, cy)) {
                        for (t in 0 until tickCount) {
                            val angleRad = (t * (360f / tickCount)) * (PI.toFloat() / 180f)
                            val major = t % 3 == 0
                            val tickLen = (if (major) 6.5f else 3.2f).dp.toPx()
                            val r0 = innerTickRadius - tickLen * 0.5f
                            val r1 = innerTickRadius + tickLen * 0.5f
                            drawLine(
                                color = if (major) RainbowBlue.copy(alpha = 0.5f * energy) else RainbowCyan.copy(alpha = 0.28f * energy),
                                start = Offset(cx + cos(angleRad) * r0, cy + sin(angleRad) * r0),
                                end = Offset(cx + cos(angleRad) * r1, cy + sin(angleRad) * r1),
                                strokeWidth = (if (major) 1.8f else 1.1f).dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }

                    // Middle segmented arc energy ring
                    val midDiameter = baseRadius * 2f + 16.dp.toPx()
                    val midTopLeft = Offset(cx - midDiameter / 2f, cy - midDiameter / 2f)
                    val midRot = if (reducedMotion) 0f else activeAngle * 1.15f * (1f - lockFactor * 0.55f)
                    rotate(degrees = midRot, pivot = Offset(cx, cy)) {
                        val arcBrush = Brush.sweepGradient(colors = sweepColors, center = Offset(cx, cy))
                        for (seg in 0 until 4) {
                            drawArc(
                                brush = arcBrush,
                                startAngle = seg * 90f + 12f,
                                sweepAngle = 46f + lockFactor * 16f,
                                useCenter = false,
                                topLeft = midTopLeft,
                                size = Size(midDiameter, midDiameter),
                                alpha = 0.25f + energy * 0.45f,
                                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }

                    // Outer morphing fluid rainbow aurora ribbons (reusing pre-allocated Path instances)
                    val stepCount = 64
                    val wobbleDamp = (1f - lockFactor * 0.58f) * (if (reducedMotion) 0.15f else 1f)
                    val ribbonBrush = Brush.sweepGradient(colors = sweepColors, center = Offset(cx, cy))
                    for (layerIdx in 0 until 3) {
                        val path = ribbonPaths[layerIdx]
                        path.reset()
                        val layerRadius = baseRadius + ((14f + layerIdx * 9f).dp.toPx())
                        val amp = (5.0f + layerIdx * 1.8f).dp.toPx() * wobbleDamp
                        val freq = 3 + layerIdx
                        val phaseOffset = activeWave + layerIdx * 1.35f
                        for (i in 0..stepCount) {
                            val theta = (i.toFloat() / stepCount) * (2f * PI.toFloat())
                            val wobble = sin(theta * freq + phaseOffset) * amp
                            val r = layerRadius + wobble
                            val x = cx + cos(theta) * r
                            val y = cy + sin(theta) * r
                            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        path.close()
                        val layerDeg = activeAngle * (if (layerIdx % 2 == 0) 1f else -0.72f) * (1f - lockFactor * 0.4f)
                        rotate(degrees = layerDeg, pivot = Offset(cx, cy)) {
                            drawPath(
                                path = path,
                                brush = ribbonBrush,
                                alpha = (0.34f - layerIdx * 0.08f) * (0.4f + energy * 0.6f),
                                style = Stroke(width = (3.0f - layerIdx * 0.55f).dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }

                    // 32 orbiting luminous micro-particles with depth alpha & radial trails
                    if (!reducedMotion && energy > 0.05f) {
                        val angleRadBase = activeAngle * (PI.toFloat() / 180f)
                        particles.forEach { p ->
                            val theta = p.angleOffsetRad + angleRadBase * p.speedMultiplier
                            val radialPulse = sin(activeWave + p.wobblePhase) * 3.dp.toPx() * (1f - lockFactor * 0.6f)
                            val pr = minDim * p.radiusFactor + radialPulse
                            val px = cx + cos(theta) * pr
                            val py = cy + sin(theta) * pr
                            val depthAlpha = (p.baseAlpha * (0.65f + 0.35f * sin(theta + activeWave)) * energy).coerceIn(0f, 0.9f)
                            val col = particleColors[p.colorIndex]

                            // Subtle trail arc behind each particle
                            val tailTheta = theta - (if (p.speedMultiplier >= 0f) 0.16f else -0.16f)
                            drawLine(
                                color = col.copy(alpha = depthAlpha * 0.45f),
                                start = Offset(cx + cos(tailTheta) * pr, cy + sin(tailTheta) * pr),
                                end = Offset(px, py),
                                strokeWidth = (p.sizeDp * 0.55f).dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            drawCircle(
                                color = col.copy(alpha = depthAlpha),
                                radius = p.sizeDp.dp.toPx(),
                                center = Offset(px, py)
                            )
                        }
                    }

                    // Primary vivid rotating sweep-gradient ring + crisp specular highlight
                    rotate(degrees = activeAngle, pivot = Offset(cx, cy)) {
                        val ringStroke = 5.dp.toPx()
                        val ringDiameter = baseRadius * 2f + 2.dp.toPx()
                        val ringTopLeft = Offset(cx - ringDiameter / 2f, cy - ringDiameter / 2f)
                        drawArc(
                            brush = ribbonBrush,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = ringTopLeft,
                            size = Size(ringDiameter, ringDiameter),
                            style = Stroke(width = ringStroke, cap = StrokeCap.Round)
                        )
                        // Moving specular glint along ring edge
                        drawArc(
                            color = Color.White.copy(alpha = 0.72f * energy),
                            startAngle = 210f,
                            sweepAngle = 34f,
                            useCenter = false,
                            topLeft = ringTopLeft,
                            size = Size(ringDiameter, ringDiameter),
                            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                // Centered crisp app emblem with diagonal metallic shimmer sweep
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(116.dp)
                        .aspectRatio(1f)
                        .graphicsLayer {
                            alpha = logoAlpha.value
                            scaleX = logoScale.value
                            scaleY = logoScale.value
                        }
                        .clip(CircleShape)
                        .background(PureWhiteBackground)
                        .border(width = 3.dp, color = PureWhiteBackground, shape = CircleShape)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_super_mixed_logo),
                        contentDescription = stringResource(id = R.string.brand_header),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .testTag("startup_splash_logo")
                    )
                    if (!reducedMotion && borderShimmer.value > -0.95f && borderShimmer.value < 1.55f) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val sx = size.width * borderShimmer.value
                            drawRect(
                                brush = Brush.linearGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.White.copy(alpha = 0.62f),
                                        Color.Transparent
                                    ),
                                    start = Offset(sx - size.width * 0.25f, 0f),
                                    end = Offset(sx + size.width * 0.25f, size.height)
                                )
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            // Exact Typography & Gradient Order with Shimmer Drift
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "SUPER MIXED MULTI MODEL",
                    style = TextStyle(
                        brush = titleRainbowBrush,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = titleSpacing.value.sp,
                        textAlign = TextAlign.Center
                    ),
                    modifier = Modifier
                        .graphicsLayer {
                            alpha = titleAlpha.value
                            translationY = titleOffsetY.value
                        }
                        .testTag("startup_splash_title")
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Created by Sandeep Bhattacharya",
                    style = TextStyle(
                        brush = creatorBluishRainbowBrush,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.35.sp,
                        textAlign = TextAlign.Center
                    ),
                    modifier = Modifier
                        .graphicsLayer {
                            alpha = creatorAlpha.value
                            translationY = creatorOffsetY.value
                        }
                        .testTag("startup_splash_creator")
                )
            }
        }

        // Minimal frosted Skip pill in bottom-right corner (fades in after 1,500 ms)
        if (!reducedMotion && skipPillAlpha.value > 0.01f) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                shape = RoundedCornerShape(999.dp),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(horizontal = 20.dp, vertical = 20.dp)
                    .graphicsLayer { alpha = skipPillAlpha.value }
                    .border(
                        width = 1.dp,
                        color = tokens.colors.border.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(999.dp)
                    )
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(999.dp))
                    .clickable(role = Role.Button) { skipRequested = true }
                    .testTag("startup_splash_skip_button")
            ) {
                Text(
                    text = "Skip",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.primaryText,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }
        }
    }
}
