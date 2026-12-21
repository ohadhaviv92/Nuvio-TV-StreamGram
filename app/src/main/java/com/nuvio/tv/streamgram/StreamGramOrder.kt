package com.nuvio.tv.streamgram

// Separate the embedded catalogs from a regular StreamGram installation, even before startup.
internal const val EMBEDDED_STREAMGRAM_ID = "local.streamgram.embedded"

internal fun <T> List<T>.withEmbeddedAddon(addon: T, position: Int?): List<T> =
    toMutableList().apply { add(position?.coerceIn(0, size) ?: size, addon) }

// Built-in Usenet stores the list of sources above it. Never put the account URL there.
internal fun localOrderKey(url: String): String =
    if (StreamGramPolicy.isLocalUrl(url)) EMBEDDED_STREAMGRAM_ID else url
