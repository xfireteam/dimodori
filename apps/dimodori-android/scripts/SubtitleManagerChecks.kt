package com.jellycine.data.repository

import com.jellycine.data.model.*
import com.dimodori.app.tv.ui.screens.detail.TrackSelectorActivation
import kotlinx.coroutines.*

private class Fixture : SubtitleGateway {
    var currentPolicy: UserPolicy? = UserPolicy(enableSubtitleManagement = true, enableSubtitleDownloading = true)
    var currentItem = BaseItemDto(id = "movie", type = "Movie", mediaStreams = emptyList())
    var entries = listOf(RemoteSubtitleInfo(id = "provider_result", name = "Prueba"))
    var additions = 0
    var deletions = 0
    var failSearch = false
    var failRead = false
    var failWrite = false
    var cancelled = false
    var pendingSearch: CompletableDeferred<Unit>? = null
    var afterAdd: () -> Unit = {}
    var afterDelete: () -> Unit = {}
    override suspend fun policy(): UserPolicy? {
        if (cancelled) throw CancellationException("changed")
        return currentPolicy
    }
    override suspend fun item(): BaseItemDto {
        if (failRead) error("read")
        return currentItem
    }
    override suspend fun search(language: String): List<RemoteSubtitleInfo> {
        pendingSearch?.await()
        if (failSearch) error("provider")
        return entries
    }
    override suspend fun add(id: String) {
        additions++
        afterAdd()
        if (failWrite) error("response_lost")
    }
    override suspend fun delete(index: Int) {
        deletions++
        afterDelete()
        if (failWrite) error("response_lost")
    }
}

fun main() = runBlocking {
    var checks = 0
    fun checkThat(value: Boolean, label: String) {
        check(value) { label }; checks++
    }
    suspend fun fails(label: String, block: suspend () -> Unit) {
        checkThat(runCatching { block() }.isFailure, label)
    }
    fun track(index: Int = 2, path: String? = "/test.spa.srt", external: Boolean = true,
              language: String = "spa", externalUrl: Boolean = false) = MediaStream(
        type = "Subtitle", index = index, path = path, isExternal = external,
        language = language, codec = "srt", isExternalUrl = externalUrl)
    fun fixture(vararg tracks: MediaStream): Pair<Fixture, SubtitleManager> {
        val f = Fixture()
        f.currentItem = f.currentItem.copy(mediaStreams = tracks.toList())
        return f to SubtitleManager(f, true)
    }

    val (f, manager) = fixture(track(), track(3, "/internal", false))
    var state = manager.refresh()
    checkThat(state.canSearch && state.canDelete, "explicit permissions")
    checkThat(state.tracks[0].deletable && !state.tracks[1].deletable, "external files only")
    f.currentPolicy = null
    state = manager.refresh()
    checkThat(!state.canSearch && !state.canDelete, "missing policy fails closed")
    f.currentPolicy = UserPolicy()
    checkThat(!manager.refresh().canSearch, "absent permission not implicitly granted")
    fails("no search without permission") { manager.search("spa") }
    f.currentPolicy = UserPolicy(enableSubtitleDownloading = true)
    state = manager.refresh()
    checkThat(state.canSearch && !state.canDelete, "download-only account")
    f.currentPolicy = UserPolicy(isAdministrator = true)
    checkThat(manager.refresh().canDelete, "administrator")
    f.currentPolicy = UserPolicy(isAdministrator = true, isDisabled = true)
    checkThat(!manager.refresh().canDelete, "disabled admin")
    f.currentPolicy = UserPolicy(isAdministrator = true)
    checkThat(!SubtitleManager(f, false).refresh().canSearch, "unknown server")
    for (type in listOf("Series", "Season", "BoxSet", null)) {
        f.currentItem = f.currentItem.copy(type = type)
        checkThat(!manager.refresh().canSearch, "unsupported item $type")
    }
    f.currentItem = f.currentItem.copy(type = "Episode", locationType = "Virtual")
    checkThat(!manager.refresh().canDelete, "virtual item")
    f.currentItem = f.currentItem.copy(locationType = "Remote")
    checkThat(!manager.refresh().canSearch, "remote item")
    f.currentItem = f.currentItem.copy(locationType = "FileSystem")
    checkThat(manager.refresh().canSearch, "episode supported")

    for (bad in listOf(track(path = null), track(path = ""), track(index = -1),
        track(externalUrl = true), track(path = "https://cdn/sub.srt"), track(external = false))) {
        f.currentItem = f.currentItem.copy(mediaStreams = listOf(bad))
        checkThat(!manager.refresh().tracks.single().deletable, "unsafe track")
    }
    f.currentItem = f.currentItem.copy(mediaStreams = listOf(track(), track(path = "/other")))
    checkThat(manager.refresh().tracks.none { it.deletable }, "duplicate indices")
    f.currentItem = f.currentItem.copy(mediaSources = listOf(
        MediaSourceInfo("a", listOf(track())), MediaSourceInfo("b", listOf(track()))))
    checkThat(manager.refresh().tracks.size == 2 && manager.refresh().tracks.none { it.deletable },
        "multiple versions not deletable by ambiguous item endpoint")
    checkThat(!manager.refresh().canSearch, "ambiguous sources cannot receive a provider write")
    f.currentItem = f.currentItem.copy(mediaSources = listOf(MediaSourceInfo("remote", listOf(track()), true)))
    checkThat(!manager.refresh().tracks.single().deletable, "remote source not deletable")

    val (add, adding) = fixture()
    fails("unsearched id") { adding.add("forged") }
    fails("invalid language") { adding.search("../../") }
    add.entries = listOf(RemoteSubtitleInfo(), RemoteSubtitleInfo(id = ""),
        RemoteSubtitleInfo(id = "a"), RemoteSubtitleInfo(id = "a"), RemoteSubtitleInfo(id = "b"))
    checkThat(adding.search("spa").map { it.id } == listOf("a", "b"), "clean/dedup results")
    add.failSearch = true
    fails("provider failure") { adding.search("spa") }
    fails("failed search clears old IDs") { adding.add("a") }
    add.failSearch = false
    add.entries = (1..150).map { RemoteSubtitleInfo(id = "$it") }
    checkThat(adding.search("spa").size == 100, "bounded result list")
    add.afterAdd = { add.currentItem = add.currentItem.copy(mediaStreams = listOf(track())) }
    checkThat(adding.add("1").verified, "new external language track verified")
    checkThat(add.additions == 1, "one mutation")
    fails("consumed result not reusable") { adding.add("1") }

    val (empty, noAdded) = fixture()
    noAdded.search("spa")
    checkThat(!noAdded.add("provider_result").verified, "204 without new track not success")
    fails("uncertain write cannot retry") { noAdded.search("spa"); noAdded.add("provider_result") }
    checkThat(empty.additions == 1, "no implicit retry")
    val (wrong, wrongLanguage) = fixture()
    wrong.afterAdd = { wrong.currentItem = wrong.currentItem.copy(mediaStreams = listOf(track(language = "eng"))) }
    wrongLanguage.search("spa")
    checkThat(!wrongLanguage.add("provider_result").verified, "wrong language not credited")
    val (old, duplicate) = fixture(track())
    duplicate.search("spa")
    checkThat(!duplicate.add("provider_result").verified, "preexisting track not credited")
    val (embedded, integrated) = fixture()
    embedded.afterAdd = { embedded.currentItem = embedded.currentItem.copy(mediaStreams = listOf(track(external = false))) }
    integrated.search("spa")
    checkThat(!integrated.add("provider_result").verified, "new embedded track not credited")
    val (lost, responseLost) = fixture()
    lost.failWrite = true
    responseLost.search("spa")
    fails("lost response explicit failure") { responseLost.add("provider_result") }
    responseLost.search("spa")
    fails("lost response not replayed") { responseLost.add("provider_result") }
    checkThat(lost.additions == 1, "ambiguous write sent once")

    val (deletingFixture, deleting) = fixture(track())
    state = deleting.refresh()
    deletingFixture.afterDelete = { deletingFixture.currentItem = deletingFixture.currentItem.copy(mediaStreams = emptyList()) }
    checkThat(deleting.delete(state.tracks.single(), state).verified, "delete verified by path absence")
    checkThat(deletingFixture.deletions == 1, "one delete")
    fails("stale repeated confirmation") { deleting.delete(state.tracks.single(), state) }
    checkThat(deletingFixture.deletions == 1, "no repeat delete dispatch")

    val (shifted, shiftManager) = fixture(track())
    state = shiftManager.refresh()
    shifted.currentItem = shifted.currentItem.copy(mediaStreams = listOf(track(index = 4)))
    fails("shifted index requires new confirmation") { shiftManager.delete(state.tracks.single(), state) }
    checkThat(shifted.deletions == 0, "shifted index cannot delete another track")
    shifted.currentItem = shifted.currentItem.copy(mediaStreams = listOf(track()))
    shifted.currentPolicy = UserPolicy(enableSubtitleDownloading = true)
    fails("permission revoked before confirmation") { shiftManager.delete(state.tracks.single(), state) }
    checkThat(shifted.deletions == 0, "revoked permission no dispatch")

    val (unchanged, notDeleted) = fixture(track())
    state = notDeleted.refresh()
    checkThat(!notDeleted.delete(state.tracks.single(), state).verified, "204 delete unchanged not success")
    fails("unverified delete not retried") { notDeleted.delete(state.tracks.single(), state) }
    checkThat(unchanged.deletions == 1, "no automatic destructive replay")

    val (changedAccount, session) = fixture()
    session.search("spa"); changedAccount.cancelled = true
    fails("account changed invalidates mutation") { session.add("provider_result") }
    checkThat(changedAccount.additions == 0, "no write after account cancellation")

    val (parallel, concurrent) = fixture()
    val wait = CompletableDeferred<Unit>(); parallel.pendingSearch = wait
    val job = async { concurrent.search("spa") }; yield()
    fails("coalesce parallel operations") { concurrent.search("spa") }
    fails("no concurrent writes while searching") { concurrent.add("provider_result") }
    wait.complete(Unit); job.await()
    checkThat(parallel.additions == 0, "parallel guard prevented write")

    val (unreadable, readFailure) = fixture()
    unreadable.failRead = true
    fails("read failure not shown as empty tracks") { readFailure.refresh() }
    unreadable.failRead = false
    checkThat(readFailure.refresh().tracks.isEmpty(), "read retry usable")
    val gate = TrackSelectorActivation()
    checkThat(!gate.keyUp(23, false), "inherited release ignored")
    gate.keyDown(23, 0); gate.keyDown(23, 1); gate.keyDown(23, 2)
    checkThat(gate.keyUp(23, false), "complete held press once")
    checkThat(!gate.keyUp(23, false), "repeated release ignored")
    gate.keyDown(23, 2)
    checkThat(!gate.keyUp(23, false), "inherited repeat ignored")
    gate.keyDown(66, 0)
    checkThat(!gate.keyUp(66, true), "cancelled press ignored")
    gate.keyDown(23, 0); gate.reset()
    checkThat(!gate.keyUp(23, false), "focus loss resets press")
    checkThat(SubtitleManager.languages["spa"] == "Español", "Spanish available")
    checks += runBindingChecks()
    println("$checks subtitle production checks passed (JVM with DTO/gateway doubles).")
}
