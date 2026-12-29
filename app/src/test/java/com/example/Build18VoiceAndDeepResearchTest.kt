package com.example

import com.example.research.DeepResearchSource
import com.example.research.DeepResearchStage
import com.example.research.DeepResearchStateMachine
import com.example.research.SuperMixedResearchEngine
import com.example.voice.LiveAudioHygieneConfig
import com.example.voice.LiveFrameThrottler
import com.example.voice.LiveVoiceLibrary
import com.example.voice.LiveVoiceReconnectPolicy
import com.example.voice.LiveVoiceSettingsKeys
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Build18VoiceAndDeepResearchTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `voice library contains exact 10 curated voices and zero disallowed settings keys`() {
        val voices = LiveVoiceLibrary.ALL_VOICES
        assertEquals(10, voices.size)

        val expectedNames = listOf(
            "Ara", "Leo", "Luna", "Orion", "Iris",
            "Atlas", "Carina", "Helix", "Liora", "Rex"
        )
        assertEquals(expectedNames, voices.map { it.displayName })
        assertEquals(expectedNames.size, voices.map { it.id }.toSet().size)
        assertEquals(expectedNames.size, voices.map { it.geminiVoiceName }.toSet().size)

        // Strict exclusion contract: ONLY voice_preset_id allowed
        assertEquals(setOf(LiveVoiceSettingsKeys.VOICE_PRESET_ID), LiveVoiceSettingsKeys.ALLOWED_KEYS)
        val bannedKeys = listOf("personality", "persona", "voice_activation", "push_to_talk", "voice_speed", "speech_rate", "output_device", "imagine")
        bannedKeys.forEach { banned ->
            assertFalse("Disallowed settings key found: $banned", LiveVoiceSettingsKeys.ALLOWED_KEYS.any { it.contains(banned, ignoreCase = true) })
        }

        // Fallback & legacy Gemini voice name lookup resolves safely
        assertEquals("ara", LiveVoiceLibrary.findById("unknown_voice").id)
        assertEquals("atlas", LiveVoiceLibrary.findById("ATLAS").id)
        assertEquals("ara", LiveVoiceLibrary.findById("Aoede").id)
        assertEquals("atlas", LiveVoiceLibrary.findById("Fenrir").id)
    }

    @Test
    fun `reconnect policy enforces 1s-2s-4s exponential backoff capped at 3 attempts and 250ms echo tail guard`() {
        assertEquals(3, LiveVoiceReconnectPolicy.MAX_RECONNECT_ATTEMPTS)
        assertTrue(LiveVoiceReconnectPolicy.shouldReconnect(0, isDialogDisposed = false))
        assertTrue(LiveVoiceReconnectPolicy.shouldReconnect(2, isDialogDisposed = false))
        assertFalse(LiveVoiceReconnectPolicy.shouldReconnect(3, isDialogDisposed = false))
        assertFalse(LiveVoiceReconnectPolicy.shouldReconnect(0, isDialogDisposed = true))
        assertEquals(1_000L, LiveVoiceReconnectPolicy.backoffDelayMs(0))
        assertEquals(2_000L, LiveVoiceReconnectPolicy.backoffDelayMs(1))
        assertEquals(4_000L, LiveVoiceReconnectPolicy.backoffDelayMs(2))
        assertEquals(250L, LiveAudioHygieneConfig.TTS_END_TAIL_GUARD_MS)
        assertEquals(20_000L, LiveAudioHygieneConfig.WS_PING_INTERVAL_MS)
    }

    @Test
    fun `frame throttler enforces 1 FPS interval and 640px max edge scaling`() {
        val throttler = LiveFrameThrottler(minIntervalMs = 1_000L, maxEdgePx = 640)

        assertTrue(throttler.shouldDispatch(nowMs = 1_000L))
        assertFalse(throttler.shouldDispatch(nowMs = 1_400L))
        assertFalse(throttler.shouldDispatch(nowMs = 1_999L))
        assertTrue(throttler.shouldDispatch(nowMs = 2_000L))
        assertTrue(throttler.shouldDispatch(nowMs = 2_100L, forceKeyframe = true))

        // Portrait vivo Y21 5G screen 720x1600 -> longest edge capped at 640px (under 720px ceiling)
        val (pW, pH) = throttler.computeScaledDimensions(720, 1600)
        assertEquals(288, pW)
        assertEquals(640, pH)

        // Landscape 1920x1080 -> 640x360
        val (lW, lH) = throttler.computeScaledDimensions(1920, 1080)
        assertEquals(640, lW)
        assertEquals(360, lH)

        // Already smaller than 640px -> unchanged
        assertEquals(480 to 320, throttler.computeScaledDimensions(480, 320))
    }

    @Test
    fun `deep research state machine decomposes 4-6 queries deduplicates URLs and flags contradictions`() {
        val ordered = DeepResearchStateMachine.orderedStages()
        assertEquals(
            listOf(
                DeepResearchStage.PLANNING,
                DeepResearchStage.RETRIEVING,
                DeepResearchStage.VERIFYING,
                DeepResearchStage.SYNTHESIZING,
                DeepResearchStage.COMPLETED
            ),
            ordered
        )

        val subQueries = DeepResearchStateMachine.decomposeQueries("Compare MediaTek Dimensity 6300 vs Snapdragon 695 gaming benchmarks")
        assertTrue("Expected 4..6 sub-queries, got ${subQueries.size}", subQueries.size in 4..6)
        assertEquals(subQueries.size, subQueries.map { it.lowercase() }.toSet().size)

        val raw = listOf(
            DeepResearchSource(0, "Doc A", "https://example.com/report/#section1", "Launched in 2024 with 25% gain", "Launched in 2024 with 25% gain", "DDG", 1, "q1"),
            DeepResearchSource(0, "Doc A Dup", "https://example.com/report", "Duplicate URL", "Duplicate URL", "DDG", 2, "q2"),
            DeepResearchSource(0, "Doc B", "https://other.org/bench/", "Updated in 2026 showing 42% gain", "Updated in 2026 showing 42% gain", "Wiki", 1, "q1")
        )
        val dedup = DeepResearchStateMachine.deduplicateAndIndexSources(raw)
        assertEquals(2, dedup.size)
        assertEquals(1, dedup[0].index)
        assertEquals(2, dedup[1].index)

        val contradictions = DeepResearchStateMachine.detectContradictions(dedup)
        assertTrue("Expected year & percent contradiction flags", contradictions.size >= 2)
    }

    @Test
    fun `runDeepResearch executes multi-wave pipeline caps extracted HTML at 15KB and emits ordered stages`() = runBlocking {
        val oversizedHtml = "<html><head><script>alert(1)</script></head><body>" +
            "<p>Dimensity 6300 delivers 15% efficiency gains in 2025 benchmarks.</p>".repeat(500) +
            "</body></html>"
        val sanitized = DeepResearchStateMachine.sanitizeHtmlToReadableText(oversizedHtml)
        assertFalse(sanitized.contains("alert(1)"))
        assertTrue(sanitized.length <= 1_800)

        // Enqueue deterministic mock responses for Wave 1 + Wave 2 + Wikipedia
        repeat(16) {
            val url = "https://example.org/source-${it % 3}"
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"Heading":"Topic $it","AbstractText":"Finding $it launched in 202${4 + (it % 3)} with ${10 + it}% speedup.","AbstractURL":"$url"}"""
                )
            )
        }

        val engine = SuperMixedResearchEngine(
            client = OkHttpClient(),
            duckDuckGoBaseUrl = server.url("/ddg").toString(),
            wikipediaSummaryBaseUrl = server.url("/wiki/").toString()
        )
        val seenStages = mutableListOf<DeepResearchStage>()
        val report = engine.runDeepResearch(
            prompt = "Compare Dimensity 6300 efficiency and benchmarks",
            onProgress = { progress -> seenStages.add(progress.stage) },
            fetchPageBodies = false
        )

        assertTrue(report.performedLiveSearch)
        assertTrue(report.subQueries.size in 4..6)
        assertEquals(3, report.sources.size) // Deduplicated strictly across 3 unique URLs
        assertEquals(
            listOf(
                DeepResearchStage.PLANNING,
                DeepResearchStage.RETRIEVING,
                DeepResearchStage.VERIFYING,
                DeepResearchStage.SYNTHESIZING
            ),
            seenStages
        )
        assertTrue(report.evidencePromptBlock.contains("Executive Overview"))
        assertTrue(report.evidencePromptBlock.contains("[Source 1]"))
    }
}
