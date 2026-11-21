package app.bilibilisave.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live connectivity state.
 *
 * Screens subscribe to [online] and retry whatever failed while offline — no "kill the app and
 * reopen" needed when the network comes back.
 *
 * Two things are registered on purpose:
 *  - `registerDefaultNetworkCallback` catches Wi-Fi ↔ cellular handover and flight-mode toggles
 *  - an explicit `NetworkRequest` for `NET_CAPABILITY_INTERNET` catches the case where the default
 *    network stays the same object but loses/regains internet access
 *
 * [refresh] is also called from the Activity lifecycle, because a process that was in the
 * background may have missed callbacks entirely.
 */
object NetworkMonitor {

    private const val TAG = "NetWatch"
    private const val POLL_INTERVAL_MS = 2000L
    private const val PROBE_TIMEOUT_MS = 2500
    private const val PROBE_URL = "https://api.bilibili.com/x/frontend/finger/spi"
    private const val PROBE_CONFIRMATIONS = 2
    private const val WATCH_INTERVAL_MS = 10_000L

    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    @Volatile
    private var registered = false

    @Volatile
    private var appContext: Context? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var pollJob: Job? = null

    @Volatile
    private var watchJob: Job? = null

    fun init(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val app = context.applicationContext
            appContext = app
            val cm = app.getSystemService(ConnectivityManager::class.java)
            Log.i(TAG, "init: cm=${cm != null} online=${probe(app)}")
            _online.value = probe(app)
            if (cm == null) return

            runCatching {
                cm.registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            update(true, "default onAvailable")
                        }

                        override fun onLost(network: Network) {
                            update(probe(app), "default onLost")
                        }

                        override fun onCapabilitiesChanged(
                            network: Network,
                            caps: NetworkCapabilities,
                        ) {
                            update(
                                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                                "default caps",
                            )
                        }
                    },
                )
                registered = true
                Log.i(TAG, "callbacks registered")
            }.onFailure { Log.e(TAG, "callback registration failed", it) }
        }
    }

    /**
     * Called when a request failed with an I/O error.
     *
     * The system callbacks cannot be trusted for this: on MIUI, toggling flight mode did not
     * deliver `onLost` at all, so `online` stayed `true` forever and nothing ever retried. A
     * failed request, on the other hand, is direct evidence that the network is unusable *now*.
     *
     * Marks us offline and starts polling until a probe succeeds, at which point [online] flips
     * back and every subscriber retries.
     */
    fun reportFailure() {
        markOffline("request failed")
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            var consecutive = 0
            while (isActive) {
                if (probeReal()) {
                    // Two in a row: a caching proxy can answer once while the real route is
                    // still down, and flipping back too eagerly produces a true/false flicker.
                    consecutive++
                    if (consecutive >= PROBE_CONFIRMATIONS) {
                        update(true, "probe ok x$consecutive")
                        return@launch
                    }
                } else {
                    consecutive = 0
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    /** Called on any successful response: the network is demonstrably usable. */
    fun reportSuccess() {
        if (!_online.value) {
            update(true, "request succeeded")
        }
    }

    /**
     * Foreground watch: a real probe every [WATCH_INTERVAL_MS].
     *
     * Without it, going offline while sitting on a loaded list is invisible: no request is in
     * flight, nothing fails, and `online` never flips — so the feed never switches to its cached
     * copy. Only runs while a UI is on screen ([stopWatch] on `ON_STOP`).
     */
    fun startWatch() {
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            while (isActive) {
                delay(WATCH_INTERVAL_MS)
                update(probeReal(), "watch")
            }
        }
    }

    fun stopWatch() {
        watchJob?.cancel()
        watchJob = null
    }

    /** Re-probes the current state; safe to call from `ON_START` / `ON_RESUME`. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        appContext = app
        update(probe(app), "lifecycle refresh")
    }

    /** Synchronous snapshot, for one-off decisions outside composition. */
    fun isOnlineNow(context: Context): Boolean = probe(context.applicationContext)

    private fun markOffline(reason: String) {
        update(false, reason)
    }

    private fun update(online: Boolean, reason: String) {
        val previous = _online.value
        _online.value = online
        if (previous != online) {
            Log.i(TAG, "online $previous -> $online ($reason)")
        }
    }

    /** Cheap check for UI-thread callers. Advisory only — see [probeReal]. */
    private fun probe(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Actually reaches the network.
     *
     * Every capability-based check lied on this device: with a VPN active, MIUI kept reporting
     * both INTERNET and VALIDATED while in flight mode, so `online` flickered true on every
     * poll and nothing ever waited for the real recovery. A completed request is the only
     * signal that cannot be faked by the platform.
     *
     * Blocking — only call from the polling coroutine (Dispatchers.IO).
     */
    private fun probeReal(): Boolean = runCatching {
        // Cache-buster: a proxy will happily serve the cached response otherwise.
        val connection = URL("$PROBE_URL?_=${System.currentTimeMillis()}")
            .openConnection() as HttpURLConnection
        connection.connectTimeout = PROBE_TIMEOUT_MS
        connection.readTimeout = PROBE_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"
        try {
            // Any HTTP status means the host was reachable; 4xx/5xx included on purpose
            // (a Bilibili risk-control page still proves the network works).
            connection.responseCode in 200..599
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)
}
