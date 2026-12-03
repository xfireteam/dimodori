package com.jellycine.data.download

import com.jellycine.data.model.BaseItemDto
import com.jellycine.data.network.ServerType
import com.jellycine.data.util.buildServerUrl
import com.jellycine.data.util.getServerUrl
import java.net.URI

data class OfflineSubtitleRequest(
    val streamIndex: Int,
    val extension: String,
    val url: String,
    val headers: Map<String, String>
)

/** Existing sidecar tracks only: never searches for or modifies server subtitles. */
internal fun offlineSubtitleRequests(
    itemId: String,
    item: BaseItemDto,
    serverUrl: String,
    serverType: ServerType?,
    headers: Map<String, String>
): List<OfflineSubtitleRequest> {
    val source = item.mediaSources?.firstOrNull()
    val streams = item.mediaStreams?.takeIf { it.isNotEmpty() }
        ?: source?.mediaStreams.orEmpty()
    val emby = serverType == ServerType.EMBY
    return streams.mapNotNull { stream ->
        val index = stream.index ?: return@mapNotNull null
        if (!stream.type.equals("Subtitle", true) || index < 0 ||
            !(stream.isExternal == true || stream.deliveryMethod.equals("External", true) ||
                !stream.deliveryUrl.isNullOrBlank())) return@mapNotNull null
        // Do not save unsupported binary tracks under a misleading .srt extension.
        val codec = when (stream.codec?.lowercase()) {
            "srt", "subrip" -> if (emby) "vtt" else "subrip"
            "vtt", "webvtt" -> "vtt"
            "ass", "ssa" -> "ass"
            "ttml" -> "ttml"
            else -> return@mapNotNull null
        }
        val sourceId = source?.id ?: itemId
        val fallbackPath = if (emby) {
            val embySource = if (sourceId.startsWith("mediasource")) sourceId else "mediasource_$sourceId"
            "emby/Videos/$itemId/$embySource/Subtitles/$index/0/Stream.$codec"
        } else {
            val id = if (itemId.length == 32 && '-' !in itemId) {
                "${itemId.take(8)}-${itemId.substring(8, 12)}-${itemId.substring(12, 16)}-" +
                    "${itemId.substring(16, 20)}-${itemId.substring(20)}"
            } else itemId
            "Videos/$id/${sourceId.replace("-", "")}/Subtitles/$index/0/Stream.$codec"
        }
        val url = stream.deliveryUrl?.takeIf { it.isNotBlank() }?.let {
            getServerUrl(serverUrl, it)
        } ?: buildServerUrl(serverUrl, fallbackPath)
        // Never forward the server's credentials to an unrelated delivery host.
        val sameOrigin = runCatching {
            val base = URI(serverUrl)
            val target = URI(url)
            fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme == "https") 443 else 80
            base.scheme.equals(target.scheme, true) && base.host.equals(target.host, true) &&
                port(base) == port(target)
        }.getOrDefault(false)
        if (!sameOrigin) return@mapNotNull null
        val extension = when (URI(url).path.substringAfterLast('.').lowercase()) {
            "vtt", "webvtt" -> "vtt"
            "srt", "subrip" -> "srt"
            "ssa", "ass" -> "ass"
            "ttml" -> "ttml"
            else -> if (codec == "subrip") "srt" else codec
        }
        OfflineSubtitleRequest(index, extension, url, headers)
    }.distinctBy { it.streamIndex }
}
