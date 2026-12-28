package com.example.orchestration

import com.example.data.models.TaskCategory
import com.example.models.ClassificationResult
import com.example.models.TaskComplexity

/**
 * Classifies prompts across 14 task categories including APP_BUILDER and Bengali/multilingual.
 */
object TaskClassifier {

    private val BENGALI_SCRIPT_REGEX = Regex("[\\u0980-\\u09FF]+")
    private val DEVANAGARI_SCRIPT_REGEX = Regex("[\\u0900-\\u097F]+")
    private val CODE_BLOCK_OR_SYNTAX_REGEX = Regex(
        "(```|\\b(fun |class |def |function |const |val |var |import |SELECT |FROM |WHERE |async |await |public static|println|console\\.log)\\b|\\{\\s*\\n|;\\s*$)",
        setOf(RegexOption.MULTILINE)
    )
    private val MATH_EXPRESSION_REGEX = Regex(
        "(\\d+\\s*[+\\-*/^=]\\s*\\d+|\\b(integral|derivative|matrix|eigenvalue|polynomial|theorem|proof|probability|calculus|algebra|trigonometry|equation|solve for|factorial|logarithm)\\b)",
        RegexOption.IGNORE_CASE
    )
    private val APP_BUILDER_KEYWORDS = listOf(
        "build an app", "build a web app", "create an app", "create a webpage", "build a website",
        "landing page", "dashboard ui", "calculator app", "todo app", "html page", "interactive ui",
        "single-file html", "jetpack compose screen", "scaffold", "app builder", "full app",
        "html5", "canvas game", "arcade", "puzzle game", "space shooter", "retro arcade", "widget"
    )
    private val DEBUG_KEYWORDS = listOf(
        "bug", "error", "exception", "stacktrace", "crash", "nullpointer",
        "fix this", "not working", "fails", "debug", "compile error", "403", "404", "500"
    )
    private val PROGRAMMING_KEYWORDS = listOf(
        "kotlin", "java", "python", "typescript", "javascript", "compose", "android",
        "sql", "regex", "algorithm", "api", "refactor", "implement", "function", "code", "gradle"
    )
    private val TRANSLATION_KEYWORDS = listOf(
        "translate", "translation", "in bengali", "to bengali", "in bangla", "to bangla",
        "in hindi", "in spanish", "in french", "meaning in", "অনুবাদ"
    )
    private val BANGLISH_KEYWORDS = listOf(
        "bangla", "bengali", "banglish", "kemon", "bhalo", "korbo", "tumi", "amar", "tomar", "banglay"
    )
    private val SUMMARY_KEYWORDS = listOf(
        "summarize", "summarise", "summary", "tl;dr", "tldr", "key points", "bullet points", "condense"
    )
    private val CREATIVE_KEYWORDS = listOf(
        "story", "poem", "essay", "novel", "script", "tagline", "brainstorm", "lyrics", "creative"
    )
    private val SCIENCE_KEYWORDS = listOf(
        "physics", "chemistry", "biology", "quantum", "thermodynamics", "molecule",
        "gravity", "evolution", "astronomy", "genetics", "neuroscience", "relativity"
    )
    private val LOGIC_KEYWORDS = listOf(
        "paradox", "syllogism", "deduce", "fallacy", "logic puzzle", "truth table", "if and only if"
    )
    private val RESEARCH_KEYWORDS = listOf(
        "compare", "in-depth", "comprehensive", "literature", "architecture", "trade-offs",
        "tradeoffs", "pros and cons", "analyze", "analyse", "evaluate", "research"
    )
    private val DEEP_REASONING_KEYWORDS = listOf(
        "why does", "step by step", "step-by-step", "reason through", "derive", "prove",
        "deeply", "multi-step", "strategy", "complex"
    )

    private val CREATIVE_NON_FAST_WORDS = listOf(
        "কবিতা", "গল্প", "উপন্যাস", "রচনা", "নাটক", "গান", "ছড়া",
        "कविता", "कहानी", "निबंध", "shayari"
    )
    private val NON_CONVERSATIONAL_VERB_TARGET_REGEX = Regex(
        "\\b(build|create|make|generate|design|scaffold|code|write|debug|refactor|implement|prove|derive|solve|analyze|analyse|compare|calculate|compute|architect|optimize)\\b.{0,40}\\b(app|web\\s*app|website|webpage|page|game|html|html5|canvas|3d|2d|ui|widget|dashboard|calculator|todo|arcade|shooter|puzzle|clone|tool|project|screen|layout|component|code|function|class|script|algorithm|theorem|proof|equation|integral|derivative|story|poem|essay|architecture|system|api|sql|query)\\b",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_MEDIA_COMMAND_REGEX = Regex(
        "(?:\\b(?:generate|create|make|draw|paint|sketch|render|illustrate|animate|produce|shoot|film|direct|baniye|banao|tairi|ekta|ek)\\b.{0,48}\\b(?:image|img|picture|pic|photo|photograph|portrait|wallpaper|poster|logo|artwork|illustration|painting|sketch|avatar|banner|video|reel|short|clip|movie|cinema|animation|timelapse|trailer|chobi|chhobi|tasveer|tashvir)\\b)|(?:\\b(?:image|picture|photo|portrait|wallpaper|poster|logo|illustration|video|reel|clip|animation|chobi|chhobi|tasveer|tashvir)\\b.{0,28}\\b(?:of|baniye|banao|tairi|koro|karo|dao)\\b)|(?:ছবি|ফটো|পোস্টার|লোগো|ভিডিও|এনিমেশন|রিল|শর্টস|तस्वीर|फ़ोटो|फोटो|चित्र|वीडियो|एनीमेशन|रील)",
        RegexOption.IGNORE_CASE
    )
    private val FAST_CHAT_SELF_INTRO_OR_SOCIAL_PREFIXES = listOf(
        "my name is", "i am ", "i'm ", "call me ", "amar nam", "amar naam",
        "tomake amar", "amar tomake", "amar khub bhalo", "তোমাকে আমার",
        "আমার নাম", "আমি ", "আমার ", "mera naam", "mera nam", "main ", "मैं ", "मेरा नाम",
        "nice to meet", "glad to meet", "pleased to meet", "good to meet",
        "who made you", "who created you", "who built you", "what can you do",
        "what is your name", "whats your name", "what's your name",
        "tell me about yourself", "tell me a joke", "how are you",
        "what is the capital of", "what's the capital of", "whats the capital of"
    )

    private val CASUAL_GREETINGS = setOf(
        "hi", "hello", "hey", "hola", "namaste", "namaskar", "nomoshkar", "salam",
        "assalamualaikum", "thanks", "thank you", "thx", "good morning", "good afternoon",
        "good evening", "good night", "how are you", "how are you doing", "who are you",
        "what's up", "whats up", "sup", "yo", "ok", "okay", "cool", "great", "awesome",
        "nice", "kemon acho", "kemono acho", "bhalo achi", "dhonnobad", "hi there",
        "hello there", "hey there", "bhalo legeche", "khub bhalo"
    )

    private fun containsAnyKeyword(textLower: String, keywords: List<String>): Boolean =
        keywords.any { kw ->
            val hasNonAscii = kw.any { it.code > 127 }
            if (hasNonAscii || ' ' in kw) {
                kw in textLower
            } else {
                Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(textLower)
            }
        }

    fun isTrivialCasualGreeting(prompt: String): Boolean {
        val clean = prompt.trim().lowercase().replace(Regex("[!?,.]"), "")
        if (clean in CASUAL_GREETINGS) return true
        val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size <= 4) {
            val hasCodeOrTech = containsAnyKeyword(clean, APP_BUILDER_KEYWORDS) ||
                containsAnyKeyword(clean, DEBUG_KEYWORDS) ||
                containsAnyKeyword(clean, PROGRAMMING_KEYWORDS) ||
                MATH_EXPRESSION_REGEX.containsMatchIn(clean) ||
                CODE_BLOCK_OR_SYNTAX_REGEX.containsMatchIn(clean)
            if (!hasCodeOrTech && words.any { it in CASUAL_GREETINGS || it in listOf("hi", "hello", "hey", "thanks", "help", "greet", "test") }) {
                return true
            }
        }
        return false
    }

    fun isConversationalFastChat(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return true
        if (isTrivialCasualGreeting(trimmed)) return true

        val lower = trimmed.lowercase()
        val hasTechnicalOrDeepSignal = containsAnyKeyword(lower, APP_BUILDER_KEYWORDS) ||
            containsAnyKeyword(lower, DEBUG_KEYWORDS) ||
            containsAnyKeyword(lower, PROGRAMMING_KEYWORDS) ||
            MATH_EXPRESSION_REGEX.containsMatchIn(trimmed) ||
            CODE_BLOCK_OR_SYNTAX_REGEX.containsMatchIn(trimmed) ||
            containsAnyKeyword(lower, LOGIC_KEYWORDS) ||
            containsAnyKeyword(lower, SCIENCE_KEYWORDS) ||
            containsAnyKeyword(lower, RESEARCH_KEYWORDS) ||
            containsAnyKeyword(lower, DEEP_REASONING_KEYWORDS) ||
            containsAnyKeyword(lower, CREATIVE_KEYWORDS) ||
            containsAnyKeyword(lower, CREATIVE_NON_FAST_WORDS) ||
            containsAnyKeyword(lower, TRANSLATION_KEYWORDS) ||
            NON_CONVERSATIONAL_VERB_TARGET_REGEX.containsMatchIn(trimmed) ||
            INLINE_MEDIA_COMMAND_REGEX.containsMatchIn(trimmed)
        if (hasTechnicalOrDeepSignal) return false

        val clean = lower.replace(Regex("[!?,.]"), " ").trim()
        if (FAST_CHAT_SELF_INTRO_OR_SOCIAL_PREFIXES.any { clean.startsWith(it) || clean.contains(it) }) {
            return true
        }

        val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        return words.size <= 25
    }

    fun classify(prompt: String, hasImageAttachment: Boolean = false): ClassificationResult {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()

        if (hasImageAttachment) {
            return ClassificationResult(
                category = TaskCategory.IMAGE_UNDERSTANDING,
                complexity = if (trimmed.length > 160) TaskComplexity.COMPLEX else TaskComplexity.MODERATE,
                requiresVision = true,
                detectedLanguageHint = detectLanguageHint(trimmed),
                confidenceReason = "Image attachment detected"
            )
        }

        if (isTrivialCasualGreeting(trimmed)) {
            return ClassificationResult(
                category = TaskCategory.GENERAL_CHAT,
                complexity = TaskComplexity.SIMPLE,
                requiresVision = false,
                detectedLanguageHint = detectLanguageHint(trimmed),
                confidenceReason = "Trivial greeting / casual conversational query",
                isCasualGreeting = true
            )
        }

        val hasBengaliScript = BENGALI_SCRIPT_REGEX.containsMatchIn(trimmed)
        val hasDevanagari = DEVANAGARI_SCRIPT_REGEX.containsMatchIn(trimmed)
        val hasBanglish = containsAnyKeyword(lower, BANGLISH_KEYWORDS)

        val category = when {
            containsAnyKeyword(lower, TRANSLATION_KEYWORDS) -> TaskCategory.TRANSLATION
            hasBengaliScript || hasBanglish || hasDevanagari -> TaskCategory.BENGALI_MULTILINGUAL
            containsAnyKeyword(lower, APP_BUILDER_KEYWORDS) -> TaskCategory.APP_BUILDER
            containsAnyKeyword(lower, DEBUG_KEYWORDS) -> TaskCategory.CODE_DEBUGGING
            CODE_BLOCK_OR_SYNTAX_REGEX.containsMatchIn(trimmed) ||
                containsAnyKeyword(lower, PROGRAMMING_KEYWORDS) -> TaskCategory.PROGRAMMING
            MATH_EXPRESSION_REGEX.containsMatchIn(trimmed) -> TaskCategory.MATHEMATICS
            containsAnyKeyword(lower, LOGIC_KEYWORDS) -> TaskCategory.LOGICAL_ANALYSIS
            containsAnyKeyword(lower, SCIENCE_KEYWORDS) -> TaskCategory.SCIENCE
            containsAnyKeyword(lower, SUMMARY_KEYWORDS) -> TaskCategory.SUMMARISATION
            containsAnyKeyword(lower, CREATIVE_KEYWORDS) || containsAnyKeyword(lower, CREATIVE_NON_FAST_WORDS) -> TaskCategory.CREATIVE_WRITING
            containsAnyKeyword(lower, RESEARCH_KEYWORDS) -> TaskCategory.RESEARCH
            containsAnyKeyword(lower, DEEP_REASONING_KEYWORDS) -> TaskCategory.DEEP_REASONING
            else -> TaskCategory.GENERAL_CHAT
        }

        val isFastConversational = isConversationalFastChat(trimmed) &&
            (category == TaskCategory.GENERAL_CHAT || category == TaskCategory.BENGALI_MULTILINGUAL)

        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }
        val complexity = when {
            isFastConversational -> TaskComplexity.SIMPLE
            category in setOf(
                TaskCategory.APP_BUILDER,
                TaskCategory.DEEP_REASONING,
                TaskCategory.MATHEMATICS,
                TaskCategory.CODE_DEBUGGING,
                TaskCategory.LOGICAL_ANALYSIS,
                TaskCategory.RESEARCH
            ) && (wordCount >= 7 || trimmed.length >= 45) -> TaskComplexity.COMPLEX
            wordCount >= 32 || trimmed.contains("```") -> TaskComplexity.COMPLEX
            wordCount >= 9 || category != TaskCategory.GENERAL_CHAT -> TaskComplexity.MODERATE
            else -> TaskComplexity.SIMPLE
        }

        return ClassificationResult(
            category = category,
            complexity = complexity,
            requiresVision = false,
            detectedLanguageHint = detectLanguageHint(trimmed),
            confidenceReason = if (isFastConversational) {
                "Conversational fast-chat query (${category.displayName})"
            } else {
                "Classified as ${category.displayName} (${complexity.name.lowercase()})"
            },
            isCasualGreeting = isFastConversational
        )
    }

    private fun detectLanguageHint(text: String): String? = when {
        BENGALI_SCRIPT_REGEX.containsMatchIn(text) -> "Bengali"
        DEVANAGARI_SCRIPT_REGEX.containsMatchIn(text) -> "Hindi/Devanagari"
        BANGLISH_KEYWORDS.any { it in text.lowercase() } -> "Banglish/Bengali"
        else -> null
    }
}
