package com.example.fusion.reliability

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ResponseSafetyHandlerTest {

    @Test
    fun `inspectGeminiResponse detects promptFeedback blockReason and candidate finishReason without retry`() {
        val promptBlock = JSONObject().put("promptFeedback", JSONObject().put("blockReason", "PROHIBITED_CONTENT"))
        val pRes = ResponseSafetyHandler.inspectGeminiResponse(promptBlock, "en")
        assertTrue(pRes.isBlocked)
        assertEquals(ResponseBlockKind.PROHIBITED_CONTENT, pRes.blockKind)
        assertFalse(pRes.shouldRetry)
        assertNotNull(pRes.localizedNotice)

        val finishSafety = JSONObject().put(
            "candidates",
            JSONArray().put(JSONObject().put("finishReason", "SAFETY"))
        )
        val fRes = ResponseSafetyHandler.inspectGeminiResponse(finishSafety, "bn")
        assertTrue(fRes.isBlocked)
        assertEquals(ResponseBlockKind.SAFETY, fRes.blockKind)
        assertFalse(fRes.shouldRetry)
        assertTrue(fRes.localizedNotice.orEmpty().contains("প্রোভাইডার"))

        val recitation = JSONObject().put(
            "candidates",
            JSONArray().put(JSONObject().put("finishReason", "RECITATION"))
        )
        val rRes = ResponseSafetyHandler.inspectGeminiResponse(recitation, "hi")
        assertTrue(rRes.isBlocked)
        assertEquals(ResponseBlockKind.RECITATION, rRes.blockKind)
        assertFalse(rRes.shouldRetry)
        assertTrue(rRes.localizedNotice.orEmpty().contains("रेसिटेशन"))

        // Missing/empty fields must not throw
        val emptyRes = ResponseSafetyHandler.inspectGeminiResponse(JSONObject(), "en")
        assertFalse(emptyRes.isBlocked)
        assertEquals(ResponseBlockKind.NONE, emptyRes.blockKind)
        assertNull(emptyRes.localizedNotice)
    }

    @Test
    fun `inspectOpenAiResponse detects content_filter from OpenAI-compatible providers`() {
        val blocked = JSONObject().put(
            "choices",
            JSONArray().put(JSONObject().put("finish_reason", "content_filter"))
        )
        val res = ResponseSafetyHandler.inspectOpenAiResponse(blocked, "en")
        assertTrue(res.isBlocked)
        assertEquals(ResponseBlockKind.CONTENT_FILTER, res.blockKind)
        assertEquals("content_filter", res.rawReason)
        assertFalse(res.shouldRetry)
        assertNotNull(res.localizedNotice)

        val ok = JSONObject().put(
            "choices",
            JSONArray().put(JSONObject().put("finish_reason", "stop"))
        )
        assertFalse(ResponseSafetyHandler.inspectOpenAiResponse(ok, "en").isBlocked)
        assertFalse(ResponseSafetyHandler.inspectOpenAiChoiceFinishReason(null, "en").isBlocked)
    }

    @Test
    fun `inspectHttpError classifies HTTP 400 safely and blocks retries`() {
        val safety400 = ResponseSafetyHandler.inspectHttpError(400, "Request blocked by safety policy", "en")
        assertTrue(safety400.isBlocked)
        assertEquals(ResponseBlockKind.SAFETY, safety400.blockKind)
        assertFalse(safety400.shouldRetry)

        val badReq400 = ResponseSafetyHandler.inspectHttpError(400, "Malformed JSON payload", "en")
        assertFalse(badReq400.isBlocked)
        assertEquals(ResponseBlockKind.HTTP_400_INVALID_REQUEST, badReq400.blockKind)
        assertFalse(badReq400.shouldRetry)
        assertNotNull(badReq400.localizedNotice)

        val rateLimit429 = ResponseSafetyHandler.inspectHttpError(429, "Rate limit exceeded", "en")
        assertFalse(rateLimit429.isBlocked)
        assertTrue(rateLimit429.shouldRetry)

        val serverErr503 = ResponseSafetyHandler.inspectHttpError(503, "Service unavailable", "en")
        assertFalse(serverErr503.isBlocked)
        assertTrue(serverErr503.shouldRetry)
    }

    @Test
    fun `anti-loop guard blocks retries on all safety blocks and HTTP 400 while allowing bounded transient retries`() {
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.SAFETY))
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.PROHIBITED_CONTENT))
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.BLOCKLIST))
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.RECITATION))
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.SPII))
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.CONTENT_FILTER))
        assertFalse(ResponseSafetyHandler.shouldRetryAfterBlock(ResponseBlockKind.HTTP_400_INVALID_REQUEST))

        assertFalse(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.SAFETY, 200, 0))
        assertFalse(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.CONTENT_FILTER, 200, 0))
        assertFalse(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.HTTP_400_INVALID_REQUEST, 400, 0))
        assertFalse(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.NONE, 400, 0))

        // Bounded retries for transient 429 / 503 / network
        assertTrue(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.NONE, 429, 0))
        assertTrue(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.NONE, 503, 1))
        assertFalse(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.NONE, 503, ResponseSafetyHandler.MAX_TRANSIENT_RETRIES))
        assertTrue(ResponseSafetyHandler.shouldRetry(ResponseBlockKind.NONE, null, 0))

        assertEquals(400L, ResponseSafetyHandler.backoffDelayMs(0))
        assertEquals(800L, ResponseSafetyHandler.backoffDelayMs(1))
        assertEquals(1600L, ResponseSafetyHandler.backoffDelayMs(2))
        assertEquals(2000L, ResponseSafetyHandler.backoffDelayMs(3))
    }

    @Test
    fun `AssistantToneConfig appends cleanly without duplicating directive`() {
        val once = AssistantToneConfig.appendToSystemInstruction("Base rules.", compactForLiveVoice = false)
        assertTrue(once.contains("Base rules."))
        assertTrue(once.contains("CONVERSATIONAL TONE & CONTEXT:"))
        val twice = AssistantToneConfig.appendToSystemInstruction(once, compactForLiveVoice = false)
        assertEquals(once, twice)

        val compact = AssistantToneConfig.appendToSystemInstruction(null, compactForLiveVoice = true)
        assertEquals(AssistantToneConfig.LIVE_VOICE_COMPACT_DIRECTIVE, compact)
    }
}
