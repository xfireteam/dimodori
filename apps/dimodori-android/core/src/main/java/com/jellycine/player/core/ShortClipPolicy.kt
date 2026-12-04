package com.jellycine.player.core

import java.net.URI
import java.text.Normalizer

/** Search association is not an assertion that the clip is official or server-owned. */
internal fun shortClipKey(title: String, name: String?, duration: Long, url: String?): String? {
    fun normalized(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    val needle = normalized(title)
    if (needle.isBlank() || duration !in 1L..180L ||
        !" ${normalized(name.orEmpty())} ".contains(" $needle ")) return null
    return runCatching {
        val uri = URI(url ?: return null)
        if (uri.scheme != "https" || uri.userInfo != null || uri.port != -1) return null
        val key = when (uri.host?.lowercase()) {
            "youtu.be" -> uri.path.removePrefix("/")
            "www.youtube.com", "youtube.com", "m.youtube.com" -> when {
                uri.path.startsWith("/shorts/") -> uri.path.removePrefix("/shorts/")
                uri.path == "/watch" -> uri.rawQuery?.split("&")
                    ?.firstOrNull { it.startsWith("v=") }?.removePrefix("v=")
                else -> null
            }
            else -> null
        }
        key?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
    }.getOrNull()
}
