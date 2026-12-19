package com.fgogotran.overlay

import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.FramePixelReader.Bounds

/** Choice dark-panel and 4-edge bevel sampling, with capture-local ROI/score reuse. */
internal class ChoicePixelSampler(private val pixels: FramePixelReader) {
    private val darkScores = mutableMapOf<Bounds, Float>()
    private val topBevelScores = mutableMapOf<Bounds, Float>()
    private val bottomBevelScores = mutableMapOf<Bounds, Float>()
    private val sideBevelScores = mutableMapOf<Bounds, Float>()

    fun darkRatioInRow(left: Int, right: Int, y: Int): Float {
        val bounds = Bounds(left, y, right, y + 1).clamp(pixels.width, pixels.height)
        if (bounds.isEmpty) return 0f
        val region = pixels.read(bounds)
        var dark = 0
        var total = 0
        for (x in bounds.left until bounds.right step 2) {
            if (isDark(region.getPixel(x, y))) dark++
            total++
        }
        return if (total == 0) 0f else dark.toFloat() / total
    }

    /**
     * Rules out dark panel runs without scanning every row. A false result is definitive;
     * a true result only asks the full detector to validate the possible panels.
     */
    fun mayContainDarkPanelRows(
        anchor: Bounds,
        minimumHeight: Int,
        maximumGapRows: Int,
        minimumDarkRatio: Float
    ): Boolean {
        if (anchor.isEmpty || anchor != anchor.clamp(pixels.width, pixels.height) ||
            minimumHeight <= 0 || anchor.height < minimumHeight ||
            maximumGapRows < 0 || maximumGapRows >= minimumHeight ||
            minimumDarkRatio !in 0f..1f
        ) return true

        val bandHeight = maximumGapRows + 1
        val stride = minimumHeight - maximumGapRows
        // Every minimum-height run contains a complete sampled band. An accepted run
        // cannot have bandHeight consecutive light rows, so it must hit this exact grid.
        var bandTop = anchor.top
        while (bandTop <= anchor.bottom - bandHeight) {
            pixels.read(Bounds(anchor.left, bandTop, anchor.right, bandTop + bandHeight))
            for (y in bandTop until bandTop + bandHeight) {
                if (darkRatioInRow(anchor.left, anchor.right, y) >= minimumDarkRatio) return true
            }
            bandTop += stride
        }
        return false
    }

    fun darkRatioInRect(bounds: Bounds): Float = ratio(bounds, 3, darkScores, ::isDark)

    fun maxTopBevelRowRatio(bounds: Bounds): Float = maxRowRatio(bounds, 2, topBevelScores, ::isTopBevel)

    fun maxBottomBevelRowRatio(bounds: Bounds): Float = maxRowRatio(bounds, 2, bottomBevelScores, ::isBottomBevel)

    fun maxSideBevelColRatio(bounds: Bounds): Float = maxColRatio(bounds, 2, sideBevelScores, ::isSideBevel)

    private fun ratio(
        requested: Bounds,
        step: Int,
        scores: MutableMap<Bounds, Float>,
        matches: (Int) -> Boolean
    ): Float {
        val bounds = requested.clamp(pixels.width, pixels.height)
        return scores.getOrPut(bounds) {
            if (bounds.isEmpty) return@getOrPut 0f
            val region = pixels.read(bounds)
            var matched = 0
            var total = 0
            for (y in bounds.top until bounds.bottom step step) {
                for (x in bounds.left until bounds.right step step) {
                    if (matches(region.getPixel(x, y))) matched++
                    total++
                }
            }
            if (total == 0) 0f else matched.toFloat() / total
        }
    }

    private fun maxRowRatio(
        requested: Bounds,
        xStep: Int,
        scores: MutableMap<Bounds, Float>,
        matches: (Int) -> Boolean
    ): Float {
        val bounds = requested.clamp(pixels.width, pixels.height)
        return scores.getOrPut(bounds) {
            if (bounds.isEmpty) return@getOrPut 0f
            val region = pixels.read(bounds)
            var best = 0f
            for (y in bounds.top until bounds.bottom) {
                var matched = 0
                var total = 0
                for (x in bounds.left until bounds.right step xStep) {
                    if (matches(region.getPixel(x, y))) matched++
                    total++
                }
                if (total > 0) {
                    val ratio = matched.toFloat() / total
                    if (ratio > best) best = ratio
                }
            }
            best
        }
    }

    private fun maxColRatio(
        requested: Bounds,
        yStep: Int,
        scores: MutableMap<Bounds, Float>,
        matches: (Int) -> Boolean
    ): Float {
        val bounds = requested.clamp(pixels.width, pixels.height)
        return scores.getOrPut(bounds) {
            if (bounds.isEmpty) return@getOrPut 0f
            val region = pixels.read(bounds)
            var best = 0f
            for (x in bounds.left until bounds.right) {
                var matched = 0
                var total = 0
                for (y in bounds.top until bounds.bottom step yStep) {
                    if (matches(region.getPixel(x, y))) matched++
                    total++
                }
                if (total > 0) {
                    val ratio = matched.toFloat() / total
                    if (ratio > best) best = ratio
                }
            }
            best
        }
    }

    private fun isDark(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        // Keep floating-point rounding identical to BackgroundDetector's original predicate.
        return (0.299f * r + 0.587f * g + 0.114f * b).toInt() < 80
    }

    /** Native FGO choice top bevel: ice-cyan ~RGB(184, 238, 230). Excludes neutral white/grey. */
    private fun isTopBevel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return r >= 100 && g >= 145 && b >= 150 && g >= r + 15 && b >= r + 15
    }

    /** Native FGO choice bottom bevel: steel-blue ~RGB(78, 111, 175). */
    private fun isBottomBevel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return r <= 155 && g >= 70 && b >= 120 && b >= g + 20 && g >= r + 10
    }

    /** Native FGO choice left/right vertical bevels: light steel-blue/cyan ~RGB(119..148, 159..194, 197..210). */
    private fun isSideBevel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return g >= 110 && b >= 135 && b >= r + 20 && g >= r + 10
    }
}
