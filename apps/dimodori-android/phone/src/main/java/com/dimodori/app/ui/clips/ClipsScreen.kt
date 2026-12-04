package com.dimodori.app.ui.clips

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.jellycine.data.model.ClipFeedFilters
import com.jellycine.data.model.ClipFeedItem
import com.jellycine.data.repository.MediaRepositoryProvider
import com.jellycine.player.core.RemoteTrailerUrl
import com.jellycine.shared.R
import com.jellycine.shared.preferences.ClipPreferences
import kotlinx.coroutines.launch

@Composable
fun ClipsScreen(sessionKey: String?, isTv: Boolean, onBack: () -> Unit) {
    // Account switch destroys the entire feed, pending requests and player ownership.
    key(sessionKey) { ClipsContent(isTv, onBack) }
}

@Composable
private fun ClipsContent(isTv: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember { ClipPreferences(context.applicationContext) }
    val changes = remember(preferences) { preferences.changes() }
    val settings by changes.collectAsState(initial = preferences.read())
    val configuration = LocalConfiguration.current
    val language = configuration.locales[0].toLanguageTag()
    val compact = !isTv && (configuration.screenHeightDp < 500 || configuration.fontScale > 1.3f)
    val repository = remember { MediaRepositoryProvider.getInstance(context) }
    val filters = remember(settings.content, settings.window, settings.excludedGenres, language) {
        ClipFeedFilters(settings.window, settings.content, language, settings.excludedGenres)
    }
    var refresh by remember { mutableIntStateOf(0) }
    val controller = remember(filters, refresh) {
        ClipFeedController(
            titles = { page -> repository.getTrendingClips(page, filters) },
            search = { title -> RemoteTrailerUrl.searchShortClipKeys(title) }
        )
    }
    val feed by controller.state.collectAsState()
    val visibility = clipVisibility()
    var showSettings by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(pageCount = { feed.items.size })
    var tvIndex by remember(controller) { mutableIntStateOf(0) }
    val index = if (isTv) tvIndex else pager.settledPage.coerceAtMost((feed.items.size - 1).coerceAtLeast(0))
    var paused by remember(controller, index) { mutableStateOf(false) }
    val current = feed.items.getOrNull(index)
    val maxHeight = settings.quality.takeIf { it > 0 } ?: if (isTv) 1080 else 720
    val backFocus = remember { FocusRequester() }
    val videoFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val gate = remember { ClipRemotePress() }
    var videoFocused by remember { mutableStateOf(false) }

    fun move(delta: Int) {
        val next = index + delta
        if (next in feed.items.indices) {
            if (isTv) tvIndex = next
            else scope.launch { pager.animateScrollToPage(next) }
        }
    }
    fun completed() {
        if (index + 1 < feed.items.size) move(1) else paused = true
    }
    fun retry() {
        if (feed.ended) refresh++
        else scope.launch { controller.loadNext() }
    }

    BackHandler(enabled = !showSettings) { onBack() }
    LaunchedEffect(controller) { if (!isTv) pager.scrollToPage(0) }
    LaunchedEffect(controller, index, feed.items.size, visibility.visible, showSettings) {
        if (visibility.visible && !showSettings && feed.error == null &&
            (feed.items.isEmpty() || index >= feed.items.size - 2)) controller.loadNext()
    }
    LaunchedEffect(isTv, current != null, showSettings, visibility.epoch) {
        if (isTv && current != null && !showSettings && visibility.visible) videoFocus.requestFocus()
    }

    Column(
        Modifier.fillMaxSize().background(Color.Black)
            .padding(horizontal = if (isTv) 24.dp else 12.dp)
            .padding(top = 8.dp, bottom = if (isTv) 12.dp else 100.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClipAction(stringResource(R.string.clips_back_short),
                modifier = Modifier.focusRequester(backFocus), onClick = onBack)
            Text(stringResource(R.string.clips_title), color = Color.White,
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            ClipAction(stringResource(R.string.clips_settings_short)) { showSettings = true }
        }
        if (!compact) Text(stringResource(R.string.clips_public_label), color = Color.LightGray,
            style = MaterialTheme.typography.bodySmall)

        if (current == null) {
            Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (feed.loading) {
                    CircularProgressIndicator(color = Color.White)
                    Text(stringResource(R.string.clips_loading), color = Color.White)
                } else {
                    Text(stringResource(errorLabel(feed.error)), color = Color.White)
                    ClipAction(stringResource(R.string.clips_retry), onClick = ::retry)
                }
            }
        } else if (isTv) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                val focusedModifier = Modifier.weight(1.6f).fillMaxHeight()
                    .background(if (videoFocused) Color(0xFF09284A) else Color(0xFF111111))
                    .focusRequester(videoFocus).onFocusChanged {
                        videoFocused = it.isFocused
                        if (!it.isFocused) gate.reset()
                    }
                    .onPreviewKeyEvent { event ->
                        val key = event.nativeKeyEvent
                        if (!videoFocused || !gate.accepts(key.keyCode)) false else {
                            gate.event(key.keyCode, key.action == android.view.KeyEvent.ACTION_DOWN,
                                key.repeatCount, key.isCanceled)?.let { action ->
                                when (action) {
                                    19 -> move(-1)
                                    20 -> move(1)
                                    21 -> backFocus.requestFocus()
                                    22 -> playFocus.requestFocus()
                                    else -> paused = !paused
                                }
                            }
                            true
                        }
                    }.focusable().padding(if (videoFocused) 8.dp else 0.dp)
                ClipFrame(
                    current, visibility.visible && !showSettings, visibility.epoch,
                    maxHeight, settings.muted, paused, ::completed, focusedModifier
                )
                Column(
                    Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ClipMetadata(current, isTv = true)
                    ClipAction(stringResource(if (paused) R.string.clips_play else R.string.clips_pause),
                        modifier = Modifier.fillMaxWidth().focusRequester(playFocus)) { paused = !paused }
                    ClipAction(stringResource(R.string.clips_previous),
                        modifier = Modifier.fillMaxWidth(), enabled = index > 0) { move(-1) }
                    ClipAction(stringResource(R.string.clips_next),
                        modifier = Modifier.fillMaxWidth(), enabled = index + 1 < feed.items.size) { move(1) }
                    ClipAction(stringResource(if (settings.muted) R.string.clips_unmute else R.string.clips_mute),
                        modifier = Modifier.fillMaxWidth()) {
                        preferences.write(settings.copy(muted = !settings.muted))
                    }
                    ClipAction(stringResource(R.string.clips_video_focus),
                        modifier = Modifier.fillMaxWidth()) { videoFocus.requestFocus() }
                }
            }
            Text(stringResource(R.string.clips_tv_hint), color = if (videoFocused)
                Color(0xFF78BCFF) else Color.LightGray, style = MaterialTheme.typography.bodySmall)
        } else if (compact) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                MobileClipPages(pager, feed.items, visibility.visible && !showSettings,
                    visibility.epoch, maxHeight, settings.muted, paused, ::completed,
                    onPause = { paused = !paused }, modifier = Modifier.weight(1.4f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.clips_public_label), color = Color.LightGray,
                        style = MaterialTheme.typography.bodySmall)
                    ClipMetadata(current, isTv = false)
                    ClipAction(stringResource(if (paused) R.string.clips_play else R.string.clips_pause),
                        Modifier.fillMaxWidth()) { paused = !paused }
                    ClipAction(stringResource(R.string.clips_previous),
                        Modifier.fillMaxWidth(), enabled = index > 0) { move(-1) }
                    ClipAction(stringResource(R.string.clips_next),
                        Modifier.fillMaxWidth(), enabled = index + 1 < feed.items.size) { move(1) }
                    ClipAction(stringResource(if (settings.muted) R.string.clips_unmute else R.string.clips_mute),
                        Modifier.fillMaxWidth()) { preferences.write(settings.copy(muted = !settings.muted)) }
                }
            }
        } else {
            MobileClipPages(pager, feed.items, visibility.visible && !showSettings,
                visibility.epoch, maxHeight, settings.muted, paused, ::completed,
                onPause = { paused = !paused }, modifier = Modifier.weight(1f).fillMaxWidth())
            ClipMetadata(current, isTv = false)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                ClipAction(stringResource(R.string.clips_previous), enabled = index > 0) { move(-1) }
                ClipAction(stringResource(if (paused) R.string.clips_play else R.string.clips_pause)) {
                    paused = !paused
                }
                ClipAction(stringResource(R.string.clips_next), enabled = index + 1 < feed.items.size) { move(1) }
            }
            ClipAction(stringResource(if (settings.muted) R.string.clips_unmute else R.string.clips_mute)) {
                preferences.write(settings.copy(muted = !settings.muted))
            }
        }
        if (current != null) {
            if (feed.ended) Text(stringResource(R.string.clips_end),
                color = Color.Gray, style = MaterialTheme.typography.bodySmall)
            if (feed.error != null) Text(stringResource(errorLabel(feed.error)),
                color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${index + 1} / ${feed.items.size}", color = Color.LightGray)
                if (feed.loading) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White)
                else ClipAction(stringResource(when {
                    feed.ended -> R.string.clips_refresh
                    feed.error != null -> R.string.clips_retry
                    else -> R.string.clips_more
                }), onClick = ::retry)
            }
        }
    }
    if (showSettings) ClipSettingsDialog(
        settings, preferences::write, onDismiss = { showSettings = false }
    )
}

@Composable
private fun MobileClipPages(
    pager: PagerState, clips: List<ClipFeedItem>, visible: Boolean, epoch: Int,
    maxHeight: Int, muted: Boolean, paused: Boolean, onCompleted: () -> Unit,
    onPause: () -> Unit, modifier: Modifier
) {
    VerticalPager(state = pager, beyondViewportPageCount = 0, modifier = modifier) { page ->
        ClipFrame(
            clips[page], visible && pager.settledPage == page && !pager.isScrollInProgress,
            epoch, maxHeight, muted, paused, onCompleted,
            Modifier.fillMaxSize().clickable(onClick = onPause)
        )
    }
}

@Composable
private fun ClipFrame(
    clip: ClipFeedItem, visible: Boolean, epoch: Int,
    maxHeight: Int, muted: Boolean, paused: Boolean, onCompleted: () -> Unit,
    modifier: Modifier
) {
    var hasArea by remember { mutableStateOf(false) }
    Box(modifier.onSizeChanged { hasArea = it.width > 0 && it.height > 0 },
        contentAlignment = Alignment.Center) {
        AsyncImage(model = clip.thumbnailUrl, contentDescription = clip.title,
            contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        if (visible && hasArea) key(clip.youtubeKey, epoch) {
            ClipPlayback(clip.youtubeWatchUrl, maxHeight, muted, paused,
                onCompleted, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun ClipMetadata(clip: ClipFeedItem, isTv: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(clip.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(if (clip.mediaType == "tv") R.string.clips_series else R.string.clips_movies),
            color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
        if (isTv) clip.overview?.takeIf { it.isNotBlank() }?.let { overview ->
            Text(overview, color = Color.LightGray, maxLines = 3,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
        Text(stringResource(R.string.clips_not_owned), color = Color.Gray,
            style = MaterialTheme.typography.bodySmall)
    }
}

private fun errorLabel(error: ClipFeedError?): Int = when (error) {
    ClipFeedError.INTERNET_OR_TMDB -> R.string.clips_internet_error
    ClipFeedError.YOUTUBE -> R.string.clips_youtube_error
    else -> R.string.clips_empty
}
