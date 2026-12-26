package com.fgogotran

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fgogotran.analytics.AppAnalytics
import com.fgogotran.data.SettingsRepository
import com.fgogotran.data.AppThemeMode
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.diagnostic.DiagnosticReportBuilder
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.translation.Translator
import com.fgogotran.ui.component.AutoAppUpdateDialog
import com.fgogotran.ui.component.openAppDownloadPage
import com.fgogotran.update.AppVersionManager
import com.fgogotran.ui.screen.AboutScreen
import com.fgogotran.ui.screen.ApiSettingsScreen
import com.fgogotran.ui.screen.DiagnosticLogScreen
import com.fgogotran.ui.screen.GuideScreen
import com.fgogotran.ui.screen.HomeScreen
import com.fgogotran.ui.screen.OpenSourceLicensesScreen
import com.fgogotran.ui.screen.SettingsScreen
import com.fgogotran.ui.screen.StoryLibraryScreen
import com.fgogotran.ui.screen.TranslationPreferencesScreen
import com.fgogotran.ui.screen.VoiceSettingsScreen
import com.fgogotran.ui.theme.FgoGotranTheme
import com.fgogotran.update.AppVersionCheckResult
import com.fgogotran.update.AppVersionInfo
import com.fgogotran.util.FgoLogger
import com.fgogotran.voice.AiVoiceService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Main Activity hosting the existing OCR feature UI via Jetpack Compose navigation.
 * The isolated Chapter feature has its own presentation-only Activity.
 *
 * ## Screen navigation
 * Uses a simple `when` block on [Screen] enum rather than Navigation Compose —
 * the app has only a handful of screens and no deep-linking requirements, so a full
 * NavController would be overkill.
 *
 * ## Edge-to-edge
 * [enableEdgeToEdge] extends the app content behind the status bar and
 * navigation bar, matching modern Android design conventions.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var systemDarkTheme by mutableStateOf(false)

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var appVersionManager: AppVersionManager
    @Inject lateinit var translator: Translator
    @Inject lateinit var appAnalytics: AppAnalytics
    @Inject lateinit var diagnosticEventStore: DiagnosticEventStore
    @Inject lateinit var diagnosticReportBuilder: DiagnosticReportBuilder
    @Inject lateinit var aiVoiceService: AiVoiceService
    @Inject lateinit var storyChapterRepository: StoryChapterRepository

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshSystemTheme()
        lifecycleScope.launch {
            settingsRepository.debugLoggingEnabled.collect { enabled ->
                FgoLogger.setEnabled(enabled)
            }
        }
        FgoLogger.info("MainActivity", "MainActivity created")
        enableEdgeToEdge()
        setContent {
            val themeMode by settingsRepository.appThemeMode
                .collectAsStateWithLifecycle<AppThemeMode?>(initialValue = null)
            // Do not show a temporary theme while the asynchronous preference read completes.
            val loadedThemeMode = themeMode ?: return@setContent
            FgoGotranTheme(darkTheme = loadedThemeMode.isDark(systemDarkTheme)) {
                MainScreen(
                    settingsRepository,
                    appVersionManager,
                    translator,
                    diagnosticEventStore,
                    diagnosticReportBuilder,
                    aiVoiceService,
                    storyChapterRepository,
                    loadedThemeMode
                )
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshSystemTheme()
        appAnalytics.reportAppProfile(AppLanguageManager.effectiveLanguageTag(this))
    }

    override fun onResume() {
        super.onResume()
        refreshSystemTheme()
        appAnalytics.reportAppForeground(AppLanguageManager.effectiveLanguageTag(this))
    }

    private fun refreshSystemTheme() {
        // The Activity's locale wrapper can contain an older uiMode snapshot.
        // Read the unwrapped application configuration, and update only on lifecycle/config events.
        systemDarkTheme = (applicationContext.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}

/**
 * Top-level navigation state and routing.
 */
enum class Screen {
    HOME,
    GUIDE,
    SETTINGS,
    API_SETTINGS,
    TRANSLATION_PREFERENCES,
    VOICE_SETTINGS,
    DIAGNOSTIC_LOG,
    STORY_LIBRARY,
    ABOUT,
    OPEN_SOURCE_LICENSES
}

/**
 * Root composable managing top-level navigation.
 */
@Composable
fun MainScreen(
    settingsRepository: SettingsRepository,
    appVersionManager: AppVersionManager,
    translator: Translator,
    diagnosticEventStore: DiagnosticEventStore,
    diagnosticReportBuilder: DiagnosticReportBuilder,
    aiVoiceService: AiVoiceService,
    storyChapterRepository: StoryChapterRepository,
    themeMode: AppThemeMode
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentScreen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var settingsDetailParent by rememberSaveable { mutableStateOf(Screen.SETTINGS) }
    fun openSettingsDetail(screen: Screen) {
        settingsDetailParent = currentScreen
        currentScreen = screen
    }
    val settingsScrollState = rememberScrollState()
    var pendingAutoUpdate by remember { mutableStateOf<AppVersionInfo?>(null) }
    val currentVersionName = remember(appVersionManager) { appVersionManager.currentVersionName() }

    LaunchedEffect(appVersionManager, settingsRepository) {
        when (val result = appVersionManager.checkForAutoPrompt()) {
            is AppVersionCheckResult.UpdateAvailable -> {
                val ignoredVersionCode = settingsRepository.getIgnoredAppUpdateVersionCode()
                if (result.info.versionCode > ignoredVersionCode) {
                    pendingAutoUpdate = result.info
                }
            }
            AppVersionCheckResult.UpToDate -> Unit
            is AppVersionCheckResult.Failed -> Unit
        }
    }

    pendingAutoUpdate?.let { update ->
        AutoAppUpdateDialog(
            currentVersionName = currentVersionName,
            update = update,
            onDismiss = { pendingAutoUpdate = null },
            onIgnoreVersion = {
                pendingAutoUpdate = null
                scope.launch {
                    settingsRepository.setIgnoredAppUpdateVersionCode(update.versionCode)
                }
            },
            onUpdateNow = {
                pendingAutoUpdate = null
                openAppDownloadPage(context)
            }
        )
    }

    // enable backscreen
    BackHandler(enabled = currentScreen != Screen.HOME) {
        currentScreen = when (currentScreen) {
            Screen.API_SETTINGS,
            Screen.VOICE_SETTINGS -> settingsDetailParent
            Screen.OPEN_SOURCE_LICENSES -> Screen.ABOUT
            Screen.TRANSLATION_PREFERENCES,
            Screen.DIAGNOSTIC_LOG,
            Screen.ABOUT -> Screen.SETTINGS
            else -> Screen.HOME
        }
    }

    when (currentScreen) {
        Screen.HOME -> HomeScreen(
            settingsRepository = settingsRepository,
            storyChapterRepository = storyChapterRepository,
            diagnosticEventStore = diagnosticEventStore,
            onGuide = { currentScreen = Screen.GUIDE },
            onSettings = { currentScreen = Screen.SETTINGS },
            onApiSettings = { openSettingsDetail(Screen.API_SETTINGS) },
            onVoiceSettings = { openSettingsDetail(Screen.VOICE_SETTINGS) },
            onStoryLibrary = { currentScreen = Screen.STORY_LIBRARY }
        )

        Screen.GUIDE -> GuideScreen(
            onBack = { currentScreen = Screen.HOME }
        )

        Screen.SETTINGS -> SettingsScreen(
            settingsRepository = settingsRepository,
            appVersionManager = appVersionManager,
            themeMode = themeMode,
            onThemeChange = { mode ->
                scope.launch { settingsRepository.setAppThemeMode(mode) }
            },
            onClearTranslationCache = { translator.clearTranslationCache() },
            onApiSettings = { openSettingsDetail(Screen.API_SETTINGS) },
            onTranslationPreferences = { currentScreen = Screen.TRANSLATION_PREFERENCES },
            onVoiceSettings = { openSettingsDetail(Screen.VOICE_SETTINGS) },
            onDiagnosticLog = { currentScreen = Screen.DIAGNOSTIC_LOG },
            onBack = { currentScreen = Screen.HOME },
            scrollState = settingsScrollState,
            onAbout = { currentScreen = Screen.ABOUT }
        )

        Screen.API_SETTINGS -> ApiSettingsScreen(
            settingsRepository = settingsRepository,
            translator = translator,
            onBack = { currentScreen = settingsDetailParent }
        )

        Screen.TRANSLATION_PREFERENCES -> TranslationPreferencesScreen(
            settingsRepository = settingsRepository,
            onBack = { currentScreen = Screen.SETTINGS }
        )

        Screen.VOICE_SETTINGS -> VoiceSettingsScreen(
            settingsRepository = settingsRepository,
            translator = translator,
            aiVoiceService = aiVoiceService,
            onBack = { currentScreen = settingsDetailParent }
        )

        Screen.DIAGNOSTIC_LOG -> DiagnosticLogScreen(
            diagnosticEventStore = diagnosticEventStore,
            diagnosticReportBuilder = diagnosticReportBuilder,
            onBack = { currentScreen = Screen.SETTINGS }
        )

        Screen.STORY_LIBRARY -> StoryLibraryScreen(
            settingsRepository = settingsRepository,
            repository = storyChapterRepository,
            onBack = { currentScreen = Screen.HOME }
        )

        Screen.ABOUT -> AboutScreen(
            settingsRepository = settingsRepository,
            appVersionManager = appVersionManager,
            onOpenLicenses = { currentScreen = Screen.OPEN_SOURCE_LICENSES },
            onBack = { currentScreen = Screen.SETTINGS }
        )

        Screen.OPEN_SOURCE_LICENSES -> OpenSourceLicensesScreen(
            onBack = { currentScreen = Screen.ABOUT }
        )
    }
}
