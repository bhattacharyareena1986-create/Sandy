package com.example.security

import android.app.Activity
import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.example.BuildConfig
import com.example.crash.CrashGuard
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Android 13-16 compliant Google Sign-In coordinator using Jetpack Credential Manager + Firebase Auth.
 *
 * Key engineering safeguards:
 * - Preflights Firebase readiness safely before touching FirebaseAuth.
 * - Unwraps Compose ContextWrapper chains to a real host Activity.
 * - Primary button flow uses GetSignInWithGoogleOption + SHA-256 hashed nonce.
 * - Single fallback to GetGoogleIdOption on NoCredentialException / Unsupported.
 * - Never pre-gates on GoogleApiAvailability (only checks inside ProviderConfiguration catch).
 * - Maps every typed Credential Manager / Firebase Auth error to clear actionable guidance.
 */
class GoogleAuthCoordinator(private val appContext: Context) {

    private val secureRandom = SecureRandom()

    fun safeAuthOrNull(context: Context = appContext): FirebaseAuth? {
        val readiness = FirebaseAuthPreflight.checkStatus(context)
        if (!readiness.isReady) {
            return null
        }
        return runCatching {
            Firebase.auth
        }.onFailure { err ->
            Log.e(TAG, "FirebaseAuth access failed despite ready preflight", err)
        }.getOrNull()
    }

    suspend fun attemptSilentAutoSignIn(activityContext: Context): Boolean {
        val readiness = FirebaseAuthPreflight.checkStatus(activityContext)
        val ready = readiness as? FirebaseReadiness.Ready ?: return false
        val firebaseAuth = runCatching { Firebase.auth }.getOrNull() ?: return false
        if (firebaseAuth.currentUser != null) return true
        val activity = activityContext.findActivity() ?: return false

        return try {
            val credentialManager = CredentialManager.create(activity)
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(true)
                .setServerClientId(ready.webClientId)
                .setAutoSelectEnabled(true)
                .setNonce(generateHashedNonce())
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(googleIdOption)
                .build()
            val credential = credentialManager.getCredential(activity, request).credential
            if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                firebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
                true
            } else {
                false
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Silent auto sign-in skipped: ${t.message}")
            false
        }
    }

    suspend fun signInInteractive(activityContext: Context): GoogleSignInOutcome {
        val readiness = FirebaseAuthPreflight.checkStatus(activityContext)
        when (readiness) {
            is FirebaseReadiness.MissingConfig -> {
                return GoogleSignInOutcome.Error(
                    message = "${readiness.reason} You can continue immediately in Local Mode.",
                    code = "FIREBASE_CONFIG_MISSING"
                )
            }
            is FirebaseReadiness.MissingWebClientId -> {
                return GoogleSignInOutcome.Error(
                    message = "${readiness.reason} You can continue immediately in Local Mode.",
                    code = "WEB_CLIENT_ID_MISSING"
                )
            }
            is FirebaseReadiness.Ready -> Unit
        }

        val firebaseAuth = runCatching { Firebase.auth }
            .onFailure { err ->
                CrashGuard.recordCaughtException(appContext, "GoogleAuth.FirebaseAuthInit", err, launchRecovery = false)
            }
            .getOrNull()
            ?: return GoogleSignInOutcome.Error(
                message = "Firebase Auth could not initialize in this runtime. Continue immediately in Local Mode.",
                code = "FIREBASE_AUTH_INIT_FAILED"
            )

        val activity = activityContext.findActivity()
            ?: return GoogleSignInOutcome.Error(
                message = "Unable to launch Google Sign-In without an Activity context. Continue in Local Mode.",
                code = "NO_ACTIVITY_CONTEXT"
            )

        val credentialManager = runCatching { CredentialManager.create(activity) }
            .onFailure { err ->
                CrashGuard.recordCaughtException(appContext, "GoogleAuth.CredentialManagerCreate", err, launchRecovery = false)
            }
            .getOrNull()
            ?: return GoogleSignInOutcome.Error(
                message = "Credential Manager could not be initialized on this device. Continue in Local Mode.",
                code = "CREDENTIAL_MANAGER_CREATE_FAILED"
            )

        val nonce = generateHashedNonce()

        // 1) Primary explicit button flow: GetSignInWithGoogleOption (avoids Android 14+ TransactionTooLargeException)
        val primaryResult = try {
            val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = readiness.webClientId)
                .setNonce(nonce)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(signInOption)
                .build()
            exchangeCredentialWithFirebase(
                activity = activity,
                credentialManager = credentialManager,
                request = request,
                firebaseAuth = firebaseAuth
            )
        } catch (ce: GetCredentialCancellationException) {
            return mapCredentialException(ce)
        } catch (ce: CancellationException) {
            throw ce
        } catch (noCred: NoCredentialException) {
            // 2) Single fallback attempt using GetGoogleIdOption (authorized=false)
            Log.w(TAG, "GetSignInWithGoogleOption returned NoCredentialException; trying GetGoogleIdOption fallback once.")
            return tryFallbackGoogleIdOption(
                activity = activity,
                credentialManager = credentialManager,
                firebaseAuth = firebaseAuth,
                webClientId = readiness.webClientId,
                nonce = nonce
            )
        } catch (unsup: GetCredentialUnsupportedException) {
            Log.w(TAG, "GetSignInWithGoogleOption unsupported; trying GetGoogleIdOption fallback once.")
            return tryFallbackGoogleIdOption(
                activity = activity,
                credentialManager = credentialManager,
                firebaseAuth = firebaseAuth,
                webClientId = readiness.webClientId,
                nonce = nonce
            )
        } catch (t: Throwable) {
            CrashGuard.recordCaughtException(appContext, "GoogleAuth.PrimarySignIn", t, launchRecovery = false)
            return mapCredentialException(t) {
                runCatching {
                    GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity)
                }.getOrDefault(-1)
            }
        }

        return primaryResult
    }

    private suspend fun tryFallbackGoogleIdOption(
        activity: Activity,
        credentialManager: CredentialManager,
        firebaseAuth: FirebaseAuth,
        webClientId: String,
        nonce: String
    ): GoogleSignInOutcome {
        return try {
            val fallbackOption = GetGoogleIdOption.Builder()
                .setServerClientId(webClientId)
                .setFilterByAuthorizedAccounts(false)
                .setAutoSelectEnabled(false)
                .setNonce(nonce)
                .build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(fallbackOption)
                .build()
            exchangeCredentialWithFirebase(
                activity = activity,
                credentialManager = credentialManager,
                request = request,
                firebaseAuth = firebaseAuth
            )
        } catch (ce: GetCredentialCancellationException) {
            mapCredentialException(ce)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            CrashGuard.recordCaughtException(appContext, "GoogleAuth.FallbackSignIn", t, launchRecovery = false)
            mapCredentialException(t) {
                runCatching {
                    GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity)
                }.getOrDefault(-1)
            }
        }
    }

    private suspend fun exchangeCredentialWithFirebase(
        activity: Activity,
        credentialManager: CredentialManager,
        request: GetCredentialRequest,
        firebaseAuth: FirebaseAuth
    ): GoogleSignInOutcome {
        val credential = credentialManager.getCredential(activity, request).credential
        return if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
            val authResult = firebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
            val user = authResult.user
                ?: return GoogleSignInOutcome.Error(
                    message = "Google Sign-In succeeded but Firebase returned an empty user profile.",
                    code = "NULL_FIREBASE_USER"
                )
            GoogleSignInOutcome.Success(user)
        } else {
            GoogleSignInOutcome.Error(
                message = "Unexpected credential type returned by Credential Manager. Continue in Local Mode.",
                code = "UNEXPECTED_CREDENTIAL_TYPE"
            )
        }
    }

    suspend fun getFreshFirebaseIdToken(forceRefresh: Boolean = false): String? {
        val user = safeAuthOrNull(appContext)?.currentUser ?: return null
        return try {
            user.getIdToken(forceRefresh).await()?.token?.takeIf { it.isNotBlank() }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to fetch Firebase ID token (forceRefresh=$forceRefresh): ${t.message}")
            null
        }
    }

    suspend fun signOut(activityContext: Context = appContext) {
        withContext(NonCancellable) {
            try {
                CredentialManager.create(activityContext)
                    .clearCredentialState(ClearCredentialStateRequest())
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to clear Credential Manager state: ${t.message}")
            } finally {
                runCatching { safeAuthOrNull(activityContext)?.signOut() }
            }
        }
    }

    internal fun generateHashedNonce(): String {
        val rawBytes = ByteArray(24)
        secureRandom.nextBytes(rawBytes)
        val rawNonce = rawBytes.joinToString("") { "%02x".format(it) } + UUID.randomUUID().toString()
        val digest = MessageDigest.getInstance("SHA-256").digest(rawNonce.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "GoogleAuthCoordinator"

        /**
         * Pure exception-to-UI-outcome mapper covering every documented Android 13-16 failure mode.
         * Never retries in a loop and never emits misleading generic dead-end errors.
         */
        fun mapCredentialException(
            throwable: Throwable,
            playServicesStatusProvider: () -> Int = { -1 }
        ): GoogleSignInOutcome {
            return when (throwable) {
                is GetCredentialCancellationException -> GoogleSignInOutcome.Cancelled

                is androidx.credentials.exceptions.GetCredentialInterruptedException -> GoogleSignInOutcome.Error(
                    message = "Google Sign-In was interrupted by the system. Please tap Sign In again or continue in Local Mode.",
                    code = "INTERRUPTED"
                )

                is android.os.TransactionTooLargeException -> GoogleSignInOutcome.Error(
                    message = "Android Credential Manager binder payload exceeded limit on this device (TransactionTooLargeException). Update Google Play Services and retry, or continue in Local Mode.",
                    code = "TRANSACTION_TOO_LARGE"
                )

                is NoCredentialException -> GoogleSignInOutcome.Error(
                    message = "No Google Account available for sign-in on this device. Add a Google account in Android Settings, verify Google Account Sign-In prompt settings, or continue in Local Mode.",
                    code = "NO_CREDENTIAL"
                )

                is GetCredentialProviderConfigurationException -> {
                    val gmsStatus = playServicesStatusProvider()
                    val detail = when (gmsStatus) {
                        ConnectionResult.SERVICE_MISSING -> "Google Play Services is missing."
                        ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED -> "Google Play Services needs an update."
                        ConnectionResult.SERVICE_DISABLED -> "Google Play Services is disabled."
                        ConnectionResult.SERVICE_INVALID -> "Google Play Services installation is invalid."
                        else -> "Credential Manager provider is not configured on this device."
                    }
                    GoogleSignInOutcome.Error(
                        message = "$detail Update/enable Google Play Services or continue immediately in Local Mode.",
                        code = "PROVIDER_CONFIG"
                    )
                }

                is GetCredentialUnsupportedException -> GoogleSignInOutcome.Error(
                    message = "Credential Manager is unavailable on this OS build. Continue in Local Mode.",
                    code = "UNSUPPORTED"
                )

                is GoogleIdTokenParsingException -> GoogleSignInOutcome.Error(
                    message = "Received an unreadable Google ID token. Check SHA-1 fingerprint & Web Client ID in Firebase Console, or continue in Local Mode.",
                    code = "TOKEN_PARSE_ERROR"
                )

                is FirebaseAuthException -> GoogleSignInOutcome.Error(
                    message = "Firebase Auth rejected sign-in (${throwable.errorCode}). Verify SHA-1 fingerprint, Web Client ID, and Google provider in Firebase Console, or continue in Local Mode.",
                    code = throwable.errorCode
                )

                else -> {
                    val rawMsg = throwable.message.orEmpty()
                    when {
                        throwable is SecurityException && rawMsg.contains("Unknown calling package name", ignoreCase = true) -> {
                            GoogleSignInOutcome.Error(
                                message = "Google Play Services visibility error on Android 16 (Unknown calling package name). Confirm <package android:name=\"com.google.android.gms\" /> is declared and Play Services is up to date, or continue in Local Mode.",
                                code = "PLAY_SERVICES_VISIBILITY_ERROR"
                            )
                        }
                        rawMsg.contains("28444") ||
                            rawMsg.contains("Developer console is not set up correctly", ignoreCase = true) -> {
                            GoogleSignInOutcome.Error(
                                message = "Google Cloud Console mismatch (code 28444). Verify SHA-1 fingerprint, package '${BuildConfig.APPLICATION_ID}', and OAuth Web Client ID (client_type: 3) in Firebase Console, or continue in Local Mode.",
                                code = "DEV_CONSOLE_MISMATCH_28444"
                            )
                        }
                        rawMsg.contains("DEVELOPER_ERROR", ignoreCase = true) ||
                            rawMsg.contains(": 10", ignoreCase = true) ||
                            rawMsg.contains("code 10", ignoreCase = true) -> {
                            GoogleSignInOutcome.Error(
                                message = "Google Sign-In configuration mismatch (DEVELOPER_ERROR / code 10). Add this APK's SHA-1 fingerprint to Firebase Console and confirm the Web Client ID, or continue in Local Mode.",
                                code = "DEVELOPER_ERROR_10"
                            )
                        }
                        rawMsg.contains("TransactionTooLargeException", ignoreCase = true) -> {
                            GoogleSignInOutcome.Error(
                                message = "Android Credential Manager binder payload exceeded limit. Update Google Play Services and retry, or continue in Local Mode.",
                                code = "TRANSACTION_TOO_LARGE"
                            )
                        }
                        else -> {
                            GoogleSignInOutcome.Error(
                                message = rawMsg.ifBlank { "Google Sign-In could not complete." } +
                                    " You can retry or continue immediately in Local Mode.",
                                code = throwable::class.java.simpleName
                            )
                        }
                    }
                }
            }
        }
    }
}
