package com.jellycine.data.network

import java.io.IOException
import java.io.InterruptedIOException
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

    /** A network change makes every running check obsolete. */
    fun cancelAll() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
    }

    /** One budget for a whole selection, shared by every address and redirect. */
    fun deadline(seconds: Long = 25): Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)

    private fun fetch(url: String, deadline: Long): InfoReply = client.newCall(
        Request.Builder().url(url).header("Cache-Control", "no-cache, no-store").build()
    ).also { call ->
        val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
        if (remaining <= 0) throw SocketTimeoutException()
        call.timeout().timeout(minOf(remaining, 15_000L), TimeUnit.MILLISECONDS)
    }.execute().use { response ->
        // Bound untrusted responses, including servers with unknown content length.
        val text = if (!response.isSuccessful) null else {
            val source = response.body.source()
            source.request(65537)
            if (source.buffer.size > 65536) null else source.readUtf8()
        }
        InfoReply(response.code, response.header("Location"), response.header("X-Application"), text)
    }

    fun probe(base: String, deadline: Long = deadline()): ProbeResult = try {
        val followed = followDiscovery(base) { fetch(it, deadline) }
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
                    base,
                    json.optString("ProductName"),
                    json.optString("Version")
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
    } catch (_: InterruptedIOException) {
        ProbeResult(problem = ProbeProblem.TIMEOUT)
    } catch (_: ConnectException) {
        ProbeResult(problem = ProbeProblem.REFUSED)
    } catch (_: IOException) {
        ProbeResult(problem = ProbeProblem.NETWORK)
    } catch (_: Exception) {
        ProbeResult(problem = ProbeProblem.NOT_MEDIA_SERVER)
    }
}
