package com.example

import com.example.ui.components.LiveVoiceModeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVoiceModeTest {

    @Test
    fun `BidiGenerateContent uses gemini-live-1 and not deprecated gemini-live-duplex-1`() {
        assertEquals("models/gemini-live-1", LiveVoiceModeConfig.GEMINI_LIVE_MODEL)
        assertFalse(LiveVoiceModeConfig.GEMINI_LIVE_MODEL.contains("gemini-live-duplex-1"))
        assertTrue(LiveVoiceModeConfig.GEMINI_LIVE_WS_URL.endsWith("BidiGenerateContent"))
    }
}
