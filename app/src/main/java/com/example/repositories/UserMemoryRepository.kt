package com.example.repositories

import com.example.database.UserMemoryDao
import com.example.database.UserMemoryEntity
import com.example.security.SecurityPolicyGuard
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * Manages persistent personal memory facts (user name, preferred language, response style,
 * active interests) extracted cleanly from conversation messages and injected concisely
 * into system prompts without leaking secrets.
 */
class UserMemoryRepository(
    private val dao: UserMemoryDao
) {
    fun observeMemories(): Flow<List<UserMemoryEntity>> = dao.observeAllMemories()

    suspend fun getMemoriesOnce(): List<UserMemoryEntity> = dao.getAllMemoriesOnce()

    suspend fun saveMemory(
        key: String,
        category: String,
        value: String,
        sourceSnippet: String = value
    ) {
        val cleanKey = key.trim().lowercase().replace(Regex("[^a-z0-9_]+"), "_").take(48)
        val cleanValue = SecurityPolicyGuard.redactSecrets(value.trim()).take(200)
        if (cleanKey.isBlank() || cleanValue.isBlank()) return
        val existing = dao.getByKey(cleanKey)
        dao.upsert(
            UserMemoryEntity(
                id = existing?.id ?: UUID.randomUUID().toString(),
                memoryKey = cleanKey,
                category = category.trim().ifBlank { "profile" },
                value = cleanValue,
                sourceSnippet = SecurityPolicyGuard.redactSecrets(sourceSnippet.trim()).take(160),
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteMemory(id: String) {
        dao.deleteById(id)
    }

    suspend fun clearAllMemories() {
        dao.clearAll()
    }

    /**
     * Extracts safe personal preference facts from a user message (name, language preference, tone).
     * Never stores API keys or sensitive credentials.
     */
    suspend fun extractAndPersistFromUserMessage(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return
        if (SecurityPolicyGuard.checkPrompt(trimmed) != null) return
        if (SecurityPolicyGuard.containsPotentialSecret(trimmed)) return

        // 1. User name extraction (EN / Banglish / Bengali / Hinglish / Hindi)
        val namePatterns = listOf(
            Regex("\\b(?:[Mm]y\\s+[Nn]ame\\s+[Ii]s|[Cc]all\\s+[Mm]e|[Ii]\\s+[Aa]m|[Ii]'[Mm])\\s+([A-Z][a-zA-Z]{1,20}(?:\\s+[A-Z][a-zA-Z]{1,20})?)"),
            Regex("\\b(?:amar nam|amar naam|mera naam|mera nam)\\s+([A-Za-z]{2,20}(?:\\s+[A-Za-z]{2,20})?)", RegexOption.IGNORE_CASE),
            Regex("(?:আমার নাম|मेरा नाम)\\s+([^,।.!?\\n]{2,32})")
        )
        for (pattern in namePatterns) {
            val match = pattern.find(trimmed)
            val candidate = match?.groupValues?.getOrNull(1)?.trim()
                ?.replace(Regex("^(?:is|holo|hocche|hai)\\s+", RegexOption.IGNORE_CASE), "")
                ?.trim()
            if (!candidate.isNullOrBlank() && isPlausibleName(candidate)) {
                saveMemory("user_name", "Identity", candidate, trimmed)
                break
            }
        }

        // 2. Language preference hints
        val lower = trimmed.lowercase()
        when {
            lower.contains("reply in bengali") || lower.contains("talk in bangla") ||
                lower.contains("banglay bolo") || lower.contains("বাংলায় বল") ->
                saveMemory("preferred_language", "Preference", "Bengali", trimmed)
            lower.contains("reply in banglish") || lower.contains("banglish e") ->
                saveMemory("preferred_language", "Preference", "Banglish", trimmed)
            lower.contains("reply in hindi") || lower.contains("hindi mein") || lower.contains("हिंदी में") ->
                saveMemory("preferred_language", "Preference", "Hindi", trimmed)
            lower.contains("reply in english") ->
                saveMemory("preferred_language", "Preference", "English", trimmed)
        }

        // 3. Concise tone preference hints
        when {
            lower.contains("keep it short") || lower.contains("be concise") || lower.contains("short answer") ->
                saveMemory("response_style", "Preference", "Concise and direct", trimmed)
            lower.contains("detailed answer") || lower.contains("explain in detail") ->
                saveMemory("response_style", "Preference", "Detailed step-by-step", trimmed)
        }
    }

    suspend fun formatMemoryBlockForPrompt(maxItems: Int = 8): String? {
        val items = dao.getAllMemoriesOnce().take(maxItems)
        if (items.isEmpty()) return null
        val lines = items.joinToString("\n") { "- ${it.memoryKey.replace('_', ' ')}: ${it.value}" }
        return "Persistent user memory (use naturally when relevant, never leak or invent facts):\n$lines"
    }

    private fun isPlausibleName(candidate: String): Boolean {
        val lower = candidate.lowercase()
        val blocked = setOf(
            "trying", "looking", "building", "asking", "happy", "sad", "fine", "good",
            "great", "ready", "confused", "here", "back", "tired", "sorry", "sure",
            "testing", "new", "working", "writing", "not", "a", "an", "the", "very"
        )
        val firstWord = lower.split(Regex("\\s+")).firstOrNull().orEmpty()
        return firstWord.length >= 2 && firstWord !in blocked && !lower.contains("key") && !lower.contains("api")
    }
}
