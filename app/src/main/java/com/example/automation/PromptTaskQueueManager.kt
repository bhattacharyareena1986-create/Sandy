package com.example.automation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Pillar 3 — Sequential Multi-Prompt Task Queue Manager.
 *
 * Supports two execution backends:
 * - [ExecutionBackend.DIRECT_API]: Fastest and most reliable — executes prompt chains directly
 *   via Sandy's API/chat pipeline without fragile UI clicks.
 * - [ExecutionBackend.CHROME_UI_AGENT]: Opt-in Scoped Agent mode targeting `com.android.chrome`
 *   using [ScopedAgentExecutor] with allowlist protection and stability verification.
 */
enum class ExecutionBackend {
    DIRECT_API,
    CHROME_UI_AGENT
}

enum class QueuedPromptStatus {
    PENDING,
    RUNNING,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class QueuedPromptItem(
    val id: String = UUID.randomUUID().toString(),
    val prompt: String,
    val status: QueuedPromptStatus = QueuedPromptStatus.PENDING,
    val summary: String? = null
)

data class PromptQueueSnapshot(
    val backend: ExecutionBackend = ExecutionBackend.DIRECT_API,
    val isRunning: Boolean = false,
    val currentIndex: Int = -1,
    val items: List<QueuedPromptItem> = emptyList(),
    val statusMessage: String = "Idle"
)

class PromptTaskQueueManager(
    private val directApiRunner: suspend (prompt: String) -> Result<String> = {
        Result.failure(IllegalStateException("Direct API runner not configured."))
    },
    private val scopedAgentExecutor: ScopedAgentExecutor? = null,
    private val onTaskFinishedAnnouncement: (String) -> Unit = {},
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private var queueJob: Job? = null

    private val _snapshot = MutableStateFlow(PromptQueueSnapshot())
    val snapshot: StateFlow<PromptQueueSnapshot> = _snapshot.asStateFlow()

    fun setBackend(backend: ExecutionBackend) {
        if (_snapshot.value.isRunning) return
        _snapshot.update { it.copy(backend = backend) }
    }

    fun enqueue(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        _snapshot.update {
            it.copy(items = it.items + QueuedPromptItem(prompt = clean))
        }
    }

    fun enqueueAll(prompts: List<String>) {
        val cleanItems = prompts.map { it.trim() }.filter { it.isNotEmpty() }.map { QueuedPromptItem(prompt = it) }
        if (cleanItems.isEmpty()) return
        _snapshot.update { it.copy(items = it.items + cleanItems) }
    }

    fun removeItem(id: String) {
        if (_snapshot.value.isRunning) return
        _snapshot.update { snap ->
            snap.copy(items = snap.items.filterNot { it.id == id })
        }
    }

    fun clearCompletedOrAll(onlyCompleted: Boolean = false) {
        if (_snapshot.value.isRunning && !onlyCompleted) return
        _snapshot.update { snap ->
            snap.copy(
                items = if (onlyCompleted) {
                    snap.items.filterNot { it.status == QueuedPromptStatus.COMPLETED }
                } else {
                    emptyList()
                },
                currentIndex = -1,
                statusMessage = "Idle"
            )
        }
    }

    fun startQueue(backendOverride: ExecutionBackend? = null) {
        cancelAll()
        val activeBackend = backendOverride ?: _snapshot.value.backend
        val pendingItems = _snapshot.value.items
        if (pendingItems.isEmpty()) return

        _snapshot.update { it.copy(backend = activeBackend, isRunning = true, statusMessage = "Starting queue...") }

        queueJob = scope.launch {
            try {
                for (index in _snapshot.value.items.indices) {
                    val item = _snapshot.value.items.getOrNull(index) ?: break
                    if (item.status == QueuedPromptStatus.COMPLETED) continue

                    updateItem(index, QueuedPromptStatus.RUNNING, "Running prompt ${index + 1}/${_snapshot.value.items.size}")

                    val ok = when (activeBackend) {
                        ExecutionBackend.DIRECT_API -> runViaDirectApi(index, item.prompt)
                        ExecutionBackend.CHROME_UI_AGENT -> runViaChromeAgent(index, item.prompt)
                    }
                    if (!ok) {
                        _snapshot.update {
                            it.copy(
                                isRunning = false,
                                statusMessage = "Stopped at prompt ${index + 1} due to failure."
                            )
                        }
                        return@launch
                    }
                    delay(150L)
                }
                _snapshot.update {
                    it.copy(
                        isRunning = false,
                        currentIndex = -1,
                        statusMessage = "All queued prompts completed."
                    )
                }
                onTaskFinishedAnnouncement("All queued prompts are complete.")
            } catch (_: CancellationException) {
                _snapshot.update { snap ->
                    snap.copy(
                        isRunning = false,
                        items = snap.items.map { item ->
                            if (item.status == QueuedPromptStatus.RUNNING || item.status == QueuedPromptStatus.VERIFYING) {
                                item.copy(status = QueuedPromptStatus.CANCELLED, summary = "Cancelled")
                            } else item
                        },
                        statusMessage = "Queue cancelled."
                    )
                }
            }
        }
    }

    fun cancelAll() {
        queueJob?.cancel()
        queueJob = null
        scopedAgentExecutor?.stopImmediately()
        _snapshot.update { it.copy(isRunning = false) }
    }

    private suspend fun runViaDirectApi(index: Int, prompt: String): Boolean {
        val result = runCatching { directApiRunner(prompt) }
            .onFailure { if (it is CancellationException) throw it }
            .getOrElse { Result.failure(it) }
        return if (result.isSuccess) {
            val preview = result.getOrNull().orEmpty().trim().take(120)
            updateItem(index, QueuedPromptStatus.COMPLETED, preview.ifBlank { "Completed" })
            true
        } else {
            val err = result.exceptionOrNull()?.localizedMessage ?: "API error"
            updateItem(index, QueuedPromptStatus.FAILED, err)
            false
        }
    }

    private suspend fun runViaChromeAgent(index: Int, prompt: String): Boolean {
        val agent = scopedAgentExecutor ?: run {
            updateItem(index, QueuedPromptStatus.FAILED, "Scoped Agent not available.")
            return false
        }
        val plan = AgentTaskPlan(
            taskId = "queue_prompt_$index",
            label = "Chrome Prompt ${index + 1}",
            allowedPackages = CHROME_ALLOWLIST,
            steps = listOf(
                AgentTaskStep.InputText(targetHint = "ask", text = prompt, labelOverride = "Entering prompt ${index + 1}"),
                AgentTaskStep.ClickByText(matchText = "Send", labelOverride = "Submitting prompt ${index + 1}"),
                AgentTaskStep.WaitForStableText(stableDurationMs = 2_500L, maxWaitMs = 90_000L)
            )
        )
        agent.startPlan(plan)
        updateItem(index, QueuedPromptStatus.VERIFYING, "Waiting for Chrome output stability...")

        while (true) {
            val state = agent.status.value.state
            when (state) {
                AgentExecutionState.COMPLETED -> {
                    updateItem(index, QueuedPromptStatus.COMPLETED, "Verified in Chrome")
                    return true
                }
                AgentExecutionState.ABORTED, AgentExecutionState.ERROR -> {
                    updateItem(index, QueuedPromptStatus.FAILED, agent.status.value.stepMessage.ifBlank { state.name })
                    return false
                }
                else -> delay(350L)
            }
        }
    }

    private fun updateItem(index: Int, status: QueuedPromptStatus, summary: String?) {
        _snapshot.update { snap ->
            val updated = snap.items.mapIndexed { i, item ->
                if (i == index) item.copy(status = status, summary = summary) else item
            }
            snap.copy(
                items = updated,
                currentIndex = index,
                statusMessage = summary ?: status.name
            )
        }
    }

    companion object {
        val CHROME_ALLOWLIST: Set<String> = setOf("com.android.chrome")

        /**
         * Pure helper for testing DOM/accessibility text stability completion detection.
         */
        fun isTextStable(
            previous: String,
            current: String,
            unchangedElapsedMs: Long,
            requiredStableMs: Long = 2_500L
        ): Boolean = current.isNotBlank() && previous == current && unchangedElapsedMs >= requiredStableMs
    }
}
