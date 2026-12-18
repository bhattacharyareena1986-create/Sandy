package com.example.security

import android.os.Build
import com.example.BuildConfig

data class PreviewUserSession(
    val uid: String = PREVIEW_LOCAL_UID,
    val displayName: String = PREVIEW_DISPLAY_NAME,
    val email: String = PREVIEW_EMAIL,
    val isPreviewSession: Boolean = true
) {
    companion object {
        const val PREVIEW_LOCAL_UID = "preview-local-user"
        const val PREVIEW_DISPLAY_NAME = "Preview Mode"
        const val PREVIEW_EMAIL = "preview@local.dev"
    }
}

/**
 * Deterministic runtime detector differentiating Google AI Studio Streaming Android Emulator
 * preview builds from real physical Android device / release APK builds.
 */
object PreviewRuntimeEnvironment {

    fun isRunningOnAndroidEmulator(
        fingerprint: String = Build.FINGERPRINT.orEmpty(),
        model: String = Build.MODEL.orEmpty(),
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
        device: String = Build.DEVICE.orEmpty(),
        hardware: String = Build.HARDWARE.orEmpty(),
        product: String = Build.PRODUCT.orEmpty()
    ): Boolean {
        val fp = fingerprint.lowercase()
        // Never misclassify JVM Robolectric test runner as live Android Studio Preview unless explicitly passed
        if (fp == "robolectric") return false

        val mdl = model.lowercase()
        val mfg = manufacturer.lowercase()
        val brd = brand.lowercase()
        val dev = device.lowercase()
        val hw = hardware.lowercase()
        val prod = product.lowercase()

        return fp.startsWith("generic") ||
            fp.startsWith("unknown") ||
            "emulator" in fp ||
            "sdk_gphone" in fp ||
            "vbox" in fp ||
            "google_sdk" in mdl ||
            "emulator" in mdl ||
            "android sdk built for" in mdl ||
            "sdk_gphone" in mdl ||
            "genymotion" in mfg ||
            (brd.startsWith("generic") && dev.startsWith("generic")) ||
            "goldfish" in hw ||
            "ranchu" in hw ||
            "vbox86" in hw ||
            prod in setOf("sdk", "google_sdk", "sdk_x86", "vbox86p", "emulator", "simulator") ||
            "sdk_gphone" in prod ||
            "emulator" in prod
    }

    fun isNativeAndroidRuntime(
        fingerprint: String = Build.FINGERPRINT.orEmpty(),
        model: String = Build.MODEL.orEmpty(),
        manufacturer: String = Build.MANUFACTURER.orEmpty(),
        brand: String = Build.BRAND.orEmpty(),
        device: String = Build.DEVICE.orEmpty(),
        hardware: String = Build.HARDWARE.orEmpty(),
        product: String = Build.PRODUCT.orEmpty()
    ): Boolean = !isRunningOnAndroidEmulator(
        fingerprint = fingerprint,
        model = model,
        manufacturer = manufacturer,
        brand = brand,
        device = device,
        hardware = hardware,
        product = product
    )

    /**
     * Bypasses Google Sign-In ONLY when running inside a debug Android Emulator Preview build.
     * Real physical Android devices and release APK builds always enforce real Google Sign-In.
     */
    fun shouldBypassGoogleAuthInPreview(
        isEmulator: Boolean = isRunningOnAndroidEmulator(),
        isDebugBuild: Boolean = BuildConfig.DEBUG
    ): Boolean = isEmulator && isDebugBuild
}
