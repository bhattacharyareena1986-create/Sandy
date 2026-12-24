package com.example.media

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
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
import com.example.multimodal.image.LuminaApexXEngine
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
        runCatching { setForeground(createForegroundInfo(jobId, "Lumina Deep Thinking...", initialProgress)) }
        dao.updateProgress(jobId, "DEEP_THINKING", "Lumina Deep Thinking...", initialProgress)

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
        val result = engine.generate(
            rawPrompt = job.prompt,
            aspectRatioLabel = job.aspectRatio,
            styleHint = job.stylePreset.takeIf { it.isNotBlank() },
            referenceImagePath = job.referenceImagePath,
            thinkingLevel = thinkingLevel,
            onStage = { pct, label, brief ->
                val stageStatus = if (pct < 24) "DEEP_THINKING" else "GENERATING_FRAMES"
                val encodedMessage = if (!brief.isNullOrBlank()) "$label||$brief" else label
                runCatching {
                    dao.updateProgress(jobId, stageStatus, encodedMessage, pct)
                    setForeground(createForegroundInfo(jobId, label, pct))
                }
            }
        )

        return if (result.isSuccess) {
            val out = result.getOrThrow()
            dao.markCompleted(
                id = jobId,
                outputPath = out.file.absolutePath,
                thumbnailPath = out.file.absolutePath,
                modelUsed = out.provenanceChip,
                message = out.blueprint.thinkingSummary
            )
            Result.success(Data.Builder().putString(KEY_JOB_ID, jobId).build())
        } else {
            val err = result.exceptionOrNull()?.localizedMessage ?: "LUMINA APEX-X generation failed."
            dao.markFailed(jobId, "Failed", err)
            Result.failure(Data.Builder().putString(KEY_ERROR, err).build())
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
        const val KEY_ERROR = "error"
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
            thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR
        ): UUID {
            val req = OneTimeWorkRequestBuilder<ImageGenerationWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_JOB_ID, jobId)
                        .putString(KEY_THINKING_LEVEL, thinkingLevel.storageKey)
                        .build()
                )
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
