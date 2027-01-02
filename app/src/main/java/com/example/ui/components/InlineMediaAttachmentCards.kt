package com.example.ui.components

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesomeMotion
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.media.MediaExportHelper
import com.example.multimodal.InlineMediaArtifact
import com.example.multimodal.InlineMediaArtifactCodec
import com.example.multimodal.InlineMediaKind
import com.example.multimodal.image.BoundedBitmapDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun InlineMediaAttachmentList(
    artifactsJson: String?,
    onAnimateToVideo: ((imagePath: String, prompt: String, aspectRatio: String) -> Unit)? = null,
    onOpenImageStudio: ((prompt: String) -> Unit)? = null,
    onOpenVideoStudio: ((prompt: String, imagePath: String?) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val mediaArtifacts = remember(artifactsJson) {
        InlineMediaArtifactCodec.decodeMediaArtifacts(artifactsJson)
    }
    if (mediaArtifacts.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        mediaArtifacts.forEach { artifact ->
            when (artifact.kind) {
                InlineMediaKind.IMAGE -> InlineImageArtifactCard(
                    artifact = artifact,
                    onAnimateToVideo = onAnimateToVideo,
                    onOpenImageStudio = onOpenImageStudio
                )
                InlineMediaKind.VIDEO -> InlineVideoArtifactCard(
                    artifact = artifact,
                    onOpenVideoStudio = onOpenVideoStudio
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InlineImageArtifactCard(
    artifact: InlineMediaArtifact,
    onAnimateToVideo: ((imagePath: String, prompt: String, aspectRatio: String) -> Unit)? = null,
    onOpenImageStudio: ((prompt: String) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = remember(artifact.filePath) { File(artifact.filePath) }
    var showFullscreen by remember(artifact.id) { mutableStateOf(false) }

    val decodedBitmap by produceState<Bitmap?>(initialValue = null, artifact.filePath) {
        value = withContext(Dispatchers.IO) {
            BoundedBitmapDecoder.decodeBoundedFileCached(file, maxEdgePx = 1080)
        }
    }

    val safeAspect = remember(artifact.aspectRatio, artifact.width, artifact.height) {
        if (artifact.width > 0 && artifact.height > 0) {
            (artifact.width.toFloat() / artifact.height.toFloat()).coerceIn(0.45f, 2.2f)
        } else {
            when (artifact.aspectRatio) {
                "16:9" -> 16f / 9f
                "9:16" -> 9f / 16f
                "4:3" -> 4f / 3f
                "3:4" -> 3f / 4f
                else -> 1f
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .testTag("inline_image_card_${artifact.id}")
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val bmp = decodedBitmap
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 340.dp)
                    .aspectRatio(safeAspect, matchHeightConstraintsFirst = true)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .minimumInteractiveComponentSize()
                    .clickable(enabled = bmp != null) { showFullscreen = true }
                    .testTag("inline_image_preview_${artifact.id}"),
                contentAlignment = Alignment.Center
            ) {
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = artifact.prompt.ifBlank { "Generated image" },
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Fullscreen,
                            contentDescription = "View full screen",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .padding(6.dp)
                                .size(18.dp)
                        )
                    }
                } else if (file.exists() && file.length() > 0L) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                } else {
                    Text(
                        text = "Generated image file unavailable",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(999.dp)
            ) {
                val dimText = if (artifact.width > 0 && artifact.height > 0) {
                    " • ${artifact.width}x${artifact.height}"
                } else {
                    " • ${artifact.aspectRatio}"
                }
                Text(
                    text = "${artifact.modelBadge}$dimText • $0.00",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                MediaExportHelper.saveImageFileToGallery(context, file)
                            }
                            res.onSuccess {
                                Toast.makeText(context, "Saved image to Gallery", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, err.localizedMessage ?: "Save failed", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    enabled = file.exists() && file.length() > 0L,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("inline_image_save_${artifact.id}"),
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Save", style = MaterialTheme.typography.labelMedium)
                }

                if (onAnimateToVideo != null && file.exists() && file.length() > 0L) {
                    OutlinedButton(
                        onClick = {
                            onAnimateToVideo(artifact.filePath, artifact.prompt, artifact.aspectRatio)
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("inline_image_animate_${artifact.id}"),
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AutoAwesomeMotion,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Animate to Video", style = MaterialTheme.typography.labelMedium)
                    }
                }

                if (onOpenImageStudio != null) {
                    OutlinedButton(
                        onClick = { onOpenImageStudio(artifact.prompt) },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("inline_image_studio_${artifact.id}"),
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Open Studio", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }

    if (showFullscreen && decodedBitmap != null) {
        @OptIn(ExperimentalComposeUiApi::class)
        Dialog(
            onDismissRequest = { showFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true }
                    .background(MaterialTheme.colorScheme.scrim)
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                decodedBitmap?.let { fullBmp ->
                    Image(
                        bitmap = fullBmp.asImageBitmap(),
                        contentDescription = artifact.prompt.ifBlank { "Fullscreen generated image" },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                IconButton(
                    onClick = { showFullscreen = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .minimumInteractiveComponentSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f), RoundedCornerShape(999.dp))
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = "Close fullscreen preview",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
fun InlineVideoArtifactCard(
    artifact: InlineMediaArtifact,
    onOpenVideoStudio: ((prompt: String, imagePath: String?) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val file = remember(artifact.filePath) { File(artifact.filePath) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("inline_video_card_${artifact.id}"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        VideoPlayerCard(
            videoFile = file,
            title = artifact.prompt.take(56).ifBlank { "Generated Video" },
            modelBadge = artifact.modelBadge,
            aspectRatio = artifact.aspectRatio
        )
        if (onOpenVideoStudio != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = { onOpenVideoStudio(artifact.prompt, null) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("inline_video_studio_${artifact.id}")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Open Video Studio", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
