package com.fgogotran.battle

import com.fgogotran.overlay.FgoReferenceRect
import com.fgogotran.overlay.FgoViewportGeometry
import kotlin.math.abs
import kotlin.math.ceil

/** Stable battle regions on FGO's centered 1920x1080 gameplay canvas. */
object BattleLayout {
    val subtitle = FgoReferenceRect(100, 688, 1820, 866)

    fun map(rect: FgoReferenceRect, width: Int, height: Int) = FgoViewportGeometry.map(rect, width, height)
}

/** Battle-caption typography expressed on FGO's 1920x1080 reference canvas. */
object BattleSubtitleStyle {
    private const val REFERENCE_HEIGHT_PX = 1080f
    /** Matches native FGO's ~41 px battle-subtitle glyph height on a 1920x1080 reference canvas. */
    const val REFERENCE_TEXT_SIZE_CJK_PX = 46f
    /** Proportional English scale matching story dialogue (61 / 53 * 46 ~= 52). */
    const val REFERENCE_TEXT_SIZE_EN_PX = 52f

    /** Matches native FGO's ~80 px battle-subtitle line pitch without shrinking font size. */
    const val LINE_SPACING_MULTIPLIER = 1.25f
    const val LINE_PITCH_RATIO = 1.68f

    private val STRONG_BREAK_ENDERS = setOf('。', '！', '？', '!', '?', '…', '‥', '♪')
    private val CLAUSE_BREAK_ENDERS = setOf('，', '、', ',', '；', ';', '：', ':')
    private val CLOSING_FOLLOWERS = setOf('」', '』', '）', ')', '”', '"', '’', '\'', '！', '？', '!', '?', '。', '…', '‥', '♪', '，', '、', ',')
    private val NO_LINE_START = setOf('。', '！', '？', '!', '?', '…', '‥', '，', '、', ',', '；', ';', '：', ':', '」', '』', '）', ')', '”', '’', '・', 'ー')
    private val NO_LINE_END = setOf('「', '『', '（', '(', '“', '‘')
    private val OPENING_QUOTES = setOf('「', '『', '“')

    fun textSizePx(screenWidth: Int, screenHeight: Int, english: Boolean = false): Float {
        val viewportHeight = FgoViewportGeometry.viewport(screenWidth, screenHeight).height
        val referenceSize = if (english) REFERENCE_TEXT_SIZE_EN_PX else REFERENCE_TEXT_SIZE_CJK_PX
        return referenceSize * viewportHeight / REFERENCE_HEIGHT_PX
    }

    /**
     * Battle OCR rows and model output line breaks describe source/display wrapping,
     * not paragraph semantics. Reflow them so the overlay can use its full safe width.
     * Keep word separation, including after punctuation in English captions.
     */
    fun displayText(text: String, english: Boolean): String {
        val rows = text
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map(String::trim)
            .filter(String::isNotEmpty)
        if (rows.isEmpty()) return ""
        return buildString(text.length) {
            rows.forEachIndexed { index, row ->
                val next = row.first()
                if (index > 0 && next.isAsciiWordCharacter() &&
                    (lastOrNull().isAsciiWordCharacter() ||
                        (english && needsEnglishWrapSpace(rows[index - 1], next)))
                ) {
                    append(' ')
                }
                append(row)
            }
        }
    }

    /**
     * Splits [text] into visually balanced display rows fitting within [maxWidthPx].
     *
     * Single-line captions stay intact. Two-line captions prefer natural sentence/clause
     * punctuation near the visual midpoint so long lines do not leave awkward orphan stubs
     * or split words mid-compound.
     */
    fun planLines(
        text: String,
        maxWidthPx: Float,
        english: Boolean,
        measureText: (String) -> Float
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (maxWidthPx <= 0f || measureText(trimmed) <= maxWidthPx) return listOf(trimmed)

        findBalancedTwoLineSplit(trimmed, maxWidthPx, english, measureText)?.let { return it }

        val greedy = greedyWrap(trimmed, maxWidthPx, english, measureText)
        if (greedy.size <= 1) return greedy
        // Rebalance multi-line wraps using a gentle target width derived from total width.
        val targetWidth = (measureText(trimmed) / greedy.size * 1.12f).coerceAtMost(maxWidthPx)
        val rebalanced = greedyWrap(trimmed, targetWidth, english, measureText)
        return if (rebalanced.size == greedy.size && rebalanced.all { measureText(it) <= maxWidthPx }) {
            rebalanced
        } else {
            greedy
        }
    }

    /** True when [char] is a CJK opening dialogue quote eligible for hanging-indent alignment. */
    fun isOpeningQuote(char: Char): Boolean = char in OPENING_QUOTES

    /** True when line 0 opens with a CJK dialogue quote that should hang slightly left of subsequent lines. */
    fun hasHangingOpeningQuote(lines: List<String>, english: Boolean = false): Boolean =
        !english &&
            lines.size > 1 &&
            lines[0].isNotEmpty() &&
            isOpeningQuote(lines[0].first()) &&
            lines.drop(1).any { it.isNotEmpty() && !isOpeningQuote(it.first()) }

    private fun findBalancedTwoLineSplit(
        text: String,
        maxWidthPx: Float,
        english: Boolean,
        measureText: (String) -> Float
    ): List<String>? {
        data class Candidate(val lines: List<String>, val score: Float)

        var best: Candidate? = null
        val len = text.length
        for (rawCut in 1 until len) {
            if (english) {
                if (!text[rawCut].isWhitespace() && !text[rawCut - 1].isWhitespace()) continue
            } else {
                if (isMidAsciiWord(text, rawCut)) continue
            }
            val left = text.substring(0, rawCut).trimEnd()
            val right = text.substring(rawCut).trimStart()
            if (left.isEmpty() || right.isEmpty()) continue
            if (!english && (left.last() in NO_LINE_END || right.first() in NO_LINE_START)) continue

            val w1 = measureText(left)
            if (w1 > maxWidthPx) continue
            val w2 = measureText(right)
            if (w2 > maxWidthPx) continue

            val maxW = maxOf(w1, w2).coerceAtLeast(1f)
            val minW = minOf(w1, w2)
            val ratio = minW / maxW
            val imbalance = abs(w1 - w2) / maxW
            val punctuationTier = punctuationBreakBonus(left, right, english, ratio)
            // Lower score wins: strongly favor balanced natural sentence/clause breaks.
            val score = imbalance - punctuationTier
            if (best == null || score < best.score) {
                best = Candidate(listOf(left, right), score)
            }
        }
        return best?.lines
    }

    private fun punctuationBreakBonus(left: String, right: String, english: Boolean, balanceRatio: Float): Float {
        if (balanceRatio < 0.35f) return 0f
        if (right.first() in CLOSING_FOLLOWERS) return 0f
        val effectiveLast = left.dropLastWhile { it in setOf('」', '』', '）', ')', '”', '"', '’', '\'') }
            .lastOrNull() ?: left.last()
        return when {
            effectiveLast in STRONG_BREAK_ENDERS -> 0.55f
            english && effectiveLast == '.' && right.first().isUpperCase() -> 0.50f
            effectiveLast in CLAUSE_BREAK_ENDERS -> 0.28f
            else -> 0f
        }
    }

    private fun greedyWrap(
        text: String,
        maxWidthPx: Float,
        english: Boolean,
        measureText: (String) -> Float
    ): List<String> {
        val result = mutableListOf<String>()
        var remaining = text.trim()
        while (remaining.isNotEmpty()) {
            if (measureText(remaining) <= maxWidthPx) {
                result += remaining
                break
            }
            val cut = findFitCut(remaining, maxWidthPx, english, measureText)
            val piece = remaining.substring(0, cut).trimEnd()
            if (piece.isEmpty()) {
                result += remaining.take(1)
                remaining = remaining.drop(1).trimStart()
            } else {
                result += piece
                remaining = remaining.substring(cut).trimStart()
            }
        }
        return result
    }

    private fun findFitCut(
        text: String,
        maxWidthPx: Float,
        english: Boolean,
        measureText: (String) -> Float
    ): Int {
        var lo = 1
        var hi = text.length
        var fit = 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (measureText(text.substring(0, mid)) <= maxWidthPx) {
                fit = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (fit >= text.length) return text.length

        if (english) {
            val space = text.lastIndexOf(' ', fit)
            if (space > 0) return space
            return fit
        }

        var adjusted = fit
        while (adjusted > 1 && isMidAsciiWord(text, adjusted)) adjusted--
        while (adjusted > 1 && (text[adjusted - 1] in NO_LINE_END || text[adjusted] in NO_LINE_START)) {
            adjusted--
        }
        // Prefer stepping back slightly to a nearby sentence/clause boundary if within 25% of the line.
        val minPreferred = (adjusted * 0.72f).toInt().coerceAtLeast(1)
        for (idx in adjusted downTo minPreferred) {
            val prev = text[idx - 1]
            val next = text[idx]
            if (prev in STRONG_BREAK_ENDERS && next !in CLOSING_FOLLOWERS) return idx
        }
        for (idx in adjusted downTo minPreferred) {
            val prev = text[idx - 1]
            val next = text[idx]
            if (prev in CLAUSE_BREAK_ENDERS && next !in CLOSING_FOLLOWERS) return idx
        }
        return adjusted.coerceAtLeast(1)
    }

    private fun isMidAsciiWord(text: String, index: Int): Boolean =
        index > 0 && index < text.length &&
            text[index - 1].isAsciiWordCharacter() &&
            text[index].isAsciiWordCharacter()

    private fun needsEnglishWrapSpace(previousRow: String, next: Char): Boolean {
        if (!next.isLetter()) return false
        return when (previousRow.last()) {
            // A lowercase continuation after a single dot may be part of a hostname.
            '.' -> next.isUpperCase() || previousRow.endsWith("...")
            ',', ':', ';', '!', '?', '…', '”', ')' -> true
            '"' -> previousRow.getOrNull(previousRow.lastIndex - 1)?.isWhitespace() == false
            // Preserve contractions that happen to break at an apostrophe.
            '\'', '’' -> previousRow.getOrNull(previousRow.lastIndex - 1)?.let { it in ".!?,…" } == true
            else -> false
        }
    }

    /** Exact width for short captions; the full safe band for captions that must wrap. */
    fun captionWidthPx(textWidthPx: Float, horizontalPaddingPx: Int, maxWidthPx: Int): Int {
        if (maxWidthPx <= 0) return 0
        val desired = ceil(textWidthPx.coerceAtLeast(0f)).toInt() +
            horizontalPaddingPx.coerceAtLeast(0) * 2
        return desired.coerceIn(1, maxWidthPx)
    }

    private fun Char?.isAsciiWordCharacter(): Boolean =
        this != null && code < 128 && isLetterOrDigit()
}
