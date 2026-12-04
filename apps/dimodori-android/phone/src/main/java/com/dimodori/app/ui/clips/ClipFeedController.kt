package com.dimodori.app.ui.clips

import com.jellycine.data.model.ClipFeedItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class ClipFeedError { INTERNET_OR_TMDB, YOUTUBE, EMPTY }
data class ClipFeedState(
    val items: List<ClipFeedItem> = emptyList(),
    val loading: Boolean = false,
    val error: ClipFeedError? = null,
    val ended: Boolean = false
)

/** One controller per account/filters; no global cache or background prefetch/player pool. */
class ClipFeedController(
    private val titles: suspend (Int) -> List<ClipFeedItem>,
    private val search: suspend (String) -> List<String>
) {
    private val mutable = MutableStateFlow(ClipFeedState())
    val state = mutable.asStateFlow()
    private var page = 1
    private val gate = Semaphore(2)

    suspend fun loadNext() {
        // Called on Main; set before suspension so repeated events share one load.
        if (mutable.value.loading || mutable.value.ended) return
        mutable.value = mutable.value.copy(loading = true, error = null)
        try {
            val candidates = try {
                titles(page).take(6)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(error = ClipFeedError.INTERNET_OR_TMDB)
                return
            }
            var failures = 0
            val batch = coroutineScope {
                candidates.map { title -> async {
                    gate.withPermit {
                        try {
                            search(title.title).filter { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
                                .take(2).map { title.copy(youtubeKey = it) }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            synchronized(gate) { failures++ }
                            emptyList()
                        }
                    }
                } }.awaitAll().flatten()
            }
            if (candidates.isNotEmpty() && failures == candidates.size) {
                mutable.value = mutable.value.copy(error = ClipFeedError.YOUTUBE)
                return
            }
            page++
            val combined = (mutable.value.items + batch).distinctBy { it.youtubeKey }.take(60)
            mutable.value = mutable.value.copy(
                items = combined, ended = page > 10 || combined.size >= 60,
                error = if (batch.isEmpty()) ClipFeedError.EMPTY else null
            )
        } finally {
            mutable.value = mutable.value.copy(loading = false)
        }
    }
}
