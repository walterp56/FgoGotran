package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.fgogotran.ocr.OcrEngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The choice overlay follows the visible plate within the broader recognition and tap slot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChoicePlateGeometryTest {
    private val topSlot = RectF(430f, 250f, 1900f, 385f)

    @Test
    fun `the cover uses the measured inner plate bounds`() {
        val fill = ChoicePlateGeometry.overlayFill(topSlot, 2340, 1080)
        assertEquals(RectF(453f, 259f, 1887f, 375f), fill)
    }

    @Test
    fun `the plate outline cuts its top-left and bottom-right corners`() {
        val fill = ChoicePlateGeometry.overlayFill(topSlot, 2340, 1080)
        val points = ChoicePlateGeometry.outlinePoints(topSlot, 2340, 1080)
        assertEquals(
            listOf(
                fill.left + 36f, fill.top,
                fill.right, fill.top,
                fill.right, fill.bottom - 32f,
                fill.right - 36f, fill.bottom,
                fill.left, fill.bottom,
                fill.left, fill.top + 32f
            ),
            points.toList()
        )
        val bounds = RectF()
        ChoicePlateGeometry.fillPath(topSlot, 2340, 1080).computeBounds(bounds, true)
        assertEquals(fill.left.toDouble(), bounds.left.toDouble(), 0.5)
        assertEquals(fill.top.toDouble(), bounds.top.toDouble(), 0.5)
        assertEquals(fill.right.toDouble(), bounds.right.toDouble(), 0.5)
        assertEquals(fill.bottom.toDouble(), bounds.bottom.toDouble(), 0.5)
    }

    @Test
    fun `the fill follows the viewport centre instead of the slot centre`() {
        // The slot grid sits 5 px left of the viewport centre, so a slot-centred cover would
        // leave a strip of the plate's patterned left end uncovered.
        val shiftedSlot = RectF(491f, 250f, 1961f, 385f)
        val fill = ChoicePlateGeometry.overlayFill(topSlot, 2340, 1080)
        val shifted = ChoicePlateGeometry.overlayFill(shiftedSlot, 2340, 1080)
        assertEquals(1170.0, fill.centerX().toDouble(), 0.5)
        assertEquals(fill.left.toDouble(), shifted.left.toDouble(), 0.1)
        assertEquals(fill.right.toDouble(), shifted.right.toDouble(), 0.1)
    }

    @Test
    fun `the fill scales with the screen`() {
        val slot = FgoViewportLayout.regionsForScreen(1280, 720).choiceSlotLayouts[1][0]
        val scale = 720f / 1080f
        val fill = ChoicePlateGeometry.overlayFill(RectF(slot), 1280, 720)
        assertEquals(640.0, fill.centerX().toDouble(), 0.5)
        assertEquals(1434.0 * scale.toDouble(), fill.width().toDouble(), 0.1)
        assertEquals(slot.top + 9.0 * scale, fill.top.toDouble(), 0.1)
        assertEquals(slot.bottom - 10.0 * scale, fill.bottom.toDouble(), 0.1)
    }

    @Test
    fun `every choice layout keeps the fill inside its slot at reference and compact sizes`() {
        for ((width, height) in listOf(2340 to 1080, 1280 to 720)) {
            val slots = FgoViewportLayout.regionsForScreen(width, height).choiceSlotLayouts
            val scale = FgoViewportLayout.viewportScaleForScreen(width, height)
            for (slot in slots.flatten()) {
                val fill = ChoicePlateGeometry.overlayFill(RectF(slot), width, height)
                assertTrue(RectF(slot).contains(fill))
                assertEquals(width / 2.0, fill.centerX().toDouble(), 0.01)
                assertEquals(1434.0 * scale, fill.width().toDouble(), 0.01)
            }
        }
    }

    @Test
    fun `filling the outline leaves the cut corners untouched`() {
        val bitmap = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        val fill = ChoicePlateGeometry.overlayFill(topSlot, 2340, 1080)
        Canvas(bitmap).drawPath(
            ChoicePlateGeometry.fillPath(topSlot, 2340, 1080),
            Paint().apply { color = Color.BLACK }
        )
        // Artwork beside the two cut corners stays transparent, so nothing is blocked there.
        assertEquals(0, Color.alpha(bitmap.getPixel((fill.left + 4).toInt(), (fill.top + 4).toInt())))
        assertEquals(0, Color.alpha(bitmap.getPixel((fill.right - 4).toInt(), (fill.bottom - 4).toInt())))
        // The first paired screenshot exposed the inner bevel at these pixels.
        assertEquals(0, Color.alpha(bitmap.getPixel(451, 315)))
        assertEquals(0, Color.alpha(bitmap.getPixel(1862, 370)))
        // The square corners and the middle are opaque.
        assertEquals(255, Color.alpha(bitmap.getPixel((fill.left + 4).toInt(), (fill.bottom - 4).toInt())))
        assertEquals(255, Color.alpha(bitmap.getPixel(fill.centerX().toInt(), fill.centerY().toInt())))
        bitmap.recycle()
    }

    @Test
    fun `hit bounds follow the visible outer plate bevel instead of the wider left-shifted slot`() {
        val hit = ChoicePlateGeometry.hitBounds(topSlot, 2340, 1080)
        assertEquals(442, hit.left)
        assertEquals(250, hit.top)
        assertEquals(1898, hit.right)
        assertEquals(385, hit.bottom)
        // Left margin outside the visible bevel (430..441) must not trigger choice selection.
        assertTrue(!hit.contains(435, 315))
        assertTrue(hit.contains(445, 315))
        assertEquals(1170, hit.centerX())

        val compactSlot = FgoViewportLayout.regionsForScreen(1280, 720).choiceSlotLayouts[1][0]
        val compactHit = ChoicePlateGeometry.hitBounds(RectF(compactSlot), 1280, 720)
        assertEquals(640, compactHit.centerX())
        assertEquals(155, compactHit.left)
        assertEquals(1125, compactHit.right)
    }

    @Test
    fun `single and bilingual choice text center on the plate while using visible plate hit bounds`() {
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        try {
            for ((width, height) in listOf(2340 to 1080, 1280 to 720)) {
                val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    val layouts = FgoViewportLayout.regionsForScreen(width, height).choiceSlotLayouts
                    for (slots in layouts.take(3)) for (bilingual in listOf(false, true)) {
                        val instructions = slots.map { slot ->
                            val region = ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), slot, OcrEngineId.PADDLE_OCR)
                            RenderInstruction(region, "HHHH", "HHHH", targetLocale = "en", showOriginalText = bilingual)
                        }
                        val render = renderer.renderWithChoices(source, instructions)
                        assertEquals(
                            slots.map { ChoicePlateGeometry.hitBounds(RectF(it), width, height) },
                            render.choices.map { it.hitBounds }
                        )
                        for (slot in slots) {
                            val left = width / 2 - 160
                            val samples = IntArray(320 * slot.height())
                            render.bitmap.getPixels(samples, 0, 320, left, slot.top, 320, slot.height())
                            fun inkCenter(matches: (Int) -> Boolean): Double {
                                var min = 320
                                var max = -1
                                samples.forEachIndexed { index, color ->
                                    if (matches(color)) {
                                        min = minOf(min, index % 320)
                                        max = maxOf(max, index % 320)
                                    }
                                }
                                assertTrue("choice text is visible", min <= max)
                                return left + (min + max + 1) / 2.0
                            }
                            val translated = inkCenter { Color.red(it) > 150 && Color.green(it) > 150 && Color.blue(it) > 150 }
                            assertEquals(width / 2.0, translated, 1.5)
                            if (bilingual) {
                                val original = inkCenter { Color.red(it) < 100 && Color.green(it) > 150 && Color.blue(it) > 150 }
                                assertEquals(width / 2.0, original, 1.5)
                            }
                        }
                    }
                } finally { source.recycle() }
            }
        } finally { renderer.releaseBuffers() }
    }
}
