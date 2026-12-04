package com.jellycine.data.repository

import com.jellycine.data.api.MediaServerApi
import com.jellycine.data.network.*

/** Executes the actual repository opening/binding method extracted by the Python runner. */
suspend fun runBindingChecks(): Int {
    var checks = 0
    fun test(value: Boolean, message: String) { check(value) { message }; checks++ }
    suspend fun rejected(message: String, action: suspend () -> Unit) {
        test(runCatching { action() }.isFailure, message)
    }
    val repo = TestMediaRepository()
    val api = MediaServerApi()
    NetworkModule.factory = { _, _ -> api }
    NetworkModule.calls.clear()
    rejected("wrong account cannot open") { repo.openSubtitleManager("other", "movie") }
    val manager = repo.openSubtitleManager("logical|user", "movie")
    manager.search("spa")
    test(NetworkModule.calls.all { it.first == "lan" && it.second == "fixture" && !it.third },
        "captured credentials on verified LAN, connection retries disabled")
    repo.route = "wan"
    test(manager.add("result").verified, "same account can add after route changes")
    test(NetworkModule.calls.last().first == "wan", "new request uses WAN")
    val state = manager.refresh()
    repo.config = repo.config!!.copy(accessToken = "new-fixture")
    rejected("rotated token invalidates prior confirmation") { manager.delete(state.tracks.single(), state) }
    test(api.writes == 1, "no delete under replaced token")
    repo.config = Config("logical", "user", "fixture")
    val active = repo.openSubtitleManager("logical|user", "movie")
    active.search("spa")
    repo.config = Config("another-logical", "user", "fixture")
    rejected("server switch invalidates result") { active.add("result") }
    test(api.writes == 1, "no cross-server write")
    repo.config = Config("logical", "different-user", "fixture")
    rejected("user switch invalidates reads") { active.refresh() }
    repo.config = Config("logical", "user", "fixture")
    repo.authenticated = false
    rejected("signed-out account cannot reopen") { repo.openSubtitleManager("logical|user", "movie") }
    repo.authenticated = true
    val late = repo.openSubtitleManager("logical|user", "movie")
    api.onRead = { repo.config = repo.config!!.copy(userId = "changed-during-request") }
    rejected("late response discarded after switch") { late.refresh() }
    test(api.writes == 1, "late read cannot mutate")
    api.onRead = {}
    repo.config = Config("logical", "user", "fixture")
    api.code = 403
    val denied = repo.openSubtitleManager("logical|user", "movie")
    val problem = runCatching { denied.refresh() }.exceptionOrNull()
    test(problem is HttpStatusException && problem.statusCode == 403, "403 preserved for denial UI")
    api.code = 404
    val missing = runCatching { denied.refresh() }.exceptionOrNull()
    test(missing is HttpStatusException && missing.statusCode == 404, "unsupported endpoint not empty success")
    repo.config = null
    rejected("missing session rejects reads") { denied.refresh() }
    return checks
}
