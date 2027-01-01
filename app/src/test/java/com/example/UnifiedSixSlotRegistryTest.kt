package com.example

import com.example.fusion.CapabilityRegistrySnapshot
import com.example.fusion.CarbonReadinessState
import com.example.fusion.ExecutionTraceSummary
import com.example.fusion.UnifiedStudioDropdown
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UnifiedSixSlotRegistryTest {

    @Test
    fun offlineDefaultsExposeStrictlySixExecutableModalityPureSlots() {
        val img = UnifiedStudioDropdown.defaultImageFreeDropdown()
        assertEquals("image", img.modality)
        assertEquals(6, img.activeSixSlots.size)
        assertEquals(1, img.activeSixSlots.first().slotNumber)
        assertTrue(img.activeSixSlots.all { it.isExecutable && it.modality == "image" && it.isFree })
        assertTrue(img.lockedProModels.all { it.readinessState == CarbonReadinessState.BYOK_REQUIRES_KEY })

        val vid = UnifiedStudioDropdown.defaultVideoFreeDropdown()
        assertEquals("video", vid.modality)
        assertEquals(6, vid.activeSixSlots.size)
        assertEquals(1, vid.activeSixSlots.first().slotNumber)
        assertTrue(vid.activeSixSlots.all { it.isExecutable && it.modality == "video" && it.isFree })
        assertTrue(vid.lockedProModels.all { it.readinessState == CarbonReadinessState.BYOK_REQUIRES_KEY })
    }

    @Test
    fun registryParserFiltersOutQuotaExhaustedByokAndCrossModalityItems() {
        val root = JSONObject().apply {
            put("engine", "CARBON_FUSION_AI_4_LAYER_ORCHESTRATOR")
            put("orchestration_truth", "Independent API orchestration; weights are never merged.")
            put("summary", JSONObject().apply {
                put("total_models", 25)
                put("free_zero_cost_active", 8)
                put("configured_live", 2)
                put("byok_requires_key", 14)
                put("quota_exhausted", 1)
            })
            put("models", JSONArray())
            put("image_dropdown", JSONObject().apply {
                put("modality", "image")
                put("supermix", JSONObject().apply {
                    put("slot_number", 1)
                    put("slot_id", "lumina_supermix")
                    put("provider", "lumina_supermix")
                    put("model_id", "lumina-apex-x-supermix")
                    put("display_name", "LUMINA APEX-X SuperMix (All-In-One)")
                    put("subtitle", "Best-first router")
                    put("modality", "image")
                    put("readiness_state", "FREE_ZERO_COST_ACTIVE")
                    put("is_free", true)
                })
                put("top5_live_models", JSONArray().apply {
                    put(slotJson(2, "openai_gpt_image", "image", "CONFIGURED_LIVE", false))
                    put(slotJson(3, "ideogram_4_6", "image", "QUOTA_EXHAUSTED", false)) // MUST BE FILTERED
                    put(slotJson(4, "veo", "video", "CONFIGURED_LIVE", false)) // MUST BE FILTERED
                    put(slotJson(5, "recraft", "image", "BYOK_REQUIRES_KEY", false)) // MUST BE FILTERED
                    put(slotJson(6, "cloudflare_flux", "image", "FREE_ZERO_COST_ACTIVE", true))
                })
                put("locked_pro_models", JSONArray().apply {
                    put(slotJson(0, "ideogram_4_6", "image", "QUOTA_EXHAUSTED", false))
                })
            })
        }

        val snap = CapabilityRegistrySnapshot.fromJson(root)
        assertEquals(1, snap.quotaExhausted)
        val img = snap.imageDropdown
        assertNotNull(img)
        assertEquals(3, img!!.activeSixSlots.size) // supermix + openai + cloudflare_flux
        assertTrue(img.activeSixSlots.none { it.provider == "ideogram_4_6" || it.provider == "veo" || it.provider == "recraft" })
        assertEquals(CarbonReadinessState.QUOTA_EXHAUSTED, img.lockedProModels.first().readinessState)
    }

    @Test
    fun executionTraceAndReadinessParseCleanly() {
        assertEquals(CarbonReadinessState.QUOTA_EXHAUSTED, CarbonReadinessState.fromWire("QUOTA_EXHAUSTED"))
        val trace = ExecutionTraceSummary.fromJson(
            JSONObject().apply {
                put("requestedSlot", "chronos_supermix")
                put("winningModel", "chronos-hybrid-media3-ondevice")
                put("tierUsed", "TIER_4_FREE_FLOOR")
                put("parallelCandidatesEvaluated", 3)
                put("latencyMs", 412)
                put("estimatedCostUsd", 0.0)
                put("fallbackHops", JSONArray().apply {
                    put(JSONObject().apply {
                        put("model_id", "veo-3.1-generate-preview")
                        put("provider", "veo")
                        put("reason", "HTTP 429 quota")
                        put("status_code", 429)
                    })
                })
            }
        )
        assertEquals("chronos_supermix", trace.requestedSlot)
        assertEquals("TIER_4_FREE_FLOOR", trace.tierUsed)
        assertEquals(1, trace.fallbackHops.size)
        assertEquals(429, trace.fallbackHops.first().statusCode)
        assertFalse(trace.winningModel.isBlank())
    }

    private fun slotJson(
        slotNumber: Int,
        provider: String,
        modality: String,
        state: String,
        isFree: Boolean
    ): JSONObject = JSONObject().apply {
        put("slot_number", slotNumber)
        put("slot_id", provider)
        put("provider", provider)
        put("model_id", "$provider-model")
        put("display_name", provider)
        put("subtitle", "test")
        put("modality", modality)
        put("readiness_state", state)
        put("is_free", isFree)
    }
}
