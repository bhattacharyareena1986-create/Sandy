package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

data class StarterPromptTemplate(
    val title: String,
    val subtitle: String,
    val prompt: String
)

val PLAYGROUND_STARTERS = listOf(
    StarterPromptTemplate(
        title = "Explain clearly",
        subtitle = "Simple Bengali or English",
        prompt = "Explain quantum computing in simple everyday terms with one clear example."
    ),
    StarterPromptTemplate(
        title = "Write smarter",
        subtitle = "Draft emails or summaries",
        prompt = "Help me write a concise, polite message requesting a project deadline extension."
    ),
    StarterPromptTemplate(
        title = "Plan a study sprint",
        subtitle = "Structured 7-day roadmap",
        prompt = "Create a focused 7-day study plan to learn Kotlin coroutines and Jetpack Compose."
    ),
    StarterPromptTemplate(
        title = "Quick chat",
        subtitle = "Instant Gear 1 reply",
        prompt = "Hi! What are three fun productivity tips I can try today?"
    )
)

val IMAGE_STARTERS = listOf(
    StarterPromptTemplate(
        title = "Kolkata Monsoon",
        subtitle = "Photorealistic street scene",
        prompt = "Rain-soaked Kolkata yellow taxi reflecting warm street lights at dusk, photorealistic 35mm lens, shallow depth of field"
    ),
    StarterPromptTemplate(
        title = "Cinematic 8K",
        subtitle = "Mist-covered mountain peak",
        prompt = "Golden sunrise breaking over snow-dusted Himalayan peaks, volumetric clouds, dramatic wide cinematic 8K shot"
    ),
    StarterPromptTemplate(
        title = "3D Studio Mascot",
        subtitle = "Clean playful render",
        prompt = "Cute futuristic ceramic robot holding a glowing prism on a minimalist white studio pedestal, soft global illumination, 3D render"
    ),
    StarterPromptTemplate(
        title = "Cyberpunk Alley",
        subtitle = "Neon night atmosphere",
        prompt = "Neon cyberpunk alleyway after rain with subtle steam vents, cyan and magenta reflections on wet asphalt, crisp detail"
    )
)

val VIDEO_STARTERS = listOf(
    StarterPromptTemplate(
        title = "Sunrise Time-Lapse",
        subtitle = "30s • 16:9 landscape",
        prompt = "A peaceful sunrise over misty tea gardens with golden rays sweeping across green hills and gentle narration"
    ),
    StarterPromptTemplate(
        title = "Space Voyage",
        subtitle = "60s • sci-fi story",
        prompt = "A lone explorer ship drifting past glowing nebula clouds toward an uncharted ocean planet"
    ),
    StarterPromptTemplate(
        title = "Product Teaser",
        subtitle = "10s • clean commercial",
        prompt = "Sleek matte-white smart watch rotating under crisp studio rim lights with subtle particle mist"
    ),
    StarterPromptTemplate(
        title = "Bengali Folktale",
        subtitle = "30s • warm storytelling",
        prompt = "A lantern-lit village river evening in Bengal with gentle boat ripples and warm nostalgic narration"
    )
)

@Composable
fun StarterTemplateGrid(
    templates: List<StarterPromptTemplate>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    testTagPrefix: String = "starter_card"
) {
    val haptics = LocalHapticFeedback.current
    val rows = templates.take(4).chunked(2)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        rows.forEachIndexed { rowIdx, rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowItems.forEachIndexed { colIdx, item ->
                    val index = rowIdx * 2 + colIdx
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        tonalElevation = 1.dp,
                        shadowElevation = 1.dp,
                        modifier = Modifier
                            .weight(1f)
                            .minimumInteractiveComponentSize()
                            .testTag("${testTagPrefix}_$index")
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(item.prompt)
                            }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}
