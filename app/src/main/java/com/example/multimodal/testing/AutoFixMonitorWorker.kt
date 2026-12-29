package com.example.multimodal.testing

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.MainActivity
import com.example.R
import com.example.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * OriginOS 6 / Android 16 safe WorkManager background step monitor for the bounded
 * GitHub Auto-Fix PR loop (`POST /v1/qa/autofix/step`, max 3 cycles).
 */
class AutoFixMonitorWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        ensureNotificationChannel()
        val container = AppContainer.getInstance(applicationContext)
        val repo = container.qaAuditRepository

        var current = repo.loadPersistedAutoFixState()
        if (current.phase == AutoFixPhase.IDLE ||
            current.phase == AutoFixPhase.PASSED ||
            current.phase == AutoFixPhase.STOPPED_BY_USER ||
            current.phase == AutoFixPhase.STOPPED_MAX_CYCLES
        ) {
            return Result.success()
        }

        for (tick in 0 until MAX_TICKS_PER_RUN) {
            if (isStopped) return Result.success()
            current = repo.loadPersistedAutoFixState()
            if (current.phase == AutoFixPhase.STOPPED_BY_USER) {
                return Result.success()
            }

            try {
                val polled = repo.pollAutoFixStatus(current, retryOnFailure = true).getOrElse { err ->
                    if (err is CancellationException) throw err
                    postStatusNotification(
                        title = "Auto-Fix Waiting on Network/CI",
                        message = "Cycle ${current.cycle}/${AutoFixState.MAX_CYCLES}: ${err.message?.take(80) ?: "retrying"}",
                        highPriority = false
                    )
                    return@doWork Result.retry()
                }

                current = polled
                when (polled.phase) {
                    AutoFixPhase.PASSED -> {
                        val prLabel = if (polled.prNumber > 0) "PR #${polled.prNumber}" else "PR"
                        postStatusNotification(
                            title = "Build Passed — Ready to Download APK",
                            message = "$prLabel passed GitHub Actions on Cycle ${polled.cycle}/${AutoFixState.MAX_CYCLES}. Tap to inspect & download APK.",
                            highPriority = true
                        )
                        return Result.success()
                    }
                    AutoFixPhase.STOPPED_MAX_CYCLES,
                    AutoFixPhase.FAILED -> {
                        postStatusNotification(
                            title = "Auto-Fix Stopped (${polled.cycle}/${AutoFixState.MAX_CYCLES})",
                            message = polled.statusMessage,
                            highPriority = true
                        )
                        return Result.success()
                    }
                    AutoFixPhase.STOPPED_BY_USER -> return Result.success()
                    AutoFixPhase.RUNNING,
                    AutoFixPhase.WAITING_CI,
                    AutoFixPhase.IDLE -> {
                        postStatusNotification(
                            title = "APEX Auto-Fix • Cycle ${polled.cycle}/${AutoFixState.MAX_CYCLES}",
                            message = polled.statusMessage,
                            highPriority = false
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }

            delay(POLL_INTERVAL_MS)
        }

        return if (current.phase == AutoFixPhase.WAITING_CI || current.phase == AutoFixPhase.RUNNING) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "APEX GitHub Auto-Fix & Ready APK Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Notifies when GitHub Actions builds your patched APK or reaches the 3-cycle cap."
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun postStatusNotification(title: String, message: String, highPriority: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
        val tapIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingTap = PendingIntent.getActivity(
            applicationContext,
            4410,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(pendingTap)
            .setPriority(if (highPriority) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "apex_autofix_job"
        private const val CHANNEL_ID = "qa_autofix_channel_v2"
        private const val NOTIFICATION_ID = 4409
        private const val POLL_INTERVAL_MS = 30_000L
        private const val MAX_TICKS_PER_RUN = 15

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val req = OneTimeWorkRequestBuilder<AutoFixMonitorWorker>()
                .setConstraints(constraints)
                .addTag(UNIQUE_WORK_NAME)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
