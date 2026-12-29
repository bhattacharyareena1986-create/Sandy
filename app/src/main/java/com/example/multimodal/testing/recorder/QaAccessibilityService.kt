package com.example.multimodal.testing.recorder

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import com.example.multimodal.testing.QaTimelineEvent
import com.example.multimodal.testing.QaTimelineEventType
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Strictly opt-in Android [AccessibilityService] for the APEX Game & App Testing Lab.
 *
 * Logs authentic OS UI events (`TYPE_VIEW_CLICKED`, `TYPE_WINDOW_STATE_CHANGED`,
 * `TYPE_VIEW_TEXT_CHANGED`, node bounds `(x, y)`, and crash/ANR dialogs) ONLY while a
 * live recording session is active, writing structured JSONL (`events.jsonl`) synced to
 * `startElapsedRealtime()`.
 *
 * Honest 3D Game Limitation: Accessibility nodes cannot inspect internal OpenGL/WebGL/Unity
 * 3D scene hierarchies; for 3D games, Screen Recording frames + touch coordinates + system telemetry
 * provide the verified diagnostic ground truth.
 */
class QaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        com.example.automation.ScopedAgentSessionBridge.attachService(this)
    }

    override fun onDestroy() {
        com.example.automation.ScopedAgentSessionBridge.detachService()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && com.example.automation.ScopedAgentSessionBridge.isAgentActive()) {
            com.example.automation.ScopedAgentSessionBridge.onWindowEvent(event)
        }
        if (event == null || !QaEventSessionBridge.isRecordingActive()) return

        val type = when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> QaTimelineEventType.VIEW_CLICKED
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> QaTimelineEventType.WINDOW_CHANGED
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> QaTimelineEventType.TEXT_CHANGED
            else -> return
        }

        val pkg = event.packageName?.toString().orEmpty()
        val cls = event.className?.toString()?.substringAfterLast('.').orEmpty()
        val text = event.text?.joinToString(" ")?.take(80).orEmpty()
        val desc = event.contentDescription?.toString()?.take(80).orEmpty()
        val label = listOf(cls, desc.ifBlank { text }).filter { it.isNotBlank() }.joinToString(": ").ifBlank { pkg }

        var centerX: Float? = null
        var centerY: Float? = null
        val source = runCatching { event.source }.getOrNull()
        if (source != null) {
            try {
                val rect = Rect()
                source.getBoundsInScreen(rect)
                if (!rect.isEmpty) {
                    centerX = rect.exactCenterX()
                    centerY = rect.exactCenterY()
                }
            } finally {
                @Suppress("DEPRECATION")
                runCatching { source.recycle() }
            }
        }

        val dm = resources.displayMetrics
        val lowerCombined = "$label $text".lowercase()
        val isCrashDialog = type == QaTimelineEventType.WINDOW_CHANGED &&
            (lowerCombined.contains("keeps stopping") ||
                lowerCombined.contains("isn't responding") ||
                lowerCombined.contains("has stopped"))

        QaEventSessionBridge.appendAccessibilityEvent(
            QaTimelineEvent(
                timestampMs = QaEventSessionBridge.currentElapsedMs(),
                type = if (isCrashDialog) QaTimelineEventType.EXCEPTION else type,
                packageName = pkg,
                screenOrLabel = label.take(120),
                xPx = centerX,
                yPx = centerY,
                viewportW = dm.widthPixels,
                viewportH = dm.heightPixels,
                detail = if (isCrashDialog) "OS Crash/ANR dialog detected: $label" else desc.ifBlank { text }
            )
        )
    }

    override fun onInterrupt() {
        // Nothing stateful to tear down; session bridge flushes independently.
    }

    companion object {
        const val HONEST_3D_LIMITATION_NOTE =
            "Note: AccessibilityService captures Android View bounds and dialogs, NOT internal 3D OpenGL/WebGL/Unity scene nodes. For 3D games, QA uses recorded video frames + touch timestamps + device telemetry."

        fun isAccessibilityServiceEnabled(context: Context): Boolean {
            val expected = ComponentName(context, QaAccessibilityService::class.java).flattenToString()
            val enabledServices = runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            }.getOrNull().orEmpty()
            return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}

/**
 * Thread-safe bridge connecting [TestRecorderService] with [QaAccessibilityService] and in-app
 * pointer touch coordinates during active sessions, writing `events.jsonl`.
 */
object QaEventSessionBridge {
    private val active = AtomicBoolean(false)
    private val startElapsedMs = AtomicLong(0L)
    private val events = CopyOnWriteArrayList<QaTimelineEvent>()
    private val fileLock = Any()

    @Volatile
    private var jsonlFile: File? = null

    fun beginSession(startElapsedRealtimeMs: Long, eventsJsonlOut: File) {
        startElapsedMs.set(startElapsedRealtimeMs)
        events.clear()
        eventsJsonlOut.parentFile?.mkdirs()
        synchronized(fileLock) {
            jsonlFile = eventsJsonlOut
            runCatching { eventsJsonlOut.writeText("") }
        }
        active.set(true)
    }

    fun isRecordingActive(): Boolean = active.get()

    fun currentElapsedMs(): Long =
        (SystemClock.elapsedRealtime() - startElapsedMs.get()).coerceAtLeast(0L)

    fun recordTouchTap(xPx: Float, yPx: Float, viewportW: Int, viewportH: Int, screenLabel: String = "InAppTap") {
        if (!active.get()) return
        appendAccessibilityEvent(
            QaTimelineEvent(
                timestampMs = currentElapsedMs(),
                type = QaTimelineEventType.TOUCH_TAP,
                screenOrLabel = screenLabel,
                xPx = xPx,
                yPx = yPx,
                viewportW = viewportW,
                viewportH = viewportH,
                detail = "Touch (${xPx.toInt()}, ${yPx.toInt()})"
            )
        )
    }

    fun appendAccessibilityEvent(event: QaTimelineEvent) {
        if (!active.get()) return
        events.add(event)
        val line = JSONObject().apply {
            put("timestampMs", event.timestampMs)
            put("type", event.type.name)
            if (event.packageName.isNotBlank()) put("packageName", event.packageName)
            if (event.screenOrLabel.isNotBlank()) put("screenOrLabel", event.screenOrLabel)
            event.xPx?.let { put("xPx", it.toDouble()) }
            event.yPx?.let { put("yPx", it.toDouble()) }
            event.viewportW?.let { put("viewportW", it) }
            event.viewportH?.let { put("viewportH", it) }
            event.httpCode?.let { put("httpCode", it) }
            if (event.detail.isNotBlank()) put("detail", event.detail)
        }.toString()

        val target = jsonlFile ?: return
        synchronized(fileLock) {
            runCatching {
                FileWriter(target, true).use { fw ->
                    fw.appendLine(line)
                }
            }
        }
    }

    fun endSession(): List<QaTimelineEvent> {
        active.set(false)
        synchronized(fileLock) {
            jsonlFile = null
        }
        return events.toList()
    }
}
