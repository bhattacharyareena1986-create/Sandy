package com.example.multimodal.testing

import org.json.JSONArray
import org.json.JSONObject

enum class QaModelChoice(
    val displayName: String,
    val subtitle: String,
    val wireId: String
) {
    SUPER_MIXED(
        displayName = "Super Mixed Multi Model",
        subtitle = "Auto-routes vision, code & forensic reasoning",
        wireId = "Super Mixed Multi Model"
    ),
    CARBON_4(
        displayName = "Carbon 4",
        subtitle = "Deep forensic reasoning & patch generation",
        wireId = "Carbon 4"
    ),
    NEON_4(
        displayName = "Neon 4",
        subtitle = "Fast multimodal triage & frame analysis",
        wireId = "Neon 4"
    )
}

enum class QaThinkingBudget(
    val label: String,
    val description: String
) {
    LOW("Low", "Fast lightweight pass"),
    MEDIUM("Medium", "Balanced reasoning & frame audit"),
    HIGH("High", "Thorough multi-frame defect inspection"),
    DEEP_FORENSIC("Deep Forensic", "Maximum depth root-cause trace & patch synthesis")
}

data class QaAttachment(
    val id: String,
    val uriString: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val extractedSnippet: String,
    val category: String // VIDEO, AUDIO, IMAGE, CODE, ARCHIVE, APK
)

enum class QaTimelineEventType {
    TOUCH_TAP,
    VIEW_CLICKED,
    WINDOW_CHANGED,
    TEXT_CHANGED,
    HTTP_ERROR,
    EXCEPTION,
    THERMAL_SPIKE,
    MEMORY_PRESSURE
}

data class QaTimelineEvent(
    val timestampMs: Long,
    val type: QaTimelineEventType,
    val packageName: String = "",
    val screenOrLabel: String = "",
    val xPx: Float? = null,
    val yPx: Float? = null,
    val viewportW: Int? = null,
    val viewportH: Int? = null,
    val httpCode: Int? = null,
    val detail: String = ""
)

data class QaTelemetrySample(
    val elapsedMs: Long,
    val availableRamMb: Long,
    val totalRamMb: Long,
    val lowMemory: Boolean,
    val pssMb: Long,
    val fpsEstimate: Int,
    val thermalStatusCode: Int,
    val thermalStatusLabel: String
)

data class QaAuditBug(
    val id: String,
    val severity: String,
    val timestampMs: Long,
    val screenOrFile: String,
    val evidenceTag: String, // VERIFIED | INFERRED | UNVERIFIABLE
    val summary: String,
    val rootCause: String,
    val suggestedFilePaths: List<String>
)

data class QaAuditResult(
    val overallStatus: String, // PASS | FAIL | WARNING
    val verifiedBugs: List<QaAuditBug>,
    val telemetrySummary: String,
    val compactFixPrompt: String,
    val modelUsed: String,
    val providerUsed: String,
    val thinkingLevel: String
)

data class QaKeyFrame(
    val timestampMs: Long,
    val reason: String,
    val mimeType: String = "image/jpeg",
    val dataBase64: String
)

data class QaRecordingSessionResult(
    val mp4FilePath: String,
    val galleryUriString: String? = null,
    val durationMs: Long,
    val timelineEvents: List<QaTimelineEvent>,
    val telemetrySamples: List<QaTelemetrySample>,
    val timelineJson: String,
    val telemetryJson: String
)

enum class AutoFixPhase {
    IDLE,
    RUNNING,
    WAITING_CI,
    PASSED,
    STOPPED_MAX_CYCLES,
    STOPPED_BY_USER,
    FAILED
}

data class AutoFixState(
    val phase: AutoFixPhase = AutoFixPhase.IDLE,
    val sessionId: String? = null,
    val owner: String = "",
    val repo: String = "",
    val baseBranch: String = "main",
    val branch: String = "",
    val prNumber: Int = 0,
    val prUrl: String = "",
    val actionsRunUrl: String = "",
    val artifactName: String = "",
    val artifactDownloadUrl: String = "",
    val cycle: Int = 0,
    val maxCycles: Int = MAX_CYCLES,
    val statusMessage: String = "",
    val targetPaths: List<String> = emptyList(),
    val errorMessage: String? = null
) {
    companion object {
        const val MAX_CYCLES = 3
    }
}

/**
 * Pure, deterministic state machine enforcing the strict MAX 3 cycles cap on the
 * GitHub Auto-Fix loop.
 */
object AutoFixStateMachine {
    const val MAX_CYCLES = 3

    fun startCycle1(owner: String, repo: String, baseBranch: String, targetPaths: List<String>): AutoFixState =
        AutoFixState(
            phase = AutoFixPhase.RUNNING,
            owner = owner.trim(),
            repo = repo.trim(),
            baseBranch = baseBranch.trim().ifEmpty { "main" },
            cycle = 1,
            maxCycles = MAX_CYCLES,
            statusMessage = "Cycle 1/$MAX_CYCLES: Fetching target files & generating surgical PR...",
            targetPaths = targetPaths
        )

    fun applyGatewayUpdate(
        current: AutoFixState,
        serverStatus: String,
        serverCycle: Int,
        sessionId: String?,
        branch: String?,
        prNumber: Int,
        prUrl: String?,
        actionsRunUrl: String?,
        message: String,
        artifactName: String? = null,
        artifactDownloadUrl: String? = null
    ): AutoFixState {
        if (current.phase == AutoFixPhase.STOPPED_BY_USER) {
            return current
        }
        val cappedCycle = serverCycle.coerceIn(1, MAX_CYCLES)
        val normStatus = serverStatus.trim().uppercase()
        val nextPhase = when (normStatus) {
            "PASSED", "BUILD_PASSED" -> AutoFixPhase.PASSED
            "MAX_CYCLES_REACHED", "STOPPED_MAX_CYCLES" -> AutoFixPhase.STOPPED_MAX_CYCLES
            "CI_FAILED" -> if (cappedCycle >= MAX_CYCLES) AutoFixPhase.STOPPED_MAX_CYCLES else AutoFixPhase.FAILED
            "CI_PENDING", "CI_RUNNING", "RETRY_COMMITTED",
            "WAITING_CI", "PR_OPENED_CI_PENDING", "CYCLE_PATCH_COMMITTED" -> AutoFixPhase.WAITING_CI
            else -> AutoFixPhase.RUNNING
        }
        return current.copy(
            phase = nextPhase,
            sessionId = sessionId ?: current.sessionId,
            branch = branch?.takeIf { it.isNotBlank() } ?: current.branch,
            prNumber = if (prNumber > 0) prNumber else current.prNumber,
            prUrl = prUrl?.takeIf { it.isNotBlank() } ?: current.prUrl,
            actionsRunUrl = actionsRunUrl?.takeIf { it.isNotBlank() } ?: current.actionsRunUrl,
            artifactName = artifactName?.takeIf { it.isNotBlank() } ?: current.artifactName,
            artifactDownloadUrl = artifactDownloadUrl?.takeIf { it.isNotBlank() } ?: current.artifactDownloadUrl,
            cycle = cappedCycle,
            maxCycles = MAX_CYCLES,
            statusMessage = message.ifBlank { current.statusMessage },
            errorMessage = if (nextPhase == AutoFixPhase.FAILED || nextPhase == AutoFixPhase.STOPPED_MAX_CYCLES) message else null
        )
    }

    fun canAdvanceOnFailure(currentCycle: Int, maxCycles: Int = MAX_CYCLES): Boolean {
        val safeMax = maxCycles.coerceIn(1, MAX_CYCLES)
        return currentCycle in 1 until safeMax
    }

    fun stopByUser(current: AutoFixState): AutoFixState =
        current.copy(
            phase = AutoFixPhase.STOPPED_BY_USER,
            statusMessage = "Auto-Fix stopped by user at Cycle ${current.cycle}/${MAX_CYCLES}."
        )
}

object QaTimelineSerializer {
    fun toJson(events: List<QaTimelineEvent>): String {
        val arr = JSONArray()
        for (ev in events) {
            arr.put(
                JSONObject().apply {
                    put("timestampMs", ev.timestampMs)
                    put("type", ev.type.name)
                    if (ev.packageName.isNotBlank()) put("packageName", ev.packageName)
                    if (ev.screenOrLabel.isNotBlank()) put("screenOrLabel", ev.screenOrLabel)
                    ev.xPx?.let { put("xPx", it.toDouble()) }
                    ev.yPx?.let { put("yPx", it.toDouble()) }
                    ev.viewportW?.let { put("viewportW", it) }
                    ev.viewportH?.let { put("viewportH", it) }
                    ev.httpCode?.let { put("httpCode", it) }
                    if (ev.detail.isNotBlank()) put("detail", ev.detail)
                }
            )
        }
        return arr.toString()
    }
}
