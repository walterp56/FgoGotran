package com.fgogotran.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import com.fgogotran.ocr.DialoguePunctuationRecovery.Bounds
import com.fgogotran.ocr.DialoguePunctuationRecovery.Line
import com.fgogotran.ocr.DialoguePunctuationRecovery.Token

class SingleSolidMaskRecoveryTest {
    @Test
    fun `dialogue recovers leading and internal single solid masks in one box and stays idempotent`() {
        val width = 800
        val height = 200
        val pixels = IntArray(width * height) { BG }
        // ■ (98..138) は、 (142..230) ■ (238..277) が把握できない。 (282..675)
        fillRect(pixels, width, 98, 68, 138, 107, INK)
        fillRect(pixels, width, 238, 68, 277, 107, INK)
        val cleanup = DialogueAnnotationCleaner.clean(pixels, width, height, retainPixelIndices = true)

        val line = Line(
            text = "は、が把握できない。",
            bounds = Bounds(142, 62, 675, 114),
            confidence = 0.96f,
            tokens = listOf(
                Token("は", 162f),
                Token("、", 205f),
                Token("が", 298f),
                Token("把", 342f),
                Token("握", 386f),
                Token("で", 430f),
                Token("き", 474f),
                Token("な", 518f),
                Token("い", 562f),
                Token("。", 606f)
            )
        )

        val result = SingleSolidMaskRecovery.recoverDialogue(
            pixels, width, height, cleanup.components, listOf(line)
        )

        assertEquals(2, result.recoveredMasks)
        assertEquals(1, result.lines.size)
        val recovered = result.lines.single()
        assertEquals("■は、■が把握できない。", recovered.text)
        assertEquals(98, recovered.bounds.left)
        assertEquals(675, recovered.bounds.right)
        assertEquals("■は、■が把握できない。", recovered.tokens.joinToString("") { it.text })
        assertEquals(recovered.tokens.sortedBy(Token::centerX), recovered.tokens)

        // Running a second time must never duplicate ■.
        val second = SingleSolidMaskRecovery.recoverDialogue(
            pixels, width, height, cleanup.components, result.lines
        )
        assertEquals(0, second.recoveredMasks)
        assertSame(result.lines, second.lines)
    }

    @Test
    fun `dialogue merges boxes split around middle single solid mask`() {
        val width = 800
        val height = 200
        val pixels = IntArray(width * height) { BG }
        fillRect(pixels, width, 98, 68, 138, 107, INK)
        fillRect(pixels, width, 238, 68, 277, 107, INK)
        val cleanup = DialogueAnnotationCleaner.clean(pixels, width, height, retainPixelIndices = true)

        val leftBox = Line(
            text = "は、",
            bounds = Bounds(142, 62, 230, 114),
            confidence = 0.94f,
            tokens = listOf(Token("は", 162f), Token("、", 205f))
        )
        val rightBox = Line(
            text = "が把握できない。",
            bounds = Bounds(282, 62, 675, 114),
            confidence = 0.97f,
            tokens = listOf(
                Token("が", 298f), Token("把", 342f), Token("握", 386f),
                Token("で", 430f), Token("き", 474f), Token("な", 518f),
                Token("い", 562f), Token("。", 606f)
            )
        )

        val result = SingleSolidMaskRecovery.recoverDialogue(
            pixels, width, height, cleanup.components, listOf(leftBox, rightBox)
        )

        assertEquals(2, result.recoveredMasks)
        assertEquals(1, result.lines.size)
        val recovered = result.lines.single()
        assertEquals("■は、■が把握できない。", recovered.text)
        assertEquals(Bounds(98, 62, 675, 114), recovered.bounds)
        assertEquals("■は、■が把握できない。", recovered.tokens.joinToString("") { it.text })
    }

    @Test
    fun `dialogue recovers trailing single solid mask`() {
        val width = 600
        val height = 180
        val pixels = IntArray(width * height) { BG }
        fillRect(pixels, width, 320, 60, 358, 98, INK)
        val cleanup = DialogueAnnotationCleaner.clean(pixels, width, height, retainPixelIndices = true)

        val line = Line(
            text = "―――無から",
            bounds = Bounds(80, 56, 312, 104),
            confidence = 0.95f,
            tokens = listOf(
                Token("―", 100f), Token("―", 138f), Token("―", 176f),
                Token("無", 214f), Token("か", 252f), Token("ら", 290f)
            )
        )

        val result = SingleSolidMaskRecovery.recoverDialogue(
            pixels, width, height, cleanup.components, listOf(line)
        )

        assertEquals(1, result.recoveredMasks)
        assertEquals("―――無から■", result.lines.single().text)
    }

    @Test
    fun `choice recovers single solid mask inside button interior without affecting sibling button`() {
        val width = 900
        val height = 320
        val pixels = IntArray(width * height) { BG }
        // Button 1: ■を助ける (■ at 200..238)
        fillRect(pixels, width, 200, 50, 238, 88, INK)
        val button1Bounds = ChoicePunctuationRecovery.Bounds(20, 10, 880, 140)
        val button2Bounds = ChoicePunctuationRecovery.Bounds(20, 170, 880, 300)
        val analysis = ChoicePunctuationRecovery.analyze(pixels, width, height, listOf(button1Bounds, button2Bounds))

        val line1 = ChoicePunctuationRecovery.Line(
            sourceIndex = 0,
            text = "を助ける",
            bounds = ChoicePunctuationRecovery.Bounds(244, 44, 420, 94),
            confidence = 0.95f,
            tokens = listOf(Token("を", 264f), Token("助", 306f), Token("け", 348f), Token("る", 390f))
        )
        val line2 = ChoicePunctuationRecovery.Line(
            sourceIndex = 1,
            text = "何もしない",
            bounds = ChoicePunctuationRecovery.Bounds(244, 204, 460, 254),
            confidence = 0.96f,
            tokens = listOf(
                Token("何", 264f), Token("も", 306f), Token("し", 348f),
                Token("な", 390f), Token("い", 432f)
            )
        )

        val result = SingleSolidMaskRecovery.recoverChoices(
            pixels, width, height, analysis, listOf(line1, line2)
        )

        assertEquals(1, result.recoveredMasks)
        assertEquals(listOf("■を助ける", "何もしない"), result.lines.map { it.text })
        assertEquals(0, result.lines[0].sourceIndex)
        assertEquals(1, result.lines[1].sourceIndex)
    }

    @Test
    fun `hollow kanji diamond unaligned squares and blank lines are never treated as solid masks`() {
        val width = 800
        val height = 220
        val pixels = IntArray(width * height) { BG }
        // Hollow 口 at 100..138
        drawHollowSquare(pixels, width, 100, 68, 138, 106, thickness = 4)
        // Hollow 田 at 190..228
        drawHollowSquare(pixels, width, 190, 68, 228, 106, thickness = 4)
        fillRect(pixels, width, 207, 68, 211, 106, INK)
        fillRect(pixels, width, 190, 85, 228, 89, INK)
        // Diamond at 280..318 (corners empty)
        drawDiamond(pixels, width, 299, 87, 19)
        // Stray solid square in top-right corner far from the line
        fillRect(pixels, width, 700, 10, 738, 48, INK)
        // Solid square on the same row but far beyond horizontal gap
        fillRect(pixels, width, 680, 68, 718, 106, INK)
        val cleanup = DialogueAnnotationCleaner.clean(pixels, width, height, retainPixelIndices = true)

        val line = Line(
            text = "口田◇テスト",
            bounds = Bounds(96, 62, 520, 112),
            confidence = 0.97f,
            tokens = listOf(
                Token("口", 119f), Token("田", 209f), Token("◇", 299f),
                Token("テ", 360f), Token("ス", 410f), Token("ト", 460f)
            )
        )

        val result = SingleSolidMaskRecovery.recoverDialogue(
            pixels, width, height, cleanup.components, listOf(line)
        )
        assertEquals(0, result.recoveredMasks)
        assertSame(listOf(line).single(), result.lines.single())

        // Punctuation-only line cannot anchor an unverified square.
        val punctPixels = IntArray(width * height) { BG }
        fillRect(punctPixels, width, 100, 68, 138, 106, INK)
        val punctCleanup = DialogueAnnotationCleaner.clean(punctPixels, width, height, retainPixelIndices = true)
        val punctOnly = Line("……", Bounds(144, 62, 240, 112), 0.9f, listOf(Token("…", 165f), Token("…", 210f)))
        val punctResult = SingleSolidMaskRecovery.recoverDialogue(
            punctPixels, width, height, punctCleanup.components, listOf(punctOnly)
        )
        assertEquals(0, punctResult.recoveredMasks)
    }

    @Test
    fun `already merged multi-mask lines without CTC tokens and neighboring real tokens are never corrupted`() {
        val width = 800
        val height = 200
        val pixels = IntArray(width * height) { BG }
        fillRect(pixels, width, 100, 68, 138, 106, INK)
        fillRect(pixels, width, 145, 68, 183, 106, INK)
        val cleanup = DialogueAnnotationCleaner.clean(pixels, width, height, retainPixelIndices = true)

        // Already recovered by PaddleSolidMaskMerger -> tokens is empty, bounds enclose both squares.
        val alreadyMerged = Line(
            text = "■■を助ける",
            bounds = Bounds(96, 62, 380, 112),
            confidence = 0.95f,
            tokens = emptyList()
        )
        val skipped = SingleSolidMaskRecovery.recoverDialogue(
            pixels, width, height, cleanup.components, listOf(alreadyMerged)
        )
        assertEquals(0, skipped.recoveredMasks)
        assertEquals("■■を助ける", skipped.lines.single().text)

        // Single square whose hollow misread □ is upgraded to ■, while a drifted neighbor kana is preserved.
        val singlePixels = IntArray(width * height) { BG }
        fillRect(singlePixels, width, 100, 68, 138, 106, INK)
        val singleCleanup = DialogueAnnotationCleaner.clean(singlePixels, width, height, retainPixelIndices = true)
        val lineWithHollowAndDrift = Line(
            text = "□は",
            bounds = Bounds(96, 62, 200, 112),
            confidence = 0.95f,
            tokens = listOf(Token("□", 118f), Token("は", 136f))
        )
        val upgraded = SingleSolidMaskRecovery.recoverDialogue(
            singlePixels, width, height, singleCleanup.components, listOf(lineWithHollowAndDrift)
        )
        assertEquals(1, upgraded.recoveredMasks)
        assertEquals("■は", upgraded.lines.single().text)
    }

    private fun fillRect(pixels: IntArray, width: Int, left: Int, top: Int, right: Int, bottom: Int, color: Int) {
        for (y in top until bottom) {
            val row = y * width
            for (x in left until right) {
                pixels[row + x] = color
            }
        }
    }

    private fun drawHollowSquare(
        pixels: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        thickness: Int
    ) {
        fillRect(pixels, width, left, top, right, top + thickness, INK)
        fillRect(pixels, width, left, bottom - thickness, right, bottom, INK)
        fillRect(pixels, width, left, top, left + thickness, bottom, INK)
        fillRect(pixels, width, right - thickness, top, right, bottom, INK)
    }

    private fun drawDiamond(pixels: IntArray, width: Int, cx: Int, cy: Int, radius: Int) {
        for (dy in -radius..radius) {
            val span = radius - kotlin.math.abs(dy)
            val row = (cy + dy) * width
            for (dx in -span..span) {
                pixels[row + cx + dx] = INK
            }
        }
    }

    private companion object {
        const val BG = 0xff0d1b36.toInt()
        const val INK = 0xffeaeaea.toInt()
    }
}
