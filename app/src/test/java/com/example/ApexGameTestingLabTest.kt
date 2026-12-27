package com.example

import com.example.multimodal.testing.AutoFixPhase
import com.example.multimodal.testing.AutoFixState
import com.example.multimodal.testing.AutoFixStateMachine
import com.example.multimodal.testing.BoundedAttachmentExtractor
import com.example.multimodal.testing.QaKeyFrameExtractor
import com.example.multimodal.testing.QaTelemetrySample
import com.example.multimodal.testing.QaTimelineEvent
import com.example.multimodal.testing.QaTimelineEventType
import com.example.multimodal.testing.recorder.DeviceTelemetryCollector
import com.example.multimodal.testing.recorder.QaTimelineOverlayHelper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApexGameTestingLabTest {

    @Test
    fun `telemetry summary and JSON serialize authentic hardware and HTTP error metrics`() {
        val samples = listOf(
            QaTelemetrySample(1_000L, 1_420L, 4_096L, false, 210L, 60, 0, "NONE"),
            QaTelemetrySample(2_000L, 1_180L, 4_096L, false, 245L, 54, 2, "MODERATE")
        )
        val events = listOf(
            QaTimelineEvent(
                timestampMs = 1_550L,
                type = QaTimelineEventType.HTTP_ERROR,
                screenOrLabel = "ChatViewModel/SmartGateway",
                httpCode = 404,
                detail = "HTTP 404 @ /v1/chat/completions"
            ),
            QaTimelineEvent(
                timestampMs = 1_800L,
                type = QaTimelineEventType.TOUCH_TAP,
                xPx = 360f,
                yPx = 800f,
                viewportW = 720,
                viewportH = 1600
            )
        )

        val summary = DeviceTelemetryCollector.formatTelemetrySummary(samples, events)
        assertTrue(summary.contains("Peak PSS: 245MB"))
        assertTrue(summary.contains("Min Free RAM: 1180MB"))
        assertTrue(summary.contains("Avg App FPS: 57"))
        assertTrue(summary.contains("Peak Thermal: MODERATE"))
        assertTrue(summary.contains("HTTP Errors: 1"))

        val json = JSONObject(DeviceTelemetryCollector.buildTelemetryJson(samples, events))
        assertEquals(2, json.getJSONArray("samples").length())
        assertEquals(1, json.getJSONArray("incidents").length())
        assertEquals(404, json.getJSONArray("incidents").getJSONObject(0).getInt("httpCode"))
    }

    @Test
    fun `bounded attachment extractor streams oversized ZIP entries cleanly under 256KB snippet cap`() {
        val tempZip = File.createTempFile("apex_test_archive_", ".zip")
        try {
            val oversizedKt = buildString {
                repeat(12_000) { idx ->
                    append("val line_").append(idx).append(" = \"bounded_memory_check_padding_1234567890\"\n")
                }
            }
            assertTrue("Test payload should exceed 256KB", oversizedKt.toByteArray().size > BoundedAttachmentExtractor.MAX_SNIPPET_BYTES_PER_ENTRY)

            ZipOutputStream(FileOutputStream(tempZip)).use { zos ->
                zos.putNextEntry(ZipEntry("app/src/main/java/HugeScreen.kt"))
                zos.write(oversizedKt.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("assets/binary_blob.bin"))
                zos.write(ByteArray(32_768) { 0x5A })
                zos.closeEntry()
            }

            val attachment = BoundedAttachmentExtractor.extractFromFile(tempZip)
            assertEquals("ARCHIVE", attachment.category)
            assertTrue(attachment.extractedSnippet.contains("HugeScreen.kt"))
            assertTrue(attachment.extractedSnippet.contains("binary_blob.bin"))
            assertTrue(
                "Snippet must remain bounded for 4GB RAM safety",
                attachment.extractedSnippet.length <= BoundedAttachmentExtractor.MAX_TOTAL_PAYLOAD_CHARS
            )
            assertTrue(attachment.extractedSnippet.contains("capped at"))
        } finally {
            tempZip.delete()
        }
    }

    @Test
    fun `timeline overlay helper matches touch coordinates and error badges within playback windows`() {
        val events = listOf(
            QaTimelineEvent(
                timestampMs = 4_200L,
                type = QaTimelineEventType.TOUCH_TAP,
                screenOrLabel = "AttackButton",
                xPx = 360f,
                yPx = 1_200f,
                viewportW = 720,
                viewportH = 1_600
            ),
            QaTimelineEvent(
                timestampMs = 4_500L,
                type = QaTimelineEventType.HTTP_ERROR,
                screenOrLabel = "SmartGateway",
                httpCode = 502,
                detail = "Upstream failure"
            )
        )

        val ringsAt4500 = QaTimelineOverlayHelper.matchTouchEventsAt(events, positionMs = 4_500L)
        assertEquals(1, ringsAt4500.size)
        assertEquals(0.5f, ringsAt4500.first().normX, 0.01f)
        assertEquals(0.75f, ringsAt4500.first().normY, 0.01f)

        val ringsExpired = QaTimelineOverlayHelper.matchTouchEventsAt(events, positionMs = 6_000L)
        assertTrue(ringsExpired.isEmpty())

        val errsAt4900 = QaTimelineOverlayHelper.matchErrorMarkersAt(events, positionMs = 4_900L)
        assertEquals(1, errsAt4900.size)
        assertEquals(502, errsAt4900.first().event.httpCode)
    }

    @Test
    fun `autofix state machine strictly enforces max 3 cycles cap and user stop`() {
        assertTrue(AutoFixStateMachine.canAdvanceOnFailure(currentCycle = 1, maxCycles = 3))
        assertTrue(AutoFixStateMachine.canAdvanceOnFailure(currentCycle = 2, maxCycles = 3))
        assertFalse(AutoFixStateMachine.canAdvanceOnFailure(currentCycle = 3, maxCycles = 3))
        // Even if caller tries passing > 3, hard cap stays 3
        assertFalse(AutoFixStateMachine.canAdvanceOnFailure(currentCycle = 3, maxCycles = 9))

        val initial = AutoFixStateMachine.startCycle1(
            owner = "bhattacharyareena1986-create",
            repo = "Sandy-main",
            baseBranch = "main",
            targetPaths = listOf("app/src/main/java/com/example/MainActivity.kt")
        )
        assertEquals(AutoFixPhase.RUNNING, initial.phase)
        assertEquals(1, initial.cycle)
        assertEquals(3, initial.maxCycles)

        val cappedStop = AutoFixStateMachine.applyGatewayUpdate(
            current = initial,
            serverStatus = "STOPPED_MAX_CYCLES",
            serverCycle = 3,
            sessionId = "qa_123",
            branch = "autofix/qa-123",
            prNumber = 42,
            prUrl = "https://github.com/bhattacharyareena1986-create/Sandy-main/pull/42",
            actionsRunUrl = "https://github.com/bhattacharyareena1986-create/Sandy-main/actions/runs/99",
            message = "Stopped after 3 cycles"
        )
        assertEquals(AutoFixPhase.STOPPED_MAX_CYCLES, cappedStop.phase)
        assertEquals(3, cappedStop.cycle)

        val userStopped = AutoFixStateMachine.stopByUser(initial.copy(cycle = 2))
        assertEquals(AutoFixPhase.STOPPED_BY_USER, userStopped.phase)

        // Ensure late gateway polls do not resurrect a user-stopped session
        val afterLatePoll = AutoFixStateMachine.applyGatewayUpdate(
            current = userStopped,
            serverStatus = "CI_RUNNING",
            serverCycle = 2,
            sessionId = "qa_123",
            branch = "autofix/qa-123",
            prNumber = 42,
            prUrl = null,
            actionsRunUrl = null,
            message = "Late poll"
        )
        assertEquals(AutoFixPhase.STOPPED_BY_USER, afterLatePoll.phase)

        // Verify PASSED artifact URLs & MAX_CYCLES_REACHED canonical step aliases
        val passed = AutoFixStateMachine.applyGatewayUpdate(
            current = initial.copy(cycle = 2),
            serverStatus = "PASSED",
            serverCycle = 2,
            sessionId = "qa_77",
            branch = "autofix/qa-77",
            prNumber = 77,
            prUrl = "https://github.com/bhattacharyareena1986-create/Sandy-main/pull/77",
            actionsRunUrl = "https://github.com/bhattacharyareena1986-create/Sandy-main/actions/runs/707",
            message = "Build Passed!",
            artifactName = "app-debug-apk",
            artifactDownloadUrl = "https://github.com/bhattacharyareena1986-create/Sandy-main/actions/runs/707#artifacts"
        )
        assertEquals(AutoFixPhase.PASSED, passed.phase)
        assertEquals("app-debug-apk", passed.artifactName)
        assertTrue(passed.artifactDownloadUrl.contains("#artifacts"))

        val maxReached = AutoFixStateMachine.applyGatewayUpdate(
            current = initial.copy(cycle = 3),
            serverStatus = "MAX_CYCLES_REACHED",
            serverCycle = 3,
            sessionId = "qa_77",
            branch = "autofix/qa-77",
            prNumber = 77,
            prUrl = null,
            actionsRunUrl = null,
            message = "Stopped at cycle 3"
        )
        assertEquals(AutoFixPhase.STOPPED_MAX_CYCLES, maxReached.phase)

        assertEquals(25L * 1024L * 1024L, BoundedAttachmentExtractor.MAX_DIRECT_CODE_UPLOAD_BYTES)
        assertTrue(BoundedAttachmentExtractor.isAssetTreeEntry("assets/models/hero.glb"))

        // Also verify sampling schedule prioritizes error timestamps first
        val schedule = QaKeyFrameExtractor.buildSamplingSchedule(
            durationMs = 10_000L,
            events = listOf(
                QaTimelineEvent(timestampMs = 7_300L, type = QaTimelineEventType.HTTP_ERROR, httpCode = 404)
            ),
            maxFrames = 6
        )
        assertTrue(schedule.any { it.first == 7_300L && it.second == "HTTP_ERROR" })
        assertEquals(6, schedule.size)
    }
}
