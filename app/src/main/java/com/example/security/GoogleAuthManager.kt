package com.example.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf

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
    data object Cancelled : GoogleSignInOutcome {
        const val USER_MESSAGE = "Sign-in canceled. You can try again or continue in Local Mode."
    }
    data class Error(
        val message: String,
        val code: String? = null
    ) : GoogleSignInOutcome
}

/**
 * Facade delegating Firebase readiness checks and Credential Manager sign-in
 * to [FirebaseAuthPreflight] and [GoogleAuthCoordinator].
 */
class GoogleAuthManager(
    private val appContext: Context,
    private val coordinator: GoogleAuthCoordinator = GoogleAuthCoordinator(appContext)
) {

    fun checkFirebaseReadiness(context: Context = appContext): FirebaseReadiness {
        return FirebaseAuthPreflight.checkStatus(context)
    }

    val currentUser: FirebaseUser?
        get() = coordinator.safeAuthOrNull(appContext)?.currentUser

    fun authStateFlow(): Flow<FirebaseUser?> {
        val firebaseAuth = coordinator.safeAuthOrNull(appContext) ?: return flowOf(null)
        return firebaseAuth.authStateFlow()
    }

    /**
     * Silent startup auto sign-in using GetGoogleIdOption (one credential option per request).
     */
    suspend fun attemptAutoSignIn(activityContext: Context): Boolean {
        return coordinator.attemptSilentAutoSignIn(activityContext)
    }

    /**
     * Interactive Google Sign-In delegating to [GoogleAuthCoordinator] with typed error mapping.
     */
    suspend fun signInInteractive(activityContext: Context): GoogleSignInOutcome {
        return coordinator.signInInteractive(activityContext)
    }

    /**
     * Fetches a fresh Firebase ID Token (RS256 JWT) for dual-auth Cloudflare Smart Gateway requests.
     */
    suspend fun getFreshFirebaseIdToken(forceRefresh: Boolean = false): String? {
        return coordinator.getFreshFirebaseIdToken(forceRefresh)
    }

    /**
     * Safe sign-out clearing Credential Manager state and Firebase Auth without deleting local Room DB data.
     */
    suspend fun signOut(activityContext: Context = appContext) {
        coordinator.signOut(activityContext)
    }
}
