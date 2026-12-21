package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Rect
import com.fgogotran.util.FgoLogger
import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.framePixels
import com.fgogotran.util.pixelBounds
import com.fgogotran.util.read
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pixel-based checks for FGO story UI markers.
 *
 * Dialogue/name OCR uses fixed viewport regions. This detector only owns the
 * cheap pixel checks that are still part of the active auto-mode path.
 */
@Singleton
class BackgroundDetector @Inject constructor() {

    companion object {
        private const val CHOICE_LEFT_ANCHOR_START_RATIO = 0.02f
        private const val CHOICE_LEFT_ANCHOR_END_RATIO = 0.22f
        private const val CHOICE_RIGHT_ANCHOR_START_RATIO = 0.76f
        private const val CHOICE_RIGHT_ANCHOR_END_RATIO = 0.98f
        private const val MIN_CHOICE_LEFT_ANCHOR_DARK_RATIO = 0.58f
        private const val MIN_CHOICE_RIGHT_ANCHOR_DARK_RATIO = 0.48f
        private const val MIN_CHOICE_HEIGHT = 30
        private const val CHOICE_BEVEL_THICKNESS_REF = 6f
        private const val CHOICE_TEXT_STROKE_HEIGHT_REF = 8f
        private const val MIN_FIXED_CHOICE_SLOT_DARK_RATIO = 0.72f
        private const val MIN_FIXED_CHOICE_RAW_OVERLAP_RATIO = 0.22f
        private const val MIN_FIXED_CHOICE_BEVEL_RATIO = 0.72f
        private const val MIN_PARTIAL_FIXED_CHOICE_DARK_RATIO = 0.72f
        private const val MIN_PARTIAL_FIXED_CHOICE_HEIGHT_RATIO = 0.80f
        private const val MAX_PARTIAL_FIXED_CHOICE_HEIGHT_RATIO = 1.10f
        private const val MIN_PARTIAL_FIXED_CHOICE_WIDTH_RATIO = 0.86f
        private const val MIN_PARTIAL_FIXED_CHOICE_SLOT_OVERLAP_RATIO = 0.85f

        // Native FGO choice plate bevel geometry in 1920x1080 reference space.
        private const val CHOICE_HORIZONTAL_BEVEL_LEFT_REF = 280f
        private const val CHOICE_HORIZONTAL_BEVEL_RIGHT_REF = 1640f
        private const val CHOICE_LEFT_BEVEL_MIN_X_REF = 226f
        private const val CHOICE_LEFT_BEVEL_MAX_X_REF = 248f
        private const val CHOICE_RIGHT_BEVEL_MIN_X_REF = 1672f
        private const val CHOICE_RIGHT_BEVEL_MAX_X_REF = 1696f
        private const val CHOICE_CHAMFER_VERTICAL_CLEARANCE_REF = 38f
        private const val CHOICE_SQUARE_CORNER_VERTICAL_CLEARANCE_REF = 10f
        private const val CHOICE_HORIZONTAL_BEVEL_OUTER_PAD_REF = 5f
        private const val CHOICE_HORIZONTAL_BEVEL_INNER_PAD_REF = 8f

        private const val COMPLETE_MARKER_MIN_ASPECT = 0.42f
        private const val COMPLETE_MARKER_MAX_ASPECT = 0.95f
        private const val COMPLETE_MARKER_EDGE_GUARD_PX = 2

        private const val MIN_MARKER_COMPONENT_PIXELS = 8
        private const val COMPONENT_EVIDENCE_MIN_ASPECT = 0.38f
        private const val COMPONENT_EVIDENCE_MAX_ASPECT = 1.05f
        private const val COMPONENT_EVIDENCE_MIN_COMPACTNESS = 0.28f
        private const val COMPONENT_EVIDENCE_MAX_COMPACTNESS = 0.85f
    }

    private val tag = "BackgroundDetector"

    private data class MarkerColorProfile(
        val r: Int,
        val g: Int,
        val b: Int,
        val luminance: Int
    )

    private data class ChoiceSlotScore(
        val darkRatio: Float,
        val topBevelRatio: Float,
        val bottomBevelRatio: Float,
        val leftBevelRatio: Float,
        val rightBevelRatio: Float
    ) {
        val sideBevelRatio: Float
            get() = maxOf(leftBevelRatio, rightBevelRatio)

        val hasBorder: Boolean
            get() = topBevelRatio >= MIN_FIXED_CHOICE_BEVEL_RATIO &&
                bottomBevelRatio >= MIN_FIXED_CHOICE_BEVEL_RATIO &&
                sideBevelRatio >= MIN_FIXED_CHOICE_BEVEL_RATIO

        val isVisible: Boolean
            get() = darkRatio >= MIN_FIXED_CHOICE_SLOT_DARK_RATIO && hasBorder

        val combinedScore: Float
            get() = darkRatio + topBevelRatio + bottomBevelRatio + sideBevelRatio
    }

    private data class FixedChoiceLayoutCandidate(
        val slots: List<Rect>,
        val matches: List<FixedChoiceSlotMatch>
    ) {
        val combinedScore: Float
            get() = matches.sumOf { it.combinedScore.toDouble() }.toFloat()
    }

    private data class RawChoiceGeometryMatch(
        val raw: Rect,
        val widthRatio: Float,
        val heightRatio: Float,
        val slotOverlapRatio: Float
    )

    private data class PartialChoiceSlotScore(
        val rawDarkRatio: Float,
        val widthRatio: Float,
        val heightRatio: Float,
        val slotOverlapRatio: Float
    ) {
        val isVisible: Boolean
            get() = rawDarkRatio >= MIN_PARTIAL_FIXED_CHOICE_DARK_RATIO &&
                widthRatio >= MIN_PARTIAL_FIXED_CHOICE_WIDTH_RATIO &&
                heightRatio in MIN_PARTIAL_FIXED_CHOICE_HEIGHT_RATIO..MAX_PARTIAL_FIXED_CHOICE_HEIGHT_RATIO &&
                slotOverlapRatio >= MIN_PARTIAL_FIXED_CHOICE_SLOT_OVERLAP_RATIO

        val combinedScore: Float
            get() = rawDarkRatio + widthRatio + slotOverlapRatio
    }

    private data class FixedChoiceSlotMatch(
        val fixedScore: ChoiceSlotScore,
        val partialScore: PartialChoiceSlotScore
    ) {
        val isVisible: Boolean
            get() = fixedScore.isVisible && partialScore.isVisible

        val combinedScore: Float
            get() = fixedScore.combinedScore + partialScore.combinedScore

        fun debugString(): String {
            return "fixed(dark=${fixedScore.darkRatio},top=${fixedScore.topBevelRatio}," +
                "bottom=${fixedScore.bottomBevelRatio},left=${fixedScore.leftBevelRatio}," +
                "right=${fixedScore.rightBevelRatio})/" +
                "raw(dark=${partialScore.rawDarkRatio},height=${partialScore.heightRatio}," +
                "overlap=${partialScore.slotOverlapRatio})"
        }
    }

    /**
     * Locates repeated black choice panels inside the known story choice zone.
     */
    fun detectChoiceButtons(bitmap: Bitmap, searchRegion: Rect): List<Rect> =
        detectChoiceButtons(bitmap, searchRegion, bitmap.framePixels())

    /** Negative-only shortcut; possible panels still use the unchanged full detector. */
    internal fun mayContainChoiceButtons(
        bitmap: Bitmap,
        searchRegion: Rect,
        pixels: FramePixelReader
    ): Boolean {
        if (pixels.width != bitmap.width || pixels.height != bitmap.height) return true
        val bounds = choiceSearchBounds(bitmap, searchRegion)
        return ChoicePixelSampler(pixels).mayContainDarkPanelRows(
            anchor = choiceLeftAnchor(bounds).pixelBounds(),
            minimumHeight = minimumChoiceHeight(bitmap.height),
            maximumGapRows = maximumChoiceTextGapRows(bitmap),
            minimumDarkRatio = MIN_CHOICE_LEFT_ANCHOR_DARK_RATIO
        )
    }

    internal fun detectChoiceButtons(
        bitmap: Bitmap,
        searchRegion: Rect,
        pixels: FramePixelReader
    ): List<Rect> {
        val bounds = choiceSearchBounds(bitmap, searchRegion)
        if (bounds.width() <= 0 || bounds.height() <= 0) return emptyList()

        val minHeight = minimumChoiceHeight(bitmap.height)
        val maxGapRows = maximumChoiceLightGapRows(bitmap)
        val maxTextGapRows = maximumChoiceTextGapRows(bitmap)
        val maxHeight = (bitmap.height * 0.15f).toInt().coerceAtLeast(120)
        val edgePadding = (bitmap.height * 0.006f).toInt().coerceAtLeast(3)
        val width = bounds.width()
        val leftAnchor = choiceLeftAnchor(bounds)
        val rightAnchor = Rect(
            bounds.left + (width * CHOICE_RIGHT_ANCHOR_START_RATIO).toInt(),
            bounds.top,
            bounds.left + (width * CHOICE_RIGHT_ANCHOR_END_RATIO).toInt(),
            bounds.bottom
        )
        // Do not copy the full choice zone on every idle dialogue frame.
        pixels.read(leftAnchor)
        pixels.read(rightAnchor)
        val samples = ChoicePixelSampler(pixels)
        val buttons = mutableListOf<Rect>()
        var darkRunStart: Int? = null
        var lastDarkRow = bounds.top
        var lightGapRows = 0
        var gapLimit = maxGapRows

        // Centered dashes leave dark margins in the outer third of each anchor.
        // Bright menu and title streaks can have similar averages but fill these edges.
        fun hasDarkMargins(y: Int): Boolean =
            samples.darkRatioInRow(leftAnchor.left, leftAnchor.left + leftAnchor.width() / 3, y) >=
                MIN_FIXED_CHOICE_SLOT_DARK_RATIO &&
                samples.darkRatioInRow(rightAnchor.right - rightAnchor.width() / 3, rightAnchor.right, y) >=
                MIN_FIXED_CHOICE_SLOT_DARK_RATIO

        fun finishRun(bottom: Int) {
            val top = darkRunStart ?: return
            addChoiceButton(
                buttons = buttons,
                searchRegion = bounds,
                left = bounds.left,
                right = bounds.right,
                top = top,
                bottom = bottom,
                minHeight = minHeight,
                maxHeight = maxHeight,
                edgePadding = edgePadding
            )
            darkRunStart = null
            lightGapRows = 0
        }

        for (y in bounds.top until bounds.bottom) {
            val leftDark = samples.darkRatioInRow(leftAnchor.left, leftAnchor.right, y)
            // A horizontal stroke can cover both anchors for longer than a bevel is thick.
            // Only bridge it inside an existing run if both sides retain dark plate pixels
            // on every interrupted row. A bright bevel still ends the run as before.
            val bothPartlyDark = leftDark >= MIN_CHOICE_RIGHT_ANCHOR_DARK_RATIO &&
                samples.darkRatioInRow(rightAnchor.left, rightAnchor.right, y) >= MIN_CHOICE_RIGHT_ANCHOR_DARK_RATIO
            val isPanelRow = bothPartlyDark && leftDark >= MIN_CHOICE_LEFT_ANCHOR_DARK_RATIO
            if (isPanelRow) {
                if (darkRunStart == null) darkRunStart = y
                lastDarkRow = y
                lightGapRows = 0
                gapLimit = maxTextGapRows
            } else if (darkRunStart != null) {
                if (gapLimit > maxGapRows && (!bothPartlyDark || !hasDarkMargins(y))) {
                    gapLimit = maxGapRows
                }
                lightGapRows++
                if (lightGapRows > gapLimit) {
                    finishRun(lastDarkRow + 1)
                }
            }
        }

        if (darkRunStart != null) {
            finishRun(lastDarkRow + 1)
        }

        FgoLogger.info(tag, "Choice zone detected ${buttons.size} panels in $bounds ${buttons.map { it.flattenToString() }}")
        return buttons
    }

    private fun choiceSearchBounds(bitmap: Bitmap, searchRegion: Rect): Rect = Rect(
        searchRegion.left.coerceIn(0, bitmap.width),
        searchRegion.top.coerceIn(0, bitmap.height),
        searchRegion.right.coerceIn(0, bitmap.width),
        searchRegion.bottom.coerceIn(0, bitmap.height)
    )

    private fun choiceLeftAnchor(bounds: Rect): Rect = Rect(
        bounds.left + (bounds.width() * CHOICE_LEFT_ANCHOR_START_RATIO).toInt(),
        bounds.top,
        bounds.left + (bounds.width() * CHOICE_LEFT_ANCHOR_END_RATIO).toInt(),
        bounds.bottom
    )

    // At 1080p a dense text stroke can interrupt both anchors for five rows.
    // Round the bevel first so a four-row bevel at 768p still breaks the run.
    private fun maximumChoiceLightGapRows(bitmap: Bitmap): Int {
        val scale = FgoViewportLayout.viewportScaleForScreen(bitmap.width, bitmap.height)
        return ((CHOICE_BEVEL_THICKNESS_REF * scale).roundToInt() - 1).coerceAtLeast(3)
    }

    private fun maximumChoiceTextGapRows(bitmap: Bitmap): Int {
        val scale = FgoViewportLayout.viewportScaleForScreen(bitmap.width, bitmap.height)
        return (CHOICE_TEXT_STROKE_HEIGHT_REF * scale).roundToInt().coerceAtLeast(3)
    }

    private fun minimumChoiceHeight(bitmapHeight: Int): Int =
        (bitmapHeight * 0.055f).toInt().coerceAtLeast(MIN_CHOICE_HEIGHT)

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
        val fixedButtons = fixedChoiceButtons(bitmap, rawButtons, fixedSlotLayouts, pixels)
        if (fixedButtons != null) {
            FgoLogger.debug(
                tag,
                "Snapped choice panels to fixed FGO layout: raw=${rawButtons.map { it.flattenToString() }} " +
                    "fixed=${fixedButtons.map { it.flattenToString() }}"
            )
            return fixedButtons
        }
        if (rawButtons.isNotEmpty()) {
            FgoLogger.debug(
                tag,
                "Discarding raw choice evidence that did not match a fixed FGO layout: " +
                    rawButtons.map { it.flattenToString() }
            )
        }
        return emptyList()
    }

    /**
     * One-shot report for the continue diamond: strict shape and component evidence.
     * Only a missed, edge-connected marker can trigger a second pass for fallback evidence.
     */
    fun dialogueCompleteMarkerReport(bitmap: Bitmap, markerRegion: Rect): DialogueMarkerReport =
        dialogueCompleteMarkerReport(bitmap, markerRegion, bitmap.framePixels())

    internal fun dialogueCompleteMarkerReport(
        bitmap: Bitmap,
        markerRegion: Rect,
        pixels: FramePixelReader
    ): DialogueMarkerReport {
        val baseBounds = clampMarkerBounds(bitmap, markerRegion)
        if (baseBounds.width() <= 0 || baseBounds.height() <= 0) {
            return DialogueMarkerReport(
                shapeVisible = false,
                evidence = false
            )
        }

        val markerPixels = pixels.read(baseBounds)
        val markerProfile = completeMarkerColorProfile(markerPixels, baseBounds)
        val components = markerComponents(markerPixels, baseBounds, markerProfile)
        val regionWidth = baseBounds.width()
        val regionHeight = baseBounds.height()
        val shapeVisible = components.any { it.matchesStrictShape(regionWidth, regionHeight) }
        val componentEvidence = components.any { component ->
            component.matchesDiamondEvidence(regionWidth, regionHeight)
        }
        // Never promote a recovered shape to strict: that would bypass choice detection.
        val edgeEvidence = !shapeVisible && !componentEvidence &&
            hasEdgeDiamond(markerPixels, baseBounds, markerProfile, components)
        val evidence = componentEvidence || edgeEvidence
        val componentSummary = components
            .joinToString("; ") { component ->
                "px=${component.pixels},size=${component.width}x${component.height}," +
                    "aspect=${component.aspect},fill=${component.compactness}," +
                    "center=${component.centerX.toInt()},${component.centerY.toInt()}," +
                    "edge=${component.touchesRegionEdge(regionWidth, regionHeight)}"
            }
            .ifBlank { "none" }

        FgoLogger.debug(
            tag,
            "Dialogue complete marker visible=$shapeVisible markerShape=$shapeVisible bounds=$baseBounds " +
                "componentEvidence=$componentEvidence edgeEvidence=$edgeEvidence " +
                "evidence=$evidence components=[$componentSummary]"
        )
        return DialogueMarkerReport(
            shapeVisible = shapeVisible,
            evidence = evidence
        )
    }

    /**
     * Detects FGO's continue diamond after dialogue typing completes.
     */
    fun isDialogueCompleteMarkerVisible(bitmap: Bitmap, markerRegion: Rect): Boolean =
        dialogueCompleteMarkerReport(bitmap, markerRegion).shapeVisible

    internal fun isDialogueCompleteMarkerVisible(bitmap: Bitmap, markerRegion: Rect, pixels: FramePixelReader): Boolean =
        dialogueCompleteMarkerReport(bitmap, markerRegion, pixels).shapeVisible

    private fun clampMarkerBounds(bitmap: Bitmap, markerRegion: Rect): Rect =
        Rect(
            markerRegion.left.coerceIn(0, bitmap.width),
            markerRegion.top.coerceIn(0, bitmap.height),
            markerRegion.right.coerceIn(0, bitmap.width),
            markerRegion.bottom.coerceIn(0, bitmap.height)
        )

    /** One white blob found inside the continue-diamond region. */
    private data class MarkerComponent(
        val pixels: Int,
        val minX: Int,
        val minY: Int,
        val maxX: Int,
        val maxY: Int
    ) {
        val width: Int get() = maxX - minX + 1
        val height: Int get() = maxY - minY + 1
        val aspect: Float get() = width.toFloat() / height.coerceAtLeast(1)
        val compactness: Float
            get() = pixels.toFloat() / (width * height).coerceAtLeast(1).toFloat()
        val centerX: Float get() = (minX + maxX) / 2f
        val centerY: Float get() = (minY + maxY) / 2f

        fun touchesRegionEdge(regionWidth: Int, regionHeight: Int): Boolean =
            minX <= COMPLETE_MARKER_EDGE_GUARD_PX ||
                minY <= COMPLETE_MARKER_EDGE_GUARD_PX ||
                maxX >= regionWidth - 1 - COMPLETE_MARKER_EDGE_GUARD_PX ||
                maxY >= regionHeight - 1 - COMPLETE_MARKER_EDGE_GUARD_PX

        /** The strict test the dialogue-complete gate has always used. */
        fun matchesStrictShape(regionWidth: Int, regionHeight: Int): Boolean {
            val minPixels = maxOf(35, (regionWidth * regionHeight * 0.015f).toInt())
            val minWidth = maxOf(10, (regionWidth * 0.16f).toInt())
            val minHeight = maxOf(18, (regionHeight * 0.34f).toInt())
            val maxWidth = maxOf(minWidth, (regionWidth * 0.78f).toInt())
            val maxHeight = maxOf(minHeight, (regionHeight * 0.98f).toInt())
            return pixels >= minPixels &&
                width in minWidth..maxWidth &&
                height in minHeight..maxHeight &&
                aspect in COMPLETE_MARKER_MIN_ASPECT..COMPLETE_MARKER_MAX_ASPECT &&
                !touchesRegionEdge(regionWidth, regionHeight)
        }

        /**
         * Loose, position-independent evidence for the known jumping diamond graphic.
         * The component may move inside the marker rectangle; only its area, proportions,
         * fill density and edge distance are used here.
         */
        fun matchesDiamondEvidence(regionWidth: Int, regionHeight: Int): Boolean {
            val regionArea = (regionWidth * regionHeight).coerceAtLeast(1)
            val minPixels = maxOf(35, (regionArea * 0.015f).toInt())
            val maxPixels = maxOf(minPixels, (regionArea * 0.55f).toInt())
            val minWidth = maxOf(8, (regionWidth * 0.12f).toInt())
            val maxWidth = maxOf(minWidth, (regionWidth * 0.85f).toInt())
            val minHeight = maxOf(12, (regionHeight * 0.24f).toInt())
            val maxHeight = maxOf(minHeight, (regionHeight * 0.98f).toInt())
            return pixels in minPixels..maxPixels &&
                width in minWidth..maxWidth &&
                height in minHeight..maxHeight &&
                aspect >= COMPONENT_EVIDENCE_MIN_ASPECT &&
                aspect <= COMPONENT_EVIDENCE_MAX_ASPECT &&
                compactness >= COMPONENT_EVIDENCE_MIN_COMPACTNESS &&
                compactness <= COMPONENT_EVIDENCE_MAX_COMPACTNESS &&
                !touchesRegionEdge(regionWidth, regionHeight)
        }

    }

    private fun hasEdgeDiamond(
        pixels: FramePixelReader.Region,
        bounds: Rect,
        profile: MarkerColorProfile?,
        components: List<MarkerComponent>
    ): Boolean {
        val w = bounds.width()
        val h = bounds.height()
        val joined = components.singleOrNull {
            it.height * 2 >= h && it.height < h && (it.minY == 0 || it.maxY == h - 1)
        } ?: return false

        // In the reference 64x121 ROI, AUTO occupies the first 8 rows and the scene
        // below the panel starts at row 108. Keep the original coordinates and colour profile.
        val first = (h * 8f / 121f).roundToInt()
        val end = (h * 108f / 121f).roundToInt()
        return markerComponents(pixels, bounds, profile, first, end).any { part ->
            val atJoin = if (joined.minY == 0) part.minY == first else part.maxY == end - 1
            atJoin && part.minX >= joined.minX && part.maxX <= joined.maxX &&
                part.matchesDiamondEvidence(w, h) && part.compactness <= 0.55f &&
                part.width.toFloat() / w in 0.55f..0.75f && part.height.toFloat() / h in 0.48f..0.65f &&
                abs(part.centerX - (w - 1) / 2f) <= w * 0.10f &&
                part.hasTaperedTips { x, y ->
                    isCompleteMarkerPixel(pixels.getPixel(bounds.left + x, bounds.top + y), profile)
                }
        }
    }

    // Both tips must narrow relative to the shoulders. A hollow rectangle also has low fill.
    private fun MarkerComponent.hasTaperedTips(lit: (Int, Int) -> Boolean): Boolean {
        fun span(y: Int): Int {
            val left = (minX..maxX).firstOrNull { lit(it, y) } ?: return 0
            return (maxX downTo left).first { lit(it, y) } - left + 1
        }
        val tip = height / 10
        val shoulder = height / 3
        return span(minY + tip) in 1..(span(minY + shoulder) * 3 / 4) &&
            span(maxY - tip) in 1..(span(maxY - shoulder) * 3 / 4)
    }

    private fun markerComponents(
        pixels: FramePixelReader.Region,
        bounds: Rect,
        markerProfile: MarkerColorProfile?,
        firstRow: Int = 0,
        endRow: Int = bounds.height()
    ): List<MarkerComponent> {
        val width = bounds.width()
        val height = bounds.height()
        if (width <= 0 || height <= 0) return emptyList()

        val visited = BooleanArray(width * height)
        val components = mutableListOf<MarkerComponent>()

        fun index(x: Int, y: Int): Int = y * width + x

        for (localY in firstRow until endRow) {
            for (localX in 0 until width) {
                val seedIndex = index(localX, localY)
                if (visited[seedIndex]) continue
                val screenX = bounds.left + localX
                val screenY = bounds.top + localY
                if (!isCompleteMarkerPixel(pixels.getPixel(screenX, screenY), markerProfile)) {
                    visited[seedIndex] = true
                    continue
                }

                var count = 0
                var minX = localX
                var maxX = localX
                var minY = localY
                var maxY = localY
                val queue = ArrayDeque<Pair<Int, Int>>()
                queue.add(localX to localY)
                visited[seedIndex] = true

                while (queue.isNotEmpty()) {
                    val (x, y) = queue.removeFirst()
                    count++
                    minX = minOf(minX, x)
                    maxX = maxOf(maxX, x)
                    minY = minOf(minY, y)
                    maxY = maxOf(maxY, y)

                    for (ny in maxOf(firstRow, y - 1)..minOf(endRow - 1, y + 1)) {
                        for (nx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                            val nextIndex = index(nx, ny)
                            if (visited[nextIndex]) continue
                            visited[nextIndex] = true
                            if (isCompleteMarkerPixel(pixels.getPixel(bounds.left + nx, bounds.top + ny), markerProfile)) {
                                queue.add(nx to ny)
                            }
                        }
                    }
                }

                // Sub-pixel specks cannot be the marker: the strict test needs far more pixels.
                if (count >= MIN_MARKER_COMPONENT_PIXELS) {
                    components.add(MarkerComponent(count, minX, minY, maxX, maxY))
                }
            }
        }
        return components
    }

    private fun completeMarkerColorProfile(pixels: FramePixelReader.Region, bounds: Rect): MarkerColorProfile? {
        var darkR = 0L
        var darkG = 0L
        var darkB = 0L
        var darkLuminance = 0L
        var darkCount = 0
        var allR = 0L
        var allG = 0L
        var allB = 0L
        var allLuminance = 0L
        var allCount = 0

        for (y in bounds.top until bounds.bottom step 3) {
            for (x in bounds.left until bounds.right step 3) {
                val pixel = pixels.getPixel(x, y)
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                val luminance = luminance(r, g, b)
                allR += r.toLong()
                allG += g.toLong()
                allB += b.toLong()
                allLuminance += luminance.toLong()
                allCount++
                if (luminance <= 118) {
                    darkR += r.toLong()
                    darkG += g.toLong()
                    darkB += b.toLong()
                    darkLuminance += luminance.toLong()
                    darkCount++
                }
            }
        }

        val count = if (darkCount >= 6) darkCount else allCount
        if (count <= 0) return null
        val useDark = darkCount >= 6
        val rSum = if (useDark) darkR else allR
        val gSum = if (useDark) darkG else allG
        val bSum = if (useDark) darkB else allB
        val luminanceSum = if (useDark) darkLuminance else allLuminance
        return MarkerColorProfile(
            r = (rSum / count).toInt(),
            g = (gSum / count).toInt(),
            b = (bSum / count).toInt(),
            luminance = (luminanceSum / count).toInt()
        )
    }


    private fun isCompleteMarkerPixel(pixel: Int, markerProfile: MarkerColorProfile? = null): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val channelSpread = maxOf(r, g, b) - minOf(r, g, b)
        val brightNeutral = r >= 176 && g >= 176 && b >= 176 && channelSpread <= 58
        val dimBlueWhite = r >= 118 && g >= 132 && b >= 145 &&
            b >= r + 16 &&
            g >= r + 8 &&
            channelSpread <= 72
        val localBlueWhite = markerProfile != null &&
            r >= 90 && g >= 105 && b >= 120 &&
            luminance(r, g, b) >= markerProfile.luminance + 28 &&
            r >= markerProfile.r + 8 &&
            g >= markerProfile.g + 10 &&
            b >= markerProfile.b + 18 &&
            b >= r + 8 &&
            channelSpread <= 96
        return brightNeutral || dimBlueWhite || localBlueWhite
    }

    private fun luminance(r: Int, g: Int, b: Int): Int {
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    private fun fixedChoiceButtons(
        bitmap: Bitmap,
        rawButtons: List<Rect>,
        fixedSlotLayouts: List<List<Rect>>,
        pixels: FramePixelReader
    ): List<Rect>? {
        if (fixedSlotLayouts.isEmpty() || rawButtons.isEmpty()) return null
        if (bitmap.width <= bitmap.height) return null

        val viewport = FgoViewportLayout.viewportForScreen(bitmap.width, bitmap.height)
        val scale = FgoViewportLayout.viewportScaleForScreen(bitmap.width, bitmap.height)
        val geometryCandidates = fixedSlotLayouts
            .filter { it.isNotEmpty() }
            .sortedByDescending { it.size }
            .mapNotNull { layout ->
                val clippedLayout = layout.mapNotNull { clippedToBitmap(it, bitmap) }
                if (clippedLayout.size != layout.size) return@mapNotNull null
                val rawMatches = clippedLayout.map { slot -> bestRawButtonForSlot(bitmap, rawButtons, slot) }
                val rawSupported = rawMatches.count { it != null }
                // Every choice slot in an active FGO layout produces full-height raw panel
                // evidence. Reject missing or half-height slots before touching bevel pixels.
                if (rawSupported < layout.size) {
                    FgoLogger.debug(
                        tag,
                        "Fixed choice layout rejected: size=${layout.size} visible=false " +
                            "rawSupported=$rawSupported required=${layout.size}"
                    )
                    return@mapNotNull null
                }
                clippedLayout to rawMatches.map { checkNotNull(it) }
            }
        if (geometryCandidates.isEmpty()) return null

        val outerPad = maxOf(3, (CHOICE_HORIZONTAL_BEVEL_OUTER_PAD_REF * scale).roundToInt())
        val rightBevelMaxX = viewport.left + (CHOICE_RIGHT_BEVEL_MAX_X_REF * scale).roundToInt()
        val allBounds = geometryCandidates.flatMap { (slots, raws) -> slots + raws.map { it.raw } }
        val sampleBounds = Rect(
            allBounds.minOf { it.left } - outerPad,
            allBounds.minOf { it.top } - outerPad,
            maxOf(allBounds.maxOf { it.right } + outerPad, rightBevelMaxX),
            allBounds.maxOf { it.bottom } + outerPad
        )
        pixels.read(sampleBounds)
        val samples = ChoicePixelSampler(pixels)

        val candidate = geometryCandidates
            .mapNotNull { (clippedLayout, rawMatches) ->
                val matches = clippedLayout.zip(rawMatches).map { (slot, rawMatch) ->
                    fixedChoiceSlotMatch(bitmap, slot, rawMatch, viewport, scale, samples)
                }
                if (!matches.all { it.isVisible }) {
                    FgoLogger.debug(
                        tag,
                        "Fixed choice layout rejected: size=${clippedLayout.size} visible=false " +
                            "rawSupported=${clippedLayout.size} required=${clippedLayout.size} " +
                            "scores=${matches.map { it.debugString() }}"
                    )
                    return@mapNotNull null
                }
                FixedChoiceLayoutCandidate(clippedLayout, matches)
            }
            .maxWithOrNull(
                compareBy<FixedChoiceLayoutCandidate> { it.slots.size }
                    .thenBy { it.combinedScore }
            )

        if (candidate != null) {
            FgoLogger.debug(
                tag,
                "Fixed choice slot signature accepted: count=${candidate.slots.size}, " +
                    "scores=${candidate.matches.map { it.debugString() }}"
            )
            return candidate.slots
        }

        return null
    }

    private fun bestRawButtonForSlot(
        bitmap: Bitmap,
        rawButtons: List<Rect>,
        slot: Rect
    ): RawChoiceGeometryMatch? {
        if (slot.width() <= 0 || slot.height() <= 0) return null
        return rawButtons
            .mapNotNull { candidate -> clippedToBitmap(candidate, bitmap) }
            .filter { raw -> raw.height() > 0 && verticalOverlapRatio(raw, slot) >= MIN_FIXED_CHOICE_RAW_OVERLAP_RATIO }
            .map { raw ->
                RawChoiceGeometryMatch(
                    raw = raw,
                    widthRatio = raw.width().toFloat() / slot.width().coerceAtLeast(1),
                    heightRatio = raw.height().toFloat() / slot.height().coerceAtLeast(1),
                    slotOverlapRatio = verticalOverlapRatio(raw, slot)
                )
            }
            .filter { match ->
                match.widthRatio >= MIN_PARTIAL_FIXED_CHOICE_WIDTH_RATIO &&
                    match.heightRatio in MIN_PARTIAL_FIXED_CHOICE_HEIGHT_RATIO..MAX_PARTIAL_FIXED_CHOICE_HEIGHT_RATIO &&
                    match.slotOverlapRatio >= MIN_PARTIAL_FIXED_CHOICE_SLOT_OVERLAP_RATIO
            }
            .maxByOrNull { it.slotOverlapRatio + it.widthRatio - abs(1f - it.heightRatio) }
    }

    private fun fixedChoiceSlotMatch(
        bitmap: Bitmap,
        slot: Rect,
        rawMatch: RawChoiceGeometryMatch,
        viewport: Rect,
        scale: Float,
        samples: ChoicePixelSampler
    ): FixedChoiceSlotMatch {
        val fixedScore = fixedChoiceSlotScore(bitmap, slot, viewport, scale, samples)
        val partialScore = partialFixedChoiceSlotScore(rawMatch, samples)
        return FixedChoiceSlotMatch(fixedScore, partialScore)
    }

    private fun clippedToBitmap(rect: Rect, bitmap: Bitmap): Rect? {
        return Rect(rect).takeIf { clipped ->
            clipped.intersect(0, 0, bitmap.width, bitmap.height) &&
                clipped.width() > 0 &&
                clipped.height() > 0
        }
    }

    private fun fixedChoiceSlotScore(
        bitmap: Bitmap,
        slot: Rect,
        viewport: Rect,
        scale: Float,
        samples: ChoicePixelSampler
    ): ChoiceSlotScore {
        val bounds = Rect(slot)
        if (!bounds.intersect(0, 0, bitmap.width, bitmap.height) ||
            bounds.width() <= 0 ||
            bounds.height() <= 0
        ) {
            return ChoiceSlotScore(0f, 0f, 0f, 0f, 0f)
        }

        val width = bounds.width()
        val height = bounds.height()
        val sampleTop = bounds.top + (height * 0.16f).toInt()
        val sampleBottom = bounds.bottom - (height * 0.10f).toInt()
        val leftAnchor = Rect(
            bounds.left + (width * CHOICE_LEFT_ANCHOR_START_RATIO).toInt(),
            sampleTop,
            bounds.left + (width * CHOICE_LEFT_ANCHOR_END_RATIO).toInt(),
            sampleBottom
        )
        val rightAnchor = Rect(
            bounds.left + (width * CHOICE_RIGHT_ANCHOR_START_RATIO).toInt(),
            sampleTop,
            bounds.left + (width * CHOICE_RIGHT_ANCHOR_END_RATIO).toInt(),
            sampleBottom
        )
        val darkRatio = minOf(
            samples.darkRatioInRect(leftAnchor.pixelBounds()),
            samples.darkRatioInRect(rightAnchor.pixelBounds())
        )

        val outerPad = maxOf(3, (CHOICE_HORIZONTAL_BEVEL_OUTER_PAD_REF * scale).roundToInt())
        val innerPad = maxOf(6, (CHOICE_HORIZONTAL_BEVEL_INNER_PAD_REF * scale).roundToInt())
        val bevelLeft = viewport.left + (CHOICE_HORIZONTAL_BEVEL_LEFT_REF * scale).roundToInt()
        val bevelRight = viewport.left + (CHOICE_HORIZONTAL_BEVEL_RIGHT_REF * scale).roundToInt()
        val topBevelBand = Rect(
            bevelLeft,
            bounds.top - outerPad,
            bevelRight,
            bounds.top + innerPad
        )
        val bottomBevelBand = Rect(
            bevelLeft,
            bounds.bottom - innerPad,
            bevelRight,
            bounds.bottom + outerPad
        )
        val chamferClearance = (CHOICE_CHAMFER_VERTICAL_CLEARANCE_REF * scale).roundToInt()
        val squareClearance = (CHOICE_SQUARE_CORNER_VERTICAL_CLEARANCE_REF * scale).roundToInt()
        val leftBevelBand = Rect(
            viewport.left + (CHOICE_LEFT_BEVEL_MIN_X_REF * scale).roundToInt(),
            bounds.top + chamferClearance,
            viewport.left + (CHOICE_LEFT_BEVEL_MAX_X_REF * scale).roundToInt(),
            bounds.bottom - squareClearance
        )
        val rightBevelBand = Rect(
            viewport.left + (CHOICE_RIGHT_BEVEL_MIN_X_REF * scale).roundToInt(),
            bounds.top + squareClearance,
            viewport.left + (CHOICE_RIGHT_BEVEL_MAX_X_REF * scale).roundToInt(),
            bounds.bottom - chamferClearance
        )

        return ChoiceSlotScore(
            darkRatio = darkRatio,
            topBevelRatio = samples.maxTopBevelRowRatio(topBevelBand.pixelBounds()),
            bottomBevelRatio = samples.maxBottomBevelRowRatio(bottomBevelBand.pixelBounds()),
            leftBevelRatio = samples.maxSideBevelColRatio(leftBevelBand.pixelBounds()),
            rightBevelRatio = samples.maxSideBevelColRatio(rightBevelBand.pixelBounds())
        )
    }

    private fun partialFixedChoiceSlotScore(
        rawMatch: RawChoiceGeometryMatch,
        samples: ChoicePixelSampler
    ): PartialChoiceSlotScore {
        val raw = rawMatch.raw
        val rawDarkBounds = Rect(raw).apply {
            val verticalInset = (height() * 0.16f).toInt().coerceAtLeast(4)
            top += verticalInset
            bottom -= verticalInset
        }
        val rawDarkRatio = if (rawDarkBounds.height() > 0) {
            samples.darkRatioInRect(rawDarkBounds.pixelBounds())
        } else {
            samples.darkRatioInRect(raw.pixelBounds())
        }

        return PartialChoiceSlotScore(
            rawDarkRatio = rawDarkRatio,
            widthRatio = rawMatch.widthRatio,
            heightRatio = rawMatch.heightRatio,
            slotOverlapRatio = rawMatch.slotOverlapRatio
        )
    }

    private fun verticalOverlapRatio(first: Rect, second: Rect): Float {
        val overlap = minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)
        if (overlap <= 0) return 0f
        return overlap.toFloat() / minOf(first.height(), second.height()).coerceAtLeast(1)
    }

    private fun addChoiceButton(
        buttons: MutableList<Rect>,
        searchRegion: Rect,
        left: Int,
        right: Int,
        top: Int,
        bottom: Int,
        minHeight: Int,
        maxHeight: Int,
        edgePadding: Int
    ) {
        val height = bottom - top
        if (height < minHeight) return
        if (height > maxHeight) {
            FgoLogger.debug(
                tag,
                "Ignoring oversized choice-like panel height=$height max=$maxHeight bounds=Rect(${searchRegion.left}, $top - ${searchRegion.right}, $bottom)"
            )
            return
        }
        buttons.add(
            Rect(
                (left - edgePadding).coerceAtLeast(searchRegion.left),
                (top - edgePadding).coerceAtLeast(searchRegion.top),
                (right + edgePadding).coerceAtMost(searchRegion.right),
                (bottom + edgePadding).coerceAtMost(searchRegion.bottom)
            )
        )
    }

}

/**
 * Result of one continue-diamond check.
 *
 * @property shapeVisible the strict diamond shape used as the primary completion signal
 * @property evidence component-based evidence used by the three-frame completion fallback
 */
data class DialogueMarkerReport(
    val shapeVisible: Boolean,
    val evidence: Boolean
)
