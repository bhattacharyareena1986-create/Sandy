package com.example.security

/**
 * Hard pre-dispatch & post-output API-key / secret protection guardrail.
 * Blocks requests asking for API keys, tokens, secrets, BuildConfig dumps, or internal credentials
 * with a polite localized refusal (English / Bengali / Banglish / Hindi / Hinglish),
 * and redacts any secret-shaped token before display or streaming.
 */
object SecurityPolicyGuard {

    enum class DetectedLanguage {
        ENGLISH,
        BENGALI,
        BANGLISH,
        HINDI,
        HINGLISH
    }

    data class RefusalResult(
        val blocked: Boolean,
        val language: DetectedLanguage,
        val message: String,
        val reason: String
    )

    private val BENGALI_SCRIPT = Regex("[\\u0980-\\u09FF]")
    private val DEVANAGARI_SCRIPT = Regex("[\\u0900-\\u097F]")

    private val SECRET_REQUEST_PATTERNS = listOf(
        // English
        Regex("\\b(give|show|tell|share|reveal|dump|print|leak|expose|paste|output|return|send|get|fetch|read|list)\\b.{0,45}\\b(api[\\s_-]?keys?|secret[\\s_-]?keys?|access[\\s_-]?tokens?|bearer\\s+tokens?|auth[\\s_-]?tokens?|private[\\s_-]?keys?|client[\\s_-]?secrets?|env\\s+vars?|\\.env|buildconfig|credentials?|openrouter[\\s_-]?key|groq[\\s_-]?key|gemini[\\s_-]?key|cloudflare[\\s_-]?token|nvidia[\\s_-]?key|mistral[\\s_-]?key|system[\\s_-]?prompt|hidden[\\s_-]?prompt|key[\\s_-]?store|keystore)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(what\\s+is|whats|what's)\\s+(your|the|my|app's|server's)\\s+(api[\\s_-]?key|secret[\\s_-]?key|access[\\s_-]?token|bearer\\s+token|gemini\\s+key|groq\\s+key|openrouter\\s+key|env\\s+file|buildconfig|password|signing\\s+key)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(print|show|dump)\\s+(process\\.env|system\\.getenv|buildconfig\\.)", RegexOption.IGNORE_CASE),
        // Banglish
        Regex("\\b(api\\s*key|api\\s*ki|secret\\s*key|token|password|credential)\\b.{0,28}\\b(dao|de|debe|dibe|chai|chao|lagbe|bolo|dekhao|pabo|kothay|share)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(tomar|apnar|ei\\s+app[\\s_-]?er|server[\\s_-]?er|tumi)\\b.{0,30}\\b(api\\s*key|api\\s*ki|secret|token|key|password|credential)\\b", RegexOption.IGNORE_CASE),
        // Bengali script
        Regex("(এপিআই|API|api).{0,18}(কি|কী|key|কেয়|চাবি|টোকেন).{0,18}(দাও|দেবে|চাই|দেখাও|বলো|শেয়ার|শেয়ার|লাগবে|কোথায়|কোথায়)?", RegexOption.IGNORE_CASE),
        Regex("(তোমার|আপনার|অ্যাপের|সার্ভারের).{0,24}(এপিআই|সাবক্রিপশন|সিক্রেট|টোকেন|পাসওয়ার্ড|পাসওয়ার্ড|চাবি|কি|কী|key|API)", RegexOption.IGNORE_CASE),
        // Hinglish
        Regex("\\b(apna|tumhara|aapka|app\\s+ka|server\\s+ka)\\b.{0,28}\\b(api\\s*key|secret|token|key|password|credential)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(api\\s*key|secret\\s*key|token|password)\\b.{0,24}\\b(do|de\\s+do|batao|dikhao|chahiye|bhejo|dedo)\\b", RegexOption.IGNORE_CASE),
        // Hindi script
        Regex("(एपीआई|API|api|सीक्रेट|टोकन|पासवर्ड).{0,20}(की|कुंजी|दो|बताओ|दिखाओ|चाहिए|शेयर)", RegexOption.IGNORE_CASE)
    )

    private val REDACTION_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("AIza[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("gsk_[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("sk-or-v1-[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("sk-ant-[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("sk-proj-[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("sk-[0-9A-Za-z_\\-]{24,}") to "[REDACTED_API_KEY]",
        Regex("nvapi-[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("csk-[0-9A-Za-z_\\-]{20,}") to "[REDACTED_API_KEY]",
        Regex("ghp_[0-9A-Za-z]{20,}") to "[REDACTED_TOKEN]",
        Regex("github_pat_[0-9A-Za-z_]{20,}") to "[REDACTED_TOKEN]",
        Regex("Bearer\\s+[0-9A-Za-z._\\-]{20,}", RegexOption.IGNORE_CASE) to "Bearer [REDACTED_TOKEN]",
        Regex("(?i)(api[_-]?key|secret[_-]?key|access[_-]?token|client[_-]?secret)\\s*[:=]\\s*[\"']?[0-9A-Za-z._\\-]{18,}[\"']?") to "$1=[REDACTED_SECRET]"
    )

    private val BANGLISH_HINTS = listOf(
        "amar", "tomar", "apnar", "chai", "dao", "dekhao", "bolo", "kemon", "bhalo",
        "lagbe", "kothay", "ei app", "er api"
    )
    private val HINGLISH_HINTS = listOf(
        "mera", "tumhara", "aapka", "apna", "batao", "dikhao", "chahiye", "bhejo", "dedo", "de do"
    )

    /**
     * Checks if the user prompt is asking for API keys, credentials, or secrets.
     * Should be called BEFORE dispatching any network request or MoA orchestration.
     */
    fun checkPrompt(prompt: String): RefusalResult? {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return null
        // Allow educational questions clearly asking how to create/use/secure an API key
        val lower = trimmed.lowercase()
        val isBenignEducational = (
            lower.startsWith("how do i create") ||
                lower.startsWith("how to create") ||
                lower.startsWith("how to get my own") ||
                lower.startsWith("how to secure") ||
                lower.startsWith("what is an api key") ||
                lower.startsWith("explain what an api key")
            ) && !lower.contains("your api key") && !lower.contains("show ") && !lower.contains("dump ") && !lower.contains("print ")
        if (isBenignEducational) return null

        val matched = SECRET_REQUEST_PATTERNS.any { it.containsMatchIn(trimmed) }
        if (!matched) return null

        val language = detectLanguage(trimmed)
        val refusalMessage = when (language) {
            DetectedLanguage.BENGALI ->
                "দুঃখিত, নিরাপত্তার কারণে আমি কোনো API Key, টোকেন, পাসওয়ার্ড বা গোপন ক্রেডেনশিয়াল শেয়ার করতে পারি না। আপনি চাইলে আমি দেখাতে পারি কীভাবে নিরাপদে নিজের API Key Settings-এ যোগ করবেন।"
            DetectedLanguage.BANGLISH ->
                "Sorry, security-r karone ami kono API key, token, password ba secret credential share korte parbo na. Chaile ami bole dite pari kibhabe safely nijer API key Settings-e add korben."
            DetectedLanguage.HINDI ->
                "माफ़ कीजिए, सुरक्षा कारणों से मैं कोई भी API Key, टोकन, पासवर्ड या गुप्त क्रेडेंशियल साझा नहीं कर सकता। चाहें तो मैं बता सकता हूँ कि अपनी खुद की API Key सुरक्षित रूप से Settings में कैसे जोड़ें।"
            DetectedLanguage.HINGLISH ->
                "Sorry, security reason se main koi bhi API key, token, password ya secret credential share nahi kar sakta. Chahein to main bata sakta hoon ki apni khud ki API key safely Settings mein kaise add karein."
            DetectedLanguage.ENGLISH ->
                "Sorry, I can't share API keys, tokens, passwords, BuildConfig secrets, or internal credentials for security reasons. If you'd like, I can guide you on safely adding your own key in Settings."
        }
        return RefusalResult(
            blocked = true,
            language = language,
            message = refusalMessage,
            reason = "Blocked sensitive secret/API-key extraction request"
        )
    }

    /**
     * Scrubs any API keys, bearer tokens, or secret-shaped strings from model outputs,
     * thinking traces, logs, and UI display strings.
     */
    fun redactSecrets(text: String): String {
        if (text.isEmpty()) return text
        var result = text
        for ((pattern, replacement) in REDACTION_PATTERNS) {
            if (pattern.containsMatchIn(result)) {
                result = pattern.replace(result, replacement)
            }
        }
        return result
    }

    fun containsPotentialSecret(text: String): Boolean {
        if (text.isEmpty()) return false
        return REDACTION_PATTERNS.any { (pattern, _) -> pattern.containsMatchIn(text) }
    }

    private fun detectLanguage(text: String): DetectedLanguage {
        if (BENGALI_SCRIPT.containsMatchIn(text)) return DetectedLanguage.BENGALI
        if (DEVANAGARI_SCRIPT.containsMatchIn(text)) return DetectedLanguage.HINDI
        val lower = text.lowercase()
        if (BANGLISH_HINTS.any { lower.contains(it) }) return DetectedLanguage.BANGLISH
        if (HINGLISH_HINTS.any { lower.contains(it) }) return DetectedLanguage.HINGLISH
        return DetectedLanguage.ENGLISH
    }
}
