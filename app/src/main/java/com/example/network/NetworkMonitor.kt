package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

enum class NetworkStatus(val label: String, val isOnline: Boolean) {
    ONLINE_WIFI("Online • Wi-Fi", true),
    ONLINE_CELLULAR("Online • Cellular", true),
    METERED("Online • Metered", true),
    OFFLINE("Offline Mode — History Available", false)
}

/**
 * Real-time Android connectivity observer backed by [ConnectivityManager.NetworkCallback].
 * Safely degrades on restricted OEM runtimes or unit tests without crashing cold start.
 */
class NetworkMonitor(
    context: Context? = null,
    initialStatus: NetworkStatus = NetworkStatus.ONLINE_WIFI
) {
    private val appContext = context?.applicationContext
    private val _status = MutableStateFlow(initialStatus)
    val status: StateFlow<NetworkStatus> = _status.asStateFlow()

    private val connectivityManager: ConnectivityManager? = runCatching {
        appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }.getOrNull()

    private var callbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNow()
        }

        override fun onLost(network: Network) {
            refreshNow()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            refreshNow()
        }

        override fun onUnavailable() {
            _status.value = NetworkStatus.OFFLINE
        }
    }

    init {
        val cm = connectivityManager
        if (cm != null) {
            refreshNow()
            runCatching {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                cm.registerNetworkCallback(request, networkCallback)
                callbackRegistered = true
            }
        }
    }

    fun refreshNow(): NetworkStatus {
        val cm = connectivityManager ?: return _status.value
        val computed = runCatching {
            val active = cm.activeNetwork ?: return@runCatching NetworkStatus.OFFLINE
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching NetworkStatus.OFFLINE
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!hasInternet) return@runCatching NetworkStatus.OFFLINE
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                        NetworkStatus.ONLINE_WIFI
                    } else {
                        NetworkStatus.METERED
                    }
                }
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
                        NetworkStatus.ONLINE_CELLULAR
                    } else {
                        NetworkStatus.METERED
                    }
                }
                else -> NetworkStatus.ONLINE_WIFI
            }
        }.getOrDefault(NetworkStatus.OFFLINE)
        _status.value = computed
        return computed
    }

    fun isCurrentlyOnline(): Boolean = _status.value.isOnline

    fun setOverrideStatusForTesting(newStatus: NetworkStatus) {
        _status.value = newStatus
    }

    fun unregister() {
        if (callbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
            callbackRegistered = false
        }
    }

    companion object {
        /**
         * Bounded exponential backoff (max 2 retries) for transient DNS/socket blips.
         * Strictly preserves coroutine cancellation (`PowerStop`).
         */
        suspend fun <T> withTransientRetry(
            maxRetries: Int = 2,
            initialDelayMs: Long = 350L,
            block: suspend (attempt: Int) -> T
        ): T {
            var lastError: Throwable? = null
            var delayMs = initialDelayMs
            val attempts = maxRetries.coerceIn(0, 2) + 1
            for (attempt in 0 until attempts) {
                try {
                    return block(attempt)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    val isTransient = e is UnknownHostException ||
                        e is SocketTimeoutException ||
                        e is IOException
                    lastError = e
                    if (!isTransient || attempt == attempts - 1) throw e
                    delay(delayMs)
                    delayMs *= 2L
                }
            }
            throw lastError ?: IOException("Network request failed after retries.")
        }
    }
}
