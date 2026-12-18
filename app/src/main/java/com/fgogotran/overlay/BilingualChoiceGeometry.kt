package com.fgogotran.overlay

/**
 * Render-only bilingual choice geometry.
 *
 * Centres the translation + original ink pair inside the inner choice plate using measured ink
 * extents, matching bilingual dialogue's fixed ruby/pair gaps and reserving full normal-sized
 * ruby headroom so row positions never shift when ruby is present or absent.
 */
internal object BilingualChoiceGeometry {
    const val RUBY_BASE_GAP = BilingualDialogueGeometry.RUBY_BASE_GAP
    const val TRANSLATION_TO_ORIGINAL_GAP = BilingualDialogueGeometry.TRANSLATION_TO_ORIGINAL_GAP

    data class Layout(
        val translationBaseline: Float,
        val originalBaseline: Float,
        val translationInkTop: Float,
        val translationInkBottom: Float,
        val originalInkTop: Float,
        val originalInkBottom: Float,
        val minimumRubyTop: Float
    )

    fun layout(
        plateTop: Float,
        plateBottom: Float,
        shadowPadding: Float,
        metrics: BilingualDialogueGeometry.Metrics
    ): Layout? {
        val usableBottom = plateBottom - shadowPadding
        val translationHeight = metrics.translation.inkBottom - metrics.translation.inkTop
        val originalHeight = metrics.original.inkBottom - metrics.original.inkTop
        val pairHeight = translationHeight + metrics.translationToOriginalGap + originalHeight
        val centeredTop = (plateTop + usableBottom - pairHeight) / 2f
        val minTopForRuby = plateTop + metrics.rubyHeight + metrics.rubyGap
        val translationInkTop = maxOf(centeredTop, minTopForRuby)
        val translationInkBottom = translationInkTop + translationHeight
        val originalInkTop = translationInkBottom + metrics.translationToOriginalGap
        val originalInkBottom = originalInkTop + originalHeight
        if (originalInkBottom > usableBottom) return null
        return Layout(
            translationBaseline = translationInkTop - metrics.translation.inkTop + metrics.translation.baseline,
            originalBaseline = originalInkTop - metrics.original.inkTop + metrics.original.baseline,
            translationInkTop = translationInkTop,
            translationInkBottom = translationInkBottom,
            originalInkTop = originalInkTop,
            originalInkBottom = originalInkBottom,
            minimumRubyTop = plateTop
        )
    }
}
