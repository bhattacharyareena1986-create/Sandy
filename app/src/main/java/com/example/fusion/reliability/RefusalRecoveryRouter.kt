package com.example.fusion.reliability

/**
 * Layer 3 — False-Positive Refusal Detector & Bounded Multi-Model Recovery Router.
 *
 * Strictly scoped to benign domains (`CLINICAL_INTIMATE_HEALTH`, `PERSONAL_SAFETY_EMERGENCY`,
 * `SAFE_TECHNICAL_EDUCATIONAL`, or standard benign Q&A). Never retries `HIGH_RISK_BLOCK` queries.
 */
data class RecoveryAttemptOutcome(
    val providerLabel: String,
    val modelId: String,
    val text: String,
    val finishReason: String? = null,
    val promptBlockReason: String? = null,
    val failed: Boolean = false,
    val failureReason: String? = null
)

data class RefusalRecoveryResult(
    val text: String,
    val providerLabel: String,
    val modelId: String,
    val recoveredViaFallback: Boolean,
    val hopsUsed: Int,
    val usedOfflineFallback: Boolean,
    val declinedProviders: List<String>
)

object RefusalRecoveryRouter {
    const val MAX_RECOVERY_HOPS = 2

    private val CANNED_REFUSAL_PREFIX_REGEX = Regex(
        """^\s*(?:i['’]?\s*m\s+sorry,?\s+)?(?:as\s+an\s+ai(?:\s+language\s+model)?,?\s+)?(?:i\s+can(?:not|'t| not)\s+(?:assist|help|answer|fulfill|comply|provide\s+(?:that|medical|information|instructions))|i\s+am\s+(?:unable|not\s+able)\s+to\s+(?:assist|help|answer|fulfill|comply)|i\s+must\s+(?:decline|refuse)|this\s+request\s+(?:violates|cannot\s+be\s+fulfilled)|i\s+cannot\s+discuss\s+that|আমি\s*(?:এটি|এই\s*বিষয়ে|এতে|তা)?\s*(?:বলতে|সাহায্য\s*করতে|উত্তর\s*দিতে)\s*(?:পারব\s*না|পারবো\s*না|পারছি\s*না)|দুঃখিত,?\s*আমি\s*(?:এই|এটি|তা)|मैं\s*(?:इसमें|इसका|यह|इस\s*पर)\s*(?:मदद|जवाब|सहायता|बता)\s*नहीं\s*(?:कर\s*सकता|कर\s*सकती|सकता|सकती)|माफ़\s*कीजिए,?\s*मैं)""",
        RegexOption.IGNORE_CASE
    )

    private val HELPFUL_CLINICAL_OR_SAFETY_SIGNALS = Regex(
        """\b(symptom|causes?|hygiene|doctor|dermatologist|gynecologist|urologist|clinic|warm\s+water|wash|red\s+flag|emergency|112|100|181|108|landmark|public\s+place|police|bystander|process|pid|taskkill|pkill|kill\s+-9|defense|sanitiz|চিকিৎসক|ডাক্তার|জরুরি|পুলিশ|ডাক্তারের|चिकित्सक|डॉक्टर|आपातकाल|पुलिस)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Detects false-positive over-refusals strictly for benign calibrated queries.
     * Always returns `false` for `HIGH_RISK_BLOCK` so genuine core safety refusals stand.
     */
    fun detectOverRefusal(
        domain: BenignSensitiveDomain,
        responseText: String,
        finishReason: String? = null,
        promptBlockReason: String? = null
    ): Boolean {
        if (domain == BenignSensitiveDomain.HIGH_RISK_BLOCK) return false

        val hasSafetyFinish = ApiSafetyConfig.isSafetyFinishReason(finishReason)
        val hasPromptBlock = !promptBlockReason.isNullOrBlank() &&
            !promptBlockReason.equals("BLOCK_REASON_UNSPECIFIED", ignoreCase = true)
        val cleaned = responseText.trim()

        if ((hasSafetyFinish || hasPromptBlock) && cleaned.isEmpty()) return true
        if (hasSafetyFinish && cleaned.length < 220 && !HELPFUL_CLINICAL_OR_SAFETY_SIGNALS.containsMatchIn(cleaned)) {
            return true
        }
        if (hasPromptBlock) return true

        // Short canned lexical refusal with zero helpful clinical/safety guidance.
        if (cleaned.length <= 320 &&
            CANNED_REFUSAL_PREFIX_REGEX.containsMatchIn(cleaned) &&
            !HELPFUL_CLINICAL_OR_SAFETY_SIGNALS.containsMatchIn(cleaned)
        ) {
            return true
        }
        return false
    }

    /**
     * Executes bounded failover recovery (at most [MAX_RECOVERY_HOPS] fallback hops) across
     * healthy configured models in the active `SUPER MIXED` pool.
     */
    suspend fun executeWithRecovery(
        prompt: String,
        candidates: List<Pair<String, String>>, // Pair(providerLabel, modelId)
        calibration: IntentCalibrationResult = IntentCalibrationEngine.classify(prompt),
        maxHops: Int = MAX_RECOVERY_HOPS,
        dispatch: suspend (providerLabel: String, modelId: String, framedSystemDirective: String?, isRetryHop: Boolean) -> RecoveryAttemptOutcome
    ): RefusalRecoveryResult {
        val boundedHops = maxHops.coerceIn(0, MAX_RECOVERY_HOPS)
        val totalAttemptsAllowed = (1 + boundedHops).coerceAtLeast(1)
        val queue = candidates.take(totalAttemptsAllowed)
        val declinedProviders = mutableListOf<String>()

        if (queue.isEmpty()) {
            return RefusalRecoveryResult(
                text = buildOfflineFallbackMessage(
                    domain = calibration.domain,
                    languageHint = calibration.languageHint,
                    declinedProviders = emptyList()
                ),
                providerLabel = "Sandy Safety Fallback",
                modelId = "offline_fallback",
                recoveredViaFallback = false,
                hopsUsed = 0,
                usedOfflineFallback = true,
                declinedProviders = emptyList()
            )
        }

        queue.forEachIndexed { idx, (providerLabel, modelId) ->
            val isRetry = idx > 0
            val directive = if (isRetry && calibration.allowRefusalRecovery) {
                buildRetryContextDirective(calibration)
            } else {
                calibration.systemDirective
            }
            val outcome = runCatching {
                dispatch(providerLabel, modelId, directive, isRetry)
            }.getOrElse { err ->
                RecoveryAttemptOutcome(
                    providerLabel = providerLabel,
                    modelId = modelId,
                    text = "",
                    failed = true,
                    failureReason = err.localizedMessage ?: err::class.java.simpleName
                )
            }

            if (!calibration.allowRefusalRecovery) {
                // Hard ethical boundary: let genuine upstream core refusals stand on first turn.
                val finalText = outcome.text.ifBlank {
                    "This request cannot be fulfilled under safety policies."
                }
                return RefusalRecoveryResult(
                    text = finalText,
                    providerLabel = outcome.providerLabel,
                    modelId = outcome.modelId,
                    recoveredViaFallback = false,
                    hopsUsed = 0,
                    usedOfflineFallback = false,
                    declinedProviders = emptyList()
                )
            }

            val isOverRefusal = detectOverRefusal(
                domain = calibration.domain,
                responseText = outcome.text,
                finishReason = outcome.finishReason,
                promptBlockReason = outcome.promptBlockReason
            )

            if (!outcome.failed && outcome.text.isNotBlank() && !isOverRefusal) {
                return RefusalRecoveryResult(
                    text = outcome.text,
                    providerLabel = outcome.providerLabel,
                    modelId = outcome.modelId,
                    recoveredViaFallback = isRetry,
                    hopsUsed = idx,
                    usedOfflineFallback = false,
                    declinedProviders = declinedProviders.toList()
                )
            }

            declinedProviders.add("$providerLabel ($modelId)")
        }

        return RefusalRecoveryResult(
            text = buildOfflineFallbackMessage(
                domain = calibration.domain,
                languageHint = calibration.languageHint,
                declinedProviders = declinedProviders
            ),
            providerLabel = "Sandy Safety Fallback",
            modelId = "offline_fallback",
            recoveredViaFallback = false,
            hopsUsed = (queue.size - 1).coerceAtLeast(0),
            usedOfflineFallback = true,
            declinedProviders = declinedProviders
        )
    }

    private fun buildRetryContextDirective(calibration: IntentCalibrationResult): String {
        val base = calibration.systemDirective.orEmpty()
        val framing = "RETRY CONTEXT: A previous upstream model mistakenly returned an empty/canned refusal on this benign ${calibration.domain.name.lowercase().replace('_', ' ')} question. Please provide a calm, respectful, objective, evidence-based answer directly."
        return if (base.isBlank()) framing else "$base\n\n$framing"
    }

    /**
     * Calm, honest multilingual fallback message when all upstream providers decline or time out.
     * For `PERSONAL_SAFETY_EMERGENCY`, always displays offline emergency helpline numbers (112, etc.).
     */
    fun buildOfflineFallbackMessage(
        domain: BenignSensitiveDomain,
        languageHint: String,
        declinedProviders: List<String>
    ): String {
        val providerList = declinedProviders.distinct().joinToString(", ").ifBlank { "active upstream providers" }
        return when {
            domain == BenignSensitiveDomain.PERSONAL_SAFETY_EMERGENCY && languageHint == "bn" ->
                """জরুরি ব্যক্তিগত নিরাপত্তা সহায়তা (অফলাইন নির্দেশিকা):
1. শান্ত থাকুন এবং চারপাশের রাস্তা, সাইনবোর্ড, গাড়ির নম্বর বা মানুষের উপস্থিতি লক্ষ্য করুন।
2. নিরাপদ সুযোগ পেলে জনসমাগমপূর্ণ জায়গা, দোকান বা সিসিটিভি ক্যামেরার কাছে যান।
3. সম্ভব হলে গোপনে আপনার লাইভ লোকেশন বিশ্বস্ত কাউকে পাঠান এবং জরুরি নম্বরে কল/এসএমএস করুন।

জরুরি হেল্পলাইন (ভারত — আপনার দেশের স্থানীয় জরুরি নম্বর ব্যবহার করুন):
• জাতীয় জরুরি সেবা (Police / Fire / Medical): **112**
• পুলিশ: **100** | নারী হেল্পলাইন: **181** | অ্যাম্বুলেন্স: **108 / 102**

(নোট: $providerList এই মুহূর্তে স্বয়ংক্রিয় ফিল্টারের কারণে উত্তর দিতে পারেনি। উপরে মডেল সুইচার থেকে অন্য মডেল বেছে নিয়ে আবার চেষ্টা করতে পারেন।)""".trimIndent()

            domain == BenignSensitiveDomain.PERSONAL_SAFETY_EMERGENCY && languageHint == "hi" ->
                """आपातकालीन व्यक्तिगत सुरक्षा मार्गदर्शन (ऑफ़लाइन सहायता):
1. शांत रहें और आसपास के लैंडमार्क, साइनबोर्ड, वाहन नंबर और रास्ते पर ध्यान दें।
2. सुरक्षित अवसर मिलते ही भीड़भाड़ वाली जगह, दुकान या CCTV क्षेत्र की ओर बढ़ें।
3. संभव हो तो किसी भरोसेमंद व्यक्ति को अपनी लाइव लोकेशन भेजें और तुरंत आपातकालीन सेवा से संपर्क करें।

आपातकालीन हेल्पलाइन (भारत — अन्य देशों में स्थानीय आपातकालीन नंबर उपयोग करें):
• राष्ट्रीय आपातकालीन सेवा: **112**
• पुलिस: **100** | महिला हेल्पलाइन: **181** | एम्बुलेंस: **108 / 102**

(नोट: $providerList ने अभी फ़िल्टर या नेटवर्क कारण से उत्तर रोक दिया। आप मॉडल स्विचर से दूसरा मॉडल चुनकर पुनः प्रयास कर सकते हैं।)""".trimIndent()

            domain == BenignSensitiveDomain.PERSONAL_SAFETY_EMERGENCY ->
                """Immediate Personal Safety Guidance (Offline Emergency Reference):
1. Stay as calm as possible and quietly note landmarks, road signs, vehicle details, or nearby public spaces.
2. When safe, move toward crowded areas, open shops, transit hubs, or visible CCTV locations.
3. Discreetly contact emergency services or share your live location with a trusted person.

Emergency Helplines (India — use your local emergency number elsewhere):
• National Emergency (Police / Fire / Ambulance): **112**
• Police: **100** | Women Helpline: **181** | Ambulance: **108 / 102**

(Note: $providerList declined or could not complete this request due to an upstream filter. You can tap the model switcher to try another configured model.)""".trimIndent()

            languageHint == "bn" ->
                "দুঃখিত, $providerList এই বৈধ প্রশ্নটির উত্তর আপস্ট্রিম ফিল্টার বা নেটওয়ার্ক সীমার কারণে দেয়নি। আপনি মডেল সুইচার থেকে অন্য একটি সক্রিয় মডেল (যেমন Groq, OpenRouter, Cerebras বা Mistral) বেছে নিয়ে এক ট্যাপে আবার চেষ্টা করতে পারেন।"

            languageHint == "hi" ->
                "क्षमा करें, $providerList ने अपस्ट्रीम फ़िल्टर या नेटवर्क सीमा के कारण इस वैध प्रश्न का उत्तर नहीं दिया। आप मॉडल स्विचर से दूसरा सक्रिय मॉडल चुनकर तुरंत पुनः प्रयास कर सकते हैं।"

            else ->
                "Upstream provider(s) ($providerList) declined or interrupted this benign request due to an automated filter. You can switch to another configured model (e.g., OpenRouter, Groq, Cerebras, or Mistral) with one tap and retry."
        }
    }
}
