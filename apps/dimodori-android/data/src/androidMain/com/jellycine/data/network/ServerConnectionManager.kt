package com.jellycine.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.jellycine.data.security.AuthSessionIds
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class ConnectionBinding(val accountKey: String, val baseUrl: String)

/** Safe to show on screen: no URL path, query, token or account data. */
data class ConnectionDiagnostic(
    val connected: Boolean,
    val local: Boolean?,
    val protocol: String?,
    val port: Int?,
    val latencyMs: Long?,
    val certificate: String,
    val lastError: String?
)

/**
 * One logical session, multiple verified transports. Never stores or probes with tokens.
 * Legacy accounts are pinned on their original endpoint before any alternate is trusted.
 */
class ServerConnectionManager private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("server_routes_v1", Context.MODE_PRIVATE)
    private val epoch = AtomicLong()
    private val revisionFlow = MutableStateFlow(0L)
    val revisions = revisionFlow.asStateFlow()
    private data class Cached(val url: String?, val epoch: Long, val until: Long)
    private val cache = ConcurrentHashMap<String, Cached>()
    private val locks = ConcurrentHashMap<String, Any>()
    @Volatile private var networkFingerprint: String? = null
    private val lastErrors = ConcurrentHashMap<String, String>()
    private val certificateProblems = ConcurrentHashMap<String, Boolean>()
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = invalidate()
        override fun onLost(network: Network) = invalidate()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            // Transport/network changes matter even when both networks have Internet.
            val fingerprint = "$network|${capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)}|" +
                "${capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)}|" +
                "${capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)}|" +
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (fingerprint != networkFingerprint) {
                networkFingerprint = fingerprint
                invalidate()
            }
        }
    }

    init {
        runCatching {
            (app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager)
                .registerDefaultNetworkCallback(callback)
        }
    }

    private fun invalidate() {
        revisionFlow.value = epoch.incrementAndGet()
        ServerProbe.evictConnections()
    }

    private fun key(account: String): String = MessageDigest.getInstance("SHA-256")
        .digest(account.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Only call with the ServerId returned by a successful authentication. */
    fun rememberAuthenticated(
        logicalUrl: String,
        userId: String,
        serverId: String,
        serverType: ServerType,
        advertisedUrls: List<String> = emptyList()
    ) {
        if (serverId.isBlank() || serverType == ServerType.UNKNOWN) return
        val base = routeBase(logicalUrl) ?: return
        val account = AuthSessionIds.buildServerId(logicalUrl, userId)
        synchronized(locks.getOrPut(account) { Any() }) {
            val previous = prefs.getString(key(account), null)?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }?.takeIf { it.optString("id") == serverId && it.optString("type") == serverType.name }
            val previousRoutes = previous?.optJSONArray("routes")
            val retained = previousRoutes?.let { array ->
                (0 until array.length()).map { array.optString(it) }
            }.orEmpty()
            prefs.edit().putString(key(account), JSONObject()
                .put("id", serverId).put("type", serverType.name)
                .put("name", previous?.optString("name").orEmpty())
                .put("https", previous?.optBoolean("https") == true || base.startsWith("https://"))
                .put("logical", base).put("routes", JSONArray(
                    accountRoutes(base, retained + advertisedUrls).take(12)
                ))
                .toString()).apply()
            cache.remove(account)
        }
        invalidate()
    }

    private fun profile(account: String): JSONObject? = prefs.getString(key(account), null)
        ?.let { runCatching { JSONObject(it) }.getOrNull() }

    /** Every address this account may use, including the last verified one. */
    private fun approvedRoutes(logical: String, profile: JSONObject?): List<String> {
        val stored = profile?.optJSONArray("routes")
        val learned = if (stored == null) emptyList() else
            (0 until stored.length()).mapNotNull { routeBase(stored.optString(it)) }
        val effective = profile?.optString("effective").orEmpty().let(::routeBase)
        return (accountRoutes(logical, learned + listOfNotNull(effective),
            profile?.optBoolean("https") == true) + listOfNotNull(effective)).distinct()
    }

    /** Skips LAN probes on mobile data or an unrelated subnet; identity is still checked. */
    private fun canReachLan(url: String): Boolean = runCatching {
        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return true
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return false
        val target = InetAddress.getByName(URI(url).host).address
        val addresses = connectivity.getLinkProperties(network)?.linkAddresses ?: return true
        addresses.any { link ->
            val own = link.address.address
            own.size == target.size && (0 until link.prefixLength).all { bit ->
                val mask = 0x80 shr (bit % 8)
                (own[bit / 8].toInt() and mask) == (target[bit / 8].toInt() and mask)
            }
        }
    }.getOrDefault(true)

    /** Probes in priority order within one overall time budget. */
    private fun probeWithin(account: String): (String) -> RouteProof? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
        val unreachable = mutableSetOf<String>()
        return probe@{ base ->
            val root = base.removeSuffix("/emby")
            if (System.nanoTime() > deadline || root in unreachable) return@probe null
            val result = ServerProbe.probe(base)
            if (result.problem == ProbeProblem.CERTIFICATE) certificateProblems[account] = true
            result.message?.let { lastErrors[account] = it }
            if (result.problem != null && result.problem != ProbeProblem.HTTP &&
                result.problem != ProbeProblem.NOT_MEDIA_SERVER) unreachable.add(root)
            result.proof
        }
    }

    suspend fun resolve(
        logicalUrl: String,
        userId: String,
        type: ServerType?,
        force: Boolean = false
    ): ConnectionBinding = withContext(Dispatchers.IO) {
        val result = resolveBlocking(logicalUrl, userId, type, force)
        currentCoroutineContext().ensureActive()
        result
    }

    fun resolveBlocking(
        logicalUrl: String,
        userId: String,
        type: ServerType?,
        force: Boolean = false
    ): ConnectionBinding {
        val logical = routeBase(logicalUrl) ?: throw IOException("Dirección de servidor no válida.")
        val account = AuthSessionIds.buildServerId(logicalUrl, userId)
        synchronized(locks.getOrPut(account) { Any() }) {
            val now = System.nanoTime() / 1_000_000L
            val generation = epoch.get()
            val previous = cache[account]
            if (!force && previous != null && previous.epoch == generation && now < previous.until) {
                return ConnectionBinding(account, previous.url ?: throw IOException("Servidor temporalmente inaccesible."))
            }
            var profile = profile(account)
            val probe = probeWithin(account)
            if (profile == null) {
                // No guessing a manual account's identity from a username or server name.
                val original = discoveryCandidates(logical).firstNotNullOfOrNull(probe)
                if (original != null && (type == null || type.name == original.serverType)) {
                    rememberAuthenticated(logicalUrl, userId, original.serverId,
                        ServerType.valueOf(original.serverType), original.advertisedUrls)
                    profile = profile(account)
                }
            }
            val expectedId = profile?.optString("id").orEmpty()
            val expectedType = profile?.optString("type").orEmpty()
            val approved = approvedRoutes(logical, profile)
            // Priority order, never "last used first": returning home must pick the LAN again.
            val ordered = approved.filter { route ->
                !isLocalRoute(route) || route.removeSuffix("/emby") == logical.removeSuffix("/emby") ||
                    canReachLan(route)
            }
            val verifiedOnNetwork = epoch.get()
            val selected = selectVerifiedRoute(ordered, expectedId, expectedType,
                profile?.optString("name").orEmpty(), probe)
            if (verifiedOnNetwork != epoch.get()) throw IOException("La red cambió durante la verificación.")
            cache[account] = Cached(selected?.baseUrl, verifiedOnNetwork,
                System.nanoTime() / 1_000_000L + if (selected == null) 10_000L else 30_000L)
            if (selected == null) {
                throw IOException(if (profile == null)
                    "No se pudo verificar el servidor original. Vuelve a conectarte a su red una vez para conservar este acceso."
                else "No se pudo conectar al mismo servidor por su dirección local o pública. Tu sesión sigue guardada.")
            }
            lastErrors.remove(account)
            // The logical URL (and so the session) never changes; only the transport is recorded.
            profile?.let {
                it.put("effective", selected.baseUrl)
                if (selected.baseUrl.startsWith("https://")) it.put("https", true)
                // The public address is authoritative for a renamed server.
                if (!isLocalRoute(selected.baseUrl) || it.optString("name").isBlank()) {
                    it.put("name", selected.serverName)
                }
                prefs.edit().putString(key(account), it.toString()).apply()
            }
            return ConnectionBinding(account, selected.baseUrl)
        }
    }

    suspend fun diagnose(logicalUrl: String, userId: String, type: ServerType?): ConnectionDiagnostic =
        withContext(Dispatchers.IO) {
            val account = AuthSessionIds.buildServerId(logicalUrl, userId)
            certificateProblems.remove(account)
            val route = try {
                resolveBlocking(logicalUrl, userId, type, force = true).baseUrl
            } catch (error: IOException) {
                null
            }
            val started = System.nanoTime()
            val check = route?.let(ServerProbe::probe)
            val latency = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            val uri = route?.let { URI(it) }
            val secure = uri?.scheme == "https"
            ConnectionDiagnostic(
                connected = check?.proof != null,
                local = route?.let(::isLocalRoute),
                protocol = uri?.scheme?.uppercase(),
                port = uri?.let { if (it.port >= 0) it.port else if (secure) 443 else 80 },
                latencyMs = latency.takeIf { check?.proof != null },
                certificate = when {
                    secure && check?.proof != null -> "Válido"
                    certificateProblems[account] == true -> "No válido (rechazado)"
                    route != null -> "Sin HTTPS: conexión HTTP no cifrada"
                    else -> "Sin comprobar"
                },
                lastError = check?.message ?: lastErrors[account]
            )
        }

    fun forget(logicalUrl: String, userId: String) {
        val account = AuthSessionIds.buildServerId(logicalUrl, userId)
        synchronized(locks.getOrPut(account) { Any() }) {
            prefs.edit().remove(key(account)).apply()
            cache.remove(account)
        }
    }

    fun matchesAuthenticatedServer(
        logicalUrl: String, userId: String, authenticatedId: String,
        type: ServerType, authenticatedUrl: String
    ): Boolean {
        // Shared internal ids: the domain/port slot has to match as well.
        if (authenticatedId.isBlank()) return false
        val profile = profile(AuthSessionIds.buildServerId(logicalUrl, userId))
        val sameSlot = sameLogicalServer(logicalUrl, authenticatedUrl)
        if (!sameSlot) return false
        if (profile != null) return profile.optString("id") == authenticatedId &&
            profile.optString("type") == type.name && authenticatedId.isNotBlank()
        return KnownServerRoutes.pairFor(logicalUrl) != null
    }

    /** An image's old URL may still be cached by the screen after a route change. */
    fun resourceUrl(logicalUrl: String, userId: String, type: ServerType?, url: String): String? {
        val account = AuthSessionIds.buildServerId(logicalUrl, userId)
        val approved = approvedRoutes(logicalUrl, profile(account))
        val source = approved.sortedByDescending { it.length }.firstOrNull {
            rebaseServerResource(url, it, it) != null
        } ?: return null
        val binding = resolveBlocking(logicalUrl, userId, type)
        return rebaseServerResource(url, source, binding.baseUrl)
    }

    companion object {
        @Volatile private var instance: ServerConnectionManager? = null
        fun get(context: Context): ServerConnectionManager = instance ?: synchronized(this) {
            instance ?: ServerConnectionManager(context).also { instance = it }
        }
    }
}
