package com.fgogotran.ocr

import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DialogueBackgroundBoxFilterTest {
    @Test
    fun `drops dim background signage box while keeping real dialogue box`() {
        val width = 400
        val height = 100
        // Standard FGO translucent dark-blue panel base.
        val pixels = IntArray(width * height) { rgb(20, 42, 82) }

        // Real dialogue box on the left with bright neutral ink.
        val realBox = DialogueBackgroundBoxFilter.BoxBounds(20, 20, 160, 60)
        paintRect(pixels, width, 30, 30, 120, 46, rgb(235, 235, 238))

        // Background sign shining through translucent panel (measured on real convenience-store
        // screenshot: RGB 52, 68, 94 / luma 66, and pure-white-behind-panel peak: RGB 48, 77, 121).
        val bgBox = DialogueBackgroundBoxFilter.BoxBounds(200, 25, 340, 75)
        paintRect(pixels, width, 210, 35, 270, 60, rgb(52, 68, 94))
        paintRect(pixels, width, 275, 35, 330, 60, rgb(48, 77, 121))

        val kept = DialogueBackgroundBoxFilter.keepIndices(
            boxes = listOf(realBox, bgBox),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(0), kept)
    }

    @Test
    fun `keeps all calibrated story colours dim red and uncatalogued bright text`() {
        val width = 200
        val height = 80
        val allForegroundColors = FgoStoryTextPalette.samples.map { it.renderColor } + listOf(
            rgb(105, 20, 20),   // dim red fallback
            rgb(235, 195, 80),  // uncatalogued gold
            rgb(220, 130, 40),  // uncatalogued orange
            rgb(125, 125, 125)  // dim grey text
        )

        for (color in allForegroundColors) {
            val pixels = IntArray(width * height) { rgb(20, 42, 82) }
            val realBox = DialogueBackgroundBoxFilter.BoxBounds(10, 10, 90, 50)
            val colorBox = DialogueBackgroundBoxFilter.BoxBounds(110, 10, 190, 50)
            paintRect(pixels, width, 20, 20, 60, 35, rgb(235, 235, 235))
            paintRect(pixels, width, 120, 20, 140, 30, color)

            val kept = DialogueBackgroundBoxFilter.keepIndices(
                boxes = listOf(realBox, colorBox),
                pixels = pixels,
                width = width,
                height = height
            )
            assertEquals(listOf(0, 1), kept, "Expected color 0x${color.toUInt().toString(16)} to be kept")
        }
    }

    @Test
    fun `keeps tiny ruby and wide sparse punctuation boxes`() {
        val width = 800
        val height = 100
        val pixels = IntArray(width * height) { rgb(20, 42, 82) }

        val mainBox = DialogueBackgroundBoxFilter.BoxBounds(20, 40, 300, 85)
        paintRect(pixels, width, 30, 50, 200, 75, rgb(230, 230, 230))

        // Tiny 2-char ruby scaled down (e.g. 540p): 12 bright pixels in a 40x16 box (1.88%).
        val tinyRubyBox = DialogueBackgroundBoxFilter.BoxBounds(60, 10, 100, 26)
        paintRect(pixels, width, 70, 14, 76, 16, rgb(220, 220, 220))

        // Very wide sparse punctuation box (area 36,000) with 30 bright pixels (< 0.5% ratio but >= 24px).
        val wideSparseBox = DialogueBackgroundBoxFilter.BoxBounds(320, 30, 770, 90)
        paintRect(pixels, width, 340, 55, 355, 57, rgb(220, 220, 220))

        val kept = DialogueBackgroundBoxFilter.keepIndices(
            boxes = listOf(mainBox, tinyRubyBox, wideSparseBox),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(0, 1, 2), kept)
    }

    @Test
    fun `keeps box overlapping an annotation cleaner foreground component`() {
        val width = 200
        val height = 80
        val pixels = IntArray(width * height) { rgb(20, 42, 82) }
        val mainBox = DialogueBackgroundBoxFilter.BoxBounds(10, 10, 80, 50)
        val componentBox = DialogueBackgroundBoxFilter.BoxBounds(100, 10, 180, 50)
        paintRect(pixels, width, 20, 20, 50, 35, rgb(230, 230, 230))

        val component = DialogueAnnotationCleaner.Component(
            left = 110, top = 20, right = 120, bottom = 30, pixelCount = 15
        )
        val kept = DialogueBackgroundBoxFilter.keepIndices(
            boxes = listOf(mainBox, componentBox),
            pixels = pixels,
            width = width,
            height = height,
            components = listOf(component)
        )

        assertEquals(listOf(0, 1), kept)
    }

    @Test
    fun `never drops single box or empties unusual non-standard panels`() {
        val width = 300
        val height = 80
        val darkPixels = IntArray(width * height) { rgb(40, 45, 55) }
        val box1 = DialogueBackgroundBoxFilter.BoxBounds(10, 10, 120, 50)
        val box2 = DialogueBackgroundBoxFilter.BoxBounds(150, 10, 260, 50)

        assertEquals(
            listOf(0),
            DialogueBackgroundBoxFilter.keepIndices(listOf(box1), darkPixels, width, height)
        )
        assertEquals(
            listOf(0, 1),
            DialogueBackgroundBoxFilter.keepIndices(listOf(box1, box2), darkPixels, width, height)
        )
    }

    @Test
    fun `accepts blue dialogue fixture and rejects blue dialogue background fixture`() {
        val (blueW, blueH, bluePixels) = loadFixture("/ocr/jp-blue-dialogue.png")
        val (bgW, bgH, bgPixels) = loadFixture("/ocr/jp-blue-dialogue-background.png")

        assertTrue(
            DialogueBackgroundBoxFilter.hasForegroundSupport(
                box = DialogueBackgroundBoxFilter.BoxBounds(0, 0, blueW, blueH),
                pixels = bluePixels,
                width = blueW,
                height = blueH
            )
        )
        assertFalse(
            DialogueBackgroundBoxFilter.hasForegroundSupport(
                box = DialogueBackgroundBoxFilter.BoxBounds(0, 0, bgW, bgH),
                pixels = bgPixels,
                width = bgW,
                height = bgH
            )
        )
    }

    @Test
    fun `real snow-background emphasis screenshots keep all real rows and drop empty background`() {
        val (worldsW, worldsH, worldsPx) = loadFixture("/ocr/jp-emphasis-worlds.png")
        val worldsReal = DialogueBackgroundBoxFilter.BoxBounds(26, 22, 704, 102)
        val worldsEmptyRight = DialogueBackgroundBoxFilter.BoxBounds(1150, 30, 1650, 110)
        val worldsEmptyRow2 = DialogueBackgroundBoxFilter.BoxBounds(100, 135, 900, 200)
        assertEquals(
            listOf(0),
            DialogueBackgroundBoxFilter.keepIndices(
                boxes = listOf(worldsReal, worldsEmptyRight, worldsEmptyRow2),
                pixels = worldsPx,
                width = worldsW,
                height = worldsH
            )
        )

        val (memW, memH, memPx) = loadFixture("/ocr/jp-emphasis-memory.png")
        val memRow1 = DialogueBackgroundBoxFilter.BoxBounds(30, 40, 810, 97)
        val memRow2 = DialogueBackgroundBoxFilter.BoxBounds(30, 128, 1350, 195)
        val memEmptyRight = DialogueBackgroundBoxFilter.BoxBounds(1420, 20, 1680, 100)
        assertEquals(
            listOf(0, 1),
            DialogueBackgroundBoxFilter.keepIndices(
                boxes = listOf(memRow1, memRow2, memEmptyRight),
                pixels = memPx,
                width = memW,
                height = memH
            )
        )
    }

    @Test
    fun `real ruby and reference-mark screenshots keep every foreground glyph component`() {
        for (fixturePath in listOf("/ocr/jp-ruby-reference.png", "/ocr/jp-reference-marks.png")) {
            val (w, h, px) = loadFixture(fixturePath)
            val cleaned = DialogueAnnotationCleaner.clean(px, w, h, retainPixelIndices = false)
            assertTrue(cleaned.components.isNotEmpty(), "Expected components in $fixturePath")
            // Every genuine connected ink component (including tiny ruby and ※ marks) must pass.
            val glyphBoxes = cleaned.components
                .filter { it.pixelCount >= 6 }
                .map { c -> DialogueBackgroundBoxFilter.BoxBounds(c.left, c.top, c.right, c.bottom) }
            assertTrue(glyphBoxes.isNotEmpty(), "Expected glyph boxes in $fixturePath")
            val kept = DialogueBackgroundBoxFilter.keepIndices(
                boxes = glyphBoxes,
                pixels = px,
                width = w,
                height = h,
                components = cleaned.components
            )
            assertEquals(
                glyphBoxes.indices.toList(),
                kept,
                "Must not drop any real glyph/ruby/mark component in $fixturePath"
            )
        }
    }

    @Test
    fun `preserves original box order when background boxes appear at start middle or end`() {
        val width = 500
        val height = 100
        val pixels = IntArray(width * height) { rgb(20, 42, 82) }

        val bgStart = DialogueBackgroundBoxFilter.BoxBounds(10, 10, 90, 50)
        val real1 = DialogueBackgroundBoxFilter.BoxBounds(100, 10, 200, 50)
        val bgMid = DialogueBackgroundBoxFilter.BoxBounds(210, 10, 290, 50)
        val real2 = DialogueBackgroundBoxFilter.BoxBounds(300, 10, 400, 50)
        val bgEnd = DialogueBackgroundBoxFilter.BoxBounds(410, 10, 490, 50)
        paintRect(pixels, width, 115, 20, 180, 38, rgb(235, 235, 238))
        paintRect(pixels, width, 315, 20, 380, 38, rgb(235, 235, 238))

        val kept = DialogueBackgroundBoxFilter.keepIndices(
            boxes = listOf(bgStart, real1, bgMid, real2, bgEnd),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(1, 3), kept)
    }

    @Test
    fun `keeps thin low-resolution punctuation boxes alongside main row`() {
        val width = 400
        val height = 110
        val pixels = IntArray(width * height) { rgb(20, 42, 82) }

        val mainRow = DialogueBackgroundBoxFilter.BoxBounds(15, 15, 220, 50)
        paintRect(pixels, width, 25, 22, 200, 42, rgb(232, 232, 235))

        // Scaled-down 540p-like single period (10 bright pixels in 20x20 = 2.5%).
        val singlePeriod = DialogueBackgroundBoxFilter.BoxBounds(230, 25, 250, 45)
        paintRect(pixels, width, 238, 33, 243, 35, rgb(224, 224, 226))

        // Thin horizontal dash (30x2 = 60 bright pixels in 60x20 = 5%).
        val dashRow = DialogueBackgroundBoxFilter.BoxBounds(15, 65, 75, 85)
        paintRect(pixels, width, 25, 74, 55, 76, rgb(228, 228, 230))

        // Sparse ellipsis dots (3 dots x 4px = 12px in 50x20 = 1.2%).
        val ellipsisRow = DialogueBackgroundBoxFilter.BoxBounds(100, 65, 150, 85)
        paintRect(pixels, width, 110, 74, 112, 76, rgb(224, 224, 226))
        paintRect(pixels, width, 122, 74, 124, 76, rgb(224, 224, 226))
        paintRect(pixels, width, 134, 74, 136, 76, rgb(224, 224, 226))

        val kept = DialogueBackgroundBoxFilter.keepIndices(
            boxes = listOf(mainRow, singlePeriod, dashRow, ellipsisRow),
            pixels = pixels,
            width = width,
            height = height
        )

        assertEquals(listOf(0, 1, 2, 3), kept)
    }

    @Test
    fun `rejects brightest measured backgrounds behind translucent dialogue panel`() {
        val measuredBackgrounds = listOf(
            rgb(48, 77, 121),  // pure white snow behind 80%-opaque panel (max across 42 samples)
            rgb(43, 70, 115),  // Molay background script 'mm mm'
            rgb(52, 68, 94),   // convenience store sign '本日のおすすめ'
            rgb(56, 82, 117),  // Mash bright blue holographic ring
            rgb(80, 95, 130)   // extra synthetic safety margin above measured peaks
        )
        for (bg in measuredBackgrounds) {
            assertFalse(
                DialogueBackgroundBoxFilter.isForegroundPixel(bg),
                "Background pixel 0x${bg.toUInt().toString(16)} should not be foreground"
            )
        }
    }

    @Test
    fun `handles empty out-of-bounds and degenerate inputs safely`() {
        val width = 100
        val height = 40
        val pixels = IntArray(width * height) { rgb(20, 42, 82) }

        assertEquals(emptyList(), DialogueBackgroundBoxFilter.keepIndices(emptyList(), pixels, width, height))

        // Undersized pixel array returns all indices safely.
        val b1 = DialogueBackgroundBoxFilter.BoxBounds(-10, -5, 50, 30)
        val b2 = DialogueBackgroundBoxFilter.BoxBounds(60, 5, 150, 80)
        assertEquals(
            listOf(0, 1),
            DialogueBackgroundBoxFilter.keepIndices(listOf(b1, b2), IntArray(10), width, height)
        )

        // Zero-width/zero-height box does not crash.
        val degenerate = DialogueBackgroundBoxFilter.BoxBounds(50, 20, 50, 20)
        assertTrue(DialogueBackgroundBoxFilter.hasForegroundSupport(degenerate, pixels, width, height))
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
