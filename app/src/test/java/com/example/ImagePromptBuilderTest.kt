package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.media.ImageStylePreset
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAestheticGenre
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.LuminaSuperMixedFusionDirector
import com.example.multimodal.image.VisualPromptArchitect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.URLDecoder

@RunWith(RobolectricTestRunner::class)
class ImagePromptBuilderTest {

    @Test
    fun `auto exact prompt style is default first option with blank suffix`() {
        assertEquals(ImageStylePreset.AUTO, ImageStylePreset.entries.first())
        assertEquals("Auto (Exact Prompt)", ImageStylePreset.AUTO.label)
        assertEquals("", ImageStylePreset.AUTO.promptSuffix)
    }

    @Test
    fun `auto mode does not inject 3d animation or pixar or unreal boilerplate`() {
        val rawPrompt = "A quiet rain-soaked 3d streetlamp in old Kolkata with reflections on wet cobblestones"

        assertTrue(LuminaSuperMixedFusionDirector.isAutoExactMode(null))
        assertTrue(LuminaSuperMixedFusionDirector.isAutoExactMode(""))
        assertTrue(LuminaSuperMixedFusionDirector.isAutoExactMode("Auto (Exact Prompt)"))
        assertNull(
            LuminaSuperMixedFusionDirector.resolveExplicitStyleHint(
                "Auto (Exact Prompt)",
                LuminaAestheticGenre.THREE_D_ANIMATION
            )
        )

        val enriched = LuminaSuperMixedFusionDirector.buildEnrichedPrompt(
            baseMasterPrompt = rawPrompt,
            rawPrompt = rawPrompt,
            styleHint = "Auto (Exact Prompt)",
            genre = LuminaAestheticGenre.THREE_D_ANIMATION
        )
        assertEquals(rawPrompt, enriched)
        assertFalse(enriched.contains("[3D Animation]"))
        assertFalse(enriched.contains("Pixar", ignoreCase = true))
        assertFalse(enriched.contains("Unreal Engine 5", ignoreCase = true))

        val context: Context = ApplicationProvider.getApplicationContext()
        val blueprint = VisualPromptArchitect(context).buildDeterministicFallback(
            cleanPrompt = rawPrompt,
            styleHint = null,
            aspectRatioLabel = "16:9",
            hasReferenceImage = false
        )
        assertEquals(rawPrompt, blueprint.masterPromptEn)
    }

    @Test
    fun `explicit 3d animation style injects style lock tokens when user selects it`() {
        val rawPrompt = "Cute red robot waving on a desk"
        val enriched = LuminaSuperMixedFusionDirector.buildEnrichedPrompt(
            baseMasterPrompt = rawPrompt,
            rawPrompt = rawPrompt,
            styleHint = ImageStylePreset.THREE_D.label,
            genre = LuminaAestheticGenre.THREE_D_ANIMATION
        )
        assertTrue(enriched.contains("Pixar", ignoreCase = true))
        assertTrue(enriched.contains("Unreal Engine 5", ignoreCase = true))
    }

    @Test
    fun `pollinations url preserves up to 1800 chars and includes flux nologo and enhance false flags`() {
        val longPrompt = "A".repeat(1_050) + " END_MARKER " + "B".repeat(900)
        val url = ImageProviderRouter.buildPollinationsUrl(longPrompt, LuminaAspectSpec.LANDSCAPE)

        assertTrue(url.contains("model=flux"))
        assertTrue(url.contains("nologo=true"))
        assertTrue(url.contains("enhance=false"))
        assertFalse(url.contains("enhance=true"))

        val encodedPart = url.substringAfter("/prompt/").substringBefore("?")
        val decodedPrompt = URLDecoder.decode(encodedPart, "UTF-8")
        assertEquals(1_800, decodedPrompt.length)
        assertTrue("Prompt truncated before 1800 chars!", decodedPrompt.contains("END_MARKER"))
    }
}
