package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.models.PowerStop
import com.example.data.models.ThinkingMode
import com.example.models.HostingProvider
import com.example.providers.GeminiPlatformAdapter
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeminiKeyConfigTest {

    private val passThroughCipher = object : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String? =
            if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:") else null
    }

    @Test
    fun `firebase and direct gemini hosting providers both require user api key`() {
        assertTrue(HostingProvider.FIREBASE_AI_LOGIC.requiresUserApiKey)
        assertTrue(HostingProvider.GEMINI_PLATFORM_DIRECT.requiresUserApiKey)
        assertEquals("https://aistudio.google.com/apikey", HostingProvider.FIREBASE_AI_LOGIC.docsUrl)
    }

    @Test
    fun `saving a gemini key unlocks both firebase and direct gemini providers and clears cleanly`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val prefs = context.getSharedPreferences("gemini_key_config_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = SecureCredentialStore(prefs, passThroughCipher)

        assertFalse(store.hasGeminiApiKey())
        assertNull(store.getApiKey(HostingProvider.FIREBASE_AI_LOGIC))
        assertNull(store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT))

        val testKey = "AIzaSyTestKey1234567890abcdefghijklmnop"
        store.saveGeminiApiKey(testKey)

        assertTrue(store.hasGeminiApiKey())
        assertEquals(testKey, store.getApiKey(HostingProvider.FIREBASE_AI_LOGIC))
        assertEquals(testKey, store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT))
        assertEquals(testKey, store.getPaidGeminiKey())

        store.clearApiKey(HostingProvider.FIREBASE_AI_LOGIC)
        assertFalse(store.hasGeminiApiKey())
        assertNull(store.getApiKey(HostingProvider.FIREBASE_AI_LOGIC))
        assertNull(store.getApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT))
    }

    @Test
    fun `gemini 2_5 thinking budget disables thinking on flash normal and scales up for pro and max`() {
        assertEquals(
            0,
            GeminiPlatformAdapter.resolveGemini25ThinkingBudget(
                modelId = "gemini-2.5-flash",
                mode = ThinkingMode.NORMAL,
                power = PowerStop.DEFAULT
            )
        )
        assertEquals(
            128,
            GeminiPlatformAdapter.resolveGemini25ThinkingBudget(
                modelId = "gemini-2.5-pro",
                mode = ThinkingMode.NORMAL,
                power = PowerStop.DEFAULT
            )
        )
        assertTrue(
            GeminiPlatformAdapter.resolveGemini25ThinkingBudget(
                modelId = "gemini-2.5-flash",
                mode = ThinkingMode.HIGH,
                power = PowerStop.DEFAULT
            ) > 0
        )
        assertEquals(
            24_576,
            GeminiPlatformAdapter.resolveGemini25ThinkingBudget(
                modelId = "gemini-2.5-pro",
                mode = ThinkingMode.SUPER_EXTREME,
                power = PowerStop.MAXIMUM_POWER
            )
        )
    }
}
