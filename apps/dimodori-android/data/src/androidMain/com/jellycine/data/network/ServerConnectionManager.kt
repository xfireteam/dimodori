package com.jellycine.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.jellycine.data.security.AuthSessionIds
import java.io.IOException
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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class ConnectionBinding(val accountKey: String, val baseUrl: String)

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
    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(2000, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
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
    }

    private fun key(account: String): String = MessageDigest.getInstance("SHA-256")
        .digest(account.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun probe(base: String): RouteProof? = runCatching {
        probeClient.newCall(Request.Builder()
            .url("${base.trimEnd('/')}/System/Info/Public")
            .header("Cache-Control", "no-cache, no-store").build()).execute().use { response ->
            if (!response.isSuccessful || response.body.contentLength() > 65536) return@use null
            // Bound untrusted responses, including servers with unknown content length.
            val source = response.body.source()
            source.request(65537)
            val text = source.readByteArray(minOf(source.buffer.size, 65537L))
            if (text.size > 65536) return@use null
            val json = JSONObject(String(text, Charsets.UTF_8))
            val id = json.optString("Id").trim()
            val type = routeServerType(json.optString("ProductName"),
                response.header("X-Application"), json.optString("Version")) ?: return@use null
            if (id.isBlank() || id == "null") null else RouteProof(
                base, id, type,
                listOf(json.optString("LocalAddress"), json.optString("WanAddress"))
                    .filter { it.isNotBlank() }
            )
        }
    }.getOrNull()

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
                .put("logical", base).put("routes", JSONArray(
                    (candidates(base) + retained + advertisedUrls.flatMap(::candidates))
                        .mapNotNull(::routeBase)
                        .filter { !base.startsWith("https://") || it.startsWith("https://") }.distinct().take(8)
                ))
                .toString()).apply()
            cache.remove(account)
        }
        invalidate()
    }

    private fun candidates(logical: String): List<String> {
        val pair = KnownServerRoutes.pairFor(logical)
        val roots = if (pair == null) listOf(logical) else
            listOf(logical, pair.publicUrl, pair.localUrl)
        return roots.flatMap { root ->
            val clean = routeBase(root) ?: return@flatMap emptyList()
            if (clean.endsWith("/emby")) listOf(clean) else listOf(clean, "$clean/emby")
        }.distinct()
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
            var profile = prefs.getString(key(account), null)?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }
            if (profile == null) {
                // No guessing a manual account's identity from a username or server name.
                val original = (if (logical.endsWith("/emby")) listOf(logical)
                    else listOf(logical, "$logical/emby")).firstNotNullOfOrNull(::probe)
                if (original != null && (type == null || type.name == original.serverType)) {
                    rememberAuthenticated(logicalUrl, userId, original.serverId,
                        ServerType.valueOf(original.serverType), original.advertisedUrls)
                    profile = JSONObject(requireNotNull(prefs.getString(key(account), null)))
                }
            }
            val expectedId = profile?.optString("id").orEmpty()
            val expectedType = profile?.optString("type").orEmpty()
            val routes = profile?.optJSONArray("routes")
            val approved = if (routes == null) emptyList() else (0 until routes.length())
                .mapNotNull { routeBase(routes.optString(it)) }
            val ordered = (listOfNotNull(previous?.url) + approved).filter { it in approved }.distinct()
            val verifiedOnNetwork = epoch.get()
            val selected = selectVerifiedRoute(ordered, expectedId, expectedType, ::probe)
            if (verifiedOnNetwork != epoch.get()) throw IOException("La red cambió durante la verificación.")
            cache[account] = Cached(selected?.baseUrl, verifiedOnNetwork,
                System.nanoTime() / 1_000_000L + if (selected == null) 10_000L else 30_000L)
            if (selected == null) {
                throw IOException(if (profile == null)
                    "No se pudo verificar el servidor original. Vuelve a conectarte a su red una vez para conservar este acceso."
                else "No se pudo conectar al mismo servidor por su dirección local o pública. Tu sesión sigue guardada.")
            }
            return ConnectionBinding(account, selected.baseUrl)
        }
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
        val profile = prefs.getString(key(AuthSessionIds.buildServerId(logicalUrl, userId)), null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (profile != null) return profile.optString("id") == authenticatedId &&
            profile.optString("type") == type.name && authenticatedId.isNotBlank()
        val pair = KnownServerRoutes.pairFor(logicalUrl) ?: return false
        return KnownServerRoutes.pairFor(authenticatedUrl) == pair && authenticatedId.isNotBlank()
    }

    /** An image's old URL may still be cached by the screen after a route change. */
    fun resourceUrl(logicalUrl: String, userId: String, type: ServerType?, url: String): String? {
        val account = AuthSessionIds.buildServerId(logicalUrl, userId)
        val profile = prefs.getString(key(account), null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val routes = profile?.optJSONArray("routes")
        val approved = if (routes == null) candidates(logicalUrl) else
            (0 until routes.length()).mapNotNull { routeBase(routes.optString(it)) }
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
