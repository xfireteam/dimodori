package com.jellycine.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Provider metadata, never a URL to download with the user's credentials. */
@Serializable
data class RemoteSubtitleInfo(
    @SerialName("Id") val id: String? = null,
    @SerialName("Name") val name: String? = null,
    @SerialName("ProviderName") val providerName: String? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("ThreeLetterISOLanguageName") val threeLetterISOLanguageName: String? = null,
    @SerialName("Format") val format: String? = null,
    @SerialName("IsHashMatch") val isHashMatch: Boolean? = null
)
