package com.example

import com.example.fusion.FrontierEngineId
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import com.example.research.LiveInteractionMode
import com.example.research.UnifiedActiveModelRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedActiveModelRouterTest {

    private val defaultProfile = ModelCapabilityProfile(
        reasoningScore = 88,
        codingScore = 86,
        mathScore = 84,
        multilingualScore = 85,
        speedScore = 82,
        synthesisScore = 87
    )

    private val multimodalModel = ModelMetadata(
        internalId = "test_vision_model",
        modelName = "Test Vision Pro",
        originCompany = OriginCompany.GOOGLE,
        hostingProvider = HostingProvider.GEMINI_PLATFORM_DIRECT,
        officialModelId = "test-vision-pro",
        apiEndpoint = "https://example.invalid/vision",
        inputPricePer1M = 0.0,
        outputPricePer1M = 0.0,
        freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
        rateLimits = "free",
        contextWindow = 128000,
        supportedModalities = setOf(ModelModality.TEXT, ModelModality.VISION),
        availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
        lastVerifiedTimestamp = "2026-12-28",
        officialDocsUrl = "https://example.invalid",
        version = "1.0",
        capabilityProfile = defaultProfile,
        showInPrimaryDropdown = true
    )

    private val textOnlyModel = multimodalModel.copy(
        internalId = "test_text_only",
        modelName = "Test Text Fast",
        hostingProvider = HostingProvider.GROQ,
        officialModelId = "test-text-fast",
        supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE)
    )

    private val catalog = listOf(textOnlyModel, multimodalModel)

    @Test
    fun multimodalSelected_routesAllThreeModesDirectlyWithoutFallback() {
        for (mode in LiveInteractionMode.entries) {
            val route = UnifiedActiveModelRouter.resolveRoute(
                selectedModelId = multimodalModel.internalId,
                mode = mode,
                requiresVisionFrame = mode == LiveInteractionMode.SCREEN_VIEW,
                availableModels = catalog
            )
            assertEquals(multimodalModel.internalId, route.selectedEngineId)
            assertEquals(multimodalModel.internalId, route.effectiveEngineId)
            assertEquals("Engine: Test Vision Pro", route.badgeLabel)
            assertTrue(route.isMultimodal)
            assertFalse(route.isSuperMix)
            assertFalse(route.usedVisionFallback)
            assertNull(route.fallbackBannerMessage)
            assertEquals(mode == LiveInteractionMode.SCOPED_AGENT, route.usesLocalAccessibilityMatching)
        }
    }

    @Test
    fun superMixSelected_usesCompoundBadgeAndLocalAccessibilityMatching() {
        val voiceRoute = UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = FrontierEngineId.SUPER_MIXED,
            mode = LiveInteractionMode.VOICE,
            requiresVisionFrame = false,
            availableModels = catalog
        )
        assertEquals("Engine: Super Mix", voiceRoute.badgeLabel)
        assertTrue(voiceRoute.isSuperMix)
        assertTrue(voiceRoute.isMultimodal)
        assertFalse(voiceRoute.usedVisionFallback)
        assertFalse(voiceRoute.usesLocalAccessibilityMatching)

        val agentRoute = UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = FrontierEngineId.SUPER_MIXED,
            mode = LiveInteractionMode.SCOPED_AGENT,
            requiresVisionFrame = false,
            availableModels = catalog
        )
        assertTrue(agentRoute.isSuperMix)
        assertTrue(agentRoute.usesLocalAccessibilityMatching)
    }

    @Test
    fun textOnlySelected_screenViewAutoRoutesToDefaultVisionModelWithBanner() {
        val screenRoute = UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = textOnlyModel.internalId,
            mode = LiveInteractionMode.SCREEN_VIEW,
            requiresVisionFrame = true,
            availableModels = catalog
        )
        assertEquals(textOnlyModel.internalId, screenRoute.selectedEngineId)
        assertEquals(multimodalModel.internalId, screenRoute.effectiveEngineId)
        assertEquals("Engine: Test Text Fast", screenRoute.badgeLabel)
        assertTrue(screenRoute.usedVisionFallback)
        assertNotNull(screenRoute.fallbackBannerMessage)
        assertTrue(screenRoute.fallbackBannerMessage!!.contains("Test Vision Pro"))
    }

    @Test
    fun textOnlySelected_voiceWithoutFrameKeepsSelectedModel() {
        val voiceRoute = UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = textOnlyModel.internalId,
            mode = LiveInteractionMode.VOICE,
            requiresVisionFrame = false,
            availableModels = catalog
        )
        assertEquals(textOnlyModel.internalId, voiceRoute.effectiveEngineId)
        assertFalse(voiceRoute.usedVisionFallback)
        assertNull(voiceRoute.fallbackBannerMessage)
    }

    @Test
    fun textOnlySelected_screenViewFallsBackToSuperMixWhenNoVisionModelExists() {
        val route = UnifiedActiveModelRouter.resolveRoute(
            selectedModelId = textOnlyModel.internalId,
            mode = LiveInteractionMode.SCREEN_VIEW,
            requiresVisionFrame = true,
            availableModels = listOf(textOnlyModel)
        )
        assertEquals(FrontierEngineId.SUPER_MIXED, route.effectiveEngineId)
        assertTrue(route.usedVisionFallback)
        assertNotNull(route.fallbackBannerMessage)
        assertTrue(route.fallbackBannerMessage!!.contains("Super Mix"))
    }

    @Test
    fun thinkingAck_localizesAcrossBengaliHindiAndEnglish() {
        assertEquals("এক সেকেন্ড, চেক করছি...", UnifiedActiveModelRouter.buildThinkingAck("bn-IN"))
        assertEquals("एक सेकंड, देख रहा हूँ...", UnifiedActiveModelRouter.buildThinkingAck("hi-IN"))
        assertEquals("Just a second, checking on that...", UnifiedActiveModelRouter.buildThinkingAck("en-IN"))
    }
}
