package com.example

import android.app.Application
import com.example.crash.CrashGuard
import com.example.diagnostics.ForensicErrorStore

/**
 * Custom Application entry point installing [CrashGuard] and [ForensicErrorStore] before ANY
 * Firebase, Room, Keystore, WorkManager, or Compose initialization runs.
 */
class SuperMixedApplication : Application() {
    override fun onCreate() {
        CrashGuard.install(this)
        ForensicErrorStore.installUncaughtExceptionHandler(this)
        super.onCreate()
    }
}
