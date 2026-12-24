package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Rect
import com.fgogotran.util.FgoLogger
import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.FramePixelReader.Bounds
import com.fgogotran.util.framePixels
import com.fgogotran.util.read
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-Kotlin template-matching checks for FGO story UI markers.
 *
 * Uses half-resolution normalized cross-correlation (NCC) paired with contrast/interior
 * visibility gates directly on [FramePixelReader] ROIs (no external CV SDK or full-frame
 * copies):
 * - Continue double-diamond inside the fixed `64x121` reference marker region.
 * - Choice plates across the 1–6 fixed FGO slot layouts via masked 4-corner matching
 *   (excluding exterior scene pixels and text interior, with left/right side-pair
 *   tolerance for floating-button occlusion).
 */
@Singleton
class BackgroundDetector @Inject constructor() {

    companion object {
        private const val REFERENCE_WIDTH = 1920f
        private const val REFERENCE_HEIGHT = 1080f

        // Continue-diamond template matching (half-res 22x37 inside 32x60 ROI).
        private const val DIAMOND_SEARCH_MIN_X = 2
        private const val DIAMOND_SEARCH_MAX_X = 8
        private const val DIAMOND_STRICT_MIN_NCC = 0.68f
        private const val DIAMOND_STRICT_MIN_STD = 28f
        private const val DIAMOND_STRICT_MIN_CONTRAST = 75f
        private const val DIAMOND_EVIDENCE_MIN_NCC = 0.56f
        private const val DIAMOND_EVIDENCE_MIN_STD = 22f
        private const val DIAMOND_EVIDENCE_MIN_CONTRAST = 55f

        // Choice 4-corner masked template matching (half-res 28x24 corners in 1920x1080 ref space).
        private const val CHOICE_LEFT_CORNER_LEFT_REF = 230f
        private const val CHOICE_LEFT_CORNER_RIGHT_REF = 286f
        private const val CHOICE_RIGHT_CORNER_LEFT_REF = 1634f
        private const val CHOICE_RIGHT_CORNER_RIGHT_REF = 1690f
        private const val CHOICE_CORNER_OUTER_Y_REF = 2f
        private const val CHOICE_CORNER_INNER_Y_REF = 46f
        private const val CHOICE_STRIP_PAD_REF = 6f

        private const val CHOICE_MIN_NCC = 0.68f
        private const val CHOICE_FAST_ACCEPT_NCC = 0.85f
        private const val CHOICE_CORNER_MIN_STD = 22f
        private const val CHOICE_CORNER_MAX_INTERIOR_LUMA = 70f
        private const val CHOICE_CORNER_MIN_CONTRAST = 75f
        private val CHOICE_DY_OFFSETS_REF = floatArrayOf(0f, -2f, 2f)

        // Raw-button support tolerances preserved for callers passing explicit candidates to snapChoiceButtonsToFixedSlots.
        private const val MIN_RAW_HEIGHT_RATIO = 0.80f
        private const val MAX_RAW_HEIGHT_RATIO = 1.10f
        private const val MIN_RAW_WIDTH_RATIO = 0.86f
        private const val MIN_RAW_SLOT_OVERLAP_RATIO = 0.85f
    }

    private val tag = "BackgroundDetector"

    /**
     * Directly detects the active fixed FGO choice slot layout (1–6 choices) using
     * masked 4-corner template matching on the narrow left/right edge strips only.
     */
    fun detectFixedChoiceSlots(
        bitmap: Bitmap,
        fixedSlotLayouts: List<List<Rect>>
    ): List<Rect> = detectFixedChoiceSlots(bitmap, fixedSlotLayouts, bitmap.framePixels())

    internal fun detectFixedChoiceSlots(
        bitmap: Bitmap,
        fixedSlotLayouts: List<List<Rect>>,
        pixels: FramePixelReader
    ): List<Rect> {
        if (fixedSlotLayouts.isEmpty() || bitmap.width <= bitmap.height) return emptyList()
        return matchFixedChoiceLayout(
            bitmap = bitmap,
            fixedSlotLayouts = fixedSlotLayouts,
            rawButtons = null,
            pixels = pixels
        )
    }

    /**
     * Locates active choice panels intersecting [searchRegion].
     */
    fun detectChoiceButtons(bitmap: Bitmap, searchRegion: Rect): List<Rect> =
        detectChoiceButtons(bitmap, searchRegion, bitmap.framePixels())

    internal fun detectChoiceButtons(
        bitmap: Bitmap,
        searchRegion: Rect,
        pixels: FramePixelReader
    ): List<Rect> {
        if (bitmap.width <= bitmap.height) return emptyList()
        val bounds = clampToBitmap(searchRegion, bitmap) ?: return emptyList()
        val regions = FgoViewportLayout.regionsForScreen(bitmap.width, bitmap.height)
        val matched = matchFixedChoiceLayout(
            bitmap = bitmap,
            fixedSlotLayouts = regions.choiceSlotLayouts,
            rawButtons = null,
            pixels = pixels
        )
        val intersecting = matched.filter { slot -> Rect.intersects(slot, bounds) }
        FgoLogger.info(
            tag,
            "Choice zone detected ${intersecting.size} panels in $bounds ${intersecting.map { it.flattenToString() }}"
        )
        return intersecting
    }

    fun snapChoiceButtonsToFixedSlots(
        bitmap: Bitmap,
        rawButtons: List<Rect>,
        fixedSlotLayouts: List<List<Rect>>
    ): List<Rect> = snapChoiceButtonsToFixedSlots(bitmap, rawButtons, fixedSlotLayouts, bitmap.framePixels())

    internal fun snapChoiceButtonsToFixedSlots(
        bitmap: Bitmap,
        rawButtons: List<Rect>,
        fixedSlotLayouts: List<List<Rect>>,
        pixels: FramePixelReader
    ): List<Rect> {
        if (rawButtons.isEmpty() || fixedSlotLayouts.isEmpty() || bitmap.width <= bitmap.height) {
            return emptyList()
        }
        val matched = matchFixedChoiceLayout(
            bitmap = bitmap,
            fixedSlotLayouts = fixedSlotLayouts,
            rawButtons = rawButtons,
            pixels = pixels
        )
        if (matched.isNotEmpty()) {
            FgoLogger.debug(
                tag,
                "Snapped choice panels to fixed FGO layout: raw=${rawButtons.map { it.flattenToString() }} " +
                    "fixed=${matched.map { it.flattenToString() }}"
            )
        } else {
            FgoLogger.debug(
                tag,
                "Discarding raw choice evidence that did not match a fixed FGO layout: " +
                    rawButtons.map { it.flattenToString() }
            )
        }
        return matched
    }

    /**
     * One-shot report for the continue double-diamond: strict shape match and softer fallback evidence.
     */
    fun dialogueCompleteMarkerReport(bitmap: Bitmap, markerRegion: Rect): DialogueMarkerReport =
        dialogueCompleteMarkerReport(bitmap, markerRegion, bitmap.framePixels())

    internal fun dialogueCompleteMarkerReport(
        bitmap: Bitmap,
        markerRegion: Rect,
        pixels: FramePixelReader
    ): DialogueMarkerReport {
        val baseBounds = clampToBitmap(markerRegion, bitmap)
            ?: return DialogueMarkerReport(shapeVisible = false, evidence = false)

        val region = pixels.read(baseBounds)
        val roiW = StoryUiTemplates.DIAMOND_ROI_WIDTH
        val roiH = StoryUiTemplates.DIAMOND_ROI_HEIGHT
        val roiLuma = sampleRegionLuma(region, baseBounds, roiW, roiH)

        val template = StoryUiTemplates.diamond
        val tw = template.width
        val th = template.height
        val tZero = template.zeroMean
        val tNorm = template.norm
        val patchCount = tw * th
        val minVarSum = patchCount * DIAMOND_EVIDENCE_MIN_STD * DIAMOND_EVIDENCE_MIN_STD
        val maxY = roiH - th
        val maxX = minOf(DIAMOND_SEARCH_MAX_X, roiW - tw)

        var bestNcc = -1f
        var bestStd = 0f
        var bestX = 0
        var bestY = 0

        for (y in 0..maxY) {
            for (x in DIAMOND_SEARCH_MIN_X..maxX) {
                var sum = 0.0
                var sumSq = 0.0
                var dot = 0.0
                var tIdx = 0
                for (dy in 0 until th) {
                    val rowOffset = (y + dy) * roiW + x
                    for (dx in 0 until tw) {
                        val v = roiLuma[rowOffset + dx].toDouble()
                        sum += v
                        sumSq += v * v
                        dot += v * tZero[tIdx++]
                    }
                }
                val varSum = sumSq - (sum * sum) / patchCount
                if (varSum < minVarSum) continue
                val ncc = (dot / (sqrt(varSum) * tNorm)).toFloat()
                if (ncc > bestNcc) {
                    bestNcc = ncc
                    bestStd = sqrt(varSum / patchCount).toFloat()
                    bestX = x
                    bestY = y
                }
            }
        }

        var bestContrast = 0f
        if (bestNcc >= DIAMOND_EVIDENCE_MIN_NCC) {
            val patch = FloatArray(patchCount)
            var outIdx = 0
            for (dy in 0 until th) {
                val rowOffset = (bestY + dy) * roiW + bestX
                for (dx in 0 until tw) {
                    patch[outIdx++] = roiLuma[rowOffset + dx]
                }
            }
            patch.sort()
            val median = percentileSorted(patch, 0.50f)
            val p95 = percentileSorted(patch, 0.95f)
            bestContrast = p95 - median
        }

        val shapeVisible = bestNcc >= DIAMOND_STRICT_MIN_NCC &&
            bestStd >= DIAMOND_STRICT_MIN_STD &&
            bestContrast >= DIAMOND_STRICT_MIN_CONTRAST
        val evidence = shapeVisible || (
            bestNcc >= DIAMOND_EVIDENCE_MIN_NCC &&
                bestStd >= DIAMOND_EVIDENCE_MIN_STD &&
                bestContrast >= DIAMOND_EVIDENCE_MIN_CONTRAST
            )

        FgoLogger.debug(
            tag,
            "Dialogue complete marker visible=$shapeVisible evidence=$evidence " +
                "ncc=${formatScore(bestNcc)} std=${formatScore(bestStd)} " +
                "contrast=${formatScore(bestContrast)} pos=($bestX,$bestY) bounds=$baseBounds"
        )
        return DialogueMarkerReport(shapeVisible = shapeVisible, evidence = evidence)
    }

    /**
     * Detects FGO's continue diamond after dialogue typing completes.
     */
    fun isDialogueCompleteMarkerVisible(bitmap: Bitmap, markerRegion: Rect): Boolean =
        dialogueCompleteMarkerReport(bitmap, markerRegion).shapeVisible

    internal fun isDialogueCompleteMarkerVisible(
        bitmap: Bitmap,
        markerRegion: Rect,
        pixels: FramePixelReader
    ): Boolean = dialogueCompleteMarkerReport(bitmap, markerRegion, pixels).shapeVisible

    private fun matchFixedChoiceLayout(
        bitmap: Bitmap,
        fixedSlotLayouts: List<List<Rect>>,
        rawButtons: List<Rect>?,
        pixels: FramePixelReader
    ): List<Rect> {
        val viewport = FgoViewportLayout.viewportForScreen(bitmap.width, bitmap.height)
        if (viewport.width() <= 0 || viewport.height() <= 0) return emptyList()
        val scaleX = viewport.width() / REFERENCE_WIDTH
        val scaleY = viewport.height() / REFERENCE_HEIGHT

        val candidateLayouts = fixedSlotLayouts
            .filter { it.isNotEmpty() }
            .sortedByDescending { it.size }
            .mapNotNull { layout ->
                val clipped = layout.mapNotNull { clampToBitmap(it, bitmap) }
                if (clipped.size != layout.size) return@mapNotNull null
                if (rawButtons != null && !layoutSupportedByRawButtons(bitmap, clipped, rawButtons)) {
                    return@mapNotNull null
                }
                clipped
            }
        if (candidateLayouts.isEmpty()) return emptyList()

        val allSlots = candidateLayouts.flatten()
        val yPad = (CHOICE_STRIP_PAD_REF * scaleY).roundToInt().coerceAtLeast(4)
        val stripTop = (allSlots.minOf { it.top } - yPad).coerceIn(0, bitmap.height)
        val stripBottom = (allSlots.maxOf { it.bottom } + yPad).coerceIn(stripTop, bitmap.height)
        val xPad = (CHOICE_STRIP_PAD_REF * scaleX).roundToInt().coerceAtLeast(4)
        val leftStrip = Bounds(
            (viewport.left + CHOICE_LEFT_CORNER_LEFT_REF * scaleX).roundToInt() - xPad,
            stripTop,
            (viewport.left + CHOICE_LEFT_CORNER_RIGHT_REF * scaleX).roundToInt() + xPad,
            stripBottom
        ).clamp(bitmap.width, bitmap.height)
        val rightStrip = Bounds(
            (viewport.left + CHOICE_RIGHT_CORNER_LEFT_REF * scaleX).roundToInt() - xPad,
            stripTop,
            (viewport.left + CHOICE_RIGHT_CORNER_RIGHT_REF * scaleX).roundToInt() + xPad,
            stripBottom
        ).clamp(bitmap.width, bitmap.height)
        if (leftStrip.isEmpty || rightStrip.isEmpty) return emptyList()

        val leftRegion = pixels.read(leftStrip)
        val rightRegion = pixels.read(rightStrip)
        val corners = StoryUiTemplates.choiceCorners
        val slotScoreCache = HashMap<Long, Float>(16)

        for (layout in candidateLayouts) {
            var allPass = true
            val scores = FloatArray(layout.size)
            for (i in layout.indices) {
                val slot = layout[i]
                val key = (slot.top.toLong() shl 32) or (slot.bottom.toLong() and 0xFFFFFFFFL)
                val score = slotScoreCache.getOrPut(key) {
                    scoreChoiceSlot(
                        slot = slot,
                        viewport = viewport,
                        scaleX = scaleX,
                        scaleY = scaleY,
                        leftRegion = leftRegion,
                        rightRegion = rightRegion,
                        corners = corners
                    )
                }
                scores[i] = score
                if (score < CHOICE_MIN_NCC) {
                    allPass = false
                    break
                }
            }
            if (allPass) {
                FgoLogger.debug(
                    tag,
                    "Fixed choice template accepted: count=${layout.size}, " +
                        "scores=${scores.joinToString(prefix = "[", postfix = "]") { formatScore(it) }}"
                )
                return layout
            }
        }
        return emptyList()
    }

    private fun scoreChoiceSlot(
        slot: Rect,
        viewport: Rect,
        scaleX: Float,
        scaleY: Float,
        leftRegion: FramePixelReader.Region,
        rightRegion: FramePixelReader.Region,
        corners: List<StoryUiTemplates.ChoiceCornerTemplate>
    ): Float {
        val leftX0 = viewport.left + CHOICE_LEFT_CORNER_LEFT_REF * scaleX
        val leftX1 = viewport.left + CHOICE_LEFT_CORNER_RIGHT_REF * scaleX
        val rightX0 = viewport.left + CHOICE_RIGHT_CORNER_LEFT_REF * scaleX
        val rightX1 = viewport.left + CHOICE_RIGHT_CORNER_RIGHT_REF * scaleX
        val outerY = CHOICE_CORNER_OUTER_Y_REF * scaleY
        val innerY = CHOICE_CORNER_INNER_Y_REF * scaleY

        var bestSlotScore = -1f
        for (dyRef in CHOICE_DY_OFFSETS_REF) {
            val dy = dyRef * scaleY
            val topY0 = slot.top + dy - outerY
            val topY1 = slot.top + dy + innerY
            val botY0 = slot.bottom + dy - innerY
            val botY1 = slot.bottom + dy + outerY

            // Evaluate left side pair (TL & BL) first; if both pass strongly, right side isn't even needed
            // unless we want the max score across both sides.
            val tl = scoreCorner(leftRegion, leftX0, topY0, leftX1, topY1, corners[0])
            val bl = if (tl >= CHOICE_MIN_NCC) {
                scoreCorner(leftRegion, leftX0, botY0, leftX1, botY1, corners[2])
            } else {
                -1f
            }
            val leftPair = minOf(tl, bl)
            if (leftPair >= CHOICE_FAST_ACCEPT_NCC) return leftPair

            val tr = scoreCorner(rightRegion, rightX0, topY0, rightX1, topY1, corners[1])
            val br = if (tr >= CHOICE_MIN_NCC) {
                scoreCorner(rightRegion, rightX0, botY0, rightX1, botY1, corners[3])
            } else {
                -1f
            }
            val rightPair = minOf(tr, br)
            val pairScore = maxOf(leftPair, rightPair)
            if (pairScore > bestSlotScore) bestSlotScore = pairScore
            if (bestSlotScore >= CHOICE_FAST_ACCEPT_NCC) return bestSlotScore
        }
        return bestSlotScore
    }

    private fun scoreCorner(
        region: FramePixelReader.Region,
        rx0: Float,
        ry0: Float,
        rx1: Float,
        ry1: Float,
        template: StoryUiTemplates.ChoiceCornerTemplate
    ): Float {
        val tw = template.width
        val th = template.height
        val stepX = (rx1 - rx0) / tw
        val stepY = (ry1 - ry0) / th
        val b = region.bounds
        val minX = b.left.toFloat()
        val maxX = (b.right - 1).toFloat()
        val minY = b.top.toFloat()
        val maxY = (b.bottom - 1).toFloat()
        if (maxX < minX || maxY < minY) return -1f

        val maskIndices = template.maskIndices
        val maskCount = maskIndices.size
        val rgbCount = maskCount * 3
        val tZero = template.zeroMeanRgb

        val maskLuma = FloatArray(maskCount)
        var lumaSum = 0.0
        var lumaSumSq = 0.0
        var rgbSum = 0.0
        var rgbSumSq = 0.0
        var dot = 0.0
        var tIdx = 0

        for (i in 0 until maskCount) {
            val cell = maskIndices[i]
            val cx = cell % tw
            val cy = cell / tw
            val sx = (rx0 + (cx + 0.5f) * stepX - 0.5f).coerceIn(minX, maxX)
            val sy = (ry0 + (cy + 0.5f) * stepY - 0.5f).coerceIn(minY, maxY)
            val x0 = floor(sx).toInt()
            val y0 = floor(sy).toInt()
            val x1 = (x0 + 1).coerceAtMost(b.right - 1)
            val y1 = (y0 + 1).coerceAtMost(b.bottom - 1)
            val fx = sx - x0
            val fy = sy - y0
            val w00 = (1f - fx) * (1f - fy)
            val w01 = fx * (1f - fy)
            val w10 = (1f - fx) * fy
            val w11 = fx * fy

            val p00 = region.getPixel(x0, y0)
            val p01 = region.getPixel(x1, y0)
            val p10 = region.getPixel(x0, y1)
            val p11 = region.getPixel(x1, y1)

            val r = (((p00 shr 16) and 0xFF) * w00 + ((p01 shr 16) and 0xFF) * w01 +
                ((p10 shr 16) and 0xFF) * w10 + ((p11 shr 16) and 0xFF) * w11).toDouble()
            val g = (((p00 shr 8) and 0xFF) * w00 + ((p01 shr 8) and 0xFF) * w01 +
                ((p10 shr 8) and 0xFF) * w10 + ((p11 shr 8) and 0xFF) * w11).toDouble()
            val bl = ((p00 and 0xFF) * w00 + (p01 and 0xFF) * w01 +
                (p10 and 0xFF) * w10 + (p11 and 0xFF) * w11).toDouble()

            val luma = 0.299 * r + 0.587 * g + 0.114 * bl
            maskLuma[i] = luma.toFloat()
            lumaSum += luma
            lumaSumSq += luma * luma

            rgbSum += r + g + bl
            rgbSumSq += r * r + g * g + bl * bl
            dot += r * tZero[tIdx++] + g * tZero[tIdx++] + bl * tZero[tIdx++]
        }

        // Visibility gate 1: sufficient contrast variation (rejects faint fades & flat regions).
        val lumaVar = lumaSumSq / maskCount - (lumaSum / maskCount) * (lumaSum / maskCount)
        if (lumaVar < CHOICE_CORNER_MIN_STD * CHOICE_CORNER_MIN_STD) return -1f

        val rgbVarSum = rgbSumSq - (rgbSum * rgbSum) / rgbCount
        if (rgbVarSum <= 1e-6) return -1f
        val ncc = (dot / (sqrt(rgbVarSum) * template.normRgb)).toFloat()
        if (ncc < CHOICE_MIN_NCC) return ncc

        // Visibility gate 2 & 3 (only evaluated when NCC passes): dark plate interior + visible bright bevel.
        val interiorIndices = template.interiorIndices
        val interiorLuma = FloatArray(interiorIndices.size)
        for (i in interiorIndices.indices) {
            val cell = interiorIndices[i]
            val cx = cell % tw
            val cy = cell / tw
            val sx = (rx0 + (cx + 0.5f) * stepX - 0.5f).coerceIn(minX, maxX)
            val sy = (ry0 + (cy + 0.5f) * stepY - 0.5f).coerceIn(minY, maxY)
            val x0 = floor(sx).toInt()
            val y0 = floor(sy).toInt()
            val x1 = (x0 + 1).coerceAtMost(b.right - 1)
            val y1 = (y0 + 1).coerceAtMost(b.bottom - 1)
            val fx = sx - x0
            val fy = sy - y0
            val w00 = (1f - fx) * (1f - fy)
            val w01 = fx * (1f - fy)
            val w10 = (1f - fx) * fy
            val w11 = fx * fy
            val p00 = region.getPixel(x0, y0)
            val p01 = region.getPixel(x1, y0)
            val p10 = region.getPixel(x0, y1)
            val p11 = region.getPixel(x1, y1)
            val r = ((p00 shr 16) and 0xFF) * w00 + ((p01 shr 16) and 0xFF) * w01 +
                ((p10 shr 16) and 0xFF) * w10 + ((p11 shr 16) and 0xFF) * w11
            val g = ((p00 shr 8) and 0xFF) * w00 + ((p01 shr 8) and 0xFF) * w01 +
                ((p10 shr 8) and 0xFF) * w10 + ((p11 shr 8) and 0xFF) * w11
            val bl = (p00 and 0xFF) * w00 + (p01 and 0xFF) * w01 +
                (p10 and 0xFF) * w10 + (p11 and 0xFF) * w11
            interiorLuma[i] = 0.299f * r + 0.587f * g + 0.114f * bl
        }
        interiorLuma.sort()
        val interiorMedian = percentileSorted(interiorLuma, 0.50f)
        if (interiorMedian > CHOICE_CORNER_MAX_INTERIOR_LUMA) return -1f

        maskLuma.sort()
        val bevelPeak = percentileSorted(maskLuma, 0.95f)
        if (bevelPeak - interiorMedian < CHOICE_CORNER_MIN_CONTRAST) return -1f

        return ncc
    }

    private fun sampleRegionLuma(
        region: FramePixelReader.Region,
        bounds: Rect,
        dstW: Int,
        dstH: Int
    ): FloatArray {
        val out = FloatArray(dstW * dstH)
        val srcW = bounds.width().toFloat()
        val srcH = bounds.height().toFloat()
        val minX = bounds.left.toFloat()
        val maxX = (bounds.right - 1).toFloat()
        val minY = bounds.top.toFloat()
        val maxY = (bounds.bottom - 1).toFloat()
        val stepX = srcW / dstW
        val stepY = srcH / dstH

        val x0s = IntArray(dstW)
        val x1s = IntArray(dstW)
        val fxs = FloatArray(dstW)
        for (x in 0 until dstW) {
            val sx = (minX + (x + 0.5f) * stepX - 0.5f).coerceIn(minX, maxX)
            val x0 = floor(sx).toInt()
            x0s[x] = x0
            x1s[x] = (x0 + 1).coerceAtMost(bounds.right - 1)
            fxs[x] = sx - x0
        }

        var outIdx = 0
        for (y in 0 until dstH) {
            val sy = (minY + (y + 0.5f) * stepY - 0.5f).coerceIn(minY, maxY)
            val y0 = floor(sy).toInt()
            val y1 = (y0 + 1).coerceAtMost(bounds.bottom - 1)
            val fy = sy - y0
            val oneMinusFy = 1f - fy
            for (x in 0 until dstW) {
                val fx = fxs[x]
                val oneMinusFx = 1f - fx
                val x0 = x0s[x]
                val x1 = x1s[x]
                val w00 = oneMinusFx * oneMinusFy
                val w01 = fx * oneMinusFy
                val w10 = oneMinusFx * fy
                val w11 = fx * fy
                val p00 = region.getPixel(x0, y0)
                val p01 = region.getPixel(x1, y0)
                val p10 = region.getPixel(x0, y1)
                val p11 = region.getPixel(x1, y1)
                val r = ((p00 shr 16) and 0xFF) * w00 + ((p01 shr 16) and 0xFF) * w01 +
                    ((p10 shr 16) and 0xFF) * w10 + ((p11 shr 16) and 0xFF) * w11
                val g = ((p00 shr 8) and 0xFF) * w00 + ((p01 shr 8) and 0xFF) * w01 +
                    ((p10 shr 8) and 0xFF) * w10 + ((p11 shr 8) and 0xFF) * w11
                val bl = (p00 and 0xFF) * w00 + (p01 and 0xFF) * w01 +
                    (p10 and 0xFF) * w10 + (p11 and 0xFF) * w11
                out[outIdx++] = 0.299f * r + 0.587f * g + 0.114f * bl
            }
        }
        return out
    }

    private fun layoutSupportedByRawButtons(
        bitmap: Bitmap,
        layout: List<Rect>,
        rawButtons: List<Rect>
    ): Boolean {
        val clippedRaws = rawButtons.mapNotNull { clampToBitmap(it, bitmap) }
        if (clippedRaws.isEmpty()) return false
        return layout.all { slot ->
            clippedRaws.any { raw ->
                val widthRatio = raw.width().toFloat() / slot.width().coerceAtLeast(1)
                val heightRatio = raw.height().toFloat() / slot.height().coerceAtLeast(1)
                widthRatio >= MIN_RAW_WIDTH_RATIO &&
                    heightRatio in MIN_RAW_HEIGHT_RATIO..MAX_RAW_HEIGHT_RATIO &&
                    verticalOverlapRatio(raw, slot) >= MIN_RAW_SLOT_OVERLAP_RATIO
            }
        }
    }

    private fun verticalOverlapRatio(first: Rect, second: Rect): Float {
        val overlap = minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)
        if (overlap <= 0) return 0f
        return overlap.toFloat() / minOf(first.height(), second.height()).coerceAtLeast(1)
    }

    private fun clampToBitmap(rect: Rect, bitmap: Bitmap): Rect? {
        return Rect(rect).takeIf { clipped ->
            clipped.intersect(0, 0, bitmap.width, bitmap.height) &&
                clipped.width() > 0 &&
                clipped.height() > 0
        }
    }

    private fun percentileSorted(sorted: FloatArray, fraction: Float): Float {
        if (sorted.isEmpty()) return 0f
        val pos = (sorted.size - 1) * fraction
        val low = floor(pos).toInt()
        val high = (low + 1).coerceAtMost(sorted.size - 1)
        val frac = pos - low
        return sorted[low] * (1f - frac) + sorted[high] * frac
    }

    private fun formatScore(value: Float): String = ((value * 1000f).roundToInt() / 1000f).toString()
}

/**
 * Result of one continue-diamond check.
 *
 * @property shapeVisible the strict double-diamond match used as the primary completion signal
 * @property evidence softer template evidence used by the three-frame completion fallback
 */
data class DialogueMarkerReport(
    val shapeVisible: Boolean,
    val evidence: Boolean
)
