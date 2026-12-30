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
    expect(sameLogicalServer("http://dimodori.lat:8100", "https://em.dimodori.com:8100/emby"))
    expect(sameLogicalServer("http://dimodori.lat:8100", "http://192.168.0.246:8100"))
    expect(!sameLogicalServer("http://dimodori.lat:8100", "http://dimodori.lat:8098"))
    expect(!sameLogicalServer("http://dimodori.lat:8920", "http://192.168.0.242:8104"))
    expect(!sameLogicalServer("http://a.invalid:8096", "http://b.invalid:8096"))
    val table = mapOf(8920 to 236, 8102 to 234, 8104 to 242, 8100 to 246, 8098 to 248, 8106 to 240)
    table.forEach { (port, host) ->
        for (domain in KnownServerRoutes.publicHosts) {
            expect(KnownServerRoutes.pairFor("http://$domain:$port")?.localUrl == "http://192.168.0.$host:$port")
        }
    }
    // The retired address still names S3 BASIC but is never a route.
    val retired = "http://192.168.0.236:8104"
    expect(sameLogicalServer(retired, "http://dimodori.lat:8104"))
    expect(accountRoutes(retired, lanTrusted = true).none { "192.168.0.236" in it })

    // A private address range alone never enables the LAN.
    expect(accountRoutes("http://dimodori.lat:8100").none(::isLocalRoute))
    val home = "http://192.168.0.246:8100"
    for (logical in listOf("http://dimodori.lat:8100", "https://dimodori.lat:8100")) {
        val trusted = accountRoutes(logical, httpsVerified = logical.startsWith("https"), lanTrusted = true)
        expect(trusted.first() == home)
        if (logical.startsWith("https")) {
            expect(trusted.filterNot(::isLocalRoute).all { it.startsWith("https://") })
        }
    }
    expect(accountRoutes("http://dimodori.lat:8100", httpsVerified = true).all { it.startsWith("https://") })
    expect(accountRoutes("https://a.invalid").all { it.startsWith("https://") })

    fun ok(url: String) = ProbeResult(RouteProof(url, id, "EMBY", serverName = "S1"))
    val asked = mutableListOf<String>()
    fun discover(entered: String, seen: Boolean = false, trusted: Boolean = false, https: ProbeProblem?) =
        discoverServer(entered, seen, trusted) { url ->
            asked.add(url)
            if (url.startsWith("https://") && https != null) ProbeResult(problem = https) else ok(url)
        }
    val preset = "http://dimodori.lat:8100"
    expect(discover(preset, https = null).proof?.baseUrl == "https://dimodori.lat:8100")
    expect(discover(preset, https = ProbeProblem.TLS).proof?.baseUrl == preset)
    asked.clear()
    expect(discover(preset, https = ProbeProblem.CERTIFICATE).problem == ProbeProblem.CERTIFICATE)
    expect(asked.none { it.startsWith("http://") })
    expect(discover(preset, seen = true, https = ProbeProblem.TIMEOUT).proof == null)
    asked.clear()
    expect(discover("http://a.invalid:8096", https = ProbeProblem.TLS).problem == ProbeProblem.HTTP_NOT_ALLOWED)
    expect(asked.none { it.startsWith("http://") })
    expect(discover("http://a.invalid:8096", https = null).proof != null)
    asked.clear()
    expect(discover(home, https = null).problem == ProbeProblem.UNTRUSTED_LAN)
    expect(asked.isEmpty())
    expect(discover(home, trusted = true, https = null).proof?.baseUrl == home)
    // Unreachable roots are asked once; /emby is not retried.
    asked.clear()
    discover(preset, https = ProbeProblem.TIMEOUT)
    expect(asked.count { it.startsWith("https://") } == 1)

    // A certificate error also blocks public HTTP aliases of an existing account.
    asked.clear()
    val ordered = probeInOrder(accountRoutes(preset)) { url ->
        asked.add(url)
        if (url.startsWith("https://")) ProbeResult(problem = ProbeProblem.CERTIFICATE) else ok(url)
    }
    expect(selectVerifiedRoute(accountRoutes(preset), id, "EMBY", "S1") { ordered(it).proof } == null)
    expect(asked.none { it.startsWith("http://") })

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
    // Registered LAN addresses need the verified name.
    val s2 = RouteProof(home, id, "EMBY", serverName = "S2")
    expect(selectVerifiedRoute(listOf(home), id, "EMBY", "S1") { s2 } == null)
    expect(selectVerifiedRoute(listOf(home), id, "EMBY", "") { s2 } == null)
    expect(selectVerifiedRoute(listOf(home), id, "EMBY", "S2") { s2 } == s2)
    println("$checks production route-policy checks passed")
}
