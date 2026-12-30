package com.example.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.R
import com.example.di.AppContainer
import com.example.diagnostics.ForensicErrorStore
import com.example.multimodal.image.LuminaApexXEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.UUID

typealias LuminaImageWorker = ImageGenerationWorker

class ImageGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val container = AppContainer.getInstance(applicationContext)
        val dao = container.database.mediaJobDao()
        val job = dao.getJobById(jobId) ?: return Result.failure()
        if (job.status == "COMPLETED") return Result.success()

        ensureChannel(applicationContext)
        val initialProgress = maxOf(job.progressPercent, 8)
        safeSetForeground(createForegroundInfo(jobId, "Lumina Deep Thinking...", initialProgress))
        dao.updateProgress(jobId, "DEEP_THINKING", "Lumina Deep Thinking...", initialProgress)

        return try {
            val initialGatewayUrl = runCatching {
                val prefs = container.preferencesRepository.preferencesFlow.first()
                com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(prefs)
            }.getOrDefault("")
            val engine = LuminaApexXEngine(
                context = applicationContext,
                credentialStore = container.credentialStore,
                gatewayBaseUrlProvider = { initialGatewayUrl },
                authCredentialProvider = { forceRefresh ->
                    container.smartGatewayAdapter.resolveCredential(forceRefresh)
                }
            )

            val thinkingLevel = com.example.data.models.ThinkingLevelOption.fromStorageKey(
                inputData.getString(KEY_THINKING_LEVEL)
            )
            val tierTag = (inputData.getString(KEY_CARBON_THINKING_TIER)
                ?.let { com.example.fusion.CarbonThinkingTier.fromWire(it) }
                ?: com.example.fusion.CarbonThinkingTier.resolveAutoTier(
                    prompt = job.prompt,
                    hasReferences = !job.referenceImagePath.isNullOrBlank(),
                    exactText = inputData.getString(KEY_EXACT_TEXT)
                )).code
            val selectedModelId = inputData.getString(KEY_SELECTED_MODEL)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: com.example.multimodal.image.ImageProviderRouter.LUMINA_MODEL_AUTO
            val resolutionTier = inputData.getString(KEY_RESOLUTION_TIER)?.takeIf { it.isNotBlank() } ?: "1K"
            val outputFormat = inputData.getString(KEY_OUTPUT_FORMAT)?.takeIf { it.isNotBlank() } ?: "png"
            val transparentBg = inputData.getBoolean(KEY_TRANSPARENT_BG, false)
            val exactText = inputData.getString(KEY_EXACT_TEXT)?.takeIf { it.isNotBlank() }
            val enableCompare2 = inputData.getBoolean(KEY_COMPARE_2_ENGINES, false)
            val studioPolishOverride: Boolean? = when (inputData.getString(KEY_STUDIO_POLISH_OVERRIDE)) {
                "on" -> true
                "off" -> false
                else -> null
            }
            val result = engine.generate(
                rawPrompt = job.prompt,
                aspectRatioLabel = job.aspectRatio,
                styleHint = job.stylePreset.takeIf { it.isNotBlank() },
                referenceImagePath = job.referenceImagePath,
                thinkingLevel = thinkingLevel,
                selectedModelId = selectedModelId,
                resolutionTier = resolutionTier,
                outputFormat = outputFormat,
                transparentBg = transparentBg,
                exactText = exactText,
                autoAdaptiveThinking = true,
                enableMultiEngineCompare = enableCompare2,
                studioPolishEnabled = studioPolishOverride,
                onStage = { pct, label, brief ->
                    val stageStatus = if (pct < 24) "DEEP_THINKING" else "GENERATING_FRAMES"
                    val taggedLabel = "[$tierTag] $label"
                    val encodedMessage = if (!brief.isNullOrBlank()) "$taggedLabel||$brief" else taggedLabel
                    try {
                        dao.updateProgress(jobId, stageStatus, encodedMessage, pct)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Log.w(TAG, "Failed updating image progress for $jobId: ${t.javaClass.simpleName}")
                    }
                    safeSetForeground(createForegroundInfo(jobId, taggedLabel, pct))
                }
            )

            if (result.isSuccess) {
                val out = result.getOrThrow()
                if (LuminaApexXEngine.isByteIdenticalEnhance(job.referenceImagePath, out.file)) {
                    runCatching { out.file.delete() }
                    val dupMsg = "Enhanced output matched the source image identically (SHA-256 duplicate). Skipped saving to history — please try again with a more specific enhancement prompt."
                    dao.markFailed(jobId, "No Change", dupMsg)
                    return Result.failure(Data.Builder().putString(KEY_ERROR, dupMsg).build())
                }
                if (out.parallelCandidates.isNotEmpty()) {
                    com.example.multimodal.image.LuminaCandidateStore.save(
                        context = applicationContext,
                        jobId = jobId,
                        summary = out.fusedSummary,
                        candidates = out.parallelCandidates
                    )
                }
                val fusedBadgeSuffix = if (out.parallelCandidates.size > 1) {
                    " • ${out.parallelCandidates.size} fused"
                } else {
                    ""
                }
                val completionSummary = buildString {
                    if (!out.quotaFallbackNotice.isNullOrBlank()) {
                        append(out.quotaFallbackNotice).append(" • ")
                    }
                    append(out.blueprint.thinkingSummary)
                }
                dao.markCompleted(
                    id = jobId,
                    outputPath = out.file.absolutePath,
                    thumbnailPath = out.file.absolutePath,
                    modelUsed = "${out.provenanceChip}$fusedBadgeSuffix",
                    message = completionSummary
                )
                Result.success(Data.Builder().putString(KEY_JOB_ID, jobId).build())
            } else {
                val ex = result.exceptionOrNull()
                val err = ex?.localizedMessage ?: "LUMINA APEX-X generation failed."
                ForensicErrorStore.record(
                    screenTag = "ImageStudio",
                    module = "ImageGenerationWorker",
                    summary = "$err (aspect=${job.aspectRatio}, model=$selectedModelId)",
                    throwable = ex,
                    providerOrModel = LuminaApexXEngine.DISPLAY_NAME
                )
                dao.markFailed(jobId, "Failed", err)
                Result.failure(Data.Builder().putString(KEY_ERROR, err).build())
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val err = t.localizedMessage ?: "Unexpected image worker failure (${t.javaClass.simpleName})."
            ForensicErrorStore.record(
                screenTag = "ImageStudio",
                module = "ImageGenerationWorker:Uncaught",
                summary = err,
                throwable = t,
                providerOrModel = LuminaApexXEngine.DISPLAY_NAME
            )
            dao.markFailed(jobId, "Failed", err)
            Result.failure(Data.Builder().putString(KEY_ERROR, err).build())
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val jobId = inputData.getString(KEY_JOB_ID) ?: "active"
        ensureChannel(applicationContext)
        return createForegroundInfo(jobId, "Lumina Deep Thinking...", 0)
    }

    internal suspend fun safeSetForeground(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Unable to promote ImageGenerationWorker to foreground (${e.javaClass.simpleName}).")
        } catch (e: SecurityException) {
            Log.w(TAG, "Foreground notification permission denied (${e.javaClass.simpleName}).")
        }
    }

    private fun createForegroundInfo(jobId: String, statusText: String, progress: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(LuminaApexXEngine.DISPLAY_NAME)
            .setContentText("$statusText ($progress%)")
            .setProgress(100, progress, false)
            .setOngoing(true)
            .build()
        val notifId = (jobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(1001)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    companion object {
        const val KEY_JOB_ID = "job_id"
        const val KEY_THINKING_LEVEL = "thinking_level"
        const val KEY_CARBON_THINKING_TIER = "carbon_thinking_tier"
        const val KEY_SELECTED_MODEL = "selected_model"
        const val KEY_RESOLUTION_TIER = "resolution_tier"
        const val KEY_OUTPUT_FORMAT = "output_format"
        const val KEY_TRANSPARENT_BG = "transparent_bg"
        const val KEY_EXACT_TEXT = "exact_text"
        const val KEY_COMPARE_2_ENGINES = "compare_2_engines"
        const val KEY_STUDIO_POLISH_OVERRIDE = "studio_polish_override"
        const val KEY_ERROR = "error"
        private const val TAG = "ImageGenWorker"
        private const val CHANNEL_ID = "super_mixed_media_jobs"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CHANNEL_ID, "AI Media Generation", NotificationManager.IMPORTANCE_LOW)
                    )
                }
            }
        }

        fun enqueue(
            context: Context,
            jobId: String,
            thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
            selectedModelId: String = com.example.multimodal.image.ImageProviderRouter.LUMINA_MODEL_AUTO,
            carbonThinkingTier: com.example.fusion.CarbonThinkingTier? = null,
            resolutionTier: String = "1K",
            outputFormat: String = "png",
            transparentBg: Boolean = false,
            exactText: String? = null,
            enableCompareTwoEngines: Boolean = false,
            studioPolishEnabled: Boolean? = null
        ): UUID {
            val resolvedTier = carbonThinkingTier ?: com.example.fusion.CarbonThinkingTier.fromThinkingLevelOption(thinkingLevel)
            val polishWire = when (studioPolishEnabled) {
                true -> "on"
                false -> "off"
                null -> "auto"
            }
            val dataBuilder = Data.Builder()
                .putString(KEY_JOB_ID, jobId)
                .putString(KEY_THINKING_LEVEL, thinkingLevel.storageKey)
                .putString(KEY_CARBON_THINKING_TIER, resolvedTier.wireId)
                .putString(KEY_SELECTED_MODEL, selectedModelId)
                .putString(KEY_RESOLUTION_TIER, resolutionTier)
                .putString(KEY_OUTPUT_FORMAT, outputFormat)
                .putBoolean(KEY_TRANSPARENT_BG, transparentBg)
                .putBoolean(KEY_COMPARE_2_ENGINES, enableCompareTwoEngines)
                .putString(KEY_STUDIO_POLISH_OVERRIDE, polishWire)
            if (!exactText.isNullOrBlank()) {
                dataBuilder.putString(KEY_EXACT_TEXT, exactText.trim())
            }
            val req = OneTimeWorkRequestBuilder<ImageGenerationWorker>()
                .setInputData(dataBuilder.build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "image_job_$jobId",
                ExistingWorkPolicy.KEEP,
                req
            )
            return req.id
        }
    }
}
