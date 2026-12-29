package com.example.repositories

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.models.PowerStop
import com.example.data.models.TargetFramework
import com.example.data.models.ThinkingMode
import com.example.orchestration.IntelligentRouter
import com.example.security.AuthMode
import com.example.security.LocalUserSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "super_mixed_settings"
)

enum class AppThemeMode(val label: String) {
    LIGHT("Light (Default)"),
    DARK("Dark"),
    SYSTEM("System Default")
}

enum class NetMode(val label: String, val badgeLabel: String) {
    OFF("Off (Offline)", "Off"),
    AUTO("Auto (Smart)", "Auto"),
    LIVE("Live (Always)", "Live")
}

enum class ConnectionMode(val label: String, val badgeLabel: String) {
    SMART_GATEWAY("Smart Gateway (Cloudflare)", "Gateway"),
    DIRECT_LOCAL("Direct Mode (Local Keys)", "Direct")
}

data class AppPreferences(
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,
    val preferredLanguage: String = "Auto-Detect",
    val multiModelCollaborationEnabled: Boolean = true,
    val showRoutingMetadataBadge: Boolean = true,
    val transparentExternalDisclosureAck: Boolean = true,
    val selectedEngineId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
    val defaultThinkingMode: ThinkingMode = ThinkingMode.NORMAL,
    val defaultPowerStop: PowerStop = PowerStop.DEFAULT,
    val targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
    val defaultNetMode: NetMode = NetMode.AUTO,
    val webContextBudgetChars: Int = DEFAULT_WEB_CONTEXT_BUDGET_CHARS,
    val connectionMode: ConnectionMode = defaultConnectionMode(),
    val gatewayBaseUrl: String = "",
    val autoFallbackToDirect: Boolean = true,
    val systemInstructions: String = "",
    val studioTemperature: Double = DEFAULT_TEMPERATURE,
    val studioMaxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS,
    val studioReasoningEnabled: Boolean = true,
    val studioJsonOutputMode: Boolean = false,
    val voicePresetId: String = com.example.voice.LiveVoiceLibrary.DEFAULT_VOICE_ID,
    val geminiSafetyThreshold: String = com.example.fusion.reliability.ApiSafetyConfig.DEFAULT_THRESHOLD.name
) {
    companion object {
        const val WEB_BUDGET_LOW = 2_500
        const val DEFAULT_WEB_CONTEXT_BUDGET_CHARS = 5_500
        const val WEB_BUDGET_DEEP = 9_000
        const val MIN_TEMPERATURE = 0.0
        const val DEFAULT_TEMPERATURE = 0.4
        const val MAX_TEMPERATURE = 1.5
        const val MIN_OUTPUT_TOKENS = 256
        const val DEFAULT_MAX_OUTPUT_TOKENS = 8_192
        const val MAX_ALLOWED_OUTPUT_TOKENS = 32_768
        const val MAX_FREE_OUTPUT_TOKENS = MAX_ALLOWED_OUTPUT_TOKENS

        fun isValidGatewayUrl(raw: String): Boolean {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty() || !trimmed.startsWith("https://", ignoreCase = true)) return false
            val hostPart = trimmed.substringAfter("https://", "").substringBefore('/').substringBefore('?')
            return hostPart.contains('.') && !hostPart.contains(' ')
        }

        fun normalizeGatewayUrl(raw: String): String = raw.trim().trimEnd('/')

        fun defaultGatewayUrlFromBuildConfig(): String =
            normalizeGatewayUrl(com.example.BuildConfig.DEFAULT_SMART_GATEWAY_URL)
                .takeIf { isValidGatewayUrl(it) }
                .orEmpty()

        fun defaultConnectionMode(
            buildConfigGatewayUrl: String = com.example.BuildConfig.DEFAULT_SMART_GATEWAY_URL
        ): ConnectionMode = if (isValidGatewayUrl(buildConfigGatewayUrl)) {
            ConnectionMode.SMART_GATEWAY
        } else {
            ConnectionMode.DIRECT_LOCAL
        }

        fun effectiveGatewayBaseUrl(
            prefs: AppPreferences,
            buildConfigGatewayUrl: String = com.example.BuildConfig.DEFAULT_SMART_GATEWAY_URL
        ): String {
            val saved = normalizeGatewayUrl(prefs.gatewayBaseUrl)
            if (isValidGatewayUrl(saved)) return saved
            return normalizeGatewayUrl(buildConfigGatewayUrl)
                .takeIf { isValidGatewayUrl(it) }
                .orEmpty()
        }
    }
}

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PREFERRED_LANGUAGE = stringPreferencesKey("preferred_language")
        val MULTI_MODEL_COLLABORATION = booleanPreferencesKey("multi_model_collaboration")
        val SHOW_ROUTING_BADGE = booleanPreferencesKey("show_routing_badge")
        val DISCLOSURE_ACK = booleanPreferencesKey("disclosure_ack")
        val SELECTED_ENGINE_ID = stringPreferencesKey("selected_engine_id")
        val DEFAULT_THINKING_MODE = stringPreferencesKey("default_thinking_mode")
        val DEFAULT_POWER_STOP = stringPreferencesKey("default_power_stop")
        val TARGET_FRAMEWORK = stringPreferencesKey("target_framework")
        val DEFAULT_NET_MODE = stringPreferencesKey("default_net_mode")
        val WEB_CONTEXT_BUDGET_CHARS = intPreferencesKey("web_context_budget_chars")
        val CONNECTION_MODE = stringPreferencesKey("connection_mode")
        val GATEWAY_BASE_URL = stringPreferencesKey("gateway_base_url")
        val AUTO_FALLBACK_TO_DIRECT = booleanPreferencesKey("auto_fallback_to_direct")
        val SYSTEM_INSTRUCTIONS = stringPreferencesKey("system_instructions")
        val STUDIO_TEMPERATURE = stringPreferencesKey("studio_temperature")
        val STUDIO_MAX_OUTPUT_TOKENS = intPreferencesKey("studio_max_output_tokens")
        val STUDIO_REASONING_ENABLED = booleanPreferencesKey("studio_reasoning_enabled")
        val STUDIO_JSON_OUTPUT_MODE = booleanPreferencesKey("studio_json_output_mode")
        val USER_NAME = stringPreferencesKey("user_name")
        val USER_EMAIL = stringPreferencesKey("user_email")
        val ONBOARDED_UID = stringPreferencesKey("onboarded_uid")
        val AUTH_MODE = stringPreferencesKey("auth_mode")
        val LOCAL_USER_ID = stringPreferencesKey("local_user_id")
        val VOICE_PRESET_ID = stringPreferencesKey(com.example.voice.LiveVoiceSettingsKeys.VOICE_PRESET_ID)
        val GEMINI_SAFETY_THRESHOLD = stringPreferencesKey("gemini_safety_threshold")
    }

    private val authPrefs by lazy {
        context.applicationContext.getSharedPreferences(AUTH_CACHE_PREFS, Context.MODE_PRIVATE)
    }

    fun readCachedLocalSession(): LocalUserSession {
        val modeRaw = authPrefs.getString(CACHE_AUTH_MODE, null)
        val mode = modeRaw?.let { runCatching { AuthMode.valueOf(it) }.getOrNull() }
        val uid = authPrefs.getString(CACHE_LOCAL_UID, "").orEmpty()
        val displayName = authPrefs.getString(CACHE_LOCAL_NAME, null)
            ?.takeIf { it.isNotBlank() }
            ?: LocalUserSession.DEFAULT_LOCAL_DISPLAY_NAME
        val email = authPrefs.getString(CACHE_LOCAL_EMAIL, null)
            ?.takeIf { it.isNotBlank() }
            ?: LocalUserSession.DEFAULT_LOCAL_EMAIL
        return LocalUserSession(
            userId = uid,
            displayName = displayName,
            email = email,
            authMode = mode
        )
    }

    private fun writeCachedLocalSession(session: LocalUserSession) {
        authPrefs.edit()
            .putString(CACHE_AUTH_MODE, session.authMode?.name)
            .putString(CACHE_LOCAL_UID, session.userId)
            .putString(CACHE_LOCAL_NAME, session.displayName)
            .putString(CACHE_LOCAL_EMAIL, session.email)
            .commit()
    }

    private fun clearCachedAuthMode() {
        authPrefs.edit()
            .remove(CACHE_AUTH_MODE)
            .remove(CACHE_ONBOARDED_UID)
            .remove(CACHE_ONBOARDED_NAME)
            .commit()
    }

    /**
     * Synchronous cached lookup mirroring [readCachedLocalSession] so frame 1 on Activity
     * recreation (common on 4 GB RAM devices) never flashes Step 2 of 2 onboarding.
     */
    fun readCachedOnboardedNameForUid(uid: String): String? {
        if (uid.isBlank()) return null
        val cachedUid = authPrefs.getString(CACHE_ONBOARDED_UID, null)
        val cachedName = authPrefs.getString(CACHE_ONBOARDED_NAME, null)
        return if (cachedUid == uid && !cachedName.isNullOrBlank()) cachedName else null
    }

    internal fun writeCachedOnboardedName(uid: String, name: String) {
        if (uid.isBlank() || name.isBlank()) return
        authPrefs.edit()
            .putString(CACHE_ONBOARDED_UID, uid)
            .putString(CACHE_ONBOARDED_NAME, name)
            .putString(CACHE_AUTH_MODE, AuthMode.GOOGLE_FIREBASE.name)
            .commit()
    }

    private fun clearCachedOnboardedName() {
        authPrefs.edit()
            .remove(CACHE_ONBOARDED_UID)
            .remove(CACHE_ONBOARDED_NAME)
            .commit()
    }

    companion object {
        private const val AUTH_CACHE_PREFS = "super_mixed_auth_prefs"
        private const val CACHE_AUTH_MODE = "cached_auth_mode"
        private const val CACHE_LOCAL_UID = "cached_local_uid"
        private const val CACHE_LOCAL_NAME = "cached_local_name"
        private const val CACHE_LOCAL_EMAIL = "cached_local_email"
        private const val CACHE_ONBOARDED_UID = "cached_onboarded_uid"
        private const val CACHE_ONBOARDED_NAME = "cached_onboarded_name"
    }

    val preferencesFlow: Flow<AppPreferences> = context.appSettingsDataStore.data
        .catch { err ->
            android.util.Log.e("AppPreferencesRepo", "DataStore read failed; using safe defaults", err)
            emit(androidx.datastore.preferences.core.emptyPreferences())
        }
        .map { prefs ->
            val themeStr = prefs[Keys.THEME_MODE] ?: AppThemeMode.LIGHT.name
            val theme = runCatching { AppThemeMode.valueOf(themeStr) }.getOrDefault(AppThemeMode.LIGHT)
            val thinkingStr = prefs[Keys.DEFAULT_THINKING_MODE] ?: ThinkingMode.NORMAL.name
            val thinking = runCatching { ThinkingMode.valueOf(thinkingStr) }.getOrDefault(ThinkingMode.NORMAL)
            val powerStr = prefs[Keys.DEFAULT_POWER_STOP] ?: PowerStop.DEFAULT.name
            val power = PowerStop.fromNameOrLegacy(powerStr)
            val fwStr = prefs[Keys.TARGET_FRAMEWORK] ?: TargetFramework.WEB_APP_GAME.name
            val framework = runCatching { TargetFramework.valueOf(fwStr) }.getOrDefault(TargetFramework.WEB_APP_GAME)
            val netStr = prefs[Keys.DEFAULT_NET_MODE] ?: NetMode.AUTO.name
            val netMode = runCatching { NetMode.valueOf(netStr) }.getOrDefault(NetMode.AUTO)
            val fallbackMode = AppPreferences.defaultConnectionMode()
            val connStr = prefs[Keys.CONNECTION_MODE] ?: fallbackMode.name
            val connectionMode = runCatching { ConnectionMode.valueOf(connStr) }.getOrDefault(fallbackMode)
            val webBudget = (prefs[Keys.WEB_CONTEXT_BUDGET_CHARS] ?: AppPreferences.DEFAULT_WEB_CONTEXT_BUDGET_CHARS)
                .coerceIn(1_000, 12_000)
            val temp = prefs[Keys.STUDIO_TEMPERATURE]?.toDoubleOrNull()
                ?.coerceIn(AppPreferences.MIN_TEMPERATURE, AppPreferences.MAX_TEMPERATURE)
                ?: AppPreferences.DEFAULT_TEMPERATURE
            val maxTokens = (prefs[Keys.STUDIO_MAX_OUTPUT_TOKENS] ?: AppPreferences.DEFAULT_MAX_OUTPUT_TOKENS)
                .coerceIn(AppPreferences.MIN_OUTPUT_TOKENS, AppPreferences.MAX_ALLOWED_OUTPUT_TOKENS)
            AppPreferences(
                themeMode = theme,
                preferredLanguage = prefs[Keys.PREFERRED_LANGUAGE] ?: "Auto-Detect",
                multiModelCollaborationEnabled = prefs[Keys.MULTI_MODEL_COLLABORATION] ?: true,
                showRoutingMetadataBadge = prefs[Keys.SHOW_ROUTING_BADGE] ?: true,
                transparentExternalDisclosureAck = prefs[Keys.DISCLOSURE_ACK] ?: true,
                selectedEngineId = prefs[Keys.SELECTED_ENGINE_ID] ?: IntelligentRouter.SUPER_MIXED_ENGINE_ID,
                defaultThinkingMode = thinking,
                defaultPowerStop = power,
                targetFramework = framework,
                defaultNetMode = netMode,
                webContextBudgetChars = webBudget,
                connectionMode = connectionMode,
                gatewayBaseUrl = prefs[Keys.GATEWAY_BASE_URL].orEmpty(),
                autoFallbackToDirect = prefs[Keys.AUTO_FALLBACK_TO_DIRECT] ?: true,
                systemInstructions = prefs[Keys.SYSTEM_INSTRUCTIONS].orEmpty(),
                studioTemperature = temp,
                studioMaxOutputTokens = maxTokens,
                studioReasoningEnabled = prefs[Keys.STUDIO_REASONING_ENABLED] ?: true,
                studioJsonOutputMode = prefs[Keys.STUDIO_JSON_OUTPUT_MODE] ?: false,
                voicePresetId = prefs[Keys.VOICE_PRESET_ID] ?: com.example.voice.LiveVoiceLibrary.DEFAULT_VOICE_ID,
                geminiSafetyThreshold = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(prefs[Keys.GEMINI_SAFETY_THRESHOLD]).name
            )
        }

    val userInfoFlow: Flow<Pair<String?, String?>> = context.appSettingsDataStore.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map { prefs ->
            Pair(prefs[Keys.USER_NAME], prefs[Keys.USER_EMAIL])
        }

    fun onboardedNameForUidFlow(uid: String): Flow<String?> = context.appSettingsDataStore.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map { prefs ->
            val storedUid = prefs[Keys.ONBOARDED_UID]
            val name = prefs[Keys.USER_NAME]
            if (storedUid == uid && !name.isNullOrBlank()) {
                writeCachedOnboardedName(uid, name)
                name
            } else {
                null
            }
        }

    val localSessionFlow: Flow<LocalUserSession> = context.appSettingsDataStore.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        .map { prefs ->
            val cached = readCachedLocalSession()
            val modeStr = prefs[Keys.AUTH_MODE]
            val mode = modeStr?.let { raw -> runCatching { AuthMode.valueOf(raw) }.getOrNull() }
                ?: cached.authMode
            val storedUid = prefs[Keys.LOCAL_USER_ID]?.takeIf { it.isNotBlank() }
                ?: cached.userId
            val displayName = prefs[Keys.USER_NAME]?.takeIf { it.isNotBlank() }
                ?: cached.displayName.takeIf { it.isNotBlank() }
                ?: LocalUserSession.DEFAULT_LOCAL_DISPLAY_NAME
            val email = prefs[Keys.USER_EMAIL]?.takeIf { it.isNotBlank() }
                ?: cached.email.takeIf { it.isNotBlank() }
                ?: LocalUserSession.DEFAULT_LOCAL_EMAIL
            LocalUserSession(
                userId = if (mode == AuthMode.GOOGLE_FIREBASE) {
                    prefs[Keys.ONBOARDED_UID].orEmpty()
                } else {
                    storedUid
                },
                displayName = displayName,
                email = email,
                authMode = mode
            )
        }

    suspend fun enterLocalMode(
        displayName: String = LocalUserSession.DEFAULT_LOCAL_DISPLAY_NAME
    ): LocalUserSession {
        val existingCached = readCachedLocalSession().userId.takeIf { it.isNotBlank() }
        var resolvedId = existingCached ?: "${LocalUserSession.LOCAL_UID_PREFIX}${UUID.randomUUID()}"
        val cleanName = displayName.trim().ifBlank { LocalUserSession.DEFAULT_LOCAL_DISPLAY_NAME }
        writeCachedLocalSession(
            LocalUserSession(
                userId = resolvedId,
                displayName = cleanName,
                email = LocalUserSession.DEFAULT_LOCAL_EMAIL,
                authMode = AuthMode.LOCAL_OFFLINE
            )
        )
        runCatching {
            context.appSettingsDataStore.edit { prefs ->
                val existing = prefs[Keys.LOCAL_USER_ID]?.takeIf { it.isNotBlank() } ?: existingCached
                resolvedId = existing ?: resolvedId
                prefs[Keys.LOCAL_USER_ID] = resolvedId
                prefs[Keys.AUTH_MODE] = AuthMode.LOCAL_OFFLINE.name
                if (prefs[Keys.USER_NAME].isNullOrBlank()) {
                    prefs[Keys.USER_NAME] = cleanName
                }
                if (prefs[Keys.USER_EMAIL].isNullOrBlank() || prefs[Keys.ONBOARDED_UID].isNullOrBlank()) {
                    prefs[Keys.USER_EMAIL] = LocalUserSession.DEFAULT_LOCAL_EMAIL
                }
            }
        }
        if (resolvedId.isBlank()) {
            resolvedId = "${LocalUserSession.LOCAL_UID_PREFIX}${UUID.randomUUID()}"
        }
        val session = LocalUserSession(
            userId = resolvedId,
            displayName = cleanName,
            email = LocalUserSession.DEFAULT_LOCAL_EMAIL,
            authMode = AuthMode.LOCAL_OFFLINE
        )
        writeCachedLocalSession(session)
        return session
    }

    suspend fun setUserProfileForUid(uid: String, name: String, email: String) {
        writeCachedOnboardedName(uid, name)
        runCatching {
            context.appSettingsDataStore.edit {
                it[Keys.ONBOARDED_UID] = uid
                it[Keys.USER_NAME] = name
                it[Keys.USER_EMAIL] = email
                it[Keys.AUTH_MODE] = AuthMode.GOOGLE_FIREBASE.name
            }
        }
    }

    suspend fun clearCloudAndFallbackToLocal(): LocalUserSession {
        clearCachedOnboardedName()
        val existingCached = readCachedLocalSession().userId.takeIf { it.isNotBlank() }
        var resolvedId = existingCached ?: ""
        runCatching {
            context.appSettingsDataStore.edit { prefs ->
                prefs.remove(Keys.ONBOARDED_UID)
                val existing = prefs[Keys.LOCAL_USER_ID]?.takeIf { it.isNotBlank() } ?: existingCached
                resolvedId = existing ?: "${LocalUserSession.LOCAL_UID_PREFIX}${UUID.randomUUID()}"
                prefs[Keys.LOCAL_USER_ID] = resolvedId
                prefs[Keys.AUTH_MODE] = AuthMode.LOCAL_OFFLINE.name
                prefs[Keys.USER_EMAIL] = LocalUserSession.DEFAULT_LOCAL_EMAIL
                if (prefs[Keys.USER_NAME].isNullOrBlank()) {
                    prefs[Keys.USER_NAME] = LocalUserSession.DEFAULT_LOCAL_DISPLAY_NAME
                }
            }
        }
        if (resolvedId.isBlank()) {
            resolvedId = "${LocalUserSession.LOCAL_UID_PREFIX}${UUID.randomUUID()}"
        }
        val session = LocalUserSession(
            userId = resolvedId,
            displayName = LocalUserSession.DEFAULT_LOCAL_DISPLAY_NAME,
            email = LocalUserSession.DEFAULT_LOCAL_EMAIL,
            authMode = AuthMode.LOCAL_OFFLINE
        )
        writeCachedLocalSession(session)
        return session
    }

    suspend fun clearOnboardedSession() {
        clearCachedAuthMode()
        runCatching {
            context.appSettingsDataStore.edit {
                it.remove(Keys.ONBOARDED_UID)
                it.remove(Keys.AUTH_MODE)
            }
        }
    }

    suspend fun setUserInfo(name: String, email: String) {
        runCatching {
            context.appSettingsDataStore.edit {
                it[Keys.USER_NAME] = name
                it[Keys.USER_EMAIL] = email
            }
        }
    }

    suspend fun updateLocalDisplayName(name: String) {
        val clean = name.trim().ifBlank { return }
        val cached = readCachedLocalSession()
        if (cached.userId.isNotBlank()) {
            writeCachedLocalSession(cached.copy(displayName = clean))
        }
        runCatching {
            context.appSettingsDataStore.edit {
                it[Keys.USER_NAME] = clean
            }
        }
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.THEME_MODE] = mode.name } }
    }

    suspend fun setPreferredLanguage(language: String) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.PREFERRED_LANGUAGE] = language } }
    }

    suspend fun setMultiModelCollaboration(enabled: Boolean) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.MULTI_MODEL_COLLABORATION] = enabled } }
    }

    suspend fun setShowRoutingBadge(show: Boolean) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.SHOW_ROUTING_BADGE] = show } }
    }

    suspend fun setSelectedEngineId(engineId: String) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.SELECTED_ENGINE_ID] = engineId } }
    }

    suspend fun setDefaultThinkingMode(mode: ThinkingMode) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.DEFAULT_THINKING_MODE] = mode.name } }
    }

    suspend fun setDefaultPowerStop(power: PowerStop) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.DEFAULT_POWER_STOP] = power.name } }
    }

    suspend fun setTargetFramework(framework: TargetFramework) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.TARGET_FRAMEWORK] = framework.name } }
    }

    suspend fun setDefaultNetMode(mode: NetMode) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.DEFAULT_NET_MODE] = mode.name } }
    }

    suspend fun setWebContextBudgetChars(budgetChars: Int) {
        val safe = budgetChars.coerceIn(1_000, 12_000)
        runCatching { context.appSettingsDataStore.edit { it[Keys.WEB_CONTEXT_BUDGET_CHARS] = safe } }
    }

    suspend fun setConnectionMode(mode: ConnectionMode) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.CONNECTION_MODE] = mode.name } }
    }

    suspend fun setGatewayBaseUrl(rawUrl: String) {
        val normalized = AppPreferences.normalizeGatewayUrl(rawUrl)
        runCatching { context.appSettingsDataStore.edit { it[Keys.GATEWAY_BASE_URL] = normalized } }
    }

    suspend fun setAutoFallbackToDirect(enabled: Boolean) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.AUTO_FALLBACK_TO_DIRECT] = enabled } }
    }

    suspend fun setSystemInstructions(instructions: String) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.SYSTEM_INSTRUCTIONS] = instructions.take(8_000) } }
    }

    suspend fun setStudioTemperature(temperature: Double) {
        val safe = temperature.coerceIn(AppPreferences.MIN_TEMPERATURE, AppPreferences.MAX_TEMPERATURE)
        runCatching { context.appSettingsDataStore.edit { it[Keys.STUDIO_TEMPERATURE] = safe.toString() } }
    }

    suspend fun setStudioMaxOutputTokens(maxTokens: Int) {
        val safe = maxTokens.coerceIn(AppPreferences.MIN_OUTPUT_TOKENS, AppPreferences.MAX_ALLOWED_OUTPUT_TOKENS)
        runCatching { context.appSettingsDataStore.edit { it[Keys.STUDIO_MAX_OUTPUT_TOKENS] = safe } }
    }

    suspend fun setStudioReasoningEnabled(enabled: Boolean) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.STUDIO_REASONING_ENABLED] = enabled } }
    }

    suspend fun setStudioJsonOutputMode(enabled: Boolean) {
        runCatching { context.appSettingsDataStore.edit { it[Keys.STUDIO_JSON_OUTPUT_MODE] = enabled } }
    }

    suspend fun setVoicePresetId(voiceId: String) {
        val canonical = com.example.voice.LiveVoiceLibrary.findById(voiceId).id
        runCatching { context.appSettingsDataStore.edit { it[Keys.VOICE_PRESET_ID] = canonical } }
    }

    suspend fun setGeminiSafetyThreshold(thresholdRaw: String) {
        val canonical = com.example.fusion.reliability.GeminiSafetyThreshold.fromRaw(thresholdRaw).name
        runCatching { context.appSettingsDataStore.edit { it[Keys.GEMINI_SAFETY_THRESHOLD] = canonical } }
    }
}
