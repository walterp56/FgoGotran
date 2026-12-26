package com.fgogotran.ui.about

import com.fgogotran.Screen
import com.fgogotran.localization.AppLanguageManager
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AboutCatalogAndScreensTest {
    private fun sourceFile(path: String): File = listOf(
        File("src/main/java/com/fgogotran/$path"),
        File("app/src/main/java/com/fgogotran/$path")
    ).first(File::isFile)

    private fun source(path: String): String = sourceFile(path).readText().replace("\r\n", "\n")

    @Test
    fun `project links use https and match website locale routes`() {
        assertEquals("https://fgogotran.com/zh-CN/", AboutLinks.websiteUrl(AppLanguageManager.LANGUAGE_SIMPLIFIED))
        assertEquals("https://fgogotran.com/zh-TW/", AboutLinks.websiteUrl(AppLanguageManager.LANGUAGE_TRADITIONAL))
        assertEquals("https://fgogotran.com/en/", AboutLinks.websiteUrl(AppLanguageManager.LANGUAGE_ENGLISH))
        assertEquals("https://fgogotran.com/zh-TW/", AboutLinks.websiteUrl("zh-HK"))
        assertTrue(AboutLinks.GITHUB_URL.startsWith("https://"))
        assertTrue(AboutLinks.PRIVACY_POLICY_URL.startsWith("https://"))
        assertTrue(AboutLinks.PRIVACY_POLICY_URL.endsWith("/PRIVACY_POLICY.md"))
        assertEquals("garygeo57@gmail.com", AboutLinks.CONTACT_EMAIL)
    }

    @Test
    fun `device label avoids duplicate manufacturer prefix and handles blanks`() {
        assertEquals("Google Pixel 8", formatDeviceLabel("Google", "Pixel 8"))
        assertEquals("Pixel 8", formatDeviceLabel("Pixel", "Pixel 8"))
        assertEquals("Unknown", formatDeviceLabel(" ", ""))
        assertEquals("Samsung", formatDeviceLabel("Samsung", ""))
    }

    @Test
    fun `support info includes safe environment details and reflects analytics status`() {
        val releaseOff = buildSupportInfo(
            versionName = "5.1.1",
            versionCode = 25L,
            androidRelease = "14",
            sdkInt = 34,
            deviceLabel = "Google Pixel 8",
            uiLanguage = "zh-Hant",
            targetLanguage = "zh-Hant",
            gameServer = "jp",
            translationBackend = "DeepSeek",
            apiModel = "deepseek-chat",
            analyticsEnabled = false,
            isDebugBuild = false
        )
        assertTrue(releaseOff.contains("FgoGotran v5.1.1 (Build 25, release)"))
        assertTrue(releaseOff.contains("Android: 14 (API 34)"))
        assertTrue(releaseOff.contains("Device: Google Pixel 8"))
        assertTrue(releaseOff.contains("Backend: DeepSeek (deepseek-chat)"))
        assertTrue(releaseOff.contains("Usage Statistics: Off"))

        val debugOn = buildSupportInfo(
            versionName = "5.1.1",
            versionCode = 25L,
            androidRelease = "13",
            sdkInt = 33,
            deviceLabel = "",
            uiLanguage = "en",
            targetLanguage = "en",
            gameServer = "jp",
            translationBackend = "OpenAI",
            apiModel = "",
            analyticsEnabled = true,
            isDebugBuild = true
        )
        assertTrue(debugOn.contains("Build 25, debug"))
        assertTrue(debugOn.contains("Device: Unknown"))
        assertTrue(debugOn.contains("Backend: OpenAI\n"))
        assertTrue(debugOn.contains("Usage Statistics: Enabled"))
    }

    @Test
    fun `open source catalog covers all ten real notices grouped into four categories`() {
        assertEquals(10, OPEN_SOURCE_NOTICES.size)
        assertEquals(OPEN_SOURCE_NOTICES.size, OPEN_SOURCE_NOTICES.map { it.id }.toSet().size)

        val grouped = openSourceNoticesByCategory()
        assertEquals(4, grouped.size)
        assertEquals(10, grouped.sumOf { it.second.size })

        val fontNotices = grouped.first { it.first == OpenSourceCategory.FONTS }.second
        assertEquals(3, fontNotices.size)
        assertTrue(fontNotices.all { it.licenseName == "SIL OFL 1.1" })
        assertTrue(fontNotices.any { it.version.contains("FgoStory.otf") && it.name.contains("Glow Sans SC") })
        assertTrue(fontNotices.any { it.version.contains("FgoStory_td.otf") && it.name.contains("GenRyuMin2") })
        assertTrue(fontNotices.any { it.version.contains("FgoStory_en.ttf") && it.name.contains("Zen Kaku Gothic New") })

        for (notice in OPEN_SOURCE_NOTICES) {
            assertTrue(notice.projectUrl.startsWith("https://"), notice.id)
            assertTrue(notice.copyright.isNotBlank(), notice.id)
            assertTrue(notice.licenseText.length > 200, "Offline license text too short for ${notice.id}")
        }
        assertTrue(APACHE_2_0_TEXT.contains("Apache License"))
        assertTrue(APACHE_2_0_TEXT.contains("Version 2.0, January 2004"))
        assertTrue(SIL_OFL_1_1_TEXT.contains("SIL OPEN FONT LICENSE Version 1.1"))
    }

    @Test
    fun `navigation stays lean with no duplicate privacy screen or in-app mascot icon`() {
        val names = Screen.entries.map { it.name }.toSet()
        assertTrue("ABOUT" in names)
        assertTrue("OPEN_SOURCE_LICENSES" in names)
        assertFalse("PRIVACY_TRUST" in names)

        val main = source("MainActivity.kt")
        assertTrue(main.contains("Screen.OPEN_SOURCE_LICENSES -> Screen.ABOUT"))
        assertTrue(main.contains("Screen.ABOUT -> Screen.SETTINGS"))
        assertTrue(main.contains("onAbout = { currentScreen = Screen.ABOUT }"))

        val settings = source("ui/screen/SettingsScreen.kt")
        assertFalse(settings.contains("fgogotran_mascot_art"), "SettingsScreen must not render app icon")

        val about = source("ui/screen/AboutScreen.kt")
        assertFalse(about.contains("fgogotran_mascot_art"), "AboutScreen must not render app icon")
        assertTrue(about.contains("fun handleVersionRowTap()"))
        assertTrue(about.contains("fun handleStatusRowTap()"))
        assertTrue(about.contains("BuildConfig.AWS_USAGE_ANALYTICS_ENABLED"))
        assertFalse(about.contains("apiKey"), "AboutScreen must never read or copy API keys")
        assertFalse(about.contains("azureSpeechKey"), "AboutScreen must never read or copy Azure Speech keys")

        val guide = source("ui/screen/GuideScreen.kt")
        assertFalse(guide.contains("guide_auto_29"), "GuideScreen should not duplicate privacy section")
    }
}
