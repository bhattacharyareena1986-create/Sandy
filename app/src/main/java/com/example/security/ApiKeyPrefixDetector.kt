package com.example.security

import com.example.models.HostingProvider

/**
 * Pure deterministic prefix detector for routing any pasted API key directly to the
 * matching [HostingProvider] without manual dropdown hunting.
 */
object ApiKeyPrefixDetector {

    private const val MIN_GEMINI_KEY_LENGTH = 30

    /**
     * Trims whitespace/newlines and classifies the key by its official provider prefix.
     * Returns `null` if the prefix is unknown or malformed.
     */
    fun detectProvider(rawKey: String): HostingProvider? {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith("AIza") && trimmed.length >= MIN_GEMINI_KEY_LENGTH ->
                HostingProvider.GEMINI_PLATFORM_DIRECT
            trimmed.startsWith("gsk_") ->
                HostingProvider.GROQ
            trimmed.startsWith("sk-or-") ->
                HostingProvider.OPENROUTER_FREE
            trimmed.startsWith("nvapi-") ->
                HostingProvider.NVIDIA_NIM
            else -> null
        }
    }

    /**
     * Short friendly provider label for live detection badges.
     */
    fun friendlyLabel(provider: HostingProvider): String = when (provider) {
        HostingProvider.GEMINI_PLATFORM_DIRECT,
        HostingProvider.FIREBASE_AI_LOGIC -> "Google Gemini"
        HostingProvider.GROQ -> "GroqCloud"
        HostingProvider.OPENROUTER_FREE -> "OpenRouter"
        HostingProvider.NVIDIA_NIM -> "NVIDIA NIM"
        HostingProvider.MISTRAL_DIRECT -> "Mistral AI"
        HostingProvider.CEREBRAS -> "Cerebras"
        HostingProvider.OPENAI_DIRECT -> "OpenAI"
        HostingProvider.ANTHROPIC_DIRECT -> "Anthropic"
        else -> provider.displayName
    }
}
