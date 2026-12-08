package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Rect
import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.FramePixelReader.Bounds
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The fixed-layout picker must rank candidates by raw-button evidence, not by how
 * many dark slots the background happens to fill. One real button surrounded by
 * dark bands stays a one-choice screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class FixedChoiceLayoutSelectionTest {
    private val detector = BackgroundDetector()

    private data class Fixture(
        val bitmap: Bitmap,
        val pixels: FramePixelReader,
        val layouts: List<List<Rect>>
    )

    private fun fixture(plates: List<Rect>, bands: List<Rect>): Fixture {
        val width = 2340
        val height = 1080
        val dark = 0xFF141414.toInt()
        val border = 0xFFC8C8C8.toInt()
        val pixels = IntArray(width * height) { 0xFFFFFFFF.toInt() }

        fun fillDark(rect: Rect) {
            for (y in rect.top until rect.bottom) {
                for (x in rect.left until rect.right) pixels[y * width + x] = dark
            }
        }

        fun paintPlate(rect: Rect) {
            fillDark(rect)
            for (y in rect.top until rect.top + 4) {
                for (x in rect.left until rect.right) pixels[y * width + x] = border
            }
            for (y in rect.bottom - 4 until rect.bottom) {
                for (x in rect.left until rect.right) pixels[y * width + x] = border
            }
        }

        bands.forEach(::fillDark)
        plates.forEach(::paintPlate)

        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val reader = FramePixelReader(width, height) { dst, bounds ->
            for (y in bounds.top until bounds.bottom) {
                for (x in bounds.left until bounds.right) {
                    dst[(y - bounds.top) * bounds.width + (x - bounds.left)] = pixels[y * width + x]
                }
            }
        }
        val layouts = FgoViewportLayout.regionsForScreen(width, height).choiceSlotLayouts
        return Fixture(bitmap, reader, layouts)
    }

    @Test
    fun `single real button with dark background bands keeps one choice`() {
        // Mirrors the reported screenshot: the real plate is the 1-choice slot at
        // 343-478; the 3-choice slots at 156-291 / 531-666 are dark but have no
        // button-width raw evidence, and extra background bands run at 220-347,
        // 473-589 and 604-730.
        val plates = listOf(
            Rect(430, 156, 1900, 291),
            Rect(430, 343, 1900, 478),
            Rect(430, 531, 1900, 666)
        )
        val bands = listOf(
            Rect(430, 220, 1900, 347),
            Rect(430, 473, 1900, 589),
            Rect(430, 604, 1900, 730)
        )
        val raw = listOf(
            Rect(430, 220, 1900, 347),
            Rect(430, 343, 1900, 478),
            Rect(430, 473, 1900, 589),
            Rect(430, 604, 1900, 730)
        )
        val fixture = fixture(plates, bands)
        val snapped = detector.snapChoiceButtonsToFixedSlots(fixture.bitmap, raw, fixture.layouts, fixture.pixels)
        assertEquals(listOf(Rect(430, 343, 1900, 478)), snapped)
    }

    @Test
    fun `three real plates keep the three-choice layout`() {
        val plates = listOf(
            Rect(430, 156, 1900, 291),
            Rect(430, 343, 1900, 478),
            Rect(430, 531, 1900, 666)
        )
        val fixture = fixture(plates, emptyList())
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, plates.map { Rect(it) }, fixture.layouts, fixture.pixels
        )
        assertEquals(plates, snapped)
    }

    @Test
    fun `two real plates keep the two-choice layout`() {
        val plates = listOf(
            Rect(430, 250, 1900, 385),
            Rect(430, 437, 1900, 572)
        )
        val fixture = fixture(plates, emptyList())
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, plates.map { Rect(it) }, fixture.layouts, fixture.pixels
        )
        assertEquals(plates, snapped)
    }
}
