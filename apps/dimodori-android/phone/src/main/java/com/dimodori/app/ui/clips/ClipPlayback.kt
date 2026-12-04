@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.dimodori.app.ui.clips

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.jellycine.player.core.RemoteTrailerUrl
import com.jellycine.shared.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

internal fun Context.clipsActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext !== this) baseContext.clipsActivity() else null
    else -> null
}

internal data class ClipVisibility(val visible: Boolean, val epoch: Int = 0)

@Composable
internal fun clipVisibility(): ClipVisibility {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activity = LocalContext.current.clipsActivity()
    var state by remember(lifecycle) {
        mutableStateOf(ClipVisibility(lifecycle.currentState == Lifecycle.State.RESUMED &&
            activity?.isInPictureInPictureMode != true))
    }
    DisposableEffect(lifecycle, activity) {
        val observer = LifecycleEventObserver { _, event ->
            state = ClipVisibility(
                lifecycle.currentState == Lifecycle.State.RESUMED &&
                    activity?.isInPictureInPictureMode != true,
                state.epoch + if (event == Lifecycle.Event.ON_RESUME) 1 else 0
            )
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return state
}

/** Emitted ONLY for the settled visible page. Neighbouring pages own no players. */
@Composable
internal fun ClipPlayback(
    url: String, maxHeight: Int, muted: Boolean, paused: Boolean,
    onCompleted: () -> Unit, modifier: Modifier = Modifier
) {
    var attempt by remember(url) { mutableIntStateOf(0) }
    key(url, maxHeight, attempt) {
        ActiveClipVideo(url, maxHeight, muted, paused, onCompleted,
            onRetry = { attempt++ }, modifier = modifier)
    }
}

@Composable
private fun ActiveClipVideo(
    url: String, maxHeight: Int, muted: Boolean, paused: Boolean,
    onCompleted: () -> Unit, onRetry: () -> Unit, modifier: Modifier
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember {
        ExoPlayer.Builder(context.applicationContext).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            setHandleAudioBecomingNoisy(true)
        }
    }
    val lease = remember { ClipPlaybackLease() }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    val retryFocus = remember { FocusRequester() }
    val latestPaused by rememberUpdatedState(paused)
    val latestMuted by rememberUpdatedState(muted)
    val latestCompleted by rememberUpdatedState(onCompleted)

    DisposableEffect(player, lifecycle) {
        fun release() {
            lease.release {
                player.playWhenReady = false
                player.stop()
                player.clearMediaItems()
                player.release()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP ||
                event == Lifecycle.Event.ON_DESTROY) release()
        }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (lease.isReleased) return
                loading = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) {
                    ended = true
                    latestCompleted()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (!lease.isReleased) {
                    failed = true
                    loading = false
                    player.playWhenReady = false
                }
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.removeListener(listener)
            release()
        }
    }

    LaunchedEffect(player) {
        try {
            val stream = withTimeout(25_000) { RemoteTrailerUrl.resolveClip(url, maxHeight) }
            coroutineContext.ensureActive()
            if (!lease.mayAttach(
                    lifecycle.currentState == Lifecycle.State.RESUMED,
                    context.clipsActivity()?.isInPictureInPictureMode == true
                )) return@LaunchedEffect
            fun item(uri: String, mime: String?) = MediaItem.Builder().setUri(uri)
                .apply { mime?.let { setMimeType(it) } }.build()
            val audioUrl = stream.audioUrl
            if (audioUrl != null) {
                val factory = DefaultMediaSourceFactory(context)
                player.setMediaSource(MergingMediaSource(
                    factory.createMediaSource(item(stream.url, stream.mimeType)),
                    factory.createMediaSource(item(audioUrl, stream.audioMimeType))
                ))
            } else player.setMediaItem(item(stream.url, stream.mimeType))
            player.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !latestMuted)
            player.volume = if (latestMuted) 0f else 1f
            player.prepare()
            player.playWhenReady = !latestPaused
        } catch (cancelled: CancellationException) {
            // Timeout is surfaced below; route/account/lifecycle cancellation is not an error.
            if (cancelled is kotlinx.coroutines.TimeoutCancellationException && !lease.isReleased) {
                failed = true
                loading = false
            } else throw cancelled
        } catch (_: Exception) {
            if (!lease.isReleased) { failed = true; loading = false; player.playWhenReady = false }
        }
    }

    LaunchedEffect(muted, paused) {
        if (lease.mayAttach(lifecycle.currentState == Lifecycle.State.RESUMED,
                context.clipsActivity()?.isInPictureInPictureMode == true)) {
            if (!paused && ended) {
                player.seekTo(0)
                ended = false
            }
            player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), !muted)
            player.volume = if (muted) 0f else 1f
            player.playWhenReady = !paused && !failed
        }
    }
    LaunchedEffect(failed) { if (failed) retryFocus.requestFocus() }

    Box(modifier, contentAlignment = Alignment.Center) {
        AndroidView(factory = { ctx ->
            PlayerView(ctx).apply {
                this.player = player
                useController = false
                isFocusable = false
                isFocusableInTouchMode = false
                isClickable = false
                descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
        }, update = { it.keepScreenOn = !paused && !failed && !ended && !lease.isReleased },
            modifier = Modifier.fillMaxSize())
        if (loading && !failed) CircularProgressIndicator(color = Color.White)
        if (failed) Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(stringResource(R.string.clips_playback_error), color = Color.White)
            Spacer(Modifier.height(12.dp))
            ClipAction(stringResource(R.string.clips_retry),
                modifier = Modifier.focusRequester(retryFocus), onClick = onRetry)
        }
    }
}
