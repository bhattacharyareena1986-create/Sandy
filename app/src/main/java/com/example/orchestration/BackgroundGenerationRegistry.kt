package com.example.orchestration

import com.example.data.models.ActivityEventItem
import com.example.data.models.ExecutionStepItem
import com.example.data.models.FusedModelParticipant
import com.example.data.models.SuperMixExecutionState
import com.example.data.models.TaskState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class ActiveGenerationSnapshot(
    val conversationId: String,
    val requestId: String,
    val assistantMessageId: String,
    val isGenerating: Boolean = true,
    val taskState: TaskState = TaskState.QUEUED,
    val streamingText: String = "",
    val streamingThinkingText: String = "",
    val statusBanner: String? = null,
    val streamingModelLabel: String? = null,
    val executionSteps: List<ExecutionStepItem> = emptyList(),
    val activityEvents: List<ActivityEventItem> = emptyList(),
    val lookedThroughFiles: Int = 0,
    val editedFiles: Int = 0,
    val thinkingStartedAtMs: Long = 0L,
    val thinkingCompletedDurationMs: Long? = null,
    val superMixExecutionState: SuperMixExecutionState = SuperMixExecutionState(),
    val activeFusedModels: List<FusedModelParticipant> = emptyList()
)

/**
 * Application-scoped registry of in-flight generations so backgrounding, navigating to
 * Settings, or switching conversations never drops active orchestration state or Room flushes.
 */
class BackgroundGenerationRegistry {
    private val jobs = ConcurrentHashMap<String, Job>()
    private val snapshots = ConcurrentHashMap<String, ActiveGenerationSnapshot>()
    private val _activeConversationIds = MutableStateFlow<Set<String>>(emptySet())
    val activeConversationIds: StateFlow<Set<String>> = _activeConversationIds.asStateFlow()

    fun register(conversationId: String, job: Job, snapshot: ActiveGenerationSnapshot) {
        jobs[conversationId] = job
        snapshots[conversationId] = snapshot
        _activeConversationIds.value = snapshots.keys.toSet()
    }

    fun updateSnapshot(
        conversationId: String,
        transform: (ActiveGenerationSnapshot) -> ActiveGenerationSnapshot
    ) {
        snapshots.computeIfPresent(conversationId) { _, existing ->
            transform(existing)
        }
    }

    fun getSnapshot(conversationId: String): ActiveGenerationSnapshot? = snapshots[conversationId]

    fun getLatestActiveSnapshot(): ActiveGenerationSnapshot? =
        snapshots.values.maxByOrNull { it.thinkingStartedAtMs }

    fun cancel(conversationId: String) {
        jobs.remove(conversationId)?.cancel()
        snapshots.remove(conversationId)
        _activeConversationIds.value = snapshots.keys.toSet()
    }

    fun complete(conversationId: String, requestId: String) {
        val current = snapshots[conversationId]
        if (current != null && current.requestId == requestId) {
            jobs.remove(conversationId)
            snapshots.remove(conversationId)
            _activeConversationIds.value = snapshots.keys.toSet()
        }
    }
}
