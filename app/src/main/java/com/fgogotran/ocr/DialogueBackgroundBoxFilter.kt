package com.fgogotran.ocr

/**
 * Drops extra DBNet detection boxes inside FGO's translucent dialogue panel that contain almost no
 * foreground story ink (such as background signage or sprite lettering shining through the
 * semi-transparent dark-blue panel).
 *
 * Safety invariants:
 * - Never alters the bitmap passed to PaddleOCR.
 * - Never drops boxes when there is 0 or 1 box, or when no box passes the foreground check.
 */
internal object DialogueBackgroundBoxFilter {
    data class BoxBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /**
     * Conservative foreground-pixel predicate calibrated against real FGO story screenshots.
     *
     * Even pure white backgrounds behind FGO's ~80%-opaque dark-blue dialogue panel cap near
     * luma 73 / RGB (48, 77, 121), whereas all real story ink (calibrated 8-colour palette,
     * dim red fallback, and any uncatalogued bright/grey/gold/orange text) clears these floors.
     */
    fun isForegroundPixel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xff
        val g = (pixel shr 8) and 0xff
        val b = pixel and 0xff
        if (FgoStoryTextPalette.isDialogueInk(r, g, b) || FgoStoryTextPalette.isRedInk(r, g, b)) {
            return true
        }
        val luminance = (r * 77 + g * 150 + b * 29) shr 8
        return luminance >= MIN_PHYSICS_LUMA ||
            maxOf(r, g) >= MIN_PHYSICS_RG ||
            b >= MIN_PHYSICS_BLUE
    }

    fun hasForegroundSupport(
        box: BoxBounds,
        pixels: IntArray,
        width: Int,
        height: Int,
        components: List<DialogueAnnotationCleaner.Component> = emptyList()
    ): Boolean {
        val left = box.left.coerceIn(0, width)
        val top = box.top.coerceIn(0, height)
        val right = box.right.coerceIn(left, width)
        val bottom = box.bottom.coerceIn(top, height)
        val boxWidth = right - left
        val boxHeight = bottom - top
        if (boxWidth <= 0 || boxHeight <= 0 || pixels.size < width * height) return true

        if (components.any { component ->
                component.right > left && component.left < right &&
                    component.bottom > top && component.top < bottom
            }
        ) {
            return true
        }

        var foregroundCount = 0
        val area = boxWidth.toLong() * boxHeight.toLong()
        for (y in top until bottom) {
            val rowOffset = y * width
            for (x in left until right) {
                if (isForegroundPixel(pixels[rowOffset + x])) {
                    foregroundCount++
                    if (foregroundCount >= STRONG_FOREGROUND_PIXELS) return true
                }
            }
        }
        return foregroundCount >= MIN_FOREGROUND_PIXELS &&
            foregroundCount.toFloat() / area.toFloat() >= MIN_FOREGROUND_RATIO
    }

    /**
     * Returns indices of boxes to keep in their original order. Always preserves all boxes when
     * there are <= 1 boxes or when no box passes the foreground check.
     */
    fun keepIndices(
        boxes: List<BoxBounds>,
        pixels: IntArray,
        width: Int,
        height: Int,
        components: List<DialogueAnnotationCleaner.Component> = emptyList()
    ): List<Int> {
        if (boxes.size <= 1 || width <= 0 || height <= 0 || pixels.size < width * height) {
            return boxes.indices.toList()
        }
        val kept = boxes.indices.filter { index ->
            hasForegroundSupport(boxes[index], pixels, width, height, components)
        }
        return if (kept.isEmpty() || kept.size == boxes.size) {
            boxes.indices.toList()
        } else {
            kept
        }
    }

    private const val MIN_PHYSICS_LUMA = 120
    private const val MIN_PHYSICS_RG = 135
    private const val MIN_PHYSICS_BLUE = 160
    private const val MIN_FOREGROUND_PIXELS = 6
    private const val STRONG_FOREGROUND_PIXELS = 24
    private const val MIN_FOREGROUND_RATIO = 0.005f
}
