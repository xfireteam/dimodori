package com.jellycine.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class TmdbClipResponse(val results: List<TmdbClipTitle> = emptyList())

@Serializable
internal data class TmdbClipTitle(
    val id: Int = 0,
    @SerialName("media_type") val mediaType: String? = null,
    val title: String? = null,
    val name: String? = null,
    val overview: String? = null,
    val adult: Boolean = false,
    @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
    @SerialName("backdrop_path") val backdropPath: String? = null
)

internal fun TmdbClipTitle.toClipTitle(filters: ClipFeedFilters): ClipFeedItem? {
    val type = mediaType ?: filters.mediaType
    val label = title?.takeIf { it.isNotBlank() } ?: name?.takeIf { it.isNotBlank() } ?: return null
    if (id <= 0 || adult || type !in setOf("movie", "tv") ||
        genreIds.any { it in filters.excludedGenreIds }) return null
    return ClipFeedItem(
        tmdbId = id.toString(), mediaType = type, title = label,
        overview = overview?.takeIf { it.isNotBlank() },
        genreIds = genreIds,
        backdropUrl = backdropPath?.takeIf { it.startsWith("/") }?.let {
            "https://image.tmdb.org/t/p/w780$it"
        }
    )
}
