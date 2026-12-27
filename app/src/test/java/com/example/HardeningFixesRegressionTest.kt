package com.example

import android.content.Context
import com.example.models.HostingProvider
import com.example.security.AndroidKeystoreCipher
import com.example.security.KeyCipher
import com.example.security.SecureCredentialStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HardeningFixesRegressionTest {

    private class RecoveringTestCipher(var keystoreHealthy: Boolean) : KeyCipher {
        override fun encrypt(plaintext: String): String {
            val encoded = Base64.getEncoder().encodeToString(plaintext.toByteArray(Charsets.UTF_8))
            return if (keystoreHealthy) {
                "${AndroidKeystoreCipher.KEYSTORE_PREFIX}$encoded"
            } else {
                "${AndroidKeystoreCipher.FALLBACK_PREFIX}$encoded"
            }
        }

        override fun decrypt(ciphertext: String): String? = runCatching {
            val payload = when {
                ciphertext.startsWith(AndroidKeystoreCipher.FALLBACK_PREFIX) ->
                    ciphertext.removePrefix(AndroidKeystoreCipher.FALLBACK_PREFIX)
                ciphertext.startsWith(AndroidKeystoreCipher.KEYSTORE_PREFIX) ->
                    ciphertext.removePrefix(AndroidKeystoreCipher.KEYSTORE_PREFIX)
                else -> ciphertext
            }
            String(Base64.getDecoder().decode(payload), Charsets.UTF_8)
        }.getOrNull()
    }

    @Test
    fun `secure credential store detects fb1 fallback and upgrades to ks1 when keystore recovers`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("hardening_cred_test_upgrade", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val cipher = RecoveringTestCipher(keystoreHealthy = false)
        val store = SecureCredentialStore(prefs = prefs, cipher = cipher)

        store.saveApiKey(HostingProvider.GROQ, "gsk_test_upgrade_secret_123456")
        store.saveGitHubToken("ghp_test_token_upgrade_123456")
        store.saveOwnerVerifier("verifier:exact:value ")

        assertTrue("Expected degraded state when saved under fb1:", store.hasDegradedSecrets())
        assertTrue("Alias should match hasDegradedSecrets()", store.isUsingFallbackCipher())

        // Still healthy to read while degraded; does NOT crash or erase secrets.
        assertEquals("gsk_test_upgrade_secret_123456", store.getApiKey(HostingProvider.GROQ))
        assertTrue("Secrets must remain fb1: while keystore is still unhealthy", store.hasDegradedSecrets())

        // Simulate Keystore recovery.
        cipher.keystoreHealthy = true

        assertEquals("gsk_test_upgrade_secret_123456", store.getApiKey(HostingProvider.GROQ))
        assertTrue(prefs.getString("enc_api_key_${HostingProvider.GROQ.id}", "")!!.startsWith("ks1:"))
        assertTrue("GitHub token is still fb1: until read", store.hasDegradedSecrets())

        assertEquals("ghp_test_token_upgrade_123456", store.getGitHubToken())
        assertTrue(prefs.getString("enc_github_pat_token", "")!!.startsWith("ks1:"))

        assertEquals("verifier:exact:value ", store.getOwnerVerifier())
        assertTrue(prefs.getString("enc_owner_auth_verifier", "")!!.startsWith("ks1:"))

        assertFalse("All secrets upgraded to ks1:, degraded flag must clear", store.hasDegradedSecrets())
        assertFalse(store.isUsingFallbackCipher())
    }

    @Test
    fun `secure credential store does not overwrite fb1 with non-ks1 ciphertext`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("hardening_cred_test_no_overwrite", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val failingEncryptCipher = object : KeyCipher {
            override fun encrypt(plaintext: String): String = "corrupt:not_ks1"
            override fun decrypt(ciphertext: String): String? =
                if (ciphertext.startsWith("fb1:")) {
                    String(Base64.getDecoder().decode(ciphertext.removePrefix("fb1:")), Charsets.UTF_8)
                } else {
                    null
                }
        }
        val fbVal = "fb1:" + Base64.getEncoder().encodeToString("nvapi-keep-me-123456".toByteArray(Charsets.UTF_8))
        prefs.edit().putString("enc_api_key_${HostingProvider.NVIDIA_NIM.id}", fbVal).commit()

        val store = SecureCredentialStore(prefs = prefs, cipher = failingEncryptCipher)
        assertEquals("nvapi-keep-me-123456", store.getApiKey(HostingProvider.NVIDIA_NIM))
        assertEquals(
            "Original fb1: ciphertext must be preserved when re-encryption does not start with ks1:",
            fbVal,
            prefs.getString("enc_api_key_${HostingProvider.NVIDIA_NIM.id}", null)
        )
        assertTrue(store.hasDegradedSecrets())
    }

    @Test
    fun `secure credential store exportSavedProviderKeys migrates fb1 entries`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("hardening_cred_test_export", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val cipher = RecoveringTestCipher(keystoreHealthy = false)
        val store = SecureCredentialStore(prefs = prefs, cipher = cipher)
        store.saveApiKey(HostingProvider.CEREBRAS, "csk-export-upgrade-test-12345")
        assertTrue(store.hasDegradedSecrets())

        cipher.keystoreHealthy = true
        val exported = store.exportSavedProviderKeys()
        assertEquals("csk-export-upgrade-test-12345", exported[HostingProvider.CEREBRAS])
        assertFalse(store.hasDegradedSecrets())
    }

    @Test
    fun `main activity and settings viewmodel rethrow CancellationException before broad catch`() {
        val root = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/java/com/example/MainActivity.kt").exists() }
            ?: error("Could not locate repository root")

        val mainActivity = File(root, "app/src/main/java/com/example/MainActivity.kt").readText()
        assertTrue(mainActivity.contains("import kotlinx.coroutines.CancellationException"))
        val mainCeIdx = mainActivity.indexOf("catch (ce: CancellationException)")
        val mainTIdx = mainActivity.indexOf("catch (t: Throwable)")
        assertTrue("MainActivity must catch CancellationException before Throwable", mainCeIdx in 1 until mainTIdx)

        val settingsVm = File(root, "app/src/main/java/com/example/ui/state/SettingsViewModel.kt").readText()
        val verifyStart = settingsVm.indexOf("fun verifyAllModels()")
        assertTrue(verifyStart > 0)
        val verifySlice = settingsVm.substring(verifyStart, (verifyStart + 1800).coerceAtMost(settingsVm.length))
        val ceIdx = verifySlice.indexOf("catch (ce: kotlinx.coroutines.CancellationException)")
        val exIdx = verifySlice.indexOf("catch (e: Exception)")
        assertTrue("SettingsViewModel.verifyAllModels must rethrow CancellationException before Exception", ceIdx in 1 until exIdx)
        assertTrue(verifySlice.contains("throw ce"))
    }

    @Test
    fun `cancellation exception propagates cleanly across withContext boundary`() = runTest {
        val deferred = async {
            withContext(Dispatchers.Default) {
                try {
                    throw CancellationException("job cancelled")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    "swallowed"
                }
            }
        }
        val cancelled = try {
            deferred.await()
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue("CancellationException must propagate instead of being swallowed", cancelled)
    }
}
