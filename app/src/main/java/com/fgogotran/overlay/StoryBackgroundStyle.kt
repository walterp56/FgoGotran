package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Native FGO story-UI background sampling and rendering helpers for speaker nameplates,
 * dialogue boxes, and vertical silver story-ink sheen.
 *
 * All adaptive paths require opaque FGO-blue pixels in the source screenshot; transparent
 * or synthetic test bitmaps (including the Settings playback preview card) fall back cleanly
 * to the legacy flat colors without seams.
 */
internal object StoryBackgroundStyle {
    /** Vertical silver sheen measured on native FGO neutral story ink (mean = 218). */
    val SILVER_GRADIENT_TOP: Int = Color.rgb(245, 245, 245)
    val SILVER_GRADIENT_BOTTOM: Int = Color.rgb(191, 191, 191)
    private const val SILVER_TOP_OFFSET = 0.80f
    private const val SILVER_BOTTOM_OFFSET = 0.12f
    private const val SILVER_MIDPOINT_OFFSET = (SILVER_TOP_OFFSET - SILVER_BOTTOM_OFFSET) * 0.5f

    /** Native FGO dialogue horizontal scanline period in 1080p reference pixels. */
    const val SCANLINE_PERIOD_REF = 6.92f
    private const val CANONICAL_SCANLINE_PEAK_REF = 877.0f
    private const val MIN_SCANLINE_LOCK_AMPLITUDE = 2.0

    // Outward soft-feather skirts (1080p reference pixels), always clamped inside panelBox.
    const val DIALOGUE_FEATHER_LEFT_REF = 10f
    const val DIALOGUE_FEATHER_TOP_REF = 8f
    const val DIALOGUE_FEATHER_RIGHT_REF = 24f
    const val DIALOGUE_FEATHER_BOTTOM_REF = 8f
    const val NAME_FEATHER_RIGHT_REF = 24f
    const val NAME_FEATHER_VERTICAL_REF = 4f

    private const val MIN_NAME_BAND_SAMPLES = 6
    private const val MIN_DIALOGUE_BAND_SAMPLES = 8

    // Subtle scanline highlight/shade tints matching FGO's +/-2 R, +/-4 G, +/-5 B wave.
    private val SCANLINE_PEAK_TINT = Color.argb(13, 145, 205, 255)
    private val SCANLINE_TROUGH_TINT = Color.argb(18, 0, 10, 26)

    // Native FGO's three fixed bottom-right 45-degree rotated blue squares (1920x1080 ref coords).
    private data class CornerDiamond(val cxRef: Float, val cyRef: Float, val radiusRef: Float)

    private const val CORNER_DIAMOND_MIN_X_REF = 1430f
    private val DIALOGUE_CORNER_DIAMONDS = arrayOf(
        CornerDiamond(cxRef = 1519.0f, cyRef = 1043.0f, radiusRef = 88.0f),
        CornerDiamond(cxRef = 1637.0f, cyRef = 964.5f, radiusRef = 58.5f),
        CornerDiamond(cxRef = 1715.5f, cyRef = 1045.5f, radiusRef = 47.0f)
    )
    private val CORNER_DIAMOND_TINT = Color.argb(40, 30, 115, 255)

    sealed class Nameplate {
        data object LegacyFlat : Nameplate()
        data class Adaptive(val upperColor: Int, val lowerColor: Int) : Nameplate()
    }

    sealed class Dialogue {
        data object LegacyFlat : Dialogue()
        data class Adaptive(
            val topColor: Int,
            val bottomColor: Int,
            val scanlinePeriodPx: Float,
            val scanlinePhasePx: Float,
            val viewportLeft: Float = 0f,
            val viewportTop: Float = 0f,
            val scale: Float = 1f
        ) : Dialogue()
    }

    /**
     * Apply the vertical silver gradient only when the rendered glyph ink spans the gradient's
     * midpoint (`baseline - 0.34 * textSize`). Baseline-only punctuation such as `"…"` stays
     * crisp at flat `FGO_TEXT_COLOR` (218) instead of darkening to ~200.
     */
    fun shouldApplyVerticalSilverGradient(
        inkTop: Float,
        inkBottom: Float,
        baseline: Float,
        textSize: Float
    ): Boolean {
        if (textSize <= 0f || inkBottom <= inkTop) return false
        val midpoint = baseline - textSize * SILVER_MIDPOINT_OFFSET
        return inkTop <= midpoint && inkBottom >= midpoint
    }

    fun verticalSilverShader(baseline: Float, textSize: Float): LinearGradient =
        LinearGradient(
            0f,
            baseline - textSize * SILVER_TOP_OFFSET,
            0f,
            baseline + textSize * SILVER_BOTTOM_OFFSET,
            SILVER_GRADIENT_TOP,
            SILVER_GRADIENT_BOTTOM,
            Shader.TileMode.CLAMP
        )

    /**
     * Samples native FGO's two-band nameplate background from text-free upper and lower strips
     * strictly within the detected native blue banner.
     */
    fun sampleNameplate(
        source: Bitmap,
        plateLeft: Float,
        plateTop: Float,
        plateRight: Float,
        plateBottom: Float,
        detectedPlateRight: Float,
        scale: Float
    ): Nameplate {
        if (!canReadPixels(source)) return Nameplate.LegacyFlat
        val maxX = source.width - 1
        val maxY = source.height - 1
        val xStart = (plateLeft + 4f * scale).roundToInt().coerceIn(0, maxX)
        val xEnd = (minOf(plateRight, detectedPlateRight) - 4f * scale).roundToInt().coerceIn(xStart, maxX)
        if (xEnd - xStart < 4) return Nameplate.LegacyFlat

        val sampleCount = 20
        val upperYs = intArrayOf(
            (plateTop + 3f * scale).roundToInt().coerceIn(0, maxY),
            (plateTop + 7f * scale).roundToInt().coerceIn(0, maxY)
        )
        val lowerYs = intArrayOf(
            (plateBottom - 8f * scale).roundToInt().coerceIn(0, maxY),
            (plateBottom - 4f * scale).roundToInt().coerceIn(0, maxY)
        )

        val upperR = IntArray(sampleCount * upperYs.size)
        val upperG = IntArray(upperR.size)
        val upperB = IntArray(upperR.size)
        var upperN = 0

        val lowerR = IntArray(sampleCount * lowerYs.size)
        val lowerG = IntArray(lowerR.size)
        val lowerB = IntArray(lowerR.size)
        var lowerN = 0

        val spanX = (xEnd - xStart).toFloat()
        for (i in 0 until sampleCount) {
            val x = (xStart + spanX * i / (sampleCount - 1)).roundToInt().coerceIn(xStart, xEnd)
            for (y in upperYs) {
                val pixel = source.getPixel(x, y)
                if (isFgoNameplateBlue(pixel)) {
                    upperR[upperN] = Color.red(pixel)
                    upperG[upperN] = Color.green(pixel)
                    upperB[upperN] = Color.blue(pixel)
                    upperN++
                }
            }
            for (y in lowerYs) {
                val pixel = source.getPixel(x, y)
                if (isFgoNameplateBlue(pixel)) {
                    lowerR[lowerN] = Color.red(pixel)
                    lowerG[lowerN] = Color.green(pixel)
                    lowerB[lowerN] = Color.blue(pixel)
                    lowerN++
                }
            }
        }

        val upper = if (upperN >= MIN_NAME_BAND_SAMPLES) medianRgb(upperR, upperG, upperB, upperN) else null
        val lower = if (lowerN >= MIN_NAME_BAND_SAMPLES) medianRgb(lowerR, lowerG, lowerB, lowerN) else null
        if (upper == null && lower == null) return Nameplate.LegacyFlat

        val resolvedUpper = upper ?: deriveUpperNameplateFromLower(requireNotNull(lower))
        val resolvedLower = lower ?: deriveLowerNameplateFromUpper(resolvedUpper)
        return Nameplate.Adaptive(resolvedUpper, resolvedLower)
    }

    /**
     * Expands [clearBox] outward by the dialogue feather skirt, clamped strictly inside [panelBox].
     */
    fun dialogueDrawBox(clearBox: RectF, panelBox: RectF, scale: Float): RectF = RectF(
        (clearBox.left - DIALOGUE_FEATHER_LEFT_REF * scale).coerceAtLeast(panelBox.left),
        (clearBox.top - DIALOGUE_FEATHER_TOP_REF * scale).coerceAtLeast(panelBox.top),
        (clearBox.right + DIALOGUE_FEATHER_RIGHT_REF * scale).coerceAtMost(panelBox.right),
        (clearBox.bottom + DIALOGUE_FEATHER_BOTTOM_REF * scale).coerceAtMost(panelBox.bottom)
    )

    /**
     * Samples native FGO's semi-transparent dialogue navy gradient around [drawBox] and locks
     * onto the horizontal scanline phase using the text-free left margin of [panelBox].
     */
    fun sampleDialogue(
        source: Bitmap,
        drawBox: RectF,
        panelBox: RectF,
        viewportTop: Float,
        scale: Float,
        viewportLeft: Float = 0f
    ): Dialogue {
        if (!canReadPixels(source) || scale <= 0f) return Dialogue.LegacyFlat
        val maxX = source.width - 1
        val maxY = source.height - 1

        val xMin = (drawBox.left - 32f * scale).coerceAtLeast(panelBox.left + 20f * scale).roundToInt().coerceIn(0, maxX)
        val xMax = (drawBox.right + 32f * scale).coerceAtMost(panelBox.right - 20f * scale).roundToInt().coerceIn(xMin, maxX)
        if (xMax - xMin < 4) return Dialogue.LegacyFlat

        val sampleCount = 16
        val quarterPeriod = SCANLINE_PERIOD_REF * 0.25f
        val topYs = intArrayOf(
            (panelBox.top + 10f * scale).roundToInt().coerceIn(0, maxY),
            (panelBox.top + (10f + quarterPeriod) * scale).roundToInt().coerceIn(0, maxY),
            (panelBox.top + (10f + quarterPeriod * 2f) * scale).roundToInt().coerceIn(0, maxY),
            (panelBox.top + (10f + quarterPeriod * 3f) * scale).roundToInt().coerceIn(0, maxY)
        )
        val bottomYs = intArrayOf(
            (panelBox.bottom - (10f + quarterPeriod * 3f) * scale).roundToInt().coerceIn(0, maxY),
            (panelBox.bottom - (10f + quarterPeriod * 2f) * scale).roundToInt().coerceIn(0, maxY),
            (panelBox.bottom - (10f + quarterPeriod) * scale).roundToInt().coerceIn(0, maxY),
            (panelBox.bottom - 10f * scale).roundToInt().coerceIn(0, maxY)
        )

        val topR = IntArray(sampleCount * topYs.size)
        val topG = IntArray(topR.size)
        val topB = IntArray(topR.size)
        var topN = 0

        val botR = IntArray(sampleCount * bottomYs.size)
        val botG = IntArray(botR.size)
        val botB = IntArray(botR.size)
        var botN = 0

        val spanX = (xMax - xMin).toFloat()
        for (i in 0 until sampleCount) {
            val x = (xMin + spanX * i / (sampleCount - 1)).roundToInt().coerceIn(xMin, xMax)
            for (y in topYs) {
                val pixel = source.getPixel(x, y)
                if (isFgoDialogueBlue(pixel)) {
                    topR[topN] = Color.red(pixel)
                    topG[topN] = Color.green(pixel)
                    topB[topN] = Color.blue(pixel)
                    topN++
                }
            }
            for (y in bottomYs) {
                val pixel = source.getPixel(x, y)
                if (isFgoDialogueBlue(pixel)) {
                    botR[botN] = Color.red(pixel)
                    botG[botN] = Color.green(pixel)
                    botB[botN] = Color.blue(pixel)
                    botN++
                }
            }
        }

        val top = if (topN >= MIN_DIALOGUE_BAND_SAMPLES) trimmedMeanRgb(topR, topG, topB, topN) else null
        val bottom = if (botN >= MIN_DIALOGUE_BAND_SAMPLES) trimmedMeanRgb(botR, botG, botB, botN) else null
        if (top == null && bottom == null) return Dialogue.LegacyFlat

        val resolvedTop = top ?: shiftRgb(requireNotNull(bottom), +4, +7, +11)
        val resolvedBottom = bottom ?: shiftRgb(resolvedTop, -4, -7, -11)
        val periodPx = SCANLINE_PERIOD_REF * scale
        val phasePx = detectScanlinePhase(source, panelBox, viewportTop, scale, periodPx)
        return Dialogue.Adaptive(
            topColor = resolvedTop,
            bottomColor = resolvedBottom,
            scanlinePeriodPx = periodPx,
            scanlinePhasePx = phasePx,
            viewportLeft = viewportLeft,
            viewportTop = viewportTop,
            scale = scale
        )
    }

    fun drawNameplateBackground(
        canvas: Canvas,
        drawRect: RectF,
        opaqueCore: RectF,
        style: Nameplate,
        fallbackPaint: Paint,
        scale: Float
    ) {
        if (drawRect.width() <= 0f || drawRect.height() <= 0f) return
        if (style !is Nameplate.Adaptive) {
            canvas.drawRoundRect(drawRect, 8f * scale, 8f * scale, fallbackPaint)
            return
        }
        val checkpoint = canvas.saveLayer(drawRect, null)
        try {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    drawRect.top,
                    0f,
                    drawRect.bottom,
                    intArrayOf(style.upperColor, style.upperColor, style.lowerColor, style.lowerColor),
                    floatArrayOf(0f, 0.67f, 0.76f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(drawRect, fillPaint)
            applyFeatherMask(canvas, drawRect, opaqueCore)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    fun drawDialogueBackground(
        canvas: Canvas,
        drawBox: RectF,
        opaqueCore: RectF,
        style: Dialogue,
        fallbackPaint: Paint,
        cornerRadius: Float
    ) {
        if (drawBox.width() <= 0f || drawBox.height() <= 0f) return
        if (style !is Dialogue.Adaptive) {
            canvas.drawRoundRect(drawBox, cornerRadius, cornerRadius, fallbackPaint)
            return
        }
        val checkpoint = canvas.saveLayer(drawBox, null)
        try {
            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    drawBox.top,
                    0f,
                    drawBox.bottom,
                    style.topColor,
                    style.bottomColor,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(drawBox, fillPaint)
            drawDialogueCornerDiamonds(canvas, drawBox, style)

            if (style.scanlinePeriodPx >= 2f) {
                val scanlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.style = Paint.Style.FILL
                    shader = LinearGradient(
                        0f,
                        style.scanlinePhasePx,
                        0f,
                        style.scanlinePhasePx + style.scanlinePeriodPx,
                        intArrayOf(
                            SCANLINE_PEAK_TINT,
                            Color.TRANSPARENT,
                            SCANLINE_TROUGH_TINT,
                            Color.TRANSPARENT,
                            SCANLINE_PEAK_TINT
                        ),
                        floatArrayOf(0f, 0.25f, 0.50f, 0.75f, 1f),
                        Shader.TileMode.REPEAT
                    )
                }
                canvas.drawRect(drawBox, scanlinePaint)
            }

            applyFeatherMask(canvas, drawBox, opaqueCore)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    private fun drawDialogueCornerDiamonds(canvas: Canvas, drawBox: RectF, style: Dialogue.Adaptive) {
        val scale = style.scale
        if (scale <= 0f) return
        val minDiamondLeft = style.viewportLeft + CORNER_DIAMOND_MIN_X_REF * scale
        if (drawBox.right <= minDiamondLeft) return

        val path = Path()
        for (diamond in DIALOGUE_CORNER_DIAMONDS) {
            val cx = style.viewportLeft + diamond.cxRef * scale
            val cy = style.viewportTop + diamond.cyRef * scale
            val r = diamond.radiusRef * scale
            path.moveTo(cx, cy - r)
            path.lineTo(cx + r, cy)
            path.lineTo(cx, cy + r)
            path.lineTo(cx - r, cy)
            path.close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
            color = CORNER_DIAMOND_TINT
        }
        canvas.save()
        canvas.clipRect(drawBox)
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    /**
     * Applies smoothstep alpha feathering via DST_IN along any edge where [opaqueCore] sits
     * inside [drawRect]. Pixels inside [opaqueCore] keep 100% alpha (255).
     */
    fun applyFeatherMask(canvas: Canvas, drawRect: RectF, opaqueCore: RectF) {
        val width = drawRect.width()
        val height = drawRect.height()
        if (width <= 0f || height <= 0f) return

        val leftFeather = (opaqueCore.left - drawRect.left).coerceIn(0f, width)
        val rightFeather = (drawRect.right - opaqueCore.right).coerceIn(0f, width - leftFeather)
        if (leftFeather > 0.5f || rightFeather > 0.5f) {
            val mask = buildAxisFeatherShader(
                start = drawRect.left,
                end = drawRect.right,
                leadingFeather = leftFeather,
                trailingFeather = rightFeather,
                horizontal = true
            )
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                blendMode = BlendMode.DST_IN
                shader = mask
            }
            canvas.drawRect(drawRect, maskPaint)
        }

        val topFeather = (opaqueCore.top - drawRect.top).coerceIn(0f, height)
        val bottomFeather = (drawRect.bottom - opaqueCore.bottom).coerceIn(0f, height - topFeather)
        if (topFeather > 0.5f || bottomFeather > 0.5f) {
            val mask = buildAxisFeatherShader(
                start = drawRect.top,
                end = drawRect.bottom,
                leadingFeather = topFeather,
                trailingFeather = bottomFeather,
                horizontal = false
            )
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                blendMode = BlendMode.DST_IN
                shader = mask
            }
            canvas.drawRect(drawRect, maskPaint)
        }
    }

    private fun buildAxisFeatherShader(
        start: Float,
        end: Float,
        leadingFeather: Float,
        trailingFeather: Float,
        horizontal: Boolean
    ): LinearGradient {
        val span = (end - start).coerceAtLeast(1f)
        val leadFrac = (leadingFeather / span).coerceIn(0f, 0.5f)
        val trailFrac = (trailingFeather / span).coerceIn(0f, 1f - leadFrac)
        val colors = ArrayList<Int>(10)
        val positions = ArrayList<Float>(10)

        fun addStop(pos: Float, alpha: Int) {
            val clamped = pos.coerceIn(0f, 1f)
            if (positions.isNotEmpty() && clamped < positions.last()) return
            positions.add(clamped)
            colors.add(Color.argb(alpha, 0, 0, 0))
        }

        if (leadFrac > 0.001f) {
            addStop(0f, 0)
            addStop(leadFrac * 0.25f, 40)
            addStop(leadFrac * 0.50f, 128)
            addStop(leadFrac * 0.75f, 215)
            addStop(leadFrac, 255)
        } else {
            addStop(0f, 255)
        }

        val trailStart = (1f - trailFrac).coerceAtLeast(positions.last())
        if (trailFrac > 0.001f) {
            if (trailStart > positions.last()) addStop(trailStart, 255)
            addStop(trailStart + trailFrac * 0.25f, 215)
            addStop(trailStart + trailFrac * 0.50f, 128)
            addStop(trailStart + trailFrac * 0.75f, 40)
            addStop(1f, 0)
        } else {
            addStop(1f, 255)
        }

        return LinearGradient(
            if (horizontal) start else 0f,
            if (horizontal) 0f else start,
            if (horizontal) end else 0f,
            if (horizontal) 0f else end,
            colors.toIntArray(),
            positions.toFloatArray(),
            Shader.TileMode.CLAMP
        )
    }

    private fun detectScanlinePhase(
        source: Bitmap,
        panelBox: RectF,
        viewportTop: Float,
        scale: Float,
        periodPx: Float
    ): Float {
        val fallback = positiveMod(viewportTop + CANONICAL_SCANLINE_PEAK_REF * scale, periodPx)
        if (periodPx < 2f) return fallback

        val maxX = source.width - 1
        val maxY = source.height - 1
        val xs = intArrayOf(
            (panelBox.left + 24f * scale).roundToInt().coerceIn(0, maxX),
            (panelBox.left + 36f * scale).roundToInt().coerceIn(0, maxX),
            (panelBox.left + 48f * scale).roundToInt().coerceIn(0, maxX)
        )
        val rowCount = (periodPx * 4f).roundToInt().coerceIn(16, 48)
        val centerY = ((panelBox.top + panelBox.bottom) * 0.5f).roundToInt()
        val yStart = (centerY - rowCount / 2).coerceIn(0, (maxY - rowCount + 1).coerceAtLeast(0))
        val actualRows = minOf(rowCount, source.height - yStart)
        if (actualRows < 12) return fallback

        val rowYs = IntArray(actualRows)
        val rowBlue = DoubleArray(actualRows)
        var validCount = 0
        var sumBlue = 0.0
        val colBlues = IntArray(xs.size)

        for (i in 0 until actualRows) {
            val y = yStart + i
            var c = 0
            for (x in xs) {
                val pixel = source.getPixel(x, y)
                if (isFgoDialogueBlue(pixel)) {
                    colBlues[c++] = Color.blue(pixel)
                }
            }
            if (c > 0) {
                colBlues.sort(0, c)
                val med = colBlues[c / 2].toDouble()
                rowYs[validCount] = y
                rowBlue[validCount] = med
                sumBlue += med
                validCount++
            }
        }
        if (validCount < (actualRows * 0.7f).toInt()) return fallback

        val meanBlue = sumBlue / validCount
        val omega = (2.0 * PI) / periodPx
        var re = 0.0
        var im = 0.0
        for (i in 0 until validCount) {
            val v = rowBlue[i] - meanBlue
            val angle = omega * rowYs[i]
            re += v * cos(angle)
            im += v * sin(angle)
        }
        val amplitude = (2.0 * hypot(re, im)) / validCount
        if (amplitude < MIN_SCANLINE_LOCK_AMPLITUDE) return fallback

        val phaseRadians = atan2(im, re)
        return positiveMod(((phaseRadians / (2.0 * PI)) * periodPx).toFloat(), periodPx)
    }

    private fun canReadPixels(bitmap: Bitmap): Boolean =
        !bitmap.isRecycled &&
            bitmap.width > 0 &&
            bitmap.height > 0 &&
            bitmap.config != Bitmap.Config.HARDWARE

    private fun isFgoNameplateBlue(pixel: Int): Boolean {
        if (Color.alpha(pixel) < 250) return false
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        return b > g && g > r && b >= 95 && (b - r) >= 38 && r <= 125 && g <= 165
    }

    private fun isFgoDialogueBlue(pixel: Int): Boolean {
        if (Color.alpha(pixel) < 250) return false
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        return b > g && g >= r && b in 32..165 && r <= 95 && (b - r) >= 18
    }

    private fun medianRgb(rs: IntArray, gs: IntArray, bs: IntArray, count: Int): Int {
        rs.sort(0, count)
        gs.sort(0, count)
        bs.sort(0, count)
        val mid = count / 2
        return Color.rgb(rs[mid], gs[mid], bs[mid])
    }

    /** Interquartile mean rejects stray bright pixels while canceling periodic scanline waves. */
    private fun trimmedMeanRgb(rs: IntArray, gs: IntArray, bs: IntArray, count: Int): Int {
        rs.sort(0, count)
        gs.sort(0, count)
        bs.sort(0, count)
        val lo = count / 4
        val hi = (count - lo).coerceAtLeast(lo + 1)
        var sumR = 0
        var sumG = 0
        var sumB = 0
        for (i in lo until hi) {
            sumR += rs[i]
            sumG += gs[i]
            sumB += bs[i]
        }
        val n = (hi - lo).toFloat()
        return Color.rgb((sumR / n).roundToInt(), (sumG / n).roundToInt(), (sumB / n).roundToInt())
    }

    private fun deriveLowerNameplateFromUpper(upper: Int): Int {
        val r = (19f + 0.255f * (Color.red(upper) - 17f)).roundToInt().coerceIn(14, 65)
        val g = (68f + 0.255f * (Color.green(upper) - 61f)).roundToInt().coerceIn(55, 115)
        val b = (137f + 0.255f * (Color.blue(upper) - 122f)).roundToInt().coerceIn(115, 175)
        return Color.rgb(r, g, b)
    }

    private fun deriveUpperNameplateFromLower(lower: Int): Int {
        val r = (17f + 3.9f * (Color.red(lower) - 19f)).roundToInt().coerceIn(16, 95)
        val g = (61f + 3.9f * (Color.green(lower) - 68f)).roundToInt().coerceIn(58, 140)
        val b = (122f + 3.9f * (Color.blue(lower) - 137f)).roundToInt().coerceIn(118, 198)
        return Color.rgb(r, g, b)
    }

    private fun shiftRgb(color: Int, dr: Int, dg: Int, db: Int): Int = Color.rgb(
        (Color.red(color) + dr).coerceIn(0, 255),
        (Color.green(color) + dg).coerceIn(0, 255),
        (Color.blue(color) + db).coerceIn(0, 255)
    )

    private fun positiveMod(value: Float, period: Float): Float {
        val rem = value % period
        return if (rem < 0f) rem + period else rem
    }
}
