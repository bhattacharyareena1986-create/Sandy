package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * ChatGPT-style frosted-white dot-matrix image generation loader for LUMINA APEX-X:
 *  - Live progressive labels ("Lumina Deep Thinking..." -> "Sketching it out..." -> "Making the first draft...")
 *  - Collapsible "Lumina Deep Thinking" pill showing the Stage-1 creative brief
 *  - Toggleable interactive "Swipe to play" dot-snake mini-game on the Canvas grid.
 */
@Composable
fun DotMatrixLoaderCard(
    progressPercent: Int,
    aspectRatioFloat: Float,
    modifier: Modifier = Modifier,
    statusLabelOverride: String? = null,
    thinkingSummary: String? = null
) {
    val stageLabel = statusLabelOverride?.takeIf { it.isNotBlank() } ?: when {
        progressPercent < 20 -> "Lumina Deep Thinking..."
        progressPercent < 45 -> "Sketching it out..."
        progressPercent < 80 -> "Making the first draft..."
        else -> "Finalizing high-res image..."
    }

    var thinkingExpanded by remember { mutableStateOf(false) }
    var gameEnabled by remember { mutableStateOf(false) }
    val cols = 14
    val rows = 10
    var snake by remember { mutableStateOf(listOf(6 to 5, 5 to 5, 4 to 5)) }
    var dir by remember { mutableStateOf(1 to 0) }
    var food by remember { mutableStateOf(10 to 5) }
    var score by remember { mutableIntStateOf(0) }

    val shimmerTransition = rememberInfiniteTransition(label = "dot_matrix_shimmer")
    val wave by shimmerTransition.animateFloat(
        initialValue = 0f,
        targetValue = 6.283185f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "wave"
    )

    LaunchedEffect(gameEnabled) {
        if (!gameEnabled) return@LaunchedEffect
        while (gameEnabled) {
            delay(175L)
            val head = snake.first()
            val nx = (head.first + dir.first + cols) % cols
            val ny = (head.second + dir.second + rows) % rows
            val nextHead = nx to ny
            val bodyToKeep = if (nextHead == food) snake else snake.dropLast(1)
            if (bodyToKeep.contains(nextHead)) {
                snake = listOf(6 to 5, 5 to 5, 4 to 5)
                dir = 1 to 0
                score = 0
            } else {
                snake = listOf(nextHead) + bodyToKeep
                if (nextHead == food) {
                    score += 1
                    food = Random.nextInt(cols) to Random.nextInt(rows)
                }
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp))
            .testTag("dot_matrix_loader_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stageLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (gameEnabled) "Snake score: $score • Swipe to steer" else "${progressPercent.coerceIn(0, 100)}% complete",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilterChip(
                    selected = gameEnabled,
                    onClick = { gameEnabled = !gameEnabled },
                    label = { Text(if (gameEnabled) "Playing" else "Swipe to play") },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("dot_matrix_game_toggle")
                )
            }

            if (!thinkingSummary.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { thinkingExpanded = !thinkingExpanded }
                        .testTag("lumina_thinking_pill")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Lumina Deep Thinking",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Icon(
                                imageVector = if (thinkingExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = "Toggle creative brief",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        AnimatedVisibility(visible = thinkingExpanded) {
                            Text(
                                text = thinkingSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatioFloat.coerceIn(0.65f, 1.85f))
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFFF1F3F4))
                    .pointerInput(Unit) {
                        var accX = 0f
                        var accY = 0f
                        detectDragGestures(
                            onDragStart = { accX = 0f; accY = 0f },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                accX += dragAmount.x
                                accY += dragAmount.y
                                val threshold = 24f
                                if (abs(accX) > threshold || abs(accY) > threshold) {
                                    if (!gameEnabled) gameEnabled = true
                                    dir = if (abs(accX) > abs(accY)) {
                                        val dx = if (accX > 0) 1 else -1
                                        if (dir.first != -dx) dx to 0 else dir
                                    } else {
                                        val dy = if (accY > 0) 1 else -1
                                        if (dir.second != -dy) 0 to dy else dir
                                    }
                                    accX = 0f
                                    accY = 0f
                                }
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                    val stepX = size.width / (cols - 1).coerceAtLeast(1)
                    val stepY = size.height / (rows - 1).coerceAtLeast(1)
                    val baseR = (minOf(stepX, stepY) * 0.24f).coerceAtLeast(3f)

                    for (r in 0 until rows) {
                        for (c in 0 until cols) {
                            val center = Offset(c * stepX, r * stepY)
                            val shimmer = (sin(wave + c * 0.55f + r * 0.45f) + 1f) / 2f
                            if (gameEnabled) {
                                val cell = c to r
                                val isHead = snake.firstOrNull() == cell
                                val isBody = snake.contains(cell)
                                val isFood = cell == food
                                val color = when {
                                    isHead -> Color(0xFF1A73E8)
                                    isBody -> Color(0xFF669DF6)
                                    isFood -> Color(0xFFEA4335)
                                    else -> Color(0xFFDADCE0)
                                }
                                val radius = when {
                                    isHead -> baseR * 1.45f
                                    isBody -> baseR * 1.25f
                                    isFood -> baseR * (1.1f + 0.3f * shimmer)
                                    else -> baseR * 0.72f
                                }
                                drawCircle(color = color, radius = radius, center = center)
                            } else {
                                val dotColor = Color(
                                    red = 0.72f - (0.36f * shimmer),
                                    green = 0.78f - (0.18f * shimmer),
                                    blue = 0.88f + (0.08f * shimmer),
                                    alpha = 0.45f + 0.55f * shimmer
                                )
                                drawCircle(
                                    color = dotColor,
                                    radius = baseR * (0.75f + 0.45f * shimmer),
                                    center = center
                                )
                            }
                        }
                    }
                }
            }

            LinearProgressIndicator(
                progress = { (progressPercent.coerceIn(0, 100)) / 100f },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(999.dp)),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.primaryContainer
            )
        }
    }
}
