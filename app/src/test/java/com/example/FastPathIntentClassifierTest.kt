package com.example

import com.example.data.models.TaskCategory
import com.example.models.ClassificationResult
import com.example.models.TaskComplexity
import com.example.orchestration.ExecutionMode
import com.example.orchestration.FastPathIntentClassifier
import com.example.orchestration.TaskClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FastPathIntentClassifierTest {

    @Test
    fun `detects multilingual inline image requests across English Bengali Banglish Hindi Hinglish`() {
        val imagePrompts = listOf(
            "generate an image of a bioluminescent lotus at midnight",
            "draw a cyberpunk samurai portrait in rain",
            "ekta cyberpunk shohore er chobi baniye dao",
            "আমার জন্য একটি সুন্দর সূর্যাস্তের ছবি বানাও",
            "ek Sundar mountain sunset ki tasveer banao"
        )
        imagePrompts.forEach { prompt ->
            val cls = TaskClassifier.classify(prompt)
            val mode = FastPathIntentClassifier.classify(prompt, cls)
            assertEquals("Expected INLINE_IMAGE_GEN for: $prompt", ExecutionMode.INLINE_IMAGE_GEN, mode)
        }
    }

    @Test
    fun `detects multilingual inline video requests and follow-up animate triggers`() {
        val videoPrompts = listOf(
            "generate a video of waves crashing on obsidian cliffs",
            "animate that glowing lotus scene into a short reel",
            "ekta futuristic dragon er video baniye dao",
            "আমার গল্পের জন্য একটা ছোট ভিডিও তৈরি করো"
        )
        videoPrompts.forEach { prompt ->
            val cls = TaskClassifier.classify(prompt)
            val mode = FastPathIntentClassifier.classify(prompt, cls)
            assertEquals("Expected INLINE_VIDEO_GEN for: $prompt", ExecutionMode.INLINE_VIDEO_GEN, mode)
        }
    }

    @Test
    fun `detects hybrid text plus media without dropping either modality`() {
        val prompt = "Write a short poem about monsoon rain and generate an illustration of glowing street lanterns"
        val cls = TaskClassifier.classify(prompt)
        val mode = FastPathIntentClassifier.classify(prompt, cls)
        assertEquals(ExecutionMode.HYBRID_TEXT_PLUS_MEDIA, mode)
    }

    @Test
    fun `never triggers inline media for prompt-writing tutorials explanations or app builds`() {
        val midjourneyPrompt = "write a midjourney prompt to generate a futuristic neon skyline"
        val explainPrompt = "explain how diffusion video generation algorithms work"
        val webAppPrompt = "build a video player web app in html5 with playlist"

        val mjMode = FastPathIntentClassifier.classify(midjourneyPrompt, TaskClassifier.classify(midjourneyPrompt))
        val expMode = FastPathIntentClassifier.classify(explainPrompt, TaskClassifier.classify(explainPrompt))
        val appMode = FastPathIntentClassifier.classify(webAppPrompt, TaskClassifier.classify(webAppPrompt))

        assertNotEquals(ExecutionMode.INLINE_IMAGE_GEN, mjMode)
        assertNotEquals(ExecutionMode.INLINE_VIDEO_GEN, mjMode)
        assertNotEquals(ExecutionMode.INLINE_VIDEO_GEN, expMode)
        assertEquals(ExecutionMode.BUILD_MODE, appMode)
    }

    @Test
    fun `buildContextualMediaPrompt grounds referential follow-up requests in recent user turn`() {
        val history = listOf(
            "user" to "hi",
            "assistant" to "Hello! How can I help?",
            "user" to "generate an image of a golden mechanical owl perched on marble ruins",
            "assistant" to "Generated image..."
        )
        val expanded = FastPathIntentClassifier.buildContextualMediaPrompt(
            userPrompt = "make that into a video",
            recentMessages = history
        )
        assertTrue(expanded.contains("golden mechanical owl", ignoreCase = true))
        assertTrue(expanded.contains("make that into a video", ignoreCase = true))
    }

    @Test
    fun `casual greetings remain FAST_CHAT`() {
        val greeting = ClassificationResult(
            category = TaskCategory.GENERAL_CHAT,
            complexity = TaskComplexity.SIMPLE,
            requiresVision = false,
            detectedLanguageHint = null,
            confidenceReason = "Greeting",
            isCasualGreeting = true
        )
        assertEquals(ExecutionMode.FAST_CHAT, FastPathIntentClassifier.classify("hi there", greeting))
    }

    @Test
    fun `isMediaFollowUpReference rejects fresh prompts and matches multilingual follow-ups`() {
        val freshPrompts = listOf(
            "generate a snowy mountain",
            "create a cyberpunk city wallpaper",
            "draw a peaceful river valley at dawn"
        )
        freshPrompts.forEach { prompt ->
            assertFalse(
                "Expected false for fresh prompt: $prompt",
                FastPathIntentClassifier.isMediaFollowUpReference(prompt)
            )
        }

        val followUpPrompts = listOf(
            "এটার একটা ভিডিও বানাও",
            "change the background of this image",
            "animate this",
            "remix that photo",
            "একই ছবির রং বদলে দাও",
            "इस फोटो का बैकग्राउंड बदल दो",
            "etar ekta video banao"
        )
        followUpPrompts.forEach { prompt ->
            assertTrue(
                "Expected true for follow-up prompt: $prompt",
                FastPathIntentClassifier.isMediaFollowUpReference(prompt)
            )
        }
    }
}
