#!/usr/bin/env python3
"""Execute production ranking SQL in SQLite and verify native/service wiring.

Does not contact Emby, execute Android UI, or claim an APK compilation.
Requires the production TS bundle at /tmp/dimodori-weekly-top-logic.mjs.
"""
import json
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[3]
ANDROID = ROOT / "apps/dimodori-android"
APP = ANDROID / "phone/src/main/java/com/dimodori/app"
DATA = ANDROID / "data/src/androidMain/com/jellycine/data/repository"


class WeeklyTopChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        result = subprocess.check_output([
            "node", "--input-type=module", "-e",
            "import {reportingQuery} from '/tmp/dimodori-weekly-top-logic.mjs';"
            "console.log(JSON.stringify(reportingQuery(new Date('2026-12-04T20:00:00Z'))));",
        ], text=True)
        cls.query = json.loads(result)["sql"]

    def execute(self, rows):
        db = sqlite3.connect(":memory:")
        try:
            db.execute("""CREATE TABLE PlaybackActivity (
                ItemId TEXT, ItemType TEXT, UserId TEXT, DateCreated TEXT,
                PlayDuration INTEGER, PauseDuration INTEGER)""")
            db.executemany("INSERT INTO PlaybackActivity VALUES (?,?,?,?,?,?)", rows)
            return db.execute(self.query).fetchall()
        finally:
            db.close()

    def test_window_is_inclusive_start_exclusive_end_with_real_utc_conversion(self):
        def row(id_, timestamp):
            return (id_, "Movie", "user", timestamp, 150, 0)
        result = self.execute([
            row("before", "2026-11-27T19:59:59.999Z"),
            row("start", "2026-11-27T20:00:00.000Z"),
            row("inside", "2026-12-04T19:59:59Z"),
            row("end", "2026-12-04T20:00:00Z"),
            row("future", "2026-12-04T20:00:01Z"),
            row("offset", "2026-11-27T15:00:00-05:00"),
        ])
        self.assertEqual({"start", "inside", "offset"}, {r[0] for r in result})

    def test_plays_count_all_users_and_deduplicate_identical_starts(self):
        event = ("movie", "Movie", "a", "2026-12-01T20:00:00Z", 180, 0)
        result = self.execute([
            event, event,
            ("movie", "Movie", "b", "2026-12-01T20:00:00Z", 240, 0),
            ("movie", "Movie", "a", "2026-12-02T20:00:00Z", 300, 0),
        ])
        self.assertEqual([("movie", "Movie", 3)], result)

    def test_pauses_brief_opens_and_non_content_are_excluded(self):
        def row(id_, duration, paused, type_="Movie"):
            return (id_, type_, "user", "2026-12-01T20:00:00Z", duration, paused)
        result = self.execute([
            row("brief", 119, 0), row("paused", 300, 181),
            row("threshold", 300, 180), row("null-pause", 120, None),
            row("episode", 120, 0, "Episode"), row("trailer", 400, 0, "Trailer"),
        ])
        self.assertEqual({"threshold", "null-pause", "episode"}, {r[0] for r in result})

    def test_truncation_is_detectable_and_ties_are_deterministic(self):
        rows = [(f"m{i:04}", "Movie", "u", "2026-12-01T20:00:00Z", 120, 0) for i in range(2005)]
        result = self.execute(rows)
        self.assertEqual(2001, len(result))  # Parser refuses >2000, no fake partial ranking.
        self.assertEqual("m0000", result[0][0])

    def test_both_native_homes_place_rows_before_libraries(self):
        for relative in ["ui/screens/dashboard/home/Dashboard.kt", "tv/ui/screens/dashboard/home/Dashboard.kt"]:
            code = (APP / relative).read_text()
            self.assertLess(code.index('item(key = "weekly_top")'), code.index('item(key = "my_media_section")'))
            self.assertIn("accountKey = sessionSnapshot.activeServerId", code)
            self.assertIn("onItemClick = onNavigateToDetail", code)
            self.assertIn("selectedCategory == HomeCategory.HOME && isEmbyServer", code)

    def test_no_admin_token_or_untrusted_redirect_in_android(self):
        client = (DATA / "WeeklyTopClient.kt").read_text()
        ui = (APP / "ui/weeklytop/WeeklyTopSection.kt").read_text()
        self.assertIn('url.scheme != "https"', client)
        self.assertIn(".followRedirects(false).followSslRedirects(false)", client)
        self.assertNotIn("DIMODORI_WEEKLY_TOP_SERVERS", client + ui)
        self.assertNotIn("submit_custom_query", client + ui)
        self.assertIn('endsWith("/api/server-selector")', ui)
        self.assertIn('entry.getInt("rank") != index + 1', client)

    def test_old_sessions_discarded_and_permissions_rechecked_on_hydration(self):
        repo = (DATA / "MediaRepository.kt").read_text()
        body = repo.split("suspend fun getWeeklyTop(", 1)[1].split("private suspend fun getApiSession()", 1)[0]
        self.assertIn("current.accessToken != captured.accessToken", body)
        self.assertIn("current.logicalServerUrl != captured.logicalServerUrl", body)
        self.assertIn("isCurrentConnectionAccount(accountKey)", body)
        self.assertIn("allowConnectionRetry = false", body)
        self.assertIn("response.code() in listOf(403, 404)", body)
        self.assertIn("item.id != id || item.type != type", body)
        self.assertLess(body.index("val ids = WeeklyTopClient.fetch"), body.index('val movies = hydrate'))
        self.assertIn("kotlinx.coroutines.currentCoroutineContext().ensureActive()", body)
        self.assertIn("endpoint, serverId, captured.logicalServerUrl, captured.userId", body)

    def test_shared_emby_ids_are_disambiguated_without_changing_connection_policy(self):
        client = (DATA / "WeeklyTopClient.kt").read_text()
        self.assertIn("KnownServerRoutes.pairFor(logicalUrl)?.publicUrl ?: logicalUrl", client)
        self.assertIn('.put("serverAddress", serverAddress)', client)
        self.assertIn('data.optString("serverAddress") != serverAddress', client)
        route = (ROOT / "artifacts/api-server/src/routes/weekly-top.ts").read_text()
        self.assertIn("selectServer(", route)
        self.assertIn("body.data.serverAddress", route)

    def test_production_kotlin_address_mapping_keeps_six_rankings_and_lan_wan_pairs(self):
        compiler = shutil.which("kotlinc")
        self.assertIsNotNone(compiler, "kotlinc is required for the native address-policy check")
        client = (DATA / "WeeklyTopClient.kt").read_text()
        helper = "internal fun weeklyTopServerAddress(" + client.split(
            "internal fun weeklyTopServerAddress(", 1)[1].split(
            "/** Uses only the trusted", 1)[0]
        source = """package com.jellycine.data.repository
import com.jellycine.data.network.KnownServerRoutes
import com.jellycine.data.network.routeBase
class WeeklyTopProblem(val reason: String) : Exception(reason)
""" + helper + """
fun main() {
    val emby = KnownServerRoutes.pairs.take(6)
    check(emby.map { weeklyTopServerAddress(it.publicUrl) }.toSet().size == 6)
    emby.forEach { pair ->
        check(weeklyTopServerAddress(pair.localUrl) == weeklyTopServerAddress(pair.publicUrl))
        check(weeklyTopServerAddress(pair.localUrl + "/emby/") == pair.publicUrl)
        check(weeklyTopServerAddress(pair.publicUrl + "/emby/") == pair.publicUrl)
    }
    check(weeklyTopServerAddress("https://MANUAL.invalid:443/emby/") == "https://manual.invalid")
    check(weeklyTopServerAddress("https://manual.invalid/custom/") == "https://manual.invalid/custom")
    listOf("file:///private", "https://user:pass@manual.invalid", "https://manual.invalid?token=x").forEach {
        check(runCatching { weeklyTopServerAddress(it) }.exceptionOrNull() is WeeklyTopProblem)
    }
}
"""
        with tempfile.TemporaryDirectory(prefix="weekly-top-kotlin-") as tmp:
            kotlin = Path(tmp) / "WeeklyTopAddressCheck.kt"
            jar = Path(tmp) / "checks.jar"
            kotlin.write_text(source)
            policy = DATA.parent / "network/ServerRoutePolicy.kt"
            compiled = subprocess.run(
                [compiler, str(kotlin), str(policy), "-include-runtime", "-d", str(jar)],
                capture_output=True, text=True, timeout=90,
            )
            self.assertEqual(0, compiled.returncode, compiled.stderr)
            subprocess.run(["java", "-jar", str(jar)], check=True, timeout=20)

    def test_refresh_empty_error_and_tv_press_are_not_stubbed(self):
        ui = (APP / "ui/weeklytop/WeeklyTopSection.kt").read_text()
        for text in ['"Top 10 películas de la semana"', '"Top 10 series de la semana"',
                     "Lifecycle.Event.ON_RESUME", "delay(5 * 60_000L)", "state.retry",
                     "trackSelectorActivation(onClick)", "tvContentFocusOutline(",
                     'remember(accountKey, serverType)', "catch (error: CancellationException)"]:
            self.assertIn(text, ui)
        self.assertNotIn("rememberSaveable", ui)
        self.assertIn("key(accountKey)", ui)
        self.assertIn("LocalHomeImageSessionKey provides accountKey", ui)
        self.assertIn('if (isTv) item.type else null', ui)


if __name__ == "__main__":
    unittest.main()
