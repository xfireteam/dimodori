package com.jellycine.data.network

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.security.MessageDigest

/**
 * Networks the user explicitly confirmed for the local (plain HTTP) server addresses.
 * Android only reveals a Wi-Fi name with the location permission, which the app does not
 * request: a Wi-Fi confirmation therefore lasts while that same connection stays up and the
 * app keeps running. Wired televisions are remembered by their router and DNS data.
 * A private address range is never enough.
 */
object TrustedNetworks {
    private const val PREFS = "trusted_networks_v1"
    private const val KEY = "networks"

    /** Android issues a new Network object for every new connection. */
    @Volatile private var confirmedWifi: Network? = null

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun trusted(context: Context): Set<String> =
        prefs(context).getStringSet(KEY, emptySet()).orEmpty()

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The connected Wi-Fi (no identity) or wired television network (with identity). */
    private fun current(context: Context): Pair<Network, String?>? = runCatching {
        val app = context.applicationContext
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork ?: return null
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return null
        // A VPN hides which physical network is underneath.
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
        when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> network to null
            // Accepted only on televisions, which stay at home.
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) && isTelevision(app) -> {
                val link = connectivity.getLinkProperties(network) ?: return null
                val gateways = link.routes.filter { it.isDefaultRoute }
                    .mapNotNull { it.gateway?.hostAddress }.sorted()
                val dns = link.dnsServers.mapNotNull { it.hostAddress }.sorted()
                network to hash("ethernet|$gateways|$dns|${link.domains.orEmpty()}")
            }
            else -> null
        }
    }.getOrNull()

    private fun isTelevision(app: Context): Boolean =
        (app.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType ==
            Configuration.UI_MODE_TYPE_TELEVISION

    fun isCurrentTrusted(context: Context): Boolean {
        val (network, identity) = current(context) ?: return false
        return if (identity == null) network == confirmedWifi else identity in trusted(context)
    }

    /** False when the current network cannot be used for local addresses (mobile data, VPN). */
    fun trustCurrent(context: Context): Boolean {
        val (network, identity) = current(context) ?: return false
        if (identity == null) confirmedWifi = network
        else prefs(context).edit().putStringSet(KEY, trusted(context) + identity).apply()
        ServerConnectionManager.get(context).invalidate()
        return true
    }

    fun forgetAll(context: Context) {
        prefs(context).edit().remove(KEY).apply()
        confirmedWifi = null
        ServerConnectionManager.get(context).invalidate()
    }
}
