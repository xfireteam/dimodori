#!/usr/bin/env python3
"""SDK-free production policy/recovery execution, not a native playback test."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "data/src/androidMain/com/jellycine/data"
APP = ROOT / "phone/src/main/java/com/dimodori/app"
SHARED = ROOT / "shared/src/androidMain/com/jellycine/shared"


class ConnectionContracts(unittest.TestCase):
    def test_presets_match_transport_registry(self):
        source = (APP / "ui/screens/auth/ServerPresets.kt").read_text()
        urls = re.findall(r'"(http://[^"]+)"', source)
        registry = (DATA / "network/ServerRoutePolicy.kt").read_text()
        pairs = re.findall(r'ServerRoutePair\("([^"]+)", "([^"]+)"', registry)
        self.assertEqual(list(zip(urls[::2], urls[1::2])), pairs)

    def test_identity_is_not_transport_or_username(self):
        auth = (DATA / "repository/AuthRepository.kt").read_text()
        media = (DATA / "repository/MediaRepository.kt").read_text()
        manager = (DATA / "network/ServerConnectionManager.kt").read_text()
        self.assertEqual(auth.count("rememberAuthenticated("), 2)
        self.assertIn("saved.userId == userId", auth)
        self.assertIn("authResult.serverId", auth)
        self.assertIn("serverUrl = binding.baseUrl", media)
        self.assertIn("logicalServerUrl = serverUrl", media)
        self.assertIn("trimTrailingSlash(config.logicalServerUrl)", media)
        self.assertIn("secureSessionStore.getToken(AuthSessionIds.buildServerId(serverUrl, userId))", media)
        self.assertIn("latest[SERVER_URL_KEY] != serverUrl", media)
        self.assertIn("getSessionConfig(resolveRoute = false)", media) # Offline snapshots stay available.
        self.assertNotIn("accessToken", manager)
        self.assertIn("registerDefaultNetworkCallback", manager)
        self.assertIn("verifiedOnNetwork != epoch.get()", manager)
        self.assertIn('profile?.optString("id")', manager)
        self.assertIn('val original = discover(logical)', manager)
        probe = (DATA / "network/ServerProbe.kt").read_text()
        self.assertIn(".followRedirects(false)", probe)
        self.assertNotIn("Authorization", probe)
        self.assertNotIn("sslSocketFactory", probe)
        self.assertIn("10_000L else 30_000L", manager)
        self.assertNotIn("bindProcessToNetwork", manager)
        self.assertNotIn("DohDns", manager)

    def test_only_current_confirmed_unauthorized_session_requires_login(self):
        auth = (DATA / "repository/AuthRepository.kt").read_text()
        start = auth.index("suspend fun requestReauthentication")
        method = auth[start:auth.index("\n    }", start)]
        self.assertIn("currentServerId(preferences) == accountKey", method)
        self.assertIn("secureSessionStore.getToken(accountKey) == rejectedToken", method)
        self.assertIn('preferences[IS_AUTHENTICATED_KEY] = false', method)
        self.assertIn("auth_error_saved_session_expired", method)
        self.assertNotIn("removeToken", method)
        network = (DATA / "network/NetworkModule.kt").read_text()
        self.assertIn("response.code == 401", network)
        self.assertNotIn("response.code == 403", network)

    def test_images_and_both_players_use_verified_routes(self):
        images = (SHARED / "util/image/ImageLoaderConfig.kt").read_text()
        self.assertIn("connections.resourceUrl(", images)
        self.assertIn(".url(routedUrl)", images)
        self.assertIn("if (routedUrl == null)", images)
        self.assertIn('.removeHeader("X-Emby-Authorization")', images)
        for path in ("ui/screens/player/PlayerViewModel.kt", "tv/ui/screens/player/PlayerViewModel.kt"):
            player = (APP / path).read_text()
            self.assertIn("connectionRecovery.start(initializationBinding, mediaId)", player)
            self.assertIn("connectionRecovery.retryAfterNetworkError()", player)
            restart = player[player.index("private fun restartForConnectionChange()"):
                             player.index("fun initializePlayer(")]
            for token in ("_preferredStreamIndexes.value", ".playWhenReady", "getCurrentPosition()",
                          "releasePlayer()", "initializePlayer("):
                self.assertIn(token, restart)
        mobile = (APP / "ui/screens/player/PlayerViewModel.kt").read_text()
        self.assertIn("val engine = activePlayerEngine", mobile)
        self.assertIn("position, shouldPlay, engine", mobile)
        self.assertIn("if (playbackSession.isOfflinePlayback) return", mobile)


def run_kotlin():
    compiler = Path(shutil.which("kotlinc") or "")
    if not compiler.is_file():
        raise RuntimeError("Kotlin compiler is required")
    coroutines = compiler.resolve().parents[1] / "lib/kotlinx-coroutines-core-jvm.jar"
    with tempfile.TemporaryDirectory(prefix="server-continuity-") as tmp:
        tmp = Path(tmp)
        stubs = {
            "ConnectionBinding.kt": """
package com.jellycine.data.network
data class ConnectionBinding(val accountKey: String, val baseUrl: String)
""",
            "MediaRepository.kt": """
package com.jellycine.data.repository
import com.jellycine.data.network.ConnectionBinding
import kotlinx.coroutines.delay
class MediaRepository {
    var account = "a"
    var route = "public"
    var wait = 0L
    var fail = false
    suspend fun connectionBinding(force: Boolean): ConnectionBinding {
        delay(wait)
        if (fail) throw java.io.IOException("offline")
        return ConnectionBinding(account, route)
    }
    suspend fun isCurrentConnectionAccount(key: String) = key == account
}
""",
            "RecoveryChecks.kt": """
import com.jellycine.shared.playback.ConnectionRecovery
import com.jellycine.data.repository.MediaRepository
import com.jellycine.data.network.ConnectionBinding
import kotlinx.coroutines.*
fun main() = runBlocking {
    var checks = 0
    fun expect(v: Boolean) { check(v) { "Recovery check ${checks+1}" }; checks++ }
    val repo = MediaRepository()
    var reconnects = 0
    var failures = 0
    var playing = true
    var observedPlaying = true
    val recovery = ConnectionRecovery(repo, this, {
        reconnects++; observedPlaying = playing
    }, { failures++ })
    var stalledRestarts = 0
    var stalledFailures = 0
    val stalled = ConnectionRecovery(repo, this, { stalledRestarts++ }, { stalledFailures++ },
        isStalled = { true }, checkMillis = 10)
    repo.route = "local" // Healthy address: only the stall may restart.
    stalled.start(ConnectionBinding("a", "local"), "stuck")
    delay(600) // One restart, then the error; the loop ends there.
    expect(stalledRestarts == 1 && stalledFailures == 1)
    stalled.start(ConnectionBinding("a", "local"), "stuck") // Same video again.
    delay(600)
    expect(stalledRestarts == 1 && stalledFailures == 2) // No restart loop.
    stalled.stop()
    repo.route = "public"
    recovery.start(ConnectionBinding("a", "local"), "movie")
    expect(recovery.retryAfterNetworkError())
    expect(recovery.retryAfterNetworkError()) // One pending operation only.
    delay(50)
    expect(reconnects == 1)
    repo.wait = 100
    recovery.retryAfterNetworkError()
    playing = false
    delay(150)
    expect(!observedPlaying && reconnects == 2) // Pause while probing wins.
    recovery.retryAfterNetworkError()
    recovery.stop() // Close invalidates pending result.
    delay(150)
    expect(reconnects == 2)
    recovery.start(ConnectionBinding("a", "local"), "movie")
    recovery.retryAfterNetworkError()
    repo.account = "b"
    delay(150)
    expect(reconnects == 2) // Never apply another account's result.
    repo.account = "a"
    repo.wait = 0
    recovery.retryAfterNetworkError()
    delay(50)
    expect(reconnects == 3)
    expect(!recovery.retryAfterNetworkError()) // Three reconnections/minute.
    recovery.start(ConnectionBinding("a", "local"), "another-movie")
    repo.fail = true
    expect(recovery.retryAfterNetworkError())
    delay(50)
    expect(failures == 1)
    recovery.stop()
    expect(!recovery.retryAfterNetworkError())
    recovery.start(null)
    expect(!recovery.retryAfterNetworkError()) // Offline playback is not routed.
    recovery.stop()
    println("$checks production recovery checks passed")
}
"""
        }
        for name, source in stubs.items():
            (tmp / name).write_text(source)
        policy = DATA / "network/ServerRoutePolicy.kt"
        subprocess.run([str(compiler), str(policy), str(ROOT / "scripts/ServerConnectionChecks.kt"),
                        "-include-runtime", "-d", str(tmp / "policy.jar")], check=True)
        subprocess.run(["java", "-jar", str(tmp / "policy.jar")], check=True)
        sources = [str(tmp / name) for name in stubs]
        sources.append(str(SHARED / "playback/ConnectionRecovery.kt"))
        subprocess.run([str(compiler), *sources, "-cp", str(coroutines), "-include-runtime",
                        "-d", str(tmp / "recovery.jar")], check=True)
        subprocess.run(["java", "-cp", f"{tmp / 'recovery.jar'}:{coroutines}", "RecoveryChecksKt"], check=True)


if __name__ == "__main__":
    run_kotlin()
    unittest.main(verbosity=2)
