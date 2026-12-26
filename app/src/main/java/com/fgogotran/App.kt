package com.fgogotran

import android.app.Application
import com.fgogotran.data.SettingsRepository
import com.fgogotran.diagnostic.DiagnosticCrashRecorder
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.localization.AppLanguageManager
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application entry point for Hilt dependency injection.
 *
 * The @HiltAndroidApp annotation triggers Hilt's code generator,
 * which creates the base class for the DI component hierarchy.
 * No manual initialization is needed here — all @Singleton @Inject
 * providers are created lazily on first access.
 */
@HiltAndroidApp
class App : Application() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var diagnosticEventStore: DiagnosticEventStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        DiagnosticCrashRecorder.installUncaughtHandler(diagnosticEventStore)
        // A translation language is only stored once someone picks one, so a fresh install
        // always started in Simplified Chinese even on a Traditional Chinese or English
        // interface. Store the interface language on the first launch; afterwards it is a
        // normal setting and later UI-language changes never move it.
        scope.launch {
            settingsRepository.seedInitialTargetLanguageIfUnset(
                AppLanguageManager.effectiveLanguageTag(this@App)
            )
            diagnosticEventStore.awaitLoaded()
            DiagnosticCrashRecorder.importHistoricalExits(this@App, diagnosticEventStore)
        }
    }
}
