package com.dimodori.app.ui.weeklytop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dimodori.app.BuildConfig
import com.dimodori.app.tv.ui.focus.tvContentFocusOutline
import com.dimodori.app.tv.ui.screens.detail.trackSelectorActivation
import com.dimodori.app.ui.screens.dashboard.home.ImageLoader
import com.dimodori.app.ui.screens.dashboard.home.LocalHomeImageSessionKey
import com.jellycine.data.model.BaseItemDto
import com.jellycine.data.repository.MediaRepository
import com.jellycine.data.repository.MediaRepositoryProvider
import com.jellycine.data.repository.WeeklyTopData
import com.jellycine.data.repository.WeeklyTopItem
import com.jellycine.data.repository.WeeklyTopProblem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal data class WeeklyTopUiState(
    val data: WeeklyTopData? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val retry: () -> Unit = {},
) {
    val hasItems get() = data?.let { it.movies.isNotEmpty() || it.series.isNotEmpty() } == true
}

/** No disk persistence: a previous server/account's ranked cards must never flash. */
@Composable
internal fun rememberWeeklyTop(
    accountKey: String?,
    serverType: String?,
    enabled: Boolean,
): WeeklyTopUiState {
    val context = LocalContext.current
    val repository = remember(context) { MediaRepositoryProvider.getInstance(context) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var epoch by remember(accountKey) { mutableIntStateOf(0) }
    var state by remember(accountKey, serverType) { mutableStateOf(WeeklyTopUiState()) }
    val endpoint = remember {
        BuildConfig.SERVER_SELECTOR_CONFIG_URL.trim().takeIf { it.endsWith("/api/server-selector") }
            ?.removeSuffix("/server-selector")?.plus("/weekly-top")
    }
    DisposableEffect(lifecycle, accountKey) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) epoch++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(accountKey, serverType, enabled, epoch) {
        state = WeeklyTopUiState()
        if (!enabled || accountKey == null || !serverType.equals("EMBY", true)) {
            state = WeeklyTopUiState(loading = false)
            return@LaunchedEffect
        }
        if (endpoint == null) {
            state = WeeklyTopUiState(loading = false, error = "El Top semanal aún no está configurado.")
            return@LaunchedEffect
        }
        while (isActive) {
            if (state.data == null) state = WeeklyTopUiState()
            state = try {
                WeeklyTopUiState(data = repository.getWeeklyTop(endpoint, accountKey), loading = false)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val message = when ((error as? WeeklyTopProblem)?.reason) {
                    "configuration" -> "El Top semanal aún no está configurado para este servidor."
                    "session" -> "No se pudo verificar el acceso al Top semanal. Vuelve a intentarlo."
                    "busy" -> "El Top semanal está ocupado. Vuelve a intentarlo en un minuto."
                    else -> "No se pudieron consultar las estadísticas semanales."
                }
                WeeklyTopUiState(loading = false, error = message)
            }
            delay(5 * 60_000L)
        }
    }
    return state.copy(retry = { epoch++ })
}

@Composable
internal fun WeeklyTopSection(
    state: WeeklyTopUiState,
    accountKey: String,
    repository: MediaRepository,
    onItemClick: (BaseItemDto) -> Unit,
    isTv: Boolean = false,
    initialFocusRequester: FocusRequester? = null,
    returnFocusRequester: FocusRequester? = null,
    onReturnTargetChanged: ((FocusRequester) -> Unit)? = null,
) {
    key(accountKey) {
        CompositionLocalProvider(LocalHomeImageSessionKey provides accountKey) {
            Column(Modifier.fillMaxWidth().background(Color.Black).padding(vertical = 8.dp)) {
                TopRow("Top 10 películas de la semana", state.data?.movies.orEmpty(), state,
                    repository, onItemClick, isTv, initialFocusRequester, returnFocusRequester, onReturnTargetChanged)
                TopRow("Top 10 series de la semana", state.data?.series.orEmpty(), state,
                    repository, onItemClick, isTv,
                    if (state.data?.movies.isNullOrEmpty()) initialFocusRequester else null,
                    if (state.data?.movies.isNullOrEmpty()) returnFocusRequester else null,
                    onReturnTargetChanged)
                if (state.error != null) {
                    Text(state.error, color = Color.LightGray, fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 20.dp))
                    TextButton(onClick = state.retry) { Text("Reintentar") }
                }
            }
        }
    }
}

@Composable
private fun TopRow(
    title: String,
    items: List<WeeklyTopItem>,
    state: WeeklyTopUiState,
    repository: MediaRepository,
    onItemClick: (BaseItemDto) -> Unit,
    isTv: Boolean,
    initialFocusRequester: FocusRequester?,
    returnFocusRequester: FocusRequester?,
    onReturnTargetChanged: ((FocusRequester) -> Unit)?,
) {
    Text(title, color = Color.White, fontWeight = FontWeight.Bold,
        fontSize = if (isTv) 20.sp else 18.sp,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    when {
        state.loading -> Text("Consultando los últimos 7 días…", color = Color.LightGray,
            fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        items.isEmpty() && state.error == null -> Text(
            "Sin reproducciones suficientes de títulos disponibles para tu cuenta.",
            color = Color.LightGray, fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        items.isNotEmpty() -> LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(items, key = { it.item.id ?: "${it.rank}" }) { entry ->
                val item = entry.item
                val focus = remember(item.id) { FocusRequester() }
                var focused by remember(item.id) { mutableStateOf(false) }
                val shape = RoundedCornerShape(12.dp)
                val onClick = { onItemClick(item) }
                Column(Modifier.width(if (isTv) 140.dp else 120.dp)) {
                    var cardModifier = Modifier
                        .fillMaxWidth().height(if (isTv) 210.dp else 180.dp)
                        .graphicsLayer {
                            scaleX = if (isTv && focused) 1.04f else 1f
                            scaleY = if (isTv && focused) 1.04f else 1f
                        }
                        .focusRequester(if (entry.rank == 1 && initialFocusRequester != null) initialFocusRequester else focus)
                        .onFocusChanged {
                            focused = it.hasFocus
                            if (it.isFocused) onReturnTargetChanged?.invoke(
                                if (entry.rank == 1 && initialFocusRequester != null) initialFocusRequester else focus)
                        }
                    if (isTv) {
                        cardModifier = cardModifier
                            .focusProperties {
                                if (returnFocusRequester != null) up = returnFocusRequester
                            }
                            .trackSelectorActivation(onClick)
                    }
                    Card(
                        onClick = onClick, shape = shape,
                        colors = CardDefaults.cardColors(
                            containerColor = if (focused) Color(0xFF185DA1) else Color(0xFF202020)),
                        modifier = cardModifier.tvContentFocusOutline(
                            if (isTv) item.type else null, focused, shape),
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            ImageLoader(
                                itemId = item.id, imageType = "Primary", contentDescription = item.name,
                                modifier = Modifier.fillMaxSize(), mediaRepository = repository,
                                imageMetadata = item, itemType = item.type, cornerRadius = 12,
                            )
                            Text("${entry.rank}", color = Color.White, fontWeight = FontWeight.Black,
                                fontSize = if (isTv) 32.sp else 28.sp,
                                modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                                    .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.85f))
                                    .padding(horizontal = 9.dp, vertical = 2.dp))
                        }
                    }
                    Text(item.name.orEmpty(), color = Color.White, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, fontSize = 14.sp,
                        modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
                }
            }
        }
    }
}
