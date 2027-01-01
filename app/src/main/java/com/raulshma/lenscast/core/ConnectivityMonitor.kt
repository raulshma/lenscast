package com.raulshma.lenscast.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Tracks each LAN independently, keeping Wi-Fi automation specific to Wi-Fi. Registers one network callback
 * and exposes the live state as a flow — callers observe instead of taking
 * one-shot snapshots that go stale.
 */
class ConnectivityMonitor(private val context: Context) {

    private val _isWifiConnected = MutableStateFlow(NetworkUtils.isWifiConnected(context))
    val isWifiConnected: StateFlow<Boolean> = _isWifiConnected.asStateFlow()
    private val _isLanConnected = MutableStateFlow(NetworkUtils.activeLanNetwork(context) != null)
    val isLanConnected: StateFlow<Boolean> = _isLanConnected.asStateFlow()

    private var registered = false

    fun start() {
        if (registered) return
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                // Callbacks run serially. One interface going away must not clear the other.
                private val networks = mutableMapOf<Network, Boolean>()

                override fun onAvailable(network: Network) {
                    _isLanConnected.value = true
                    // Android 6/7 may not send an initial capabilities callback.
                    if (android.os.Build.VERSION.SDK_INT < 26) {
                        cm.getNetworkCapabilities(network)?.let { onCapabilitiesChanged(network, it) }
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    networks[network] = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    publish()
                }

                override fun onLost(network: Network) {
                    networks.remove(network)
                    publish()
                }

                private fun publish() {
                    _isWifiConnected.value = networks.containsValue(true)
                    _isLanConnected.value = networks.isNotEmpty()
                }
            })
            registered = true
            Log.d(TAG, "Connectivity monitoring started (wifi=${_isWifiConnected.value})")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register connectivity callback", e)
        }
    }

    companion object {
        private const val TAG = "ConnectivityMonitor"
    }
}
