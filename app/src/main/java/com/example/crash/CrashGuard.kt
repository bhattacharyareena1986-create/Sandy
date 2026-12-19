package com.example.crash

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Global zero-dependency crash shield & Safe-Boot state manager.
 * Installed FIRST in [com.example.SuperMixedApplication.onCreate] before Firebase, Room, Keystore, or Compose.
 *
 * Persists the latest uncaught exception (or fatal startup error) to `filesDir/last_crash.txt`
 * and launches the minimal [CrashRecoveryActivity] with zero Room/ViewModel/WebView dependencies.
 */
object CrashGuard {

    private const val TAG = "CrashGuard"
    const val CRASH_LOG_FILE = "last_crash.txt"
    const val SAFE_MODE_FLAG_FILE = "safe_mode.flag"
    const val PREFS_NAME = "super_mixed_crash_guard_prefs"
    const val KEY_SAFE_MODE_ENABLED = "safe_mode_enabled"
    const val KEY_LAST_CRASH_TIMESTAMP = "last_crash_timestamp_ms"
    const val KEY_LAST_CRASH_SUMMARY = "last_crash_summary"
    const val EXTRA_CRASH_REPORT = "extra_crash_report"
    const val EXTRA_ORIGIN_STAGE = "extra_origin_stage"

    private val installed = AtomicBoolean(false)
    private val handlingCrash = AtomicBoolean(false)

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    fun install(context: Context) {
        val appContext = context.applicationContext
        if (!installed.compareAndSet(false, true)) return
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            handleUncaughtException(appContext, thread, throwable)
        }
    }

    private fun handleUncaughtException(
        appContext: Context,
        thread: Thread,
        throwable: Throwable
    ) {
        if (!handlingCrash.compareAndSet(false, true)) {
            previousHandler?.uncaughtException(thread, throwable)
            return
        }
        try {
            val report = formatCrashReport(
                throwable = throwable,
                stage = "Uncaught thread '${thread.name}'",
                apiLevel = Build.VERSION.SDK_INT,
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}"
            )
            persistCrashReport(appContext, report, throwable)
            Log.e(TAG, "Captured uncaught exception:\n$report")
            launchRecoveryActivity(appContext, report, "Uncaught exception (${thread.name})")
        } catch (secondary: Throwable) {
            Log.e(TAG, "CrashGuard secondary failure while handling crash", secondary)
            previousHandler?.uncaughtException(thread, throwable)
            return
        }
        runCatching {
            Process.killProcess(Process.myPid())
        }
    }

    /**
     * Records a non-fatal or caught startup/initialization exception without killing the process.
     */
    fun recordCaughtException(
        context: Context,
        stage: String,
        throwable: Throwable,
        launchRecovery: Boolean = false
    ): String {
        val appContext = context.applicationContext
        val report = formatCrashReport(
            throwable = throwable,
            stage = stage,
            apiLevel = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}"
        )
        runCatching {
            persistCrashReport(appContext, report, throwable)
        }
        Log.e(TAG, "Recorded exception at [$stage]: ${throwable.message}", throwable)
        if (launchRecovery) {
            launchRecoveryActivity(appContext, report, stage)
        }
        return report
    }

    fun formatCrashReport(
        throwable: Throwable,
        stage: String = "Startup",
        apiLevel: Int = 0,
        deviceModel: String = "Unknown",
        timestampMs: Long = System.currentTimeMillis()
    ): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val formattedTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
            .format(Date(timestampMs))
        return buildString {
            appendLine("=== SUPER MIXED MULTI MODEL CRASH REPORT ===")
            appendLine("Timestamp: $formattedTime ($timestampMs)")
            appendLine("Stage: $stage")
            appendLine("Android API: $apiLevel")
            appendLine("Device: $deviceModel")
            appendLine("Exception: ${throwable::class.java.name}")
            appendLine("Message: ${throwable.message ?: "(no message)"}")
            appendLine("--- Stack Trace ---")
            appendLine(sw.toString().trimEnd())
        }
    }

    fun persistCrashReport(
        context: Context,
        report: String,
        throwable: Throwable? = null,
        timestampMs: Long = System.currentTimeMillis()
    ): File {
        val appContext = context.applicationContext
        val file = File(appContext.filesDir, CRASH_LOG_FILE)
        file.parentFile?.mkdirs()
        file.writeText(report, Charsets.UTF_8)

        val summary = buildString {
            if (throwable != null) {
                append(throwable::class.java.simpleName)
                val msg = throwable.message?.takeIf { it.isNotBlank() }
                if (msg != null) append(": ").append(msg.take(160))
            } else {
                append(report.lineSequence().firstOrNull { it.startsWith("Message:") } ?: "Crash recorded")
            }
        }
        runCatching {
            appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_CRASH_TIMESTAMP, timestampMs)
                .putString(KEY_LAST_CRASH_SUMMARY, summary)
                .commit()
        }
        return file
    }

    fun readLastCrashLog(context: Context): String? = runCatching {
        val file = File(context.applicationContext.filesDir, CRASH_LOG_FILE)
        if (file.exists() && file.length() > 0L) file.readText(Charsets.UTF_8) else null
    }.getOrNull()

    fun getLastCrashSummary(context: Context): String? = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LAST_CRASH_SUMMARY, null)
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    fun clearLastCrashLog(context: Context) {
        runCatching {
            File(context.applicationContext.filesDir, CRASH_LOG_FILE).delete()
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_LAST_CRASH_TIMESTAMP)
                .remove(KEY_LAST_CRASH_SUMMARY)
                .commit()
        }
    }

    fun isSafeModeEnabled(context: Context): Boolean = runCatching {
        val flagFile = File(context.applicationContext.filesDir, SAFE_MODE_FLAG_FILE)
        if (flagFile.exists()) return@runCatching true
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_SAFE_MODE_ENABLED, false)
    }.getOrDefault(false)

    fun setSafeModeEnabled(context: Context, enabled: Boolean) {
        runCatching {
            val flagFile = File(context.applicationContext.filesDir, SAFE_MODE_FLAG_FILE)
            if (enabled) {
                flagFile.parentFile?.mkdirs()
                flagFile.writeText("1", Charsets.UTF_8)
            } else {
                flagFile.delete()
            }
        }
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SAFE_MODE_ENABLED, enabled)
                .commit()
        }
    }

    fun clearAppCacheSafely(context: Context) {
        val appContext = context.applicationContext
        runCatching {
            appContext.cacheDir?.listFiles()?.forEach { it.deleteRecursively() }
        }
        runCatching {
            appContext.externalCacheDir?.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    fun launchRecoveryActivity(context: Context, report: String, stage: String) {
        runCatching {
            val intent = Intent(context.applicationContext, CrashRecoveryActivity::class.java).apply {
                putExtra(EXTRA_CRASH_REPORT, report.take(20_000))
                putExtra(EXTRA_ORIGIN_STAGE, stage)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            context.applicationContext.startActivity(intent)
        }.onFailure { err ->
            Log.e(TAG, "Unable to start CrashRecoveryActivity", err)
        }
    }
}
