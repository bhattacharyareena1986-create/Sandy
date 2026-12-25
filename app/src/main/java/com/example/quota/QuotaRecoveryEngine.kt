package com.example.quota

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.models.QuotaExhaustionType
import com.example.data.models.TaskState
import com.example.database.DeferredTaskDao
import com.example.database.DeferredTaskEntity
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.orchestration.ModelRegistry
import com.example.orchestration.QuotaManager
import com.example.providers.ProviderManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

data class QuotaCooldownInfo(
    val provider: HostingProvider,
    val exhaustionType: QuotaExhaustionType,
    val cooldownUntilEpochMs: Long,
    val nextRetryAtEpochMs: Long,
    val retryAttempt: Int,
    val isRecoverable: Boolean,
    val lastErrorMessage: String
)

/**
 * Classifies provider failures into exact quota vs non-recoverable auth/billing errors.
 */
object ProviderRateLimitMonitor {

    fun classifyFailure(
        httpStatus: Int?,
        isRateLimit: Boolean,
        errorMessage: String,
        headersSummary: String? = null
    ): QuotaExhaustionType {
        val lower = "${errorMessage} ${headersSummary.orEmpty()}".lowercase()
        return when {
            httpStatus == 401 || httpStatus == 403 || "api key" in lower || "unauthorized" in lower || "app check" in lower ->
                QuotaExhaustionType.AUTH_ERROR
            "billing" in lower || "payment" in lower || "credit" in lower || "spend cap" in lower || "insufficient_quota" in lower ->
                QuotaExhaustionType.BILLING_RESTRICTION
            "tokens per minute" in lower || "tpm" in lower ->
                QuotaExhaustionType.TPM_EXHAUSTED
            "requests per day" in lower || "rpd" in lower || "daily" in lower ->
                QuotaExhaustionType.RPD_EXHAUSTED
            "requests per minute" in lower || "rpm" in lower ->
                QuotaExhaustionType.RPM_EXHAUSTED
            "resource_exhausted" in lower || "quota" in lower || isRateLimit || httpStatus == 429 ->
                QuotaExhaustionType.MODEL_QUOTA_EXHAUSTED
            else -> QuotaExhaustionType.UNKNOWN_LIMIT
        }
    }
}

/**
 * Computes jittered exponential backoff delays or honors authoritative Retry-After headers.
 */
object RetryPolicyEngine {

    const val DEFAULT_MAX_RETRY_ATTEMPTS = 4

    fun computeRetryDelayMs(
        exhaustionType: QuotaExhaustionType,
        retryAfterSeconds: Long?,
        attemptIndex: Int,
        randomJitter: Boolean = true
    ): Long {
        if (!exhaustionType.isRecoverable) return -1L
        val baseSeconds = when {
            retryAfterSeconds != null && retryAfterSeconds > 0L -> retryAfterSeconds.coerceAtMost(3_600L)
            exhaustionType == QuotaExhaustionType.RPD_EXHAUSTED -> 300L * (1L shl min(attemptIndex, 2))
            exhaustionType == QuotaExhaustionType.TPM_EXHAUSTED -> 20L * (1L shl min(attemptIndex, 3))
            else -> 15L * (1L shl min(attemptIndex, 3))
        }
        val boundedMs = (baseSeconds * 1000L).coerceIn(5_000L, 3_600_000L)
        val jitterMs = if (randomJitter) Random.nextLong(500L, 2_500L) else 0L
        return boundedMs + jitterMs
    }

    fun shouldAutoRecover(exhaustionType: QuotaExhaustionType, attemptCount: Int): Boolean =
        exhaustionType.isRecoverable && attemptCount < DEFAULT_MAX_RETRY_ATTEMPTS
}

/**
 * Persists deferred tasks blocked by transient quota limits so no work is lost on app exit.
 */
class DeferredModelExecutionQueue(
    private val dao: DeferredTaskDao? = null
) {
    private val memoryStore = ConcurrentHashMap<String, DeferredTaskEntity>()
    private val _tasks = MutableStateFlow<List<DeferredTaskEntity>>(emptyList())
    val tasks: StateFlow<List<DeferredTaskEntity>> = _tasks.asStateFlow()

    suspend fun refreshFromStorage() {
        val list = dao?.getPendingTasks() ?: memoryStore.values.filter {
            it.status == TaskState.QUEUED.name || it.status == TaskState.WAITING_FOR_QUOTA_RESET.name
        }.sortedBy { it.nextRetryAtEpochMs }
        _tasks.value = list
    }

    suspend fun enqueue(
        conversationId: String,
        prompt: String,
        selectedEngineId: String,
        thinkingMode: String,
        blockedProvider: HostingProvider,
        exhaustionType: QuotaExhaustionType,
        nextRetryAtEpochMs: Long,
        lastError: String?,
        nowEpochMs: Long = System.currentTimeMillis()
    ): DeferredTaskEntity {
        val entity = DeferredTaskEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            prompt = prompt,
            selectedEngineId = selectedEngineId,
            thinkingMode = thinkingMode,
            blockedProviderId = blockedProvider.id,
            exhaustionType = exhaustionType.name,
            nextRetryAtEpochMs = nextRetryAtEpochMs,
            attemptCount = 0,
            maxAttempts = RetryPolicyEngine.DEFAULT_MAX_RETRY_ATTEMPTS,
            status = TaskState.WAITING_FOR_QUOTA_RESET.name,
            lastError = lastError,
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs
        )
        dao?.upsertTask(entity)
        memoryStore[entity.id] = entity
        refreshFromStorage()
        return entity
    }

    suspend fun markProviderTasksReadyOrCompleted(providerId: String, recovered: Boolean, errorMsg: String? = null) {
        val now = System.currentTimeMillis()
        val pending = dao?.getPendingTasksForProvider(providerId)
            ?: memoryStore.values.filter {
                it.blockedProviderId == providerId &&
                    (it.status == TaskState.QUEUED.name || it.status == TaskState.WAITING_FOR_QUOTA_RESET.name)
            }
        pending.forEach { task ->
            val newStatus = if (recovered) TaskState.COMPLETED.name else TaskState.FAILED.name
            dao?.updateTaskState(
                id = task.id,
                status = newStatus,
                attemptCount = task.attemptCount + 1,
                nextRetryAtEpochMs = task.nextRetryAtEpochMs,
                lastError = errorMsg,
                updatedAtEpochMs = now
            )
            memoryStore[task.id] = task.copy(
                status = newStatus,
                attemptCount = task.attemptCount + 1,
                lastError = errorMsg,
                updatedAtEpochMs = now
            )
        }
        refreshFromStorage()
    }

    suspend fun clearFinished() {
        dao?.clearFinishedTasks()
        memoryStore.entries.removeIf {
            it.value.status != TaskState.QUEUED.name && it.value.status != TaskState.WAITING_FOR_QUOTA_RESET.name
        }
        refreshFromStorage()
    }
}

/**
 * Schedules unique WorkManager quota recovery probes keyed per hosting provider.
 */
interface QuotaResetScheduler {
    fun scheduleRecoveryCheck(provider: HostingProvider, delayMs: Long)
    fun cancelRecoveryCheck(provider: HostingProvider)
}

class WorkManagerQuotaResetScheduler(
    private val context: Context
) : QuotaResetScheduler {

    override fun scheduleRecoveryCheck(provider: HostingProvider, delayMs: Long) {
        val workName = "quota_recovery_${provider.id}"
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val input = Data.Builder()
            .putString(QuotaRecoveryWorker.KEY_PROVIDER_ID, provider.id)
            .build()
        val request = OneTimeWorkRequestBuilder<QuotaRecoveryWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(1_000L), TimeUnit.MILLISECONDS)
            .setConstraints(constraints)
            .setInputData(input)
            .build()

        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, request)
        }
    }

    override fun cancelRecoveryCheck(provider: HostingProvider) {
        runCatching {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork("quota_recovery_${provider.id}")
        }
    }
}

/**
 * Process-scoped binding allowing QuotaRecoveryWorker to invoke the live AppContainer managers
 * without duplicating credentials or mocking providers.
 */
object QuotaRecoveryRuntimeBridge {
    @Volatile
    var providerManager: ProviderManager? = null

    @Volatile
    var quotaRecoveryManager: QuotaRecoveryManager? = null
}

class QuotaRecoveryWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val providerId = inputData.getString(KEY_PROVIDER_ID) ?: return Result.failure()
        val provider = HostingProvider.entries.find { it.id == providerId } ?: return Result.failure()

        val pManager = QuotaRecoveryRuntimeBridge.providerManager ?: return Result.success()
        val recoveryMgr = QuotaRecoveryRuntimeBridge.quotaRecoveryManager ?: return Result.success()

        val testResult = pManager.testProviderConnection(provider)
        return if (testResult.success) {
            recoveryMgr.markProviderRecovered(provider)
            Result.success()
        } else {
            val lower = testResult.message.lowercase()
            if ("401" in lower || "403" in lower || "auth" in lower) {
                recoveryMgr.markProviderNonRecoverableFailure(provider, testResult.message)
                Result.failure()
            } else if (runAttemptCount < RetryPolicyEngine.DEFAULT_MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_PROVIDER_ID = "provider_id"
    }
}

/**
 * Coordinates automatic rate-limit cooldowns, WorkManager recovery scheduling,
 * and automatic restoration of SUPER MIXED MULTI MODEL availability.
 */
class QuotaRecoveryManager(
    private val modelRegistry: ModelRegistry,
    private val quotaManager: QuotaManager,
    private val deferredQueue: DeferredModelExecutionQueue,
    private val scheduler: QuotaResetScheduler? = null
) {
    private val cooldownMap = ConcurrentHashMap<HostingProvider, QuotaCooldownInfo>()

    private val _cooldowns = MutableStateFlow<Map<HostingProvider, QuotaCooldownInfo>>(emptyMap())
    val cooldowns: StateFlow<Map<HostingProvider, QuotaCooldownInfo>> = _cooldowns.asStateFlow()

    private val _isUnifiedEngineAvailable = MutableStateFlow(true)
    val isUnifiedEngineAvailable: StateFlow<Boolean> = _isUnifiedEngineAvailable.asStateFlow()

    val deferredTasks: StateFlow<List<DeferredTaskEntity>> = deferredQueue.tasks

    fun recomputeUnifiedAvailability(configuredProviders: Set<HostingProvider>) {
        val eligibleCount = modelRegistry.getAllModels().count { model ->
            model.isStrictlyZeroCost &&
                model.isPromotedStable &&
                model.hostingProvider in configuredProviders &&
                model.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE
        }
        _isUnifiedEngineAvailable.value = eligibleCount > 0
    }

    suspend fun handleRateLimitOrFailure(
        provider: HostingProvider,
        httpStatus: Int?,
        isRateLimit: Boolean,
        retryAfterSeconds: Long?,
        errorMessage: String,
        headersSummary: String?,
        configuredProviders: Set<HostingProvider>,
        nowEpochMs: Long = System.currentTimeMillis()
    ): QuotaCooldownInfo {
        val exhaustionType = ProviderRateLimitMonitor.classifyFailure(
            httpStatus = httpStatus,
            isRateLimit = isRateLimit,
            errorMessage = errorMessage,
            headersSummary = headersSummary
        )
        val existingAttempt = cooldownMap[provider]?.retryAttempt ?: 0
        val delayMs = RetryPolicyEngine.computeRetryDelayMs(
            exhaustionType = exhaustionType,
            retryAfterSeconds = retryAfterSeconds,
            attemptIndex = existingAttempt
        )
        val nextRetryAt = if (delayMs > 0L) nowEpochMs + delayMs else 0L

        val info = QuotaCooldownInfo(
            provider = provider,
            exhaustionType = exhaustionType,
            cooldownUntilEpochMs = nextRetryAt,
            nextRetryAtEpochMs = nextRetryAt,
            retryAttempt = existingAttempt + 1,
            isRecoverable = RetryPolicyEngine.shouldAutoRecover(exhaustionType, existingAttempt),
            lastErrorMessage = errorMessage
        )
        cooldownMap[provider] = info
        _cooldowns.value = cooldownMap.toMap()

        val status = when {
            exhaustionType == QuotaExhaustionType.AUTH_ERROR -> ModelAvailabilityStatus.FREE_API_UNAVAILABLE
            exhaustionType == QuotaExhaustionType.BILLING_RESTRICTION -> ModelAvailabilityStatus.PAID_API_ONLY
            isRateLimit || httpStatus == 429 -> ModelAvailabilityStatus.RATE_LIMIT_REACHED
            else -> ModelAvailabilityStatus.TEMPORARILY_UNAVAILABLE
        }
        modelRegistry.updateProviderAvailability(provider, status)

        if (info.isRecoverable && delayMs > 0L) {
            scheduler?.scheduleRecoveryCheck(provider, delayMs)
        }
        recomputeUnifiedAvailability(configuredProviders)
        return info
    }

    suspend fun deferPromptIfBlocked(
        conversationId: String,
        prompt: String,
        selectedEngineId: String,
        thinkingMode: String,
        blockedProvider: HostingProvider,
        cooldown: QuotaCooldownInfo
    ): DeferredTaskEntity {
        return deferredQueue.enqueue(
            conversationId = conversationId,
            prompt = prompt,
            selectedEngineId = selectedEngineId,
            thinkingMode = thinkingMode,
            blockedProvider = blockedProvider,
            exhaustionType = cooldown.exhaustionType,
            nextRetryAtEpochMs = cooldown.nextRetryAtEpochMs,
            lastError = cooldown.lastErrorMessage
        )
    }

    suspend fun markProviderRecovered(
        provider: HostingProvider,
        configuredProviders: Set<HostingProvider>? = null
    ) {
        cooldownMap.remove(provider)
        _cooldowns.value = cooldownMap.toMap()
        modelRegistry.updateProviderAvailability(provider, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        quotaManager.setProviderConfigured(provider, true)
        deferredQueue.markProviderTasksReadyOrCompleted(provider.id, recovered = true)
        scheduler?.cancelRecoveryCheck(provider)
        if (configuredProviders != null) {
            recomputeUnifiedAvailability(configuredProviders)
        } else {
            val activeCount = modelRegistry.getAllModels().count {
                it.isStrictlyZeroCost && it.isPromotedStable && it.availabilityStatus == ModelAvailabilityStatus.FREE_API_AVAILABLE
            }
            _isUnifiedEngineAvailable.value = activeCount > 0
        }
    }

    suspend fun markProviderNonRecoverableFailure(
        provider: HostingProvider,
        reason: String
    ) {
        cooldownMap[provider] = QuotaCooldownInfo(
            provider = provider,
            exhaustionType = QuotaExhaustionType.AUTH_ERROR,
            cooldownUntilEpochMs = 0L,
            nextRetryAtEpochMs = 0L,
            retryAttempt = RetryPolicyEngine.DEFAULT_MAX_RETRY_ATTEMPTS,
            isRecoverable = false,
            lastErrorMessage = reason
        )
        _cooldowns.value = cooldownMap.toMap()
        modelRegistry.updateProviderAvailability(provider, ModelAvailabilityStatus.FREE_API_UNAVAILABLE)
        deferredQueue.markProviderTasksReadyOrCompleted(provider.id, recovered = false, errorMsg = reason)
        recomputeUnifiedAvailability(emptySet())
    }

    fun getDueRecoveryProviders(nowEpochMs: Long = System.currentTimeMillis()): List<HostingProvider> =
        cooldownMap.values
            .filter { it.isRecoverable && it.nextRetryAtEpochMs > 0L && it.nextRetryAtEpochMs <= nowEpochMs }
            .map { it.provider }

    suspend fun clearFinishedDeferredTasks() {
        deferredQueue.clearFinished()
    }
}

data class ModelCooldownEntry(
    val internalModelId: String,
    val cooldownUntilEpochMs: Long,
    val retryAttempt: Int,
    val lastError: String? = null
)

/**
 * Thread-safe per-model health/cooldown registry allowing individual 429'd models
 * to cool down silently while sibling healthy models on the same or other providers
 * continue operating uninterrupted.
 */
class ModelCooldownRegistry {
    private val entries = ConcurrentHashMap<String, ModelCooldownEntry>()

    fun recordModelCooldown(
        internalModelId: String,
        retryAfterSeconds: Long?,
        errorMessage: String? = null,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Long {
        val prevAttempt = entries[internalModelId]?.retryAttempt ?: 0
        val delayMs = RetryPolicyEngine.computeRetryDelayMs(
            exhaustionType = QuotaExhaustionType.MODEL_QUOTA_EXHAUSTED,
            retryAfterSeconds = retryAfterSeconds,
            attemptIndex = prevAttempt,
            randomJitter = false
        ).coerceAtLeast(5_000L)
        val until = nowEpochMs + delayMs
        entries[internalModelId] = ModelCooldownEntry(
            internalModelId = internalModelId,
            cooldownUntilEpochMs = until,
            retryAttempt = prevAttempt + 1,
            lastError = errorMessage
        )
        return delayMs
    }

    fun isCoolingDown(internalModelId: String, nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        val entry = entries[internalModelId] ?: return false
        if (entry.cooldownUntilEpochMs <= nowEpochMs) {
            entries.remove(internalModelId, entry)
            return false
        }
        return true
    }

    fun remainingCooldownMs(internalModelId: String, nowEpochMs: Long = System.currentTimeMillis()): Long {
        val entry = entries[internalModelId] ?: return 0L
        val rem = entry.cooldownUntilEpochMs - nowEpochMs
        if (rem <= 0L) {
            entries.remove(internalModelId, entry)
            return 0L
        }
        return rem
    }

    fun earliestRecoveryDelayMs(candidateIds: Collection<String>, nowEpochMs: Long = System.currentTimeMillis()): Long {
        if (candidateIds.isEmpty()) return 0L
        val remaining = candidateIds.mapNotNull { id ->
            val rem = remainingCooldownMs(id, nowEpochMs)
            if (rem > 0L) rem else null
        }
        return remaining.minOrNull() ?: 0L
    }

    fun clearModel(internalModelId: String) {
        entries.remove(internalModelId)
    }

    fun clearModels(internalModelIds: Collection<String>) {
        internalModelIds.forEach { entries.remove(it) }
    }

    fun clearAll() {
        entries.clear()
    }
}

