package com.jellycine.data.network

import android.Manifest
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.security.MessageDigest

/**
 * Networks the user explicitly trusted for the local (plain HTTP) server addresses.
 * Wi-Fi is identified by its name and access point, which Android only reveals with the
 * location permission. A private address range is never enough.
 */
object TrustedNetworks {
    private const val PREFS = "trusted_networks_v1"
    private const val KEY = "networks"

    /** Verdict for the connected network, kept while Android hides its name (background). */
    @Volatile private var lastVerdict: Pair<Network, Boolean>? = null

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun trusted(context: Context): Set<String> =
        prefs(context).getStringSet(KEY, emptySet()).orEmpty()

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun current(context: Context): Pair<Network, String?>? = runCatching {
        val app = context.applicationContext
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        // A VPN hides which physical network is underneath.
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        val identity = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> wifiIdentity(app)
            // Wired connections have no name. Accepted only on televisions, which stay at home.
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) && isTelevision(app) ->
                connectivity.getLinkProperties(network)?.let { link ->
                    val gateways = link.routes.filter { it.isDefaultRoute }
                        .mapNotNull { it.gateway?.hostAddress }.sorted()
                    val dns = link.dnsServers.mapNotNull { it.hostAddress }.sorted()
                    "ethernet|$gateways|$dns|${link.domains.orEmpty()}"
                }
            else -> return null
        }
        network to identity?.let(::hash)
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun wifiIdentity(app: Context): String? {
        if (!hasPermission(app)) return null
        val info = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo
            ?: return null
        val name = info.ssid?.takeIf { it.isNotBlank() && !it.contains("unknown ssid") } ?: return null
        val accessPoint = info.bssid?.takeIf { it.isNotBlank() && it != "02:00:00:00:00:00" }
            ?: return null
        return "wifi|$name|${accessPoint.lowercase()}"
    }

    private fun isTelevision(app: Context): Boolean =
        (app.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION

    fun isCurrentTrusted(context: Context): Boolean {
        val (network, identity) = current(context) ?: return false
        if (identity == null) {
            return hasPermission(context) && lastVerdict?.let { it.first == network && it.second } == true
        }
        return (identity in trusted(context)).also { lastVerdict = network to it }
    }

    /** False when the network cannot be identified (permission or location turned off). */
    fun trustCurrent(context: Context): Boolean {
        val identity = current(context)?.second ?: return false
        prefs(context).edit().putStringSet(KEY, trusted(context) + identity).apply()
        ServerConnectionManager.get(context).invalidate()
        return true
    }

    fun forgetAll(context: Context) {
        prefs(context).edit().remove(KEY).apply()
        lastVerdict = null
        ServerConnectionManager.get(context).invalidate()
    }
}
