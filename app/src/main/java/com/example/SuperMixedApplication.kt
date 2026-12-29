package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import com.example.crash.CrashGuard
import com.example.di.AppContainer
import com.example.diagnostics.ForensicErrorStore
import com.example.multimodal.image.BoundedBitmapDecoder
import com.example.security.FirebaseAuthPreflight

/**
 * Custom Application entry point installing [CrashGuard] and [ForensicErrorStore] before ANY
 * Firebase, Room, Keystore, WorkManager, or Compose initialization runs.
 */
class SuperMixedApplication : Application() {
    override fun onCreate() {
        CrashGuard.install(this)
        ForensicErrorStore.installUncaughtExceptionHandler(this)
        super.onCreate()
        FirebaseAuthPreflight.ensureFirebaseInitialized(this)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            BoundedBitmapDecoder.clearCache()
            AppContainer.getInitializedInstanceOrNull()?.releaseTransientMemory()
        }
    }
}
