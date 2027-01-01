package com.fgogotran.dialoguesubtitle

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.WindowManager
import android.widget.Toast
import com.fgogotran.R
import com.fgogotran.analytics.AnalyticsUsageOrigin
import com.fgogotran.analytics.AppAnalytics
import com.fgogotran.data.SettingsRepository
import com.fgogotran.data.TranslationApiProfile
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.ocr.OcrContentKind
import com.fgogotran.ocr.OcrEngine
import com.fgogotran.localization.AppLanguageManager
import com.fgogotran.subtitle.ScreenOcrWorkflowState
import com.fgogotran.translation.BattleHistoryReservation
import com.fgogotran.translation.DialogueSubtitlePlaybackContext
import com.fgogotran.translation.DialogueSubtitleReference
import com.fgogotran.translation.SessionTranslationHistory
import com.fgogotran.translation.TextNormalizer
import com.fgogotran.translation.TranslateResult
import com.fgogotran.translation.TranslationPromptProfile
import com.fgogotran.translation.TranslationTrigger
import com.fgogotran.translation.Translator
import com.fgogotran.util.FgoLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Independent voiced-panel observer. Advancing source text never cancels already captured lines. */
class DialogueSubtitleController @Inject constructor(
    private val ocr: OcrEngine,
    private val translator: Translator,
    private val workflow: ScreenOcrWorkflowState,
    private val settings: SettingsRepository,
    private val analytics: AppAnalytics,
    private val diagnosticEventStore: DiagnosticEventStore,
    private val overlayDisplay: OverlayDisplay
) {
    private data class Input(
        val rows: List<String>,
        val references: List<DialogueSubtitlePlaybackContext.Entry>,
        val contextEntry: DialogueSubtitlePlaybackContext.Entry,
        val history: BattleHistoryReservation,
        val targetLocale: String
    ) {
        val source get() = rows.joinToString("\n")
    }
    private class Delivered(val result: TranslateResult, val event: DialogueSubtitleEvent, var usageReported: Boolean = false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val assembler = DialogueSubtitleAssembler()
    private val pixels = DialogueSubtitlePixelGate()
    private val delivery = DialogueSubtitleDeliveryQueue()
    private val presentation = DialogueSubtitlePresentationState<Delivered>()
    private val requests = mutableMapOf<Long, Job>()
    private val inputs = mutableMapOf<Long, Input>()
    private val playbackContext = DialogueSubtitlePlaybackContext()
    private var overlay: DialogueSubtitleOverlay? = null
    private var stopObservingDisplay: (() -> Unit)? = null
    private var userContext: Context? = null
    private var generation = 0L
    private var observationGeneration = 0L
    private var paused = true
    private var width = 0
    private var height = 0
    private var currentTargetLocale = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    private var backlogWarned = false

    private data class SubtitleSettings(
        val locale: String,
        val apiProfile: TranslationApiProfile,
        val engine: String
    )

    fun init(context: Context) {
        userContext = context
        stopObservingDisplay?.invoke()
        fun bindWindow() {
            overlay?.destroy()
            overlay = runCatching {
                val target = overlayDisplay.windowContext(context, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                DialogueSubtitleOverlay(target)
            }.onFailure { FgoLogger.warn(TAG, "Cannot bind subtitle window", it) }.getOrNull()
        }
        stopObservingDisplay = overlayDisplay.observe(::bindWindow)
        bindWindow()
        scope.launch {
            var initialized = false
            combine(
                settings.targetLanguage, settings.apiProfile, settings.ocrEngine
            ) { locale, profile, engine ->
                SubtitleSettings(locale, profile, engine)
            }.distinctUntilChanged().collect { values ->
                if (initialized && workflow.isDialogue) reset()
                currentTargetLocale = values.locale
                initialized = true
            }
        }
    }

    fun resume() { paused = false }

    suspend fun inspect(source: Bitmap, capturedAt: Long) {
        if (paused || !workflow.isDialogue) return
        if (source.width < source.height || source.height < 240) { suspendObservation(); return }
        if (width != source.width || height != source.height) {
            observationGeneration++
            width = source.width; height = source.height
            presentation.pause(); assembler.requireFreshSnapshot()
            pixels.reset()
        }
        val version = observationGeneration
        val panel = withContext(Dispatchers.Default) {
            DialogueSubtitleLayout.panelPresent(source.width, source.height, source::getPixel)
        }
        if (version != observationGeneration || paused || !workflow.isDialogue) return
        // A bounded text backlog protects a long unattended session. Never evict captured occurrences.
        if (panel && delivery.size >= MAX_PENDING) {
            if (!backlogWarned) {
                FgoLogger.warn(TAG, "Dialogue capture paused: $MAX_PENDING captured captions await delivery; open LOG to review")
                diagnosticEventStore.record(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    category = DiagnosticEventStore.CATEGORY_APP_ERROR,
                    eventId = "dialogue_subtitle_backlog_paused",
                    title = "语音剧情字幕队列已满",
                    message = "待显示字幕达到上限，已暂停抓取新字幕",
                    mode = "DIALOGUE_SUBTITLE",
                    detail = "pending=${delivery.size}/$MAX_PENDING"
                )
                userContext?.let { Toast.makeText(AppLanguageManager.wrap(it), R.string.dialogue_subtitle_backlog, Toast.LENGTH_LONG).show() }
            }
            backlogWarned = true
            refreshCaption()
            return
        }
        backlogWarned = false
        val shouldRead = panel && withContext(Dispatchers.Default) {
            pixels.shouldRecognize(source.width, source.height, source::getPixel, capturedAt, assembler.needsConfirmation)
        }
        val rows = if (shouldRead) recognize(source) else emptyList()
        if (version != observationGeneration || paused || !workflow.isDialogue) return
        if (!panel || shouldRead) {
            if (panel && rows.isEmpty() && pixels.hasTextInk) assembler.observationUnavailable()
            else {
                val events = assembler.observe(rows, panel, capturedAt)
                // Start a blank tail when confirmation reaches the UI, not at an old capture time.
                presentation.observe(assembler.visibleSnapshot, SystemClock.elapsedRealtime(),
                    assembler.observedSnapshot, assembler.endingSnapshot)
                accept(events)
            }
            if (assembler.playbackEnded) {
                playbackContext.clear()
                pixels.reset()
                FgoLogger.debug(TAG, "Dialogue panel ended; final source window has a short render grace; other late results remain in LOG")
            }
        }
        refreshCaption()
    }

    private suspend fun recognize(source: Bitmap): List<DialogueSubtitleRow> {
        val bounds = DialogueSubtitleLayout.map(DialogueSubtitleLayout.text, source.width, source.height)
        val crop = Bitmap.createBitmap(source, bounds.left, bounds.top, bounds.width, bounds.height)
        val started = SystemClock.elapsedRealtime()
        return try {
            val result = ocr.recognize(crop, contentKind = OcrContentKind.DIALOGUE)
            val scale = bounds.height.toFloat() / DialogueSubtitleLayout.text.height
            val rows = DialogueSubtitleText.extract(result.lines.map {
                DialogueSubtitleTextLine(it.text, it.boundingBox.left / scale, it.boundingBox.top / scale,
                    it.boundingBox.right / scale, it.boundingBox.bottom / scale, it.confidence)
            })
            FgoLogger.debug(TAG, "OCR ${SystemClock.elapsedRealtime() - started}ms, rows=${rows.size}")
            rows
        } finally { if (crop !== source) crop.recycle() }
    }

    private fun accept(events: List<DialogueSubtitleEvent>) {
        for (event in events) {
            val preparedRows = event.rows.map { it.text }
            val references = playbackContext.previousEntries()
            val contextEntry = playbackContext.capture(preparedRows.joinToString(""))
            val targetLocale = currentTargetLocale
            inputs[event.id] = Input(preparedRows, references, contextEntry,
                SessionTranslationHistory.reserveDialogueSubtitleEntry("dialogue:$generation:${event.id}", event.source, targetLocale),
                targetLocale)
            delivery.enqueue(event)
            FgoLogger.debug(TAG, "Queued ${event.id}, backlog=${delivery.size}: ${event.source}")
        }
        pumpTranslations()
    }

    private fun pumpTranslations() {
        while (requests.size < 2) {
            val event = delivery.nextTranslation() ?: break
            val input = inputs[event.id] ?: break
            val version = generation
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val started = SystemClock.elapsedRealtime()
                    val result = if (DialogueSubtitleText.isExpressivePunctuationOnly(input.source)) {
                        TranslateResult(input.source, "source-punctuation", true,
                            targetLocale = input.targetLocale, trustedForContext = false, countsAsUsage = false,
                            dialogueSubtitleRows = input.rows)
                    } else {
                        // Read completed translations on Main before starting the request. A slower
                        // earlier request can still contribute its Japanese without blocking this one.
                        val references = input.references.map { DialogueSubtitleReference(it.japanese, it.translation) }
                        withContext(Dispatchers.IO) {
                            translator.translate(input.source, maxTokens = 512,
                                preserveRubyMeaning = TextNormalizer.hasRubyAnnotations(input.source),
                                promptProfile = TranslationPromptProfile.DIALOGUE_SUBTITLE,
                                subtitleReferences = references, subtitleRowCount = input.rows.size)
                        }
                    }
                    if (version != generation || !workflow.isDialogue) return@launch
                    if (result.isFailure || result.backend == "none" || result.translatedText.isBlank()) {
                        recordFailure(input)
                        FgoLogger.warn(TAG, "Translation failed for captured occurrence ${event.id}; source retained in diagnostic log")
                    } else {
                        val translatedRows = result.dialogueSubtitleRows.ifEmpty {
                            if (event.rows.size == 1) listOf(DialogueSubtitleStyle.displayText(result.translatedText)) else emptyList()
                        }
                        SessionTranslationHistory.completeDialogueSubtitleEntry(input.history, result.translatedText, result.targetLocale)
                        if (translatedRows.size == event.rows.size && translatedRows.all(String::isNotBlank)) {
                            playbackContext.complete(input.contextEntry, result)
                            presentation.complete(event, translatedRows, Delivered(result, event), SystemClock.elapsedRealtime())
                        } else FgoLogger.warn(TAG, "Row alignment unavailable for ${event.id}; translation retained in LOG")
                        FgoLogger.debug(TAG, "Translation ready ${event.id}: ${SystemClock.elapsedRealtime() - started}ms, cache=${result.cached}")
                    }
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) {
                    if (version == generation) {
                        recordFailure(input)
                    }
                    FgoLogger.warn(TAG, "Dialogue subtitle request failed: ${event.id}", error)
                } finally {
                    if (version == generation) {
                        delivery.complete(event.id)
                        requests.remove(event.id); inputs.remove(event.id)
                        pumpTranslations(); refreshCaption()
                    }
                }
            }
            requests[event.id] = job
            job.start()
        }
    }

    fun refreshCaption() {
        val now = SystemClock.elapsedRealtime()
        if (paused || !workflow.isDialogue || TranslationTrigger.isUiBlockingOcr() || width <= 0 || height <= 0) {
            overlay?.hide(); return
        }
        val rows = presentation.candidate(now)
        if (rows.isEmpty()) { overlay?.hide(); return }
        val version = generation
        overlay?.show(rows.map { DialogueSubtitleRenderRow(it.id, it.slot, it.text, it.value.result.targetLocale) }, width, height) {
            if (!paused && workflow.isDialogue && !TranslationTrigger.isUiBlockingOcr() &&
                version == generation && presentation.markDrawn(rows, SystemClock.elapsedRealtime())) {
                for (delivered in rows.map { it.value }.distinct()) {
                    if (!delivered.usageReported) {
                        delivered.usageReported = true
                        analytics.reportTranslationDisplayed(AnalyticsUsageOrigin(SettingsRepository.GAME_SERVER_JP), listOf(delivered.result))
                        FgoLogger.debug(TAG, "Rendered ${delivered.event.id}: ${SystemClock.elapsedRealtime() - delivered.event.startedAt}ms, cache=${delivered.result.cached}")
                    }
                }
            }
        }
    }

    fun observationUnavailable() { assembler.observationUnavailable(); refreshCaption() }

    /** Retain the captured Japanese for troubleshooting, but never render/count an error as translation. */
    private fun recordFailure(input: Input) {
        userContext?.let {
            SessionTranslationHistory.completeDialogueSubtitleEntry(input.history,
                AppLanguageManager.wrap(it).getString(R.string.dialogue_subtitle_failed),
                input.targetLocale, isFailure = true)
        }
    }

    fun pause() {
        if (paused) return
        paused = true; observationGeneration++
        accept(assembler.suspendContinuations(SystemClock.elapsedRealtime()))
        assembler.requireFreshSnapshot(); presentation.pause(); pixels.reset()
        refreshCaption()
    }
    fun suspendObservation() {
        pause()
        assembler.clear(); playbackContext.clear(); pixels.reset()
        width = 0; height = 0
    }
    fun reset() {
        generation++; observationGeneration++; paused = true
        requests.values.toList().forEach { it.cancel() }
        requests.clear(); inputs.clear(); delivery.clear(); presentation.clear(); assembler.clear(); playbackContext.clear(); pixels.reset()
        width = 0; height = 0; backlogWarned = false
        overlay?.hide()
    }
    fun destroy() {
        stopObservingDisplay?.invoke()
        stopObservingDisplay = null
        reset()
        overlay?.destroy()
        overlay = null
        userContext = null
        scope.cancel()
    }

    companion object { private const val TAG = "DialogueSubtitle"; private const val MAX_PENDING = 256 }
}
