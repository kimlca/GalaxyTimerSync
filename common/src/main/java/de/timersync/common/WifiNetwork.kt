package de.timersync.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.io.Closeable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Asks the system for a Wi-Fi network with internet access.
 *
 * On Wear OS, apps normally reach the internet through the phone's
 * Bluetooth proxy, which is slow for APK downloads. Requesting Wi-Fi makes
 * the watch bring up a saved Wi-Fi network if one is in range. Connections
 * opened through [Lease.network] use it; nothing else in the process is
 * rebound. Requires ACCESS_NETWORK_STATE and CHANGE_NETWORK_STATE.
 */
object WifiNetwork {
    class Lease internal constructor(
        val network: Network,
        private val connectivity: ConnectivityManager,
        private val callback: ConnectivityManager.NetworkCallback
    ) : Closeable {
        override fun close() {
            runCatching { connectivity.unregisterNetworkCallback(callback) }
        }
    }

    /**
     * Blocks for up to [timeoutMs] waiting for Wi-Fi. Returns `null` if none
     * became available (Wi-Fi off, no saved network in range, permission
     * missing); the caller then uses the default network. Never call this
     * on the main thread.
     */
    fun acquire(context: Context, timeoutMs: Long): Lease? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val available = CountDownLatch(1)
        var network: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(result: Network) {
                network = result
                available.countDown()
            }

            override fun onUnavailable() {
                available.countDown()
            }
        }
        try {
            connectivity.requestNetwork(request, callback)
        } catch (error: SecurityException) {
            return null
        }
        if (!available.await(timeoutMs, TimeUnit.MILLISECONDS) || network == null) {
            runCatching { connectivity.unregisterNetworkCallback(callback) }
            return null
        }
        return Lease(network!!, connectivity, callback)
    }
}
