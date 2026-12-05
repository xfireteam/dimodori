package com.jellycine.data.repository

import com.jellycine.data.model.BaseItemDto
import com.jellycine.data.network.KnownServerRoutes
import com.jellycine.data.network.routeBase
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

data class WeeklyTopItem(val item: BaseItemDto, val rank: Int)
data class WeeklyTopData(
    val movies: List<WeeklyTopItem>,
    val series: List<WeeklyTopItem>,
    val generatedAt: String,
)
internal data class WeeklyTopIds(
    val movies: List<String>, val series: List<String>, val generatedAt: String,
)
class WeeklyTopProblem(val reason: String) : Exception(reason)

/** Use the selector's explicit LAN/WAN pair, not the cloned public Emby ID. */
internal fun weeklyTopServerAddress(logicalUrl: String): String =
    routeBase(KnownServerRoutes.pairFor(logicalUrl)?.publicUrl ?: logicalUrl)
        ?.removeSuffix("/emby") ?: throw WeeklyTopProblem("configuration")

/** Uses only the trusted, build-configured HTTPS service, never an Emby-provided URL. */
internal object WeeklyTopClient {
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(55, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS).build()
    private val idPattern = Regex("[A-Za-z0-9-]{1,128}")

    fun fetch(
        endpoint: String, serverId: String, logicalServerUrl: String, userId: String, token: String,
    ): WeeklyTopIds {
        val url = endpoint.toHttpUrlOrNull() ?: throw WeeklyTopProblem("configuration")
        if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null || !url.encodedPath.endsWith("/api/weekly-top")) {
            throw WeeklyTopProblem("configuration")
        }
        if (!idPattern.matches(serverId) || !idPattern.matches(userId) || token.isBlank()) {
            throw WeeklyTopProblem("session")
        }
        val serverAddress = weeklyTopServerAddress(logicalServerUrl)
        val body = JSONObject().put("serverId", serverId).put("serverAddress", serverAddress)
            .put("userId", userId)
            .toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url).post(body).header("X-Emby-Token", token).build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw WeeklyTopProblem(when (response.code) {
                401, 403 -> "session"
                404, 409, 503 -> "configuration"
                429 -> "busy"
                else -> "unavailable"
            })
            val source = response.body?.source() ?: throw WeeklyTopProblem("response")
            if (source.request(256_001)) throw WeeklyTopProblem("response")
            val data = JSONObject(source.readUtf8())
            if (data.optString("serverId") != serverId) throw WeeklyTopProblem("response")
            if (data.optString("serverAddress") != serverAddress) throw WeeklyTopProblem("response")
            fun ids(name: String): List<String> {
                val entries = data.getJSONArray(name)
                if (entries.length() > 10) throw WeeklyTopProblem("response")
                val ids = (0 until entries.length()).map { index ->
                    val entry = entries.getJSONObject(index)
                    val id = entry.getString("id")
                    if (!idPattern.matches(id) || entry.getInt("rank") != index + 1) {
                        throw WeeklyTopProblem("response")
                    }
                    id
                }
                if (ids.distinct().size != ids.size) throw WeeklyTopProblem("response")
                return ids
            }
            WeeklyTopIds(ids("movies"), ids("series"), data.getString("generatedAt"))
        }
    }
}
