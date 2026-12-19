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

    private val CASUAL_GREETINGS = setOf(
        "hi", "hello", "hey", "hola", "namaste", "thanks", "thank you", "thx", "good morning",
        "good afternoon", "good evening", "how are you", "who are you", "what's up", "whats up",
        "sup", "yo", "kemon acho", "kemono acho", "bhalo achi", "dhonnobad", "hi there", "hello there"
    )

    fun isTrivialCasualGreeting(prompt: String): Boolean {
        val clean = prompt.trim().lowercase().replace(Regex("[!?,.]"), "")
        if (clean in CASUAL_GREETINGS) return true
        val words = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size <= 4) {
            val hasCodeOrTech = APP_BUILDER_KEYWORDS.any { it in clean } ||
                DEBUG_KEYWORDS.any { it in clean } ||
                PROGRAMMING_KEYWORDS.any { it in clean } ||
                MATH_EXPRESSION_REGEX.containsMatchIn(clean) ||
                CODE_BLOCK_OR_SYNTAX_REGEX.containsMatchIn(clean)
            if (!hasCodeOrTech && words.any { it in CASUAL_GREETINGS || it in listOf("hi", "hello", "hey", "thanks", "help", "greet", "test") }) {
                return true
            }
        }
        return false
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
        val hasBanglish = BANGLISH_KEYWORDS.any { it in lower }

        val category = when {
            TRANSLATION_KEYWORDS.any { it in lower } -> TaskCategory.TRANSLATION
            hasBengaliScript || hasBanglish || hasDevanagari -> TaskCategory.BENGALI_MULTILINGUAL
            APP_BUILDER_KEYWORDS.any { it in lower } -> TaskCategory.APP_BUILDER
            DEBUG_KEYWORDS.any { it in lower } -> TaskCategory.CODE_DEBUGGING
            CODE_BLOCK_OR_SYNTAX_REGEX.containsMatchIn(trimmed) ||
                PROGRAMMING_KEYWORDS.any { it in lower } -> TaskCategory.PROGRAMMING
            MATH_EXPRESSION_REGEX.containsMatchIn(trimmed) -> TaskCategory.MATHEMATICS
            LOGIC_KEYWORDS.any { it in lower } -> TaskCategory.LOGICAL_ANALYSIS
            SCIENCE_KEYWORDS.any { it in lower } -> TaskCategory.SCIENCE
            SUMMARY_KEYWORDS.any { it in lower } -> TaskCategory.SUMMARISATION
            CREATIVE_KEYWORDS.any { it in lower } -> TaskCategory.CREATIVE_WRITING
            RESEARCH_KEYWORDS.any { it in lower } -> TaskCategory.RESEARCH
            DEEP_REASONING_KEYWORDS.any { it in lower } -> TaskCategory.DEEP_REASONING
            else -> TaskCategory.GENERAL_CHAT
        }

        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }
        val complexity = when {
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
            confidenceReason = "Classified as ${category.displayName} (${complexity.name.lowercase()})"
        )
    }

    private fun detectLanguageHint(text: String): String? = when {
        BENGALI_SCRIPT_REGEX.containsMatchIn(text) -> "Bengali"
        DEVANAGARI_SCRIPT_REGEX.containsMatchIn(text) -> "Hindi/Devanagari"
        BANGLISH_KEYWORDS.any { it in text.lowercase() } -> "Banglish/Bengali"
        else -> null
    }
}
