package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.crash.CrashGuard
import com.example.models.HostingProvider
import com.example.network.LiveNetEngine
import com.example.network.LiveNetSource
import com.example.repositories.NetMode
import com.example.thinking.RequestParameterSanitizer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CrashGuardAndLiveNetTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        CrashGuard.clearLastCrashLog(context)
        CrashGuard.setSafeModeEnabled(context, false)
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        CrashGuard.clearLastCrashLog(context)
        CrashGuard.setSafeModeEnabled(context, false)
        runCatching { server.shutdown() }
    }

    // --- CrashGuard tests ---

    @Test
    fun crashGuard_formatCrashReportIncludesAllDiagnosticFields() {
        val error = IllegalStateException("Boom during AppContainer init")
        val report = CrashGuard.formatCrashReport(
            throwable = error,
            stage = "AppContainer.getInstance",
            apiLevel = 35,
            deviceModel = "TestBrand TestPhone",
            timestampMs = 1_760_000_000_000L
        )
        assertTrue(report.contains("IllegalStateException"))
        assertTrue(report.contains("Boom during AppContainer init"))
        assertTrue(report.contains("AppContainer.getInstance"))
        assertTrue(report.contains("Android API: 35"))
        assertTrue(report.contains("TestBrand TestPhone"))
        assertTrue(report.contains("--- Stack Trace ---"))
    }

    @Test
    fun crashGuard_persistReadAndClearCrashLog() {
        assertNull(CrashGuard.readLastCrashLog(context))
        val error = RuntimeException("Keystore corrupted")
        val report = CrashGuard.formatCrashReport(error, stage = "Startup")
        val written = CrashGuard.persistCrashReport(context, report, error, timestampMs = 1_760_000_001_000L)

        assertTrue(written.exists())
        assertEquals(CrashGuard.CRASH_LOG_FILE, written.name)
        assertEquals(report, CrashGuard.readLastCrashLog(context))
        val summary = CrashGuard.getLastCrashSummary(context)
        assertNotNull(summary)
        assertTrue(summary!!.contains("RuntimeException"))
        assertTrue(summary.contains("Keystore corrupted"))

        CrashGuard.clearLastCrashLog(context)
        assertNull(CrashGuard.readLastCrashLog(context))
        assertNull(CrashGuard.getLastCrashSummary(context))
    }

    @Test
    fun crashGuard_safeModeFlagFileToggle() {
        val flagFile = File(context.filesDir, CrashGuard.SAFE_MODE_FLAG_FILE)
        assertFalse(CrashGuard.isSafeModeEnabled(context))
        assertFalse(flagFile.exists())

        CrashGuard.setSafeModeEnabled(context, true)
        assertTrue(CrashGuard.isSafeModeEnabled(context))
        assertTrue(flagFile.exists())

        CrashGuard.setSafeModeEnabled(context, false)
        assertFalse(CrashGuard.isSafeModeEnabled(context))
        assertFalse(flagFile.exists())
    }

    @Test
    fun crashGuard_clearAppCacheSafelyRemovesTempFiles() {
        val tempFile = File(context.cacheDir, "stale_webview_cache.tmp").apply {
            writeText("stale")
        }
        assertTrue(tempFile.exists())
        CrashGuard.clearAppCacheSafely(context)
        assertFalse(tempFile.exists())
    }

    // --- RequestParameterSanitizer tests ---

    @Test
    fun sanitizer_gemma4OnlyEmitsHighOrMinimal() {
        listOf("low", "medium", "high", "xhigh", "max").forEach { effort ->
            val sanitized = RequestParameterSanitizer.sanitize(
                provider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemma-4-31b-it",
                requestedEffort = effort
            )
            assertEquals("high", sanitized.thinkingLevel)
        }
        listOf("", "off", "minimal", "none").forEach { effort ->
            val sanitized = RequestParameterSanitizer.sanitize(
                provider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = "gemma-4-31b-it",
                requestedEffort = effort
            )
            assertEquals("minimal", sanitized.thinkingLevel)
        }
    }

    @Test
    fun sanitizer_groqGptOssClampsEffortAndNeverPairsFormatWithIncludeReasoning() {
        listOf("openai/gpt-oss-20b", "openai/gpt-oss-120b").forEach { modelId ->
            val high = RequestParameterSanitizer.sanitize(
                provider = HostingProvider.GROQ,
                officialModelId = modelId,
                requestedEffort = "xhigh",
                jsonModeOrToolsEnabled = true
            )
            assertEquals("high", high.reasoningEffort)
            assertEquals("parsed", high.groqReasoningFormat)
            assertNull(high.includeReasoning)

            val low = RequestParameterSanitizer.sanitize(
                provider = HostingProvider.GROQ,
                officialModelId = modelId,
                requestedEffort = "minimal"
            )
            assertEquals("low", low.reasoningEffort)
            assertEquals("parsed", low.groqReasoningFormat)
            assertNull(low.includeReasoning)

            val payload = JSONObject().put("include_reasoning", true)
            RequestParameterSanitizer.applyToOpenAiPayload(payload, high)
            assertTrue(payload.has("reasoning_format"))
            assertFalse(payload.has("include_reasoning"))
        }
    }

    @Test
    fun sanitizer_gemini4And38NeverEmitMinimalOrNone() {
        listOf("gemini-4-argon", "gemini-3.8-flash", "gemini-4-hydrogen").forEach { modelId ->
            val minimal = RequestParameterSanitizer.sanitize(
                provider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = modelId,
                requestedEffort = "minimal"
            )
            assertEquals("low", minimal.thinkingLevel)

            val none = RequestParameterSanitizer.sanitize(
                provider = HostingProvider.FIREBASE_AI_LOGIC,
                officialModelId = modelId,
                requestedEffort = "none"
            )
            assertEquals("low", none.thinkingLevel)
        }
        val hydrogenXhigh = RequestParameterSanitizer.sanitize(
            provider = HostingProvider.FIREBASE_AI_LOGIC,
            officialModelId = "gemini-4-hydrogen",
            requestedEffort = "xhigh"
        )
        assertEquals("xhigh", hydrogenXhigh.thinkingLevel)
    }

    // --- LiveNetEngine tests ---

    @Test
    fun liveNet_extractReadableTextStripsBoilerplate() {
        val rawHtml = """
            <html>
              <head>
                <title>Kotlin &amp; Android Guide</title>
                <style>.hidden { color: red; }</style>
                <script>alert("xss");</script>
              </head>
              <body>
                <nav>Home | Docs | Login</nav>
                <main><h1>Hello World</h1><p>Latest release is stable &amp; fast.</p></main>
                <footer>Copyright 2026</footer>
              </body>
            </html>
        """.trimIndent()
        val (title, body) = LiveNetEngine.extractReadableTextFromHtml(rawHtml)
        assertEquals("Kotlin & Android Guide", title)
        assertTrue(body.contains("Hello World"))
        assertTrue(body.contains("Latest release is stable & fast."))
        assertFalse(body.contains("alert("))
        assertFalse(body.contains(".hidden"))
        assertFalse(body.contains("Copyright 2026"))
        assertFalse(body.contains("Login"))
    }

    @Test
    fun liveNet_boundedContextBlockRespects5500CharCap() {
        val hugeSnippet = "A".repeat(4_000)
        val sources = (1..4).map { idx ->
            LiveNetSource(
                title = "Source $idx",
                url = "https://example.com/$idx",
                snippet = hugeSnippet,
                sourceKind = "Test"
            )
        }
        val block = LiveNetEngine.buildBoundedContextBlock(sources, budgetChars = 5_500)
        assertTrue(block.isNotBlank())
        assertTrue("Block length ${block.length} exceeded cap 5500", block.length <= 5_500)
    }

    @Test
    fun liveNet_shouldTriggerLiveNetRespectsModeAndIntent() {
        val engine = LiveNetEngine()
        assertFalse(engine.shouldTriggerLiveNet("hi", NetMode.AUTO))
        assertFalse(engine.shouldTriggerLiveNet("hello", NetMode.AUTO))
        assertTrue(engine.shouldTriggerLiveNet("latest 2026 Kotlin version", NetMode.AUTO))
        assertTrue(engine.shouldTriggerLiveNet("summarize https://example.com/docs", NetMode.AUTO))
        assertFalse(engine.shouldTriggerLiveNet("https://example.com/docs", NetMode.OFF))
        assertTrue(engine.shouldTriggerLiveNet("hi", NetMode.LIVE))
    }

    @Test
    fun liveNet_duckDuckGoAndWikipediaGroundingWithCache() = runBlocking {
        var nowMs = 10_000L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/ddg-api/") -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "Heading": "Kotlin",
                              "AbstractText": "Kotlin is a modern statically typed programming language.",
                              "AbstractURL": "https://kotlinlang.org/"
                            }
                            """.trimIndent()
                        )
                    path.startsWith("/wiki/") -> MockResponse()
                        .setResponseCode(200)
                        .setBody(
                            """
                            {
                              "title": "Kotlin (programming language)",
                              "extract": "Kotlin is cross-platform and interoperates with Java.",
                              "content_urls": { "desktop": { "page": "https://en.wikipedia.org/wiki/Kotlin" } }
                            }
                            """.trimIndent()
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = LiveNetEngine(
            duckDuckGoApiBaseUrl = server.url("/ddg-api/").toString(),
            duckDuckGoHtmlBaseUrl = server.url("/ddg-html/").toString(),
            wikipediaSummaryBaseUrl = server.url("/wiki/").toString(),
            networkOnlineProvider = { true },
            nowMsProvider = { nowMs }
        )

        val first = engine.fetchGrounding("latest 2026 Kotlin release version", NetMode.AUTO)
        assertTrue(first.triggered)
        assertFalse(first.fromCache)
        assertEquals(2, first.sources.size)
        assertTrue(first.contextBlock.contains("https://kotlinlang.org/"))
        assertTrue(first.contextBlock.contains("https://en.wikipedia.org/wiki/Kotlin"))
        val requestCountAfterFirst = server.requestCount

        nowMs += 30_000L // within 5-minute TTL
        val second = engine.fetchGrounding("latest 2026 Kotlin release version", NetMode.AUTO)
        assertTrue(second.fromCache)
        assertEquals(requestCountAfterFirst, server.requestCount)
    }

    @Test
    fun liveNet_directUrlReaderAndHttp403GracefulFallback() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/article" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("<html><head><title>Demo Article</title></head><body><script>bad()</script><p>Useful facts here.</p></body></html>")
                    "/blocked" -> MockResponse().setResponseCode(403).setBody("Forbidden")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val engine = LiveNetEngine(
            duckDuckGoApiBaseUrl = server.url("/ddg-api/").toString(),
            duckDuckGoHtmlBaseUrl = server.url("/ddg-html/").toString(),
            wikipediaSummaryBaseUrl = server.url("/wiki/").toString(),
            networkOnlineProvider = { true }
        )

        val okUrl = server.url("/article").toString()
        val okResult = engine.fetchGrounding("read $okUrl", NetMode.AUTO)
        assertTrue(okResult.sources.any { it.title == "Demo Article" && it.snippet.contains("Useful facts here.") })

        val blockedUrl = server.url("/blocked").toString()
        val blockedResult = engine.fetchGrounding("read $blockedUrl", NetMode.AUTO)
        assertTrue(blockedResult.triggered)
        assertTrue(blockedResult.statusNote.contains("403") || blockedResult.sources.isEmpty())
    }

    @Test
    fun liveNet_offlineSkipsNetworkCalls() = runBlocking {
        val engine = LiveNetEngine(
            duckDuckGoApiBaseUrl = server.url("/ddg-api/").toString(),
            duckDuckGoHtmlBaseUrl = server.url("/ddg-html/").toString(),
            wikipediaSummaryBaseUrl = server.url("/wiki/").toString(),
            networkOnlineProvider = { false }
        )
        val result = engine.fetchGrounding("latest 2026 Kotlin version", NetMode.AUTO)
        assertTrue(result.triggered)
        assertTrue(result.sources.isEmpty())
        assertTrue(result.statusNote.contains("Offline", ignoreCase = true))
        assertEquals(0, server.requestCount)
    }
}
