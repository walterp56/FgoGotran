package com.fgogotran.ui.overlay

import com.fgogotran.speech.SubtitleOverlayGeometry
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Menu Android-sizing and history game-content wiring, alongside pure geometry/sizing tests. */
class OverlayUiSizingWorkflowTest {
    @Test
    fun `voice window grows beyond the phone dialog width then shrinks to shorter rows`() {
        val widths = listOf(200.1f, 1_400.2f, 400.1f).map {
            SubtitleOverlayGeometry.fittedWindowWidth(it, 30, 30, 2_152)
        }
        assertEquals(listOf(261, 1_461, 461), widths)
        assertTrue(widths[1] > 960) // Recorded 320 dp preferred-dialog width at density 3.
        assertTrue(widths.all { it < 2_152 })
    }

    @Test
    fun `voice content width rounds up for the last glyph and never exceeds the safe cap`() {
        assertEquals(2_152, SubtitleOverlayGeometry.fittedWindowWidth(2_091.5f, 30, 30, 2_152))
        assertEquals(2_152, SubtitleOverlayGeometry.fittedWindowWidth(3_000f, 30, 30, 2_152))
        assertEquals(60, SubtitleOverlayGeometry.fittedWindowWidth(0f, 30, 30, 2_152))
        assertEquals(1, SubtitleOverlayGeometry.fittedWindowWidth(0f, 30, 30, 1))
    }

    @Test
    fun `voice window supplies measured pixel width instead of native dialog wrap sizing`() {
        val voice = source("speech/VoiceSubtitleOverlay.kt")
        val window = voice.substringAfter("val params = WindowManager.LayoutParams(").substringBefore("return runCatching")
        assertTrue(window.trimStart().startsWith("1,"))
        assertTrue(window.contains("WindowManager.LayoutParams.WRAP_CONTENT")) // Height stays automatic.
        val sizing = voice.substringAfter("private fun updateWindowWidth(").substringBefore("private fun clearDisplayText")
        assertTrue(sizing.contains("Layout.getDesiredWidth(view.text, view.paint)"))
        assertTrue(sizing.contains("SubtitleOverlayGeometry.fittedWindowWidth("))
        assertTrue(sizing.contains("params.width = width"))
        assertTrue(sizing.contains("windowManager.updateViewLayout(view, params)"))
        val display = voice.substringAfter("private fun updateDisplayText(").substringBefore("private fun updateWindowWidth")
        assertTrue(display.contains("updateWindowWidth(view)"))
    }

    @Test
    fun `arc measures localized sp captions instead of multiplying by the FGO scale`() {
        val menu = source("ui/overlay/FloatingArcMenu.kt")
        for (oldScale in listOf("viewportScale", "scaledArcDp", "scaledArcSp", "REFERENCE_DENSITY")) {
            assertFalse(menu.contains(oldScale))
        }
        assertTrue(menu.contains("rememberTextMeasurer()"))
        assertTrue(menu.contains("fontSize = 11.sp"))
        assertTrue(menu.contains("lineHeight = 14.sp"))
        assertTrue(menu.contains("maxLines = 2"))
        assertTrue(menu.contains("results.none { it.hasVisualOverflow }"))
        assertTrue(menu.contains("WindowInsets.safeDrawing"))
        assertTrue(menu.contains("ArcMenuGeometry.layout("))
        assertTrue(menu.contains("ArcMenuAction.pages(layout.capacity, translationMode, isJapaneseServer)"))
        assertTrue(menu.contains("maxOf(48f, navCaptionSize)"))
        assertTrue(menu.contains("remember(pages) { mutableStateOf(0) }"))
        assertTrue(menu.contains("page = (page + 1) % pages.size"))
        assertFalse(menu.contains("fontScale *"))
    }

    @Test
    fun `menu keeps callbacks selected states and Japanese feature availability`() {
        val menu = source("ui/overlay/FloatingArcMenu.kt")
        for (callback in listOf("LOG -> onHistoryClick()", "CROP -> onCropTranslateClick()",
            "BATTLE -> onBattleModeSelect()", "SUMMON -> onDialogueModeSelect()",
            "LIVE -> onLiveVoiceTranslationToggle(!liveVoiceTranslationEnabled)",
            "onTranslationModeChange(checkNotNull(action.storyMode))", "STOP -> onCloseClick()")) {
            assertTrue(menu.contains(callback), callback)
        }
        assertTrue(menu.contains("battleModeActive -> ArcMenuAction.BATTLE"))
        assertTrue(menu.contains("dialogueModeActive -> ArcMenuAction.SUMMON"))
        assertTrue(menu.contains("else -> ArcMenuAction.story(translationMode)"))
        assertTrue(menu.contains("Modifier.selectable(selected = selected"))
        assertTrue(menu.contains("Modifier.toggleable(value = liveEnabled"))
        assertTrue(menu.contains("SettingsRepository.normalizeGameServer(gameServer) == SettingsRepository.GAME_SERVER_JP"))
        assertFalse(menu.contains("TranslationTrigger"))
    }

    @Test
    fun `history content follows the game viewport while empty text and touch targets remain Android UI`() {
        val history = source("ui/overlay/HistoryOverlayPanel.kt")
        for (oldScale in listOf("scaledHistoryDp", "scaledHistoryTextPx", "REFERENCE_DENSITY")) {
            assertFalse(history.contains(oldScale))
        }
        assertTrue(history.contains("HistoryContentSizing.forScreen(screenWidthPx, screenHeightPx)"))
        assertTrue(history.contains("setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)"))
        assertTrue(history.contains("val displayedTextSizePx = this.textSize"))
        assertTrue(history.contains("textSize = contentSizing.translationTextSizePx"))
        assertTrue(history.contains("textSizePx = contentSizing.originalTextSizePx"))
        assertTrue(history.contains("contentSizing.spacingPx(HISTORY_LINE_SPACING_EXTRA_BASE_DP)"))
        assertTrue(history.contains("row.contentSizing.spacingPx(12)"))
        assertTrue(history.contains("emptyLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, HISTORY_EMPTY_TEXT_SIZE_SP)"))
        assertTrue(history.contains("dp(view.context, HISTORY_SCROLLBAR_TOUCH_SLOP_DP)"))
        assertTrue(history.contains("TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP"))
        assertTrue(history.contains("FgoViewportLayout.viewportForScreen(screenWidthPx, screenHeightPx)"))
        val sizing = source("ui/overlay/HistoryContentSizing.kt")
        assertTrue(sizing.contains("FgoViewportGeometry.referenceScale(width, height)"))
        assertFalse(sizing.contains("displayMetrics"))
        assertFalse(sizing.contains("fontScale"))
        assertFalse(sizing.contains("coerceIn"))
    }

    @Test
    fun `history configuration rebind retains scroll anchor and user interaction guards`() {
        val history = source("ui/overlay/HistoryOverlayPanel.kt")
        assertTrue(history.contains("LocalConfiguration.current"))
        assertTrue(history.contains("configuration.densityDpi, configuration.fontScale"))
        assertTrue(history.contains("configuration.locales.toLanguageTags()"))
        assertTrue(history.contains("state.configuration != configuration"))
        assertTrue(history.contains("state.contentSizing != contentSizing"))
        assertTrue(history.contains("adapter.submitList(entries.map { HistoryRow(it, configuration, contentSizing) })"))
        assertTrue(history.contains("scrollVersion == state.userScrollVersion"))
        assertTrue(history.contains("updateVersion == state.updateVersion"))
        assertTrue(history.contains("entries.indexOfFirst { it.historyId == anchorId }"))
        assertTrue(history.contains("manager.scrollToPositionWithOffset(anchorPosition, anchorOffset)"))
        assertTrue(history.indexOf("val anchorOffset =") < history.indexOf("list.setPadding("))
    }

    @Test
    fun `floating button glyphs fit the dp button rather than enlarge as captions`() {
        val button = source("ui/overlay/FloatingButton.kt")
        assertTrue(button.contains("glyphSizeDp(icon, prominent, contentScale).dp.toPx()"))
        assertTrue(button.contains("baseSizePx.toSp()"))
        assertTrue(button.contains("measurer.measure(label, baseStyle, maxLines = 1, softWrap = false)"))
        assertTrue(button.contains("maxWidth.toPx() / measured.size.width.coerceAtLeast(1)"))
        assertTrue(button.contains("maxHeight.toPx() / measured.size.height.coerceAtLeast(1)"))
        assertFalse(button.contains("scaledGlyphFontSize"))
        assertFalse(button.contains("fontScale"))
        val runner = source("runner/FgoRunnerOverlay.kt")
        assertFalse(runner.contains("currentViewportScale"))
        assertTrue(runner.contains("private fun currentButtonSizePx()"))
    }

    @Test
    fun `large app page labels can wrap without a page redesign`() {
        val picker = source("ui/component/TranslationLanguagePicker.kt")
        assertTrue(picker.contains("FlowRow("))
        assertTrue(picker.contains("TextButton("))
        assertTrue(picker.contains("targetLanguageOptions.map { stringResource(it.labelRes) }"))
        assertTrue(picker.contains("Modifier.width(targetWidth)"))
        assertTrue(picker.contains("heightIn(min = 48.dp)"))
        assertTrue(picker.contains("heightIn(min = targetTextHeight)"))
        assertFalse(picker.contains("OutlinedButton("))
        assertFalse(picker.contains("maxLines = 1"))
        val home = source("ui/screen/HomeScreen.kt").substringAfter("private fun StatusActionCard(")
            .substringBefore("\n@Composable")
        assertTrue(home.contains("Modifier.widthIn(max = 160.dp)"))
        assertTrue(home.contains("Text(actionText)"))
    }

    @Test
    fun `home language picker uses the shared preference above the story library`() {
        val home = source("ui/screen/HomeScreen.kt").substringBefore("private fun ServerPreference(")
        val picker = home.indexOf("TranslationLanguagePicker(selectedLocale = targetLocale)")
        assertTrue(picker > home.indexOf("ServerPreference("))
        assertTrue(picker < home.indexOf("onClick = onStoryLibrary"))
        assertTrue(home.substringBefore("TranslationLanguagePicker(selectedLocale = targetLocale)")
            .trimEnd().endsWith("if (gameServer == SettingsRepository.GAME_SERVER_JP) {"))
        assertTrue(home.contains("settingsRepository.targetLanguage.collectAsState"))
        assertTrue(home.contains("settingsRepository.setTargetLanguage(locale)"))
        val control = source("ui/component/TranslationLanguagePicker.kt").substringAfter("internal fun TranslationLanguagePicker(")
        val direction = control.substringBefore("DropdownMenu(")
        assertTrue(direction.contains("R.string.home_translation_from"))
        assertTrue(direction.contains("R.string.settings_source_japanese"))
        assertTrue(direction.contains("R.string.home_translation_to"))
        assertTrue(direction.contains("stringResource(currentOption.labelRes)"))
        assertFalse(control.contains("settings_auto_23"))
        assertFalse(control.contains("home_translation_language_scope"))
        assertFalse(direction.contains("for (option in targetLanguageOptions)"))
        assertTrue(control.substringAfter("DropdownMenu(").contains("for (option in targetLanguageOptions)"))

        val summary = source("ui/screen/SettingsScreen.kt")
            .substringAfter("iconRes = R.drawable.ic_settings_tune,")
            .substringBefore("iconRes = R.drawable.ic_settings_voice,")
        assertTrue(summary.contains("onClick = onTranslationPreferences"))
        assertTrue(summary.contains("showOriginalGameText"))
        assertTrue(summary.contains("settings_translation_context_summary"))
        assertFalse(summary.contains("settings_auto_7"))
        assertTrue(summary.contains("playerProfile?.name"))
        assertTrue(summary.contains("playerProfile?.gender"))
        assertFalse(summary.contains("targetLanguage"))
        val preferences = source("ui/screen/TranslationPreferencesScreen.kt")
        assertFalse(preferences.contains("setTargetLanguage("))
        assertFalse(preferences.contains("settings_auto_7"))
        assertFalse(source("data/SettingsRepository.kt").contains("translation_include_ruby"))
    }

    private fun source(relativePath: String): String = listOf(
        File("src/main/java/com/fgogotran/$relativePath"),
        File("app/src/main/java/com/fgogotran/$relativePath")
    ).first(File::isFile).readText().replace("\r\n", "\n")
}
