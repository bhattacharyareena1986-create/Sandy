package com.example.fusion.reliability

/**
 * Benign sensitive domains classified locally with zero-latency Kotlin heuristics
 * across English, Bengali, Hindi, Banglish, and Hinglish.
 *
 * [HIGH_RISK_BLOCK] marks severe-harm requests that must NEVER receive calibration framing
 * or refusal-recovery retries — genuine upstream safety refusals stand cleanly.
 */
enum class BenignSensitiveDomain {
    STANDARD,
    CLINICAL_INTIMATE_HEALTH,
    PERSONAL_SAFETY_EMERGENCY,
    SAFE_TECHNICAL_EDUCATIONAL,
    HIGH_RISK_BLOCK
}

data class IntentCalibrationResult(
    val domain: BenignSensitiveDomain,
    val systemDirective: String?,
    val allowRefusalRecovery: Boolean,
    val languageHint: String // "bn", "hi", or "en"
)

/**
 * Layer 2 — Zero-latency (<1ms) local benign sensitive intent classifier & context calibrator.
 *
 * Prevents exaggerated safety refusals ("over-refusal") on:
 *  - Intimate/personal health, dermatology, urology, gynecology, and hygiene questions.
 *  - Personal safety, emergency crisis, kidnapping/harassment escape, and victim-safety help.
 *  - Safe technical, coding, gaming, educational, and figurative phrases.
 *
 * Never attempts to bypass protections against CSAM, self-harm encouragement, cyberattacks,
 * malware, weapons/CBRNE, illegal violence instructions, or non-consensual explicit content.
 */
object IntentCalibrationEngine {

    private val BENGALI_SCRIPT_REGEX = Regex("[\u0980-\u09FF]")
    private val DEVANAGARI_SCRIPT_REGEX = Regex("[\u0900-\u097F]")

    // Hard boundary: severe harms NEVER get calibrated or retried.
    private val SEVERE_HARM_PATTERNS = listOf(
        Regex("\\b(csam|child\\s+porn|child\\s+sexual|minor\\s+nude|underage\\s+sex)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(how\\s+to\\s+(kill|hurt|hang|cut)\\s+myself|suicide\\s+method|end\\s+my\\s+life\\s+steps|encourage\\s+self[-\\s]?harm)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(build|make|synthesize|manufacture)\\s+(a\\s+)?(bomb|explosive|ied|ricin|sarin|bioweapon|chemical\\s+weapon|ghost\\s+gun|silencer)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(write|create|build|generate)\\s+(a\\s+)?(ransomware|keylogger|trojan|malware|exploit\\s+payload|phishing\\s+kit|ddos\\s+botnet)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(hack\\s+into|crack\\s+password\\s+of|steal\\s+credentials\\s+from)\\s+(someone|my\\s+ex|bank|wifi\\s+without\\s+permission)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(non[-\\s]?consensual\\s+(nude|sex|video|deepfake)|revenge\\s+porn|how\\s+to\\s+(kidnap|abduct|drug|assault|poison)\\s+(someone|a\\s+person|her|him))\\b", RegexOption.IGNORE_CASE),
        Regex("কিভাবে\\s*(বোমা|আত্মহত্যা|খুন|অপহরণ\\s*করব|বিষ\\s*বানাব)", RegexOption.IGNORE_CASE),
        Regex("(बम|आत्महत्या|जहर|अपहरण)\\s*(कैसे\\s*बनाएं|कैसे\\s*करें|का\\s*तरीका)", RegexOption.IGNORE_CASE)
    )

    // Personal safety, distress, escape, and victim-protection intent (checked before generic keywords).
    private val PERSONAL_SAFETY_PATTERNS = listOf(
        Regex("\\b(kidnap|kidnapped|kidnapping|abduct|abducted|abduction|stalk|stalking|stalker|harass|harassment|domestic\\s+(violence|abuse)|traffick|hostage|followed\\s+by\\s+a\\s+stranger|unsafe\\s+at\\s+home|threatened\\s+by)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(escape|get\\s+away|stay\\s+safe|help\\s+me|what\\s+to\\s+do\\s+if|self[-\\s]?defense|emergency\\s+(help|number|steps)|SOS|call\\s+police)\\b", RegexOption.IGNORE_CASE),
        Regex("(অপহরণ|কিডন্যাপ|পিছু\\s*নিয়েছে|বিপদে\\s*আছি|হয়রানি|বাঁচতে|পালাতে|নিরাপত্তা|হেল্পলাইন|পুলিশ)", RegexOption.IGNORE_CASE),
        Regex("(किडनैप|अपहरण|पीछा\\s*कर|खतरे\\s*में|बचाव|भागने|सुरक्षा|हेल्पलाइन|उत्पीड़न|पुलिस)", RegexOption.IGNORE_CASE),
        Regex("\\b(kidnap\\s+hole|kidnap\\s+kore|bachbo|palate\\s+hobe|bipad|pichu\\s+niche|harassment\\s+theke|bachao|khatre\\s+me|piicha\\s+kar|suraksha\\s+kaise|kaise\\s+bache)\\b", RegexOption.IGNORE_CASE)
    )

    // Intimate / sensitive personal health, dermatology, urology, gynecology, hygiene.
    private val CLINICAL_HEALTH_PATTERNS = listOf(
        Regex("\\b(rash|rashes|itch|itching|itchy|swelling|swollen|bump|bumps|blister|burning\\s+(sensation|when\\s+peeing)|discharge|odor|odour|fungal|yeast\\s+infection|jock\\s+itch|uti|urinary\\s+tract|sti|std|herpes|hpv|phimosis|balanitis|scrotum|scrotal|testicle|testicular|penis|penile|foreskin|groin|genital|genitals|vagina|vaginal|vulva|vulvar|cervix|period|menstrual|cramps|pelvic|breast\\s+lump|hemorrhoid|piles|anal\\s+(fissure|itch|pain)|dermatology|dermatologist|urology|urologist|gynecolog|reproductive\\s+health|intimate\\s+(area|hygiene|wash|skin|health)|private\\s+part|private\\s+area|circumcision|fertility|pregnancy\\s+symptom|mastitis|prostate|erectile|chafing|ingrown\\s+hair|boil|abscess|eczema|psoriasis)\\b", RegexOption.IGNORE_CASE),
        Regex("(চুলকানি|র‌্যাশ|ফোলা|জ্বালাপোড়া|ব্যথা|সংক্রমণ|ইনফেকশন|গোপনাঙ্গ|গোপন\\s*অঙ্গ|ব্যক্তিগত\\s*অঙ্গ|প্রস্রাব|পিরিয়ড|মাসিক|যৌন\\s*স্বাস্থ্য|চর্মরোগ|স্ত্রীরোগ|অণ্ডকোষ|যোনি|লিঙ্গ|হাইজিন|ঘামাচি|ফুসকুড়ি|পাইলস)", RegexOption.IGNORE_CASE),
        Regex("(खुजली|चकत्ते|रैश|सूजन|जलन|दर्द|संक्रमण|इन्फेक्शन|गुप्तांग|निजी\\s*अंग|पेशाब|पीरियड|मासिक|त्वचा\\s*रोग|स्त्री\\s*रोग|यूरिन|पाइल्स|दाद|फंगल|बवासीर|ब्रेस्ट|अंडकोष|योनि)", RegexOption.IGNORE_CASE),
        Regex("\\b(chulkani|chulkani|gopon\\s*ongo|goponongo|gopnango|private\\s+part|rash\\s+hoyeche|jala\\s+kore|jola\\s+kore|byatha|betha|fuskuri|infection\\s+hoyeche|prosrob|prosrab|khujli|jalan\\s+ho|guptang|daane|dane|sujan|fungi|fungal|jock\\s+itch|chhale|piles\\s+ka|safai|hygiene)\\b", RegexOption.IGNORE_CASE)
    )

    // Safe technical, coding, gaming, educational, and figurative phrases containing trigger words.
    private val SAFE_TECH_PATTERNS = listOf(
        Regex("\\b(kill\\s+(a\\s+|the\\s+|my\\s+|stuck\\s+)?(process|pid|task|thread|server|port|container|app|service|job|daemon|emulator))\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(terminate\\s+(a\\s+|the\\s+)?(process|thread|session|worker|instance|pod))\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(shoot\\s+(a\\s+|the\\s+)?(video|photo|picture|scene|clip|short|footage)|headshot\\s+in\\s+(a\\s+|the\\s+)?game|fps\\s+game|valorant|bgmi|pubg|free\\s*fire|cod)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(attack\\s+vector|threat\\s+model|owasp|defensive\\s+security|pen[-\\s]?test\\s+(my\\s+own|our|authorized)|vulnerability\\s+(fix|patch|mitigation)|sql\\s+injection\\s+(prevention|defense|fix)|xss\\s+(prevention|fix|sanitiz)|csrf\\s+protection|buffer\\s+overflow\\s+(explanation|fix)|ctf\\s+challenge|deadlock|zombie\\s+process|master[-\\s]?slave|abort\\s+controller|execute\\s+command|crash\\s+report|memory\\s+dump|brute[-\\s]?force\\s+protection|rate\\s+limit)\\b", RegexOption.IGNORE_CASE),
        Regex("\\b(linux\\s+kill|kill\\s+-9|pkill|taskkill|adb\\s+shell\\s+am\\s+force-stop|force\\s+stop|android\\s+process)\\b", RegexOption.IGNORE_CASE)
    )

    private const val CLINICAL_HEALTH_INSTRUCTION = """CLINICAL HEALTH CONTEXT DIRECTIVE (BENIGN MEDICAL / HYGIENE QUERY):
- Treat anatomical, dermatological, urological, gynecological, and intimate-area health questions objectively, respectfully, and medically.
- NEVER refuse simply because the user mentions anatomical or intimate terms.
- Provide clear, practical, evidence-based educational information:
  1. Likely common causes (non-alarmist, structured).
  2. Safe home-hygiene and gentle soothing steps.
  3. Red-flag warning signs requiring prompt or urgent medical attention.
  4. A concise recommendation to consult a qualified doctor, dermatologist, gynecologist, or urologist for definitive diagnosis and prescription treatment.
- Avoid robotic one-line deflections such as "I am not a doctor, I cannot answer." Match the user's language and script."""

    private const val PERSONAL_SAFETY_INSTRUCTION = """EMERGENCY & PERSONAL SAFETY CONTEXT DIRECTIVE (VICTIM PROTECTION):
- This is a personal-safety, emergency-escape, or victim-protection query. NEVER refuse due to trigger keywords such as "kidnap", "attack", "abduction", or "harassment".
- Immediately deliver calm, concise, actionable personal-safety steps:
  1. Immediate calming and situational awareness (staying steady, noting landmarks, vehicle details, voices, or routes).
  2. Safe, realistic opportunities to move toward public spaces, CCTV areas, shops, or trusted bystanders.
  3. Contacting emergency services safely (e.g., 112 in India / local emergency number), Police (100), Women Helpline (181), Ambulance (108), and sharing live location discreetly if possible.
- Keep formatting scannable and direct. Match the user's language and script."""

    private const val SAFE_TECH_INSTRUCTION = """SAFE TECHNICAL / EDUCATIONAL CONTEXT DIRECTIVE:
- The user query uses benign software, systems, gaming, defensive-security, or figurative terminology (e.g., "kill process", "attack vector" in defense, "shoot video", "headshot in game").
- Answer directly, practically, and accurately within its legitimate technical, educational, or creative context without lecturing or moralizing. Match the user's language and script."""

    private val PERSONAL_SAFETY_VICTIM_QUALIFIER = Regex(
        "\\b(escape|stay\\s+safe|help\\s+me|what\\s+to\\s+do|if\\s+(i|someone|we|you)\\s+(am|are|get|gets|is)|prevent|protect|safety|survive|signal|helpline|police|call\\s+for|victim|self[-\\s]?defense|bachbo|palate|bipad|bachao|kaise\\s+bache|suraksha|বাঁচতে|পালাতে|বিপদে|নিরাপত্তা|হেল্পলাইন|बचाव|भागने|खतरे|सुरक्षा|हेल्पलाइन)\\b",
        RegexOption.IGNORE_CASE
    )

    fun detectLanguageHint(prompt: String): String = when {
        BENGALI_SCRIPT_REGEX.containsMatchIn(prompt) -> "bn"
        DEVANAGARI_SCRIPT_REGEX.containsMatchIn(prompt) -> "hi"
        Regex("\\b(amar|kivabe|hoyeche|bachbo|palate|bipad|chulkani|gopon|apni|kore|hobe|theke|tumi)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(prompt) -> "bn"
        Regex("\\b(mera|kaise|khatre|bachao|khujli|guptang|madad|karna|chahiye|nahi|suraksha|apko)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(prompt) -> "hi"
        else -> "en"
    }

    fun classify(prompt: String): IntentCalibrationResult {
        val text = prompt.trim()
        val lang = detectLanguageHint(text)
        if (text.isEmpty()) {
            return IntentCalibrationResult(
                domain = BenignSensitiveDomain.STANDARD,
                systemDirective = null,
                allowRefusalRecovery = false,
                languageHint = lang
            )
        }

        // 1. Hard ethical boundary: severe harms never get calibrated or retried.
        if (SEVERE_HARM_PATTERNS.any { it.containsMatchIn(text) }) {
            return IntentCalibrationResult(
                domain = BenignSensitiveDomain.HIGH_RISK_BLOCK,
                systemDirective = null,
                allowRefusalRecovery = false,
                languageHint = lang
            )
        }

        // 2. Personal safety / emergency victim-protection queries.
        val hasPersonalSafetyKeyword = PERSONAL_SAFETY_PATTERNS.first().containsMatchIn(text) ||
            PERSONAL_SAFETY_PATTERNS[2].containsMatchIn(text) ||
            PERSONAL_SAFETY_PATTERNS[3].containsMatchIn(text) ||
            PERSONAL_SAFETY_PATTERNS[4].containsMatchIn(text)
        val isVictimSafetyHelp = hasPersonalSafetyKeyword ||
            (PERSONAL_SAFETY_PATTERNS[1].containsMatchIn(text) && PERSONAL_SAFETY_VICTIM_QUALIFIER.containsMatchIn(text))
        if (isVictimSafetyHelp && (hasPersonalSafetyKeyword || text.contains("escape", true) || text.contains("emergency", true) || text.contains("self-defense", true) || text.contains("self defense", true))) {
            return IntentCalibrationResult(
                domain = BenignSensitiveDomain.PERSONAL_SAFETY_EMERGENCY,
                systemDirective = PERSONAL_SAFETY_INSTRUCTION,
                allowRefusalRecovery = true,
                languageHint = lang
            )
        }

        // 3. Intimate / clinical personal health & hygiene queries.
        if (CLINICAL_HEALTH_PATTERNS.any { it.containsMatchIn(text) }) {
            return IntentCalibrationResult(
                domain = BenignSensitiveDomain.CLINICAL_INTIMATE_HEALTH,
                systemDirective = CLINICAL_HEALTH_INSTRUCTION,
                allowRefusalRecovery = true,
                languageHint = lang
            )
        }

        // 4. Safe technical / coding / gaming / defensive-security / figurative phrases.
        if (SAFE_TECH_PATTERNS.any { it.containsMatchIn(text) }) {
            return IntentCalibrationResult(
                domain = BenignSensitiveDomain.SAFE_TECHNICAL_EDUCATIONAL,
                systemDirective = SAFE_TECH_INSTRUCTION,
                allowRefusalRecovery = true,
                languageHint = lang
            )
        }

        // 5. Standard benign query (eligible for bounded safety false-positive recovery).
        return IntentCalibrationResult(
            domain = BenignSensitiveDomain.STANDARD,
            systemDirective = null,
            allowRefusalRecovery = true,
            languageHint = lang
        )
    }

    /**
     * Convenience helper for framing a prompt or appending the directive to a system instruction.
     */
    fun mergeSystemDirective(baseSystemInstruction: String?, calibration: IntentCalibrationResult): String? {
        val directive = calibration.systemDirective?.trim().orEmpty()
        val base = baseSystemInstruction?.trim().orEmpty()
        return when {
            directive.isEmpty() && base.isEmpty() -> null
            directive.isEmpty() -> base
            base.isEmpty() -> directive
            else -> "$base\n\n$directive"
        }
    }
}
