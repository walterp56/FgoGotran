package com.fgogotran.ocr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import com.fgogotran.ocr.DialoguePunctuationRecovery.Bounds
import com.fgogotran.ocr.DialoguePunctuationRecovery.Line
import com.fgogotran.ocr.DialoguePunctuationRecovery.Token

/**
 * Recovers isolated FGO solid-square masks (■) anchored to recognized dialogue or choice text.
 *
 * [PaddleSolidMaskDetector] intentionally requires at least two adjacent squares so general OCR
 * never turns stray bright shapes into masks. Story dialogue and choices can also contain single
 * isolated ■ glyphs (for example 「■は、■が把握できない。」). This pass reuses the existing
 * ink component scan, requires a much stricter solid-square check, anchors every square to a
 * recognized text row, preserves CTC token positions, and never invokes an extra OCR model run.
 */
internal object SingleSolidMaskRecovery {
    private const val MASK_CHAR = '■'
    private const val MASK_TEXT = "■"
    private const val REPLACEABLE_MASK_CHARS = "□▇█"

    private const val MIN_SQUARE_SIDE_PX = 8
    private const val MIN_HEIGHT_RATIO = 0.50f
    private const val MAX_HEIGHT_RATIO = 1.15f
    private const val MIN_ASPECT_RATIO = 0.85f
    private const val MAX_ASPECT_RATIO = 1.18f
    private const val MIN_FILL_RATIO = 0.88f
    private const val MIN_INNER_FILL_RATIO = 0.95f
    private const val MIN_CORNER_FILL_RATIO = 0.80f
    private const val MIN_SINGLE_CORNER_FILL_RATIO = 0.60f

    private const val MIN_LINE_TO_SQUARE_HEIGHT_RATIO = 0.75f
    private const val MAX_VERTICAL_CENTER_DIFF_RATIO = 0.38f
    private const val MAX_HORIZONTAL_GAP_RATIO = 0.85f
    private const val DUPLICATE_MASK_MARGIN_RATIO = 0.25f
    private const val EDGE_ROUNDING_GUARD_RATIO = 0.15f

    data class DialogueResult(val lines: List<Line>, val recoveredMasks: Int)
    data class ChoiceResult(val lines: List<ChoicePunctuationRecovery.Line>, val recoveredMasks: Int)

    private data class Candidate(val bounds: Bounds, val pixelCount: Int)
    private data class WorkLine(
        val sourceIndex: Int,
        val text: String,
        val bounds: Bounds,
        val confidence: Float,
        val tokens: List<Token>
    )

    fun recoverDialogue(
        pixels: IntArray,
        width: Int,
        height: Int,
        components: List<DialogueAnnotationCleaner.Component>,
        lines: List<Line>
    ): DialogueResult {
        if (width <= 0 || height <= 0 || pixels.size.toLong() < width.toLong() * height ||
            components.isEmpty() || lines.isEmpty()
        ) {
            return DialogueResult(lines, 0)
        }
        val workLines = lines.mapIndexed { index, line ->
            WorkLine(index, line.text, line.bounds, line.confidence, line.tokens)
        }
        val candidates = components.map {
            Candidate(Bounds(it.left, it.top, it.right, it.bottom), it.pixelCount)
        }
        val (merged, recovered) = recoverRows(
            pixels = pixels,
            width = width,
            height = height,
            candidates = candidates,
            lines = workLines,
            referenceHeight = medianLineHeight(workLines),
            isInk = ::isDialogueInk
        )
        if (recovered == 0) return DialogueResult(lines, 0)
        return DialogueResult(
            lines = merged.map { Line(it.text, it.bounds, it.confidence, it.tokens) },
            recoveredMasks = recovered
        )
    }

    fun recoverChoices(
        pixels: IntArray,
        width: Int,
        height: Int,
        buttons: List<ChoicePunctuationRecovery.ButtonAnalysis>,
        lines: List<ChoicePunctuationRecovery.Line>
    ): ChoiceResult {
        if (width <= 0 || height <= 0 || pixels.size.toLong() < width.toLong() * height ||
            buttons.isEmpty() || lines.isEmpty()
        ) {
            return ChoiceResult(lines, 0)
        }
        var totalRecovered = 0
        val consumedLineIndices = mutableSetOf<Int>()
        val output = mutableListOf<ChoicePunctuationRecovery.Line>()

        for (button in buttons) {
            val buttonLineIndices = lines.indices.filter { index ->
                index !in consumedLineIndices &&
                    lines[index].bounds.centerX in button.bounds.left.toFloat()..button.bounds.right.toFloat() &&
                    lines[index].bounds.centerY in button.bounds.top.toFloat()..button.bounds.bottom.toFloat()
            }
            if (buttonLineIndices.isEmpty()) continue
            val workLines = buttonLineIndices.map { index ->
                val line = lines[index]
                WorkLine(
                    sourceIndex = line.sourceIndex,
                    text = line.text,
                    bounds = Bounds(line.bounds.left, line.bounds.top, line.bounds.right, line.bounds.bottom),
                    confidence = line.confidence,
                    tokens = line.tokens
                )
            }
            val candidates = button.components.map { component ->
                Candidate(
                    bounds = Bounds(
                        component.bounds.left,
                        component.bounds.top,
                        component.bounds.right,
                        component.bounds.bottom
                    ),
                    pixelCount = component.pixelCount
                )
            }
            val referenceHeight = medianLineHeight(workLines) ?: button.mainBand?.height
            val (merged, recovered) = recoverRows(
                pixels = pixels,
                width = width,
                height = height,
                candidates = candidates,
                lines = workLines,
                referenceHeight = referenceHeight,
                isInk = ::isChoiceInk
            )
            if (recovered > 0) {
                totalRecovered += recovered
                consumedLineIndices += buttonLineIndices
                merged.forEach { line ->
                    output += ChoicePunctuationRecovery.Line(
                        sourceIndex = line.sourceIndex,
                        text = line.text,
                        bounds = ChoicePunctuationRecovery.Bounds(
                            line.bounds.left,
                            line.bounds.top,
                            line.bounds.right,
                            line.bounds.bottom
                        ),
                        confidence = line.confidence,
                        tokens = line.tokens
                    )
                }
            }
        }

        if (totalRecovered == 0) return ChoiceResult(lines, 0)
        lines.forEachIndexed { index, line ->
            if (index !in consumedLineIndices) output += line
        }
        output.sortWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        return ChoiceResult(output, totalRecovered)
    }

    private fun recoverRows(
        pixels: IntArray,
        width: Int,
        height: Int,
        candidates: List<Candidate>,
        lines: List<WorkLine>,
        referenceHeight: Int?,
        isInk: (Int) -> Boolean
    ): Pair<List<WorkLine>, Int> {
        val refHeight = referenceHeight?.takeIf { it > 0 } ?: return lines to 0
        val squares = candidates
            .filter { candidate ->
                isVerifiedSolidSquare(pixels, width, height, candidate, refHeight, isInk) &&
                    lines.any { line -> isRowAlignedForMask(line, candidate.bounds) && line.text.any(Char::isLetterOrDigit) }
            }
            .map(Candidate::bounds)
            .sortedWith(compareBy(Bounds::top, Bounds::left))
        if (squares.isEmpty()) return lines to 0

        val output = lines.toMutableList()
        var recovered = 0
        for (square in squares) {
            val indexes = output.indices
                .filter { index ->
                    val line = output[index]
                    isRowAlignedForMask(line, square) &&
                        horizontalGap(line.bounds, square) <= square.width * MAX_HORIZONTAL_GAP_RATIO
                }
                .sortedBy { output[it].bounds.left }
            if (indexes.isEmpty()) continue

            val selected = indexes.map(output::get)
            if (selected.none { it.text.any(Char::isLetterOrDigit) }) continue
            if (selected.zipWithNext().any { (left, right) -> left.bounds.right > right.bounds.left }) continue

            val tokens = mutableListOf<Token>()
            var allFineTokens = true
            var reliable = true
            var alreadyCovered = false
            for (line in selected) {
                val positioned = validTokens(line)
                if (positioned != null) {
                    val margin = square.width * DUPLICATE_MASK_MARGIN_RATIO
                    if (positioned.any { token ->
                            token.text.contains(MASK_CHAR) &&
                                token.centerX in (square.left - margin)..(square.right + margin)
                        }
                    ) {
                        alreadyCovered = true
                        break
                    }
                    tokens += positioned
                } else if (line.bounds.right <= square.left || line.bounds.left >= square.right) {
                    // Whole box is strictly outside this square; avoid duplicate if edge rounding
                    // placed an already-recovered mask right next to an edge ■ without CTC tokens.
                    val edgeGuard = square.width * EDGE_ROUNDING_GUARD_RATIO
                    if ((line.bounds.right <= square.left &&
                            square.left - line.bounds.right <= edgeGuard &&
                            line.text.endsWith(MASK_CHAR)) ||
                        (line.bounds.left >= square.right &&
                            line.bounds.left - square.right <= edgeGuard &&
                            line.text.startsWith(MASK_CHAR))
                    ) {
                        alreadyCovered = true
                        break
                    }
                    allFineTokens = false
                    tokens += Token(line.text, line.bounds.centerX)
                } else {
                    // Square is inside a box whose CTC positions are unavailable (for example,
                    // a line already merged by PaddleSolidMaskMerger). Never guess character offsets.
                    reliable = false
                    break
                }
            }
            if (!reliable || alreadyCovered) continue

            val replaceable = tokens.filter { token ->
                token.centerX in square.left.toFloat()..square.right.toFloat() &&
                    token.text.isNotEmpty() &&
                    token.text.all { it in REPLACEABLE_MASK_CHARS }
            }
            val mergedTokens = (tokens.filterNot { it in replaceable } + Token(MASK_TEXT, square.centerX))
                .sortedBy(Token::centerX)
            val mergedText = mergedTokens.joinToString("") { it.text }
            val previousText = selected.joinToString("") { it.text }
            if (mergedText == previousText) continue

            val mergedBounds = selected.fold(square) { acc, line -> acc.union(line.bounds) }
            val mergedConfidence = selected.minOf(WorkLine::confidence)
            val mergedLine = WorkLine(
                sourceIndex = selected.first().sourceIndex,
                text = mergedText,
                bounds = mergedBounds,
                confidence = mergedConfidence,
                tokens = if (allFineTokens) mergedTokens else emptyList()
            )
            indexes.sortedDescending().forEach { output.removeAt(it) }
            output += mergedLine
            recovered++
        }

        if (recovered == 0) return lines to 0
        output.sortWith(compareBy({ it.bounds.top }, { it.bounds.left }))
        return output to recovered
    }

    private fun isVerifiedSolidSquare(
        pixels: IntArray,
        width: Int,
        height: Int,
        candidate: Candidate,
        referenceHeight: Int,
        isInk: (Int) -> Boolean
    ): Boolean {
        val bounds = candidate.bounds
        val minSide = max(MIN_SQUARE_SIDE_PX, (referenceHeight * MIN_HEIGHT_RATIO).roundToInt())
        val maxSide = max(minSide, (referenceHeight * MAX_HEIGHT_RATIO).roundToInt())
        if (bounds.width !in minSide..maxSide || bounds.height !in minSide..maxSide) return false
        if (bounds.left < 0 || bounds.top < 0 || bounds.right > width || bounds.bottom > height) return false

        val aspectRatio = bounds.width.toFloat() / bounds.height.toFloat()
        if (aspectRatio !in MIN_ASPECT_RATIO..MAX_ASPECT_RATIO) return false

        val fillRatio = candidate.pixelCount.toFloat() / (bounds.width * bounds.height).toFloat()
        if (fillRatio < MIN_FILL_RATIO) return false

        val insetX = max(1, (bounds.width * 0.22f).roundToInt())
        val insetY = max(1, (bounds.height * 0.22f).roundToInt())
        val innerFill = inkRatio(
            pixels, width,
            bounds.left + insetX, bounds.top + insetY,
            bounds.right - insetX, bounds.bottom - insetY,
            isInk
        )
        if (innerFill < MIN_INNER_FILL_RATIO) return false

        val cornerW = max(2, (bounds.width * 0.18f).roundToInt())
        val cornerH = max(2, (bounds.height * 0.18f).roundToInt())
        val corners = listOf(
            inkRatio(pixels, width, bounds.left, bounds.top, bounds.left + cornerW, bounds.top + cornerH, isInk),
            inkRatio(pixels, width, bounds.right - cornerW, bounds.top, bounds.right, bounds.top + cornerH, isInk),
            inkRatio(pixels, width, bounds.left, bounds.bottom - cornerH, bounds.left + cornerW, bounds.bottom, isInk),
            inkRatio(pixels, width, bounds.right - cornerW, bounds.bottom - cornerH, bounds.right, bounds.bottom, isInk)
        )
        if (corners.any { it < MIN_SINGLE_CORNER_FILL_RATIO }) return false
        return corners.average().toFloat() >= MIN_CORNER_FILL_RATIO
    }

    private fun isRowAlignedForMask(line: WorkLine, square: Bounds): Boolean =
        line.bounds.height >= square.height * MIN_LINE_TO_SQUARE_HEIGHT_RATIO &&
            abs(line.bounds.centerY - square.centerY) <=
            max(square.height, line.bounds.height) * MAX_VERTICAL_CENTER_DIFF_RATIO

    private fun validTokens(line: WorkLine): List<Token>? = line.tokens.takeIf { source ->
        source.isNotEmpty() &&
            source.joinToString("") { it.text } == line.text &&
            source.all {
                it.centerX.isFinite() &&
                    it.centerX >= line.bounds.left - 2f &&
                    it.centerX <= line.bounds.right + 2f
            } &&
            source.zipWithNext().all { (a, b) -> a.centerX <= b.centerX }
    }

    private fun medianLineHeight(lines: List<WorkLine>): Int? {
        val heights = lines.map { it.bounds.height }.filter { it > 0 }.sorted()
        return heights.getOrNull(heights.size / 2)
    }

    private fun inkRatio(
        pixels: IntArray,
        imageWidth: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        isInk: (Int) -> Boolean
    ): Float {
        if (right <= left || bottom <= top) return 0f
        var count = 0
        for (y in top until bottom) {
            val rowOffset = y * imageWidth
            for (x in left until right) {
                if (isInk(pixels[rowOffset + x])) count++
            }
        }
        return count.toFloat() / ((right - left) * (bottom - top)).toFloat()
    }

    private fun horizontalGap(a: Bounds, b: Bounds): Int =
        maxOf(0, a.left - b.right, b.left - a.right)

    private fun isDialogueInk(pixel: Int): Boolean =
        FgoStoryTextPalette.isDialogueInk((pixel shr 16) and 0xff, (pixel shr 8) and 0xff, pixel and 0xff)

    private fun isChoiceInk(pixel: Int): Boolean =
        FgoStoryTextPalette.isChoiceInk((pixel shr 16) and 0xff, (pixel shr 8) and 0xff, pixel and 0xff)
}
