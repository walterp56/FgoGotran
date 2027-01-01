package com.fgogotran.accessibility

import com.fgogotran.text.EmphasisRange
import com.fgogotran.text.EmphasisText
import com.fgogotran.ocr.EmphasisSourceMapper
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import com.fgogotran.analytics.AppAnalytics
import com.fgogotran.analytics.AnalyticsUsageOrigin
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.display.OverlayDisplayPolicy
import com.fgogotran.display.OverlayDisplayPolicy.APP_PACKAGE
import com.fgogotran.subtitle.ScreenOcrWorkflowState
import com.fgogotran.subtitle.ScreenOcrWorkflow
import com.fgogotran.battle.BattleSubtitleController
import com.fgogotran.dialoguesubtitle.DialogueSubtitleController
import com.fgogotran.R
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.crop.CropResultOverlay
import com.fgogotran.crop.CropResultRenderer
import com.fgogotran.crop.CropSelectionOverlay
import com.fgogotran.crop.CropTextLine
import com.fgogotran.crop.cropStatusPanelBounds
import com.fgogotran.crop.cropBlocksBackgroundOcr
import com.fgogotran.data.SettingsRepository
import com.fgogotran.game.FgoPackages
import com.fgogotran.game.ForegroundTestOverride
import com.fgogotran.diagnostic.DiagnosticBreadcrumbs
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.ocr.ChoiceOcrContext
import com.fgogotran.ocr.DialogueBackgroundBoxFilter
import com.fgogotran.ocr.DialogueRubyLayout
import com.fgogotran.ocr.FgoStoryTextPalette
import com.fgogotran.ocr.OcrEngine
import com.fgogotran.ocr.OcrContentKind
import com.fgogotran.ocr.OcrCharacterPosition
import com.fgogotran.ocr.OcrInputScale
import com.fgogotran.ocr.OcrTextLine
import com.fgogotran.overlay.BackgroundDetector
import com.fgogotran.overlay.DialogueMarkerReport
import com.fgogotran.overlay.ClassifiedRegion
import com.fgogotran.overlay.DialogueRenderTextPolicy
import com.fgogotran.overlay.FgoScreenRegions
import com.fgogotran.overlay.FgoReferenceRect
import com.fgogotran.overlay.FgoViewportLayout
import com.fgogotran.overlay.OverlayRenderer
import com.fgogotran.overlay.RenderInstruction
import com.fgogotran.overlay.TextRegion
import com.fgogotran.overlay.TranslationOverlay
import com.fgogotran.overlay.DialoguePlaybackFrame
import com.fgogotran.overlay.ChoicePlateGeometry
import com.fgogotran.overlay.ChoiceRenderRegion
import com.fgogotran.overlay.DialoguePlaybackSettings
import com.fgogotran.runner.FgoRunnerOverlay
import com.fgogotran.runner.FgoRunnerService
import com.fgogotran.runner.RunnerSessionContext
import com.fgogotran.story.AutoDialogueHandoffPolicy
import com.fgogotran.story.AutoDialogueRecheck
import com.fgogotran.story.AutoStoryScenePolicy
import com.fgogotran.story.ChoiceRecognitionPolicy
import com.fgogotran.story.ChoiceRetrySource
import com.fgogotran.story.ManualStoryScenePolicy
import com.fgogotran.story.StoryTapHandoff
import com.fgogotran.story.StoryTranslationContentPolicy
import com.fgogotran.story.StoryFramePixels
import com.fgogotran.story.StoryDetector
import com.fgogotran.story.StoryOcrVisualAction
import com.fgogotran.story.StoryOcrVisualBounds
import com.fgogotran.storylibrary.StoryChapterResolver
import com.fgogotran.storylibrary.DialogueSize
import com.fgogotran.storylibrary.StoryApiFallbackGuard
import com.fgogotran.storylibrary.StoryFallbackWarningPolicy
import com.fgogotran.story.StoryOcrVisualDecision
import com.fgogotran.story.StoryOcrVisualGate
import com.fgogotran.story.StoryOcrVisualScope
import com.fgogotran.story.VoiceOnlyStoryState
import com.fgogotran.translation.SceneTranslateInput
import com.fgogotran.translation.SceneTranslateResult
import com.fgogotran.translation.SessionTranslationEntry
import com.fgogotran.translation.SessionTranslationHistory
import com.fgogotran.translation.FgoDialogueSymbols
import com.fgogotran.translation.TextNormalizer
import com.fgogotran.translation.TranslationMode
import com.fgogotran.translation.TranslationTrigger
import com.fgogotran.translation.TranslateResult
import com.fgogotran.translation.Translator
import com.fgogotran.translation.VoiceHintContext
import com.fgogotran.translation.VoiceLineHint
import com.fgogotran.util.FgoLogger
import com.fgogotran.util.observeResponse
import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.framePixels
import com.fgogotran.util.read
import com.fgogotran.voice.AiVoiceService
import com.fgogotran.voice.PreparedVoiceTarget
import com.fgogotran.voice.VoiceDialoguePolicy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt

/**
 * Realtime FGO capture -> OCR -> translation -> overlay pipeline.
 */
@AndroidEntryPoint
class FgoAccessibilityService : AccessibilityService() {
    @Inject lateinit var ocrEngine: OcrEngine
    @Inject lateinit var backgroundDetector: BackgroundDetector
    @Inject lateinit var translationOverlay: TranslationOverlay
    @Inject lateinit var translator: Translator
    @Inject lateinit var overlayRenderer: OverlayRenderer
    @Inject lateinit var storyDetector: StoryDetector
    @Inject lateinit var cropResultOverlay: CropResultOverlay
    @Inject lateinit var cropResultRenderer: CropResultRenderer
    @Inject lateinit var runnerOverlay: FgoRunnerOverlay
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var appAnalytics: AppAnalytics
    @Inject lateinit var aiVoiceService: AiVoiceService
    @Inject lateinit var diagnosticEventStore: DiagnosticEventStore
    @Inject lateinit var ocrWorkflowState: ScreenOcrWorkflowState
    @Inject lateinit var battleSubtitles: BattleSubtitleController
    @Inject lateinit var dialogueSubtitles: DialogueSubtitleController
    @Inject lateinit var cropSelectionOverlay: CropSelectionOverlay
    @Inject lateinit var overlayDisplay: OverlayDisplay
    @Inject lateinit var storyChapterResolver: StoryChapterResolver

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var runnerScope: CoroutineScope? = null
    @Volatile private var runnerContext: RunnerSessionContext? = null
    private var detectionJob: Job? = null
    private var bindingInitialized = false

    private fun activeRunnerContext(): RunnerSessionContext? = runnerContext?.takeIf {
        bindingInitialized && instance === this && FgoRunnerService.sessionGate.isCurrent(it.token) &&
            runnerScope?.coroutineContext?.get(Job)?.isActive == true
    }

    private fun isRunnerWorkCurrent(): Boolean = RunnerSessionContext.current()?.let {
        it === activeRunnerContext()
    } == true

    private suspend fun ensureRunnerWorkCurrent() {
        currentCoroutineContext().ensureActive()
        if (!isRunnerWorkCurrent()) throw CancellationException("Runner session ended or binding replaced")
    }

    private suspend fun <T> withRunnerContext(context: CoroutineContext, block: suspend CoroutineScope.() -> T): T {
        ensureRunnerWorkCurrent()
        var produced: T? = null
        try {
            val result = withContext(context) {
                ensureRunnerWorkCurrent()
                block().also { produced = it; ensureRunnerWorkCurrent() }
            }
            ensureRunnerWorkCurrent()
            return result
        } catch (error: CancellationException) {
            // A dispatcher return can be cancelled after a renderer has allocated its bitmap.
            (produced as? Bitmap)?.takeUnless { it.isRecycled }?.recycle()
            throw error
        }
    }

    private fun launchRunnerWork(
        context: CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
        block: suspend CoroutineScope.() -> Unit
    ): Job? {
        val admitted = activeRunnerContext() ?: return null
        // An old coroutine must not adopt the newly started runner/binding.
        if (RunnerSessionContext.current()?.let { it !== admitted } == true) return null
        return runnerScope?.launch(context) { ensureRunnerWorkCurrent(); block() }
    }

    fun startRunnerSession(token: Long) {
        if (!bindingInitialized || instance !== this || !FgoRunnerService.sessionGate.isCurrent(token)) return
        if (activeRunnerContext()?.token == token) return
        stopRunnerSession()
        val stamp = RunnerSessionContext(token)
        runnerContext = stamp
        runnerScope = CoroutineScope(serviceScope.coroutineContext +
            SupervisorJob(serviceScope.coroutineContext[Job]) + stamp)
        restoreLastTranslationMode()
        warmUpManualPipeline()
    }
    private val storyOcrVisualGate = StoryOcrVisualGate()
    private val storyApiFallbackGuard = StoryApiFallbackGuard()
    private val storyTapHandoff = StoryTapHandoff(NEXT_DIALOGUE_POLL_TIMEOUT)
    private val voiceOnlyStoryState = VoiceOnlyStoryState<VisualTextMask>()
    private var voiceOnlyRequestSerial = 0L
    private var isProcessing = false
    private var foregroundTestOverrideEnabled = false
    private val foregroundTestOverride = ForegroundTestOverride()
    private var battleMonitoring = false
    private var battleScanJob: Job? = null
    private val battleFrameBusy: Boolean
        get() = battleScanJob?.isCompleted == false
    private var nextBattleScanAt = 0L
    private var dialogueMonitoring = false
    private var dialogueScanJob: Job? = null
    private val dialogueFrameBusy: Boolean get() = dialogueScanJob?.isCompleted == false
    private val subtitleFrameBusy: Boolean get() = battleFrameBusy || dialogueFrameBusy
    private var nextDialogueScanAt = 0L
    private var translationJob: Job? = null
    private var cropTranslationJob: Job? = null
    private var transientForegroundLossJob: Job? = null
    private var transientForegroundLossStartedAt = 0L
    private var stopVersion = 0L
    private var screenWidth = 0
    private var screenHeight = 0
    private var isFgoForeground = false
    private val isEffectiveFgoForeground: Boolean
        get() = foregroundTestOverride.isEffective(foregroundTestOverrideEnabled, isFgoForeground)

    private var lastManualRenderedSourceText = ""
    private var lastSemiAutoRenderedSourceText = ""
    private var lastSemiAutoChoiceRenderedSourceText = ""
    private var lastAutoRenderedSourceText = ""
    private var lastManualRenderedStabilityKey = ""
    private var lastSemiAutoRenderedStabilityKey = ""
    private var lastSemiAutoChoiceRenderedStabilityKey = ""
    private var lastAutoRenderedStabilityKey = ""
    private var autoScanReadyAt = 0L
    private var semiAutoBackgroundRetryAt = 0L
    private var semiAutoBlankOcrStreak = 0
    private var semiAutoScreenshotFailStreak = 0
    private var autoBackgroundRetryAt = 0L
    private var autoScreenshotFailStreak = 0
    private var nextStoryBackgroundScanAt = 0L
    private var emptyOcrRetryStreak = 0
    private var dialogueFallbackMaskPrev1: VisualTextMask? = null
    private var dialogueFallbackMaskPrev2: VisualTextMask? = null
    private var dialogueFallbackEvidencePrev1 = false
    private var dialogueFallbackEvidencePrev2 = false
    private var isForwardingOverlayTap = false
    private val emptyChoiceOcrCooldown = ChoiceRecognitionPolicy.EmptyOcrCooldown()
    private var tapAdvancePolling = false
    private var failedAutoRenderFingerprint = ""
    private var failedAutoRenderRetryAt = 0L
    private var autoTapHandoffPreviousFingerprint = ""
    private var autoObservedStage = AutoStoryScenePolicy.Stage.WAITING
    private val dialogueRecheck = AutoDialogueRecheck<CompletedDialogue>()
    private var voiceOnlyAutoObservedStage = AutoStoryScenePolicy.Stage.WAITING
    private var overlayButtonTouchActive = false
    private var overlayButtonLongPressHandled = false
    private var overlayButtonTouchCancelled = false
    private var overlayButtonDownX = 0f
    private var overlayButtonDownY = 0f
    private var overlayButtonDragging = false
    private var overlayButtonLongPressJob: Job? = null
    private var currentPlayerName = ""
    private var showOriginalGameText = false
    private var dialoguePlaybackSettings = DialoguePlaybackSettings()

    private var gameServer = SettingsRepository.DEFAULT_GAME_SERVER
    private var translationContextEnabled = SettingsRepository.DEFAULT_TRANSLATION_CONTEXT_ENABLED
    private var translationContextSceneCount = SettingsRepository.DEFAULT_TRANSLATION_CONTEXT_SCENE_COUNT
    @Volatile
    private var aiVoiceEnabled = false
    private var aiVoiceApiHintsEnabled = SettingsRepository.DEFAULT_AI_VOICE_API_HINTS_ENABLED
    private var aiVoiceNamedDialogueEnabled = SettingsRepository.DEFAULT_AI_VOICE_NAMED_DIALOGUE_ENABLED
    private var aiVoiceNoSpeakerDialogueEnabled = SettingsRepository.DEFAULT_AI_VOICE_NO_SPEAKER_DIALOGUE_ENABLED
    private var aiVoiceChoiceTextEnabled = SettingsRepository.DEFAULT_AI_VOICE_CHOICE_TEXT_ENABLED
    private var aiVoiceMasterVoice = SettingsRepository.DEFAULT_AI_VOICE_MASTER_VOICE
    private var lastScreenshotErrorCode = 0

    /**
     * Serializes every OCR screenshot and paces accessibility captures. Story scans,
     * battle scans, crop requests and freshness checks all share this one queue, so
     * the platform never sees two overlapping takeScreenshot() calls.
     */
    private val screenshotMutex = Mutex()
    private var lastAccessibilityScreenshotAt = 0L
    private var cachedNameOcr: CachedNameOcr? = null
    private var voiceOnlyCachedNameOcr: CachedNameOcr? = null

    private val unsupportedFgoLikePackageLoggedAt = LinkedHashMap<String, Long>()
    companion object {
        private const val DETECTION_INTERVAL = 120L
        private const val STORY_BACKGROUND_IDLE_INTERVAL = 400L
        private const val DIAMOND_WAIT_RETRY_INTERVAL = 400L
        private const val EMPTY_OCR_RETRY_BASE_MS = 400L
        private const val EMPTY_OCR_RETRY_MAX_MS = 1_200L
        private const val EMPTY_OCR_MAX_RETRIES = 3
        private const val FALLBACK_MAX_OCR_LINES = 10
        private const val FALLBACK_MAX_OCR_CHARS = 90
        private const val FALLBACK_MIN_STORY_CONFIDENCE = 0.85f
        private const val CAPTURE_SETTLE_DELAY = 16L
        private const val SEMI_AUTO_CHOICE_RETRY_DELAY_MS = 250L
        private const val MANUAL_MENU_DISMISS_SETTLE_DELAY = 300L
        private const val TRANSIENT_SYSTEM_UI_FOREGROUND_RECHECK_DELAY = 3_000L
        private const val TRANSIENT_SYSTEM_UI_FOREGROUND_MAX_DELAY = 30_000L
        private const val TAP_TRANSLATION_READ_HOLD_DELAY = 120L
        private const val NEXT_DIALOGUE_POLL_INTERVAL = 400L
        private const val NEXT_DIALOGUE_POLL_TIMEOUT = 2_500L
        private const val TAP_PASSTHROUGH_SETTLE_DELAY = 56L
        private const val TAP_REPLAY_DURATION_MS = 80L
        private const val TAP_REPLAY_TIMEOUT = 500L
        private const val VOICE_HINT_REQUEST_TIMEOUT_MS = 2_500L
        private const val OVERLAY_BUTTON_LONG_PRESS_TIMEOUT = 420L
        private const val OVERLAY_BUTTON_TOUCH_SLOP = 18f
        private const val CROP_TRANSLATION_MAX_TOKENS = 512
        private const val CROP_OCR_SCALE = 2
        private const val CHOICE_OCR_SCALE = 2
        private const val MIN_FIXED_SLOT_CONFIDENCE = 0.55f
        private const val SEMI_AUTO_BLANK_OCR_BASE_COOLDOWN = 300L
        private const val SEMI_AUTO_BLANK_OCR_MAX_COOLDOWN = 900L
        private const val SEMI_AUTO_SCREENSHOT_FAIL_BASE_COOLDOWN = 250L
        private const val SEMI_AUTO_SCREENSHOT_FAIL_MAX_COOLDOWN = 1_000L
        private const val AUTO_SCREENSHOT_FAIL_BASE_COOLDOWN = 250L
        private const val AUTO_SCREENSHOT_FAIL_MAX_COOLDOWN = 1_000L
        private const val FRESHNESS_CHECK_SOURCE_AGE_MS = 800L
        private const val UNSUPPORTED_FGO_PACKAGE_LOG_COOLDOWN_MS = 10L * 60L * 1000L
        private const val VISUAL_FINGERPRINT_STEP = 3
        private const val VISUAL_FINGERPRINT_MAX_DIFF_RATIO = 0.035f
        private const val AUTO_FAILED_TRANSLATION_RETRY_COOLDOWN = 5_000L
        private const val RED_DIALOGUE_OCR_SCALE = 2
        private const val RED_DIALOGUE_SCAN_STEP = 3
        private const val RED_DIALOGUE_MIN_SAMPLE_PIXELS = 18
        private const val RED_DIALOGUE_MIN_SAMPLE_RATIO = 0.0006f
        private const val RED_DIALOGUE_FORCE_FALLBACK_RATIO = 0.0025f
        /** A coloured name needs this much more support than the runner-up, else it stays white. */
        private const val NAME_COLOR_MIN_WINNER_RATIO = 1.5f

        /** Warn when an OCR line reaches the narrowed region's edge: the name may be clipped. */
        private const val NAME_PLATE_CLIP_WARNING_MARGIN_PX = 8

        /** PaddleOCR's name box can include scenery; only text-coloured strokes size the cover. */
        private const val NAME_INK_NEIGHBOUR_DROP = 60
        private const val NAME_INK_MIN_GLYPH_PIXELS = 24

        private const val NAME_INK_PADDING = 2

        /** Parenthesized/space-separated name suffixes have a deliberate wide visual gap. */
        private const val NAME_INK_GROUP_GAP_HEIGHT_RATIO = 1.35f
        private const val NAME_OCR_CACHE_MAX_DIFF_RATIO = 0.01f

        /** Safety cap only: FGO readings can be long katakana names such as クルーシブル・オブ・サイクロプス. */
        private const val RUBY_MAX_CHARS = 28
        private const val RUBY_MAX_BASE_CHARS = 12
        /**
         * Upper bound for "this box is a reading" relative to the main-line height reference.
         *
         * Measured readings range from ~0.40x (long reading over a long base word) to ~0.7x (a short
         * reading sitting over a single kanji, whose OCR box is relatively taller), so 0.55 was too
         * tight and dropped those frames. This bound only has to stay below a full-size dialogue
         * line: the pairing geometry below (small gap to the line underneath + horizontal overlap)
         * is what actually separates readings from real dialogue lines.
         */
        private const val RUBY_HEIGHT_RATIO = 0.72f
        /** Measured pairing geometry: ruby bottom ~0.10 x line height above the line top. */
        private const val RUBY_PAIR_GAP_MAX_RATIO = 0.5f
        private const val RUBY_PAIR_GAP_MAX_RATIO_RELAXED = 0.9f
        private const val RUBY_PAIR_OVERLAP_TOLERANCE_PX = 18
        private const val LOG_TEXT_CHUNK_SIZE = 900
        private const val MIN_PALETTE_TEXT_PIXELS = 8
        private const val NO_SPEAKER_PROFILE_ID = "no_speaker"
        private const val MASTER_PROFILE_MALE = "藤丸立香(男)"
        private const val MASTER_PROFILE_FEMALE = "藤丸立香(女)"
        private const val SCREENSHOT_ERROR_BITMAP_UNAVAILABLE = -1
        private const val SCREENSHOT_ERROR_TIMEOUT = -2

        /**
         * AOSP rejects takeScreenshot() calls that arrive less than ~333ms apart with
         * ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT. 400ms keeps a safety margin and
         * matches what the reference accessibility capture projects use.
         */
        private const val ACCESSIBILITY_SCREENSHOT_MIN_INTERVAL_MS = 400L
        private const val ACCESSIBILITY_SCREENSHOT_RETRY_DELAY_MS = 400L
        private const val ACCESSIBILITY_SCREENSHOT_MAX_RETRIES = 2
        private const val SCREENSHOT_TIMEOUT_MS = 3_000L
        private val FGO_RENDER_WHITE = Color.rgb(218, 218, 218)
        private val FGO_RENDER_RED = Color.rgb(220, 0, 0)

        private val _serviceStarted = mutableStateOf(false)
        val serviceStarted: State<Boolean>
            get() = _serviceStarted

        @Volatile
        var instance: FgoAccessibilityService? = null
            private set(value) {
                field = value
                _serviceStarted.value = value != null
            }

        fun currentScreenshotCapability(): Boolean? =
            runCatching { instance?.canTakeScreenshots() }.getOrNull()

        fun currentGestureCapability(): Boolean? =
            runCatching { instance?.canPerformGestures() }.getOrNull()

        private val _connectionState = mutableStateOf(AccessibilityConnectionState.UNKNOWN)
        val connectionState: State<AccessibilityConnectionState>
            get() = _connectionState

        /** A listed service may have lost its binding; neither system listing proves readiness. */
        fun refreshConnectionState(context: Context, reason: String): AccessibilityConnectionState {
            val connected = instance != null
            val managerListed = if (connected) null else listedByAccessibilityManager(context)
            val settingsListed = if (connected) null else listedInSecureSettings(context)
            val next = resolveAccessibilityConnectionState(connected, managerListed, settingsListed)
            val previous = _connectionState.value
            if (previous != next) {
                _connectionState.value = next
                FgoLogger.info(
                    "Accessibility",
                    "Connection state $previous -> $next ($reason; manager=$managerListed, settings=$settingsListed)"
                )
            }
            return next
        }

        private fun listedByAccessibilityManager(context: Context): Boolean? = runCatching {
            val expected = ComponentName(context, FgoAccessibilityService::class.java)
            val manager = context.getSystemService(AccessibilityManager::class.java)
                ?: error("AccessibilityManager unavailable")
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { ComponentName.unflattenFromString(it.id) == expected }
        }.getOrNull()

        private fun listedInSecureSettings(context: Context): Boolean? {
            return runCatching {
                val resolver = context.contentResolver
                val expected = ComponentName(context, FgoAccessibilityService::class.java)
                Settings.Secure.getString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                    .split(':')
                    .mapNotNull { ComponentName.unflattenFromString(it.trim()) }
                    .any { it.packageName == expected.packageName && it.className == expected.className }
            }.getOrNull()
        }
    }

    private val tag = "Accessibility"
    private data class RegionSourceText(
        val region: ClassifiedRegion,
        val text: String,
        val voiceText: String = "",
        /** Main dialogue boxes only; paired ruby boxes must not create a render row. */
        val dialogueRenderLineBounds: List<DialogueRenderTextPolicy.LineBounds> = emptyList(),
        val emphasisRanges: List<EmphasisRange> = emptyList()
    )

    private data class CompletedDialogue(
        val startedAt: Long,
        val scene: SceneSource,
        val translation: SceneTranslateResult,
        val voiceTarget: PreparedVoiceTarget?,
        val instructions: List<RenderInstruction>
    )

    private data class SceneSource(
        val regions: List<RegionSourceText>,
        val input: SceneTranslateInput,
        val voiceDialogue: String?,
        val fingerprint: String,
        val stabilityKey: String,
        val hasDialogue: Boolean,
        val contextGeneration: Long
    ) {
        val hasChoices: Boolean get() = regions.any { it.region.region == TextRegion.CHOICE_BUTTON }
        val translationContent = StoryTranslationContentPolicy.evaluate(input)
    }

    private data class OcrRegionTarget(
        val bounds: Rect,
        val region: TextRegion
    )

    private data class CachedNameOcr(
        val cropBounds: Rect,
        val mask: VisualTextMask,
        val region: ClassifiedRegion
    )

    private data class ChoiceRecognitionResult(
        val bounds: List<Rect>,
        val regions: List<ClassifiedRegion>
    ) {
        val isComplete: Boolean
            get() = regions.all { it.region == TextRegion.CHOICE_BUTTON } &&
                ChoiceRecognitionPolicy.isComplete(
                    bounds.map { FgoReferenceRect(it.left, it.top, it.right, it.bottom) },
                    regions.map {
                        val box = it.boundingBox
                        FgoReferenceRect(box.left, box.top, box.right, box.bottom) to
                            it.lines.joinToString("\n") { line -> line.text }
                    }
                )
    }

    private data class ManualScanResult(
        val regions: List<ClassifiedRegion>,
        val sceneSource: SceneSource? = null
    )

    private data class VoiceOnlyScanResult(
        val sceneSource: SceneSource,
        val dialogueRecognitionToken: Long? = null,
        val choiceFrame: StoryTapHandoff.ChoiceFrame? = null,
        val choiceDeparture: Boolean = false
    )

    private data class VoiceOnlyDialogueCompletion(val complete: Boolean, val byFallback: Boolean)

    private enum class RubyDetectionMode {
        STRICT,
        PERMISSIVE
    }

    private data class DialogueSourceText(
        val translationText: String,
        val voiceText: String,
        val mainLineBounds: List<DialogueRenderTextPolicy.LineBounds>
    )

    private sealed class AutoScanResult {
        data class Ready(
            val sceneSource: SceneSource?,
            val storyVisualRecognitionToken: Long? = null,
            val choiceHandoff: Boolean = false,
            val autoChoiceFrame: StoryTapHandoff.ChoiceFrame? = null
        ) : AutoScanResult()

        object Waiting : AutoScanResult()
        object EmptyCompletedDialogue : AutoScanResult()
    }

    private enum class ProcessingMode(val userInitiated: Boolean) {
        MANUAL_TAP(true),
        SEMI_AUTO_CHOICE_TAP(true),
        SEMI_AUTO_BACKGROUND(false),
        AUTO_BACKGROUND(false);

        val recognizesChoices: Boolean
            get() = ChoiceRecognitionPolicy.canRecognize(userInitiated, this == AUTO_BACKGROUND)

        val analyticsMode: String
            get() = when (this) {
                MANUAL_TAP -> "manual"
                SEMI_AUTO_CHOICE_TAP, SEMI_AUTO_BACKGROUND -> "semi_auto"
                AUTO_BACKGROUND -> "auto"
            }
    }

    private var stopObservingDisplay: (() -> Unit)? = null
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) {
            if (displayId != overlayDisplay.id || instance !== this@FgoAccessibilityService) return
            markFgoForegroundLost(APP_PACKAGE)
            overlayDisplay.select(Display.DEFAULT_DISPLAY)
        }
    }

    private fun clearPreviousTarget(resetSubtitles: Boolean = true) {
        cancelCurrentTranslation()
        stopSubtitleMonitoring(resetSession = resetSubtitles)
        resetOverlayButtonTouch()
        // Detach the old touch listener as well as clearing its bitmap.
        translationOverlay.hideAll()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (bindingInitialized) {
            FgoRunnerService.sessionGate.captureActiveToken()?.let(::startRunnerSession)
            return
        }
        bindingInitialized = true
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, null)
        stopObservingDisplay = overlayDisplay.observe {
            clearPreviousTarget()
            initScreenSize()
            FgoLogger.info(tag, "Target display=${overlayDisplay.id} size=${screenWidth}x$screenHeight")
        }
        ocrWorkflowState.select(ScreenOcrWorkflow.STORY)
        watchDebugLogging()
        initScreenSize()
        battleSubtitles.init(this)
        dialogueSubtitles.init(this)
        translationOverlay.init(
            serviceContext = this,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            onOverlayTap = { x, y -> handleTranslatedOverlayTap(x, y) },
            onOverlayTouch = { event -> handleTranslatedOverlayTouch(event) }
        )
        cropResultOverlay.init(
            serviceContext = this,
            onTap = { x, y -> handleCropResultTap(x, y) },
            onTouch = { event -> handleCropResultOverlayTouch(event) }
        )
        updateFloatingHandleGestureExclusion(runnerOverlay.dockHandleScreenBounds())
        watchGameServer()
        watchPlayerName()
        watchOriginalTextDisplay()
        serviceScope.launch {
            settingsRepository.dialoguePlaybackSettings.collect { dialoguePlaybackSettings = it }
        }
        watchTranslationContext()
        watchVoiceReadScope()
        serviceScope.launch {
            settingsRepository.foregroundTestOverrideEnabled.collect { enabled ->
                if (foregroundTestOverrideEnabled == enabled) return@collect
                foregroundTestOverrideEnabled = enabled
                val activePackage = rootInActiveWindow?.packageName?.toString()
                foregroundTestOverride.observeExternalPackage(
                    activePackage?.takeIf { enabled && it.isEligibleForegroundTestPackage() }
                )
                cancelCurrentTranslation()
                stopSubtitleMonitoring()
                nextBattleScanAt = 0L
                if (!isEffectiveFgoForeground) {
                    translationOverlay.hideAll()
                    cropResultOverlay.hide()
                }
                FgoLogger.info(tag, "Foreground test override changed: enabled=$enabled")
            }
        }
        FgoRunnerService.sessionGate.captureActiveToken()?.let(::startRunnerSession)
        refreshAccessibilityConnectionState("service_connected")
        FgoLogger.info(tag, "Gesture injection available: ${canPerformGestures()}")
        FgoLogger.info(tag, "Screenshot capability: ${canTakeScreenshots()}")
        FgoLogger.info(tag, "Service connected: ${screenWidth}x${screenHeight}")
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_INFO,
            category = DiagnosticEventStore.CATEGORY_SETUP,
            eventId = "accessibility_service_connected",
            title = "无障碍服务已连接",
            message = "截图能力=${canTakeScreenshots()}，屏幕=${screenWidth}x${screenHeight}"
        )
        DiagnosticBreadcrumbs.record(
            "Accessibility",
            "connected screenshot=${canTakeScreenshots()} gesture=${canPerformGestures()} screen=${screenWidth}x${screenHeight}"
        )
    }

    private fun watchPlayerName() {
        serviceScope.launch {
            settingsRepository.playerName.collect { name ->
                currentPlayerName = TextNormalizer.normalizeForTranslation(name)
            }
        }
    }

    private fun watchOriginalTextDisplay() {
        serviceScope.launch {
            settingsRepository.showOriginalGameText.collect { enabled ->
                showOriginalGameText = enabled
            }
        }
    }

    private fun watchTranslationContext() {
        serviceScope.launch {
            settingsRepository.translationContextEnabled.collect { enabled ->
                translationContextEnabled = enabled
            }
        }
        serviceScope.launch {
            settingsRepository.translationContextSceneCount.collect { sceneCount ->
                translationContextSceneCount =
                    SettingsRepository.normalizeTranslationContextSceneCount(sceneCount)
            }
        }
    }

    private fun watchVoiceReadScope() {
        serviceScope.launch {
            settingsRepository.aiVoiceEnabled.collect { enabled ->
                if (aiVoiceEnabled != enabled && !isJapaneseServer()) resetVoiceOnlyStoryState()
                aiVoiceEnabled = enabled
            }
        }
        serviceScope.launch {
            settingsRepository.aiVoiceApiHintsEnabled.collect { enabled ->
                aiVoiceApiHintsEnabled = enabled
            }
        }
        serviceScope.launch {
            settingsRepository.aiVoiceNamedDialogueEnabled.collect { enabled ->
                if (aiVoiceNamedDialogueEnabled != enabled && !isJapaneseServer()) resetVoiceOnlyStoryState()
                aiVoiceNamedDialogueEnabled = enabled
            }
        }
        serviceScope.launch {
            settingsRepository.aiVoiceNoSpeakerDialogueEnabled.collect { enabled ->
                if (aiVoiceNoSpeakerDialogueEnabled != enabled && !isJapaneseServer()) resetVoiceOnlyStoryState()
                aiVoiceNoSpeakerDialogueEnabled = enabled
            }
        }
        serviceScope.launch {
            settingsRepository.aiVoiceChoiceTextEnabled.collect { enabled ->
                if (aiVoiceChoiceTextEnabled != enabled && !isJapaneseServer()) resetVoiceOnlyStoryState()
                aiVoiceChoiceTextEnabled = enabled
            }
        }
        serviceScope.launch {
            settingsRepository.aiVoiceMasterVoice.collect { masterVoice ->
                val normalized = SettingsRepository.normalizeAiVoiceMasterVoice(masterVoice)
                if (aiVoiceMasterVoice != normalized && !isJapaneseServer()) resetVoiceOnlyStoryState()
                aiVoiceMasterVoice = normalized
            }
        }
    }

    private fun watchGameServer() {
        serviceScope.launch {
            settingsRepository.gameServer.collect { server ->
                val normalizedServer = SettingsRepository.normalizeGameServer(server)
                if (normalizedServer == gameServer) return@collect
                gameServer = normalizedServer
                ocrWorkflowState.select(ScreenOcrWorkflow.STORY)
                stopSubtitleMonitoring()
                cancelCurrentTranslation()
                if (!isJapaneseServer()) {
                    translationOverlay.hideAll()
                    cropResultOverlay.hide()
                }
                runnerOverlay.refreshButtonMode()
                FgoLogger.info(tag, "Game server mode changed: $normalizedServer")
            }
        }
    }

    private fun watchDebugLogging() {
        serviceScope.launch {
            settingsRepository.debugLoggingEnabled.collect { enabled ->
                FgoLogger.setEnabled(enabled)
            }
        }
    }

    private fun isJapaneseServer(): Boolean {
        return SettingsRepository.normalizeGameServer(gameServer) == SettingsRepository.GAME_SERVER_JP
    }

    private fun isEnglishServer(): Boolean {
        return SettingsRepository.normalizeGameServer(gameServer) == SettingsRepository.GAME_SERVER_EN
    }

    private fun restoreLastTranslationMode() {
        TranslationTrigger.setTranslationMode(TranslationMode.MANUAL)
        launchRunnerWork {
            val restoredMode = runCatching {
                settingsRepository.getLastTranslationMode().toTranslationMode()
            }.getOrElse { error ->
                if (error is CancellationException) throw error
                FgoLogger.warn(tag, "Failed to restore translation mode; using manual", error)
                TranslationMode.MANUAL
            }
            ensureRunnerWorkCurrent()
            if (!ocrWorkflowState.isSubtitle) applyTranslationMode(restoredMode)
            startDetectionLoop()
            FgoLogger.debug(tag, "Restored translation mode: $restoredMode")
        }
    }

    private fun warmUpManualPipeline() {
        launchRunnerWork(Dispatchers.Default) {
            ocrEngine.warmUp()
        }
        launchRunnerWork(Dispatchers.IO) {
            translator.warmUp()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        val isFgoEvent = packageName.isSupportedFgoPackage()
        if (packageName.isTransientSystemUiPackage()) {
            if (isEffectiveFgoForeground) scheduleTransientForegroundLoss(packageName)
            return
        }
        if (packageName.isNonBlockingOverlayPackage()) {
            cancelTransientForegroundLoss()
            return
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (isFgoEvent && event.isDialogueAdvanceEvent() && overlayDisplay.acceptsInteraction(event)) {
                cancelTransientForegroundLoss()
                onDialogueAdvanceObserved()
            }
            return
        }

        // Do not move idle service windows around as the user browses other apps.
        if (!isFgoEvent && packageName != APP_PACKAGE && activeRunnerContext() == null) {
            markFgoForegroundLost(packageName)
            return
        }
        val change = overlayDisplay.follow(event)
        if (change == OverlayDisplay.Change.IGNORED) return
        cancelTransientForegroundLoss()
        // A display switch already runs clearPreviousTarget via the display observer.
        if (change == OverlayDisplay.Change.APP) clearPreviousTarget()
        val targetChanged = change != OverlayDisplay.Change.UNCHANGED
        if (isFgoEvent) {
            if (foregroundTestOverride.observeExternalPackage(null) && !targetChanged) {
                stopSubtitleMonitoring(resetSession = false)
            }
            if (!isFgoForeground) {
                FgoLogger.info(tag, "FGO foreground detected: event=$packageName")
            }
            isFgoForeground = true
        } else {
            if (packageName != APP_PACKAGE) recordUnsupportedFgoLikePackage(packageName, event)
            markFgoForegroundLost(packageName, targetChanged = targetChanged)
        }
    }

    private fun scheduleTransientForegroundLoss(packageName: String) {
        transientForegroundLossJob?.cancel()
        if (transientForegroundLossStartedAt == 0L) {
            transientForegroundLossStartedAt = SystemClock.elapsedRealtime()
        }
        FgoLogger.debug(tag, "Transient system UI event while FGO foreground; delaying foreground loss: event=$packageName")
        transientForegroundLossJob = serviceScope.launch {
            delay(TRANSIENT_SYSTEM_UI_FOREGROUND_RECHECK_DELAY)
            transientForegroundLossJob = null
            val activePackage = rootInActiveWindow?.packageName?.toString()
            when {
                foregroundTestOverrideEnabled && activePackage != null &&
                    activePackage == foregroundTestOverride.externalPackageName -> {
                    cancelTransientForegroundLoss()
                }
                activePackage?.isSupportedFgoPackage() == true -> {
                    cancelTransientForegroundLoss()
                    FgoLogger.debug(tag, "FGO still active after transient system UI; keeping foreground")
                }
                activePackage?.isNonBlockingOverlayPackage() == true -> {
                    cancelTransientForegroundLoss()
                    FgoLogger.debug(tag, "Non-blocking overlay active after transient UI; keeping FGO foreground")
                }
                activePackage == null ||
                        activePackage == APP_PACKAGE ||
                        activePackage.isTransientSystemUiPackage() -> {
                    val waitingFor = SystemClock.elapsedRealtime() - transientForegroundLossStartedAt
                    if (waitingFor >= TRANSIENT_SYSTEM_UI_FOREGROUND_MAX_DELAY) {
                        FgoLogger.debug(
                            tag,
                            "Transient system UI persisted for ${waitingFor}ms; keeping last FGO foreground"
                        )
                        cancelTransientForegroundLoss()
                    } else {
                        FgoLogger.debug(
                            tag,
                            "Transient system UI still active after ${waitingFor}ms; keeping FGO foreground"
                        )
                        scheduleTransientForegroundLoss(packageName)
                    }
                }
                else -> {
                    markFgoForegroundLost(activePackage, delayed = true)
                }
            }
        }
    }

    private fun cancelTransientForegroundLoss() {
        transientForegroundLossJob?.cancel()
        transientForegroundLossJob = null
        transientForegroundLossStartedAt = 0L
    }

    private fun markFgoForegroundLost(
        packageName: String, delayed: Boolean = false, targetChanged: Boolean = false
    ) {
        val wasFgoForeground = isFgoForeground
        if (isFgoForeground) {
            val delayLabel = if (delayed) " after transient delay" else ""
            FgoLogger.info(tag, "FGO foreground lost$delayLabel: event=$packageName")
        }
        isFgoForeground = false
        val externalPackage = packageName.takeIf {
            foregroundTestOverrideEnabled && it.isEligibleForegroundTestPackage()
        }
        val testTargetChanged = foregroundTestOverride.observeExternalPackage(externalPackage)
        cancelTransientForegroundLoss()
        // A repeated event from the same external app must leave manual GO results intact,
        // even with the foreground test override off.
        if (!targetChanged && (testTargetChanged || wasFgoForeground)) {
            clearPreviousTarget(resetSubtitles = false)
        }
    }

    private fun restoreFgoForegroundAfterCapture(reason: String) {
        // Manual GO can capture ordinary apps. Only recover an unknown or actual FGO target.
        if (overlayDisplay.ownerPackage?.isSupportedFgoPackage() == false) return
        if (foregroundTestOverrideEnabled) return
        if (isFgoForeground) return
        isFgoForeground = true
        cancelTransientForegroundLoss()
        FgoLogger.info(tag, "FGO foreground restored from OCR capture: $reason")
    }

    /**
     * A dead binding is the usual reason a user sees "已启用" in the system settings
     * while the app still cannot take screenshots. Recording it lets the UI and the
     * diagnostic log point at the real fix (toggle the service off and on again).
     */
    override fun onUnbind(intent: Intent?): Boolean {
        stopRunnerSession()
        resetOverlayButtonTouch()
        FgoLogger.warn(tag, "Service unbound by the system")
        DiagnosticBreadcrumbs.record("Accessibility", "service unbound")
        storyTapHandoff.clear()
        emptyChoiceOcrCooldown.reset()
        resetVoiceOnlyStoryState()
        // Drop the instance first: the binding is already gone, so every caller that
        // checks instance != null must stop treating the service as usable.
        if (instance === this) instance = null
        ocrWorkflowState.select(ScreenOcrWorkflow.STORY)
        refreshAccessibilityConnectionState("unbind")
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {
        FgoLogger.warn(tag, "Service interrupted")
        DiagnosticBreadcrumbs.record("Accessibility", "service interrupted")
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_SETUP,
            eventId = "accessibility_service_interrupted",
            title = "无障碍服务被系统中断",
            message = "系统触发了无障碍服务中断，已暂停当前翻译"
        )
        resetOverlayButtonTouch()
        // Feedback interruption is not service teardown. Keep the scopes alive so
        // the still-bound service can resume OCR when the user returns to FGO.
        ocrWorkflowState.select(ScreenOcrWorkflow.STORY)
        cancelTransientForegroundLoss()
        cancelCurrentTranslation()
        stopSubtitleMonitoring()
        translationOverlay.hideAll()
        cropResultOverlay.hide()
    }

    override fun onDestroy() {
        stopObservingDisplay?.invoke()
        if (bindingInitialized) getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        stopRunnerSession()
        resetOverlayButtonTouch()
        if (instance === this) instance = null
        storyTapHandoff.clear()
        emptyChoiceOcrCooldown.reset()
        resetVoiceOnlyStoryState()
        ocrWorkflowState.select(ScreenOcrWorkflow.STORY)
        cancelTransientForegroundLoss()
        translationOverlay.destroy()
        cropResultOverlay.destroy()
        battleSubtitles.destroy()
        dialogueSubtitles.destroy()
        refreshAccessibilityConnectionState("destroy")
        serviceScope.cancel()
        super.onDestroy()
    }

    fun setTranslationMode(mode: TranslationMode, persist: Boolean = true) {
        DiagnosticBreadcrumbs.record("Accessibility", "mode=${mode.name}")
        if (ocrWorkflowState.isSubtitle) setScreenOcrWorkflow(ScreenOcrWorkflow.STORY)
        if (activeRunnerContext() != null) applyTranslationMode(mode)
        if (persist) {
            serviceScope.launch(Dispatchers.IO) {
                settingsRepository.setLastTranslationMode(mode.name)
            }
        }
    }

    /** Compatibility entry point; selection has a single owner for all three OCR workflows. */
    fun setBattleModeEnabled(enabled: Boolean) {
        setScreenOcrWorkflow(if (enabled) ScreenOcrWorkflow.BATTLE_SUBTITLE else ScreenOcrWorkflow.STORY)
    }

    fun setDialogueSubtitleModeEnabled(enabled: Boolean) {
        setScreenOcrWorkflow(if (enabled) ScreenOcrWorkflow.DIALOGUE_SUBTITLE else ScreenOcrWorkflow.STORY)
    }

    private fun setScreenOcrWorkflow(workflow: ScreenOcrWorkflow) {
        if (workflow != ScreenOcrWorkflow.STORY && (activeRunnerContext() == null || !isJapaneseServer())) return
        if (ocrWorkflowState.selected.value == workflow) return

        cancelCurrentTranslation()
        stopSubtitleMonitoring()
        ocrWorkflowState.select(workflow)
        nextBattleScanAt = 0L
        nextDialogueScanAt = 0L
        translationOverlay.hideAll()
        cropResultOverlay.hide()

        if (workflow != ScreenOcrWorkflow.STORY) {
            // Explicit subtitle selection is a story-context boundary, not a detected battle.
            SessionTranslationHistory.clearSceneDialogueContext()
        }
        // A workflow change starts a new reading context for the fallback breaker too.
        storyApiFallbackGuard.onSceneChanged()
        FgoLogger.info(tag, "Screen OCR workflow selected: $workflow")

        runnerOverlay.refreshButtonMode()
    }

    private fun applyTranslationMode(mode: TranslationMode) {
        TranslationTrigger.setTranslationMode(mode)
        cancelCurrentTranslation()
        cropResultOverlay.hide()
        if (mode != TranslationMode.MANUAL) {
            autoScanReadyAt = SystemClock.elapsedRealtime() + MANUAL_MENU_DISMISS_SETTLE_DELAY
            FgoLogger.debug(tag, "Translation mode enabled: $mode")
        } else {
            autoScanReadyAt = 0L
            FgoLogger.debug(tag, "Translation mode set to manual")
        }
        runnerOverlay.refreshButtonMode()
    }

    private fun String.toTranslationMode(): TranslationMode {
        return runCatching {
            TranslationMode.valueOf(SettingsRepository.normalizeTranslationMode(this))
        }.getOrDefault(TranslationMode.MANUAL)
    }

    fun requestManualTranslation(afterMenuDismiss: Boolean = false): Boolean {
        val session = activeRunnerContext() ?: return false
        if (cropSelectionOverlay.isShowing() || cropTranslationJob?.isCompleted == false) {
            FgoLogger.debug(tag, "Manual translation ignored while Crop owns OCR")
            return false
        }
        if (ocrWorkflowState.isSubtitle) return false
        if (!TranslationTrigger.canUserTapTranslate()) return false
        cropResultOverlay.hide()
        if (!canStartScreenTranslationNow()) {
            FgoLogger.debug(
                tag,
                "Manual translation queued: foreground=$isEffectiveFgoForeground, " +
                        "processing=$isProcessing, tapPolling=$tapAdvancePolling, " +
                        "forwardingTap=$isForwardingOverlayTap, " +
                        "uiBlocking=${TranslationTrigger.isUiBlockingOcr()}"
            )
            TranslationTrigger.requestTranslation(session.token, afterMenuDismiss)
            return true
        }

        startManualTranslation(
            afterMenuDismiss = afterMenuDismiss,
            requestedMode = TranslationTrigger.translationMode()
        )
        return true
    }

    private fun canStartScreenTranslationNow(): Boolean {
        return activeRunnerContext() != null && !isProcessing &&
                translationJob?.isCompleted != false &&
                !subtitleFrameBusy &&
                !isCropBlockingOcr() &&
                !tapAdvancePolling &&
                !isForwardingOverlayTap &&
                !TranslationTrigger.isUiBlockingOcr()
    }

    private fun isCropBlockingOcr(): Boolean = cropBlocksBackgroundOcr(
        selectorVisible = cropSelectionOverlay.isShowing(),
        cropJob = cropTranslationJob,
        resultVisible = cropResultOverlay.isShowing()
    )

    private fun onDialogueAdvanceObserved() {
        dialogueRecheck.invalidate()
        voiceOnlyStoryState.onAdvanceObserved()
        if (translationOverlay.isShowing()) {
            FgoLogger.debug(tag, "FGO dialogue advance detected; hiding translated overlay for next OCR")
            translationOverlay.hide()
        }
        semiAutoBackgroundRetryAt = 0L
        autoBackgroundRetryAt = 0L
        nextStoryBackgroundScanAt = 0L
        emptyOcrRetryStreak = 0
        semiAutoBlankOcrStreak = 0
        semiAutoScreenshotFailStreak = 0
        autoScreenshotFailStreak = 0
        resetDialogueFallbackState()
    }

    private fun startManualTranslation(
        afterMenuDismiss: Boolean = false,
        requestedMode: TranslationMode = TranslationMode.MANUAL
    ) {
        if (activeRunnerContext() == null) return
        val processingMode = if (requestedMode == TranslationMode.SEMI_AUTO) {
            ProcessingMode.SEMI_AUTO_CHOICE_TAP
        } else {
            ProcessingMode.MANUAL_TAP
        }
        if (!isEffectiveFgoForeground) {
            FgoLogger.debug(tag, "$processingMode requested while FGO foreground flag is stale; attempting capture")
        }
        TranslationTrigger.cancelPendingTranslation()
        translationJob = launchRunnerWork {
            if (afterMenuDismiss) delay(MANUAL_MENU_DISMISS_SETTLE_DELAY)
            processScreen(processingMode)
        }
    }

    /** Pause work, not the selected workflow. Keep cancelled owners available for join(). */
    fun prepareForCropSelection(): Boolean {
        if (activeRunnerContext() == null || !isJapaneseServer() ||
            !isEffectiveFgoForeground || TranslationTrigger.isUiBlockingOcr()) return false
        cancelCurrentTranslation()
        battleSubtitles.pause()
        battleScanJob?.cancel()
        dialogueSubtitles.pause()
        dialogueScanJob?.cancel()
        return true
    }

    fun requestCropTranslation(bounds: Rect): Boolean {
        if (activeRunnerContext() == null) return false
        if (!isJapaneseServer()) {
            FgoLogger.debug(tag, "Crop translation rejected outside JP server mode")
            return false
        }
        if (!isEffectiveFgoForeground || TranslationTrigger.isUiBlockingOcr()) {
            FgoLogger.warn(tag, "Crop translation rejected; FGO foreground=$isEffectiveFgoForeground")
            return false
        }

        val interruptedTranslation = translationJob
        val interruptedCropTranslation = cropTranslationJob
        val interruptedBattleScan = battleScanJob
        val interruptedDialogueScan = dialogueScanJob
        cancelCurrentTranslation(preserveCropSelection = true)
        battleSubtitles.pause()
        interruptedBattleScan?.cancel()
        dialogueSubtitles.pause()
        interruptedDialogueScan?.cancel()
        val cropVersion = stopVersion
        cropTranslationJob = launchRunnerWork {
            if (interruptedTranslation?.isCompleted == false ||
                interruptedCropTranslation?.isCompleted == false ||
                interruptedBattleScan?.isCompleted == false || interruptedDialogueScan?.isCompleted == false) {
                FgoLogger.debug(
                    tag,
                    "Crop translation waiting for interrupted pipeline: " +
                        "processing=$isProcessing, battle=$battleFrameBusy"
                )
            }
            // Cancel is not completion: native OCR and its bitmap cleanup still own
            // the engine. Re-Crop also waits for the original retained story owner.
            interruptedTranslation?.join()
            interruptedCropTranslation?.join()
            interruptedBattleScan?.join()
            interruptedDialogueScan?.join()
            ensureRunnerWorkCurrent()
            if (cropVersion != stopVersion || !isEffectiveFgoForeground) return@launchRunnerWork
            if (battleScanJob === interruptedBattleScan) battleScanJob = null
            if (dialogueScanJob === interruptedDialogueScan) dialogueScanJob = null
            processCropTranslation(Rect(bounds), cropVersion)
        }
        cropTranslationJob?.let { runnerOverlay.showCropTranslationLoading(it) }
        return cropTranslationJob != null
    }

    fun clearCropTranslationOverlay() {
        cropTranslationJob?.cancel()
        cropResultOverlay.hide()
        runnerOverlay.clearCropSelectionUi()
    }

    fun onHistoryVisibilityChanged(visible: Boolean) {
        if (visible) {
            battleSubtitles.pause()
            battleScanJob?.cancel()
            dialogueSubtitles.pause()
            dialogueScanJob?.cancel()
        }
    }

    fun stopRunnerSession(expectedToken: Long? = runnerContext?.token) {
        val ended = runnerContext ?: return
        if (expectedToken != ended.token) return
        runnerContext = null
        runnerScope?.cancel()
        runnerScope = null
        detectionJob = null
        aiVoiceService.stopRunnerSession(ended.token)
        FgoLogger.info(tag, "Runner service stopped; disabling active translation")
        ocrWorkflowState.select(ScreenOcrWorkflow.STORY)
        TranslationTrigger.setTranslationMode(TranslationMode.MANUAL)
        autoScanReadyAt = 0L
        tapAdvancePolling = false
        cancelCurrentTranslation()
        stopSubtitleMonitoring()
        translationOverlay.hideAll()
        cropResultOverlay.hide()
    }

    private fun cancelCurrentTranslation(preserveCropSelection: Boolean = false) {
        stopVersion++
        resetVoiceOnlyStoryState()
        storyTapHandoff.clear()
        TranslationTrigger.cancelPendingTranslation()
        translationJob?.cancel()
        cropTranslationJob?.cancel()
        // Retain the last owner until completion, just like battleScanJob. A new
        // Crop must be able to join cancelled work across selection/confirmation.
        lastManualRenderedSourceText = ""
        lastSemiAutoRenderedSourceText = ""
        lastSemiAutoChoiceRenderedSourceText = ""
        lastAutoRenderedSourceText = ""
        lastManualRenderedStabilityKey = ""
        lastSemiAutoRenderedStabilityKey = ""
        lastSemiAutoChoiceRenderedStabilityKey = ""
        lastAutoRenderedStabilityKey = ""
        storyOcrVisualGate.reset()
        failedAutoRenderFingerprint = ""
        failedAutoRenderRetryAt = 0L
        resetSemiAutoBackgroundState()
        isForwardingOverlayTap = false
        tapAdvancePolling = false
        autoTapHandoffPreviousFingerprint = ""
        autoObservedStage = AutoStoryScenePolicy.Stage.WAITING
        emptyChoiceOcrCooldown.reset()
        translationOverlay.hide()
        cropResultOverlay.hide()
        if (!preserveCropSelection) runnerOverlay.clearCropSelectionUi()
    }

    private fun resetVoiceOnlyStoryState() {
        voiceOnlyStoryState.reset()
        voiceOnlyAutoObservedStage = AutoStoryScenePolicy.Stage.WAITING
        voiceOnlyCachedNameOcr = null
    }

    private fun isSemiAutoBackgroundCoolingDown(): Boolean {
        if (!TranslationTrigger.isSemiAutoEnabled()) return false
        val now = SystemClock.elapsedRealtime()
        return now < semiAutoBackgroundRetryAt
    }

    private fun resetSemiAutoBackgroundState() {
        dialogueRecheck.invalidate()
        semiAutoBackgroundRetryAt = 0L
        autoBackgroundRetryAt = 0L
        nextStoryBackgroundScanAt = 0L
        emptyOcrRetryStreak = 0
        semiAutoBlankOcrStreak = 0
        semiAutoScreenshotFailStreak = 0
        autoScreenshotFailStreak = 0
        resetDialogueFallbackState()
    }

    private fun resetSemiAutoBackoff() {
        semiAutoBackgroundRetryAt = 0L
        semiAutoBlankOcrStreak = 0
        semiAutoScreenshotFailStreak = 0
        emptyOcrRetryStreak = 0
    }

    private fun delaySemiAutoBackgroundFor(durationMs: Long, reason: String) {
        if (!TranslationTrigger.isSemiAutoEnabled()) return
        val retryAt = SystemClock.elapsedRealtime() + durationMs
        if (retryAt > semiAutoBackgroundRetryAt) {
            semiAutoBackgroundRetryAt = retryAt
        }
        if (retryAt > nextStoryBackgroundScanAt) {
            nextStoryBackgroundScanAt = retryAt
        }
        FgoLogger.debug(tag, "Semi-auto background delayed ${durationMs}ms: $reason")
    }

    private fun rememberSemiAutoBlankOcr() {
        if (!TranslationTrigger.isSemiAutoEnabled()) return
        semiAutoBlankOcrStreak++
        semiAutoScreenshotFailStreak = 0
        val cooldown = (SEMI_AUTO_BLANK_OCR_BASE_COOLDOWN * semiAutoBlankOcrStreak)
            .coerceAtMost(SEMI_AUTO_BLANK_OCR_MAX_COOLDOWN)
        delaySemiAutoBackgroundFor(cooldown, "blank dialogue OCR")
    }

    private fun rememberSemiAutoScreenshotFailure() {
        if (!TranslationTrigger.isSemiAutoEnabled()) return
        semiAutoScreenshotFailStreak++
        semiAutoBlankOcrStreak = 0
        val cooldown = (SEMI_AUTO_SCREENSHOT_FAIL_BASE_COOLDOWN * semiAutoScreenshotFailStreak)
            .coerceAtMost(SEMI_AUTO_SCREENSHOT_FAIL_MAX_COOLDOWN)
        delaySemiAutoBackgroundFor(cooldown, "screenshot failed")
    }

    private fun isAutoBackgroundCoolingDown(): Boolean {
        if (!TranslationTrigger.isAutoTranslateEnabled()) return false
        return SystemClock.elapsedRealtime() < autoBackgroundRetryAt
    }

    private fun delayAutoBackgroundFor(durationMs: Long, reason: String) {
        if (!TranslationTrigger.isAutoTranslateEnabled()) return
        val retryAt = SystemClock.elapsedRealtime() + durationMs
        if (retryAt > autoBackgroundRetryAt) {
            autoBackgroundRetryAt = retryAt
        }
        if (retryAt > nextStoryBackgroundScanAt) {
            nextStoryBackgroundScanAt = retryAt
        }
        FgoLogger.debug(tag, "Auto background delayed ${durationMs}ms: $reason")
    }

    private fun resetAutoBackoff() {
        autoBackgroundRetryAt = 0L
        autoScreenshotFailStreak = 0
        emptyOcrRetryStreak = 0
    }

    private fun rememberAutoScreenshotFailure() {
        if (!TranslationTrigger.isAutoTranslateEnabled()) return
        autoScreenshotFailStreak++
        val cooldown = (AUTO_SCREENSHOT_FAIL_BASE_COOLDOWN * autoScreenshotFailStreak)
            .coerceAtMost(AUTO_SCREENSHOT_FAIL_MAX_COOLDOWN)
        delayAutoBackgroundFor(cooldown, "screenshot failed")
    }

    private fun rememberDialogueWait(mode: ProcessingMode) {
        when (mode) {
            ProcessingMode.SEMI_AUTO_BACKGROUND -> {
                semiAutoBlankOcrStreak = 0
                semiAutoScreenshotFailStreak = 0
                delaySemiAutoBackgroundFor(DIAMOND_WAIT_RETRY_INTERVAL, "dialogue marker not ready")
            }
            ProcessingMode.AUTO_BACKGROUND -> {
                autoScreenshotFailStreak = 0
                delayAutoBackgroundFor(DIAMOND_WAIT_RETRY_INTERVAL, "dialogue marker not ready")
            }
            else -> Unit
        }
    }

    private fun rememberEmptyOcrRetry(mode: ProcessingMode) {
        emptyOcrRetryStreak = (emptyOcrRetryStreak + 1).coerceAtMost(EMPTY_OCR_MAX_RETRIES)
        val durationMs = (EMPTY_OCR_RETRY_BASE_MS * emptyOcrRetryStreak).coerceAtMost(EMPTY_OCR_RETRY_MAX_MS)
        when (mode) {
            ProcessingMode.SEMI_AUTO_BACKGROUND -> delaySemiAutoBackgroundFor(durationMs, "empty OCR")
            ProcessingMode.AUTO_BACKGROUND -> delayAutoBackgroundFor(durationMs, "empty OCR")
            else -> Unit
        }
    }

    private fun stopBattleMonitoring(resetSession: Boolean = true) {
        battleMonitoring = false
        battleScanJob?.cancel()
        if (resetSession) battleSubtitles.reset() else battleSubtitles.suspendObservation()
        // Keep the cancelled job as the busy owner until its OCR call and bitmap cleanup finish.
    }

    private fun stopDialogueMonitoring(resetSession: Boolean = true) {
        dialogueMonitoring = false
        dialogueScanJob?.cancel()
        if (resetSession) dialogueSubtitles.reset() else dialogueSubtitles.suspendObservation()
        // A cancelled native call remains the resource owner until cleanup completes.
    }

    private fun stopSubtitleMonitoring(resetSession: Boolean = true) {
        stopBattleMonitoring(resetSession)
        stopDialogueMonitoring(resetSession)
    }

    private fun monitorDialogueIfReady() {
        val eligible = ocrWorkflowState.isDialogue && isEffectiveFgoForeground && isJapaneseServer() &&
            FgoRunnerService.serviceStarted.value && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!eligible) {
            if (dialogueMonitoring) stopDialogueMonitoring(resetSession =
                !isJapaneseServer() || !FgoRunnerService.serviceStarted.value)
            return
        }
        dialogueMonitoring = true
        if (TranslationTrigger.isUiBlockingOcr() || translationOverlay.isShowing() || isCropBlockingOcr() ||
            tapAdvancePolling || isForwardingOverlayTap) {
            dialogueSubtitles.pause()
            return
        }
        dialogueSubtitles.resume()
        dialogueSubtitles.refreshCaption()
        if (isProcessing || translationJob?.isCompleted == false || subtitleFrameBusy ||
            SystemClock.elapsedRealtime() < nextDialogueScanAt) return
        dialogueScanJob = launchRunnerWork {
            var frame: Bitmap? = null
            try {
                frame = takeScreenshotCompat(timingLabel = "DIALOGUE_SUBTITLE")
                ensureRunnerWorkCurrent()
                val capturedAt = SystemClock.elapsedRealtime()
                nextDialogueScanAt = capturedAt + ACCESSIBILITY_SCREENSHOT_MIN_INTERVAL_MS
                if (frame != null) dialogueSubtitles.inspect(frame, capturedAt)
                else dialogueSubtitles.observationUnavailable()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                ensureRunnerWorkCurrent()
                dialogueSubtitles.observationUnavailable()
                FgoLogger.warn(tag, "Dialogue subtitle scan failed", error)
                diagnosticEventStore.record(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                    eventId = "dialogue_subtitle_scan_failed",
                    title = "语音剧情字幕扫描失败",
                    message = error.message.orEmpty().ifBlank { error::class.java.simpleName },
                    server = gameServer,
                    mode = "DIALOGUE_SUBTITLE",
                    errorCode = error::class.java.simpleName,
                    throwable = error
                )
            } finally { frame?.recycle() }
        }
    }

    private fun monitorBattleIfReady() {
        val eligible = ocrWorkflowState.isBattle && isEffectiveFgoForeground && isJapaneseServer() &&
            FgoRunnerService.serviceStarted.value && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!eligible) {
            if (battleMonitoring) stopBattleMonitoring(resetSession =
                !isJapaneseServer() || !FgoRunnerService.serviceStarted.value)
            return
        }
        battleMonitoring = true
        if (TranslationTrigger.isUiBlockingOcr() || translationOverlay.isShowing() || isCropBlockingOcr() ||
            tapAdvancePolling || isForwardingOverlayTap) {
            battleSubtitles.pause()
            return
        }
        battleSubtitles.resume()
        battleSubtitles.refreshCaption()
        if (isProcessing || translationJob?.isCompleted == false || subtitleFrameBusy || SystemClock.elapsedRealtime() < nextBattleScanAt) return
        battleScanJob = launchRunnerWork {
            var frame: Bitmap? = null
            try {
                val capturedAt = SystemClock.elapsedRealtime()
                frame = takeScreenshotCompat()
                ensureRunnerWorkCurrent()
                if (frame != null) battleSubtitles.inspect(frame, capturedAt)
                else battleSubtitles.observationUnavailable()
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                ensureRunnerWorkCurrent()
                battleSubtitles.observationUnavailable()
                FgoLogger.warn(tag, "Battle subtitle scan failed", error)
                diagnosticEventStore.record(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                    eventId = "battle_subtitle_scan_failed",
                    title = "战斗字幕扫描失败",
                    message = error.message.orEmpty().ifBlank { error::class.java.simpleName },
                    server = gameServer,
                    mode = "BATTLE_SUBTITLE",
                    errorCode = error::class.java.simpleName,
                    throwable = error
                )
            }
            finally {
                frame?.recycle()
                // Battle subtitles stay on screen long enough that one paced scan per 400ms is
                // plenty; the screenshot funnel enforces the same interval for accessibility.
                if (isRunnerWorkCurrent()) {
                    val interval = battleSubtitles.scanIntervalMs.coerceAtLeast(400L)
                    nextBattleScanAt = SystemClock.elapsedRealtime() + interval
                }
            }
        }
    }

    private fun startDetectionLoop() {
        if (detectionJob?.isActive == true) return
        detectionJob = launchRunnerWork {
            while (isActive) {
                try {
                    ensureRunnerWorkCurrent()
                    if (ocrWorkflowState.isSubtitle) {
                        TranslationTrigger.cancelPendingTranslation()
                        if (ocrWorkflowState.isBattle) monitorBattleIfReady() else monitorDialogueIfReady()
                    } else {
                        if (battleMonitoring) stopBattleMonitoring()
                        if (dialogueMonitoring) stopDialogueMonitoring()
                        if (canStartScreenTranslationNow()) {
                            val translationMode = TranslationTrigger.translationMode()
                            val manualRequest = if (TranslationTrigger.canUserTapTranslate()) {
                                TranslationTrigger.consumeRequest(RunnerSessionContext.current()!!.token)
                            } else {
                                null
                            }
                            if (manualRequest != null) {
                                FgoLogger.debug(tag, "Translate Now requested")
                                val waitForMenuDismissal = manualRequest.afterMenuDismiss
                                cropResultOverlay.hide()
                                startManualTranslation(
                                    afterMenuDismiss = waitForMenuDismissal,
                                    requestedMode = translationMode
                                )
                            } else if (isEffectiveFgoForeground &&
                                translationMode != TranslationMode.MANUAL &&
                                !translationOverlay.isShowing() &&
                                !(translationMode == TranslationMode.SEMI_AUTO && isSemiAutoBackgroundCoolingDown()) &&
                                !(translationMode == TranslationMode.AUTO && isAutoBackgroundCoolingDown()) &&
                                SystemClock.elapsedRealtime() >= autoScanReadyAt &&
                                SystemClock.elapsedRealtime() >= nextStoryBackgroundScanAt
                            ) {
                                nextStoryBackgroundScanAt = SystemClock.elapsedRealtime() + STORY_BACKGROUND_IDLE_INTERVAL
                                translationJob = launchRunnerWork {
                                    val backgroundMode = when (translationMode) {
                                        TranslationMode.SEMI_AUTO -> ProcessingMode.SEMI_AUTO_BACKGROUND
                                        TranslationMode.AUTO -> ProcessingMode.AUTO_BACKGROUND
                                        TranslationMode.MANUAL -> return@launchRunnerWork
                                    }
                                    processScreen(backgroundMode)
                                }
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    diagnosticEventStore.record(
                        level = DiagnosticEventStore.LEVEL_ERROR,
                        category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                        eventId = "detection_loop_failed",
                        title = "自动侦测循环失败",
                        message = e.message.orEmpty().ifBlank { e::class.java.simpleName },
                        server = gameServer,
                        errorCode = e::class.java.simpleName,
                        throwable = e
                    )
                    FgoLogger.error(tag, "Detection loop failed", e)
                }
                delay(DETECTION_INTERVAL)
            }
        }
    }

    private fun resetDialogueFallbackState() {
        dialogueFallbackMaskPrev1 = null
        dialogueFallbackMaskPrev2 = null
        dialogueFallbackEvidencePrev1 = false
        dialogueFallbackEvidencePrev2 = false
    }

    /**
     * Strict diamond shape is the primary completion signal. When the shape is
     * not visible on an animated frame, accept completion only if the fixed
     * dialogue region is visually stable across three consecutive frames and a
     * diamond-like marker component is present on all three frames.
     */
    private fun dialogueCompleteWithFallback(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        markerReport: DialogueMarkerReport,
        pixels: FramePixelReader
    ): Boolean {
        val markerEvidence = markerReport.evidence
        FgoLogger.debug(
            tag,
            "Dialogue complete marker evidence=$markerEvidence shape=${markerReport.shapeVisible}"
        )
        if (!markerEvidence) {
            resetDialogueFallbackState()
            return false
        }

        val dialogueMask = textMaskFor(source, screenRegions.dialogue, pixels = pixels)
        val previousMask = dialogueFallbackMaskPrev1
        val beforePreviousMask = dialogueFallbackMaskPrev2

        val stableAcrossThree = dialogueMask != null && previousMask != null && beforePreviousMask != null &&
            masksAreSimilar(beforePreviousMask, previousMask) &&
            masksAreSimilar(previousMask, dialogueMask)
        val evidenceAcrossThree = markerEvidence && dialogueFallbackEvidencePrev1 && dialogueFallbackEvidencePrev2

        if (stableAcrossThree && evidenceAcrossThree) {
            FgoLogger.debug(tag, "Dialogue completion fallback accepted: three stable dialogue frames with persistent marker evidence")
            resetDialogueFallbackState()
            return true
        }

        dialogueFallbackMaskPrev2 = dialogueFallbackMaskPrev1
        dialogueFallbackMaskPrev1 = dialogueMask
        dialogueFallbackEvidencePrev2 = dialogueFallbackEvidencePrev1
        dialogueFallbackEvidencePrev1 = markerEvidence
        return false
    }

    private fun isSuspiciousFallbackOcr(
        regions: List<ClassifiedRegion>,
        currentScreenWidth: Int,
        currentScreenHeight: Int
    ): Boolean {
        val lines = regions.flatMap { it.lines }
        val charCount = lines.sumOf { it.text.length }
        val story = storyDetector.detect(
            lines = lines,
            screenWidth = currentScreenWidth,
            screenHeight = currentScreenHeight,
            viewport = FgoViewportLayout.viewportForScreen(currentScreenWidth, currentScreenHeight)
        )
        val suspicious = lines.size > FALLBACK_MAX_OCR_LINES ||
            charCount > FALLBACK_MAX_OCR_CHARS ||
            !story.isStoryScene ||
            story.confidence < FALLBACK_MIN_STORY_CONFIDENCE
        if (suspicious) {
            FgoLogger.debug(
                tag,
                "Fallback OCR post-validation rejected: lines=${lines.size}, chars=$charCount, conf=${story.confidence}"
            )
        }
        return suspicious
    }

    private suspend fun processScreen(mode: ProcessingMode) {
        ensureRunnerWorkCurrent()
        if (isCropBlockingOcr()) return
        if (ocrWorkflowState.isSubtitle) return
        if (!mode.userInitiated && !isEffectiveFgoForeground) return
        if (isProcessing || subtitleFrameBusy) return
        if (!isProcessingModeEnabled(mode)) {
            FgoLogger.debug(tag, "Skipping $mode because translation mode is no longer active")
            return
        }
        if (TranslationTrigger.isUiBlockingOcr()) {
            FgoLogger.debug(tag, "Overlay UI visible; skipping OCR")
            return
        }
        if (!isJapaneseServer() && !mode.userInitiated &&
            voiceOnlyStoryState.isCoolingDown(mode.name, SystemClock.elapsedRealtime())
        ) return
        isProcessing = true
        val processStartedAt = SystemClock.elapsedRealtime()
        val processingVersion = stopVersion

        var screenshot: Bitmap? = null
        var framePixels: StoryFramePixels? = null
        var restoreHiddenOverlay = false
        try {
            if (translationOverlay.isShowing()) {
                if (!mode.userInitiated) return
                // A JP manual retry must not silently restore the answer it is replacing.
                // Other capture workflows keep their existing restore behaviour.
                restoreHiddenOverlay = mode != ProcessingMode.MANUAL_TAP || !isJapaneseServer()
                FgoLogger.debug(tag, "Hiding translation overlay briefly to read source text")
                translationOverlay.hideForCapture()
                delay(CAPTURE_SETTLE_DELAY)
            }

            val pending = dialogueRecheck.take()
            screenshot = takeScreenshotCompat(timingLabel = mode.name, userInitiated = mode.userInitiated)
            if (processingVersion != stopVersion) return
            if (screenshot == null) {
                val failureInfo = screenshotFailureInfo(lastScreenshotErrorCode)
                diagnosticEventStore.record(
                    level = DiagnosticEventStore.LEVEL_ERROR,
                    category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                    eventId = "screenshot_failed",
                    title = "截屏失败",
                    message = "Android/模拟器没有返回截图：${failureInfo.reason}",
                    server = gameServer,
                    mode = mode.name,
                    detail = failureInfo.detail,
                    errorCode = failureInfo.code
                )
                if (!isJapaneseServer() && !mode.userInitiated) {
                    voiceOnlyStoryState.rememberFailure(
                        mode.name, "screenshot", SystemClock.elapsedRealtime(),
                        AUTO_SCREENSHOT_FAIL_BASE_COOLDOWN, AUTO_SCREENSHOT_FAIL_MAX_COOLDOWN
                    )
                } else if (mode == ProcessingMode.SEMI_AUTO_BACKGROUND) {
                    rememberSemiAutoScreenshotFailure()
                } else if (mode == ProcessingMode.AUTO_BACKGROUND) {
                    rememberAutoScreenshotFailure()
                }
                runnerOverlay.showTranslationFailureFeedback(fromUserTap = mode.userInitiated)
                return
            }
            val source = screenshot
            val sourceCapturedAtElapsedMs = SystemClock.elapsedRealtime()
            val frame = StoryFramePixels(source.framePixels())
            framePixels = frame
            val currentScreenWidth = source.width
            val currentScreenHeight = source.height
            val screenRegions = FgoViewportLayout.regionsForScreen(currentScreenWidth, currentScreenHeight)
            FgoLogger.debug(tag, "FGO viewport=${screenRegions.viewport}")
            val markerReport = if (isJapaneseServer()) {
                backgroundDetector.dialogueCompleteMarkerReport(
                    source,
                    screenRegions.dialogueComplete,
                    frame.pixels
                )
            } else {
                null
            }
            val strictDialogueComplete = markerReport?.shapeVisible == true
            var fallbackAccepted = false
            val dialogueComplete = if (markerReport != null &&
                (mode == ProcessingMode.SEMI_AUTO_BACKGROUND || mode == ProcessingMode.AUTO_BACKGROUND)
            ) {
                if (strictDialogueComplete) {
                    resetDialogueFallbackState()
                    true
                } else {
                    val fallback = dialogueCompleteWithFallback(source, screenRegions, markerReport, frame.pixels)
                    fallbackAccepted = fallback
                    fallback
                }
            } else {
                strictDialogueComplete
            }
            if (!isJapaneseServer()) {
                processVoiceOnlyScreen(
                    source = source,
                    screenRegions = screenRegions,
                    processStartedAt = processStartedAt,
                    mode = mode,
                    processingVersion = processingVersion,
                    frame = frame
                )
                restoreHiddenOverlay = false
                return
            }

            restoreHiddenOverlay = when (mode) {
                ProcessingMode.MANUAL_TAP -> {
                    processManualScreen(
                        source = source,
                        sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                        screenRegions = screenRegions,
                        currentScreenWidth = currentScreenWidth,
                        currentScreenHeight = currentScreenHeight,
                        processStartedAt = processStartedAt,
                        processingVersion = processingVersion,
                        dialogueComplete = dialogueComplete,
                        frame = frame
                    )
                    false
                }
                ProcessingMode.SEMI_AUTO_CHOICE_TAP -> processSemiAutoChoiceScreen(
                    source = source,
                    sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                    screenRegions = screenRegions,
                    processStartedAt = processStartedAt,
                    processingVersion = processingVersion,
                    restoreHiddenOverlay = restoreHiddenOverlay,
                    frame = frame
                )
                ProcessingMode.SEMI_AUTO_BACKGROUND -> {
                    processSemiAutoStoryScreen(
                        source = source,
                        sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                        screenRegions = screenRegions,
                        currentScreenWidth = currentScreenWidth,
                        currentScreenHeight = currentScreenHeight,
                        processStartedAt = processStartedAt,
                        processingVersion = processingVersion,
                        dialogueComplete = dialogueComplete,
                        dialogueCompleteByFallback = fallbackAccepted,
                        frame = frame
                    )
                    false
                }
                ProcessingMode.AUTO_BACKGROUND -> {
                    processAutoScreen(
                        pending = pending,
                        source = source,
                        sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                        screenRegions = screenRegions,
                        currentScreenWidth = currentScreenWidth,
                        currentScreenHeight = currentScreenHeight,
                        processStartedAt = processStartedAt,
                        processingVersion = processingVersion,
                        dialogueComplete = dialogueComplete,
                        dialogueCompleteByFallback = fallbackAccepted,
                        frame = frame
                    )
                    false
                }
            }
        } catch (e: CancellationException) {
            FgoLogger.debug(tag, "Translation processing cancelled")
            throw e
        } catch (e: Exception) {
            ensureRunnerWorkCurrent()
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_ERROR,
                category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                eventId = "pipeline_failed",
                title = "处理流程失败",
                message = e.message.orEmpty().ifBlank { e::class.java.simpleName },
                server = gameServer,
                mode = mode.name,
                errorCode = e::class.java.simpleName,
                throwable = e
            )
            FgoLogger.error(tag, "processScreen failed", e)
            runnerOverlay.showTranslationFailureFeedback(fromUserTap = mode.userInitiated)
        } finally {
            framePixels?.clear()
            screenshot?.recycle()
            if (restoreHiddenOverlay && isRunnerWorkCurrent() && processingVersion == stopVersion && !translationOverlay.isShowing()) {
                translationOverlay.restoreAfterCapture()
            }
            isProcessing = false
        }
    }

    private suspend fun processCropTranslation(requestedBounds: Rect, processingVersion: Long) {
        ensureRunnerWorkCurrent()
        if (processingVersion != stopVersion || !isEffectiveFgoForeground) return
        if (isProcessing) return
        val usageOrigin = AnalyticsUsageOrigin(SettingsRepository.normalizeGameServer(gameServer))
        isProcessing = true
        val startedAt = SystemClock.elapsedRealtime()
        var screenshot: Bitmap? = null
        var cropped: Bitmap? = null
        var scaledForOcr: Bitmap? = null

        try {
            translationOverlay.hideForCapture()
            cropResultOverlay.hide()
            delay(CAPTURE_SETTLE_DELAY)

            screenshot = takeScreenshotCompat(userInitiated = true)
            if (screenshot == null) {
                showCropStatus(requestedBounds, cropStatusText(R.string.crop_status_screenshot_failed), processingVersion)
                return
            }

            val cropBounds = clippedCropBounds(requestedBounds, screenshot.width, screenshot.height)
            if (cropBounds == null) {
                showCropStatus(requestedBounds, cropStatusText(R.string.crop_status_area_too_small), processingVersion)
                return
            }
            // Font limits follow the full FGO viewport, never the selected crop's dimensions.
            val cropReferenceScale = FgoViewportLayout.viewportScaleForScreen(screenshot.width, screenshot.height)

            val cropBitmap = Bitmap.createBitmap(
                screenshot,
                cropBounds.left,
                cropBounds.top,
                cropBounds.width(),
                cropBounds.height()
            )
            cropped = cropBitmap
            val ocrBitmap = if (cropBitmap.width < 900 || cropBitmap.height < 500) {
                scaledForOcr = Bitmap.createScaledBitmap(
                    cropBitmap,
                    cropBitmap.width * CROP_OCR_SCALE,
                    cropBitmap.height * CROP_OCR_SCALE,
                    false
                )
                scaledForOcr!!
            } else {
                cropBitmap
            }

            val ocrStartedAt = SystemClock.elapsedRealtime()
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                ocrEngine.recognize(
                    bitmap = ocrBitmap,
                    inputScale = if (scaledForOcr != null) OcrInputScale.X2 else OcrInputScale.X1
                )
            }
            val cropOcrScale = if (scaledForOcr != null) CROP_OCR_SCALE else 1
            val cropLines = cropLocalOcrLines(
                lines = ocrResult.lines,
                coordinateScale = cropOcrScale,
                cropWidth = cropBitmap.width,
                cropHeight = cropBitmap.height
            )
            val cropSourceLines = cropSourceLines(cropLines)
            val sourceText = cropSourceText(cropSourceLines, ocrResult.fullText)
            val ocrDuration = SystemClock.elapsedRealtime() - ocrStartedAt
            logTranslationDebugText("Crop OCR fullText", ocrResult.fullText.trim())
            logTranslationDebugText("Crop source text", sourceText)

            if (sourceText.isBlank()) {
                showCropStatus(cropBounds, cropStatusText(R.string.crop_status_no_text), processingVersion)
                FgoLogger.info(tag, "Crop OCR found no text in ${ocrDuration}ms")
                return
            }

            val translationStartedAt = SystemClock.elapsedRealtime()
            ensureRunnerWorkCurrent()
            if (processingVersion != stopVersion || !isEffectiveFgoForeground) return
            val translationResult = withRunnerContext(Dispatchers.IO) {
                translator.translate(
                    sourceText,
                    preserveRubyMeaning = false,
                    cropMode = true,
                    maxTokens = CROP_TRANSLATION_MAX_TOKENS,
                    useTranslationCache = false
                )
            }
            val translated = translationResult.translatedText.trim().ifBlank {
                "翻译失败"
            }
            logTranslationDebugText(
                "Crop translated text (${translationResult.backend}, ${translationResult.targetLocale})",
                translated
            )
            val translationDuration = SystemClock.elapsedRealtime() - translationStartedAt

            val rendered = withRunnerContext(Dispatchers.Default) {
                cropResultRenderer.renderOverlay(
                    width = cropBounds.width(),
                    height = cropBounds.height(),
                    text = translated,
                    sourceLines = cropSourceLines.map {
                        CropTextLine(
                            text = it.text,
                            boundingBox = Rect(it.boundingBox)
                        )
                    },
                    referenceScale = cropReferenceScale,
                    targetLocale = translationResult.targetLocale
                )
            }
            if (processingVersion != stopVersion || !isEffectiveFgoForeground || TranslationTrigger.isUiBlockingOcr()) {
                rendered.recycle()
                return
            }
            if (cropResultOverlay.show(cropBounds, rendered)) {
                appAnalytics.reportTranslationDisplayed(usageOrigin, listOf(translationResult))
            }
            FgoLogger.info(
                tag,
                "Crop pipeline ready: ocr=${ocrDuration}ms, translate=${translationDuration}ms, " +
                        "total=${SystemClock.elapsedRealtime() - startedAt}ms, bounds=${cropBounds.flattenToString()}"
            )
        } catch (e: CancellationException) {
            FgoLogger.debug(tag, "Crop translation cancelled")
            throw e
        } catch (e: Exception) {
            ensureRunnerWorkCurrent()
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_ERROR,
                category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                eventId = "crop_translation_failed",
                title = "区域翻译失败",
                message = e.message.orEmpty().ifBlank { e::class.java.simpleName },
                server = gameServer,
                mode = "CROP",
                errorCode = e::class.java.simpleName,
                throwable = e
            )
            FgoLogger.error(tag, "Crop translation failed", e)
            showCropStatus(requestedBounds, cropStatusText(R.string.crop_status_translate_failed), processingVersion)
        } finally {
            scaledForOcr?.recycle()
            cropped?.recycle()
            screenshot?.recycle()
            isProcessing = false
        }
    }

    /** Crop status text is drawn into a bitmap, so resolve it with the app UI language. */
    private fun cropStatusText(resId: Int): String =
        AppLanguageManager.wrap(this).getString(resId)

    private fun showCropStatus(bounds: Rect, message: String, processingVersion: Long) {
        if (!isRunnerWorkCurrent() || processingVersion != stopVersion || !isEffectiveFgoForeground ||
            TranslationTrigger.isUiBlockingOcr()) return
        val target = overlayDisplay.windowContext(this, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        val screen = target.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        if (screen.width() <= 0 || screen.height() <= 0) return
        val metrics = target.resources.displayMetrics
        val panel = cropStatusPanelBounds(
            requested = FgoReferenceRect(bounds.left, bounds.top, bounds.right, bounds.bottom),
            screenWidth = screen.width(),
            screenHeight = screen.height(),
            minimumWidth = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 60f, metrics).roundToInt(),
            minimumHeight = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 32f, metrics).roundToInt()
        )
        val bitmap = cropResultRenderer.renderStatus(panel.width, panel.height, message, screen.height())
        // Wrapped Android UI text may need a taller panel; move it rather than stretch the bitmap.
        val displayBounds = cropStatusPanelBounds(
            requested = panel,
            screenWidth = screen.width(),
            screenHeight = screen.height(),
            minimumWidth = bitmap.width,
            minimumHeight = bitmap.height
        )
        cropResultOverlay.show(
            Rect(displayBounds.left, displayBounds.top, displayBounds.right, displayBounds.bottom),
            bitmap
        )
    }

    private fun clippedCropBounds(bounds: Rect, screenWidth: Int, screenHeight: Int): Rect? {
        val clipped = Rect(bounds)
        if (!clipped.intersect(0, 0, screenWidth, screenHeight)) return null
        if (clipped.width() < 32 || clipped.height() < 32) return null
        return clipped
    }

    private fun cropLocalOcrLines(
        lines: List<OcrTextLine>,
        coordinateScale: Int,
        cropWidth: Int,
        cropHeight: Int
    ): List<OcrTextLine> {
        val scale = coordinateScale.coerceAtLeast(1)
        return lines.mapNotNull { line ->
            val sourceBounds = line.boundingBox
            val bounds = if (scale == 1) {
                Rect(sourceBounds)
            } else {
                Rect(
                    sourceBounds.left / scale,
                    sourceBounds.top / scale,
                    (sourceBounds.right + scale - 1) / scale,
                    (sourceBounds.bottom + scale - 1) / scale
                )
            }
            if (!bounds.intersect(0, 0, cropWidth, cropHeight)) return@mapNotNull null
            if (bounds.width() <= 0 || bounds.height() <= 0) return@mapNotNull null
            OcrTextLine(
                text = line.text,
                boundingBox = bounds,
                confidence = line.confidence
            )
        }
    }

    private fun cropSourceLines(lines: List<OcrTextLine>): List<OcrTextLine> {
        return lines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
    }

    private fun cropSourceText(
        lines: List<OcrTextLine>,
        fullText: String
    ): String {
        return lines.joinToString("\n") { it.text.trim() }.trim()
            .ifBlank { fullText.trim() }
    }

    private suspend fun processVoiceOnlyScreen(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        processStartedAt: Long,
        mode: ProcessingMode,
        processingVersion: Long,
        frame: StoryFramePixels
    ) {
        val generation = voiceOnlyStoryState.generation
        val server = gameServer
        if (!isVoiceOnlyContextCurrent(mode, processingVersion, generation, server)) return
        val scan = when (mode) {
            ProcessingMode.MANUAL_TAP -> scanVoiceOnlyManualScene(source, screenRegions, frame)
            ProcessingMode.SEMI_AUTO_CHOICE_TAP -> scanVoiceOnlyChoiceScene(source, screenRegions, frame)
            ProcessingMode.SEMI_AUTO_BACKGROUND -> scanVoiceOnlyCompletedDialogueScene(
                source, screenRegions, mode, frame
            )
            ProcessingMode.AUTO_BACKGROUND -> scanVoiceOnlyAutoScene(source, screenRegions, frame)
        }
        if (scan == null) {
            if (mode.userInitiated && isVoiceOnlyContextCurrent(mode, processingVersion, generation, server)) {
                runnerOverlay.showTranslationFailureFeedback()
            }
            return
        }
        if (!isVoiceOnlyContextCurrent(mode, processingVersion, generation, server)) {
            voiceOnlyStoryState.visualGate.completeRecognition(scan.dialogueRecognitionToken, accepted = false)
            return
        }
        val sceneSource = scan.sceneSource
        val unchanged = !scan.choiceDeparture && voiceOnlyStoryState.isAccepted(
            mode.name, sceneSource.fingerprint, sceneSource.stabilityKey
        )
        // Acceptance is valid recognition, not confirmed TTS playback. Disabled voice categories
        // still establish a baseline; changing those switches resets only this non-JP owner.
        voiceOnlyStoryState.acceptSource(mode.name, sceneSource.fingerprint, sceneSource.stabilityKey)
        scan.choiceFrame?.let(voiceOnlyStoryState::acceptChoices)
        voiceOnlyStoryState.visualGate.completeRecognition(scan.dialogueRecognitionToken, accepted = true)
        if (unchanged) {
            FgoLogger.debug(tag, "Voice-only source unchanged; waiting for new OCR text")
            return
        }
        requestVoiceOnlyScene(sceneSource, mode, processingVersion, generation, server)
        FgoLogger.info(
            tag,
            "Voice-only pipeline ready ($mode): ocr=${SystemClock.elapsedRealtime() - processStartedAt}ms"
        )
    }

    private suspend fun scanVoiceOnlyManualScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        frame: StoryFramePixels
    ): VoiceOnlyScanResult? {
        val hasDiamond = backgroundDetector.dialogueCompleteMarkerReport(
            source,
            screenRegions.dialogueComplete,
            frame.pixels
        ).shapeVisible
        return when (ManualStoryScenePolicy.select(hasDiamond = hasDiamond)) {
            ManualStoryScenePolicy.Route.DIALOGUE -> {
                FgoLogger.debug(tag, "Voice-only manual routing: continue diamond detected; reading dialogue only")
                val dialogueRegions = recognizeDialogueRegions(
                    source,
                    screenRegions,
                    allowRedTextFallback = true,
                    useVoiceOnlyNameCache = true,
                    pixels = frame.pixels
                )
                sceneSourceFor(dialogueRegions, source)
                    ?.takeIf { it.hasDialogue }
                    ?.let { VoiceOnlyScanResult(it) }
            }
            ManualStoryScenePolicy.Route.CHOICES -> {
                FgoLogger.debug(tag, "Voice-only manual routing: no continue diamond; reading choices only")
                val choices = recognizeChoiceRegions(source, screenRegions, ProcessingMode.MANUAL_TAP, frame)
                completeChoiceSceneSourceFor(choices, source)
                    ?.let { VoiceOnlyScanResult(it) }
            }
        }
    }

    private suspend fun scanVoiceOnlyChoiceScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        frame: StoryFramePixels
    ): VoiceOnlyScanResult? {
        val frames = ChoiceRetrySource(source, Bitmap::recycle)
        var recognitionFrame = frame
        return try {
            var choices = recognizeChoiceRegions(source, screenRegions, ProcessingMode.SEMI_AUTO_CHOICE_TAP, frame)
            if (choices.regions.isEmpty()) {
                FgoLogger.debug(tag, "Voice-only semi-auto choice OCR empty; retrying after settle delay")
                delay(SEMI_AUTO_CHOICE_RETRY_DELAY_MS)
                val retry = takeScreenshotCompat(timingLabel = "VOICE_ONLY_CHOICE_RETRY")
                if (retry != null) {
                    frames.useRetry(retry)
                    recognitionFrame = StoryFramePixels(retry.framePixels())
                    val retryRegions = FgoViewportLayout.regionsForScreen(retry.width, retry.height)
                    val bounds = detectChoiceBounds(retry, retryRegions, recognitionFrame.pixels)
                    choices = if (bounds.isNotEmpty()) {
                        recognizeChoiceRegions(retry, bounds, ProcessingMode.SEMI_AUTO_CHOICE_TAP, screenRegions = retryRegions)
                    } else {
                        recognizeChoiceRegionsByFixedSlots(retry, retryRegions, preferredCount = null)
                    }
                    if (choices.regions.isEmpty()) {
                        choices = recognizeChoiceRegions(
                            retry, retryRegions, ProcessingMode.SEMI_AUTO_CHOICE_TAP, recognitionFrame
                        )
                    }
                }
            }
            val scene = completeChoiceSceneSourceFor(choices, frames.source)
            if (scene == null) FgoLogger.debug(tag, "Voice-only choice list empty/incomplete; not submitting partial speech")
            scene?.let { VoiceOnlyScanResult(it) }
        } finally {
            if (recognitionFrame !== frame) recognitionFrame.clear()
            frames.close()
        }
    }

    private fun voiceOnlyDialogueCompletion(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        frame: StoryFramePixels
    ): VoiceOnlyDialogueCompletion {
        val report = backgroundDetector.dialogueCompleteMarkerReport(source, screenRegions.dialogueComplete, frame.pixels)
        val mask = if (!report.shapeVisible && report.evidence) {
            textMaskFor(source, screenRegions.dialogue, pixels = frame.pixels)
        } else null
        val complete = voiceOnlyStoryState.dialogueComplete(report.shapeVisible, report.evidence, mask) { a, b ->
            masksAreSimilar(a, b)
        }
        if (complete && !report.shapeVisible) {
            FgoLogger.debug(tag, "Voice-only completion fallback accepted: three stable frames with marker evidence")
        }
        return VoiceOnlyDialogueCompletion(complete, complete && !report.shapeVisible)
    }

    private suspend fun scanVoiceOnlyAutoScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        frame: StoryFramePixels
    ): VoiceOnlyScanResult? {
        val mode = ProcessingMode.AUTO_BACKGROUND
        val completion = voiceOnlyDialogueCompletion(source, screenRegions, frame)
        if (completion.complete && !completion.byFallback) {
            observeVoiceOnlyAutoStage(AutoStoryScenePolicy.Stage.DIALOGUE)
            voiceOnlyStoryState.onChoicesAbsent()
            return scanVoiceOnlyCompletedDialogueScene(source, screenRegions, mode, frame, completion)
        }
        val bounds = detectChoiceBounds(source, screenRegions, frame.pixels)
        observeVoiceOnlyAutoStage(AutoStoryScenePolicy.select(strictDiamond = false,
            hasChoices = bounds.isNotEmpty(), fallbackDialogueComplete = completion.complete))
        if (bounds.isEmpty()) {
            voiceOnlyStoryState.onChoicesAbsent()
            return scanVoiceOnlyCompletedDialogueScene(source, screenRegions, mode, frame, completion)
        }
        val choiceFrame = withRunnerContext(Dispatchers.Default) { frame.choices(bounds.map { it.toStoryBounds() }) }
        if (voiceOnlyStoryState.shouldSkipChoices(choiceFrame, SystemClock.elapsedRealtime(), dialogueMayBePresent = false)) {
            FgoLogger.debug(tag, "Voice-only AUTO choice OCR skipped: masks match accepted scene")
            return null
        }
        val departure = voiceOnlyStoryState.hasChoiceDeparture()
        val choices = recognizeChoiceRegions(
            source, bounds, mode, choiceFrame = choiceFrame,
            emptyCooldown = voiceOnlyStoryState.emptyChoiceCooldown,
            screenRegions = screenRegions
        )
        if (!choices.isComplete) {
            FgoLogger.debug(tag, "Voice-only AUTO choice OCR incomplete; waiting instead of reading old dialogue")
            voiceOnlyStoryState.rememberFailure(
                mode.name, "empty OCR", SystemClock.elapsedRealtime(), EMPTY_OCR_RETRY_BASE_MS, EMPTY_OCR_RETRY_MAX_MS
            )
            return null
        }
        val scene = completeChoiceSceneSourceFor(choices, source)
        if (scene == null) {
            voiceOnlyStoryState.delayFor(mode.name, SystemClock.elapsedRealtime(), EMPTY_OCR_RETRY_BASE_MS)
            return null
        }
        FgoLogger.debug(tag, "Voice-only AUTO choice text detected: choices=${scene.input.choices.size}")
        return VoiceOnlyScanResult(scene, choiceFrame = choiceFrame, choiceDeparture = departure)
    }

    private suspend fun scanVoiceOnlyCompletedDialogueScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        mode: ProcessingMode,
        frame: StoryFramePixels,
        completion: VoiceOnlyDialogueCompletion = voiceOnlyDialogueCompletion(source, screenRegions, frame)
    ): VoiceOnlyScanResult? {
        if (!completion.complete) {
            voiceOnlyStoryState.visualGate.reset()
            voiceOnlyStoryState.delayFor(mode.name, SystemClock.elapsedRealtime(), DIAMOND_WAIT_RETRY_INTERVAL)
            FgoLogger.debug(tag, "Voice-only waiting for completed dialogue marker")
            return null
        }
        val namePixels = frame.pixels.read(screenRegions.name)
        val dialoguePixels = frame.pixels.read(screenRegions.dialogue)
        val visual = voiceOnlyStoryState.visualGate.observe(
            scope = if (mode == ProcessingMode.AUTO_BACKGROUND) StoryOcrVisualScope.AUTO else StoryOcrVisualScope.SEMI_AUTO,
            width = source.width, height = source.height,
            nameBounds = screenRegions.name.toStoryOcrVisualBounds(),
            dialogueBounds = screenRegions.dialogue.toStoryOcrVisualBounds(),
            pixel = { x, y ->
                if (screenRegions.name.contains(x, y)) namePixels.getPixel(x, y) else dialoguePixels.getPixel(x, y)
            },
            now = SystemClock.elapsedRealtime()
        )
        if (visual.action == StoryOcrVisualAction.SKIP_UNCHANGED) {
            FgoLogger.debug(tag, "Voice-only dialogue OCR skipped: ${visual.reason}")
            return null
        }
        var ready = false
        try {
            val regions = recognizeDialogueRegions(
                source, screenRegions, allowRedTextFallback = true, useVoiceOnlyNameCache = true, pixels = frame.pixels
            )
            val scene = sceneSourceFor(regions, source)?.takeIf { it.hasDialogue }
            if (scene == null || (completion.byFallback && isSuspiciousFallbackOcr(regions, source.width, source.height))) {
                voiceOnlyStoryState.rememberFailure(
                    mode.name, "empty OCR", SystemClock.elapsedRealtime(), EMPTY_OCR_RETRY_BASE_MS, EMPTY_OCR_RETRY_MAX_MS
                )
                return null
            }
            ready = true
            return VoiceOnlyScanResult(scene, dialogueRecognitionToken = visual.recognitionToken)
        } finally {
            if (!ready) voiceOnlyStoryState.visualGate.completeRecognition(visual.recognitionToken, accepted = false)
        }
    }

    private fun isVoiceOnlyContextCurrent(mode: ProcessingMode, version: Long, generation: Long, server: String): Boolean =
        version == stopVersion && generation == voiceOnlyStoryState.generation && server == gameServer &&
            !isJapaneseServer() && isProcessingModeEnabled(mode) && !ocrWorkflowState.isSubtitle &&
            !TranslationTrigger.isUiBlockingOcr() && (mode.userInitiated || isEffectiveFgoForeground)

    private fun requestVoiceOnlyScene(
        sceneSource: SceneSource,
        mode: ProcessingMode,
        processingVersion: Long,
        generation: Long,
        server: String
    ) {
        val requestSerial = ++voiceOnlyRequestSerial
        val usageOrigin = AnalyticsUsageOrigin(server)
        val masterVoice = aiVoiceMasterVoice
        val speakerName = voiceSpeakerForDialogue(sceneSource.input.name)
        val dialogue = (sceneSource.voiceDialogue ?: sceneSource.input.dialogue)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val choiceText = if (aiVoiceChoiceTextEnabled) {
            sourceChoiceVoiceText(sceneSource)
        } else {
            null
        }
        if ((speakerName == null || dialogue == null) && choiceText == null) return

        launchRunnerWork {
            fun current() = requestSerial == voiceOnlyRequestSerial &&
                isVoiceOnlyContextCurrent(mode, processingVersion, generation, server)
            if (!current()) return@launchRunnerWork
            if (speakerName != null && dialogue != null) {
                val voiceTarget = if (shouldRequestVoiceHint(sceneSource)) {
                    aiVoiceService.prepareKnownVoiceTarget(server, speakerName)
                } else null
                if (!current()) return@launchRunnerWork
                val voiceHint = requestVoiceOnlyVoiceHint(
                    speakerName = speakerName,
                    dialogue = dialogue,
                    voiceHintContext = voiceTarget?.hintContext
                )
                if (!current()) return@launchRunnerWork
                aiVoiceService.speakDialogue(
                    runnerToken = RunnerSessionContext.current()!!.token,
                    speakerName = speakerName,
                    sourceDialogue = sceneSource.input.dialogue,
                    translatedDialogue = dialogue,
                    voiceHint = voiceHint,
                    preparedTarget = voiceTarget,
                    usageOrigin = usageOrigin
                )
            }
            if (choiceText != null) {
                if (!current()) return@launchRunnerWork
                aiVoiceService.speakDialogue(
                    runnerToken = RunnerSessionContext.current()!!.token,
                    speakerName = masterVoiceProfileId(masterVoice),
                    sourceDialogue = choiceText,
                    translatedDialogue = choiceText,
                    voiceHint = null,
                    usageOrigin = usageOrigin
                )
            }
        }
    }

    private suspend fun requestVoiceOnlyVoiceHint(
        speakerName: String,
        dialogue: String,
        voiceHintContext: VoiceHintContext?
    ): VoiceLineHint? {
        if (voiceHintContext == null) return null
        if (isJapaneseServer() || !aiVoiceEnabled || !aiVoiceApiHintsEnabled) return null
        if (!SettingsRepository.readTextAvailableFor(settingsRepository.targetLanguage.first())) {
            return null
        }
        if (!TextNormalizer.hasTranslatableContent(dialogue)) return null

        var completed = false
        return try {
            val hint = withTimeoutOrNull(VOICE_HINT_REQUEST_TIMEOUT_MS) {
                val result = withRunnerContext(Dispatchers.IO) {
                    translator.requestVoiceHint(speakerName, dialogue, voiceHintContext)
                }
                completed = true
                result
            }
            if (!completed) {
                diagnosticEventStore.record(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    category = DiagnosticEventStore.CATEGORY_VOICE_HINT_API,
                    eventId = "voice_hint_api_timeout",
                    title = "语气增强请求超时",
                    message = "已改用本机语气规则",
                    server = SettingsRepository.normalizeGameServer(gameServer),
                    speaker = speakerName,
                    textPreview = dialogue.diagnosticPreviewText()
                )
                FgoLogger.warn(tag, "Voice-only hint API timed out: speaker=$speakerName")
            }
            hint
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_WARNING,
                category = DiagnosticEventStore.CATEGORY_VOICE_HINT_API,
                eventId = "voice_hint_api_failed",
                title = "语气增强请求失败",
                message = e.message.orEmpty().ifBlank { e::class.java.simpleName },
                server = SettingsRepository.normalizeGameServer(gameServer),
                speaker = speakerName,
                errorCode = e::class.java.simpleName,
                textPreview = dialogue.diagnosticPreviewText(),
                throwable = e
            )
            FgoLogger.warn(tag, "Voice-only hint API failed: speaker=$speakerName", e)
            null
        }
    }

    private fun String.diagnosticPreviewText(): String {
        return trim()
            .replace(Regex("\\s+"), " ")
            .take(120)
    }

    private suspend fun processManualScreen(
        source: Bitmap,
        sourceCapturedAtElapsedMs: Long,
        screenRegions: FgoScreenRegions,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        processStartedAt: Long,
        processingVersion: Long,
        dialogueComplete: Boolean,
        frame: StoryFramePixels
    ) {
        val scan = scanManualScene(source, screenRegions, dialogueComplete, frame)
        if (scan.regions.isEmpty()) {
            FgoLogger.debug(
                tag,
                if (dialogueComplete) {
                    "Manual dialogue OCR found no dialogue text"
                } else {
                    "Manual choice OCR found no complete choices"
                }
            )
            runnerOverlay.showTranslationFailureFeedback(fromUserTap = true)
            translationOverlay.hide()
            return
        }

        FgoLogger.debug(
            tag,
            if (dialogueComplete) {
                "Manual path uses continue-diamond dialogue-only routing"
            } else {
                "Manual path uses no-diamond choice-only routing"
            }
        )
        val sceneSource = scan.sceneSource
        if (sceneSource == null) {
            runnerOverlay.showTranslationFailureFeedback(fromUserTap = true)
            translationOverlay.hide()
            return
        }

        // The manual path skips the story guard, so the chapter pack needs its own evidence
        // that this is story UI: the dialogue-complete marker, or the fixed story choices.
        // A summoned servant's line or another screen's box therefore keeps the API.
        val storyFrame = dialogueComplete || sceneSource.hasChoices
        FgoLogger.debug(tag, "Manual translation: fresh OCR; requesting fresh dialogue/choice translation")
        translateAndRenderScene(
            mode = ProcessingMode.MANUAL_TAP,
            source = source,
            sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
            currentScreenWidth = currentScreenWidth,
            currentScreenHeight = currentScreenHeight,
            processStartedAt = processStartedAt,
            processingVersion = processingVersion,
            sceneSource = sceneSource,
            recognitionDuration = SystemClock.elapsedRealtime() - processStartedAt,
            frame = frame,
            storyFrame = storyFrame
        )
    }

    private suspend fun processSemiAutoChoiceScreen(
        source: Bitmap,
        sourceCapturedAtElapsedMs: Long,
        screenRegions: FgoScreenRegions,
        processStartedAt: Long,
        processingVersion: Long,
        restoreHiddenOverlay: Boolean,
        frame: StoryFramePixels
    ): Boolean {
        // Keep a successful retry alive for formatting, colour, freshness and rendering.
        // processScreen still owns and recycles the original screenshot.
        val frames = ChoiceRetrySource(source, Bitmap::recycle)
        var recognitionFrame = frame
        var recognitionCapturedAtElapsedMs = sourceCapturedAtElapsedMs
        return try {
            var choiceRecognition = recognizeChoiceRegions(
                source = source,
                screenRegions = screenRegions,
                mode = ProcessingMode.SEMI_AUTO_CHOICE_TAP,
                frame = recognitionFrame
            )
            if (choiceRecognition.regions.isEmpty()) {
                FgoLogger.debug(tag, "Semi-auto tap OCR empty; retrying after settle delay")
                delay(SEMI_AUTO_CHOICE_RETRY_DELAY_MS)
                val retryScreenshot = takeScreenshotCompat(timingLabel = "SEMI_AUTO_CHOICE_RETRY")
                if (retryScreenshot != null) {
                    recognitionCapturedAtElapsedMs = SystemClock.elapsedRealtime()
                    frames.useRetry(retryScreenshot)
                    recognitionFrame = StoryFramePixels(retryScreenshot.framePixels())
                    val retryScreenRegions = FgoViewportLayout.regionsForScreen(
                        retryScreenshot.width, retryScreenshot.height
                    )
                    val retryBounds = detectChoiceBounds(retryScreenshot, retryScreenRegions, recognitionFrame.pixels)
                    if (retryBounds.isNotEmpty()) {
                        choiceRecognition = recognizeChoiceRegions(
                            source = retryScreenshot,
                            choiceBounds = retryBounds,
                            mode = ProcessingMode.SEMI_AUTO_CHOICE_TAP,
                            screenRegions = retryScreenRegions
                        )
                    } else {
                        choiceRecognition = recognizeChoiceRegionsByFixedSlots(
                            source = retryScreenshot,
                            screenRegions = retryScreenRegions,
                            preferredCount = null
                        )
                    }
                    if (choiceRecognition.regions.isEmpty()) {
                        choiceRecognition = recognizeChoiceRegions(
                            source = retryScreenshot,
                            screenRegions = retryScreenRegions,
                            mode = ProcessingMode.SEMI_AUTO_CHOICE_TAP,
                            frame = recognitionFrame
                        )
                    }
                }
            }
            if (choiceRecognition.regions.isEmpty()) {
                if (choiceRecognition.bounds.isEmpty()) {
                    FgoLogger.debug(tag, "Semi-auto tap found no choice panels")
                } else {
                    FgoLogger.debug(tag, "Semi-auto tap found choice panels but OCR returned no text")
                }
                return restoreHiddenOverlay
            }

            if (!choiceRecognition.isComplete) {
                FgoLogger.debug(tag, "Semi-auto choice OCR incomplete; not translating a partial list")
                runnerOverlay.showTranslationFailureFeedback()
                translationOverlay.hide()
                return false
            }

            FgoLogger.debug(tag, "Semi-auto tap uses choice-only OCR path")
            val recognitionSource = frames.source
            val sceneSource = completeChoiceSceneSourceFor(choiceRecognition, recognitionSource)
            if (sceneSource == null) {
                runnerOverlay.showTranslationFailureFeedback()
                translationOverlay.hide()
                return false
            }

            if (restoreHiddenOverlay && sceneHasRequiredTranslation(sceneSource) &&
                isAlreadyRenderedSource(ProcessingMode.SEMI_AUTO_CHOICE_TAP, sceneSource)
            ) {
                FgoLogger.debug(tag, "Semi-auto choice source unchanged; restoring previous overlay")
                return true
            }

            val rendered = translateAndRenderScene(
                mode = ProcessingMode.SEMI_AUTO_CHOICE_TAP,
                source = recognitionSource,
                sourceCapturedAtElapsedMs = recognitionCapturedAtElapsedMs,
                currentScreenWidth = recognitionSource.width,
                currentScreenHeight = recognitionSource.height,
                processStartedAt = processStartedAt,
                processingVersion = processingVersion,
                sceneSource = sceneSource,
                recognitionDuration = SystemClock.elapsedRealtime() - processStartedAt,
                frame = recognitionFrame,
                // The choice panels were accepted against the fixed story layout.
                storyFrame = true
            )
            if (rendered) false else restoreHiddenOverlay
        } finally {
            if (recognitionFrame !== frame) recognitionFrame.clear()
            frames.close()
        }
    }

    private suspend fun scanManualScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        dialogueComplete: Boolean,
        frame: StoryFramePixels
    ): ManualScanResult {
        return when (ManualStoryScenePolicy.select(hasDiamond = dialogueComplete)) {
            ManualStoryScenePolicy.Route.DIALOGUE -> {
                FgoLogger.debug(tag, "Manual routing: continue diamond detected; reading dialogue only")
                val dialogueRegions = recognizeDialogueRegions(
                    source,
                    screenRegions,
                    allowRedTextFallback = true,
                    pixels = frame.pixels
                )
                val dialogueScene = sceneSourceFor(dialogueRegions, source)
                if (dialogueScene != null && dialogueScene.hasDialogue) {
                    ManualScanResult(
                        regions = dialogueRegions,
                        sceneSource = dialogueScene
                    )
                } else {
                    FgoLogger.debug(tag, "Manual continue diamond detected but dialogue OCR returned no text")
                    ManualScanResult(regions = emptyList(), sceneSource = null)
                }
            }
            ManualStoryScenePolicy.Route.CHOICES -> {
                FgoLogger.debug(tag, "Manual routing: no continue diamond; reading choices only")
                val choiceRecognition = recognizeChoiceRegions(source, screenRegions, ProcessingMode.MANUAL_TAP, frame)
                val choiceScene = completeChoiceSceneSourceFor(choiceRecognition, source)
                if (choiceScene != null) {
                    ManualScanResult(
                        regions = choiceRecognition.regions,
                        sceneSource = choiceScene
                    )
                } else {
                    if (choiceRecognition.bounds.isEmpty()) {
                        FgoLogger.debug(tag, "Manual no continue diamond and no choice panels detected")
                    } else if (choiceRecognition.regions.isEmpty()) {
                        FgoLogger.debug(tag, "Manual choice panels detected but OCR returned no text")
                    } else {
                        FgoLogger.debug(
                            tag,
                            "Manual choice OCR incomplete (${choiceRecognition.regions.size}/${choiceRecognition.bounds.size}); not translating partial list"
                        )
                    }
                    ManualScanResult(regions = emptyList(), sceneSource = null)
                }
            }
        }
    }

    private suspend fun processSemiAutoStoryScreen(
        source: Bitmap,
        sourceCapturedAtElapsedMs: Long,
        screenRegions: FgoScreenRegions,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        processStartedAt: Long,
        processingVersion: Long,
        dialogueComplete: Boolean,
        dialogueCompleteByFallback: Boolean,
        frame: StoryFramePixels
    ) {
        when (val scan = scanSemiAutoStoryScene(
            source,
            screenRegions,
            currentScreenWidth,
            currentScreenHeight,
            dialogueComplete,
            dialogueCompleteByFallback,
            frame
        )) {
            is AutoScanResult.Ready -> {
                if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.SEMI_AUTO)) {
                    storyOcrVisualGate.completeRecognition(scan.storyVisualRecognitionToken, accepted = false)
                    return
                }
                val sceneSource = scan.sceneSource
                if (sceneSource == null) {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = false
                    )
                    rememberEmptyOcrRetry(ProcessingMode.SEMI_AUTO_BACKGROUND)
                    translationOverlay.hide()
                    return
                }
                resetSemiAutoBackoff()
                if (isAlreadyRenderedSource(ProcessingMode.SEMI_AUTO_BACKGROUND, sceneSource)) {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = true
                    )
                    FgoLogger.debug(tag, "Semi-auto dialogue source unchanged; waiting for new OCR text")
                    return
                }
                var accepted = false
                try {
                    accepted = translateAndRenderScene(
                        mode = ProcessingMode.SEMI_AUTO_BACKGROUND,
                        source = source,
                        sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                        currentScreenWidth = currentScreenWidth,
                        currentScreenHeight = currentScreenHeight,
                        processStartedAt = processStartedAt,
                        processingVersion = processingVersion,
                        sceneSource = sceneSource,
                        recognitionDuration = SystemClock.elapsedRealtime() - processStartedAt,
                        frame = frame,
                        storyFrame = dialogueComplete || sceneSource.hasChoices
                    )
                    if (accepted) storyTapHandoff.finishPending()
                } finally {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = accepted
                    )
                }
            }
            AutoScanResult.EmptyCompletedDialogue -> {
                rememberEmptyOcrRetry(ProcessingMode.SEMI_AUTO_BACKGROUND)
                FgoLogger.debug(tag, "Semi-auto found completed dialogue marker with no translatable text")
                translationOverlay.hide()
            }
            AutoScanResult.Waiting -> Unit
        }
    }

    private suspend fun scanSemiAutoStoryScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        dialogueComplete: Boolean,
        dialogueCompleteByFallback: Boolean,
        frame: StoryFramePixels
    ): AutoScanResult {
        val now = SystemClock.elapsedRealtime()
        // A replayed story tap advances FGO, not a request to translate choices. Semi-auto
        // background scans stay dialogue-only; choices use SEMI_AUTO_CHOICE_TAP.
        if (!dialogueComplete) {
            // A tap is advance intent, not completion. Keep the rendered baseline briefly so a
            // still-visible old frame can be skipped when the marker returns; normal expiry and
            // the visual gate's periodic verification still apply.
            if (!storyTapHandoff.keepDialogueBaseline(now)) {
                storyOcrVisualGate.reset()
            }
            FgoLogger.debug(tag, "Semi-auto waiting for completed dialogue marker")
            rememberDialogueWait(ProcessingMode.SEMI_AUTO_BACKGROUND)
            return AutoScanResult.Waiting
        }

        val visualDecision = observeStoryOcrVisual(
            source = source,
            screenRegions = screenRegions,
            scope = StoryOcrVisualScope.SEMI_AUTO,
            pixels = frame.pixels
        )
        if (visualDecision.action == StoryOcrVisualAction.SKIP_UNCHANGED) {
            resetSemiAutoBackoff()
            FgoLogger.debug(tag, "Semi-auto OCR skipped: ${visualDecision.reason}")
            return AutoScanResult.Waiting
        }

        val dialogueRegions = try {
            recognizeDialogueRegions(
                source,
                screenRegions,
                allowRedTextFallback = true,
                pixels = frame.pixels
            )
        } catch (error: Throwable) {
            storyOcrVisualGate.completeRecognition(
                visualDecision.recognitionToken,
                accepted = false
            )
            throw error
        }
        val dialogueScene = sceneSourceFor(dialogueRegions, source)

        if (dialogueScene != null && dialogueScene.hasDialogue) {
            if (dialogueCompleteByFallback &&
                isSuspiciousFallbackOcr(dialogueRegions, currentScreenWidth, currentScreenHeight)
            ) {
                storyOcrVisualGate.completeRecognition(
                    visualDecision.recognitionToken,
                    accepted = false
                )
                rememberDialogueWait(ProcessingMode.SEMI_AUTO_BACKGROUND)
                FgoLogger.debug(tag, "Semi-auto fallback OCR rejected; waiting for strict marker")
                return AutoScanResult.Waiting
            }
            resetSemiAutoBackoff()
            logAutoStoryDetection(
                "Semi-auto completed dialogue",
                dialogueRegions,
                currentScreenWidth,
                currentScreenHeight
            )
            return AutoScanResult.Ready(
                sceneSource = dialogueScene,
                storyVisualRecognitionToken = visualDecision.recognitionToken
            )
        }
        storyOcrVisualGate.completeRecognition(
            visualDecision.recognitionToken,
            accepted = false
        )
        return AutoScanResult.EmptyCompletedDialogue
    }

    private fun Rect.toStoryBounds() = FgoReferenceRect(left, top, right, bottom)

    private suspend fun processAutoScreen(
        pending: AutoDialogueRecheck.Pending<CompletedDialogue>?,
        source: Bitmap,
        sourceCapturedAtElapsedMs: Long,
        screenRegions: FgoScreenRegions,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        processStartedAt: Long,
        processingVersion: Long,
        dialogueComplete: Boolean,
        dialogueCompleteByFallback: Boolean,
        frame: StoryFramePixels
    ) {
        observeResponse { if (dialogueComplete) diamond() }
        var checkedChoices: List<Rect>? = null
        if (pending != null && dialogueComplete && !dialogueCompleteByFallback &&
            pending.current(sourceCapturedAtElapsedMs, dialogueRecheck.generation) &&
            pending.value.scene.contextGeneration == SessionTranslationHistory.currentSceneContextGeneration() &&
            withRunnerContext(Dispatchers.Default) { pending.matches(frame.pixels) }
        ) {
            // A disputed frame must also pass choice discovery, even with a strict diamond.
            checkedChoices = detectChoiceBounds(source, screenRegions, frame.pixels)
            if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)) return
            if (checkedChoices.isEmpty() && pending.current(SystemClock.elapsedRealtime(), dialogueRecheck.generation)) {
                observeAutoStoryStage(AutoStoryScenePolicy.Stage.DIALOGUE)
                storyTapHandoff.onChoicesAbsent()
                emptyChoiceOcrCooldown.reset()
                resetAutoBackoff()
                val accepted = translateAndRenderScene(
                    mode = ProcessingMode.AUTO_BACKGROUND,
                    source = source,
                    sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                    currentScreenWidth = currentScreenWidth,
                    currentScreenHeight = currentScreenHeight,
                    processStartedAt = processStartedAt,
                    processingVersion = processingVersion,
                    sceneSource = pending.value.scene,
                    recognitionDuration = 0L,
                    frame = frame,
                    storyFrame = true,
                    rechecked = pending
                )
                if (accepted) storyTapHandoff.finishPending()
                return
            }
        }
        if (pending != null) FgoLogger.debug(tag, "Dialogue recheck rejected; scanning same frame")
        when (val scan = scanAutoScene(
            source,
            screenRegions,
            currentScreenWidth,
            currentScreenHeight,
            dialogueComplete && checkedChoices.isNullOrEmpty(),
            dialogueCompleteByFallback,
            processingVersion,
            frame,
            checkedChoices
        )) {
            is AutoScanResult.Ready -> {
                if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)) {
                    storyOcrVisualGate.completeRecognition(scan.storyVisualRecognitionToken, accepted = false)
                    return
                }
                val sceneSource = scan.sceneSource
                if (sceneSource == null) {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = false
                    )
                    rememberEmptyOcrRetry(ProcessingMode.AUTO_BACKGROUND)
                    translationOverlay.hide()
                    return
                }
                resetAutoBackoff()
                if (!scan.choiceHandoff && isAlreadyRenderedSource(ProcessingMode.AUTO_BACKGROUND, sceneSource)) {
                    storyTapHandoff.acceptAutoChoiceObservation(scan.autoChoiceFrame)
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = true
                    )
                    FgoLogger.debug(tag, "Auto source unchanged; waiting for new OCR text")
                    return
                }
                if (isAutoFailedRenderCoolingDown(sceneSource)) {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = false
                    )
                    return
                }
                if (shouldHoldAutoTapHandoffScene(
                        sceneSource = sceneSource,
                        currentScreenWidth = currentScreenWidth,
                        currentScreenHeight = currentScreenHeight,
                        dialogueOcrBounds = screenRegions.dialogue,
                        strictDialogueComplete = dialogueComplete && !dialogueCompleteByFallback,
                        confirmedChoiceHandoff = scan.choiceHandoff
                    )
                ) {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = false
                    )
                    return
                }
                var accepted = false
                try {
                    accepted = translateAndRenderScene(
                        mode = ProcessingMode.AUTO_BACKGROUND,
                        source = source,
                        sourceCapturedAtElapsedMs = sourceCapturedAtElapsedMs,
                        currentScreenWidth = currentScreenWidth,
                        currentScreenHeight = currentScreenHeight,
                        processStartedAt = processStartedAt,
                        processingVersion = processingVersion,
                        sceneSource = sceneSource,
                        recognitionDuration = SystemClock.elapsedRealtime() - processStartedAt,
                        frame = frame,
                        storyFrame = dialogueComplete || sceneSource.hasChoices
                    )
                    if (accepted) storyTapHandoff.finishPending()
                } finally {
                    storyOcrVisualGate.completeRecognition(
                        scan.storyVisualRecognitionToken,
                        accepted = accepted
                    )
                }
            }
            AutoScanResult.EmptyCompletedDialogue -> {
                FgoLogger.debug(tag, "No translatable completed dialogue detected in FGO regions")
                rememberEmptyOcrRetry(ProcessingMode.AUTO_BACKGROUND)
                runnerOverlay.showTranslationFailureFeedback(fromUserTap = false)
                translationOverlay.hide()
            }
            AutoScanResult.Waiting -> Unit
        }
    }

    private suspend fun scanAutoScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        dialogueComplete: Boolean,
        dialogueCompleteByFallback: Boolean,
        processingVersion: Long,
        frame: StoryFramePixels,
        checkedChoices: List<Rect>? = null
    ): AutoScanResult {
        if (!dialogueComplete) {
            storyOcrVisualGate.reset()
        }
        if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)) return AutoScanResult.Waiting
        if (dialogueComplete && !dialogueCompleteByFallback) {
            observeAutoStoryStage(AutoStoryScenePolicy.Stage.DIALOGUE)
            storyTapHandoff.onChoicesAbsent()
            emptyChoiceOcrCooldown.reset()
            FgoLogger.debug(tag, "Auto routing: strict diamond owns dialogue; choice discovery skipped")
            return scanAutoDialogueScene(source, screenRegions, currentScreenWidth, currentScreenHeight,
                dialogueCompleteByFallback = false, frame = frame)
        }
        val choiceBounds = checkedChoices ?: detectChoiceBounds(source, screenRegions, frame.pixels)
        if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)) return AutoScanResult.Waiting
        observeAutoStoryStage(AutoStoryScenePolicy.select(strictDiamond = false,
            hasChoices = choiceBounds.isNotEmpty(), fallbackDialogueComplete = dialogueComplete))
        var confirmedChoiceHandoff = false
        val handoffPending = storyTapHandoff.isPending(SystemClock.elapsedRealtime())
        var choiceFrame: StoryTapHandoff.ChoiceFrame? = null
        if (choiceBounds.isEmpty()) {
            storyTapHandoff.onChoicesAbsent()
            emptyChoiceOcrCooldown.reset()
            // A choice transition does not replace the existing dialogue-completion checks.
        } else {
            val maskStartedAt = SystemClock.elapsedRealtime()
            choiceFrame = withRunnerContext(Dispatchers.Default) {
                frame.choices(choiceBounds.map { it.toStoryBounds() })
            }
            FgoLogger.debug(tag, "Auto choice observation timing: ${SystemClock.elapsedRealtime() - maskStartedAt}ms")
            if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)) return AutoScanResult.Waiting
            if (handoffPending) {
                if (!isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO) ||
                    !storyTapHandoff.isPending(SystemClock.elapsedRealtime())
                ) return AutoScanResult.Waiting
                when (storyTapHandoff.observeChoices(choiceFrame, SystemClock.elapsedRealtime())) {
                    StoryTapHandoff.ChoiceAction.WAIT_OLD -> {
                        FgoLogger.debug(tag, "Auto choice handoff: old choice text still visible; skipping OCR")
                        rememberDialogueWait(ProcessingMode.AUTO_BACKGROUND)
                        return AutoScanResult.Waiting
                    }
                    StoryTapHandoff.ChoiceAction.WAIT_SETTLE -> {
                        FgoLogger.debug(tag, "Auto choice handoff: waiting for stable new choice text")
                        rememberDialogueWait(ProcessingMode.AUTO_BACKGROUND)
                        return AutoScanResult.Waiting
                    }
                    StoryTapHandoff.ChoiceAction.RECOGNIZE -> confirmedChoiceHandoff = true
                }
            } else {
                confirmedChoiceHandoff = storyTapHandoff.hasDepartedRenderedAutoChoices()
                if (storyTapHandoff.shouldSkipRenderedChoices(
                        choiceFrame, SystemClock.elapsedRealtime(), dialogueMayBePresent = false
                    )
                ) {
                    resetAutoBackoff()
                    FgoLogger.debug(tag, "Auto choice OCR skipped: choice masks match displayed scene")
                    return AutoScanResult.Waiting
                }
            }
        }

        if (choiceBounds.isNotEmpty()) {
            val choiceRecognition = recognizeChoiceRegions(
                source, choiceBounds, ProcessingMode.AUTO_BACKGROUND, choiceFrame = choiceFrame,
                screenRegions = screenRegions
            )
            val choiceRegions = choiceRecognition.regions
            if (choiceRecognition.isComplete) {
                FgoLogger.debug(tag, "Auto choice text detected")
                // A choice frame never borrows the preceding dialogue or speaker for this request.
                logAutoStoryDetection("Choice", choiceRegions, currentScreenWidth, currentScreenHeight)
                val sceneSource = completeChoiceSceneSourceFor(choiceRecognition, source)
                if (sceneSource != null) return AutoScanResult.Ready(
                    sceneSource = sceneSource,
                    choiceHandoff = confirmedChoiceHandoff,
                    autoChoiceFrame = choiceFrame
                )
            }

            FgoLogger.debug(tag, "Auto choice OCR incomplete; waiting instead of translating a partial list")
            rememberEmptyOcrRetry(ProcessingMode.AUTO_BACKGROUND)
            return AutoScanResult.Waiting
        }

        if (!dialogueComplete) {
            FgoLogger.debug(tag, "Auto waiting for completed dialogue marker")
            rememberDialogueWait(ProcessingMode.AUTO_BACKGROUND)
            return AutoScanResult.Waiting
        }

        return scanAutoDialogueScene(source, screenRegions, currentScreenWidth, currentScreenHeight,
            dialogueCompleteByFallback, frame)
    }

    private suspend fun scanAutoDialogueScene(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        dialogueCompleteByFallback: Boolean,
        frame: StoryFramePixels
    ): AutoScanResult {
        val visualDecision = observeStoryOcrVisual(
            source = source,
            screenRegions = screenRegions,
            scope = StoryOcrVisualScope.AUTO,
            pixels = frame.pixels
        )
        if (visualDecision.action == StoryOcrVisualAction.SKIP_UNCHANGED) {
            resetAutoBackoff()
            FgoLogger.debug(tag, "Auto OCR skipped: ${visualDecision.reason}")
            return AutoScanResult.Waiting
        }

        observeResponse { dialogueOcr(start = true) }
        val dialogueRegions = try {
            recognizeDialogueRegions(
                source,
                screenRegions,
                allowRedTextFallback = true,
                pixels = frame.pixels
            )
        } catch (error: Throwable) {
            storyOcrVisualGate.completeRecognition(
                visualDecision.recognitionToken,
                accepted = false
            )
            throw error
        }
        observeResponse { dialogueOcr(start = false) }
        val dialogueScene = sceneSourceFor(dialogueRegions, source)
        if (dialogueScene != null && dialogueScene.hasDialogue) {
            if (dialogueCompleteByFallback &&
                isSuspiciousFallbackOcr(dialogueRegions, currentScreenWidth, currentScreenHeight)
            ) {
                storyOcrVisualGate.completeRecognition(
                    visualDecision.recognitionToken,
                    accepted = false
                )
                rememberDialogueWait(ProcessingMode.AUTO_BACKGROUND)
                FgoLogger.debug(tag, "Auto fallback OCR rejected; waiting for strict marker")
                return AutoScanResult.Waiting
            }
            logAutoStoryDetection("Completed dialogue", dialogueRegions, currentScreenWidth, currentScreenHeight)
            return AutoScanResult.Ready(
                sceneSource = dialogueScene,
                storyVisualRecognitionToken = visualDecision.recognitionToken
            )
        }

        storyOcrVisualGate.completeRecognition(
            visualDecision.recognitionToken,
            accepted = false
        )
        return AutoScanResult.EmptyCompletedDialogue
    }

    private fun observeAutoStoryStage(stage: AutoStoryScenePolicy.Stage) {
        if (autoObservedStage == stage) return
        FgoLogger.debug(tag, "Auto stage: $autoObservedStage -> $stage; clearing obsolete overlay")
        autoObservedStage = stage
        translationOverlay.hide() // Clear saved pixels as well; capture restoration must not resurrect them.
        storyOcrVisualGate.reset()
        // Keep source deduplication, failure cooldowns and tap-handoff masks: a marker's
        // animated gap must not turn the same dialogue or choice list into a new request.
    }

    private fun observeVoiceOnlyAutoStage(stage: AutoStoryScenePolicy.Stage) {
        // A marker's animated gap is not a confirmed change to a different voice scene.
        if (stage == AutoStoryScenePolicy.Stage.WAITING || voiceOnlyAutoObservedStage == stage) return
        voiceOnlyAutoObservedStage = stage
        voiceOnlyRequestSerial++ // Invalidate a voice hint still returning for the previous kind of scene.
        voiceOnlyStoryState.visualGate.reset()
    }

    private fun observeStoryOcrVisual(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        scope: StoryOcrVisualScope,
        pixels: FramePixelReader
    ): StoryOcrVisualDecision {
        val namePixels = pixels.read(screenRegions.name)
        val dialoguePixels = pixels.read(screenRegions.dialogue)
        return storyOcrVisualGate.observe(
            scope = scope,
            width = source.width,
            height = source.height,
            nameBounds = screenRegions.name.toStoryOcrVisualBounds(),
            dialogueBounds = screenRegions.dialogue.toStoryOcrVisualBounds(),
            pixel = { x, y ->
                if (screenRegions.name.contains(x, y)) namePixels.getPixel(x, y)
                else dialoguePixels.getPixel(x, y)
            },
            now = SystemClock.elapsedRealtime()
        )
    }

    private fun Rect.toStoryOcrVisualBounds(): StoryOcrVisualBounds =
        StoryOcrVisualBounds(left, top, right, bottom)

    private fun logAutoStoryDetection(
        label: String,
        regions: List<ClassifiedRegion>,
        currentScreenWidth: Int,
        currentScreenHeight: Int
    ) {
        val detectedLines = regions.flatMap { it.lines }
        val storyResult = storyDetector.detect(
            lines = detectedLines,
            screenWidth = currentScreenWidth,
            screenHeight = currentScreenHeight,
            viewport = FgoViewportLayout.viewportForScreen(currentScreenWidth, currentScreenHeight)
        )
        FgoLogger.debug(tag, "$label story detection: ${storyResult.isStoryScene}, ${storyResult.reason}")
    }

    private fun isAutoTapHandoffActive(): Boolean {
        return autoTapHandoffPreviousFingerprint.isNotBlank()
    }

    private fun shouldHoldAutoTapHandoffScene(
        sceneSource: SceneSource,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        dialogueOcrBounds: Rect,
        strictDialogueComplete: Boolean,
        confirmedChoiceHandoff: Boolean = false
    ): Boolean {
        if (confirmedChoiceHandoff && sceneSource.hasChoices) return false
        if (!isAutoTapHandoffActive()) return false
        if (sceneSource.fingerprint == autoTapHandoffPreviousFingerprint) {
            FgoLogger.debug(tag, "Auto tap handoff saw previous source text again; waiting")
            return true
        }
        if (sceneSource.input.choices.isNotEmpty()) return false
        if (!sceneSource.hasDialogue) {
            FgoLogger.debug(tag, "Auto tap handoff saw name-only or empty dialogue OCR; waiting for dialogue text")
            return true
        }

        val storyResult = storyDetector.detect(
            lines = sceneSource.regions.flatMap { it.region.lines },
            screenWidth = currentScreenWidth,
            screenHeight = currentScreenHeight,
            viewport = FgoViewportLayout.viewportForScreen(currentScreenWidth, currentScreenHeight)
        )
        if (!storyResult.isStoryScene) {
            val dialogueSource = sceneSource.regions.singleOrNull { it.region.region == TextRegion.DIALOGUE_BOX }
            if (strictDialogueComplete && dialogueSource != null &&
                AutoDialogueHandoffPolicy.canAcceptSingleRow(
                    strictDialogueComplete = strictDialogueComplete,
                    hasChoices = sceneSource.hasChoices,
                    dialogueText = dialogueSource.text,
                    dialogueCrop = dialogueOcrBounds.toStoryBounds(),
                    dialogueOcrBounds = dialogueSource.region.lines.map { it.boundingBox.toStoryBounds() },
                    mainLineBounds = dialogueSource.dialogueRenderLineBounds
                )
            ) {
                FgoLogger.debug(tag, "Auto tap handoff accepted one-line dialogue: strict marker and bounded main row")
                return false
            }
            FgoLogger.debug(tag, "Auto tap handoff rejected weak story OCR: ${storyResult.reason}")
            return true
        }
        return false
    }

    private suspend fun translateAndRenderScene(
        mode: ProcessingMode,
        source: Bitmap,
        sourceCapturedAtElapsedMs: Long,
        currentScreenWidth: Int,
        currentScreenHeight: Int,
        processStartedAt: Long,
        processingVersion: Long,
        sceneSource: SceneSource,
        recognitionDuration: Long,
        frame: StoryFramePixels,
        storyFrame: Boolean,
        rechecked: AutoDialogueRecheck.Pending<CompletedDialogue>? = null
    ): Boolean {
        // Normal translated-story processing is JP-only; other servers use requestVoiceOnlyScene.
        val usageOrigin = AnalyticsUsageOrigin(SettingsRepository.GAME_SERVER_JP)
        if (processingVersion != stopVersion || !isProcessingModeEnabled(mode) ||
            TranslationTrigger.isUiBlockingOcr() || (!mode.userInitiated && !isEffectiveFgoForeground)
        ) return false
        val autoStage = if (mode == ProcessingMode.AUTO_BACKGROUND) AutoStoryScenePolicy.contentStage(
            hasName = !sceneSource.input.name.isNullOrBlank(), hasDialogue = sceneSource.hasDialogue,
            hasChoices = sceneSource.hasChoices) else null
        if (mode == ProcessingMode.AUTO_BACKGROUND && autoStage == null) {
            FgoLogger.warn(tag, "Auto source violates exclusive dialogue/choice routing; discarding request")
            translationOverlay.hide()
            return false
        }
        val sourceFingerprint = sceneSource.fingerprint
        if (!sceneHasRequiredTranslation(sceneSource)) {
            FgoLogger.debug(tag, "Story scene has no translatable dialogue or choices; skipping API and overlay")
            // Permanently clear the saved bitmap too: capture cleanup must not restore an old answer.
            translationOverlay.hide()
            storyTapHandoff.clear()
            // This fingerprint is handled, not a rendered/analytics/voice commit.
            rememberRenderedSourceText(mode, sourceFingerprint, sceneSource.stabilityKey)
            clearFailedRenderAttempt(sourceFingerprint)
            return true
        }
        val generation = dialogueRecheck.generation
        val translationStartedAt = SystemClock.elapsedRealtime()
        val voiceTarget = if (rechecked != null) rechecked.value.voiceTarget else if (shouldRequestVoiceHint(sceneSource)) {
            voiceSpeakerForDialogue(sceneSource.input.name)?.let { speaker ->
                aiVoiceService.prepareKnownVoiceTarget(gameServer, speaker)
            }
        } else null
        if (processingVersion != stopVersion || !isProcessingModeEnabled(mode) ||
            TranslationTrigger.isUiBlockingOcr() || (!mode.userInitiated && !isEffectiveFgoForeground)
        ) return false
        observeResponse { if (mode == ProcessingMode.AUTO_BACKGROUND && rechecked == null) translating() }
        val sceneTranslation = rechecked?.value?.translation ?: translateSceneSource(
            sceneSource,
            voiceTarget,
            storyFrame = storyFrame,
            forceFreshTranslation = mode == ProcessingMode.MANUAL_TAP
        )
        if (processingVersion != stopVersion || !isProcessingModeEnabled(mode) ||
            TranslationTrigger.isUiBlockingOcr() || (!mode.userInitiated && !isEffectiveFgoForeground)
        ) return false
        val translationDuration = SystemClock.elapsedRealtime() - translationStartedAt
        val layoutStartedAt = SystemClock.elapsedRealtime()
        val instructions = rechecked?.value?.instructions ?: withRunnerContext(Dispatchers.Default) {
            buildRenderInstructions(source, sceneSource, sceneTranslation)
        }
        val layoutDuration = SystemClock.elapsedRealtime() - layoutStartedAt
        if (processingVersion != stopVersion || !isProcessingModeEnabled(mode) ||
            TranslationTrigger.isUiBlockingOcr() || (!mode.userInitiated && !isEffectiveFgoForeground)
        ) return false
        if (rechecked == null) logSceneTranslationDebug(mode, sceneSource, sceneTranslation, instructions)
        val renderedHasChoices = instructions.any { it.region.region == TextRegion.CHOICE_BUTTON }

        missingRequiredRenderReason(
            sceneSource = sceneSource,
            instructions = instructions,
            translation = sceneTranslation
        )?.let { reason ->
            FgoLogger.warn(tag, "Translation result incomplete; not marking source as rendered: $reason")
            rememberFailedRenderAttempt(mode, sourceFingerprint)
            runnerOverlay.showTranslationFailureFeedback(fromUserTap = mode.userInitiated)
            translationOverlay.hide()
            return false
        }
        if (instructions.isEmpty()) {
            if (sceneTranslation.chapterPack) {
                // Nothing in the pack for this frame: keep the game's own text, drop the
                // overlay and mark the frame handled so it is not retried frame after frame.
                FgoLogger.debug(tag, "Chapter pack has no answer for this frame; keeping the game text")
                translationOverlay.hide()
                storyTapHandoff.clear()
                rememberRenderedSourceText(mode, sourceFingerprint, sceneSource.stabilityKey)
                clearFailedRenderAttempt(sourceFingerprint)
                return true
            }
            addHistoryEntry(source, sceneSource, sceneTranslation, instructions)
            runnerOverlay.showTranslationFailureFeedback(fromUserTap = mode.userInitiated)
            translationOverlay.hide()
            return false
        }
        // Judge the source frame, not just API speed: OCR and layout also age it.
        // A choice retry supplies its own capture time rather than the original's.
        val sourceAgeMs = SystemClock.elapsedRealtime() - sourceCapturedAtElapsedMs
        val forceVisualFreshness = mode == ProcessingMode.AUTO_BACKGROUND && isAutoTapHandoffActive()
        val shouldCheckFreshness = rechecked == null &&
            (sourceAgeMs >= FRESHNESS_CHECK_SOURCE_AGE_MS || forceVisualFreshness || autoStage != null)
        FgoLogger.debug(
            tag,
            "Freshness decision ($mode): sourceAge=${sourceAgeMs}ms, " +
                "threshold=${FRESHNESS_CHECK_SOURCE_AGE_MS}ms, forced=$forceVisualFreshness, " +
                "autoStage=$autoStage, check=$shouldCheckFreshness"
        )
        var freshnessDuration = if (rechecked == null) 0L else SystemClock.elapsedRealtime() - processStartedAt
        if (shouldCheckFreshness) {
            val freshnessStartedAt = SystemClock.elapsedRealtime()
            val maskStartedAt = SystemClock.elapsedRealtime()
            val sourceVisualFingerprint = visualFingerprintFor(source, sceneSource.regions.map { it.region }, frame.pixels)
            FgoLogger.debug(tag, "Freshness source mask timing: ${SystemClock.elapsedRealtime() - maskStartedAt}ms")
            val isCurrent = isSourceVisuallyCurrent(sourceVisualFingerprint, expectedAutoStage = autoStage) { fresh ->
                val result = sceneTranslation.dialogue
                if (result != null && !result.isFailure && result.trustedForContext && sceneTranslation.warning == null &&
                    result.translatedText.isNotBlank() && isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)
                ) {
                    val ink = withRunnerContext(Dispatchers.Default) {
                        AutoDialogueRecheck.Ink.unchanged(frame.pixels, fresh)
                    }
                    if (ink != null && generation == dialogueRecheck.generation &&
                        isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)
                    ) {
                        val completed = CompletedDialogue(
                            processStartedAt, sceneSource, sceneTranslation, voiceTarget, instructions
                        )
                        dialogueRecheck.defer(completed, ink, SystemClock.elapsedRealtime())
                        observeResponse { deferred(recognitionDuration, translationDuration, layoutDuration) }
                        FgoLogger.debug(tag, "Dialogue recheck deferred to next AUTO capture")
                    }
                }
            }
            freshnessDuration = SystemClock.elapsedRealtime() - freshnessStartedAt
            if (!isCurrent) {
                FgoLogger.debug(tag, "Freshness check failed; withholding translated result")
                return false
            }
        }
        if (rechecked != null) {
            FgoLogger.debug(tag, "Dialogue recheck matched; reusing completed translation")
        } else if (!shouldCheckFreshness) {
            FgoLogger.debug(
                tag,
                "Fresh source (${sourceAgeMs}ms); rendering without visual freshness check"
            )
        } else if (forceVisualFreshness) {
            FgoLogger.debug(tag, "Auto tap handoff visual freshness check passed")
        }
        if (processingVersion != stopVersion) {
            FgoLogger.debug(tag, "Translation was stopped; discarding completed result")
            return false
        }
        if (!isProcessingModeEnabled(mode) || TranslationTrigger.isUiBlockingOcr() ||
            (!mode.userInitiated && !isEffectiveFgoForeground)
        ) {
            FgoLogger.debug(tag, "Translation context changed during translation; discarding result")
            return false
        }

        val storySceneKind = if (mode == ProcessingMode.AUTO_BACKGROUND ||
            mode == ProcessingMode.SEMI_AUTO_BACKGROUND || mode == ProcessingMode.SEMI_AUTO_CHOICE_TAP
        ) {
            when {
                renderedHasChoices -> StoryTapHandoff.Kind.CHOICES
                sceneSource.hasDialogue && !sceneSource.hasChoices &&
                    instructions.any { it.region.region == TextRegion.DIALOGUE_BOX } -> StoryTapHandoff.Kind.DIALOGUE
                else -> null
            }
        } else {
            null
        }
        val choiceRegions = sceneSource.regions.filter { it.region.region == TextRegion.CHOICE_BUTTON }
        val choiceSlotBounds = choiceRegions.map { it.region.boundingBox.toStoryBounds() }
        val choiceHitBounds = choiceRegions.map {
            ChoicePlateGeometry.hitBounds(
                RectF(it.region.boundingBox),
                currentScreenWidth,
                currentScreenHeight
            ).toStoryBounds()
        }
        val choiceMaskStartedAt = SystemClock.elapsedRealtime()
        val choiceFrame = if (storySceneKind == StoryTapHandoff.Kind.CHOICES) {
            withRunnerContext(Dispatchers.Default) {
                frame.choices(choiceSlotBounds)
            }
        } else {
            null
        }
        val choiceMaskDuration = if (choiceFrame != null) {
            SystemClock.elapsedRealtime() - choiceMaskStartedAt
        } else 0L
        if (processingVersion != stopVersion || !isProcessingModeEnabled(mode) ||
            TranslationTrigger.isUiBlockingOcr() || (!mode.userInitiated && !isEffectiveFgoForeground)
        ) return false
        val renderStartedAt = SystemClock.elapsedRealtime()
        val playbackSettings = dialoguePlaybackSettings // One immutable preference snapshot per scene.
        var pendingPlayback: DialoguePlaybackFrame? = null
        var pendingChoices: List<ChoiceRenderRegion> = emptyList()
        val pendingDialogueBounds = mutableListOf<Rect>()
        var renderDuration: Long
        var overlayStartedAt: Long
        try {
            val rendered = withRunnerContext(Dispatchers.Default) {
                if (playbackSettings.requiresPlayback &&
                    instructions.any { it.region.region == TextRegion.DIALOGUE_BOX }) {
                    overlayRenderer.prepareDialoguePlayback(source, instructions, playbackSettings)
                        .also { pendingPlayback = it }.bitmap
                } else overlayRenderer.renderWithChoices(source, instructions, pendingDialogueBounds).also {
                    pendingChoices = it.choices
                }.bitmap
            }
            renderDuration = SystemClock.elapsedRealtime() - renderStartedAt
            if (processingVersion != stopVersion) {
                FgoLogger.debug(tag, "Translation was stopped during render; discarding rendered bitmap")
                rendered.recycle()
                return false
            }
            if (!isProcessingModeEnabled(mode) || TranslationTrigger.isUiBlockingOcr() ||
                (!mode.userInitiated && !isEffectiveFgoForeground)
            ) {
                FgoLogger.debug(tag, "Translation context changed during render; discarding rendered bitmap")
                rendered.recycle()
                return false
            }
            overlayStartedAt = SystemClock.elapsedRealtime()
            if (rechecked != null && (!rechecked.current(overlayStartedAt, dialogueRecheck.generation) ||
                    sceneSource.contextGeneration != SessionTranslationHistory.currentSceneContextGeneration())
            ) {
                rendered.recycle()
                return false
            }
            restoreFgoForegroundAfterCapture(mode.name)
            val presented = pendingPlayback?.let { translationOverlay.updatePlayback(it) } ?: run {
                translationOverlay.updateStoryImage(rendered, pendingChoices,
                    hasOtherContent = instructions.any { it.region.region != TextRegion.CHOICE_BUTTON },
                    dialogueBounds = pendingDialogueBounds)
            }
            if (!presented) {
                FgoLogger.warn(tag, "Overlay display failed; keeping scene retryable without a render commit")
                rememberFailedRenderAttempt(mode, sourceFingerprint)
                runnerOverlay.showTranslationFailureFeedback(fromUserTap = mode.userInitiated)
                return false
            }
            pendingPlayback = null // The visible overlay now owns all playback resources.
        } finally {
            // withRunnerContext reclaims Bitmap on cancellation, but not the cropped text layers.
            pendingPlayback?.close()
        }
        reportRenderedSceneUsage(usageOrigin, sceneSource, sceneTranslation, instructions)
        rememberRenderedSourceText(mode, sourceFingerprint, sceneSource.stabilityKey)
        clearFailedRenderAttempt(sourceFingerprint)
        if (mode == ProcessingMode.SEMI_AUTO_BACKGROUND) {
            resetSemiAutoBackoff()
        }
        addHistoryEntry(source, sceneSource, sceneTranslation, instructions)
        storyTapHandoff.onSceneRendered(
            fingerprint = sourceFingerprint,
            width = currentScreenWidth,
            height = currentScreenHeight,
            kind = storySceneKind,
            choiceHitBounds = choiceHitBounds,
            choices = choiceFrame,
            autoRenderCommitted = mode == ProcessingMode.AUTO_BACKGROUND
        )
        maybeSpeakRenderedDialogue(sceneSource, sceneTranslation, instructions, voiceTarget, usageOrigin)
        val overlayDuration = SystemClock.elapsedRealtime() - overlayStartedAt
        if (rechecked != null) {
            val now = SystemClock.elapsedRealtime()
            FgoLogger.info(tag, "Dialogue recheck displayed: deferred=${now - rechecked.since}ms, " +
                "originalToDisplay=${now - rechecked.value.startedAt}ms")
        }
        FgoLogger.info(
            tag,
            "Pipeline ready ($mode): ocr=${recognitionDuration}ms, translate=${translationDuration}ms, " +
                    "layout=${layoutDuration}ms, freshness=${freshnessDuration}ms, choiceMask=${choiceMaskDuration}ms, " +
                    "render=${renderDuration}ms, overlay=${overlayDuration}ms, " +
                    "total=${SystemClock.elapsedRealtime() - processStartedAt}ms"
        )
        observeResponse {
            ready(
                translationOverlay.timingView, mode.name, storySceneKind?.name ?: "OTHER", rechecked != null,
                recognitionDuration, translationDuration, layoutDuration, freshnessDuration, renderDuration
            )
        }
        return true
    }

    private fun reportRenderedSceneUsage(
        origin: AnalyticsUsageOrigin,
        source: SceneSource,
        translation: SceneTranslateResult,
        instructions: List<RenderInstruction>
    ) {
        if (!isRunnerWorkCurrent()) return
        // A warning line has no translation to report; the API result it replaced must not
        // count as displayed usage.
        if (translation.warning != null) return
        val displayedRegions = instructions.map { it.region }.toSet()
        val displayed = mutableListOf<TranslateResult>()
        if (source.regions.any { it.region.region == TextRegion.DIALOGUE_BOX && it.region in displayedRegions }) {
            translation.dialogue?.let(displayed::add)
        }
        source.regions.filter { it.region.region == TextRegion.CHOICE_BUTTON }.zip(translation.choices)
            .filter { (region, _) -> region.region in displayedRegions }
            .forEach { (_, result) -> displayed.add(result) }
        val storyDisplayed = if (translation.chapterPack || translation.storyFallback) {
            displayed.filter { result ->
                result.backend == "chapter-db" && !result.isFailure && result.translatedText.isNotBlank()
            }
        } else {
            emptyList()
        }
        // Source-name fallback alone is not a successful translation workflow.
        val apiDisplayed = displayed.any { it.countsAsUsage && !it.isFailure &&
            it.backend != "none" && it.translatedText.isNotBlank() }
        if (!apiDisplayed && storyDisplayed.isEmpty()) return
        if (instructions.any { it.region.region == TextRegion.NAME_LABEL }) {
            translation.name?.takeIf { it.translatedText.isNotBlank() }?.let(displayed::add)
        }
        if (apiDisplayed) appAnalytics.reportTranslationDisplayed(origin, displayed)
        storyDisplayed.firstOrNull()?.targetLocale?.let(appAnalytics::reportStoryLibraryDisplayed)
    }

    private fun maybeSpeakRenderedDialogue(
        sceneSource: SceneSource,
        sceneTranslation: SceneTranslateResult,
        instructions: List<RenderInstruction>,
        voiceTarget: PreparedVoiceTarget?,
        usageOrigin: AnalyticsUsageOrigin
    ) {
        // The dialogue box shows the unpacked warning instead of a translation: never speak
        // the API result that was replaced.
        if (sceneTranslation.warning != null) return
        val dialogueResult = sceneTranslation.dialogue
        val renderedDialogue = VoiceDialoguePolicy.canSpeakRenderedDialogue(
            renderedDialogue = dialogueResult != null && instructions.any {
                it.region.region == TextRegion.DIALOGUE_BOX && it.translatedText.isNotBlank()
            },
            trustedForContext = dialogueResult?.trustedForContext == true,
            // A chapter-pack line is stored rather than translated, so it stays out of the
            // prompt context; it is still the committed line on screen and must be spoken.
            chapterPack = sceneTranslation.chapterPack
        )
        val speakerName = if (renderedDialogue) {
            voiceSpeakerForDialogue(sceneSource.input.name)
        } else {
            null
        }
        val translatedDialogue = if (speakerName != null) {
            dialogueResult?.translatedText?.trim()?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val choiceText = if (aiVoiceChoiceTextEnabled) {
            renderedChoiceVoiceText(instructions)
        } else {
            null
        }
        if ((speakerName == null || translatedDialogue == null) && choiceText == null) return

        launchRunnerWork {
            if (speakerName != null && translatedDialogue != null) {
                aiVoiceService.speakDialogue(
                    runnerToken = RunnerSessionContext.current()!!.token,
                    speakerName = speakerName,
                    sourceDialogue = sceneSource.input.dialogue,
                    translatedDialogue = translatedDialogue,
                    voiceHint = sceneTranslation.voiceHint,
                    preparedTarget = voiceTarget,
                    usageOrigin = usageOrigin
                )
            }
            if (choiceText != null) {
                aiVoiceService.speakDialogue(
                    runnerToken = RunnerSessionContext.current()!!.token,
                    speakerName = masterVoiceProfileId(aiVoiceMasterVoice),
                    sourceDialogue = sourceChoiceVoiceText(sceneSource),
                    translatedDialogue = choiceText,
                    voiceHint = null,
                    usageOrigin = usageOrigin
                )
            }
        }
    }

    private fun voiceSpeakerForDialogue(rawSpeakerName: String?): String? {
        val speakerName = rawSpeakerName?.trim()?.takeIf { it.isNotBlank() }
        return when {
            speakerName != null && aiVoiceNamedDialogueEnabled -> speakerName
            speakerName == null && aiVoiceNoSpeakerDialogueEnabled -> NO_SPEAKER_PROFILE_ID
            else -> null
        }
    }

    private fun renderedChoiceVoiceText(instructions: List<RenderInstruction>): String? {
        return instructions
            .filter { it.region.region == TextRegion.CHOICE_BUTTON }
            .map { it.translatedText.trim() }
            .filter { it.isNotBlank() }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
    }

    private fun sourceChoiceVoiceText(sceneSource: SceneSource): String? {
        return sceneSource.input.choices
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .takeIf { it.isNotEmpty() }
            ?.joinToString("\n")
    }

    private fun masterVoiceProfileId(masterVoice: String): String {
        return when (SettingsRepository.normalizeAiVoiceMasterVoice(masterVoice)) {
            SettingsRepository.AI_VOICE_MASTER_FEMALE -> MASTER_PROFILE_FEMALE
            else -> MASTER_PROFILE_MALE
        }
    }

    private fun isProcessingModeEnabled(mode: ProcessingMode): Boolean {
        if (!isRunnerWorkCurrent()) return false
        if (ocrWorkflowState.isSubtitle) return false
        return when (mode) {
            ProcessingMode.MANUAL_TAP -> TranslationTrigger.canUserTapTranslate()
            ProcessingMode.SEMI_AUTO_CHOICE_TAP -> TranslationTrigger.isSemiAutoEnabled()
            ProcessingMode.SEMI_AUTO_BACKGROUND -> TranslationTrigger.isSemiAutoEnabled()
            ProcessingMode.AUTO_BACKGROUND -> TranslationTrigger.isAutoTranslateEnabled()
        }
    }

    private fun lastRenderedSourceTextFor(mode: ProcessingMode): String {
        return when (mode) {
            ProcessingMode.MANUAL_TAP -> lastManualRenderedSourceText
            ProcessingMode.SEMI_AUTO_CHOICE_TAP -> lastSemiAutoChoiceRenderedSourceText
            ProcessingMode.SEMI_AUTO_BACKGROUND -> lastSemiAutoRenderedSourceText
            ProcessingMode.AUTO_BACKGROUND -> lastAutoRenderedSourceText
        }
    }

    private fun lastRenderedStabilityKeyFor(mode: ProcessingMode): String {
        return when (mode) {
            ProcessingMode.MANUAL_TAP -> lastManualRenderedStabilityKey
            ProcessingMode.SEMI_AUTO_CHOICE_TAP -> lastSemiAutoChoiceRenderedStabilityKey
            ProcessingMode.SEMI_AUTO_BACKGROUND -> lastSemiAutoRenderedStabilityKey
            ProcessingMode.AUTO_BACKGROUND -> lastAutoRenderedStabilityKey
        }
    }

    private fun rememberRenderedSourceText(mode: ProcessingMode, fingerprint: String, stabilityKey: String) {
        when (mode) {
            ProcessingMode.MANUAL_TAP -> {
                lastManualRenderedSourceText = fingerprint
                lastManualRenderedStabilityKey = stabilityKey
            }
            ProcessingMode.SEMI_AUTO_CHOICE_TAP -> {
                lastSemiAutoChoiceRenderedSourceText = fingerprint
                lastSemiAutoChoiceRenderedStabilityKey = stabilityKey
            }
            ProcessingMode.SEMI_AUTO_BACKGROUND -> {
                lastSemiAutoRenderedSourceText = fingerprint
                lastSemiAutoRenderedStabilityKey = stabilityKey
            }
            ProcessingMode.AUTO_BACKGROUND -> {
                lastAutoRenderedSourceText = fingerprint
                lastAutoRenderedStabilityKey = stabilityKey
            }
        }
    }

    private fun isAlreadyRenderedSource(mode: ProcessingMode, sceneSource: SceneSource): Boolean {
        if (sceneSource.fingerprint == lastRenderedSourceTextFor(mode)) return true
        val renderedKey = lastRenderedStabilityKeyFor(mode)
        if (renderedKey.isBlank() || sceneSource.stabilityKey.isBlank()) return false
        return sceneSource.stabilityKey == renderedKey
    }

    private fun isAutoFailedRenderCoolingDown(sceneSource: SceneSource): Boolean {
        if (sceneSource.fingerprint != failedAutoRenderFingerprint) return false
        val now = SystemClock.elapsedRealtime()
        if (now >= failedAutoRenderRetryAt) return false

        FgoLogger.debug(
            tag,
            "Auto failed translation cooldown active for same source: ${failedAutoRenderRetryAt - now}ms remaining"
        )
        return true
    }

    private fun rememberFailedRenderAttempt(mode: ProcessingMode, fingerprint: String) {
        if (mode != ProcessingMode.AUTO_BACKGROUND) return
        failedAutoRenderFingerprint = fingerprint
        failedAutoRenderRetryAt = SystemClock.elapsedRealtime() + AUTO_FAILED_TRANSLATION_RETRY_COOLDOWN
    }

    private fun clearFailedRenderAttempt(fingerprint: String) {
        if (failedAutoRenderFingerprint != fingerprint) return
        failedAutoRenderFingerprint = ""
        failedAutoRenderRetryAt = 0L
    }

    private fun sceneSourceFor(regions: List<ClassifiedRegion>, source: Bitmap? = null): SceneSource? {
        val translatableRegions = regions.mapNotNull { region ->
            regionSourceTextFor(region, source, needVoiceText = aiVoiceEnabled)
        }
        if (translatableRegions.isEmpty()) return null

        val nameRegion = translatableRegions.firstOrNull { it.region.region == TextRegion.NAME_LABEL }
        val dialogueRegion = translatableRegions.firstOrNull { it.region.region == TextRegion.DIALOGUE_BOX }
        val choiceRegions = translatableRegions.filter { it.region.region == TextRegion.CHOICE_BUTTON }
        // Voice-only text is produced in the same ruby-formatting pass as the translation text.
        val voiceDialogue = if (aiVoiceEnabled) {
            dialogueRegion?.voiceText?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val fingerprint = translatableRegions.joinToString("\n\n") { regionText ->
            "${regionText.region.region}:${regionText.region.boundingBox.flattenToString()}\n${regionText.text}" +
                if (regionText.emphasisRanges.isEmpty()) "" else "\nemphasis=${regionText.emphasisRanges}"
        }.trim()
        val dialogueText = dialogueRegion?.text.orEmpty()
        if (voiceDialogue != null && voiceDialogue != dialogueText) {
            FgoLogger.debug(tag, "Dialogue voice source cleaned: ${debugQuote(dialogueText)} -> ${debugQuote(voiceDialogue)}")
        }
        val stabilityKey = sceneStabilityKey(
            name = nameRegion?.text,
            dialogue = dialogueRegion?.text,
            choices = choiceRegions.map { it.text }
        ).let { key ->
            if (translatableRegions.none { it.emphasisRanges.isNotEmpty() }) key else
                key + "\nemphasis=" + translatableRegions.joinToString(";") { it.emphasisRanges.toString() }
        }
        return SceneSource(
            regions = translatableRegions,
            input = SceneTranslateInput(
                name = nameRegion?.text,
                dialogue = dialogueRegion?.text,
                choices = choiceRegions.map { it.text },
                dialogueEmphasisRanges = dialogueRegion?.emphasisRanges.orEmpty(),
                choiceEmphasisRanges = choiceRegions.map { it.emphasisRanges }
            ),
            voiceDialogue = voiceDialogue,
            fingerprint = fingerprint,
            stabilityKey = stabilityKey,
            hasDialogue = dialogueText.isNotBlank(),
            contextGeneration = SessionTranslationHistory.currentSceneContextGeneration()
        )
    }

    /** Formatting can discard a blank row too; validate once more before the API boundary. */
    private fun completeChoiceSceneSourceFor(
        choices: ChoiceRecognitionResult,
        source: Bitmap,
        sceneRegions: List<ClassifiedRegion> = choices.regions
    ): SceneSource? {
        if (!choices.isComplete) return null
        val scene = sceneSourceFor(sceneRegions, source) ?: return null
        val rows = scene.regions.filter { it.region.region == TextRegion.CHOICE_BUTTON }
            .map { it.region.boundingBox.toStoryBounds() to it.text }
        if (!ChoiceRecognitionPolicy.isComplete(choices.bounds.map { it.toStoryBounds() }, rows)) {
            FgoLogger.debug(tag, "Choice source formatting incomplete; not submitting a partial list")
            return null
        }
        return scene
    }

    private fun sceneStabilityKey(name: String?, dialogue: String?, choices: List<String>): String {
        val dialogueKey = normalizeOcrStabilityText(dialogue.orEmpty())
        val choiceKey = choices
            .map(::normalizeOcrStabilityText)
            .filter { it.isNotBlank() }
            .joinToString("|")
        if (dialogueKey.isNotBlank() || choiceKey.isNotBlank()) {
            return buildString {
                if (dialogueKey.isNotBlank()) {
                    append("D:")
                    append(dialogueKey)
                }
                if (choiceKey.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append("C:")
                    append(choiceKey)
                }
            }
        }

        val nameKey = normalizeOcrStabilityText(name.orEmpty())
        return if (nameKey.isBlank()) "" else "N:$nameKey"
    }

    private fun normalizeOcrStabilityText(text: String): String {
        val normalized = TextNormalizer.normalizeForTranslation(text)
        val lexicalKey = buildString(normalized.length) {
            normalized.forEach { char ->
                if (char.isLetterOrDigit() || char.isJapaneseTextChar()) {
                    append(char.lowercaseChar())
                }
            }
        }
        val punctuationKey = FgoDialogueSymbols.sourcePunctuationStabilitySignature(normalized)
        return if (punctuationKey.isBlank()) lexicalKey else "$lexicalKey⟦$punctuationKey⟧"
    }

    private suspend fun translateSceneSource(
        sceneSource: SceneSource,
        voiceTarget: PreparedVoiceTarget?,
        storyFrame: Boolean,
        forceFreshTranslation: Boolean
    ): SceneTranslateResult {
        val previousDialogueContexts = if (isJapaneseServer() && translationContextEnabled) {
            SessionTranslationHistory.lastSceneDialogueContexts(
                limit = translationContextSceneCount,
                excludeDialogueSourceKey = sceneSource.historyDialogueSourceKey()
            )
        } else {
            emptyList()
        }
        val input = sceneSource.translationContent.prepare(sceneSource.input).copy(
            requestVoiceHint = voiceTarget != null && sceneSource.translationContent.translateDialogue,
            previousDialogueContexts = previousDialogueContexts
        )
        val fallbackEnabled = storyFrame &&
            settingsRepository.storyChapterApiFallback.first() &&
            settingsRepository.translationApiReady.first()
        val dialogueLine = sceneSource.translationContent.translateDialogue
        // The unpacked-chapter warning occupies the dialogue box. Choices can still use the API.
        val warningActive = storyFrame && dialogueLine && storyApiFallbackGuard.isUnpacked
        val fallbackAttempt = fallbackEnabled && storyApiFallbackGuard.mayAttempt()
        var result = withRunnerContext(Dispatchers.IO) {
            translator.translateScene(
                input,
                voiceTarget?.hintContext,
                forceFreshTranslation = forceFreshTranslation,
                storyChapter = storyFrame,
                storyApiFallback = fallbackAttempt && !warningActive,
                storyChoiceApiFallback = fallbackAttempt
            )
        }
        if (storyFrame) {
            var warningText = handleStoryApiFallbackOutcome(sceneSource, result, fallbackEnabled)
            val packMissed = (result.chapterPack && result.dialogue == null) || result.storyFallback
            if (StoryFallbackWarningPolicy.showsInDialogueBox(
                    unpacked = storyApiFallbackGuard.isUnpacked,
                    dialogueLine = dialogueLine,
                    packMissed = packMissed,
                    fallbackEnabled = fallbackEnabled
                )
            ) {
                warningText = fallbackWarningText(R.string.story_api_fallback_warning)
                FgoLogger.debug(tag, "Story pack miss; unpacked warning drawn in the dialogue box")
            }
            if (warningText != null) result = result.copy(warning = warningResult(warningText))
        }
        return result
    }

    /**
     * The warning the overlay paints in the dialogue box in place of a translation.
     *
     * Every fallback warning uses this one surface: the dialogue render itself, never a
     * toast or a separate popup. It travels as a render-only result, so it is not trusted
     * for the scene context, is not counted as API usage, and history skips the line.
     */
    private suspend fun warningResult(message: String): TranslateResult = TranslateResult(
        translatedText = message,
        backend = "chapter-db",
        cached = false,
        targetLocale = AppLanguageManager.effectiveLanguageTag(this),
        trustedForContext = false,
        countsAsUsage = false
    )

    /**
     * Feeds one story frame to the fallback circuit breaker.
     *
     * A pack hit clears every streak. Three misses in a row switch the overlay into the
     * warning state; from then on every miss gets the warning in the dialogue box instead
     * of a translation, until a pack line resolves.
     *
     * @return the warning text this frame must draw in the dialogue box, or null.
     */
    private suspend fun handleStoryApiFallbackOutcome(
        sceneSource: SceneSource,
        result: SceneTranslateResult,
        fallbackEnabled: Boolean
    ): String? {
        // A choice-only frame skips the dialogue warning streaks, even if it used the API.
        if (!sceneSource.translationContent.translateDialogue) return null
        val hasText = !sceneSource.input.dialogue.isNullOrBlank()
        val packMissed = (result.chapterPack && result.dialogue == null && hasText) ||
            result.storyFallback
        return when {
            result.chapterPack && result.dialogue != null -> {
                if (storyApiFallbackGuard.isUnpacked) {
                    FgoLogger.info(tag, "Story pack line matched again; leaving the unpacked warning")
                }
                storyApiFallbackGuard.onPackHit()
                null
            }
            result.chapterPack && !hasText -> {
                if (!fallbackEnabled) null
                else storyApiFallbackGuard.onUnreadableText()?.let { warningMessage(it, result) }
            }
            // The pack missed a readable line and there is no API backup: the warning stays
            // on every miss until the pack answers again. Only the first miss records a
            // diagnostic event, so a long chapter does not flood the log.
            packMissed && !fallbackEnabled -> {
                val message = fallbackWarningText(R.string.story_api_fallback_no_backup_warning)
                if (storyApiFallbackGuard.onPackMissWithoutBackup()) {
                    recordFallbackWarning("story_api_fallback_no_backup", message, result)
                }
                message
            }
            packMissed -> {
                val enteredUnpacked = storyApiFallbackGuard.onPackMiss()
                if (enteredUnpacked) warnUnpackedChapter(result)
                if (!result.storyFallback) {
                    FgoLogger.debug(tag, "Story pack miss; the API fallback is off or paused")
                    null
                } else {
                    FgoLogger.debug(tag, "Story pack miss; using the API fallback")
                    val dialogue = result.dialogue
                    val choiceAuthFailure = result.choices.any { it.isAuthFailure }
                    if (dialogue == null || dialogue.isFailure || dialogue.translatedText.isBlank() || choiceAuthFailure) {
                        val failure = storyApiFallbackGuard.onFallbackFailure(
                            dialogue?.isAuthFailure == true || choiceAuthFailure
                        )
                        // The unpacked warning replaces this one on the line that enters the
                        // warning state; it is the more actionable message.
                        if (enteredUnpacked || failure == null) null else warningMessage(failure, result)
                    } else {
                        storyApiFallbackGuard.onFallbackSuccess()
                        null
                    }
                }
            }
            else -> null
        }
    }

    private fun fallbackWarningText(resId: Int): String =
        AppLanguageManager.wrap(this).getString(resId)

    private fun recordFallbackWarning(eventId: String, message: String, result: SceneTranslateResult) {
        FgoLogger.warn(tag, "Story API fallback: $eventId")
        val title = when (eventId) {
            "story_api_fallback_unpacked" -> "剧情库未包含当前章节"
            "story_api_fallback_api_failure" -> "剧情补译 API 连续失败"
            "story_api_fallback_auth" -> "剧情补译 API 凭据或额度异常"
            "story_api_fallback_unreadable" -> "剧情画面连续未识别到文字"
            else -> "剧情库回退提示"
        }
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_STORY,
            eventId = eventId,
            title = title,
            message = message,
            server = gameServer,
            apiBackend = result.dialogue?.backend.orEmpty()
        )
    }

    /** Records the moment the overlay switches to the unpacked-chapter warning. */
    private fun warnUnpackedChapter(result: SceneTranslateResult) {
        recordFallbackWarning(
            eventId = "story_api_fallback_unpacked",
            message = fallbackWarningText(R.string.story_api_fallback_warning),
            result = result
        )
    }

    /** Localizes one fallback warning and records it for the diagnostic log. */
    private fun warningMessage(
        warning: StoryApiFallbackGuard.Warning,
        result: SceneTranslateResult
    ): String {
        val (resId, eventId) = when (warning) {
            StoryApiFallbackGuard.Warning.API_FAILURE ->
                R.string.story_api_fallback_api_warning to "story_api_fallback_api_failure"
            StoryApiFallbackGuard.Warning.INVALID_CREDENTIALS ->
                R.string.story_api_fallback_auth_warning to "story_api_fallback_auth"
            StoryApiFallbackGuard.Warning.UNREADABLE_TEXT ->
                R.string.story_api_fallback_unreadable_warning to "story_api_fallback_unreadable"
        }
        val message = fallbackWarningText(resId)
        recordFallbackWarning(eventId, message, result)
        return message
    }

    private suspend fun shouldRequestVoiceHint(sceneSource: SceneSource): Boolean {
        if (!aiVoiceEnabled || !aiVoiceApiHintsEnabled) return false
        if (!SettingsRepository.readTextAvailableFor(settingsRepository.targetLanguage.first())) {
            return false
        }
        val dialogue = sceneSource.input.dialogue
            ?.trim()
            ?.takeIf { TextNormalizer.hasTranslatableContent(it) }
            ?: return false
        return voiceSpeakerForDialogue(sceneSource.input.name) != null && dialogue.isNotBlank()
    }

    private fun buildRenderInstructions(
        source: Bitmap,
        sceneSource: SceneSource,
        sceneTranslation: SceneTranslateResult
    ): List<RenderInstruction> {
        val content = sceneSource.translationContent
        val choiceRegions = sceneSource.regions.filter { it.region.region == TextRegion.CHOICE_BUTTON }
        val translatedChoicesByRegion = choiceRegions
            .zip(sceneTranslation.choices)
            .mapIndexedNotNull { index, (regionAndText, result) ->
                if (content.shouldTranslateChoice(index)) regionAndText.region to result else null
            }
            .toMap()

        return sceneSource.regions.mapNotNull { regionAndText ->
            val translatedResult = when (regionAndText.region.region) {
                TextRegion.NAME_LABEL -> if (!content.translateDialogue) null else renderableNameTranslation(
                    sourceText = regionAndText.text,
                    result = sceneTranslation.name
                )?.let { text ->
                    sceneTranslation.name?.copy(translatedText = text)
                        ?: TranslateResult(
                            translatedText = text,
                            backend = "source-name",
                            cached = true,
                            targetLocale = nameFallbackTargetLocale(sceneTranslation)
                        )
                }
                TextRegion.DIALOGUE_BOX -> sceneTranslation.warning
                    ?: sceneTranslation.dialogue.takeIf { content.translateDialogue }
                TextRegion.CHOICE_BUTTON -> translatedChoicesByRegion[regionAndText.region]
            }
                ?: return@mapNotNull null
            val translatedText = translatedResult.translatedText
                .trim()
                .let { text ->
                    if (regionAndText.region.region == TextRegion.DIALOGUE_BOX) {
                        DialogueRenderTextPolicy.prepare(
                            sourceText = regionAndText.text,
                            translatedText = text,
                            sourceLineBounds = regionAndText.dialogueRenderLineBounds
                        )
                    } else {
                        text
                    }
                }
                .takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val showOriginalForRegion = showOriginalGameText &&
                regionAndText.region.region in setOf(TextRegion.DIALOGUE_BOX, TextRegion.CHOICE_BUTTON)
            // A chapter row stores the line exactly as the game draws it, so bilingual
            // display, history and the scene context use it instead of the OCR reading.
            val storedSource = translatedResult.sourceText?.takeIf { it.isNotBlank() }
            RenderInstruction(
                region = regionAndText.region,
                translatedText = translatedText,
                sourceText = storedSource ?: regionAndText.text,
                textColor = renderTextColorForRegion(source, regionAndText.region),
                wideTextSpacing = shouldUseWideRenderSpacing(
                    sourceText = regionAndText.text,
                    region = regionAndText.region.region
                ),
                targetLocale = translatedResult.targetLocale,
                showOriginalText = showOriginalForRegion,
                emphasisRanges = EmphasisText.remap(translatedResult.translatedText, translatedText, translatedResult.emphasisRanges),
                // Only the dialogue box follows the pack's line size; the name
                // plate, choices, and every other region keep their own size.
                dialogueSize = if (regionAndText.region.region == TextRegion.DIALOGUE_BOX) {
                    sceneTranslation.dialogueSize
                } else {
                    DialogueSize.NORMAL
                }
            )
        }
    }

    private fun logSceneTranslationDebug(
        mode: ProcessingMode,
        sceneSource: SceneSource,
        sceneTranslation: SceneTranslateResult,
        instructions: List<RenderInstruction>
    ) {
        logTranslationDebugText(
            "Scene OCR source [$mode]",
            buildList {
                sceneSource.input.name?.takeIf { it.isNotBlank() }?.let { add("name=${debugQuote(it)}") }
                sceneSource.input.dialogue?.takeIf { it.isNotBlank() }?.let { add("dialogue=${debugQuote(it)}") }
                sceneSource.input.choices.forEachIndexed { index, choice ->
                    if (choice.isNotBlank()) add("choice[$index]=${debugQuote(choice)}")
                }
            }.joinToString("; ")
        )
        logTranslationDebugText(
            "Scene translated [$mode]",
            buildList {
                sceneTranslation.name?.let { add("name=${debugResult(it)}") }
                sceneTranslation.warning?.let { add("warning=${debugQuote(it.translatedText)}") }
                sceneTranslation.dialogue?.let { add("dialogue=${debugResult(it)}") }
                sceneTranslation.choices.forEachIndexed { index, result ->
                    if (result.translatedText.isNotBlank()) add("choice[$index]=${debugResult(result)}")
                }
            }.joinToString("; ")
        )
        logTranslationDebugText(
            "Scene render text [$mode]",
            instructions.joinToString("; ") { instruction ->
                "${instruction.region.region}=${debugQuote(instruction.translatedText)} (${instruction.targetLocale})"
            }
        )
        val sourceEmphasis = sceneSource.input.dialogueEmphasisRanges.size +
            sceneSource.input.choiceEmphasisRanges.sumOf { it.size }
        val translatedEmphasis = sceneTranslation.dialogue?.emphasisRanges.orEmpty().size +
            sceneTranslation.choices.sumOf { it.emphasisRanges.size }
        if (sourceEmphasis > 0 || translatedEmphasis > 0) {
            FgoLogger.debug(tag, "Scene emphasis [$mode]: sourceRanges=$sourceEmphasis, " +
                "translatedRanges=$translatedEmphasis, renderRanges=${instructions.sumOf { it.emphasisRanges.size }}")
        }
    }

    private fun debugResult(result: TranslateResult): String {
        return "${debugQuote(result.translatedText)} " +
            "(${result.backend}, cached=${result.cached}, context=${result.trustedForContext}, ${result.targetLocale})"
    }

    private fun debugQuote(text: String): String {
        return "\"${text.replace("\r", "\\r").replace("\n", "\\n")}\""
    }

    private fun logTranslationDebugText(label: String, text: String) {
        val cleaned = text.ifBlank { "<blank>" }
        val chunks = cleaned.chunked(LOG_TEXT_CHUNK_SIZE)
        if (chunks.size <= 1) {
            FgoLogger.info(tag, "$label: $cleaned")
            return
        }
        chunks.forEachIndexed { index, chunk ->
            FgoLogger.info(tag, "$label [${index + 1}/${chunks.size}]: $chunk")
        }
    }

    private fun missingRequiredRenderReason(
        sceneSource: SceneSource,
        instructions: List<RenderInstruction>,
        translation: SceneTranslateResult
    ): String? {
        // The chapter pack paints only what it recognised. A miss there is the normal
        // outcome (the game's own text stays), so it is not an incomplete render: no
        // retry, no failure feedback and no warning notice.
        if (translation.chapterPack) return null
        // A dialogue fallback can carry independently resolved Story Library choices.
        if (translation.storyFallback && instructions.any { it.region.region == TextRegion.CHOICE_BUTTON }) return null
        val content = sceneSource.translationContent
        val renderedHasDialogue = instructions.any {
            it.region.region == TextRegion.DIALOGUE_BOX && it.translatedText.isNotBlank()
        }
        if (content.translateDialogue && !renderedHasDialogue) {
            return "dialogue translation missing"
        }
        if (translation.storyFallback) return null

        val requiredChoices = sceneSource.regions
            .filter { it.region.region == TextRegion.CHOICE_BUTTON }
            .filterIndexed { index, _ -> content.shouldTranslateChoice(index) }
        if (requiredChoices.isEmpty()) return null

        val renderedChoices = instructions.filter {
            it.region.region == TextRegion.CHOICE_BUTTON && it.translatedText.isNotBlank()
        }.map { it.region }.toSet()
        val renderedChoiceCount = requiredChoices.count { it.region in renderedChoices }
        if (renderedChoiceCount < requiredChoices.size) {
            return "choice translation missing ($renderedChoiceCount/${requiredChoices.size})"
        }
        return null
    }

    private fun sceneHasRequiredTranslation(sceneSource: SceneSource): Boolean {
        return sceneSource.translationContent.hasWork
    }

    private fun renderableNameTranslation(sourceText: String, result: TranslateResult?): String? {
        return result?.translatedText?.trim()?.takeIf { it.isNotBlank() }
            ?: sourceText.trim().takeIf { it.isNotBlank() }
    }

    private fun nameFallbackTargetLocale(sceneTranslation: SceneTranslateResult): String {
        return sceneTranslation.name?.targetLocale
            ?: sceneTranslation.dialogue?.targetLocale
            ?: sceneTranslation.choices.firstOrNull { it.targetLocale.isNotBlank() }?.targetLocale
            ?: SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    }

    private fun Char.isJapaneseTextChar(): Boolean {
        return this in '\u3040'..'\u30ff' ||
                this in '\u3400'..'\u4dbf' ||
                this in '\u4e00'..'\u9fff' ||
                this == '\u3005'
    }

    /**
     * Source text of one recognised region.
     *
     * Choices use the same ruby formatting as dialogue: a choice has at most two lines, an optional
     * small ruby line above the normal choice line, both read left to right. The formatter removes
     * ruby noise, matches the small line to the line below it and writes it back as 〈...〉 markup, so
     * the translator receives 南瓜狼〈ブキンウルフ〉 instead of a stray reading line. Two equally sized
     * lines are not ruby and are passed through unchanged.
     */
    private fun sourceTextFor(region: ClassifiedRegion, source: Bitmap? = null): String =
        regionSourceTextFor(region, source)?.text.orEmpty()

    private fun regionSourceTextFor(
        region: ClassifiedRegion,
        source: Bitmap? = null,
        needVoiceText: Boolean = false
    ): RegionSourceText? {
        val dialogueSource = when (region.region) {
            TextRegion.DIALOGUE_BOX,
            TextRegion.CHOICE_BUTTON -> if (isEnglishServer()) {
                plainDialogueSourceText(region.lines)
            } else {
                dialogueSourceTextFor(
                    lines = region.lines,
                    rubyDetectionMode = RubyDetectionMode.STRICT,
                    needVoiceText = needVoiceText,
                    sourceBitmap = source,
                    scope = textInkScope(region.region),
                    useDialogueRubyLayout = region.region == TextRegion.DIALOGUE_BOX || region.region == TextRegion.CHOICE_BUTTON
                )
            }
            TextRegion.NAME_LABEL -> null
        }
        val rawText = when (region.region) {
            TextRegion.DIALOGUE_BOX,
            TextRegion.CHOICE_BUTTON -> dialogueSource?.translationText.orEmpty()
            TextRegion.NAME_LABEL -> nameLabelSourceText(region.lines)
        }
        // Keep the full OCR source for rendering, history and scene identity. Ruby filtering is
        // applied only to a request copy in translateSceneSource(), never to recognised regions.
        val sourceText = rawText
        if (sourceText.isBlank()) return null
        val voiceText = if (needVoiceText && region.region == TextRegion.DIALOGUE_BOX) {
            dialogueSource?.voiceText.orEmpty()
        } else {
            ""
        }
        return RegionSourceText(
            region = region,
            text = sourceText,
            voiceText = voiceText,
            emphasisRanges = if (region.region == TextRegion.NAME_LABEL) emptyList() else
                EmphasisSourceMapper.map(sourceText, region.lines.filterNot { it.isDialogueRuby }.map {
                    EmphasisSourceMapper.Line(it.text, it.emphasisRanges)
                }),
            dialogueRenderLineBounds = if (region.region == TextRegion.DIALOGUE_BOX) {
                dialogueSource?.mainLineBounds.orEmpty()
            } else {
                emptyList()
            }
        )
    }

    /** Speaker name text: the OCR lines of the already narrowed name region, left to right. */
    private fun nameLabelSourceText(lines: List<OcrTextLine>): String {
        val sourceLines = if (isEnglishServer()) lines else cleanRubyNoiseLines(lines)
        return sourceLines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ it.boundingBox.left }, { it.boundingBox.top }))
            .joinToString("") { it.text.trim() }
            .trim()
    }

    /** English servers keep the OCR rows as-is: no ruby or CJK-specific cleanup. */
    private fun plainDialogueSourceText(lines: List<OcrTextLine>): DialogueSourceText {
        val sorted = lines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
        val text = sorted.joinToString("\n") { it.text.trim() }.trim()
        return DialogueSourceText(
            translationText = text,
            voiceText = text,
            mainLineBounds = sorted.toDialogueRenderLineBounds()
        )
    }

    /** Cyan first; a confidently bounded blue upper interior can rescue a missing cyan line. */
    private fun detectNamePlate(source: Bitmap, region: Rect): Rect? {
        val scan = Rect(region)
        if (!scan.intersect(0, 0, source.width, source.height)) return null
        if (scan.width() <= 1 || scan.height() <= 1) return null
        var method = "cyan"
        val right = CyanNameLineDetector.rightEdge(
            pixelAt = source::getPixel,
            imageWidth = source.width,
            imageHeight = source.height,
            left = scan.left,
            top = scan.top,
            right = scan.right,
            bottom = scan.bottom
        ) ?: run {
            method = "blue-background"
            val bandTop = (scan.top + BlueNamePlateDetector.bandTopOffset(scan.height()))
                .coerceAtLeast(0)
            val bandBottom = (scan.top + BlueNamePlateDetector.bandBottomOffset(scan.height()))
                .coerceAtMost(source.height)
            val bandHeight = bandBottom - bandTop
            if (bandHeight <= 0) return@run null
            val pixels = IntArray(scan.width() * bandHeight)
            source.getPixels(pixels, 0, scan.width(), scan.left, bandTop, scan.width(), bandHeight)
            BlueNamePlateDetector.rightEdge(
                pixels = pixels,
                width = scan.width(),
                bandHeight = bandHeight,
                nameHeight = scan.height(),
                nameTopInBand = scan.top - bandTop
            )?.let { scan.left + it }
        }
        if (right == null) {
            FgoLogger.debug(tag, "Name plate not measured by cyan or blue-background; skipping name OCR")
            return null
        }
        return Rect(scan.left, scan.top, right, scan.bottom).also {
            FgoLogger.debug(tag, "Name plate measured: method=$method right=$right rect=${it.flattenToString()}")
        }
    }

    /** Keep OCR boxes intact; only a separately measured glyph box may size the name cover. */
    private fun measureNameTextBounds(source: Bitmap, lines: List<OcrTextLine>, plate: Rect): Rect? {
        if (lines.isEmpty()) return null
        var combined: Rect? = null
        for (line in lines) {
            val raw = line.boundingBox
            val ink = measureNameGlyphBounds(source, raw, line.text) ?: return null
            if (ink.glyphPixels < NAME_INK_MIN_GLYPH_PIXELS ||
                ink.bounds.right >= plate.right - NAME_PLATE_CLIP_WARNING_MARGIN_PX
            ) {
                FgoLogger.warn(tag, "Name ink measurement uncertain: raw=${raw.flattenToString()}, " +
                    "ink=${ink.bounds.flattenToString()}, plateRight=${plate.right}")
                return null
            }
            val tight = Rect(
                (ink.bounds.left - NAME_INK_PADDING).coerceAtLeast(raw.left),
                (ink.bounds.top - NAME_INK_PADDING).coerceAtLeast(raw.top),
                (ink.bounds.right + NAME_INK_PADDING).coerceAtMost(raw.right),
                (ink.bounds.bottom + NAME_INK_PADDING).coerceAtMost(raw.bottom)
            )
            FgoLogger.debug(tag, "Name ink box: raw=${raw.flattenToString()} -> " +
                "tight=${tight.flattenToString()} (${ink.glyphPixels} glyph px)")
            if (combined == null) combined = tight else combined.union(tight)
        }
        return combined
    }

    private data class NameInkBounds(
        val bounds: Rect,
        val glyphPixels: Int
    )

    /** Follow only the colour of the first name characters, not colourful artwork farther right. */
    private fun measureNameGlyphBounds(source: Bitmap, box: Rect, text: String): NameInkBounds? {
        val bounds = Rect(box)
        if (!bounds.intersect(0, 0, source.width, source.height) || bounds.width() <= 0 || bounds.height() <= 0) return null
        val width = bounds.width()
        val height = bounds.height()
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, bounds.left, bounds.top, width, height)

        val anchorRight = minOf(width, maxOf(90, (height * 1.6f).toInt()))
        val votes = IntArray(NameInkColor.entries.size)
        for (y in 0 until height step 2) {
            for (x in 0 until anchorRight step 2) {
                nameGlyphColor(pixels, width, height, x, y)?.let { votes[it.ordinal]++ }
            }
        }
        val color = NameInkColor.entries.maxByOrNull { votes[it.ordinal] } ?: return null
        val runnerUp = votes.indices.filter { it != color.ordinal }.maxOfOrNull { votes[it] } ?: 0
        if (votes[color.ordinal] < NAME_INK_MIN_GLYPH_PIXELS / 2 ||
            votes[color.ordinal] < runnerUp * NAME_COLOR_MIN_WINNER_RATIO
        ) return null

        var left = -1
        var right = -1
        var top = -1
        var bottom = -1
        var glyphPixels = 0
        // Ordinary names remain strict so similarly coloured artwork cannot enlarge the cover.
        // Middle-dot and parenthesized names contain deliberate visual gaps between name groups.
        // Allow those gaps without falling back to the full cyan width; the scan must still find
        // matching glyph-colour pixels.
        val hasSeparatedGroup = text.any { char ->
            char.isWhitespace() ||
                char in "・･·•" ||
                char in "()（）[]［］{}｛｝【】〈〉《》「」『』"
        }
        val maxCharacterGap = maxOf(
            32,
            (height * if (hasSeparatedGroup) {
                NAME_INK_GROUP_GAP_HEIGHT_RATIO
            } else {
                0.45f
            }).toInt()
        )
        for (x in 0 until width) {
            var columnPixels = 0
            var columnTop = -1
            var columnBottom = -1
            for (y in 0 until height step 2) {
                if (nameGlyphColor(pixels, width, height, x, y) != color) continue
                columnPixels++
                if (columnTop < 0) columnTop = y
                columnBottom = y
            }
            if (columnPixels == 0) continue
            if (right >= 0 && x - right > maxCharacterGap) break
            if (left < 0 && x > height) return null
            if (left < 0) left = x
            right = x
            glyphPixels += columnPixels
            if (top < 0 || columnTop < top) top = columnTop
            if (columnBottom > bottom) bottom = columnBottom
        }
        if (left < 0 || top < 0 || right < left || bottom < top) return null
        return NameInkBounds(
            bounds = Rect(
                bounds.left + left,
                bounds.top + top,
                bounds.left + right + 1,
                bounds.top + bottom + 1
            ),
            glyphPixels = glyphPixels
        )
    }

    /** A bright text-coloured stroke has at least two darker neighbours. */
    private fun nameGlyphColor(
        pixels: IntArray,
        width: Int,
        height: Int,
        x: Int,
        y: Int
    ): NameInkColor? {
        val pixel = pixels[y * width + x]
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val brightest = maxOf(r, g, b)
        val color = classifyNameInkColor(r, g, b) ?: return null

        val dropThreshold = brightest - NAME_INK_NEIGHBOUR_DROP
        var darkerNeighbours = 0
        for (dy in -2..2 step 2) {
            for (dx in -2..2 step 2) {
                if (dx == 0 && dy == 0) continue
                val nx = x + dx
                val ny = y + dy
                if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue
                val neighbour = pixels[ny * width + nx]
                val neighbourBrightest = maxOf(
                    (neighbour shr 16) and 0xFF,
                    (neighbour shr 8) and 0xFF,
                    neighbour and 0xFF
                )
                if (neighbourBrightest < dropThreshold) {
                    darkerNeighbours++
                    if (darkerNeighbours >= 2) return color
                }
            }
        }
        return null
    }

    /**
     * OCR boxes can follow art inside the crop. Log edge contact; the separate ink measurement
     * decides whether there is enough evidence to render a name cover.
     */
    private fun warnIfNameClipped(lines: List<OcrTextLine>, ocrRegion: Rect, plate: Rect?) {
        if (plate == null || lines.isEmpty()) return
        val right = lines.maxOfOrNull { it.boundingBox.right } ?: return
        if (right < ocrRegion.right - NAME_PLATE_CLIP_WARNING_MARGIN_PX) return
        FgoLogger.warn(
            tag,
            "Name OCR may be clipped by the plate boundary: lineRight=$right, " +
                "region=${ocrRegion.flattenToString()}, plate=${plate.flattenToString()}"
        )
    }

    /**
     * Height reference for ruby detection: the *main* dialogue lines, not the upper median.
     *
     * A reading is ~0.40x the main-line height, and ruby lines can outnumber main lines in one
     * dialogue box (e.g. 2 ruby + 1 main). The old `heights[size / 2]` reference landed on a ruby
     * box in exactly those frames, so the threshold rejected every reading and they were
     * translated as normal dialogue. The 75th percentile lands on a main line as long as main
     * lines are at least a quarter of the boxes.
     */
    private fun rubyHeightReference(lines: List<OcrTextLine>): Int {
        if (lines.isEmpty()) return 0
        val heights = lines.map { it.boundingBox.height().coerceAtLeast(1) }.sorted()
        val index = (heights.size * 3 / 4).coerceIn(0, heights.lastIndex)
        return heights[index]
    }

    private fun dialogueSourceTextFor(
        lines: List<OcrTextLine>,
        rubyDetectionMode: RubyDetectionMode,
        needVoiceText: Boolean = true,
        sourceBitmap: Bitmap? = null,
        scope: FgoStoryTextPalette.Scope = FgoStoryTextPalette.Scope.STORY,
        useDialogueRubyLayout: Boolean = false
    ): DialogueSourceText {
        if (useDialogueRubyLayout && lines.any { it.dialogueRow != null }) {
            // Fixed dialogue already owns its two slots. Never promote ruby to a main row or
            // rejoin independent groups, and never fall back to a different row.
            val mains = lines.filter { !it.isDialogueRuby && it.text.isNotBlank() }
                .sortedWith(compareBy({ it.dialogueRow }, { it.boundingBox.left }))
            val rubies = lines.filter { it.isDialogueRuby && it.text.isNotBlank() }
            val formatted = (1..2).mapNotNull { row ->
                val rowMains = mains.filter { it.dialogueRow == row }
                val rowRubies = rubies.filter { it.dialogueRow == row }.sortedBy { it.boundingBox.left }
                if (rowMains.isEmpty()) {
                    // Preserve a recognized reading when its base was not recognized; do not
                    // attach it to another row or pretend it is ordinary main text.
                    rowRubies.takeIf { it.isNotEmpty() }?.joinToString("") { "〈${compactRubyText(it.text)}〉" }
                } else rowMains.joinToString("") { main ->
                    val owned = rowRubies.filter { ruby ->
                        rowMains.maxWithOrNull(compareBy<OcrTextLine> {
                            horizontalOverlap(it.boundingBox, ruby.boundingBox)
                        }.thenBy { -kotlin.math.abs(it.boundingBox.centerX() - ruby.boundingBox.centerX()) }) == main
                    }
                    insertRubyAnnotations(main.text, main.boundingBox, owned, true, sourceBitmap, scope,
                        main.characterPositions)
                }
            }.joinToString("\n")
            FgoLogger.debug(tag, "Ruby formatted source (fixed): ruby=${rubies.size}, mains=${mains.size}, $formatted")
            return DialogueSourceText(formatted,
                if (needVoiceText) mains.joinToString("\n") { it.text } else "",
                mains.toDialogueRenderLineBounds())
        }
        // Dialogue OCR already runs in its own crop. A punctuation-only row such as `……。`
        // is therefore real dialogue, not name ruby, and must survive the ruby-noise filter.
        val dialogueHeightReference = if (useDialogueRubyLayout) {
            DialogueRubyLayout.heightReference(
                lines.filter { line -> line.text.any { it.isLetterOrDigit() } }
                    .map { it.toRubyLayoutBox() }
            ).takeIf { it > 0 }
        } else {
            null
        }
        val cleanedLines = cleanRubyNoiseLines(
            lines,
            preserveLongPauses = true,
            heightReferenceOverride = dialogueHeightReference
        )
        if (cleanedLines.size < 2) {
            val text = cleanedLines.joinToString("\n") { it.text }.trim()
            return DialogueSourceText(
                translationText = text,
                voiceText = text,
                mainLineBounds = cleanedLines.toDialogueRenderLineBounds()
            )
        }

        val sorted = cleanedLines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
        if (sorted.size < 2) {
            val text = sorted.joinToString("\n") { it.text }.trim()
            return DialogueSourceText(
                translationText = text,
                voiceText = text,
                mainLineBounds = sorted.toDialogueRenderLineBounds()
            )
        }

        val heightReference = dialogueHeightReference ?: rubyHeightReference(sorted)
        val rubySizedLines = sorted.filter { line -> isRubySizedLine(line, heightReference) }
        val potentialMainCandidates = sorted.filterNot { it in rubySizedLines }
        if (potentialMainCandidates.isEmpty()) {
            val text = sorted.joinToString("\n") { it.text }.trim()
            return DialogueSourceText(
                translationText = text,
                voiceText = text,
                mainLineBounds = sorted.toDialogueRenderLineBounds()
            )
        }
        val rubyCandidates = rubySizedLines.filter { line ->
            isLikelyRubyContent(line, rubyDetectionMode) &&
                potentialMainCandidates.any { main -> isPlausibleRubyAboveMain(line, main, heightReference) }
        }
        val rubyCandidateSet = rubyCandidates.toSet()
        val mainCandidates = sorted.filterNot { it in rubyCandidateSet }.toMutableList()
        if (mainCandidates.isEmpty()) {
            val text = sorted.joinToString("\n") { it.text }.trim()
            return DialogueSourceText(
                translationText = text,
                voiceText = text,
                mainLineBounds = sorted.toDialogueRenderLineBounds()
            )
        }
        val mergedRubyCandidates = mergeRubyFragments(rubyCandidates, heightReference, useDialogueRubyLayout,
            preserveRecoveredGroups = scope == FgoStoryTextPalette.Scope.CHOICE)
        if (mergedRubyCandidates.size != rubyCandidates.size) {
            FgoLogger.debug(
                tag,
                "Ruby fragments merged: ${rubyCandidates.size} -> ${mergedRubyCandidates.size}"
            )
        }
        FgoLogger.debug(
            tag,
            "Ruby candidates: sized=${rubySizedLines.size}, accepted=${rubyCandidates.size}, mains=${mainCandidates.size}"
        )

        val rubyByMain = mutableMapOf<OcrTextLine, MutableList<OcrTextLine>>()
        for (ruby in mergedRubyCandidates) {
            val main = findMainForRuby(ruby, mainCandidates, heightReference)
            if (main != null) {
                rubyByMain.getOrPut(main) { mutableListOf() }.add(ruby)
            }
        }
        // Ruby is never dropped: after strict matching, a relaxed nearest-main match keeps every
        // merged reading in the output even when OCR boxes are slightly offset.
        val rubyLines = rubyByMain.values.flatten().toSet()
        FgoLogger.debug(
            tag,
            "Ruby detection (${rubyDetectionMode.name.lowercase()}): ref=${heightReference}px, " +
                "ruby=${rubyLines.size}/${mergedRubyCandidates.size} (raw=${rubyCandidates.size}), lines=${sorted.size}, " +
                "boxes=${sorted.joinToString(",") { "${it.boundingBox.height()}@${it.boundingBox.top}" }}"
        )

        // The voice reading text (ruby lines removed) is only built when a voice feature asks for
        // it; the fallbacks below replace a blank value with the main text.
        val voiceText = if (needVoiceText) {
            voiceDialogueLines(
                sorted = mainCandidates + mergedRubyCandidates,
                rubyLines = rubyLines,
                heightReference = heightReference
            ).joinToString("\n") { it.text.trim() }.trim()
        } else {
            ""
        }
        if (rubyLines.isEmpty()) {
            val text = sorted.joinToString("\n") { it.text }.trim()
            return DialogueSourceText(
                translationText = text,
                voiceText = voiceText.ifBlank { text },
                mainLineBounds = sorted.toDialogueRenderLineBounds()
            )
        }

        val mainLines = mainCandidates
        if (mainLines.isEmpty()) {
            val text = sorted.joinToString("\n") { it.text }.trim()
            return DialogueSourceText(
                translationText = text,
                voiceText = voiceText.ifBlank { text },
                mainLineBounds = sorted.toDialogueRenderLineBounds()
            )
        }

        val formatted = mainLines
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
            .joinToString("\n") { main ->
                val rubies = rubyByMain[main]
                    ?.sortedBy { it.boundingBox.left }
                    .orEmpty()
                if (rubies.isEmpty()) {
                    main.text
                } else {
                    insertRubyAnnotations(
                        mainText = main.text,
                        mainBounds = main.boundingBox,
                        rubies = rubies,
                        useJapaneseRubyMarkup = true,
                        sourceBitmap = sourceBitmap,
                        scope = scope
                    )
                }
            }
            .trim()
        val rawText = mainCandidates.joinToString("\n") { it.text.trim() }.trim()
        if (formatted.isNotBlank() && formatted != rawText) {
            FgoLogger.debug(tag, "Ruby formatted source (${rubyDetectionMode.name.lowercase()}): $formatted")
        }
        return DialogueSourceText(
            translationText = formatted,
            voiceText = voiceText.ifBlank { rawText.ifBlank { formatted } },
            mainLineBounds = mainLines.toDialogueRenderLineBounds()
        )
    }

    private fun List<OcrTextLine>.toDialogueRenderLineBounds(): List<DialogueRenderTextPolicy.LineBounds> =
        map { line ->
            DialogueRenderTextPolicy.LineBounds(
                top = line.boundingBox.top,
                bottom = line.boundingBox.bottom
            )
        }

    private fun voiceDialogueLines(
        sorted: List<OcrTextLine>,
        rubyLines: Set<OcrTextLine>,
        heightReference: Int
    ): List<OcrTextLine> {
        val geometryRubyLines = sorted.filter { line ->
            line !in rubyLines &&
                isRubyDotNoiseSized(line, heightReference) &&
                sorted.any { main ->
                    main != line &&
                        main !in rubyLines &&
                        isLikelyRubyAboveMain(line, main, heightReference)
                }
        }.toSet()
        val mainLines = sorted.filterNot { it in rubyLines || it in geometryRubyLines }
        val candidates = mainLines
            .ifEmpty { sorted.filterNot { it in rubyLines } }
            .ifEmpty { sorted }
        return limitVoiceDialogueLines(candidates)
    }

    private fun limitVoiceDialogueLines(lines: List<OcrTextLine>): List<OcrTextLine> {
        val sorted = lines.sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
        if (sorted.size <= 2) return sorted

        val maxHeight = sorted.maxOf { it.boundingBox.height().coerceAtLeast(1) }
        val fullSizeLines = sorted.filter { line ->
            line.boundingBox.height().coerceAtLeast(1) >= maxHeight * 0.8f
        }
        val candidates = fullSizeLines.ifEmpty { sorted }
        return candidates
            .sortedWith(
                compareByDescending<OcrTextLine> { it.boundingBox.height().coerceAtLeast(1) }
                    .thenBy { it.boundingBox.top }
                    .thenBy { it.boundingBox.left }
            )
            .take(2)
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
    }

    private fun cleanRubyNoiseLines(
        lines: List<OcrTextLine>,
        preserveLongPauses: Boolean = false,
        heightReferenceOverride: Int? = null
    ): List<OcrTextLine> {
        val sorted = lines
            .filter { it.text.isNotBlank() }
            .sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left }))
        if (sorted.size < 2) {
            return sorted.filterNot {
                isRubyDotNoiseLine(it) &&
                    !(preserveLongPauses && TextNormalizer.isPunctuationOnlyDialogue(it.text))
            }
        }

        val heightReference = heightReferenceOverride ?: rubyHeightReference(sorted)
        val meaningfulLines = sorted.filterNot { isRubyDotNoiseLine(it) }
        if (meaningfulLines.isEmpty()) {
            return if (preserveLongPauses) {
                sorted.filter { TextNormalizer.isPunctuationOnlyDialogue(it.text) }
            } else {
                emptyList()
            }
        }

        val noiseLines = sorted.filter { line ->
            isRubyDotNoiseLine(line) &&
                !(preserveLongPauses && FgoDialogueSymbols.containsLongPause(line.text)) &&
                isRubyDotNoiseSized(line, heightReference) &&
                meaningfulLines.any { main ->
                    isLikelyRubyAboveMain(line, main, heightReference)
                }
        }.toSet()

        return sorted.filterNot { it in noiseLines }
    }

    private fun isRubyDotNoiseLine(line: OcrTextLine): Boolean {
        val text = line.text.trim()
        if (text.isBlank()) return false
        if (text.any { it in '\u3040'..'\u30ff' || it in '\u4e00'..'\u9fff' || it.isLetterOrDigit() }) {
            return false
        }
        val dotLikeCount = text.count { it.isRubyDotNoiseChar() }
        return dotLikeCount > 0 && text.all { it.isRubyDotNoiseChar() || it.isWhitespace() }
    }

    private fun isRubyDotNoiseSized(line: OcrTextLine, heightReference: Int): Boolean {
        val height = line.boundingBox.height().coerceAtLeast(1)
        return height <= heightReference * RUBY_HEIGHT_RATIO
    }

    private fun isPlausibleRubyAboveMain(
        ruby: OcrTextLine,
        main: OcrTextLine,
        heightReference: Int
    ): Boolean {
        if (main.boundingBox.top < ruby.boundingBox.bottom - RUBY_PAIR_OVERLAP_TOLERANCE_PX) {
            return false
        }
        if (main.boundingBox.top - ruby.boundingBox.bottom >
            (heightReference * RUBY_PAIR_GAP_MAX_RATIO_RELAXED).toInt()
        ) {
            return false
        }
        val minWidth = minOf(
            ruby.boundingBox.width(),
            main.boundingBox.width()
        ).coerceAtLeast(1)
        return horizontalOverlap(ruby.boundingBox, main.boundingBox) >= minWidth / 5 ||
            ruby.boundingBox.centerX() in main.boundingBox.left..main.boundingBox.right
    }

    private fun isLikelyRubyAboveMain(
        ruby: OcrTextLine,
        main: OcrTextLine,
        heightReference: Int
    ): Boolean {
        if (main.boundingBox.top < ruby.boundingBox.bottom - RUBY_PAIR_OVERLAP_TOLERANCE_PX) {
            return false
        }
        if (main.boundingBox.top - ruby.boundingBox.bottom >
            (heightReference * RUBY_PAIR_GAP_MAX_RATIO).toInt()
        ) {
            return false
        }
        return horizontalOverlap(ruby.boundingBox, main.boundingBox) >= ruby.boundingBox.width() / 4 ||
                ruby.boundingBox.centerX() in main.boundingBox.left..main.boundingBox.right
    }

    private fun Char.isRubyDotNoiseChar(): Boolean {
        return this in setOf(
            '.', ',', ':', ';', '-', '_', '~',
            '・', '･', '…', '‥', '·', '•', '。', '、',
            '︙', '⋯', '—', '–', '─', '━'
        )
    }

    private data class BaseSpan(
        val insertionIndex: Int,
        val bounds: Rect
    )

    private fun findMainForRuby(
        ruby: OcrTextLine,
        mainCandidates: List<OcrTextLine>,
        heightReference: Int
    ): OcrTextLine? {
        if (mainCandidates.isEmpty()) return null
        val strict = mainCandidates
            .filter { isLikelyRubyAboveMain(ruby, it, heightReference) }
            .minWithOrNull(
                compareByDescending<OcrTextLine> {
                    horizontalOverlap(ruby.boundingBox, it.boundingBox)
                }
                    .thenBy {
                        kotlin.math.abs(it.boundingBox.centerX() - ruby.boundingBox.centerX())
                    }
                    .thenBy {
                        kotlin.math.abs(it.boundingBox.top - ruby.boundingBox.bottom)
                    }
            )
        if (strict != null) return strict

        val overlapTolerance = RUBY_PAIR_OVERLAP_TOLERANCE_PX
        return mainCandidates.minWithOrNull(
            compareBy<OcrTextLine> {
                if (it.boundingBox.top >= ruby.boundingBox.bottom - overlapTolerance) 0 else 1
            }
                .thenBy {
                    kotlin.math.abs(it.boundingBox.centerX() - ruby.boundingBox.centerX())
                }
                .thenBy {
                    kotlin.math.abs(it.boundingBox.top - ruby.boundingBox.bottom)
                }
        )
    }

    private fun mergeRubyFragments(
        rubies: List<OcrTextLine>,
        heightReference: Int,
        useDialogueRubyLayout: Boolean = false,
        preserveRecoveredGroups: Boolean = false
    ): List<OcrTextLine> {
        if (rubies.size < 2) return rubies
        val rows = if (useDialogueRubyLayout) {
            DialogueRubyLayout.orderedRows(rubies.map { it.toRubyLayoutBox() }, heightReference)
                .map { row -> row.map(rubies::get) }
        } else {
            listOf(rubies.sortedWith(compareBy({ it.boundingBox.top }, { it.boundingBox.left })))
        }
        return rows.flatMap { row ->
            val merged = mutableListOf<OcrTextLine>()
            for (ruby in row) {
                val previous = merged.lastOrNull()
                if (previous != null &&
                    !(preserveRecoveredGroups && (previous.isRecoveredRubyGroup || ruby.isRecoveredRubyGroup)) &&
                    canMergeRubyFragments(previous, ruby, heightReference)) {
                    merged[merged.lastIndex] = mergeRubyLines(previous, ruby)
                } else {
                    merged += ruby
                }
            }
            merged
        }
    }

    private fun OcrTextLine.toRubyLayoutBox() = DialogueRubyLayout.Box(
        boundingBox.left, boundingBox.top, boundingBox.right, boundingBox.bottom
    )

    private fun canMergeRubyFragments(
        first: OcrTextLine,
        second: OcrTextLine,
        heightReference: Int
    ): Boolean {
        val mergedText = compactRubyText(first.text) + compactRubyText(second.text)
        if (mergedText.length !in 1..RUBY_MAX_CHARS) return false
        val verticalDelta = kotlin.math.abs(first.boundingBox.centerY() - second.boundingBox.centerY())
        val maxVerticalDelta = maxOf(4, (heightReference * 0.35f).toInt())
        if (verticalDelta > maxVerticalDelta) return false
        val gap = second.boundingBox.left - first.boundingBox.right
        val maxGap = maxOf(
            8,
            (heightReference * 0.75f).toInt(),
            (minOf(first.boundingBox.height(), second.boundingBox.height()) * 1.5f).toInt()
        )
        return gap in -maxGap..maxGap
    }

    private fun mergeRubyLines(first: OcrTextLine, second: OcrTextLine): OcrTextLine {
        val bounds = Rect(first.boundingBox).apply { union(second.boundingBox) }
        return OcrTextLine(
            text = compactRubyText(first.text) + compactRubyText(second.text),
            boundingBox = bounds,
            confidence = minOf(first.confidence, second.confidence)
        )
    }

    private fun compactRubyText(text: String): String = text.filterNot { it.isWhitespace() }

    private fun buildBaseSpans(
        source: Bitmap,
        mainText: String,
        mainBounds: Rect,
        scope: FgoStoryTextPalette.Scope
    ): List<BaseSpan> {
        if (mainText.isBlank() || mainBounds.width() <= 1 || mainBounds.height() <= 1) return emptyList()
        val bounds = Rect(mainBounds)
        if (!bounds.intersect(0, 0, source.width, source.height) || bounds.width() <= 1 || bounds.height() <= 1) return emptyList()

        val width = bounds.width()
        val height = bounds.height()
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, bounds.left, bounds.top, width, height)
        val columnCounts = IntArray(width)
        for (x in 0 until width) {
            var count = 0
            var index = x
            while (index < pixels.size) {
                if (isLikelyTextPixel(pixels[index], scope)) count++
                index += width
            }
            columnCounts[x] = count
        }
        val maxCount = columnCounts.maxOrNull() ?: 0
        if (maxCount <= 0) return emptyList()

        val threshold = maxOf(1, (maxCount * 0.15f).toInt())
        val rawRuns = mutableListOf<IntRange>()
        var runStart = -1
        for (x in columnCounts.indices) {
            if (columnCounts[x] >= threshold) {
                if (runStart < 0) runStart = x
            } else if (runStart >= 0) {
                rawRuns += runStart until x
                runStart = -1
            }
        }
        if (runStart >= 0) rawRuns += runStart until columnCounts.size
        if (rawRuns.isEmpty()) return emptyList()

        val maxGap = maxOf(2, (bounds.height() * 0.08f).toInt())
        val mergedRuns = mutableListOf<IntRange>()
        rawRuns.forEach { run ->
            val previous = mergedRuns.lastOrNull()
            if (previous != null && run.first - previous.last - 1 <= maxGap) {
                mergedRuns[mergedRuns.lastIndex] = previous.first..run.last
            } else {
                mergedRuns += run
            }
        }

        val charCenters = characterCenterFractions(mainText)
        if (charCenters.isEmpty()) return emptyList()
        val contentIndices = charCenters.indices.filter { mainText[it].isRubyBaseChar() }
        if (contentIndices.isEmpty()) return emptyList()

        var previousInsertionIndex = 1
        return mergedRuns.mapNotNull { run ->
            val startFraction = run.first.toFloat() / bounds.width()
            val endFraction = (run.last + 1).toFloat() / bounds.width()
            val centerFraction = (startFraction + endFraction) / 2f
            val contained = contentIndices.filter { charCenters[it] in startFraction..endFraction }
            val anchorIndex = contained.lastOrNull()
                ?: contentIndices.minByOrNull { kotlin.math.abs(charCenters[it] - centerFraction) }
                ?: return@mapNotNull null
            val insertionIndex = maxOf(previousInsertionIndex, (anchorIndex + 1).coerceIn(1, mainText.length))
            previousInsertionIndex = insertionIndex
            BaseSpan(
                insertionIndex = insertionIndex,
                bounds = Rect(bounds.left + run.first, bounds.top, bounds.left + run.last + 1, bounds.bottom)
            )
        }
    }

    private fun characterCenterFractions(text: String): FloatArray {
        if (text.isEmpty()) return FloatArray(0)
        val weights = FloatArray(text.length) { index ->
            val char = text[index]
            when {
                char.isWhitespace() -> 0.25f
                char.isRubyBaseChar() -> 1f
                else -> 0.5f
            }
        }
        val total = weights.sum().coerceAtLeast(0.001f)
        var cumulative = 0f
        return FloatArray(text.length) { index ->
            val center = (cumulative + weights[index] / 2f) / total
            cumulative += weights[index]
            center
        }
    }

    private fun Char.isRubyBaseChar(): Boolean =
        isJapaneseTextChar() || isLetterOrDigit()

    private fun bestBaseSpanForRuby(
        ruby: OcrTextLine,
        baseSpans: List<BaseSpan>
    ): BaseSpan? {
        if (baseSpans.isEmpty()) return null

        // A wide ruby can cover several base glyphs (for example 鍛冶神のるつぼ).
        // Anchor it after the rightmost glyph that is substantially covered by the ruby.
        val strongOverlaps = baseSpans.filter { span ->
            val overlap = horizontalOverlap(ruby.boundingBox, span.bounds)
            val threshold = maxOf(
                2,
                (minOf(ruby.boundingBox.width(), span.bounds.width()) * 0.6f).toInt()
            )
            overlap >= threshold
        }
        if (strongOverlaps.isNotEmpty()) {
            return strongOverlaps.maxByOrNull { span -> span.bounds.right }
        }

        return baseSpans.maxByOrNull { span ->
            val overlap = horizontalOverlap(ruby.boundingBox, span.bounds).toFloat()
            val minWidth = minOf(ruby.boundingBox.width(), span.bounds.width()).coerceAtLeast(1).toFloat()
            val overlapScore = (overlap / minWidth).coerceIn(0f, 1f)
            val centerDelta = kotlin.math.abs(ruby.boundingBox.centerX() - span.bounds.centerX()).toFloat()
            val tolerance = maxOf(ruby.boundingBox.height(), span.bounds.height()).coerceAtLeast(1).toFloat()
            val centerScore = (1f - centerDelta / (tolerance * 2f)).coerceIn(0f, 1f)
            overlapScore * 3f + centerScore
        }
    }

    private fun isRubySizedLine(
        line: OcrTextLine,
        heightReference: Int
    ): Boolean {
        val height = line.boundingBox.height().coerceAtLeast(1)
        return height <= heightReference * RUBY_HEIGHT_RATIO
    }

    private fun isLikelyRubyContent(
        line: OcrTextLine,
        rubyDetectionMode: RubyDetectionMode
    ): Boolean {
        val compact = compactRubyText(line.text)
        if (compact.length !in 1..RUBY_MAX_CHARS) return false
        val rubyChars = compact.count {
            it in '\u3040'..'\u30ff' ||
                    it in '\u4e00'..'\u9fff' ||
                    it.isLetterOrDigit() ||
                    it in setOf('ー', '・', '･', '＝', '=', '-', '－')
        }
        val hasJapanese = compact.any { it in '\u3040'..'\u30ff' || it in '\u4e00'..'\u9fff' }
        val hasReadable = when (rubyDetectionMode) {
            RubyDetectionMode.STRICT -> hasJapanese
            RubyDetectionMode.PERMISSIVE -> compact.any {
                it.isLetterOrDigit() || it in '\u3040'..'\u30ff' || it in '\u4e00'..'\u9fff'
            }
        }
        return rubyChars >= (compact.length * 0.7f).toInt().coerceAtLeast(1) && hasReadable
    }

    private fun horizontalOverlap(a: Rect, b: Rect): Int {
        return (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
    }

    private data class RubyInsertion(
        val index: Int,
        val annotation: String,
        val rubyText: String
    )

    private fun insertRubyAnnotations(
        mainText: String,
        mainBounds: Rect,
        rubies: List<OcrTextLine>,
        useJapaneseRubyMarkup: Boolean,
        sourceBitmap: Bitmap?,
        scope: FgoStoryTextPalette.Scope,
        characterPositions: List<OcrCharacterPosition> = emptyList()
    ): String {
        if (rubies.isEmpty()) return mainText
        val positioned = characterPositions.isNotEmpty() && characterPositions.joinToString("") { it.text } == mainText
        val baseSpans = sourceBitmap?.takeUnless { positioned }
            ?.let { bitmap -> buildBaseSpans(bitmap, mainText, mainBounds, scope) }
            .orEmpty()
        val insertions = rubies
            .mapNotNull { ruby ->
                rubyInsertion(mainText, mainBounds, ruby, useJapaneseRubyMarkup, baseSpans, characterPositions)
            }
            .sortedByDescending { it.index }
        if (insertions.isEmpty()) return mainText
        FgoLogger.debug(
            tag,
            "Ruby insertions: main=${debugQuote(mainText)}, baseSpans=${baseSpans.size}, " +
                "indices=${insertions.joinToString(",") { it.index.toString() }}"
        )

        var result = mainText
        for (insertion in insertions) {
            val index = insertion.index.coerceIn(0, result.length)
            result = result.substring(0, index) + insertion.annotation + result.substring(index)
        }
        return result
    }

    private fun rubyInsertion(
        mainText: String,
        mainBounds: Rect,
        ruby: OcrTextLine,
        useJapaneseRubyMarkup: Boolean,
        baseSpans: List<BaseSpan>,
        characterPositions: List<OcrCharacterPosition> = emptyList()
    ): RubyInsertion? {
        if (mainText.isBlank()) return null
        val rubyText = compactRubyText(ruby.text)
        if (rubyText.isBlank() ||
            mainText.contains("〈$rubyText〉") ||
            mainText.contains("($rubyText)")
        ) {
            return null
        }

        val insertIndex = DialogueRubyLayout.rubyInsertIndex(mainText, characterPositions, ruby.toRubyLayoutBox())
            ?: bestBaseSpanForRuby(ruby, baseSpans)?.insertionIndex
            ?: approximateRubyInsertIndex(mainText, mainBounds, ruby)
        val annotation = if (useJapaneseRubyMarkup) {
            "〈$rubyText〉"
        } else {
            "($rubyText)"
        }
        return RubyInsertion(insertIndex, annotation, rubyText)
    }

    private fun approximateRubyInsertIndex(
        mainText: String,
        mainBounds: Rect,
        ruby: OcrTextLine
    ): Int {
        val approximateCharWidth = mainBounds.width().toFloat() / mainText.length.coerceAtLeast(1)
        val rawStartIndex = kotlin.math.floor(
            (ruby.boundingBox.left - mainBounds.left) / approximateCharWidth
        )
            .toInt()
            .coerceIn(0, mainText.length - 1)
        val rawEndIndex = kotlin.math.ceil(
            (ruby.boundingBox.right - mainBounds.left) / approximateCharWidth
        )
            .toInt()
            .coerceIn(1, mainText.length)
        return refineRubyInsertIndex(mainText, rawStartIndex, rawEndIndex)
    }

    private fun refineRubyInsertIndex(
        text: String,
        rawStartIndex: Int,
        rawEndIndex: Int
    ): Int {
        val punctuation = setOf('、', '。', '，', ',', '！', '!', '？', '?', '…', '」', '』', ')', '）')
        val closingMarks = setOf('」', '』', ')', '）', ']', '】', '》')
        val startIndex = rawStartIndex.coerceIn(0, text.lastIndex)
        var index = rawEndIndex.coerceIn(1, text.length)
        while (index < text.length &&
            index > 0 &&
            text[index - 1].isAsciiWordChar() &&
            text[index].isAsciiWordChar()
        ) {
            index++
        }
        while (index < text.length &&
            index - startIndex < RUBY_MAX_BASE_CHARS &&
            shouldExtendJapaneseRubyBase(text[index - 1], text[index])
        ) {
            index++
        }
        while (index < text.length && text[index] in closingMarks) {
            index++
        }
        while (index > 1 && text[index - 1] in punctuation) {
            index--
        }
        return index.coerceIn(1, text.length)
    }

    private fun Char.isAsciiWordChar(): Boolean {
        return this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this == '_'
    }

    private fun shouldExtendJapaneseRubyBase(previous: Char, next: Char): Boolean {
        return (previous.isCjkIdeograph() && next.isCjkIdeograph()) ||
                (previous.isKatakanaLike() && next.isKatakanaLike())
    }

    private fun Char.isCjkIdeograph(): Boolean {
        return this in '\u3400'..'\u9FFF'
    }

    private fun Char.isKatakanaLike(): Boolean {
        return this in '\u30A0'..'\u30FF' || this in '\uFF66'..'\uFF9D' ||
                this in setOf('ー', '・', '･')
    }

    private fun shouldUseWideRenderSpacing(sourceText: String, region: TextRegion): Boolean {
        return when (region) {
            TextRegion.DIALOGUE_BOX,
            TextRegion.CHOICE_BUTTON -> hasFgoWideSourceSpacing(sourceText)
            TextRegion.NAME_LABEL -> false
        }
    }

    private fun renderTextColorForRegion(source: Bitmap, region: ClassifiedRegion): Int? {
        return when (region.region) {
            TextRegion.DIALOGUE_BOX,
            TextRegion.NAME_LABEL,
            TextRegion.CHOICE_BUTTON -> sampleOriginalTextColor(source, region)
        }
    }

    private fun hasFgoWideSourceSpacing(sourceText: String): Boolean {
        var spacedGaps = 0
        var adjacentPairs = 0

        sourceText.lines().forEach { line ->
            var previousTextChar: Char? = null
            var sawWhitespace = false

            for (char in line) {
                if (char.isWhitespace() || char == '\u3000') {
                    if (previousTextChar != null) {
                        sawWhitespace = true
                    }
                    continue
                }

                if (!char.isJapaneseOrCjkForSpacing()) {
                    previousTextChar = null
                    sawWhitespace = false
                    continue
                }

                if (previousTextChar != null) {
                    if (sawWhitespace) {
                        spacedGaps++
                    } else {
                        adjacentPairs++
                    }
                }
                previousTextChar = char
                sawWhitespace = false
            }
        }

        return spacedGaps >= 2 && spacedGaps * 2 >= adjacentPairs
    }

    private fun Char.isJapaneseOrCjkForSpacing(): Boolean {
        return isCjkIdeograph() ||
                this in '\u3040'..'\u309F' ||
                this in '\u30A0'..'\u30FF' ||
                this in '\uFF66'..'\uFF9D'
    }

    private fun sampleOriginalTextColor(source: Bitmap, region: ClassifiedRegion): Int? {
        if (region.region == TextRegion.CHOICE_BUTTON && hasRedTextPixels(source, region)) {
            return FGO_RENDER_RED
        }

        // A name OCR box can still include artwork through the translucent plate. Vote only in
        // the measured name glyph extent when it is available.
        val scope = textInkScope(region.region)
        val colorSamples = FgoStoryTextPalette.samplesFor(scope)
        val matchCounts = IntArray(colorSamples.size)

        for (line in region.lines) {
            val bounds = Rect(
                if (region.region == TextRegion.NAME_LABEL) {
                    region.sourceNameTextBounds ?: line.boundingBox
                } else {
                    line.boundingBox
                }
            )
            if (!bounds.intersect(0, 0, source.width, source.height)) continue
            if (bounds.width() <= 0 || bounds.height() <= 0) continue

            for (y in bounds.top until bounds.bottom step 2) {
                for (x in bounds.left until bounds.right step 2) {
                    val pixel = source.getPixel(x, y)
                    // Only glyph pixels vote. The box also covers the nameplate and the
                    // scene art showing through it; counting those pixels let the
                    // background outvote the name and made the colour flip per frame.
                    // Same text-pixel test the visual fingerprint mask uses.
                    if (!isLikelyTextPixel(pixel, scope)) continue
                    val r = (pixel shr 16) and 0xFF
                    val g = (pixel shr 8) and 0xFF
                    val b = pixel and 0xFF

                    val sampleIndex = FgoStoryTextPalette.nearestIndex(r, g, b, scope)
                    if (sampleIndex >= 0) {
                        matchCounts[sampleIndex]++
                    }
                }
            }
        }

        val bestIndex = matchCounts.indices.maxByOrNull { matchCounts[it] } ?: return null
        val bestCount = matchCounts[bestIndex]
        val runnerUp = matchCounts.indices
            .filter { it != bestIndex }
            .maxOfOrNull { matchCounts[it] }
            ?: 0
        // A name is never two-coloured: retain the existing white fallback for ambiguous votes.
        val ambiguousName = region.region == TextRegion.NAME_LABEL && bestIndex != 0 &&
            bestCount < runnerUp * NAME_COLOR_MIN_WINNER_RATIO
        val result = when {
            ambiguousName -> FGO_RENDER_WHITE
            bestCount >= MIN_PALETTE_TEXT_PIXELS -> colorSamples[bestIndex].renderColor
            else -> null
        }
        if (region.region != TextRegion.CHOICE_BUTTON) {
            val label = if (region.region == TextRegion.NAME_LABEL) "Name" else "Dialogue"
            val fallback = when {
                ambiguousName -> "ambiguous_name"
                result == null -> "insufficient_pixels"
                else -> "none"
            }
            val renderedRgb = Integer.toHexString((result ?: FGO_RENDER_WHITE) and 0xffffff)
                .uppercase().padStart(6, '0')
            FgoLogger.debug(
                tag,
                "$label colour sample: region=${region.region}, lines=${region.lines.size}, " +
                    "votes=${matchCounts.toList()}, picked=$bestIndex (${bestCount}px), " +
                    "family=${colorSamples[bestIndex].family.takeIf { bestCount > 0 }}, " +
                    "runnerUp=$runnerUp, render=#$renderedRgb, fallback=$fallback"
            )
        }
        return result
    }

    private fun hasRedTextPixels(source: Bitmap, region: ClassifiedRegion): Boolean {
        var redPixels = 0
        for (line in region.lines) {
            val bounds = Rect(line.boundingBox).apply { inset(-4, -4) }
            if (!bounds.intersect(0, 0, source.width, source.height)) continue
            if (bounds.width() <= 0 || bounds.height() <= 0) continue

            for (y in bounds.top until bounds.bottom step 2) {
                for (x in bounds.left until bounds.right step 2) {
                    if (isLikelyRedDialogueTextPixel(source.getPixel(x, y))) {
                        redPixels++
                        if (redPixels >= MIN_PALETTE_TEXT_PIXELS) return true
                    }
                }
            }
        }
        return false
    }

    private fun addHistoryEntry(
        source: Bitmap,
        sceneSource: SceneSource,
        sceneTranslation: SceneTranslateResult,
        instructions: List<RenderInstruction>
    ) {
        if (!isRunnerWorkCurrent()) return
        // A warning line has no translation to keep: it must not enter history or the scene
        // context, which feed the next prompts.
        if (sceneTranslation.warning != null) return
        val rawNameRegion = sceneSource.regions.firstOrNull { it.region.region == TextRegion.NAME_LABEL }
        val nameInstruction = instructions.firstOrNull { it.region.region == TextRegion.NAME_LABEL }
        val dialogueInstruction = instructions.firstOrNull { it.region.region == TextRegion.DIALOGUE_BOX }
        val choiceInstructions = instructions.filter { it.region.region == TextRegion.CHOICE_BUTTON }

        val renderedName = nameInstruction
            ?.translatedText
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val rawName = rawNameRegion
            ?.text
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val name = (renderedName ?: rawName).takeIf { sceneSource.translationContent.translateDialogue }
        val dialogue = dialogueInstruction
            ?.let { overlayRenderer.renderedDialogueText(it, source.width, source.height) }
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val originalDialogue = dialogueInstruction?.historyOriginalText()
        val dialogueTrustedForContext = sceneTranslation.dialogue?.trustedForContext == true
        val contextSourceSpeakerName = sceneSource.input.name
            ?.trim()
            ?.takeIf { it.isNotBlank() && sceneSource.translationContent.translateDialogue }
        val contextTranslatedSpeakerName = if (sceneSource.translationContent.translateDialogue &&
            sceneTranslation.name?.trustedForContext == true
        ) {
            sceneTranslation.name.translatedText
                .trim()
                .takeIf { it.isNotBlank() }
        } else {
            null
        }
        val contextSourceDialogue = dialogueInstruction
            ?.sourceText
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val contextTranslatedDialogue = if (dialogueTrustedForContext) {
            dialogueInstruction
                ?.translatedText
                ?.trim()
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val choiceEntries = choiceInstructions.mapNotNull { instruction ->
            val translated = instruction.translatedText
                .trim()
                .takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            Triple(translated, instruction.historyOriginalText(), instruction.textColor)
        }
        // The scene result already carries the configured target language (including English);
        // reuse the same precedence as the render path instead of assuming Simplified Chinese.
        val targetLocale = nameFallbackTargetLocale(sceneTranslation)
        val dialogueSourceKey = sceneSource.historyDialogueSourceKey()
        val entrySourceKey = sceneSource.historySourceKey(hasChoices = choiceEntries.isNotEmpty())

        if (name != null || dialogue != null || choiceEntries.isNotEmpty()) {
            SessionTranslationHistory.add(
                SessionTranslationEntry(
                    speakerName = name,
                    dialogueText = dialogue,
                    dialogueEmphasisRanges = if (dialogueInstruction != null && dialogue != null)
                        EmphasisText.remap(dialogueInstruction.translatedText, dialogue, dialogueInstruction.emphasisRanges) else emptyList(),
                    choiceEmphasisRanges = choiceInstructions.filter { it.translatedText.isNotBlank() }.map {
                        EmphasisText.remap(it.translatedText, it.translatedText.trim(), it.emphasisRanges)
                    },
                    originalDialogueText = originalDialogue,
                    contextSourceSpeakerName = contextSourceSpeakerName,
                    contextTranslatedSpeakerName = contextTranslatedSpeakerName,
                    contextSourceDialogue = contextSourceDialogue,
                    contextTranslatedDialogue = contextTranslatedDialogue,
                    generalPreparedSourceDialogue = if (dialogueInstruction != null) {
                        sceneTranslation.generalPreparedSourceDialogue?.trim()?.takeIf { it.isNotBlank() }
                    } else null,
                    choices = choiceEntries.map { it.first },
                    originalChoices = choiceEntries.map { it.second },
                    speakerNameColor = nameInstruction?.textColor
                        ?: rawNameRegion?.let { sampleOriginalTextColor(source, it.region) },
                    dialogueTextColor = dialogueInstruction?.textColor,
                    choiceColors = choiceEntries.map { it.third },
                    targetLocale = targetLocale,
                    sourceKey = entrySourceKey,
                    dialogueSourceKey = dialogueSourceKey,
                    contextDialogueTranslationTrusted = dialogueTrustedForContext,
                    sceneContextGeneration = sceneSource.contextGeneration,
                    storyFallback = sceneTranslation.storyFallback,
                    speakerNameIsOriginal = name != null && renderedName == null
                )
            )
        }
    }

    private fun RenderInstruction.historyOriginalText(): String? {
        if (!showOriginalText) return null
        return sourceText.trim().takeIf { it.isNotBlank() }
    }

    private fun SceneSource.historyDialogueSourceKey(): String {
        val dialogue = input.dialogue?.trim().orEmpty()
        if (dialogue.isBlank()) return ""
        return listOf(
            input.name.orEmpty(),
            dialogue
        )
            .joinToString("\n")
            .trim()
    }

    private fun SceneSource.historySourceKey(hasChoices: Boolean): String {
        val dialogueSourceKey = historyDialogueSourceKey()
        if (!hasChoices) return dialogueSourceKey

        val choicesSourceKey = input.choices
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
        if (choicesSourceKey.isBlank()) return dialogueSourceKey

        return listOf(
            "CHOICES",
            dialogueSourceKey,
            choicesSourceKey
        )
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .trim()
    }

    private suspend fun recognizeChoiceRegions(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        mode: ProcessingMode,
        frame: StoryFramePixels = StoryFramePixels(source.framePixels())
    ): ChoiceRecognitionResult {
        if (!mode.recognizesChoices) return ChoiceRecognitionResult(emptyList(), emptyList())
        val bounds = detectChoiceBounds(source, screenRegions, frame.pixels)
        val choiceFrame = if (mode == ProcessingMode.AUTO_BACKGROUND && bounds.isNotEmpty()) {
            withRunnerContext(Dispatchers.Default) { frame.choices(bounds.map { it.toStoryBounds() }) }
        } else null
        return recognizeChoiceRegions(
            source = source,
            choiceBounds = bounds,
            mode = mode,
            choiceFrame = choiceFrame,
            screenRegions = screenRegions
        )
    }

    private suspend fun detectChoiceBounds(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        pixels: FramePixelReader = source.framePixels()
    ): List<Rect> {
        if (source.width <= source.height) return emptyList()
        val startedAt = SystemClock.elapsedRealtime()
        val fixedChoiceBounds = withRunnerContext(Dispatchers.Default) {
            backgroundDetector.detectFixedChoiceSlots(
                bitmap = source,
                fixedSlotLayouts = screenRegions.choiceSlotLayouts,
                pixels = pixels
            )
        }
        FgoLogger.debug(
            tag,
            "Choice detection timing: fixedSlots=${SystemClock.elapsedRealtime() - startedAt}ms, " +
                "buttons=${fixedChoiceBounds.size}"
        )
        return fixedChoiceBounds
    }

    private suspend fun recognizeChoiceRegions(
        source: Bitmap,
        choiceBounds: List<Rect>,
        mode: ProcessingMode,
        retryEmptyTargetsIndividually: Boolean = mode == ProcessingMode.AUTO_BACKGROUND || choiceBounds.size >= 2,
        allowEnhancedSingleChoiceFallback: Boolean = true,
        choiceFrame: StoryTapHandoff.ChoiceFrame? = null,
        emptyCooldown: ChoiceRecognitionPolicy.EmptyOcrCooldown = emptyChoiceOcrCooldown,
        screenRegions: FgoScreenRegions? = null
    ): ChoiceRecognitionResult {
        if (!mode.recognizesChoices) return ChoiceRecognitionResult(emptyList(), emptyList())
        val now = SystemClock.elapsedRealtime()
        val useEmptyChoiceCooldown = mode == ProcessingMode.AUTO_BACKGROUND
        if (choiceBounds.isEmpty()) return ChoiceRecognitionResult(emptyList(), emptyList())

        val autoChoiceFrame = if (useEmptyChoiceCooldown) checkNotNull(choiceFrame) else null
        if (autoChoiceFrame != null && emptyCooldown.isCoolingDown(autoChoiceFrame, now)) {
            FgoLogger.debug(tag, "Skipping same empty choice content during cooldown")
            return ChoiceRecognitionResult(choiceBounds, emptyList())
        }

        val choiceRegions = recognizeScreenRegions(
            source = source,
            targets = choiceBounds.map { OcrRegionTarget(it, TextRegion.CHOICE_BUTTON) },
            retryEmptyTargetsIndividually = retryEmptyTargetsIndividually
        ).ifEmpty {
            if (allowEnhancedSingleChoiceFallback && choiceBounds.size == 1) {
                val recoveryStartedAt = SystemClock.elapsedRealtime()
                val recovered = recognizeEnhancedSingleChoiceRegion(source, choiceBounds.single())
                FgoLogger.debug(tag, "Choice OCR recovery: enhancedSingleCalls=1, " +
                    "total=${SystemClock.elapsedRealtime() - recoveryStartedAt}ms")
                recovered?.let { listOf(it) } ?: emptyList()
            } else {
                emptyList()
            }
        }
        if (choiceRegions.size != choiceBounds.size) {
            FgoLogger.debug(
                tag,
                "Choice OCR mapped ${choiceRegions.size}/${choiceBounds.size} panel(s)"
            )
        }
        if (choiceRegions.size != choiceBounds.size &&
            screenRegions != null &&
            mode != ProcessingMode.AUTO_BACKGROUND
        ) {
            recoverChoiceCountFromStoryPack(source, choiceBounds, choiceRegions, screenRegions)?.let { recovered ->
                FgoLogger.debug(
                    tag,
                    "Choice count recovered from story pack: detected=${choiceBounds.size} " +
                        "expected=${recovered.bounds.size}"
                )
                return recovered
            }
        }
        if (choiceRegions.isEmpty()) {
            if (useEmptyChoiceCooldown) {
                val cooldown = emptyCooldown.recordEmpty(
                    checkNotNull(autoChoiceFrame), SystemClock.elapsedRealtime()
                )
                FgoLogger.debug(
                    tag,
                    "Detected ${choiceBounds.size} choice panel(s) with no OCR text; suppressing same content for ${cooldown}ms"
                )
            } else {
                FgoLogger.debug(tag, "Manual choice OCR returned no text; not applying auto cooldown")
            }
        } else if (useEmptyChoiceCooldown) {
            emptyCooldown.reset()
        }
        return ChoiceRecognitionResult(choiceBounds, choiceRegions)
    }

    private suspend fun recognizeEnhancedSingleChoiceRegion(
        source: Bitmap,
        choiceBounds: Rect
    ): ClassifiedRegion? {
        val textBounds = Rect(choiceBounds).apply {
            left += (width() * 0.14f).toInt()
            right -= (width() * 0.03f).toInt()
            top -= (height() * 0.14f).toInt()
            bottom += (height() * 0.14f).toInt()
            if (!intersect(0, 0, source.width, source.height) ||
                width() <= 0 ||
                height() <= 0
            ) {
                return null
            }
        }

        val cropped = Bitmap.createBitmap(
            source,
            textBounds.left,
            textBounds.top,
            textBounds.width(),
            textBounds.height()
        )
        val normalized = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
        var scaled: Bitmap? = null
        return try {
            for (y in 0 until cropped.height) {
                for (x in 0 until cropped.width) {
                    normalized.setPixel(
                        x,
                        y,
                        if (isLikelyChoiceTextPixel(cropped.getPixel(x, y))) {
                            android.graphics.Color.BLACK
                        } else {
                            android.graphics.Color.WHITE
                        }
                    )
                }
            }

            val scale = 2
            scaled = Bitmap.createScaledBitmap(
                normalized,
                normalized.width * scale,
                normalized.height * scale,
                false
            )
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                ocrEngine.recognize(scaled!!, inputScale = OcrInputScale.X2)
            }
            val localResult = ocrResult.copy(lines = ocrResult.lines.map { line ->
                line.copy(boundingBox = Rect(line.boundingBox.left / scale, line.boundingBox.top / scale,
                    line.boundingBox.right / scale, line.boundingBox.bottom / scale))
            })
            // The recognizer saw an inverted binary image. Recovery must inspect the original
            // white/red choice pixels, not mistake that white background for text.
            val recovered = ChoiceOcrContext.create(cropped, listOf(Rect(
                choiceBounds.left - textBounds.left, choiceBounds.top - textBounds.top,
                choiceBounds.right - textBounds.left, choiceBounds.bottom - textBounds.top
            ))).recover(localResult)
            val lines = recovered.lines
                .map { line ->
                    OcrTextLine(
                        text = line.text,
                        boundingBox = Rect(
                            textBounds.left + line.boundingBox.left,
                            textBounds.top + line.boundingBox.top,
                            textBounds.left + line.boundingBox.right,
                            textBounds.top + line.boundingBox.bottom
                        ),
                        confidence = line.confidence
                    )
                }
                .filter { it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0 }

            if (lines.isEmpty()) {
                null
            } else {
                FgoLogger.debug(tag, "Enhanced single-choice binary OCR recovered ${lines.size} line(s)")
                ClassifiedRegion(
                    region = TextRegion.CHOICE_BUTTON,
                    lines = lines,
                    boundingBox = choiceBounds,
                    ocrEngine = ocrResult.engine
                )
            }
        } finally {
            scaled?.recycle()
            normalized.recycle()
            cropped.recycle()
        }
    }

    private fun isLikelyChoiceTextPixel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        return isLikelyRedDialogueTextPixel(pixel) ||
                (r >= 145 && g >= 145 && b >= 145 && max - min <= 95)
    }

    private fun shouldExpandChoiceSearch(
        bounds: List<Rect>,
        searchBounds: Rect
    ): Boolean {
        if (bounds.isEmpty()) return false
        val topTolerance = (searchBounds.height() * 0.02f).toInt().coerceAtLeast(8)
        val clippedAtTop = bounds.first().top <= searchBounds.top + topTolerance
        return clippedAtTop || bounds.size >= 4
    }

    private fun filterChoiceBounds(
        bounds: List<Rect>,
        searchBounds: Rect
    ): List<Rect> {
        val cleanedBounds = filterTrailingBottomChoiceArtifact(bounds, searchBounds)
        if (cleanedBounds.size != 1) return cleanedBounds

        val only = cleanedBounds.single()
        val bottomTolerance = (searchBounds.height() * 0.01f).toInt().coerceAtLeast(4)
        val lowStartY = searchBounds.top + (searchBounds.height() * 0.70f).toInt()
        val tallEnough = only.height() >= (searchBounds.height() * 0.14f).toInt()
        val touchesSearchBottom = only.bottom >= searchBounds.bottom - bottomTolerance
        if (only.top >= lowStartY && tallEnough && touchesSearchBottom) {
            FgoLogger.debug(
                tag,
                "Ignoring lone bottom-edge choice-like panel ${only.flattenToString()}"
            )
            return emptyList()
        }

        return cleanedBounds
    }

    private fun filterTrailingBottomChoiceArtifact(
        bounds: List<Rect>,
        searchBounds: Rect
    ): List<Rect> {
        if (bounds.size != 3) return bounds

        val last = bounds.last()
        val previous = bounds[bounds.lastIndex - 1]
        val bottomTolerance = (searchBounds.height() * 0.02f).toInt().coerceAtLeast(8)
        val nearPreviousTolerance = (searchBounds.height() * 0.04f).toInt().coerceAtLeast(16)
        val lowStartY = searchBounds.top + (searchBounds.height() * 0.64f).toInt()
        val touchesSearchBottom = last.bottom >= searchBounds.bottom - bottomTolerance
        val startsLow = last.top >= lowStartY
        val gluedToPrevious = last.top <= previous.bottom + nearPreviousTolerance

        if (touchesSearchBottom && startsLow && gluedToPrevious) {
            val cleaned = bounds.dropLast(1)
            FgoLogger.debug(
                tag,
                "Ignoring trailing bottom-edge choice artifact ${last.flattenToString()} " +
                    "after ${previous.flattenToString()}"
            )
            return cleaned
        }

        return bounds
    }

    private suspend fun recognizeDialogueRegions(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        allowRedTextFallback: Boolean = false,
        useVoiceOnlyNameCache: Boolean = false,
        pixels: FramePixelReader = source.framePixels()
    ): List<ClassifiedRegion> {
        // A measured name-plate edge is the width authority for name OCR. Name and dialogue must not
        // share an OCR bitmap: even when their result boxes are classified separately, a shared
        // bitmap lets the OCR detector inspect the gap and dialogue pixels while recognising a name.
        // Cyan stays first; only a confident blue-background fallback may supply a missing edge.
        // Without either measurement, do not OCR a wider name band.
        val namePlate = detectNamePlate(source, screenRegions.name)
        val nameOcrRegion = namePlate?.let { plate ->
            // Keep the fixed name height; only the measured plate end determines OCR input width.
            Rect(
                screenRegions.name.left,
                screenRegions.name.top,
                plate.right,
                screenRegions.name.bottom
            )
        }

        // Both dialogue paths share one name read for this screenshot, including an empty result.
        var nameRead = false
        var rawNameRegion: ClassifiedRegion? = null
        suspend fun readFrameName(): ClassifiedRegion? {
            if (!nameRead && nameOcrRegion != null) {
                rawNameRegion = recognizeNameRegion(source, nameOcrRegion, useVoiceOnlyNameCache)
                nameRead = true
            }
            return rawNameRegion
        }

        // Dialogue is already a complete, separate fixed crop. Recovery may expand individual
        // detected lines inside it, but must not inspect the name, artwork or controls outside it.
        val dialogueRegion = recognizeExactScreenRegion(
            source = source,
            target = OcrRegionTarget(screenRegions.dialogue, TextRegion.DIALOGUE_BOX)
        )
        val regions = listOfNotNull(dialogueRegion, readFrameName()).map { region ->
            storyRegionForRender(region, screenRegions, source, namePlate, nameOcrRegion)
        }
        if (!allowRedTextFallback) return regions
        return recoverRedDialogueRegionIfNeeded(
            source = source,
            dialogueBounds = screenRegions.dialogue,
            dialogueRenderBounds = screenRegions.dialogueRender,
            regions = regions,
            pixels = pixels
        )
    }

    /** Render bounds for one recognised region; both OCR paths share this mapping. */
    private fun storyRegionForRender(
        region: ClassifiedRegion,
        screenRegions: FgoScreenRegions,
        source: Bitmap,
        namePlate: Rect?,
        nameOcrRegion: Rect?
    ): ClassifiedRegion = when (region.region) {
        TextRegion.NAME_LABEL -> {
            // The name cover and the clip warning follow the glyphs, never the OCR crop.
            val textBounds = namePlate?.let { plate -> measureNameTextBounds(source, region.lines, plate) }
            val lines = textBounds?.let { tight -> region.lines.map { it.copy(boundingBox = tight) } }
                ?: region.lines
            if (nameOcrRegion != null) {
                warnIfNameClipped(lines, nameOcrRegion, namePlate)
            }
            region.copy(
                boundingBox = screenRegions.nameRender,
                sourcePlateBounds = namePlate,
                sourceNameTextBounds = textBounds,
                lines = lines
            )
        }
        TextRegion.DIALOGUE_BOX -> region.copy(boundingBox = screenRegions.dialogueRender)
        TextRegion.CHOICE_BUTTON -> region
    }

    /** Reuse unchanged speaker OCR; dialogue changes far more often than the name label. */
    private suspend fun recognizeNameRegion(
        source: Bitmap, crop: Rect, useVoiceOnlyNameCache: Boolean = false
    ): ClassifiedRegion? {
        val currentMask = textMaskFor(source, crop)
        val cached = if (useVoiceOnlyNameCache) voiceOnlyCachedNameOcr else cachedNameOcr
        if (currentMask != null && cached != null && cached.cropBounds == crop &&
            masksAreSimilar(cached.mask, currentMask, NAME_OCR_CACHE_MAX_DIFF_RATIO)
        ) {
            FgoLogger.debug(tag, "Name OCR cache hit: crop=${crop.flattenToString()}")
            return cached.region
        }

        // No padding: the OCR bitmap contains only the measured name-plate region.
        val rawRegion = recognizeExactScreenRegion(
            source = source,
            target = OcrRegionTarget(crop, TextRegion.NAME_LABEL)
        )
        val region = rawRegion?.let { filterNamePlateRegionLines(source, crop, it) }
        val updatedCache = if (region != null && currentMask != null) {
            CachedNameOcr(Rect(crop), currentMask, region)
        } else {
            null
        }
        if (useVoiceOnlyNameCache) voiceOnlyCachedNameOcr = updatedCache else cachedNameOcr = updatedCache
        return region
    }

    private fun filterNamePlateRegionLines(
        source: Bitmap,
        crop: Rect,
        region: ClassifiedRegion
    ): ClassifiedRegion {
        if (region.lines.size <= 1) return region
        val cropBounds = Rect(crop)
        if (!cropBounds.intersect(0, 0, source.width, source.height) ||
            cropBounds.width() <= 0 ||
            cropBounds.height() <= 0
        ) {
            return region
        }
        val width = cropBounds.width()
        val height = cropBounds.height()
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, cropBounds.left, cropBounds.top, width, height)
        val localBoxes = region.lines.map { line ->
            DialogueBackgroundBoxFilter.BoxBounds(
                left = line.boundingBox.left - cropBounds.left,
                top = line.boundingBox.top - cropBounds.top,
                right = line.boundingBox.right - cropBounds.left,
                bottom = line.boundingBox.bottom - cropBounds.top
            )
        }
        val glyphSupport = BooleanArray(region.lines.size) { index ->
            val line = region.lines[index]
            val interiorLocal = NamePlateBoxFilter.interiorBounds(localBoxes[index], height)
            val interiorScreen = Rect(
                cropBounds.left + interiorLocal.left,
                cropBounds.top + interiorLocal.top,
                cropBounds.left + interiorLocal.right,
                cropBounds.top + interiorLocal.bottom
            )
            measureNameGlyphBounds(source, interiorScreen, line.text) != null
        }
        val keptIndices = NamePlateBoxFilter.keepIndices(
            boxes = localBoxes,
            pixels = pixels,
            width = width,
            height = height,
            hasGlyphSupport = { index -> glyphSupport[index] }
        )
        if (keptIndices.size >= region.lines.size) {
            val summary = region.lines.mapIndexed { index, line ->
                "\"${line.text}\"@${line.boundingBox.left}..${line.boundingBox.right}(glyph=${glyphSupport[index]})"
            }.joinToString(", ")
            FgoLogger.debug(tag, "Name plate filter kept all ${region.lines.size} box(es): [$summary]")
            return region
        }
        val keptSet = keptIndices.toSet()
        val dropped = region.lines.filterIndexed { index, _ -> index !in keptSet }
            .joinToString(",") { "\"${it.text}\"" }
        FgoLogger.debug(
            tag,
            "Name plate filter dropped ${region.lines.size - keptIndices.size}/${region.lines.size} background box(es): $dropped"
        )
        return region.copy(lines = keptIndices.map { region.lines[it] })
    }

    private suspend fun recoverRedDialogueRegionIfNeeded(
        source: Bitmap,
        dialogueBounds: Rect,
        dialogueRenderBounds: Rect,
        regions: List<ClassifiedRegion>,
        pixels: FramePixelReader = source.framePixels()
    ): List<ClassifiedRegion> {
        val redPixelRatio = redDialogueTextPixelRatio(source, dialogueBounds, pixels)
        if (redPixelRatio <= 0f) return regions

        val normalDialogue = regions.firstOrNull { it.region == TextRegion.DIALOGUE_BOX }
        val normalText = normalDialogue?.let { sourceTextFor(it, source) }.orEmpty()
        // A verified punctuation-only row is complete content, not weak Japanese OCR. Do not
        // send it through the word-quality red fallback and then discard it for having no words.
        if (TextNormalizer.isPunctuationOnlyDialogue(normalText)) return regions
        val normalQuality = dialogueOcrQuality(normalText)

        val shouldTryEnhanced = normalQuality.suspicious ||
                redPixelRatio >= RED_DIALOGUE_FORCE_FALLBACK_RATIO
        if (!shouldTryEnhanced) return regions

        FgoLogger.debug(
            tag,
            "Red dialogue fallback checking redRatio=$redPixelRatio normal=$normalText"
        )

        val enhancedDialogue = recognizeEnhancedRedDialogueRegion(
            source = source,
            dialogueBounds = dialogueBounds,
            dialogueRenderBounds = dialogueRenderBounds
        )
        if (enhancedDialogue == null) {
            FgoLogger.debug(
                tag,
                "Red dialogue fallback found red pixels but recovered no text; dropping weak OCR: $normalText"
            )
            return if (normalQuality.suspicious) {
                regions.filterNot { it.region == TextRegion.DIALOGUE_BOX }
            } else {
                regions
            }
        }

        val enhancedText = sourceTextFor(enhancedDialogue, source)
        val enhancedQuality = dialogueOcrQuality(enhancedText)
        if (!enhancedQuality.isBetterThan(normalQuality)) {
            FgoLogger.debug(
                tag,
                "Red dialogue fallback rejected weaker OCR: normal=$normalText enhanced=$enhancedText"
            )
            return if (normalQuality.suspicious) {
                regions.filterNot { it.region == TextRegion.DIALOGUE_BOX }
            } else {
                regions
            }
        }

        FgoLogger.debug(
            tag,
            "Red dialogue fallback recovered OCR: $normalText -> $enhancedText"
        )
        if (normalDialogue == null) {
            return listOf(enhancedDialogue) + regions
        }
        return regions.map { region ->
            if (region.region == TextRegion.DIALOGUE_BOX) enhancedDialogue else region
        }
    }

    private suspend fun recognizeScreenRegions(
        source: Bitmap,
        targets: List<OcrRegionTarget>,
        retryEmptyTargetsIndividually: Boolean = false
    ): List<ClassifiedRegion> {
        val clippedTargets = targets.mapNotNull { target ->
            val clipped = Rect(target.bounds)
            if (!clipped.intersect(0, 0, source.width, source.height) ||
                clipped.width() <= 0 ||
                clipped.height() <= 0
            ) {
                null
            } else {
                target.copy(bounds = clipped)
            }
        }
        if (clippedTargets.isEmpty()) return emptyList()

        val targetUnionBounds = Rect(clippedTargets.first().bounds)
        clippedTargets.drop(1).forEach { targetUnionBounds.union(it.bounds) }
        val cropBounds = paddedSharedOcrBounds(
            targetUnionBounds,
            source.width,
            source.height
        )
        if (cropBounds.width() <= 0 || cropBounds.height() <= 0
        ) {
            return emptyList()
        }

        val cropped = Bitmap.createBitmap(
            source,
            cropBounds.left,
            cropBounds.top,
            cropBounds.width(),
            cropBounds.height()
        )
        var recoveryDuration = 0L
        var recoveryCalls = 0
        return try {
            val sharedStartedAt = SystemClock.elapsedRealtime()
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                val choicesOnly = clippedTargets.all { it.region == TextRegion.CHOICE_BUTTON }
                ocrEngine.recognize(cropped,
                    contentKind = if (choicesOnly) OcrContentKind.CHOICE else OcrContentKind.GENERAL,
                    choiceBounds = if (choicesOnly) clippedTargets.map { target -> Rect(
                        target.bounds.left - cropBounds.left, target.bounds.top - cropBounds.top,
                        target.bounds.right - cropBounds.left, target.bounds.bottom - cropBounds.top
                    ) } else emptyList())
            }
            val sharedDuration = SystemClock.elapsedRealtime() - sharedStartedAt
            val rawLocalLines = ocrResult.lines
                .filter { it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0 }
            val lines = rawLocalLines
                .toScreenCoordinates(cropBounds)

            val regionsByTarget = clippedTargets.mapNotNull { target ->
                val regionLines = lines.filter { lineBelongsToRegion(it.boundingBox, target.bounds) }
                if (regionLines.isEmpty()) {
                    null
                } else {
                    targetKey(target) to ClassifiedRegion(
                        region = target.region,
                        lines = regionLines,
                        boundingBox = target.bounds,
                        ocrEngine = ocrResult.engine
                    )
                }
            }.toMap().toMutableMap()

            if (retryEmptyTargetsIndividually) {
                val missingTargets = clippedTargets.filter { targetKey(it) !in regionsByTarget }
                val recoveryStartedAt = SystemClock.elapsedRealtime()
                missingTargets.forEach { target ->
                    recoveryCalls++
                    recognizeSingleScreenRegion(source, target)?.let { recoveredRegion ->
                        regionsByTarget[targetKey(target)] = recoveredRegion
                    }
                }
                if (missingTargets.isNotEmpty()) {
                    FgoLogger.debug(
                        tag,
                        "Choice OCR individual retry recovered ${regionsByTarget.size}/${clippedTargets.size} panel(s)"
                    )
                }
                recoveryDuration = SystemClock.elapsedRealtime() - recoveryStartedAt
            }

            FgoLogger.debug(tag, "Choice OCR passes: sharedCalls=1, individualRecoveryCalls=$recoveryCalls, " +
                "shared=${sharedDuration}ms, recovery=${recoveryDuration}ms")
            clippedTargets.mapNotNull { regionsByTarget[targetKey(it)] }
        } finally {
            cropped.recycle()
        }
    }

    private suspend fun recognizeSingleScreenRegion(
        source: Bitmap,
        target: OcrRegionTarget
    ): ClassifiedRegion? {
        val cropBounds = expandedOcrBounds(target.bounds, source.width, source.height)
        if (cropBounds.width() <= 0 || cropBounds.height() <= 0) return null

        val cropped = Bitmap.createBitmap(
            source,
            cropBounds.left,
            cropBounds.top,
            cropBounds.width(),
            cropBounds.height()
        )
        return try {
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                ocrEngine.recognize(
                    cropped,
                    contentKind = if (target.region == TextRegion.DIALOGUE_BOX) {
                        OcrContentKind.DIALOGUE
                    } else if (target.region == TextRegion.CHOICE_BUTTON) {
                        OcrContentKind.CHOICE
                    } else {
                        OcrContentKind.GENERAL
                    },
                    choiceBounds = if (target.region == TextRegion.CHOICE_BUTTON) listOf(Rect(
                        target.bounds.left - cropBounds.left, target.bounds.top - cropBounds.top,
                        target.bounds.right - cropBounds.left, target.bounds.bottom - cropBounds.top
                    )) else emptyList()
                )
            }
            val regionLines = ocrResult.lines
                .toScreenCoordinates(cropBounds)
                .filter { it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0 }
                .filter { lineBelongsToRegion(it.boundingBox, target.bounds) }
            if (regionLines.isEmpty()) {
                null
            } else {
                ClassifiedRegion(
                    region = target.region,
                    lines = regionLines,
                    boundingBox = target.bounds,
                    ocrEngine = ocrResult.engine
                )
            }
        } finally {
            cropped.recycle()
        }
    }

    /**
     * OCR precisely the supplied name or dialogue bitmap. No outside padding or other screen
     * content is available to the detector or to bounded line recognition recovery.
     */
    private suspend fun recognizeExactScreenRegion(
        source: Bitmap,
        target: OcrRegionTarget
    ): ClassifiedRegion? {
        val cropBounds = Rect(target.bounds)
        if (!cropBounds.intersect(0, 0, source.width, source.height) ||
            cropBounds.width() <= 0 ||
            cropBounds.height() <= 0
        ) {
            return null
        }

        val cropped = Bitmap.createBitmap(
            source,
            cropBounds.left,
            cropBounds.top,
            cropBounds.width(),
            cropBounds.height()
        )
        return try {
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                ocrEngine.recognize(
                    cropped,
                    contentKind = if (target.region == TextRegion.DIALOGUE_BOX) {
                        if (isJapaneseServer()) OcrContentKind.FIXED_JP_DIALOGUE else OcrContentKind.DIALOGUE
                    } else {
                        OcrContentKind.GENERAL
                    }
                )
            }
            val regionLines = ocrResult.lines
                .toScreenCoordinates(cropBounds)
                .filter { it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0 }
                .filter { line -> target.bounds.contains(line.boundingBox) }
            if (regionLines.isEmpty()) {
                null
            } else {
                ClassifiedRegion(
                    region = target.region,
                    lines = regionLines,
                    boundingBox = target.bounds,
                    ocrEngine = ocrResult.engine
                )
            }
        } finally {
            cropped.recycle()
        }
    }

    private suspend fun recognizeChoiceSlot(
        source: Bitmap,
        slot: Rect
    ): ClassifiedRegion? {
        val cropBounds = expandedOcrBounds(slot, source.width, source.height)
        if (cropBounds.width() <= 0 || cropBounds.height() <= 0) return null

        val cropped = Bitmap.createBitmap(
            source,
            cropBounds.left,
            cropBounds.top,
            cropBounds.width(),
            cropBounds.height()
        )
        val scaledBitmap = try {
            Bitmap.createScaledBitmap(
                cropped,
                cropBounds.width() * CHOICE_OCR_SCALE,
                cropBounds.height() * CHOICE_OCR_SCALE,
                true
            )
        } catch (t: Throwable) {
            cropped.recycle()
            return null
        }

        return try {
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                ocrEngine.recognize(
                    scaledBitmap,
                    inputScale = OcrInputScale.X2,
                    contentKind = OcrContentKind.CHOICE,
                    choiceBounds = listOf(Rect(
                        (slot.left - cropBounds.left) * CHOICE_OCR_SCALE,
                        (slot.top - cropBounds.top) * CHOICE_OCR_SCALE,
                        (slot.right - cropBounds.left) * CHOICE_OCR_SCALE,
                        (slot.bottom - cropBounds.top) * CHOICE_OCR_SCALE
                    ))
                )
            }
            val regionLines = ocrResult.lines
                .map { line ->
                    line.copy(
                        boundingBox = Rect(
                            cropBounds.left + line.boundingBox.left / CHOICE_OCR_SCALE,
                            cropBounds.top + line.boundingBox.top / CHOICE_OCR_SCALE,
                            cropBounds.left + line.boundingBox.right / CHOICE_OCR_SCALE,
                            cropBounds.top + line.boundingBox.bottom / CHOICE_OCR_SCALE
                        )
                    )
                }
                .filter { it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0 }
                .filter { lineBelongsToRegion(it.boundingBox, slot) }

            if (regionLines.isEmpty()) {
                null
            } else {
                ClassifiedRegion(
                    region = TextRegion.CHOICE_BUTTON,
                    lines = regionLines,
                    boundingBox = slot,
                    ocrEngine = ocrResult.engine
                )
            }
        } finally {
            scaledBitmap.recycle()
            cropped.recycle()
        }
    }

    private suspend fun recognizeChoiceRegionsByFixedSlots(
        source: Bitmap,
        screenRegions: FgoScreenRegions,
        preferredCount: Int?
    ): ChoiceRecognitionResult {
        val recoveryStartedAt = SystemClock.elapsedRealtime()
        var slotRecoveryCalls = 0
        val layouts = screenRegions.choiceSlotLayouts
        var bestBounds: List<Rect> = emptyList()
        var bestRegions: List<ClassifiedRegion> = emptyList()

        fun result(bounds: List<Rect>, regions: List<ClassifiedRegion>): ChoiceRecognitionResult {
            FgoLogger.debug(tag, "Choice OCR recovery: fixedSlotCalls=$slotRecoveryCalls, " +
                "mapped=${regions.size}/${bounds.size}, total=${SystemClock.elapsedRealtime() - recoveryStartedAt}ms")
            return ChoiceRecognitionResult(bounds, regions)
        }

        suspend fun evaluate(layout: List<Rect>) {
            if (layout.isEmpty()) return
            val regions = layout.mapNotNull { slot ->
                slotRecoveryCalls++
                recognizeChoiceSlot(source, slot)
            }.filter { region ->
                preferredCount != null || regionAverageConfidence(region) >= MIN_FIXED_SLOT_CONFIDENCE
            }
            if (regions.isEmpty()) return
            if (regions.size > bestRegions.size) {
                bestBounds = layout
                bestRegions = regions
            }
        }

        if (preferredCount != null) {
            layouts.firstOrNull { it.size == preferredCount }?.let { layout ->
                val regions = layout.mapNotNull { slot ->
                    slotRecoveryCalls++
                    recognizeChoiceSlot(source, slot)
                }
                if (regions.size == layout.size) {
                    return result(layout, regions)
                }
                if (regions.size > bestRegions.size) {
                    bestBounds = layout
                    bestRegions = regions
                }
            }
        }

        // Try common two- and one-choice layouts before the rarer larger layouts.
        layouts.sortedBy { if (it.size == 2) 0 else it.size }.forEach { layout ->
            if (preferredCount != null && layout.size == preferredCount) return@forEach
            evaluate(layout)
        }

        return result(bestBounds, bestRegions)
    }

    private fun regionAverageConfidence(region: ClassifiedRegion): Float {
        if (region.lines.isEmpty()) return 0f
        return region.lines.map { it.confidence }.average().toFloat()
    }

    /**
     * When a chapter pack is active, the pack is the authority for how many buttons a
     * screen has. A single-choice prompt surrounded by dark background bands must not be
     * OCR'd as three buttons, and a three-button screen whose top panel was clipped must
     * not collapse to one. Re-read the pack's expected layout only when the detected
     * count disagrees; the regular path is untouched otherwise.
     */
    private suspend fun recoverChoiceCountFromStoryPack(
        source: Bitmap,
        detectedBounds: List<Rect>,
        regions: List<ClassifiedRegion>,
        screenRegions: FgoScreenRegions
    ): ChoiceRecognitionResult? {
        val texts = regions.mapNotNull { sourceTextFor(it, source).takeIf { text -> text.isNotBlank() } }
        if (texts.isEmpty()) return null
        val expected = storyChapterResolver.expectedChoiceCount(texts) ?: return null
        if (expected == regions.size || expected !in 1..6) return null
        val recovered = recognizeChoiceRegionsByFixedSlots(source, screenRegions, preferredCount = expected)
        if (recovered.regions.size != recovered.bounds.size) return null
        if (recovered.bounds.size != expected) return null
        FgoLogger.debug(tag, "Story pack expects $expected choice(s); recovering fixed slot layout")
        return recovered
    }

    private suspend fun recognizeEnhancedRedDialogueRegion(
        source: Bitmap,
        dialogueBounds: Rect,
        dialogueRenderBounds: Rect
    ): ClassifiedRegion? {
        val cropBounds = Rect(dialogueBounds)
        if (!cropBounds.intersect(0, 0, source.width, source.height) ||
            cropBounds.width() <= 0 ||
            cropBounds.height() <= 0
        ) {
            return null
        }

        val cropped = Bitmap.createBitmap(
            source,
            cropBounds.left,
            cropBounds.top,
            cropBounds.width(),
            cropBounds.height()
        )
        val normalized = Bitmap.createBitmap(cropped.width, cropped.height, Bitmap.Config.ARGB_8888)
        var scaled: Bitmap? = null
        return try {
            val width = cropped.width
            val height = cropped.height
            val sourcePixels = IntArray(width * height)
            val normalizedPixels = IntArray(width * height) { Color.WHITE }
            cropped.getPixels(sourcePixels, 0, width, 0, 0, width, height)

            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    if (!isLikelyRedDialogueTextPixel(sourcePixels[rowOffset + x])) continue

                    val left = (x - 1).coerceAtLeast(0)
                    val right = (x + 1).coerceAtMost(width - 1)
                    val top = (y - 1).coerceAtLeast(0)
                    val bottom = (y + 1).coerceAtMost(height - 1)
                    for (ny in top..bottom) {
                        val normalizedRowOffset = ny * width
                        for (nx in left..right) {
                            normalizedPixels[normalizedRowOffset + nx] = Color.BLACK
                        }
                    }
                }
            }
            normalized.setPixels(normalizedPixels, 0, width, 0, 0, width, height)

            scaled = Bitmap.createScaledBitmap(
                normalized,
                normalized.width * RED_DIALOGUE_OCR_SCALE,
                normalized.height * RED_DIALOGUE_OCR_SCALE,
                false
            )
            val ocrResult = withRunnerContext(Dispatchers.Default) {
                ocrEngine.recognize(
                    scaled!!,
                    inputScale = OcrInputScale.X2,
                    contentKind = if (isJapaneseServer()) OcrContentKind.FIXED_JP_DIALOGUE else OcrContentKind.DIALOGUE
                )
            }
            val regionLines = ocrResult.lines
                .map { line ->
                    line.copy(
                        boundingBox = Rect(
                            cropBounds.left + line.boundingBox.left / RED_DIALOGUE_OCR_SCALE,
                            cropBounds.top + line.boundingBox.top / RED_DIALOGUE_OCR_SCALE,
                            cropBounds.left + line.boundingBox.right / RED_DIALOGUE_OCR_SCALE,
                            cropBounds.top + line.boundingBox.bottom / RED_DIALOGUE_OCR_SCALE
                        ),
                        characterPositions = line.characterPositions.map {
                            it.copy(centerX = cropBounds.left + it.centerX / RED_DIALOGUE_OCR_SCALE)
                        }
                    )
                }
                .filter { it.text.isNotBlank() && it.boundingBox.width() > 0 && it.boundingBox.height() > 0 }
                .filter { lineBelongsToRegion(it.boundingBox, dialogueBounds) }

            if (regionLines.isEmpty()) {
                null
            } else {
                FgoLogger.debug(tag, "Enhanced red dialogue OCR recovered ${regionLines.size} line(s)")
                ClassifiedRegion(
                    region = TextRegion.DIALOGUE_BOX,
                    lines = regionLines,
                    boundingBox = dialogueRenderBounds,
                    ocrEngine = ocrResult.engine
                )
            }
        } finally {
            scaled?.recycle()
            normalized.recycle()
            cropped.recycle()
        }
    }

    private fun redDialogueTextPixelRatio(
        source: Bitmap,
        dialogueBounds: Rect,
        pixels: FramePixelReader = source.framePixels()
    ): Float {
        val bounds = Rect(dialogueBounds)
        if (!bounds.intersect(0, 0, source.width, source.height) ||
            bounds.width() <= 0 ||
            bounds.height() <= 0
        ) {
            return 0f
        }

        val regionPixels = pixels.read(bounds)
        var redPixels = 0
        var totalSamples = 0
        var y = bounds.top
        while (y < bounds.bottom) {
            var x = bounds.left
            while (x < bounds.right) {
                totalSamples++
                if (isLikelyRedDialogueTextPixel(regionPixels.getPixel(x, y))) {
                    redPixels++
                }
                x += RED_DIALOGUE_SCAN_STEP
            }
            y += RED_DIALOGUE_SCAN_STEP
        }

        if (totalSamples == 0 || redPixels < RED_DIALOGUE_MIN_SAMPLE_PIXELS) {
            return 0f
        }
        val ratio = redPixels.toFloat() / totalSamples.toFloat()
        return if (ratio >= RED_DIALOGUE_MIN_SAMPLE_RATIO) ratio else 0f
    }

    private fun isLikelyRedDialogueTextPixel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return FgoStoryTextPalette.isRedInk(r, g, b)
    }

    private fun dialogueOcrQuality(text: String): DialogueOcrQuality {
        val compact = text.filterNot { it.isWhitespace() }
        val japaneseChars = compact.count { it.isJapaneseTextChar() }
        val readableChars = compact.count { it.isLetterOrDigit() || it.isJapaneseTextChar() }
        val symbolChars = compact.length - readableChars
        val suspicious = compact.isBlank() ||
                readableChars == 0 ||
                (japaneseChars == 0 && readableChars < 3)
        val score = japaneseChars * 4 + readableChars * 2 - symbolChars
        return DialogueOcrQuality(
            japaneseChars = japaneseChars,
            readableChars = readableChars,
            score = score,
            suspicious = suspicious
        )
    }

    private data class DialogueOcrQuality(
        val japaneseChars: Int,
        val readableChars: Int,
        val score: Int,
        val suspicious: Boolean
    ) {
        fun isBetterThan(other: DialogueOcrQuality): Boolean {
            if (suspicious) return false
            val readableEnough = japaneseChars >= 2 || readableChars >= 4
            return readableEnough && score > other.score + 2
        }
    }

    private fun expandedOcrBounds(bounds: Rect, screenWidth: Int, screenHeight: Int): Rect {
        val paddingX = (bounds.width() * 0.02f).toInt().coerceAtLeast(12)
        val paddingY = (bounds.height() * 0.12f).toInt().coerceAtLeast(10)
        return Rect(
            (bounds.left - paddingX).coerceAtLeast(0),
            (bounds.top - paddingY).coerceAtLeast(0),
            (bounds.right + paddingX).coerceAtMost(screenWidth),
            (bounds.bottom + paddingY).coerceAtMost(screenHeight)
        )
    }

    /**
     * Choices only: retain their established shared-crop context and classification.
     * Name and dialogue OCR use exact, separate crops instead.
     */
    private fun paddedSharedOcrBounds(bounds: Rect, screenWidth: Int, screenHeight: Int): Rect {
        val paddingX = (bounds.width() * 0.02f).toInt().coerceAtLeast(12)
        val paddingY = (bounds.height() * 0.02f).toInt().coerceAtLeast(4)
        return Rect(
            (bounds.left - paddingX).coerceAtLeast(0),
            (bounds.top - paddingY).coerceAtLeast(0),
            (bounds.right + paddingX).coerceAtMost(screenWidth),
            (bounds.bottom + paddingY).coerceAtMost(screenHeight)
        )
    }

    private fun targetKey(target: OcrRegionTarget): String {
        return "${target.region}:${target.bounds.flattenToString()}"
    }

    private fun lineBelongsToRegion(lineBounds: Rect, regionBounds: Rect): Boolean {
        if (regionBounds.contains(lineBounds.centerX(), lineBounds.centerY())) return true

        val overlapWidth = (minOf(lineBounds.right, regionBounds.right) -
                maxOf(lineBounds.left, regionBounds.left)).coerceAtLeast(0)
        val overlapHeight = (minOf(lineBounds.bottom, regionBounds.bottom) -
                maxOf(lineBounds.top, regionBounds.top)).coerceAtLeast(0)
        val overlapArea = overlapWidth * overlapHeight
        val lineArea = lineBounds.width().coerceAtLeast(1) * lineBounds.height().coerceAtLeast(1)
        return overlapArea >= lineArea * 0.45f
    }

    private suspend fun isSourceVisuallyCurrent(
        expected: VisualSourceFingerprint,
        expectedAutoStage: AutoStoryScenePolicy.Stage? = null,
        onUncertainDialogue: suspend (FramePixelReader) -> Unit
    ): Boolean {
        val currentScreenshot = takeScreenshotCompat(timingLabel = "FRESHNESS") ?: return false
        val checkStartedAt = SystemClock.elapsedRealtime()
        val pixels = currentScreenshot.framePixels()
        return try {
            val screenRegions = FgoViewportLayout.regionsForScreen(
                currentScreenshot.width,
                currentScreenshot.height
            )
            if (expectedAutoStage != null) {
                val markerReport = backgroundDetector.dialogueCompleteMarkerReport(
                    currentScreenshot, screenRegions.dialogueComplete, pixels)
                val strictDiamond = markerReport.shapeVisible
                // Do not ask the choice detector to overrule a completed dialogue.
                val currentChoices = if (strictDiamond) emptyList() else
                    detectChoiceBounds(currentScreenshot, screenRegions, pixels)
                val observed = AutoStoryScenePolicy.select(strictDiamond, currentChoices.isNotEmpty(),
                    // The source already passed completion. Tolerate the marker's animation only
                    // while its existing evidence remains and the same text masks match below.
                    fallbackDialogueComplete = expectedAutoStage == AutoStoryScenePolicy.Stage.DIALOGUE && markerReport.evidence)
                observeAutoStoryStage(observed)
                if (!AutoStoryScenePolicy.acceptsResult(expectedAutoStage, observed)) {
                    FgoLogger.debug(tag, "Auto stage changed during translation: $expectedAutoStage -> $observed")
                    if (AutoDialogueRecheck.eligible(expectedAutoStage, observed, markerReport.evidence) &&
                        expected.samples.any { it.region == TextRegion.DIALOGUE_BOX && it.mask.textPixels > 0 }
                    ) onUncertainDialogue(pixels)
                    return false
                }
                if (observed == AutoStoryScenePolicy.Stage.CHOICES &&
                    currentChoices.size < expected.choiceRegionCount) return false
            } else {
                // Manual and semi-auto keep their existing freshness/animated-marker behaviour.
                if (expected.hasChoices) {
                    val currentChoices = detectChoiceBounds(currentScreenshot, screenRegions, pixels)
                    if (currentChoices.size < expected.choiceRegionCount) return false
                }
                if (expected.hasDialogue) {
                    val markerVisible = backgroundDetector.isDialogueCompleteMarkerVisible(
                        currentScreenshot, screenRegions.dialogueComplete, pixels)
                    if (!markerVisible) {
                        FgoLogger.debug(tag, "Dialogue marker not visible during visual freshness check; ignoring animated marker")
                    }
                }
            }
            if (expected.samples.isEmpty()) return false
            expected.samples.all { sample ->
                val currentMask = textMaskFor(currentScreenshot, sample.bounds, textInkScope(sample.region), pixels)
                val matches = currentMask != null && masksAreSimilar(sample.mask, currentMask)
                if (!matches) {
                    FgoLogger.debug(tag, "Visual freshness mismatch in ${sample.region}")
                }
                matches
            }
        } finally {
            pixels.clear()
            currentScreenshot.recycle()
            FgoLogger.debug(tag, "Freshness check timing: ${SystemClock.elapsedRealtime() - checkStartedAt}ms")
        }
    }

    private fun visualFingerprintFor(
        source: Bitmap,
        regions: List<ClassifiedRegion>,
        pixels: FramePixelReader
    ): VisualSourceFingerprint {
        val samples = regions.flatMap { region ->
            region.lines.mapNotNull { line ->
                textMaskFor(source, line.boundingBox, textInkScope(region.region), pixels)?.let { mask ->
                    VisualTextSample(region.region, Rect(line.boundingBox), mask)
                }
            }
        }
        return VisualSourceFingerprint(
            hasDialogue = regions.any {
                it.region == TextRegion.DIALOGUE_BOX || it.region == TextRegion.NAME_LABEL
            },
            hasChoices = regions.any { it.region == TextRegion.CHOICE_BUTTON },
            choiceRegionCount = regions.count { it.region == TextRegion.CHOICE_BUTTON },
            samples = samples
        )
    }

    private fun textMaskFor(
        bitmap: Bitmap,
        sourceBounds: Rect,
        scope: FgoStoryTextPalette.Scope = FgoStoryTextPalette.Scope.STORY,
        pixels: FramePixelReader = bitmap.framePixels()
    ): VisualTextMask? {
        val bounds = Rect(sourceBounds)
        bounds.inset(-2, -2)
        if (!bounds.intersect(0, 0, bitmap.width, bitmap.height)) return null
        if (bounds.width() <= 0 || bounds.height() <= 0) return null

        val regionPixels = pixels.read(bounds)

        val columns = ((bounds.width() + VISUAL_FINGERPRINT_STEP - 1) / VISUAL_FINGERPRINT_STEP).coerceAtLeast(1)
        val rows = ((bounds.height() + VISUAL_FINGERPRINT_STEP - 1) / VISUAL_FINGERPRINT_STEP).coerceAtLeast(1)
        val sampleCount = columns * rows
        val words = LongArray((sampleCount + 63) / 64)
        var index = 0
        var textPixels = 0

        var y = bounds.top
        while (y < bounds.bottom) {
            var x = bounds.left
            while (x < bounds.right) {
                if (isLikelyTextPixel(regionPixels.getPixel(x, y), scope)) {
                    words[index / 64] = words[index / 64] or (1L shl (index and 63))
                    textPixels++
                }
                index++
                x += VISUAL_FINGERPRINT_STEP
            }
            y += VISUAL_FINGERPRINT_STEP
        }

        return VisualTextMask(sampleCount = index, textPixels = textPixels, words = words)
    }

    private fun textInkScope(region: TextRegion): FgoStoryTextPalette.Scope =
        if (region == TextRegion.CHOICE_BUTTON) FgoStoryTextPalette.Scope.CHOICE
        else FgoStoryTextPalette.Scope.STORY

    private fun isLikelyTextPixel(
        pixel: Int,
        scope: FgoStoryTextPalette.Scope = FgoStoryTextPalette.Scope.STORY
    ): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val spread = max - min
        val whiteText = r >= 170 && g >= 170 && b >= 170 && spread <= 95
        return whiteText || FgoStoryTextPalette.isColoredInk(r, g, b, scope)
    }

    private fun masksAreSimilar(
        expected: VisualTextMask,
        current: VisualTextMask,
        maxDiffRatio: Float = VISUAL_FINGERPRINT_MAX_DIFF_RATIO
    ): Boolean {
        if (expected.sampleCount != current.sampleCount) return false
        val textPixelDiff = kotlin.math.abs(expected.textPixels - current.textPixels)
        val textPixelTolerance = maxOf(8, (expected.sampleCount * maxDiffRatio).toInt())
        if (textPixelDiff > textPixelTolerance) return false

        var bitDiff = 0
        for (index in expected.words.indices) {
            bitDiff += java.lang.Long.bitCount(expected.words[index] xor current.words[index])
            if (bitDiff > textPixelTolerance) return false
        }
        return true
    }

    private data class VisualSourceFingerprint(
        val hasDialogue: Boolean,
        val hasChoices: Boolean,
        val choiceRegionCount: Int,
        val samples: List<VisualTextSample>
    )

    private data class VisualTextSample(
        val region: TextRegion,
        val bounds: Rect,
        val mask: VisualTextMask
    )

    private data class VisualTextMask(
        val sampleCount: Int,
        val textPixels: Int,
        val words: LongArray
    )

    private fun List<OcrTextLine>.toScreenCoordinates(offset: Rect): List<OcrTextLine> {
        return map { line ->
            line.copy(
                boundingBox = Rect(
                    line.boundingBox.left + offset.left,
                    line.boundingBox.top + offset.top,
                    line.boundingBox.right + offset.left,
                    line.boundingBox.bottom + offset.top
                ),
                characterPositions = line.characterPositions.map { it.copy(centerX = it.centerX + offset.left) }
            )
        }
    }

    /**
     * Single funnel for every OCR screenshot. OCR always uses the accessibility screenshot API;
     * MediaProjection is reserved for live voice audio capture.
     */
    private suspend fun takeScreenshotCompat(timingLabel: String? = null, userInitiated: Boolean = false): Bitmap? {
        ensureRunnerWorkCurrent()
        val requestedAt = SystemClock.elapsedRealtime()
        val generation = overlayDisplay.generation
        return screenshotMutex.withLock {
            ensureRunnerWorkCurrent()
            if (generation != overlayDisplay.generation) return@withLock null
            captureAccessibilityScreenshotPaced(timingLabel, SystemClock.elapsedRealtime() - requestedAt, userInitiated)
        }
    }

    /**
     * Accessibility screenshots are paced to one per 400ms and retried when Android
     * reports a rate limit or a transient internal error. A rate-limited request is a
     * timing problem rather than an OCR failure, so it must never surface as "截图失败".
     */
    private suspend fun captureAccessibilityScreenshotPaced(
        timingLabel: String?, queuedMs: Long, userInitiated: Boolean
    ): Bitmap? {
        val generation = overlayDisplay.generation
        var attempt = 0
        var captureAttempts = 0
        var pacingMs = 0L
        var captureMs = 0L
        var retryWaitMs = 0L
        val startedAt = SystemClock.elapsedRealtime()
        try {
            while (true) {
                ensureRunnerWorkCurrent()
                val pacingStartedAt = SystemClock.elapsedRealtime()
                try {
                    awaitAccessibilityScreenshotSlot()
                } finally {
                    pacingMs += SystemClock.elapsedRealtime() - pacingStartedAt
                }
                ensureRunnerWorkCurrent()
                if (generation != overlayDisplay.generation) return null
                lastAccessibilityScreenshotAt = SystemClock.elapsedRealtime()
                val captureStartedAt = SystemClock.elapsedRealtime()
                observeResponse {
                    if (timingLabel == ProcessingMode.AUTO_BACKGROUND.name) {
                        capture(storyTapHandoff.pendingScene, captureStartedAt, captureAttempts > 0)
                    }
                }
                captureAttempts++
                val result = try {
                    captureAccessibilityScreenshot()
                } finally {
                    captureMs += SystemClock.elapsedRealtime() - captureStartedAt
                }
                if (result.bitmap != null) {
                    lastScreenshotErrorCode = 0
                    val samples = ScreenshotSamples.read(result.bitmap)
                    if (overlayDisplay.id != Display.DEFAULT_DISPLAY) {
                        FgoLogger.debug(tag, "Screenshot display=${overlayDisplay.id} size=${result.bitmap.width}x${result.bitmap.height} " +
                            "visibleSamples=${samples.visible}/${samples.total}")
                    }
                    if (samples.retryOnce(overlayDisplay.id, userInitiated && isFgoForeground, captureAttempts)) {
                        result.bitmap.recycle()
                        FgoLogger.debug(tag, "Black secondary display capture; retrying at next screenshot slot")
                        continue
                    }
                    reportBlankAccessibilityFrameIfNeeded(samples)
                    return result.bitmap
                }
                lastScreenshotErrorCode = result.errorCode
                val retryable = result.errorCode ==
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ||
                    result.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR
                if (!retryable || attempt >= ACCESSIBILITY_SCREENSHOT_MAX_RETRIES) {
                    if (result.errorCode ==
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS
                    ) {
                        recordAccessibilityScreenshotAccessLost()
                    }
                    return null
                }
                attempt += 1
                val reason = if (result.errorCode ==
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
                ) {
                    "rate limited by Android"
                } else {
                    "transient internal error"
                }
                FgoLogger.debug(
                    tag,
                    "Accessibility screenshot $reason; retry $attempt/$ACCESSIBILITY_SCREENSHOT_MAX_RETRIES"
                )
                val retryStartedAt = SystemClock.elapsedRealtime()
                try {
                    delay(ACCESSIBILITY_SCREENSHOT_RETRY_DELAY_MS)
                } finally {
                    retryWaitMs += SystemClock.elapsedRealtime() - retryStartedAt
                }
            }
        } finally {
            if (timingLabel != null) {
                FgoLogger.debug(tag, "Screenshot timing ($timingLabel): queue=${queuedMs}ms, pacing=${pacingMs}ms, " +
                    "capture=${captureMs}ms, retryWait=${retryWaitMs}ms, attempts=$captureAttempts, " +
                    "total=${queuedMs + SystemClock.elapsedRealtime() - startedAt}ms")
            }
        }
    }

    private suspend fun awaitAccessibilityScreenshotSlot() {
        val waitMs = lastAccessibilityScreenshotAt + ACCESSIBILITY_SCREENSHOT_MIN_INTERVAL_MS -
            SystemClock.elapsedRealtime()
        if (waitMs > 0L) {
            FgoLogger.debug(tag, "Spacing accessibility screenshots by ${waitMs}ms")
            delay(waitMs)
        }
    }

    private suspend fun captureAccessibilityScreenshot(): ScreenshotAttempt {
        ensureRunnerWorkCurrent()
        val admitted = RunnerSessionContext.current()!!
        val displayGeneration = overlayDisplay.generation
        val displayId = overlayDisplay.id
        var attemptErrorCode = SCREENSHOT_ERROR_TIMEOUT
        val bitmap = withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) {
            suspendCancellableCoroutine<Bitmap?> { cont ->
                takeScreenshot(
                    displayId,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            var hardwareBitmap: Bitmap? = null
                            val converted = try {
                                hardwareBitmap = Bitmap.wrapHardwareBuffer(
                                    result.hardwareBuffer,
                                    result.colorSpace
                                )
                                hardwareBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                            } catch (e: Exception) {
                                FgoLogger.warn(tag, "Screenshot bitmap conversion failed", e)
                                null
                            } finally {
                                // Only the independent software copy leaves this callback.
                                try {
                                    hardwareBitmap?.recycle()
                                } finally {
                                    result.hardwareBuffer.close()
                                }
                            }
                            attemptErrorCode = if (converted == null) {
                                SCREENSHOT_ERROR_BITMAP_UNAVAILABLE
                            } else {
                                0
                            }
                            if (cont.isActive && admitted === activeRunnerContext()) {
                                if (displayGeneration != overlayDisplay.generation) {
                                    converted?.recycle()
                                    cont.resume(null)
                                } else {
                                    cont.resume(converted, onCancellation = { _, value, _ -> value?.recycle() })
                                }
                            } else {
                                converted?.recycle()
                                cont.cancel(CancellationException("Stale screenshot callback"))
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            attemptErrorCode = errorCode
                            val failureInfo = screenshotFailureInfo(errorCode)
                            FgoLogger.warn(tag, "Screenshot failed: code=$errorCode, reason=${failureInfo.reason}")
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                )
            }
        }
        return ScreenshotAttempt(bitmap, if (bitmap != null) 0 else attemptErrorCode)
    }

    private fun refreshAccessibilityConnectionState(reason: String) {
        val previous = _connectionState.value
        val next = refreshConnectionState(this, reason)
        if (previous == next || next != AccessibilityConnectionState.ENABLED_NOT_CONNECTED) return
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_SETUP,
            eventId = "accessibility_service_not_connected",
            title = "无障碍服务已开启但未连接",
            message = "系统仍标记服务为已启用，但 FgoGotran 没有收到连接",
            detail = "请先停止翻译，关闭 FgoGotran 无障碍服务，等待 2–3 秒后重新开启，再返回 FGO 启动翻译。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）。"
        )
    }

    private fun canTakeScreenshots(): Boolean {
        return serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
    }

    /**
     * Sparse dark samples can indicate a capture issue or a legitimate game transition.
     * Record a qualified hint only; this does not reject frames or change OCR/retries.
     */
    private fun reportBlankAccessibilityFrameIfNeeded(samples: ScreenshotSamples) {
        if (!samples.suspect) return
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = "screenshot_blank_frame",
            title = "截图疑似全黑",
            message = "截图采样点几乎全黑，可能是游戏黑场，也可能是截屏异常",
            server = gameServer,
            detail = "若游戏本身处于黑场，请等画面恢复；若游戏正常但截图持续全黑，请先停止翻译并重新开启无障碍服务。电脑模拟器可完整退出再打开（不是只重开游戏，也不是重启电脑）；仍有问题可切换其他可用渲染器后完整重开模拟器。"
        )
    }

    private fun recordAccessibilityScreenshotAccessLost() {
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_ERROR,
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = "accessibility_screenshot_no_access",
            title = "无障碍截屏权限失效",
            message = "服务仍显示已连接，但系统拒绝了截屏请求",
            server = gameServer,
            detail = "请先停止翻译，关闭 FgoGotran 无障碍服务，等待 2–3 秒后重新开启，再返回 FGO 启动翻译。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）。"
        )
    }

    private data class ScreenshotAttempt(
        val bitmap: Bitmap?,
        val errorCode: Int
    )

    private data class ScreenshotFailureInfo(
        val reason: String,
        val detail: String,
        val code: String
    )

    private fun screenshotFailureInfo(errorCode: Int): ScreenshotFailureInfo {
        return when (errorCode) {
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> ScreenshotFailureInfo(
                reason = "Android 内部截屏失败",
                detail = "请先停止翻译并重新开启无障碍服务，再返回 FGO 重试。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）；仍有问题可切换其他可用渲染器后完整重开模拟器。",
                code = errorCode.toString()
            )
            AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> ScreenshotFailureInfo(
                reason = "无障碍截屏权限不可用",
                detail = "请关闭并重新开启 FgoGotran 无障碍服务；若系统限制无障碍权限，请在系统设置中允许。",
                code = errorCode.toString()
            )
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> ScreenshotFailureInfo(
                reason = "截屏太频繁，Android 暂时拒绝",
                detail = "请等待约 1 秒后再试；半自动/全自动模式会稍后重试。",
                code = errorCode.toString()
            )
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> ScreenshotFailureInfo(
                reason = "当前显示器无效",
                detail = "多见于模拟器、投屏、黑屏、省电锁屏或显示状态切换。请确认游戏画面实际显示在手机/模拟器主屏上。",
                code = errorCode.toString()
            )
            AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW -> ScreenshotFailureInfo(
                reason = "当前窗口无效",
                detail = "请先停止翻译并重新开启无障碍服务，再返回 FGO 重试。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）；仍有问题可切换其他可用渲染器后完整重开模拟器。",
                code = errorCode.toString()
            )
            AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ScreenshotFailureInfo(
                reason = "当前画面禁止系统截屏",
                detail = "系统标记了安全画面，应用无法读取截图。请避开受保护页面后再试。",
                code = errorCode.toString()
            )
            SCREENSHOT_ERROR_TIMEOUT -> ScreenshotFailureInfo(
                reason = "Android 没有在限定时间内返回截图",
                detail = "截屏请求超时，可能是图形层或系统繁忙。手动模式请再次点击翻译；半自动/全自动模式会稍后重试。若持续出现，请先停止翻译并重新开启无障碍服务；电脑模拟器可完整退出再打开，或切换可用渲染器后完整重开。",
                code = "timeout"
            )
            SCREENSHOT_ERROR_BITMAP_UNAVAILABLE -> ScreenshotFailureInfo(
                reason = "模拟器返回了截图对象，但无法转换成图片",
                detail = "请先停止翻译并重新开启无障碍服务，再返回 FGO 重试。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）；仍有问题可切换其他可用渲染器后完整重开模拟器。",
                code = "bitmap_null"
            )
            else -> ScreenshotFailureInfo(
                reason = "Android/模拟器没有返回截图",
                detail = "请先停止翻译并重新开启无障碍服务，再返回 FGO 重试。使用电脑模拟器且仍失败时，请完整退出并重新打开模拟器及 FGO（不是只重开游戏，也不是重启电脑）；仍有问题可切换其他可用渲染器后完整重开模拟器。",
                code = errorCode.takeIf { it != 0 }?.toString().orEmpty()
            )
        }
    }

    private fun handleCropResultTap(x: Float, y: Float) {
        if (activeRunnerContext() == null) return
        if (isForwardingOverlayTap || translationJob?.isCompleted == false || cropTranslationJob?.isCompleted == false) {
            FgoLogger.debug(tag, "Ignoring crop result tap while replay is active")
            return
        }

        val tapVersion = stopVersion
        fun replayContextCurrent(): Boolean = tapVersion == stopVersion &&
            isRunnerWorkCurrent() && isEffectiveFgoForeground
        // Reserve before dispatching the coroutine, including duplicate touch callbacks.
        isForwardingOverlayTap = true
        translationJob = launchRunnerWork {
            try {
                if (!replayContextCurrent()) return@launchRunnerWork
                cropResultOverlay.hide()
                if (!canPerformGestures()) {
                    FgoLogger.warn(tag, "Gesture injection is not granted; crop tap will only hide overlay")
                    diagnosticEventStore.record(
                        level = DiagnosticEventStore.LEVEL_WARNING,
                        category = DiagnosticEventStore.CATEGORY_SETUP,
                        eventId = "gesture_injection_missing",
                        title = "无障碍手势注入不可用",
                        message = "区域翻译覆盖层点击无法转发给 FGO",
                        mode = "CROP_TAP"
                    )
                    return@launchRunnerWork
                }
                delay(TAP_PASSTHROUGH_SETTLE_DELAY)
                if (!replayContextCurrent()) return@launchRunnerWork
                FgoLogger.debug(tag, "Crop result tapped; forwarding to FGO at $x,$y")
                withTimeoutOrNull(TAP_REPLAY_TIMEOUT) {
                    dispatchTapToFgo(x, y)
                } ?: run {
                    FgoLogger.warn(tag, "Crop tap replay timed out")
                    diagnosticEventStore.record(
                        level = DiagnosticEventStore.LEVEL_WARNING,
                        category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                        eventId = "crop_tap_replay_failed",
                        title = "区域翻译点击转发超时",
                        message = "无障碍手势转发超时",
                        mode = "CROP_TAP",
                        errorCode = "timeout"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureRunnerWorkCurrent()
                FgoLogger.error(tag, "Crop tap replay failed", e)
                diagnosticEventStore.record(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                    eventId = "crop_tap_replay_failed",
                    title = "区域翻译点击转发失败",
                    message = e.message.orEmpty().ifBlank { e::class.java.simpleName },
                    mode = "CROP_TAP",
                    errorCode = e::class.java.simpleName,
                    throwable = e
                )
            } finally {
                if (tapVersion == stopVersion) isForwardingOverlayTap = false
            }
        }
        if (translationJob == null && tapVersion == stopVersion) isForwardingOverlayTap = false
    }

    private fun handleTranslatedOverlayTap(x: Float, y: Float) {
        dialogueRecheck.invalidate()
        if (activeRunnerContext() == null) return
        if (runnerOverlay.handleInterceptedButtonTap(x, y)) {
            return
        }
        if (!isEffectiveFgoForeground) {
            // Manual GO outside FGO is dismissible without injecting a tap into the app.
            storyTapHandoff.clear()
            translationOverlay.hideAll()
            return
        }
        val storyTapScene = storyTapHandoff.takeTap(x, y)
            ?.takeIf { translationOverlay.isShowing() }
        if (isForwardingOverlayTap) {
            FgoLogger.debug(tag, "Ignoring duplicate translated overlay tap while replay is active")
            return
        }
        if (isProcessing || translationJob?.isCompleted == false) {
            FgoLogger.debug(tag, "Ignoring translated overlay tap while processing")
            return
        }

        val choiceTap = translationOverlay.takeChoiceTap()
        val offChoiceBackgroundTap = choiceTap == null && translationOverlay.isOffChoiceBackgroundTap(x, y)
        val overlayGeneration = translationOverlay.renderGeneration
        val tapMode = TranslationTrigger.translationMode()
        val previousAutoFingerprint = lastAutoRenderedSourceText
        val tapProcessingVersion = stopVersion
        val tapRenderGeneration = storyTapHandoff.autoRenderGeneration
        fun replayContextCurrent(): Boolean =
            isOverlayTapContextCurrent(tapProcessingVersion, tapMode) &&
                translationOverlay.renderGeneration == overlayGeneration &&
                storyTapHandoff.autoRenderGeneration == tapRenderGeneration &&
                (storyTapScene == null || storyTapHandoff.ownsScene(storyTapScene))
        if (!replayContextCurrent()) return

        // Reserve replay before launch so a second callback cannot start another gesture.
        isForwardingOverlayTap = true
        observeResponse {
            if (tapMode == TranslationMode.AUTO && storyTapScene != null) tap(storyTapScene)
        }
        // AUTO handoff may run OCR inside this replay; retain the same story owner
        // so mode changes and Crop can cancel and join it, not just its old flags.
        translationJob = launchRunnerWork {
            var choiceExit: kotlinx.coroutines.Deferred<Boolean>? = null
            try {
                if (!replayContextCurrent()) return@launchRunnerWork
                if (!canPerformGestures()) {
                    FgoLogger.warn(tag, "Gesture injection is not granted; disable and re-enable accessibility service")
                    diagnosticEventStore.record(
                        level = DiagnosticEventStore.LEVEL_WARNING,
                        category = DiagnosticEventStore.CATEGORY_SETUP,
                        eventId = "gesture_injection_missing",
                        title = "无障碍手势注入不可用",
                        message = "翻译覆盖层点击无法转发给 FGO",
                        mode = "OVERLAY_TAP"
                    )
                    return@launchRunnerWork
                }
                FgoLogger.debug(tag, "Translated overlay tapped; forwarding to FGO at $x,$y")
                translationOverlay.setTranslatedOverlayTouchable(false)
                delay(TAP_PASSTHROUGH_SETTLE_DELAY)
                if (!replayContextCurrent()) return@launchRunnerWork
                var gameTapStartedAtMs = 0L
                val dispatched = try {
                    withTimeoutOrNull(TAP_REPLAY_TIMEOUT) {
                        gameTapStartedAtMs = SystemClock.elapsedRealtime()
                        dispatchTapToFgo(x, y)
                    } ?: run {
                        FgoLogger.warn(tag, "Overlay tap replay timed out")
                        diagnosticEventStore.record(
                            level = DiagnosticEventStore.LEVEL_WARNING,
                            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                            eventId = "overlay_tap_replay_failed",
                            title = "悬浮层点击转发超时",
                            message = "无障碍手势转发超时",
                            mode = "OVERLAY_TAP",
                            errorCode = "timeout"
                        )
                        false
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FgoLogger.error(tag, "Overlay tap replay failed", e)
                    diagnosticEventStore.record(
                        level = DiagnosticEventStore.LEVEL_WARNING,
                        category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                        eventId = "overlay_tap_replay_failed",
                        title = "悬浮层点击转发失败",
                        message = e.message.orEmpty().ifBlank { e::class.java.simpleName },
                        mode = "OVERLAY_TAP",
                        errorCode = e::class.java.simpleName,
                        throwable = e
                    )
                    false
                }
                if (!replayContextCurrent()) return@launchRunnerWork
                if (dispatched) {
                    // The ticket uses detected button bounds, not translated glyph bounds.
                    // Outside-button/control taps still forward, but never arm a choice handoff.
                    val handoffScene = storyTapScene?.takeIf {
                        tapMode != TranslationMode.MANUAL &&
                            storyTapHandoff.beginAfterReplay(it, SystemClock.elapsedRealtime())
                    }
                    choiceExit = choiceTap?.let {
                        // FGO confirms a choice on release. Keep the fixed gesture timeline even
                        // when the completion callback is delivered late; never restart at callback time.
                        translationOverlay.beginChoiceExit(it, gameTapStartedAtMs + TAP_REPLAY_DURATION_MS)
                    }
                    choiceExit?.let { exit ->
                        // Native FGO keeps any underlying dialogue box and speaker name unchanged
                        // throughout the entire choice exit animation until the selected plate retires.
                        if (!exit.await() || !replayContextCurrent()) return@launchRunnerWork
                    }
                    if (offChoiceBackgroundTap) {
                        // Tapping empty non-control space on a choice screen does not dismiss choices in FGO.
                        // Keep the translated choices visible and restore touchability in finally.
                        FgoLogger.debug(tag, "Off-choice background tap forwarded; preserving active choice overlay")
                    } else if (tapMode == TranslationMode.AUTO && handoffScene != null) {
                        FgoLogger.debug(
                            tag,
                            if (handoffScene.kind == StoryTapHandoff.Kind.CHOICES) {
                                "Overlay choice tap replay completed; polling after choice exit"
                            } else {
                                "Overlay tap replay completed; holding translation before polling next scene"
                            }
                        )
                        pollNextSceneAfterTap(
                            skipReadHold = handoffScene.kind == StoryTapHandoff.Kind.CHOICES,
                            previousFingerprint = previousAutoFingerprint,
                            processingVersion = tapProcessingVersion,
                            scene = handoffScene,
                            overlayGeneration = overlayGeneration
                        )
                    } else {
                        if (tapMode == TranslationMode.SEMI_AUTO && handoffScene != null) {
                            resetSemiAutoBackoff()
                            resetDialogueFallbackState()
                            nextStoryBackgroundScanAt = 0L
                            FgoLogger.debug(
                                tag,
                                "Semi-auto next scene expected after ${handoffScene.kind} tap; normal scan eligible " +
                                    "(source=${handoffScene.fingerprint.hashCode().toUInt().toString(16)})"
                            )
                        }
                        FgoLogger.debug(tag, "Overlay tap replay completed; holding translation before capture hide")
                        if (choiceExit == null) {
                            delay(TAP_TRANSLATION_READ_HOLD_DELAY)
                            if (!replayContextCurrent()) return@launchRunnerWork
                            if (!translationOverlay.awaitDialogueExitTail(overlayGeneration)) return@launchRunnerWork
                        }
                        if (!replayContextCurrent()) return@launchRunnerWork
                        translationOverlay.hideForCapture()
                    }
                } else {
                    FgoLogger.warn(tag, "Overlay tap replay failed; restoring current translation")
                    translationOverlay.setTranslatedOverlayTouchable(true)
                }
            } finally {
                if (choiceExit?.isCompleted == false) translationOverlay.cancelChoiceExit(overlayGeneration)
                if (tapProcessingVersion == stopVersion) {
                    // Restore only our unchanged scene, never alter a newer render.
                    if (TranslationTrigger.translationMode() == tapMode &&
                        translationOverlay.renderGeneration == overlayGeneration &&
                        storyTapHandoff.autoRenderGeneration == tapRenderGeneration &&
                        (storyTapScene == null || storyTapHandoff.ownsScene(storyTapScene)) &&
                        translationOverlay.isShowing()
                    ) {
                        translationOverlay.setTranslatedOverlayTouchable(true)
                    }
                    isForwardingOverlayTap = false
                }
            }
        }
        if (translationJob == null && tapProcessingVersion == stopVersion) isForwardingOverlayTap = false
    }

    private fun isOverlayTapContextCurrent(version: Long, mode: TranslationMode): Boolean =
        version == stopVersion && TranslationTrigger.translationMode() == mode &&
            isEffectiveFgoForeground && !ocrWorkflowState.isSubtitle &&
            !TranslationTrigger.isUiBlockingOcr()

    private fun handleTranslatedOverlayTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> storyTapHandoff.touchDown(
                event.rawX, event.rawY, OVERLAY_BUTTON_TOUCH_SLOP * resources.displayMetrics.density
            )
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP ->
                storyTapHandoff.touchMove(event.rawX, event.rawY)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> storyTapHandoff.cancelTouch()
        }
        val consumed = handleRenderedOverlayButtonTouch(event) {
            translationOverlay.hide()
        }
        if (consumed) storyTapHandoff.cancelTouch()
        val playbackConsumed = !consumed && activeRunnerContext() != null &&
            translationOverlay.handleDialoguePlaybackTouch(event)
        if (playbackConsumed) storyTapHandoff.cancelTouch()
        return consumed || playbackConsumed
    }

    private fun handleCropResultOverlayTouch(event: MotionEvent): Boolean {
        return handleRenderedOverlayButtonTouch(event) {
            cropResultOverlay.hide()
        }
    }

    fun updateFloatingHandleGestureExclusion(screenBounds: Rect?) {
        translationOverlay.setFloatingHandleBounds(screenBounds)
        cropResultOverlay.setFloatingHandleBounds(screenBounds)
    }

    private fun handleRenderedOverlayButtonTouch(
        event: MotionEvent,
        hideInterceptingOverlay: () -> Unit
    ): Boolean {
        val x = event.rawX
        val y = event.rawY
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!runnerOverlay.isPointInsideButton(x, y)) {
                    resetOverlayButtonTouch()
                    false
                } else {
                    resetOverlayButtonTouch()
                    overlayButtonTouchActive = true
                    overlayButtonLongPressHandled = false
                    overlayButtonTouchCancelled = false
                    overlayButtonDragging = false
                    overlayButtonDownX = x
                    overlayButtonDownY = y
                    if (!runnerOverlay.isButtonDocked()) overlayButtonLongPressJob = launchRunnerWork {
                        delay(OVERLAY_BUTTON_LONG_PRESS_TIMEOUT)
                        if (overlayButtonTouchActive &&
                            !overlayButtonLongPressHandled &&
                            !overlayButtonTouchCancelled
                        ) {
                            overlayButtonLongPressHandled = true
                            hideInterceptingOverlay()
                            runnerOverlay.handleInterceptedButtonLongPress()
                        }
                    }
                    true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (!overlayButtonTouchActive) {
                    false
                } else {
                    if (overlayButtonLongPressHandled || (overlayButtonTouchCancelled && !overlayButtonDragging)) {
                        return true
                    }
                    val dx = x - overlayButtonDownX
                    val dy = y - overlayButtonDownY
                    val slop = OVERLAY_BUTTON_TOUCH_SLOP * resources.displayMetrics.density
                    if (!overlayButtonDragging && runnerOverlay.canStartButtonDrag(dx, dy, slop)) {
                        overlayButtonLongPressJob?.cancel()
                        overlayButtonLongPressJob = null
                        overlayButtonTouchCancelled = true
                        overlayButtonDragging = true
                        if (!runnerOverlay.handleInterceptedButtonDragStart(overlayButtonDownX, overlayButtonDownY) ||
                            !runnerOverlay.handleInterceptedButtonDrag(x, y)
                        ) cancelOverlayButtonDrag()
                    } else if (overlayButtonDragging) {
                        if (!runnerOverlay.handleInterceptedButtonDrag(x, y)) cancelOverlayButtonDrag()
                    }
                    true
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!overlayButtonTouchActive) {
                    false
                } else {
                    val wasLongPress = overlayButtonLongPressHandled
                    val wasCancelled = overlayButtonTouchCancelled
                    if (overlayButtonDragging) {
                        val moved = runnerOverlay.handleInterceptedButtonDrag(x, y)
                        runnerOverlay.handleInterceptedButtonDragEnd(cancelled = !moved)
                        overlayButtonDragging = false
                    }
                    resetOverlayButtonTouch()
                    if (!wasLongPress && !wasCancelled) {
                        runnerOverlay.handleInterceptedButtonTap(x, y)
                    }
                    true
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!overlayButtonTouchActive) false else {
                    // Keep consuming until UP: a second finger must not become a game tap.
                    cancelOverlayButtonDrag()
                    true
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                if (!overlayButtonTouchActive) {
                    false
                } else {
                    resetOverlayButtonTouch()
                    true
                }
            }

            else -> overlayButtonTouchActive
        }
    }

    private fun cancelOverlayButtonDrag() {
        overlayButtonLongPressJob?.cancel()
        overlayButtonLongPressJob = null
        if (overlayButtonDragging) runnerOverlay.handleInterceptedButtonDragEnd(cancelled = true)
        overlayButtonDragging = false
        overlayButtonTouchCancelled = true
    }

    private fun resetOverlayButtonTouch() {
        if (overlayButtonDragging) runnerOverlay.handleInterceptedButtonDragEnd(cancelled = true)
        overlayButtonLongPressJob?.cancel()
        overlayButtonLongPressJob = null
        overlayButtonTouchActive = false
        overlayButtonLongPressHandled = false
        overlayButtonTouchCancelled = false
        overlayButtonDragging = false
    }

    private suspend fun pollNextSceneAfterTap(
        skipReadHold: Boolean,
        previousFingerprint: String,
        processingVersion: Long,
        scene: StoryTapHandoff.RenderedScene,
        overlayGeneration: Long
    ) {
        fun contextCurrent(): Boolean = isOverlayTapContextCurrent(processingVersion, TranslationMode.AUTO)
        if (!contextCurrent() || !storyTapHandoff.ownsScene(scene)) return
        val previousRenderGeneration = storyTapHandoff.autoRenderGeneration
        tapAdvancePolling = true
        autoTapHandoffPreviousFingerprint = previousFingerprint
        try {
            if (!skipReadHold) {
                delay(TAP_TRANSLATION_READ_HOLD_DELAY)
            }
            if (!contextCurrent() || !storyTapHandoff.ownsScene(scene) ||
                storyTapHandoff.autoRenderGeneration != previousRenderGeneration
            ) return
            if (!skipReadHold && !translationOverlay.awaitDialogueExitTail(overlayGeneration)) return
            if (!contextCurrent() || !storyTapHandoff.ownsScene(scene) ||
                storyTapHandoff.autoRenderGeneration != previousRenderGeneration
            ) return
            translationOverlay.hideForCapture()

            val deadline = SystemClock.elapsedRealtime() + NEXT_DIALOGUE_POLL_TIMEOUT
            while (SystemClock.elapsedRealtime() < deadline &&
                contextCurrent() && storyTapHandoff.ownsScene(scene)
            ) {
                processScreen(ProcessingMode.AUTO_BACKGROUND)
                if (!contextCurrent()) return
                if (translationOverlay.isShowing() &&
                    storyTapHandoff.autoRenderGeneration > previousRenderGeneration
                ) {
                    FgoLogger.debug(tag, "Next scene translated during tap handoff")
                    return
                }
                if (!storyTapHandoff.ownsScene(scene)) return
                if (translationOverlay.isShowing()) {
                    FgoLogger.debug(tag, "Tap handoff has no new render commit; hiding for next capture")
                    translationOverlay.hideForCapture()
                }
                delay(NEXT_DIALOGUE_POLL_INTERVAL)
            }
            FgoLogger.debug(tag, "Next scene handoff polling ended; normal scan will continue")
        } finally {
            if (processingVersion == stopVersion) {
                autoTapHandoffPreviousFingerprint = ""
                tapAdvancePolling = false
            }
        }
    }

    private fun canPerformGestures(): Boolean {
        return serviceInfo.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES != 0
    }

    @Suppress("NewApi")
    private suspend fun dispatchTapToFgo(x: Float, y: Float): Boolean {
        ensureRunnerWorkCurrent()
        if (!isEffectiveFgoForeground) return false
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .setDisplayId(overlayDisplay.id)
            .addStroke(GestureDescription.StrokeDescription(path, 0L, TAP_REPLAY_DURATION_MS))
            .build()

        return suspendCancellableCoroutine { cont ->
            val accepted = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                },
                null
            )
            if (!accepted && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    private fun initScreenSize() {
        val target = overlayDisplay.windowContext(this, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        val wm = target.getSystemService(WindowManager::class.java)
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
    }

    private fun String.isSupportedFgoPackage(): Boolean {
        return FgoPackages.isSupported(this)
    }

    private fun String.isEligibleForegroundTestPackage(): Boolean {
        return this != APP_PACKAGE &&
            !isSupportedFgoPackage() &&
            !isTransientSystemUiPackage() &&
            !isNonBlockingOverlayPackage()
    }

    private fun String.isUnsupportedFgoLikePackage(): Boolean {
        if (isSupportedFgoPackage()) return false
        val value = lowercase()
        return value.contains("fatego") ||
                value.contains("fategp") ||
                value.contains("fategrandorder") ||
                value.startsWith("com.aniplex.fate") ||
                value.startsWith("com.bilibili.fate") ||
                value.startsWith("com.bilibili.fgo") ||
                value.startsWith("com.komoe.fgo") ||
                value.startsWith("com.xiaomeng.fate")
    }

    private fun recordUnsupportedFgoLikePackage(packageName: String, event: AccessibilityEvent) {
        if (!packageName.isUnsupportedFgoLikePackage()) return
        val now = SystemClock.elapsedRealtime()
        val previousAt = unsupportedFgoLikePackageLoggedAt[packageName] ?: 0L
        if (now - previousAt < UNSUPPORTED_FGO_PACKAGE_LOG_COOLDOWN_MS) return
        unsupportedFgoLikePackageLoggedAt[packageName] = now
        pruneUnsupportedFgoLikePackageLogTimes(now)

        val className = event.className?.toString().orEmpty()
        val appLabel = packageLabelForDiagnostic(packageName)
        val detail = buildString {
            append("package=")
            append(packageName)
            if (className.isNotBlank()) {
                append(", class=")
                append(className)
            }
            if (appLabel.isNotBlank()) {
                append(", label=")
                append(appLabel)
            }
        }
        FgoLogger.warn(tag, "Unsupported FGO-like package detected: $detail")
        diagnosticEventStore.record(
            level = DiagnosticEventStore.LEVEL_WARNING,
            category = DiagnosticEventStore.CATEGORY_SETUP,
            eventId = "unsupported_fgo_package",
            title = "未支持的 FGO 包名",
            message = "检测到疑似 FGO，但包名不在支持列表中",
            server = SettingsRepository.normalizeGameServer(gameServer),
            detail = detail
        )
    }

    private fun pruneUnsupportedFgoLikePackageLogTimes(now: Long) {
        val iterator = unsupportedFgoLikePackageLoggedAt.entries.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().value > UNSUPPORTED_FGO_PACKAGE_LOG_COOLDOWN_MS) {
                iterator.remove()
            }
        }
    }

    private fun packageLabelForDiagnostic(packageName: String): String {
        return runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault("")
    }

    private fun String.isTransientSystemUiPackage(): Boolean {
        return OverlayDisplayPolicy.isTransientSystemUi(this)
    }

    private fun String.isNonBlockingOverlayPackage(): Boolean {
        return OverlayDisplayPolicy.isNonBlockingOverlay(this)
    }

    private fun AccessibilityEvent.isDialogueAdvanceEvent(): Boolean {
        return eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_END ||
                eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
    }

}
