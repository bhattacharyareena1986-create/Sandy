package com.example.security

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp

private const val TAG = "AppCheckInit"

/**
 * Configures Firebase App Check before Compose UI, ViewModels, or any Firebase call.
 * Delegates provider installation to variant-specific [AppCheckProviderInstaller] so main and
 * release source sets contain zero debug provider imports or references.
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        val firebaseApp = FirebaseApp.getApps(context).firstOrNull()
            ?: FirebaseApp.initializeApp(context)
        if (firebaseApp == null) {
            Log.i(TAG, "Firebase config absent; skipping App Check (Local Mode active).")
            return
        }
        AppCheckProviderInstaller.install(context, firebaseApp, intent)
    } catch (e: Throwable) {
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}
