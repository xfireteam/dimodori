package com.dimodori.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jellycine.data.network.ConnectionDiagnostic
import com.jellycine.data.network.TrustedNetworks
import com.jellycine.data.repository.MediaRepositoryProvider
import kotlinx.coroutines.CancellationException

@Composable
fun ConnectionDiagnosticsDialog(serverName: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { MediaRepositoryProvider.getInstance(context) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<ConnectionDiagnostic?>(null) }

    LaunchedEffect(attempt) {
        loading = true
        result = try {
            repository.connectionDiagnostic()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Diagnóstico de conexión") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Servidor: $serverName")
                val value = result
                if (loading) {
                    Text("Comprobando…")
                } else if (value == null) {
                    Text("No se pudo obtener el diagnóstico.")
                } else {
                    Text("Estado: ${if (value.connected) "Conectado" else "Sin conexión"}")
                    Text("Conexión: " + when (value.local) {
                        true -> "Local"
                        false -> "Remota"
                        null -> "No disponible"
                    })
                    Text("Protocolo: ${value.protocol ?: "No disponible"}")
                    Text("Puerto: ${value.port ?: "No disponible"}")
                    Text("Latencia: ${value.latencyMs?.let { "$it ms" } ?: "No disponible"}")
                    Text("Certificado: ${value.certificate}")
                    Text("Último error: ${value.lastError ?: "Ninguno"}")
                }
                val trusted = remember(attempt) { TrustedNetworks.isCurrentTrusted(context) }
                Text("Red local: ${if (trusted) "Activada" else "No confirmada (se usa la ruta pública)"}")
                if (!trusted) TrustCurrentNetworkButton(onChanged = { attempt++ })
                else TextButton(onClick = {
                    TrustedNetworks.forgetAll(context)
                    attempt++
                }) { Text("Dejar de usar la red local") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
        dismissButton = {
            TextButton(onClick = { attempt++ }, enabled = !loading) { Text("Repetir") }
        }
    )
}
