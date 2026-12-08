package com.fgogotran.localization

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Unsupported system languages use the English interface, not the Simplified default under
 * `values/`. Traditional and Simplified Chinese systems keep their own resources.
 *
 * Unit tests do not load Android resources, so these assert the resolved tag and the locale
 * that `wrap` applies; the resource text itself is covered on a device/emulator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class AppLanguageManagerFallbackTest {

    private fun app(): Context = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        AppLanguageManager.setLanguage(app(), AppLanguageManager.LANGUAGE_SYSTEM)
    }

    @Test
    @Config(qualifiers = "ja")
    fun `japanese system language falls back to the English interface`() {
        assertEquals("en", AppLanguageManager.effectiveLanguageTag(app()))
        assertEquals(
            "en",
            AppLanguageManager.wrap(app()).resources.configuration.locales[0].language
        )
    }

    @Test
    @Config(qualifiers = "ko")
    fun `another unsupported system language also falls back to English`() {
        assertEquals("en", AppLanguageManager.effectiveLanguageTag(app()))
        assertEquals(
            "en",
            AppLanguageManager.wrap(app()).resources.configuration.locales[0].language
        )
    }

    @Test
    @Config(qualifiers = "zh-rTW")
    fun `traditional Chinese system keeps its resources`() {
        assertEquals("zh-Hant", AppLanguageManager.effectiveLanguageTag(app()))
        assertEquals(
            "zh",
            AppLanguageManager.wrap(app()).resources.configuration.locales[0].language
        )
    }

    @Test
    @Config(qualifiers = "zh-rCN")
    fun `simplified Chinese system keeps its resources`() {
        assertEquals("zh-Hans", AppLanguageManager.effectiveLanguageTag(app()))
        assertEquals(
            "zh",
            AppLanguageManager.wrap(app()).resources.configuration.locales[0].language
        )
    }

    @Test
    @Config(qualifiers = "en")
    fun `english system uses English`() {
        assertEquals("en", AppLanguageManager.effectiveLanguageTag(app()))
        assertEquals(
            "en",
            AppLanguageManager.wrap(app()).resources.configuration.locales[0].language
        )
    }

    @Test
    @Config(qualifiers = "ja")
    fun `an explicit UI language still wins over an unsupported system language`() {
        AppLanguageManager.setLanguage(app(), AppLanguageManager.LANGUAGE_TRADITIONAL)

        assertEquals("zh-Hant", AppLanguageManager.effectiveLanguageTag(app()))
        assertEquals(
            "zh-Hant",
            AppLanguageManager.wrap(app()).resources.configuration.locales[0].toLanguageTag()
        )
    }
}
