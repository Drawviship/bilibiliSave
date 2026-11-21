package app.bilibilisave.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live connectivity state.
 *
 * Screens subscribe to [online] and retry whatever failed while offline — no "kill the app and
 * reopen" needed when the network comes back. Uses `registerDefaultNetworkCallback`, which fires
 * on every default-network change including Wi-Fi ↔ cellular handover.
 */
object NetworkMonitor {

    private const val TAG = "NetworkMonitor"

    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    @Volatile
    private var registered = false

    fun init(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val app = context.applicationContext
            _online.value = probe(app)
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
            runCatching {
                cm.registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            _online.value = true
                            Log.i(TAG, "network available")
                        }

                        override fun onLost(network: Network) {
                            _online.value = false
                            Log.i(TAG, "network lost")
                        }

                        override fun onCapabilitiesChanged(
                            network: Network,
                            caps: NetworkCapabilities,
                        ) {
                            val hasInternet =
                                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            if (hasInternet != _online.value) {
                                _online.value = hasInternet
                                Log.i(TAG, "capabilities changed, online=$hasInternet")
                            }
                        }
                    },
                )
                registered = true
            }.onFailure { Log.w(TAG, "callback registration failed", it) }
        }
    }

    /** Synchronous snapshot, for one-off decisions outside composition. */
    fun isOnlineNow(context: Context): Boolean = probe(context.applicationContext)

    private fun probe(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
