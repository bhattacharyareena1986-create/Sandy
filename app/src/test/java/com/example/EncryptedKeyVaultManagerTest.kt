package com.example

import com.example.models.HostingProvider
import com.example.security.EncryptedKeyVaultManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EncryptedKeyVaultManagerTest {

    @Test
    fun `encrypt and decrypt round trip restores exact key map with zero plaintext leakage`() {
        val keys = linkedMapOf(
            HostingProvider.GEMINI_PLATFORM_DIRECT to "AIzaSySecretGeminiValue1234567890abcdef",
            HostingProvider.GROQ to "gsk_SecretGroqValue9876543210",
            HostingProvider.OPENROUTER_FREE to "sk-or-v1-SecretOpenRouterValue555666",
            HostingProvider.NVIDIA_NIM to "nvapi-SecretNvidiaValue777888"
        )
        val pin = "482915"

        val exportResult = EncryptedKeyVaultManager.encryptKeys(keys, pin)
        assertTrue("Expected encryption to succeed", exportResult.isSuccess)
        val vaultJson = exportResult.getOrThrow()

        assertTrue(vaultJson.contains("\"format\":\"${EncryptedKeyVaultManager.VAULT_FORMAT_V1}\""))
        assertTrue(vaultJson.contains("\"salt\""))
        assertTrue(vaultJson.contains("\"iv\""))
        assertTrue(vaultJson.contains("\"cipher\""))

        // Zero plaintext leakage check
        keys.values.forEach { secret ->
            assertFalse("Plaintext secret leaked into vault output!", vaultJson.contains(secret))
        }
        assertFalse(vaultJson.contains("AIzaSy"))
        assertFalse(vaultJson.contains("gsk_"))
        assertFalse(vaultJson.contains("sk-or-"))
        assertFalse(vaultJson.contains("nvapi-"))

        val restoreResult = EncryptedKeyVaultManager.decryptKeys(vaultJson, pin)
        assertTrue("Expected decryption to succeed", restoreResult.isSuccess)
        assertEquals(keys, restoreResult.getOrThrow())
    }

    @Test
    fun `wrong pin or tampered ciphertext fails cleanly without crashing`() {
        val keys = mapOf(
            HostingProvider.GEMINI_PLATFORM_DIRECT to "AIzaSyTamperTestGeminiValue1234567890"
        )
        val vaultJson = EncryptedKeyVaultManager.encryptKeys(keys, "1234").getOrThrow()

        val wrongPinResult = EncryptedKeyVaultManager.decryptKeys(vaultJson, "9999")
        assertTrue(wrongPinResult.isFailure)
        assertEquals("Wrong PIN or corrupted vault", wrongPinResult.exceptionOrNull()?.message)

        val tampered = vaultJson.replace("\"SMM_VAULT_V1\"", "\"BAD_FORMAT\"")
        val tamperedResult = EncryptedKeyVaultManager.decryptKeys(tampered, "1234")
        assertTrue(tamperedResult.isFailure)
        assertEquals("Wrong PIN or corrupted vault", tamperedResult.exceptionOrNull()?.message)

        val shortPinResult = EncryptedKeyVaultManager.encryptKeys(keys, "12")
        assertTrue(shortPinResult.isFailure)

        val emptyKeysResult = EncryptedKeyVaultManager.encryptKeys(emptyMap(), "1234")
        assertTrue(emptyKeysResult.isFailure)
    }

    @Test
    fun `two exports of identical keys produce distinct ciphertexts via random salt and iv`() {
        val keys = mapOf(
            HostingProvider.GROQ to "gsk_UniqueSaltIvTestKey0123456789"
        )
        val v1 = EncryptedKeyVaultManager.encryptKeys(keys, "778899").getOrThrow()
        val v2 = EncryptedKeyVaultManager.encryptKeys(keys, "778899").getOrThrow()
        assertFalse("Vault must generate fresh random salt and IV per export", v1 == v2)
    }
}
