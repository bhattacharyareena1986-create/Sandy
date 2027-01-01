package com.sandyos.studio.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.lottie.LottieOverlay
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.example.R
import com.example.media.MediaExportHelper
import com.example.multimodal.video.AlignedCaptionSegment
import com.example.multimodal.video.CarbonVideoRepository
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.DecodedPcm
import com.example.multimodal.video.FoleyAndBgmEngine
import com.example.multimodal.video.KaraokeCaptionAligner
import com.example.multimodal.video.SpeedRampKeyframe
import com.example.multimodal.video.TransitionShaderType
import com.example.multimodal.video.VideoRenderPipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class ChapterCheckpointState(
    val projectId: String,
    val completedChapterIndices: List<Int>,
    val chapterPaths: List<String>
) {
    fun toJson(): String = JSONObject().apply {
        put("projectId", projectId)
        put("completedChapterIndices", JSONArray(completedChapterIndices))
        put("chapterPaths", JSONArray(chapterPaths))
    }.toString()

    companion object {
        fun fromJson(raw: String): ChapterCheckpointState {
            val obj = JSONObject(raw)
            val idxArr = obj.optJSONArray("completedChapterIndices") ?: JSONArray()
            val pathArr = obj.optJSONArray("chapterPaths") ?: JSONArray()
            val indices = buildList { for (i in 0 until idxArr.length()) add(idxArr.optInt(i)) }
            val paths = buildList { for (i in 0 until pathArr.length()) add(pathArr.optString(i)) }
            return ChapterCheckpointState(
                projectId = obj.optString("projectId", "default"),
                completedChapterIndices = indices,
                chapterPaths = paths
            )
        }
    }
}

data class ChapterRenderResult(
    val outputMp4File: File,
    val srtFile: File,
    val galleryUri: Uri?,
    val chaptersCompleted: Int,
    val durationSec: Int,
    val pausedByCheckpoint: Boolean
)

/**
 * **Unified Chaptered Video Pipeline (up to 600s / 10 minutes)**
 *
 * Splits long renders cleanly into 60-second chapters (`chapters/chapter_XX.mp4`),
 * supports Path 1 (2.5D Neural Depth-Parallax), Path 2 (Offline 6-layer Shadow-Puppet),
 * and Path 3 (Cloud GPU Highlight Importer), applies `-8 dB` sidechain ducking + RMS flicker,
 * monitors `PowerManager` thermal throttling between chapters, saves resumable checkpoints,
 * exports `.srt` subtitles, and stitches losslessly with [VideoRenderPipeline.appendMp4FilesSequential].
 */
object ChapteredVideoPipeline {

    const val CHAPTER_MAX_SECONDS = 60

    fun partitionScenesIntoChapters(
        projectDna: ProjectDNA
    ): List<List<SceneSpec>> {
        val rawScenes = projectDna.scenes.ifEmpty {
            listOf(
                SceneSpec(
                    orderIndex = 0,
                    prompt = projectDna.title,
                    durationSec = 10,
                    cameraMotion = CameraMotion.DOLLY_IN
                )
            )
        }
        val chapters = mutableListOf<MutableList<SceneSpec>>()
        var currentChapter = mutableListOf<SceneSpec>()
        var currentSec = 0

        for (scene in rawScenes) {
            var remaining = scene.durationSec.coerceIn(1, 600)
            var partIndex = 0
            while (remaining > 0) {
                val room = CHAPTER_MAX_SECONDS - currentSec
                if (room <= 0) {
                    chapters.add(currentChapter)
                    currentChapter = mutableListOf()
                    currentSec = 0
                }
                val slice = min(remaining, CHAPTER_MAX_SECONDS - currentSec)
                currentChapter.add(
                    scene.copy(
                        sceneId = if (partIndex == 0) scene.sceneId else "${scene.sceneId}_p$partIndex",
                        durationSec = slice
                    )
                )
                currentSec += slice
                remaining -= slice
                partIndex++
            }
        }
        if (currentChapter.isNotEmpty()) {
            chapters.add(currentChapter)
        }
        return chapters.take(10) // strict 10-chapter / 600s max
    }

    suspend fun renderProjectToMp4(
        context: Context,
        projectDna: ProjectDNA,
        requestedResolution: String = "720p",
        useForegroundService: Boolean = true,
        exportToGallery: Boolean = false,
        depthEstimator: DepthEstimator = DepthEstimator(context),
        repository: CarbonVideoRepository? = null,
        onProgress: (percent: Int, status: String) -> Unit = { _, _ -> }
    ): Result<ChapterRenderResult> = withContext(Dispatchers.IO) {
        runCatching {
            VideoRenderPipeline.withExclusiveRenderSession {
                val profile = DeviceCapabilityTier.detectProfile(context)
                val (targetW, targetH) = profile.resolveVideoDimensions(projectDna.aspectRatio, requestedResolution)
                val fps = projectDna.exportFps.coerceIn(24, profile.tier.targetFps.coerceAtLeast(30))
                    .let { if (profile.tier == HardwareTier.ENTRY_LOW_RAM) it.coerceAtMost(30) else it }

                val workDir = File(MediaExportHelper.videosDir(context), "proj_${projectDna.projectId}").apply {
                    mkdirs()
                }
                val chaptersDir = File(workDir, "chapters").apply { mkdirs() }
                val checkpointFile = File(workDir, "checkpoint.json")
                val existingCheckpoint = if (checkpointFile.exists()) {
                    runCatching { ChapterCheckpointState.fromJson(checkpointFile.readText()) }.getOrNull()
                } else null

                val chapterBuckets = partitionScenesIntoChapters(projectDna)
                val totalChapters = chapterBuckets.size.coerceAtLeast(1)
                val completedPaths = mutableListOf<String>()
                val completedIndices = mutableListOf<Int>()

                if (existingCheckpoint != null && existingCheckpoint.projectId == projectDna.projectId) {
                    existingCheckpoint.chapterPaths.forEachIndexed { i, p ->
                        val f = File(p)
                        if (f.exists() && f.length() > 8_000L) {
                            completedPaths.add(p)
                            completedIndices.add(existingCheckpoint.completedChapterIndices.getOrElse(i) { i })
                        }
                    }
                }

                if (useForegroundService) {
                    RenderForegroundService.startOrUpdate(
                        context = context,
                        title = "Rendering ${projectDna.title.take(28)}",
                        detail = "Starting ${totalChapters} chapter(s) at ${targetW}x${targetH}...",
                        progressPercent = 4
                    )
                }

                var pausedEarly = false
                for ((chapterIdx, chapterScenes) in chapterBuckets.withIndex()) {
                    if (chapterIdx in completedIndices) continue
                    val fgsState = RenderForegroundService.state.value
                    if (fgsState.cancelRequested) {
                        error("Render cancelled by user.")
                    }
                    if (fgsState.pauseRequested) {
                        pausedEarly = true
                        break
                    }

                    DeviceCapabilityTier.awaitThermalCooldownIfNeeded(context) { thermalMsg ->
                        onProgress(((chapterIdx * 90) / totalChapters).coerceIn(5, 90), thermalMsg)
                        if (useForegroundService) {
                            RenderForegroundService.startOrUpdate(
                                context,
                                "Thermal Cooldown",
                                thermalMsg,
                                ((chapterIdx * 90) / totalChapters).coerceIn(5, 90)
                            )
                        }
                    }

                    val chapterOut = File(chaptersDir, "chapter_${chapterIdx + 1}.mp4")
                    val chapterTitle = "Chapter ${chapterIdx + 1}/$totalChapters"
                    onProgress(((chapterIdx * 90) / totalChapters).coerceIn(5, 90), "Rendering $chapterTitle...")

                    renderSingleChapter(
                        context = context,
                        projectDna = projectDna,
                        scenes = chapterScenes,
                        outputMp4 = chapterOut,
                        width = targetW,
                        height = targetH,
                        fps = fps,
                        depthEstimator = depthEstimator,
                        repository = repository
                    ) { chFrac ->
                        val overallPct = (((chapterIdx + chFrac) / totalChapters.toFloat()) * 90f).toInt().coerceIn(5, 92)
                        onProgress(overallPct, "$chapterTitle (${(chFrac * 100).toInt()}%)")
                        if (useForegroundService) {
                            RenderForegroundService.startOrUpdate(
                                context,
                                "Rendering ${projectDna.title.take(24)}",
                                "$chapterTitle • ${(chFrac * 100).toInt()}%",
                                overallPct
                            )
                        }
                    }

                    completedIndices.add(chapterIdx)
                    completedPaths.add(chapterOut.absolutePath)
                    checkpointFile.writeText(
                        ChapterCheckpointState(
                            projectId = projectDna.projectId,
                            completedChapterIndices = completedIndices,
                            chapterPaths = completedPaths
                        ).toJson()
                    )
                }

                val chapterFiles = completedPaths.map { File(it) }.filter { it.exists() && it.length() > 0L }
                require(chapterFiles.isNotEmpty()) { "No video chapters were produced." }

                val finalMp4 = File(MediaExportHelper.videosDir(context), "sandy_${projectDna.projectId}.mp4")
                onProgress(95, "Stitching chapters & AAC audio...")
                if (chapterFiles.size == 1) {
                    chapterFiles.first().copyTo(finalMp4, overwrite = true)
                } else {
                    VideoRenderPipeline.appendMp4FilesSequential(chapterFiles, finalMp4)
                }

                val srtOut = File(MediaExportHelper.videosDir(context), "sandy_${projectDna.projectId}.srt")
                ChronosAudioMixer.writeSrtSubtitles(projectDna.scenes, srtOut)

                if (!pausedEarly) {
                    runCatching { checkpointFile.delete() }
                }

                val galleryUri = if (exportToGallery) {
                    MediaExportHelper.saveVideoFileToGallery(context, finalMp4).getOrNull()
                } else null

                if (useForegroundService) {
                    RenderForegroundService.stop(context)
                }

                val totalDurationSec = projectDna.scenes.sumOf { it.durationSec }.coerceAtLeast(1)
                onProgress(100, "Completed ${finalMp4.name}")
                ChapterRenderResult(
                    outputMp4File = finalMp4,
                    srtFile = srtOut,
                    galleryUri = galleryUri,
                    chaptersCompleted = chapterFiles.size,
                    durationSec = totalDurationSec,
                    pausedByCheckpoint = pausedEarly
                )
            }
        }
    }

    private suspend fun renderSingleChapter(
        context: Context,
        projectDna: ProjectDNA,
        scenes: List<SceneSpec>,
        outputMp4: File,
        width: Int,
        height: Int,
        fps: Int,
        depthEstimator: DepthEstimator,
        repository: CarbonVideoRepository? = null,
        onChapterProgress: (Float) -> Unit
    ) {
        // Check if this single-scene chapter is an imported Path 3 highlight clip
        if (scenes.size == 1 && !scenes.first().importedClipUri.isNullOrBlank()) {
            val scene = scenes.first()
            val clipUri = Uri.parse(scene.importedClipUri)
            val normRes = CloudHighlightImporter.normalizeHighlightClipToChapter(
                context = context,
                sourceUri = clipUri,
                outputMp4 = outputMp4,
                targetWidth = width,
                targetHeight = height,
                targetFps = fps,
                maxDurationSec = scene.durationSec,
                vfxConfig = projectDna.vfxConfig,
                subtitleText = scene.subtitleText.ifBlank { scene.narrationText },
                onProgress = onChapterProgress
            )
            if (normRes.isSuccess) return
        }

        // 1) Synthesize per-scene Aura-2/Offline narration WAV + BGM/Foley + Karaoke alignment (VID-02..04, VID-13)
        val scenePcms = mutableListOf<DecodedPcm?>()
        val sceneDurationsMs = mutableListOf<Long>()
        val sfxCues = mutableListOf<SfxCue>()
        val captionSegments = mutableListOf<AlignedCaptionSegment?>()
        val tempWavFiles = mutableListOf<File>()
        try {
            var timelineCursorMs = 0L
            for ((idx, scene) in scenes.withIndex()) {
                val speed = scene.speedFactor.coerceIn(0.25f, 4.0f)
                val durMs = ((scene.durationSec.coerceIn(1, 60) * 1000L) / speed)
                    .roundToLong()
                    .coerceIn(500L, 60_000L)
                sceneDurationsMs.add(durMs)
                sfxCues.add(scene.sfxCue)
                var sceneWavFile: File? = null
                var decodedScenePcm: DecodedPcm? = null
                if (scene.narrationText.isNotBlank()) {
                    val wavFile = File(outputMp4.parentFile ?: context.cacheDir, "tts_${scene.sceneId}_$idx.wav")
                    val voiceId = scene.speakerVoiceId.ifBlank { projectDna.audioMix.speakerVoiceId }
                    val gatewaySpeechFile = repository?.synthesizeAuraSpeech(
                        text = scene.narrationText,
                        voiceId = voiceId,
                        languageBcp47 = scene.narrationLanguage,
                        format = "wav"
                    )?.getOrNull()
                    val synthesized = if (gatewaySpeechFile != null && gatewaySpeechFile.exists() && gatewaySpeechFile.length() > 44L) {
                        gatewaySpeechFile.copyTo(wavFile, overwrite = true)
                        runCatching { gatewaySpeechFile.delete() }
                        true
                    } else {
                        ChronosAudioMixer.synthesizeOfflineNarrationWav(
                            context = context,
                            text = scene.narrationText,
                            languageTag = scene.narrationLanguage,
                            outWavFile = wavFile
                        )
                    }
                    if (synthesized && wavFile.exists()) {
                        tempWavFiles.add(wavFile)
                        sceneWavFile = wavFile
                        decodedScenePcm = ChronosAudioMixer.decodeWavPcm16(wavFile.readBytes())
                    }
                }
                scenePcms.add(decodedScenePcm)

                val subText = scene.subtitleText.ifBlank { scene.narrationText }.trim()
                if (subText.isNotEmpty() && projectDna.subtitleConfig.enabled) {
                    captionSegments.add(
                        KaraokeCaptionAligner.alignSegment(
                            repository = repository,
                            transcript = subText,
                            audioFile = sceneWavFile,
                            startMs = timelineCursorMs,
                            durationMs = durMs,
                            languageTag = scene.narrationLanguage
                        )
                    )
                } else {
                    captionSegments.add(null)
                }
                timelineCursorMs += durMs
            }

            // Optional BGM stem via FoleyAndBgmEngine (VID-03)
            val totalChapterSec = (sceneDurationsMs.sum() / 1000L).toInt().coerceIn(2, 30)
            val bgmPcm = if (projectDna.audioMix.bgmPrompt.isNotBlank() && projectDna.audioMix.bgmGain > 0.02f) {
                val res = FoleyAndBgmEngine.generateOrFetchStem(
                    context = context,
                    repository = repository,
                    prompt = projectDna.audioMix.bgmPrompt,
                    mode = "bgm",
                    durationSec = totalChapterSec
                ).getOrNull()
                res?.localWavFilePath?.let { path ->
                    runCatching { ChronosAudioMixer.decodeWavPcm16(File(path).readBytes()) }.getOrNull()
                }
            } else null

            val mixedPcmBytes = ChronosAudioMixer.buildThreeTrackStudioMix(
                voicePcmList = scenePcms,
                sceneDurationsMs = sceneDurationsMs,
                bgmPcm = bgmPcm,
                sfxCues = sfxCues,
                voiceGain = projectDna.audioMix.voiceGain,
                bgmGain = projectDna.audioMix.bgmGain,
                foleyGain = projectDna.audioMix.foleyGain,
                duckingDb = projectDna.audioMix.duckingDb,
                pitchFactor = projectDna.audioMix.pitchFactor,
                reverbWet = projectDna.audioMix.reverbWet,
                normalizeLufs = projectDna.audioMix.normalizeLufs
            )
            val rmsEnvelope = ChronosAudioMixer.extractFrameRmsEnvelope(mixedPcmBytes, fps)

            // 2) Render H.264 video stream via OpenGL ES 3.0 -> MediaCodec Surface
            val videoOnlyFile = File(outputMp4.parentFile ?: context.cacheDir, "${outputMp4.nameWithoutExtension}_v.mp4")
            encodeVideoTrack(
                context = context,
                projectDna = projectDna,
                scenes = scenes,
                sceneDurationsMs = sceneDurationsMs,
                captionSegments = captionSegments,
                rmsEnvelope = rmsEnvelope,
                videoOnlyFile = videoOnlyFile,
                width = width,
                height = height,
                fps = fps,
                depthEstimator = depthEstimator,
                onProgress = { vf -> onChapterProgress(vf * 0.85f) }
            )

            // 3) Encode AAC audio & mux with H.264 video into chapter MP4
            val audioOnlyFile = File(outputMp4.parentFile ?: context.cacheDir, "${outputMp4.nameWithoutExtension}_a.mp4")
            encodeAacTrack(mixedPcmBytes, audioOnlyFile)
            onChapterProgress(0.95f)
            muxVideoAndAudio(videoOnlyFile, audioOnlyFile, outputMp4)
            runCatching { videoOnlyFile.delete() }
            runCatching { audioOnlyFile.delete() }
            onChapterProgress(1.0f)
        } finally {
            tempWavFiles.forEach { runCatching { it.delete() } }
        }
    }

    private suspend fun encodeVideoTrack(
        context: Context,
        projectDna: ProjectDNA,
        scenes: List<SceneSpec>,
        sceneDurationsMs: List<Long>,
        captionSegments: List<AlignedCaptionSegment?>,
        rmsEnvelope: FloatArray,
        videoOnlyFile: File,
        width: Int,
        height: Int,
        fps: Int,
        depthEstimator: DepthEstimator,
        onProgress: (Float) -> Unit
    ) {
        val safeW = ((width + 8) / 16 * 16).coerceIn(256, 1920)
        val safeH = ((height + 8) / 16 * 16).coerceIn(256, 1920)
        val sceneFrameCounts = sceneDurationsMs.map { durMs ->
            ((durMs * fps) / 1000L).toInt().coerceAtLeast(1)
        }
        val totalFrames = sceneFrameCounts.sum().coerceAtLeast(fps)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, safeW, safeH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(
                MediaFormat.KEY_BIT_RATE,
                projectDna.targetBitrateBps.coerceIn(1_200_000, if (safeW >= 1920) 8_000_000 else 5_500_000)
            )
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val lottieDrawable = loadBundledLottieDrawable(context, projectDna.lottieOverlay, safeW, safeH)
        val renderer = ChronosEs3VfxRenderer()
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(videoOnlyFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIdx = -1

        var cachedStill: Bitmap? = null
        var cachedDepth: Bitmap? = null
        var prevSceneLastFrame: Bitmap? = null

        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            check(renderer.attachCodecWindowSurface(surface, safeW, safeH)) {
                "OpenGL ES 3.0 EGL surface attachment failed."
            }
            encoder.start()
            val info = MediaCodec.BufferInfo()

            var globalFrame = 0
            for ((sceneIdx, scene) in scenes.withIndex()) {
                val sceneFrames = sceneFrameCounts.getOrElse(sceneIdx) { scene.durationSec * fps }.coerceAtLeast(1)
                val useOfflinePuppet = projectDna.renderMode == RenderMode.OFFLINE_SHADOW_PUPPET_VECTOR ||
                    (scene.stillImageUri.isNullOrBlank() && projectDna.renderMode != RenderMode.CLOUD_GPU_CLIP_HYBRID)

                if (!useOfflinePuppet) {
                    cachedStill?.recycle(); cachedStill = null
                    cachedDepth?.recycle(); cachedDepth = null
                    val srcPath = scene.stillImageUri ?: projectDna.characterSheets.firstOrNull()?.referenceImageUri
                    val loaded = srcPath?.let { path ->
                        if (path.startsWith("content://")) {
                            context.contentResolver.openInputStream(Uri.parse(path))?.use { BitmapFactory.decodeStream(it) }
                        } else {
                            val cleanPath = path.removePrefix("file://")
                            File(cleanPath).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }
                        }
                    }
                    if (loaded != null) {
                        cachedStill = loaded
                        val depthBmp = scene.depthMapUri?.let { dPath ->
                            val cleanD = dPath.removePrefix("file://")
                            File(cleanD).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }
                        } ?: depthEstimator.estimateDepth(loaded, cacheKeyHint = scene.sceneId).depthBitmap
                        cachedDepth = depthBmp
                    }
                }

                val eyeHex = projectDna.characterSheets.firstOrNull()?.emissiveEyeColorHex
                val subText = scene.subtitleText.ifBlank { scene.narrationText }
                val puppetAction = PuppetAction.detectFromPrompt(scene.prompt)
                val captionSeg = captionSegments.getOrNull(sceneIdx)
                val prevScene = scenes.getOrNull(sceneIdx - 1)
                val transitionType = prevScene?.let { TransitionShaderType.fromWire(it.transitionShader) }
                val transitionFrames = if (prevScene != null && prevSceneLastFrame != null) {
                    (prevScene.transitionDurationSec.coerceIn(0.2f, 1.5f) * fps).roundToInt().coerceIn(2, sceneFrames / 2 + 1)
                } else 0

                for (sf in 0 until sceneFrames) {
                    val ptsUs = (globalFrame.toLong() * 1_000_000L) / fps
                    val ptsMs = ptsUs / 1_000L
                    val timeSec = ptsUs / 1_000_000f
                    val progress = sf.toFloat() / (sceneFrames - 1).coerceAtLeast(1)
                    val audioRms = rmsEnvelope.getOrElse(globalFrame) { 0.15f }
                    val cam = CameraUniformState.forMotion(
                        motion = scene.cameraMotion,
                        progress = progress,
                        audioRms = audioRms,
                        shakeMultiplier = 1f + projectDna.vfxConfig.shakeIntensity
                    )
                    val frameVfx = projectDna.vfxConfig.copy(
                        candleFlicker = (projectDna.vfxConfig.candleFlicker + audioRms * 0.45f).coerceIn(0f, 1f)
                    )

                    val baseColor: Bitmap
                    val pairDepth: Bitmap?
                    var recyclePerFrame = false

                    if (cachedStill != null && !useOfflinePuppet) {
                        baseColor = cachedStill!!
                        pairDepth = cachedDepth
                    } else {
                        val layerPair = OfflineShadowCinemaEngine.renderCompositeFrameAndDepth(
                            prompt = scene.prompt,
                            width = safeW,
                            height = safeH,
                            timeSec = timeSec,
                            audioRms = audioRms,
                            seed = projectDna.seedLock + scene.orderIndex,
                            eyeColorHex = eyeHex,
                            actionOverride = puppetAction
                        )
                        baseColor = layerPair.colorBitmap
                        pairDepth = layerPair.depthBitmap
                        recyclePerFrame = true
                    }

                    // Transition shader frame blend across adjacent scenes (VID-10)
                    var pairColor = baseColor
                    var createdTransitionBmp = false
                    if (sf < transitionFrames && prevSceneLastFrame != null && transitionType != null) {
                        val tProg = (sf + 1).toFloat() / transitionFrames.toFloat()
                        pairColor = ChronosEs3VfxRenderer.applyTransitionFrame(
                            fromBmp = prevSceneLastFrame!!,
                            toBmp = baseColor,
                            transitionModeIndex = transitionType.shaderModeIndex,
                            progress = tProg,
                            width = safeW,
                            height = safeH
                        )
                        createdTransitionBmp = true
                    }

                    // Composite Karaoke Caption + Watermark + Bundled Lottie Overlay (VID-04, VID-05, VID-15)
                    val customOverlay = buildFrameOverlayBitmap(
                        context = context,
                        width = safeW,
                        height = safeH,
                        ptsMs = ptsMs,
                        subText = subText,
                        captionSegment = captionSeg,
                        subtitleConfig = projectDna.subtitleConfig,
                        burnSubtitles = frameVfx.burnSubtitles,
                        lottieDrawable = lottieDrawable,
                        progress = progress
                    )

                    try {
                        renderer.renderFrameToAttachedSurface(
                            colorBitmap = pairColor,
                            depthBitmap = pairDepth,
                            vfxConfig = frameVfx,
                            cameraState = cam,
                            timeSec = timeSec,
                            presentationTimeNs = ptsUs * 1_000L,
                            subtitleText = if (customOverlay == null) subText else null,
                            motionBrush = scene.motionBrush,
                            customOverlayBitmap = customOverlay
                        )
                        if (sf == sceneFrames - 1) {
                            prevSceneLastFrame?.recycle()
                            prevSceneLastFrame = Bitmap.createScaledBitmap(baseColor, safeW, safeH, true)
                        }
                    } finally {
                        customOverlay?.recycle()
                        if (createdTransitionBmp) pairColor.recycle()
                        if (recyclePerFrame) {
                            baseColor.recycle()
                            pairDepth?.recycle()
                        }
                    }

                    val st = drainVideoEncoder(encoder, info, muxer, trackIdx, muxerStarted, eos = false)
                    trackIdx = st.first
                    muxerStarted = st.second
                    globalFrame++
                    if (globalFrame % 6 == 0) {
                        onProgress(globalFrame.toFloat() / totalFrames.toFloat())
                    }
                }
            }
            encoder.signalEndOfInputStream()
            val finalSt = drainVideoEncoder(encoder, info, muxer, trackIdx, muxerStarted, eos = true)
            muxerStarted = finalSt.second
        } finally {
            prevSceneLastFrame?.recycle()
            cachedStill?.recycle()
            cachedDepth?.recycle()
            runCatching { renderer.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    /**
     * **VID-11: 1-Tap Re-Render Single Scene & Lossless Splice**
     * Re-renders ONLY [sceneIndex] and splices surrounding unchanged scenes losslessly into [outputMp4File].
     */
    suspend fun rerenderSingleSceneAndSplice(
        context: Context,
        projectDna: ProjectDNA,
        sceneIndex: Int,
        requestedResolution: String = "720p",
        depthEstimator: DepthEstimator = DepthEstimator(context),
        repository: CarbonVideoRepository? = null,
        onProgress: (percent: Int, status: String) -> Unit = { _, _ -> }
    ): Result<ChapterRenderResult> = withContext(Dispatchers.IO) {
        runCatching {
            val targetScene = projectDna.scenes.getOrNull(sceneIndex)
                ?: error("Scene index $sceneIndex out of bounds")
            VideoRenderPipeline.withExclusiveRenderSession {
                val profile = DeviceCapabilityTier.detectProfile(context)
                val (targetW, targetH) = profile.resolveVideoDimensions(projectDna.aspectRatio, requestedResolution)
                val fps = projectDna.exportFps.coerceIn(24, profile.tier.targetFps.coerceAtLeast(30))
                    .let { if (profile.tier == HardwareTier.ENTRY_LOW_RAM) it.coerceAtMost(30) else it }

                val workDir = File(MediaExportHelper.videosDir(context), "proj_${projectDna.projectId}").apply { mkdirs() }
                val sliceDir = File(workDir, "scene_slices").apply { mkdirs() }

                val sliceFiles = mutableListOf<File>()
                val total = projectDna.scenes.size.coerceAtLeast(1)
                for ((idx, scene) in projectDna.scenes.withIndex()) {
                    val sliceFile = File(sliceDir, "scene_${scene.sceneId}_$idx.mp4")
                    if (idx == sceneIndex || !sliceFile.exists() || sliceFile.length() < 4000L) {
                        onProgress(((idx * 85) / total).coerceIn(5, 85), "Re-rendering Scene ${idx + 1}/$total...")
                        renderSingleChapter(
                            context = context,
                            projectDna = projectDna,
                            scenes = listOf(if (idx == sceneIndex) targetScene else scene),
                            outputMp4 = sliceFile,
                            width = targetW,
                            height = targetH,
                            fps = fps,
                            depthEstimator = depthEstimator,
                            repository = repository
                        ) { f ->
                            onProgress((((idx + f) * 85f) / total).toInt().coerceIn(5, 88), "Scene ${idx + 1} • ${(f * 100).toInt()}%")
                        }
                    }
                    sliceFiles.add(sliceFile)
                }

                val finalMp4 = File(MediaExportHelper.videosDir(context), "sandy_${projectDna.projectId}.mp4")
                onProgress(92, "Splicing updated scene cleanly...")
                if (sliceFiles.size == 1) {
                    sliceFiles.first().copyTo(finalMp4, overwrite = true)
                } else {
                    VideoRenderPipeline.appendMp4FilesSequential(sliceFiles, finalMp4)
                }
                val srtOut = File(MediaExportHelper.videosDir(context), "sandy_${projectDna.projectId}.srt")
                ChronosAudioMixer.writeSrtSubtitles(projectDna.scenes, srtOut)
                onProgress(100, "Spliced Scene ${sceneIndex + 1}")
                ChapterRenderResult(
                    outputMp4File = finalMp4,
                    srtFile = srtOut,
                    galleryUri = null,
                    chaptersCompleted = sliceFiles.size,
                    durationSec = projectDna.scenes.sumOf { it.durationSec }.coerceAtLeast(1),
                    pausedByCheckpoint = false
                )
            }
        }
    }

    /**
     * **VID-05: Genuine Media3 LottieOverlay Factory** using `androidx.media3.effect.lottie.LottieOverlay`.
     */
    @OptIn(UnstableApi::class)
    fun createLottieMedia3Overlay(context: Context, choice: LottieOverlayChoice): LottieOverlay? {
        if (choice == LottieOverlayChoice.NONE) return null
        val rawRes = when (choice) {
            LottieOverlayChoice.LOWER_THIRD -> R.raw.lottie_lower_third
            LottieOverlayChoice.CINEMATIC_STING -> R.raw.lottie_cinematic_sting
            LottieOverlayChoice.NONE -> return null
        }
        val comp = LottieCompositionFactory.fromRawResSync(context, rawRes).value ?: return null
        val provider = object : LottieOverlay.LottieProvider {
            override fun getLottieComposition() = comp
            override fun release() {}
        }
        return LottieOverlay.Builder(provider)
            .setOverlaySettings(StaticOverlaySettings.Builder().setAlphaScale(0.92f).build())
            .setSpeed(1.0f)
            .build()
    }

    /**
     * **VID-06: Genuine Media3 SpeedProvider Factory** driven by [SpeedRampKeyframe]s.
     */
    @OptIn(UnstableApi::class)
    fun createMedia3SpeedProvider(
        keyframes: List<SpeedRampKeyframe>,
        totalDurationUs: Long
    ): SpeedProvider {
        val safeTotal = totalDurationUs.coerceAtLeast(1_000_000L)
        return object : SpeedProvider {
            override fun getSpeed(timeUs: Long): Float {
                val frac = (timeUs.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
                val match = keyframes.firstOrNull { frac in it.startFrac..it.endFrac }
                return (match?.speedMultiplier ?: 1.0f).coerceIn(0.25f, 4.0f)
            }

            override fun getNextSpeedChangeTimeUs(timeUs: Long): Long {
                val boundaries = keyframes.flatMap {
                    listOf((it.startFrac * safeTotal).toLong(), (it.endFrac * safeTotal).toLong())
                }.distinct().sorted()
                return boundaries.firstOrNull { it > timeUs } ?: Long.MAX_VALUE
            }
        }
    }

    private fun loadBundledLottieDrawable(
        context: Context,
        choice: LottieOverlayChoice,
        width: Int,
        height: Int
    ): LottieDrawable? {
        val rawRes = when (choice) {
            LottieOverlayChoice.NONE -> return null
            LottieOverlayChoice.LOWER_THIRD -> R.raw.lottie_lower_third
            LottieOverlayChoice.CINEMATIC_STING -> R.raw.lottie_cinematic_sting
        }
        val comp = LottieCompositionFactory.fromRawResSync(context, rawRes).value ?: return null
        return LottieDrawable().apply {
            composition = comp
            setBounds(0, 0, width, height)
        }
    }

    private fun buildFrameOverlayBitmap(
        context: Context,
        width: Int,
        height: Int,
        ptsMs: Long,
        subText: String,
        captionSegment: AlignedCaptionSegment?,
        subtitleConfig: SubtitleWatermarkConfig,
        burnSubtitles: Boolean,
        lottieDrawable: LottieDrawable?,
        progress: Float
    ): Bitmap? {
        val hasWatermark = subtitleConfig.watermarkText.isNotBlank() && subtitleConfig.watermarkOpacity > 0.02f
        val hasCaption = burnSubtitles && subtitleConfig.enabled && subText.isNotBlank()
        val hasLottie = lottieDrawable != null
        if (!hasWatermark && !hasCaption && !hasLottie) return null

        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (lottieDrawable != null) {
            lottieDrawable.progress = progress.coerceIn(0f, 1f)
            lottieDrawable.draw(canvas)
        }
        if (hasCaption || hasWatermark || subtitleConfig.showReelsSafeZoneGuide) {
            val captionBmp = KaraokeCaptionAligner.renderCaptionAndWatermarkOverlay(
                context = context,
                width = width,
                height = height,
                text = if (hasCaption) subText else "",
                currentTimestampMs = ptsMs,
                wordTimings = captionSegment?.words.orEmpty(),
                config = subtitleConfig.copy(enabled = hasCaption)
            )
            canvas.drawBitmap(captionBmp, 0f, 0f, null)
            captionBmp.recycle()
        }
        return out
    }

    private fun drainVideoEncoder(
        encoder: MediaCodec,
        info: MediaCodec.BufferInfo,
        muxer: MediaMuxer,
        initialTrackIdx: Int,
        initialMuxerStarted: Boolean,
        eos: Boolean
    ): Pair<Int, Boolean> {
        var trackIdx = initialTrackIdx
        var muxerStarted = initialMuxerStarted
        while (true) {
            val outIdx = encoder.dequeueOutputBuffer(info, if (eos) 10_000L else 0L)
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (!eos) break
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    trackIdx = muxer.addTrack(encoder.outputFormat)
                    muxer.start()
                    muxerStarted = true
                }
            } else if (outIdx >= 0) {
                val data = encoder.getOutputBuffer(outIdx)
                if (data != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    muxer.writeSampleData(trackIdx, data, info)
                }
                encoder.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        }
        return trackIdx to muxerStarted
    }

    private fun encodeAacTrack(pcmBytes: ByteArray, audioOnlyMp4: File) {
        val sampleRate = ChronosAudioMixer.STANDARD_SAMPLE_RATE
        val channels = ChronosAudioMixer.STANDARD_CHANNELS
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(audioOnlyMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIdx = -1
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            val info = MediaCodec.BufferInfo()
            var offset = 0
            var inputDone = false
            var outputDone = false
            var totalSamplesFed = 0L

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = encoder.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = encoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            if (offset >= pcmBytes.size) {
                                encoder.queueInputBuffer(inIdx, 0, 0, (totalSamplesFed * 1_000_000L) / sampleRate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val chunk = min(inBuf.remaining(), pcmBytes.size - offset)
                                inBuf.put(pcmBytes, offset, chunk)
                                val ptsUs = (totalSamplesFed * 1_000_000L) / sampleRate
                                totalSamplesFed += (chunk / 4L)
                                offset += chunk
                                encoder.queueInputBuffer(inIdx, 0, chunk, ptsUs, 0)
                            }
                        }
                    }
                }
                val outIdx = encoder.dequeueOutputBuffer(info, 5_000L)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxerStarted) {
                        trackIdx = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                } else if (outIdx >= 0) {
                    val outBuf = encoder.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && muxerStarted) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIdx, outBuf, info)
                    }
                    encoder.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun muxVideoAndAudio(videoOnly: File, audioOnly: File, outMp4: File) {
        val vExt = MediaExtractor()
        val aExt = MediaExtractor()
        val muxer = MediaMuxer(outMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        try {
            vExt.setDataSource(videoOnly.absolutePath)
            val vTrack = 0
            val outV = muxer.addTrack(vExt.getTrackFormat(vTrack))

            aExt.setDataSource(audioOnly.absolutePath)
            val outA = if (aExt.trackCount > 0) muxer.addTrack(aExt.getTrackFormat(0)) else -1

            muxer.start()
            muxerStarted = true
            val buf = ByteBuffer.allocateDirect(512 * 1024)
            val info = MediaCodec.BufferInfo()

            vExt.selectTrack(vTrack)
            while (true) {
                buf.clear()
                val sz = vExt.readSampleData(buf, 0)
                if (sz < 0) break
                info.set(0, sz, vExt.sampleTime.coerceAtLeast(0L), mapExtractorFlags(vExt.sampleFlags))
                muxer.writeSampleData(outV, buf, info)
                vExt.advance()
            }
            if (outA >= 0) {
                aExt.selectTrack(0)
                while (true) {
                    buf.clear()
                    val sz = aExt.readSampleData(buf, 0)
                    if (sz < 0) break
                    info.set(0, sz, aExt.sampleTime.coerceAtLeast(0L), mapExtractorFlags(aExt.sampleFlags))
                    muxer.writeSampleData(outA, buf, info)
                    aExt.advance()
                }
            }
        } finally {
            runCatching { vExt.release() }
            runCatching { aExt.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var flags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return flags
    }
}
