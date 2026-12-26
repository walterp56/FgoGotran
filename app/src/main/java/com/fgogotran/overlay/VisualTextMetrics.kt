package com.fgogotran.overlay

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.fgogotran.data.SettingsRepository

/**
 * Baseline/height helpers shared by the canvas overlays.
 *
 * The Traditional Chinese story font (`FgoStory_td.otf`, GenRyuMin2) ships a hhea ascent that
 * matches its CJK glyph top (0.88 em), so the legacy `top - fontMetrics.ascent` formula places
 * text correctly. Both the Simplified Chinese font (`FgoStory.otf`, Glow Sans SC Medium) and the
 * English font (`FgoStory_en.ttf`, Zen Kaku Gothic New) ship a much larger hhea ascent (1.16 em)
 * and descent (-0.288 em), which otherwise draws overlay text ~0.28 em too low and inflates the
 * measured block height by ~0.45 em.
 *
 * For Simplified Chinese and English targets these helpers use the painted ink box instead.
 * Traditional Chinese keeps the exact legacy expression so its rendering cannot change.
 */
internal object VisualTextMetrics {
    private const val INK_PROBE = "Hg"
    private const val CAP_PROBE = "H"
    private const val CN_INK_PROBE = "国汉永"
    private const val TD_INK_PROBE = "國漢永"

    fun isEnglishTarget(targetLanguage: String): Boolean =
        SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH

    private fun usesTallAscentMetrics(targetLanguage: String): Boolean =
        SettingsRepository.normalizeTargetLanguage(targetLanguage) !=
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL

    private fun scriptInkProbe(targetLanguage: String): String =
        when (SettingsRepository.normalizeTargetLanguage(targetLanguage)) {
            SettingsRepository.TARGET_LANGUAGE_ENGLISH -> INK_PROBE
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> TD_INK_PROBE
            else -> CN_INK_PROBE
        }

    /**
     * Baseline that puts the painted ink box top at [top].
     *
     * Targets whose bundled font ships tall 1.16 em hhea metrics (CN and EN) align on painted ink;
     * Traditional Chinese keeps the legacy metric formula.
     */
    fun baselineForTop(
        paint: Paint,
        top: Float,
        targetLanguage: String,
        text: String = INK_PROBE
    ): Float {
        if (!usesTallAscentMetrics(targetLanguage)) return top - paint.fontMetrics.ascent
        return baselineForInkTop(paint, top, text.ifBlank { scriptInkProbe(targetLanguage) })
    }

    /**
     * Single-language dialogue first-row baseline aligned to the fixed script ink top (matching
     * FGO's native y=878.6 reference line across CN, TD, and EN without per-line baseline jitter).
     */
    fun baselineForMonoDialogueTop(
        paint: Paint,
        top: Float,
        targetLanguage: String
    ): Float = baselineForInkTop(paint, top, scriptInkProbe(targetLanguage))

    fun baselineForInkTop(paint: Paint, top: Float, text: String): Float {
        val bounds = inkBounds(paint, text) ?: return top - paint.fontMetrics.ascent
        return top - bounds.top
    }

    /**
     * Speaker name plate: CN and EN centre on a fixed script probe so tall 1.16 em hhea metrics
     * and Latin descenders (g/p/y) keep the same baseline as TD and native FGO alignment.
     */
    fun baselineForName(
        paint: Paint,
        text: String,
        area: RectF,
        legacyOffset: Float,
        targetLanguage: String
    ): Float {
        if (!usesTallAscentMetrics(targetLanguage)) {
            return area.top - paint.fontMetrics.ascent + legacyOffset
        }
        val probe = if (isEnglishTarget(targetLanguage)) CAP_PROBE else CN_INK_PROBE
        val bounds = inkBounds(paint, probe) ?: inkBounds(paint, text)
            ?: return area.top - paint.fontMetrics.ascent + legacyOffset
        return area.centerY() - (bounds.top + bounds.bottom) / 2f
    }

    /**
     * Single-language choice baseline: CN/TD keeps the pixel-matched legacy formula (within 0.5px
     * of FGO), while English centres cap-height inside the inner choice plate so descenders do not
     * push English choices noticeably lower.
     */
    fun baselineForChoice(
        paint: Paint,
        slotCenterY: Float,
        plateCenterY: Float,
        scale: Float,
        targetLanguage: String
    ): Float {
        if (!isEnglishTarget(targetLanguage)) {
            return slotCenterY + paint.textSize / 3f + 4f * scale
        }
        val bounds = inkBounds(paint, CAP_PROBE)
            ?: return slotCenterY + paint.textSize / 3f + 4f * scale
        return plateCenterY - (bounds.top + bounds.bottom) / 2f
    }

    /** Height of the painted text block; ink-based for tall-ascent fonts (CN/EN), legacy for TD. */
    fun blockHeight(
        paint: Paint,
        lineHeight: Float,
        lineCount: Int,
        targetLanguage: String
    ): Float {
        if (lineCount <= 0) return 0f
        val metrics = paint.fontMetrics
        val legacyHeight = (metrics.descent - metrics.ascent).coerceAtLeast(0f)
        val glyphHeight = if (usesTallAscentMetrics(targetLanguage)) {
            val bounds = inkBounds(paint, scriptInkProbe(targetLanguage))
            if (bounds != null) (bounds.bottom - bounds.top).toFloat() else legacyHeight
        } else {
            legacyHeight
        }
        return glyphHeight.coerceAtLeast(0f) + (lineCount - 1) * lineHeight
    }

    private fun inkBounds(paint: Paint, text: String): Rect? {
        if (text.isEmpty()) return null
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        if (bounds.width() == 0 && bounds.height() == 0) return null
        return bounds
    }
}
