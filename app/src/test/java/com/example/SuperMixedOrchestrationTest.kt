package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PowerStop
import com.example.data.models.TaskCategory
import com.example.data.models.ThinkingMode
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.OriginCompany
import com.example.models.RoutingPlan
import com.example.models.TaskComplexity
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelCandidateResponse
import com.example.orchestration.ModelRegistry
import com.example.orchestration.QuotaManager
import com.example.orchestration.ResponseSynthesizer
import com.example.orchestration.TaskClassifier
import com.example.quota.ModelCooldownRegistry
import com.example.security.KeyCipher
import com.example.security.OwnerAuthManager
import com.example.security.SecureCredentialStore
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
class SuperMixedOrchestrationTest {

    private class PlainTestCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String? =
            if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:") else null
    }

    @Test
    fun `free tier guard enforces zero spend limit blocks paid fixtures and allows dec 2026 catalog`() {
        assertEquals(0.0, FreeTierGuard.MAX_ALLOWED_API_COST, 0.0)
        val registry = ModelRegistry()

        // Catalog itself must contain zero paid and zero fictional/deprecated slugs
        val all = registry.getAllModels()
        assertTrue(all.isNotEmpty())
        assertTrue(all.all { it.isStrictlyZeroCost })
        val bannedSlugs = listOf("gemini-4-hydrogen", "kimi-k3.1-pro", "muse-ember-1.1", "glm-5.3", "flint-v1.1", "argon")
        assertFalse(all.any { m -> bannedSlugs.any { it in m.officialModelId } })

        val geminiPro = registry.getModelById("firebase_gemini_2_5_pro")!!
        assertTrue(FreeTierGuard.evaluate(geminiPro, true) is GuardDecision.Allowed)

        // Synthetic paid fixtures must be strictly rejected by FreeTierGuard
        val syntheticPaidGpt = geminiPro.copy(
            internalId = "paid_gpt",
            officialModelId = "gpt-4o",
            hostingProvider = HostingProvider.OPENAI_DIRECT,
            inputPricePer1M = 2.50,
            outputPricePer1M = 10.00,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY
        )
        val syntheticPaidZeroClaim = geminiPro.copy(
            internalId = "paid_stealth",
            officialModelId = "claude-sonnet",
            hostingProvider = HostingProvider.ANTHROPIC_DIRECT,
            inputPricePer1M = 0.0,
            outputPricePer1M = 0.0,
            freeTierEligibility = FreeTierEligibility.PAID_ONLY
        )
        assertTrue(FreeTierGuard.evaluate(syntheticPaidGpt, true) is GuardDecision.Rejected)
        assertTrue(FreeTierGuard.evaluate(syntheticPaidZeroClaim, true) is GuardDecision.Rejected)

        // OpenRouter model without :free suffix (except openrouter/free) must be rejected
        val r1Free = registry.getModelById("openrouter_deepseek_r1_free")!!
        assertTrue(FreeTierGuard.evaluate(r1Free, true) is GuardDecision.Allowed)

        val invalidOpenRouter = r1Free.copy(officialModelId = "deepseek/deepseek-r1")
        assertTrue(FreeTierGuard.evaluate(invalidOpenRouter, true) is GuardDecision.Rejected)

        val autoRouterFree = registry.getModelById("openrouter_free_auto")!!
        assertTrue(FreeTierGuard.evaluate(autoRouterFree, true) is GuardDecision.Allowed)
    }

    @Test
    fun `model registry separates origin company from hosting provider`() {
        val registry = ModelRegistry()
        val groqLlama = registry.getModelById("groq_llama_3_3_70b_versatile")!!
        assertEquals(OriginCompany.META, groqLlama.originCompany)
        assertEquals(HostingProvider.GROQ, groqLlama.hostingProvider)

        val r1 = registry.getModelById("openrouter_deepseek_r1_free")!!
        assertEquals(OriginCompany.DEEPSEEK, r1.originCompany)
        assertEquals(HostingProvider.OPENROUTER_FREE, r1.hostingProvider)

        val gemma = registry.getModelById("openrouter_gemma_3_27b_free")!!
        assertEquals(OriginCompany.GOOGLE, gemma.originCompany)
        assertEquals(HostingProvider.OPENROUTER_FREE, gemma.hostingProvider)

        // Dynamic price hike immediately disables model
        registry.markModelAsPaidAndDisable("groq_llama_3_3_70b_versatile", 0.59, 0.79)
        val updated = registry.getModelById("groq_llama_3_3_70b_versatile")!!
        assertEquals(FreeTierEligibility.PAID_ONLY, updated.freeTierEligibility)
        assertEquals(ModelAvailabilityStatus.PAID_API_ONLY, updated.availabilityStatus)
        assertTrue(FreeTierGuard.evaluate(updated, true) is GuardDecision.Rejected)
    }

    @Test
    fun `task classifier identifies domains including bengali math debugging and vision`() {
        val math = TaskClassifier.classify("Solve the quadratic equation 2x^2 + 5x - 3 = 0 step by step")
        assertEquals(TaskCategory.MATHEMATICS, math.category)
        assertEquals(TaskComplexity.COMPLEX, math.complexity)

        val debug = TaskClassifier.classify("Fix this Kotlin NullPointerException in my Compose ViewModel code")
        assertEquals(TaskCategory.CODE_DEBUGGING, debug.category)

        val bengali = TaskClassifier.classify("বাংলায় একটি সুন্দর কবিতা লিখে দাও")
        assertEquals(TaskCategory.BENGALI_MULTILINGUAL, bengali.category)
        assertEquals("Bengali", bengali.detectedLanguageHint)

        val vision = TaskClassifier.classify("What is in this chart?", hasImageAttachment = true)
        assertEquals(TaskCategory.IMAGE_UNDERSTANDING, vision.category)
        assertTrue(vision.requiresVision)

        val simple = TaskClassifier.classify("Hello there")
        assertEquals(TaskCategory.GENERAL_CHAT, simple.category)
        assertEquals(TaskComplexity.SIMPLE, simple.complexity)
    }

    @Test
    fun `intelligent router isolates per-model cooldowns pools all healthy models on ultimate power and calculates exhaustion countdown`() {
        val registry = ModelRegistry()
        val cooldownRegistry = ModelCooldownRegistry()
        registry.updateProviderAvailability(HostingProvider.GROQ, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        registry.updateProviderAvailability(HostingProvider.OPENROUTER_FREE, ModelAvailabilityStatus.FREE_API_AVAILABLE)
        val router = IntelligentRouter(registry, cooldownRegistry)
        val quota = QuotaManager()
        val configured = setOf(
            HostingProvider.FIREBASE_AI_LOGIC,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE
        )

        // Simple query with DEFAULT PowerStop & NORMAL ThinkingMode uses single fast route
        val simpleClass = TaskClassifier.classify("Hi!")
        val simplePlan = router.buildRoutingPlan(
            classification = simpleClass,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.DEFAULT
        )
        assertNotNull(simplePlan.primaryModel)
        assertFalse(simplePlan.useEnsemble)
        assertTrue(simplePlan.primaryModel!!.isStrictlyZeroCost)

        // MAXIMUM_POWER pools ALL healthy configured models in parallel for substantive tasks
        // (trivial greetings like "Hi!" intentionally bypass heavy MoA to return instant plain text)
        val complexClass = TaskClassifier.classify("Design a fault-tolerant distributed cache architecture with eviction policies")
        val maxPowerPlan = router.buildRoutingPlan(
            classification = complexClass,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            thinkingMode = ThinkingMode.NORMAL,
            powerStop = PowerStop.MAXIMUM_POWER
        )
        assertTrue(maxPowerPlan.useEnsemble)
        assertTrue(maxPowerPlan.collaborators.size in 3..4)
        assertTrue(maxPowerPlan.collaborators.all { it.isStrictlyZeroCost })
        assertTrue(maxPowerPlan.fallbackChain.size >= 3)

        // Vision query restricts strictly to vision-capable models
        val visionClass = TaskClassifier.classify("Describe this photo", hasImageAttachment = true)
        val visionPlan = router.buildRoutingPlan(
            classification = visionClass,
            configuredProviders = configured,
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true
        )
        assertNotNull(visionPlan.primaryModel)
        assertEquals(OriginCompany.GOOGLE, visionPlan.primaryModel!!.originCompany)
        assertFalse(visionPlan.useEnsemble)

        // Silent cooldown on ONE Groq model leaves sibling Groq models healthy
        val now = 1_000_000L
        cooldownRegistry.recordModelCooldown("groq_openai_gpt_oss_120b", retryAfterSeconds = 40L, nowEpochMs = now)
        val partialGroqPlan = router.buildRoutingPlan(
            classification = TaskClassifier.classify("Compare sort algorithms"),
            configuredProviders = setOf(HostingProvider.GROQ),
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            powerStop = PowerStop.ULTIMATE_MAX_POWER,
            nowEpochMs = now
        )
        assertNotNull(partialGroqPlan.primaryModel)
        assertFalse(partialGroqPlan.collaborators.any { it.internalId == "groq_openai_gpt_oss_120b" })
        assertTrue(partialGroqPlan.collaborators.any { it.internalId == "groq_llama_3_3_70b_versatile" })

        // Exhausting 100% of models on Groq exposes exact earliest recovery countdown
        registry.getModelsByProvider(HostingProvider.GROQ).forEach { m ->
            cooldownRegistry.recordModelCooldown(m.internalId, retryAfterSeconds = 25L, nowEpochMs = now)
        }
        val exhaustedPlan = router.buildRoutingPlan(
            classification = simpleClass,
            configuredProviders = setOf(HostingProvider.GROQ),
            healthMap = quota.healthSnapshots.value,
            collaborationEnabled = true,
            nowEpochMs = now
        )
        assertNull(exhaustedPlan.primaryModel)
        assertNotNull(exhaustedPlan.earliestRecoveryMs)
        assertTrue(exhaustedPlan.earliestRecoveryMs!! >= 25_000L)

        // Model retirement promotes best active replacement cleanly
        registry.markModelRetired("groq_llama_3_3_70b_versatile")
        val retiredModel = registry.getModelById("groq_llama_3_3_70b_versatile")!!
        val replacement = registry.findBestReplacementFor(
            retiredOrLimited = retiredModel,
            configuredProviders = configured
        )
        assertNotNull(replacement)
        assertFalse(replacement!!.isRetired)
    }

    @Test
    fun `response synthesizer detects numeric and polarity disagreements`() {
        val registry = ModelRegistry()
        val m1 = registry.getModelById("firebase_gemini_2_5_pro")!!
        val m2 = registry.getModelById("groq_llama_3_3_70b_versatile")!!

        val analysis = ResponseSynthesizer.analyzeDisagreements(
            listOf(
                ModelCandidateResponse(m1, "Yes, the value is 42.", 200L),
                ModelCandidateResponse(m2, "No, the value is 99.", 300L)
            )
        )
        assertTrue(analysis.hasPotentialDisagreement)
        assertTrue(analysis.notes.isNotEmpty())

        val prompt = ResponseSynthesizer.buildSynthesisPrompt(
            originalPrompt = "What is the answer?",
            classification = TaskClassifier.classify("What is the answer?"),
            candidates = listOf(
                ModelCandidateResponse(m1, "Yes, 42.", 200L),
                ModelCandidateResponse(m2, "No, 99.", 300L)
            ),
            disagreement = analysis
        )
        assertTrue(prompt.contains("DETECTED DIVERGENCE ALERTS"))
    }

    @Test
    fun `owner auth manager hashes verifies changes and wipes keys on reset`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_owner_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val store = SecureCredentialStore(prefs, PlainTestCipher())
        val auth = OwnerAuthManager(store)

        assertFalse(auth.isPasscodeConfigured())
        assertTrue(auth.setupPasscode("123").isFailure)
        assertTrue(auth.setupPasscode("secure99").isSuccess)
        assertTrue(auth.isPasscodeConfigured())
        assertTrue(auth.verifyPasscode("secure99"))
        assertFalse(auth.verifyPasscode("wrongpass"))

        store.saveApiKey(HostingProvider.GROQ, "gsk_test_123456")
        assertEquals("gsk_test_123456", store.getApiKey(HostingProvider.GROQ))

        assertTrue(auth.changePasscode("secure99", "newpass123").isSuccess)
        assertTrue(auth.verifyPasscode("newpass123"))

        auth.resetOwnerCredentialAndWipeKeys()
        assertFalse(auth.isPasscodeConfigured())
        assertNull(store.getApiKey(HostingProvider.GROQ))
    }
}

private val RoutingPlan.useEnsemble: Boolean
    get() = ensembleMode != "SINGLE_FAST_ROUTE"
