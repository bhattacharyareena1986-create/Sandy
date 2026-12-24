package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.rememberReducedMotion

/**
 * Smooth cinematic shimmer + orbiting gradient pulse card for active Video & Image generation jobs.
 * Guarantees displayed progress never animates backward for the same [jobKey].
 */
@Composable
fun CinematicGenerationLoaderCard(
    title: String,
    prompt: String,
    progressPercent: Int,
    aspectRatioFloat: Float = 16f / 9f,
    subtitle: String = "Running in background • Safe to switch tabs",
    modifier: Modifier = Modifier,
    testTag: String = "video_job_progress_card",
    jobKey: String? = null
) {
    val reducedMotion = rememberReducedMotion()
    var highWaterProgress by remember(jobKey) { mutableIntStateOf(progressPercent.coerceIn(0, 100)) }
    val clampedIncoming = progressPercent.coerceIn(0, 100)
    if (clampedIncoming > highWaterProgress) {
        highWaterProgress = clampedIncoming
    }
    val safeProgress = highWaterProgress
    val transition = rememberInfiniteTransition(label = "cinematic_gen_loader")
    val shimmerOffset by transition.animateFloat(
        initialValue = -1f,
        targetValue = 2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_sweep"
    )
    val orbitAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbit_ring"
    )
    val pulseAlpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_alpha"
    )

    val gradientColors = listOf(
        Color(0xFF1A73E8),
        Color(0xFF7C4DFF),
        Color(0xFF00B8D4),
        Color(0xFF1A73E8)
    )

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.8f), RoundedCornerShape(20.dp))
            .testTag(testTag)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatioFloat.coerceIn(0.85f, 1.9f))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFF3F6FC)),
                contentAlignment = Alignment.Center
            ) {
                if (!reducedMotion) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val sweepX = size.width * shimmerOffset
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color(0xFFEFF3FA),
                                    Color(0xFFE2ECFF),
                                    Color(0xFFEDE7F6),
                                    Color(0xFFEFF3FA)
                                ),
                                start = Offset(sweepX - size.width * 0.6f, 0f),
                                end = Offset(sweepX + size.width * 0.6f, size.height)
                            )
                        )
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val outerR = size.minDimension * 0.25f
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0xFF1A73E8).copy(alpha = 0.20f * pulseAlpha),
                                    Color(0xFF7C4DFF).copy(alpha = 0.14f * pulseAlpha),
                                    Color.Transparent
                                ),
                                center = Offset(cx, cy),
                                radius = outerR * 1.9f
                            ),
                            center = Offset(cx, cy),
                            radius = outerR * 1.9f
                        )
                        rotate(degrees = orbitAngle, pivot = Offset(cx, cy)) {
                            drawCircle(
                                brush = Brush.sweepGradient(colors = gradientColors, center = Offset(cx, cy)),
                                center = Offset(cx, cy),
                                radius = outerR,
                                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                            )
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "$safeProgress%",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            LinearProgressIndicator(
                progress = { safeProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
            )

            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
