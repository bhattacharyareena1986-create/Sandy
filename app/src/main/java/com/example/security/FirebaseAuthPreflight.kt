package com.example.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import com.example.BuildConfig
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.firebase.FirebaseApp
import java.security.MessageDigest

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

data class SigningCertificatesSummary(
    val sha1: String,
    val sha256: String
)

data class FirebaseAuthDiagnostics(
    val isFirebaseAppInitialized: Boolean,
    val hasDefaultWebClientId: Boolean,
    val resolvedWebClientIdSource: String,
    val packageName: String,
    val sha1: String,
    val sha256: String,
    val playServicesAvailable: Boolean,
    val playServicesStatusLabel: String,
    val remediationHint: String,
    val readiness: FirebaseReadiness
)

/**
 * Safe preflight validator that checks Firebase initialization, FirebaseOptions,
 * dynamic `default_web_client_id` resolution (with optional BuildConfig fallback),
 * Google Play Services availability, and runtime APK signing SHA-1/SHA-256 fingerprints.
 */
object FirebaseAuthPreflight {

    private const val TAG = "FirebaseAuthPreflight"
    const val GOOGLE_CLIENT_ID_SUFFIX = ".apps.googleusercontent.com"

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
        val firebaseApp = getOrInitFirebaseApp(appContext)
        val options = runCatching { firebaseApp?.options }.getOrNull()
        val (webClientId, _) = resolveWebClientIdWithSource(appContext)

        return evaluateReadiness(
            hasFirebaseApp = firebaseApp != null && options != null,
            apiKey = options?.apiKey,
            projectId = options?.projectId,
            applicationId = options?.applicationId,
            webClientId = webClientId
        )
    }

    /**
     * Collects live runtime diagnostics for the Settings Firebase & Google Sign-In Diagnostic Card.
     * Never throws even when `google-services.json` is absent or Play Services is unavailable.
     */
    fun getDiagnostics(context: Context): FirebaseAuthDiagnostics {
        val appContext = context.applicationContext ?: context
        val firebaseApp = getOrInitFirebaseApp(appContext)
        val options = runCatching { firebaseApp?.options }.getOrNull()
        val (webClientId, sourceLabel) = resolveWebClientIdWithSource(appContext)
        val readiness = evaluateReadiness(
            hasFirebaseApp = firebaseApp != null && options != null,
            apiKey = options?.apiKey,
            projectId = options?.projectId,
            applicationId = options?.applicationId,
            webClientId = webClientId
        )
        val certs = getSigningCertificatesSummary(appContext)
        val gmsCode = runCatching {
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(appContext)
        }.getOrDefault(ConnectionResult.SERVICE_MISSING)
        val gmsOk = gmsCode == ConnectionResult.SUCCESS
        val gmsLabel = when (gmsCode) {
            ConnectionResult.SUCCESS -> "Available"
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> "Update Required"
            ConnectionResult.SERVICE_DISABLED -> "Disabled"
            ConnectionResult.SERVICE_INVALID -> "Invalid"
            else -> "Missing / Unavailable"
        }

        val remediation = when {
            readiness is FirebaseReadiness.MissingConfig ->
                "Download google-services.json for ${appContext.packageName} into app/google-services.json and add the SHA-1/SHA-256 fingerprints below in Firebase Console."
            readiness is FirebaseReadiness.MissingWebClientId ->
                "Enable Google Sign-In in Firebase Console → Authentication → Sign-in method, regenerate app/google-services.json (for default_web_client_id), or provide MANUAL_GOOGLE_WEB_CLIENT_ID."
            !gmsOk ->
                "Google Play Services reports '$gmsLabel'. Update or enable Play Services on this device for Google Sign-In."
            else ->
                "Firebase Auth & Google Sign-In configuration looks ready. If sign-in returns code 28444 or 10, verify the SHA-1 below is registered in Firebase Console."
        }

        return FirebaseAuthDiagnostics(
            isFirebaseAppInitialized = firebaseApp != null && options != null,
            hasDefaultWebClientId = !webClientId.isNullOrBlank(),
            resolvedWebClientIdSource = sourceLabel,
            packageName = appContext.packageName,
            sha1 = certs.sha1,
            sha256 = certs.sha256,
            playServicesAvailable = gmsOk,
            playServicesStatusLabel = gmsLabel,
            remediationHint = remediation,
            readiness = readiness
        )
    }

    /**
     * Computes live SHA-1 and SHA-256 fingerprints of the installed APK signing certificate.
     */
    @Suppress("DEPRECATION")
    fun getSigningCertificatesSummary(context: Context): SigningCertificatesSummary {
        return runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val rawCertBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo
                val sigs = if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory
                }
                sigs?.firstOrNull()?.toByteArray()
            } else {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                info.signatures?.firstOrNull()?.toByteArray()
            }

            if (rawCertBytes == null || rawCertBytes.isEmpty()) {
                SigningCertificatesSummary(sha1 = "Unavailable", sha256 = "Unavailable")
            } else {
                SigningCertificatesSummary(
                    sha1 = computeDigestHex(rawCertBytes, "SHA-1"),
                    sha256 = computeDigestHex(rawCertBytes, "SHA-256")
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Unable to read signing certificate fingerprints: ${err.message}")
        }.getOrDefault(SigningCertificatesSummary(sha1 = "Unavailable", sha256 = "Unavailable"))
    }

    private fun computeDigestHex(bytes: ByteArray, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm).digest(bytes)
        return digest.joinToString(":") { b -> "%02X".format(b) }
    }

    private fun getOrInitFirebaseApp(appContext: Context): FirebaseApp? {
        return runCatching {
            val apps = FirebaseApp.getApps(appContext)
            if (apps.isNotEmpty()) {
                FirebaseApp.getInstance()
            } else {
                FirebaseApp.initializeApp(appContext)
            }
        }.onFailure { err ->
            Log.w(TAG, "FirebaseApp initialization check failed: ${err.message}")
        }.getOrNull()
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

    fun resolveDefaultWebClientId(context: Context): String? =
        resolveWebClientIdWithSource(context).first

    internal fun resolveWebClientIdWithSource(
        context: Context,
        manualFallbackOverride: String = BuildConfig.MANUAL_GOOGLE_WEB_CLIENT_ID,
        checkResource: Boolean = true
    ): Pair<String?, String> {
        val fromRes = if (checkResource) {
            runCatching {
                val resId = context.resources.getIdentifier(
                    "default_web_client_id",
                    "string",
                    context.packageName
                )
                if (resId != 0) context.getString(resId) else null
            }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
        } else null

        if (fromRes != null && !isBlankOrPlaceholder(fromRes)) {
            return fromRes to "google-services.json (default_web_client_id)"
        }

        val manual = manualFallbackOverride.trim()
        if (manual.isNotEmpty() && !isBlankOrPlaceholder(manual) && manual.endsWith(GOOGLE_CLIENT_ID_SUFFIX)) {
            return manual to "BuildConfig.MANUAL_GOOGLE_WEB_CLIENT_ID"
        }

        return null to "Missing"
    }

    private fun isBlankOrPlaceholder(value: String?): Boolean {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase()
        return PLACEHOLDER_MARKERS.any { lower.contains(it) }
    }
}
