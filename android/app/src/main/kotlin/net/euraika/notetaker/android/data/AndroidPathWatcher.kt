package net.euraika.notetaker.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import net.euraika.notetaker.kit.sync.PathWatcher

/**
 * "The phone joined or switched networks" for the engine (PathWatcher in the iPhone kit), from ConnectivityManager.
 * Watches Wi-Fi and Ethernet, the only networks a computer on the same LAN can be reached over. The callback comes on
 * a ConnectivityManager thread; the engine moves it onto its own.
 */
class AndroidPathWatcher(context: Context) : PathWatcher {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    override fun start(changed: () -> Unit) {
        stop()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            // registering reports the network already up: that one is not a change (a harmless extra one at worst)
            private var known: Network? = connectivity?.activeNetwork

            override fun onAvailable(network: Network) {
                if (network == known) return
                known = network
                changed()
            }

            override fun onLost(network: Network) {
                if (network == known) known = null
            }
        }
        callback = cb
        try {
            connectivity?.registerNetworkCallback(request, cb)
        } catch (_: RuntimeException) {
            // too many callbacks or no permission: the engine still retries on its own backoff
            callback = null
        }
    }

    override fun stop() {
        val cb = callback ?: return
        callback = null
        try { connectivity?.unregisterNetworkCallback(cb) } catch (_: IllegalArgumentException) {}
    }
}
