package com.example.security

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Application-level access control for Owner Settings using salted PBKDF2-HMAC-SHA256
 * stored inside Android Keystore-encrypted preferences.
 * Never hardcodes passwords and never claims to unlock third-party paid APIs.
 */
class OwnerAuthManager(
    private val credentialStore: SecureCredentialStore
) {
    private val random = SecureRandom()

    fun isPasscodeConfigured(): Boolean = !credentialStore.getOwnerVerifier().isNullOrBlank()

    fun setupPasscode(passcode: String): Result<Unit> {
        if (passcode.length < MIN_PASSCODE_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Owner passcode must be at least $MIN_PASSCODE_LENGTH characters.")
            )
        }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val hash = deriveHash(passcode.toCharArray(), salt)
        val encoded = "${Base64.encodeToString(salt, Base64.NO_WRAP)}:${Base64.encodeToString(hash, Base64.NO_WRAP)}"
        credentialStore.saveOwnerVerifier(encoded)
        return Result.success(Unit)
    }

    fun verifyPasscode(candidate: String): Boolean {
        val stored = credentialStore.getOwnerVerifier() ?: return false
        val parts = stored.split(":")
        if (parts.size != 2) return false
        val salt = runCatching { Base64.decode(parts[0], Base64.NO_WRAP) }.getOrNull() ?: return false
        val expectedHash = runCatching { Base64.decode(parts[1], Base64.NO_WRAP) }.getOrNull() ?: return false
        val actualHash = deriveHash(candidate.toCharArray(), salt)
        return MessageDigest.isEqual(expectedHash, actualHash)
    }

    fun changePasscode(currentPasscode: String, newPasscode: String): Result<Unit> {
        if (!verifyPasscode(currentPasscode)) {
            return Result.failure(IllegalArgumentException("Current owner passcode is incorrect."))
        }
        return setupPasscode(newPasscode)
    }

    /**
     * Secure reset flow: clears the owner credential AND wipes locally stored provider keys
     * so resetting the lock never exposes previously stored credentials.
     */
    fun resetOwnerCredentialAndWipeKeys() {
        credentialStore.clearOwnerVerifier()
        credentialStore.clearAllProviderKeys()
    }

    private fun deriveHash(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, HASH_KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    companion object {
        const val MIN_PASSCODE_LENGTH = 6
        private const val PBKDF2_ITERATIONS = 120_000
        private const val HASH_KEY_BITS = 256
    }
}
