package com.dimodori.app.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.jellycine.logging.AppLogger
import com.jellycine.logging.LogLevel
import java.io.IOException

/**
 * Diagnoses stalled playback without private data: only domain, port, resource type,
 * HTTP status and time. A "start" without its "ok" or "error" is the request that hangs.
 */
@OptIn(UnstableApi::class)
object PlaybackLoadLogger : AnalyticsListener {

    override fun onLoadStarted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        retryCount: Int
    ) = write(LogLevel.INFO, "start", loadEventInfo, "")

    override fun onLoadCompleted(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData
    ) = write(LogLevel.INFO, "ok", loadEventInfo, " ${loadEventInfo.loadDurationMs} ms")

    override fun onLoadError(
        eventTime: AnalyticsListener.EventTime,
        loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
        error: IOException,
        wasCanceled: Boolean
    ) {
        val status = (error as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        write(
            LogLevel.WARN, "error", loadEventInfo,
            " ${status?.let { "HTTP $it" } ?: error.javaClass.simpleName} ${loadEventInfo.loadDurationMs} ms"
        )
    }

    private fun write(level: LogLevel, event: String, info: LoadEventInfo, detail: String) {
        val uri = info.uri
        val type = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
            ?.takeIf { it.length in 1..5 } ?: "stream"
        AppLogger.log(level, "playback", "exo $event ${uri.host}:${uri.port} $type$detail")
    }
}
