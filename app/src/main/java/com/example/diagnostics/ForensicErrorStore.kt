package com.example.diagnostics

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

data class ForensicErrorRecord(
    val timestampIso: String,
    val screenTag: String,
    val module: String,
    val summary: String,
    val httpCode: Int? = null,
    val providerOrModel: String? = null,
    val throwableClass: String? = null,
    val stackTraceSnippet: String? = null,
    val deviceInfo: String = ForensicErrorStore.defaultDeviceInfo()
)

/**
 * Thread-safe forensic error ring buffer (last 25 entries) with mandatory secret redaction,
 * non-destructive uncaught crash capture to `filesDir/last_crash_report.txt`, and Markdown export.
 */
object ForensicErrorStore {

    const val MAX_RECORDS = 25
    const val LAST_CRASH_FILE_NAME = "last_crash_report.txt"
    const val REDACTED_PLACEHOLDER = "[REDACTED_SECRET]"

    private const val MAX_STACK_LINES = 18
    private const val MAX_SUMMARY_CHARS = 500
    private const val MAX_STACK_CHARS = 2400

    private val lock = Any()
    private val ringBuffer = ArrayDeque<ForensicErrorRecord>(MAX_RECORDS)
    private val _recordsFlow = MutableStateFlow<List<ForensicErrorRecord>>(emptyList())
    val recordsFlow: StateFlow<List<ForensicErrorRecord>> = _recordsFlow.asStateFlow()

    private val handlerInstalled = AtomicBoolean(false)

    @Volatile
    private var previousHandler: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var runtimeAuthMode: String = "UNKNOWN"

    @Volatile
    private var runtimeActiveModelCount: Int = 0

    @Volatile
    private var appVersionLabel: String = "unknown"

    private val googleKeyRegex = Regex("""AIza[0-9A-Za-z\-_]{20,}""")
    private val groqKeyRegex = Regex("""gsk_[0-9A-Za-z]{20,}""")
    private val skKeyRegex = Regex("""sk-[0-9A-Za-z\-_]{20,}""")
    private val bearerRegex = Regex("""(?i)\bBearer\s+[0-9A-Za-z\-._~+/]+=*""")
    private val tokenParamRegex = Regex("""(?i)\btoken=[^&\s"'`,;)\]]+""")

    fun defaultDeviceInfo(): String = runCatching {
        val manufacturer = Build.MANUFACTURER.orEmpty().ifBlank { "Unknown" }
        val model = Build.MODEL.orEmpty().ifBlank { "Device" }
        val sdk = Build.VERSION.SDK_INT
        val release = Build.VERSION.RELEASE.orEmpty().ifBlank { "?" }
        "$manufacturer $model (Android $release, API $sdk)"
    }.getOrDefault("Android Device")

    /**
     * Strips API keys, bearer tokens, and query token values before logging, persisting, or copying.
     */
    fun redactSecrets(input: String): String {
        if (input.isEmpty()) return input
        return input
            .replace(googleKeyRegex, REDACTED_PLACEHOLDER)
            .replace(groqKeyRegex, REDACTED_PLACEHOLDER)
            .replace(skKeyRegex, REDACTED_PLACEHOLDER)
            .replace(bearerRegex, "Bearer $REDACTED_PLACEHOLDER")
            .replace(tokenParamRegex, "token=$REDACTED_PLACEHOLDER")
    }

    fun init(
        context: Context,
        authMode: String? = null,
        activeModelCount: Int? = null
    ) {
        val appContext = context.applicationContext
        runCatching {
            val pkg = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            val versionName = pkg.versionName ?: "1.0"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pkg.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pkg.versionCode.toLong()
            }
            appVersionLabel = "$versionName ($versionCode)"
        }
        updateRuntimeContext(authMode, activeModelCount)
    }

    fun updateRuntimeContext(
        authMode: String? = null,
        activeModelCount: Int? = null
    ) {
        if (!authMode.isNullOrBlank()) {
            runtimeAuthMode = authMode
        }
        if (activeModelCount != null && activeModelCount >= 0) {
            runtimeActiveModelCount = activeModelCount
        }
    }

    /**
     * Wraps the existing default [Thread.UncaughtExceptionHandler] (such as CrashGuard) without
     * replacing or suppressing its behavior. Persists a redacted crash report to
     * `filesDir/last_crash_report.txt` before delegating to the prior handler.
     */
    fun installUncaughtExceptionHandler(context: Context) {
        val appContext = context.applicationContext
        init(appContext)
        if (!handlerInstalled.compareAndSet(false, true)) return
        previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val record = record(
                    screenTag = "Global",
                    module = "UncaughtException:${thread.name}",
                    summary = throwable.message?.takeIf { it.isNotBlank() }
                        ?: "Uncaught ${throwable::class.java.simpleName} on thread '${thread.name}'",
                    throwable = throwable
                )
                persistCrashReport(appContext, formatSingleErrorForCopy(record))
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun record(
        screenTag: String,
        module: String,
        summary: String,
        throwable: Throwable? = null,
        httpCode: Int? = null,
        providerOrModel: String? = null
    ): ForensicErrorRecord {
        val safeSummary = redactSecrets(summary.trim().ifBlank { "Unspecified error" }).take(MAX_SUMMARY_CHARS)
        val safeProvider = providerOrModel?.takeIf { it.isNotBlank() }?.let { redactSecrets(it) }
        val resolvedHttp = httpCode ?: extractHttpCode(summary) ?: throwable?.message?.let { extractHttpCode(it) }
        val stackSnippet = throwable?.let { formatRedactedStackSnippet(it) }
        val record = ForensicErrorRecord(
            timestampIso = currentIsoTimestamp(),
            screenTag = screenTag.ifBlank { "App" },
            module = module.ifBlank { "Unknown" },
            summary = safeSummary,
            httpCode = resolvedHttp,
            providerOrModel = safeProvider,
            throwableClass = throwable?.javaClass?.name,
            stackTraceSnippet = stackSnippet,
            deviceInfo = defaultDeviceInfo()
        )
        synchronized(lock) {
            if (ringBuffer.size >= MAX_RECORDS) {
                ringBuffer.removeFirst()
            }
            ringBuffer.addLast(record)
            _recordsFlow.value = ringBuffer.toList().asReversed()
        }
        runCatching {
            if (resolvedHttp != null) {
                com.example.multimodal.testing.recorder.DeviceTelemetryCollector.notifyHttpFailure(
                    statusCode = resolvedHttp,
                    endpointPath = "${record.screenTag}/${record.module}",
                    detail = safeSummary
                )
            } else {
                com.example.multimodal.testing.recorder.DeviceTelemetryCollector.notifyException(
                    module = "${record.screenTag}:${record.module}",
                    detail = safeSummary
                )
            }
        }
        return record
    }

    fun buildAdHocRecord(
        screenTag: String,
        module: String,
        summary: String,
        throwable: Throwable? = null,
        httpCode: Int? = null,
        providerOrModel: String? = null
    ): ForensicErrorRecord = ForensicErrorRecord(
        timestampIso = currentIsoTimestamp(),
        screenTag = screenTag.ifBlank { "App" },
        module = module.ifBlank { "Unknown" },
        summary = redactSecrets(summary.trim().ifBlank { "Unspecified error" }).take(MAX_SUMMARY_CHARS),
        httpCode = httpCode ?: extractHttpCode(summary),
        providerOrModel = providerOrModel?.takeIf { it.isNotBlank() }?.let { redactSecrets(it) },
        throwableClass = throwable?.javaClass?.name,
        stackTraceSnippet = throwable?.let { formatRedactedStackSnippet(it) },
        deviceInfo = defaultDeviceInfo()
    )

    fun snapshot(): List<ForensicErrorRecord> = synchronized(lock) {
        ringBuffer.toList().asReversed()
    }

    fun hasPendingCrashReport(context: Context): Boolean = runCatching {
        val file = crashReportFile(context)
        file.exists() && file.length() > 0L
    }.getOrDefault(false)

    fun readPendingCrashReport(context: Context): String? = runCatching {
        val file = crashReportFile(context)
        if (file.exists() && file.length() > 0L) {
            redactSecrets(file.readText(Charsets.UTF_8))
        } else {
            null
        }
    }.getOrNull()

    fun clearPendingCrashReport(context: Context) {
        runCatching {
            val file = crashReportFile(context)
            if (file.exists()) file.delete()
        }
    }

    fun clearAllLogs(context: Context? = null) {
        synchronized(lock) {
            ringBuffer.clear()
            _recordsFlow.value = emptyList()
        }
        if (context != null) {
            clearPendingCrashReport(context)
        }
    }

    fun formatSingleErrorForCopy(record: ForensicErrorRecord): String {
        val md = buildString {
            appendLine("## Super Mixed Multi Model — Error Report")
            appendLine("- **Timestamp:** `${record.timestampIso}`")
            appendLine("- **Screen:** `${record.screenTag}`")
            appendLine("- **Module:** `${record.module}`")
            appendLine("- **App Version:** `$appVersionLabel`")
            appendLine("- **Device:** `${record.deviceInfo}`")
            appendLine("- **Auth Mode:** `$runtimeAuthMode` | **Active Models:** `$runtimeActiveModelCount`")
            record.httpCode?.let { appendLine("- **HTTP Code:** `$it`") }
            record.providerOrModel?.let { appendLine("- **Provider / Model:** `$it`") }
            record.throwableClass?.let { appendLine("- **Exception:** `$it`") }
            appendLine()
            appendLine("### Summary")
            appendLine(record.summary)
            if (!record.stackTraceSnippet.isNullOrBlank()) {
                appendLine()
                appendLine("### Stack Trace")
                appendLine("```text")
                appendLine(record.stackTraceSnippet)
                appendLine("```")
            }
        }.trimEnd()
        return redactSecrets(md)
    }

    fun formatFullDiagnosticBundle(context: Context? = null): String {
        val entries = snapshot()
        val pendingCrash = context?.let { readPendingCrashReport(it) }
        val md = buildString {
            appendLine("# Super Mixed Multi Model — Forensic Diagnostic Bundle")
            appendLine("- **Generated:** `${currentIsoTimestamp()}`")
            appendLine("- **App Version:** `$appVersionLabel`")
            appendLine("- **Device:** `${defaultDeviceInfo()}`")
            appendLine("- **Auth Mode:** `$runtimeAuthMode`")
            appendLine("- **Active Models:** `$runtimeActiveModelCount`")
            appendLine("- **Recorded Errors:** `${entries.size}` (cap $MAX_RECORDS)")
            appendLine()
            if (!pendingCrash.isNullOrBlank()) {
                appendLine("## Last Uncaught Crash Report")
                appendLine(pendingCrash.trim())
                appendLine()
            }
            if (entries.isEmpty()) {
                appendLine("_No runtime errors recorded in this session._")
            } else {
                appendLine("## Recent Errors (Newest First)")
                entries.forEachIndexed { idx, rec ->
                    appendLine()
                    appendLine("### ${idx + 1}. [${rec.screenTag}] ${rec.module}")
                    appendLine("- **Time:** `${rec.timestampIso}`")
                    rec.httpCode?.let { appendLine("- **HTTP:** `$it`") }
                    rec.providerOrModel?.let { appendLine("- **Provider / Model:** `$it`") }
                    rec.throwableClass?.let { appendLine("- **Exception:** `$it`") }
                    appendLine("- **Summary:** ${rec.summary}")
                    if (!rec.stackTraceSnippet.isNullOrBlank()) {
                        appendLine("```text")
                        appendLine(rec.stackTraceSnippet)
                        appendLine("```")
                    }
                }
            }
        }.trimEnd()
        return redactSecrets(md)
    }

    private fun persistCrashReport(context: Context, redactedReport: String) {
        val file = crashReportFile(context)
        file.parentFile?.mkdirs()
        file.writeText(redactSecrets(redactedReport), Charsets.UTF_8)
    }

    private fun crashReportFile(context: Context): File =
        File(context.applicationContext.filesDir, LAST_CRASH_FILE_NAME)

    private fun formatRedactedStackSnippet(throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val lines = sw.toString().lineSequence().take(MAX_STACK_LINES).joinToString("\n")
        return redactSecrets(lines).take(MAX_STACK_CHARS)
    }

    private fun extractHttpCode(text: String): Int? {
        val match = Regex("""\bHTTP\s+(\d{3})\b""", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        return match.groupValues.getOrNull(1)?.toIntOrNull()?.takeIf { it in 400..599 }
    }

    private fun currentIsoTimestamp(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }
}
