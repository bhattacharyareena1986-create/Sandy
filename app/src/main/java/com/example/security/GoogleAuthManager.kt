package com.example.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.example.R
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private const val AUTH_TAG = "GoogleAuthManager"

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

sealed interface GoogleSignInOutcome {
    data class Success(val user: FirebaseUser) : GoogleSignInOutcome
    data object Cancelled : GoogleSignInOutcome
    data class Error(val message: String) : GoogleSignInOutcome
}

class GoogleAuthManager(private val appContext: Context) {

    private fun safeAuthOrNull(): FirebaseAuth? = runCatching {
        Firebase.auth
    }.onFailure { err ->
        Log.e(AUTH_TAG, "FirebaseAuth unavailable on this runtime", err)
    }.getOrNull()

    val currentUser: FirebaseUser? get() = safeAuthOrNull()?.currentUser

    fun authStateFlow(): Flow<FirebaseUser?> {
        val firebaseAuth = safeAuthOrNull() ?: return kotlinx.coroutines.flow.flowOf(null)
        return firebaseAuth.authStateFlow()
    }

    private fun resolveDefaultWebClientId(context: Context): String? {
        return runCatching {
            val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
            if (resId != 0) {
                context.getString(resId)
            } else {
                null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    /**
     * Silent startup auto sign-in using GetGoogleIdOption (one credential option per request).
     */
    suspend fun attemptAutoSignIn(activityContext: Context): Boolean {
        val firebaseAuth = safeAuthOrNull() ?: return false
        if (firebaseAuth.currentUser != null) return true
        val activity = activityContext.findActivity() ?: return false
        val clientId = resolveDefaultWebClientId(activityContext) ?: return false

        return try {
            val credentialManager = CredentialManager.create(activityContext)
            val googleIdOption = GetGoogleIdOption.Builder()
                .setFilterByAuthorizedAccounts(true)
                .setServerClientId(clientId)
                .setAutoSelectEnabled(true)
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
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(AUTH_TAG, "Silent auto sign-in skipped: ${t.message}")
            false
        }
    }

    /**
     * Interactive Google Sign-In using GetSignInWithGoogleOption (one credential option per request)
     * and ContextWrapper.findActivity() unwrapping.
     */
    suspend fun signInInteractive(activityContext: Context): GoogleSignInOutcome {
        val firebaseAuth = safeAuthOrNull()
            ?: return GoogleSignInOutcome.Error("Firebase Authentication is unavailable on this device.")
        val activity = activityContext.findActivity()
            ?: return GoogleSignInOutcome.Error("Unable to launch Google Sign-In without an Activity context.")

        val clientId = resolveDefaultWebClientId(activityContext)
            ?: return GoogleSignInOutcome.Error("Google Sign-In configuration missing: default_web_client_id not found.")
        if (clientId.isBlank()) {
            return GoogleSignInOutcome.Error("Google Sign-In Web Client ID is empty.")
        }

        return try {
            val credentialManager = CredentialManager.create(activityContext)
            val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
            val request = GetCredentialRequest.Builder()
                .addCredentialOption(signInOption)
                .build()
            val credential = credentialManager.getCredential(activity, request).credential
            if (credential is CustomCredential && credential.type == TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val idToken = GoogleIdTokenCredential.createFrom(credential.data).idToken
                val authResult = firebaseAuth.signInWithCredential(GoogleAuthProvider.getCredential(idToken, null)).await()
                val user = authResult.user
                    ?: return GoogleSignInOutcome.Error("Google Sign-In succeeded but Firebase user was null.")
                GoogleSignInOutcome.Success(user)
            } else {
                GoogleSignInOutcome.Error("Unexpected credential type returned by Credential Manager.")
            }
        } catch (e: GetCredentialCancellationException) {
            Log.w(AUTH_TAG, "Google Sign-In flow cancelled or dismissed: ${e.message}", e)
            GoogleSignInOutcome.Cancelled
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(AUTH_TAG, "Google Sign-In failed", t)
            GoogleSignInOutcome.Error(t.localizedMessage ?: "Google Sign-In failed.")
        }
    }

    /**
     * Safe sign-out wrapped in NonCancellable to clear Credential Manager state before Firebase signOut.
     */
    suspend fun signOut(activityContext: Context = appContext) {
        withContext(NonCancellable) {
            try {
                CredentialManager.create(activityContext).clearCredentialState(ClearCredentialStateRequest())
            } catch (t: Throwable) {
                Log.w(AUTH_TAG, "Failed to clear credential state: ${t.message}")
            } finally {
                runCatching { safeAuthOrNull()?.signOut() }
            }
        }
    }
}
