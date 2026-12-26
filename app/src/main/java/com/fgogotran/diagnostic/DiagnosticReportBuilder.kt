package com.fgogotran.diagnostic

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.fgogotran.BuildConfig
import com.fgogotran.accessibility.AccessibilityConnectionState
import com.fgogotran.accessibility.FgoAccessibilityService
import com.fgogotran.data.SettingsRepository
import com.fgogotran.data.TranslationApiProfile
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.network.ApiEndpointPolicy
import com.fgogotran.runner.FgoRunnerService
import com.fgogotran.translation.TranslationTrigger
import com.fgogotran.translation.assets.TranslationAssetStore
import com.fgogotran.ui.about.formatDeviceLabel
import com.fgogotran.update.AppVersionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Live, safe snapshot of permissions, runtime services, and active configuration.
 *
 * Used both for the DiagnosticLogScreen health summary card and the exported TXT report header.
 * Never holds API keys, raw custom URLs/IPs, or Azure secrets. [masterNameToRedact] is retained
 * solely to scrub accidental occurrences from exported messages/breadcrumbs and is never emitted.
 */
data class DiagnosticHealthSnapshot(
    val versionName: String,
    val versionCode: Long,
    val isDebugBuild: Boolean,
    val androidRelease: String,
    val sdkInt: Int,
    val deviceLabel: String,
    val supportedAbis: List<String>,
    val screenResolution: String,
    val memoryClassMb: Int,
    val emulatorHint: Boolean,
    val accessibilityState: AccessibilityConnectionState,
    val canTakeScreenshots: Boolean?,
    val canPerformGestures: Boolean?,
    val overlayGranted: Boolean,
    val batteryOptimizationExempt: Boolean,
    val recordAudioGranted: Boolean,
    val notificationsGranted: Boolean,
    val runnerServiceRunning: Boolean,
    val debugLoggingEnabled: Boolean,
    val foregroundTestOverrideEnabled: Boolean,
    val uiLanguage: String,
    val targetLanguage: String,
    val gameServer: String,
    val translationMode: String,
    val ocrEngine: String,
    val backend: String,
    val apiModel: String,
    val endpointKind: String,
    val apiReady: Boolean,
    val samplingMode: String,
    val cacheEnabled: Boolean,
    val showOriginalGameText: Boolean,
    val storyPackEnabled: Boolean,
    val storyChapterId: String,
    val storyChapterVersion: String,
    val storyApiFallback: Boolean,
    val aiVoiceEnabled: Boolean,
    val liveVoiceEnabled: Boolean,
    val azureKeyConfigured: Boolean,
    val azureCloudKind: String,
    val glossaryVersion: String,
    val voiceDataVersion: String,
    val translationAssetsVersion: String,
    val masterNameToRedact: String
) {
    val buildType: String get() = if (isDebugBuild) "debug" else "release"
}

@Singleton
class DiagnosticReportBuilder @Inject constructor(
    @ApplicationContext private val context: Context,
    private val diagnosticEventStore: DiagnosticEventStore,
    private val settingsRepository: SettingsRepository,
    private val translationAssetStore: TranslationAssetStore,
    private val appVersionManager: AppVersionManager
) {
    suspend fun captureHealthSnapshot(): DiagnosticHealthSnapshot = withContext(Dispatchers.IO) {
        val accessibilityState = FgoAccessibilityService.refreshConnectionState(
            context,
            "diagnostic_snapshot"
        )
        val overlayGranted = runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val batteryExempt = runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)
        val recordAudioGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val apiProfile = settingsRepository.apiProfile.first()
        val apiReady = settingsRepository.translationApiReady.first()
        val targetLanguage = settingsRepository.targetLanguage.first()
        val gameServer = settingsRepository.gameServer.first()
        val lastMode = settingsRepository.getLastTranslationMode()
        val activeMode = if (FgoRunnerService.serviceStarted.value) {
            TranslationTrigger.translationMode().name
        } else {
            lastMode
        }
        val ocrEngine = settingsRepository.getOcrEngine()
        val cacheEnabled = settingsRepository.cacheEnabled.first()
        val showOriginal = settingsRepository.showOriginalGameText.first()
        val storyEnabled = settingsRepository.storyChapterDbEnabled.first()
        val storyChapterId = settingsRepository.storyChapterId.first()
        val storyChapterVersion = settingsRepository.storyChapterVersion.first()
        val storyApiFallback = settingsRepository.storyChapterApiFallback.first()
        val aiVoiceEnabled = settingsRepository.aiVoiceEnabled.first()
        val liveVoiceEnabled = settingsRepository.liveVoiceTranslationEnabled.first()
        val azureKeyConfigured = settingsRepository.azureSpeechKey.first().isNotBlank()
        val azureRegion = settingsRepository.azureSpeechRegion.first()
        val azureCloudKind = if (azureRegion.startsWith("china", ignoreCase = true)) {
            "china($azureRegion)"
        } else {
            "global($azureRegion)"
        }
        val glossaryVersion = settingsRepository.dbContentVersion.first()
        val voiceDataVersion = settingsRepository.voiceDataContentVersion.first()
        val assetsVersion = translationAssetStore.readMetadata()?.contentVersion.orEmpty()
        val debugLogging = settingsRepository.debugLoggingEnabled.first()
        val foregroundTestOverride = settingsRepository.foregroundTestOverrideEnabled.first()
        val masterName = settingsRepository.playerName.first()

        val displayMetrics = context.resources.displayMetrics
        val screenResolution = "${displayMetrics.widthPixels}x${displayMetrics.heightPixels} (${displayMetrics.densityDpi}dpi)"
        val memoryClassMb = runCatching {
            context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 0
        }.getOrDefault(0)

        DiagnosticHealthSnapshot(
            versionName = runCatching { appVersionManager.currentVersionName() }.getOrDefault("unknown"),
            versionCode = runCatching { appVersionManager.currentVersionCode() }.getOrDefault(0L),
            isDebugBuild = BuildConfig.DEBUG,
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            deviceLabel = formatDeviceLabel(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty()),
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            screenResolution = screenResolution,
            memoryClassMb = memoryClassMb,
            emulatorHint = detectLikelyEmulator(),
            accessibilityState = accessibilityState,
            canTakeScreenshots = FgoAccessibilityService.currentScreenshotCapability(),
            canPerformGestures = FgoAccessibilityService.currentGestureCapability(),
            overlayGranted = overlayGranted,
            batteryOptimizationExempt = batteryExempt,
            recordAudioGranted = recordAudioGranted,
            notificationsGranted = notificationsGranted,
            runnerServiceRunning = FgoRunnerService.serviceStarted.value,
            debugLoggingEnabled = debugLogging,
            foregroundTestOverrideEnabled = foregroundTestOverride,
            uiLanguage = AppLanguageManager.effectiveLanguageTag(context),
            targetLanguage = targetLanguage,
            gameServer = gameServer,
            translationMode = activeMode,
            ocrEngine = ocrEngine,
            backend = apiProfile.backend,
            apiModel = apiProfile.model.ifBlank { SettingsRepository.defaultApiModel(apiProfile.backend) },
            endpointKind = classifyEndpointKind(apiProfile),
            apiReady = apiReady,
            samplingMode = apiProfile.sampling.mode,
            cacheEnabled = cacheEnabled,
            showOriginalGameText = showOriginal,
            storyPackEnabled = storyEnabled,
            storyChapterId = storyChapterId,
            storyChapterVersion = storyChapterVersion,
            storyApiFallback = storyApiFallback,
            aiVoiceEnabled = aiVoiceEnabled,
            liveVoiceEnabled = liveVoiceEnabled,
            azureKeyConfigured = azureKeyConfigured,
            azureCloudKind = azureCloudKind,
            glossaryVersion = glossaryVersion,
            voiceDataVersion = voiceDataVersion,
            translationAssetsVersion = assetsVersion,
            masterNameToRedact = masterName
        )
    }

    suspend fun buildReportContext(
        snapshot: DiagnosticHealthSnapshot? = null
    ): DiagnosticReportContext = withContext(Dispatchers.IO) {
        val current = snapshot ?: captureHealthSnapshot()
        val recentExits = DiagnosticCrashRecorder.collectRecentAbnormalExits(context, maxResults = 5)
            .map(DiagnosticCrashRecorder::formatExitForExport)
        val breadcrumbs = DiagnosticBreadcrumbs.snapshot(current.masterNameToRedact)
        toReportContext(current, recentExits, breadcrumbs)
    }

    suspend fun buildPlainTextReport(
        eventsToExport: List<DiagnosticEvent>,
        includeTextPreview: Boolean = false,
        snapshot: DiagnosticHealthSnapshot? = null
    ): String {
        diagnosticEventStore.awaitLoaded()
        val reportContext = buildReportContext(snapshot)
        return diagnosticEventStore.buildReport(
            eventsToExport = eventsToExport,
            includeTextPreview = includeTextPreview,
            reportContext = reportContext
        )
    }

    suspend fun exportTextReport(
        eventsToExport: List<DiagnosticEvent>,
        includeTextPreview: Boolean = false,
        snapshot: DiagnosticHealthSnapshot? = null
    ): File {
        val reportContext = buildReportContext(snapshot)
        return diagnosticEventStore.exportTextReport(
            eventsToExport = eventsToExport,
            includeTextPreview = includeTextPreview,
            reportContext = reportContext
        )
    }

    companion object {
        internal fun classifyEndpointKind(profile: TranslationApiProfile): String {
            val defaultUrl = SettingsRepository.defaultApiBaseUrl(profile.backend)
            val endpoint = profile.endpoint.trim()
            if (profile.backend != SettingsRepository.BACKEND_CUSTOM_OPENAI &&
                (endpoint.isBlank() || endpoint.equals(defaultUrl, ignoreCase = true))
            ) {
                return "default"
            }
            if (profile.backend == SettingsRepository.BACKEND_QWEN &&
                SettingsRepository.inferQwenSiteFromBaseUrl(endpoint) != null
            ) {
                return "default_qwen_${SettingsRepository.inferQwenSiteFromBaseUrl(endpoint)}"
            }
            return if (ApiEndpointPolicy.isPrivateLanHttp(endpoint)) {
                "custom_lan_http"
            } else if (endpoint.startsWith("https://", ignoreCase = true)) {
                "custom_https"
            } else {
                "custom_other"
            }
        }

        internal fun toReportContext(
            snapshot: DiagnosticHealthSnapshot,
            processExitLines: List<String> = emptyList(),
            breadcrumbs: List<DiagnosticBreadcrumb> = emptyList()
        ): DiagnosticReportContext {
            val deviceLines = listOf(
                "build_type=${snapshot.buildType}",
                "abis=${snapshot.supportedAbis.joinToString(",").ifBlank { "unknown" }}",
                "screen=${snapshot.screenResolution}",
                "memory_class_mb=${snapshot.memoryClassMb}",
                "emulator_hint=${snapshot.emulatorHint}"
            )
            val healthLines = listOf(
                "accessibility=${snapshot.accessibilityState.name}",
                "can_take_screenshots=${snapshot.canTakeScreenshots?.toString() ?: "n/a"}",
                "can_perform_gestures=${snapshot.canPerformGestures?.toString() ?: "n/a"}",
                "overlay_permission=${snapshot.overlayGranted}",
                "battery_optimization_exempt=${snapshot.batteryOptimizationExempt}",
                "record_audio_permission=${snapshot.recordAudioGranted}",
                "notifications_permission=${snapshot.notificationsGranted}",
                "runner_service_active=${snapshot.runnerServiceRunning}",
                "debug_logging=${snapshot.debugLoggingEnabled}",
                "foreground_test_override=${snapshot.foregroundTestOverrideEnabled}"
            )
            val storySummary = if (snapshot.storyPackEnabled) {
                val chapter = snapshot.storyChapterId.ifBlank { "none" }
                val version = snapshot.storyChapterVersion.ifBlank { "unknown" }
                "enabled(chapter=$chapter, version=$version, api_fallback=${snapshot.storyApiFallback})"
            } else {
                "disabled(selected=${snapshot.storyChapterId.ifBlank { "none" }})"
            }
            val configLines = listOf(
                "ui_language=${snapshot.uiLanguage}",
                "target_language=${snapshot.targetLanguage}",
                "game_server=${snapshot.gameServer}",
                "translation_mode=${snapshot.translationMode}",
                "ocr_engine=${snapshot.ocrEngine}",
                "backend=${snapshot.backend}",
                "model=${snapshot.apiModel}",
                "endpoint_kind=${snapshot.endpointKind}",
                "api_key_ready=${snapshot.apiReady}",
                "sampling_mode=${snapshot.samplingMode}",
                "translation_cache=${snapshot.cacheEnabled}",
                "bilingual_overlay=${snapshot.showOriginalGameText}",
                "story_library=$storySummary",
                "ai_voice=${snapshot.aiVoiceEnabled}",
                "live_voice=${snapshot.liveVoiceEnabled}",
                "azure_cloud=${snapshot.azureCloudKind}",
                "azure_key_configured=${snapshot.azureKeyConfigured}",
                "glossary_db_version=${snapshot.glossaryVersion.ifBlank { "none" }}",
                "voice_data_version=${snapshot.voiceDataVersion.ifBlank { "none" }}",
                "translation_assets_version=${snapshot.translationAssetsVersion.ifBlank { "none" }}"
            )
            return DiagnosticReportContext(
                deviceLines = deviceLines,
                healthLines = healthLines,
                configLines = configLines,
                processExitLines = processExitLines,
                breadcrumbs = breadcrumbs,
                masterNameToRedact = snapshot.masterNameToRedact
            )
        }

        internal fun detectLikelyEmulator(): Boolean {
            val fingerprint = Build.FINGERPRINT.orEmpty().lowercase()
            val model = Build.MODEL.orEmpty().lowercase()
            val hardware = Build.HARDWARE.orEmpty().lowercase()
            val product = Build.PRODUCT.orEmpty().lowercase()
            val brand = Build.BRAND.orEmpty().lowercase()
            return "generic" in fingerprint ||
                "vbox" in fingerprint ||
                "emulator" in model ||
                "sdk_gphone" in product ||
                "goldfish" in hardware ||
                "ranchu" in hardware ||
                "ttvm" in hardware ||
                "nox" in hardware ||
                "mumu" in product ||
                "mumu" in model ||
                "bluestacks" in product ||
                "ldplayer" in product ||
                (brand == "generic" && Build.DEVICE.orEmpty().startsWith("generic"))
        }
    }
}
