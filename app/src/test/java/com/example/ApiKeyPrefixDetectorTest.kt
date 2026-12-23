package com.example

import com.example.models.HostingProvider
import com.example.security.ApiKeyPrefixDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiKeyPrefixDetectorTest {

    @Test
    fun `detectProvider routes Gemini AIza key when length is at least 30`() {
        val validGemini = "AIzaSyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6"
        assertEquals(HostingProvider.GEMINI_PLATFORM_DIRECT, ApiKeyPrefixDetector.detectProvider(validGemini))
        assertEquals(HostingProvider.GEMINI_PLATFORM_DIRECT, ApiKeyPrefixDetector.detectProvider("  \n$validGemini\t\n "))
        assertNull(ApiKeyPrefixDetector.detectProvider("AIzaTooShort123"))
    }

    @Test
    fun `detectProvider routes Groq OpenRouter and Nvidia keys accurately`() {
        assertEquals(HostingProvider.GROQ, ApiKeyPrefixDetector.detectProvider("gsk_testGroqKey1234567890"))
        assertEquals(HostingProvider.GROQ, ApiKeyPrefixDetector.detectProvider("\n  gsk_trimmedKey  \n"))
        assertEquals(HostingProvider.OPENROUTER_FREE, ApiKeyPrefixDetector.detectProvider("sk-or-v1-testOpenRouterKey12345"))
        assertEquals(HostingProvider.NVIDIA_NIM, ApiKeyPrefixDetector.detectProvider("nvapi-testNvidiaNimKey12345"))
    }

    @Test
    fun `detectProvider returns null for unknown blank or malformed prefixes`() {
        assertNull(ApiKeyPrefixDetector.detectProvider(""))
        assertNull(ApiKeyPrefixDetector.detectProvider("   \n\t  "))
        assertNull(ApiKeyPrefixDetector.detectProvider("sk-proj-unknownOpenAiKey123"))
        assertNull(ApiKeyPrefixDetector.detectProvider("random_gibberish_string"))
        assertNull(ApiKeyPrefixDetector.detectProvider("AIz_wrong_prefix_12345678901234567890"))
    }

    @Test
    fun `friendlyLabel maps detected providers cleanly`() {
        assertEquals("Google Gemini", ApiKeyPrefixDetector.friendlyLabel(HostingProvider.GEMINI_PLATFORM_DIRECT))
        assertEquals("GroqCloud", ApiKeyPrefixDetector.friendlyLabel(HostingProvider.GROQ))
        assertEquals("OpenRouter", ApiKeyPrefixDetector.friendlyLabel(HostingProvider.OPENROUTER_FREE))
        assertEquals("NVIDIA NIM", ApiKeyPrefixDetector.friendlyLabel(HostingProvider.NVIDIA_NIM))
    }
}
