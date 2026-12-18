package com.example

import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.fusion.Fable52EffortMapper
import com.example.fusion.FableBlueprintRegistry
import com.example.fusion.FableEffort
import com.example.fusion.FablePromptParams
import com.example.fusion.compileFableXmlPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Fable52EngineTest {

    @Test
    fun `test fable xml prompt compilation`() {
        val xml = compileFableXmlPrompt(
            FablePromptParams(
                userTask = "Build a rocket simulation app",
                effort = FableEffort.HIGH,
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
    fun `test effort level mapping`() {
        val effortDefault = Fable52EffortMapper.mapPowerStop(PowerStop.DEFAULT, ThinkingMode.NORMAL)
        val effortMax = Fable52EffortMapper.mapPowerStop(PowerStop.MAXIMUM_POWER, ThinkingMode.SUPER_EXTREME)

        assertEquals(FableEffort.MEDIUM, effortDefault)
        assertEquals(FableEffort.XHIGH, effortMax)
    }

    @Test
    fun `test fable blueprint registry`() {
        val blueprints = FableBlueprintRegistry.getBlueprints()
        assertTrue(blueprints.size >= 5)
        assertNotNull(blueprints.find { it.id == "adaptive_interleaved_thinker" })
        assertNotNull(blueprints.find { it.id == "completion_honesty_gate" })
    }
}
