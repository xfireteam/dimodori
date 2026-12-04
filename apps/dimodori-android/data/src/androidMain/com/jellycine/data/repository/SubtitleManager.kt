package com.jellycine.data.repository

import com.jellycine.data.model.BaseItemDto
import com.jellycine.data.model.MediaStream
import com.jellycine.data.model.RemoteSubtitleInfo
import com.jellycine.data.model.UserPolicy
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout

/** Each gateway call revalidates the captured logical account and resolves its current route. */
interface SubtitleGateway {
    suspend fun policy(): UserPolicy?
    suspend fun item(): BaseItemDto
    suspend fun search(language: String): List<RemoteSubtitleInfo>
    suspend fun add(id: String)
    suspend fun delete(index: Int)
}

data class ServerSubtitle(val stream: MediaStream, val sourceId: String?, val unambiguous: Boolean) {
    // Paths are used only for identity comparisons, never displayed or requested as URLs.
    val identity: List<String?> get() = listOf(sourceId, stream.path, stream.language, stream.codec, stream.title)
    val deletable: Boolean get() = unambiguous && stream.isExternal == true &&
        stream.isExternalUrl != true && (stream.index ?: -1) >= 0 &&
        !stream.path.isNullOrBlank() && !stream.path.orEmpty().contains("://")
}

data class SubtitleSnapshot(
    val item: BaseItemDto,
    val tracks: List<ServerSubtitle>,
    val canSearch: Boolean,
    val canDelete: Boolean
)

data class SubtitleMutation(val snapshot: SubtitleSnapshot, val verified: Boolean)

class SubtitleProblem(val reason: String) : Exception(reason)

/** No optimistic mutation, no automatic retry of a mutation, no coupling to offline downloads. */
class SubtitleManager(private val gateway: SubtitleGateway, private val supported: Boolean) {
    private val mutex = Mutex()
    private var allowedResults = emptyMap<String, String>()
    private var mutationUncertain = false

    companion object {
        val languages = linkedMapOf(
            "spa" to "Español", "eng" to "English", "por" to "Português",
            "fre" to "Français", "ger" to "Deutsch", "ita" to "Italiano",
            "jpn" to "日本語", "kor" to "한국어", "chi" to "中文",
            "ara" to "العربية", "rus" to "Русский", "hin" to "हिन्दी",
            "dut" to "Nederlands", "pol" to "Polski", "tur" to "Türkçe",
            "swe" to "Svenska", "nor" to "Norsk", "dan" to "Dansk",
            "fin" to "Suomi", "ces" to "Čeština", "ell" to "Ελληνικά",
            "ron" to "Română", "hun" to "Magyar", "ukr" to "Українська",
            "heb" to "עברית", "ind" to "Bahasa Indonesia", "vie" to "Tiếng Việt",
            "tha" to "ไทย", "tam" to "தமிழ்", "tel" to "తెలుగు",
            "mal" to "മലയാളം", "kan" to "ಕನ್ನಡ", "ben" to "বাংলা",
            "mar" to "मराठी", "per" to "فارسی"
        )
        private fun languageMatches(actual: String?, expected: String) =
            actual?.lowercase() in when (expected) {
                "spa" -> setOf("spa", "es")
                "eng" -> setOf("eng", "en")
                "fre" -> setOf("fre", "fra", "fr")
                "ger" -> setOf("ger", "deu", "de")
                "por" -> setOf("por", "pt")
                else -> setOf(expected)
            }
    }

    private suspend fun snapshot(): SubtitleSnapshot {
        val policy = gateway.policy()
        val item = gateway.item()
        val sources = item.mediaSources.orEmpty()
        val oneSource = sources.size <= 1
        val raw = if (sources.any { !it.mediaStreams.isNullOrEmpty() }) {
            sources.flatMap { source ->
                source.mediaStreams.orEmpty().filter { it.type == "Subtitle" }
                    .map { ServerSubtitle(it, source.id, oneSource && source.isRemote != true) }
            }
        } else item.mediaStreams.orEmpty().filter { it.type == "Subtitle" }
            .map { ServerSubtitle(it, sources.singleOrNull()?.id, oneSource) }
        val tracks = raw.map { track ->
            track.copy(unambiguous = track.unambiguous &&
                raw.count { it.stream.index == track.stream.index } == 1)
        }
        val eligible = supported && oneSource && sources.none { it.isRemote == true } &&
            item.type in setOf("Movie", "Episode") &&
            item.locationType !in setOf("Virtual", "Remote") && policy?.isDisabled != true
        val manage = eligible && (policy?.isAdministrator == true || policy?.enableSubtitleManagement == true)
        return SubtitleSnapshot(item, tracks,
            eligible && (manage || policy?.enableSubtitleDownloading == true), manage)
    }

    private suspend fun <T> exclusive(block: suspend () -> T): T {
        if (!mutex.tryLock()) throw SubtitleProblem("busy")
        try { return withTimeout(90_000) { block() } }
        catch (_: TimeoutCancellationException) { throw SubtitleProblem("timeout") }
        finally { mutex.unlock() }
    }

    suspend fun refresh(): SubtitleSnapshot = exclusive { snapshot() }

    suspend fun search(language: String): List<RemoteSubtitleInfo> = exclusive {
        allowedResults = emptyMap()
        if (language !in languages) throw SubtitleProblem("language")
        if (!snapshot().canSearch) throw SubtitleProblem("denied")
        val results = gateway.search(language).filter { !it.id.isNullOrBlank() }
            .distinctBy { it.id }.take(100)
        allowedResults = results.associate { it.id!! to language }
        results
    }

    suspend fun add(id: String): SubtitleMutation = exclusive {
        if (mutationUncertain) throw SubtitleProblem("uncertain")
        val language = allowedResults[id] ?: throw SubtitleProblem("search_again")
        val before = snapshot()
        if (!before.canSearch) throw SubtitleProblem("denied")
        // Consume before dispatch: neither a double click nor a timeout retries the write.
        allowedResults = emptyMap()
        mutationUncertain = true
        gateway.add(id)
        val result = verify { next ->
            next.tracks.any { track ->
                track.stream.isExternal == true && languageMatches(track.stream.language, language) &&
                    before.tracks.none { it.identity == track.identity }
            }
        }
        if (result.verified) mutationUncertain = false
        result
    }

    suspend fun delete(confirmed: ServerSubtitle, expected: SubtitleSnapshot): SubtitleMutation = exclusive {
        if (mutationUncertain) throw SubtitleProblem("uncertain")
        val before = snapshot()
        if (!before.canDelete || !confirmed.deletable) throw SubtitleProblem("denied")
        val same = before.tracks.singleOrNull {
            it.identity == confirmed.identity && it.stream.index == confirmed.stream.index && it.deletable
        }
        // Stream indices may change after *any* scan/provider operation. Require a new confirmation.
        if (same == null || before.tracks != expected.tracks) throw SubtitleProblem("changed")
        mutationUncertain = true
        allowedResults = emptyMap()
        gateway.delete(same.stream.index!!)
        val result = verify { next -> next.tracks.none { it.identity == same.identity } }
        if (result.verified) mutationUncertain = false
        result
    }

    private suspend fun verify(predicate: (SubtitleSnapshot) -> Boolean): SubtitleMutation {
        var last = snapshot()
        repeat(4) {
            if (predicate(last)) return SubtitleMutation(last, true)
            delay(1_000)
            last = snapshot()
        }
        return SubtitleMutation(last, predicate(last))
    }
}
