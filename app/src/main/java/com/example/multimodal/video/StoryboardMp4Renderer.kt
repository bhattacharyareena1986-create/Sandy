package com.example.multimodal.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import com.example.media.MediaExportHelper
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.image.VisualIntentMode
import com.example.multimodal.image.VisualPromptArchitect
import com.example.providers.GatewayAuthCredential
import com.example.providers.SmartGatewayAdapter
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Path B: $0.00 Free AI Storyboard-to-Cinema MP4 Renderer for CHRONOS APEX-V.
 *
 *  Step 1) Generates cohesive HD keyframes per distinct visual beat via LUMINA APEX-X ImageProviderRouter.
 *  Step 2) Synthesizes natural EN/BN/HI voiceover audio + standardizes via [ChronosAudioMixer]
 *          to 48,000 Hz stereo PCM mixed with a soft genre-matched ducking ambient bed.
 *  Step 3) Renders chunked <=60s chapters using a streaming 2-bitmap sliding window and exact
 *          millisecond constant-frame-rate PTS timestamps (`KEY_MAX_B_FRAMES = 0`).
 *  Step 4) Stitches chapters and applies [ChronosGlVfxEffect] via Media3 [VideoRenderPipeline.stitchChaptersWithMedia3]
 *          into permanent private `filesDir/generated_videos`.
 */
class StoryboardMp4Renderer(
    private val context: Context,
    private val imageRouter: ImageProviderRouter,
    private val credentialStore: SecureCredentialStore,
    private val gatewayBaseUrlProvider: () -> String,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(110, TimeUnit.SECONDS)
        .build(),
    private val keyframeGenerator: (suspend (VisualBlueprint, LuminaAspectSpec, String?) -> Result<File>)? = null,
    private val authCredentialProvider: (suspend (forceRefresh: Boolean) -> GatewayAuthCredential?)? = null
) {
    internal val configuredHttpClient: OkHttpClient get() = httpClient
    private suspend fun resolveGatewayCredential(forceRefresh: Boolean = false): GatewayAuthCredential? {
        val masterToken = credentialStore.getGatewayClientToken()?.trim().orEmpty()
        if (masterToken.isNotEmpty()) {
            return GatewayAuthCredential(
                token = masterToken,
                authMode = SmartGatewayAdapter.AUTH_MODE_MASTER_TOKEN
            )
        }
        return authCredentialProvider?.invoke(forceRefresh)?.takeIf { it.token.isNotBlank() }
    }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    @Volatile
    var lastRenderUsedSingleKeyframeFallback: Boolean = false
        private set

    suspend fun render(
        plan: CinemaProductionPlan,
        aspectRatio: String,
        referenceImagePath: String? = null,
        exactSceneDurationsMs: List<Long>? = null,
        chapters: List<VideoChapterPlan>? = null,
        genre: ChronosGenre = ChronosGenre.AUTO,
        voiceoverMuted: Boolean = false,
        debugAllowTitleCardFallback: Boolean = false,
        jobId: String? = null,
        enableVfxShaders: Boolean = false,
        thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR,
        onStage: suspend (status: String, progress: Int, message: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        VideoRenderPipeline.withExclusiveRenderSession {
            lastRenderUsedSingleKeyframeFallback = false
            runCatching {
                val jobStore = if (!jobId.isNullOrBlank()) CarbonVideoJobStore(context) else null
                val safeJobId = jobId?.trim()?.takeIf { it.isNotEmpty() }?.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val resumeDir = safeJobId?.let { File(context.cacheDir, "chronos_resume/$it").apply { mkdirs() } }
                if (!jobId.isNullOrBlank() && jobStore?.isCancelled(jobId) == true) {
                    resumeDir?.deleteRecursively()
                    throw CancellationException("Video job cancelled by user.")
                }

                val (baseW, baseH) = VideoRenderPipeline.resolveAlignedDimensions(aspectRatio)
                val (videoW, videoH) = resolveMemorySafeExportDimensions(context, baseW, baseH)
                val aspectSpec = when (aspectRatio.trim()) {
                    "9:16" -> LuminaAspectSpec.PORTRAIT
                    "1:1" -> LuminaAspectSpec.SQUARE
                    "4:5" -> LuminaAspectSpec.FOUR_FIVE
                    "4:3" -> LuminaAspectSpec.FOUR_THREE
                    else -> LuminaAspectSpec.LANDSCAPE
                }
                val resolvedGenre = if (genre == ChronosGenre.AUTO) {
                    ChronosVfxShaders.detectGenre("${plan.title} ${plan.visualStyleLock}")
                } else {
                    genre
                }
                val sceneDurationsMs = if (exactSceneDurationsMs != null && exactSceneDurationsMs.size == plan.scenes.size) {
                    exactSceneDurationsMs
                } else {
                    plan.scenes.map { (it.durationSec.coerceAtLeast(1)) * 1_000L }
                }
                val resolvedChapters = chapters?.takeIf { it.isNotEmpty() }
                    ?: ChronosSuperMixedFusionDirector.buildChapters(sceneDurationsMs)

                val tempDir = File(context.cacheDir, "video_scenes/chronos_${UUID.randomUUID()}").apply { mkdirs() }

                try {
                    // Step 1 + Step 2 (PARALLEL): Bounded parallel keyframe generation || voiceover audio synthesis
                    val totalScenes = plan.scenes.size
                    val expectedTotalDurationMs = sceneDurationsMs.sum().coerceAtLeast(5_000L)
                    val totalDurationSec = (expectedTotalDurationMs / 1_000L).toInt().coerceAtLeast(1)
                    val gatewayBaseUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
                    val hasGatewayAuth = gatewayBaseUrl.startsWith("https://", ignoreCase = true) &&
                        resolveGatewayCredential(forceRefresh = false) != null
                    val hasCloudImageKey = !credentialStore.getPaidGeminiKey().isNullOrBlank() ||
                        (!credentialStore.getCloudflareAccountId().isNullOrBlank() &&
                            !credentialStore.getCloudflareAiToken().isNullOrBlank()) ||
                        !credentialStore.getPollinationsApiKey().isNullOrBlank() ||
                        hasGatewayAuth
                    val durationCap = maxUniqueKeyframesForDurationSec(totalDurationSec, totalScenes)
                    val maxUniqueFetches = if (hasCloudImageKey || keyframeGenerator != null) {
                        durationCap
                    } else {
                        minOf(4, durationCap)
                    }
                    val keyframeParallelism = if (hasCloudImageKey || keyframeGenerator != null) 2 else 1
                    val keyframeSemaphore = Semaphore(keyframeParallelism)
                    val baseSeed = (plan.title.hashCode() * 31) and 0x7FFFFFFF
                    val hasAnyNarration = !voiceoverMuted && plan.scenes.any {
                        NarrationSanitizer.sanitizeForSpeech(it.narrationText, 260).isNotBlank()
                    }
                    val genrePreferredModels = resolveKeyframePreferredModels(resolvedGenre, thinkingLevel)

                    // Determine unique prompt slots up to maxUniqueFetches deterministically
                    val promptKeyByIndex = plan.scenes.mapIndexed { idx, scene ->
                        if (idx == 0 && !referenceImagePath.isNullOrBlank()) {
                            "REF_0_${scene.visualPromptEn}"
                        } else {
                            scene.visualPromptEn
                        }
                    }
                    val primaryIndexForKey = linkedMapOf<String, Int>()
                    val uniqueIndicesToFetch = mutableListOf<Int>()
                    for (idx in 0 until totalScenes) {
                        val key = promptKeyByIndex[idx]
                        if (key !in primaryIndexForKey && uniqueIndicesToFetch.size < maxUniqueFetches) {
                            primaryIndexForKey[key] = idx
                            uniqueIndicesToFetch.add(idx)
                        }
                    }

                    val completedCounter = AtomicInteger(0)
                    val (fetchedMap, audioFiles) = supervisorScope {
                        val audioDeferred = async {
                            if (!hasAnyNarration) {
                                List<File?>(plan.scenes.size) { null }
                            } else {
                                synthesizeSceneVoiceovers(
                                    scenes = plan.scenes,
                                    sceneDurationsMs = sceneDurationsMs,
                                    totalDurationMs = expectedTotalDurationMs,
                                    languageTag = plan.detectedLanguage,
                                    tempDir = tempDir,
                                    onProgress = { _, _ -> /* Keyframe progress stays primary until audio phase */ }
                                )
                            }
                        }

                        suspend fun fetchSingleKeyframe(idx: Int, activeRefPath: String?): Pair<Int, Result<File>> {
                            val scene = plan.scenes[idx]
                            return keyframeSemaphore.withPermit {
                                if (!jobId.isNullOrBlank() && jobStore?.isCancelled(jobId) == true) {
                                    resumeDir?.deleteRecursively()
                                    throw CancellationException("Video job cancelled by user.")
                                }
                                val doneNow = completedCounter.incrementAndGet()
                                val pct = 14 + ((doneNow.toFloat() / uniqueIndicesToFetch.size.coerceAtLeast(1)) * 44f).toInt()
                                onStage("GENERATING_FRAMES", pct.coerceIn(14, 58), "Generating AI visuals ($doneNow/${uniqueIndicesToFetch.size})...")

                                val checkpointFile = resumeDir?.let { File(it, "keyframe_$idx.img") }
                                if (checkpointFile != null &&
                                    checkpointFile.exists() &&
                                    checkpointFile.length() > 0L &&
                                    BoundedBitmapDecoder.readBounds(checkpointFile).outWidth > 0
                                ) {
                                    return@withPermit idx to Result.success(checkpointFile)
                                }

                                // Keep tight base-seed coherence across shots so hero subject, palette & style stay consistent
                                val sceneSeed = ((baseSeed + (idx % 3) * 17) and 0x7FFFFFFF).let { if (it <= 0) 1 else it }
                                val blueprint = VisualBlueprint(
                                    detectedLanguage = "English",
                                    intentMode = if (!activeRefPath.isNullOrBlank()) {
                                        VisualIntentMode.EDIT_REFERENCE
                                    } else {
                                        VisualIntentMode.GENERATE
                                    },
                                    masterPromptEn = scene.visualPromptEn,
                                    negativePrompt = VisualPromptArchitect.DEFAULT_NEGATIVE_PROMPT,
                                    recommendedSteps = 24,
                                    thinkingSummary = NarrationSanitizer.sanitizeForSubtitle(plan.title, 80)
                                )
                                val backoffMs = longArrayOf(1_500L, 3_000L)
                                var res: Result<File> = Result.failure(IllegalStateException("Not started"))
                                val useSuperMixPool = false
                                for (attempt in 0..backoffMs.size) {
                                    res = when {
                                        keyframeGenerator != null ->
                                            keyframeGenerator.invoke(blueprint, aspectSpec, activeRefPath)
                                        useSuperMixPool ->
                                            imageRouter.routeAndGenerateSuperMix(
                                                blueprint = blueprint,
                                                aspect = aspectSpec,
                                                referenceImagePath = activeRefPath,
                                                preferredModelOrder = genrePreferredModels,
                                                seed = sceneSeed,
                                                includeByokBranch = false
                                            ).map { it.winner.file }
                                        else ->
                                            imageRouter.routeAndGenerate(
                                                blueprint = blueprint,
                                                aspect = aspectSpec,
                                                referenceImagePath = activeRefPath,
                                                preferredModelOrder = genrePreferredModels,
                                                seed = sceneSeed
                                            ).map { it.file }
                                    }
                                    if (res.isSuccess) break
                                    val errText = res.exceptionOrNull()?.localizedMessage.orEmpty()
                                    if (errText.contains("429") && !hasCloudImageKey && uniqueIndicesToFetch.size > 1) {
                                        onStage("GENERATING_FRAMES", pct.coerceIn(14, 58), "Free limit hit — using distinct crop-pan framing...")
                                        break
                                    }
                                    if (attempt < backoffMs.size && keyframeGenerator == null) {
                                        delay(backoffMs[attempt])
                                    } else if (attempt < backoffMs.size && keyframeGenerator != null) {
                                        delay(1L)
                                    }
                                }
                                val generatedFile = res.getOrNull()
                                if (checkpointFile != null &&
                                    generatedFile != null &&
                                    generatedFile.exists() &&
                                    generatedFile.length() > 0L &&
                                    BoundedBitmapDecoder.readBounds(generatedFile).outWidth > 0
                                ) {
                                    val persisted = runCatching {
                                        val tmpCkpt = File(checkpointFile.parentFile, "${checkpointFile.name}.tmp")
                                        generatedFile.copyTo(tmpCkpt, overwrite = true)
                                        if (!tmpCkpt.renameTo(checkpointFile)) {
                                            tmpCkpt.copyTo(checkpointFile, overwrite = true)
                                            tmpCkpt.delete()
                                        }
                                        checkpointFile
                                    }.getOrNull()
                                    if (persisted != null && persisted.exists() && persisted.length() > 0L) {
                                        res = Result.success(persisted)
                                    }
                                }
                                if (keyframeGenerator == null && !hasCloudImageKey && idx < uniqueIndicesToFetch.last()) {
                                    delay(1_200L)
                                }
                                idx to res
                            }
                        }

                        // Generate anchor shot first when multiple shots exist so Shot 0 anchors subject identity across Shots 1..N (V2 fix)
                        val anchorPair = uniqueIndicesToFetch.firstOrNull()?.let { firstIdx ->
                            fetchSingleKeyframe(firstIdx, referenceImagePath)
                        }
                        val shot0HeroPath = anchorPair?.second?.getOrNull()?.absolutePath ?: referenceImagePath
                        val remainingIndices = uniqueIndicesToFetch.drop(1)
                        val remainingJobs = remainingIndices.map { idx ->
                            async { fetchSingleKeyframe(idx, shot0HeroPath) }
                        }

                        val fetchedPairs = buildList {
                            if (anchorPair != null) add(anchorPair)
                            addAll(remainingJobs.awaitAll())
                        }
                        val anyRealSuccess = fetchedPairs.any { it.second.isSuccess }
                        if (!anyRealSuccess && !debugAllowTitleCardFallback) {
                            audioDeferred.cancel()
                        }
                        val resolvedAudios = if (!anyRealSuccess && !debugAllowTitleCardFallback) {
                            List<File?>(plan.scenes.size) { null }
                        } else {
                            if (!hasAnyNarration) {
                                val msg = if (voiceoverMuted) "Voiceover muted — clean silent audio bed..." else "Scenic visuals — clean silent audio bed..."
                                onStage("SYNTHESIZING_AUDIO", 64, msg)
                            } else {
                                onStage("SYNTHESIZING_AUDIO", 64, "Finalizing 48kHz stereo narration...")
                            }
                            audioDeferred.await()
                        }
                        fetchedPairs.toMap() to resolvedAudios
                    }

                    // Rebuild deterministic ordered frame list from parallel results
                    val generatedByPrompt = linkedMapOf<String, File>()
                    val realAiFiles = ArrayList<File>(totalScenes)
                    var lastKeyframeError: Throwable? = null
                    for (idx in uniqueIndicesToFetch) {
                        val res = fetchedMap[idx] ?: continue
                        if (res.isSuccess) {
                            val generated = res.getOrThrow()
                            realAiFiles.add(generated)
                            generatedByPrompt[promptKeyByIndex[idx]] = generated
                        } else {
                            val ex = res.exceptionOrNull()
                            lastKeyframeError = ex
                            com.example.diagnostics.ForensicErrorStore.record(
                                screenTag = "VideoStudio",
                                module = "KEYFRAME",
                                summary = "Keyframe ${idx + 1}/$totalScenes failed after retries: ${ex?.localizedMessage ?: "unknown"}",
                                throwable = ex,
                                providerOrModel = "ImageProviderRouter"
                            )
                        }
                    }

                    val frameFiles = ArrayList<File>(totalScenes)
                    val frameIsReused = ArrayList<Boolean>(totalScenes)
                    for (idx in 0 until totalScenes) {
                        val key = promptKeyByIndex[idx]
                        val primaryIdx = primaryIndexForKey[key]
                        val directFile = if (primaryIdx == idx) fetchedMap[idx]?.getOrNull() else null
                        val cachedFile = generatedByPrompt[key]
                        when {
                            directFile != null && directFile.exists() && directFile.length() > 0L -> {
                                frameFiles.add(directFile)
                                frameIsReused.add(false)
                            }
                            cachedFile != null && cachedFile.exists() && cachedFile.length() > 0L -> {
                                frameFiles.add(cachedFile)
                                frameIsReused.add(true)
                            }
                            realAiFiles.isNotEmpty() -> {
                                frameFiles.add(realAiFiles[idx % realAiFiles.size])
                                frameIsReused.add(true)
                            }
                            debugAllowTitleCardFallback -> {
                                val fallback = File(tempDir, "scene_card_${idx + 1}.png").also { fb ->
                                    createNeutralCharcoalCard(videoW, videoH).let { bmp ->
                                        fb.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
                                        bmp.recycle()
                                    }
                                }
                                frameFiles.add(fallback)
                                frameIsReused.add(false)
                            }
                        }
                    }

                    // Strict zero-fake-slide gate: fail loudly if ZERO real AI keyframes succeeded
                    if (realAiFiles.isEmpty() && !debugAllowTitleCardFallback) {
                        val rootMsg = lastKeyframeError?.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: "No image provider returned a valid AI keyframe."
                        val actionable = "All AI keyframe generations failed — refused to render blank/colored slides. " +
                            "Add a Gemini or Cloudflare API key in Settings or retry when quota resets. Detail: $rootMsg"
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "VideoStudio",
                            module = "KEYFRAME_ALL_FAILED",
                            summary = actionable,
                            throwable = lastKeyframeError,
                            providerOrModel = "ImageProviderRouter"
                        )
                        error(actionable)
                    }

                    // Backfill any missing slots from the best generated AI keyframes
                    val pool = if (realAiFiles.isNotEmpty()) realAiFiles else frameFiles
                    while (frameFiles.size < totalScenes && pool.isNotEmpty()) {
                        frameFiles.add(pool[frameFiles.size % pool.size])
                        frameIsReused.add(true)
                    }
                    val singleKeyframeCropMode = realAiFiles.size == 1 && totalScenes > 1
                    lastRenderUsedSingleKeyframeFallback = singleKeyframeCropMode && !hasCloudImageKey

                    // Extend individual visual shot duration whenever spoken TTS audio exceeds nominal shot length
                    // so ZERO words are ever truncated mid-syllable.
                    val effectiveSceneDurationsMs = sceneDurationsMs.mapIndexed { idx, baseDurMs ->
                        val wavFile = audioFiles.getOrNull(idx)
                        if (wavFile != null && wavFile.exists() && wavFile.length() > 44L) {
                            val audioMs = runCatching {
                                ChronosAudioMixer.measureWavDurationMs(wavFile.readBytes())
                            }.getOrDefault(0L)
                            if (audioMs > 0L) maxOf(baseDurMs, audioMs + 400L) else baseDurMs
                        } else {
                            baseDurMs
                        }
                    }

                    // Step 3: Chunked <=60s chapter H.264/AAC encoding with streaming 2-bitmap memory safety & checkpoint reuse
                    val chapterMp4Files = ArrayList<File>(resolvedChapters.size)
                    val totalChapters = resolvedChapters.size.coerceAtLeast(1)
                    for ((cIdx, chapter) in resolvedChapters.withIndex()) {
                        if (!jobId.isNullOrBlank() && jobStore?.isCancelled(jobId) == true) {
                            resumeDir?.deleteRecursively()
                            throw CancellationException("Video job cancelled by user.")
                        }
                        val chapterScenes = chapter.sceneIndices.map { plan.scenes[it] }
                        val chapterFrames = chapter.sceneIndices.map { frameFiles[it] }
                        val chapterReusedFlags = chapter.sceneIndices.map { frameIsReused.getOrElse(it) { false } }
                        val chapterAudios = chapter.sceneIndices.map { audioFiles.getOrNull(it) }
                        val chapterDurationsMs = chapter.sceneIndices.map { effectiveSceneDurationsMs[it] }
                        val chapterOut = if (resumeDir != null) {
                            File(resumeDir, "chapter_${chapter.chapterIndex}.mp4")
                        } else {
                            File(tempDir, "chapter_${chapter.chapterIndex}.mp4")
                        }

                        val basePct = 68 + ((cIdx * 24) / totalChapters)
                        val spanPct = (24 / totalChapters).coerceAtLeast(4)
                        val chapterLabel = if (totalChapters > 1) "Chapter ${chapter.chapterIndex}/$totalChapters" else "H.264 MP4"
                        onStage("RENDERING_MP4", basePct, "Rendering $chapterLabel...")

                        if (resumeDir != null && chapterOut.exists() && validateMp4Integrity(chapterOut).isValid) {
                            chapterMp4Files.add(chapterOut)
                            continue
                        }
                        if (chapterOut.exists()) {
                            runCatching { chapterOut.delete() }
                        }

                        val encodeTarget = if (resumeDir != null) {
                            File(resumeDir, "chapter_${chapter.chapterIndex}.mp4.tmp")
                        } else {
                            chapterOut
                        }
                        if (encodeTarget.exists()) runCatching { encodeTarget.delete() }

                        try {
                            encodeChapterMp4(
                                outputFile = encodeTarget,
                                scenes = chapterScenes,
                                sceneDurationsMs = chapterDurationsMs,
                                frameFiles = chapterFrames,
                                frameReusedFlags = chapterReusedFlags,
                                sceneAudios = chapterAudios,
                                genre = resolvedGenre,
                                width = videoW,
                                height = videoH,
                                voiceoverMuted = voiceoverMuted,
                                singleKeyframeCropMode = singleKeyframeCropMode,
                                onProgress = { ratio ->
                                    val p = (basePct + (ratio * spanPct)).toInt().coerceIn(68, 92)
                                    onStage("RENDERING_MP4", p, "Rendering $chapterLabel (${(ratio * 100).toInt()}%)...")
                                }
                            )
                            if (encodeTarget.absolutePath != chapterOut.absolutePath) {
                                if (!encodeTarget.renameTo(chapterOut)) {
                                    encodeTarget.copyTo(chapterOut, overwrite = true)
                                    encodeTarget.delete()
                                }
                            }
                        } catch (t: Throwable) {
                            runCatching { if (encodeTarget.exists()) encodeTarget.delete() }
                            com.example.diagnostics.ForensicErrorStore.record(
                                screenTag = "VideoStudio",
                                module = "CHAPTER_ENCODE",
                                summary = "Chapter ${chapter.chapterIndex}/$totalChapters encode failed: ${t.localizedMessage ?: t.javaClass.simpleName}",
                                throwable = t,
                                providerOrModel = "MediaCodec_H264"
                            )
                            throw t
                        }
                        chapterMp4Files.add(chapterOut)
                    }

                    // Step 4: Smooth final mux/VFX/verify progress (91 -> 94 -> 97 -> 100)
                    onStage("RENDERING_MP4", 91, "Preparing final cinema stream...")
                    val outMp4 = File(MediaExportHelper.videosDir(context), "chronos_${UUID.randomUUID()}.mp4")
                    onStage("RENDERING_MP4", 94, if (enableVfxShaders) "Applying VFX shaders & stitching MP4..." else "Stitching MP4 chapters...")
                    val effectiveTotalDurationMs = effectiveSceneDurationsMs.sum().coerceAtLeast(expectedTotalDurationMs)
                    try {
                        VideoRenderPipeline.stitchChaptersWithMedia3(
                            context = context,
                            chapterFiles = chapterMp4Files,
                            outputFile = outMp4,
                            genre = resolvedGenre,
                            applyGlEffect = enableVfxShaders,
                            expectedTotalDurationMs = effectiveTotalDurationMs
                        )
                    } catch (t: Throwable) {
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "VideoStudio",
                            module = "MEDIA3_STITCH",
                            summary = "Media3 stitch failed (${chapterMp4Files.size} chapters, target=${expectedTotalDurationMs}ms): ${t.localizedMessage ?: t.javaClass.simpleName}",
                            throwable = t,
                            providerOrModel = "Media3Transformer"
                        )
                        throw t
                    }
                    onStage("RENDERING_MP4", 97, "Verifying MP4 integrity...")
                    val validation = validateMp4Integrity(outMp4)
                    if (!validation.isValid) {
                        val reason = validation.reason ?: "Final MP4 integrity verification failed."
                        com.example.diagnostics.ForensicErrorStore.record(
                            screenTag = "VideoStudio",
                            module = "MEDIA3_STITCH",
                            summary = "MP4 integrity check failed: $reason (bytes=${outMp4.length()})",
                            providerOrModel = "MediaMetadataRetriever"
                        )
                        runCatching { outMp4.delete() }
                        error(reason)
                    }
                    resumeDir?.deleteRecursively()
                    onStage("COMPLETED", 100, "Cinema MP4 ready")
                    outMp4
                } finally {
                    tempDir.deleteRecursively()
                }
            }
        }
    }

    private suspend fun synthesizeSceneVoiceovers(
        scenes: List<CinemaScene>,
        sceneDurationsMs: List<Long>,
        totalDurationMs: Long,
        languageTag: String,
        tempDir: File,
        onProgress: suspend (idx: Int, total: Int) -> Unit
    ): List<File?> {
        val gatewayUrl = gatewayBaseUrlProvider().trim().trimEnd('/')
        val initialGatewayCred = if (languageTag.startsWith("en", ignoreCase = true) &&
            gatewayUrl.startsWith("https://", ignoreCase = true)
        ) {
            resolveGatewayCredential(forceRefresh = false)
        } else {
            null
        }
        val canTryMelo = languageTag.startsWith("en", ignoreCase = true) &&
            gatewayUrl.startsWith("https://", ignoreCase = true) &&
            initialGatewayCred != null

        val totalAudioBudgetMs = maxOf(120_000L, totalDurationMs * 2L)
        val startMs = android.os.SystemClock.elapsedRealtime()

        var ttsRef: TextToSpeech? = null
        val locale = when {
            languageTag.startsWith("bn", ignoreCase = true) -> Locale.forLanguageTag("bn-IN")
            languageTag.startsWith("hi", ignoreCase = true) -> Locale.forLanguageTag("hi-IN")
            else -> Locale.US
        }

        // Deduplicate identical narration text so repeated beats reuse already-synthesized audio immediately
        val narrationCache = linkedMapOf<String, File>()
        val results = ArrayList<File?>(scenes.size)

        return try {
            val ttsReady = withTimeoutOrNull(10_000L) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val engine = TextToSpeech(context) { status ->
                        if (cont.isActive) cont.resume(status == TextToSpeech.SUCCESS)
                    }
                    ttsRef = engine
                    cont.invokeOnCancellation { runCatching { engine.shutdown() } }
                }
            } ?: false
            val tts = if (ttsReady) ttsRef else null
            val usableTts = if (tts != null) {
                val avail = runCatching { tts.isLanguageAvailable(locale) }
                    .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (avail >= TextToSpeech.LANG_AVAILABLE) {
                    tts.setLanguage(locale)
                    VideoRenderPipeline.selectBestNeuralVoice(tts, locale)?.let { voice ->
                        runCatching { tts.voice = voice }
                    }
                    true
                } else {
                    val defLocale = Locale.getDefault()
                    val defAvail = runCatching { tts.isLanguageAvailable(defLocale) }
                        .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                    if (defAvail >= TextToSpeech.LANG_AVAILABLE) {
                        tts.setLanguage(defLocale)
                        VideoRenderPipeline.selectBestNeuralVoice(tts, defLocale)?.let { voice ->
                            runCatching { tts.voice = voice }
                        }
                        true
                    } else {
                        false
                    }
                }
            } else false

            for ((idx, scene) in scenes.withIndex()) {
                val elapsedMs = android.os.SystemClock.elapsedRealtime() - startMs
                val budgetExceeded = elapsedMs >= totalAudioBudgetMs
                val cleanLine = NarrationSanitizer.sanitizeForSpeech(scene.narrationText, 260)
                if (cleanLine.isBlank()) {
                    results.add(null)
                    onProgress(idx, scenes.size)
                    continue
                }
                val cached = narrationCache[cleanLine]
                if (cached != null && cached.exists() && cached.length() > 44L) {
                    results.add(cached)
                    onProgress(idx, scenes.size)
                    continue
                }

                val wavFile = File(tempDir, "vo_${idx + 1}.wav")
                if (budgetExceeded) {
                    android.util.Log.w(
                        "StoryboardMp4Renderer",
                        "Proportional audio budget (${totalAudioBudgetMs}ms) reached at scene ${idx + 1}/${scenes.size}; keeping synthesized audio and filling remainder."
                    )
                    val sec = ((sceneDurationsMs.getOrElse(idx) { 5_000L } + 500L) / 1_000L).toInt().coerceIn(1, 30)
                    results.add(runCatching { writeSilentWav(wavFile, sec) }.getOrNull())
                    onProgress(idx, scenes.size)
                    continue
                }

                val sceneDurMs = sceneDurationsMs.getOrElse(idx) { 5_000L }
                val wordCount = cleanLine.split(Regex("\\s+")).count { it.isNotBlank() }
                val targetWps = wordCount.toFloat() / (sceneDurMs / 1_000f).coerceAtLeast(1f)
                val speechRate = when {
                    targetWps > 2.4f -> 1.15f
                    targetWps > 2.0f -> 1.08f
                    targetWps < 1.3f -> 0.95f
                    else -> 1.0f
                }.coerceIn(0.95f, 1.15f)

                val wavOk = if (usableTts && tts != null) {
                    runCatching { tts.setSpeechRate(speechRate) }
                    withTimeoutOrNull(14_000L) {
                        suspendCancellableCoroutine<Boolean> { cont ->
                            val uttId = "chronos_vo_${idx + 1}_${System.nanoTime()}"
                            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}
                                override fun onDone(utteranceId: String?) {
                                    if (utteranceId == uttId && cont.isActive) cont.resume(true)
                                }
                                @Deprecated("Deprecated in Java")
                                override fun onError(utteranceId: String?) {
                                    if (utteranceId == uttId && cont.isActive) cont.resume(false)
                                }
                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    if (utteranceId == uttId && cont.isActive) cont.resume(false)
                                }
                            })
                            val r = tts.synthesizeToFile(cleanLine, Bundle(), wavFile, uttId)
                            if (r != TextToSpeech.SUCCESS && cont.isActive) cont.resume(false)
                        }
                    } ?: false
                } else false

                if (wavOk && wavFile.exists() && wavFile.length() > 44L) {
                    narrationCache[cleanLine] = wavFile
                    results.add(wavFile)
                } else {
                    com.example.diagnostics.ForensicErrorStore.record(
                        screenTag = "VideoStudio",
                        module = "TTS_AUDIO",
                        summary = "Scene ${idx + 1} voiceover synthesis failed or timed out (usableTts=$usableTts, lang=$languageTag)",
                        providerOrModel = "AndroidTTS"
                    )
                    var meloDecodedWav: File? = null
                    val meloCred = if (canTryMelo) initialGatewayCred else null
                    if (meloCred != null) {
                        meloDecodedWav = withTimeoutOrNull(14_000L) {
                            runCatching {
                                fun executeMeloCall(bearerToken: String): Pair<Int, File?> {
                                    val selectedVoiceId = com.example.voice.CloudVoiceLibrary.loadSelectedVoiceId(context)
                                    val langCode = com.example.voice.CloudVoiceLibrary.detectLanguageCode(cleanLine, languageTag)
                                    val payload = JSONObject()
                                        .put("input", cleanLine)
                                        .put("voice_id", selectedVoiceId)
                                        .put("language", langCode)
                                        .put("format", "wav_pcm16")
                                    val req = Request.Builder()
                                        .url("$gatewayUrl/v1/audio/speech")
                                        .header("Authorization", "Bearer $bearerToken")
                                        .header("Content-Type", "application/json")
                                        .post(payload.toString().toRequestBody(jsonMedia))
                                        .build()
                                    return httpClient.newCall(req).execute().use { resp ->
                                        if (resp.isSuccessful) {
                                            val json = JSONObject(resp.body?.string().orEmpty())
                                            val b64 = json.optString("audio_b64")
                                                .ifBlank { json.optString("audio_base64") }
                                            if (b64.isNotBlank()) {
                                                val audioBytes = Base64.decode(b64, Base64.DEFAULT)
                                                val returnedFormat = json.optString("format").lowercase()
                                                val isRiffWav = returnedFormat.contains("wav") ||
                                                    (audioBytes.size > 12 &&
                                                        audioBytes[0] == 'R'.code.toByte() &&
                                                        audioBytes[1] == 'I'.code.toByte() &&
                                                        audioBytes[2] == 'F'.code.toByte() &&
                                                        audioBytes[3] == 'F'.code.toByte())
                                                val decodedOut = File(tempDir, "melo_${idx + 1}.wav")
                                                if (isRiffWav) {
                                                    FileOutputStream(decodedOut).use { it.write(audioBytes) }
                                                    resp.code to decodedOut
                                                } else {
                                                    val mp3File = File(tempDir, "melo_${idx + 1}.mp3")
                                                    FileOutputStream(mp3File).use { it.write(audioBytes) }
                                                    resp.code to decodeCompressedAudioToWav(mp3File, decodedOut)
                                                }
                                            } else resp.code to null
                                        } else {
                                            resp.code to null
                                        }
                                    }
                                }

                                var (code, decoded) = executeMeloCall(meloCred.token)
                                if (code == 401 &&
                                    meloCred.authMode == SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT
                                ) {
                                    val refreshed = resolveGatewayCredential(forceRefresh = true)
                                    if (refreshed != null) {
                                        val retry = executeMeloCall(refreshed.token)
                                        code = retry.first
                                        decoded = retry.second
                                    }
                                }
                                if (code !in 200..299) {
                                    com.example.diagnostics.ForensicErrorStore.record(
                                        screenTag = "VideoStudio",
                                        module = "TTS_AUDIO",
                                        summary = "MeloTTS fallback HTTP $code for scene ${idx + 1}",
                                        httpCode = code,
                                        providerOrModel = "MeloTTS_Proxy"
                                    )
                                }
                                decoded
                            }.onFailure { err ->
                                com.example.diagnostics.ForensicErrorStore.record(
                                    screenTag = "VideoStudio",
                                    module = "TTS_AUDIO",
                                    summary = "MeloTTS fallback error for scene ${idx + 1}: ${err.localizedMessage ?: err.javaClass.simpleName}",
                                    throwable = err,
                                    providerOrModel = "MeloTTS_Proxy"
                                )
                            }.getOrNull()
                        }
                    }
                    if (meloDecodedWav != null && meloDecodedWav.exists() && meloDecodedWav.length() > 44L) {
                        if (cleanLine.isNotEmpty()) narrationCache[cleanLine] = meloDecodedWav
                        results.add(meloDecodedWav)
                    } else {
                        results.add(null)
                    }
                }
                onProgress(idx, scenes.size)
            }
            results
        } finally {
            runCatching { ttsRef?.stop() }
            runCatching { ttsRef?.shutdown() }
        }
    }

    /**
     * Dark neutral charcoal vignette card used ONLY when `debugAllowTitleCardFallback = true`.
     * Blue/pink/purple/teal sky slide palettes are permanently removed.
     */
    private fun createNeutralCharcoalCard(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(Color.parseColor("#0E1117"), Color.parseColor("#1A1F2B")),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val vigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                width * 0.5f, height * 0.5f, maxOf(width, height) * 0.72f,
                intArrayOf(Color.TRANSPARENT, Color.argb(128, 0, 0, 0)),
                floatArrayOf(0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), vigPaint)
        return bmp
    }

    /**
     * Decodes a compressed audio file (e.g. MeloTTS `.mp3`) into a 16-bit PCM RIFF/WAVE file
     * using Android's `MediaExtractor` + `MediaCodec` so [ChronosAudioMixer] can resample & mix it.
     */
    private fun decodeCompressedAudioToWav(inputFile: File, outputWav: File): File? = runCatching {
        if (!inputFile.exists() || inputFile.length() == 0L) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val pcmOut = java.io.ByteArrayOutputStream()
        var sampleRate = 22_050
        var channels = 1
        try {
            extractor.setDataSource(inputFile.absolutePath)
            val audioTrackIdx = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return null
            val format = extractor.getTrackFormat(audioTrackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 22_050
            channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 1
            extractor.selectTrack(audioTrackIdx)

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guard = 0
            while (!outputDone && guard < 12_000) {
                guard++
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val chunk = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
        val pcmBytes = pcmOut.toByteArray()
        if (pcmBytes.size < 2) return null
        writePcm16Wav(outputWav, pcmBytes, sampleRate.coerceIn(8_000, 96_000), channels.coerceIn(1, 2))
        outputWav
    }.getOrNull()

    private fun writePcm16Wav(target: File, pcmBytes: ByteArray, sampleRateHz: Int, channels: Int) {
        val dataSize = pcmBytes.size
        val byteRate = sampleRateHz * channels * 2
        val totalChunkSize = 36 + dataSize
        FileOutputStream(target).use { out ->
            fun writeIntLE(v: Int) {
                out.write(v and 0xFF)
                out.write((v shr 8) and 0xFF)
                out.write((v shr 16) and 0xFF)
                out.write((v shr 24) and 0xFF)
            }
            fun writeShortLE(v: Int) {
                out.write(v and 0xFF)
                out.write((v shr 8) and 0xFF)
            }
            out.write("RIFF".toByteArray(Charsets.US_ASCII))
            writeIntLE(totalChunkSize)
            out.write("WAVE".toByteArray(Charsets.US_ASCII))
            out.write("fmt ".toByteArray(Charsets.US_ASCII))
            writeIntLE(16)
            writeShortLE(1)
            writeShortLE(channels)
            writeIntLE(sampleRateHz)
            writeIntLE(byteRate)
            writeShortLE(channels * 2)
            writeShortLE(16)
            out.write("data".toByteArray(Charsets.US_ASCII))
            writeIntLE(dataSize)
            out.write(pcmBytes)
        }
    }

    private suspend fun encodeChapterMp4(
        outputFile: File,
        scenes: List<CinemaScene>,
        sceneDurationsMs: List<Long>,
        frameFiles: List<File>,
        frameReusedFlags: List<Boolean>,
        sceneAudios: List<File?>,
        genre: ChronosGenre,
        width: Int,
        height: Int,
        voiceoverMuted: Boolean,
        singleKeyframeCropMode: Boolean,
        onProgress: suspend (Float) -> Unit
    ) {
        val parentDir = outputFile.parentFile ?: context.cacheDir
        val rawVideoFile = File(parentDir, "${outputFile.nameWithoutExtension}_v.mp4")
        val rawAudioFile = File(parentDir, "${outputFile.nameWithoutExtension}_a.m4a")
        try {
            val framesWritten = encodeVideoOnlyTrack(
                videoOutFile = rawVideoFile,
                scenes = scenes,
                sceneDurationsMs = sceneDurationsMs,
                frameFiles = frameFiles,
                frameReusedFlags = frameReusedFlags,
                width = width,
                height = height,
                voiceoverMuted = voiceoverMuted,
                singleKeyframeCropMode = singleKeyframeCropMode,
                onProgress = onProgress
            )
            if (framesWritten <= 0 || !rawVideoFile.exists() || rawVideoFile.length() <= 1_000L) {
                error("H.264 encoder wrote $framesWritten valid video frames for chapter ${outputFile.name}.")
            }

            // Align PCM audio duration to exact encoded H.264 frame count (24fps) to prevent per-chapter A/V drift
            val actualVideoDurationMs = ((framesWritten.toLong() * 1_000L) / 24L).coerceAtLeast(1_000L)
            val baseSumMs = sceneDurationsMs.sum().coerceAtLeast(1L)
            val deltaMs = actualVideoDurationMs - baseSumMs
            val audioAlignedSceneDurationsMs = if (sceneDurationsMs.isNotEmpty() && deltaMs != 0L) {
                sceneDurationsMs.toMutableList().apply {
                    val lastIdx = lastIndex
                    this[lastIdx] = (this[lastIdx] + deltaMs).coerceAtLeast(250L)
                }
            } else {
                sceneDurationsMs
            }

            // Standardize narration + subtle genre ambient bed to 48,000 Hz stereo PCM ONLY when valid audio samples exist
            val decodedScenePcms = sceneAudios.map { f ->
                f?.takeIf { it.exists() && it.length() > 44L }
                    ?.let { runCatching { ChronosAudioMixer.decodeWavPcm16(it.readBytes()) }.getOrNull() }
            }
            val standardizedStereoPcm = runCatching {
                ChronosAudioMixer.buildStandardizedStereoTrack(
                    scenePcmList = decodedScenePcms,
                    sceneDurationsMs = audioAlignedSceneDurationsMs,
                    genre = genre
                )
            }.getOrDefault(ByteArray(0))

            val hasAudioTrack = standardizedStereoPcm.isNotEmpty() && runCatching {
                encodeAudioOnlyTrack(rawAudioFile, standardizedStereoPcm)
            }.getOrDefault(false) && rawAudioFile.exists() && rawAudioFile.length() > 256L

            if (hasAudioTrack) {
                val muxOk = runCatching {
                    muxVideoAndAudioLossless(rawVideoFile, rawAudioFile, outputFile)
                }.isSuccess
                if (!muxOk || !outputFile.exists() || outputFile.length() <= 1_000L) {
                    android.util.Log.w("StoryboardMp4Renderer", "Audio+Video mux failed for ${outputFile.name}; keeping valid video-only MP4.")
                    rawVideoFile.copyTo(outputFile, overwrite = true)
                }
            } else {
                rawVideoFile.copyTo(outputFile, overwrite = true)
            }
        } finally {
            runCatching { if (rawVideoFile.exists()) rawVideoFile.delete() }
            runCatching { if (rawAudioFile.exists()) rawAudioFile.delete() }
        }
    }

    /**
     * Encodes ONLY the H.264 video track into [videoOutFile]. Because no audio track delays
     * `muxer.start()`, zero frames are dropped between `INFO_OUTPUT_FORMAT_CHANGED` and EOS.
     */
    private data class ConfiguredAvcEncoder(
        val encoder: MediaCodec,
        val width: Int,
        val height: Int
    )

    private fun createAndConfigureAvcEncoder(
        rawWidth: Int,
        rawHeight: Int,
        fps: Int,
        baseBitRate: Int
    ): ConfiguredAvcEncoder {
        val alignedW = align16(rawWidth)
        val alignedH = align16(rawHeight)
        val stepDownW = align16((alignedW * 2) / 3).coerceAtLeast(320)
        val stepDownH = align16((alignedH * 2) / 3).coerceAtLeast(320)

        data class Attempt(val codecName: String?, val w: Int, val h: Int, val br: Int)
        val attempts = listOf(
            Attempt(null, alignedW, alignedH, baseBitRate),
            Attempt("c2.android.avc.encoder", alignedW, alignedH, baseBitRate),
            Attempt("OMX.google.h264.encoder", alignedW, alignedH, baseBitRate),
            Attempt("c2.android.avc.encoder", alignedW, alignedH, (baseBitRate / 2).coerceAtLeast(1_500_000)),
            Attempt(null, stepDownW, stepDownH, (baseBitRate / 2).coerceAtLeast(1_500_000)),
            Attempt("c2.android.avc.encoder", stepDownW, stepDownH, (baseBitRate / 2).coerceAtLeast(1_200_000))
        )

        var lastError: Throwable? = null
        for (attempt in attempts) {
            var codec: MediaCodec? = null
            try {
                codec = if (attempt.codecName == null) {
                    MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                } else {
                    MediaCodec.createByCodecName(attempt.codecName)
                }
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, attempt.w, attempt.h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, attempt.br)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    }
                }
                codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return ConfiguredAvcEncoder(codec, attempt.w, attempt.h)
            } catch (err: Throwable) {
                lastError = err
                runCatching { codec?.release() }
            }
        }
        throw IllegalStateException(
            "Unable to configure any H.264 encoder for ${alignedW}x${alignedH}: ${lastError?.localizedMessage ?: lastError?.javaClass?.simpleName}",
            lastError
        )
    }

    private suspend fun encodeVideoOnlyTrack(
        videoOutFile: File,
        scenes: List<CinemaScene>,
        sceneDurationsMs: List<Long>,
        frameFiles: List<File>,
        frameReusedFlags: List<Boolean>,
        width: Int,
        height: Int,
        voiceoverMuted: Boolean,
        singleKeyframeCropMode: Boolean,
        onProgress: suspend (Float) -> Unit
    ): Int {
        val fps = 24
        val alignedTargetW = align16(width)
        val alignedTargetH = align16(height)
        val baseBitRate = when {
            maxOf(alignedTargetW, alignedTargetH) >= 1920 -> 8_000_000
            alignedTargetW >= 1280 || alignedTargetH >= 1280 -> 4_500_000
            else -> 3_500_000
        }

        val configured = createAndConfigureAvcEncoder(alignedTargetW, alignedTargetH, fps, baseBitRate)
        val encoder = configured.encoder
        val encWidth = configured.width
        val encHeight = configured.height
        val inputSurface = encoder.createInputSurface()
        encoder.start()

        val muxer = MediaMuxer(videoOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrackIndex = -1
        var muxerStarted = false
        val bufferInfo = MediaCodec.BufferInfo()
        val videoFrameCounter = intArrayOf(0)

        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = min(encWidth, encHeight) * 0.036f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 2f, Color.BLACK)
        }
        val subBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(145, 0, 0, 0) }
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

        val sceneFrameCounts = sceneDurationsMs.map { durMs ->
            ((durMs * fps) / 1_000.0).roundToInt().coerceAtLeast(fps * 2)
        }
        val totalFrames = sceneFrameCounts.sum().coerceAtLeast(1)
        val fadeFrames = (fps * 0.4f).roundToInt().coerceAtLeast(6)

        var currentBmp: Bitmap? = null
        var nextBmp: Bitmap? = null
        var currentBounds: Rect? = null
        var nextBounds: Rect? = null

        try {
            var globalFrame = 0
            for ((sceneIdx, scene) in scenes.withIndex()) {
                val bmp = nextBmp ?: decodeBitmapScaled(frameFiles[sceneIdx], encWidth, encHeight)
                    ?: createNeutralCharcoalCard(encWidth, encHeight)
                currentBmp = bmp
                currentBounds = nextBounds ?: detectActiveContentBounds(bmp)
                nextBmp = if (sceneIdx + 1 < scenes.size) {
                    decodeBitmapScaled(frameFiles[sceneIdx + 1], encWidth, encHeight)
                        ?: createNeutralCharcoalCard(encWidth, encHeight)
                } else {
                    null
                }
                nextBounds = nextBmp?.let { detectActiveContentBounds(it) }

                // Time-of-day color progression when reusing keyframes so cuts feel cinematic & distinct
                val isReused = frameReusedFlags.getOrElse(sceneIdx) { false } || singleKeyframeCropMode
                val colorGradeShift = if (isReused) {
                    val shift = (sceneIdx % 4)
                    val mat = android.graphics.ColorMatrix().apply {
                        when (shift) {
                            1 -> setScale(1.05f, 1.01f, 0.94f, 1.0f) // golden hour warm
                            2 -> setScale(0.95f, 0.99f, 1.06f, 1.0f) // twilight cool
                            3 -> setScale(1.02f, 0.98f, 0.96f, 1.0f) // soft amber dusk
                            else -> setSaturation(1.08f)
                        }
                    }
                    android.graphics.ColorMatrixColorFilter(mat)
                } else {
                    null
                }
                val cropVariant = if (isReused) sceneIdx % 4 else -1

                val sceneFrames = sceneFrameCounts[sceneIdx]
                for (f in 0 until sceneFrames) {
                    val t = f.toFloat() / (sceneFrames - 1).coerceAtLeast(1)
                    val canvas = inputSurface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        framePaint.colorFilter = colorGradeShift
                        drawKenBurnsFrame(canvas, bmp, encWidth, encHeight, scene.cameraMotion, t, framePaint, 255, cropVariant, currentBounds)
                        val upcoming = nextBmp
                        if (upcoming != null && f >= sceneFrames - fadeFrames) {
                            val alpha = (((f - (sceneFrames - fadeFrames)).toFloat() / fadeFrames) * 255f)
                                .toInt().coerceIn(0, 255)
                            framePaint.colorFilter = null
                            val nextCropVariant = if (frameReusedFlags.getOrElse(sceneIdx + 1) { false } || singleKeyframeCropMode) {
                                (sceneIdx + 1) % 4
                            } else {
                                -1
                            }
                            drawKenBurnsFrame(canvas, upcoming, encWidth, encHeight, scenes[sceneIdx + 1].cameraMotion, 0f, framePaint, alpha, nextCropVariant, nextBounds)
                        }
                        framePaint.colorFilter = null
                        if (!voiceoverMuted && scene.narrationText.isNotBlank()) {
                            val cleanSubtitle = NarrationSanitizer.sanitizeForSubtitle(scene.subtitleText, ChronosSuperMixedFusionDirector.MAX_SUBTITLE_CHARS)
                            if (cleanSubtitle.isNotBlank() &&
                                !ChronosSuperMixedFusionDirector.looksLikeRawPromptEcho(cleanSubtitle, scene.visualPromptEn)
                            ) {
                                drawSubtitleBar(canvas, encWidth, encHeight, cleanSubtitle, subPaint, subBgPaint)
                            }
                        }
                    } finally {
                        inputSurface.unlockCanvasAndPost(canvas)
                    }
                    globalFrame++
                    drainVideoEncoder(
                        encoder = encoder,
                        muxer = muxer,
                        bufferInfo = bufferInfo,
                        fps = fps,
                        frameCounter = videoFrameCounter,
                        endOfStream = false,
                        onFormat = { fmt ->
                            if (videoTrackIndex < 0) {
                                videoTrackIndex = muxer.addTrack(fmt)
                                muxer.start()
                                muxerStarted = true
                            }
                        },
                        trackIndex = { videoTrackIndex },
                        isMuxerStarted = { muxerStarted }
                    )
                    if (globalFrame % 12 == 0) onProgress(globalFrame.toFloat() / totalFrames)
                }

                if (!bmp.isRecycled && bmp !== nextBmp) {
                    bmp.recycle()
                }
                currentBmp = null
            }

            encoder.signalEndOfInputStream()
            drainVideoEncoder(
                encoder = encoder,
                muxer = muxer,
                bufferInfo = bufferInfo,
                fps = fps,
                frameCounter = videoFrameCounter,
                endOfStream = true,
                onFormat = { fmt ->
                    if (videoTrackIndex < 0) {
                        videoTrackIndex = muxer.addTrack(fmt)
                        if (!muxerStarted) {
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                },
                trackIndex = { videoTrackIndex },
                isMuxerStarted = { muxerStarted }
            )
            return videoFrameCounter[0]
        } finally {
            currentBmp?.let { if (!it.isRecycled) it.recycle() }
            nextBmp?.let { if (!it.isRecycled) it.recycle() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { inputSurface.release() }
            if (muxerStarted && videoFrameCounter[0] > 0) {
                runCatching { muxer.stop() }
            }
            runCatching { muxer.release() }
        }
    }

    private fun encodeAudioOnlyTrack(audioOutFile: File, allPcm: ByteArray): Boolean {
        val aFmt = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            ChronosAudioMixer.STANDARD_SAMPLE_RATE,
            ChronosAudioMixer.STANDARD_CHANNELS
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        audioEncoder.configure(aFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioEncoder.start()

        val muxer = MediaMuxer(audioOutFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var audioTrackIndex = -1
        var muxerStarted = false
        var samplesWritten = 0
        try {
            encodeStandardizedAudioTrack(
                audioEncoder = audioEncoder,
                muxer = muxer,
                allPcm = allPcm,
                onAudioFormat = { fmt ->
                    if (audioTrackIndex < 0) {
                        audioTrackIndex = muxer.addTrack(fmt)
                        muxer.start()
                        muxerStarted = true
                    }
                },
                audioTrackIndex = { audioTrackIndex },
                isMuxerStarted = { muxerStarted },
                onSampleWritten = { samplesWritten++ }
            )
            return muxerStarted && samplesWritten > 0
        } finally {
            runCatching { audioEncoder.stop() }
            runCatching { audioEncoder.release() }
            if (muxerStarted && samplesWritten > 0) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun muxVideoAndAudioLossless(videoFile: File, audioFile: File, outputFile: File) {
        val vExtractor = MediaExtractor()
        val aExtractor = MediaExtractor()
        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var videoSamples = 0
        val buf = java.nio.ByteBuffer.allocateDirect(512 * 1024)
        val info = MediaCodec.BufferInfo()
        try {
            vExtractor.setDataSource(videoFile.absolutePath)
            val vSrc = (0 until vExtractor.trackCount).firstOrNull {
                vExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
            } ?: error("No video track found in chapter video.")
            val vOut = muxer.addTrack(vExtractor.getTrackFormat(vSrc))

            aExtractor.setDataSource(audioFile.absolutePath)
            val aSrc = (0 until aExtractor.trackCount).firstOrNull {
                aExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            }
            val aOut = if (aSrc != null) muxer.addTrack(aExtractor.getTrackFormat(aSrc)) else -1

            muxer.start()
            muxerStarted = true

            vExtractor.selectTrack(vSrc)
            while (true) {
                buf.clear()
                val size = vExtractor.readSampleData(buf, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = vExtractor.sampleTime.coerceAtLeast(0L)
                info.flags = mapExtractorFlags(vExtractor.sampleFlags)
                muxer.writeSampleData(vOut, buf, info)
                videoSamples++
                vExtractor.advance()
            }

            if (aSrc != null && aOut >= 0) {
                aExtractor.selectTrack(aSrc)
                while (true) {
                    buf.clear()
                    val size = aExtractor.readSampleData(buf, 0)
                    if (size < 0) break
                    info.offset = 0
                    info.size = size
                    info.presentationTimeUs = aExtractor.sampleTime.coerceAtLeast(0L)
                    info.flags = mapExtractorFlags(aExtractor.sampleFlags)
                    muxer.writeSampleData(aOut, buf, info)
                    aExtractor.advance()
                }
            }
        } finally {
            runCatching { vExtractor.release() }
            runCatching { aExtractor.release() }
            if (muxerStarted && videoSamples > 0) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            (sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
        ) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }

    private fun drawKenBurnsFrame(
        canvas: Canvas,
        bmp: Bitmap,
        width: Int,
        height: Int,
        motion: CameraMotion,
        rawT: Float,
        paint: Paint,
        alpha: Int,
        cropVariant: Int = -1,
        activeContentBounds: Rect? = null
    ) {
        val rects = computeBorderSafeCropRects(
            srcWidth = bmp.width,
            srcHeight = bmp.height,
            dstWidth = width,
            dstHeight = height,
            motion = motion,
            rawT = rawT,
            cropVariant = cropVariant,
            activeContentBounds = activeContentBounds
        )
        paint.alpha = alpha
        val src = Rect(rects.srcLeft, rects.srcTop, rects.srcRight, rects.srcBottom)
        val dst = RectF(rects.dstLeft, rects.dstTop, rects.dstRight, rects.dstBottom)
        canvas.drawBitmap(bmp, src, dst, paint)
    }

    internal data class BorderSafeCropRects(
        val srcLeft: Int,
        val srcTop: Int,
        val srcRight: Int,
        val srcBottom: Int,
        val dstLeft: Float,
        val dstTop: Float,
        val dstRight: Float,
        val dstBottom: Float
    )

    private fun drawSubtitleBar(
        canvas: Canvas,
        width: Int,
        height: Int,
        text: String,
        textPaint: TextPaint,
        bgPaint: Paint
    ) {
        val maxW = (width * 0.84f).toInt().coerceAtLeast(100)
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, textPaint, maxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2)
            .build()
        val padX = 24f
        val padY = 12f
        val top = height - layout.height - height * 0.08f
        val left = (width - maxW) / 2f
        canvas.drawRoundRect(
            RectF(left - padX, top - padY, left + maxW + padX, top + layout.height + padY),
            16f,
            16f,
            bgPaint
        )
        canvas.save()
        canvas.translate(left, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drainVideoEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        fps: Int,
        frameCounter: IntArray,
        endOfStream: Boolean,
        onFormat: (MediaFormat) -> Unit,
        trackIndex: () -> Int,
        isMuxerStarted: () -> Boolean
    ) {
        var guard = 0
        while (guard < 400) {
            guard++
            val outIndex = encoder.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
            when {
                outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) return
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onFormat(encoder.outputFormat)
                outIndex >= 0 -> {
                    val outBuf = encoder.getOutputBuffer(outIndex)
                    if (outBuf != null && bufferInfo.size > 0 && isMuxerStarted() && trackIndex() >= 0 &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        // Lock deterministic constant-frame-rate PTS so MP4 duration matches requested targetDurationMs
                        bufferInfo.presentationTimeUs = (frameCounter[0].toLong() * 1_000_000L) / fps
                        frameCounter[0]++
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex(), outBuf, bufferInfo)
                    }
                    encoder.releaseOutputBuffer(outIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    private fun encodeStandardizedAudioTrack(
        audioEncoder: MediaCodec,
        muxer: MediaMuxer,
        allPcm: ByteArray,
        onAudioFormat: (MediaFormat) -> Unit,
        audioTrackIndex: () -> Int,
        isMuxerStarted: () -> Boolean,
        onSampleWritten: () -> Unit = {}
    ) {
        val bytesPerSec = ChronosAudioMixer.BYTES_PER_SECOND
        val bufInfo = MediaCodec.BufferInfo()
        var offset = 0
        var ptsUs = 0L
        var inputDone = false
        var outputDone = false
        val frameChunk = 4096

        var loopGuard = 0
        while (!outputDone && loopGuard < 16_000) {
            loopGuard++
            if (!inputDone) {
                val inIdx = audioEncoder.dequeueInputBuffer(5_000L)
                if (inIdx >= 0) {
                    val inBuf = audioEncoder.getInputBuffer(inIdx) ?: continue
                    inBuf.clear()
                    if (offset >= allPcm.size) {
                        audioEncoder.queueInputBuffer(inIdx, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        val size = min(frameChunk, min(allPcm.size - offset, inBuf.remaining()))
                        inBuf.put(allPcm, offset, size)
                        audioEncoder.queueInputBuffer(inIdx, 0, size, ptsUs, 0)
                        offset += size
                        ptsUs += (size.toLong() * 1_000_000L) / bytesPerSec.coerceAtLeast(1)
                    }
                }
            }
            val outIdx = audioEncoder.dequeueOutputBuffer(bufInfo, 5_000L)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> onAudioFormat(audioEncoder.outputFormat)
                outIdx >= 0 -> {
                    val outBuf = audioEncoder.getOutputBuffer(outIdx)
                    if (outBuf != null && bufInfo.size > 0 && isMuxerStarted() && audioTrackIndex() >= 0 &&
                        (bufInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        outBuf.position(bufInfo.offset)
                        outBuf.limit(bufInfo.offset + bufInfo.size)
                        muxer.writeSampleData(audioTrackIndex(), outBuf, bufInfo)
                        onSampleWritten()
                    }
                    audioEncoder.releaseOutputBuffer(outIdx, false)
                    if ((bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
        }
    }

    private fun decodeBitmapScaled(file: File, targetW: Int, targetH: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    data class Mp4ValidationResult(
        val isValid: Boolean,
        val durationMs: Long = 0L,
        val hasVideo: Boolean = false,
        val hasAudio: Boolean = false,
        val reason: String? = null
    )

    companion object {
        internal const val BORDER_TRIM_FRACTION = 0.025f
        internal const val LOW_MEM_THRESHOLD_BYTES = 600L * 1024L * 1024L

        /** Caps unique AI keyframe generations per long video to protect Cloudflare 10k neurons/day free quota. */
        const val MAX_UNIQUE_KEYFRAMES: Int = 12
        const val MIN_VALID_MP4_BYTES: Long = 10_000L

        /**
         * Selects Cloudflare/Pollinations storyboard keyframe models while protecting Cloudflare 10k neurons/day quota:
         *  - Default tiers (`NORMAL`, `THINKING`, `AUTO_3_GEAR`, `HIGH`): prioritize `CF_FLUX_KLEIN` (`flux-2-klein-4b`)
         *    followed by `CF_FLUX_SCHNELL` (`flux-1-schnell`).
         *  - `EXTREME_SUPER_POWERFUL`: unlocks heavy multi-step `CF_FLUX_2_DEV` / `CF_LUCID_ORIGIN` first.
         */
        fun resolveKeyframePreferredModels(
            genre: ChronosGenre,
            thinkingLevel: com.example.data.models.ThinkingLevelOption = com.example.data.models.ThinkingLevelOption.AUTO_3_GEAR
        ): List<String> {
            val isExtreme = thinkingLevel == com.example.data.models.ThinkingLevelOption.EXTREME_SUPER_POWERFUL
            return if (isExtreme) {
                when (genre) {
                    ChronosGenre.ANIME_SAKUGA, ChronosGenre.VFX_ACTION -> listOf(
                        ImageProviderRouter.CF_LUCID_ORIGIN,
                        ImageProviderRouter.CF_PHOENIX,
                        ImageProviderRouter.CF_FLUX_2_DEV,
                        ImageProviderRouter.CF_FLUX_KLEIN_9B,
                        ImageProviderRouter.CF_FLUX_KLEIN,
                        ImageProviderRouter.CF_FLUX_SCHNELL
                    )
                    else -> listOf(
                        ImageProviderRouter.CF_FLUX_2_DEV,
                        ImageProviderRouter.CF_LUCID_ORIGIN,
                        ImageProviderRouter.CF_FLUX_KLEIN_9B,
                        ImageProviderRouter.CF_PHOENIX,
                        ImageProviderRouter.CF_FLUX_KLEIN,
                        ImageProviderRouter.CF_FLUX_SCHNELL
                    )
                }
            } else {
                when (genre) {
                    ChronosGenre.ANIME_SAKUGA, ChronosGenre.VFX_ACTION -> listOf(
                        ImageProviderRouter.CF_FLUX_KLEIN,
                        ImageProviderRouter.CF_FLUX_SCHNELL,
                        ImageProviderRouter.CF_LUCID_ORIGIN,
                        ImageProviderRouter.CF_PHOENIX,
                        ImageProviderRouter.CF_FLUX_KLEIN_9B
                    )
                    else -> listOf(
                        ImageProviderRouter.CF_FLUX_KLEIN,
                        ImageProviderRouter.CF_FLUX_SCHNELL,
                        ImageProviderRouter.CF_FLUX_KLEIN_9B,
                        ImageProviderRouter.CF_FLUX_2_DEV
                    )
                }
            }
        }

        internal fun maxUniqueKeyframesForDurationSec(totalDurationSec: Int, totalScenes: Int): Int {
            if (totalScenes <= 0) return 0
            val cap = when {
                totalDurationSec <= 60 -> 4
                totalDurationSec <= 180 -> 6
                else -> 10
            }
            return minOf(totalScenes, cap).coerceAtLeast(1)
        }

        /**
         * Scans outer margins (up to 12% on each edge) via batch `getPixels()` slices for uniform
         * dark/bright letterbox bars or repeating striped edge-smear artifacts and returns the clean interior content [Rect].
         */
        internal fun detectActiveContentBounds(bitmap: Bitmap): Rect {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 64 || h < 64) return Rect(0, 0, w, h)

            val maxCropX = (w * 0.12f).toInt().coerceAtLeast(1)
            val maxCropY = (h * 0.12f).toInt().coerceAtLeast(1)
            val samples = 16
            val rowBuf = IntArray(w)
            val refRowBuf = IntArray(w)

            fun luma(px: Int): Int {
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                return (r * 299 + g * 587 + b * 114) / 1000
            }

            fun colorDiff(a: Int, b: Int): Int {
                val dr = kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
                val dg = kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
                val db = kotlin.math.abs((a and 0xFF) - (b and 0xFF))
                return maxOf(dr, maxOf(dg, db))
            }

            fun isBorderSlice(buf: IntArray, refBuf: IntArray, sliceLen: Int, isRefSame: Boolean): Boolean {
                var minL = 255
                var maxL = 0
                var maxRefDiff = 0
                for (s in 0 until samples) {
                    val i = ((sliceLen - 1) * s) / (samples - 1)
                    val px = buf[i]
                    val l = luma(px)
                    if (l < minL) minL = l
                    if (l > maxL) maxL = l
                    val d = colorDiff(px, refBuf[i])
                    if (d > maxRefDiff) maxRefDiff = d
                }
                val spread = maxL - minL
                val uniformBar = spread <= 14 && (maxL <= 28 || minL >= 240)
                val repeatingSmear = !isRefSame && maxRefDiff <= 12 && spread <= 40
                return uniformBar || repeatingSmear
            }

            bitmap.getPixels(refRowBuf, 0, w, 0, 0, w, 1)
            var top = 0
            while (top < maxCropY) {
                bitmap.getPixels(rowBuf, 0, w, 0, top, w, 1)
                if (!isBorderSlice(rowBuf, refRowBuf, w, top == 0)) break
                top++
            }

            bitmap.getPixels(refRowBuf, 0, w, 0, h - 1, w, 1)
            var bottom = h
            while (bottom > h - maxCropY) {
                val y = bottom - 1
                bitmap.getPixels(rowBuf, 0, w, 0, y, w, 1)
                if (!isBorderSlice(rowBuf, refRowBuf, w, y == h - 1)) break
                bottom--
            }

            val scanTop = if (bottom - top >= 16) top else 0
            val scanBottom = if (bottom - top >= 16) bottom else h
            val scanH = (scanBottom - scanTop).coerceAtLeast(1)
            val sliceColBuf = IntArray(scanH)
            val sliceRefColBuf = IntArray(scanH)

            bitmap.getPixels(sliceRefColBuf, 0, 1, 0, scanTop, 1, scanH)
            var left = 0
            while (left < maxCropX) {
                bitmap.getPixels(sliceColBuf, 0, 1, left, scanTop, 1, scanH)
                if (!isBorderSlice(sliceColBuf, sliceRefColBuf, scanH, left == 0)) break
                left++
            }

            bitmap.getPixels(sliceRefColBuf, 0, 1, w - 1, scanTop, 1, scanH)
            var right = w
            while (right > w - maxCropX) {
                val x = right - 1
                bitmap.getPixels(sliceColBuf, 0, 1, x, scanTop, 1, scanH)
                if (!isBorderSlice(sliceColBuf, sliceRefColBuf, scanH, x == w - 1)) break
                right--
            }

            if (right - left < (w * 0.65f).toInt()) {
                left = 0
                right = w
            }
            if (bottom - top < (h * 0.65f).toInt()) {
                top = 0
                bottom = h
            }
            return Rect(left, top, right, bottom)
        }

        /**
         * Pure, unit-testable aspect-fill crop calculator that:
         *  - Trims a 2.5% outer margin on source bitmaps >= 64px AND any detected [activeContentBounds]
         *    letterbox/striped edge smear.
         *  - Computes true aspect-fill scale (`maxOf`) against the trimmed rect.
         *  - Strictly clamps `dst` so it ALWAYS covers `[0..dstWidth, 0..dstHeight]` with zero exposed edges.
         */
        internal fun computeBorderSafeCropRects(
            srcWidth: Int,
            srcHeight: Int,
            dstWidth: Int,
            dstHeight: Int,
            motion: CameraMotion,
            rawT: Float,
            cropVariant: Int = -1,
            activeContentBounds: Rect? = null
        ): BorderSafeCropRects {
            val safeSrcW = srcWidth.coerceAtLeast(1)
            val safeSrcH = srcHeight.coerceAtLeast(1)
            val trimX = if (safeSrcW >= 64) (safeSrcW * BORDER_TRIM_FRACTION).toInt() else 0
            val trimY = if (safeSrcH >= 64) (safeSrcH * BORDER_TRIM_FRACTION).toInt() else 0
            val detectedLeft = activeContentBounds?.left?.coerceIn(0, safeSrcW - 2) ?: 0
            val detectedTop = activeContentBounds?.top?.coerceIn(0, safeSrcH - 2) ?: 0
            val detectedRight = activeContentBounds?.right?.coerceIn(detectedLeft + 1, safeSrcW) ?: safeSrcW
            val detectedBottom = activeContentBounds?.bottom?.coerceIn(detectedTop + 1, safeSrcH) ?: safeSrcH

            val srcLeft = maxOf(trimX, detectedLeft).coerceIn(0, safeSrcW - 2)
            val srcTop = maxOf(trimY, detectedTop).coerceIn(0, safeSrcH - 2)
            val srcRight = minOf(safeSrcW - trimX, detectedRight).coerceAtLeast(srcLeft + 1)
            val srcBottom = minOf(safeSrcH - trimY, detectedBottom).coerceAtLeast(srcTop + 1)
            val trimmedW = (srcRight - srcLeft).toFloat()
            val trimmedH = (srcBottom - srcTop).toFloat()

            val tClamped = rawT.coerceIn(0f, 1f)
            val t = tClamped * tClamped * (3f - 2f * tClamped)
            val extraZoom = if (cropVariant >= 0) 0.14f else 0.02f
            val zoom = when (motion) {
                CameraMotion.ZOOM_IN_SLOW, CameraMotion.PUSH_IN -> 1.0f + extraZoom + 0.15f * t
                CameraMotion.ZOOM_OUT_SLOW, CameraMotion.PULL_OUT -> 1.15f + extraZoom - 0.15f * t
                CameraMotion.ORBIT_DRIFT -> 1.10f + extraZoom + 0.05f * kotlin.math.sin(t * Math.PI).toFloat()
                CameraMotion.LOCKED_CINEMA -> 1.02f + extraZoom + 0.02f * t
                else -> 1.12f + extraZoom
            }.coerceAtLeast(1.0f)

            val baseScale = maxOf(dstWidth.toFloat() / trimmedW, dstHeight.toFloat() / trimmedH)
            val drawW = maxOf(dstWidth.toFloat(), trimmedW * baseScale * zoom)
            val drawH = maxOf(dstHeight.toFloat(), trimmedH * baseScale * zoom)
            val extraX = (drawW - dstWidth).coerceAtLeast(0f)
            val extraY = (drawH - dstHeight).coerceAtLeast(0f)

            val anchorX = when (cropVariant) {
                0 -> 0.15f
                1 -> 0.85f
                2 -> 0.50f
                3 -> 0.28f
                else -> 0.50f
            }
            val anchorY = when (cropVariant) {
                0 -> 0.22f
                1 -> 0.72f
                2 -> 0.18f
                3 -> 0.68f
                else -> 0.50f
            }

            val rawOffsetX = when (motion) {
                CameraMotion.PAN_LEFT_TO_RIGHT, CameraMotion.PAN_RIGHT -> -extraX * t
                CameraMotion.PAN_RIGHT_TO_LEFT, CameraMotion.PAN_LEFT -> -extraX * (1f - t)
                CameraMotion.ORBIT_DRIFT -> -extraX * (0.5f + 0.35f * kotlin.math.sin(t * Math.PI * 2.0).toFloat()).coerceIn(0f, 1f)
                else -> -extraX * anchorX
            }
            val rawOffsetY = when (motion) {
                CameraMotion.DRIFT_UP, CameraMotion.TILT_UP -> -extraY * (1f - t)
                CameraMotion.ORBIT_DRIFT -> -extraY * (0.5f + 0.22f * kotlin.math.cos(t * Math.PI * 2.0).toFloat()).coerceIn(0f, 1f)
                else -> -extraY * anchorY
            }

            val offsetX = rawOffsetX.coerceIn(-extraX, 0f)
            val offsetY = rawOffsetY.coerceIn(-extraY, 0f)
            return BorderSafeCropRects(
                srcLeft = srcLeft,
                srcTop = srcTop,
                srcRight = srcRight,
                srcBottom = srcBottom,
                dstLeft = offsetX,
                dstTop = offsetY,
                dstRight = maxOf(dstWidth.toFloat(), offsetX + drawW),
                dstBottom = maxOf(dstHeight.toFloat(), offsetY + drawH)
            )
        }

        /**
         * Hardware RAM budget cap tailored for 4 GB RAM devices (e.g., vivo Y21 5G / Android 16):
         * caps export at 1080p normally, or 720p under low-RAM / < 600 MB availMem.
         */
        internal fun resolveMemorySafeExportDimensions(
            context: Context,
            requestedW: Int,
            requestedH: Int
        ): Pair<Int, Int> {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val memInfo = android.app.ActivityManager.MemoryInfo()
            val isLowRam = if (am != null) {
                am.getMemoryInfo(memInfo)
                am.isLowRamDevice || memInfo.lowMemory || memInfo.availMem < LOW_MEM_THRESHOLD_BYTES
            } else {
                false
            }
            val maxLongEdge = if (isLowRam) 1280 else 1920
            val longEdge = maxOf(requestedW, requestedH).coerceAtLeast(1)
            if (longEdge <= maxLongEdge) return requestedW to requestedH
            val scale = maxLongEdge.toFloat() / longEdge.toFloat()
            val scaledW = (((requestedW * scale).toInt() + 8) / 16 * 16).coerceAtLeast(256)
            val scaledH = (((requestedH * scale).toInt() + 8) / 16 * 16).coerceAtLeast(256)
            return scaledW to scaledH
        }

        /** Rounds a video dimension to the nearest positive multiple of 16 (prevents GPU AVC codec crashes). */
        internal fun align16(v: Int): Int = (((v.coerceAtLeast(16) + 8) / 16) * 16).coerceAtLeast(16)

        /**
         * Strict MP4 integrity gate verifying size > 10 KB, playable video track, and duration > 0ms
         * so corrupted/unplayable files NEVER become "Source error" cards in the UI.
         */
        fun validateMp4Integrity(file: File): Mp4ValidationResult {
            if (!file.exists()) {
                return Mp4ValidationResult(false, reason = "Output MP4 file does not exist.")
            }
            if (file.length() <= MIN_VALID_MP4_BYTES) {
                return Mp4ValidationResult(false, reason = "Output MP4 is too small (${file.length()} bytes) or corrupted.")
            }
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
                    ?.equals("yes", ignoreCase = true) == true
                val hasAudio = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                    ?.equals("yes", ignoreCase = true) == true
                val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
                when {
                    !hasVideo -> Mp4ValidationResult(false, durationMs, false, hasAudio, "Output MP4 contains no valid video track.")
                    durationMs <= 0L -> Mp4ValidationResult(false, 0L, true, hasAudio, "Output MP4 reports 0ms duration (invalid moov atom).")
                    else -> Mp4ValidationResult(true, durationMs, true, hasAudio, null)
                }
            } catch (e: Exception) {
                Mp4ValidationResult(false, reason = "MP4 metadata read failed: ${e.localizedMessage ?: e.javaClass.simpleName}")
            } finally {
                runCatching { retriever.release() }
            }
        }

        /**
         * Generates a valid RIFF/WAVE 16-bit mono PCM silent audio file matching exact scene duration
         * so AAC muxing never hangs or drifts when on-device TTS is unavailable or times out.
         */
        fun writeSilentWav(target: File, durationSec: Int, sampleRateHz: Int = 22_050): File {
            val safeSec = durationSec.coerceIn(1, 120)
            val numChannels = 1
            val bitsPerSample = 16
            val byteRate = sampleRateHz * numChannels * (bitsPerSample / 8)
            val dataSize = safeSec * byteRate
            val totalChunkSize = 36 + dataSize

            FileOutputStream(target).use { out ->
                fun writeIntLE(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v shr 8) and 0xFF)
                    out.write((v shr 16) and 0xFF)
                    out.write((v shr 24) and 0xFF)
                }
                fun writeShortLE(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v shr 8) and 0xFF)
                }
                out.write("RIFF".toByteArray(Charsets.US_ASCII))
                writeIntLE(totalChunkSize)
                out.write("WAVE".toByteArray(Charsets.US_ASCII))
                out.write("fmt ".toByteArray(Charsets.US_ASCII))
                writeIntLE(16)
                writeShortLE(1)
                writeShortLE(numChannels)
                writeIntLE(sampleRateHz)
                writeIntLE(byteRate)
                writeShortLE(numChannels * (bitsPerSample / 8))
                writeShortLE(bitsPerSample)
                out.write("data".toByteArray(Charsets.US_ASCII))
                writeIntLE(dataSize)
                val zeroBuf = ByteArray(8192)
                var remaining = dataSize
                while (remaining > 0) {
                    val toWrite = minOf(remaining, zeroBuf.size)
                    out.write(zeroBuf, 0, toWrite)
                    remaining -= toWrite
                }
            }
            return target
        }
    }
}
