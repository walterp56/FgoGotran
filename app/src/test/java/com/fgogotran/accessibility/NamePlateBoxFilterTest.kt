package com.fgogotran.accessibility

import com.fgogotran.ocr.DialogueBackgroundBoxFilter
import com.fgogotran.ocr.DialogueBackgroundBoxFilter.BoxBounds
import com.fgogotran.ocr.FgoStoryTextPalette
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NamePlateBoxFilterTest {
    @Test
    fun `rejects lighter translucent blue nameplate fill as foreground ink`() {
        // Measured on real Semiramis name plate interior (empty blue gradient).
        assertFalse(NamePlateBoxFilter.isNamePlateForegroundPixel(rgb(79, 120, 176)))
        assertFalse(NamePlateBoxFilter.isNamePlateForegroundPixel(rgb(80, 123, 178)))
        // Real calibrated blue and neutral name ink still pass.
        assertTrue(NamePlateBoxFilter.isNamePlateForegroundPixel(rgb(96, 121, 240)))
        assertTrue(NamePlateBoxFilter.isNamePlateForegroundPixel(rgb(235, 235, 238)))
    }

    @Test
    fun `drops dim background text inside name plate even when touching cyan border`() {
        val width = 500
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }
        // Bright cyan top & bottom plate border lines (rows 0..3 and 78..81).
        paintRect(pixels, width, 0, 0, width, 4, rgb(140, 215, 230))
        paintRect(pixels, width, 0, 78, width, 82, rgb(140, 215, 230))

        // Real speaker name anchored on left.
        val nameBox = DialogueBackgroundBoxFilter.BoxBounds(18, 14, 170, 68)
        paintRect(pixels, width, 24, 22, 160, 60, rgb(240, 240, 240))

        // Dim background text in the middle touching the top cyan border over lighter blue plate.
        val dimBgBox = DialogueBackgroundBoxFilter.BoxBounds(230, 0, 340, 60)
        paintRect(pixels, width, 240, 20, 330, 50, rgb(80, 123, 178))

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(nameBox, dimBgBox),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(0), kept)
    }

    @Test
    fun `drops detached and tight-gap non-glyph hand or sleeve scenery like Semiramis MN`() {
        val width = 524
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }

        // Real speaker name on left (セミラミス, ref x=259..565 -> local 7..313).
        val nameBox = DialogueBackgroundBoxFilter.BoxBounds(7, 0, 313, 74)
        paintRect(pixels, width, 15, 18, 290, 64, rgb(240, 244, 250))

        // Pale fingers misread as "MN" even when DBNet unclipping shrinks gap to 25px (< 41px),
        // with width=185px (>= height/2=41px) and failing interior glyph drop-shadow check.
        val mnSceneryBox = DialogueBackgroundBoxFilter.BoxBounds(338, 0, 523, 74)
        paintRect(pixels, width, 350, 18, 520, 64, rgb(144, 171, 200))

        // Verify interiorBounds strips the top cyan border (rows 0..7) before glyph sampling.
        val interior = NamePlateBoxFilter.interiorBounds(mnSceneryBox, height)
        assertEquals(8, interior.top)
        assertEquals(74, interior.bottom)

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(nameBox, mnSceneryBox),
            pixels = pixels,
            width = width,
            height = height,
            hasGlyphSupport = { index -> index == 0 }
        )

        assertEquals(listOf(0), kept)
    }

    @Test
    fun `a weak middle dot remains between words on both sides of the old width cutoff`() {
        for (height in listOf(41, 55, 82, 109)) {
            val width = 7 * height
            val pixels = IntArray(width * height) { rgb(79, 120, 176) }
            val left = BoxBounds(0, 0, 3 * height, height)
            val right = BoxBounds(4 * height, 0, width, height)
            paintRect(pixels, width, 8, 10, left.right - 4, height - 8, rgb(245, 245, 245))
            paintRect(pixels, width, right.left + 4, 10, width - 8, height - 8, rgb(245, 245, 245))
            val x = left.right + 4
            paintRect(pixels, width, x + 6, height / 2, x + 12, height / 2 + 5, rgb(220, 220, 220))
            for (dotWidth in (height / 2 - 1)..(height / 2 + 1)) {
                val dot = BoxBounds(x, 0, x + dotWidth, height)
                val kept = NamePlateBoxFilter.keepIndices(listOf(left, dot, right), pixels, width, height) { it != 1 }
                assertEquals(listOf(0, 1, 2), kept, "height=$height dotWidth=$dotWidth")
            }
        }
    }

    @Test
    fun `only a broad unsupported final box at the plate edge can be pruned inside the gap limit`() {
        val height = 82
        val width = 524
        val pixels = IntArray(width * height) { rgb(144, 171, 200) }
        val first = BoxBounds(7, 0, 313, 74)
        fun keep(box: BoxBounds) = NamePlateBoxFilter.keepIndices(
            listOf(first, box), pixels, width, height
        ) { it == 0 }

        assertEquals(listOf(0, 1), keep(BoxBounds(338, 0, 480, 74))) // away from edge
        assertEquals(listOf(0, 1), keep(BoxBounds(450, 0, 523, 74))) // short suffix
        val edge = BoxBounds(338, 0, 523, 74)
        assertEquals(listOf(0), keep(edge))
        for (color in FgoStoryTextPalette.samples.map { it.renderColor } + rgb(110, 24, 24)) {
            paintRect(pixels, width, 380, 30, 383, 32, color)
            assertEquals(listOf(0, 1), keep(edge), "colour=$color")
        }
    }

    @Test
    fun `preserves close non-glyph punctuation and unverified anchor safety lock`() {
        val width = 524
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }

        // Close middle dot (gap=20px <= 41px) stays even if its tiny box lacks full glyph count.
        val part1 = DialogueBackgroundBoxFilter.BoxBounds(16, 14, 150, 68)
        val midDot = DialogueBackgroundBoxFilter.BoxBounds(170, 30, 188, 50)
        val part2 = DialogueBackgroundBoxFilter.BoxBounds(210, 14, 360, 68)
        paintRect(pixels, width, 22, 22, 145, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 174, 34, 184, 44, rgb(240, 240, 240))
        paintRect(pixels, width, 216, 22, 355, 60, rgb(240, 240, 240))

        assertEquals(
            listOf(0, 1, 2),
            NamePlateBoxFilter.keepIndices(
                boxes = listOf(part1, midDot, part2),
                pixels = pixels,
                width = width,
                height = height,
                hasGlyphSupport = { index -> index != 1 }
            )
        )

        // If the left anchor itself fails glyph support (e.g. uncatalogued font/colour), never drop
        // secondary boxes via the non-glyph check.
        val widePart2 = DialogueBackgroundBoxFilter.BoxBounds(250, 14, 360, 68) // gap=100px
        paintRect(pixels, width, 255, 22, 355, 60, rgb(240, 240, 240))
        assertEquals(
            listOf(0, 1),
            NamePlateBoxFilter.keepIndices(
                boxes = listOf(part1, widePart2),
                pixels = pixels,
                width = width,
                height = height,
                hasGlyphSupport = { false }
            )
        )
    }

    @Test
    fun `drops bright scenery box detached far out in transparent right tail`() {
        val width = 520
        val height = 82
        val pixels = IntArray(width * height) { rgb(25, 58, 108) }

        // Real speaker name on left (e.g. デイビット / 店員).
        val nameBox = DialogueBackgroundBoxFilter.BoxBounds(16, 14, 210, 68)
        paintRect(pixels, width, 22, 22, 200, 60, rgb(245, 245, 245))

        // Bright snowy/clothing/poster box in transparent right tail after 180px gap (> 1.8 * 82 = 147px).
        val tailBox = DialogueBackgroundBoxFilter.BoxBounds(390, 14, 510, 68)
        paintRect(pixels, width, 395, 20, 505, 62, rgb(235, 235, 235))

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(nameBox, tailBox),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(0), kept)
    }

    @Test
    fun `preserves split speaker names with parenthesized or spaced groups`() {
        val width = 650
        val height = 82
        val pixels = IntArray(width * height) { rgb(25, 58, 108) }

        // e.g. マシュ + （妄想） (53px gap), デメテル・ + エリニュス (70px gap), or wide English name.
        val part1 = DialogueBackgroundBoxFilter.BoxBounds(16, 14, 165, 68)
        val part2 = DialogueBackgroundBoxFilter.BoxBounds(235, 14, 380, 68) // 70px gap
        val part3 = DialogueBackgroundBoxFilter.BoxBounds(500, 14, 620, 68) // 120px gap (< 147px)
        paintRect(pixels, width, 22, 22, 160, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 240, 22, 375, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 505, 22, 615, 60, rgb(240, 240, 240))

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(part1, part2, part3),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(0, 1, 2), kept)
    }

    @Test
    fun `never drops single box or unanchored multi-box layouts`() {
        val width = 500
        val height = 82
        val darkPixels = IntArray(width * height) { rgb(30, 50, 80) }

        // Single dim box is preserved.
        val singleBox = DialogueBackgroundBoxFilter.BoxBounds(18, 14, 160, 68)
        assertEquals(
            listOf(0),
            NamePlateBoxFilter.keepIndices(listOf(singleBox), darkPixels, width, height)
        )

        // All-dim boxes are all preserved (never empties name).
        val dim2 = DialogueBackgroundBoxFilter.BoxBounds(20, 14, 120, 68)
        val dim3 = DialogueBackgroundBoxFilter.BoxBounds(150, 14, 240, 68)
        assertEquals(
            listOf(0, 1),
            NamePlateBoxFilter.keepIndices(listOf(dim2, dim3), darkPixels, width, height)
        )

        // Unusual non-left-anchored layout skips tail pruning.
        val brightPixels = IntArray(width * height) { rgb(25, 58, 108) }
        val shifted1 = DialogueBackgroundBoxFilter.BoxBounds(120, 14, 200, 68) // left > height (82)
        val shifted2 = DialogueBackgroundBoxFilter.BoxBounds(400, 14, 480, 68)
        paintRect(brightPixels, width, 125, 20, 195, 60, rgb(240, 240, 240))
        paintRect(brightPixels, width, 405, 20, 475, 60, rgb(240, 240, 240))
        assertEquals(
            listOf(0, 1),
            NamePlateBoxFilter.keepIndices(listOf(shifted1, shifted2), brightPixels, width, height)
        )
    }

    @Test
    fun `real blue name fixture passes ink support and blue nameplate background is rejected`() {
        val (nameW, nameH, namePx) = loadFixture("/ocr/jp-blue-name.png")
        val (bgW, bgH, bgPx) = loadFixture("/ocr/jp-blue-nameplate-background.png")

        val nameInterior = NamePlateBoxFilter.interiorBounds(
            DialogueBackgroundBoxFilter.BoxBounds(0, 0, nameW, nameH),
            nameH
        )
        assertTrue(
            NamePlateBoxFilter.hasNamePlateInkSupport(nameInterior, namePx, nameW, nameH),
            "Real blue name fixture must pass name plate ink support"
        )

        val bgInterior = NamePlateBoxFilter.interiorBounds(
            DialogueBackgroundBoxFilter.BoxBounds(0, 0, bgW, bgH),
            bgH
        )
        assertFalse(
            NamePlateBoxFilter.hasNamePlateInkSupport(bgInterior, bgPx, bgW, bgH),
            "Empty blue nameplate background fixture must be rejected"
        )
    }

    @Test
    fun `keeps split names across all eight calibrated story colours plus dim red`() {
        val width = 520
        val height = 82
        val allNameColors = FgoStoryTextPalette.samples.map { it.renderColor } + listOf(
            rgb(105, 20, 20) // dim red fallback
        )

        for (color in allNameColors) {
            val pixels = IntArray(width * height) { rgb(79, 120, 176) }
            val part1 = DialogueBackgroundBoxFilter.BoxBounds(18, 12, 180, 68)
            val part2 = DialogueBackgroundBoxFilter.BoxBounds(235, 12, 390, 68) // 55px gap
            paintRect(pixels, width, 24, 20, 170, 60, color)
            paintRect(pixels, width, 242, 20, 380, 60, color)

            val kept = NamePlateBoxFilter.keepIndices(
                boxes = listOf(part1, part2),
                pixels = pixels,
                width = width,
                height = height,
                hasGlyphSupport = { true }
            )
            assertEquals(
                listOf(0, 1),
                kept,
                "Expected split name in colour 0x${color.toUInt().toString(16)} to be kept"
            )
        }
    }

    @Test
    fun `preserves multi-word English speaker names across realistic word spacing`() {
        val width = 620
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }

        // e.g. "Koyanskaya" + "of" + "Light" with ~20-30px word spaces.
        val word1 = DialogueBackgroundBoxFilter.BoxBounds(16, 14, 260, 68)
        val word2 = DialogueBackgroundBoxFilter.BoxBounds(284, 14, 340, 68)
        val word3 = DialogueBackgroundBoxFilter.BoxBounds(365, 14, 490, 68)
        paintRect(pixels, width, 22, 22, 255, 60, rgb(242, 242, 244))
        paintRect(pixels, width, 290, 22, 334, 60, rgb(242, 242, 244))
        paintRect(pixels, width, 372, 22, 484, 60, rgb(242, 242, 244))

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(word1, word2, word3),
            pixels = pixels,
            width = width,
            height = height,
            hasGlyphSupport = { true }
        )

        assertEquals(listOf(0, 1, 2), kept)
    }

    @Test
    fun `handles unsorted boxes and returns kept indices in left-to-right order`() {
        val width = 600
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }

        val rightTailNoise = DialogueBackgroundBoxFilter.BoxBounds(480, 12, 590, 68) // gap 190px > 147px
        val part2 = DialogueBackgroundBoxFilter.BoxBounds(190, 12, 290, 68)          // gap 30px
        val part1 = DialogueBackgroundBoxFilter.BoxBounds(16, 12, 160, 68)
        paintRect(pixels, width, 22, 20, 155, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 196, 20, 284, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 490, 20, 580, 60, rgb(240, 240, 240))

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(rightTailNoise, part2, part1),
            pixels = pixels,
            width = width,
            height = height,
            hasGlyphSupport = { true }
        )

        assertEquals(listOf(2, 1), kept)
    }

    @Test
    fun `keeps narrow single-symbol punctuation boxes even without glyph support`() {
        val width = 420
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }

        // e.g. "マシュ" + "（" + "妄想" + "）" where narrow brackets have width < height/2 (41px).
        val base = DialogueBackgroundBoxFilter.BoxBounds(16, 12, 165, 68)
        val openParen = DialogueBackgroundBoxFilter.BoxBounds(185, 16, 208, 64)   // w=23 < 41, gap=20 <= 41
        val inner = DialogueBackgroundBoxFilter.BoxBounds(215, 12, 325, 68)
        val closeParen = DialogueBackgroundBoxFilter.BoxBounds(330, 16, 353, 64)  // w=23 < 41, gap=5 <= 41
        paintRect(pixels, width, 22, 20, 160, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 190, 22, 202, 58, rgb(240, 240, 240))
        paintRect(pixels, width, 222, 20, 320, 60, rgb(240, 240, 240))
        paintRect(pixels, width, 336, 22, 348, 58, rgb(240, 240, 240))

        val kept = NamePlateBoxFilter.keepIndices(
            boxes = listOf(base, openParen, inner, closeParen),
            pixels = pixels,
            width = width,
            height = height,
            hasGlyphSupport = { index -> index == 0 || index == 2 }
        )

        assertEquals(listOf(0, 1, 2, 3), kept)
    }

    @Test
    fun `interiorBounds scales safely across 540p 720p 1080p 1440p and tiny heights`() {
        for (plateHeight in listOf(4, 12, 41, 55, 82, 109)) {
            val full = DialogueBackgroundBoxFilter.BoxBounds(10, 0, 200, plateHeight)
            val interior = NamePlateBoxFilter.interiorBounds(full, plateHeight)
            assertTrue(interior.bottom > interior.top, "Non-empty vertical span for h=$plateHeight")
            assertEquals(10, interior.left)
            assertEquals(200, interior.right)
            if (plateHeight >= 40) {
                assertTrue(interior.top >= 4, "Must inset top cyan border for h=$plateHeight")
                assertTrue(interior.bottom <= plateHeight - 2, "Must keep bottom inset for h=$plateHeight")
            }
        }
    }

    @Test
    fun `handles empty list out-of-bounds boxes and undersized pixel array safely`() {
        val width = 400
        val height = 82
        val pixels = IntArray(width * height) { rgb(79, 120, 176) }

        assertEquals(emptyList(), NamePlateBoxFilter.keepIndices(emptyList(), pixels, width, height))

        val b1 = DialogueBackgroundBoxFilter.BoxBounds(-5, -4, 140, 90)
        val b2 = DialogueBackgroundBoxFilter.BoxBounds(160, 0, 450, 90)
        assertEquals(
            listOf(0, 1),
            NamePlateBoxFilter.keepIndices(listOf(b1, b2), IntArray(10), width, height)
        )
    }

    private fun loadFixture(path: String): Triple<Int, Int, IntArray> {
        val stream = javaClass.getResourceAsStream(path)
        assertNotNull(stream, "Missing fixture: $path")
        val image = stream.use {
            Class.forName("javax.imageio.ImageIO")
                .getMethod("read", InputStream::class.java)
                .invoke(null, it)
        }
        val type = image.javaClass
        val width = type.getMethod("getWidth").invoke(image) as Int
        val height = type.getMethod("getHeight").invoke(image) as Int
        val pixels = type.getMethod(
            "getRGB",
            Integer.TYPE,
            Integer.TYPE,
            Integer.TYPE,
            Integer.TYPE,
            IntArray::class.java,
            Integer.TYPE,
            Integer.TYPE
        ).invoke(image, 0, 0, width, height, null, 0, width) as IntArray
        return Triple(width, height, pixels)
    }

    private fun paintRect(pixels: IntArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int, color: Int) {
        for (y in y0 until y1) {
            for (x in x0 until x1) {
                pixels[y * width + x] = color
            }
        }
    }

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xff shl 24) or (r shl 16) or (g shl 8) or b
}
