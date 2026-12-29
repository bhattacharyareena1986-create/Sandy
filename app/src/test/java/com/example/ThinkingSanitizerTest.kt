package com.example

import com.example.models.HostingProvider
import com.example.thinking.RequestParameterSanitizer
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
class ThinkingSanitizerTest {

    @Test
    fun `Gemini 2_5 emits thinkingBudget ONLY and never thinkingLevel`() {
        listOf("gemini-2.5-pro", "gemini-2.5-flash", "gemini-2.5-flash-lite").forEach { modelId ->
            val cfg = RequestParameterSanitizer.sanitizeThinkingConfigMap(
                provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
                officialModelId = modelId,
                requestedLevel = "high",
                requestedBudget = 8192
            )
            assertTrue("Expected thinkingBudget for $modelId", cfg.containsKey("thinkingBudget"))
            assertFalse("Expected NO thinkingLevel for $modelId", cfg.containsKey("thinkingLevel"))
        }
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
    fun `Gemini 4 Neon accepts XHIGH without thinkingBudget`() {
        val cfg = RequestParameterSanitizer.sanitizeThinkingConfigMap(
            provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
            officialModelId = "gemini-4-neon",
            requestedLevel = "xhigh",
            requestedBudget = 8192
        )
        assertEquals("XHIGH", cfg["thinkingLevel"])
        assertFalse("Expected NO thinkingBudget for gemini-4-neon", cfg.containsKey("thinkingBudget"))
    }

    @Test
    fun `Gemini 4 Carbon Neon and Argon auto-promote MINIMAL to LOW without thinkingBudget`() {
        listOf("gemini-4-carbon", "gemini-4-neon", "gemini-4-argon").forEach { modelId ->
            val cfg = RequestParameterSanitizer.sanitizeThinkingConfigMap(
                provider = HostingProvider.GEMINI_PLATFORM_DIRECT,
                officialModelId = modelId,
                requestedLevel = "minimal",
                requestedBudget = null
            )
            assertEquals("Expected LOW for $modelId on minimal request", "LOW", cfg["thinkingLevel"])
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
