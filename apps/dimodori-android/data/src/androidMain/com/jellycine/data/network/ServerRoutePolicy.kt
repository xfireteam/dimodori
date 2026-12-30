package com.jellycine.data.network

import java.net.URI

/** Session identity is the original URL/account; these are transport aliases only. */
data class ServerRoutePair(
    val publicUrl: String,
    val localUrl: String,
    /** Older registered LAN addresses, tried after [localUrl] and verified the same way. */
    val otherLocalUrls: List<String> = emptyList()
) {
    val localUrls: List<String> get() = listOf(localUrl) + otherLocalUrls
}

object KnownServerRoutes {
    val publicHosts = listOf("dimodori.lat", "em.dimodori.com")

    val pairs = listOf(
        ServerRoutePair("http://dimodori.lat:8100", "http://192.168.0.246:8100"),
        ServerRoutePair("http://dimodori.lat:8098", "http://192.168.0.248:8098"),
        ServerRoutePair("http://dimodori.lat:8106", "http://192.168.0.240:8106"),
        ServerRoutePair("http://dimodori.lat:8920", "http://192.168.0.236:8920"),
        ServerRoutePair("http://dimodori.lat:8102", "http://192.168.0.234:8102"),
        ServerRoutePair("http://dimodori.lat:8104", "http://192.168.0.242:8104",
            listOf("http://192.168.0.236:8104")),
        ServerRoutePair("http://dimodori.lat:32404", "http://192.168.0.246:32400")
    )

    /** A logical server is an authorized domain or registered LAN address plus its port. */
    fun pairFor(url: String): ServerRoutePair? {
        val key = authorityKey(url) ?: return null
        return pairs.singleOrNull { pair ->
            val public = URI(pair.publicUrl)
            publicHosts.any { key == "$it:${public.port}" } ||
                pair.localUrls.any { authorityKey(it) == key }
        }
    }
}

private fun effectivePort(uri: URI): Int =
    if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80

/** host[:non-default port], independent of HTTP/HTTPS. */
private fun authorityKey(url: String): String? = routeBase(url)?.let { base ->
    val uri = URI(base)
    if (uri.port < 0) uri.host.lowercase() else "${uri.host.lowercase()}:${uri.port}"
}

/**
 * Whether two addresses name the same logical server. The DIMODORI Emby servers share one
 * internal ServerId, so the id alone must never join two accounts.
 */
fun sameLogicalServer(left: String, right: String): Boolean {
    val a = KnownServerRoutes.pairFor(left)
    val b = KnownServerRoutes.pairFor(right)
    if (a != null || b != null) return a == b
    fun path(url: String) = URI(routeBase(url)).rawPath.orEmpty().removeSuffix("/emby")
    val key = authorityKey(left) ?: return false
    return key == authorityKey(right) && path(left) == path(right)
}

fun isPrivateHost(host: String): Boolean {
    val parts = host.split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168) ||
        (parts[0] == 172 && parts[1] in 16..31)
}

fun isLocalRoute(url: String): Boolean =
    routeBase(url)?.let { isPrivateHost(URI(it).host) } == true

/** Same host, port and path over TLS; null for HTTPS or LAN addresses. */
fun httpsVariant(url: String): String? = routeBase(url)
    ?.takeIf { it.startsWith("http://") && !isLocalRoute(it) }
    ?.let { "https://" + it.removePrefix("http://") }

private fun withEmbyPath(root: String): List<String> {
    val clean = routeBase(root) ?: return emptyList()
    return if (clean.endsWith("/emby")) listOf(clean) else listOf(clean, "$clean/emby")
}

/** Addresses to check while signing in: HTTPS first, typed HTTP only as legacy fallback. */
fun discoveryCandidates(entered: String): List<String> =
    listOfNotNull(httpsVariant(entered), routeBase(entered)).flatMap(::withEmbyPath).distinct()

/**
 * Ordered routes of one account: LAN, then HTTPS, then legacy HTTP. An account entered as
 * HTTPS never gets HTTP; one already verified over HTTPS never goes back to public HTTP.
 */
fun accountRoutes(
    logical: String,
    learned: List<String> = emptyList(),
    httpsVerified: Boolean = false
): List<String> {
    val base = routeBase(logical) ?: return emptyList()
    val pair = KnownServerRoutes.pairFor(base)
    val roots = if (pair == null) listOf(base) + learned else {
        val port = URI(pair.publicUrl).port
        val own = URI(base).host.lowercase()
        val hosts = KnownServerRoutes.publicHosts.sortedByDescending { it == own }
        pair.localUrls + hosts.map { "${URI(base).scheme}://$it:$port" }
    }
    val secureOnly = base.startsWith("https://")
    return roots.flatMap { listOfNotNull(httpsVariant(it), routeBase(it)) }
        .flatMap(::withEmbyPath)
        .filter { !secureOnly || it.startsWith("https://") }
        .filter { !httpsVerified || it.startsWith("https://") || isLocalRoute(it) }
        .distinct()
        .sortedBy { if (isLocalRoute(it)) 0 else if (it.startsWith("https://")) 1 else 2 }
}

private const val PUBLIC_INFO_PATH = "/System/Info/Public"

/** Next base address for a discovery redirect, or null when following it is not safe. */
fun safeRedirectBase(currentBase: String, location: String): String? = runCatching {
    val from = URI(requireNotNull(routeBase(currentBase)))
    val next = URI("$from$PUBLIC_INFO_PATH").resolve(location.trim())
    require(next.rawUserInfo == null && next.rawQuery == null && next.rawFragment == null)
    require(next.scheme == "https" || (next.scheme == "http" && from.scheme == "http"))
    val host = next.host.lowercase()
    require(host == from.host.lowercase() ||
        (host in KnownServerRoutes.publicHosts && from.host.lowercase() in KnownServerRoutes.publicHosts))
    require(effectivePort(next) == effectivePort(from) ||
        (from.scheme == "http" && next.scheme == "https" &&
            effectivePort(from) == 80 && effectivePort(next) == 443))
    require(next.rawPath.endsWith(PUBLIC_INFO_PATH, ignoreCase = true))
    routeBase("${next.scheme}://${next.rawAuthority}${next.rawPath.dropLast(PUBLIC_INFO_PATH.length)}")
}.getOrNull()

open class DiscoveryReply(val code: Int, val location: String? = null)

/** Follows 301/302/307/308 by hand with credential-free requests; loops end with null. */
fun <T : DiscoveryReply> followDiscovery(
    start: String,
    fetch: (infoUrl: String) -> T
): Pair<String, T>? {
    var base = routeBase(start) ?: return null
    val visited = mutableSetOf<String>()
    while (visited.add(base) && visited.size <= 5) {
        val reply = fetch("$base$PUBLIC_INFO_PATH")
        if (reply.code !in listOf(301, 302, 307, 308)) return base to reply
        base = safeRedirectBase(base, reply.location ?: return null) ?: return null
    }
    return null
}

fun routeBase(value: String): String? = runCatching {
    val uri = URI(value.trim())
    require(uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank())
    require(uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null)
    val port = when {
        uri.port == -1 || (uri.scheme == "https" && uri.port == 443) ||
            (uri.scheme == "http" && uri.port == 80) -> ""
        else -> ":${uri.port}"
    }
    val host = uri.host.lowercase().let { if (':' in it && !it.startsWith("[")) "[$it]" else it }
    "${uri.scheme}://$host$port${uri.rawPath.orEmpty().trimEnd('/')}"
}.getOrNull()

data class RouteProof(
    val baseUrl: String,
    val serverId: String,
    val serverType: String,
    val advertisedUrls: List<String> = emptyList(),
    val serverName: String = "",
    /** Address that was asked, when a safe redirect moved it to [baseUrl]. */
    val requestedUrl: String = baseUrl
)

/** Public Emby responses may omit ProductName; match the existing protocol resolver. */
fun routeServerType(product: String?, application: String?, version: String?): String? = when {
    application.orEmpty().contains("jellyfin", true) -> "JELLYFIN"
    application.orEmpty().contains("emby", true) -> "EMBY"
    product.orEmpty().contains("jellyfin", true) -> "JELLYFIN"
    product.orEmpty().contains("emby", true) -> "EMBY"
    version.orEmpty().startsWith("4.") -> "EMBY"
    else -> null
}

/** Pure resolver: no credentials are accepted by the probe or this policy. */
fun selectVerifiedRoute(
    candidates: List<String>,
    expectedId: String,
    expectedType: String,
    expectedName: String = "",
    probe: (String) -> RouteProof?
): RouteProof? {
    if (expectedId.isBlank()) return null
    for (candidate in candidates.distinctBy { routeBase(it) }) {
        val base = routeBase(candidate) ?: continue
        val proof = probe(base) ?: continue
        if (proof.serverId.isNotBlank() && proof.serverId == expectedId &&
            proof.serverType == expectedType && routeBase(proof.requestedUrl) == base &&
            // A moved address is only accepted as a safe redirect of the one that was asked.
            safeRedirectBase(base, "${proof.baseUrl}$PUBLIC_INFO_PATH") == routeBase(proof.baseUrl) &&
            // Shared ids: a LAN address must also announce the same server name.
            (!isLocalRoute(base) || expectedName.isBlank() || proof.serverName == expectedName)) return proof
    }
    return null
}

/** Rebase a related resource without changing its escaped path, query or port mapping. */
fun rebaseServerResource(url: String, oldBase: String, newBase: String): String? = runCatching {
    val source = URI(url)
    val old = URI(requireNotNull(routeBase(oldBase)))
    val target = URI(requireNotNull(routeBase(newBase)))
    fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
    require(source.scheme == old.scheme && source.host.equals(old.host, true) && port(source) == port(old))
    require(source.rawUserInfo == null)
    val prefix = old.rawPath.orEmpty().trimEnd('/')
    val path = source.rawPath.orEmpty()
    require(path == prefix || path.startsWith("$prefix/"))
    val suffix = path.removePrefix(prefix)
    "${target.scheme}://${target.rawAuthority}${target.rawPath.orEmpty().trimEnd('/')}$suffix" +
        (source.rawQuery?.let { "?$it" } ?: "")
}.getOrNull()
