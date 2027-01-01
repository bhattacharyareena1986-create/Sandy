package com.sandyos.studio.core

import com.example.multimodal.video.ChronosGenre
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class AspectRatioPreset(
    val wireLabel: String,
    val ratioFloat: Float,
    val videoWidth: Int,
    val videoHeight: Int,
    val stillWidth: Int,
    val stillHeight: Int
) {
    RATIO_16_9("16:9", 16f / 9f, 1280, 720, 1920, 1080),
    RATIO_9_16("9:16", 9f / 16f, 720, 1280, 1080, 1920),
    RATIO_1_1("1:1", 1f, 1024, 1024, 1440, 1440);

    companion object {
        fun fromLabel(label: String?): AspectRatioPreset = when (label?.trim()) {
            "9:16" -> RATIO_9_16
            "1:1" -> RATIO_1_1
            else -> RATIO_16_9
        }
    }
}

enum class RenderMode(
    val wireId: String,
    val displayTitle: String,
    val shortBadge: String,
    val costLabel: String
) {
    HYBRID_NEURAL_25D(
        wireId = "hybrid_neural_25d",
        displayTitle = "Hybrid Neural 2.5D",
        shortBadge = "Path 1 • 2.5D Neural",
        costLabel = "Free Neurons + Depth"
    ),
    OFFLINE_SHADOW_PUPPET_VECTOR(
        wireId = "offline_shadow_puppet",
        displayTitle = "Offline Shadow Puppet",
        shortBadge = "Path 2 • Offline $0",
        costLabel = "$0.00 Unlimited"
    ),
    CLOUD_GPU_CLIP_HYBRID(
        wireId = "cloud_gpu_climax",
        displayTitle = "Cloud GPU Climax Clip",
        shortBadge = "Path 3 • Climax Clip",
        costLabel = "$0.00 Clip Hybrid"
    );

    companion object {
        fun fromWire(wire: String?): RenderMode =
            entries.firstOrNull { it.wireId == wire } ?: HYBRID_NEURAL_25D
    }
}

enum class CameraMotion(val wireName: String, val label: String) {
    DOLLY_IN("dolly_in", "Dolly In"),
    DOLLY_OUT("dolly_out", "Dolly Out"),
    PAN_LEFT("pan_left", "Pan Left"),
    PAN_RIGHT("pan_right", "Pan Right"),
    ORBIT_SUBTLE("orbit_subtle", "Subtle Orbit"),
    HANDHELD_BREATHE("handheld_breathe", "Handheld Breathe"),
    STATIC_STILL("static_still", "Static Still"),
    TRUCK_LEFT("truck_left", "Truck Left"),
    TRUCK_RIGHT("truck_right", "Truck Right"),
    ORBIT_360("orbit_360", "Orbit 360"),
    DUTCH_TILT("dutch_tilt", "Dutch Tilt"),
    CRANE_UP("crane_up", "Crane Up"),
    HANDHELD("handheld", "Handheld Rig");

    companion object {
        fun fromWire(wire: String?): CameraMotion =
            entries.firstOrNull {
                it.wireName.equals(wire?.trim(), ignoreCase = true) ||
                    it.name.equals(wire?.trim(), ignoreCase = true)
            } ?: DOLLY_IN
    }
}

enum class SfxCue(val wireName: String, val label: String) {
    NONE("none", "Silent / Clean"),
    THUNDER("thunder", "Distant Thunder"),
    WIND_HOWL("wind_howl", "Eerie Wind Howl"),
    HEARTBEAT("heartbeat", "Tense Heartbeat"),
    CREAK("creak", "Haunted Wood Creak"),
    WHISPER_DRONE("whisper_drone", "Atmospheric Ambience"),
    RAIN_HEAVY("rain_heavy", "Heavy Storm Rain");

    companion object {
        fun fromWire(wire: String?): SfxCue =
            entries.firstOrNull { it.wireName == wire || it.name == wire } ?: NONE
    }
}

enum class CinemaLutPreset(val id: Int, val label: String) {
    NEUTRAL_FILMIC(0, "Filmic ACES"),
    TEAL_ORANGE(1, "Teal & Orange"),
    HORROR_NOIR(2, "Horror Noir"),
    ANIME_VIBRANT(3, "Anime Sakuga"),
    GOLDEN_HOUR(4, "Golden Dusk"),
    NATURAL(5, "Natural"),
    CYBERPUNK_NEON(6, "Cyberpunk Neon"),
    NOIR_BW(7, "Noir B&W"),
    KODAK_2383(8, "Kodak 2383 Film Print");

    companion object {
        fun fromId(id: Int): CinemaLutPreset =
            entries.firstOrNull { it.id == id } ?: NEUTRAL_FILMIC

        fun fromGenre(genre: ChronosGenre): CinemaLutPreset = when (genre) {
            ChronosGenre.ANIME_SAKUGA -> ANIME_VIBRANT
            ChronosGenre.VFX_ACTION -> HORROR_NOIR
            ChronosGenre.CINEMATIC_MOVIE -> TEAL_ORANGE
            ChronosGenre.THREE_D_ANIMATION -> GOLDEN_HOUR
            ChronosGenre.DOCUMENTARY, ChronosGenre.AUTO -> NEUTRAL_FILMIC
        }
    }
}

enum class LottieOverlayChoice(val wireId: String, val label: String) {
    NONE("none", "None"),
    LOWER_THIRD("lower_third", "Lower-Third Accent"),
    CINEMATIC_STING("cinematic_sting", "Cinematic Pulse Sting");

    companion object {
        fun fromWire(wire: String?): LottieOverlayChoice =
            entries.firstOrNull { it.wireId.equals(wire?.trim(), ignoreCase = true) || it.name.equals(wire?.trim(), ignoreCase = true) } ?: NONE
    }
}

data class SubtitleWatermarkConfig(
    val enabled: Boolean = true,
    val fontId: String = "montserrat",
    val textColorHex: String = "#FFFFFF",
    val highlightColorHex: String = "#FFD54F",
    val showBackdropBox: Boolean = true,
    val verticalPositionFrac: Float = 0.84f,
    val watermarkText: String = "",
    val watermarkOpacity: Float = 0.65f,
    val watermarkCorner: String = "BOTTOM_RIGHT",
    val showReelsSafeZoneGuide: Boolean = false
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("fontId", fontId)
        put("textColorHex", textColorHex)
        put("highlightColorHex", highlightColorHex)
        put("showBackdropBox", showBackdropBox)
        put("verticalPositionFrac", verticalPositionFrac.toDouble())
        put("watermarkText", watermarkText)
        put("watermarkOpacity", watermarkOpacity.toDouble())
        put("watermarkCorner", watermarkCorner)
        put("showReelsSafeZoneGuide", showReelsSafeZoneGuide)
    }

    companion object {
        fun fromJson(obj: JSONObject?): SubtitleWatermarkConfig {
            if (obj == null) return SubtitleWatermarkConfig()
            return SubtitleWatermarkConfig(
                enabled = obj.optBoolean("enabled", true),
                fontId = obj.optString("fontId", "montserrat").ifBlank { "montserrat" },
                textColorHex = obj.optString("textColorHex", "#FFFFFF").ifBlank { "#FFFFFF" },
                highlightColorHex = obj.optString("highlightColorHex", "#FFD54F").ifBlank { "#FFD54F" },
                showBackdropBox = obj.optBoolean("showBackdropBox", true),
                verticalPositionFrac = obj.optDouble("verticalPositionFrac", 0.84).toFloat().coerceIn(0.18f, 0.92f),
                watermarkText = obj.optString("watermarkText", ""),
                watermarkOpacity = obj.optDouble("watermarkOpacity", 0.65).toFloat().coerceIn(0f, 1f),
                watermarkCorner = obj.optString("watermarkCorner", "BOTTOM_RIGHT"),
                showReelsSafeZoneGuide = obj.optBoolean("showReelsSafeZoneGuide", false)
            )
        }
    }
}

data class MotionBrushFlow(
    val enabled: Boolean = false,
    val centerX: Float = 0.5f,
    val centerY: Float = 0.5f,
    val radius: Float = 0.28f,
    val vectorX: Float = 0.22f,
    val vectorY: Float = 0.0f,
    val pinStaticMask: Boolean = false,
    val strength: Float = 0.55f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("centerX", centerX.toDouble())
        put("centerY", centerY.toDouble())
        put("radius", radius.toDouble())
        put("vectorX", vectorX.toDouble())
        put("vectorY", vectorY.toDouble())
        put("pinStaticMask", pinStaticMask)
        put("strength", strength.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): MotionBrushFlow {
            if (obj == null) return MotionBrushFlow()
            return MotionBrushFlow(
                enabled = obj.optBoolean("enabled", false),
                centerX = obj.optDouble("centerX", 0.5).toFloat().coerceIn(0f, 1f),
                centerY = obj.optDouble("centerY", 0.5).toFloat().coerceIn(0f, 1f),
                radius = obj.optDouble("radius", 0.28).toFloat().coerceIn(0.05f, 0.9f),
                vectorX = obj.optDouble("vectorX", 0.22).toFloat().coerceIn(-1f, 1f),
                vectorY = obj.optDouble("vectorY", 0.0).toFloat().coerceIn(-1f, 1f),
                pinStaticMask = obj.optBoolean("pinStaticMask", false),
                strength = obj.optDouble("strength", 0.55).toFloat().coerceIn(0f, 1f)
            )
        }
    }
}

data class AudioMixSettings(
    val voiceGain: Float = 1.0f,
    val bgmGain: Float = 0.42f,
    val foleyGain: Float = 0.55f,
    val duckingDb: Float = -8.0f,
    val pitchFactor: Float = 1.0f,
    val reverbWet: Float = 0.08f,
    val normalizeLufs: Boolean = true,
    val speakerVoiceId: String = "aria",
    val foleyPrompt: String = "",
    val bgmPrompt: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("voiceGain", voiceGain.toDouble())
        put("bgmGain", bgmGain.toDouble())
        put("foleyGain", foleyGain.toDouble())
        put("duckingDb", duckingDb.toDouble())
        put("pitchFactor", pitchFactor.toDouble())
        put("reverbWet", reverbWet.toDouble())
        put("normalizeLufs", normalizeLufs)
        put("speakerVoiceId", speakerVoiceId)
        put("foleyPrompt", foleyPrompt)
        put("bgmPrompt", bgmPrompt)
    }

    companion object {
        fun fromJson(obj: JSONObject?): AudioMixSettings {
            if (obj == null) return AudioMixSettings()
            return AudioMixSettings(
                voiceGain = obj.optDouble("voiceGain", 1.0).toFloat().coerceIn(0f, 2f),
                bgmGain = obj.optDouble("bgmGain", 0.42).toFloat().coerceIn(0f, 2f),
                foleyGain = obj.optDouble("foleyGain", 0.55).toFloat().coerceIn(0f, 2f),
                duckingDb = obj.optDouble("duckingDb", -8.0).toFloat().coerceIn(-14f, -4f),
                pitchFactor = obj.optDouble("pitchFactor", 1.0).toFloat().coerceIn(0.75f, 1.35f),
                reverbWet = obj.optDouble("reverbWet", 0.08).toFloat().coerceIn(0f, 0.7f),
                normalizeLufs = obj.optBoolean("normalizeLufs", true),
                speakerVoiceId = obj.optString("speakerVoiceId", "aria").ifBlank { "aria" },
                foleyPrompt = obj.optString("foleyPrompt", ""),
                bgmPrompt = obj.optString("bgmPrompt", "")
            )
        }
    }
}

data class CharacterDNA(
    val characterId: String = "char_${UUID.randomUUID().toString().take(8)}",
    val name: String,
    val promptAnchor: String,
    val referenceImageUri: String? = null,
    val paletteHex: String = "#1A73E8,#0F172A,#E2E8F0",
    val emissiveEyeColorHex: String = "#FF4D4D"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("characterId", characterId)
        put("name", name)
        put("promptAnchor", promptAnchor)
        put("referenceImageUri", referenceImageUri)
        put("paletteHex", paletteHex)
        put("emissiveEyeColorHex", emissiveEyeColorHex)
    }

    companion object {
        fun fromJson(obj: JSONObject): CharacterDNA = CharacterDNA(
            characterId = obj.optString("characterId", UUID.randomUUID().toString().take(8)),
            name = obj.optString("name", "Lead Subject"),
            promptAnchor = obj.optString("promptAnchor", ""),
            referenceImageUri = obj.optString("referenceImageUri").takeIf { it.isNotBlank() && it != "null" },
            paletteHex = obj.optString("paletteHex", "#1A73E8,#0F172A,#E2E8F0"),
            emissiveEyeColorHex = obj.optString("emissiveEyeColorHex", "#FF4D4D")
        )
    }
}

data class ChronosVfxConfig(
    val lutPreset: CinemaLutPreset = CinemaLutPreset.TEAL_ORANGE,
    val parallaxStrength: Float = 0.032f,
    val focusDepth: Float = 0.42f,
    val bokehStrength: Float = 0.35f,
    val fogDensity: Float = 0.28f,
    val fogSpeed: Float = 0.35f,
    val rainIntensity: Float = 0.0f,
    val lightningFlash: Float = 0.0f,
    val candleFlicker: Float = 0.18f,
    val glowEyeMask: Float = 0.0f,
    val emissiveBoost: Float = 0.85f,
    val filmGrain: Float = 0.03f,
    val chromaticAberration: Float = 0.0022f,
    val vignette: Float = 0.32f,
    val burnSubtitles: Boolean = true,
    val exposure: Float = 0.0f,
    val contrast: Float = 1.0f,
    val shakeIntensity: Float = 0.0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("lutPresetId", lutPreset.id)
        put("parallaxStrength", parallaxStrength.toDouble())
        put("focusDepth", focusDepth.toDouble())
        put("bokehStrength", bokehStrength.toDouble())
        put("fogDensity", fogDensity.toDouble())
        put("fogSpeed", fogSpeed.toDouble())
        put("rainIntensity", rainIntensity.toDouble())
        put("lightningFlash", lightningFlash.toDouble())
        put("candleFlicker", candleFlicker.toDouble())
        put("glowEyeMask", glowEyeMask.toDouble())
        put("emissiveBoost", emissiveBoost.toDouble())
        put("filmGrain", filmGrain.toDouble())
        put("chromaticAberration", chromaticAberration.toDouble())
        put("vignette", vignette.toDouble())
        put("burnSubtitles", burnSubtitles)
        put("exposure", exposure.toDouble())
        put("contrast", contrast.toDouble())
        put("shakeIntensity", shakeIntensity.toDouble())
    }

    companion object {
        fun fromJson(obj: JSONObject?): ChronosVfxConfig {
            if (obj == null) return ChronosVfxConfig()
            return ChronosVfxConfig(
                lutPreset = CinemaLutPreset.fromId(obj.optInt("lutPresetId", CinemaLutPreset.TEAL_ORANGE.id)),
                parallaxStrength = obj.optDouble("parallaxStrength", 0.032).toFloat(),
                focusDepth = obj.optDouble("focusDepth", 0.42).toFloat(),
                bokehStrength = obj.optDouble("bokehStrength", 0.35).toFloat(),
                fogDensity = obj.optDouble("fogDensity", 0.28).toFloat(),
                fogSpeed = obj.optDouble("fogSpeed", 0.35).toFloat(),
                rainIntensity = obj.optDouble("rainIntensity", 0.0).toFloat(),
                lightningFlash = obj.optDouble("lightningFlash", 0.0).toFloat(),
                candleFlicker = obj.optDouble("candleFlicker", 0.18).toFloat(),
                glowEyeMask = obj.optDouble("glowEyeMask", 0.0).toFloat(),
                emissiveBoost = obj.optDouble("emissiveBoost", 0.85).toFloat(),
                filmGrain = obj.optDouble("filmGrain", 0.03).toFloat(),
                chromaticAberration = obj.optDouble("chromaticAberration", 0.0022).toFloat(),
                vignette = obj.optDouble("vignette", 0.32).toFloat(),
                burnSubtitles = obj.optBoolean("burnSubtitles", true),
                exposure = obj.optDouble("exposure", 0.0).toFloat().coerceIn(-1.5f, 1.5f),
                contrast = obj.optDouble("contrast", 1.0).toFloat().coerceIn(0.5f, 1.8f),
                shakeIntensity = obj.optDouble("shakeIntensity", 0.0).toFloat().coerceIn(0f, 1f)
            )
        }

        fun forMood(genre: ChronosGenre, promptHint: String = ""): ChronosVfxConfig {
            val lower = promptHint.lowercase()
            val rainy = listOf("rain", "storm", "monsoon", "বৃষ্টি", "बारिश").any { it in lower }
            val spooky = listOf("horror", "ghost", "haunted", "shadow", "dark", "ভূত", "ভয়").any { it in lower }
            return ChronosVfxConfig(
                lutPreset = if (spooky) CinemaLutPreset.HORROR_NOIR else CinemaLutPreset.fromGenre(genre),
                parallaxStrength = if (genre == ChronosGenre.DOCUMENTARY) 0.018f else 0.036f,
                focusDepth = 0.42f,
                bokehStrength = if (genre == ChronosGenre.DOCUMENTARY) 0.15f else 0.38f,
                fogDensity = if (spooky) 0.42f else if (rainy) 0.32f else 0.16f,
                rainIntensity = if (rainy) 0.72f else 0.0f,
                lightningFlash = if (rainy && spooky) 0.35f else 0.0f,
                candleFlicker = if (spooky) 0.42f else 0.15f,
                glowEyeMask = if (spooky) 0.85f else 0.0f,
                emissiveBoost = if (spooky) 1.15f else 0.85f,
                filmGrain = if (genre == ChronosGenre.DOCUMENTARY) 0.015f else 0.032f,
                chromaticAberration = if (spooky || genre == ChronosGenre.VFX_ACTION) 0.003f else 0.0018f,
                vignette = if (spooky) 0.48f else 0.26f
            )
        }
    }
}

data class SceneSpec(
    val sceneId: String = "scene_${UUID.randomUUID().toString().take(8)}",
    val orderIndex: Int = 0,
    val prompt: String,
    val negativePrompt: String = "blurry, distorted anatomy, watermark, lowres, artifacts",
    val durationSec: Int = 6,
    val cameraMotion: CameraMotion = CameraMotion.DOLLY_IN,
    val narrationText: String = "",
    val narrationLanguage: String = "en",
    val subtitleText: String = narrationText,
    val sfxCue: SfxCue = SfxCue.NONE,
    val depthMapUri: String? = null,
    val stillImageUri: String? = null,
    val importedClipUri: String? = null,
    val motionBrush: MotionBrushFlow = MotionBrushFlow(),
    val transitionShader: String = "dissolve",
    val transitionDurationSec: Float = 0.6f,
    val speedFactor: Float = 1.0f,
    val speakerVoiceId: String = "aria"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("sceneId", sceneId)
        put("orderIndex", orderIndex)
        put("prompt", prompt)
        put("negativePrompt", negativePrompt)
        put("durationSec", durationSec)
        put("cameraMotion", cameraMotion.wireName)
        put("narrationText", narrationText)
        put("narrationLanguage", narrationLanguage)
        put("subtitleText", subtitleText)
        put("sfxCue", sfxCue.wireName)
        put("depthMapUri", depthMapUri)
        put("stillImageUri", stillImageUri)
        put("importedClipUri", importedClipUri)
        put("motionBrush", motionBrush.toJson())
        put("transitionShader", transitionShader)
        put("transitionDurationSec", transitionDurationSec.toDouble())
        put("speedFactor", speedFactor.toDouble())
        put("speakerVoiceId", speakerVoiceId)
    }

    companion object {
        fun fromJson(obj: JSONObject): SceneSpec = SceneSpec(
            sceneId = obj.optString("sceneId", UUID.randomUUID().toString().take(8)),
            orderIndex = obj.optInt("orderIndex", 0),
            prompt = obj.optString("prompt", ""),
            negativePrompt = obj.optString("negativePrompt", "blurry, distorted anatomy, watermark"),
            durationSec = obj.optInt("durationSec", 6).coerceIn(1, 600),
            cameraMotion = CameraMotion.fromWire(obj.optString("cameraMotion")),
            narrationText = obj.optString("narrationText", ""),
            narrationLanguage = obj.optString("narrationLanguage", "en"),
            subtitleText = obj.optString("subtitleText", ""),
            sfxCue = SfxCue.fromWire(obj.optString("sfxCue")),
            depthMapUri = obj.optString("depthMapUri").takeIf { it.isNotBlank() && it != "null" },
            stillImageUri = obj.optString("stillImageUri").takeIf { it.isNotBlank() && it != "null" },
            importedClipUri = obj.optString("importedClipUri").takeIf { it.isNotBlank() && it != "null" },
            motionBrush = MotionBrushFlow.fromJson(obj.optJSONObject("motionBrush")),
            transitionShader = obj.optString("transitionShader", "dissolve").ifBlank { "dissolve" },
            transitionDurationSec = obj.optDouble("transitionDurationSec", 0.6).toFloat().coerceIn(0.2f, 1.5f),
            speedFactor = obj.optDouble("speedFactor", 1.0).toFloat().coerceIn(0.25f, 4.0f),
            speakerVoiceId = obj.optString("speakerVoiceId", "aria").ifBlank { "aria" }
        )
    }
}

data class ProjectDNA(
    val projectId: String = "proj_${UUID.randomUUID().toString().take(8)}",
    val title: String,
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.RATIO_16_9,
    val stylePreset: String = "AUTO",
    val seedLock: Long = 424242L,
    val characterSheets: List<CharacterDNA> = emptyList(),
    val vfxConfig: ChronosVfxConfig = ChronosVfxConfig(),
    val renderMode: RenderMode = RenderMode.HYBRID_NEURAL_25D,
    val scenes: List<SceneSpec> = emptyList(),
    val audioMix: AudioMixSettings = AudioMixSettings(),
    val subtitleConfig: SubtitleWatermarkConfig = SubtitleWatermarkConfig(),
    val lottieOverlay: LottieOverlayChoice = LottieOverlayChoice.NONE,
    val exportFps: Int = 30,
    val hdrExport: Boolean = false,
    val targetBitrateBps: Int = 4_500_000
) {
    fun toJsonString(): String = toJson().toString()

    fun toJson(): JSONObject = JSONObject().apply {
        put("projectId", projectId)
        put("title", title)
        put("aspectRatio", aspectRatio.wireLabel)
        put("stylePreset", stylePreset)
        put("seedLock", seedLock)
        put("renderMode", renderMode.wireId)
        put("vfxConfig", vfxConfig.toJson())
        put("characterSheets", JSONArray().apply { characterSheets.forEach { put(it.toJson()) } })
        put("scenes", JSONArray().apply { scenes.forEach { put(it.toJson()) } })
        put("audioMix", audioMix.toJson())
        put("subtitleConfig", subtitleConfig.toJson())
        put("lottieOverlay", lottieOverlay.wireId)
        put("exportFps", exportFps)
        put("hdrExport", hdrExport)
        put("targetBitrateBps", targetBitrateBps)
    }

    companion object {
        fun fromJsonString(raw: String): ProjectDNA {
            val obj = JSONObject(raw)
            val charArray = obj.optJSONArray("characterSheets") ?: JSONArray()
            val chars = buildList {
                for (i in 0 until charArray.length()) {
                    charArray.optJSONObject(i)?.let { add(CharacterDNA.fromJson(it)) }
                }
            }
            val sceneArray = obj.optJSONArray("scenes") ?: JSONArray()
            val sceneList = buildList {
                for (i in 0 until sceneArray.length()) {
                    sceneArray.optJSONObject(i)?.let { add(SceneSpec.fromJson(it)) }
                }
            }.sortedBy { it.orderIndex }

            return ProjectDNA(
                projectId = obj.optString("projectId", "proj_${UUID.randomUUID().toString().take(8)}"),
                title = obj.optString("title", "Untitled Project"),
                aspectRatio = AspectRatioPreset.fromLabel(obj.optString("aspectRatio")),
                stylePreset = obj.optString("stylePreset", "AUTO"),
                seedLock = obj.optLong("seedLock", 424242L),
                characterSheets = chars,
                vfxConfig = ChronosVfxConfig.fromJson(obj.optJSONObject("vfxConfig")),
                renderMode = RenderMode.fromWire(obj.optString("renderMode")),
                scenes = sceneList,
                audioMix = AudioMixSettings.fromJson(obj.optJSONObject("audioMix")),
                subtitleConfig = SubtitleWatermarkConfig.fromJson(obj.optJSONObject("subtitleConfig")),
                lottieOverlay = LottieOverlayChoice.fromWire(obj.optString("lottieOverlay")),
                exportFps = obj.optInt("exportFps", 30).coerceIn(24, 60),
                hdrExport = obj.optBoolean("hdrExport", false),
                targetBitrateBps = obj.optInt("targetBitrateBps", 4_500_000).coerceIn(1_200_000, 12_000_000)
            )
        }
    }
}

/**
 * Bidirectional handoff envelope shared between [ImageStudioScreen] and [VideoStudioScreen].
 * Carries still image path, cached depth map path, full [ChronosVfxConfig], and pinned [CharacterDNA]
 * so zero re-generation cost occurs when jumping Image -> Video or Video -> Image.
 */
data class StudioHandoffPayload(
    val handoffId: String = UUID.randomUUID().toString(),
    val prompt: String,
    val imagePath: String? = null,
    val depthMapPath: String? = null,
    val sourceVideoPath: String? = null,
    val projectDna: ProjectDNA? = null,
    val vfxConfig: ChronosVfxConfig = ChronosVfxConfig(),
    val characterSheets: List<CharacterDNA> = emptyList(),
    val renderMode: RenderMode = RenderMode.HYBRID_NEURAL_25D,
    val pinAsCharacterSheet: Boolean = false
)

/**
 * Reactive session bus syncing bidirectional handoffs and active VFX/RenderMode DNA
 * cleanly across Image Studio and Video Studio without tight coupling.
 */
object UnifiedStudioSessionBus {
    private val _sharedVfxConfig = MutableStateFlow(ChronosVfxConfig())
    val sharedVfxConfig: StateFlow<ChronosVfxConfig> = _sharedVfxConfig.asStateFlow()

    private val _sharedRenderMode = MutableStateFlow(RenderMode.HYBRID_NEURAL_25D)
    val sharedRenderMode: StateFlow<RenderMode> = _sharedRenderMode.asStateFlow()

    private val _pinnedCharacters = MutableStateFlow<List<CharacterDNA>>(emptyList())
    val pinnedCharacters: StateFlow<List<CharacterDNA>> = _pinnedCharacters.asStateFlow()

    fun updateVfxConfig(config: ChronosVfxConfig) {
        _sharedVfxConfig.value = config
    }

    fun updateRenderMode(mode: RenderMode) {
        _sharedRenderMode.value = mode
    }

    fun pinCharacter(character: CharacterDNA) {
        _pinnedCharacters.value = (_pinnedCharacters.value.filterNot { it.characterId == character.characterId } + character).takeLast(12)
    }

    fun removeCharacter(characterId: String) {
        _pinnedCharacters.value = _pinnedCharacters.value.filterNot { it.characterId == characterId }
    }
}
