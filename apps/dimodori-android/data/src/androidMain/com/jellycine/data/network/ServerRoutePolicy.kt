package com.jellycine.data.network

import java.net.URI

/** Session identity is the original URL/account; these are transport aliases only. */
data class ServerRoutePair(val publicUrl: String, val localUrl: String)

object KnownServerRoutes {
    val publicHosts = listOf("dimodori.lat", "em.dimodori.com")

    val pairs = listOf(
        ServerRoutePair("http://dimodori.lat:8100", "http://192.168.0.246:8100"),
        ServerRoutePair("http://dimodori.lat:8098", "http://192.168.0.248:8098"),
        ServerRoutePair("http://dimodori.lat:8106", "http://192.168.0.240:8106"),
        ServerRoutePair("http://dimodori.lat:8920", "http://192.168.0.236:8920"),
        ServerRoutePair("http://dimodori.lat:8102", "http://192.168.0.234:8102"),
        ServerRoutePair("http://dimodori.lat:8104", "http://192.168.0.242:8104"),
        ServerRoutePair("http://dimodori.lat:32404", "http://192.168.0.246:32400")
    )

    /**
     * S3 BASIC address shipped up to 1.1.8. Sessions may have been saved under it, so it still
     * names that account; it is never probed and never receives credentials.
     */
    private val retiredAddresses = mapOf("192.168.0.236:8104" to "http://dimodori.lat:8104")

    fun isRegisteredLan(url: String): Boolean = isLocalRoute(url) && pairFor(url) != null

    /** A logical server is an authorized domain or registered LAN address plus its port. */
    fun pairFor(url: String): ServerRoutePair? {
        val key = authorityKey(url) ?: return null
        return pairs.singleOrNull { pair ->
            val public = URI(pair.publicUrl)
            publicHosts.any { key == "$it:${public.port}" } ||
                authorityKey(pair.localUrl) == key || retiredAddresses[key] == pair.publicUrl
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

/** Messages are fixed text: they never carry URLs, tokens or response bodies. */
enum class ProbeProblem(val message: String) {
    CERTIFICATE("El certificado de seguridad del servidor no es válido (caducado, no confiable o de otro dominio). No se envió ningún dato de acceso."),
    TLS("El servidor no ofrece HTTPS en ese puerto."),
    DNS("No se pudo resolver el dominio."),
    TIMEOUT("El servidor tardó demasiado en responder."),
    REFUSED("El servidor rechazó la conexión."),
    NETWORK("No hay conexión con el servidor."),
    HTTP("El servidor respondió con un error HTTP."),
    REDIRECT("Se bloqueó una redirección no segura o repetida."),
    NOT_MEDIA_SERVER("La dirección no corresponde a un servidor compatible."),
    UNTRUSTED_LAN("La conexión local solo se usa después de confirmar que estás en tu casa."),
    HTTP_NOT_ALLOWED("Este servidor requiere HTTPS: HTTP solo se admite en los servidores autorizados de DIMODORI.")
}

data class ProbeResult(
    val proof: RouteProof? = null,
    val problem: ProbeProblem? = null,
    val httpCode: Int? = null
) {
    val message: String?
        get() = problem?.let { if (httpCode != null) "${it.message} (HTTP $httpCode)" else it.message }
}

/** A failed sign-in discovery, keeping the reason so callers never retry around it. */
class ServerDiscoveryException(val problem: ProbeProblem?, message: String) : java.io.IOException(message)

/** Failures that mean the address itself did not answer, so its /emby variant will not either. */
private val unreachableProblems = setOf(
    ProbeProblem.CERTIFICATE, ProbeProblem.TLS, ProbeProblem.DNS,
    ProbeProblem.TIMEOUT, ProbeProblem.REFUSED, ProbeProblem.NETWORK
)

/** host[:port] whose certificate state is shared by its HTTP and HTTPS addresses. */
fun tlsSlot(url: String): String? = authorityKey(url)

/**
 * Checks addresses in order, without credentials. An invalid certificate blocks every
 * later plain-HTTP public address of that logical server.
 */
fun probeInOrder(candidates: List<String>, probe: (String) -> ProbeResult): (String) -> ProbeResult {
    val unreachable = mutableMapOf<String, ProbeResult>()
    var rejectedCertificate: ProbeResult? = null
    return checked@{ base ->
        val rejected = rejectedCertificate
        if (rejected != null && base.startsWith("http://") && !isLocalRoute(base)) return@checked rejected
        val root = base.removeSuffix("/emby")
        unreachable[root]?.let { return@checked it }
        val result = probe(base)
        if (result.problem == ProbeProblem.CERTIFICATE) rejectedCertificate = result
        if (result.problem in unreachableProblems) unreachable[root] = result
        result
    }
}

/**
 * Finds the definitive address before any password is sent. HTTPS goes first. Public HTTP
 * is legacy support for the authorized DIMODORI servers only, never after a certificate
 * error or once that address has been verified over HTTPS.
 */
fun discoverServer(
    entered: String,
    httpsSeen: Boolean,
    lanTrusted: Boolean,
    probe: (String) -> ProbeResult
): ProbeResult {
    val base = routeBase(entered) ?: return ProbeResult(problem = ProbeProblem.NOT_MEDIA_SERVER)
    if (KnownServerRoutes.isRegisteredLan(base) && !lanTrusted) {
        return ProbeResult(problem = ProbeProblem.UNTRUSTED_LAN)
    }
    val httpAllowed = base.startsWith("http://") &&
        (isLocalRoute(base) || (KnownServerRoutes.pairFor(base) != null && !httpsSeen))
    val secure = listOfNotNull(httpsVariant(base), base.takeIf { it.startsWith("https://") })
    val candidates = (secure + listOfNotNull(base.takeIf { httpAllowed })).flatMap(::withEmbyPath).distinct()
    val ordered = probeInOrder(candidates, probe)
    var last = ProbeResult(problem = ProbeProblem.HTTP_NOT_ALLOWED)
    for (candidate in candidates) {
        val result = ordered(candidate)
        if (result.proof != null || result.problem == ProbeProblem.CERTIFICATE) return result
        last = result
    }
    val onlyHttpLeft = !httpAllowed && base.startsWith("http://")
    return if (onlyHttpLeft && last.problem in unreachableProblems) {
        ProbeResult(problem = ProbeProblem.HTTP_NOT_ALLOWED)
    } else last
}

/**
 * Ordered routes of one account: LAN, then HTTPS, then legacy HTTP. The account identity is
 * its logical address; the transport is chosen here. A registered LAN address is used only on
 * a trusted network, whatever scheme the account was created with. Public HTTP is never used
 * by an account created or already verified over HTTPS.
 */
fun accountRoutes(
    logical: String,
    learned: List<String> = emptyList(),
    httpsVerified: Boolean = false,
    lanTrusted: Boolean = false
): List<String> {
    val base = routeBase(logical) ?: return emptyList()
    val pair = KnownServerRoutes.pairFor(base)
    val secureOnly = httpsVerified || base.startsWith("https://")
    val roots = if (pair == null) listOf(base) + learned else {
        val port = URI(pair.publicUrl).port
        val own = URI(base).host.lowercase()
        val hosts = KnownServerRoutes.publicHosts.sortedByDescending { it == own }
        listOfNotNull(pair.localUrl.takeIf { lanTrusted }) + hosts.map { "http://$it:$port" }
    }
    return roots.flatMap { listOfNotNull(httpsVariant(it), routeBase(it)) }
        .flatMap(::withEmbyPath)
        .filter { route ->
            route.startsWith("https://") || !secureOnly ||
                // Authorized home address of a DIMODORI server on a trusted network.
                (pair != null && isLocalRoute(route))
        }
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
    val requestedUrl: String = baseUrl,
    val productName: String = "",
    val version: String = ""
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
            // Shared ids: a registered LAN address must announce the already verified name.
            (!isLocalRoute(base) || (expectedName.isNotBlank() && proof.serverName == expectedName) ||
                (expectedName.isBlank() && !KnownServerRoutes.isRegisteredLan(base)))) return proof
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
