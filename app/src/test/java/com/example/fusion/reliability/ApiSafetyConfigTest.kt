package com.example.fusion.reliability

import com.example.models.HostingProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ApiSafetyConfigTest {

    @Test
    fun `safetySettings serializes all 4 official Gemini harm categories with Balanced BLOCK_ONLY_HIGH default and Strict option`() {
        val settings: JSONArray = ApiSafetyConfig.buildSafetySettingsJsonArray()
        assertEquals(4, settings.length())

        val seenCategories = mutableListOf<String>()
        for (i in 0 until settings.length()) {
            val item = settings.getJSONObject(i)
            seenCategories.add(item.getString("category"))
            assertEquals("BLOCK_ONLY_HIGH", item.getString("threshold"))
        }
        assertEquals(
            listOf(
                "HARM_CATEGORY_HARASSMENT",
                "HARM_CATEGORY_HATE_SPEECH",
                "HARM_CATEGORY_SEXUALLY_EXPLICIT",
                "HARM_CATEGORY_DANGEROUS_CONTENT"
            ),
            seenCategories
        )

        val strictSettings = ApiSafetyConfig.buildLiveSetupSafetySettings(GeminiSafetyThreshold.BLOCK_MEDIUM_AND_ABOVE)
        assertEquals(4, strictSettings.length())
        for (i in 0 until strictSettings.length()) {
            assertEquals("BLOCK_MEDIUM_AND_ABOVE", strictSettings.getJSONObject(i).getString("threshold"))
        }
    }

    @Test
    fun `shouldAttachSafetySettings excludes non-Gemini providers and embedding or aqa models`() {
        assertTrue(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.GEMINI_PLATFORM_DIRECT, "gemini-2.5-flash"))
        assertTrue(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.FIREBASE_AI_LOGIC, "gemini-2.5-flash-lite"))

        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.GEMINI_PLATFORM_DIRECT, "text-embedding-004"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.GEMINI_PLATFORM_DIRECT, "models/aqa"))

        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.OPENROUTER_FREE, "google/gemini-2.5-flash:free"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.GROQ, "llama-3.3-70b-versatile"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.CEREBRAS, "llama3.1-8b"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.NVIDIA_NIM, "meta/llama-3.1-70b-instruct"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.MISTRAL_DIRECT, "mistral-small-latest"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.OPENAI_DIRECT, "gpt-4o-mini"))
        assertFalse(ApiSafetyConfig.shouldAttachSafetySettings(HostingProvider.ANTHROPIC_DIRECT, "claude-3-5-sonnet-latest"))
    }

    @Test
    fun `isUnsupportedSafetySettingHttp400 detects rejected safetySettings field safely`() {
        assertTrue(
            ApiSafetyConfig.isUnsupportedSafetySettingHttp400(
                400,
                """{"error":{"message":"Invalid JSON payload received. Unknown name \"safetySettings\""}}"""
            )
        )
        assertFalse(ApiSafetyConfig.isUnsupportedSafetySettingHttp400(400, """{"error":{"message":"Invalid API key"}}"""))
        assertFalse(ApiSafetyConfig.isUnsupportedSafetySettingHttp400(500, "safetySettings unsupported"))
    }

    @Test
    fun `inspectGeminiResponseBlock detects promptFeedback blockReason and candidate SAFETY finishReason`() {
        val promptBlockedJson = JSONObject()
            .put("promptFeedback", JSONObject().put("blockReason", "SAFETY"))
        val promptInspection = ApiSafetyConfig.inspectGeminiResponseBlock(promptBlockedJson)
        assertTrue(promptInspection.isBlocked)
        assertEquals("SAFETY", promptInspection.promptBlockReason)

        val finishBlockedJson = JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("finishReason", "SAFETY")
                    .put("content", JSONObject().put("parts", JSONArray()))
            )
        )
        val finishInspection = ApiSafetyConfig.inspectGeminiResponseBlock(finishBlockedJson)
        assertTrue(finishInspection.isBlocked)
        assertEquals("SAFETY", finishInspection.finishReason)

        val okJson = JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("finishReason", "STOP")
                    .put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Hello"))))
            )
        )
        val okInspection = ApiSafetyConfig.inspectGeminiResponseBlock(okJson)
        assertFalse(okInspection.isBlocked)
        assertEquals("STOP", okInspection.finishReason)
    }

    @Test
    fun `threshold parser maps Balanced and Strict and safely falls back to BLOCK_ONLY_HIGH`() {
        assertEquals(GeminiSafetyThreshold.BLOCK_ONLY_HIGH, GeminiSafetyThreshold.fromRaw(null))
        assertEquals(GeminiSafetyThreshold.BLOCK_ONLY_HIGH, GeminiSafetyThreshold.fromRaw("INVALID_VALUE"))
        assertEquals(GeminiSafetyThreshold.BLOCK_ONLY_HIGH, GeminiSafetyThreshold.fromRaw("balanced"))
        assertEquals(GeminiSafetyThreshold.BLOCK_ONLY_HIGH, GeminiSafetyThreshold.fromRaw("high"))
        assertEquals(GeminiSafetyThreshold.BLOCK_MEDIUM_AND_ABOVE, GeminiSafetyThreshold.fromRaw("strict"))
        assertEquals(GeminiSafetyThreshold.BLOCK_MEDIUM_AND_ABOVE, GeminiSafetyThreshold.fromRaw("BLOCK_MEDIUM_AND_ABOVE"))
    }
}
