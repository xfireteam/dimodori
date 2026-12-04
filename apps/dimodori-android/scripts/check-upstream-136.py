#!/usr/bin/env python3
"""Execute extracted production policies on JVM, plus SDK-free wiring contracts.

The mocks below do not emulate Android audio service, Media3 or a real server.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "phone/src/main/java/com/dimodori/app"
DATA = ROOT / "data/src/androidMain/com/jellycine/data"


def method(source, name):
    start = source.rfind("\n", 0, source.index(f"fun {name}(")) + 1
    opening = source.index("{", source.index(f"fun {name}("))
    depth = 1
    end = opening + 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end].replace("private fun", "fun")


class CompatibleFixContracts(unittest.TestCase):
    def test_audio_focus_wiring_and_pip_reporting(self):
        controller = (APP / "player/mpv/MpvPlayerController.kt").read_text()
        self.assertIn("Handler(Looper.getMainLooper())", controller)
        self.assertIn("AudioAttributes.USAGE_MEDIA", controller)
        self.assertIn("abandonAudioFocus()", method(controller, "release"))
        self.assertIn("resumeOnFocusGain = false", method(controller, "load"))
        self.assertIn("if (!startPlayback) abandonAudioFocus()", method(controller, "load"))
        vm = (APP / "ui/screens/player/PlayerViewModel.kt").read_text()
        callback = method(vm, "onPlayWhenReadyChanged")
        self.assertIn("playbackReporter.onPlaybackPauseStateChanged()", callback)
        self.assertIn("persistPosition()", callback)
        self.assertIn("val mpvStarted = mpvPlayer?.play() == true", vm)

    def test_transcodes_restart_without_appending_independent_containers(self):
        repo = (DATA / "repository/MediaRepository.kt").read_text()
        transfer = (APP / "download/Downloads.kt").read_text()
        downloads = (APP / "download/DownloadRepository.kt").read_text()
        self.assertIn("val supportsByteRangeResume: Boolean = true", repo)
        self.assertIn("supportsByteRangeResume = false", repo)
        self.assertNotIn("isTranscodeResume", repo + transfer)
        self.assertIn('requestBuilder.header("Range", "bytes=$resumeFrom-")', transfer)
        self.assertIn("val append = requestData.supportsByteRangeResume &&", transfer)
        self.assertIn("startTimeTicks = null", downloads)
        self.assertNotIn("existingBytes * 8L", downloads)

    def test_offline_subtitles_are_saved_before_download_completion(self):
        downloads = (APP / "download/DownloadRepository.kt").read_text()
        self.assertLess(downloads.index("val subtitlePaths = downloadOfflineSubtitles("),
                        downloads.index("transfer.execute("))
        self.assertIn("metadata.copy(subtitlePaths = metadata.subtitlePaths + subtitlePaths)", downloads)
        self.assertIn("storage.deleteSubtitlesForItem(itemId)", downloads)
        self.assertIn("storage.length(path) > 0L", downloads)
        metadata = (ROOT / "data/src/commonMain/com/jellycine/data/model/DownloadModels.kt").read_text()
        self.assertIn("val subtitlePaths: Map<Int, String> = emptyMap()", metadata)
        downloader = (APP / "download/OfflineSubtitleDownloader.kt").read_text()
        self.assertIn("currentCoroutineContext().ensureActive()", downloader)
        self.assertIn("temp.renameTo(target)", downloader)
        self.assertIn("temp.delete()", downloader)
        self.assertIn("20L * 1024 * 1024", downloader)
        self.assertIn("followRedirects(false)", downloads)
        vm = (APP / "ui/screens/player/PlayerViewModel.kt").read_text()
        self.assertIn(".setSubtitleConfigurations(subtitleConfigs)", vm)
        self.assertIn("if (sessionIsOfflinePlayback) {", vm)
        self.assertEqual(vm.count("getOfflineSubtitlePaths(mediaId)"), 2)
        # No racing background fetch when starting an offline video.
        self.assertNotIn("ensureOfflineSubtitles", vm)

    def test_intro_api_updated_without_unapproved_network_features(self):
        intro = (DATA / "repository/TheIntroDbClient.kt").read_text()
        self.assertIn("/v4/media?tmdb_id=", intro)
        self.assertIn("&mapping=default", intro)
        self.assertIn('@SerialName("tvdb_id")', intro)
        self.assertNotIn("/v2/media", intro)
        repo = (DATA / "repository/MediaRepository.kt").read_text()
        # Clips was approved separately after the corrections-only integration.
        # Its public requests, bounds and player ownership are checked by check-clips.py.
        for name in ("searchRemoteSubtitles(", "deleteSubtitle(", "DohDns"):
            self.assertNotIn(name, repo)


def run_jvm_checks():
    controller = (APP / "player/mpv/MpvPlayerController.kt").read_text()
    methods = "\n".join(method(controller, name) for name in (
        "play", "pause", "requestAudioFocus", "abandonAudioFocus",
        "onAudioFocusChange", "pauseForFocusLoss"))
    # The exercised state transitions below are extracted from production, not rewritten.
    harness = """
class AudioManager {
    companion object {
        const val AUDIOFOCUS_REQUEST_GRANTED = 1
        const val AUDIOFOCUS_GAIN = 1
        const val AUDIOFOCUS_LOSS = -1
        const val AUDIOFOCUS_LOSS_TRANSIENT = -2
        const val AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK = -3
    }
    var allowed = true
    var abandoned = 0
    fun requestAudioFocus(request: Any) = if (allowed) 1 else 0
    fun abandonAudioFocusRequest(request: Any) { abandoned++ }
}
class FakeMpv {
    var paused = true
    fun setPropertyBoolean(key: String, value: Boolean) { check(key == "pause"); paused = value }
}
class FakeListener(val updates: MutableList<Boolean>) {
    fun onPlayWhenReadyChanged(playing: Boolean) { updates.add(playing) }
}
class FocusController {
    var released = false
    var playWhenReady = false
    var resumeOnFocusGain = false
    var hasAudioFocus = false
    val audioManager: AudioManager? = AudioManager()
    val audioFocusRequest = Any()
    val mpv = FakeMpv()
    val updates = mutableListOf<Boolean>()
    val listener = FakeListener(updates)
""" + methods + """
}
fun main() {
    var checks = 0
    fun expect(value: Boolean) { check(value); checks++ }
    val c = FocusController()
    expect(c.play()); expect(!c.mpv.paused)
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    expect(c.mpv.paused && !c.playWhenReady && c.resumeOnFocusGain)
    // Duplicate transient/duck events must not erase the pending resume.
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
    expect(c.resumeOnFocusGain)
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    expect(c.playWhenReady && !c.mpv.paused)
    expect(c.updates == listOf(false, true))
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
    c.pause()
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    expect(!c.playWhenReady && c.mpv.paused) // User pause wins.
    expect(!c.hasAudioFocus) // A late callback cannot resurrect an abandoned request.
    c.play()
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    expect(!c.playWhenReady && c.mpv.paused) // No auto-resume after permanent loss.
    c.pause()
    c.audioManager!!.allowed = false
    expect(!c.play()); expect(c.mpv.paused && !c.playWhenReady)
    c.released = true
    c.resumeOnFocusGain = true
    c.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
    expect(!c.playWhenReady && c.mpv.paused)
    expect(!c.play())
    println("$checks production audio-focus policy checks passed")
}
"""
    compiler = shutil.which("kotlinc")
    if not compiler:
        raise RuntimeError("Kotlin compiler required; do not silently skip JVM checks")
    with tempfile.TemporaryDirectory(prefix="dimodori-136-") as tmp:
        path = Path(tmp)
        (path / "FocusChecks.kt").write_text(harness)
        subprocess.run([compiler, str(path / "FocusChecks.kt"), "-include-runtime",
                        "-d", str(path / "checks.jar")], check=True)
        subprocess.run(["java", "-jar", str(path / "checks.jar")], check=True)


def run_subtitle_request_checks():
    """Compile the actual request builder against minimal dependency doubles."""
    sources = {
        "Models.kt": """
package com.jellycine.data.model
data class BaseItemDto(val mediaSources: List<MediaSourceInfo>? = null, val mediaStreams: List<MediaStream>? = null)
data class MediaSourceInfo(val id: String? = null, val mediaStreams: List<MediaStream>? = null)
data class MediaStream(val index: Int? = null, val type: String? = "Subtitle",
    val codec: String? = "srt", val isExternal: Boolean? = true,
    val deliveryMethod: String? = null, val deliveryUrl: String? = null)
""",
        "ServerType.kt": "package com.jellycine.data.network\nenum class ServerType { EMBY, JELLYFIN }\n",
        "Urls.kt": """
package com.jellycine.data.util
fun buildServerUrl(baseUrl: String, encodedPath: String) =
    baseUrl.trimEnd('/') + "/" + encodedPath.trimStart('/')
fun getServerUrl(baseUrl: String, url: String?) =
    url?.let { java.net.URI(baseUrl.trimEnd('/') + "/").resolve(it).toString() }
""",
        "SubtitleChecks.kt": """
package com.jellycine.data.download
import com.jellycine.data.model.*
import com.jellycine.data.network.ServerType
fun main() {
    var checks = 0
    fun expect(value: Boolean) { check(value); checks++ }
    val headers = mapOf("X-Emby-Token" to "test-only")
    val id = "0123456789abcdef0123456789abcdef"
    fun requests(stream: MediaStream, type: ServerType = ServerType.JELLYFIN) =
        offlineSubtitleRequests(id, BaseItemDto(mediaStreams = listOf(stream)),
            "https://server.invalid/jellyfin", type, headers)
    val s = MediaStream(index = 2)
    val jelly = requests(s).single()
    expect(jelly.extension == "srt" && jelly.streamIndex == 2)
    expect(jelly.url.contains("/jellyfin/Videos/01234567-89ab-cdef-0123-456789abcdef/"))
    expect(jelly.headers == headers)
    val emby = requests(s, ServerType.EMBY).single()
    expect(emby.url.endsWith("Stream.vtt") && emby.extension == "vtt")
    expect(requests(s.copy(deliveryUrl = "https://other.invalid/track.srt")).isEmpty())
    expect(requests(s.copy(deliveryUrl = "//other.invalid/track.srt")).isEmpty())
    expect(requests(s.copy(deliveryUrl = "http://server.invalid/track.srt")).isEmpty())
    expect(requests(s.copy(deliveryUrl = "https://server.invalid:444/track.srt")).isEmpty())
    expect(requests(s.copy(deliveryUrl = "/tracks/a.vtt")).single().extension == "vtt")
    expect(requests(s.copy(deliveryUrl = "https://server.invalid:443/a.srt")).size == 1)
    expect(requests(s.copy(codec = "pgs")).isEmpty())
    expect(requests(s.copy(index = null)).isEmpty())
    expect(requests(s.copy(index = -1)).isEmpty())
    expect(requests(s.copy(type = "Audio")).isEmpty())
    expect(requests(s.copy(isExternal = false)).isEmpty())
    expect(requests(s.copy(codec = "ass")).single().extension == "ass")
    expect(requests(s.copy(codec = "ttml")).single().extension == "ttml")
    val duplicate = offlineSubtitleRequests(id, BaseItemDto(mediaStreams = listOf(s, s)),
        "https://server.invalid", ServerType.JELLYFIN, headers)
    expect(duplicate.size == 1)
    println("$checks production subtitle-request checks passed")
}
"""
    }
    with tempfile.TemporaryDirectory(prefix="dimodori-subtitle-") as tmp:
        path = Path(tmp)
        files = []
        for name, source in sources.items():
            file = path / name
            file.write_text(source)
            files.append(str(file))
        files.append(str(DATA / "download/OfflineSubtitleRequest.kt"))
        subprocess.run([shutil.which("kotlinc"), *files, "-include-runtime",
                        "-d", str(path / "checks.jar")], check=True)
        subprocess.run(["java", "-jar", str(path / "checks.jar")], check=True)


if __name__ == "__main__":
    run_jvm_checks()
    run_subtitle_request_checks()
    unittest.main(verbosity=2)
