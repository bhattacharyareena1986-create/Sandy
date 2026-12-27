package com.example.multimodal.testing.recorder

import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.multimodal.testing.QaAuditBug
import com.example.multimodal.testing.QaTimelineEvent
import com.example.multimodal.testing.QaTimelineEventType
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.abs

data class ActiveTouchOverlayRing(
    val event: QaTimelineEvent,
    val normX: Float,
    val normY: Float,
    val pulseProgress: Float, // 0f (brand new) -> 1f (fading out)
    val alpha: Float
)

data class ActiveErrorOverlayBadge(
    val event: QaTimelineEvent,
    val alpha: Float
)

/**
 * Pure timestamp-matching logic pairing `ExoPlayer.currentPosition` against recorded
 * `qa_timeline.json` touch & error events for deterministic Canvas rendering + unit testing.
 */
object QaTimelineOverlayHelper {

    const val TOUCH_WINDOW_MS = 950L
    const val ERROR_WINDOW_MS = 1_600L

    fun matchTouchEventsAt(
        events: List<QaTimelineEvent>,
        positionMs: Long,
        windowMs: Long = TOUCH_WINDOW_MS
    ): List<ActiveTouchOverlayRing> {
        val safeWindow = windowMs.coerceAtLeast(100L).toFloat()
        return events.mapNotNull { ev ->
            if (ev.type != QaTimelineEventType.TOUCH_TAP && ev.type != QaTimelineEventType.VIEW_CLICKED) {
                return@mapNotNull null
            }
            val x = ev.xPx ?: return@mapNotNull null
            val y = ev.yPx ?: return@mapNotNull null
            val delta = positionMs - ev.timestampMs
            if (delta < 0L || delta > windowMs) return@mapNotNull null
            val vw = (ev.viewportW ?: 720).coerceAtLeast(1).toFloat()
            val vh = (ev.viewportH ?: 1600).coerceAtLeast(1).toFloat()
            val progress = (delta.toFloat() / safeWindow).coerceIn(0f, 1f)
            ActiveTouchOverlayRing(
                event = ev,
                normX = (x / vw).coerceIn(0.02f, 0.98f),
                normY = (y / vh).coerceIn(0.02f, 0.98f),
                pulseProgress = progress,
                alpha = (1f - progress).coerceIn(0.15f, 1f)
            )
        }
    }

    fun matchErrorMarkersAt(
        events: List<QaTimelineEvent>,
        positionMs: Long,
        windowMs: Long = ERROR_WINDOW_MS
    ): List<ActiveErrorOverlayBadge> {
        val safeWindow = windowMs.coerceAtLeast(100L).toFloat()
        return events.mapNotNull { ev ->
            val isErrorType = ev.type == QaTimelineEventType.HTTP_ERROR ||
                ev.type == QaTimelineEventType.EXCEPTION ||
                ev.type == QaTimelineEventType.MEMORY_PRESSURE ||
                ev.type == QaTimelineEventType.THERMAL_SPIKE
            if (!isErrorType) return@mapNotNull null
            val delta = abs(positionMs - ev.timestampMs)
            if (delta > windowMs) return@mapNotNull null
            val alpha = (1f - (delta.toFloat() / safeWindow)).coerceIn(0.25f, 1f)
            ActiveErrorOverlayBadge(event = ev, alpha = alpha)
        }
    }
}

/**
 * Interactive Media3 [ExoPlayer] Review Player rendering synchronized pulsing touch rings at `(x, y)`,
 * real-time millisecond error badges, and clickable bug-jump chips below the video.
 */
@Composable
fun QaTimelineReviewPlayer(
    videoUriOrPath: String,
    timelineEvents: List<QaTimelineEvent>,
    bugs: List<QaAuditBug>,
    seekRequestMs: Pair<Long, Int>?, // timestampMs to requestNonce
    onBugChipClick: (QaAuditBug) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val mediaUri = remember(videoUriOrPath) {
        if (videoUriOrPath.startsWith("content://") || videoUriOrPath.startsWith("file://")) {
            Uri.parse(videoUriOrPath)
        } else {
            Uri.fromFile(File(videoUriOrPath))
        }
    }

    val player = remember(mediaUri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(mediaUri))
            prepare()
        }
    }

    DisposableEffect(player) {
        onDispose {
            runCatching { player.release() }
        }
    }

    var currentPositionMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(player) {
        while (true) {
            currentPositionMs = player.currentPosition.coerceAtLeast(0L)
            delay(50L)
        }
    }

    LaunchedEffect(seekRequestMs) {
        if (seekRequestMs != null) {
            val targetMs = seekRequestMs.first.coerceAtLeast(0L)
            player.seekTo(targetMs)
            currentPositionMs = targetMs
            player.play()
        }
    }

    val activeTouches = remember(timelineEvents, currentPositionMs) {
        QaTimelineOverlayHelper.matchTouchEventsAt(timelineEvents, currentPositionMs)
    }
    val activeErrors = remember(timelineEvents, currentPositionMs) {
        QaTimelineOverlayHelper.matchErrorMarkersAt(timelineEvents, currentPositionMs)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black)
                .testTag("qa_media3_review_player")
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = true
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                update = { pv ->
                    if (pv.player !== player) pv.player = player
                },
                modifier = Modifier.fillMaxSize()
            )

            // Real synchronized Canvas overlay: pulsing touch rings + millisecond error rings
            Canvas(modifier = Modifier.fillMaxSize()) {
                val primaryCyan = Color(0xFF00E5FF)
                val errorRed = Color(0xFFFF1744)

                for (ring in activeTouches) {
                    val cx = ring.normX * size.width
                    val cy = ring.normY * size.height
                    val outerRadius = (16.dp.toPx() + ring.pulseProgress * 22.dp.toPx())
                    drawCircle(
                        color = primaryCyan.copy(alpha = ring.alpha),
                        radius = outerRadius,
                        center = Offset(cx, cy),
                        style = Stroke(width = 3.dp.toPx())
                    )
                    drawCircle(
                        color = primaryCyan.copy(alpha = ring.alpha * 0.45f),
                        radius = 8.dp.toPx(),
                        center = Offset(cx, cy)
                    )
                }

                if (activeErrors.isNotEmpty()) {
                    drawRect(
                        color = errorRed.copy(alpha = 0.25f),
                        style = Stroke(width = 4.dp.toPx())
                    )
                }
            }

            if (activeErrors.isNotEmpty()) {
                val firstErr = activeErrors.first().event
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = "Recorded error marker",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "${firstErr.httpCode?.let { "HTTP $it" } ?: firstErr.type.name} @ ${firstErr.timestampMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (activeTouches.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.TouchApp,
                            contentDescription = "Touch indicator",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = activeTouches.first().event.screenOrLabel.take(24),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        // Clickable bug-jump chips below the video
        if (bugs.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                bugs.forEachIndexed { idx, bug ->
                    val isErr = bug.severity.equals("CRITICAL", ignoreCase = true) ||
                        bug.severity.equals("HIGH", ignoreCase = true)
                    Surface(
                        color = if (isErr) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                player.seekTo(bug.timestampMs.coerceAtLeast(0L))
                                player.play()
                                onBugChipClick(bug)
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag("qa_bug_jump_chip_$idx")
                    ) {
                        Text(
                            text = "${bug.timestampMs / 1000.0}s • ${bug.severity}: ${bug.summary.take(30)}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isErr) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
