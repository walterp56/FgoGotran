package com.fgogotran.speech

import android.annotation.SuppressLint
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.TextView
import androidx.core.view.doOnLayout
import com.fgogotran.data.SettingsRepository
import com.fgogotran.display.OverlayDisplay
import com.fgogotran.overlay.FgoTypefaceProvider
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Singleton
class VoiceSubtitleOverlay @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val overlayDisplay: OverlayDisplay
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    // Application resources can describe the background activity rather than this overlay's
    // landscape area. Reuse one UI context for bounds, insets, views and density/font scaling.
    private var boundWindowContext: Context? = null
    private val windowContext: Context get() = checkNotNull(boundWindowContext)
    private val windowManager get() = windowContext.getSystemService(WindowManager::class.java)
    private var stopObservingDisplay: (() -> Unit)? = null
    private val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicBoolean(false)
    private val hiddenForHistory = AtomicBoolean(false)
    private val displayGeneration = AtomicLong()
    @Volatile private var sessionCurrent: () -> Boolean = { false }
    private var touchSlop = 0 // Initialized from the UI context before the view accepts touches.
    private var callbacksRegistered = false

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) = onDisplayChanged()
        override fun onLowMemory() = Unit
    }

    private var textView: TextView? = null
    private var statusTypeface: Typeface? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var hideRunnable: Runnable? = null
    private var pendingTimeoutMs: Long? = null
    private val subtitleHistory = VoiceSubtitleHistory()
    private var statusText: String? = null

    private var fontSizeSp = SettingsRepository.DEFAULT_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP
    private var portraitPosition: Pair<Int, Int>? = null
    private var landscapePosition: Pair<Int, Int>? = null
    private var layoutScreen: SubtitleScreen? = null

    private var touchActive = false
    private var dragMoved = false
    private var dragStartRawX = 0f
    private var dragStartRawY = 0f
    private var dragStartWindowX = 0
    private var dragStartWindowY = 0

    init {
        settingsScope.launch {
            subtitleSettingsFlow().collect { settings ->
                withContext(Dispatchers.Main.immediate) {
                    applySettings(settings)
                }
            }
        }
    }

    /** Loads persisted placement before the first connection/status subtitle is displayed. */
    suspend fun prepare() {
        val settings = subtitleSettingsFlow().first()
        withContext(Dispatchers.Main.immediate) {
            applySettings(settings)
        }
    }

    fun activate(stillCurrent: () -> Boolean) {
        val epoch = displayGeneration.incrementAndGet()
        sessionCurrent = stillCurrent
        active.set(stillCurrent())
        mainHandler.post {
            if (epoch != displayGeneration.get()) return@post
            cancelScheduledHide()
            clearDisplayText()
        }
    }

    fun showPartial(text: String, targetLocale: String) {
        show(text, isFinal = false, isError = false, targetLocale = targetLocale)
    }

    fun showFinal(text: String, targetLocale: String) {
        show(text, isFinal = true, isError = false, targetLocale = targetLocale)
    }

    fun showStatus(text: String, isError: Boolean = false) {
        show(text, isFinal = true, isError = isError, timeoutMs = STATUS_TIMEOUT_MS, isStatus = true)
    }

    /** Refreshes native dp/sp sizing and placement only; does not restart the voice session. */
    fun onDisplayChanged() {
        mainHandler.post {
            val view = textView ?: return@post
            layoutScreen = null
            applyViewSizing(view)
            updateMaximumWidth(view)
            updateDisplayText(view)
            view.requestLayout()
            view.doOnLayout {
                if (textView === view) placeView(view, useConfiguredPosition = true)
            }
        }
    }

    fun hide() {
        active.set(false)
        val epoch = displayGeneration.incrementAndGet()
        mainHandler.post {
            if (epoch != displayGeneration.get()) return@post
            cancelScheduledHide()
            pendingTimeoutMs = null
            touchActive = false
            clearDisplayText()
            textView?.visibility = View.GONE
        }
    }

    fun destroy() {
        active.set(false)
        val epoch = displayGeneration.incrementAndGet()
        mainHandler.post {
            if (epoch != displayGeneration.get()) return@post
            stopObservingDisplay?.invoke()
            stopObservingDisplay = null
            detachWindow()
        }
    }

    /** Discard the previous screen's caption without restarting the live audio session. */
    private fun detachWindow() {
        if (callbacksRegistered) {
            runCatching { windowContext.unregisterComponentCallbacks(componentCallbacks) }
                .onFailure { FgoLogger.warn(tag, "Voice subtitle callback removal failed", it) }
            callbacksRegistered = false
        }
        cancelScheduledHide()
        pendingTimeoutMs = null
        touchActive = false
        clearDisplayText()
        textView?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
                .onFailure { FgoLogger.warn(tag, "Voice subtitle overlay removal failed", it) }
        }
        textView = null
        statusTypeface = null
        layoutParams = null
        layoutScreen = null
        boundWindowContext = null
    }

    /** Hides live voice subtitles while History LOG is open without interrupting MediaProjection audio. */
    fun setHistoryVisible(visible: Boolean) {
        if (hiddenForHistory.getAndSet(visible) == visible) return
        mainHandler.post {
            if (hiddenForHistory.get()) {
                textView?.visibility = View.GONE
            } else if (active.get() && sessionCurrent()) {
                val view = textView ?: return@post
                val hasContent = !statusText.isNullOrBlank() || subtitleHistory.text().isNotBlank()
                if (hasContent) {
                    view.alpha = 1f
                    view.visibility = View.VISIBLE
                    updateMaximumWidth(view)
                    updateDisplayText(view)
                    view.requestLayout()
                }
            }
        }
    }

    private fun show(
        text: String,
        isFinal: Boolean,
        isError: Boolean,
        timeoutMs: Long? = if (isFinal) FINAL_TIMEOUT_MS else null,
        isStatus: Boolean = false,
        targetLocale: String? = null
    ) {
        val safeText = text.trim()
        val captionLocale = targetLocale?.let(SettingsRepository::normalizeTargetLanguage)
        val epoch = displayGeneration.get()
        val ownerCurrent = sessionCurrent
        val ownerDisplay = overlayDisplay.generation
        if (safeText.isEmpty() || !active.get() || !ownerCurrent()) return
        mainHandler.post {
            if (epoch != displayGeneration.get() || !active.get() || !ownerCurrent()) return@post
            if (ownerDisplay != overlayDisplay.generation) return@post
            val view = ensureView() ?: return@post
            // Caption language belongs to the Azure session that produced it, not mutable UI settings.
            view.typeface = captionLocale?.let { FgoTypefaceProvider.storyTypeface(view.context, it) }
                ?: statusTypeface ?: Typeface.DEFAULT
            view.paint.isFakeBoldText = false
            // Caption fonts reserve very different bounds for unused glyphs. Use their normal
            // ascent/descent with our explicit padding; UI status text keeps its default padding.
            view.includeFontPadding = isStatus
            cancelScheduledHide()
            pendingTimeoutMs = timeoutMs
            if (isStatus) {
                subtitleHistory.clear()
                statusText = safeText
            } else {
                statusText = null
                subtitleHistory.update(safeText, isFinal)
            }
            view.setTextColor(if (isError) ERROR_TEXT_COLOR else Color.WHITE)
            // Partial and final Azure results use identical brightness to avoid visual flashing.
            view.alpha = 1f
            view.visibility = if (hiddenForHistory.get()) View.GONE else View.VISIBLE
            updateMaximumWidth(view)
            updateDisplayText(view)
            view.requestLayout()
            view.doOnLayout {
                if (textView === view && epoch == displayGeneration.get() && ownerCurrent()) {
                    placeView(view, useConfiguredPosition = false)
                }
            }
            if (!touchActive) timeoutMs?.let(::scheduleHide)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureView(): TextView? {
        textView?.let { return it }
        if (!Settings.canDrawOverlays(context)) {
            FgoLogger.warn(tag, "Cannot show voice subtitles without overlay permission")
            return null
        }
        if (stopObservingDisplay == null) stopObservingDisplay = overlayDisplay.observe(::detachWindow)
        val captionContext = runCatching {
            val display = requireNotNull(context.getSystemService(DisplayManager::class.java)
                .getDisplay(overlayDisplay.id)) { "Voice subtitle display unavailable" }
            context.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        }.onFailure {
            FgoLogger.warn(tag, "Cannot create voice subtitle window context", it)
        }.getOrNull() ?: return null
        boundWindowContext = captionContext
        val view = TextView(captionContext).apply {
            statusTypeface = typeface
            setFallbackLineSpacing(true)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            applyViewSizing(this)
            maxLines = MAX_SUBTITLE_LINES
            visibility = View.GONE
            setOnClickListener { }
            setOnTouchListener { touchedView, event -> handleTouch(touchedView, event) }
        }
        updateMaximumWidth(view)
        val params = WindowManager.LayoutParams(
            1, // Replaced by the measured content width before the first caption is drawn.
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        return runCatching {
            windowManager.addView(view, params)
            textView = view
            layoutParams = params
            layoutScreen = null
            if (!callbacksRegistered) {
                windowContext.registerComponentCallbacks(componentCallbacks)
                callbacksRegistered = true
            }
            view
        }.onFailure {
            detachWindow()
            FgoLogger.warn(tag, "Voice subtitle overlay creation failed", it)
        }.getOrNull()
    }

    private fun applyViewSizing(view: TextView) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp.toFloat())
        view.setPadding(dp(10), dp(6), dp(10), dp(6))
        view.background = GradientDrawable().apply {
            setColor(BACKGROUND_COLOR)
            cornerRadius = dp(10).toFloat()
        }
        touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
    }

    private fun handleTouch(view: View, event: MotionEvent): Boolean {
        val params = layoutParams ?: return false
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchActive = true
                dragMoved = false
                dragStartRawX = event.rawX
                dragStartRawY = event.rawY
                dragStartWindowX = params.x
                dragStartWindowY = params.y
                cancelScheduledHide()
                true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!touchActive) return false
                val dx = event.rawX - dragStartRawX
                val dy = event.rawY - dragStartRawY
                if (abs(dx) >= touchSlop || abs(dy) >= touchSlop) dragMoved = true
                moveView(view, dragStartWindowX + dx.roundToInt(), dragStartWindowY + dy.roundToInt())
                true
            }
            MotionEvent.ACTION_UP -> {
                if (!touchActive) return false
                if (!dragMoved) view.performClick()
                finishTouch(view, savePosition = dragMoved)
                true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!touchActive) return false
                finishTouch(view, savePosition = dragMoved)
                true
            }
            else -> touchActive
        }
    }

    private fun moveView(view: View, x: Int, y: Int) {
        val viewport = currentViewport()
        val position = SubtitleOverlayGeometry.clampPosition(
            x = x,
            y = y,
            viewWidth = view.width.coerceAtLeast(view.measuredWidth),
            viewHeight = view.height.coerceAtLeast(view.measuredHeight),
            screenWidth = viewport.width,
            screenHeight = viewport.height,
            insetLeft = viewport.insetLeft,
            insetTop = viewport.insetTop,
            insetRight = viewport.insetRight,
            insetBottom = viewport.insetBottom
        )
        updateWindowPosition(view, position)
    }

    private fun finishTouch(view: View, savePosition: Boolean) {
        touchActive = false
        val currentParams = layoutParams
        if (savePosition && currentParams != null) {
            moveView(view, currentParams.x, currentParams.y)
        } else {
            placeView(view, useConfiguredPosition = true)
        }
        val params = layoutParams
        if (savePosition && params != null) {
            val screen = currentScreen()
            val position = Pair(params.x, params.y)
            if (screen == SubtitleScreen.LANDSCAPE) {
                landscapePosition = position
            } else {
                portraitPosition = position
            }
            settingsScope.launch {
                settingsRepository.setLiveVoiceSubtitlePosition(
                    x = position.first,
                    y = position.second,
                    isLandscape = screen == SubtitleScreen.LANDSCAPE
                )
            }
        }
        dragMoved = false
        if (active.get() && view.visibility == View.VISIBLE) {
            pendingTimeoutMs?.let(::scheduleHide)
        }
    }

    private fun applySettings(settings: SubtitleSettings) {
        val fontChanged = fontSizeSp != settings.fontSizeSp
        val positionsChanged = portraitPosition != settings.portraitPosition ||
            landscapePosition != settings.landscapePosition
        fontSizeSp = settings.fontSizeSp
        portraitPosition = settings.portraitPosition
        landscapePosition = settings.landscapePosition
        val view = textView ?: return
        if (fontChanged) {
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSizeSp.toFloat())
        }
        if (fontChanged || positionsChanged) {
            updateMaximumWidth(view)
            updateDisplayText(view)
            view.requestLayout()
            view.doOnLayout {
                if (textView === view) placeView(view, useConfiguredPosition = true)
            }
        }
    }

    private fun subtitleSettingsFlow() = combine(
        settingsRepository.liveVoiceSubtitleFontSizeSp,
        settingsRepository.liveVoiceSubtitlePortraitPosition,
        settingsRepository.liveVoiceSubtitleLandscapePosition
    ) { size, portrait, landscape ->
        SubtitleSettings(
            fontSizeSp = SettingsRepository.normalizeLiveVoiceSubtitleFontSizeSp(size),
            portraitPosition = portrait,
            landscapePosition = landscape
        )
    }

    private fun updateMaximumWidth(view: TextView) {
        val viewport = currentViewport()
        val maximumWidth = SubtitleOverlayGeometry.maximumTextWidth(
            screenWidth = viewport.width,
            insetLeft = viewport.insetLeft,
            insetRight = viewport.insetRight,
            coverage = MAX_WIDTH_COVERAGE
        )
        if (view.maxWidth != maximumWidth) {
            FgoLogger.debug(tag, "Overlay viewport=${viewport.width}x${viewport.height}, maxWidth=$maximumWidth")
        }
        view.maxWidth = maximumWidth
    }

    private fun updateDisplayText(view: TextView) {
        val status = statusText
        if (status != null) {
            view.minWidth = 0
            view.gravity = Gravity.CENTER
            view.maxLines = MAX_STATUS_LINES
            view.ellipsize = TextUtils.TruncateAt.END
            view.text = status
            updateWindowWidth(view)
            return
        }
        // The window fits the longest displayed row; maxWidth remains only a wrapping limit.
        view.minWidth = 0
        view.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        view.maxLines = MAX_SUBTITLE_LINES
        view.ellipsize = null
        val text = subtitleHistory.text()
        if (text.isEmpty()) {
            view.text = ""
            updateWindowWidth(view)
            return
        }
        val textWidth = (view.maxWidth - view.compoundPaddingLeft - view.compoundPaddingRight)
            .coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, view.paint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(view.includeFontPadding)
            .setLineSpacing(view.lineSpacingExtra, view.lineSpacingMultiplier)
            .setUseLineSpacingFromFallbacks(view.isFallbackLineSpacing)
            .setBreakStrategy(view.breakStrategy)
            .setHyphenationFrequency(view.hyphenationFrequency)
            .build()
        // Drop the oldest visible lines, not the newest words at the end of the caption.
        val firstVisibleLine = (layout.lineCount - MAX_SUBTITLE_LINES).coerceAtLeast(0)
        // Freeze these measured row breaks before sizing the box to its content. Keeping
        // the original unbroken suffix could reflow it and hide the newest words in a third row.
        view.text = (firstVisibleLine until layout.lineCount).joinToString("\n") { line ->
            text.substring(layout.getLineStart(line), layout.getLineEnd(line)).trimEnd('\r', '\n')
        }
        updateWindowWidth(view)
    }

    private fun updateWindowWidth(view: TextView) {
        val params = layoutParams ?: return
        // WRAP_CONTENT windows can be measured at Android's preferred dialog width even when
        // TextView.maxWidth is much larger. Supply the current content width explicitly.
        val width = SubtitleOverlayGeometry.fittedWindowWidth(
            Layout.getDesiredWidth(view.text, view.paint),
            view.compoundPaddingLeft, view.compoundPaddingRight, view.maxWidth)
        if (params.width == width) return
        val previousWidth = params.width
        params.width = width
        runCatching { windowManager.updateViewLayout(view, params) }.onFailure {
            params.width = previousWidth
            FgoLogger.warn(tag, "Voice subtitle overlay resize failed", it)
        }
    }

    private fun clearDisplayText() {
        subtitleHistory.clear()
        statusText = null
        textView?.text = ""
    }

    private fun placeView(view: View, useConfiguredPosition: Boolean) {
        if (touchActive) return
        val params = layoutParams ?: return
        val viewport = currentViewport()
        val screen = currentScreen(viewport)
        val screenChanged = layoutScreen != screen
        val configuredPosition = if (screen == SubtitleScreen.LANDSCAPE) {
            landscapePosition
        } else {
            portraitPosition
        }
        val viewWidth = view.width.coerceAtLeast(view.measuredWidth)
        val viewHeight = view.height.coerceAtLeast(view.measuredHeight)
        // Keep the old reading edge as captions grow/shrink. Status text stays centered, and
        // saved drag positions still take precedence. Only the actual box is clamped to insets.
        val anchorWidth = if (statusText == null) SubtitleOverlayGeometry.maximumTextWidth(
            viewport.width, viewport.insetLeft, viewport.insetRight, MAX_WIDTH_COVERAGE
        ) else viewWidth
        val desired = when {
            useConfiguredPosition || screenChanged -> configuredPosition?.let {
                SubtitleOverlayPosition(it.first, it.second)
            } ?: defaultPosition(viewWidth, viewHeight, viewport, anchorWidth)
            configuredPosition == null -> defaultPosition(viewWidth, viewHeight, viewport, anchorWidth)
            else -> SubtitleOverlayPosition(params.x, params.y)
        }
        val clamped = SubtitleOverlayGeometry.clampPosition(
            x = desired.x,
            y = desired.y,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            screenWidth = viewport.width,
            screenHeight = viewport.height,
            insetLeft = viewport.insetLeft,
            insetTop = viewport.insetTop,
            insetRight = viewport.insetRight,
            insetBottom = viewport.insetBottom
        )
        layoutScreen = screen
        updateWindowPosition(view, clamped)
    }

    private fun defaultPosition(
        viewWidth: Int,
        viewHeight: Int,
        viewport: SubtitleViewport,
        anchorWidth: Int
    ): SubtitleOverlayPosition = SubtitleOverlayGeometry.defaultPosition(
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        screenWidth = viewport.width,
        screenHeight = viewport.height,
        insetLeft = viewport.insetLeft,
        insetTop = viewport.insetTop,
        insetRight = viewport.insetRight,
        insetBottom = viewport.insetBottom,
        topMargin = dp(TOP_MARGIN_DP),
        anchorWidth = anchorWidth
    )

    private fun updateWindowPosition(view: View, position: SubtitleOverlayPosition) {
        val params = layoutParams ?: return
        if (params.x == position.x && params.y == position.y) return
        params.x = position.x
        params.y = position.y
        runCatching { windowManager.updateViewLayout(view, params) }
            .onFailure { FgoLogger.warn(tag, "Voice subtitle overlay move failed", it) }
    }

    private fun currentViewport(): SubtitleViewport {
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
        )
        return SubtitleViewport(
            width = metrics.bounds.width(),
            height = metrics.bounds.height(),
            insetLeft = insets.left,
            insetTop = insets.top,
            insetRight = insets.right,
            insetBottom = insets.bottom
        )
    }

    private fun currentScreen(viewport: SubtitleViewport = currentViewport()): SubtitleScreen {
        return if (viewport.width >= viewport.height) {
            SubtitleScreen.LANDSCAPE
        } else {
            SubtitleScreen.PORTRAIT
        }
    }

    private fun scheduleHide(delayMs: Long) {
        cancelScheduledHide()
        val epoch = displayGeneration.get()
        val runnable = Runnable {
            if (epoch != displayGeneration.get()) return@Runnable
            clearDisplayText()
            textView?.visibility = View.GONE
            hideRunnable = null
            pendingTimeoutMs = null
        }
        hideRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelScheduledHide() {
        hideRunnable?.let(mainHandler::removeCallbacks)
        hideRunnable = null
    }

    private fun dp(value: Int): Int {
        return (value * windowContext.resources.displayMetrics.density).roundToInt()
    }

    private data class SubtitleSettings(
        val fontSizeSp: Int,
        val portraitPosition: Pair<Int, Int>?,
        val landscapePosition: Pair<Int, Int>?
    )

    private data class SubtitleViewport(
        val width: Int,
        val height: Int,
        val insetLeft: Int,
        val insetTop: Int,
        val insetRight: Int,
        val insetBottom: Int
    )

    private enum class SubtitleScreen {
        PORTRAIT,
        LANDSCAPE
    }

    private companion object {
        const val tag = "VoiceSubtitle"
        const val TOP_MARGIN_DP = 54
        const val MAX_WIDTH_COVERAGE = 0.96f
        const val MAX_SUBTITLE_LINES = 2
        const val MAX_STATUS_LINES = 3
        const val FINAL_TIMEOUT_MS = 3_200L
        const val STATUS_TIMEOUT_MS = 3_000L
        const val BACKGROUND_COLOR = 0xCC101010.toInt()
        const val ERROR_TEXT_COLOR = 0xFFFFB4AB.toInt()
    }
}
