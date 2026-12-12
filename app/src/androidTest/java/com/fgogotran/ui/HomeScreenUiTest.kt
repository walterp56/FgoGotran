package com.fgogotran.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.fgogotran.MainActivity
import com.fgogotran.R
import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryChapterTitles
import com.fgogotran.ui.screen.HomeContent
import com.fgogotran.ui.screen.HomeUiState
import com.fgogotran.ui.theme.FgoGotranTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.Locale

/** Exercise the real home composables without changing phone settings, credentials or the active chapter. */
class HomeScreenUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val home = HomeUiState(
        gameServer = "jp", targetLocale = "zh-Hant", storyChapterId = "main",
        storyChapterVersion = "v1", storyChapterEnabled = true,
        activeChapter = StoryCatalogChapter(
            chapterId = "main", category = "Main Story", contentVersion = "v1",
            titles = StoryChapterTitles(tw = "第七特異點 絕對魔獸戰線 巴比倫尼亞", en = "The Seventh Singularity — Babylonia")
        ),
        apiReady = false, aiVoiceEnabled = false, serviceRunning = false, canDrawOverlays = true,
        accessibilityState = AccessibilityConnectionState.CONNECTED
    )
    private val state = mutableStateOf(home)
    private var action = ""
    private var generation = 0

    private fun mount(activity: MainActivity, locale: String, width: Int, scale: Float, dark: Boolean) {
        val version = ++generation
        instrumentation.runOnMainSync {
            val config = Configuration(activity.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(locale))
                screenWidthDp = width
                fontScale = scale
            }
            val localized = ContextThemeWrapper(activity, activity.theme).apply { applyOverrideConfiguration(config) }
            val density = Density(activity.window.decorView.width.toFloat() / width, scale)
            activity.setContent {
                key(version) {
                    CompositionLocalProvider(
                        LocalContext provides localized, LocalConfiguration provides config, LocalDensity provides density
                    ) {
                        FgoGotranTheme(darkTheme = dark) {
                            HomeContent(
                                state = state.value,
                                onToggleService = { action = "service" },
                                onServer = { state.value = state.value.copy(gameServer = it) },
                                onLanguage = { state.value = state.value.copy(targetLocale = it) },
                                onSettings = { action = "settings" },
                                onApiSettings = { action = "api" },
                                onStoryLibrary = { action = "library" },
                                onVoiceSettings = { action = "voice" },
                                onGuide = { action = "guide" }
                            ) { Text("Permission details") }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun homeLayoutAndServerTransitions() {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        try {
            compose.waitUntil(10_000) { activity.window.decorView.width > 0 }
            // Check the normal entry point with the user's existing preferences first.
            compose.waitUntil(10_000) { compose.onAllNodesWithText("FgoGotran").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(activity.getString(R.string.home_settings)).assertHasClickAction()
            compose.onNodeWithText(activity.getString(R.string.home_permissions_and_battery))
                .performScrollTo().performClick()
            compose.onNodeWithText(activity.getString(R.string.home_battery_optimization))
                .performScrollTo().assertIsDisplayed()

            for (locale in listOf("zh-Hant", "zh-Hans", "en")) {
                for (width in listOf(320, 360)) for (scale in listOf(1f, 1.5f)) for (dark in listOf(false, true)) {
                    mount(activity, locale, width, scale, dark)
                    val context = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
                        setLocale(Locale.forLanguageTag(locale))
                    })
                    val button = compose.onNodeWithText(context.getString(R.string.home_start_service))
                    val to = compose.onNodeWithText(context.getString(R.string.settings_target_traditional))
                    button.assertIsDisplayed()
                    to.assertIsDisplayed().assertHasClickAction()
                    compose.onNodeWithText(context.getString(R.string.home_story_library_applied)).assertIsDisplayed()
                    compose.onNodeWithText(context.getString(R.string.home_missing_source)).assertDoesNotExist()
                    screenshot("$locale-$width-$scale-$dark")
                    val details = compose.onNodeWithText(context.getString(R.string.home_permissions_and_battery))
                    details.performScrollTo().performClick()
                    val last = compose.onNodeWithText("Permission details").performScrollTo().assertIsDisplayed()
                    assertTrue(last.fetchSemanticsNode().boundsInRoot.bottom <= button.fetchSemanticsNode().boundsInRoot.top)
                }
            }
            mount(activity, "en", 360, 1f, false)
            val originalX = compose.onNodeWithText("To", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
            compose.onNodeWithText("Traditional Chinese").performClick()
            compose.waitUntil(3_000) { compose.onAllNodes(isPopup()).fetchSemanticsNodes().isNotEmpty() }
            // Popup and dialog windows inherit the Activity locale, outside the fixture's overrides.
            compose.onNodeWithText(activity.getString(R.string.settings_target_english)).performClick()
            assertEquals("en", state.value.targetLocale)
            assertEquals(originalX, compose.onNodeWithText("To", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left, 1f)
            compose.onNodeWithText("The Seventh Singularity — Babylonia").performClick()
            assertEquals("library", action)
            for (server in listOf(R.string.home_server_cn, R.string.home_server_tw, R.string.home_server_en)) {
                compose.onNodeWithText("FGO server").performClick()
                compose.onNodeWithText(activity.getString(server)).performClick()
                compose.onNodeWithText("Story Library").assertDoesNotExist()
                compose.onNodeWithText("Japanese").assertDoesNotExist()
                compose.onNodeWithText("Read-aloud only").assertIsDisplayed()
                compose.onNodeWithText("Off").performClick()
                assertEquals("voice", action)
            }
            screenshot("voice")
            compose.runOnIdle { state.value = state.value.copy(aiVoiceEnabled = true) }
            compose.onNodeWithText("Enabled").assertIsDisplayed()
            compose.onNodeWithText("FGO server").performClick()
            compose.onNodeWithText(activity.getString(R.string.home_server_jp)).performClick()
            compose.onNodeWithText("Applied").assertIsDisplayed()
            compose.onNodeWithText("English").assertIsDisplayed()
            compose.runOnIdle { state.value = home.copy(storyChapterEnabled = false, canDrawOverlays = false) }
            compose.onNodeWithText("Allow overlays").assertIsDisplayed()
            compose.onNodeWithText("Set up API").performClick()
            assertEquals("api", action)
            compose.onNodeWithText("Open Story Library").performClick()
            assertEquals("library", action)
            screenshot("source")
            compose.runOnIdle { state.value = state.value.copy(apiReady = true, canDrawOverlays = true, serviceRunning = true) }
            compose.onNodeWithText("Set up API").assertDoesNotExist()
            compose.onNodeWithText("Running").assertIsDisplayed()
            compose.onNodeWithText("Stop service").performClick()
            assertEquals("service", action)
            screenshot("running")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun screenshot(name: String) {
        if (InstrumentationRegistry.getArguments().getString("homeScreenshots") != "true") return
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        val folder = File(instrumentation.targetContext.cacheDir, "home-ui").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
