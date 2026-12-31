package com.dimodori.app.player.mpv

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.KeyStore

private var exported: String? = null

/** libmpv cannot read Android's certificate store: export the system authorities once. */
@Synchronized
internal fun systemCaFile(context: Context): String = exported ?: run {
    val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
    val pem = buildString {
        for (alias in store.aliases()) {
            if (!alias.startsWith("system:")) continue
            val der = store.getCertificate(alias)?.encoded ?: continue
            append("-----BEGIN CERTIFICATE-----\n")
            append(Base64.encodeToString(der, Base64.DEFAULT))
            append("-----END CERTIFICATE-----\n")
        }
    }
    File(context.filesDir, "mpv-ca.pem").apply { writeText(pem) }.absolutePath
}.also { exported = it }
