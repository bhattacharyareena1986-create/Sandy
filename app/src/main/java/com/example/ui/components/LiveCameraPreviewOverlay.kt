package com.example.ui.components

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.voice.LiveFrameEncoder
import com.example.voice.LiveFrameThrottler
import java.util.concurrent.Executors

/**
 * Full-screen CameraX live viewfinder for Live Voice Vision mode.
 * Hardware-tuned for vivo Y21 5G (4 GB RAM, Mali-G57 MC2):
 * - STRATEGY_KEEP_ONLY_LATEST
 * - Strictly 1 FPS sampling, <= 640px longest edge, JPEG quality 70%
 * - Always closes ImageProxy in finally and recycles temporary Bitmaps immediately
 * - Controls ONLY: bottom-left Torch/Flashlight toggle (auto-disabled on front camera)
 *   and bottom-right Flip Camera toggle. ZERO Imagine / Photo Edit / Reimagine tabs.
 */
@Composable
fun LiveCameraPreviewOverlay(
    onFrameEncoded: (String) -> Unit,
    modifier: Modifier = Modifier,
    bottomControlsPaddingDp: Int = 180
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnFrameEncoded by rememberUpdatedState(onFrameEncoded)

    var useFrontCamera by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var hasFlashUnit by remember { mutableStateOf(false) }

    val frameThrottler = remember {
        LiveFrameThrottler(
            minIntervalMs = LiveFrameThrottler.DEFAULT_MIN_INTERVAL_MS,
            maxEdgePx = LiveFrameThrottler.DEFAULT_MAX_EDGE_PX
        )
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember(context) {
        PreviewView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    LaunchedEffect(boundCamera, useFrontCamera, torchEnabled) {
        val cam = boundCamera ?: return@LaunchedEffect
        val supportsFlash = !useFrontCamera && cam.cameraInfo.hasFlashUnit()
        hasFlashUnit = supportsFlash
        if (!supportsFlash && torchEnabled) {
            torchEnabled = false
        }
        runCatching { cam.cameraControl.enableTorch(supportsFlash && torchEnabled) }
    }

    DisposableEffect(lifecycleOwner, useFrontCamera) {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)
        var activeProvider: ProcessCameraProvider? = null

        providerFuture.addListener({
            runCatching {
                val cameraProvider = providerFuture.get()
                activeProvider = cameraProvider
                cameraProvider.unbindAll()

                val preview = Preview.Builder().build().also { p ->
                    p.surfaceProvider = previewView.surfaceProvider
                }

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()

                analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                    var frameBitmap: Bitmap? = null
                    try {
                        if (!frameThrottler.shouldDispatch(SystemClock.elapsedRealtime())) {
                            return@setAnalyzer
                        }
                        frameBitmap = runCatching { imageProxy.toBitmap() }.getOrNull() ?: return@setAnalyzer
                        val encoded = LiveFrameEncoder.encodeBitmapToJpegBase64(
                            source = frameBitmap,
                            maxEdgePx = LiveFrameThrottler.DEFAULT_MAX_EDGE_PX,
                            jpegQuality = LiveFrameThrottler.DEFAULT_JPEG_QUALITY,
                            recycleSource = false
                        )
                        if (!encoded.isNullOrBlank()) {
                            latestOnFrameEncoded(encoded)
                        }
                    } catch (_: Throwable) {
                        // Drop malformed frames cleanly.
                    } finally {
                        frameBitmap?.let { if (!it.isRecycled) it.recycle() }
                        imageProxy.close()
                    }
                }

                val selector = if (useFrontCamera) {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                val camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    analysis
                )
                boundCamera = camera
                hasFlashUnit = !useFrontCamera && camera.cameraInfo.hasFlashUnit()
            }
        }, mainExecutor)

        onDispose {
            runCatching { boundCamera?.cameraControl?.enableTorch(false) }
            runCatching { activeProvider?.unbindAll() }
            boundCamera = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { analysisExecutor.shutdownNow() }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier
                .fillMaxSize()
                .testTag("live_camera_preview_view")
        )

        // Bottom-left Flashlight/Torch & Bottom-right Flip Camera controls
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = bottomControlsPaddingDp.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = if (torchEnabled && hasFlashUnit) Color(0xCCFFFFFF) else Color(0x99000000),
                shape = CircleShape,
                modifier = Modifier.testTag("live_camera_torch_toggle")
            ) {
                IconButton(
                    onClick = {
                        if (hasFlashUnit && !useFrontCamera) {
                            torchEnabled = !torchEnabled
                        }
                    },
                    enabled = hasFlashUnit && !useFrontCamera,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = if (torchEnabled && hasFlashUnit) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                        contentDescription = if (torchEnabled) "Turn off flashlight" else "Turn on flashlight",
                        tint = when {
                            !hasFlashUnit || useFrontCamera -> Color.White.copy(alpha = 0.35f)
                            torchEnabled -> Color.Black
                            else -> Color.White
                        },
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Surface(
                color = Color(0x99000000),
                shape = CircleShape,
                modifier = Modifier.testTag("live_camera_flip_toggle")
            ) {
                IconButton(
                    onClick = {
                        torchEnabled = false
                        useFrontCamera = !useFrontCamera
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cameraswitch,
                        contentDescription = "Flip camera",
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}
