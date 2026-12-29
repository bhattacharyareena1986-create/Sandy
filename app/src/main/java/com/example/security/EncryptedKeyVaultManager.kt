package com.example.security

import android.util.Base64
import com.example.models.HostingProvider
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Arrays
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * PIN-protected AES-256-GCM encrypted key vault (`.smmvault`).
 *
 * Security invariants:
 * - Zero plaintext keys are ever written to the vault output.
 * - Uses PBKDF2WithHmacSHA256 with 120,000 iterations and a fresh 16-byte random salt.
 * - Uses AES/GCM/NoPadding with a fresh 12-byte random IV and 128-bit authentication tag.
 * - Rejects wrong PINs or tampered ciphertext with a clear, non-crashing error.
 */
object EncryptedKeyVaultManager {

    const val VAULT_FORMAT_V1 = "SMM_VAULT_V1"
    const val VAULT_FILE_EXTENSION = "smmvault"
    const val DEFAULT_VAULT_FILENAME = "supermixed_keys.$VAULT_FILE_EXTENSION"
    const val PBKDF2_ITERATIONS = 120_000
    const val SALT_BYTES = 16
    const val IV_BYTES = 12
    const val KEY_BITS = 256
    const val GCM_TAG_BITS = 128
    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 16
    private const val PAYLOAD_VERSION = 1
    private const val WRONG_PIN_OR_CORRUPTED = "Wrong PIN or corrupted vault"

    private val secureRandom = SecureRandom()
    private val activeKeyCache = ConcurrentHashMap<HostingProvider, String>()

    @Volatile
    private var cacheWarmed = false

    /**
     * Thread-safe sub-5ms in-memory lookup backed by [store].
     */
    fun getKey(provider: HostingProvider, store: SecureCredentialStore? = null): String? {
        activeKeyCache[provider]?.let { return it }
        if (store != null) {
            val resolved = store.getApiKey(provider)?.trim().orEmpty()
            if (resolved.isNotEmpty()) {
                activeKeyCache[provider] = resolved
                return resolved
            }
        }
        return null
    }

    /**
     * Returns a snapshot of all active cached API keys with zero main-thread disk I/O once warmed.
     */
    fun getAllActiveKeys(store: SecureCredentialStore? = null): Map<HostingProvider, String> {
        if (!cacheWarmed && store != null) {
            synchronized(activeKeyCache) {
                if (!cacheWarmed) {
                    val fresh = store.getAllActiveKeys()
                    activeKeyCache.clear()
                    activeKeyCache.putAll(fresh)
                    cacheWarmed = true
                }
            }
        }
        return LinkedHashMap(activeKeyCache)
    }

    fun warmCache(store: SecureCredentialStore) {
        synchronized(activeKeyCache) {
            activeKeyCache.clear()
            activeKeyCache.putAll(store.getAllActiveKeys())
            cacheWarmed = true
        }
    }

    fun putCachedKey(provider: HostingProvider, value: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            activeKeyCache.remove(provider)
        } else {
            activeKeyCache[provider] = trimmed
        }
    }

    fun invalidateCache() {
        activeKeyCache.clear()
        cacheWarmed = false
    }

    /**
     * Validates a user-chosen Vault PIN (4–16 non-blank characters).
     */
    fun validatePin(pin: String): Result<String> {
        val trimmed = pin.trim()
        if (trimmed.length !in MIN_PIN_LENGTH..MAX_PIN_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Vault PIN must be $MIN_PIN_LENGTH–$MAX_PIN_LENGTH characters.")
            )
        }
        return Result.success(trimmed)
    }

    /**
     * Encrypts a map of [HostingProvider] API keys into a compact `SMM_VAULT_V1` JSON string.
     */
    fun encryptKeys(keys: Map<HostingProvider, String>, pin: String): Result<String> = runCatching {
        val cleanPin = validatePin(pin).getOrThrow()
        val nonBlankKeys = keys.mapNotNull { (provider, value) ->
            val v = value.trim()
            if (v.isNotEmpty()) provider.name to v else null
        }.toMap()
        if (nonBlankKeys.isEmpty()) {
            throw IllegalArgumentException("No saved API keys to export yet.")
        }

        val keysJson = JSONObject()
        nonBlankKeys.forEach { (name, value) -> keysJson.put(name, value) }
        val payloadBytes = JSONObject()
            .put("version", PAYLOAD_VERSION)
            .put("keys", keysJson)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        val derivedKey = deriveAesKey(cleanPin, salt)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            val ciphertext = cipher.doFinal(payloadBytes)

            JSONObject()
                .put("format", VAULT_FORMAT_V1)
                .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
                .put("cipher", Base64.encodeToString(ciphertext, Base64.NO_WRAP))
                .toString()
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
            Arrays.fill(payloadBytes, 0.toByte())
        }
    }

    /**
     * Decrypts a `SMM_VAULT_V1` JSON string using authenticated AES-256-GCM verification.
     * Any wrong PIN, malformed wrapper, or tampered byte fails cleanly with [WRONG_PIN_OR_CORRUPTED].
     */
    fun decryptKeys(vaultJson: String, pin: String): Result<Map<HostingProvider, String>> {
        val cleanPin = validatePin(pin).getOrElse { return Result.failure(it) }
        return try {
            val trimmedVault = vaultJson.trim()
            if (trimmedVault.isEmpty()) {
                return Result.failure(IllegalArgumentException(WRONG_PIN_OR_CORRUPTED))
            }
            val wrapper = JSONObject(trimmedVault)
            if (wrapper.optString("format") != VAULT_FORMAT_V1) {
                return Result.failure(IllegalArgumentException(WRONG_PIN_OR_CORRUPTED))
            }
            val salt = Base64.decode(wrapper.optString("salt"), Base64.NO_WRAP)
            val iv = Base64.decode(wrapper.optString("iv"), Base64.NO_WRAP)
            val cipherBytes = Base64.decode(wrapper.optString("cipher"), Base64.NO_WRAP)
            if (salt.size != SALT_BYTES || iv.size != IV_BYTES || cipherBytes.isEmpty()) {
                return Result.failure(IllegalArgumentException(WRONG_PIN_OR_CORRUPTED))
            }

            val derivedKey = deriveAesKey(cleanPin, salt)
            var plaintextBytes: ByteArray? = null
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(derivedKey, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
                plaintextBytes = cipher.doFinal(cipherBytes)

                val payload = JSONObject(String(plaintextBytes, Charsets.UTF_8))
                val keysObj = payload.optJSONObject("keys")
                    ?: return Result.failure(IllegalArgumentException(WRONG_PIN_OR_CORRUPTED))

                val restored = linkedMapOf<HostingProvider, String>()
                val iterator = keysObj.keys()
                while (iterator.hasNext()) {
                    val keyName = iterator.next()
                    val provider = runCatching { HostingProvider.valueOf(keyName) }.getOrNull() ?: continue
                    val secret = keysObj.optString(keyName).trim()
                    if (secret.isNotEmpty()) {
                        restored[provider] = secret
                    }
                }
                Result.success(restored)
            } finally {
                Arrays.fill(derivedKey, 0.toByte())
                plaintextBytes?.let { Arrays.fill(it, 0.toByte()) }
            }
        } catch (_: AEADBadTagException) {
            Result.failure(IllegalArgumentException(WRONG_PIN_OR_CORRUPTED))
        } catch (_: Exception) {
            Result.failure(IllegalArgumentException(WRONG_PIN_OR_CORRUPTED))
        }
    }

    /**
     * Reads all non-blank saved provider keys from [store] and encrypts them into a `.smmvault` JSON string.
     */
    fun exportFromStore(store: SecureCredentialStore, pin: String): Result<String> {
        val keys = store.exportSavedProviderKeys()
        return encryptKeys(keys, pin)
    }

    /**
     * Decrypts [vaultJson] with [pin], restores every valid provider key into [store],
     * and returns the count of restored providers.
     */
    fun restoreIntoStore(store: SecureCredentialStore, vaultJson: String, pin: String): Result<Int> {
        val keys = decryptKeys(vaultJson, pin).getOrElse { return Result.failure(it) }
        var restoredCount = 0
        val seenGemini = HashSet<String>()
        keys.forEach { (provider, secret) ->
            if (provider == HostingProvider.FIREBASE_AI_LOGIC || provider == HostingProvider.GEMINI_PLATFORM_DIRECT) {
                if (seenGemini.add("gemini")) {
                    store.saveGeminiApiKey(secret)
                    restoredCount++
                }
            } else {
                store.saveApiKey(provider, secret)
                restoredCount++
            }
        }
        invalidateCache()
        warmCache(store)
        return Result.success(restoredCount)
    }

    private fun deriveAesKey(pin: String, salt: ByteArray): ByteArray {
        val pinChars = pin.toCharArray()
        val spec = PBEKeySpec(pinChars, salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            Arrays.fill(pinChars, '\u0000')
        }
    }
}
