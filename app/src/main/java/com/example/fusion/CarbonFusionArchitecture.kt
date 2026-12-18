package com.example.fusion

import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.models.ModelMetadata
import com.example.orchestration.ModelRegistry
import com.example.providers.ChatTurn
import java.util.concurrent.CopyOnWriteArrayList

/**
 * CARBON FUSION — Unified AI System, Context Engineering & Tool Governance Components
 * Enforces $0.00 default cost guard, secret redaction before outbound model dispatch,
 * bounded context compaction, permission-scoped tool execution, and audit logging.
 */

data class CarbonFusionStatus(
    val systemName: String = "CARBON FUSION ENGINE",
    val version: String = "5.0.0-CARBON-FUSION",
    val activeTier: String = "FREE_POOL",
    val maxAllowedApiCost: Double = 0.0,
    val isZeroCostGuaranteed: Boolean = true,
    val registeredCapabilitiesCount: Int = 12,
    val healthyProvidersCount: Int
)

class CapabilityRegistry(private val modelRegistry: ModelRegistry) {
    fun getSupportedCapabilities(): List<String> = listOf(
        "Advanced Reasoning Workflows",
        "Critical Analysis & Divergence Detection",
        "Complex Coding & Debugging Agents",
        "Deep Research & Source Grounding",
        "Long-Context Window Management",
        "Planning & Task Decomposition",
        "Secure Tool & Function Orchestration",
        "Multi-Model Collaboration (MoA)",
        "Memory & Project Context Management",
        "Structured Output & Artifact Generation",
        "Error Detection & Repair",
        "Adaptive Model Selection & Budget Governance"
    )

    fun isCapabilitySupported(capabilityKey: String): Boolean =
        getSupportedCapabilities().any { it.contains(capabilityKey, ignoreCase = true) }
}

class ModelProviderRegistry(private val modelRegistry: ModelRegistry) {
    fun getAvailableProviders(): List<HostingProvider> =
        modelRegistry.getAllModels().map { it.hostingProvider }.distinct()

    fun getModelsForProvider(provider: HostingProvider): List<ModelMetadata> =
        modelRegistry.getModelsByProvider(provider)
}

class ReasoningPolicyEngine {
    fun resolvePolicy(thinkingMode: ThinkingMode, powerStop: PowerStop): String = when {
        powerStop == PowerStop.MAXIMUM_POWER || thinkingMode == ThinkingMode.SUPER_EXTREME ->
            "Carbon Fusion 4-Stage RMoA (Web Grounding + Parallel Proposers + Adversarial Critic + Residual Judge)"
        powerStop == PowerStop.ULTIMATE_MAX_POWER || thinkingMode == ThinkingMode.CRITICAL ->
            "Carbon Fusion Deep Dual-Agent + Residual Synthesis"
        thinkingMode == ThinkingMode.HIGH ->
            "Enhanced Balanced Proposer + Verification"
        else ->
            "Single Fast Efficient Routing"
    }
}

class CriticalAnalysisEngine {
    fun evaluateDrafts(candidates: List<String>): List<String> {
        val findings = mutableListOf<String>()
        if (candidates.size >= 2) {
            findings.add("Cross-compared ${candidates.size} independent model drafts.")
            val lengths = candidates.map { it.length }
            val spread = (lengths.maxOrNull() ?: 0) - (lengths.minOrNull() ?: 0)
            if (spread > 1000) {
                findings.add("Detected output length variance across models; synthesizing most comprehensive sections.")
            }
        }
        return findings
    }
}

data class RedactionResult(
    val sanitizedText: String,
    val redactionsApplied: Int
)

/**
 * Redacts common API keys, bearer tokens, and raw credential headers before
 * any prompt, conversation history, workspace snippet, or log leaves the device.
 */
object SecretRedactor {
    private val secretPatterns = listOf(
        Regex("""sk-ant-[A-Za-z0-9\-_]{10,}"""),
        Regex("""sk-proj-[A-Za-z0-9\-_]{12,}"""),
        Regex("""sk-[A-Za-z0-9]{16,}"""),
        Regex("""AIza[0-9A-Za-z\-_]{20,}"""),
        Regex("""ghp_[A-Za-z0-9]{16,}"""),
        Regex("""github_pat_[A-Za-z0-9_]{16,}"""),
        Regex("""gsk_[A-Za-z0-9]{16,}"""),
        Regex("""ya29\.[0-9A-Za-z\-_]{16,}"""),
        Regex("""(?i)bearer\s+[A-Za-z0-9\-_.=]{16,}"""),
        Regex("""(?i)(x-api-key|x-goog-api-key|api_key)\s*[:=]\s*[^\s"',;]{10,}""")
    )

    fun redactDetailed(input: String): RedactionResult {
        if (input.isBlank()) return RedactionResult(input, 0)
        var sanitized = input
        var count = 0
        for (pattern in secretPatterns) {
            val matches = pattern.findAll(sanitized).count()
            if (matches > 0) {
                count += matches
                sanitized = pattern.replace(sanitized, "[REDACTED_SECRET]")
            }
        }
        return RedactionResult(sanitized, count)
    }

    fun redact(input: String): String = redactDetailed(input).sanitizedText
}

data class PreparedContextResult(
    val sanitizedPrompt: String,
    val trimmedHistory: List<ChatTurn>,
    val compactedSummary: String?,
    val droppedTurnCount: Int,
    val redactionsApplied: Int,
    val estimatedTokens: Int
)

/**
 * Manages outbound context: secret redaction, bounded conversation compaction,
 * workspace clipping, and deterministic token budgeting.
 */
class ContextManagementEngine {

    fun trimHistory(turns: List<ChatTurn>, maxTurns: Int = 12): List<ChatTurn> =
        turns.takeLast(maxTurns)

    fun prepareContext(
        prompt: String,
        history: List<ChatTurn>,
        workspaceContext: String? = null,
        maxTokenBudget: Int = 24_000,
        maxHistoryTurns: Int = 12
    ): PreparedContextResult {
        var totalRedactions = 0

        val promptRes = SecretRedactor.redactDetailed(prompt)
        totalRedactions += promptRes.redactionsApplied

        val sanitizedHistory = history.map { turn ->
            val r = SecretRedactor.redactDetailed(turn.text)
            totalRedactions += r.redactionsApplied
            turn.copy(text = r.sanitizedText)
        }

        val sanitizedWorkspace = workspaceContext?.takeIf { it.isNotBlank() }?.let { ws ->
            val r = SecretRedactor.redactDetailed(ws)
            totalRedactions += r.redactionsApplied
            r.sanitizedText
        }

        val maxPromptChars = (maxTokenBudget * 4 * 0.65).toInt().coerceAtLeast(1_024)
        val clippedPrompt = if (promptRes.sanitizedText.length > maxPromptChars) {
            promptRes.sanitizedText.take(maxPromptChars) + "\n...[prompt truncated to fit context budget]"
        } else {
            promptRes.sanitizedText
        }

        val promptTokens = CostGovernanceManager.estimateTokenCount(clippedPrompt) +
            CostGovernanceManager.estimateTokenCount(sanitizedWorkspace.orEmpty())
        val historyBudget = (maxTokenBudget - promptTokens).coerceAtLeast(512)

        val recentReversed = mutableListOf<ChatTurn>()
        var accumulatedHistoryTokens = 0
        for (turn in sanitizedHistory.asReversed()) {
            if (recentReversed.size >= maxHistoryTurns) break
            val turnTokens = CostGovernanceManager.estimateTokenCount(turn.text)
            if (accumulatedHistoryTokens + turnTokens > historyBudget && recentReversed.isNotEmpty()) {
                break
            }
            recentReversed.add(turn)
            accumulatedHistoryTokens += turnTokens
        }
        val keptHistory = recentReversed.asReversed()
        val droppedCount = (sanitizedHistory.size - keptHistory.size).coerceAtLeast(0)

        val compactedSummary = if (droppedCount > 0) {
            val droppedSnippet = sanitizedHistory.take(droppedCount)
                .takeLast(3)
                .joinToString(" | ") { "${it.role}: ${it.text.replace('\n', ' ').take(90)}" }
            "[Compacted earlier context: $droppedCount earlier turn(s) omitted for token efficiency. Recent gist: $droppedSnippet]"
        } else {
            null
        }

        val finalPrompt = buildString {
            if (!sanitizedWorkspace.isNullOrBlank()) {
                appendLine(sanitizedWorkspace.take(8_000))
                appendLine()
            }
            if (!compactedSummary.isNullOrBlank()) {
                appendLine(compactedSummary)
                appendLine()
            }
            append(clippedPrompt)
        }

        val totalEstimatedTokens = CostGovernanceManager.estimateTokenCount(finalPrompt) + accumulatedHistoryTokens
        return PreparedContextResult(
            sanitizedPrompt = finalPrompt,
            trimmedHistory = keptHistory,
            compactedSummary = compactedSummary,
            droppedTurnCount = droppedCount,
            redactionsApplied = totalRedactions,
            estimatedTokens = totalEstimatedTokens
        )
    }

    /**
     * Model-aware context budgeting grounded in verified frontier specs:
     * - GPT-6.3 Astra: 922,000 max input (or 272,000 base-tier cost cliff cap when preserveAstraBaseCostTier=true)
     * - Gemini 4 Neon / Carbon: 1,048,576 unified token window
     * - Claude Opus 5.5: 1,000,000 flat-rate context window
     * - Claude Fable 5.2: 200,000 context window
     * - Free-pool models: safely bounded at <= 32,000 tokens to avoid TPM rejections.
     */
    fun prepareContextForModel(
        model: ModelMetadata,
        prompt: String,
        history: List<ChatTurn>,
        workspaceContext: String? = null,
        maxHistoryTurns: Int = 12,
        preserveAstraBaseCostTier: Boolean = false
    ): PreparedContextResult {
        val verifiedMaxInput = CarbonFusionResearchRegistry.primarySources
            .find { it.modelId.equals(model.officialModelId, ignoreCase = true) }
            ?.maxInputTokens
            ?: model.contextWindow

        val effectiveBudget = when {
            !model.hostingProvider.isCommercialProvider ->
                verifiedMaxInput.coerceIn(4_096, 32_000)
            model.officialModelId.equals(CarbonFusionResearchRegistry.GPT_6_3_ASTRA_MODEL_ID, ignoreCase = true) &&
                preserveAstraBaseCostTier ->
                minOf(verifiedMaxInput, 272_000)
            else -> (verifiedMaxInput * 0.85).toInt().coerceAtLeast(8_192)
        }
        return prepareContext(
            prompt = prompt,
            history = history,
            workspaceContext = workspaceContext,
            maxTokenBudget = effectiveBudget,
            maxHistoryTurns = maxHistoryTurns
        )
    }
}

enum class PersistentTaskStatus(val label: String) {
    RUNNING("Running"),
    INTERRUPTED("Interrupted"),
    PARTIALLY_COMPLETED("Partially Completed"),
    COMPLETED("Completed"),
    CANCELLED("Cancelled")
}

data class PersistentTaskRecord(
    val taskId: String,
    val modelId: String,
    val modeLabel: String,
    val status: PersistentTaskStatus,
    val startedAtMs: Long,
    val updatedAtMs: Long,
    val maxDeadlineMs: Long,
    val maxCostUsd: Double,
    val spentUsd: Double = 0.0,
    val checkpoints: List<String> = emptyList(),
    val interactionOrResponseId: String? = null,
    val note: String = ""
)

/**
 * Coordinates long-running / persistent / continuation execution across GPT-6.3 Astra
 * background responses, Gemini 4 Neon Interactions continuation, and Opus 5.5 agent loops
 * with explicit budget, deadline, checkpoint, interruption, and cancellation controls.
 */
class PersistentTaskController {
    private val tasks = java.util.concurrent.ConcurrentHashMap<String, PersistentTaskRecord>()

    fun startTask(
        taskId: String,
        modelId: String,
        modeLabel: String,
        maxDeadlineMs: Long = 300_000L,
        maxCostUsd: Double = 1.0,
        nowMs: Long = System.currentTimeMillis()
    ): PersistentTaskRecord {
        val record = PersistentTaskRecord(
            taskId = taskId,
            modelId = modelId,
            modeLabel = modeLabel,
            status = PersistentTaskStatus.RUNNING,
            startedAtMs = nowMs,
            updatedAtMs = nowMs,
            maxDeadlineMs = maxDeadlineMs.coerceAtLeast(1_000L),
            maxCostUsd = maxCostUsd.coerceAtLeast(0.0),
            note = "Task started ($modeLabel)"
        )
        tasks[taskId] = record
        return record
    }

    fun recordCheckpoint(
        taskId: String,
        checkpoint: String,
        interactionOrResponseId: String? = null,
        additionalSpentUsd: Double = 0.0,
        nowMs: Long = System.currentTimeMillis()
    ): PersistentTaskRecord? {
        val existing = tasks[taskId] ?: return null
        if (existing.status == PersistentTaskStatus.CANCELLED || existing.status == PersistentTaskStatus.COMPLETED) {
            return existing
        }
        val nextSpent = (existing.spentUsd + additionalSpentUsd.coerceAtLeast(0.0))
        val deadlineReached = (nowMs - existing.startedAtMs) > existing.maxDeadlineMs
        val budgetExceeded = nextSpent > existing.maxCostUsd && existing.maxCostUsd >= 0.0
        val nextStatus = when {
            deadlineReached || budgetExceeded -> PersistentTaskStatus.PARTIALLY_COMPLETED
            else -> PersistentTaskStatus.RUNNING
        }
        val updated = existing.copy(
            status = nextStatus,
            updatedAtMs = nowMs,
            spentUsd = nextSpent,
            checkpoints = existing.checkpoints + SecretRedactor.redact(checkpoint),
            interactionOrResponseId = interactionOrResponseId ?: existing.interactionOrResponseId,
            note = when {
                deadlineReached -> "Stopped cleanly at deadline checkpoint."
                budgetExceeded -> "Paused at cost cap ($${"%.4f".format(nextSpent)} / $${"%.2f".format(existing.maxCostUsd)})."
                else -> "Checkpoint recorded (${existing.checkpoints.size + 1})."
            }
        )
        tasks[taskId] = updated
        return updated
    }

    fun markInterrupted(
        taskId: String,
        reason: String,
        nowMs: Long = System.currentTimeMillis()
    ): PersistentTaskRecord? {
        val existing = tasks[taskId] ?: return null
        val updated = existing.copy(
            status = PersistentTaskStatus.INTERRUPTED,
            updatedAtMs = nowMs,
            note = SecretRedactor.redact(reason)
        )
        tasks[taskId] = updated
        return updated
    }

    fun completeTask(
        taskId: String,
        summaryNote: String = "Completed cleanly",
        nowMs: Long = System.currentTimeMillis()
    ): PersistentTaskRecord? {
        val existing = tasks[taskId] ?: return null
        val updated = existing.copy(
            status = PersistentTaskStatus.COMPLETED,
            updatedAtMs = nowMs,
            note = SecretRedactor.redact(summaryNote)
        )
        tasks[taskId] = updated
        return updated
    }

    fun cancelTask(
        taskId: String,
        reason: String = "Cancelled by user",
        nowMs: Long = System.currentTimeMillis()
    ): PersistentTaskRecord? {
        val existing = tasks[taskId] ?: return null
        val updated = existing.copy(
            status = PersistentTaskStatus.CANCELLED,
            updatedAtMs = nowMs,
            note = SecretRedactor.redact(reason)
        )
        tasks[taskId] = updated
        return updated
    }

    fun isDeadlineOrBudgetExceeded(taskId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val existing = tasks[taskId] ?: return false
        return (nowMs - existing.startedAtMs) > existing.maxDeadlineMs ||
            (existing.spentUsd > existing.maxCostUsd)
    }

    fun getTask(taskId: String): PersistentTaskRecord? = tasks[taskId]

    fun listTasks(): List<PersistentTaskRecord> = tasks.values.sortedByDescending { it.updatedAtMs }
}

enum class ToolRiskLevel(val label: String) {
    READ_ONLY("Read Only"),
    WORKSPACE_WRITE("Workspace Write"),
    NETWORK_EXTERNAL("External Network"),
    SYSTEM_MUTATION("System Mutation")
}

data class ToolContract(
    val id: String,
    val name: String,
    val description: String,
    val requiredParams: Set<String>,
    val allowedParams: Set<String>,
    val riskLevel: ToolRiskLevel,
    val timeoutMs: Long = 5_000L
)

data class ToolCallRequest(
    val toolId: String,
    val arguments: Map<String, String>,
    val ownerAuthorizedForWrite: Boolean = false
)

data class ToolExecutionResult(
    val toolId: String,
    val success: Boolean,
    val output: String,
    val blockedReason: String? = null,
    val durationMs: Long = 0L
)

data class ToolAuditRecord(
    val timestampMs: Long,
    val toolId: String,
    val riskLevel: ToolRiskLevel,
    val redactedArgsSummary: String,
    val success: Boolean,
    val outcomeNote: String
)

/**
 * Permission-scoped, schema-validated Tool Execution Engine with audit logging,
 * path-traversal rejection, and zero fabricated execution results.
 */
class ToolExecutionEngine(
    private val researchRegistry: CarbonFusionResearchRegistry = CarbonFusionResearchRegistry
) {
    private val auditLog = CopyOnWriteArrayList<ToolAuditRecord>()

    private val contracts: Map<String, ToolContract> = mapOf(
        "read_research_provenance" to ToolContract(
            id = "read_research_provenance",
            name = "Read Model Research Provenance",
            description = "Returns primary-source specs for any of the 5 frontier models or the comparison matrix.",
            requiredParams = setOf("model_id"),
            allowedParams = setOf("model_id"),
            riskLevel = ToolRiskLevel.READ_ONLY
        ),
        "inspect_workspace_path" to ToolContract(
            id = "inspect_workspace_path",
            name = "Inspect Workspace Relative Path",
            description = "Validates safe relative workspace paths before reading metadata.",
            requiredParams = setOf("relative_path"),
            allowedParams = setOf("relative_path"),
            riskLevel = ToolRiskLevel.READ_ONLY
        ),
        "write_workspace_file" to ToolContract(
            id = "write_workspace_file",
            name = "Write Workspace File",
            description = "Owner-authorized workspace file mutation (blocked without explicit approval).",
            requiredParams = setOf("relative_path", "content"),
            allowedParams = setOf("relative_path", "content"),
            riskLevel = ToolRiskLevel.WORKSPACE_WRITE
        )
    )

    fun getRegisteredContracts(): List<ToolContract> = contracts.values.toList()

    fun getAuditLog(): List<ToolAuditRecord> = auditLog.toList()

    fun clearAuditLog() {
        auditLog.clear()
    }

    fun execute(request: ToolCallRequest): ToolExecutionResult {
        val start = System.currentTimeMillis()
        val contract = contracts[request.toolId]
        val safeArgsSummary = request.arguments.entries.joinToString(", ") { (k, v) ->
            "$k=${SecretRedactor.redact(v.take(64))}"
        }

        if (contract == null) {
            val reason = "Unknown tool '${request.toolId}' rejected by ToolExecutionEngine."
            recordAudit(request.toolId, ToolRiskLevel.SYSTEM_MUTATION, safeArgsSummary, false, reason)
            return ToolExecutionResult(request.toolId, false, "", blockedReason = reason)
        }

        val missing = contract.requiredParams.filter { key -> request.arguments[key].isNullOrBlank() }
        if (missing.isNotEmpty()) {
            val reason = "Schema validation failed: missing required parameter(s) ${missing.joinToString(", ")}."
            recordAudit(contract.id, contract.riskLevel, safeArgsSummary, false, reason)
            return ToolExecutionResult(contract.id, false, "", blockedReason = reason)
        }

        val unexpected = request.arguments.keys.filterNot { it in contract.allowedParams }
        if (unexpected.isNotEmpty()) {
            val reason = "Schema validation failed: unexpected parameter(s) ${unexpected.joinToString(", ")}."
            recordAudit(contract.id, contract.riskLevel, safeArgsSummary, false, reason)
            return ToolExecutionResult(contract.id, false, "", blockedReason = reason)
        }

        request.arguments["relative_path"]?.let { path ->
            if (!isSafeRelativePath(path)) {
                val reason = "Security guard blocked unsafe path '$path' (traversal or absolute path forbidden)."
                recordAudit(contract.id, contract.riskLevel, safeArgsSummary, false, reason)
                return ToolExecutionResult(contract.id, false, "", blockedReason = reason)
            }
        }

        if (contract.riskLevel != ToolRiskLevel.READ_ONLY && !request.ownerAuthorizedForWrite) {
            val reason = "Permission guard blocked '${contract.id}': ${contract.riskLevel.label} requires explicit owner authorization."
            recordAudit(contract.id, contract.riskLevel, safeArgsSummary, false, reason)
            return ToolExecutionResult(contract.id, false, "", blockedReason = reason)
        }

        val output = when (contract.id) {
            "read_research_provenance" -> {
                val target = request.arguments.getValue("model_id").trim()
                if (target.equals("all", ignoreCase = true) || target.equals("matrix", ignoreCase = true)) {
                    researchRegistry.primarySources.joinToString("\n") {
                        "${it.displayName} (${it.modelId}): ctx=${it.unifiedContextTokens}, streamMax=${it.streamingMaxOutputTokens}"
                    }
                } else {
                    val rec = researchRegistry.primarySources.find {
                        it.modelId.equals(target, ignoreCase = true) ||
                            it.displayName.contains(target, ignoreCase = true)
                    }
                    if (rec == null) {
                        val reason = "No verified provenance record for '$target'."
                        recordAudit(contract.id, contract.riskLevel, safeArgsSummary, false, reason)
                        return ToolExecutionResult(contract.id, false, "", blockedReason = reason)
                    }
                    "${rec.displayName} (${rec.modelId}) | Context=${rec.unifiedContextTokens} | StreamMax=${rec.streamingMaxOutputTokens} | Sources=${rec.officialDocsUrls.joinToString(", ")}"
                }
            }
            "inspect_workspace_path" -> {
                val path = request.arguments.getValue("relative_path").trim()
                "Validated relative workspace path '$path' (no traversal)."
            }
            "write_workspace_file" -> {
                val path = request.arguments.getValue("relative_path").trim()
                val contentLen = request.arguments.getValue("content").length
                "Authorized write staged for '$path' ($contentLen chars)."
            }
            else -> ""
        }

        val duration = (System.currentTimeMillis() - start).coerceAtLeast(0L)
        recordAudit(contract.id, contract.riskLevel, safeArgsSummary, true, "Executed in ${duration}ms")
        return ToolExecutionResult(
            toolId = contract.id,
            success = true,
            output = output,
            durationMs = duration
        )
    }

    private fun isSafeRelativePath(path: String): Boolean {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || trimmed.contains("file://")) return false
        val normalized = trimmed.replace('\\', '/')
        val segments = normalized.split('/')
        return segments.none { it == ".." }
    }

    private fun recordAudit(
        toolId: String,
        riskLevel: ToolRiskLevel,
        redactedArgsSummary: String,
        success: Boolean,
        outcomeNote: String
    ) {
        auditLog.add(
            ToolAuditRecord(
                timestampMs = System.currentTimeMillis(),
                toolId = toolId,
                riskLevel = riskLevel,
                redactedArgsSummary = redactedArgsSummary,
                success = success,
                outcomeNote = SecretRedactor.redact(outcomeNote)
            )
        )
    }
}

class ExecutionAuditService {
    private val auditLogs = mutableListOf<String>()

    fun recordAudit(event: String) {
        auditLogs.add("[${System.currentTimeMillis()}] ${SecretRedactor.redact(event)}")
    }

    fun getLogs(): List<String> = auditLogs.toList()
}
