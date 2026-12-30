package com.jellycine.data.network

import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Messages are fixed text: they never carry URLs, tokens or response bodies. */
enum class ProbeProblem(val message: String) {
    CERTIFICATE("El certificado HTTPS no es válido."),
    TLS("El servidor no ofrece HTTPS en ese puerto."),
    DNS("No se pudo resolver el dominio."),
    TIMEOUT("El servidor tardó demasiado en responder."),
    REFUSED("El servidor rechazó la conexión."),
    NETWORK("No hay conexión con el servidor."),
    HTTP("El servidor respondió con un error HTTP."),
    REDIRECT("Se bloqueó una redirección no segura o repetida."),
    NOT_MEDIA_SERVER("La dirección no corresponde a un servidor compatible.")
}

data class ProbeResult(
    val proof: RouteProof? = null,
    val problem: ProbeProblem? = null,
    val httpCode: Int? = null
) {
    val message: String?
        get() = problem?.let { if (httpCode != null) "${it.message} (HTTP $httpCode)" else it.message }
}

private class InfoReply(
    code: Int, location: String?, val application: String?, val text: String?
) : DiscoveryReply(code, location)

/** Public, unauthenticated server identification. Certificates are validated by OkHttp. */
object ServerProbe {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun evictConnections() = client.connectionPool.evictAll()

    private fun fetch(url: String): InfoReply = client.newCall(
        Request.Builder().url(url).header("Cache-Control", "no-cache, no-store").build()
    ).execute().use { response ->
        // Bound untrusted responses, including servers with unknown content length.
        val text = if (!response.isSuccessful) null else {
            val source = response.body.source()
            source.request(65537)
            if (source.buffer.size > 65536) null else source.readUtf8()
        }
        InfoReply(response.code, response.header("Location"), response.header("X-Application"), text)
    }

    fun probe(base: String): ProbeResult = try {
        val followed = followDiscovery(base, ::fetch)
        if (followed == null) ProbeResult(problem = ProbeProblem.REDIRECT) else {
            val (finalBase, reply) = followed
            if (reply.code !in 200..299) {
                ProbeResult(problem = ProbeProblem.HTTP, httpCode = reply.code)
            } else {
                val json = JSONObject(reply.text.orEmpty())
                val id = json.optString("Id").trim()
                val type = routeServerType(json.optString("ProductName"), reply.application,
                    json.optString("Version"))
                if (id.isBlank() || id == "null" || type == null) {
                    ProbeResult(problem = ProbeProblem.NOT_MEDIA_SERVER)
                } else ProbeResult(RouteProof(
                    finalBase, id, type,
                    listOf(json.optString("LocalAddress"), json.optString("WanAddress"))
                        .filter { it.isNotBlank() },
                    json.optString("ServerName"),
                    base
                ))
            }
        }
    } catch (error: SSLException) {
        val certificate = error is SSLPeerUnverifiedException ||
            generateSequence<Throwable>(error) { it.cause }.any { it is CertificateException }
        ProbeResult(problem = if (certificate) ProbeProblem.CERTIFICATE else ProbeProblem.TLS)
    } catch (_: UnknownHostException) {
        ProbeResult(problem = ProbeProblem.DNS)
    } catch (_: SocketTimeoutException) {
        ProbeResult(problem = ProbeProblem.TIMEOUT)
    } catch (_: ConnectException) {
        ProbeResult(problem = ProbeProblem.REFUSED)
    } catch (_: IOException) {
        ProbeResult(problem = ProbeProblem.NETWORK)
    } catch (_: Exception) {
        ProbeResult(problem = ProbeProblem.NOT_MEDIA_SERVER)
    }
}
