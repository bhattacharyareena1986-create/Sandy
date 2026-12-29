package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.branding.ServerBranding

private val ApexRainbowStops = listOf(
    Color(0xFFFF3B30),
    Color(0xFFFF9500),
    Color(0xFFFFCC00),
    Color(0xFF34C759),
    Color(0xFF00C7BE),
    Color(0xFF007AFF),
    Color(0xFFAF52DE)
)

/**
 * Hardware-friendly animated rainbow gradient text for "Apex AI" server branding.
 * Uses pure linear shader translation with TileMode.Mirror (zero blur/backdrop-filter)
 * so it stays fluid at 60fps on Mali-G57 MC2 / 4 GB RAM devices.
 */
@Composable
fun RainbowServerBrandText(
    modifier: Modifier = Modifier,
    text: String = ServerBranding.SERVER_BRAND_NAME,
    style: TextStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
    maxLines: Int = 1,
    animated: Boolean = true
) {
    val shift = if (animated) {
        val transition = rememberInfiniteTransition(label = "apex_rainbow_brand")
        val value by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 4800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "apex_rainbow_shift"
        )
        value
    } else {
        0f
    }

    val brush = remember(shift) {
        val span = 420f
        val offset = shift * span * 2f
        Brush.linearGradient(
            colors = ApexRainbowStops,
            start = Offset(offset - span, 0f),
            end = Offset(offset + span, 0f),
            tileMode = TileMode.Mirror
        )
    }

    Text(
        text = text,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        style = style.copy(brush = brush),
        modifier = modifier.testTag("apex_ai_rainbow_brand_text")
    )
}

/**
 * Compact header pill showing animated "Apex AI" branding alongside live gateway latency
 * and active provider count when available.
 */
@Composable
fun RainbowServerBrandBadge(
    modifier: Modifier = Modifier,
    latencyMs: Long = 0L,
    activeProviderCount: Int = 0,
    compact: Boolean = false
) {
    val metaText = remember(latencyMs, activeProviderCount) {
        buildString {
            if (activeProviderCount > 0) append("${activeProviderCount}P")
            if (latencyMs > 0L) {
                if (isNotEmpty()) append(" • ")
                append("${latencyMs}ms")
            }
        }
    }
    Surface(
        modifier = modifier.testTag("apex_ai_brand_badge"),
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(Color(0xFF34C759), CircleShape)
            )
            RainbowServerBrandText(
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = if (compact) 11.sp else 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.2.sp
                )
            )
            if (metaText.isNotEmpty()) {
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = if (compact) 10.sp else 11.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}
