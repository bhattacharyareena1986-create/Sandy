package com.example.voice

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.example.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight Android 14-16 compliant `mediaProjection` Foreground Service for Live Voice
 * Screen Sharing. Strictly throttled to 1 FPS, max 640px longest edge, JPEG quality 70%,
 * closing every Image and recycling every temporary Bitmap immediately.
 */
class LiveScreenShareService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val frameThrottler = LiveFrameThrottler(
        minIntervalMs = 1_500L,
        maxEdgePx = LiveFrameThrottler.DEFAULT_MAX_EDGE_PX
    )
    private var isStopping = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { stopAndRelease() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopAndRelease()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                    ?: Activity.RESULT_CANCELED
                val resultData = intent?.let {
                    IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    _lastErrorFlow.value = "Screen share permission was cancelled."
                    stopSelf()
                    return START_NOT_STICKY
                }
                promoteToForeground()
                startProjection(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopAndRelease(fromDestroy = true)
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "Live Voice Screen Share",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Active while sharing your screen during Live Voice."
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun promoteToForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val stopIntent = Intent(this, LiveScreenShareService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1041,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Sharing Screen")
            .setContentText("Live Voice is viewing your screen at 1 FPS.")
            .setOngoing(true)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun startProjection(resultCode: Int, resultData: Intent) {
        try {
            isStopping = false
            _lastErrorFlow.value = null
            frameThrottler.reset()

            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mgr.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("MediaProjection token unavailable.")
            mediaProjection = projection
            projection.registerCallback(projectionCallback, mainHandler)

            val (capW, capH, densityDpi) = resolveBoundedDimensions()
            val thread = HandlerThread("LiveScreenShareCapture").apply { start() }
            captureThread = thread
            val handler = Handler(thread.looper)
            captureHandler = handler

            val reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ ir ->
                val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                var rawBitmap: Bitmap? = null
                var croppedBitmap: Bitmap? = null
                try {
                    if (isStopping || !frameThrottler.shouldDispatch(SystemClock.elapsedRealtime())) {
                        return@setOnImageAvailableListener
                    }
                    val plane = image.planes.firstOrNull() ?: return@setOnImageAvailableListener
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = (rowStride - pixelStride * image.width).coerceAtLeast(0)
                    val paddedWidth = image.width + (rowPadding / pixelStride.coerceAtLeast(1))

                    rawBitmap = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
                    rawBitmap.copyPixelsFromBuffer(buffer)

                    val frameBitmap = if (paddedWidth > image.width) {
                        croppedBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
                        croppedBitmap
                    } else {
                        rawBitmap
                    }

                    val encoded = LiveFrameEncoder.encodeBitmapToJpegBase64(
                        source = frameBitmap,
                        maxEdgePx = LiveFrameThrottler.DEFAULT_MAX_EDGE_PX,
                        jpegQuality = LiveFrameThrottler.DEFAULT_JPEG_QUALITY,
                        recycleSource = false
                    )
                    if (!encoded.isNullOrBlank()) {
                        _latestFrameJpegBase64Flow.value = encoded
                        _frameTimestampMsFlow.value = System.currentTimeMillis()
                    }
                } catch (_: Throwable) {
                    // Never crash capture loop on transient frame errors.
                } finally {
                    croppedBitmap?.let { if (!it.isRecycled) it.recycle() }
                    rawBitmap?.let { if (!it.isRecycled) it.recycle() }
                    runCatching { image.close() }
                }
            }, handler)

            virtualDisplay = projection.createVirtualDisplay(
                "SandyLiveVoiceScreen",
                capW,
                capH,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler
            )
            _isSharingFlow.value = true
        } catch (t: Throwable) {
            _lastErrorFlow.value = t.localizedMessage ?: "Failed to start screen sharing."
            stopAndRelease()
        }
    }

    private fun resolveBoundedDimensions(): Triple<Int, Int, Int> {
        val dm = DisplayMetrics()
        val displayManager = getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        display?.getRealMetrics(dm)
        val rawW = if (dm.widthPixels > 0) dm.widthPixels else 720
        val rawH = if (dm.heightPixels > 0) dm.heightPixels else 1600
        val dpi = if (dm.densityDpi > 0) dm.densityDpi else DisplayMetrics.DENSITY_DEFAULT
        val (scaledW, scaledH) = frameThrottler.computeScaledDimensions(rawW, rawH)
        return Triple(scaledW, scaledH, dpi)
    }

    private fun stopAndRelease(fromDestroy: Boolean = false) {
        if (isStopping) return
        isStopping = true
        _isSharingFlow.value = false
        _latestFrameJpegBase64Flow.value = null

        runCatching { imageReader?.setOnImageAvailableListener(null, null) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null

        runCatching { imageReader?.close() }
        imageReader = null

        runCatching {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        }
        mediaProjection = null

        runCatching { captureThread?.quitSafely() }
        captureThread = null
        captureHandler = null

        if (!fromDestroy) {
            runCatching {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            stopSelf()
        }
    }

    companion object {
        const val ACTION_START = "com.example.voice.ACTION_START_SCREEN_SHARE"
        const val ACTION_STOP = "com.example.voice.ACTION_STOP_SCREEN_SHARE"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val NOTIFICATION_CHANNEL_ID = "live_voice_screen_share_channel"
        private const val NOTIFICATION_ID = 1041

        private val _isSharingFlow = MutableStateFlow(false)
        val isSharingFlow: StateFlow<Boolean> = _isSharingFlow.asStateFlow()

        private val _latestFrameJpegBase64Flow = MutableStateFlow<String?>(null)
        val latestFrameJpegBase64Flow: StateFlow<String?> = _latestFrameJpegBase64Flow.asStateFlow()

        private val _frameTimestampMsFlow = MutableStateFlow(0L)
        val frameTimestampMsFlow: StateFlow<Long> = _frameTimestampMsFlow.asStateFlow()

        private val _lastErrorFlow = MutableStateFlow<String?>(null)
        val lastErrorFlow: StateFlow<String?> = _lastErrorFlow.asStateFlow()

        fun startSharing(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, LiveScreenShareService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopSharing(context: Context) {
            val intent = Intent(context, LiveScreenShareService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
                .onFailure {
                    _isSharingFlow.value = false
                    _latestFrameJpegBase64Flow.value = null
                }
        }
    }
}
