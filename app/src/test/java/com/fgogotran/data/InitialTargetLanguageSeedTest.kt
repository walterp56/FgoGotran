package com.fgogotran.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.fgogotran.terminology.LocalGlossaryDao
import java.io.File
import java.lang.reflect.Proxy
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A first launch stores the interface language as the translation language; an explicit
 * choice always wins and is never replaced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class InitialTargetLanguageSeedTest {

    @Test
    fun `first launch follows the interface language`() {
        assertEquals("zh-Hant", SettingsRepository.initialTargetLanguageFor(null, "zh-Hant"))
        assertEquals("zh-Hans", SettingsRepository.initialTargetLanguageFor(null, "zh-Hans"))
        assertEquals("en", SettingsRepository.initialTargetLanguageFor(null, "en"))
        // AppLanguageManager resolves unsupported system languages to "en" before seeding.
    }

    @Test
    fun `an existing target language is never replaced`() {
        assertNull(SettingsRepository.initialTargetLanguageFor("zh-Hans", "zh-Hant"))
        assertNull(SettingsRepository.initialTargetLanguageFor("en", "zh-Hans"))
    }

    @Test
    fun `a fresh store is seeded from the interface language`() = runBlocking {
        for ((uiLanguageTag, expected) in listOf(
            "zh-Hant" to "zh-Hant",
            "zh-Hans" to "zh-Hans",
            "en" to "en"
        )) {
            val store = freshStore()
            SettingsRepository.seedInitialTargetLanguage(store, uiLanguageTag)
            assertEquals(expected, store.targetLanguage())
        }
    }

    @Test
    fun `seeding keeps a stored choice`() = runBlocking {
        val store = freshStore()
        store.edit { it[SettingsRepository.KEY_TARGET_LANGUAGE] = "zh-Hans" }

        SettingsRepository.seedInitialTargetLanguage(store, "zh-Hant")

        assertEquals("zh-Hans", store.targetLanguage())
    }

    @Test
    fun `the repository seeds the real settings store`() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val local = Proxy.newProxyInstance(
            LocalGlossaryDao::class.java.classLoader,
            arrayOf(LocalGlossaryDao::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getAllCharacterNames", "getAllTerms" -> emptyList<Any>()
                "deleteCharacterName", "upsertCharacterName" -> Unit
                else -> error("Unexpected DAO call ${method.name}")
            }
        } as LocalGlossaryDao
        val settings = SettingsRepository(app, local)
        // Settings share one DataStore across the Robolectric sandbox, so pin the value that
        // the other tests expect instead of asserting on whatever ran before.
        settings.setTargetLanguage(SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED)

        settings.seedInitialTargetLanguageIfUnset("zh-Hant")

        assertEquals("zh-Hans", settings.targetLanguage.first())
    }

    private fun freshStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        produceFile = {
            File(
                RuntimeEnvironment.getApplication().filesDir,
                "seed-target-${UUID.randomUUID()}.preferences_pb"
            )
        }
    )

    private suspend fun DataStore<Preferences>.targetLanguage(): String? =
        data.first()[SettingsRepository.KEY_TARGET_LANGUAGE]
}
