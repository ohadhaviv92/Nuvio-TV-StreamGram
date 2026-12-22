package com.nuvio.tv.streamgram

import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StreamGramOrderTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun eitherLegacyOptOutDisablesBothUntilTheCombinedSwitchIsChanged() {
        val settings = mockk<SharedPreferences>()
        val values = mutableMapOf<String, Boolean>()
        every { settings.getBoolean(any(), any()) } answers {
            values[firstArg<String>()] ?: secondArg<Boolean>()
        }
        val option = StreamGramOption.RememberOrder
        for (catalog in listOf(false, true)) {
            for (addon in listOf(false, true)) {
                values["remember_catalog_order"] = catalog
                values["remember_addon_position"] = addon
                option.load(settings)
                assertEquals(catalog && addon, option.enabled.value)
            }
        }
        values["remember_catalog_order"] = false
        values["remember_order"] = true
        option.load(settings)
        assertEquals(true, option.enabled.value)
    }

    @Test
    fun disablingCatalogOrderOnlyExcludesEmbeddedRows() {
        val keys = listOf("a", "${EMBEDDED_STREAMGRAM_ID}_movie_one", "b", "${EMBEDDED_STREAMGRAM_ID}_series_two")
        assertEquals(keys, keys.withCatalogPreference(true))
        assertEquals(listOf("a", "b"), keys.withCatalogPreference(false))
    }

    @Test
    fun localOnlyMoveSurvivesReopeningPreferences() = runBlocking {
        val file = folder.root.resolve("addons.preferences_pb")
        val profiles = mockk<ProfileManager>()
        every { profiles.activeProfileId } returns MutableStateFlow(1)
        every { profiles.profiles } returns MutableStateFlow(emptyList())
        every { profiles.activeProfile } returns null
        val regular = listOf("https://a.example", "https://b.example")
        val local = "http://127.0.0.1:8770/private-account"
        repeat(2) { run ->
            val job = SupervisorJob()
            try {
                val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
                val factory = mockk<ProfileDataStoreFactory>()
                every { factory.get(1, "addon_preferences") } returns store
                val prefs = AddonPreferences(factory, profiles)
                if (run == 0) {
                    prefs.setAddonOrder(regular)
                    assertFalse(prefs.setAddonOrder(listOf(regular[0], local, regular[1])))
                } else {
                    assertEquals(1, prefs.streamGramPosition.first())
                    val option = StreamGramOption.RememberOrder
                    val settings = mockk<SharedPreferences>()
                    every { settings.getBoolean(any(), any()) } answers { secondArg<Boolean>() }
                    every { settings.getBoolean("remember_order", true) } returns false
                    option.load(settings)
                    try {
                        assertEquals(null, prefs.streamGramPosition.first())
                        assertFalse(prefs.setAddonOrder(listOf(local) + regular))
                    } finally {
                        every { settings.getBoolean("remember_order", true) } returns true
                        option.load(settings)
                    }
                    assertEquals(1, prefs.streamGramPosition.first())
                    assertEquals(regular, prefs.installedAddonUrls.first())
                    assertFalse(store.data.first().toString().contains("private-account"))
                    assertEquals(EMBEDDED_STREAMGRAM_ID, localOrderKey(local))
                }
            } finally {
                job.cancelAndJoin()
            }
        }
    }
}
