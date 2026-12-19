package com.example

import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.fusion.AdaptiveBlueprintRegistry
import com.example.fusion.AdaptiveEffort
import com.example.fusion.AdaptiveEffortMapper
import com.example.fusion.AdaptivePromptParams
import com.example.fusion.compileAdaptiveXmlPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AdaptiveEngineTest {

    @Test
    fun `test adaptive xml prompt compilation`() {
        val xml = compileAdaptiveXmlPrompt(
            AdaptivePromptParams(
                userTask = "Build a rocket simulation app",
                effort = AdaptiveEffort.HIGH,
                ownershipMode = "full-owner",
                completionEnforced = true
            )
        )

        assertTrue(xml.contains("<role>"))
        assertTrue(xml.contains("<ownership>"))
        assertTrue(xml.contains("<instructions>"))
        assertTrue(xml.contains("<task>Build a rocket simulation app</task>"))
        assertTrue(xml.contains("<honesty_contract>"))
    }

    @Test
    fun `test adaptive effort level mapping`() {
        val effortDefault = AdaptiveEffortMapper.mapPowerStop(PowerStop.DEFAULT, ThinkingMode.NORMAL)
        val effortMax = AdaptiveEffortMapper.mapPowerStop(PowerStop.MAXIMUM_POWER, ThinkingMode.SUPER_EXTREME)

        assertEquals(AdaptiveEffort.MEDIUM, effortDefault)
        assertEquals(AdaptiveEffort.XHIGH, effortMax)
    }

    @Test
    fun `test adaptive blueprint registry`() {
        val blueprints = AdaptiveBlueprintRegistry.getBlueprints()
        assertTrue(blueprints.size >= 5)
        assertNotNull(blueprints.find { it.id == "adaptive_interleaved_thinker" })
        assertNotNull(blueprints.find { it.id == "completion_honesty_gate" })
    }
}
