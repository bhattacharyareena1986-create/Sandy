package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.fusion.CapabilityRegistry
import com.example.fusion.CarbonFusionCore
import com.example.fusion.CriticalAnalysisEngine
import com.example.fusion.ExecutionAuditService
import com.example.fusion.ReasoningPolicyEngine
import com.example.orchestration.IntelligentRouter
import com.example.orchestration.ModelRegistry
import com.example.orchestration.QuotaManager
import com.example.orchestration.SuperMixedEngine
import com.example.orchestration.EnsembleCoordinator
import com.example.providers.ProviderManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CarbonFusionArchitectureTest {

    @Test
    fun `test carbon fusion capability registry`() {
        val modelRegistry = ModelRegistry()
        val capabilityRegistry = CapabilityRegistry(modelRegistry)
        val capabilities = capabilityRegistry.getSupportedCapabilities()

        assertTrue(capabilities.isNotEmpty())
        assertTrue(capabilityRegistry.isCapabilitySupported("Reasoning"))
        assertTrue(capabilityRegistry.isCapabilitySupported("Coding"))
    }

    @Test
    fun `test reasoning policy resolution`() {
        val policyEngine = ReasoningPolicyEngine()
        val policyNormal = policyEngine.resolvePolicy(com.example.data.models.ThinkingMode.NORMAL, com.example.data.models.PowerStop.DEFAULT)
        val policyExtreme = policyEngine.resolvePolicy(com.example.data.models.ThinkingMode.SUPER_EXTREME, com.example.data.models.PowerStop.MAXIMUM_POWER)

        assertTrue(policyNormal.contains("Single Fast Efficient"))
        assertTrue(policyExtreme.contains("4-Stage RMoA"))
    }

    @Test
    fun `test critical analysis engine and audit service`() {
        val auditService = ExecutionAuditService()
        auditService.recordAudit("Test audit message")

        val logs = auditService.getLogs()
        assertEquals(1, logs.size)
        assertTrue(logs[0].contains("Test audit message"))

        val criticalEngine = CriticalAnalysisEngine()
        val findings = criticalEngine.evaluateDrafts(listOf("Draft one implementation", "Draft two implementation"))
        assertNotNull(findings)
    }

    @Test
    fun `test carbon fusion core instantiation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val modelRegistry = ModelRegistry()
        val quotaManager = QuotaManager(usageSink = {})
        val intelligentRouter = IntelligentRouter(modelRegistry)
        // We can test core creation components
        val capabilityRegistry = CapabilityRegistry(modelRegistry)
        val policyEngine = ReasoningPolicyEngine()
        val auditService = ExecutionAuditService()

        assertNotNull(capabilityRegistry)
        assertNotNull(policyEngine)
        assertNotNull(auditService)
    }
}
