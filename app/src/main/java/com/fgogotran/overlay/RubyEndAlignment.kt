package com.fgogotran.overlay

/**
 * Fits ruby before its fixed visible endpoint without changing any body-text geometry.
 *
 * When space allows, the last glyph of the reading centers over the last glyph of the base
 * (`tailCenter + ink.tailHalfWidth`), never exceeding `endpoint` and sliding right toward
 * `endpoint` only if `minimumLeft` would otherwise clip or force an unnecessary shrink.
 */
internal object RubyEndAlignment {
    data class InkBounds(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val tailHalfWidth: Float = 0f
    ) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    data class Placement(val textSize: Float, val drawX: Float, val ink: InkBounds) {
        val right: Float get() = drawX + ink.right
    }

    private fun placedDrawX(endpoint: Float, minimumLeft: Float, tailCenter: Float, ink: InkBounds): Float {
        val desiredRight = minOf(endpoint, tailCenter + ink.tailHalfWidth)
        val lowerRight = minOf(endpoint, minimumLeft + ink.width)
        return maxOf(lowerRight, desiredRight) - ink.right
    }

    /** Joint dialogue fitting rejects the whole size instead of resizing an individual ruby. */
    fun exact(
        textSize: Float,
        endpoint: Float,
        minimumLeft: Float,
        maximumHeight: Float,
        ink: InkBounds,
        tailCenter: Float = endpoint
    ): Placement? {
        if (!textSize.isFinite() || textSize <= 0f || !endpoint.isFinite() || !minimumLeft.isFinite() ||
            !maximumHeight.isFinite() || !tailCenter.isFinite() ||
            !ink.width.isFinite() || !ink.height.isFinite() ||
            !ink.tailHalfWidth.isFinite() || ink.tailHalfWidth < 0f ||
            ink.width <= 0f || ink.height <= 0f ||
            ink.width > endpoint - minimumLeft || ink.height > maximumHeight) return null
        return Placement(textSize, placedDrawX(endpoint, minimumLeft, tailCenter, ink), ink)
    }

    fun fit(
        preferredTextSize: Float,
        endpoint: Float,
        minimumLeft: Float,
        maximumHeight: Float,
        tailCenter: Float = endpoint,
        measure: (Float) -> InkBounds
    ): Placement? {
        val availableWidth = endpoint - minimumLeft
        if (!preferredTextSize.isFinite() || !availableWidth.isFinite() || !maximumHeight.isFinite() ||
            !tailCenter.isFinite() ||
            preferredTextSize < 1f || availableWidth < 1f || maximumHeight < 1f
        ) return null

        var size = preferredTextSize
        repeat(8) { attempt ->
            val ink = measure(size)
            if (!ink.width.isFinite() || !ink.height.isFinite() ||
                !ink.tailHalfWidth.isFinite() || ink.tailHalfWidth < 0f ||
                ink.width <= 0f || ink.height <= 0f) return null
            if (ink.width <= availableWidth && ink.height <= maximumHeight) {
                // Ink bounds, rather than advance width, account for font side bearings.
                return Placement(size, placedDrawX(endpoint, minimumLeft, tailCenter, ink), ink)
            }
            val scale = minOf(availableWidth / ink.width, maximumHeight / ink.height, 1f)
            // Re-measure at the smaller size: integer glyph bounds do not scale continuously.
            size = size * scale - if (attempt > 0) 0.125f else 0f
            if (size < 1f) return null
        }
        return null
    }
}
