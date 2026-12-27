package com.example.multimodal.testing.recorder

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import com.example.R
import com.example.multimodal.testing.QaRecordingSessionResult
import com.example.multimodal.testing.QaTimelineSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream

/**
 * Android 14–16 compliant `mediaProjection` Foreground Service recording authentic screen frames
 * at 720p/30fps/4Mbps H.264 MP4, collecting real [DeviceTelemetryCollector] +
 * [QaAccessibilityService] timelines, saving a MediaStore copy under
 * `Movies/SuperMixedAI/QA_Tests/`, and rendering an optional lightweight overlay pill when
 * `SYSTEM_ALERT_WINDOW` is granted.
 */
class TestRecorderService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var mediaRecorder: MediaRecorder? = null
    private var telemetryCollector: DeviceTelemetryCollector? = null
    private var telemetryJob: Job? = null

    private var outputFile: File? = null
    private var eventsFile: File? = null
    private var sessionStartElapsedMs: Long = 0L
    private var overlayView: LinearLayout? = null
    private var overlayTextView: TextView? = null
    private var isStopping = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post { stopAndFinalizeRecording() }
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
                stopAndFinalizeRecording()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                    ?: Activity.RESULT_CANCELED
                val resultData = intent?.let {
                    IntentCompat.getParcelableExtra(it, EXTRA_RESULT_DATA, Intent::class.java)
                }
                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    _lastErrorFlow.value = "Screen capture consent was cancelled or missing."
                    stopSelf()
                    return START_NOT_STICKY
                }
                promoteToForeground()
                startRecordingSession(resultCode, resultData)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        removeFloatingPillOverlay()
        telemetryJob?.cancel()
        releaseProjectionResources()
        serviceScope.cancel()
        _isRecordingFlow.value = false
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    NOTIFICATION_CHANNEL_ID,
                    "APEX QA Live Screen Recorder",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows live QA recording status with a 1-tap Stop & Audit control."
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun promoteToForeground() {
        val notification = buildNotification("Recording QA session (720p H.264)...")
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

    private fun buildNotification(statusText: String): Notification {
        val stopIntent = Intent(this, TestRecorderService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            901,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("APEX Game & App Testing Lab")
            .setContentText(statusText)
            .setOngoing(true)
            .addAction(0, "Stop & Audit", stopPending)
            .build()
    }

    private fun startRecordingSession(resultCode: Int, resultData: Intent) {
        try {
            isStopping = false
            _lastErrorFlow.value = null
            val projectionMgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = projectionMgr.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("MediaProjection token expired; tap Get Started again.")
            mediaProjection = projection
            projection.registerCallback(projectionCallback, mainHandler)

            val (width, height, densityDpi) = resolveVideoDimensions()
            val dir = File(filesDir, "qa_recordings").apply { if (!exists()) mkdirs() }
            val stamp = System.currentTimeMillis()
            val mp4 = File(dir, "qa_session_$stamp.mp4")
            val jsonl = File(dir, "events_$stamp.jsonl")
            outputFile = mp4
            eventsFile = jsonl

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(mp4.absolutePath)
                setVideoSize(width, height)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoEncodingBitRate(VIDEO_BIT_RATE_BPS)
                setVideoFrameRate(VIDEO_FRAME_RATE)
                prepare()
            }
            mediaRecorder = recorder

            val surface = recorder.surface
            virtualDisplay = projection.createVirtualDisplay(
                "ApexQaDisplay",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                mainHandler
            )

            sessionStartElapsedMs = SystemClock.elapsedRealtime()
            QaEventSessionBridge.beginSession(sessionStartElapsedMs, jsonl)

            val collector = DeviceTelemetryCollector(this)
            telemetryCollector = collector
            collector.start(sessionStartElapsedMs)

            recorder.start()
            _isRecordingFlow.value = true

            telemetryJob?.cancel()
            telemetryJob = serviceScope.launch {
                collector.livePill.collect { pill ->
                    _livePillFlow.value = pill
                    updateFloatingPillText(pill)
                }
            }
            attachFloatingPillIfPermitted()
        } catch (t: Throwable) {
            _lastErrorFlow.value = "Recorder start failed: ${t.message ?: t::class.java.simpleName}"
            releaseProjectionResources()
            QaEventSessionBridge.endSession()
            _isRecordingFlow.value = false
            stopForegroundCompat()
            stopSelf()
        }
    }

    private fun resolveVideoDimensions(): Triple<Int, Int, Int> {
        val dm = DisplayMetrics()
        val displayManager = getSystemService(DisplayManager::class.java)
        val defaultDisplay = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (defaultDisplay != null) {
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(dm)
        } else {
            dm.setTo(resources.displayMetrics)
        }
        val rawW = dm.widthPixels.coerceAtLeast(360)
        val rawH = dm.heightPixels.coerceAtLeast(640)
        val scale = if (rawW > rawH) {
            minOf(1f, 1280f / rawW.toFloat(), 720f / rawH.toFloat())
        } else {
            minOf(1f, 720f / rawW.toFloat(), 1280f / rawH.toFloat())
        }
        val alignedW = (((rawW * scale).toInt() / 16) * 16).coerceAtLeast(320)
        val alignedH = (((rawH * scale).toInt() / 16) * 16).coerceAtLeast(320)
        return Triple(alignedW, alignedH, dm.densityDpi.coerceAtLeast(160))
    }

    private fun stopAndFinalizeRecording() {
        if (isStopping) return
        isStopping = true
        removeFloatingPillOverlay()
        telemetryJob?.cancel()

        val durationMs = if (sessionStartElapsedMs > 0L) {
            (SystemClock.elapsedRealtime() - sessionStartElapsedMs).coerceAtLeast(500L)
        } else {
            0L
        }

        val (samples, telemetryIncidents) = telemetryCollector?.stopAndSnapshot()
            ?: (emptyList<com.example.multimodal.testing.QaTelemetrySample>() to emptyList())
        telemetryCollector = null

        val uiEvents = QaEventSessionBridge.endSession()
        val combinedEvents = (uiEvents + telemetryIncidents).sortedBy { it.timestampMs }

        runCatching { mediaRecorder?.stop() }
        releaseProjectionResources()
        _isRecordingFlow.value = false

        val mp4 = outputFile
        if (mp4 != null && mp4.exists() && mp4.length() > 0L) {
            val galleryUri = saveVideoToQaMoviesFolder(this, mp4).getOrNull()
            val timelineJson = QaTimelineSerializer.toJson(combinedEvents)
            val telemetryJson = DeviceTelemetryCollector.buildTelemetryJson(samples, combinedEvents)
            _latestSessionResultFlow.value = QaRecordingSessionResult(
                mp4FilePath = mp4.absolutePath,
                galleryUriString = galleryUri?.toString(),
                durationMs = durationMs,
                timelineEvents = combinedEvents,
                telemetrySamples = samples,
                timelineJson = timelineJson,
                telemetryJson = telemetryJson
            )
        } else {
            _lastErrorFlow.value = "Recorded video file was empty."
        }

        stopForegroundCompat()
        stopSelf()
    }

    private fun releaseProjectionResources() {
        runCatching { mediaProjection?.unregisterCallback(projectionCallback) }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { mediaRecorder?.reset() }
        runCatching { mediaRecorder?.release() }
        mediaRecorder = null
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun attachFloatingPillIfPermitted() {
        if (!Settings.canDrawOverlays(this)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        if (overlayView != null) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(24, 14, 24, 14)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6111827"))
                cornerRadius = 999f
                setStroke(2, Color.parseColor("#38BDF8"))
            }
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        val infoText = TextView(this).apply {
            text = "REC 00:00 • -- FPS"
            setTextColor(Color.WHITE)
            textSize = 12f
        }
        val stopLabel = TextView(this).apply {
            text = "  STOP & AUDIT"
            setTextColor(Color.parseColor("#F87171"))
            textSize = 12f
            setOnClickListener {
                stopAndFinalizeRecording()
            }
        }
        container.addView(infoText)
        container.addView(stopLabel)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 140
        }

        runCatching {
            wm.addView(container, params)
            overlayView = container
            overlayTextView = infoText
        }
    }

    private fun updateFloatingPillText(pill: LiveTelemetryPillState) {
        val tv = overlayTextView ?: return
        val secs = pill.elapsedMs / 1000L
        val mm = secs / 60L
        val ss = secs % 60L
        val errBadge = if (pill.httpErrorCount > 0) " • ${pill.httpErrorCount} ERR" else ""
        tv.text = String.format("REC %02d:%02d • %d FPS • %dMB%s", mm, ss, pill.fps, pill.pssMb, errBadge)
    }

    private fun removeFloatingPillOverlay() {
        val view = overlayView ?: return
        overlayView = null
        overlayTextView = null
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    companion object {
        const val ACTION_START = "com.example.multimodal.testing.ACTION_START_RECORDING"
        const val ACTION_STOP = "com.example.multimodal.testing.ACTION_STOP_RECORDING"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        private const val NOTIFICATION_CHANNEL_ID = "qa_recorder_channel"
        private const val NOTIFICATION_ID = 4401
        private const val VIDEO_BIT_RATE_BPS = 4_000_000
        private const val VIDEO_FRAME_RATE = 30

        private val _isRecordingFlow = MutableStateFlow(false)
        val isRecordingFlow: StateFlow<Boolean> = _isRecordingFlow.asStateFlow()

        private val _livePillFlow = MutableStateFlow(LiveTelemetryPillState())
        val livePillFlow: StateFlow<LiveTelemetryPillState> = _livePillFlow.asStateFlow()

        private val _latestSessionResultFlow = MutableStateFlow<QaRecordingSessionResult?>(null)
        val latestSessionResultFlow: StateFlow<QaRecordingSessionResult?> = _latestSessionResultFlow.asStateFlow()

        private val _lastErrorFlow = MutableStateFlow<String?>(null)
        val lastErrorFlow: StateFlow<String?> = _lastErrorFlow.asStateFlow()

        fun clearLatestSession() {
            _latestSessionResultFlow.value = null
            _lastErrorFlow.value = null
        }

        fun startRecording(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, TestRecorderService::class.java).apply {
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

        fun stopRecording(context: Context) {
            val intent = Intent(context, TestRecorderService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun saveVideoToQaMoviesFolder(context: Context, sourceFile: File): Result<Uri> = runCatching {
            require(sourceFile.exists() && sourceFile.length() > 0L) { "Recorded MP4 not found." }
            val name = "ApexQA_${System.currentTimeMillis()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/SuperMixedAI/QA_Tests")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("Unable to insert QA recording into Movies/SuperMixedAI/QA_Tests.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { input -> input.copyTo(out) }
                } ?: error("Unable to write MP4 bytes to MediaStore.")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                }
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            uri
        }
    }
}
