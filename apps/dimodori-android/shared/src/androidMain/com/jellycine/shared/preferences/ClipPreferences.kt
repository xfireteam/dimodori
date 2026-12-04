package com.jellycine.shared.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

data class ClipSettings(
    val quality: Int = 0,
    val content: String = "all",
    val window: String = "week",
    val muted: Boolean = true,
    val excludedGenres: Set<Int> = emptySet()
)

class ClipPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("dimodori_clip_prefs", Context.MODE_PRIVATE)

    fun read(): ClipSettings = ClipSettings(
        quality = prefs.getInt("quality", 0).takeIf { it in setOf(0, 480, 720, 1080) } ?: 0,
        content = prefs.getString("content", "all").takeIf { it in setOf("all", "movie", "tv") } ?: "all",
        window = prefs.getString("window", "week").takeIf { it in setOf("day", "week") } ?: "week",
        muted = prefs.getBoolean("muted", true),
        excludedGenres = prefs.getStringSet("excluded_genres", emptySet()).orEmpty()
            .mapNotNull { it.toIntOrNull() }.filter { it in GENRES }.toSet()
    )

    fun write(settings: ClipSettings) {
        prefs.edit()
            .putInt("quality", settings.quality.takeIf { it in setOf(0, 480, 720, 1080) } ?: 0)
            .putString("content", settings.content.takeIf { it in setOf("all", "movie", "tv") } ?: "all")
            .putString("window", if (settings.window == "day") "day" else "week")
            .putBoolean("muted", settings.muted)
            .putStringSet("excluded_genres", settings.excludedGenres.filter { it in GENRES }.map { it.toString() }.toSet())
            .apply()
    }

    fun changes() = callbackFlow {
        trySend(read())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(read()) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    companion object {
        val GENRES = setOf(16, 35, 99, 10751, 27, 10749, 10764, 10762)
    }
}
