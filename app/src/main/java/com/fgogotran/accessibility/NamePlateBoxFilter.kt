package com.fgogotran.accessibility

import com.fgogotran.ocr.DialogueBackgroundBoxFilter
import com.fgogotran.ocr.FgoStoryTextPalette

/**
 * Drops stray background OCR lines inside FGO's translucent name plate when multiple boxes are
 * detected, while preserving single-box results and legitimately split speaker names.
 *
 * Conservative checks run only when >= 2 boxes exist:
 * 1. Dim background gate: uses FGO's calibrated story ink (excluding the lighter blue name-plate
 *    fill itself and inset from the cyan top/bottom borders) while never emptying the list.
 * 2. Detached right-tail & non-glyph gate: once anchored near FGO's left-aligned speaker origin,
 *    drops boxes past an impossibly wide gap (> 1.8x plate height) AND drops detached secondary
 *    boxes (> 0.5x plate height) that fail FGO's name-glyph shadow check when the left anchor
 *    passes it (e.g. bright hand/sleeve scenery misread as trailing letters like "MN").
 */
internal object NamePlateBoxFilter {
    fun isNamePlateForegroundPixel(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xff
        val g = (pixel shr 8) and 0xff
        val b = pixel and 0xff
        return FgoStoryTextPalette.isDialogueInk(r, g, b) || FgoStoryTextPalette.isRedInk(r, g, b)
    }

    fun hasNamePlateInkSupport(
        box: DialogueBackgroundBoxFilter.BoxBounds,
        pixels: IntArray,
        width: Int,
        height: Int
    ): Boolean {
        val left = box.left.coerceIn(0, width)
        val top = box.top.coerceIn(0, height)
        val right = box.right.coerceIn(left, width)
        val bottom = box.bottom.coerceIn(top, height)
        val boxWidth = right - left
        val boxHeight = bottom - top
        if (boxWidth <= 0 || boxHeight <= 0 || pixels.size < width * height) return true

        var foregroundCount = 0
        val area = boxWidth.toLong() * boxHeight.toLong()
        for (y in top until bottom) {
            val rowOffset = y * width
            for (x in left until right) {
                if (isNamePlateForegroundPixel(pixels[rowOffset + x])) {
                    foregroundCount++
                    if (foregroundCount >= STRONG_FOREGROUND_PIXELS) return true
                }
            }
        }
        return foregroundCount >= MIN_FOREGROUND_PIXELS &&
            foregroundCount.toFloat() / area.toFloat() >= MIN_FOREGROUND_RATIO
    }

    fun interiorBounds(
        box: DialogueBackgroundBoxFilter.BoxBounds,
        plateHeight: Int
    ): DialogueBackgroundBoxFilter.BoxBounds {
        val topInset = maxOf(MIN_TOP_BORDER_INSET_PX, plateHeight / TOP_BORDER_INSET_DIVISOR)
            .coerceAtMost(plateHeight / 3)
        val bottomInset = maxOf(MIN_BOTTOM_BORDER_INSET_PX, plateHeight / BOTTOM_BORDER_INSET_DIVISOR)
            .coerceAtMost(plateHeight / 4)
        val interiorTop = topInset
        val interiorBottom = (plateHeight - bottomInset).coerceAtLeast(interiorTop + 1)
        val clippedTop = maxOf(box.top, interiorTop)
        val clippedBottom = minOf(box.bottom, interiorBottom)
        return if (clippedBottom > clippedTop) {
            DialogueBackgroundBoxFilter.BoxBounds(box.left, clippedTop, box.right, clippedBottom)
        } else {
            box
        }
    }

    fun keepIndices(
        boxes: List<DialogueBackgroundBoxFilter.BoxBounds>,
        pixels: IntArray,
        width: Int,
        height: Int,
        hasGlyphSupport: (index: Int) -> Boolean = { true }
    ): List<Int> {
        if (boxes.size <= 1 || width <= 0 || height <= 0 || pixels.size < width * height) {
            return boxes.indices.toList()
        }

        val sortedIndices = boxes.indices.sortedWith(
            compareBy({ boxes[it].left }, { boxes[it].top })
        )

        // Step 1: drop extra boxes that carry almost no calibrated story ink inside the plate
        // interior (inset vertically so the bright cyan top border does not spoof support).
        val afterDimFilter = sortedIndices.filter { index ->
            val sampleBox = interiorBounds(boxes[index], height)
            hasNamePlateInkSupport(sampleBox, pixels, width, height)
        }.ifEmpty { sortedIndices }

        if (afterDimFilter.size <= 1) {
            return afterDimFilter
        }

        // Step 2: once anchored near FGO's left-aligned speaker origin, prune detached right-tail
        // noise (> 1.8x plate height) and non-glyph scenery boxes when the left anchor has
        // verified FGO glyph drop-shadow support (protecting narrow punctuation fragments).
        val firstIndex = afterDimFilter.first()
        val firstBox = boxes[firstIndex]
        if (firstBox.left > height) {
            return afterDimFilter
        }

        val anchorHasGlyphSupport = hasGlyphSupport(firstIndex)
        val maxAllowedGap = (height * MAX_NAME_BOX_GAP_HEIGHT_RATIO).toInt()
        val nonGlyphDropGap = (height * NON_GLYPH_SECONDARY_GAP_HEIGHT_RATIO).toInt()
        val minNonGlyphDropWidth = height / 2
        val kept = mutableListOf(firstIndex)
        var previousRight = firstBox.right
        for (i in 1 until afterDimFilter.size) {
            val candidateIndex = afterDimFilter[i]
            val candidateBox = boxes[candidateIndex]
            val gap = candidateBox.left - previousRight
            if (gap > maxAllowedGap) {
                break
            }
            val candidateWidth = candidateBox.right - candidateBox.left
            val isNonGlyphScenery = anchorHasGlyphSupport &&
                !hasGlyphSupport(candidateIndex) &&
                (gap > nonGlyphDropGap || candidateWidth >= minNonGlyphDropWidth)
            if (isNonGlyphScenery) {
                continue
            }
            kept += candidateIndex
            if (candidateBox.right > previousRight) {
                previousRight = candidateBox.right
            }
        }
        return kept
    }

    private const val MIN_TOP_BORDER_INSET_PX = 4
    private const val TOP_BORDER_INSET_DIVISOR = 10
    private const val MIN_BOTTOM_BORDER_INSET_PX = 2
    private const val BOTTOM_BORDER_INSET_DIVISOR = 20
    private const val MIN_FOREGROUND_PIXELS = 6
    private const val STRONG_FOREGROUND_PIXELS = 24
    private const val MIN_FOREGROUND_RATIO = 0.005f
    private const val MAX_NAME_BOX_GAP_HEIGHT_RATIO = 1.8f
    private const val NON_GLYPH_SECONDARY_GAP_HEIGHT_RATIO = 0.5f
}
