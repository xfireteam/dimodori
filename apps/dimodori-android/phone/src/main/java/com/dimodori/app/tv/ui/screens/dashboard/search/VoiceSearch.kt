package com.dimodori.app.tv.ui.screens.dashboard.search

import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withStarted
import com.jellycine.shared.R
import kotlinx.coroutines.launch

/**
 * The system activity owns microphone permissions and listening. Do not preflight
 * resolveActivity: package visibility can hide an otherwise launchable recognizer.
 */
@Composable
internal fun rememberVoiceSearch(
    currentScope: () -> VoiceSearchScope,
    onQuery: (String) -> Unit,
    onReturned: () -> Unit,
    onStatus: (Int?) -> Unit = {},
): () -> Unit {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    val request = remember { VoiceSearchRequest() }
    val callbacks = rememberCoroutineScope()
    val currentOnQuery by rememberUpdatedState(onQuery)
    val currentOnReturned by rememberUpdatedState(onReturned)
    val currentOnStatus by rememberUpdatedState(onStatus)
    // A -> B -> A must also invalidate A's old dictation.
    val scope = currentScope()
    DisposableEffect(scope) {
        onDispose { request.invalidate() }
    }
    DisposableEffect(request) {
        onDispose { request.invalidate() }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // A result can arrive before the navigation entry receives ON_START.
        // Read/validate extras first, then wait rather than silently discarding it.
        var resultCode = result.resultCode
        val phrases = try {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.filterIsInstance<String>()
        } catch (_: RuntimeException) {
            resultCode = Int.MIN_VALUE
            null
        }
        Log.i("TvVoiceSearch", "System recognizer returned code=$resultCode")
        callbacks.launch {
            lifecycle.withStarted {
                when (val outcome = request.complete(currentScope(), resultCode, phrases)) {
                    is VoiceSearchOutcome.Query -> {
                        currentOnStatus(null)
                        currentOnQuery(outcome.text)
                    }
                    VoiceSearchOutcome.Empty -> currentOnStatus(R.string.tv_voice_search_empty)
                    VoiceSearchOutcome.Failed -> currentOnStatus(R.string.tv_voice_search_failed)
                    VoiceSearchOutcome.Cancelled -> currentOnStatus(R.string.tv_voice_search_cancelled)
                    VoiceSearchOutcome.Discarded -> return@withStarted
                }
                currentOnReturned()
            }
        }
    }

    return {
        when {
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) -> {
                Log.w("TvVoiceSearch", "Launch rejected: screen is not started")
                currentOnStatus(R.string.tv_voice_search_not_ready)
            }
            !request.begin(currentScope()) -> {
                Log.w("TvVoiceSearch", "Launch rejected: a recognition request is pending")
                currentOnStatus(R.string.tv_voice_search_busy)
            }
            else -> {
                currentOnStatus(R.string.tv_voice_search_opening)
                Log.i("TvVoiceSearch", "Opening system recognizer; screen=${lifecycle.currentState}")
                try {
                    launcher.launch(
                        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
                            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                            .putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.tv_voice_search_prompt))
                    )
                } catch (error: ActivityNotFoundException) {
                    Log.w("TvVoiceSearch", "No speech recognition activity", error)
                    request.complete(currentScope(), Int.MIN_VALUE, null)
                    currentOnStatus(R.string.tv_voice_search_unavailable)
                    currentOnReturned()
                } catch (error: RuntimeException) {
                    Log.w("TvVoiceSearch", "Speech recognition activity could not open", error)
                    request.complete(currentScope(), Int.MIN_VALUE, null)
                    currentOnStatus(R.string.tv_voice_search_failed)
                    currentOnReturned()
                }
            }
        }
    }
}
