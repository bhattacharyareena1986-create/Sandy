package com.example.media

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
import com.example.multimodal.video.ChronosApexVEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import java.util.UUID

typealias ChronosVideoWorker = VideoGenerationWorker

class VideoGenerationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val container = AppContainer.getInstance(applicationContext)
        val dao = container.database.mediaJobDao()
        val job = dao.getJobById(jobId) ?: return Result.failure()
        if (job.status == "COMPLETED") return Result.success()
        if (container.carbonVideoJobStore.isCancelled(jobId)) {
            dao.markFailed(jobId, "Cancelled by user", "Cancelled by user.")
            return Result.success()
        }

        ImageGenerationWorker.ensureChannel(applicationContext)
        var highestProgress = maxOf(job.progressPercent, 4)
        safeSetForeground(createForegroundInfo(jobId, "Chronos Deep Thinking...", highestProgress))

        val initialGatewayUrl = runCatching {
            val prefs = container.preferencesRepository.preferencesFlow.first()
            com.example.repositories.AppPreferences.effectiveGatewayBaseUrl(prefs)
        }.getOrDefault("")
        val engine = ChronosApexVEngine(
            context = applicationContext,
            credentialStore = container.credentialStore,
            gatewayBaseUrlProvider = { initialGatewayUrl },
            authCredentialProvider = { forceRefresh ->
                container.smartGatewayAdapter.resolveCredential(forceRefresh)
            }
        )

        val updateStage: suspend (String, Int, String) -> Unit = { status, progress, msg ->
            val nextPct = maxOf(highestProgress, progress.coerceIn(0, 100))
            highestProgress = nextPct
            dao.updateProgress(jobId, status, msg, nextPct)
            safeSetForeground(createForegroundInfo(jobId, msg, nextPct))
        }

        return try {
            val thinkingLevel = com.example.data.models.ThinkingLevelOption.fromStorageKey(
                inputData.getString(KEY_THINKING_LEVEL)
            )
            val tierCode = (inputData.getString(KEY_CARBON_THINKING_TIER)
                ?.let { com.example.fusion.CarbonThinkingTier.fromWire(it) }
                ?: com.example.fusion.CarbonThinkingTier.resolveAutoTier(
                    prompt = job.prompt,
                    hasReferences = !job.referenceImagePath.isNullOrBlank(),
                    durationSec = job.durationSeconds,
                    isVideo = true
                )).code
            val resolvedGenre = com.example.multimodal.video.ChronosGenre.entries
                .firstOrNull { it.name.equals(job.stylePreset, ignoreCase = true) || it.displayLabel.equals(job.stylePreset, ignoreCase = true) }
                ?: com.example.multimodal.video.ChronosGenre.AUTO
            val voiceoverMuted = inputData.getBoolean(KEY_VOICEOVER_MUTED, false)
            val preferFreeCinema = inputData.getBoolean(KEY_PREFER_FREE_CINEMA, false)
            val outcome = engine.generate(
                rawPrompt = job.prompt,
                aspectRatio = job.aspectRatio,
                durationSeconds = job.durationSeconds.coerceIn(5, 600),
                referenceImagePath = job.referenceImagePath,
                thinkingLevel = thinkingLevel,
                genre = resolvedGenre,
                voiceoverMuted = voiceoverMuted,
                autoAdaptiveThinking = true,
                jobId = jobId,
                preferFreeCinemaEngine = preferFreeCinema,
                onStage = { status, progress, msg -> updateStage(status, progress, "[$tierCode] $msg") }
            )

            if (outcome.isSuccess) {
                val out = outcome.getOrThrow()
                if (container.carbonVideoJobStore.isCancelled(jobId) || isStopped) {
                    runCatching { out.file.delete() }
                    container.carbonVideoJobStore.markCancelled(jobId)
                    dao.markFailed(jobId, "Cancelled by user", "Cancelled by user.")
                    return Result.success()
                }
                val integrity = com.example.multimodal.video.StoryboardMp4Renderer.validateMp4Integrity(out.file)
                if (!integrity.isValid) {
                    runCatching { out.file.delete() }
                    val err = integrity.reason ?: "Rendered MP4 failed integrity validation."
                    com.example.diagnostics.ForensicErrorStore.record(
                        screenTag = "VideoStudio",
                        module = "VideoGenerationWorker:Integrity",
                        summary = "$err (durationTarget=${job.durationSeconds}s, aspect=${job.aspectRatio})",
                        providerOrModel = out.provenanceChip
                    )
                    dao.markFailed(jobId, "Failed", err)
                    postDoneNotification(jobId, "Video Failed", err.take(120))
                    return Result.failure(Data.Builder().putString(KEY_ERROR, err).build())
                }
                val resolvedActualMs = if (integrity.durationMs > 0L) {
                    integrity.durationMs
                } else {
                    job.durationSeconds.coerceIn(5, 600) * 1_000L
                }
                val durationSuffix = " (${(resolvedActualMs / 1_000L).coerceAtLeast(1)}s)"
                runCatching {
                    container.database.videoHistoryDao().upsert(
                        com.example.database.VideoHistoryEntity(
                            id = jobId,
                            title = out.plan.title,
                            prompt = job.prompt,
                            genre = resolvedGenre.displayLabel,
                            aspectRatio = job.aspectRatio,
                            targetDurationMs = job.durationSeconds.coerceIn(5, 600) * 1_000L,
                            actualDurationMs = resolvedActualMs,
                            filePath = out.file.absolutePath,
                            modelBadge = out.provenanceChip,
                            chaptersCount = com.example.multimodal.video.ChronosSuperMixedFusionDirector
                                .buildChapters(
                                    com.example.multimodal.video.ChronosSuperMixedFusionDirector
                                        .computeExactSceneDurationsMs(job.durationSeconds.coerceIn(5, 600) * 1_000L)
                                ).size
                        )
                    )
                }
                val singleFrameNote = if (out.usedSingleKeyframeFallback) " • $SINGLE_KEYFRAME_BANNER_MARKER" else ""
                val resolvedModelUsed = if (out.provenanceChip.contains("Chronos Cinema", ignoreCase = true) ||
                    out.usedSilentFallbackToStoryboard
                ) {
                    "${out.provenanceChip} • STORYBOARD & DIRECTOR PLAN (FREE MODE)"
                } else {
                    out.provenanceChip
                }
                container.carbonVideoJobStore.findByAnyId(jobId)?.let { carbonJob ->
                    container.carbonVideoJobStore.upsert(
                        carbonJob.copy(
                            status = com.example.multimodal.video.CarbonJobStatus.COMPLETED,
                            localFilePath = out.file.absolutePath,
                            updatedAt = java.text.SimpleDateFormat(
                                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                                java.util.Locale.US
                            ).apply {
                                timeZone = java.util.TimeZone.getTimeZone("UTC")
                            }.format(java.util.Date())
                        )
                    )
                }
                dao.markCompleted(
                    id = jobId,
                    outputPath = out.file.absolutePath,
                    thumbnailPath = null,
                    modelUsed = resolvedModelUsed,
                    message = "${out.plan.title}$durationSuffix$singleFrameNote"
                )
                postDoneNotification(jobId, "Video Ready", "${out.plan.title}$durationSuffix — tap to watch.")
                Result.success(Data.Builder().putString(KEY_JOB_ID, jobId).build())
            } else {
                val ex = outcome.exceptionOrNull()
                if (ex is CancellationException || container.carbonVideoJobStore.isCancelled(jobId) || isStopped) {
                    container.carbonVideoJobStore.markCancelled(jobId)
                    dao.markFailed(jobId, "Cancelled by user", "Cancelled by user.")
                    return Result.success()
                }
                val err = ex?.localizedMessage ?: "CHRONOS APEX-V generation failed."
                com.example.diagnostics.ForensicErrorStore.record(
                    screenTag = "VideoStudio",
                    module = "VideoGenerationWorker",
                    summary = "$err (durationTarget=${job.durationSeconds}s, aspect=${job.aspectRatio})",
                    throwable = ex,
                    providerOrModel = ChronosApexVEngine.DISPLAY_NAME
                )
                container.carbonVideoJobStore.findByAnyId(jobId)?.let { carbonJob ->
                    container.carbonVideoJobStore.upsert(
                        carbonJob.copy(
                            status = com.example.multimodal.video.CarbonJobStatus.FAILED,
                            errorMessage = err
                        )
                    )
                }
                dao.markFailed(jobId, "Failed", err)
                postDoneNotification(jobId, "Video Failed", err.take(120))
                Result.failure(Data.Builder().putString(KEY_ERROR, err).build())
            }
        } catch (ce: CancellationException) {
            container.carbonVideoJobStore.markCancelled(jobId)
            dao.markFailed(jobId, "Cancelled by user", "Cancelled by user.")
            throw ce
        } catch (t: Throwable) {
            val err = t.localizedMessage ?: "Unexpected video worker failure (${t.javaClass.simpleName})."
            com.example.diagnostics.ForensicErrorStore.record(
                screenTag = "VideoStudio",
                module = "VideoGenerationWorker:Uncaught",
                summary = err,
                throwable = t,
                providerOrModel = ChronosApexVEngine.DISPLAY_NAME
            )
            container.carbonVideoJobStore.findByAnyId(jobId)?.let { carbonJob ->
                container.carbonVideoJobStore.upsert(
                    carbonJob.copy(
                        status = com.example.multimodal.video.CarbonJobStatus.FAILED,
                        errorMessage = err
                    )
                )
            }
            dao.markFailed(jobId, "Failed", err)
            postDoneNotification(jobId, "Video Failed", err.take(120))
            Result.failure(Data.Builder().putString(KEY_ERROR, err).build())
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val jobId = inputData.getString(KEY_JOB_ID) ?: "active"
        ImageGenerationWorker.ensureChannel(applicationContext)
        return createForegroundInfo(jobId, "Chronos Deep Thinking...", 0)
    }

    internal suspend fun safeSetForeground(info: ForegroundInfo) {
        try {
            setForeground(info)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Unable to promote VideoGenerationWorker to foreground (${e.javaClass.simpleName}).")
        } catch (e: SecurityException) {
            Log.w(TAG, "Foreground notification permission denied (${e.javaClass.simpleName}).")
        }
    }

    private fun createForegroundInfo(jobId: String, statusText: String, progress: Int): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(ChronosApexVEngine.DISPLAY_NAME)
            .setContentText("$statusText ($progress%)")
            .setProgress(100, progress, false)
            .setOngoing(true)
            .build()
        val notifId = (jobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(2001)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> ForegroundInfo(notifId, notification)
        }
    }

    private fun postDoneNotification(jobId: String, title: String, text: String) {
        runCatching {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val n = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build()
            nm.notify((jobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(3001), n)
        }
    }

    companion object {
        const val ENGINE_CHRONOS_APEX_V = ChronosApexVEngine.ENGINE_ID
        const val ENGINE_STORYBOARD_FREE = "STORYBOARD_FREE"
        const val ENGINE_NEURAL_BYOK = "NEURAL_BYOK_VIDEO"
        const val KEY_JOB_ID = "job_id"
        const val KEY_THINKING_LEVEL = "thinking_level"
        const val KEY_CARBON_THINKING_TIER = "carbon_thinking_tier"
        const val KEY_VOICEOVER_MUTED = "voiceover_muted"
        const val KEY_PREFER_FREE_CINEMA = "prefer_free_cinema"
        const val KEY_ERROR = "error"
        const val SINGLE_KEYFRAME_BANNER_MARKER = "Single-keyframe fallback"
        private const val TAG = "VideoGenWorker"
        private const val CHANNEL_ID = "super_mixed_media_jobs"

        fun enqueue(
            context: Context,
            jobId: String,
            thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
            voiceoverMuted: Boolean = false,
            carbonThinkingTier: com.example.fusion.CarbonThinkingTier? = null,
            preferFreeCinemaEngine: Boolean = false
        ): UUID {
            val resolvedTier = carbonThinkingTier ?: com.example.fusion.CarbonThinkingTier.fromThinkingLevelOption(thinkingLevel)
            val req = OneTimeWorkRequestBuilder<VideoGenerationWorker>()
                .setInputData(
                    Data.Builder()
                        .putString(KEY_JOB_ID, jobId)
                        .putString(KEY_THINKING_LEVEL, thinkingLevel.storageKey)
                        .putString(KEY_CARBON_THINKING_TIER, resolvedTier.wireId)
                        .putBoolean(KEY_VOICEOVER_MUTED, voiceoverMuted)
                        .putBoolean(KEY_PREFER_FREE_CINEMA, preferFreeCinemaEngine)
                        .build()
                )
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "video_job_$jobId",
                ExistingWorkPolicy.KEEP,
                req
            )
            return req.id
        }
    }
}
