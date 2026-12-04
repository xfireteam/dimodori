#!/usr/bin/env python3
"""Production subtitle logic on JVM with inert DTO/network doubles. Never contacts a real server."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "data/src"
APP = ROOT / "phone/src/main/java/com/dimodori/app"

def method(source, signature):
    start = source.index(signature)
    brace = source.index("{", start)
    level, end = 1, brace + 1
    while level:
        level += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def run_production():
    compiler = Path(shutil.which("kotlinc")).resolve()
    coroutines = compiler.parents[1] / "lib/kotlinx-coroutines-core-jvm.jar"
    with tempfile.TemporaryDirectory(prefix="subtitles-") as directory:
        d = Path(directory)
        (d / "Serialization.kt").write_text("""
package kotlinx.serialization
annotation class Serializable
annotation class SerialName(val value: String)
""")
        (d / "Models.kt").write_text("""
package com.jellycine.data.model
data class MediaStream(val type: String? = null, val index: Int? = null,
    val path: String? = null, val isExternal: Boolean? = null, val language: String? = null,
    val codec: String? = null, val title: String? = null, val isExternalUrl: Boolean? = null)
data class MediaSourceInfo(val id: String? = null, val mediaStreams: List<MediaStream>? = null,
    val isRemote: Boolean? = null)
data class BaseItemDto(val id: String? = null, val type: String? = null,
    val locationType: String? = null, val mediaSources: List<MediaSourceInfo>? = null,
    val mediaStreams: List<MediaStream>? = null)
""")
        repository = (DATA / "androidMain/com/jellycine/data/repository/MediaRepository.kt").read_text()
        (d / "BoundRepository.kt").write_text("""
package com.jellycine.data.repository
import com.jellycine.data.api.MediaServerApi
import com.jellycine.data.network.*
import com.jellycine.data.security.AuthSessionIds
import kotlinx.coroutines.CancellationException
data class Config(val logicalServerUrl: String, val userId: String, val accessToken: String?,
    val serverUrl: String = logicalServerUrl, val serverType: ServerType? = ServerType.EMBY,
    val timeoutConfig: Any? = null)
class TestMediaRepository {
    var config: Config? = Config("logical", "user", "fixture")
    var route = "lan"
    var authenticated = true
    suspend fun getSessionConfig(resolveRoute: Boolean = true) =
        config?.let { if (resolveRoute) it.copy(serverUrl = route) else it }
    suspend fun isCurrentConnectionAccount(key: String) =
        authenticated && config?.let { AuthSessionIds.buildServerId(it.logicalServerUrl, it.userId) == key } == true
""" + method(repository, "    suspend fun openSubtitleManager(") + "\n}")
        (d / "Network.kt").write_text("""
package com.jellycine.data.network
import com.jellycine.data.api.MediaServerApi
enum class ServerType { EMBY, JELLYFIN, OTHER }
class ApiHeaders { companion object { val Empty = ApiHeaders() } }
object NetworkModule {
    var factory: (String, String?) -> MediaServerApi = { _, _ -> error("unset") }
    var calls = mutableListOf<Triple<String, String?, Boolean>>()
    fun createMediaServerApi(baseUrl: String, accessToken: String?, serverType: ServerType?,
        timeoutConfig: Any?, authScopeKey: String?, allowConnectionRetry: Boolean): MediaServerApi {
        calls.add(Triple(baseUrl, accessToken, allowConnectionRetry))
        return factory(baseUrl, accessToken)
    }
}
""")
        (d / "Security.kt").write_text("""
package com.jellycine.data.security
object AuthSessionIds { fun buildServerId(url: String, user: String) = "$url|$user" }
""")
        (d / "Api.kt").write_text("""
package com.jellycine.data.api
import com.jellycine.data.model.*
import com.jellycine.data.network.*
class MediaServerApi {
    var onRead: () -> Unit = {}
    var policy = UserPolicy(isAdministrator = true)
    var item = BaseItemDto(id = "movie", type = "Movie", mediaStreams = emptyList())
    var code = 200
    var writes = 0
    suspend fun subtitleUser(user: String): ApiResponse<UserDto> {
        onRead()
        return ApiResponse(UserDto(policy = policy), code)
    }
    suspend fun subtitleItem(user: String, id: String): ApiResponse<BaseItemDto> = ApiResponse(item, code)
    suspend fun searchRemoteSubtitles(id: String, lang: String): ApiResponse<List<RemoteSubtitleInfo>> =
        ApiResponse(listOf(RemoteSubtitleInfo(id = "result")), code)
    suspend fun downloadRemoteSubtitle(item: String, id: String): ApiResponse<Unit> {
        writes++
        this.item = this.item.copy(mediaStreams = listOf(MediaStream(type = "Subtitle", index = 2,
            isExternal = true, path = "/fixture.spa.srt", language = "spa")))
        return ApiResponse(Unit, code)
    }
    suspend fun deleteSubtitle(item: String, index: Int): ApiResponse<Unit> {
        writes++
        this.item = this.item.copy(mediaStreams = emptyList())
        return ApiResponse(Unit, code)
    }
}
""")
        sources = [
            DATA / "androidMain/com/jellycine/data/repository/SubtitleManager.kt",
            DATA / "commonMain/com/jellycine/data/model/RemoteSubtitleInfo.kt",
            DATA / "commonMain/com/jellycine/data/model/UserDto.kt",
            APP / "tv/ui/screens/detail/TrackSelectorActivation.kt",
            ROOT / "scripts/SubtitleManagerChecks.kt",
            ROOT / "scripts/SubtitleBindingChecks.kt",
            DATA / "commonMain/com/jellycine/data/network/ApiResponse.kt",
            *d.glob("*.kt"),
        ]
        subprocess.run([str(compiler), *map(str, sources), "-cp", str(coroutines),
                        "-include-runtime", "-d", str(d / "checks.jar")], check=True)
        subprocess.run(["java", "-cp", f"{d / 'checks.jar'}:{coroutines}",
                        "com.jellycine.data.repository.SubtitleManagerChecksKt"], check=True)


class Contracts(unittest.TestCase):
    def test_fresh_escaped_no_cache_endpoints(self):
        api = (DATA / "commonMain/com/jellycine/data/api/MediaServerApiClient.kt").read_text()
        for endpoint in ("RemoteSearch/Subtitles/", "Videos/${itemId.encodeURLPathPart()}/Subtitles/"):
            self.assertIn(endpoint, api)
        self.assertIn('header("Cache-Control", "no-cache, no-store")', api)
        self.assertIn('parameter("_", currentTimeMillis())', api)
        self.assertGreaterEqual(api.count("fresh = true"), 5)
        self.assertIn("subtitleId.encodeURLPathPart()", api)

    def test_bound_account_and_no_retry(self):
        source = (DATA / "androidMain/com/jellycine/data/repository/MediaRepository.kt").read_text()
        start = source.index("suspend fun openSubtitleManager(")
        end = source.index("private suspend fun getApiSession()", start)
        bound = source[start:end]
        for text in ("allowConnectionRetry = false", "current.logicalServerUrl != captured.logicalServerUrl",
                     "current.accessToken != captured.accessToken", "after.accessToken != captured.accessToken",
                     "getSessionConfig(resolveRoute = false)", "getSessionConfig()",
                     "!isCurrentConnectionAccount(accountKey)"):
            self.assertIn(text, bound)
        self.assertNotIn("storageDir =", bound)
        network = (DATA / "androidMain/com/jellycine/data/network/NetworkModule.kt").read_text()
        self.assertIn(".retryOnConnectionFailure(allowConnectionRetry)", network)
        self.assertIn("append(allowConnectionRetry)", network)
        self.assertIn("builder.followRedirects(false).followSslRedirects(false)", network)

    def test_native_entry_confirmation_and_offline_isolation(self):
        ui = (APP / "ui/subtitles/ServerSubtitleEntry.kt").read_text()
        for text in ("trackSelectorActivation", "confirmFocus.requestFocus()", 'SubtitleButton("Cancelar"',
                     "pendingSnapshot = current; pending = track", "pending = null; pendingSnapshot = null",
                     "key(item.id, account)", "currentRefreshed(value.item)", "restore = true",
                     "current.canDelete && track.deletable", "current.canSearch && !blocked"):
            self.assertIn(text, ui)
        for text in ("deleteDownloadedItem", "DownloadRepository", "deleteSubtitlesForItem", "PlayerPreferences"):
            self.assertNotIn(text, ui)
        for variant in ("", "tv/"):
            detail = (APP / f"{variant}ui/screens/detail/DetailContent.kt").read_text()
            self.assertIn("ServerSubtitleEntry(item = trackItem", detail)
            self.assertIn("subtitleRefresh = it", detail)
            self.assertIn("trackItem.activeDetailMediaSources()", detail)
        actions = (APP / "tv/ui/screens/detail/DetailActions.kt").read_text()
        self.assertIn("extraActions()", actions)


if __name__ == "__main__":
    run_production()
    unittest.main(verbosity=2)
