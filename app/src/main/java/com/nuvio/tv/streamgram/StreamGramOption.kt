package com.nuvio.tv.streamgram

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Device-wide switches. Saved positions themselves belong to each profile. */
internal enum class StreamGramOption(private val key: String) {
    WaitForConnection("wait_for_connection"),
    RememberCatalogOrder("remember_catalog_order"),
    RememberAddonPosition("remember_addon_position");

    private val current = MutableStateFlow(true)
    val enabled = current.asStateFlow()
    private lateinit var preferences: SharedPreferences

    fun load(store: SharedPreferences) {
        preferences = store
        current.value = store.getBoolean(key, true)
    }

    fun toggle() {
        val next = !current.value
        preferences.edit().putBoolean(key, next).apply()
        current.value = next
    }
}

internal fun List<String>.withCatalogPreference(remember: Boolean): List<String> =
    if (remember) this else filterNot { it.startsWith("${EMBEDDED_STREAMGRAM_ID}_") }
