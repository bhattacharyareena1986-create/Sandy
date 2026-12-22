package com.example.security

/**
 * First-class session mode supporting zero-cloud Local-First operation
 * alongside optional Google + Firebase Cloud Sync.
 */
enum class AuthMode(val label: String) {
    LOCAL_OFFLINE("Local Mode ($0.00 Offline)"),
    GOOGLE_FIREBASE("Google Cloud Sync")
}

data class LocalUserSession(
    val userId: String = "",
    val displayName: String = DEFAULT_LOCAL_DISPLAY_NAME,
    val email: String = DEFAULT_LOCAL_EMAIL,
    val authMode: AuthMode? = null,
    val photoUrl: String? = null
) {
    val isLocalActive: Boolean
        get() = authMode == AuthMode.LOCAL_OFFLINE && userId.isNotBlank()

    companion object {
        const val DEFAULT_LOCAL_DISPLAY_NAME = "Local User"
        const val DEFAULT_LOCAL_EMAIL = "local@device.offline"
        const val LOCAL_UID_PREFIX = "local_"
    }
}
