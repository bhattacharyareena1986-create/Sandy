package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.SuperMixedDatabase
import com.example.models.HostingProvider
import com.example.network.LiveNetEngine
import com.example.network.NetworkMonitor
import com.example.network.NetworkStatus
import com.example.orchestration.FreeTierGuard
import com.example.providers.FirebaseGeminiAdapter
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.FirestoreSyncRepository
import com.example.security.FirebaseAuthPreflight
import com.example.security.FirebaseReadiness
import com.example.security.SecureCredentialStore
import com.example.security.configureAppCheck
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TotalBugTerminationTest {

    private lateinit var context: Context
    private lateinit var db: SuperMixedDatabase
    private lateinit var prefs: AppPreferencesRepository
    private lateinit var mockServer: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = AppPreferencesRepository(context)
        mockServer = MockWebServer()
        mockServer.start()
    }

    @After
    fun tearDown() {
        db.close()
        mockServer.shutdown()
    }

    @Test
    fun bug3_firebaseGeminiAdapter_reflectsActualFirebaseInitializationState() {
        val noContextAdapter = FirebaseGeminiAdapter()
        assertFalse(noContextAdapter.isConfigured())

        val apps = com.google.firebase.FirebaseApp.getApps(context)
        val expectedConfigured = apps.firstOrNull()?.options?.let {
            it.apiKey.isNotBlank() && it.applicationId.isNotBlank()
        } ?: false
        val contextAdapter = FirebaseGeminiAdapter(context)
        assertEquals(expectedConfigured, contextAdapter.isConfigured())
    }

    @Test
    fun bug4_secureCredentialStore_handlesAllSixProvidersAndValidatesMistralAndCerebras() {
        val store = SecureCredentialStore(context)
        val sixProviders = listOf(
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.GROQ,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS,
            HostingProvider.GEMINI_PLATFORM_DIRECT
        )
        sixProviders.forEach { provider ->
            val fallback = store.buildConfigFallbackKey(provider)
            if (fallback != null) {
                assertTrue(fallback.isNotBlank())
                assertFalse(fallback.endsWith("_DEFAULT_VALUE"))
                assertFalse(fallback.equals("null", ignoreCase = true))
            }
        }

        // Mistral accepts sk-... and standard alphanumeric keys >= 12 chars
        assertTrue(store.validateKeyPrefix(HostingProvider.MISTRAL_DIRECT, "sk-mistral-1234567890").first)
        assertTrue(store.validateKeyPrefix(HostingProvider.MISTRAL_DIRECT, "AbCdEf1234567890ZyXw").first)
        assertFalse(store.validateKeyPrefix(HostingProvider.MISTRAL_DIRECT, "short").first)

        // Cerebras accepts csk-... and rejects wrong prefixes
        assertTrue(store.validateKeyPrefix(HostingProvider.CEREBRAS, "csk-1234567890abcdef").first)
        assertFalse(store.validateKeyPrefix(HostingProvider.CEREBRAS, "gsk_wrongprefix").first)
    }

    @Test
    fun bug5_appCheckAndFirestoreSync_staySafeWhenFirebaseAbsent() = runBlocking {
        // Must not throw even when Firebase config is missing
        configureAppCheck(context, null)

        val repo = FirestoreSyncRepository(
            db = null,
            conversationDao = db.conversationDao(),
            projectVersionDao = db.projectVersionDao(),
            preferencesRepository = prefs,
            appContext = context
        )
        val res = repo.fetchUserProfileOnce("local_test_user")
        assertTrue(res.isFailure)
    }

    @Test
    fun bug7_firebaseAuthPreflight_handlesNullProjectIdSafely() {
        val status = FirebaseAuthPreflight.evaluateReadiness(
            hasFirebaseApp = true,
            apiKey = "AIzaSyValidTestKey123456",
            projectId = null,
            applicationId = "1:123456:android:abcdef",
            webClientId = "123456.apps.googleusercontent.com"
        )
        assertTrue(status is FirebaseReadiness.MissingConfig)
    }

    @Test
    fun bug9_networkMonitor_defaultsOfflineWithoutValidatedInternet() {
        val monitor = NetworkMonitor(context)
        try {
            val status = monitor.refreshNow()
            assertEquals(NetworkStatus.OFFLINE, status)
            assertFalse(monitor.isCurrentlyOnline())
        } finally {
            monitor.unregister()
        }
    }

    @Test
    fun bug10_liveNetEngine_contentTypeFilterAndBounded512KbRead() = runBlocking {
        assertTrue(LiveNetEngine.isSupportedTextContentType("text/html; charset=utf-8"))
        assertTrue(LiveNetEngine.isSupportedTextContentType("text/plain"))
        assertTrue(LiveNetEngine.isSupportedTextContentType("application/json; charset=UTF-8"))
        assertTrue(LiveNetEngine.isSupportedTextContentType("application/xhtml+xml"))
        assertTrue(LiveNetEngine.isSupportedTextContentType(""))
        assertFalse(LiveNetEngine.isSupportedTextContentType("application/pdf"))
        assertFalse(LiveNetEngine.isSupportedTextContentType("image/png"))
        assertFalse(LiveNetEngine.isSupportedTextContentType("video/mp4"))
        assertFalse(LiveNetEngine.isSupportedTextContentType("application/octet-stream"))

        // Verify raw bounded helper caps at MAX_DIRECT_URL_BYTES
        val hugeBytes = ByteArray(LiveNetEngine.MAX_DIRECT_URL_BYTES + 128 * 1024) { 'A'.code.toByte() }
        val syntheticResponse = Response.Builder()
            .request(Request.Builder().url("https://example.com/big.txt").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(hugeBytes.toResponseBody("text/plain".toMediaType()))
            .build()
        val bounded = LiveNetEngine.readBoundedBodyUtf8(syntheticResponse, LiveNetEngine.MAX_DIRECT_URL_BYTES)
        syntheticResponse.close()
        assertEquals(LiveNetEngine.MAX_DIRECT_URL_BYTES, bounded.toByteArray(Charsets.UTF_8).size)

        val engine = LiveNetEngine(client = OkHttpClient(), networkOnlineProvider = { true })

        // Binary PDF response must be skipped cleanly
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/pdf")
                .setBody("%PDF-1.7 binary content")
        )
        assertNull(engine.readDirectUrl(mockServer.url("/doc.pdf").toString(), budgetChars = 2000))

        // Binary PNG response must be skipped cleanly
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody("PNGDATA")
        )
        assertNull(engine.readDirectUrl(mockServer.url("/pic.png").toString(), budgetChars = 2000))

        // Valid HTML response succeeds and extracts readable text
        mockServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><head><title>Release Notes</title></head><body><p>Kotlin 2.4 update live.</p></body></html>")
        )
        val htmlSource = engine.readDirectUrl(mockServer.url("/notes.html").toString(), budgetChars = 2000)
        assertNotNull(htmlSource)
        assertEquals("Release Notes", htmlSource?.title)
        assertTrue(htmlSource?.snippet.orEmpty().contains("Kotlin 2.4"))
    }

    @Test
    fun bug3_providerManagerMarksFirebaseNotConfiguredWhenAdapterIsUnconfigured() {
        val registry = com.example.orchestration.ModelRegistry()
        val quotaManager = com.example.orchestration.QuotaManager()
        val updateManager = com.example.orchestration.ModelUpdateManager(registry)
        val manager = com.example.providers.ProviderManager(
            adapters = mapOf(HostingProvider.FIREBASE_AI_LOGIC to FirebaseGeminiAdapter()),
            modelRegistry = registry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )
        manager.refreshConfigurationStates()
        assertFalse(HostingProvider.FIREBASE_AI_LOGIC in manager.getConfiguredProviders())
        val firebaseModels = registry.getModelsByProvider(HostingProvider.FIREBASE_AI_LOGIC)
        assertTrue(firebaseModels.isNotEmpty())
        assertTrue(firebaseModels.all {
            it.availabilityStatus == com.example.models.ModelAvailabilityStatus.NOT_CONFIGURED
        })
    }

    @Test
    fun lock1_freeTierGuardEnforcesZeroDollarCeiling() {
        assertEquals(0.0, FreeTierGuard.MAX_ALLOWED_API_COST, 0.0)
    }
}
