package com.dimodori.app.ui.clips

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.jellycine.shared.R
import com.jellycine.shared.preferences.ClipPreferences
import com.jellycine.shared.preferences.ClipSettings

/** Focus uses a blue fill, never the white content-card outline. */
@Composable
internal fun ClipAction(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        interactionSource = interaction,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (focused) Color(0xFF087BF5) else Color(0xFF252A33),
            contentColor = Color.White
        )
    ) { Text(text) }
}

@Composable
fun ClipsEntry(focusOnAppearance: Boolean = false, onClick: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focusOnAppearance) focus.requestFocus() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        ClipAction(stringResource(R.string.clips_title), modifier = Modifier.focusRequester(focus), onClick = onClick)
        Text(stringResource(R.string.clips_public_label),
            style = MaterialTheme.typography.bodySmall, color = Color.LightGray)
    }
}

@Composable
internal fun ClipSettingsDialog(
    settings: ClipSettings, onChange: (ClipSettings) -> Unit, onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.large, color = Color(0xFF11151B)) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 540.dp).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item { Text(stringResource(R.string.clips_preferences),
                    style = MaterialTheme.typography.titleLarge, color = Color.White) }
                item {
                    val label = when (settings.content) {
                        "movie" -> R.string.clips_movies
                        "tv" -> R.string.clips_series
                        else -> R.string.clips_all
                    }
                    ClipAction(stringResource(R.string.clips_content, stringResource(label)),
                        modifier = Modifier.fillMaxWidth()) {
                        val options = listOf("all", "movie", "tv")
                        onChange(settings.copy(content = options[(options.indexOf(settings.content) + 1) % 3]))
                    }
                }
                item {
                    val quality = if (settings.quality == 0) stringResource(R.string.clips_auto)
                        else "${settings.quality}p"
                    ClipAction(stringResource(R.string.clips_quality, quality),
                        modifier = Modifier.fillMaxWidth()) {
                        val options = listOf(0, 480, 720, 1080)
                        onChange(settings.copy(quality = options[(options.indexOf(settings.quality) + 1) % 4]))
                    }
                }
                item {
                    ClipAction(stringResource(R.string.clips_window, stringResource(
                        if (settings.window == "day") R.string.clips_today else R.string.clips_week)),
                        modifier = Modifier.fillMaxWidth()) {
                        onChange(settings.copy(window = if (settings.window == "day") "week" else "day"))
                    }
                }
                item {
                    ClipAction(stringResource(if (settings.muted) R.string.clips_unmute else R.string.clips_mute),
                        modifier = Modifier.fillMaxWidth()) {
                        onChange(settings.copy(muted = !settings.muted))
                    }
                }
                item { Text(stringResource(R.string.clips_hide_genres), color = Color.White) }
                val labels = listOf(
                    R.string.clips_animation, R.string.clips_comedy, R.string.clips_documentary,
                    R.string.clips_family, R.string.clips_horror, R.string.clips_romance,
                    R.string.clips_reality, R.string.clips_kids
                )
                ClipPreferences.GENRES.toList().forEachIndexed { index, id ->
                    item(key = id) {
                        val excluded = id in settings.excludedGenres
                        ClipAction(
                            stringResource(if (excluded) R.string.clips_hidden_genre else R.string.clips_shown_genre,
                                stringResource(labels[index])), modifier = Modifier.fillMaxWidth()
                        ) {
                            onChange(settings.copy(excludedGenres = if (excluded)
                                settings.excludedGenres - id else settings.excludedGenres + id))
                        }
                    }
                }
                item { ClipAction(stringResource(R.string.clips_done),
                    modifier = Modifier.fillMaxWidth(), onClick = onDismiss) }
            }
        }
    }
}
