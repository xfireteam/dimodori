#!/usr/bin/env python3
"""Execute production clip policies/loader with JVM doubles; not native UI/playback."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
DATA = ROOT / "data/src"
CORE = ROOT / "core/src/main/java/com/jellycine/player/core"
APP = ROOT / "phone/src/main/java/com/dimodori/app"
CLIPS = APP / "ui/clips"
SHARED = ROOT / "shared/src/androidMain"


def method(source, signature):
    start = source.index(signature)
    brace = source.index("{", start)
    level = 1
    end = brace + 1
    while level:
        level += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def run_production():
    compiler = Path(shutil.which("kotlinc")).resolve()
    coroutines = compiler.parents[1] / "lib/kotlinx-coroutines-core-jvm.jar"
    # The method is compiled from production; no credential constant is copied.
    api_source = (DATA / "commonMain/com/jellycine/data/api/TmdbApi.kt").read_text()
    api_method = method(api_source, "    suspend fun clipsPage(")
    stubs = {
        "Serialization.kt": """
package kotlinx.serialization
annotation class Serializable
annotation class SerialName(val value: String)
""",
        "Http.kt": """
package io.ktor.client
class Status(val value: Int)
class HttpResponse(val status: Status, val data: Any)
class HttpClient {
    var code = 200
    var data: Any = Unit
    var url = ""
    var parameters = mutableMapOf<String, Any?>()
}
""",
        "Request.kt": """
package io.ktor.client.request
import io.ktor.client.*
class Builder(val parameters: MutableMap<String, Any?>)
fun Builder.parameter(key: String, value: Any?) { parameters[key] = value }
suspend fun HttpClient.get(url: String, action: Builder.() -> Unit): HttpResponse {
    this.url = url; parameters.clear()
    Builder(parameters).action()
    return HttpResponse(Status(code), data)
}
""",
        "Body.kt": """
package io.ktor.client.call
import io.ktor.client.HttpResponse
inline fun <reified T> HttpResponse.body(): T = data as T
""",
        "Api.kt": """
package com.jellycine.data.api
import com.jellycine.data.model.toClipTitle
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.call.body
internal class TmdbApi(val client: HttpClient, val apiKey: String = "fixture") {
""" + api_method + "\n}",
        "Android.kt": """
package android.content
class Context {
    companion object { const val MODE_PRIVATE = 0 }
    private val preferences = SharedPreferences()
    fun getSharedPreferences(name: String, mode: Int) = preferences
}
class SharedPreferences {
    private val values = mutableMapOf<String, Any?>()
    private val listeners = mutableSetOf<OnSharedPreferenceChangeListener>()
    fun interface OnSharedPreferenceChangeListener {
        fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?)
    }
    fun registerOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener) { listeners.add(l) }
    fun unregisterOnSharedPreferenceChangeListener(l: OnSharedPreferenceChangeListener) { listeners.remove(l) }
    fun getInt(k: String, d: Int) = values[k] as? Int ?: d
    fun getString(k: String, d: String?) = values[k] as? String ?: d
    fun getBoolean(k: String, d: Boolean) = values[k] as? Boolean ?: d
    @Suppress("UNCHECKED_CAST")
    fun getStringSet(k: String, d: Set<String>) = values[k] as? Set<String> ?: d
    fun edit() = Editor()
    inner class Editor {
        private val changes = mutableMapOf<String, Any?>()
        fun putInt(k: String, v: Int) = apply { changes[k] = v }
        fun putString(k: String, v: String) = apply { changes[k] = v }
        fun putBoolean(k: String, v: Boolean) = apply { changes[k] = v }
        fun putStringSet(k: String, v: Set<String>) = apply { changes[k] = v }
        fun apply() {
            values.putAll(changes)
            changes.keys.forEach { k -> listeners.toList().forEach { it.onSharedPreferenceChanged(this@SharedPreferences, k) } }
        }
    }
}
"""
    }
    production = [
        DATA / "commonMain/com/jellycine/data/model/ClipFeedItem.kt",
        DATA / "commonMain/com/jellycine/data/model/TmdbClipDto.kt",
        CORE / "ShortClipPolicy.kt",
        SHARED / "com/jellycine/shared/preferences/ClipPreferences.kt",
        CLIPS / "ClipFeedController.kt", CLIPS / "ClipRemotePress.kt",
        CLIPS / "ClipPlaybackLease.kt", ROOT / "scripts/ClipChecks.kt"
    ]
    with tempfile.TemporaryDirectory(prefix="clip-checks-") as tmp:
        tmp = Path(tmp)
        for name, content in stubs.items():
            (tmp / name).write_text(content)
        sources = [str(p) for p in production] + [str(tmp / name) for name in stubs]
        subprocess.run([str(compiler), *sources, "-cp", str(coroutines), "-include-runtime",
                        "-d", str(tmp / "clips.jar")], check=True)
        subprocess.run(["java", "-cp", f"{tmp / 'clips.jar'}:{coroutines}",
                        "com.dimodori.app.ui.clips.ClipChecksKt"], check=True)


class ClipContracts(unittest.TestCase):
    def test_only_settled_visible_page_owns_player(self):
        screen = (CLIPS / "ClipsScreen.kt").read_text()
        playback = (CLIPS / "ClipPlayback.kt").read_text()
        self.assertIn("pager.settledPage == page", screen)
        self.assertIn("!pager.isScrollInProgress", screen)
        self.assertIn("if (visible && hasArea) key(clip.youtubeKey, epoch)", screen)
        self.assertIn("key(sessionKey)", screen)
        self.assertNotIn("PLAYER_POOL", screen)
        self.assertIn("Lifecycle.Event.ON_PAUSE", playback)
        self.assertIn("Lifecycle.Event.ON_STOP", playback)
        self.assertIn("onDispose {", playback)
        self.assertIn("player.clearMediaItems()", playback)
        self.assertIn("player.release()", playback)
        self.assertIn("lease.mayAttach(", playback)
        self.assertIn("coroutineContext.ensureActive()", playback)
        self.assertIn("if (latestMuted) 0f else 1f", playback)
        self.assertIn("isInPictureInPictureMode", playback)
        self.assertIn("else throw cancelled", playback)
        self.assertNotIn("reportPlayback", playback)
        self.assertNotIn("PlayerViewModel", playback)

    def test_tv_controls_do_not_extend_content_card_border(self):
        screen = (CLIPS / "ClipsScreen.kt").read_text()
        controls = (CLIPS / "ClipControls.kt").read_text()
        self.assertIn("!videoFocused || !gate.accepts", screen)
        self.assertIn("if (!it.isFocused) gate.reset()", screen)
        self.assertIn("BackHandler(enabled = !showSettings)", screen)
        self.assertIn("backFocus.requestFocus()", screen)
        self.assertIn("playFocus.requestFocus()", screen)
        self.assertIn("collectIsFocusedAsState()", controls)
        self.assertNotIn(".border(", controls + screen)
        self.assertIn("ClipSettingsDialog(", screen)
        self.assertIn("settings.copy(muted = !settings.muted)", screen)
        for platform in ("", "tv/"):
            discover = (APP / f"{platform}ui/screens/dashboard/media/Discover.kt").read_text()
            self.assertIn("ClipsScreen(", discover)
            self.assertIn("ClipsEntry(", discover)
            self.assertIn("rememberSaveable(", discover)
        tv = (APP / "tv/ui/screens/dashboard/media/Discover.kt").read_text()
        self.assertIn("focusOnAppearance = restoreClipFocus", tv)

    def test_public_requests_and_budgets(self):
        repository = (DATA / "androidMain/com/jellycine/data/repository/MediaRepository.kt").read_text()
        feed = method(repository, "    suspend fun getTrendingClips(")
        self.assertNotIn("getApiSession", feed)
        self.assertNotIn("accessToken", feed)
        self.assertIn("NetworkModule.isInternetAvailable", feed)
        remote = (CORE / "RemoteTrailerUrl.kt").read_text()
        self.assertIn("ThreadLocal<Long?>()", remote)
        self.assertIn("clipDeadline.asContextElement", remote)
        self.assertIn("call.timeout().timeout", remote)
        self.assertIn("remaining <= 0", remote)
        self.assertIn("suspend fun resolveClip(", remote)

    def test_spanish_resources_and_no_duplicate_strings(self):
        root = ET.parse(SHARED / "res/values/clips.xml").getroot()
        self.assertTrue(any(n.attrib["name"] == "clips_not_owned" for n in root))
        known = set()
        for path in (SHARED / "res/values").glob("*.xml"):
            for node in ET.parse(path).getroot():
                if node.tag == "string":
                    self.assertNotIn(node.attrib["name"], known)
                    known.add(node.attrib["name"])


if __name__ == "__main__":
    run_production()
    unittest.main(verbosity=2)
