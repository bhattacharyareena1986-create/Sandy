package com.example.orchestration

import com.example.data.models.TaskCategory
import com.example.models.ClassificationResult
import com.example.models.TaskComplexity

/**
 * Google AI Studio-style dual-mode execution intent gate evaluated BEFORE multi-model orchestration.
 * - FAST_CHAT: Greetings, short Q&A, explanations, translations, or casual conversation.
 *   Never triggers BUILD_MODE or blank canvas preview even under SUPER EXTREME THINKING.
 * - DEEP_REASONING: Complex math, debugging, architecture, or multi-step analysis without UI build.
 * - BUILD_MODE: Requests for web apps, HTML/JS tools, 2D/3D games, interactive UI, or code projects.
 */
enum class ExecutionMode {
    FAST_CHAT,
    DEEP_REASONING,
    BUILD_MODE,
    INLINE_IMAGE_GEN,
    INLINE_VIDEO_GEN,
    HYBRID_TEXT_PLUS_MEDIA
}

enum class SmartGear(val gearNumber: Int, val label: String) {
    GEAR_1_TURBO(1, "Gear 1"),
    GEAR_2_SPECIALIST(2, "Gear 2"),
    GEAR_3_APEX(3, "Gear 3")
}

object FastPathIntentClassifier {

    private val BUILD_INTENT_REGEX = Regex(
        "\\b(build|create|make|generate|design|scaffold|code)\\b.{0,40}\\b(app|web\\s*app|website|webpage|page|game|html|html5|canvas|3d|2d|ui|widget|dashboard|calculator|todo|arcade|shooter|puzzle|clone|tool|project|screen|layout|component)\\b",
        RegexOption.IGNORE_CASE
    )

    private val EXPLICIT_BUILD_TOKENS = listOf(
        "single-file html", "index.html", "three.js", "webgl", "html5",
        "canvas game", "jetpack compose screen", "android project", "interactive ui",
        "space shooter", "retro arcade", "landing page", "dashboard ui", "calculator app",
        "todo app", "puzzle game", "image editor app", "video player app"
    )

    private val DEEP_REASONING_TOKENS = listOf(
        "step by step", "step-by-step", "prove", "derive", "theorem", "eigenvalue",
        "integral", "derivative", "architecture", "trade-offs", "tradeoffs", "debug",
        "stacktrace", "nullpointer", "deadlock", "race condition", "algorithm",
        "time complexity", "space complexity", "multi-step", "analyze deeply", "compare"
    )

    private val CONVERSATIONAL_PREFIXES = listOf(
        "hi", "hello", "hey", "yo", "sup", "hola", "namaste", "namaskar", "nomoshkar",
        "kemon acho", "kemono acho", "good morning", "good afternoon", "good evening",
        "good night", "how are you", "who are you", "my name is", "i am ", "i'm ",
        "call me ", "amar nam", "amar naam", "tomake amar", "আমার নাম", "আমার ",
        "mera naam", "mera nam", "मेरा नाम", "nice to meet", "who made you",
        "who created you", "what can you do", "tell me a joke", "what is ", "what's ",
        "whats ", "define ", "explain ", "translate ", "meaning of ", "thanks",
        "thank you", "bhalo achi", "dhonnobad"
    )

    // Multilingual exclusions: meta-requests asking for prompts, explanations, code tutorials, or building software.
    private val MEDIA_META_EXCLUSION_REGEX = Regex(
        "\\b(write|give|craft|suggest|improve|optimize|translate|explain|how\\s+to|how\\s+do|what\\s+is|describe|summarize|analyze|code|program|script)\\b.{0,45}\\b(prompt|prompts|diffusion|ffmpeg|mediacodec|pipeline|algorithm|works|work)\\b",
        RegexOption.IGNORE_CASE
    )

    private val EXPLICIT_PROMPT_ONLY_REGEX = Regex(
        "\\b(midjourney|sora|veo|flux|stable\\s+diffusion|dall-?e)\\s+prompt\\b|\\bprompt\\s+(for|to)\\s+(generate|generating|make|making|create|creating)\\b",
        RegexOption.IGNORE_CASE
    )

    private val IMAGE_VERB_NOUN_REGEX = Regex(
        "(?:\\b(?:generate|create|make|draw|paint|sketch|render|illustrate|design|imagine|produce|show\\s+me|baniye\\s+dao|banao|tairi\\s+koro|ekta|ek)\\b.{0,48}\\b(?:image|img|picture|pic|photo|photograph|portrait|wallpaper|poster|logo|artwork|illustration|painting|sketch|avatar|banner|diagram|chobi|chhobi|tasveer|tashvir)\\b)|(?:\\b(?:image|picture|photo|portrait|wallpaper|poster|logo|illustration|chobi|chhobi|tasveer|tashvir)\\b.{0,28}\\b(?:of|for|with|baniye|banao|tairi|koro|karo|dao)\\b)",
        RegexOption.IGNORE_CASE
    )

    private val VIDEO_VERB_NOUN_REGEX = Regex(
        "(?:\\b(?:generate|create|make|render|animate|produce|shoot|film|direct|turn|convert|baniye\\s+dao|banao|tairi\\s+koro|ekta|ek)\\b.{0,48}\\b(?:video|reel|short|clip|movie|cinema|animation|motion\\s+clip|timelapse|trailer)\\b)|(?:\\b(?:video|reel|short|clip|animation|motion\\s+clip)\\b.{0,28}\\b(?:of|for|with|baniye|banao|tairi|koro|karo|dao)\\b)|(?:\\b(?:animate|video\\s+of|reel\\s+of|clip\\s+of)\\b.{0,40}\\b(?:that|this|it|scene|story|character|cyberpunk|city|dragon|robot|nature|sunset|rain)\\b)|(?:\\bmake\\s+(?:that|this|it)\\s+(?:into\\s+)?a?\\s*video\\b)",
        RegexOption.IGNORE_CASE
    )

    private val FOLLOWUP_MEDIA_EDIT_REGEX = Regex(
        "^\\s*(?:now\\s+)?(?:make|turn|convert|change|animate|re-?render|regenerate)\\s+(?:that|this|it|the\\s+(?:image|photo|picture|scene|video))\\b",
        RegexOption.IGNORE_CASE
    )

    private val UNICODE_IMAGE_REGEX = Regex(
        "(?:ছবি|ফটো|পোস্টার|লোগো|আঁকো|तस्वीर|फ़ोटो|फोटो|चित्र|बनाओ|बनाइए).{0,40}(?:বানাও|তৈরি|দাও|করো|आঁকো|बनाओ|बनाइए|बना\\s*दो|তৈরি\\s*করো|ছবি|तस्वीर|चित्र)?|(?:বানাও|তৈরি\\s*করো|बनाओ|बना\\s*दो).{0,32}(?:ছবি|ফটো|তस्वीर|फोटो|चित्र)"
    )

    private val UNICODE_VIDEO_REGEX = Regex(
        "(?:ভিডিও|এনিমেশন|রিল|শর্টস|वीडियो|एनीमेशन|रील).{0,40}(?:বানাও|তৈরি|দাও|করো|बनाओ|बनाइए|बना\\s*दो)?|(?:বানাও|তৈরি\\s*করো|बनाओ|बना\\s*दो).{0,32}(?:ভিডিও|রিল|वीडियो|रील)"
    )

    private val HYBRID_TEXT_REQUEST_REGEX = Regex(
        "\\b(?:write|explain|describe|summarize|tell\\s+me|essay|poem|story|article|caption|script|notes|guide|list|facts)\\b.{1,120}\\b(?:and|with|plus|also|along\\s+with|\\+)\\b",
        RegexOption.IGNORE_CASE
    )

    private val FOLLOWUP_NOISE_REGEX = Regex(
        "^(?:hi|hello|hey|thanks|thank you|ok|okay|nice|cool|good|yes|no)[!.\\s]*$",
        RegexOption.IGNORE_CASE
    )

    fun resolveGear(
        prompt: String,
        classification: ClassificationResult,
        thinkingLevelOverride: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR
    ): SmartGear {
        val mode = classify(prompt, classification)
        return when (thinkingLevelOverride) {
            com.example.data.models.ThinkingLevelOption.NORMAL -> SmartGear.GEAR_1_TURBO
            com.example.data.models.ThinkingLevelOption.THINKING -> SmartGear.GEAR_2_SPECIALIST
            com.example.data.models.ThinkingLevelOption.HIGH,
            com.example.data.models.ThinkingLevelOption.EXTREME_SUPER_POWERFUL -> SmartGear.GEAR_3_APEX
            com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR -> when (mode) {
                ExecutionMode.FAST_CHAT -> SmartGear.GEAR_1_TURBO
                ExecutionMode.INLINE_IMAGE_GEN,
                ExecutionMode.INLINE_VIDEO_GEN -> SmartGear.GEAR_2_SPECIALIST
                ExecutionMode.HYBRID_TEXT_PLUS_MEDIA,
                ExecutionMode.BUILD_MODE -> SmartGear.GEAR_3_APEX
                ExecutionMode.DEEP_REASONING -> {
                    val wordCount = prompt.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                    if (classification.complexity == TaskComplexity.COMPLEX || wordCount >= 22) {
                        SmartGear.GEAR_3_APEX
                    } else {
                        SmartGear.GEAR_2_SPECIALIST
                    }
                }
            }
        }
    }

    fun classify(prompt: String, classification: ClassificationResult): ExecutionMode {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()
        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }

        val isMediaExcluded = MEDIA_META_EXCLUSION_REGEX.containsMatchIn(lower) ||
            EXPLICIT_PROMPT_ONLY_REGEX.containsMatchIn(lower) ||
            lower.startsWith("what is a ") ||
            lower.startsWith("explain how ")
        val wantsVideo = !isMediaExcluded && trimmed.isNotEmpty() &&
            (VIDEO_VERB_NOUN_REGEX.containsMatchIn(lower) || UNICODE_VIDEO_REGEX.containsMatchIn(trimmed))
        val wantsImage = !isMediaExcluded && trimmed.isNotEmpty() && (
            IMAGE_VERB_NOUN_REGEX.containsMatchIn(lower) ||
                UNICODE_IMAGE_REGEX.containsMatchIn(trimmed) ||
                (FOLLOWUP_MEDIA_EDIT_REGEX.containsMatchIn(lower) && !wantsVideo)
            )

        // 1. Trivial greetings & fast conversational intros are ALWAYS FAST_CHAT under Auto 3-Gear
        if (classification.isCasualGreeting && !wantsVideo && !wantsImage) {
            return ExecutionMode.FAST_CHAT
        }

        // 2. Explicit app/web/game build intent always wins over media keywords (e.g. "build a video player web app")
        val isSoftwareBuild = classification.category == TaskCategory.APP_BUILDER ||
            EXPLICIT_BUILD_TOKENS.any { it in lower } ||
            BUILD_INTENT_REGEX.containsMatchIn(lower)
        if (isSoftwareBuild) {
            return ExecutionMode.BUILD_MODE
        }

        // 3. Inline Multimodal Media Intent (only when NOT asking for a prompt/explanation/code tutorial)
        if (wantsVideo || wantsImage) {
            val wantsHybridText = HYBRID_TEXT_REQUEST_REGEX.containsMatchIn(lower) ||
                (lower.contains("poem") && (wantsImage || wantsVideo)) ||
                (lower.contains("caption") && (wantsImage || wantsVideo)) ||
                (lower.contains("explain") && (wantsImage || wantsVideo) && wordCount >= 7)
            if (wantsHybridText) {
                return ExecutionMode.HYBRID_TEXT_PLUS_MEDIA
            }
            return if (wantsVideo) ExecutionMode.INLINE_VIDEO_GEN else ExecutionMode.INLINE_IMAGE_GEN
        }

        // 4. Multi-step math, programming, debugging, architecture, science, logic, research -> DEEP_REASONING
        val isTechnicalCategory = classification.category in setOf(
            TaskCategory.PROGRAMMING,
            TaskCategory.CODE_DEBUGGING,
            TaskCategory.MATHEMATICS,
            TaskCategory.LOGICAL_ANALYSIS,
            TaskCategory.DEEP_REASONING,
            TaskCategory.RESEARCH,
            TaskCategory.SCIENCE
        )
        if (isTechnicalCategory ||
            DEEP_REASONING_TOKENS.any { it in lower }
        ) {
            return ExecutionMode.DEEP_REASONING
        }

        // 5. Short Q&A, translations, explanations, summaries, casual/BN/HI/EN chat -> FAST_CHAT
        if (classification.category == TaskCategory.TRANSLATION ||
            (classification.category == TaskCategory.GENERAL_CHAT && classification.complexity != TaskComplexity.COMPLEX) ||
            (classification.category == TaskCategory.BENGALI_MULTILINGUAL &&
                classification.category != TaskCategory.CREATIVE_WRITING &&
                (trimmed.isEmpty() || wordCount <= 25)) ||
            (trimmed.isNotEmpty() && wordCount <= 25 && CONVERSATIONAL_PREFIXES.any { lower.startsWith(it) || lower.contains(it) }) ||
            (trimmed.isNotEmpty() && TaskClassifier.isConversationalFastChat(trimmed))
        ) {
            return ExecutionMode.FAST_CHAT
        }

        return if (classification.complexity == TaskComplexity.COMPLEX) {
            ExecutionMode.DEEP_REASONING
        } else {
            ExecutionMode.FAST_CHAT
        }
    }

    /**
     * Expands referential follow-up media requests ("make that into a video", "change lighting to neon sunset")
     * using the most recent meaningful scene description from [recentMessages] (role to content pairs).
     */
    fun buildContextualMediaPrompt(
        userPrompt: String,
        recentMessages: List<Pair<String, String>>
    ): String {
        val clean = userPrompt.trim()
        if (clean.isEmpty()) return clean
        val lower = clean.lowercase()
        val isReferential = FOLLOWUP_MEDIA_EDIT_REGEX.containsMatchIn(lower) ||
            Regex("\\b(that|this|it|same\\s+scene|same\\s+character|previous)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower) &&
            clean.split(Regex("\\s+")).count { it.isNotBlank() } <= 14

        if (!isReferential) return clean

        val priorContext = recentMessages
            .asReversed()
            .firstOrNull { (role, text) ->
                val t = text.trim()
                role.equals("user", ignoreCase = true) &&
                    t.isNotBlank() &&
                    t != clean &&
                    !FOLLOWUP_NOISE_REGEX.matches(t) &&
                    t.length >= 6
            }?.second?.trim()
            ?: recentMessages.asReversed().firstOrNull { (_, text) ->
                val t = text.trim()
                t.isNotBlank() && !t.startsWith("⚠️") && !FOLLOWUP_NOISE_REGEX.matches(t) && t.length >= 12
            }?.second?.trim()

        if (priorContext.isNullOrBlank()) return clean
        val conciseAnchor = priorContext.replace(Regex("\\s+"), " ").take(280)
        return "$conciseAnchor. Refinement: $clean"
    }

    private val MEDIA_FOLLOWUP_PHRASE_REGEX = Regex(
        "\\b(?:change|edit|modify|update|adjust|replace|remove|remix|re-?render|regenerate|animate|turn|convert|make)\\s+(?:the\\s+(?:background|lighting|sky|color|outfit|style|image|photo|picture|scene|video)|that|this|it)\\b|\\b(?:based\\s+on|from|using|with)\\s+(?:this|that|above|the\\s+previous|the\\s+last)\\s*(?:image|photo|picture|frame|render)?\\b|\\b(?:from\\s+above|previous\\s+(?:image|photo|picture|frame|render)|same\\s+(?:image|picture|photo|scene|character|person|face)|in\\s+(?:this|that)\\s+(?:image|photo|picture)|animate\\s+(?:this|that|it)|turn\\s+(?:this|that|it)\\s+into|remix\\s+(?:this|that|it)|edit\\s+(?:this|that|it)|modify\\s+(?:this|that|it))\\b|\\b(?:etar|otar|etake|otake|ager|badle|ekoi|isk[oa]|usk[oa]|badal)\\b",
        RegexOption.IGNORE_CASE
    )

    private val UNICODE_MEDIA_FOLLOWUP_REGEX = Regex(
        "(?:এটার|এটাকে|ওটার|ওটাকে|একই|বদলে|এডিট|এই\\s*ছবি|ওই\\s*ছবি|আগের|এই\\s*ফটো|इसका|उसका|इस\\s*फोटो|इस\\s*तस्वीर|उस\\s*तस्वीर|पिछली\\s*तस्वीर|बदल)"
    )

    /**
     * Returns true ONLY when the user prompt explicitly refers to a prior image/media result
     * in English, Bengali, Banglish, Hindi, or Hinglish (e.g., "change the background of this image",
     * "animate this", "এটার একটা ভিডিও বানাও"). Fresh standalone generation prompts return false so
     * prior images never leak across turns.
     */
    fun isMediaFollowUpReference(prompt: String): Boolean {
        val clean = prompt.trim()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase()
        if (FOLLOWUP_MEDIA_EDIT_REGEX.containsMatchIn(lower)) return true
        if (MEDIA_FOLLOWUP_PHRASE_REGEX.containsMatchIn(lower)) return true
        if (UNICODE_MEDIA_FOLLOWUP_REGEX.containsMatchIn(clean)) return true
        return false
    }
}


