package com.dimodori.app.ui.clips

import com.jellycine.data.model.*
import com.jellycine.data.api.TmdbApi
import com.jellycine.player.core.shortClipKey
import com.jellycine.shared.preferences.*
import io.ktor.client.HttpClient
import kotlinx.coroutines.*

fun main() = runBlocking {
    var checks = 0
    fun expect(value: Boolean) { check(value) { "Clip check ${checks + 1} failed" }; checks++ }
    val key = "Abc_123-xyz"
    expect(key.length == 11)
    expect(shortClipKey("Corazón", "Corazon · scene shorts", 35, "https://www.youtube.com/watch?v=$key") == key)
    expect(shortClipKey("Title", "Title clip", 180, "https://youtu.be/$key") == key)
    expect(shortClipKey("Title", "Title clip", 1, "https://youtube.com/shorts/$key") == key)
    expect(shortClipKey("Title", "Other movie", 10, "https://youtu.be/$key") == null)
    expect(shortClipKey("Title", "Title trailer", 181, "https://youtu.be/$key") == null)
    expect(shortClipKey("Title", "Title", 0, "https://youtu.be/$key") == null)
    expect(shortClipKey("Title", "Title", 10, "https://evil.invalid/watch?v=$key") == null)
    expect(shortClipKey("Title", "Title", 10, "http://youtube.com/watch?v=$key") == null)
    expect(shortClipKey("Title", "Title", 10, "https://u@youtube.com/watch?v=$key") == null)
    expect(shortClipKey("", "Title", 10, "https://youtu.be/$key") == null)
    expect(shortClipKey("Title", "Title", 10, "https://youtu.be/bad?x=1") == null)
    val press = ClipRemotePress()
    expect(press.event(23, down = false) == null)
    expect(press.event(23, down = true) == null)
    expect(press.event(23, down = true, repeat = 4) == null)
    expect(press.event(23, down = false) == 23)
    expect(press.event(23, down = false) == null)
    press.event(20, true)
    press.reset()
    expect(press.event(20, false) == null)
    press.event(19, true)
    expect(press.event(19, false, cancelled = true) == null)
    expect(!press.accepts(4)) // Back belongs to the local screen/dialog handler.
    val lease = ClipPlaybackLease()
    var releases = 0
    expect(lease.mayAttach(resumed = true, inPip = false))
    expect(!lease.mayAttach(resumed = false, inPip = false))
    expect(!lease.mayAttach(resumed = true, inPip = true))
    lease.release { releases++ }
    lease.release { releases++ }
    expect(releases == 1)
    expect(!lease.mayAttach(resumed = true, inPip = false)) // Late extraction after close.

    val filters = ClipFeedFilters(mediaType = "movie", excludedGenreIds = setOf(27))
    val title = TmdbClipTitle(1, title = "One", genreIds = listOf(35), backdropPath = "/a.jpg")
    expect(title.toClipTitle(filters)?.mediaType == "movie")
    expect(title.copy(adult = true).toClipTitle(filters) == null)
    expect(title.copy(id = 0).toClipTitle(filters) == null)
    expect(title.copy(mediaType = "person").toClipTitle(filters) == null)
    expect(title.copy(genreIds = listOf(27)).toClipTitle(filters) == null)
    expect(title.copy(title = "").toClipTitle(filters) == null)
    expect(title.copy(mediaType = "tv", name = "Show", title = null).toClipTitle(filters)?.title == "Show")
    expect(title.copy(backdropPath = "https://evil.invalid").toClipTitle(filters)?.backdropUrl == null)
    val http = HttpClient()
    val api = TmdbApi(http)
    http.data = TmdbClipResponse(List(12) { title.copy(id = it + 1) })
    expect(api.clipsPage(1, filters).size == 6)
    expect(http.url.endsWith("/trending/movie/week"))
    expect(http.parameters["language"] == "es-ES")
    expect(http.parameters["page"] == 1)
    api.clipsPage(2, filters.copy(mediaType = "../escape", window = "invalid", language = "../../bad"))
    expect(http.url.endsWith("/trending/all/week"))
    expect(http.parameters["language"] == "es-ES")
    expect(runCatching { api.clipsPage(11, filters) }.isFailure)
    http.code = 503
    expect(runCatching { api.clipsPage(1, filters) }.isFailure)
    http.code = 200

    val preferences = ClipPreferences(android.content.Context())
    expect(preferences.read() == ClipSettings())
    preferences.write(ClipSettings(720, "tv", "day", false, setOf(16, -1)))
    expect(preferences.read() == ClipSettings(720, "tv", "day", false, setOf(16)))
    preferences.write(ClipSettings(-2, "invalid", "invalid", true))
    expect(preferences.read() == ClipSettings())

    val sample = ClipFeedItem("1", "movie", "Title")
    var concurrent = 0
    var maxConcurrent = 0
    var titleCalls = 0
    val controller = ClipFeedController(titles = {
        titleCalls++
        List(10) { sample.copy(tmdbId = "$it", title = "$it") }
    }, search = { text ->
        concurrent++; maxConcurrent = maxOf(maxConcurrent, concurrent)
        delay(5)
        concurrent--
        listOf("Abc_123-xy$text", "not-a-youtube-id", "Abc_123-xy$text")
    })
    val first = launch { controller.loadNext() }
    yield()
    controller.loadNext() // Does not create a second load.
    first.join()
    expect(titleCalls == 1)
    expect(maxConcurrent <= 2)
    expect(controller.state.value.items.size == 6)
    expect(!controller.state.value.loading)
    controller.loadNext()
    expect(controller.state.value.items.size == 6) // Repeated YouTube IDs deduplicated.
    repeat(15) { controller.loadNext() }
    expect(titleCalls == 10)
    expect(controller.state.value.ended)
    var available = false
    val tmdbFailure = ClipFeedController(titles = {
        if (!available) throw java.io.IOException()
        listOf(sample)
    }, search = { listOf(key) })
    tmdbFailure.loadNext()
    expect(tmdbFailure.state.value.error == ClipFeedError.INTERNET_OR_TMDB)
    available = true
    tmdbFailure.loadNext()
    expect(tmdbFailure.state.value.items.size == 1 && tmdbFailure.state.value.error == null)
    val ytFailure = ClipFeedController({ listOf(sample) }, { throw java.io.IOException() })
    ytFailure.loadNext()
    expect(ytFailure.state.value.error == ClipFeedError.YOUTUBE)
    val empty = ClipFeedController({ listOf(sample) }, { emptyList() })
    empty.loadNext()
    expect(empty.state.value.error == ClipFeedError.EMPTY)
    val cancel = ClipFeedController({ listOf(sample) }, { delay(100); listOf(key) })
    val pending = launch { cancel.loadNext() }
    delay(10)
    pending.cancelAndJoin()
    expect(cancel.state.value.items.isEmpty())
    expect(!cancel.state.value.loading)
    val anotherAccount = ClipFeedController({ listOf(sample.copy(tmdbId = "other")) }, { listOf(key) })
    expect(anotherAccount.state.value.items.isEmpty())
    val bounded = ClipFeedController(titles = { page ->
        List(6) { n -> sample.copy(title = "${page * 100 + n}") }
    }, search = { text ->
        listOf((text.toInt() * 2).toString().padStart(11, '0'),
            (text.toInt() * 2 + 1).toString().padStart(11, '0'))
    })
    repeat(20) { bounded.loadNext() }
    expect(bounded.state.value.items.size == 60)
    expect(bounded.state.value.ended)
    var unavailable = false
    val partial = ClipFeedController({
        if (unavailable) throw java.io.IOException()
        listOf(sample)
    }, { listOf(key) })
    partial.loadNext()
    unavailable = true
    partial.loadNext()
    expect(partial.state.value.items.size == 1)
    expect(partial.state.value.error == ClipFeedError.INTERNET_OR_TMDB)
    println("$checks production clip checks passed (HTTP/Android preference doubles)")
}
