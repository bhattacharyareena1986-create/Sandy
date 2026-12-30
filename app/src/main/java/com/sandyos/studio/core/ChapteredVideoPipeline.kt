package com.sandyos.studio.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.example.media.MediaExportHelper
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.DecodedPcm
import com.example.multimodal.video.VideoRenderPipeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.min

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
        onProgress: (percent: Int, status: String) -> Unit = { _, _ -> }
    ): Result<ChapterRenderResult> = withContext(Dispatchers.IO) {
        runCatching {
            VideoRenderPipeline.withExclusiveRenderSession {
                val profile = DeviceCapabilityTier.detectProfile(context)
                val (targetW, targetH) = profile.resolveVideoDimensions(projectDna.aspectRatio, requestedResolution)
                val fps = profile.tier.targetFps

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
                        depthEstimator = depthEstimator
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

        // 1) Synthesize per-scene narration WAV + sidechain ducked 48kHz stereo track + RMS envelope
        val scenePcms = mutableListOf<DecodedPcm?>()
        val sceneDurationsMs = mutableListOf<Long>()
        val sfxCues = mutableListOf<SfxCue>()
        val tempWavFiles = mutableListOf<File>()
        try {
            for ((idx, scene) in scenes.withIndex()) {
                sceneDurationsMs.add(scene.durationSec.coerceIn(1, 60) * 1000L)
                sfxCues.add(scene.sfxCue)
                if (scene.narrationText.isNotBlank()) {
                    val wavFile = File(outputMp4.parentFile ?: context.cacheDir, "tts_${scene.sceneId}_$idx.wav")
                    val ttsOk = ChronosAudioMixer.synthesizeOfflineNarrationWav(
                        context = context,
                        text = scene.narrationText,
                        languageTag = scene.narrationLanguage,
                        outWavFile = wavFile
                    )
                    if (ttsOk && wavFile.exists()) {
                        tempWavFiles.add(wavFile)
                        scenePcms.add(ChronosAudioMixer.decodeWavPcm16(wavFile.readBytes()))
                    } else {
                        scenePcms.add(null)
                    }
                } else {
                    scenePcms.add(null)
                }
            }

            val hasAnyCue = sfxCues.any { it != SfxCue.NONE }
            val mixedPcmBytes = if (hasAnyCue) {
                ChronosAudioMixer.buildStereoTrackWithSidechainDucking(
                    scenePcmList = scenePcms,
                    sceneDurationsMs = sceneDurationsMs,
                    sfxCues = sfxCues
                )
            } else {
                ChronosAudioMixer.buildStandardizedStereoTrack(
                    scenePcmList = scenePcms,
                    sceneDurationsMs = sceneDurationsMs,
                    genre = com.example.multimodal.video.ChronosGenre.AUTO
                )
            }
            val rmsEnvelope = ChronosAudioMixer.extractFrameRmsEnvelope(mixedPcmBytes, fps)

            // 2) Render H.264 video stream via OpenGL ES 3.0 -> MediaCodec Surface
            val videoOnlyFile = File(outputMp4.parentFile ?: context.cacheDir, "${outputMp4.nameWithoutExtension}_v.mp4")
            encodeVideoTrack(
                context = context,
                projectDna = projectDna,
                scenes = scenes,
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
        val totalFrames = scenes.sumOf { it.durationSec * fps }.coerceAtLeast(fps)

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, safeW, safeH).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, if (safeW >= 1920) 6_000_000 else 3_200_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val renderer = ChronosEs3VfxRenderer()
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val muxer = MediaMuxer(videoOnlyFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var muxerStarted = false
        var trackIdx = -1

        // 2-bitmap sliding window budget strictly bounded (at most 1 scene color + 1 scene depth active)
        var cachedStill: Bitmap? = null
        var cachedDepth: Bitmap? = null

        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = encoder.createInputSurface()
            check(renderer.attachCodecWindowSurface(surface, safeW, safeH)) {
                "OpenGL ES 3.0 EGL surface attachment failed."
            }
            encoder.start()
            val info = MediaCodec.BufferInfo()

            var globalFrame = 0
            for (scene in scenes) {
                val sceneFrames = (scene.durationSec * fps).coerceAtLeast(1)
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

                for (sf in 0 until sceneFrames) {
                    val ptsUs = (globalFrame.toLong() * 1_000_000L) / fps
                    val timeSec = ptsUs / 1_000_000f
                    val progress = sf.toFloat() / (sceneFrames - 1).coerceAtLeast(1)
                    val audioRms = rmsEnvelope.getOrElse(globalFrame) { 0.15f }
                    val cam = CameraUniformState.forMotion(scene.cameraMotion, progress, audioRms)
                    val frameVfx = projectDna.vfxConfig.copy(
                        candleFlicker = (projectDna.vfxConfig.candleFlicker + audioRms * 0.45f).coerceIn(0f, 1f)
                    )

                    val pairColor: Bitmap
                    val pairDepth: Bitmap?
                    var recyclePerFrame = false

                    if (cachedStill != null && !useOfflinePuppet) {
                        pairColor = cachedStill!!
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
                        pairColor = layerPair.colorBitmap
                        pairDepth = layerPair.depthBitmap
                        recyclePerFrame = true
                    }

                    try {
                        renderer.renderFrameToAttachedSurface(
                            colorBitmap = pairColor,
                            depthBitmap = pairDepth,
                            vfxConfig = frameVfx,
                            cameraState = cam,
                            timeSec = timeSec,
                            presentationTimeNs = ptsUs * 1_000L,
                            subtitleText = subText
                        )
                    } finally {
                        if (recyclePerFrame) {
                            pairColor.recycle()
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
            cachedStill?.recycle()
            cachedDepth?.recycle()
            runCatching { renderer.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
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
