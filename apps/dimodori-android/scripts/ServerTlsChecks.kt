// Runs the production probe against throwaway local TLS servers (see check-server-tls.py).
import com.jellycine.data.network.*
import com.sun.net.httpserver.*
import java.net.*
import java.security.KeyStore
import java.io.File
import javax.net.ssl.*
var n = 0
fun expect(v: Boolean, what: String) { check(v) { what }; println("PASS $what"); n++ }
val body = """{"Id":"x","Version":"4.9","ServerName":"S1"}""".toByteArray()
fun handler(redirect: String? = null) = HttpHandler { e ->
    expect0(e)
    if (redirect != null) { e.responseHeaders.add("Location", redirect); e.sendResponseHeaders(308, -1) }
    else { e.sendResponseHeaders(200, body.size.toLong()); e.responseBody.write(body) }
    e.close()
}
fun expect0(e: HttpExchange) { check(e.requestMethod == "GET" && e.requestHeaders.keys.none { it.equals("Authorization", true) }) }
fun https(file: String): HttpsServer {
    val ks = KeyStore.getInstance("PKCS12").apply { File(file).inputStream().use { load(it, "changeit".toCharArray()) } }
    val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "changeit".toCharArray()) }
    val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
    return HttpsServer.create(InetSocketAddress("localhost", 0), 0).apply { httpsConfigurator = HttpsConfigurator(ctx); createContext("/", handler()); start() }
}
fun main() {
    val good = https("good.p12"); val expired = https("expired.p12")
    val g = "https://localhost:${good.address.port}"
    expect(ServerProbe.probe(g).proof?.baseUrl == g, "direct HTTPS")
    expect(ServerProbe.probe("https://localhost:${expired.address.port}").problem == ProbeProblem.CERTIFICATE, "expired certificate rejected")
    expect(ServerProbe.probe("https://127.0.0.1:${good.address.port}").problem == ProbeProblem.CERTIFICATE, "wrong hostname rejected")
    // 308 from HTTP to HTTPS on one port needs a front that speaks both; here two ports must be refused.
    val plain = HttpServer.create(InetSocketAddress("localhost", 0), 0).apply { createContext("/", handler("$g/System/Info/Public")); start() }
    expect(ServerProbe.probe("http://localhost:${plain.address.port}").problem == ProbeProblem.REDIRECT, "redirect to another port blocked")
    // Same-port 308: one socket that relays TLS to the HTTPS server and answers plain HTTP with 308.
    val mux = ServerSocket(0, 50, InetAddress.getByName("localhost"))
    kotlin.concurrent.thread(isDaemon = true) {
        while (true) {
            val s = mux.accept()
            kotlin.concurrent.thread(isDaemon = true) {
                val input = java.io.PushbackInputStream(s.getInputStream()); val first = input.read(); input.unread(first)
                if (first == 0x16) {
                    val t = Socket("localhost", good.address.port)
                    kotlin.concurrent.thread(isDaemon = true) { runCatching { input.copyTo(t.getOutputStream()) } }
                    runCatching { t.getInputStream().copyTo(s.getOutputStream()) }; s.close()
                } else {
                    input.bufferedReader().let { r -> while (!r.readLine().isNullOrEmpty()) {} }
                    s.getOutputStream().write("HTTP/1.1 308 Permanent Redirect\r\nLocation: https://localhost:${mux.localPort}/System/Info/Public\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); s.close()
                }
            }
        }
    }
    expect(ServerProbe.probe("http://localhost:${mux.localPort}").proof?.baseUrl == "https://localhost:${mux.localPort}", "308 HTTP to HTTPS on the same port")
    val silent = ServerSocket(0, 50, InetAddress.getByName("localhost"))
    val start = System.nanoTime()
    expect(ServerProbe.probe("http://localhost:${silent.localPort}", ServerProbe.deadline(2)).problem == ProbeProblem.TIMEOUT &&
        (System.nanoTime() - start) / 1e9 < 4, "global deadline enforced")
    kotlin.concurrent.thread { Thread.sleep(500); ServerProbe.cancelAll() }
    val began = System.nanoTime()
    expect(ServerProbe.probe("http://localhost:${silent.localPort}").proof == null && (System.nanoTime() - began) / 1e9 < 3, "network change cancels a running check")
    println("$n TLS checks passed"); kotlin.system.exitProcess(0)
}
