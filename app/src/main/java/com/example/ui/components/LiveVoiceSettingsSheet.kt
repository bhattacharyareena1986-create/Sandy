package com.example.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.voice.LiveVoiceLibrary
import com.example.voice.LiveVoicePreset
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Minimal Voice Settings Sheet.
 * STRICT EXCLUSION CONTRACT:
 * - Contains ONLY ONE section: `Voice` -> `Voice Library` (animated orb + exact 10 voices).
 * - ZERO Personality selector, ZERO Voice Activation toggle, ZERO Voice Speed slider,
 *   ZERO Output Device selector.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveVoiceSettingsSheet(
    selectedVoiceId: String,
    audioAmplitude: Float,
    isPreviewPlaying: Boolean,
    onSelectVoice: (LiveVoicePreset) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val activeVoice = LiveVoiceLibrary.findById(selectedVoiceId)

    @OptIn(ExperimentalComposeUiApi::class)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("live_voice_settings_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Voice",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Voice Library",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Lightweight 60fps Canvas Voice Orb (no blur shaders for Mali-G57 MC2)
            LiveVoiceOrb(
                amplitude = audioAmplitude,
                isActive = isPreviewPlaying,
                voiceLabel = activeVoice.displayName,
                modifier = Modifier
                    .size(124.dp)
                    .testTag("live_voice_orb")
            )

            Text(
                text = if (isPreviewPlaying) "Previewing ${activeVoice.displayName}..." else "Tap any voice to select & preview",
                style = MaterialTheme.typography.labelMedium,
                color = if (isPreviewPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .testTag("live_voice_library_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(LiveVoiceLibrary.ALL_VOICES, key = { it.id }) { voice ->
                    val isSelected = voice.id == activeVoice.id
                    Surface(
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(16.dp)
                            )
                            .clickable { onSelectVoice(voice) }
                            .testTag("voice_preset_${voice.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = CircleShape,
                                modifier = Modifier.size(38.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isSelected && isPreviewPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.VolumeUp,
                                        contentDescription = null,
                                        tint = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = voice.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = voice.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Selected voice",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

/**
 * Hardware-friendly animated Compose Canvas orb (zero RenderEffect / blur shaders)
 * reacting smoothly to microphone RMS or TTS preview playback on Mali-G57 MC2.
 */
@Composable
fun LiveVoiceOrb(
    amplitude: Float,
    isActive: Boolean,
    voiceLabel: String,
    modifier: Modifier = Modifier
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val infinite = rememberInfiniteTransition(label = "voice_orb")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_phase"
    )
    val breath by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_breath"
    )

    val safeAmp = amplitude.coerceIn(0f, 1f)
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.34f
            val dynamicBoost = if (isActive) (0.08f + safeAmp * 0.20f) else (safeAmp * 0.08f)
            val orbRadius = baseRadius * (breath + dynamicBoost)

            // Outer concentric pulse ring (no blur shader)
            drawCircle(
                color = primaryColor.copy(alpha = if (isActive) 0.24f else 0.12f),
                radius = orbRadius * 1.24f,
                center = center,
                style = Stroke(width = 3f)
            )
            drawCircle(
                color = tertiaryColor.copy(alpha = if (isActive) 0.18f else 0.08f),
                radius = orbRadius * 1.40f,
                center = center,
                style = Stroke(width = 2f)
            )

            // Subtle orbiting accent highlight
            val orbitX = center.x + cos(phase.toDouble()).toFloat() * (orbRadius * 0.22f)
            val orbitY = center.y + sin(phase.toDouble()).toFloat() * (orbRadius * 0.22f)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        onPrimaryColor.copy(alpha = 0.35f),
                        primaryColor,
                        tertiaryColor.copy(alpha = 0.90f),
                        Color.Transparent
                    ),
                    center = Offset(orbitX, orbitY),
                    radius = orbRadius * 1.15f
                ),
                radius = orbRadius,
                center = center
            )

            // Minimal 5-bar waveform inside orb when active
            if (isActive) {
                val barCount = 5
                val barSpacing = orbRadius * 0.28f
                val startX = center.x - ((barCount - 1) * barSpacing) / 2f
                for (i in 0 until barCount) {
                    val wave = ((sin((phase * 2.5f + i * 0.9f).toDouble()).toFloat() + 1f) * 0.5f)
                    val halfBar = orbRadius * (0.10f + wave * (0.20f + safeAmp * 0.26f))
                    val x = startX + i * barSpacing
                    drawLine(
                        color = onPrimaryColor.copy(alpha = 0.92f),
                        start = Offset(x, center.y - halfBar),
                        end = Offset(x, center.y + halfBar),
                        strokeWidth = 5f
                    )
                }
            }
        }
        if (!isActive) {
            Text(
                text = voiceLabel.take(2).uppercase(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = onPrimaryColor
            )
        }
    }
}
