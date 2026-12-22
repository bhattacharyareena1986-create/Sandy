package com.example.security

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp

/**
 * Readiness status of Firebase Authentication + Google Sign-In configuration
 * on the current APK build and runtime environment.
 */
sealed interface FirebaseReadiness {
    data class Ready(
        val webClientId: String,
        val projectId: String
    ) : FirebaseReadiness

    data class MissingConfig(
        val reason: String
    ) : FirebaseReadiness

    data class MissingWebClientId(
        val reason: String
    ) : FirebaseReadiness

    val isReady: Boolean
        get() = this is Ready
}

/**
 * Safe preflight validator that checks Firebase initialization, FirebaseOptions,
 * and dynamic `default_web_client_id` resolution before any FirebaseAuth call.
 */
object FirebaseAuthPreflight {

    private const val TAG = "FirebaseAuthPreflight"
    private const val GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"

    private val PLACEHOLDER_MARKERS = listOf(
        "remixed-project-id",
        "placeholder",
        "your_",
        "your-",
        "replace_me",
        "change_me",
        "todo",
        "000000000"
    )

    fun isReady(context: Context): Boolean = checkStatus(context).isReady

    fun checkStatus(context: Context): FirebaseReadiness {
        val appContext = context.applicationContext ?: context
        val firebaseApp = runCatching {
            val apps = FirebaseApp.getApps(appContext)
            if (apps.isNotEmpty()) {
                FirebaseApp.getInstance()
            } else {
                FirebaseApp.initializeApp(appContext)
            }
        }.onFailure { err ->
            Log.w(TAG, "FirebaseApp initialization check failed: ${err.message}")
        }.getOrNull()

        val options = runCatching { firebaseApp?.options }.getOrNull()
        val webClientId = resolveDefaultWebClientId(appContext)

        return evaluateReadiness(
            hasFirebaseApp = firebaseApp != null && options != null,
            apiKey = options?.apiKey,
            projectId = options?.projectId,
            applicationId = options?.applicationId,
            webClientId = webClientId
        )
    }

    /**
     * Pure deterministic evaluator used by both runtime preflight checks and JVM unit tests.
     */
    fun evaluateReadiness(
        hasFirebaseApp: Boolean,
        apiKey: String?,
        projectId: String?,
        applicationId: String?,
        webClientId: String?
    ): FirebaseReadiness {
        if (!hasFirebaseApp) {
            return FirebaseReadiness.MissingConfig(
                "Firebase is not initialized in this build (google-services.json may be missing or omitted)."
            )
        }
        val safeProjectId = projectId?.trim().orEmpty()
        if (isBlankOrPlaceholder(apiKey) || isBlankOrPlaceholder(safeProjectId) || isBlankOrPlaceholder(applicationId)) {
            return FirebaseReadiness.MissingConfig(
                "Firebase configuration in google-services.json is incomplete or uses placeholder values."
            )
        }
        val trimmedClientId = webClientId?.trim().orEmpty()
        if (trimmedClientId.isEmpty() || isBlankOrPlaceholder(trimmedClientId)) {
            return FirebaseReadiness.MissingWebClientId(
                "OAuth Web Client ID (default_web_client_id) is missing. Enable Google Sign-In in Firebase Console and update app/google-services.json."
            )
        }
        if (!trimmedClientId.endsWith(GOOGLE_CLIENT_ID_SUFFIX)) {
            return FirebaseReadiness.MissingWebClientId(
                "OAuth Web Client ID does not end with '$GOOGLE_CLIENT_ID_SUFFIX'."
            )
        }
        return FirebaseReadiness.Ready(
            webClientId = trimmedClientId,
            projectId = safeProjectId
        )
    }

    fun resolveDefaultWebClientId(context: Context): String? {
        return runCatching {
            val resId = context.resources.getIdentifier(
                "default_web_client_id",
                "string",
                context.packageName
            )
            if (resId != 0) context.getString(resId) else null
        }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun isBlankOrPlaceholder(value: String?): Boolean {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase()
        return PLACEHOLDER_MARKERS.any { lower.contains(it) }
    }
}
