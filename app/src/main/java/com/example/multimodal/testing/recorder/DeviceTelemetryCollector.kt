package com.example.multimodal.testing.recorder

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import com.example.diagnostics.ForensicErrorStore
import com.example.multimodal.testing.QaTelemetrySample
import com.example.multimodal.testing.QaTimelineEvent
import com.example.multimodal.testing.QaTimelineEventType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class LiveTelemetryPillState(
    val elapsedMs: Long = 0L,
    val fps: Int = 0,
    val pssMb: Long = 0L,
    val availableRamMb: Long = 0L,
    val thermalLabel: String = "NONE",
    val httpErrorCount: Int = 0
)

/**
 * Real Hardware & App Telemetry Collector (1000 ms cadence).
 *
 * Collects ONLY authentic OS readings:
 *  - `ActivityManager.getMemoryInfo()` (available RAM & low-memory flag)
 *  - `Debug.getMemoryInfo()` (`totalPss`)
 *  - `Choreographer.FrameCallback` real frame rate / jank (in-app frames)
 *  - `PowerManager.getCurrentThermalStatus()` (API 29+)
 *  - Real HTTP error hooks & uncaught exception traces synced to recording `elapsedMs`
 */
class DeviceTelemetryCollector(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activityManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager

    private val running = AtomicBoolean(false)
    private val sessionStartElapsedMs = AtomicLong(0L)
    private val frameCounter = AtomicInteger(0)
    private val initialForensicCount = AtomicInteger(0)

    private val samples = CopyOnWriteArrayList<QaTelemetrySample>()
    private val networkAndCrashEvents = CopyOnWriteArrayList<QaTimelineEvent>()

    private val _livePill = MutableStateFlow(LiveTelemetryPillState())
    val livePill: StateFlow<LiveTelemetryPillState> = _livePill.asStateFlow()

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running.get()) return
            frameCounter.incrementAndGet()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val sampleRunnable = object : Runnable {
        override fun run() {
            if (!running.get()) return
            captureSample()
            mainHandler.postDelayed(this, SAMPLE_INTERVAL_MS)
        }
    }

    fun start(startElapsedMs: Long = SystemClock.elapsedRealtime()) {
        if (!running.compareAndSet(false, true)) return
        sessionStartElapsedMs.set(startElapsedMs)
        frameCounter.set(0)
        samples.clear()
        networkAndCrashEvents.clear()
        initialForensicCount.set(ForensicErrorStore.recordsFlow.value.size)
        activeCollector = this

        mainHandler.post {
            if (running.get()) {
                runCatching { Choreographer.getInstance().postFrameCallback(frameCallback) }
                mainHandler.postDelayed(sampleRunnable, SAMPLE_INTERVAL_MS)
            }
        }
    }

    fun recordHttpErrorEvent(statusCode: Int, endpointPath: String, detail: String = "") {
        if (!running.get()) return
        val elapsed = (SystemClock.elapsedRealtime() - sessionStartElapsedMs.get()).coerceAtLeast(0L)
        networkAndCrashEvents.add(
            QaTimelineEvent(
                timestampMs = elapsed,
                type = QaTimelineEventType.HTTP_ERROR,
                screenOrLabel = endpointPath.take(120),
                httpCode = statusCode,
                detail = "HTTP $statusCode @ $endpointPath ${detail.take(180)}".trim()
            )
        )
    }

    fun recordExceptionEvent(module: String, detail: String) {
        if (!running.get()) return
        val elapsed = (SystemClock.elapsedRealtime() - sessionStartElapsedMs.get()).coerceAtLeast(0L)
        networkAndCrashEvents.add(
            QaTimelineEvent(
                timestampMs = elapsed,
                type = QaTimelineEventType.EXCEPTION,
                screenOrLabel = module.take(100),
                detail = detail.take(240)
            )
        )
    }

    fun stopAndSnapshot(): Pair<List<QaTelemetrySample>, List<QaTimelineEvent>> {
        if (running.getAndSet(false)) {
            captureSample()
        }
        if (activeCollector === this) activeCollector = null
        mainHandler.post {
            runCatching { Choreographer.getInstance().removeFrameCallback(frameCallback) }
            mainHandler.removeCallbacks(sampleRunnable)
        }
        // Pull any new ForensicErrorStore errors captured during this session window
        val records = ForensicErrorStore.recordsFlow.value
        val existingHttpCount = networkAndCrashEvents.size
        if (records.size > initialForensicCount.get() && existingHttpCount == 0) {
            val diff = records.takeLast((records.size - initialForensicCount.get()).coerceAtMost(10))
            val approxElapsed = (SystemClock.elapsedRealtime() - sessionStartElapsedMs.get()).coerceAtLeast(0L)
            diff.forEach { rec ->
                networkAndCrashEvents.add(
                    QaTimelineEvent(
                        timestampMs = approxElapsed,
                        type = if (rec.httpCode != null) QaTimelineEventType.HTTP_ERROR else QaTimelineEventType.EXCEPTION,
                        screenOrLabel = "${rec.screenTag}:${rec.module}".take(120),
                        httpCode = rec.httpCode,
                        detail = rec.summary.take(220)
                    )
                )
            }
        }
        return samples.toList() to networkAndCrashEvents.toList()
    }

    private fun captureSample() {
        val elapsed = (SystemClock.elapsedRealtime() - sessionStartElapsedMs.get()).coerceAtLeast(0L)
        val fps = frameCounter.getAndSet(0)

        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val availMb = memInfo.availMem / (1024L * 1024L)
        val totalMb = memInfo.totalMem / (1024L * 1024L)

        val dbgInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(dbgInfo)
        val pssMb = dbgInfo.totalPss.toLong() / 1024L

        val thermalCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else {
            0
        }
        val thermalLabel = thermalStatusName(thermalCode)

        val sample = QaTelemetrySample(
            elapsedMs = elapsed,
            availableRamMb = availMb,
            totalRamMb = totalMb,
            lowMemory = memInfo.lowMemory,
            pssMb = pssMb,
            fpsEstimate = fps,
            thermalStatusCode = thermalCode,
            thermalStatusLabel = thermalLabel
        )
        samples.add(sample)

        if (memInfo.lowMemory) {
            networkAndCrashEvents.add(
                QaTimelineEvent(
                    timestampMs = elapsed,
                    type = QaTimelineEventType.MEMORY_PRESSURE,
                    screenOrLabel = "DeviceMemory",
                    detail = "Low-memory signal (${availMb}MB free / PSS ${pssMb}MB)"
                )
            )
        }
        if (thermalCode >= 3) {
            networkAndCrashEvents.add(
                QaTimelineEvent(
                    timestampMs = elapsed,
                    type = QaTimelineEventType.THERMAL_SPIKE,
                    screenOrLabel = "ThermalStatus",
                    detail = "Thermal status: $thermalLabel"
                )
            )
        }

        _livePill.value = LiveTelemetryPillState(
            elapsedMs = elapsed,
            fps = fps,
            pssMb = pssMb,
            availableRamMb = availMb,
            thermalLabel = thermalLabel,
            httpErrorCount = networkAndCrashEvents.count { it.type == QaTimelineEventType.HTTP_ERROR }
        )
    }

    companion object {
        const val SAMPLE_INTERVAL_MS = 1_000L

        @Volatile
        private var activeCollector: DeviceTelemetryCollector? = null

        fun notifyHttpFailure(statusCode: Int, endpointPath: String, detail: String = "") {
            activeCollector?.recordHttpErrorEvent(statusCode, endpointPath, detail)
        }

        fun notifyException(module: String, detail: String) {
            activeCollector?.recordExceptionEvent(module, detail)
        }

        fun thermalStatusName(code: Int): String = when (code) {
            0 -> "NONE"
            1 -> "LIGHT"
            2 -> "MODERATE"
            3 -> "SEVERE"
            4 -> "CRITICAL"
            5 -> "EMERGENCY"
            6 -> "SHUTDOWN"
            else -> "STATUS_$code"
        }

        fun formatTelemetrySummary(
            samples: List<QaTelemetrySample>,
            events: List<QaTimelineEvent>
        ): String {
            if (samples.isEmpty()) {
                val httpErrs = events.count { it.type == QaTimelineEventType.HTTP_ERROR }
                return "No hardware samples captured. HTTP errors: $httpErrs"
            }
            val peakPss = samples.maxOf { it.pssMb }
            val minAvail = samples.minOf { it.availableRamMb }
            val nonZeroFps = samples.map { it.fpsEstimate }.filter { it > 0 }
            val avgFps = if (nonZeroFps.isNotEmpty()) nonZeroFps.average().toInt() else 0
            val peakThermal = samples.maxByOrNull { it.thermalStatusCode }?.thermalStatusLabel ?: "NONE"
            val httpErrors = events.count { it.type == QaTimelineEventType.HTTP_ERROR }
            val crashes = events.count { it.type == QaTimelineEventType.EXCEPTION }
            return "Peak PSS: ${peakPss}MB | Min Free RAM: ${minAvail}MB | Avg App FPS: $avgFps | Peak Thermal: $peakThermal | HTTP Errors: $httpErrors | Exceptions: $crashes"
        }

        fun buildTelemetryJson(
            samples: List<QaTelemetrySample>,
            events: List<QaTimelineEvent>
        ): String {
            val root = JSONObject()
            root.put("summary", formatTelemetrySummary(samples, events))
            val sArr = JSONArray()
            for (s in samples.takeLast(180)) {
                sArr.put(
                    JSONObject()
                        .put("elapsedMs", s.elapsedMs)
                        .put("availableRamMb", s.availableRamMb)
                        .put("totalRamMb", s.totalRamMb)
                        .put("lowMemory", s.lowMemory)
                        .put("pssMb", s.pssMb)
                        .put("fpsEstimate", s.fpsEstimate)
                        .put("thermalStatusCode", s.thermalStatusCode)
                        .put("thermalStatusLabel", s.thermalStatusLabel)
                )
            }
            root.put("samples", sArr)
            val errArr = JSONArray()
            for (ev in events.filter {
                it.type == QaTimelineEventType.HTTP_ERROR ||
                    it.type == QaTimelineEventType.EXCEPTION ||
                    it.type == QaTimelineEventType.MEMORY_PRESSURE ||
                    it.type == QaTimelineEventType.THERMAL_SPIKE
            }) {
                errArr.put(
                    JSONObject()
                        .put("timestampMs", ev.timestampMs)
                        .put("type", ev.type.name)
                        .put("screenOrLabel", ev.screenOrLabel)
                        .apply { ev.httpCode?.let { put("httpCode", it) } }
                        .put("detail", ev.detail)
                )
            }
            root.put("incidents", errArr)
            return root.toString()
        }
    }
}
