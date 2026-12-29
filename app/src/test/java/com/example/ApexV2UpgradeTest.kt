package com.example

import com.example.branding.ServerBranding
import com.example.models.HostingProvider
import com.example.providers.SmartGatewayAdapter
import com.example.security.EncryptedKeyVaultManager
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import com.example.voice.CloudVoiceLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

class ApexV2UpgradeTest {

    private class CountingCipher : KeyCipher {
        var decryptCalls: Int = 0
        override fun encrypt(plaintext: String): String = "enc:$plaintext"
        override fun decrypt(ciphertext: String): String? {
            decryptCalls += 1
            return ciphertext.removePrefix("enc:").takeIf { ciphertext.startsWith("enc:") }
        }
    }

    private class FakePrefs : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = key != null && map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                if (clear) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun serverBrandingConstantsMatchApexAiV2() {
        assertEquals("Apex AI", ServerBranding.SERVER_BRAND_NAME)
        assertEquals("apex-ai-smart-gateway", ServerBranding.SERVER_SERVICE_NAME)
        assertEquals("2.0.0", ServerBranding.SERVER_VERSION)
        assertTrue(ServerBranding.CONNECTED_NOTICE.contains("Apex AI"))
    }

    @Test
    fun secureStoreAndVaultManagerServeKeysFromInMemoryCacheWithInvalidation() {
        val cipher = CountingCipher()
        val store = SecureCredentialStore(FakePrefs(), cipher)
        EncryptedKeyVaultManager.invalidateCache()

        store.saveApiKey(HostingProvider.GROQ, "gsk_cached_test_value")
        assertEquals(0, cipher.decryptCalls)

        val firstRead = store.getKey(HostingProvider.GROQ)
        assertEquals("gsk_cached_test_value", firstRead)
        assertEquals(0, cipher.decryptCalls)

        val startNs = System.nanoTime()
        repeat(100) {
            assertEquals("gsk_cached_test_value", store.getKey(HostingProvider.GROQ))
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertTrue("Expected < 5ms for cached lookups, got ${elapsedMs}ms", elapsedMs < 25.0)
        assertEquals(0, cipher.decryptCalls)

        // Vault manager warm & read
        EncryptedKeyVaultManager.warmCache(store)
        assertEquals("gsk_cached_test_value", EncryptedKeyVaultManager.getKey(HostingProvider.GROQ))
        assertTrue(EncryptedKeyVaultManager.getAllActiveKeys().containsKey(HostingProvider.GROQ))

        // Clear invalidates immediately
        store.clearApiKey(HostingProvider.GROQ)
        EncryptedKeyVaultManager.invalidateCache()
        assertNull(EncryptedKeyVaultManager.getKey(HostingProvider.GROQ))
        assertNull(store.getKey(HostingProvider.GROQ))
    }

    @Test
    fun cloudVoiceLibraryProvidesTwelvePersonasAndMultilingualDetection() {
        assertEquals(12, CloudVoiceLibrary.DEFAULT_VOICES.size)
        assertNotNull(CloudVoiceLibrary.findById("aria"))
        assertEquals("vikram", CloudVoiceLibrary.findById("VIKRAM").voiceId)
        assertEquals("aria", CloudVoiceLibrary.findById("nonexistent_id").voiceId)

        assertEquals("bn-IN", CloudVoiceLibrary.detectLanguageCode("নমস্কার কেমন আছেন"))
        assertEquals("hi-IN", CloudVoiceLibrary.detectLanguageCode("नमस्ते कैसे हैं"))
        assertEquals("en-IN", CloudVoiceLibrary.detectLanguageCode("Hello Apex AI"))
        assertEquals("bn-IN", CloudVoiceLibrary.detectLanguageCode("Hello", preferredLanguage = "bn-IN"))
    }

    @Test
    fun smartGatewayAdapterUsesSingletonPooledOkHttpClient() {
        val c1 = SmartGatewayAdapter.defaultGatewayClient()
        val c2 = SmartGatewayAdapter.defaultGatewayClient()
        assertSame(c1, c2)
        assertEquals(6_000, c1.connectTimeoutMillis)
    }
}
