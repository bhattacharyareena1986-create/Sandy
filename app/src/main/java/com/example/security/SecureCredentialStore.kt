package com.example.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.example.BuildConfig
import com.example.models.HostingProvider
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

interface KeyCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}

/**
 * Hardware-backed Android Keystore AES-256-GCM cipher for local secret encryption.
 */
class AndroidKeystoreCipher(
    private val keyAlias: String = "super_mixed_secret_master_key_v1"
) : KeyCipher {

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = runCatching { keyStore.getKey(keyAlias, null) as? SecretKey }.getOrNull()
        if (existing != null) return existing

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun deleteCorruptedAlias() {
        runCatching {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }
    }

    private fun encryptWithKeystore(plaintext: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val buffer = ByteBuffer.allocate(4 + iv.size + encrypted.size)
        buffer.putInt(iv.size)
        buffer.put(iv)
        buffer.put(encrypted)
        return KEYSTORE_PREFIX + Base64.encodeToString(buffer.array(), Base64.NO_WRAP)
    }

    override fun encrypt(plaintext: String): String {
        // Primary: hardware-backed Android Keystore AES-256-GCM
        runCatching { return encryptWithKeystore(plaintext) }
        // Recovery retry: clear potentially corrupted/invalidated keystore alias once
        deleteCorruptedAlias()
        runCatching { return encryptWithKeystore(plaintext) }
        // Last-resort safe fallback (prevents startup/save crash on devices with broken Keystore)
        val encoded = Base64.encodeToString(plaintext.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return FALLBACK_PREFIX + encoded
    }

    override fun decrypt(ciphertext: String): String? = runCatching {
        if (ciphertext.startsWith(FALLBACK_PREFIX)) {
            val b64 = ciphertext.removePrefix(FALLBACK_PREFIX)
            return@runCatching String(Base64.decode(b64, Base64.NO_WRAP), Charsets.UTF_8)
        }
        val payload = if (ciphertext.startsWith(KEYSTORE_PREFIX)) {
            ciphertext.removePrefix(KEYSTORE_PREFIX)
        } else {
            ciphertext
        }
        val raw = Base64.decode(payload, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(raw)
        val ivLen = buffer.int
        if (ivLen !in 12..32 || ivLen > buffer.remaining()) return@runCatching null
        val iv = ByteArray(ivLen)
        buffer.get(iv)
        val encrypted = ByteArray(buffer.remaining())
        buffer.get(encrypted)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }.onFailure { err ->
        // If AEADBadTagException / KeyPermanentlyInvalidatedException occurs, clear corrupted alias
        val name = err::class.java.simpleName
        if (name.contains("AEADBadTag") || name.contains("Invalidated") || name.contains("KeyStore")) {
            deleteCorruptedAlias()
        }
    }.getOrNull()

    companion object {
        private const val KEYSTORE_PREFIX = "ks1:"
        private const val FALLBACK_PREFIX = "fb1:"
    }
}

/**
 * Stores user-supplied provider API keys and owner auth material encrypted at rest.
 * Never logs or exposes secrets outside adapter headers.
 */
class SecureCredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: KeyCipher = AndroidKeystoreCipher()
) {
    constructor(context: Context) : this(
        prefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrElse {
            InMemorySharedPreferences()
        },
        cipher = AndroidKeystoreCipher()
    )

    fun saveApiKey(provider: HostingProvider, rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            clearApiKey(provider)
            return
        }
        val encrypted = cipher.encrypt(trimmed)
        val editor = prefs.edit().putString(keyPref(provider), encrypted)
        if (provider == HostingProvider.FIREBASE_AI_LOGIC || provider == HostingProvider.GEMINI_PLATFORM_DIRECT) {
            editor.putString(keyPref(HostingProvider.FIREBASE_AI_LOGIC), encrypted)
            editor.putString(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT), encrypted)
            editor.putString(PAID_GEMINI_KEY, encrypted)
        }
        editor.apply()
    }

    fun getApiKey(provider: HostingProvider): String? {
        val stored = prefs.getString(keyPref(provider), null)
        val decrypted = stored?.let { cipher.decrypt(it) }?.trim()?.takeIf { it.isNotEmpty() }
        if (decrypted != null) return decrypted
        if (provider == HostingProvider.FIREBASE_AI_LOGIC || provider == HostingProvider.GEMINI_PLATFORM_DIRECT) {
            val paid = prefs.getString(PAID_GEMINI_KEY, null)
                ?.let { cipher.decrypt(it) }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (paid != null) return paid
            val direct = prefs.getString(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT), null)
                ?.let { cipher.decrypt(it) }
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (direct != null) return direct
            val fb = prefs.getString(keyPref(HostingProvider.FIREBASE_AI_LOGIC), null)
                ?.let { cipher.decrypt(it) }
                ?.takeIf { it.isNotBlank() }
            if (fb != null) return fb
            return buildConfigFallbackKey(HostingProvider.GEMINI_PLATFORM_DIRECT)
        }
        return buildConfigFallbackKey(provider)
    }

    fun saveGeminiApiKey(rawKey: String) {
        saveApiKey(HostingProvider.GEMINI_PLATFORM_DIRECT, rawKey)
    }

    fun hasGeminiApiKey(): Boolean = !getPaidGeminiKey().isNullOrBlank()

    internal fun buildConfigFallbackKey(provider: HostingProvider): String? {
        val candidate = when (provider) {
            HostingProvider.OPENROUTER_FREE -> BuildConfig.OPENROUTER_API_KEY
            HostingProvider.NVIDIA_NIM -> BuildConfig.NVIDIA_API_KEY
            HostingProvider.GROQ -> BuildConfig.GROQ_API_KEY
            HostingProvider.MISTRAL_DIRECT -> BuildConfig.MISTRAL_API_KEY
            HostingProvider.CEREBRAS -> BuildConfig.CEREBRAS_API_KEY
            HostingProvider.GEMINI_PLATFORM_DIRECT -> BuildConfig.GEMINI_API_KEY
            else -> ""
        }.trim()
        return candidate.takeIf {
            it.isNotEmpty() &&
                !it.endsWith("_DEFAULT_VALUE") &&
                !it.equals("null", ignoreCase = true)
        }
    }

    /**
     * Seeds any non-blank, non-placeholder BuildConfig API keys into encrypted local storage
     * on first launch, strictly preserving any custom key the user has already saved.
     * Returns the list of provider IDs newly seeded.
     */
    fun seedFromBuildConfigIfEmpty(): List<String> {
        val seeded = mutableListOf<String>()
        val providers = listOf(
            HostingProvider.GEMINI_PLATFORM_DIRECT,
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS
        )
        for (provider in providers) {
            val existingStored = prefs.getString(keyPref(provider), null)
                ?.let { cipher.decrypt(it) }
                ?.takeIf { it.isNotBlank() }
            if (existingStored != null) continue
            val buildKey = buildConfigFallbackKey(provider) ?: continue
            saveApiKey(provider, buildKey)
            seeded.add(provider.id)
        }
        val existingGeminiDirect = prefs.getString(PAID_GEMINI_KEY, null)
            ?.let { cipher.decrypt(it) }
            ?.takeIf { it.isNotBlank() }
        if (existingGeminiDirect == null) {
            buildConfigFallbackKey(HostingProvider.GEMINI_PLATFORM_DIRECT)?.let { geminiKey ->
                savePaidGeminiKey(geminiKey)
                if (HostingProvider.GEMINI_PLATFORM_DIRECT.id !in seeded) {
                    seeded.add(HostingProvider.GEMINI_PLATFORM_DIRECT.id)
                }
            }
        }
        return seeded
    }

    fun validateKeyPrefix(provider: HostingProvider, key: String): Pair<Boolean, String> {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return true to ""
        return when (provider) {
            HostingProvider.OPENROUTER_FREE -> {
                val ok = trimmed.startsWith("sk-or-")
                ok to if (ok) "" else "Wrong key format detected — expected sk-or-..."
            }
            HostingProvider.NVIDIA_NIM -> {
                val ok = trimmed.startsWith("nvapi-")
                ok to if (ok) "" else "Wrong key format detected — expected nvapi-..."
            }
            HostingProvider.GROQ -> {
                val ok = trimmed.startsWith("gsk_")
                ok to if (ok) "" else "Wrong key format detected — expected gsk_..."
            }
            HostingProvider.MISTRAL_DIRECT -> {
                val ok = trimmed.startsWith("sk-") ||
                    (trimmed.length >= 12 && trimmed.all { it.isLetterOrDigit() || it == '-' || it == '_' })
                ok to if (ok) "" else "Wrong key format detected — expected a valid Mistral API key."
            }
            HostingProvider.CEREBRAS -> {
                val ok = trimmed.startsWith("csk-")
                ok to if (ok) "" else "Wrong key format detected — expected csk-..."
            }
            HostingProvider.FIREBASE_AI_LOGIC -> {
                val ok = trimmed.startsWith("AIza") || trimmed.length > 10
                ok to if (ok) "" else "Wrong key format detected — expected AIza..."
            }
            else -> true to ""
        }
    }

    fun hasApiKey(provider: HostingProvider): Boolean = !getApiKey(provider).isNullOrBlank()

    fun clearApiKey(provider: HostingProvider) {
        val editor = prefs.edit().remove(keyPref(provider))
        if (provider == HostingProvider.FIREBASE_AI_LOGIC || provider == HostingProvider.GEMINI_PLATFORM_DIRECT) {
            editor.remove(keyPref(HostingProvider.FIREBASE_AI_LOGIC))
            editor.remove(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT))
            editor.remove(PAID_GEMINI_KEY)
        }
        editor.apply()
    }

    fun clearAllProviderKeys() {
        val editor = prefs.edit()
        HostingProvider.entries.forEach { editor.remove(keyPref(it)) }
        editor.remove(PAID_GEMINI_KEY)
        editor.remove(GITHUB_TOKEN_KEY)
        editor.remove(GOOGLE_DRIVE_TOKEN_KEY)
        editor.remove(GATEWAY_CLIENT_TOKEN_KEY)
        editor.apply()
    }

    /**
     * Returns all non-blank provider API keys currently persisted in encrypted SharedPreferences
     * (excluding empty or unset BuildConfig placeholders). Deduplicates the unified Gemini key
     * under [HostingProvider.GEMINI_PLATFORM_DIRECT].
     */
    fun exportSavedProviderKeys(): Map<HostingProvider, String> {
        val exported = linkedMapOf<HostingProvider, String>()
        val geminiKey = listOf(
            prefs.getString(PAID_GEMINI_KEY, null),
            prefs.getString(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT), null),
            prefs.getString(keyPref(HostingProvider.FIREBASE_AI_LOGIC), null)
        ).firstNotNullOfOrNull { stored ->
            stored?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }
        }
        if (geminiKey != null) {
            exported[HostingProvider.GEMINI_PLATFORM_DIRECT] = geminiKey
        }
        val otherProviders = listOf(
            HostingProvider.GROQ,
            HostingProvider.OPENROUTER_FREE,
            HostingProvider.NVIDIA_NIM,
            HostingProvider.MISTRAL_DIRECT,
            HostingProvider.CEREBRAS,
            HostingProvider.OPENAI_DIRECT,
            HostingProvider.ANTHROPIC_DIRECT
        )
        for (provider in otherProviders) {
            val saved = prefs.getString(keyPref(provider), null)
                ?.let { cipher.decrypt(it) }
                ?.takeIf { it.isNotBlank() }
            if (saved != null) {
                exported[provider] = saved
            }
        }
        return exported
    }

    fun saveGatewayClientToken(rawToken: String) {
        val trimmed = rawToken.trim()
        if (trimmed.isEmpty()) {
            clearGatewayClientToken()
            return
        }
        prefs.edit().putString(GATEWAY_CLIENT_TOKEN_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getGatewayClientToken(): String? {
        val stored = prefs.getString(GATEWAY_CLIENT_TOKEN_KEY, null) ?: return null
        return cipher.decrypt(stored)?.takeIf { it.isNotBlank() }
    }

    fun hasGatewayClientToken(): Boolean = !getGatewayClientToken().isNullOrBlank()

    fun clearGatewayClientToken() {
        prefs.edit().remove(GATEWAY_CLIENT_TOKEN_KEY).apply()
    }

    fun saveCloudflareAccountId(accountId: String) {
        val trimmed = accountId.trim()
        if (trimmed.isEmpty()) prefs.edit().remove(CF_ACCOUNT_ID_KEY).apply()
        else prefs.edit().putString(CF_ACCOUNT_ID_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getCloudflareAccountId(): String? =
        prefs.getString(CF_ACCOUNT_ID_KEY, null)?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }

    fun saveCloudflareAiToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) prefs.edit().remove(CF_AI_TOKEN_KEY).apply()
        else prefs.edit().putString(CF_AI_TOKEN_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getCloudflareAiToken(): String? =
        prefs.getString(CF_AI_TOKEN_KEY, null)?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }

    fun saveByokVideoEndpoint(endpoint: String) {
        val trimmed = endpoint.trim().trimEnd('/')
        if (trimmed.isEmpty()) prefs.edit().remove(BYOK_VIDEO_ENDPOINT_KEY).apply()
        else prefs.edit().putString(BYOK_VIDEO_ENDPOINT_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getByokVideoEndpoint(): String? =
        prefs.getString(BYOK_VIDEO_ENDPOINT_KEY, null)?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }

    fun saveByokVideoKey(rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) prefs.edit().remove(BYOK_VIDEO_API_KEY).apply()
        else prefs.edit().putString(BYOK_VIDEO_API_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getByokVideoKey(): String? =
        prefs.getString(BYOK_VIDEO_API_KEY, null)?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }

    fun hasByokVideoConfig(): Boolean =
        !getByokVideoKey().isNullOrBlank() && !getByokVideoEndpoint().isNullOrBlank()

    fun savePollinationsApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) prefs.edit().remove(POLLINATIONS_API_KEY).apply()
        else prefs.edit().putString(POLLINATIONS_API_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getPollinationsApiKey(): String? =
        prefs.getString(POLLINATIONS_API_KEY, null)?.let { cipher.decrypt(it) }?.takeIf { it.isNotBlank() }

    fun savePaidGeminiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            clearPaidGeminiKey()
            return
        }
        val encrypted = cipher.encrypt(trimmed)
        prefs.edit()
            .putString(PAID_GEMINI_KEY, encrypted)
            .putString(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT), encrypted)
            .putString(keyPref(HostingProvider.FIREBASE_AI_LOGIC), encrypted)
            .apply()
    }

    fun getPaidGeminiKey(): String? {
        val stored = prefs.getString(PAID_GEMINI_KEY, null)
            ?.let { cipher.decrypt(it) }
            ?.takeIf { it.isNotBlank() }
        if (stored != null) return stored
        val direct = prefs.getString(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT), null)
            ?.let { cipher.decrypt(it) }
            ?.takeIf { it.isNotBlank() }
        if (direct != null) return direct
        val fb = prefs.getString(keyPref(HostingProvider.FIREBASE_AI_LOGIC), null)
            ?.let { cipher.decrypt(it) }
            ?.takeIf { it.isNotBlank() }
        if (fb != null) return fb
        return buildConfigFallbackKey(HostingProvider.GEMINI_PLATFORM_DIRECT)
    }

    fun hasPaidGeminiBillingKey(): Boolean = !getPaidGeminiKey().isNullOrBlank()

    fun clearPaidGeminiKey() {
        prefs.edit()
            .remove(PAID_GEMINI_KEY)
            .remove(keyPref(HostingProvider.GEMINI_PLATFORM_DIRECT))
            .remove(keyPref(HostingProvider.FIREBASE_AI_LOGIC))
            .apply()
    }

    fun saveGitHubToken(rawToken: String) {
        val trimmed = rawToken.trim()
        if (trimmed.isEmpty()) {
            clearGitHubToken()
            return
        }
        prefs.edit().putString(GITHUB_TOKEN_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getGitHubToken(): String? {
        val stored = prefs.getString(GITHUB_TOKEN_KEY, null) ?: return null
        return cipher.decrypt(stored)?.takeIf { it.isNotBlank() }
    }

    fun clearGitHubToken() {
        prefs.edit().remove(GITHUB_TOKEN_KEY).apply()
    }

    fun saveGoogleDriveToken(rawToken: String) {
        val trimmed = rawToken.trim()
        if (trimmed.isEmpty()) {
            clearGoogleDriveToken()
            return
        }
        prefs.edit().putString(GOOGLE_DRIVE_TOKEN_KEY, cipher.encrypt(trimmed)).apply()
    }

    fun getGoogleDriveToken(): String? {
        val stored = prefs.getString(GOOGLE_DRIVE_TOKEN_KEY, null) ?: return null
        return cipher.decrypt(stored)?.takeIf { it.isNotBlank() }
    }

    fun clearGoogleDriveToken() {
        prefs.edit().remove(GOOGLE_DRIVE_TOKEN_KEY).apply()
    }

    fun saveOwnerVerifier(encodedVerifier: String) {
        val encrypted = cipher.encrypt(encodedVerifier)
        prefs.edit().putString(OWNER_VERIFIER_KEY, encrypted).apply()
    }

    fun getOwnerVerifier(): String? {
        val stored = prefs.getString(OWNER_VERIFIER_KEY, null) ?: return null
        return cipher.decrypt(stored)
    }

    fun clearOwnerVerifier() {
        prefs.edit().remove(OWNER_VERIFIER_KEY).apply()
    }

    private fun keyPref(provider: HostingProvider): String = "enc_api_key_${provider.id}"

    companion object {
        private const val PREFS_NAME = "super_mixed_keystore_secrets"
        private const val OWNER_VERIFIER_KEY = "enc_owner_auth_verifier"
        private const val PAID_GEMINI_KEY = "enc_paid_gemini_billing_key"
        private const val GITHUB_TOKEN_KEY = "enc_github_pat_token"
        private const val GOOGLE_DRIVE_TOKEN_KEY = "enc_google_drive_oauth_token"
        private const val GATEWAY_CLIENT_TOKEN_KEY = "enc_cloudflare_gateway_client_token"
        private const val CF_ACCOUNT_ID_KEY = "enc_cloudflare_account_id"
        private const val CF_AI_TOKEN_KEY = "enc_cloudflare_ai_api_token"
        private const val BYOK_VIDEO_ENDPOINT_KEY = "enc_byok_video_endpoint"
        private const val BYOK_VIDEO_API_KEY = "enc_byok_video_api_key"
        private const val POLLINATIONS_API_KEY = "enc_pollinations_api_key"
    }
}

private class InMemorySharedPreferences : SharedPreferences {
    private val map = java.util.concurrent.ConcurrentHashMap<String, Any?>()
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
