package com.example.forensic

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.audio.PlaygroundReadAloudEngine
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.database.SuperMixedDatabase
import com.example.diagnostics.ForensicErrorStore
import com.example.models.FreeTierEligibility
import com.example.models.HostingProvider
import com.example.models.ModelAvailabilityStatus
import com.example.models.ModelCapabilityProfile
import com.example.models.ModelMetadata
import com.example.models.ModelModality
import com.example.models.OriginCompany
import com.example.multimodal.image.ImageProviderRouter
import com.example.multimodal.image.LuminaAspectSpec
import com.example.multimodal.image.VisualBlueprint
import com.example.multimodal.image.VisualIntentMode
import com.example.multimodal.video.CameraMotion
import com.example.multimodal.video.CinemaDirectorBrain
import com.example.multimodal.video.CinemaProductionPlan
import com.example.multimodal.video.CinemaScene
import com.example.orchestration.ArtifactExtractor
import com.example.orchestration.FreeTierGuard
import com.example.orchestration.GuardDecision
import com.example.providers.GatewayAuthCredential
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.SmartGatewayAdapter
import com.example.repositories.AppPreferences
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConnectionMode
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import com.example.workspace.GeneratedCodeValidator
import com.example.workspace.ProjectVersionManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ForensicApiAndPipelineTest {

    private class PlainTestCipher : KeyCipher {
        override fun encrypt(plainText: String): String =
            Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

        override fun decrypt(cipherText: String): String =
            String(Base64.decode(cipherText, Base64.NO_WRAP), Charsets.UTF_8)
    }

    private fun testModel(
        id: String,
        provider: HostingProvider,
        inputPrice: Double = 0.0,
        outputPrice: Double = 0.0
    ) = ModelMetadata(
        internalId = "forensic_${id.replace('/', '_')}",
        modelName = id,
        originCompany = OriginCompany.GOOGLE,
        hostingProvider = provider,
        officialModelId = id,
        apiEndpoint = "https://example.com",
        inputPricePer1M = inputPrice,
        outputPricePer1M = outputPrice,
        freeTierEligibility = FreeTierEligibility.PERMANENT_FREE,
        rateLimits = "Free",
        contextWindow = 131_072,
        supportedModalities = setOf(ModelModality.TEXT, ModelModality.CODE, ModelModality.JSON_MODE),
        availabilityStatus = ModelAvailabilityStatus.FREE_API_AVAILABLE,
        lastVerifiedTimestamp = "2026-12-23T00:00:00Z",
        officialDocsUrl = "https://example.com",
        version = "1.0",
        capabilityProfile = ModelCapabilityProfile(90, 90, 90, 90, 90, 90)
    )

    private fun redirectingClient(server: MockWebServer): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val orig = chain.request()
            val targetUrl = orig.url.newBuilder()
                .scheme("http")
                .host(server.hostName)
                .port(server.port)
                .build()
            chain.proceed(orig.newBuilder().url(targetUrl).build())
        }
        .build()

    @Test
    fun `module1 auth nonce 401 refresh and stage4 canary failure enforced`() = runBlocking {
        val server = MockWebServer()
        val verifyCalls = AtomicInteger(0)
        val seenTokens = mutableListOf<String>()
        var failCanary = false
        var wrongNonce = false

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization").orEmpty()
                seenTokens.add(auth)
                val nonce = request.getHeader("X-Verify-Nonce").orEmpty()
                val n = verifyCalls.incrementAndGet()
                if (n == 1) {
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"verified":false,"error":{"failed_stage":2,"message":"expired"}}""")
                }
                val echoed = if (wrongNonce) "tampered-nonce" else nonce
                val probeOk = !failCanary
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("X-Verify-Nonce-Echo", echoed)
                    .setHeader("X-Gateway-Verified", "true")
                    .setBody(
                        JSONObject()
                            .put("verified", true)
                            .put("stages_passed", 5)
                            .put("auth_mode", "firebase_jwt")
                            .put("uid", "uid-123")
                            .put("uid_hash", "a".repeat(64))
                            .put("server_nonce_echo", echoed)
                            .put("unlimited_free_access", true)
                            .put("active_providers", JSONArray().put("gemini"))
                            .put("active_provider_count", 1)
                            .put(
                                "live_probe",
                                JSONArray().put(
                                    JSONObject()
                                        .put("provider", "gemini")
                                        .put("ok", probeOk)
                                        .put("http_status", if (probeOk) 200 else 401)
                                        .put("latency_ms", 42)
                                        .put("working_keys", if (probeOk) 1 else 0)
                                        .put("total_keys", 1)
                                )
                            )
                            .toString()
                    )
            }
        }
        server.start()
        try {
            val adapter = SmartGatewayAdapter(
                baseUrlProvider = { "https://forensic-gw.example" },
                clientTokenProvider = { null },
                client = redirectingClient(server),
                authCredentialProvider = { force ->
                    if (force) GatewayAuthCredential("fresh-jwt-tok", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                    else GatewayAuthCredential("stale-jwt-tok", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                },
                hasFirebaseSessionProvider = { true }
            )

            // 401 -> single forced refresh -> success
            val okRes = adapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertTrue("Expected 401 refresh retry to pass: ${okRes.message}", okRes.ok)
            assertTrue(okRes.verified)
            assertEquals(5, okRes.stagesPassed)
            assertEquals(listOf("Bearer stale-jwt-tok", "Bearer fresh-jwt-tok"), seenTokens)

            // Mismatched nonce MUST fail
            wrongNonce = true
            val badNonceRes = adapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertFalse("Mismatched nonce must fail", badNonceRes.ok)
            assertEquals("NONCE_ECHO_MISMATCH", badNonceRes.stageName)

            // Dead canary probe (even with HTTP 200 spoof) MUST fail Stage 4
            wrongNonce = false
            failCanary = true
            val deadCanaryRes = adapter.verifyFiveStageGatewayAccess(liveProbe = true)
            assertFalse("Dead live_probe must NEVER report Verified", deadCanaryRes.ok)
            assertFalse(deadCanaryRes.verified)
            assertEquals(4, deadCanaryRes.failedStage)
            assertEquals("LIVE_UPSTREAM_CANARY_PROBE", deadCanaryRes.stageName)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `module2 preferences persistence smart gateway auto mode and unlimited free tier guard`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AppPreferencesRepository(context)
        repo.setGatewayBaseUrl("https://my-proxy.workers.dev/")
        repo.setConnectionMode(ConnectionMode.SMART_GATEWAY)
        val saved = repo.preferencesFlow.first()
        assertEquals("https://my-proxy.workers.dev", saved.gatewayBaseUrl)
        assertEquals(ConnectionMode.SMART_GATEWAY, saved.connectionMode)
        assertEquals(
            ConnectionMode.SMART_GATEWAY,
            AppPreferences.defaultConnectionMode("https://default-gw.workers.dev")
        )

        val directGemini = testModel("gemini-2.5-pro", HostingProvider.GEMINI_PLATFORM_DIRECT)
        assertEquals(
            GuardDecision.Allowed,
            FreeTierGuard.validate(directGemini, isProviderConfigured = true, allowDirectGeminiFallback = true)
        )
        val cerebrasModel = testModel("llama-3.3-70b", HostingProvider.CEREBRAS)
        assertEquals(
            GuardDecision.Allowed,
            FreeTierGuard.validate(cerebrasModel, isProviderConfigured = true)
        )
        val paidModel = testModel("openai/gpt-5", HostingProvider.OPENROUTER_FREE, inputPrice = 2.0)
        assertTrue(FreeTierGuard.validate(paidModel) is GuardDecision.Rejected)
    }

    @Test
    fun `module3 full power thinking payload timeouts sse parsing and contract telemetry headers`() = runBlocking {
        val server = MockWebServer()
        var capturedBody = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                capturedBody = request.body.readUtf8()
                val sse = buildString {
                    append("""data: {"model":"gemini-4-hydrogen","choices":[{"delta":{"reasoning_content":"Step 1. "}}]}""").append("\n\n")
                    append("""data: {"choices":[{"delta":{"reasoning_details":[{"summary":"Step 2. "}]}}]}""").append("\n\n")
                    append("""data: {"choices":[{"delta":{"content":"<thi"}}]}""").append("\n\n")
                    append("""data: {"choices":[{"delta":{"content":"nk>Step 3.</think>Final Answer"}}]}""").append("\n\n")
                    append("data: [DONE]\n\n")
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setHeader("X-Upstream-Provider", "gemini")
                    .setHeader("X-Upstream-Model", "gemini-4-hydrogen")
                    .setHeader("X-Reasoning-Passed", "true")
                    .setHeader("X-Reasoning-Effort", "xhigh")
                    .setHeader("X-Max-Tokens-Applied", "32768")
                    .setBody(sse)
            }
        }
        server.start()
        try {
            val adapter = SmartGatewayAdapter(
                baseUrlProvider = { "https://gw.forensic.example" },
                clientTokenProvider = { "owner-tok" },
                client = redirectingClient(server)
            )
            val req = ProviderRequest(
                model = testModel("gemini-4-hydrogen", HostingProvider.GEMINI_PLATFORM_DIRECT),
                prompt = "Solve rigorously",
                thinkingMode = ThinkingMode.SUPER_EXTREME,
                powerStop = PowerStop.ULTIMATE_MAX_POWER,
                maxOutputTokens = 32_768,
                reasoningEnabled = true,
                timeoutMs = 120_000L
            )
            val streamClient = adapter.buildStreamingClientFor(req)
            assertTrue("readTimeout must be >= 120s", streamClient.readTimeoutMillis >= 120_000)
            assertTrue("callTimeout must be >= 300s", streamClient.callTimeoutMillis >= 300_000)

            val events = adapter.streamChat(req).toList()
            val sent = JSONObject(capturedBody)
            assertEquals("gemini/gemini-4-hydrogen", sent.getString("model"))
            assertEquals("xhigh", sent.getString("reasoning_effort"))
            assertEquals("xhigh", sent.getString("thinking_level"))
            assertEquals(32_768, sent.getInt("max_tokens"))

            val thinkingText = events.filterIsInstance<ProviderStreamEvent.ThinkingDelta>().joinToString("") { it.delta }
            val answerText = events.filterIsInstance<ProviderStreamEvent.TextDelta>().joinToString("") { it.delta }
            val completed = events.filterIsInstance<ProviderStreamEvent.Completed>().single().result
            assertTrue("Missing reasoning_content: $thinkingText", thinkingText.contains("Step 1."))
            assertTrue("Missing reasoning_details: $thinkingText", thinkingText.contains("Step 2."))
            assertTrue("Missing split <think> tag: $thinkingText", thinkingText.contains("Step 3."))
            assertEquals("Final Answer", answerText)
            assertEquals("gemini", completed.gatewayProvider)
            assertEquals("gemini-4-hydrogen", completed.gatewayModel)
            assertEquals("xhigh", completed.gatewayReasoningApplied)
            assertEquals(32_768, completed.gatewayMaxTokens)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `module4 app generator extracts multi file bundle validates js and round trips versions`() {
        val markdown = """
            Here is your app:
            ```html
            <!-- file: index.html -->
            <html><head><link rel="stylesheet" href="style.css"></head><body><script src="app.js"></script></body></html>
            ```
            ```css
            /* file: style.css */
            body { margin: 0; background: #fff; }
            ```
            ```javascript
            // file: app.js
            const pattern = /hello}/g;
            console.log("ready", pattern.test("hello}"));
            ```
        """.trimIndent()
        val extracted = ArtifactExtractor.extract(markdown)
        assertTrue(extracted.artifacts.size >= 3)
        assertNotNull(extracted.previewHtml)
        val validation = GeneratedCodeValidator.validate(extracted.artifacts, extracted.previewHtml)
        assertTrue("Expected valid JS bundle, got: ${validation.errors}", validation.isValid)

        val encoded = ProjectVersionManager.encodeFilesJson(extracted.artifacts)
        val decoded = ProjectVersionManager.decodeFilesJson(encoded)
        assertEquals(extracted.artifacts.size, decoded.size)
    }

    @Test
    fun `module5 image studio calls proxy images generations endpoint with bearer auth`() = runBlocking {
        val server = MockWebServer()
        var capturedPath = ""
        var capturedAuth = ""
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val pngB64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                capturedPath = request.path.orEmpty()
                capturedAuth = request.getHeader("Authorization").orEmpty()
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        JSONObject()
                            .put("backend_model", "@cf/black-forest-labs/flux-1-schnell")
                            .put("data", JSONArray().put(JSONObject().put("b64_json", pngB64)))
                            .toString()
                    )
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val prefs = context.getSharedPreferences("forensic_img_prefs", Context.MODE_PRIVATE)
            val store = SecureCredentialStore(prefs, PlainTestCipher())
            store.saveGatewayClientToken("img-owner-tok")
            val router = ImageProviderRouter(
                context = context,
                credentialStore = store,
                gatewayBaseUrlProvider = { "https://gw.forensic.example" },
                httpClient = redirectingClient(server)
            )
            val bp = VisualBlueprint(
                detectedLanguage = "en",
                intentMode = VisualIntentMode.GENERATE,
                masterPromptEn = "cyberpunk neon lighthouse in rain",
                negativePrompt = "blurry",
                recommendedSteps = 4,
                thinkingSummary = "test blueprint"
            )
            val res = router.routeAndGenerate(bp, LuminaAspectSpec.fromLabel("1:1"))
            assertTrue("Image proxy failed: ${res.exceptionOrNull()?.message}", res.isSuccess)
            assertEquals("/v1/images/generations", capturedPath)
            assertEquals("Bearer img-owner-tok", capturedAuth)
            assertTrue(res.getOrThrow().file.exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `module6 video studio director plan and scene counts work cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val director = CinemaDirectorBrain(context)
        assertEquals(2, director.sceneCountForDuration(15))
        assertEquals(5, director.sceneCountForDuration(45))
        assertEquals(8, director.sceneCountForDuration(90))
        val plan = CinemaProductionPlan(
            title = "Forensic Reel",
            detectedLanguage = "en",
            visualStyleLock = "35mm anamorphic cinema",
            scenes = listOf(
                CinemaScene(0, 5, "sunrise over ocean", CameraMotion.ZOOM_IN_SLOW, "Dawn rises.", "Dawn rises.")
            )
        )
        assertEquals(1, plan.scenes.size)
        assertEquals(CameraMotion.ZOOM_IN_SLOW, CameraMotion.parse("ZOOM_IN_SLOW", 0))
    }

    @Test
    fun `module7 read aloud sanitizer chunker and audio speech wire contract`() = runBlocking {
        val clean = PlaygroundReadAloudEngine.sanitizeMarkdownForSpeech("**Hello** `world`! This is a test.")
        assertFalse(clean.contains("**"))
        val sentences = PlaygroundReadAloudEngine.splitIntoSentences("First sentence. Second sentence!")
        assertTrue(sentences.size >= 2)
        val chunks = PlaygroundReadAloudEngine.buildSpeechChunks(sentences, maxChars = 40)
        assertTrue(chunks.isNotEmpty())

        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"audio_b64":"AAAA"}"""))
        server.start()
        try {
            val client = redirectingClient(server)
            val req = okhttp3.Request.Builder()
                .url("https://gw.forensic.example/v1/audio/speech")
                .header("Authorization", "Bearer tts-tok")
                .post(
                    JSONObject().put("input", "Hello world").put("lang", "EN")
                        .toString()
                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                )
                .build()
            client.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
            }
            val recorded = server.takeRequest()
            assertEquals("/v1/audio/speech", recorded.path)
            assertEquals("Bearer tts-tok", recorded.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `module8 room v7 schema intact and forensic error store redacts secrets`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            assertEquals(7, db.openHelper.readableDatabase.version)
        } finally {
            db.close()
        }

        val leak = "Auth failed: Bearer secret_jwt_token_12345 AIzaFakeGoogleKey123456789012345 gsk_FakeGroqKey123456789012345"
        val redacted = ForensicErrorStore.redactSecrets(leak)
        assertFalse(redacted.contains("secret_jwt_token_12345"))
        assertFalse(redacted.contains("AIzaFakeGoogleKey"))
        assertFalse(redacted.contains("gsk_FakeGroqKey"))
        ForensicErrorStore.record(
            screenTag = "ForensicTest",
            module = "Module8",
            summary = leak,
            httpCode = 401
        )
        val latest = ForensicErrorStore.recordsFlow.value.first()
        assertFalse(latest.summary.contains("AIzaFakeGoogleKey"))
        assertEquals(401, latest.httpCode)
    }

    @Test
    fun `d3Image proxy authenticates with firebase jwt without master token and retries 401 once`() = runBlocking {
        val server = MockWebServer()
        val seenAuths = mutableListOf<String>()
        val forceFlags = mutableListOf<Boolean>()
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val pngB64 = Base64.encodeToString(pngBytes, Base64.NO_WRAP)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (path != "/v1/images/generations") {
                    return MockResponse().setResponseCode(503).setBody("fallback disabled in unit test")
                }
                val auth = request.getHeader("Authorization").orEmpty()
                seenAuths.add(auth)
                if (auth == "Bearer stale-img-jwt") {
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"error":{"message":"expired firebase jwt"}}""")
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        JSONObject()
                            .put("backend_model", "@cf/black-forest-labs/flux-1-schnell")
                            .put("data", JSONArray().put(JSONObject().put("b64_json", pngB64)))
                            .toString()
                    )
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val prefs = context.getSharedPreferences("forensic_d3_img_prefs", Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
            val store = SecureCredentialStore(prefs, PlainTestCipher())
            // No Master Token configured at all!
            assertTrue(store.getGatewayClientToken().isNullOrBlank())

            val router = ImageProviderRouter(
                context = context,
                credentialStore = store,
                gatewayBaseUrlProvider = { "https://gw.forensic.example" },
                httpClient = redirectingClient(server),
                authCredentialProvider = { force ->
                    forceFlags.add(force)
                    if (force) {
                        GatewayAuthCredential("fresh-img-jwt", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                    } else {
                        GatewayAuthCredential("stale-img-jwt", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                    }
                }
            )
            val bp = VisualBlueprint(
                detectedLanguage = "en",
                intentMode = VisualIntentMode.GENERATE,
                masterPromptEn = "silver castle floating above dawn clouds",
                negativePrompt = "blurry",
                recommendedSteps = 4,
                thinkingSummary = "d3 firebase image test"
            )
            val res = router.routeAndGenerate(bp, LuminaAspectSpec.fromLabel("1:1"))
            assertTrue("Expected D3 Firebase image route success, got: ${res.exceptionOrNull()?.message}", res.isSuccess)
            assertEquals(listOf("Bearer stale-img-jwt", "Bearer fresh-img-jwt"), seenAuths)
            assertEquals(listOf(false, true), forceFlags)
            assertTrue(res.getOrThrow().file.exists())

            // Clean unauthenticated handling: neither Master Token nor Firebase session
            seenAuths.clear()
            val unauthRouter = ImageProviderRouter(
                context = context,
                credentialStore = store,
                gatewayBaseUrlProvider = { "https://gw.forensic.example" },
                httpClient = redirectingClient(server),
                authCredentialProvider = { null }
            )
            val unauthRes = unauthRouter.routeAndGenerate(bp, LuminaAspectSpec.fromLabel("1:1"))
            assertTrue(unauthRes.isFailure)
            assertTrue("Unauthenticated route must never hit proxy", seenAuths.isEmpty())
            assertTrue(
                unauthRes.exceptionOrNull()?.message.orEmpty().contains("authentication required", ignoreCase = true)
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `d3Audio read aloud authenticates with firebase jwt without master token and retries 401 once`() = runBlocking {
        val server = MockWebServer()
        val seenAuths = mutableListOf<String>()
        val forceFlags = mutableListOf<Boolean>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val auth = request.getHeader("Authorization").orEmpty()
                seenAuths.add(auth)
                if (request.path == "/v1/audio/speech" && auth == "Bearer stale-audio-jwt") {
                    return MockResponse().setResponseCode(401)
                        .setBody("""{"error":{"message":"expired firebase jwt"}}""")
                }
                return MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"audio_b64":"UklGRg=="}""")
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val engine = PlaygroundReadAloudEngine(
                context = context,
                gatewayBaseUrlProvider = { "https://gw.forensic.example" },
                gatewayTokenProvider = { null },
                gatewayAuthProvider = { force ->
                    forceFlags.add(force)
                    if (force) {
                        GatewayAuthCredential("fresh-audio-jwt", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                    } else {
                        GatewayAuthCredential("stale-audio-jwt", SmartGatewayAdapter.AUTH_MODE_FIREBASE_JWT)
                    }
                },
                customCloudHttpClient = redirectingClient(server)
            )
            val outFile = java.io.File(context.cacheDir, "d3_audio_test.mp3")
            outFile.delete()
            val fetched = engine.fetchMeloChunkFile(
                gatewayUrl = "https://gw.forensic.example",
                textChunk = "Testing neural read aloud with Firebase JWT.",
                file = outFile
            )
            assertNotNull("Expected cloud TTS file after single 401 JWT refresh", fetched)
            assertTrue(outFile.exists() && outFile.length() > 0L)
            assertEquals(listOf("Bearer stale-audio-jwt", "Bearer fresh-audio-jwt"), seenAuths)
            assertEquals(listOf(false, true), forceFlags)

            // Clean unauthenticated fallback: returns null without hitting server
            seenAuths.clear()
            val unauthEngine = PlaygroundReadAloudEngine(
                context = context,
                gatewayBaseUrlProvider = { "https://gw.forensic.example" },
                gatewayTokenProvider = { null },
                gatewayAuthProvider = { null },
                customCloudHttpClient = redirectingClient(server)
            )
            val unauthFile = java.io.File(context.cacheDir, "d3_audio_unauth.mp3")
            unauthFile.delete()
            val unauthResult = unauthEngine.fetchMeloChunkFile(
                gatewayUrl = "https://gw.forensic.example",
                textChunk = "Should skip proxy cleanly when signed out",
                file = unauthFile
            )
            assertEquals(null, unauthResult)
            assertTrue("Unauthenticated audio call must not hit proxy", seenAuths.isEmpty())
            engine.release()
            unauthEngine.release()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `d4Tokens preferences default 8192 allow 32768 clamp overage sanitizer preserves and gateway sends 32768`() = runBlocking {
        assertEquals(8_192, AppPreferences.DEFAULT_MAX_OUTPUT_TOKENS)
        assertEquals(32_768, AppPreferences.MAX_ALLOWED_OUTPUT_TOKENS)
        assertEquals(8_192, AppPreferences().studioMaxOutputTokens)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AppPreferencesRepository(context)
        repo.setStudioMaxOutputTokens(32_768)
        assertEquals(32_768, repo.preferencesFlow.first().studioMaxOutputTokens)

        repo.setStudioMaxOutputTokens(99_999)
        assertEquals(32_768, repo.preferencesFlow.first().studioMaxOutputTokens)

        val sanitized32k = com.example.thinking.RequestParameterSanitizer.sanitize(
            provider = HostingProvider.GROQ,
            officialModelId = "openai/gpt-oss-120b",
            requestedEffort = "high",
            isBuildMode = false,
            requestedMaxTokens = 32_768
        )
        assertEquals(32_768, sanitized32k.maxOutputTokens)

        val clampedOver = com.example.thinking.RequestParameterSanitizer.sanitize(
            provider = HostingProvider.GROQ,
            officialModelId = "openai/gpt-oss-120b",
            requestedEffort = "high",
            isBuildMode = false,
            requestedMaxTokens = 99_999
        )
        assertEquals(32_768, clampedOver.maxOutputTokens)

        val server = MockWebServer()
        var capturedMaxTokens = -1
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val json = JSONObject(request.body.readUtf8())
                capturedMaxTokens = json.optInt("max_tokens", -1)
                return MockResponse()
                    .setResponseCode(200)
                    .setHeader("X-Upstream-Provider", "gemini")
                    .setHeader("X-Upstream-Model", "gemini-4-hydrogen")
                    .setHeader("X-Max-Tokens-Applied", "32768")
                    .setBody(
                        JSONObject()
                            .put("model", "gemini-4-hydrogen")
                            .put(
                                "choices",
                                JSONArray().put(
                                    JSONObject().put(
                                        "message",
                                        JSONObject().put("content", "32K output verified")
                                    )
                                )
                            )
                            .toString()
                    )
            }
        }
        server.start()
        try {
            val adapter = SmartGatewayAdapter(
                baseUrlProvider = { "https://gw.forensic.example" },
                clientTokenProvider = { "owner-tok" },
                client = redirectingClient(server)
            )
            val completion = adapter.generateChat(
                ProviderRequest(
                    model = testModel("gemini-4-hydrogen", HostingProvider.GEMINI_PLATFORM_DIRECT),
                    prompt = "Return long architecture",
                    maxOutputTokens = 32_768
                )
            )
            assertEquals(32_768, capturedMaxTokens)
            assertEquals(32_768, completion.gatewayMaxTokens)
        } finally {
            server.shutdown()
        }
    }
}
