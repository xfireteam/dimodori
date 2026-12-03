package com.jellycine.data.network

import java.net.URI

/** Session identity is the original URL/account; these are transport aliases only. */
data class ServerRoutePair(val publicUrl: String, val localUrl: String)

object KnownServerRoutes {
    val pairs = listOf(
        ServerRoutePair("http://dimodori.lat:8100", "http://192.168.0.246:8100"),
        ServerRoutePair("http://dimodori.lat:8098", "http://192.168.0.248:8098"),
        ServerRoutePair("http://dimodori.lat:8106", "http://192.168.0.240:8106"),
        ServerRoutePair("http://dimodori.lat:8920", "http://192.168.0.236:8920"),
        ServerRoutePair("http://dimodori.lat:8102", "http://192.168.0.234:8102"),
        ServerRoutePair("http://dimodori.lat:8104", "http://192.168.0.236:8104"),
        ServerRoutePair("http://dimodori.lat:32404", "http://192.168.0.246:32400")
    )

    fun pairFor(url: String): ServerRoutePair? {
        val key = routeBase(url)?.removeSuffix("/emby") ?: return null
        return pairs.singleOrNull { routeBase(it.publicUrl) == key || routeBase(it.localUrl) == key }
    }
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
    val advertisedUrls: List<String> = emptyList()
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
    probe: (String) -> RouteProof?
): RouteProof? {
    if (expectedId.isBlank()) return null
    for (candidate in candidates.distinctBy { routeBase(it) }) {
        val base = routeBase(candidate) ?: continue
        val proof = probe(base) ?: continue
        if (proof.serverId.isNotBlank() && proof.serverId == expectedId &&
            proof.serverType == expectedType && routeBase(proof.baseUrl) == base) return proof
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
