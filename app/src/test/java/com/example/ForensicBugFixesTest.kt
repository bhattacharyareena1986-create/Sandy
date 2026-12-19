package com.example

import com.example.audit.GeminiTestRunner
import com.example.audit.StaticAuditResult
import com.example.audit.WebViewQaMetrics
import com.example.data.models.FusedModelParticipant
import com.example.data.models.FusedModelRunStatus
import com.example.data.models.PowerStop
import com.example.data.models.SuperMixExecutionState
import com.example.data.models.TaskCategory
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.models.TaskComplexity
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.TaskClassifier
import com.example.thinking.NativeThinkingAdapter
import com.google.firebase.ai.type.ThinkingLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForensicBugFixesTest {

    @Test
    fun `gemma 4 models use official HIGH and MINIMAL thinking levels only`() {
        val registry = ModelRegistry()
        val gemmaModel = registry.getAllModels().firstOrNull {
            it.hostingProvider == HostingProvider.FIREBASE_AI_LOGIC &&
                it.officialModelId.contains("gemma", ignoreCase = true)
        }
        assertNotNull("Expected a Gemma model on FIREBASE_AI_LOGIC in registry", gemmaModel)

        val offCfg = NativeThinkingAdapter.resolveForModel(
            model = gemmaModel!!,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT
        )
        assertTrue(offCfg.nativeThinkingSupported)
        assertEquals(ThinkingLevel.MINIMAL, offCfg.firebaseThinkingLevel)

        val onCfg = NativeThinkingAdapter.resolveForModel(
            model = gemmaModel,
            thinkingMode = ThinkingMode.HIGH,
            powerStop = PowerStop.DEFAULT
        )
        assertTrue(onCfg.nativeThinkingSupported)
        assertEquals(ThinkingLevel.HIGH, onCfg.firebaseThinkingLevel)
    }

    @Test
    fun `groq gpt-oss and qwen3_8 clamp reasoning effort safely and avoid raw format`() {
        val registry = ModelRegistry()
        val gptOssModel = registry.getAllModels().firstOrNull {
            it.hostingProvider == HostingProvider.GROQ &&
                it.officialModelId.contains("gpt-oss", ignoreCase = true)
        }
        assertNotNull("Expected a Groq GPT-OSS model in registry", gptOssModel)
        val gptConfig = NativeThinkingAdapter.resolveForModel(
            model = gptOssModel!!,
            thinkingMode = ThinkingMode.SUPER_EXTREME,
            powerStop = PowerStop.ULTIMATE_MAX_POWER
        )
        assertTrue(
            "Expected reasoning effort in low/medium/high, got ${gptConfig.openAiReasoningEffort}",
            gptConfig.openAiReasoningEffort in setOf("low", "medium", "high")
        )
        assertEquals("high", gptConfig.openAiReasoningEffort)
        assertEquals("parsed", gptConfig.groqReasoningFormat)

        val qwenModel = registry.getAllModels().firstOrNull {
            it.hostingProvider == HostingProvider.GROQ &&
                it.officialModelId.contains("qwen", ignoreCase = true)
        }
        if (qwenModel != null) {
            val qwenConfig = NativeThinkingAdapter.resolveForModel(
                model = qwenModel,
                thinkingMode = ThinkingMode.CRITICAL,
                powerStop = PowerStop.DEFAULT
            )
            assertTrue(
                "Expected Qwen3.8 effort in allowed set, got ${qwenConfig.openAiReasoningEffort}",
                qwenConfig.openAiReasoningEffort in setOf("none", "default", "low", "medium", "high")
            )
            assertFalse(qwenConfig.groqReasoningFormat == "raw")
        }
    }

    @Test
    fun `nvidia nim qwen4 model id uses lowercase canonical slug and github models are retired`() {
        val registry = ModelRegistry()
        val qwen4Model = registry.getAllModels().firstOrNull {
            it.hostingProvider == HostingProvider.NVIDIA_NIM &&
                it.officialModelId.contains("qwen4", ignoreCase = true)
        }
        assertNotNull("Expected NVIDIA NIM Qwen 4 35B model in registry", qwen4Model)
        assertEquals("qwen/qwen4-35b-a3b", qwen4Model?.officialModelId)
        assertEquals("qwen4-35b-a3b", qwen4Model?.version)
        assertFalse(registry.getAllModels().any { it.hostingProvider == HostingProvider.GITHUB_MODELS })
    }

    @Test
    fun `casual greeting is classified as simple general chat and routed to single fast route`() {
        assertTrue(TaskClassifier.isTrivialCasualGreeting("hi"))
        assertTrue(TaskClassifier.isTrivialCasualGreeting("Hello there!"))
        assertTrue(TaskClassifier.isTrivialCasualGreeting("thanks"))
        assertTrue(TaskClassifier.isTrivialCasualGreeting("Good morning"))
        assertFalse(TaskClassifier.isTrivialCasualGreeting("Build me a snake game in HTML canvas"))

        val classification = TaskClassifier.classify("hi")
        assertEquals(TaskCategory.GENERAL_CHAT, classification.category)
        assertEquals(TaskComplexity.SIMPLE, classification.complexity)

        val registry = ModelRegistry()
        val router = IntelligentRouter(registry)
        val plan = router.buildRoutingPlan(
            classification = classification,
            configuredProviders = setOf(HostingProvider.FIREBASE_AI_LOGIC, HostingProvider.GROQ),
            healthMap = emptyMap(),
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.SUPER_EXTREME,
            powerStop = PowerStop.ULTIMATE_MAX_POWER,
            selectedModelId = IntelligentRouter.SUPER_MIXED_ENGINE_ID
        )
        assertEquals("SINGLE_FAST_ROUTE", plan.ensembleMode)
        assertTrue(plan.collaborators.isEmpty())
    }

    @Test
    fun `fused model counter accurately distinguishes active vs skipped participants`() {
        val state = SuperMixExecutionState(
            participants = listOf(
                FusedModelParticipant(
                    internalId = "m1",
                    modelName = "Model 1",
                    officialModelId = "m1",
                    providerDisplayName = "Google",
                    providerShortBadge = "G",
                    status = FusedModelRunStatus.DONE
                ),
                FusedModelParticipant(
                    internalId = "m2",
                    modelName = "Model 2",
                    officialModelId = "m2",
                    providerDisplayName = "Groq",
                    providerShortBadge = "GQ",
                    status = FusedModelRunStatus.ACTIVE
                ),
                FusedModelParticipant(
                    internalId = "m3",
                    modelName = "Model 3",
                    officialModelId = "m3",
                    providerDisplayName = "OpenRouter",
                    providerShortBadge = "OR",
                    status = FusedModelRunStatus.SKIPPED,
                    detail = "Skipped (404)"
                ),
                FusedModelParticipant(
                    internalId = "m4",
                    modelName = "Model 4",
                    officialModelId = "m4",
                    providerDisplayName = "NVIDIA",
                    providerShortBadge = "NV",
                    status = FusedModelRunStatus.SKIPPED,
                    detail = "Cooldown"
                )
            )
        )
        assertEquals(1, state.respondedCount)
        assertEquals(1, state.activeCount)
        assertEquals(2, state.skippedCount)
    }

    @Test
    fun `gemini test markdown reports no html preview available when zero files and no preview html`() {
        val runner = GeminiTestRunner()
        val markdownEmpty = runner.buildReportMarkdown(
            reportId = "test_empty",
            projectTitle = "Empty Test",
            createdAtMs = System.currentTimeMillis(),
            overallPassed = true,
            staticResult = StaticAuditResult(
                passed = true,
                issues = emptyList(),
                warnings = emptyList(),
                hasCanvas = false,
                hasViewportMeta = false,
                hasInteractiveHooks = false,
                fileCount = 0
            ),
            webMetrics = WebViewQaMetrics(),
            files = emptyList(),
            hasVideo = false,
            previewHtml = null
        )
        assertTrue(markdownEmpty.contains("- No HTML preview available to bundle"))
        assertFalse(markdownEmpty.contains("bundled as `index.html`"))

        val markdownWithHtml = runner.buildReportMarkdown(
            reportId = "test_with_html",
            projectTitle = "HTML Test",
            createdAtMs = System.currentTimeMillis(),
            overallPassed = true,
            staticResult = StaticAuditResult(
                passed = true,
                issues = emptyList(),
                warnings = emptyList(),
                hasCanvas = true,
                hasViewportMeta = true,
                hasInteractiveHooks = true,
                fileCount = 1
            ),
            webMetrics = WebViewQaMetrics(),
            files = emptyList(),
            hasVideo = false,
            previewHtml = "<html><body><canvas></canvas></body></html>"
        )
        assertTrue(markdownWithHtml.contains("Preview HTML snapshot bundled as `index.html`"))
    }
}
