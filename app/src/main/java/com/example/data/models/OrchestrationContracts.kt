package com.example.data.models

enum class ProviderId {
    GEMINI,
    OPENROUTER,
    NVIDIA_NIM,
    GROQ,
    MISTRAL,
    CEREBRAS,
    GITHUB_MODELS,
    ANTHROPIC,
    OPENAI
}

enum class MoADepth {
    FAST,
    DEEP,
    MAX
}

enum class ThinkingMode(val displayName: String, val subtitle: String) {
    NORMAL("Normal", "Fast direct routing with low/minimal native reasoning"),
    HIGH("High", "Deep native reasoning + critical red-team verification"),
    CRITICAL("Critical", "Decompose -> parallel specialists -> red-team -> synthesis"),
    SUPER_EXTREME("SUPER EXTREME THINKING", "All healthy free providers in parallel + research + full verification");

    fun toMoADepth(): MoADepth = when (this) {
        NORMAL -> MoADepth.FAST
        HIGH, CRITICAL -> MoADepth.DEEP
        SUPER_EXTREME -> MoADepth.MAX
    }
}

enum class PowerStop(val displayName: String, val subtitle: String, val sliderIndex: Int) {
    DEFAULT("DEFAULT", "Balanced token budget & speed", 0),
    MAXIMUM_POWER("MAXIMUM POWER", "Work longer for better results", 1),
    ULTIMATE_MAX_POWER("ULTIMATE MAX POWER", "Extended deep reasoning, critique & file checks", 2);

    companion object {
        fun fromSliderIndex(index: Int): PowerStop =
            entries.find { it.sliderIndex == index } ?: DEFAULT

        fun fromNameOrLegacy(raw: String?): PowerStop = when (raw?.trim()?.uppercase()) {
            "DEFAULT" -> DEFAULT
            "MAX", "ULTIMATE_MAX_POWER" -> ULTIMATE_MAX_POWER
            "MAXIMUM_POWER" -> MAXIMUM_POWER
            else -> DEFAULT
        }
    }
}

enum class TargetFramework(val label: String) {
    ANDROID("Android"),
    WEB_APP_GAME("Web App / Game")
}

enum class ProjectCreationType(val label: String, val defaultTitle: String) {
    ANDROID_APP("Android App Project", "Build an Android app"),
    GAME("Interactive Game Project", "Create a game")
}

enum class StepStatus(val label: String) {
    PENDING("Pending"),
    RUNNING("Running"),
    DONE("Completed"),
    FAILED("Failed"),
    SKIPPED("Skipped"),
    BLOCKED("Blocked")
}

data class ExecutionStepItem(
    val stepId: String,
    val label: String,
    val status: StepStatus,
    val detail: String? = null
)

enum class ActivityEventKind(val label: String) {
    INSPECTION("File Inspection"),
    PLANNING("Planning"),
    EDIT("Artifact Edit"),
    VALIDATION("Validation"),
    RETRY("Failover / Retry"),
    WARNING("Warning"),
    INFO("Info")
}

data class ActivityEventItem(
    val id: String,
    val timestampMs: Long,
    val kind: ActivityEventKind,
    val title: String,
    val detail: String? = null
)

enum class AttachmentSource(val label: String) {
    LOCAL_FILE("Upload"),
    GOOGLE_DRIVE("Google Drive"),
    GITHUB_REPO("GitHub"),
    CAMERA("Camera")
}

enum class AttachmentImportState(val label: String) {
    PENDING("Pending"),
    IMPORTING("Importing"),
    READY("Ready"),
    ERROR("Failed")
}

data class AttachedFileItem(
    val id: String,
    val displayName: String,
    val source: AttachmentSource,
    val mimeType: String,
    val sizeBytes: Long,
    val state: AttachmentImportState,
    val contentPreview: String = "",
    val contextBlock: String = "",
    val errorMessage: String? = null
)

enum class ModelAvailability(val label: String) {
    AVAILABLE("Available"),
    RATE_LIMITED("Temporarily unavailable (Rate limit)"),
    NOT_CONFIGURED("Not configured"),
    AUTH_FAILED("Authentication failed"),
    DISABLED("Disabled"),
    RETIRED("Retired"),
    UNKNOWN("Unknown")
}

enum class TaskState(val displayName: String) {
    IDLE("Idle"),
    DRAFT("Draft"),
    QUEUED("Queued"),
    CLASSIFYING("Classifying"),
    ROUTING("Routing"),
    CHECKING_ACCESS("Checking Access"),
    PREPARING_CONTEXT("Preparing Context"),
    INSPECTING("Inspecting"),
    PLANNING("Planning"),
    IMPLEMENTING("Implementing"),
    STREAMING("Streaming"),
    VALIDATING("Validating"),
    VERIFYING("Verifying"),
    REVIEWING("Reviewing"),
    SYNTHESIZING("Synthesizing"),
    REPAIRING("Repairing"),
    RUNNING("Running"),
    PARTIALLY_COMPLETED("Partially Completed"),
    WAITING_FOR_QUOTA_RESET("Waiting for Quota Reset"),
    WAITING_FOR_AUTHORIZATION("Waiting for Authorization"),
    WAITING_FOR_BUDGET_APPROVAL("Waiting for Budget Approval"),
    WAITING_FOR_USER("Waiting for User"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

object TaskStateMachine {
    private val terminalStates = setOf(
        TaskState.COMPLETED,
        TaskState.FAILED,
        TaskState.CANCELLED
    )

    private val activeTimerStates = setOf(
        TaskState.QUEUED,
        TaskState.CLASSIFYING,
        TaskState.ROUTING,
        TaskState.CHECKING_ACCESS,
        TaskState.PREPARING_CONTEXT,
        TaskState.INSPECTING,
        TaskState.PLANNING,
        TaskState.IMPLEMENTING,
        TaskState.STREAMING,
        TaskState.VALIDATING,
        TaskState.VERIFYING,
        TaskState.REVIEWING,
        TaskState.SYNTHESIZING,
        TaskState.REPAIRING,
        TaskState.RUNNING
    )

    private val allowedTransitions: Map<TaskState, Set<TaskState>> = mapOf(
        TaskState.IDLE to setOf(TaskState.DRAFT, TaskState.QUEUED, TaskState.CLASSIFYING, TaskState.CANCELLED),
        TaskState.DRAFT to setOf(TaskState.QUEUED, TaskState.CLASSIFYING, TaskState.CANCELLED),
        TaskState.QUEUED to setOf(
            TaskState.CLASSIFYING, TaskState.ROUTING, TaskState.CHECKING_ACCESS, TaskState.PREPARING_CONTEXT,
            TaskState.INSPECTING, TaskState.PLANNING, TaskState.RUNNING,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.WAITING_FOR_AUTHORIZATION,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.WAITING_FOR_USER,
            TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.CLASSIFYING to setOf(
            TaskState.ROUTING, TaskState.CHECKING_ACCESS, TaskState.INSPECTING, TaskState.PLANNING,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.ROUTING to setOf(
            TaskState.CHECKING_ACCESS, TaskState.PREPARING_CONTEXT, TaskState.INSPECTING, TaskState.PLANNING,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.WAITING_FOR_AUTHORIZATION,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.CHECKING_ACCESS to setOf(
            TaskState.PREPARING_CONTEXT, TaskState.INSPECTING, TaskState.PLANNING,
            TaskState.WAITING_FOR_AUTHORIZATION, TaskState.WAITING_FOR_BUDGET_APPROVAL,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.PREPARING_CONTEXT to setOf(
            TaskState.INSPECTING, TaskState.PLANNING, TaskState.IMPLEMENTING, TaskState.STREAMING,
            TaskState.RUNNING, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.INSPECTING to setOf(
            TaskState.CLASSIFYING, TaskState.ROUTING, TaskState.CHECKING_ACCESS, TaskState.PREPARING_CONTEXT,
            TaskState.PLANNING, TaskState.IMPLEMENTING, TaskState.STREAMING, TaskState.RUNNING,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.WAITING_FOR_AUTHORIZATION,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.WAITING_FOR_USER,
            TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.PLANNING to setOf(
            TaskState.PREPARING_CONTEXT, TaskState.IMPLEMENTING, TaskState.STREAMING, TaskState.VALIDATING,
            TaskState.VERIFYING, TaskState.RUNNING,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.WAITING_FOR_AUTHORIZATION,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.WAITING_FOR_USER,
            TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.IMPLEMENTING to setOf(
            TaskState.STREAMING, TaskState.VALIDATING, TaskState.VERIFYING, TaskState.REVIEWING,
            TaskState.SYNTHESIZING, TaskState.REPAIRING,
            TaskState.WAITING_FOR_QUOTA_RESET, TaskState.WAITING_FOR_AUTHORIZATION,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.WAITING_FOR_USER,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.STREAMING to setOf(
            TaskState.VALIDATING, TaskState.VERIFYING, TaskState.REVIEWING, TaskState.SYNTHESIZING,
            TaskState.PARTIALLY_COMPLETED, TaskState.WAITING_FOR_QUOTA_RESET,
            TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.VALIDATING to setOf(
            TaskState.VERIFYING, TaskState.REVIEWING, TaskState.SYNTHESIZING, TaskState.REPAIRING,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.VERIFYING to setOf(
            TaskState.VALIDATING, TaskState.REVIEWING, TaskState.SYNTHESIZING, TaskState.REPAIRING,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.REVIEWING to setOf(
            TaskState.VALIDATING, TaskState.VERIFYING, TaskState.SYNTHESIZING, TaskState.REPAIRING,
            TaskState.IMPLEMENTING, TaskState.STREAMING,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.SYNTHESIZING to setOf(
            TaskState.VALIDATING, TaskState.VERIFYING, TaskState.REPAIRING,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.REPAIRING to setOf(
            TaskState.VALIDATING, TaskState.VERIFYING, TaskState.REVIEWING, TaskState.SYNTHESIZING,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.RUNNING to setOf(
            TaskState.CLASSIFYING, TaskState.ROUTING, TaskState.CHECKING_ACCESS, TaskState.PREPARING_CONTEXT,
            TaskState.INSPECTING, TaskState.PLANNING, TaskState.IMPLEMENTING, TaskState.STREAMING,
            TaskState.VALIDATING, TaskState.VERIFYING, TaskState.REVIEWING, TaskState.SYNTHESIZING,
            TaskState.REPAIRING, TaskState.WAITING_FOR_QUOTA_RESET, TaskState.WAITING_FOR_AUTHORIZATION,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.WAITING_FOR_USER,
            TaskState.PARTIALLY_COMPLETED, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.WAITING_FOR_QUOTA_RESET to setOf(
            TaskState.QUEUED, TaskState.CHECKING_ACCESS, TaskState.RUNNING, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.WAITING_FOR_AUTHORIZATION to setOf(
            TaskState.QUEUED, TaskState.CHECKING_ACCESS, TaskState.PLANNING, TaskState.IMPLEMENTING,
            TaskState.WAITING_FOR_BUDGET_APPROVAL, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.WAITING_FOR_BUDGET_APPROVAL to setOf(
            TaskState.QUEUED, TaskState.CHECKING_ACCESS, TaskState.PLANNING, TaskState.IMPLEMENTING,
            TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.WAITING_FOR_USER to setOf(
            TaskState.QUEUED, TaskState.PLANNING, TaskState.IMPLEMENTING, TaskState.COMPLETED, TaskState.CANCELLED
        ),
        TaskState.PARTIALLY_COMPLETED to setOf(
            TaskState.REPAIRING, TaskState.VALIDATING, TaskState.VERIFYING, TaskState.COMPLETED, TaskState.FAILED, TaskState.CANCELLED
        ),
        TaskState.COMPLETED to emptySet(),
        TaskState.FAILED to emptySet(),
        TaskState.CANCELLED to emptySet()
    )

    fun isTerminal(state: TaskState): Boolean = state in terminalStates

    fun isActiveTimerRunning(state: TaskState): Boolean = state in activeTimerStates

    fun canTransition(from: TaskState, to: TaskState): Boolean {
        if (from == to) return true
        return allowedTransitions[from]?.contains(to) == true
    }

    fun transition(from: TaskState, to: TaskState): TaskState {
        require(canTransition(from, to)) {
            "Illegal TaskState transition from $from to $to"
        }
        return to
    }
}

enum class CapabilityStatus {
    VERIFIED,
    PARTIALLY_VERIFIED,
    NOT_TESTED,
    UNSUPPORTED,
    FAILED
}

enum class QuotaExhaustionType(val label: String, val isRecoverable: Boolean) {
    RPM_EXHAUSTED("Requests-per-minute limit reached", true),
    TPM_EXHAUSTED("Tokens-per-minute limit reached", true),
    RPD_EXHAUSTED("Daily request quota exhausted", true),
    MODEL_QUOTA_EXHAUSTED("Model-specific free quota exhausted", true),
    BILLING_RESTRICTION("Billing or spend-cap restriction", false),
    AUTH_ERROR("Authentication or permission rejected", false),
    UNKNOWN_LIMIT("Transient rate or capacity limit", true)
}

enum class TaskCategory(val displayName: String) {
    GENERAL_CHAT("General Chat"),
    DEEP_REASONING("Deep Reasoning"),
    MATHEMATICS("Mathematics"),
    SCIENCE("Science"),
    PROGRAMMING("Programming"),
    CODE_DEBUGGING("Code Debugging"),
    APP_BUILDER("App Builder"),
    CREATIVE_WRITING("Creative Writing"),
    RESEARCH("Research"),
    SUMMARISATION("Summarisation"),
    TRANSLATION("Translation"),
    BENGALI_MULTILINGUAL("Bengali & Multilingual"),
    LOGICAL_ANALYSIS("Logical Analysis"),
    IMAGE_UNDERSTANDING("Image Understanding")
}

enum class UpgradeDecision {
    PROMOTED,
    KEPT_EQUAL,
    REJECTED_DOWNGRADE
}

data class ProviderCallTrace(
    val stage: String, // "ARCHITECT" | "RESEARCH" | "SPECIALIST" | "VERIFIER" | "CRITIC" | "JUDGE"
    val roleLabel: String,
    val providerId: ProviderId,
    val originCompany: String,
    val modelId: String,
    val status: String, // "SUCCESS" | "FAILED" | "TIMEOUT" | "RATE_LIMITED_FAILOVER"
    val latencyMs: Long,
    val estimatedTokens: Int?,
    val appliedReasoningConfig: String = "Default",
    val errorMessage: String? = null
)

data class GeneratedArtifactFile(
    val path: String,
    val language: String,
    val content: String
)

data class ResearchCitation(
    val title: String,
    val url: String,
    val snippet: String,
    val sourceKind: String
)

data class ResearchSummary(
    val performedLiveSearch: Boolean,
    val statusNote: String,
    val queries: List<String> = emptyList(),
    val citations: List<ResearchCitation> = emptyList()
)

data class UpgradeAuditEntry(
    val timestampIso: String,
    val providerId: ProviderId,
    val fromModelId: String,
    val toModelId: String,
    val fromScore: Int,
    val toScore: Int,
    val decision: UpgradeDecision,
    val reason: String
)

data class CodeValidationResult(
    val isValid: Boolean,
    val summary: String,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
)

data class RequestAuditRecord(
    val requestId: String,
    val timestampIso: String,
    val selectedEngine: String,
    val thinkingMode: ThinkingMode,
    val backendModelId: String,
    val hostingProvider: String,
    val requestedCapability: String,
    val appliedReasoningConfig: String,
    val modelsCalledCount: Int,
    val success: Boolean,
    val latencyMs: Long,
    val promptTokens: Int?,
    val completionTokens: Int?,
    val fallbackUsed: Boolean,
    val synthesisUsed: Boolean,
    val errorSummary: String? = null
)

enum class SuperMixStage(val label: String) {
    INITIALIZING("Initializing"),
    PARALLEL_THINKING("Parallel Multi-Model Thinking"),
    DEEP_SYNTHESIS("Deep Master Synthesis"),
    EXTRACTING_PREVIEW("Extracting Code & Preview"),
    COMPLETED("Completed"),
    FAILED("Failed")
}

enum class FusedModelRunStatus(val label: String) {
    ACTIVE("Active"),
    SYNTHESIZING("Synthesizing"),
    DONE("Done"),
    SKIPPED("Skipped")
}

data class FusedModelParticipant(
    val internalId: String,
    val modelName: String,
    val officialModelId: String,
    val providerDisplayName: String,
    val providerShortBadge: String,
    val status: FusedModelRunStatus = FusedModelRunStatus.ACTIVE,
    val latencyMs: Long? = null,
    val detail: String? = null
)

data class SuperMixExecutionState(
    val isRunning: Boolean = false,
    val activeEngineName: String = "SUPER MIXED MULTI MODEL",
    val fusedModelNames: List<String> = emptyList(),
    val participants: List<FusedModelParticipant> = emptyList(),
    val completedProposers: Int = 0,
    val totalProposers: Int = 0,
    val currentStage: SuperMixStage = SuperMixStage.INITIALIZING,
    val progressPercent: Int = 0,
    val elapsedMillis: Long = 0L,
    val remainingStepsSummary: String = "",
    val topologyLabel: String = "",
    val activePoolSummary: String = ""
) {
    val engineName: String get() = activeEngineName
    val remainingWork: String get() = remainingStepsSummary
    val respondedCount: Int get() = participants.count { it.status == FusedModelRunStatus.DONE }
    val activeCount: Int get() = participants.count {
        it.status == FusedModelRunStatus.ACTIVE ||
            it.status == FusedModelRunStatus.SYNTHESIZING
    }
    val skippedCount: Int get() = participants.count { it.status == FusedModelRunStatus.SKIPPED }
}

sealed class PipelineEvent {
    data class TaskStateChanged(
        val state: TaskState,
        val detail: String? = null
    ) : PipelineEvent()

    data class SuperMixProgress(
        val state: SuperMixExecutionState
    ) : PipelineEvent()

    data class ActivityLogged(
        val event: ActivityEventItem
    ) : PipelineEvent()

    data class StageStarted(
        val stage: String,
        val message: String,
        val providers: List<ProviderId>
    ) : PipelineEvent()

    data class StepUpdate(
        val stepId: String,
        val label: String,
        val status: StepStatus,
        val detail: String? = null
    ) : PipelineEvent()

    data class WorkspaceFileStats(
        val lookedThroughFiles: Int,
        val editedFiles: Int
    ) : PipelineEvent()

    data class SilentModelCooldown(
        val modelId: String,
        val retryAfterMs: Long,
        val remainingHealthyCount: Int
    ) : PipelineEvent()

    data class AllModelsExhausted(
        val retryInMs: Long,
        val message: String
    ) : PipelineEvent()

    data class ThinkingChunk(val text: String) : PipelineEvent()

    data class TokenChunk(val text: String) : PipelineEvent()

    data class ProviderFinished(val trace: ProviderCallTrace) : PipelineEvent()

    data class Completed(
        val finalAnswerMarkdown: String,
        val taskCategory: TaskCategory,
        val thinkingMode: ThinkingMode,
        val powerStop: PowerStop = PowerStop.DEFAULT,
        val ensembleMode: String, // "MULTI_PROVIDER_MOA" | "INTERNAL_3PASS_MOA" | "SINGLE_MODEL_DIRECT" | "SINGLE_FAST_ROUTE"
        val traces: List<ProviderCallTrace>,
        val artifacts: List<GeneratedArtifactFile> = emptyList(),
        val previewHtml: String? = null,
        val researchSummary: ResearchSummary? = null,
        val codeValidation: CodeValidationResult? = null,
        val lookedThroughFiles: Int = 0,
        val editedFiles: Int = 0,
        val totalLatencyMs: Long,
        val modelDisplayName: String = "SUPER MIXED MULTI MODEL",
        val taskState: TaskState = TaskState.COMPLETED,
        val steps: List<ExecutionStepItem> = emptyList(),
        val activityEvents: List<ActivityEventItem> = emptyList()
    ) : PipelineEvent()

    data class Error(
        val code: String,
        val message: String,
        val recoverable: Boolean
    ) : PipelineEvent()
}
