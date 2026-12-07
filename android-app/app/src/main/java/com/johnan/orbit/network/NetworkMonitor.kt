package com.johnan.orbit.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Emits events when network connectivity becomes available after loss or switches interfaces.
 */
interface NetworkMonitor {
    val networkAvailableEvents: Flow<Unit>

    fun stop()
}

/**
 * [NetworkMonitor] backed by Android's [ConnectivityManager.registerDefaultNetworkCallback].
 */
class AndroidNetworkMonitor(
    context: Context,
) : NetworkMonitor {
    private val appContext = context.applicationContext ?: context
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _networkAvailableEvents =
        MutableSharedFlow<Unit>(
            extraBufferCapacity = 1,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    override val networkAvailableEvents: Flow<Unit> = _networkAvailableEvents.asSharedFlow()

    private val lock = Any()
    private var activeNetwork: Network? = null
    private var lostNetwork = false

    // Skip the initial synchronous-style onAvailable when already online at registration.
    private var initialEventConsumed: Boolean =
        try {
            connectivityManager?.activeNetwork == null
        } catch (_: RuntimeException) {
            true
        }

    private val registered = AtomicBoolean(false)

    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val shouldEmit =
                    synchronized(lock) {
                        val isFirstInitial = !initialEventConsumed
                        initialEventConsumed = true
                        val switchedOrRecovered =
                            lostNetwork ||
                                (activeNetwork != null && activeNetwork != network) ||
                                (activeNetwork == null && !isFirstInitial)
                        activeNetwork = network
                        lostNetwork = false
                        !isFirstInitial && switchedOrRecovered
                    }
                if (shouldEmit) {
                    _networkAvailableEvents.tryEmit(Unit)
                }
            }

            override fun onLost(network: Network) {
                synchronized(lock) {
                    if (activeNetwork == network) {
                        activeNetwork = null
                        lostNetwork = true
                    }
                }
            }
        }

    init {
        val manager = connectivityManager
        if (manager != null) {
            try {
                manager.registerDefaultNetworkCallback(callback)
                registered.set(true)
            } catch (_: SecurityException) {
            } catch (_: RuntimeException) {
            }
        }
    }

    override fun stop() {
        if (registered.compareAndSet(true, false)) {
            try {
                connectivityManager?.unregisterNetworkCallback(callback)
            } catch (_: IllegalArgumentException) {
            } catch (_: RuntimeException) {
            }
        }
    }
}
