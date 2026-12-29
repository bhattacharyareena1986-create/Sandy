package com.example.automation

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Mandatory floating control pill shown while Mode 2 (Scoped Phone Control Agent) is active.
 * Uses existing `SYSTEM_ALERT_WINDOW` permission safely (no crash if overlay permission not granted).
 * Displays current step label, `PAUSE`/`RESUME` toggle, and prominent red `STOP` button.
 */
class AgentOverlayController(private val context: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var stepTextView: TextView? = null
    private var pauseButton: Button? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun show(
        stepText: String,
        isPaused: Boolean,
        onTogglePause: () -> Unit,
        onStop: () -> Unit
    ) {
        mainHandler.post {
            if (!canDrawOverlays()) return@post
            dismissInternal()

            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return@post
            windowManager = wm

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#E6141821"))
                    cornerRadius = dp(999).toFloat()
                    setStroke(dp(1), Color.parseColor("#55FFFFFF"))
                }
            }

            val label = TextView(context).apply {
                text = stepText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxWidth = dp(180)
                setSingleLine(true)
            }
            stepTextView = label
            container.addView(label)

            val pauseBtn = Button(context).apply {
                text = if (isPaused) "RESUME" else "PAUSE"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FF334155"))
                    cornerRadius = dp(999).toFloat()
                }
                setPadding(dp(10), dp(4), dp(10), dp(4))
                minimumWidth = dp(48)
                minimumHeight = dp(36)
                setOnClickListener { onTogglePause() }
            }
            val pauseLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(8) }
            pauseButton = pauseBtn
            container.addView(pauseBtn, pauseLp)

            val stopBtn = Button(context).apply {
                text = "STOP"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FFDC2626"))
                    cornerRadius = dp(999).toFloat()
                }
                setPadding(dp(12), dp(4), dp(12), dp(4))
                minimumWidth = dp(48)
                minimumHeight = dp(36)
                setOnClickListener { onStop() }
            }
            val stopLp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            container.addView(stopBtn, stopLp)

            val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                layoutType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(44)
            }

            runCatching {
                wm.addView(container, params)
                overlayView = container
            }
        }
    }

    fun update(stepText: String, isPaused: Boolean) {
        mainHandler.post {
            stepTextView?.text = stepText
            pauseButton?.text = if (isPaused) "RESUME" else "PAUSE"
        }
    }

    fun dismiss() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissInternal()
        } else {
            mainHandler.post { dismissInternal() }
        }
    }

    private fun dismissInternal() {
        val view = overlayView ?: return
        runCatching { windowManager?.removeViewImmediate(view) }
            .onFailure { runCatching { windowManager?.removeView(view) } }
        overlayView = null
        stepTextView = null
        pauseButton = null
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
}
