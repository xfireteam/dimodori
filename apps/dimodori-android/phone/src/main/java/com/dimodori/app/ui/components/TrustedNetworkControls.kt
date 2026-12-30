package com.dimodori.app.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.jellycine.data.network.TrustedNetworks

private const val TrustExplanation =
    "Confirma solo si estás conectado a la red de tu casa. La app volverá a preguntar " +
        "cuando cambies de red o la cierres."

/** Enables the local address for the current connection, without any Android permission. */
@Composable
fun TrustCurrentNetworkButton(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }

    Column {
        TextButton(onClick = {
            message = if (TrustedNetworks.trustCurrent(context)) {
                onChanged()
                "Red local activada."
            } else {
                "Conéctate al WiFi de tu casa. Con datos móviles o VPN no se usa la red local."
            }
        }) { Text("Estoy en casa") }
        message?.let { Text(it) }
    }
}
/** Shown only when the local address was needed to sign in on a network not yet trusted. */
@Composable
fun TrustNetworkDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("¿Estás en la red de tu casa?") },
        text = {
            Column {
                Text(TrustExplanation)
                Text("Después vuelve a tocar Conectar.")
                TrustCurrentNetworkButton()
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } }
    )
}
