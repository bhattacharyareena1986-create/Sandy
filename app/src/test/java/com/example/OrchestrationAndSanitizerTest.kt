package com.example

import com.example.data.models.PowerStop
import com.example.data.models.TaskCategory
import com.example.data.models.ThinkingMode
import com.example.models.ClassificationResult
import com.example.models.HostingProvider
import com.example.models.TaskComplexity
import com.example.orchestration.ExecutionMode
import com.example.orchestration.FastPathIntentClassifier
import com.example.orchestration.ModelRegistry
import com.example.thinking.RequestParameterSanitizer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OrchestrationAndSanitizerTest {

    private fun classification(
        category: TaskCategory,
        complexity: TaskComplexity = TaskComplexity.MODERATE,
        greeting: Boolean = false
    ) = ClassificationResult(
        category = category,
        complexity = complexity,
        requiresVision = false,
        detectedLanguageHint = null,
        isCasualGreeting = greeting,
        confidenceReason = ""
    )

    @Test
    fun `fast path classifier routes greetings, qa, and translations to FAST_CHAT`() {
        assertEquals(
            ExecutionMode.FAST_CHAT,
            FastPathIntentClassifier.classify("hi", classification(TaskCategory.GENERAL_CHAT, TaskComplexity.SIMPLE, greeting = true))
        )
        assertEquals(
            ExecutionMode.FAST_CHAT,
            FastPathIntentClassifier.classify("kemon acho", classification(TaskCategory.BENGALI_MULTILINGUAL, TaskComplexity.SIMPLE))
        )
        assertEquals(
            ExecutionMode.FAST_CHAT,
            FastPathIntentClassifier.classify("translate hello to Bengali", classification(TaskCategory.TRANSLATION, TaskComplexity.SIMPLE))
        )
        assertEquals(
            ExecutionMode.FAST_CHAT,
            FastPathIntentClassifier.classify("what is photosynthesis", classification(TaskCategory.GENERAL_CHAT, TaskComplexity.SIMPLE))
        )
    }

    @Test
    fun `fast path classifier routes math, debug, and architecture to DEEP_REASONING`() {
        assertEquals(
            ExecutionMode.DEEP_REASONING,
            FastPathIntentClassifier.classify(
                "prove the eigenvalue theorem step by step",
                classification(TaskCategory.MATHEMATICS, TaskComplexity.COMPLEX)
            )
        )
        assertEquals(
            ExecutionMode.DEEP_REASONING,
            FastPathIntentClassifier.classify(
                "debug this race condition in Kotlin coroutines",
                classification(TaskCategory.CODE_DEBUGGING, TaskComplexity.COMPLEX)
            )
        )
    }

    @Test
    fun `fast path classifier routes web app and game prompts to BUILD_MODE`() {
        assertEquals(
            ExecutionMode.BUILD_MODE,
            FastPathIntentClassifier.classify(
                "build a single-file HTML5 space shooter game",
                classification(TaskCategory.APP_BUILDER, TaskComplexity.COMPLEX)
            )
        )
        assertEquals(
            ExecutionMode.BUILD_MODE,
            FastPathIntentClassifier.classify(
                "create a responsive dashboard ui with charts",
                classification(TaskCategory.PROGRAMMING, TaskComplexity.COMPLEX)
            )
        )
    }

    @Test
    fun `sanitizer enforces gemma 3 high-minimal and token floors`() {
        val registry = ModelRegistry()
        val gemma = registry.getModelById("firebase_gemma_3_27b_it")!!

        val chatOff = RequestParameterSanitizer.sanitize(
            provider = gemma.hostingProvider,
            officialModelId = gemma.officialModelId,
            requestedEffort = "minimal",
            isBuildMode = false
        )
        assertEquals("minimal", chatOff.thinkingLevel)
        assertTrue("Expected chat token floor >= 4096, got ${chatOff.maxOutputTokens}", chatOff.maxOutputTokens >= 4096)

        val buildOn = RequestParameterSanitizer.sanitize(
            provider = gemma.hostingProvider,
            officialModelId = gemma.officialModelId,
            requestedEffort = "medium",
            isBuildMode = true
        )
        assertEquals("high", buildOn.thinkingLevel)
        assertTrue("Expected build token floor >= 16384, got ${buildOn.maxOutputTokens}", buildOn.maxOutputTokens >= 16384)
    }

    @Test
    fun `sanitizer enforces groq gpt-oss and cerebras qwen3 rules and never combines include_reasoning`() {
        val registry = ModelRegistry()
        val gptOss = registry.getModelById("groq_openai_gpt_oss_120b")!!
        val sanitized = RequestParameterSanitizer.sanitize(
            provider = gptOss.hostingProvider,
            officialModelId = gptOss.officialModelId,
            requestedEffort = "xhigh",
            isBuildMode = true
        )
        assertEquals("high", sanitized.reasoningEffort)
        assertEquals("parsed", sanitized.groqReasoningFormat)
        assertNull(sanitized.includeReasoning)
        assertTrue(sanitized.maxOutputTokens >= 16384)

        val payload = JSONObject()
        RequestParameterSanitizer.applyToOpenAiPayload(payload, sanitized)
        assertEquals("parsed", payload.optString("reasoning_format"))
        assertFalse(payload.has("include_reasoning"))
        assertEquals("high", payload.optString("reasoning_effort"))

        val qwen = registry.getModelById("cerebras_qwen_3_32b")!!
        val qwenXhigh = RequestParameterSanitizer.sanitize(qwen.hostingProvider, qwen.officialModelId, "xhigh", false)
        assertEquals("high", qwenXhigh.reasoningEffort)
        assertNull(qwenXhigh.groqReasoningFormat)
        assertNull(qwenXhigh.includeReasoning)
        val qwenNone = RequestParameterSanitizer.sanitize(qwen.hostingProvider, qwen.officialModelId, "none", false)
        assertEquals("none", qwenNone.reasoningEffort)
        assertNull(qwenNone.groqReasoningFormat)
    }

    @Test
    fun `sanitizer clamps gemini 2_5 pro thinking levels accurately`() {
        val registry = ModelRegistry()
        val geminiPro = registry.getModelById("firebase_gemini_2_5_pro")!!
        val pMin = RequestParameterSanitizer.sanitize(
            provider = geminiPro.hostingProvider,
            officialModelId = geminiPro.officialModelId,
            requestedEffort = "minimal",
            isBuildMode = false
        )
        assertEquals("low", pMin.thinkingLevel)

        val pNone = RequestParameterSanitizer.sanitize(
            provider = geminiPro.hostingProvider,
            officialModelId = geminiPro.officialModelId,
            requestedEffort = "none",
            isBuildMode = false
        )
        assertEquals("low", pNone.thinkingLevel)

        val pMax = RequestParameterSanitizer.sanitize(
            provider = geminiPro.hostingProvider,
            officialModelId = geminiPro.officialModelId,
            requestedEffort = "xhigh",
            isBuildMode = false
        )
        assertEquals("high", pMax.thinkingLevel)

        val flash = registry.getAllModels().firstOrNull {
            it.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC &&
                it.officialModelId.contains("2.5-flash", ignoreCase = true)
        }
        if (flash != null) {
            val fMin = RequestParameterSanitizer.sanitize(flash.hostingProvider, flash.officialModelId, "minimal", false)
            assertEquals("low", fMin.thinkingLevel)
            val fMax = RequestParameterSanitizer.sanitize(flash.hostingProvider, flash.officialModelId, "xhigh", false)
            assertEquals("high", fMax.thinkingLevel)
        }
    }
}
