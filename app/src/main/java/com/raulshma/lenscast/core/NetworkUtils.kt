package com.raulshma.lenscast.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    fun getLocalIpAddress(): String? {
        // Prefer IPv4 for legacy MJPEG/RTSP clients, fall back to IPv6 on v6-only networks.
        return getAllLocalIpAddresses().firstOrNull { !it.contains(':') }
            ?: getAllLocalIpAddresses().firstOrNull()
    }

    fun getAllLocalIpAddresses(): List<String> = collectLocalIpAddresses(includeLoopback = false)

    /**
     * Every address assigned to an up interface, loopback included — the
     * bind policy's assignment set (issue #44): a custom bind literal is
     * only offered to a socket when some interface actually holds it, and
     * `127.0.0.1`/`::1` live on the loopback interface this list otherwise
     * skips.
     */
    fun getAllLocalIpAddressesIncludingLoopback(): List<String> =
        collectLocalIpAddresses(includeLoopback = true)

    private fun collectLocalIpAddresses(includeLoopback: Boolean): List<String> {
        val out = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return out
            for (intf in interfaces) {
                try {
                    if (!intf.isUp || (!includeLoopback && intf.isLoopback)) continue
                } catch (_: Exception) {
                    continue
                }
                for (addr in intf.inetAddresses) {
                    if (!includeLoopback && addr.isLoopbackAddress) continue
                    val host = addr.hostAddress ?: continue
                    // Strip IPv6 zone id (e.g. %wlan0) for URL building.
                    out.add(host.substringBefore('%'))
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** Bracket IPv6 literals for URL building; IPv4/hostnames pass through. */
    fun formatHostForUrl(host: String): String =
        if (host.contains(':') && !host.startsWith("[")) "[$host]" else host

    fun getStreamingUrl(port: Int, ssl: Boolean = false): String? {
        val ip = getLocalIpAddress() ?: return null
        return "${if (ssl) "https" else "http"}://${formatHostForUrl(ip)}:$port/stream"
    }

    fun getAudioUrl(port: Int, ssl: Boolean = false): String? {
        val ip = getLocalIpAddress() ?: return null
        return "${if (ssl) "https" else "http"}://${formatHostForUrl(ip)}:$port/audio"
    }

    fun getSnapshotUrl(port: Int, ssl: Boolean = false): String? {
        val ip = getLocalIpAddress() ?: return null
        return "${if (ssl) "https" else "http"}://${formatHostForUrl(ip)}:$port/snapshot"
    }

    fun getHlsPlaylistUrl(port: Int, ssl: Boolean = false): String? {
        val ip = getLocalIpAddress() ?: return null
        return "${if (ssl) "https" else "http"}://${formatHostForUrl(ip)}:$port/hls/playlist.m3u8"
    }

    // Uploads follow the default route. An idle LAN alongside cellular is insufficient.
    fun activeLanNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return null
        val caps = cm.getNetworkCapabilities(network) ?: return null
        return network.takeIf {
            BackupTargetPolicy.allowsLanUpload(
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            )
        }
    }

    fun isWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    /** Local-network readiness for the dashboard banner (Android 16 LNP-aware). */
    sealed interface LocalNetworkState {
        data class Ready(val ip: String, val allIps: List<String>) : LocalNetworkState
        data object NoNetwork : LocalNetworkState
        data object PermissionBlocked : LocalNetworkState
    }

    fun localNetworkState(): LocalNetworkState {
        val all = getAllLocalIpAddresses()
        val primary = all.firstOrNull { !it.contains(':') } ?: all.firstOrNull()
        return if (primary != null) LocalNetworkState.Ready(primary, all) else LocalNetworkState.NoNetwork
    }
}
