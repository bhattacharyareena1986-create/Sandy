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
    BUILD_MODE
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
        "todo app", "puzzle game"
    )

    private val DEEP_REASONING_TOKENS = listOf(
        "step by step", "step-by-step", "prove", "derive", "theorem", "eigenvalue",
        "integral", "derivative", "architecture", "trade-offs", "tradeoffs", "debug",
        "stacktrace", "nullpointer", "deadlock", "race condition", "algorithm",
        "time complexity", "space complexity", "multi-step", "analyze deeply", "compare"
    )

    private val CONVERSATIONAL_PREFIXES = listOf(
        "hi", "hello", "hey", "yo", "sup", "hola", "namaste", "kemon acho", "kemono acho",
        "good morning", "good afternoon", "good evening", "how are you", "who are you",
        "what is ", "what's ", "define ", "explain ", "translate ", "meaning of ",
        "thanks", "thank you", "bhalo achi", "dhonnobad"
    )

    fun classify(prompt: String, classification: ClassificationResult): ExecutionMode {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()
        val wordCount = trimmed.split(Regex("\\s+")).count { it.isNotBlank() }

        // 1. Trivial greetings are ALWAYS FAST_CHAT regardless of ThinkingMode / PowerStop
        if (classification.isCasualGreeting) {
            return ExecutionMode.FAST_CHAT
        }

        // 2. Explicit build / app / game / interactive UI intent -> BUILD_MODE
        if (classification.category == TaskCategory.APP_BUILDER ||
            EXPLICIT_BUILD_TOKENS.any { it in lower } ||
            BUILD_INTENT_REGEX.containsMatchIn(lower)
        ) {
            return ExecutionMode.BUILD_MODE
        }

        // 3. Multi-step math, debugging, architecture, science, logic, research -> DEEP_REASONING
        val isTechnicalCategory = classification.category in setOf(
            TaskCategory.CODE_DEBUGGING,
            TaskCategory.MATHEMATICS,
            TaskCategory.LOGICAL_ANALYSIS,
            TaskCategory.DEEP_REASONING,
            TaskCategory.RESEARCH
        )
        if (isTechnicalCategory ||
            (classification.category == TaskCategory.PROGRAMMING && (wordCount >= 10 || trimmed.contains("```"))) ||
            DEEP_REASONING_TOKENS.any { it in lower }
        ) {
            return ExecutionMode.DEEP_REASONING
        }

        // 4. Short Q&A, translations, explanations, summaries, casual chat -> FAST_CHAT
        if (classification.category == TaskCategory.TRANSLATION ||
            (classification.category == TaskCategory.GENERAL_CHAT && classification.complexity != TaskComplexity.COMPLEX) ||
            (classification.category == TaskCategory.BENGALI_MULTILINGUAL && wordCount <= 16) ||
            (wordCount <= 18 && CONVERSATIONAL_PREFIXES.any { lower.startsWith(it) })
        ) {
            return ExecutionMode.FAST_CHAT
        }

        return if (classification.complexity == TaskComplexity.COMPLEX) {
            ExecutionMode.DEEP_REASONING
        } else {
            ExecutionMode.FAST_CHAT
        }
    }
}
