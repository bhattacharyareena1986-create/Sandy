package com.example

import android.app.Application
import com.example.crash.CrashGuard

/**
 * Custom Application entry point installing [CrashGuard] before ANY Firebase, Room, Keystore,
 * WorkManager, or Compose initialization runs.
 */
class SuperMixedApplication : Application() {
    override fun onCreate() {
        CrashGuard.install(this)
        super.onCreate()
    }
}
