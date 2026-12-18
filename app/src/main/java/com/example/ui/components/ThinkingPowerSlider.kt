package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.models.PowerStop
import com.example.ui.theme.SuperMixedDesign
import com.example.ui.theme.tactilePressScale
import kotlin.math.roundToInt

/**
 * 3-Stop Thinking Power Slider positioned directly above the prompt bar:
 * DEFAULT | ULTIMATE MAX POWER | MAXIMUM POWER ("Work longer for better results").
 */
@Composable
fun ThinkingPowerSlider(
    selectedPowerStop: PowerStop,
    enabled: Boolean,
    onSelectPowerStop: (PowerStop) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = SuperMixedDesign.tokens
    val gradientColors = listOf(
        tokens.colors.secondaryAccent,
        tokens.colors.primaryAccent,
        MaterialTheme.colorScheme.tertiary
    )

    Surface(
        color = tokens.colors.surfaceBackground,
        shape = RoundedCornerShape(tokens.radii.md),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, tokens.colors.border, RoundedCornerShape(tokens.radii.md))
            .testTag("thinking_power_slider")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = tokens.spacing.md, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(tokens.spacing.xs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Thinking Power",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.primaryText
                )
                Text(
                    text = selectedPowerStop.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = tokens.colors.primaryAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(tokens.radii.pill))
                    .background(Brush.horizontalGradient(gradientColors))
            )

            Slider(
                value = selectedPowerStop.sliderIndex.toFloat(),
                onValueChange = { value ->
                    val idx = value.roundToInt().coerceIn(0, 2)
                    val stop = PowerStop.fromSliderIndex(idx)
                    if (stop != selectedPowerStop) {
                        onSelectPowerStop(stop)
                    }
                },
                valueRange = 0f..2f,
                steps = 1,
                enabled = enabled,
                colors = SliderDefaults.colors(
                    thumbColor = tokens.colors.primaryAccent,
                    activeTrackColor = tokens.colors.primaryAccent,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .testTag("power_slider_control")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                PowerStop.entries.forEach { stop ->
                    val isSelected = stop == selectedPowerStop
                    val chipBg by animateColorAsState(
                        targetValue = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            tokens.colors.secondaryBackground
                        },
                        animationSpec = tween(durationMillis = tokens.motion.microDurationMs),
                        label = "power_stop_bg_${stop.name}"
                    )
                    Surface(
                        color = chipBg,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .tactilePressScale(enabled = enabled)
                            .clip(RoundedCornerShape(8.dp))
                            .border(
                                width = 1.dp,
                                color = if (isSelected) tokens.colors.primaryAccent.copy(alpha = 0.45f) else tokens.colors.divider,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = enabled) { onSelectPowerStop(stop) }
                            .testTag("power_stop_${stop.name.lowercase()}")
                    ) {
                        Text(
                            text = stop.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                tokens.colors.secondaryText
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}
