package com.fgogotran.ui

import android.content.Intent
import android.provider.Settings
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.core.view.descendants
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fgogotran.ui.overlay.FloatingArcMenu
import com.fgogotran.ui.overlay.HistoryOverlayPanel
import com.fgogotran.translation.SessionTranslationEntry
import com.fgogotran.translation.SessionTranslationHistory
import com.fgogotran.translation.TranslationMode
import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.fgogotran.ui.screen.GuideScreen
import com.fgogotran.ui.screen.ApiSettingsScreen
import com.fgogotran.ui.screen.VoiceSettingsScreen
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import com.fgogotran.MainActivity
import com.fgogotran.R
import com.fgogotran.runner.FgoRunnerService
import com.fgogotran.data.AppThemeMode
import com.fgogotran.data.SettingsRepository
import com.fgogotran.storylibrary.StoryCatalogChapter
import com.fgogotran.storylibrary.StoryInstallUiState
import com.fgogotran.ui.component.StoryChapterCard
import com.fgogotran.ui.component.StoryChapterState
import com.fgogotran.ui.screen.DiagnosticActions
import com.fgogotran.ui.screen.SettingsScreen
import com.fgogotran.ui.screen.TranslationPreferencesScreen
import com.fgogotran.ui.component.DialoguePlaybackPreferences
import com.fgogotran.ui.component.DialoguePlaybackExample
import com.fgogotran.overlay.DialoguePlaybackSettings
import com.fgogotran.overlay.DialogueTextSpeed
import com.fgogotran.ui.theme.FgoGotranTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.util.Locale

/** Navigate the installed app, without applying profiles, downloading packs or clearing real logs. */
class SettingsWorkflowUiTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun withActivity(block: (MainActivity) -> Unit) {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        try {
            compose.waitUntil(10_000) {
                activity.window.decorView.width > 0 && compose.onAllNodesWithText("FgoGotran").fetchSemanticsNodes().isNotEmpty()
            }
            block(activity)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun voiceSwitchesRejectMissingSavedKeyEvenWithADraft() = withActivity { activity ->
        val repo = activity.settingsRepository
        // Never clear a real credential or start voice features on configured devices.
        org.junit.Assume.assumeTrue(runBlocking {
            repo.azureSpeechKey.first().isBlank() && !repo.liveVoiceTranslationEnabled.first() &&
                !repo.aiVoiceEnabled.first()
        })
        fun text(id: Int) = compose.onNodeWithText(activity.getString(id))
        compose.onNodeWithContentDescription(activity.getString(R.string.home_settings)).performClick()
        text(R.string.settings_auto_30).performScrollTo().performClick()
        val live = activity.getString(R.string.voice_auto_33)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasText(live) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        text(R.string.voice_auto_33).performScrollTo().assertIsOff().performClick().assertIsOff()
        text(R.string.voice_save_key_first).assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("Azure Speech Key"))
            .performScrollTo().performTextReplacement("unsaved-draft")
        text(R.string.voice_auto_29).performScrollTo().assertIsOff().performClick().assertIsOff()
        text(R.string.voice_auto_33).performScrollTo().performClick().assertIsOff()
        compose.onAllNodesWithText(activity.getString(R.string.voice_save_key_first)).assertCountEquals(2)
        check(runBlocking {
            repo.azureSpeechKey.first().isBlank() && !repo.liveVoiceTranslationEnabled.first() &&
                !repo.aiVoiceEnabled.first()
        })
    }

    @Test fun restoredLiveVoiceWithoutKeyShowsWarningAfterSwitchResets() = withActivity { activity ->
        val repo = activity.settingsRepository
        org.junit.Assume.assumeTrue(Settings.canDrawOverlays(activity) && !FgoRunnerService.serviceStarted.value &&
            runBlocking { repo.azureSpeechKey.first().isBlank() && !repo.liveVoiceTranslationEnabled.first() })
        val expected = activity.getString(R.string.voice_status_azure_key_missing)
        fun visible() = compose.runOnUiThread {
            WindowInspector.getGlobalWindowViews().filterIsInstance<TextView>().any {
                it.isShown && it.width > 0 && it.text.toString() == expected
            }
        }
        try {
            runBlocking {
                repo.setLiveVoiceTranslationEnabled(true)
                check(!repo.liveVoiceReady.first())
            }
            // Start the service directly to exercise restoration independently of accessibility binding.
            activity.startForegroundService(Intent(activity, FgoRunnerService::class.java))
            compose.waitUntil(5_000) { visible() }
            check(runBlocking { !repo.liveVoiceTranslationEnabled.first() })
            android.os.SystemClock.sleep(2_500)
            check(visible())
            compose.waitUntil(1_500) { !visible() }
            check(FgoRunnerService.serviceStarted.value)
        } finally {
            compose.runOnUiThread { FgoRunnerService.stopService(activity) }
            runBlocking { repo.setLiveVoiceTranslationEnabled(false) }
        }
    }

    @Test fun draftsSurviveCancelledNavigationAndNeverUpdateSavedProfiles() = withActivity { activity ->
        val repo = activity.settingsRepository
        val savedApi = runBlocking { repo.apiProfile.first() }
        fun savedAzure() = runBlocking {
            Triple(repo.azureSpeechKey.first(), repo.azureSpeechRegion.first(), repo.azureSpeechEndpoint.first())
        }
        val azure = savedAzure()
        fun text(id: Int) = compose.onNodeWithText(activity.getString(id))
        fun back() = compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        fun waitForField(label: String) {
            compose.waitUntil(5_000) {
                compose.onAllNodes(hasSetTextAction() and hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
        }
        compose.onNodeWithContentDescription(activity.getString(R.string.home_settings)).performClick()
        text(R.string.settings_auto_24).performScrollTo().performClick()
        val model = activity.getString(R.string.api_model)
        waitForField(model)
        val draftModel = "unsaved-test-model"
        val otherBackend = if (savedApi.backend == SettingsRepository.BACKEND_DEEPSEEK)
            SettingsRepository.BACKEND_GEMINI else SettingsRepository.BACKEND_DEEPSEEK
        val provider = SettingsRepository.backendDisplayName(otherBackend)
        compose.onNode(hasSetTextAction() and hasText(model)).performScrollTo().performTextReplacement(draftModel)
        text(R.string.api_provider).performScrollTo().performClick()
        compose.onNodeWithText(provider).performScrollTo().performClick()
        text(R.string.settings_master_profile_keep_editing).performClick()
        compose.onNodeWithText(draftModel).assertExists()
        back()
        text(R.string.settings_master_profile_keep_editing).performClick()
        compose.onNodeWithText(draftModel).assertExists()
        text(R.string.api_provider).performScrollTo().performClick()
        compose.onNodeWithText(provider).performScrollTo().performClick()
        text(R.string.settings_discard_changes).performClick()
        waitForField(model)
        compose.onNodeWithText(provider).assertIsDisplayed()
        text(R.string.api_request_manual).performScrollTo().performClick()
        text(R.string.api_address).performScrollTo().assertIsDisplayed()
        text(R.string.api_apply).performScrollTo().assertIsDisplayed()
        text(R.string.api_test).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(draftModel).assertDoesNotExist()
        text(R.string.api_back).performClick()
        text(R.string.settings_discard_changes).performClick()
        check(runBlocking { repo.apiProfile.first() } == savedApi)

        text(R.string.settings_auto_30).performScrollTo().performClick()
        compose.onNode(hasText("Azure Speech") and hasClickAction()).performScrollTo().performClick()
        waitForField("Azure Speech Key")
        val region = if (azure.second == SettingsRepository.AZURE_SPEECH_REGION_CHINA_NORTH3)
            R.string.voice_auto_26 else R.string.voice_auto_27
        text(region).performScrollTo().performClick()
        val field = compose.onNode(hasSetTextAction() and hasText("Azure Speech Key"))
        field.performScrollTo().performTextReplacement("")
        // Only exercise local validation. Never submit a saved key to a provider.
        check(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty())
        text(R.string.voice_auto_45).performScrollTo().performClick()
        text(R.string.voice_auto_14).assertExists()
        text(R.string.voice_auto_16).performScrollTo().performClick()
        text(R.string.settings_master_profile_title).assertIsDisplayed()
        text(R.string.dialogue_playback_title).assertDoesNotExist()
        back()
        check(field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty())
        text(R.string.voice_auto_48).performClick()
        text(R.string.settings_master_profile_keep_editing).performClick()
        text(R.string.settings_master_profile_unsaved).assertExists()
        back()
        text(R.string.settings_discard_changes).performClick()
        text(R.string.settings_auto_27).performScrollTo().performClick()
        text(R.string.settings_master_profile_title).performScrollTo().assertIsDisplayed()
        back()
        text(R.string.settings_auto_38).performScrollTo().performClick()
        text(R.string.diagnostic_export_txt).assertExists()
        back()
        text(R.string.settings_auto_38).performScrollTo().assertIsDisplayed()
        check(savedAzure() == azure)
    }

    @Test fun masterExitWaitsForSuccessfulSaveAndInstantModeRespectsPauses() = withActivity { activity ->
        fun text(id: Int) = compose.onNodeWithText(activity.getString(id))
        var saved = ""
        var exits = 0
        var attempts = 0
        val original = runBlocking { activity.settingsRepository.playerProfile.first() }
        instrumentation.runOnMainSync {
            activity.setContent {
                FgoGotranTheme(darkTheme = false) {
                    TranslationPreferencesScreen(activity.settingsRepository, masterOnly = true, saveProfile = { name, _ ->
                        attempts++
                        if (attempts == 1) error("Offline fixture")
                        saved = name
                    }, onBack = { check(saved == "Test Master"); exits++ })
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("  Test Master  ")
        text(R.string.settings_auto_49).performClick()
        text(R.string.settings_master_save_return).performClick()
        text(R.string.settings_master_profile_save_failed).performScrollTo().assertIsDisplayed()
        check(exits == 0)
        compose.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        text(R.string.settings_master_save_return).performClick()
        compose.waitForIdle()
        check(exits == 1 && attempts == 2)
        check(runBlocking { activity.settingsRepository.playerProfile.first() } == original)
        for (pause in listOf(0, 1)) {
            instrumentation.runOnMainSync {
                activity.setContent {
                    FgoGotranTheme(darkTheme = true) {
                        DialoguePlaybackPreferences(DialoguePlaybackSettings(DialogueTextSpeed.INSTANT, pause),
                            "zh-Hant", false, {}, {})
                    }
                }
            }
            compose.onNodeWithContentDescription(DialoguePlaybackExample.forTarget("zh-Hant").annotatedText)
                .assertExists()
            if (pause == 0) {
                text(R.string.dialogue_playback_replay).assertDoesNotExist()
            } else {
                text(R.string.dialogue_playback_replay).assertHasClickAction()
            }
        }
    }

    @Test fun dialoguePreviewReplaysInlineWithoutChangingPreferences() = withActivity { activity ->
        layouts(activity, { dark ->
            val locale = LocalConfiguration.current.locales[0].toLanguageTag()
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp)) {
                DialoguePlaybackPreferences(DialoguePlaybackSettings(DialogueTextSpeed.QUADRUPLE, 1),
                    locale, bilingual = dark, onSpeed = {}, onPause = {})
            }
        }) { context, _ ->
            val config = context.resources.configuration
            val example = DialoguePlaybackExample.forTarget(config.locales[0].toLanguageTag())
            val sample = hasContentDescription(example.annotatedText, substring = true)
            val band = compose.onNode(sample).performScrollTo().assertIsDisplayed().assertHasNoClickAction()
            compose.onNodeWithText(context.getString(R.string.dialogue_playback_replay))
                .performScrollTo().assertIsDisplayed().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            band.performScrollTo().assertIsDisplayed()
        }
    }

    @Test fun guideIsActionFirstAndStorySearchRestoresCategory() = withActivity { activity ->
        OfflineStoryCatalog.run(activity) { offline -> verifyGuideAndStorySearch(activity, offline) }
    }

    private fun verifyGuideAndStorySearch(activity: MainActivity, offline: Boolean) {
        fun text(id: Int) = compose.onNodeWithText(activity.getString(id))
        text(R.string.home_guide).performScrollTo().performClick()
        text(R.string.guide_quick_start).assertIsDisplayed()
        text(R.string.guide_auto_7).performScrollTo().assertIsDisplayed()
        text(R.string.guide_capture_recovery).assertDoesNotExist()
        text(R.string.guide_faq).performScrollTo().performClick()
        text(R.string.guide_capture_recovery).performScrollTo().assertIsDisplayed()
        text(R.string.guide_auto_20).performScrollTo().assertHasClickAction()
        text(R.string.guide_auto_29).performScrollTo().assertIsDisplayed()
        text(R.string.guide_auto_38).performClick()
        val repo = activity.settingsRepository
        val chapter = runBlocking { repo.storyChapterId.first() }
        val enabled = runBlocking { repo.storyChapterDbEnabled.first() }
        text(R.string.home_story_library_title).performScrollTo().performClick()
        if (offline) {
            compose.waitUntil(10_000) {
                val library = activity.storyChapterRepository
                library.catalogState.value.chapters.any { it.chapterId == OfflineStoryCatalog.CHAPTER_ID } &&
                    library.announcementsState.value.loaded
            }
        }
        val list = compose.onNode(hasScrollToIndexAction() and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        list.performScrollToKey("search")
        text(R.string.story_library_search_hint).assertExists()
        val category = compose.onNode(hasText(activity.getString(R.string.story_library_category_main_story)) and hasClickAction())
        category.performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("ZZZZ-NONEXISTENT-92320857")
        compose.waitUntil(10_000) { activity.storyChapterRepository.catalogState.value.loaded }
        list.performScrollToKey("empty")
        text(R.string.story_library_no_matches).assertIsDisplayed()
        text(R.string.story_library_clear_search).performClick()
        list.performScrollToKey("filters")
        category.assertIsSelected()
        if (offline) {
            list.performScrollToKey(OfflineStoryCatalog.CHAPTER_ID)
            compose.onNodeWithText(OfflineStoryCatalog.TITLE).assertIsDisplayed()
        }
        list.performScrollToIndex(0)
        if (chapter.isNotBlank()) {
            compose.onNodeWithContentDescription(activity.getString(R.string.story_library_switch_title)).assertExists()
        }
        text(R.string.story_library_settings_button).performClick()
        text(R.string.story_library_api_fallback_title).assertIsDisplayed()
        // The chapter card remains composed underneath the modal.
        compose.onAllNodesWithContentDescription(activity.getString(R.string.story_library_switch_title))
            .assertCountEquals(if (chapter.isNotBlank()) 1 else 0)
        check(runBlocking { repo.storyChapterId.first() } == chapter)
        check(runBlocking { repo.storyChapterDbEnabled.first() } == enabled)
    }

    @Test fun destructiveAndDownloadActionsAreExplicit() = withActivity { activity ->
        var clears = 0
        var downloads = 0
        instrumentation.runOnMainSync {
            activity.setContent {
                FgoGotranTheme(darkTheme = true) {
                    Column {
                        DiagnosticActions(count = 3, onExport = {}, onClear = { clears++ })
                        StoryChapterCard(
                            chapter = StoryCatalogChapter(
                                chapterId = "sample", available = true, dbUrl = "https://example.invalid/sample",
                                dbSha256 = "0".repeat(64), dbSize = 12
                            ),
                            title = "Chapter", categoryLabel = "Event", statusText = "Ready",
                            statusColor = MaterialTheme.colorScheme.primary,
                            state = StoryChapterState(
                                selected = false, enabled = false, installed = false,
                                upToDate = false, downloadable = true
                            ),
                            install = StoryInstallUiState(), onOpenDetail = {},
                            onDownload = { downloads++ }, onApply = {}, onCancel = {}
                        )
                    }
                }
            }
        }
        val clear = activity.getString(R.string.diagnostic_clear)
        compose.onNodeWithText(clear).performClick()
        compose.onNodeWithText(activity.getString(R.string.diagnostic_clear_confirm, 3)).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(android.R.string.cancel)).performClick()
        compose.runOnIdle { check(clears == 0) }
        compose.onNodeWithText(clear).performClick()
        compose.onNode(hasText(clear) and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText(activity.getString(R.string.story_library_download_apply)).performClick()
        compose.runOnIdle { check(clears == 1 && downloads == 1) }
    }

    @Test fun shortArcReturnsToAutoFromBattleAndAnnouncesLiveState() = withActivity { activity ->
        val server = mutableStateOf(SettingsRepository.GAME_SERVER_JP)
        val live = mutableStateOf(false)
        val battle = mutableStateOf(true)
        var chosen: TranslationMode? = null
        var dismissals = 0
        instrumentation.runOnMainSync {
            activity.setContent {
                FgoGotranTheme(darkTheme = true) {
                    Box(Modifier.height(260.dp)) {
                        FloatingArcMenu(TranslationMode.AUTO, battle.value, false,
                            server.value, live.value, 28, 220, { dismissals++ },
                            { chosen = it; battle.value = false }, { battle.value = true }, {},
                            { live.value = it }, {}, {}, {})
                    }
                }
            }
        }
        fun nav(index: Int, total: Int) =
            compose.onNodeWithContentDescription(activity.getString(R.string.menu_page, index, total))
        fun count() = (2..9).single { total -> compose.onAllNodesWithContentDescription(
            activity.getString(R.string.menu_page, 1, total)).fetchSemanticsNodes().isNotEmpty() }
        val jp = count()
        val auto = compose.onNodeWithText(activity.getString(R.string.menu_auto))
        val fight = compose.onNodeWithText(activity.getString(R.string.menu_battle))
        fight.assertIsSelected()
        auto.assertIsNotSelected().performClick()
        compose.runOnIdle { check(chosen == TranslationMode.AUTO) }
        auto.assertIsSelected()
        fight.assertIsNotSelected().performClick()
        fight.assertIsSelected()
        nav(1, jp).performClick()
        compose.runOnIdle {
            battle.value = false
            server.value = SettingsRepository.GAME_SERVER_EN
        }
        val other = count()
        check(other <= jp)
        fight.assertDoesNotExist()
        auto.assertIsSelected()
        val toggle = compose.onNodeWithText(activity.getString(R.string.menu_live))
        toggle.assertIsDisplayed().assertIsOff().performClick()
        toggle.assertIsOn()
        for (i in 1..other) {
            nav(i, other).assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        }
        nav(1, other).assertIsDisplayed()
        toggle.assertIsOn()
        check(dismissals == 0)
    }

    @Test fun logKeepsReadingAnchorWithoutCoveringRowsAndScrollsPastTallLines() = withActivity { activity ->
        val history = SessionTranslationHistory
        check(history.entries.value.isEmpty())
        var dismissed = false
        try {
            val late = history.reserveBattleEntry("fixture", "遅れて届く")
            repeat(35) { i ->
                history.add(SessionTranslationEntry(dialogueText = "Row " + i, sourceKey = "row" + i))
            }
            instrumentation.runOnMainSync {
                activity.setContent { FgoGotranTheme(darkTheme = true) { HistoryOverlayPanel { dismissed = true } } }
            }
            compose.waitForIdle()
            val root = activity.window.decorView as ViewGroup
            val list = compose.runOnIdle { root.descendants.filterIsInstance<RecyclerView>().single() }
            val manager = list.layoutManager as LinearLayoutManager
            fun awaitUi(message: String, condition: () -> Boolean) {
                val deadline = android.os.SystemClock.uptimeMillis() + 5000
                while (!compose.runOnIdle(condition)) {
                    check(android.os.SystemClock.uptimeMillis() < deadline) { message }
                    android.os.SystemClock.sleep(30)
                }
            }
            awaitUi("Initial tail") { list.canScrollVertically(-1) && !list.canScrollVertically(1) }
            compose.runOnIdle { manager.scrollToPositionWithOffset(9, -6) }
            awaitUi("Older rows") { list.canScrollVertically(1) && manager.findFirstVisibleItemPosition() == 9 }
            compose.runOnIdle {
                val panel = list.parent as ViewGroup
                check((0 until panel.childCount).none { index ->
                    val view = panel.getChildAt(index)
                    view !== list && view.isShown && view.isClickable
                }) { "A floating control covers the log while reading older rows" }
            }
            val anchor = compose.runOnIdle { list.getChildAt(0).top }
            check(history.completeBattleEntry(late, "Late response", "en"))
            awaitUi("Keep anchor after late insertion") {
                manager.itemCount == 36 && manager.findFirstVisibleItemPosition() == 10 && list.getChildAt(0).top == anchor
            }
            history.add(SessionTranslationEntry(dialogueText = "Long sentence. ".repeat(360), sourceKey = "tall"))
            awaitUi("New result while scrolled up") {
                manager.itemCount == 37 && manager.findFirstVisibleItemPosition() == 10 && list.getChildAt(0).top == anchor
            }
            compose.runOnIdle { manager.scrollToPositionWithOffset(36, 0) }
            awaitUi("Top of oversized entry") { manager.findFirstVisibleItemPosition() == 36 && list.canScrollVertically(1) }
            compose.runOnIdle {
                val tallRow = checkNotNull(manager.findViewByPosition(36))
                val remaining = tallRow.bottom - (list.height - list.paddingBottom)
                check(remaining > 0)
                list.scrollBy(0, remaining)
                check(tallRow.bottom <= list.height - list.paddingBottom) {
                    "Long row ends at ${tallRow.bottom}, viewport ends at ${list.height - list.paddingBottom}"
                }
            }
            awaitUi("Reached bottom of oversized entry") { !list.canScrollVertically(1) }
            history.add(SessionTranslationEntry(dialogueText = "Next line", sourceKey = "next"))
            awaitUi("Follow new rows at bottom") { manager.itemCount == 38 && manager.findLastVisibleItemPosition() == 37 }
            check(!dismissed)
        } finally {
            history.clear()
        }
    }

    private fun layouts(
        activity: MainActivity,
        screen: @Composable (Boolean) -> Unit,
        verify: (ContextThemeWrapper, Int) -> Unit
    ) {
        for (locale in listOf("zh-Hant", "zh-Hans", "en")) for (width in listOf(320, 360))
            for (scale in listOf(1f, 1.5f)) for (dark in listOf(false, true)) {
                val config = Configuration(activity.resources.configuration).apply {
                    setLocale(Locale.forLanguageTag(locale))
                    screenWidthDp = width
                    fontScale = scale
                }
                // LocalizedText also reads the app language preference. Override the read only
                // inside this composition so the phone and any active preferences stay unchanged.
                val localized = object : ContextThemeWrapper(activity, activity.theme) {
                    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                        val original = super.getSharedPreferences(name, mode)
                        if (name != "app_language") return original
                        return object : SharedPreferences by original {
                            override fun getString(key: String, defValue: String?): String? =
                                if (key == "ui_language") locale else original.getString(key, defValue)
                        }
                    }
                }.apply { applyOverrideConfiguration(config) }
                instrumentation.runOnMainSync {
                    val density = Density(activity.window.decorView.width.toFloat() / width, scale)
                    activity.setContent {
                        key(locale, width, scale, dark) {
                            CompositionLocalProvider(
                                LocalContext provides localized, LocalConfiguration provides config, LocalDensity provides density
                            ) {
                                FgoGotranTheme(darkTheme = dark) { screen(dark) }
                            }
                        }
                    }
                }
                compose.waitForIdle()
                try {
                    verify(localized, width)
                } catch (e: AssertionError) {
                    throw AssertionError("Layout $locale/$width/$scale/$dark", e)
                }
            }
    }

    @Test fun settingsDestinationsRemainReachable() = withActivity { activity ->
        layouts(activity, { dark ->
            SettingsScreen(
                activity.settingsRepository, activity.appVersionManager,
                if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT,
                {}, { 0 }, {}, {}, {}, {}, {}
            )
        }) { localized, width ->
            for (id in listOf(R.string.settings_auto_24, R.string.settings_auto_27,
                R.string.settings_auto_30, R.string.ui_language_title, R.string.app_theme_title, R.string.settings_auto_38)) {
                val matches = hasText(localized.getString(id)) and hasClickAction()
                check(compose.onAllNodes(matches).fetchSemanticsNodes().size == 1) {
                    "Missing destination at $width dp " + localized.resources.getResourceEntryName(id)
                }
                val node = compose.onNode(matches)
                node.performScrollTo().assertIsDisplayed()
                check(node.fetchSemanticsNode().size.height >= activity.window.decorView.width * 48f / width - 1f)
            }
        }
    }

    @Test fun compactSettingsAndGuideActionsRemainReachable() = withActivity { activity ->
        fun action(context: ContextThemeWrapper, id: Int) =
            compose.onNode(hasText(context.getString(id)) and hasClickAction()).performScrollTo().assertIsDisplayed()
        layouts(activity, {
            ApiSettingsScreen(activity.settingsRepository, activity.translator) {}
        }) { context, _ ->
            compose.waitUntil(5000) {
                compose.onAllNodesWithText(context.getString(R.string.api_provider)).fetchSemanticsNodes().isNotEmpty()
            }
            action(context, R.string.api_provider)
            action(context, R.string.api_key_show)
            action(context, R.string.api_request_manual)
            action(context, R.string.api_test)
            action(context, R.string.api_apply)
        }
        layouts(activity, {
            VoiceSettingsScreen(activity.settingsRepository, activity.translator, activity.aiVoiceService) {}
        }) { context, _ ->
            action(context, R.string.voice_auto_33)
            action(context, R.string.voice_auto_29)
            action(context, R.string.voice_auto_16)
            compose.onNode(hasText("Azure Speech") and hasClickAction()).performScrollTo().performClick()
            action(context, R.string.voice_auto_45)
            action(context, R.string.voice_auto_20)
        }
        layouts(activity, { GuideScreen {} }) { context, _ ->
            compose.onNodeWithText(context.getString(R.string.guide_quick_start)).assertIsDisplayed()
            compose.onAllNodesWithText("MAX").assertCountEquals(2)
            for (value in 0..1) {
                compose.onAllNodesWithText("MAX")[value].performScrollTo().assertIsDisplayed()
            }
            action(context, R.string.guide_faq).performClick()
            compose.onNodeWithText(context.getString(R.string.guide_capture_recovery)).performScrollTo().assertIsDisplayed()
            action(context, R.string.guide_auto_20)
        }
    }
}
