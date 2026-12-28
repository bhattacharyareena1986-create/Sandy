package com.example

import com.example.models.HostingProvider
import com.example.thinking.RequestParameterSanitizer
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ThinkingSanitizerTest {

    @Test
    fun `Gemini 2_5 emits thinkingBudget ONLY and never thinkingLevel`() {
        val cfg = RequestParameterSanitizer.sanitizeThinkingConfigMap(
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            officialModelId = "gemini-2.5-pro",
            requestedLevel = "high",
            requestedBudget = 8192
        )
        assertTrue(cfg.containsKey("thinkingBudget"))
        assertFalse(cfg.containsKey("thinkingLevel"))
    }

    @Test
    fun `Gemini 3 and Gemma 4 emit thinkingLevel ONLY and never thinkingBudget`() {
        listOf("gemini-3-flash-preview", "gemma-4-31b-it").forEach { modelId ->
            val cfg = RequestParameterSanitizer.sanitizeThinkingConfigMap(
                provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
                officialModelId = modelId,
                requestedLevel = "high",
                requestedBudget = 16384
            )
            assertTrue("Expected thinkingLevel for $modelId", cfg.containsKey("thinkingLevel"))
            assertFalse("Expected NO thinkingBudget for $modelId", cfg.containsKey("thinkingBudget"))
        }
    }

    @Test
    fun `applyToOpenAiPayload strips all stray Gemini thinking keys`() {
        val payload = JSONObject()
            .put("model", "openai/gpt-oss-120b")
            .put("thinkingLevel", "HIGH")
            .put("thinkingBudget", 8192)
            .put("thinking_level", "high")
            .put("thinking_budget", 8192)
            .put("thinkingConfig", JSONObject().put("thinkingLevel", "HIGH"))

        val sanitized = RequestParameterSanitizer.sanitize(
            provider = HostingProvider.GROQ,
            officialModelId = "openai/gpt-oss-120b",
            requestedEffort = "high"
        )
        RequestParameterSanitizer.applyToOpenAiPayload(payload, sanitized)

        assertFalse(payload.has("thinkingLevel"))
        assertFalse(payload.has("thinkingBudget"))
        assertFalse(payload.has("thinking_level"))
        assertFalse(payload.has("thinking_budget"))
        assertFalse(payload.has("thinkingConfig"))
    }
}
