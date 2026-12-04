package com.jellycine.data.model

/** Public discovery metadata, deliberately not a BaseItemDto or a server-owned item. */
data class ClipFeedItem(
    val tmdbId: String,
    val mediaType: String,
    val title: String,
    val youtubeKey: String = "",
    val backdropUrl: String? = null,
    val overview: String? = null,
    val genreIds: List<Int> = emptyList()
) {
    val youtubeWatchUrl: String get() = "https://www.youtube.com/watch?v=$youtubeKey"
    val thumbnailUrl: String get() = "https://img.youtube.com/vi/$youtubeKey/hqdefault.jpg"
}

data class ClipFeedFilters(
    val window: String = "week",
    val mediaType: String = "all",
    val language: String = "es-ES",
    val excludedGenreIds: Set<Int> = emptySet()
)
