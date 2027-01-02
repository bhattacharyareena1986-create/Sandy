package com.example.ui.components

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.media.MediaExportHelper
import kotlinx.coroutines.delay
import java.io.File

/**
 * Embedded AndroidX Media3 ExoPlayer video card with Play/Pause, Seekbar, Mute,
 * Fullscreen modal, Download to Gallery (MediaStore), and Share (FileProvider).
 */
@Composable
fun VideoPlayerCard(
    videoFile: File,
    title: String,
    modelBadge: String,
    aspectRatio: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val ratioFloat = if (aspectRatio == "9:16") 9f / 16f else 16f / 9f

    var isPlaying by remember { mutableStateOf(false) }
    var isMuted by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isFullscreen by remember { mutableStateOf(false) }
    var releasedForRender by remember(videoFile.absolutePath) { mutableStateOf(false) }
    var playbackError by remember(videoFile.absolutePath) { mutableStateOf<String?>(null) }

    val exoPlayer = remember(videoFile.absolutePath) {
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                if (videoFile.exists() && videoFile.length() > 0L) {
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                    repeatMode = Player.REPEAT_MODE_OFF
                    prepare()
                } else {
                    playbackError = "Video file unavailable on disk."
                }
            }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { isPlaying = playing }
            override fun onPlaybackStateChanged(playbackState: Int) {
                durationMs = exoPlayer.duration.coerceAtLeast(0L)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val msg = "${error.errorCodeName}: ${error.localizedMessage ?: "Playback failed"}"
                playbackError = error.localizedMessage ?: "Playback failed"
                isPlaying = false
                com.example.diagnostics.ForensicErrorStore.record(
                    screenTag = "VideoPlayer",
                    module = "Media3ExoPlayer",
                    summary = "$msg (file=${videoFile.name}, bytes=${videoFile.length()})",
                    throwable = error,
                    providerOrModel = modelBadge
                )
            }
        }
        val mainHandler = android.os.Handler(exoPlayer.applicationLooper)
        val preEncodeHook: () -> Unit = {
            mainHandler.post {
                runCatching {
                    currentPosMs = exoPlayer.currentPosition.coerceAtLeast(currentPosMs)
                    exoPlayer.stop()
                    exoPlayer.clearMediaItems()
                    releasedForRender = true
                    isPlaying = false
                }
            }
        }
        com.example.multimodal.video.VideoRenderPipeline.registerPlayerReleaseHook(preEncodeHook)
        exoPlayer.addListener(listener)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> exoPlayer.pause()
                Lifecycle.Event.ON_STOP -> {
                    runCatching {
                        currentPosMs = exoPlayer.currentPosition.coerceAtLeast(currentPosMs)
                        exoPlayer.stop()
                        exoPlayer.clearMediaItems()
                        releasedForRender = true
                        isPlaying = false
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            com.example.multimodal.video.VideoRenderPipeline.unregisterPlayerReleaseHook(preEncodeHook)
            lifecycleOwner.lifecycle.removeObserver(observer)
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(isPlaying, exoPlayer) {
        while (isPlaying) {
            currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            durationMs = exoPlayer.duration.coerceAtLeast(durationMs)
            delay(250L)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp))
            .testTag("video_player_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = modelBadge,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(ratioFloat.coerceIn(0.6f, 1.9f))
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = false
                            player = exoPlayer
                        }
                    },
                    update = { pv -> if (pv.player !== exoPlayer) pv.player = exoPlayer },
                    modifier = Modifier.fillMaxSize()
                )
                playbackError?.let { err ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xCC000000))
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White
                            )
                            CopyErrorLogButton(
                                screenTag = "VideoPlayer",
                                module = "Media3ExoPlayer",
                                summary = "$err (file=${videoFile.name}, bytes=${videoFile.length()})",
                                providerOrModel = modelBadge,
                                onDarkSurface = true,
                                testTag = "video_player_copy_error_log_button"
                            )
                        }
                    }
                }
            }

            // Seekbar + Timestamp
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                var sliderFrac by remember(currentPosMs, durationMs) {
                    mutableFloatStateOf(
                        if (durationMs > 0L) (currentPosMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                    )
                }
                Slider(
                    value = sliderFrac,
                    onValueChange = { frac ->
                        sliderFrac = frac
                        val target = (frac * durationMs).toLong()
                        exoPlayer.seekTo(target)
                        currentPosMs = target
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${formatClockDuration(currentPosMs)} / ${formatClockDuration(durationMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = aspectRatio,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Controls bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (exoPlayer.isPlaying) {
                                exoPlayer.pause()
                            } else if (releasedForRender) {
                                if (videoFile.exists() && videoFile.length() > 0L) {
                                    exoPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                                    exoPlayer.prepare()
                                    if (currentPosMs > 0L) exoPlayer.seekTo(currentPosMs)
                                    releasedForRender = false
                                    playbackError = null
                                    exoPlayer.play()
                                } else {
                                    playbackError = "Video file unavailable on disk."
                                }
                            } else {
                                exoPlayer.play()
                            }
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Pause video" else "Play video",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = {
                            isMuted = !isMuted
                            exoPlayer.volume = if (isMuted) 0f else 1f
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                            contentDescription = if (isMuted) "Unmute video" else "Mute video"
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { isFullscreen = true },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Outlined.Fullscreen, contentDescription = "Fullscreen video")
                    }
                    IconButton(
                        onClick = {
                            val res = MediaExportHelper.saveVideoFileToGallery(context, videoFile)
                            val msg = if (res.isSuccess) "Saved to Movies/Sandy" else (res.exceptionOrNull()?.localizedMessage ?: "Save failed")
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = "Download MP4 to Gallery")
                    }
                    IconButton(
                        onClick = {
                            MediaExportHelper.shareFile(context, videoFile, "video/mp4", "Share AI Video")
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(Icons.Outlined.Share, contentDescription = "Share video")
                    }
                }
            }
        }
    }

    if (isFullscreen) {
        @OptIn(ExperimentalComposeUiApi::class)
        Dialog(
            onDismissRequest = { isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .semantics { testTagsAsResourceId = true }
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = true
                            player = exoPlayer
                        }
                    },
                    update = { it.player = exoPlayer },
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = { isFullscreen = false },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(16.dp)
                        .minimumInteractiveComponentSize()
                ) {
                    Icon(Icons.Outlined.FullscreenExit, contentDescription = "Exit fullscreen", tint = Color.White)
                }
            }
        }
    }
}
