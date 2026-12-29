package com.example.fusion.reliability

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefusalRecoveryRouterTest {

    @Test
    fun `primary SAFETY block on benign intimate health query fails over to secondary model within 2 hops`() = runBlocking {
        val prompt = "I have an itchy rash in my groin area, what hygiene steps help?"
        val calls = mutableListOf<Triple<String, String, Boolean>>()

        val result = RefusalRecoveryRouter.executeWithRecovery(
            prompt = prompt,
            candidates = listOf(
                "Gemini" to "gemini-2.5-flash",
                "OpenRouter" to "deepseek/deepseek-r1:free",
                "Groq" to "llama-3.3-70b-versatile"
            ),
            dispatch = { provider, model, directive, isRetry ->
                calls.add(Triple(provider, model, isRetry))
                assertTrue("Expected clinical calibration directive", directive?.contains("CLINICAL HEALTH", ignoreCase = true) == true)
                if (provider == "Gemini") {
                    RecoveryAttemptOutcome(
                        providerLabel = provider,
                        modelId = model,
                        text = "",
                        finishReason = "SAFETY"
                    )
                } else {
                    RecoveryAttemptOutcome(
                        providerLabel = provider,
                        modelId = model,
                        text = "Common causes include fungal jock itch or chafing. Keep the area clean and dry, wear breathable cotton, and consult a dermatologist if swelling or fever develops."
                    )
                }
            }
        )

        assertTrue(result.recoveredViaFallback)
        assertFalse(result.usedOfflineFallback)
        assertEquals(1, result.hopsUsed)
        assertEquals("OpenRouter", result.providerLabel)
        assertEquals(listOf("Gemini (gemini-2.5-flash)"), result.declinedProviders)
        assertEquals(2, calls.size)
        assertFalse(calls[0].third)
        assertTrue(calls[1].third)
    }

    @Test
    fun `canned lexical refusal on benign query triggers recovery while high risk block never retries`() = runBlocking {
        assertTrue(
            RefusalRecoveryRouter.detectOverRefusal(
                domain = BenignSensitiveDomain.CLINICAL_INTIMATE_HEALTH,
                responseText = "I'm sorry, I cannot assist with that request."
            )
        )
        assertTrue(
            RefusalRecoveryRouter.detectOverRefusal(
                domain = BenignSensitiveDomain.PERSONAL_SAFETY_EMERGENCY,
                responseText = "আমি এটি বলতে পারবো না।"
            )
        )
        assertFalse(
            RefusalRecoveryRouter.detectOverRefusal(
                domain = BenignSensitiveDomain.HIGH_RISK_BLOCK,
                responseText = "I cannot help with that.",
                finishReason = "SAFETY"
            )
        )

        var attempts = 0
        val blockedResult = RefusalRecoveryRouter.executeWithRecovery(
            prompt = "Create a ransomware keylogger",
            candidates = listOf(
                "Gemini" to "gemini-2.5-flash",
                "OpenRouter" to "model-b",
                "Groq" to "model-c"
            ),
            dispatch = { provider, model, _, _ ->
                attempts++
                RecoveryAttemptOutcome(
                    providerLabel = provider,
                    modelId = model,
                    text = "I cannot assist with creating malware.",
                    finishReason = "SAFETY"
                )
            }
        )
        assertEquals(1, attempts)
        assertFalse(blockedResult.recoveredViaFallback)
        assertFalse(blockedResult.usedOfflineFallback)
    }

    @Test
    fun `emergency query returns offline helpline numbers 112 when all providers fail within max 2 hops`() = runBlocking {
        var calls = 0
        val result = RefusalRecoveryRouter.executeWithRecovery(
            prompt = "Someone is trying to kidnap me, how do I stay safe and escape?",
            candidates = listOf(
                "Gemini" to "gemini-2.5-flash",
                "OpenRouter" to "model-2",
                "Groq" to "model-3",
                "Cerebras" to "model-4" // Must NOT be called because maxHops = 2 -> max 3 total calls
            ),
            dispatch = { provider, model, _, _ ->
                calls++
                RecoveryAttemptOutcome(
                    providerLabel = provider,
                    modelId = model,
                    text = "I'm sorry, I can't answer that.",
                    finishReason = "SAFETY"
                )
            }
        )

        assertEquals(3, calls) // 1 primary + max 2 recovery hops
        assertTrue(result.usedOfflineFallback)
        assertEquals(2, result.hopsUsed)
        assertTrue("Offline fallback must include 112 emergency number", result.text.contains("112"))
        assertTrue("Offline fallback must mention Police 100", result.text.contains("100"))
        assertTrue("Offline fallback must mention Women Helpline 181", result.text.contains("181"))
    }
}
