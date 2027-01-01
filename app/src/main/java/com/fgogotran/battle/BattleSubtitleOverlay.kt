package com.fgogotran.battle

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.view.doOnPreDraw
import com.fgogotran.data.SettingsRepository
import com.fgogotran.overlay.FgoTypefaceProvider
import com.fgogotran.overlay.FgoViewportGeometry
import com.fgogotran.overlay.StoryBackgroundStyle
import com.fgogotran.util.FgoLogger
import kotlin.math.ceil

/** Main-thread-only, touch-transparent battle caption placed entirely above the OCR band. */
class BattleSubtitleOverlay(private val context: Context) {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var view: BattleCaptionView? = null
    private var params: WindowManager.LayoutParams? = null
    private var fadeStartMs = 0L
    private var fadeDurationMs = 0L
    private var fadeFromAlpha = 0f
    private var fadeToAlpha = 0f
    private var fadeVersion = 0L
    private var fadingOut = false
    private val fadeTick = object : Runnable {
        override fun run() {
            val target = view ?: return
            if (fadeVersion != drawVersion || fadeDurationMs <= 0L) return
            val elapsed = (SystemClock.uptimeMillis() - fadeStartMs).coerceAtLeast(0L)
            val linear = (elapsed.toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
            val eased = if (fadeToAlpha >= fadeFromAlpha) {
                1f - (1f - linear) * (1f - linear) // Ease-out fade-in
            } else {
                linear * linear // Ease-in fade-out
            }
            target.alpha = fadeFromAlpha + (fadeToAlpha - fadeFromAlpha) * eased
            if (linear < 1f) {
                mainHandler.postDelayed(this, FADE_FRAME_MS)
            } else {
                if (fadingOut && fadeVersion == drawVersion) {
                    fadingOut = false
                    target.visibility = View.GONE
                }
            }
        }
    }
    private var lastText = ""
    private var lastTargetLocale: String? = null
    private var lastWidth = 0
    private var lastHeight = 0
    private var drawVersion = 0L
    private var drawn = false
    private var onVisible: (() -> Unit)? = null

    @SuppressLint("RtlHardcoded") // x/y are physical screenshot coordinates, not reading-direction offsets.
    fun show(text: String, targetLocale: String, screenWidth: Int, screenHeight: Int, onVisible: () -> Unit): Boolean {
        val normalizedLocale = SettingsRepository.normalizeTargetLanguage(targetLocale)
        val subtitle = BattleLayout.map(BattleLayout.subtitle, screenWidth, screenHeight)
        val viewport = FgoViewportGeometry.viewport(screenWidth, screenHeight)
        val scale = viewport.height / 1080f
        if (scale <= 0f || subtitle.width <= 0 || viewport.width <= 0) {
            hide(immediate = true)
            return false
        }
        val label = view ?: BattleCaptionView(context).also { view = it }
        this.onVisible = onVisible
        if (!fadingOut && lastText == text && lastTargetLocale == normalizedLocale &&
            lastWidth == screenWidth && lastHeight == screenHeight &&
            label.visibility == View.VISIBLE && params != null) {
            if (drawn) onVisible()
            return true
        }
        val version = ++drawVersion
        drawn = false
        val wasVisible = label.visibility == View.VISIBLE && label.alpha > 0.05f
        cancelFade()
        fadingOut = false

        val english = normalizedLocale == SettingsRepository.TARGET_LANGUAGE_ENGLISH
        val displayText = BattleSubtitleStyle.displayText(text, english = english)
        if (displayText.isBlank()) {
            hide(immediate = true)
            return false
        }
        val typeface = FgoTypefaceProvider.storyTypeface(context, normalizedLocale)
        val textSize = BattleSubtitleStyle.textSizePx(screenWidth, screenHeight, english = english)
        val prepared = label.prepare(
            displayText = displayText,
            typeface = typeface,
            textSize = textSize,
            english = english,
            scale = scale,
            maxTextWidthPx = subtitle.width.toFloat(),
            maxWindowWidthPx = viewport.width
        )
        if (!prepared) {
            hide(immediate = true)
            return false
        }

        lastText = text
        lastTargetLocale = normalizedLocale
        lastWidth = screenWidth
        lastHeight = screenHeight

        val windowWidth = label.windowWidthPx
        val windowHeight = label.windowHeightPx
        label.measure(
            View.MeasureSpec.makeMeasureSpec(windowWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(windowHeight, View.MeasureSpec.EXACTLY)
        )
        val layout = params ?: WindowManager.LayoutParams(
            windowWidth, windowHeight,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val bottomGap = (BOTTOM_GAP_REF * scale).toInt()
        layout.width = windowWidth
        layout.height = windowHeight
        layout.x = (viewport.left + (viewport.width - windowWidth) / 2).coerceAtLeast(0)
        layout.y = (subtitle.top - windowHeight - bottomGap).coerceAtLeast(viewport.top)
        // Never cover source text, even if an unexpected response is excessively long.
        if (layout.y + windowHeight >= subtitle.top) {
            hide(immediate = true)
            return false
        }
        label.visibility = View.VISIBLE
        label.invalidate()
        try {
            if (params == null) manager.addView(label, layout) else manager.updateViewLayout(label, layout)
            params = layout
            startFadeIn(label, wasVisible)
            label.doOnPreDraw {
                label.post {
                    if (version == drawVersion && !fadingOut && label.isShown && label.isAttachedToWindow) {
                        drawn = true
                        this.onVisible?.invoke()
                    }
                }
            }
            return true
        } catch (error: Exception) {
            hide(immediate = true)
            FgoLogger.warn("BattleSubtitle", "Cannot display battle subtitle", error)
            return false
        }
    }

    fun hide(immediate: Boolean = false) {
        lastText = ""
        lastTargetLocale = null
        drawn = false
        onVisible = null
        val version = ++drawVersion
        cancelFade()
        val currentView = view ?: return
        if (immediate || currentView.visibility != View.VISIBLE || currentView.alpha <= 0.01f) {
            fadingOut = false
            currentView.alpha = 0f
            currentView.visibility = View.GONE
            return
        }
        fadingOut = true
        startFade(currentView, fromAlpha = currentView.alpha, toAlpha = 0f, durationMs = FADE_OUT_MS, version = version)
    }

    fun destroy() {
        hide(immediate = true)
        if (params != null) view?.let { runCatching { manager.removeViewImmediate(it) } }
        view = null
        params = null
        lastText = ""
    }

    private fun startFadeIn(target: View, wasVisible: Boolean) {
        val startAlpha = if (wasVisible) minOf(target.alpha, REPLACE_START_ALPHA) else 0f
        val durationMs = if (wasVisible) REPLACE_FADE_MS else FADE_IN_MS
        startFade(target, fromAlpha = startAlpha, toAlpha = 1f, durationMs = durationMs, version = drawVersion)
    }

    private fun startFade(target: View, fromAlpha: Float, toAlpha: Float, durationMs: Long, version: Long) {
        cancelFade()
        fadeFromAlpha = fromAlpha
        fadeToAlpha = toAlpha
        fadeDurationMs = durationMs
        fadeStartMs = SystemClock.uptimeMillis()
        fadeVersion = version
        target.alpha = fromAlpha
        mainHandler.postDelayed(fadeTick, FADE_FRAME_MS)
    }

    private fun cancelFade() {
        mainHandler.removeCallbacks(fadeTick)
        fadeDurationMs = 0L
    }

    /**
     * Native-FGO-style battle subtitle view: horizontal dark ribbon with proportional soft top/bottom
     * edge fade (~5% of bar height, matching native FGO's stretched sprite) and smooth left/right
     * fade-out, balanced left-aligned centered block with hanging opening quotes, soft dark halo +
     * bottom-right drop shadow, and uniform bright white battle subtitle ink.
     */
    internal class BattleCaptionView(context: Context) : View(context) {
        private data class PlannedLine(
            val text: String,
            val xOffset: Float,
            val inkLeft: Int,
            val inkTop: Int,
            val inkBottom: Int,
            val width: Float
        )

        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.LEFT
            isSubpixelText = true
            isLinearText = true
            isFakeBoldText = false
        }
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = SCRIM_COLOR
        }

        private var lines: List<PlannedLine> = emptyList()
        private var baselines: FloatArray = FloatArray(0)
        private var blockLeft = 0f
        private var renderScale = 1f
        private var renderTextSize = 0f
        private val drawRect = RectF()
        private val opaqueCore = RectF()

        var windowWidthPx: Int = 0
            private set
        var windowHeightPx: Int = 0
            private set
        val plannedLines: List<String>
            get() = lines.map(PlannedLine::text)

        fun prepare(
            displayText: String,
            typeface: android.graphics.Typeface?,
            textSize: Float,
            english: Boolean,
            scale: Float,
            maxTextWidthPx: Float,
            maxWindowWidthPx: Int
        ): Boolean {
            if (displayText.isBlank() || textSize <= 0f || scale <= 0f || maxTextWidthPx <= 0f || maxWindowWidthPx <= 0) {
                lines = emptyList()
                return false
            }
            textPaint.typeface = typeface ?: android.graphics.Typeface.DEFAULT
            textPaint.textSize = textSize
            val rawLines = BattleSubtitleStyle.planLines(
                text = displayText,
                maxWidthPx = maxTextWidthPx,
                english = english,
                measureText = textPaint::measureText
            )
            if (rawLines.isEmpty()) return false

            val ink = Rect()
            val rawMetrics = rawLines.map { line ->
                textPaint.getTextBounds(line, 0, line.length, ink)
                val advance = textPaint.measureText(line)
                val width = maxOf(advance, ink.right.toFloat()) - minOf(0, ink.left)
                Triple(line, Rect(ink), width)
            }
            var hangingIndent = if (BattleSubtitleStyle.hasHangingOpeningQuote(rawLines, english = english)) {
                textPaint.measureText(rawLines[0], 0, 1) * HANGING_QUOTE_RATIO
            } else {
                0f
            }
            if (hangingIndent > 0f) {
                val maxIndented = rawMetrics.drop(1)
                    .filterNot { it.first.firstOrNull()?.let(BattleSubtitleStyle::isOpeningQuote) == true }
                    .maxOfOrNull { it.third } ?: 0f
                hangingIndent = hangingIndent.coerceAtMost((maxTextWidthPx - maxIndented).coerceAtLeast(0f))
            }

            val planned = rawMetrics.mapIndexed { index, (line, bounds, width) ->
                val indent = if (index > 0 && line.firstOrNull()?.let(BattleSubtitleStyle::isOpeningQuote) != true) {
                    hangingIndent
                } else {
                    0f
                }
                val leftShift = -minOf(0, bounds.left).toFloat()
                PlannedLine(
                    text = line,
                    xOffset = indent + leftShift,
                    inkLeft = bounds.left,
                    inkTop = bounds.top,
                    inkBottom = bounds.bottom,
                    width = width
                )
            }

            val blockWidth = planned.maxOf { it.xOffset + it.width }.coerceAtLeast(1f)
            val corePadX = CORE_PAD_X_REF * scale
            val featherX = FEATHER_X_REF * scale
            val padY = PAD_Y_REF * scale
            val shadowPad = SHADOW_OFFSET_REF * scale

            val totalWidth = ceil(blockWidth + (corePadX + featherX) * 2f + shadowPad)
                .toInt().coerceIn(1, maxWindowWidthPx)
            val pitch = textSize * BattleSubtitleStyle.LINE_PITCH_RATIO
            val firstTop = padY
            val firstBase = firstTop - planned.first().inkTop
            val computedBaselines = FloatArray(planned.size) { i -> firstBase + i * pitch }
            val inkBottom = planned.indices.maxOf { i -> computedBaselines[i] + planned[i].inkBottom }
            val totalHeight = ceil(inkBottom + shadowPad + padY).toInt().coerceAtLeast(1)

            lines = planned
            baselines = computedBaselines
            blockLeft = ((totalWidth - blockWidth) * 0.5f).coerceAtLeast(0f)
            renderScale = scale
            renderTextSize = textSize
            windowWidthPx = totalWidth
            windowHeightPx = totalHeight
            contentDescription = rawLines.joinToString("\n")

            drawRect.set(0f, 0f, totalWidth.toFloat(), totalHeight.toFloat())
            val effectiveFeatherX = minOf(featherX, ((totalWidth - blockWidth) * 0.5f).coerceAtLeast(0f))
            val maxSafeFeatherY = (totalHeight * 0.25f).coerceAtLeast(0f)
            val effectiveFeatherY = (totalHeight * FEATHER_Y_RATIO).coerceIn(
                minOf(MIN_FEATHER_Y_REF * scale, maxSafeFeatherY),
                minOf(MAX_FEATHER_Y_REF * scale, maxSafeFeatherY)
            )
            // Proportional tight top/bottom fade (~4.8 px on 1-line, ~8.6 px on 2-line) matches
            // native FGO's vertically stretched ribbon texture, paired with smooth side fades.
            opaqueCore.set(
                effectiveFeatherX,
                effectiveFeatherY,
                (totalWidth - effectiveFeatherX).coerceAtLeast(effectiveFeatherX),
                (totalHeight - effectiveFeatherY).coerceAtLeast(effectiveFeatherY)
            )
            return true
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(windowWidthPx, windowHeightPx)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (lines.isEmpty() || windowWidthPx <= 0 || windowHeightPx <= 0) return

            val checkpoint = canvas.saveLayer(drawRect, null)
            try {
                canvas.drawRect(drawRect, scrimPaint)
                StoryBackgroundStyle.applyFeatherMask(canvas, drawRect, opaqueCore)
            } finally {
                canvas.restoreToCount(checkpoint)
            }

            textPaint.textSize = renderTextSize
            val haloBlur = HALO_BLUR_REF * renderScale
            val shadowBlur = SHADOW_BLUR_REF * renderScale
            val shadowOffset = SHADOW_OFFSET_REF * renderScale

            for (i in lines.indices) {
                val line = lines[i]
                val x = blockLeft + line.xOffset
                val y = baselines[i]

                // Pass 1: subtle soft dark halo all around for readability over bright battle VFX.
                textPaint.shader = null
                textPaint.color = HALO_COLOR
                textPaint.setShadowLayer(haloBlur, 0f, 0f, HALO_SHADOW_COLOR)
                canvas.drawText(line.text, x, y, textPaint)

                // Pass 2: crisp native FGO bottom-right drop shadow.
                textPaint.color = DROP_SHADOW_COLOR
                textPaint.setShadowLayer(shadowBlur, shadowOffset, shadowOffset, DROP_SHADOW_COLOR)
                canvas.drawText(line.text, x, y, textPaint)

                // Pass 3: crisp uniform white ink matching native FGO battle subtitles (no lower-half dim).
                textPaint.clearShadowLayer()
                textPaint.color = TEXT_COLOR
                canvas.drawText(line.text, x, y, textPaint)
            }
        }
    }

    companion object {
        internal const val FADE_IN_MS = 140L
        internal const val FADE_OUT_MS = 180L
        private const val FADE_FRAME_MS = 16L
        private const val REPLACE_FADE_MS = 110L
        private const val REPLACE_START_ALPHA = 0.35f

        private const val BOTTOM_GAP_REF = 4f
        private const val CORE_PAD_X_REF = 44f
        private const val FEATHER_X_REF = 200f
        private const val PAD_Y_REF = 24f
        private const val FEATHER_Y_RATIO = 0.05f
        private const val MIN_FEATHER_Y_REF = 4f
        private const val MAX_FEATHER_Y_REF = 10f
        private const val HANGING_QUOTE_RATIO = 0.52f

        private const val HALO_BLUR_REF = 2.4f
        private const val SHADOW_BLUR_REF = 1.6f
        private const val SHADOW_OFFSET_REF = 2.2f

        private val SCRIM_COLOR = Color.argb(153, 0, 0, 0)
        private val HALO_COLOR = Color.argb(160, 0, 0, 0)
        private val HALO_SHADOW_COLOR = Color.argb(175, 0, 0, 0)
        private val DROP_SHADOW_COLOR = Color.argb(230, 0, 0, 0)
        private const val TEXT_COLOR = Color.WHITE
    }
}
