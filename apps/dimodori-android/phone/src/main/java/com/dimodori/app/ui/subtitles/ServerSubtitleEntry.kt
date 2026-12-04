package com.dimodori.app.ui.subtitles

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dimodori.app.tv.ui.screens.detail.trackSelectorActivation
import com.jellycine.data.model.BaseItemDto
import com.jellycine.data.model.RemoteSubtitleInfo
import com.jellycine.data.network.HttpStatusException
import com.jellycine.data.repository.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ServerSubtitleEntry(item: BaseItemDto, isTv: Boolean = false, onRefreshed: (BaseItemDto) -> Unit) {
    if (item.type !in setOf("Movie", "Episode") || item.id.isNullOrBlank() ||
        com.jellycine.data.model.SeerrItemIds.detailParams(item.id.orEmpty()) != null) return
    val context = LocalContext.current
    val auth = remember { AuthRepositoryProvider.getInstance(context) }
    val account by auth.getActiveServerId().collectAsState(initial = auth.getActiveSessionSnapshot().activeServerId)
    key(item.id, account) {
        var open by remember { mutableStateOf(false) }
        var restore by remember { mutableStateOf(false) }
        var focused by remember { mutableStateOf(false) }
        val focus = remember { FocusRequester() }
        LaunchedEffect(restore) { if (restore && isTv) { focus.requestFocus(); restore = false } }
        val activate = { open = true }
        OutlinedButton(
            onClick = activate,
            modifier = Modifier.focusRequester(focus).onFocusChanged { focused = it.isFocused }
                .trackSelectorActivation(activate),
            enabled = !account.isNullOrBlank(),
            border = null,
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = if (focused) Color(0xFF1565C0) else Color(0xFF22252B),
                contentColor = Color.White)
        ) { Text(if (isTv) "Subtítulos" else "Gestionar subtítulos") }
        if (open) {
            SubtitleManagementDialog(item.id!!, account!!, isTv, onRefreshed) {
                open = false
                restore = true
            }
        }
    }
}

private fun subtitleError(error: Throwable): String = when {
    error is HttpStatusException -> when (error.statusCode) {
        401 -> "La sesión ha caducado. Vuelve a identificarte."
        403 -> "El servidor denegó esta acción. Tu cuenta no tiene permiso o el proveedor no autoriza la solicitud."
        404, 405, 501 -> "Esta función o el proveedor no está disponible en este servidor."
        429 -> "El proveedor ha limitado las solicitudes. Inténtalo más tarde."
        else -> "El servidor o el proveedor no pudo completar la solicitud. Revisa su configuración."
    }
    error is SubtitleProblem -> when (error.reason) {
        "denied" -> "Esta cuenta o este contenido no permite la acción."
        "changed" -> "Las pistas cambiaron. Actualiza la lista y vuelve a confirmar."
        "uncertain" -> "El resultado anterior es incierto. Revisa las pistas y vuelve a abrir la gestión antes de otra operación."
        "search_again" -> "Realiza una nueva búsqueda antes de incorporar otra pista."
        "session" -> "La sesión cambió. Cierra esta ventana y vuelve a abrirla."
        else -> "No se pudo consultar la información de subtítulos."
    }
    else -> "No se pudo conectar o verificar el resultado. Actualiza la lista antes de volver a intentar una operación."
}

@Composable
private fun SubtitleManagementDialog(
    itemId: String,
    account: String,
    isTv: Boolean,
    onRefreshed: (BaseItemDto) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val repository = remember { MediaRepositoryProvider.getInstance(context) }
    val scope = rememberCoroutineScope()
    var manager by remember { mutableStateOf<SubtitleManager?>(null) }
    var snapshot by remember { mutableStateOf<SubtitleSnapshot?>(null) }
    var results by remember { mutableStateOf<List<RemoteSubtitleInfo>>(emptyList()) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    var blocked by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ServerSubtitle?>(null) }
    var pendingSnapshot by remember { mutableStateOf<SubtitleSnapshot?>(null) }
    var language by remember { mutableStateOf("spa") }
    var chooseLanguage by remember { mutableStateOf(false) }
    var focusEpoch by remember { mutableIntStateOf(0) }
    val safeFocus = remember { FocusRequester() }
    val confirmFocus = remember { FocusRequester() }
    val currentRefreshed by rememberUpdatedState(onRefreshed)
    fun publish(value: SubtitleSnapshot) {
        snapshot = value
        currentRefreshed(value.item)
    }
    fun operation(mutation: Boolean = false, block: suspend (SubtitleManager) -> Unit) {
        if (busy) return
        val active = manager ?: return
        busy = true
        message = null
        scope.launch {
            try { block(active) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = subtitleError(e)
                if (e is HttpStatusException && e.statusCode in setOf(403, 404, 405, 501)) blocked = true
                // A write might have reached the server even when its response was lost.
                if (mutation) {
                    results = emptyList()
                    try { publish(active.refresh()) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { snapshot = null }
                }
            } finally { busy = false; focusEpoch++ }
        }
    }
    LaunchedEffect(itemId, account) {
        try {
            val active = repository.openSubtitleManager(account, itemId)
            manager = active
            publish(active.refresh())
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message = subtitleError(e) }
        finally { busy = false; focusEpoch++ }
    }
    LaunchedEffect(pending, chooseLanguage, focusEpoch) {
        if (isTv && !busy) {
            if (pending != null) confirmFocus.requestFocus() else safeFocus.requestFocus()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.widthIn(max = if (isTv) 650.dp else 560.dp)
            .fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.heightIn(max = if (isTv) 420.dp else 620.dp)
                .verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Subtítulos del servidor", style = MaterialTheme.typography.titleLarge)
                Text("Los cambios afectan a los demás usuarios del servidor. No modifican las copias descargadas en este dispositivo.")
                when {
                    pending != null -> {
                        Text("¿Eliminar esta pista externa del servidor?")
                        Text(pending!!.stream.displayTitle ?: pending!!.stream.language ?: "Subtítulo")
                        Text("Esta acción elimina el archivo del servidor para todos. No elimina el vídeo ni pistas integradas.")
                        SubtitleButton("Cancelar", Modifier.focusRequester(confirmFocus)) {
                            pending = null; pendingSnapshot = null
                        }
                        SubtitleButton("Sí, eliminar del servidor", enabled = !busy) {
                            val target = pending ?: return@SubtitleButton
                            val expected = pendingSnapshot ?: return@SubtitleButton
                            // Clear the confirmation synchronously before starting a write.
                            pending = null; pendingSnapshot = null
                            operation(mutation = true) { active ->
                                val result = active.delete(target, expected)
                                publish(result.snapshot)
                                results = emptyList()
                                message = if (result.verified) "El servidor ya no muestra la pista eliminada."
                                    else "El servidor recibió la solicitud, pero la eliminación no pudo confirmarse. No se repetirá automáticamente."
                            }
                        }
                    }
                    chooseLanguage -> {
                        SubtitleButton("Volver", Modifier.focusRequester(safeFocus)) { chooseLanguage = false }
                        SubtitleManager.languages.forEach { (code, name) ->
                            SubtitleButton(name) {
                                language = code; results = emptyList(); searched = false; chooseLanguage = false
                            }
                        }
                    }
                    else -> {
                        SubtitleButton("Cerrar", Modifier.focusRequester(safeFocus), enabled = true, action = onDismiss)
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(26.dp))
                            Text("Consultando el servidor…")
                        }
                        message?.let { Text(it) }
                        SubtitleButton("Actualizar pistas", enabled = !busy) {
                            if (manager == null) {
                                // Recreate a failed read-only opening, never replay a mutation.
                                busy = true
                                scope.launch {
                                    try {
                                        manager = repository.openSubtitleManager(account, itemId)
                                        publish(manager!!.refresh()); message = null
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { message = subtitleError(e) }
                                    finally { busy = false; focusEpoch++ }
                                }
                            } else operation { publish(it.refresh()) }
                        }
                        snapshot?.let { current ->
                            Text("Pistas actuales (${current.tracks.size})", style = MaterialTheme.typography.titleMedium)
                            if (current.tracks.isEmpty()) Text("El servidor no muestra pistas de subtítulos.")
                            current.tracks.forEach { track ->
                                Text(listOfNotNull(track.stream.displayTitle ?: track.stream.title,
                                    track.stream.language, track.stream.codec,
                                    if (track.stream.isExternal == true) "Externa" else "Integrada").joinToString(" · "))
                                if (current.canDelete && track.deletable && !blocked) {
                                    SubtitleButton("Eliminar pista ${track.stream.index}", enabled = !busy) {
                                        pendingSnapshot = current; pending = track
                                    }
                                }
                            }
                            if (current.canSearch && !blocked) {
                                SubtitleButton("Idioma: ${SubtitleManager.languages[language]}", enabled = !busy) { chooseLanguage = true }
                                SubtitleButton("Buscar en proveedores del servidor", enabled = !busy) {
                                    results = emptyList(); searched = false
                                    operation {
                                        results = it.search(language); searched = true
                                    }
                                }
                            } else Text("La búsqueda no está disponible, esta cuenta no tiene permiso o el título tiene varias fuentes de vídeo. Abre la ficha de una versión concreta para gestionarla.")
                        }
                        if (searched && results.isEmpty()) Text("Sin resultados. Puede que no haya coincidencias o proveedores configurados para este idioma.")
                        results.forEach { result ->
                            Text(listOfNotNull(result.name, result.providerName, result.format).joinToString(" · "))
                            SubtitleButton("Incorporar al servidor", enabled = !busy && !blocked) {
                                operation(mutation = true) { active ->
                                    val outcome = active.add(result.id!!)
                                    publish(outcome.snapshot); results = emptyList(); searched = false
                                    message = if (outcome.verified) "Se detectó una nueva pista externa en el idioma solicitado. Revisa la lista."
                                        else "El proveedor no ha añadido una pista verificable. No se indica como descargada; actualiza la lista más tarde."
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleButton(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true, action: () -> Unit
) {
    // Both phases belong to this button; inherited KeyUp and held repeats cannot confirm.
    var focused by remember { mutableStateOf(false) }
    val guarded = { if (enabled) action() }
    Button(onClick = guarded, enabled = enabled,
        modifier = modifier.onFocusChanged { focused = it.isFocused }
            .trackSelectorActivation(guarded).fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (focused) Color(0xFF1565C0) else Color(0xFF292C33),
            contentColor = Color.White
        )) { Text(text) }
}
