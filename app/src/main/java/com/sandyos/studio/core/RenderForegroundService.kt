package com.sandyos.studio.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RenderServiceProgress(
    val isRunning: Boolean = false,
    val title: String = "",
    val detail: String = "",
    val progressPercent: Int = 0,
    val cancelRequested: Boolean = false,
    val pauseRequested: Boolean = false,
    val timedOutBySystem: Boolean = false
)

/**
 * Dedicated Android 14–16 compliant `mediaProcessing` Foreground Service for long-running
 * 1–10 minute Chaptered Video Studio exports.
 *
 * - Started ONLY from foreground UI actions (`startForRender`).
 * - Overrides [Service.onTimeout] to trigger cooperative checkpoint save, release EGL/MediaCodec,
 *   notify the user safely, and invoke [stopSelf].
 */
class RenderForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureNotificationChannel()
        when (intent?.action) {
            ACTION_CANCEL -> {
                _state.value = _state.value.copy(
                    cancelRequested = true,
                    detail = "Cancelling render & flushing checkpoint..."
                )
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                _state.value = _state.value.copy(
                    pauseRequested = true,
                    detail = "Pausing safely after current chapter..."
                )
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                _state.value = RenderServiceProgress()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE)?.ifBlank { null } ?: "Sandy Cinema Render"
                val detail = intent?.getStringExtra(EXTRA_DETAIL)?.ifBlank { null } ?: "Preparing chapters..."
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0)?.coerceIn(0, 100) ?: 0
                _state.value = RenderServiceProgress(
                    isRunning = true,
                    title = title,
                    detail = detail,
                    progressPercent = progress,
                    cancelRequested = false,
                    pauseRequested = false,
                    timedOutBySystem = false
                )
                val notif = buildNotification(title, detail, progress)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notif)
                }
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 14/15/16 mediaProcessing FGS quota handler: save checkpoint cleanly & stopSelf()
        _state.value = _state.value.copy(
            pauseRequested = true,
            timedOutBySystem = true,
            isRunning = false,
            detail = "System mediaProcessing time limit reached — chapter checkpoint saved. Tap Resume to finish."
        )
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.notify(
                NOTIFICATION_ID,
                buildNotification(
                    title = "Render Paused (Checkpoint Saved)",
                    detail = "Reopen Sandy Video Studio to resume from last chapter.",
                    progress = _state.value.progressPercent
                )
            )
        }
        stopForeground(STOP_FOREGROUND_DETACH)
        stopSelf(startId)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Sandy Cinema Renderer",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Chaptered OpenGL ES 3.0 & 2.5D video export progress"
                    }
                )
            }
        }
    }

    private fun buildNotification(title: String, detail: String, progress: Int): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val cancelIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, RenderForegroundService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(detail)
            .setProgress(100, progress.coerceIn(0, 100), progress <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "sandy_render_media_processing"
        const val NOTIFICATION_ID = 4409
        const val ACTION_START_OR_UPDATE = "com.sandyos.studio.action.RENDER_UPDATE"
        const val ACTION_CANCEL = "com.sandyos.studio.action.RENDER_CANCEL"
        const val ACTION_PAUSE = "com.sandyos.studio.action.RENDER_PAUSE"
        const val ACTION_STOP = "com.sandyos.studio.action.RENDER_STOP"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_DETAIL = "extra_detail"
        const val EXTRA_PROGRESS = "extra_progress"

        private val _state = MutableStateFlow(RenderServiceProgress())
        val state: StateFlow<RenderServiceProgress> = _state.asStateFlow()

        fun startOrUpdate(context: Context, title: String, detail: String, progressPercent: Int) {
            runCatching {
                val intent = Intent(context.applicationContext, RenderForegroundService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                    putExtra(EXTRA_TITLE, title)
                    putExtra(EXTRA_DETAIL, detail)
                    putExtra(EXTRA_PROGRESS, progressPercent.coerceIn(0, 100))
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }
            _state.value = _state.value.copy(
                isRunning = true,
                title = title,
                detail = detail,
                progressPercent = progressPercent.coerceIn(0, 100)
            )
        }

        fun requestCancel(context: Context) {
            _state.value = _state.value.copy(cancelRequested = true)
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, RenderForegroundService::class.java).apply {
                        action = ACTION_CANCEL
                    }
                )
            }
        }

        fun stop(context: Context) {
            _state.value = RenderServiceProgress()
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, RenderForegroundService::class.java).apply {
                        action = ACTION_STOP
                    }
                )
            }
        }
    }
}
