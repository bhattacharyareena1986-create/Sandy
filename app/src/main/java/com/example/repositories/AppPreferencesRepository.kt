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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "super_mixed_settings"
)

enum class AppThemeMode(val label: String) {
    DARK("Dark (Default)"),
    LIGHT("Light"),
    SYSTEM("System Default")
}

enum class NetMode(val label: String, val badgeLabel: String) {
    OFF("Off (Offline)", "Off"),
    AUTO("Auto (Smart)", "Auto"),
    LIVE("Live (Always)", "Live")
}

data class AppPreferences(
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val preferredLanguage: String = "Auto-Detect",
    val multiModelCollaborationEnabled: Boolean = true,
    val showRoutingMetadataBadge: Boolean = true,
    val transparentExternalDisclosureAck: Boolean = true,
    val selectedEngineId: String = IntelligentRouter.SUPER_MIXED_ENGINE_ID,
    val defaultThinkingMode: ThinkingMode = ThinkingMode.CRITICAL,
    val defaultPowerStop: PowerStop = PowerStop.DEFAULT,
    val targetFramework: TargetFramework = TargetFramework.WEB_APP_GAME,
    val defaultNetMode: NetMode = NetMode.AUTO,
    val webContextBudgetChars: Int = DEFAULT_WEB_CONTEXT_BUDGET_CHARS
) {
    companion object {
        const val WEB_BUDGET_LOW = 2_500
        const val DEFAULT_WEB_CONTEXT_BUDGET_CHARS = 5_500
        const val WEB_BUDGET_DEEP = 9_000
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
        val USER_NAME = stringPreferencesKey("user_name")
        val USER_EMAIL = stringPreferencesKey("user_email")
        val ONBOARDED_UID = stringPreferencesKey("onboarded_uid")
    }

    val preferencesFlow: Flow<AppPreferences> = context.appSettingsDataStore.data
        .catch { err ->
            android.util.Log.e("AppPreferencesRepo", "DataStore read failed; using safe defaults", err)
            emit(androidx.datastore.preferences.core.emptyPreferences())
        }
        .map { prefs ->
            val themeStr = prefs[Keys.THEME_MODE] ?: AppThemeMode.DARK.name
            val theme = runCatching { AppThemeMode.valueOf(themeStr) }.getOrDefault(AppThemeMode.DARK)
            val thinkingStr = prefs[Keys.DEFAULT_THINKING_MODE] ?: ThinkingMode.CRITICAL.name
            val thinking = runCatching { ThinkingMode.valueOf(thinkingStr) }.getOrDefault(ThinkingMode.CRITICAL)
            val powerStr = prefs[Keys.DEFAULT_POWER_STOP] ?: PowerStop.DEFAULT.name
            val power = PowerStop.fromNameOrLegacy(powerStr)
            val fwStr = prefs[Keys.TARGET_FRAMEWORK] ?: TargetFramework.WEB_APP_GAME.name
            val framework = runCatching { TargetFramework.valueOf(fwStr) }.getOrDefault(TargetFramework.WEB_APP_GAME)
            val netStr = prefs[Keys.DEFAULT_NET_MODE] ?: NetMode.AUTO.name
            val netMode = runCatching { NetMode.valueOf(netStr) }.getOrDefault(NetMode.AUTO)
            val webBudget = (prefs[Keys.WEB_CONTEXT_BUDGET_CHARS] ?: AppPreferences.DEFAULT_WEB_CONTEXT_BUDGET_CHARS)
                .coerceIn(1_000, 12_000)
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
                webContextBudgetChars = webBudget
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
            if (storedUid == uid && !name.isNullOrBlank()) name else null
        }

    suspend fun setUserProfileForUid(uid: String, name: String, email: String) {
        runCatching {
            context.appSettingsDataStore.edit {
                it[Keys.ONBOARDED_UID] = uid
                it[Keys.USER_NAME] = name
                it[Keys.USER_EMAIL] = email
            }
        }
    }

    suspend fun clearOnboardedSession() {
        runCatching {
            context.appSettingsDataStore.edit {
                it.remove(Keys.ONBOARDED_UID)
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
}
