import com.jellycine.data.network.*

fun main() {
    var checks = 0
    fun expect(value: Boolean) { check(value) { "Connection check ${checks + 1} failed" }; checks++ }
    expect(KnownServerRoutes.pairs.size == 7)
    KnownServerRoutes.pairs.forEach { pair ->
        expect(KnownServerRoutes.pairFor(pair.publicUrl) == pair)
        expect(KnownServerRoutes.pairFor("${pair.localUrl}/emby/") == pair)
    }
    val jellyfin = KnownServerRoutes.pairs.last()
    expect(jellyfin.publicUrl.endsWith(":32404") && jellyfin.localUrl.endsWith(":32400"))
    expect(KnownServerRoutes.pairFor("http://unrelated.invalid:8100") == null)
    expect(KnownServerRoutes.pairFor("http://192.168.0.246:9999") == null)
    expect(KnownServerRoutes.pairFor("http://dimodori.lat.evil.invalid:8100") == null)
    expect(routeBase("https://a.invalid:443/base/") == "https://a.invalid/base")
    expect(routeBase("https://user:password@a.invalid") == null)
    expect(routeBase("file:///private/path") == null)
    expect(routeBase("http://a.invalid?api_key=x") == null)
    expect(routeBase("http://a.invalid#fragment") == null)
    expect(routeServerType(null, null, "4.9.1.0") == "EMBY")
    expect(routeServerType("Jellyfin Server", null, "10.11") == "JELLYFIN")
    expect(routeServerType(null, "Emby Server", null) == "EMBY")
    expect(routeServerType(null, "Jellyfin", "4.0") == "JELLYFIN")
    expect(routeServerType(null, null, null) == null)

    val public = "https://public.invalid:8920/emby"
    val local = "http://192.168.1.10:8096"
    val id = "physical-server"
    val probes = mutableListOf<String>()
    fun resolve(answers: Map<String, RouteProof?>, expected: String = id): RouteProof? =
        selectVerifiedRoute(listOf(local, public), expected, "EMBY") {
            probes.add(it); answers[it]
        }
    val publicProof = RouteProof(public, id, "EMBY")
    val localProof = RouteProof(local, id, "EMBY")
    expect(resolve(mapOf(local to localProof, public to publicProof)) == localProof)
    expect(probes == listOf(local)); probes.clear()
    expect(resolve(mapOf(local to null, public to publicProof)) == publicProof)
    expect(probes == listOf(local, public)); probes.clear()
    // A different server at the old private IP does not receive a credential.
    expect(resolve(mapOf(local to localProof.copy(serverId = "other"), public to publicProof)) == publicProof)
    expect(resolve(mapOf(local to localProof.copy(serverType = "JELLYFIN"))) == null)
    expect(resolve(mapOf(local to localProof.copy(baseUrl = "https://evil.invalid"))) == null)
    expect(resolve(mapOf(local to localProof.copy(serverId = ""))) == null)
    expect(resolve(emptyMap()) == null)
    probes.clear()
    expect(resolve(mapOf(public to publicProof), expected = "") == null)
    expect(probes.isEmpty()) // Legacy identity must be anchored, never guessed.
    expect(selectVerifiedRoute(listOf(public, public), id, "EMBY") {
        probes.add(it); null
    } == null)
    expect(probes.size == 1)
    val resource = "$local/Items/a%2Fb/Images/Primary?tag=x%2By&maxWidth=320"
    expect(rebaseServerResource(resource, local, public) ==
        "$public/Items/a%2Fb/Images/Primary?tag=x%2By&maxWidth=320")
    expect(rebaseServerResource("$public/Videos/a/stream?api_key=test-only", public, local) ==
        "$local/Videos/a/stream?api_key=test-only")
    expect(rebaseServerResource("https://public.invalid:8920/embyevil/Items/a", public, local) == null)
    expect(rebaseServerResource("http://other.invalid/Items/a", local, public) == null)
    expect(rebaseServerResource("http://192.168.1.10:8100/Items/a", local, public) == null)
    expect(rebaseServerResource("http://user@192.168.1.10:8096/a", local, public) == null)
    expect(rebaseServerResource("http://[::1]:8096/a", "http://[::1]:8096", public) == "$public/a")
    // Shared Emby ids: only the authorized domain/port slot joins accounts.
    expect(sameLogicalServer("http://dimodori.lat:8100", "http://em.dimodori.com:8100/emby"))
    expect(sameLogicalServer("http://dimodori.lat:8100", "http://192.168.0.246:8100"))
    expect(!sameLogicalServer("http://dimodori.lat:8100", "http://dimodori.lat:8098"))
    expect(!sameLogicalServer("http://dimodori.lat:8920", "http://192.168.0.242:8104"))
    expect(sameLogicalServer("http://a.invalid:8096", "https://a.invalid:8096"))
    expect(!sameLogicalServer("http://a.invalid:8096", "http://b.invalid:8096"))
    expect(KnownServerRoutes.pairFor("http://192.168.0.236:8104") ==
        KnownServerRoutes.pairFor("http://192.168.0.242:8104"))
    val routes = accountRoutes("http://em.dimodori.com:8100")
    expect(routes.first() == "http://192.168.0.246:8100")
    expect(routes.indexOf("https://em.dimodori.com:8100") < routes.indexOf("http://em.dimodori.com:8100"))
    expect("http://dimodori.lat:8100" in routes && routes.none { ":8098" in it })
    expect(accountRoutes("https://dimodori.lat:8100").all { it.startsWith("https://") })
    expect(accountRoutes("http://dimodori.lat:8100", httpsVerified = true)
        .all { it.startsWith("https://") || isLocalRoute(it) })
    expect(discoveryCandidates("http://a.invalid:8096").first() == "https://a.invalid:8096")
    expect(discoveryCandidates("https://a.invalid").all { it.startsWith("https://") })
    for (code in listOf(301, 302, 307, 308)) {
        val followed = followDiscovery("http://a.invalid:8096") { url ->
            if (url.startsWith("http://")) DiscoveryReply(code, "https://a.invalid:8096/System/Info/Public")
            else DiscoveryReply(200)
        }
        expect(followed?.first == "https://a.invalid:8096")
    }
    var requests = 0
    expect(followDiscovery("https://a.invalid") {
        requests++; DiscoveryReply(302, "/System/Info/Public")
    } == null)
    expect(requests == 1)
    expect(safeRedirectBase("http://a.invalid", "https://a.invalid/emby/System/Info/Public") == "https://a.invalid/emby")
    expect(safeRedirectBase("https://a.invalid", "http://a.invalid/System/Info/Public") == null)
    expect(safeRedirectBase("http://a.invalid", "https://evil.invalid/System/Info/Public") == null)
    expect(safeRedirectBase("http://a.invalid:8096", "https://a.invalid:9/System/Info/Public") == null)
    expect(safeRedirectBase("http://a.invalid", "https://a.invalid/login") == null)
    val lan = "http://192.168.0.246:8100"
    val other = RouteProof(lan, id, "EMBY", serverName = "S2")
    expect(selectVerifiedRoute(listOf(lan), id, "EMBY", "S1") { other } == null)
    expect(selectVerifiedRoute(listOf(lan), id, "EMBY", "S2") { other } == other)
    println("$checks production route-policy checks passed")
}
