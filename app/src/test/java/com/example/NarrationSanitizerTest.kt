package com.example

import com.example.multimodal.video.NarrationSanitizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationSanitizerTest {

    @Test
    fun `sanitizeForSpeech strips scene tags chapter labels directions and markdown`() {
        val raw = """
            ## [SCENE 1 — OPENING]
            Ch.1 • Golden Dawn — **OPENING ESTABLISHING SHOT**
            [SCENE 2 — VISUAL & AUDIO DIRECTION]
            A serene mountain valley awakens as warm sunlight spills across the mist.
            *Resolution & Outro*
        """.trimIndent()

        val cleaned = NarrationSanitizer.sanitizeForSpeech(raw)

        assertFalse(cleaned.contains("[SCENE"))
        assertFalse(cleaned.contains("OPENING"))
        assertFalse(cleaned.contains("VISUAL & AUDIO DIRECTION"))
        assertFalse(cleaned.contains("Ch.1"))
        assertFalse(cleaned.contains("Resolution & Outro"))
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("##"))
        assertTrue(cleaned.contains("Golden Dawn"))
        assertTrue(cleaned.contains("serene mountain valley awakens"))
    }

    @Test
    fun `sanitizeForSubtitle trims at word boundary and removes formatting tokens`() {
        val raw = "**Scene 3/5** • A lone explorer crosses the glowing canyon bridge under twilight skies and distant stars while soft wind carries echoes."
        val sub = NarrationSanitizer.sanitizeForSubtitle(raw, maxChars = 72)

        assertFalse(sub.contains("Scene 3"))
        assertFalse(sub.contains("**"))
        assertFalse(sub.contains("•"))
        assertTrue(sub.length <= 72)
        assertTrue(sub.startsWith("A lone explorer"))
    }
}
