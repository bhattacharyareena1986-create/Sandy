package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.models.HostingProvider
import com.example.multimodal.video.StoryboardMp4Renderer
import com.example.orchestration.ModelRegistry
import com.example.orchestration.ModelUpdateManager
import com.example.orchestration.QuotaManager
import com.example.providers.AIProviderAdapter
import com.example.providers.ConnectionTestResult
import com.example.providers.ProviderCompletionResult
import com.example.providers.ProviderManager
import com.example.providers.ProviderRequest
import com.example.providers.ProviderStreamEvent
import com.example.providers.RemoteModelDescriptor
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StabilizationFixesUnitTest {

    private class PassThroughCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String = ciphertext.removePrefix("enc:")
    }

    private class FakeAdapter(
        override val hostingProvider: HostingProvider,
        private val configured: Boolean
    ) : AIProviderAdapter {
        override fun isConfigured(): Boolean = configured
        override suspend fun testConnection(): ConnectionTestResult =
            ConnectionTestResult(configured, if (configured) "OK" else "Missing", 10L)
        override fun streamChat(request: ProviderRequest): Flow<ProviderStreamEvent> = emptyFlow()
        override suspend fun generateChat(request: ProviderRequest): ProviderCompletionResult =
            ProviderCompletionResult("reply from ${hostingProvider.id}")
        override suspend fun fetchModelCatalog(): Result<List<RemoteModelDescriptor>> =
            Result.success(emptyList())
    }

    @Test
    fun `seedFromBuildConfigIfEmpty never overwrites existing user-saved key`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_seed_creds_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = SecureCredentialStore(prefs = prefs, cipher = PassThroughCipher())

        store.saveApiKey(HostingProvider.GROQ, "gsk_user_saved_custom_key_123456")
        store.saveApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT, "AIzaSyUserCustomGeminiKey999")

        val seeded = store.seedFromBuildConfigIfEmpty()

        assertFalse("Existing Groq key must not be overwritten", HostingProvider.GROQ.id in seeded)
        assertFalse("Existing Gemini key must not be overwritten", HostingProvider.GEMINI_PLATFORM_DIRECT.id in seeded)
        assertEquals("gsk_user_saved_custom_key_123456", store.getApiKey(HostingProvider.GROQ))
        assertEquals("AIzaSyUserCustomGeminiKey999", store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT))
    }

    @Test
    fun `ProviderManager routes FIREBASE_AI_LOGIC through direct Gemini key when Firebase unconfigured`() {
        val modelRegistry = ModelRegistry()
        val quotaManager = QuotaManager()
        val updateManager = ModelUpdateManager(modelRegistry)

        val firebaseAdapter = FakeAdapter(HostingProvider.FIREBASE_AI_LOGIC, configured = false)
        val directGeminiAdapter = FakeAdapter(HostingProvider.GEMINI_PLATFORM_DIRECT, configured = true)
        val manager = ProviderManager(
            adapters = mapOf(
                HostingProvider.FIREBASE_AI_LOGIC to firebaseAdapter,
                HostingProvider.GEMINI_PLATFORM_DIRECT to directGeminiAdapter
            ),
            modelRegistry = modelRegistry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )

        manager.refreshConfigurationStates()
        val configured = manager.getConfiguredProviders()
        assertTrue("FIREBASE_AI_LOGIC should be active via direct Gemini fallback", HostingProvider.FIREBASE_AI_LOGIC in configured)
        assertEquals(
            "Adapter should transparently resolve to GEMINI_PLATFORM_DIRECT",
            HostingProvider.GEMINI_PLATFORM_DIRECT,
            manager.getAdapter(HostingProvider.FIREBASE_AI_LOGIC)?.hostingProvider
        )
    }

    @Test
    fun `ProviderManager does not falsely mark FIREBASE_AI_LOGIC configured when neither Firebase nor direct key exists`() {
        val modelRegistry = ModelRegistry()
        val quotaManager = QuotaManager()
        val updateManager = ModelUpdateManager(modelRegistry)

        val manager = ProviderManager(
            adapters = mapOf(
                HostingProvider.FIREBASE_AI_LOGIC to FakeAdapter(HostingProvider.FIREBASE_AI_LOGIC, configured = false),
                HostingProvider.GEMINI_PLATFORM_DIRECT to FakeAdapter(HostingProvider.GEMINI_PLATFORM_DIRECT, configured = false)
            ),
            modelRegistry = modelRegistry,
            quotaManager = quotaManager,
            modelUpdateManager = updateManager
        )

        manager.refreshConfigurationStates()
        val configured = manager.getConfiguredProviders()
        assertFalse(HostingProvider.FIREBASE_AI_LOGIC in configured)
    }

    @Test
    fun `validateMp4Integrity rejects missing and tiny corrupt files`() {
        val missing = File("/tmp/non_existent_video_${System.nanoTime()}.mp4")
        val missingResult = StoryboardMp4Renderer.validateMp4Integrity(missing)
        assertFalse("Missing file must fail validation", missingResult.isValid)

        val tiny = File.createTempFile("tiny_corrupt_", ".mp4")
        try {
            tiny.writeBytes(ByteArray(1024) { 0x01 })
            val tinyResult = StoryboardMp4Renderer.validateMp4Integrity(tiny)
            assertFalse("Tiny corrupt file (<= 10KB) must fail validation", tinyResult.isValid)
        } finally {
            tiny.delete()
        }
    }
}
