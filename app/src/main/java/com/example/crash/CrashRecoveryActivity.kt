package com.example.crash

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.example.MainActivity

/**
 * Ultra-lightweight Crash Recovery & Safe-Boot screen.
 * Intentionally uses pure Android framework Views with ZERO Room, ViewModel, Compose,
 * Firebase, Keystore, or WebView dependencies so it can ALWAYS display when startup fails.
 */
class CrashRecoveryActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val reportText = intent?.getStringExtra(CrashGuard.EXTRA_CRASH_REPORT)
            ?.takeIf { it.isNotBlank() }
            ?: CrashGuard.readLastCrashLog(this)
            ?: "No crash report details available."
        val originStage = intent?.getStringExtra(CrashGuard.EXTRA_ORIGIN_STAGE)
            ?.takeIf { it.isNotBlank() }
            ?: "Startup"

        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#070D14"))
            setPadding(dp(18), dp(36), dp(18), dp(24))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val badge = TextView(this).apply {
            text = "CRASH SHIELD • SAFE RECOVERY"
            setTextColor(Color.parseColor("#FDE68A"))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#3B2F0B"))
                cornerRadius = dp(999).toFloat()
                setStroke(dp(1), Color.parseColor("#F59E0B"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
        }
        root.addView(badge)

        val title = TextView(this).apply {
            text = "Startup Issue Caught"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        root.addView(title)

        val subtitle = TextView(this).apply {
            text = "SUPER MIXED MULTI MODEL intercepted a failure at: $originStage. You can copy the diagnostic report below, restart in Safe Mode (disables auto cloud/network startup checks), or clear cache and retry."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(14)
            }
        }
        root.addView(subtitle)

        val scrollView = ScrollView(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F172A"))
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.parseColor("#334155"))
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                bottomMargin = dp(16)
            }
        }

        val logTextView = TextView(this).apply {
            text = reportText
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        scrollView.addView(logTextView)
        root.addView(scrollView)

        fun styledButton(
            label: String,
            bgHex: String,
            fgHex: String,
            onClickAction: () -> Unit
        ): Button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 14f
            setTextColor(Color.parseColor(fgHex))
            setTypeface(null, Typeface.BOLD)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(10).toFloat()
            }
            minHeight = dp(48)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
            setOnClickListener { onClickAction() }
        }

        root.addView(
            styledButton("Copy Crash Report", "#0EA5E9", "#04131E") {
                runCatching {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.setPrimaryClip(ClipData.newPlainText("Super Mixed Crash Report", reportText))
                    Toast.makeText(this, "Crash report copied to clipboard.", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, "Unable to access clipboard.", Toast.LENGTH_SHORT).show()
                }
            }
        )

        root.addView(
            styledButton("Restart in Safe Mode", "#10B981", "#031A12") {
                CrashGuard.setSafeModeEnabled(this, true)
                restartMainApp()
            }
        )

        root.addView(
            styledButton("Clear Cache & Retry", "#334155", "#F8FAFC") {
                CrashGuard.clearAppCacheSafely(this)
                CrashGuard.setSafeModeEnabled(this, false)
                restartMainApp()
            }
        )

        setContentView(root)
    }

    private fun restartMainApp() {
        runCatching {
            val restartIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK
                )
            }
            startActivity(restartIntent)
            finish()
        }
    }
}
