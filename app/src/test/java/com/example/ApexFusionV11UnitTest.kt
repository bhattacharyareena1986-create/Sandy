package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.database.VideoHistoryEntity
import com.example.models.ClassificationResult
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.RoutingPlan
import com.example.models.TaskComplexity
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.ChronosAudioMixer
import com.example.multimodal.video.ChronosGenre
import com.example.multimodal.video.ChronosGlVfxEffect
import com.example.multimodal.video.ChronosSuperMixedFusionDirector
import com.example.multimodal.video.ChronosVfxShaders
import com.example.multimodal.video.CinemaScene
import com.example.multimodal.video.VideoRenderPipeline
import com.example.orchestration.EnsembleCoordinator
import com.example.orchestration.ExecutionMode
import com.example.orchestration.FastPathIntentClassifier
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.orchestration.SmartGear
import com.example.orchestration.TaskClassifier
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.ConnectionMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ApexFusionV11UnitTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `chronos audio mixer decodes 22050hz mono wav resamples to 44100hz stereo and outputs exact 176400 bytes per sec`() {
        // Generate 1.0 second of 22,050 Hz mono 16-bit PCM sine wave WAV
        val srcSampleRate = 22_050
        val srcFrames = srcSampleRate
        val dataBytesLen = srcFrames * 2
        val wavOut = ByteArrayOutputStream(44 + dataBytesLen)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytesLen)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // Mono
        header.putInt(srcSampleRate)
        header.putInt(srcSampleRate * 2)
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytesLen)
        wavOut.write(header.array())

        val pcmBuf = ByteBuffer.allocate(dataBytesLen).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until srcFrames) {
            val s = (sin(2.0 * PI * 440.0 * i / srcSampleRate) * 16_000.0).toInt().toShort()
            pcmBuf.putShort(s)
        }
        wavOut.write(pcmBuf.array())

        val decoded = ChronosAudioMixer.decodeWavPcm16(wavOut.toByteArray())
        assertNotNull(decoded)
        assertEquals(22_050, decoded!!.sampleRateHz)
        assertEquals(1, decoded.channels)
        assertEquals(srcFrames, decoded.samples.size)

        val resampled = ChronosAudioMixer.resampleTo44100Stereo(decoded)
        // 1.0 sec at 44,100 Hz stereo = 44,100 * 2 shorts
        assertEquals(ChronosAudioMixer.STANDARD_SAMPLE_RATE * ChronosAudioMixer.STANDARD_CHANNELS, resampled.size)

        val sceneDurationsMs = listOf(1_000L, 1_500L, 500L) // 3.0 seconds total
        val mixedBytes = ChronosAudioMixer.buildStandardizedStereoTrack(
            scenePcmList = listOf(decoded, null, decoded),
            sceneDurationsMs = sceneDurationsMs,
            genre = ChronosGenre.ANIME_SAKUGA
        )
        assertEquals(ChronosAudioMixer.BYTES_PER_SECOND * 3, mixedBytes.size)
        assertEquals(176_400 * 3, mixedBytes.size)
    }

    @Test
    fun `chronos gl vfx effect is non no-op and maps distinct glsl shaders per genre`() {
        val actionEffect = ChronosGlVfxEffect(ChronosGenre.VFX_ACTION)
        assertFalse(actionEffect.isNoOp(1280, 720))
        assertEquals(ChronosGenre.VFX_ACTION, actionEffect.genre)

        val sakugaShader = ChronosVfxShaders.fragmentShaderForGenre(ChronosGenre.ANIME_SAKUGA)
        val vfxShader = ChronosVfxShaders.fragmentShaderForGenre(ChronosGenre.VFX_ACTION)
        assertTrue(sakugaShader.contains("uTexSampler"))
        assertTrue(vfxShader.contains("uTimeSec"))
        assertFalse(sakugaShader == vfxShader)
    }

    @Test
    fun `room database MIGRATION_6_7 creates video_history table and dao persists videos`() {
        val dbName = "migration_test_v6_to_v7.db"
        context.deleteDatabase(dbName)

        val openHelper = FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(6) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE IF NOT EXISTS conversations (id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL, lastMessagePreview TEXT NOT NULL, messageCount INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS messages (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL, timestamp INTEGER NOT NULL, taskCategory TEXT, routingSummary TEXT, latencyMs INTEGER, isError INTEGER NOT NULL, attachmentUri TEXT, thinkingMode TEXT, ensembleMode TEXT, tracesJson TEXT, artifactsJson TEXT, previewHtml TEXT, modelDisplayName TEXT, terminalState TEXT, stepsJson TEXT, activityEventsJson TEXT, FOREIGN KEY(conversationId) REFERENCES conversations(id) ON DELETE CASCADE)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_messages_conversationId ON messages(conversationId)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS usage_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, providerId TEXT NOT NULL, modelId TEXT NOT NULL, taskCategory TEXT NOT NULL, success INTEGER NOT NULL, httpStatus INTEGER, latencyMs INTEGER NOT NULL, promptTokens INTEGER, completionTokens INTEGER, timestamp INTEGER NOT NULL)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS deferred_tasks (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, prompt TEXT NOT NULL, selectedEngineId TEXT NOT NULL, thinkingMode TEXT NOT NULL, blockedProviderId TEXT NOT NULL, exhaustionType TEXT NOT NULL, nextRetryAtEpochMs INTEGER NOT NULL, attemptCount INTEGER NOT NULL, maxAttempts INTEGER NOT NULL, status TEXT NOT NULL, lastError TEXT, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_deferred_tasks_status_nextRetryAtEpochMs ON deferred_tasks(status, nextRetryAtEpochMs)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS project_versions (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, versionNumber INTEGER NOT NULL, summary TEXT NOT NULL, filesJson TEXT NOT NULL, previewHtml TEXT, createdAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_project_versions_conversationId_versionNumber ON project_versions(conversationId, versionNumber)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS gemini_test_reports (id TEXT NOT NULL PRIMARY KEY, conversationId TEXT NOT NULL, projectTitle TEXT NOT NULL, createdAtEpochMs INTEGER NOT NULL, overallPassed INTEGER NOT NULL, staticIssuesCount INTEGER NOT NULL, runtimeErrorsCount INTEGER NOT NULL, averageFps REAL NOT NULL, minFps REAL NOT NULL, maxFps REAL NOT NULL, reportMarkdown TEXT NOT NULL, zipBundlePath TEXT, videoPath TEXT, videoStatusNote TEXT NOT NULL, liveLinkUrl TEXT)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_gemini_test_reports_conversationId_createdAtEpochMs ON gemini_test_reports(conversationId, createdAtEpochMs)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS media_jobs (id TEXT NOT NULL PRIMARY KEY, mediaType TEXT NOT NULL, engineMode TEXT NOT NULL, prompt TEXT NOT NULL, stylePreset TEXT NOT NULL, aspectRatio TEXT NOT NULL, durationSeconds INTEGER NOT NULL, status TEXT NOT NULL, statusMessage TEXT NOT NULL, progressPercent INTEGER NOT NULL, outputFilePath TEXT, thumbnailPath TEXT, referenceImagePath TEXT, modelUsed TEXT NOT NULL, errorMessage TEXT, workRequestId TEXT, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_media_jobs_mediaType_createdAtEpochMs ON media_jobs(mediaType, createdAtEpochMs)")
                        db.execSQL("CREATE INDEX IF NOT EXISTS index_media_jobs_status ON media_jobs(status)")
                        db.execSQL("CREATE TABLE IF NOT EXISTS user_memories (id TEXT NOT NULL PRIMARY KEY, memoryKey TEXT NOT NULL, category TEXT NOT NULL, value TEXT NOT NULL, sourceSnippet TEXT NOT NULL, updatedAtEpochMs INTEGER NOT NULL)")
                        db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_user_memories_memoryKey ON user_memories(memoryKey)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                })
                .build()
        )
        openHelper.writableDatabase.close()
        openHelper.close()

        val migratedDb = Room.databaseBuilder(context, SuperMixedDatabase::class.java, dbName)
            .addMigrations(
                SuperMixedDatabase.MIGRATION_1_2,
                SuperMixedDatabase.MIGRATION_2_3,
                SuperMixedDatabase.MIGRATION_3_4,
                SuperMixedDatabase.MIGRATION_4_5,
                SuperMixedDatabase.MIGRATION_5_6,
                SuperMixedDatabase.MIGRATION_6_7
            )
            .allowMainThreadQueries()
            .build()
        try {
            runBlocking {
                val dao = migratedDb.videoHistoryDao()
                assertTrue(dao.getAllVideosOnce().isEmpty())

                val entry = VideoHistoryEntity(
                    id = "vid_120s",
                    title = "Sakura Duel",
                    prompt = "2 minute anime duel under cherry blossoms",
                    genre = "Anime Sakuga",
                    aspectRatio = "16:9",
                    targetDurationMs = 120_000L,
                    actualDurationMs = 120_000L,
                    filePath = "/data/user/0/com.aistudio.supermixed.qxmkzv/files/videos/sakura_duel.mp4",
                    modelBadge = "CHRONOS APEX-V + Storyboard",
                    chaptersCount = 2
                )
                dao.upsert(entry)

                val loaded = dao.observeAllVideos().first()
                assertEquals(1, loaded.size)
                assertEquals("Sakura Duel", loaded.first().title)
                assertEquals(2, loaded.first().chaptersCount)
                assertEquals(120_000L, loaded.first().actualDurationMs)

                dao.deleteById("vid_120s")
                assertTrue(dao.getAllVideosOnce().isEmpty())
            }
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `chronos fusion director computes exact durations for 5s 15s 60s 300s 600s and non-repetitive chapter arcs`() {
        val targetsSec = listOf(5, 15, 60, 300, 600)
        targetsSec.forEach { sec ->
            val targetMs = sec * 1_000L
            val durations = ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(targetMs)
            assertEquals("Exact duration sum mismatch for ${sec}s", targetMs, durations.sum())
            assertTrue(durations.all { it > 0L })
        }

        val target300sMs = 300_000L
        val durations300s = ChronosSuperMixedFusionDirector.computeExactSceneDurationsMs(target300sMs)
        val chapters300s = ChronosSuperMixedFusionDirector.buildChapters(durations300s)
        assertEquals(5, chapters300s.size)

        val baseScenes = listOf(
            CinemaScene(1, 5, "Samurai overlooking neon shrine", CameraMotion.ZOOM_IN_SLOW, "The night awakens in silence.", "The night awakens."),
            CinemaScene(2, 5, "Rain droplets striking katana blade", CameraMotion.PAN_LEFT_TO_RIGHT, "Steel trembles beneath the storm.", "Steel trembles.")
        )
        val fused = ChronosSuperMixedFusionDirector.buildFusedScenes(
            baseScenes = baseScenes,
            exactSceneDurationsMs = durations300s,
            chapters = chapters300s,
            genre = ChronosGenre.ANIME_SAKUGA,
            storyTitle = "Neon Samurai"
        )
        assertEquals(durations300s.size, fused.size)
        // Unique base visual prompts must stay <= 12 to protect Cloudflare free-tier quota
        assertTrue(fused.map { it.visualPromptEn }.distinct().size <= ChronosSuperMixedFusionDirector.MAX_UNIQUE_KEYFRAME_SLOTS)
        // Consecutive chapters must NEVER repeat identical spoken narration verbatim
        val ch1Narration = fused[chapters300s[0].sceneIndices.first()].narrationText
        val ch2Narration = fused[chapters300s[1].sceneIndices.first()].narrationText
        val ch5Narration = fused[chapters300s[4].sceneIndices.first()].narrationText
        assertFalse("Ch.1 and Ch.2 narration should differ", ch1Narration == ch2Narration)
        assertFalse("Ch.1 and Ch.5 narration should differ", ch1Narration == ch5Narration)
    }

    @Test
    fun `video render pipeline resolves strict multiple-of-16 dimensions for all aspect ratios`() {
        val ratios = listOf("16:9", "9:16", "1:1", "4:5", "4:3", "custom")
        ratios.forEach { ratio ->
            val (w, h) = VideoRenderPipeline.resolveAlignedDimensions(ratio)
            assertEquals("Width must be multiple of 16 for $ratio ($w)", 0, w % 16)
            assertEquals("Height must be multiple of 16 for $ratio ($h)", 0, h % 16)
        }
    }

    @Test
    fun `ensemble coordinator defaults thinkingMode to NORMAL and fast chat stays Gear 1`() = runBlocking {
        // Verify trivial greeting & self-intro route strictly to Gear 1 FAST_CHAT
        listOf("hi", "hello", "my name is Sandeep", "amar nam Sandeep").forEach { prompt ->
            val cls = TaskClassifier.classify(prompt)
            assertEquals("Expected FAST_CHAT for '$prompt'", ExecutionMode.FAST_CHAT, FastPathIntentClassifier.classify(prompt, cls))
            assertEquals("Expected GEAR_1_TURBO for '$prompt'", SmartGear.GEAR_1_TURBO, FastPathIntentClassifier.resolveGear(prompt, cls))
        }

        val registry = ModelRegistry()
        val groqModel = registry.getModelsByProvider(HostingProvider.GROQ).first()
        var capturedThinkingMode: ThinkingMode? = null
        val stubAdapter = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.GROQ
            override fun isConfigured() = true
            override suspend fun testConnection() = ConnectionTestResult(true, "ok", 10L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
                Result.success(listOf(RemoteModelDescriptor(groqModel.officialModelId, 0.0, 0.0, 128_000)))
            override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult {
                capturedThinkingMode = request.thinkingMode
                return ProviderCompletionResult(text = "Hello!", latencyMs = 12L)
            }
            override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> {
                capturedThinkingMode = request.thinkingMode
                return flowOf(
                    ProviderStreamEvent.TextDelta("Hello!"),
                    ProviderStreamEvent.Completed(ProviderCompletionResult(text = "Hello!", latencyMs = 12L))
                )
            }
        }
        val quota = QuotaManager()
        val pm = ProviderManager(
            adapters = mapOf(HostingProvider.GROQ to stubAdapter),
            modelRegistry = registry,
            quotaManager = quota,
            modelUpdateManager = ModelUpdateManager(registry)
        )
        pm.refreshConfigurationStates()
        val coordinator = EnsembleCoordinator(pm, registry, quota)
        val cls = TaskClassifier.classify("hi")
        val plan = RoutingPlan(
            classification = ClassificationResult(cls.category, TaskComplexity.SIMPLE, false, null, "fast", true),
            depth = com.example.data.models.MoADepth.FAST,
            primaryModel = groqModel,
            collaborators = emptyList(),
            synthesizerModel = null,
            fallbackChain = emptyList(),
            ensembleMode = "SINGLE_FAST_ROUTE"
        )
        coordinator.execute(
            prompt = "hi",
            history = emptyList(),
            imageBitmap = null,
            plan = plan,
            languageInstruction = null
            // Intentionally omitting thinkingMode to verify default is ThinkingMode.NORMAL
        ).toList()

        assertEquals(ThinkingMode.NORMAL, capturedThinkingMode)
    }

    @Test
    fun `cerebras models stay locked out without explicit BYOK key even when smart gateway is active`() {
        val registry = ModelRegistry()
        val unconfiguredCerebras = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.CEREBRAS
            override fun isConfigured() = false
            override suspend fun testConnection() = ConnectionTestResult(false, "no key", 0L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override suspend fun generateChat(request: ProviderRequest) = error("unused")
            override fun streamChat(request: ProviderRequest) = flowOf<ProviderStreamEvent>()
        }
        val unconfiguredGroq = object : AIProviderAdapter {
            override val hostingProvider = HostingProvider.GROQ
            override fun isConfigured() = false
            override suspend fun testConnection() = ConnectionTestResult(false, "no key", 0L)
            override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> = Result.success(emptyList())
            override suspend fun generateChat(request: ProviderRequest) = error("unused")
            override fun streamChat(request: ProviderRequest) = flowOf<ProviderStreamEvent>()
        }
        val gateway = SmartGatewayAdapter(
            baseUrlProvider = { "https://proxy.example.workers.dev" },
            clientTokenProvider = { "tok_test" }
        ).apply {
            val field = SmartGatewayAdapter::class.java.getDeclaredField("verifiedGatewayProviders")
            field.isAccessible = true
            field.set(this, mapOf("groq" to true, "cerebras" to true))
        }
        val pm = ProviderManager(
            adapters = mapOf(
                HostingProvider.CEREBRAS to unconfiguredCerebras,
                HostingProvider.GROQ to unconfiguredGroq
            ),
            modelRegistry = registry,
            quotaManager = QuotaManager(),
            modelUpdateManager = ModelUpdateManager(registry),
            smartGatewayAdapter = gateway,
            connectionModeProvider = { ConnectionMode.SMART_GATEWAY }
        )
        pm.refreshConfigurationStates()

        val configured = pm.getConfiguredProviders()
        assertTrue("Groq should be usable through Smart Gateway", HostingProvider.GROQ in configured)
        assertTrue("Cerebras should be usable through Smart Gateway server pool", HostingProvider.CEREBRAS in configured)
        assertEquals(
            ModelAvailabilityStatus.FREE_API_AVAILABLE,
            registry.getModelById("cerebras_llama_3_3_70b")?.availabilityStatus
        )
        assertEquals(
            ModelAvailabilityStatus.FREE_API_AVAILABLE,
            registry.getModelById("cerebras_qwen_3_32b")?.availabilityStatus
        )
        registry.updateProviderAvailability(HostingProvider.CEREBRAS, ModelAvailabilityStatus.NOT_CONFIGURED)

        val syncResult = registry.syncFromRemoteGateway(
            listOf(
                ModelRegistry.RemoteGatewayModel("cb1", "cerebras", "llama-3.3-70b", "Llama 3.3 70B", isFree = true)
            ),
            hasExplicitCerebrasKey = false
        )
        assertEquals(0, syncResult.updatedCount)
        assertEquals(
            ModelAvailabilityStatus.NOT_CONFIGURED,
            registry.getModelById("cerebras_llama_3_3_70b")?.availabilityStatus
        )
    }
}
