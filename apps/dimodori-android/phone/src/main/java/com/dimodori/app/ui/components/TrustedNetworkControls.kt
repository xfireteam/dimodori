package com.dimodori.app.ui.components

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    "Marca solo la red de tu casa. Android pide el permiso de ubicación para reconocer el WiFi; " +
        "DIMODORI no guarda ni envía tu ubicación."

/** Asks for the permission only when the user chooses to trust the current network. */
@Composable
fun TrustCurrentNetworkButton(onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }

    fun trust() {
        message = if (TrustedNetworks.trustCurrent(context)) {
            onChanged()
            "Red guardada como de confianza."
        } else {
            "No se pudo identificar la red. Conéctate al WiFi y activa la ubicación del dispositivo."
        }
    }

    val permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { trust() }

    Column {
        TextButton(onClick = {
            if (TrustedNetworks.hasPermission(context)) trust() else permission.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }) { Text("Confiar en esta red") }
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
