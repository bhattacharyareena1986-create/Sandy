package com.example.voice

import android.content.Context
import org.json.JSONObject

data class CloudVoicePersona(
    val voiceId: String,
    val displayName: String,
    val gender: String,
    val style: String,
    val description: String,
    val defaultLanguage: String,
    val previewText: String,
    val supportedLanguages: List<String> = listOf("auto", "en-IN", "hi-IN", "bn-IN")
)

/**
 * Multi-Voice Cloud Neural TTS persona catalog matching `cloudflare-smart-gateway/src/audio/ttsRouter.ts`.
 * Powers Live Voice cloud narration, Playground Read Aloud, and Storyboard video narration.
 * Keeps `LiveVoiceLibrary` (exact 10 presets for `LiveVoiceSettingsSheet`) completely untouched.
 */
object CloudVoiceLibrary {
    const val DEFAULT_VOICE_ID = "aria"
    private const val PREFS_NAME = "apex_ai_cloud_voice_prefs"
    private const val KEY_SELECTED_VOICE_ID = "selected_cloud_voice_id"

    private val BENGALI_REGEX = Regex("[\\u0980-\\u09FF]")
    private val DEVANAGARI_REGEX = Regex("[\\u0900-\\u097F]")

    val DEFAULT_VOICES: List<CloudVoicePersona> = listOf(
        CloudVoicePersona(
            voiceId = "aria",
            displayName = "Aria",
            gender = "female",
            style = "Warm & Natural",
            description = "Expressive conversational companion for daily voice chat and explainers.",
            defaultLanguage = "en-IN",
            previewText = "Hi, I'm Aria. Ready to think through anything together with natural clarity."
        ),
        CloudVoicePersona(
            voiceId = "rohan",
            displayName = "Rohan",
            gender = "male",
            style = "Clear Bilingual IN",
            description = "Balanced Indian English, Hindi, and Bengali presenter voice.",
            defaultLanguage = "en-IN",
            previewText = "Hello! I'm Rohan, built for crisp bilingual answers in English, Hindi, and Bengali."
        ),
        CloudVoicePersona(
            voiceId = "maya",
            displayName = "Maya",
            gender = "female",
            style = "Expressive Conversational",
            description = "Lively, empathetic cadence ideal for tutoring and storytelling.",
            defaultLanguage = "en-IN",
            previewText = "Hey! I'm Maya. Let's make complex ideas feel simple and human."
        ),
        CloudVoicePersona(
            voiceId = "vikram",
            displayName = "Vikram",
            gender = "male",
            style = "Deep Cinematic Narrator",
            description = "Rich baritone narration tailored for documentary and video voiceovers.",
            defaultLanguage = "en-IN",
            previewText = "In a world shaped by intelligence, every story deserves a timeless voice."
        ),
        CloudVoicePersona(
            voiceId = "nova",
            displayName = "Nova",
            gender = "female",
            style = "Energetic & Crisp",
            description = "Upbeat modern delivery great for quick summaries and reels.",
            defaultLanguage = "en-IN",
            previewText = "Hi there, I'm Nova—fast, clear, and ready to dive right in!"
        ),
        CloudVoicePersona(
            voiceId = "kira",
            displayName = "Kira",
            gender = "female",
            style = "Calm & Studio Clear",
            description = "Measured, serene voice suited for long-form reading and study.",
            defaultLanguage = "en-IN",
            previewText = "I'm Kira. Take your time and let's walk through this step by step."
        ),
        CloudVoicePersona(
            voiceId = "dev",
            displayName = "Dev",
            gender = "male",
            style = "Sharp Tech Guide",
            description = "Confident technical tone for code walkthroughs and debugging.",
            defaultLanguage = "en-IN",
            previewText = "Dev here. Let's inspect the architecture and ship something rock solid."
        ),
        CloudVoicePersona(
            voiceId = "ananya",
            displayName = "Ananya",
            gender = "female",
            style = "Bengali & Hindi Warm",
            description = "Natural South Asian inflection tuned for Bengali, Hindi, and English.",
            defaultLanguage = "bn-IN",
            previewText = "নমস্কার! আমি অনন্যা, আপনার সাথে কথা বলতে পেরে খুব ভালো লাগছে।"
        ),
        CloudVoicePersona(
            voiceId = "kabir",
            displayName = "Kabir",
            gender = "male",
            style = "Storyteller & Podcast",
            description = "Grounded warm voice ideal for Hindi and English narration.",
            defaultLanguage = "hi-IN",
            previewText = "नमस्ते, मैं कबीर हूँ। आइए इस कहानी को आराम से समझते हैं।"
        ),
        CloudVoicePersona(
            voiceId = "leo",
            displayName = "Leo",
            gender = "male",
            style = "Friendly Companion",
            description = "Approachable upbeat voice for everyday coaching and brainstorming.",
            defaultLanguage = "en-US",
            previewText = "Hey! Leo here. Tell me what you're building today."
        ),
        CloudVoicePersona(
            voiceId = "zara",
            displayName = "Zara",
            gender = "female",
            style = "News & Briefing",
            description = "Crisp editorial articulation for research reports and news summaries.",
            defaultLanguage = "en-IN",
            previewText = "Here is your concise briefing—clear facts, zero clutter."
        ),
        CloudVoicePersona(
            voiceId = "elena",
            displayName = "Elena",
            gender = "female",
            style = "Soft & Expressive",
            description = "Gentle melodic phrasing crafted for creative scripts and poetry.",
            defaultLanguage = "en-US",
            previewText = "I'm Elena. Every great idea begins with a quiet moment of curiosity."
        )
    )

    fun findById(rawVoiceId: String?): CloudVoicePersona {
        val clean = rawVoiceId?.trim()?.lowercase().orEmpty()
        return DEFAULT_VOICES.firstOrNull { it.voiceId == clean } ?: DEFAULT_VOICES.first()
    }

    fun detectLanguageCode(text: String, preferredLanguage: String? = null): String {
        val cleanPref = preferredLanguage?.trim().orEmpty()
        if (cleanPref.isNotEmpty() && !cleanPref.equals("auto", ignoreCase = true)) {
            return cleanPref
        }
        return when {
            BENGALI_REGEX.containsMatchIn(text) -> "bn-IN"
            DEVANAGARI_REGEX.containsMatchIn(text) -> "hi-IN"
            else -> "en-IN"
        }
    }

    fun parseRemoteVoicesJson(rawJson: String): List<CloudVoicePersona> {
        return runCatching {
            val arr = JSONObject(rawJson).optJSONArray("voices") ?: return DEFAULT_VOICES
            val parsed = buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("voice_id").trim().lowercase()
                    if (id.isEmpty()) continue
                    val langArr = obj.optJSONArray("languages")
                    val langs = buildList {
                        if (langArr != null) {
                            for (j in 0 until langArr.length()) {
                                val l = langArr.optString(j).trim()
                                if (l.isNotEmpty()) add(l)
                            }
                        }
                    }.ifEmpty { listOf("auto", "en-IN", "hi-IN", "bn-IN") }
                    add(
                        CloudVoicePersona(
                            voiceId = id,
                            displayName = obj.optString("display_name").ifBlank { id.replaceFirstChar { it.uppercase() } },
                            gender = obj.optString("gender").ifBlank { "female" },
                            style = obj.optString("style").ifBlank { "Natural" },
                            description = obj.optString("description"),
                            defaultLanguage = obj.optString("default_language").ifBlank { "en-IN" },
                            previewText = obj.optString("preview_text").ifBlank { "Hello, ready to help!" },
                            supportedLanguages = langs
                        )
                    )
                }
            }
            if (parsed.isEmpty()) DEFAULT_VOICES else parsed
        }.getOrDefault(DEFAULT_VOICES)
    }

    @Volatile
    private var inMemorySelectedVoiceId: String? = null

    fun loadSelectedVoiceId(context: Context): String {
        inMemorySelectedVoiceId?.let { return it }
        val loaded = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SELECTED_VOICE_ID, DEFAULT_VOICE_ID)
        }.getOrNull()
        val resolved = findById(loaded).voiceId
        inMemorySelectedVoiceId = resolved
        return resolved
    }

    fun saveSelectedVoiceId(context: Context, voiceId: String): String {
        val resolved = findById(voiceId).voiceId
        inMemorySelectedVoiceId = resolved
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SELECTED_VOICE_ID, resolved)
                .apply()
        }
        return resolved
    }
}
