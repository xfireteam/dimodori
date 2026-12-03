package com.dimodori.app.download

import android.util.Log
import com.jellycine.data.download.DownloadStorage
import com.jellycine.data.download.OfflineSubtitleRequest
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Runs inside the existing download job, before the video becomes completed. */
internal suspend fun downloadOfflineSubtitles(
    itemId: String,
    requests: List<OfflineSubtitleRequest>,
    storage: DownloadStorage,
    client: OkHttpClient,
    onCall: (Call) -> Unit
): Map<Int, String> {
    val paths = mutableMapOf<Int, String>()
    for (request in requests) {
        currentCoroutineContext().ensureActive()
        val target = storage.getSubtitleFile(itemId, request.streamIndex, request.extension)
        if (target.isFile && target.length() > 0L) {
            paths[request.streamIndex] = target.absolutePath
            continue
        }
        val temp = File(target.parentFile, "${target.name}.tmp")
        try {
            val builder = Request.Builder().url(request.url)
            request.headers.forEach { (key, value) -> builder.header(key, value) }
            val call = client.newCall(builder.build())
            onCall(call)
            call.execute().use { response ->
                check(response.isSuccessful) { "Subtitle HTTP failure" }
                response.body.byteStream().use { input ->
                    temp.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var total = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val size = input.read(buffer)
                            if (size < 0) break
                            total += size
                            check(total <= 20L * 1024 * 1024) { "Subtitle too large" }
                            output.write(buffer, 0, size)
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            check(temp.length() > 0L && temp.renameTo(target)) { "Could not save subtitle" }
            paths[request.streamIndex] = target.absolutePath
        } catch (error: Exception) {
            // Cancellation must still stop the owning download; no URLs or tokens in logs.
            currentCoroutineContext().ensureActive()
            Log.w("OfflineSubtitles", "Could not save subtitle stream ${request.streamIndex}")
        } finally {
            temp.delete()
        }
    }
    return paths
}
