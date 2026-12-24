package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Rect
import com.fgogotran.util.FramePixelReader
import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Fixed-layout choice validation must accept every real FGO choice plate (1–6 slots across
 * supported aspect ratios, black narration backgrounds, long choice text/dashes, and floating-button
 * full-edge occlusion on either side) while rejecting non-story UI (title logo, LOG backlog,
 * dark-blue menus, white-framed boxes, faint alpha fades, and portrait screens).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class FixedChoiceLayoutSelectionTest {
    private val detector = BackgroundDetector()

    private companion object {
        const val DARK_FILL = 0xFF0A0A0A.toInt()
        const val BOTTOM_BEVEL_STEEL = 0xFF4E6FAF.toInt()
        const val WHITE_BG = 0xFFFFFFFF.toInt()
        const val GREY_BORDER = 0xFFC8C8C8.toInt()
    }

    private data class Fixture(
        val bitmap: Bitmap,
        val pixels: FramePixelReader,
        val regions: FgoScreenRegions
    )

    private fun buildFixture(
        width: Int = 2340,
        height: Int = 1080,
        backgroundColor: Int = WHITE_BG,
        plates: List<Rect> = emptyList(),
        bands: List<Rect> = emptyList(),
        plateAlpha: Float = 1f,
        decorate: (pixels: IntArray, width: Int, height: Int, regions: FgoScreenRegions) -> Unit = { _, _, _, _ -> }
    ): Fixture {
        val pixels = IntArray(width * height) { backgroundColor }
        val regions = FgoViewportLayout.regionsForScreen(width, height)
        val viewport = regions.viewport
        val scaleX = viewport.width() / 1920f
        val scaleY = viewport.height() / 1080f

        fun blend(dst: Int, r: Int, g: Int, b: Int, alpha: Float): Int {
            if (alpha >= 0.999f) return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            val dr = (dst shr 16) and 0xFF
            val dg = (dst shr 8) and 0xFF
            val db = dst and 0xFF
            val nr = (dr * (1f - alpha) + r * alpha).roundToInt().coerceIn(0, 255)
            val ng = (dg * (1f - alpha) + g * alpha).roundToInt().coerceIn(0, 255)
            val nb = (db * (1f - alpha) + b * alpha).roundToInt().coerceIn(0, 255)
            return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }

        fun fillRect(rect: Rect, color: Int) {
            val l = rect.left.coerceIn(0, width)
            val t = rect.top.coerceIn(0, height)
            val r = rect.right.coerceIn(l, width)
            val b = rect.bottom.coerceIn(t, height)
            for (y in t until b) {
                for (x in l until r) pixels[y * width + x] = color
            }
        }

        val corners = StoryUiTemplates.choiceCorners
        // Reconstruct corner RGB arrays from StoryUiTemplates zero-mean values shifted to plate baseline.
        fun paintCorner(
            rx0: Float,
            ry0: Float,
            rx1: Float,
            ry1: Float,
            corner: StoryUiTemplates.ChoiceCornerTemplate
        ) {
            val l = floor(rx0).toInt().coerceIn(0, width)
            val t = floor(ry0).toInt().coerceIn(0, height)
            val r = kotlin.math.ceil(rx1).toInt().coerceIn(l, width)
            val b = kotlin.math.ceil(ry1).toInt().coerceIn(t, height)
            val maskLookup = IntArray(corner.width * corner.height) { -1 }
            for (i in corner.maskIndices.indices) maskLookup[corner.maskIndices[i]] = i
            // Shift zero-mean RGB so interior dark pixels sit around RGB(18, 18, 22) like native FGO plates.
            var minVal = Float.MAX_VALUE
            for (v in corner.zeroMeanRgb) if (v < minVal) minVal = v
            val shift = 14f - minVal
            for (y in t until b) {
                val ty = ((y + 0.5f - ry0) / (ry1 - ry0) * corner.height).toInt().coerceIn(0, corner.height - 1)
                for (x in l until r) {
                    val tx = ((x + 0.5f - rx0) / (rx1 - rx0) * corner.width).toInt().coerceIn(0, corner.width - 1)
                    val mIdx = maskLookup[ty * corner.width + tx]
                    if (mIdx >= 0) {
                        val off = mIdx * 3
                        val cr = (corner.zeroMeanRgb[off] + shift).roundToInt().coerceIn(0, 255)
                        val cg = (corner.zeroMeanRgb[off + 1] + shift).roundToInt().coerceIn(0, 255)
                        val cb = (corner.zeroMeanRgb[off + 2] + shift).roundToInt().coerceIn(0, 255)
                        pixels[y * width + x] = blend(pixels[y * width + x], cr, cg, cb, plateAlpha)
                    }
                }
            }
        }

        fun paintNativePlate(slot: Rect) {
            val plateLeft = (viewport.left + 234f * scaleX).roundToInt()
            val plateRight = (viewport.left + 1686f * scaleX).roundToInt()
            // Fill inner body first, then stamp the 4 real corner bevel patterns.
            val body = Rect(
                (viewport.left + 272f * scaleX).roundToInt(),
                slot.top,
                (viewport.left + 1648f * scaleX).roundToInt(),
                slot.bottom
            )
            for (y in body.top.coerceIn(0, height) until body.bottom.coerceIn(0, height)) {
                for (x in body.left.coerceIn(0, width) until body.right.coerceIn(0, width)) {
                    pixels[y * width + x] = blend(pixels[y * width + x], 10, 10, 10, plateAlpha)
                }
            }
            val leftX0 = viewport.left + 230f * scaleX
            val leftX1 = viewport.left + 286f * scaleX
            val rightX0 = viewport.left + 1634f * scaleX
            val rightX1 = viewport.left + 1690f * scaleX
            paintCorner(leftX0, slot.top - 2f * scaleY, leftX1, slot.top + 46f * scaleY, corners[0])
            paintCorner(rightX0, slot.top - 2f * scaleY, rightX1, slot.top + 46f * scaleY, corners[1])
            paintCorner(leftX0, slot.bottom - 46f * scaleY, leftX1, slot.bottom + 2f * scaleY, corners[2])
            paintCorner(rightX0, slot.bottom - 46f * scaleY, rightX1, slot.bottom + 2f * scaleY, corners[3])
            // Connect side fill between top and bottom corners.
            for (y in (slot.top + 44f * scaleY).roundToInt().coerceIn(0, height) until
                (slot.bottom - 44f * scaleY).roundToInt().coerceIn(0, height)) {
                for (x in plateLeft.coerceIn(0, width) until plateRight.coerceIn(0, width)) {
                    pixels[y * width + x] = blend(pixels[y * width + x], 10, 10, 10, plateAlpha)
                }
            }
        }

        bands.forEach { fillRect(it, DARK_FILL) }
        plates.forEach(::paintNativePlate)
        decorate(pixels, width, height, regions)

        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val reader = FramePixelReader(width, height) { dst, bounds ->
            for (y in bounds.top until bounds.bottom) {
                for (x in bounds.left until bounds.right) {
                    dst[(y - bounds.top) * bounds.width + (x - bounds.left)] = pixels[y * width + x]
                }
            }
        }
        return Fixture(bitmap, reader, regions)
    }

    private fun assertDetectedLayout(fixture: Fixture, layout: List<Rect>) {
        val (bitmap, pixels, regions) = fixture
        val direct = detector.detectFixedChoiceSlots(bitmap, regions.choiceSlotLayouts, pixels)
        assertEquals("direct resolution=${bitmap.width}x${bitmap.height}", layout, direct)

        val search = Rect(regions.choiceSearch).apply {
            union(layout.first())
            union(layout.last())
        }
        val raw = detector.detectChoiceButtons(bitmap, search, pixels)
        val snapped = detector.snapChoiceButtonsToFixedSlots(bitmap, raw, regions.choiceSlotLayouts, pixels)
        assertEquals("pipeline resolution=${bitmap.width}x${bitmap.height} raw=$raw", layout, snapped)
    }

    @Test
    fun `single real button with dark background bands keeps one choice`() {
        val realPlate = Rect(430, 343, 1900, 478)
        val bands = listOf(
            Rect(430, 220, 1900, 330),
            Rect(430, 490, 1900, 589),
            Rect(430, 604, 1900, 730)
        )
        val raw = listOf(
            Rect(430, 220, 1900, 330),
            realPlate,
            Rect(430, 490, 1900, 589),
            Rect(430, 604, 1900, 730)
        )
        val fixture = buildFixture(plates = listOf(realPlate), bands = bands)
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, raw, fixture.regions.choiceSlotLayouts, fixture.pixels
        )
        assertEquals(listOf(realPlate), snapped)
    }

    @Test
    fun `one through six real plates pass across phone and tablet resolutions`() {
        val resolutions = listOf(
            960 to 540,
            1280 to 720,
            1366 to 768,
            1920 to 1080,
            2340 to 1080,
            2560 to 1440,
            2048 to 1536
        )
        for ((width, height) in resolutions) {
            val regions = FgoViewportLayout.regionsForScreen(width, height)
            for (layout in regions.choiceSlotLayouts) {
                val fixture = buildFixture(width = width, height = height, plates = layout)
                assertDetectedLayout(fixture, layout)
            }
        }
    }

    @Test
    fun `real choice plate over pitch-black narration background still passes full pipeline`() {
        for ((width, height) in listOf(2340 to 1080, 1366 to 768, 2560 to 1440)) {
            val regions = FgoViewportLayout.regionsForScreen(width, height)
            val layout = regions.choiceSlotLayouts[1]
            val fixture = buildFixture(width, height, backgroundColor = 0xFF000000.toInt(), plates = layout)
            assertDetectedLayout(fixture, layout)
        }
    }

    @Test
    fun `long text and dashes across plate middle keep two choices`() {
        for ((width, height) in listOf(2340 to 1080, 1280 to 720, 2560 to 1440)) {
            val regions = FgoViewportLayout.regionsForScreen(width, height)
            val layout = regions.choiceSlotLayouts[1]
            val first = layout.first()
            val scale = FgoViewportLayout.viewportScaleForScreen(width, height)
            val strokeTop = first.top + (68 * scale).roundToInt()
            val fixture = buildFixture(width, height, backgroundColor = DARK_FILL, plates = layout) { pixels, stride, _, _ ->
                for (y in strokeTop until strokeTop + (8 * scale).roundToInt()) {
                    for (x in first.left + (100 * scale).roundToInt() until first.right - (100 * scale).roundToInt()) {
                        pixels[y * stride + x] = WHITE_BG
                    }
                }
            }
            assertDetectedLayout(fixture, layout)
        }
    }

    @Test
    fun `floating button occluding entire right or left edge still passes`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val layout = regions.choiceSlotLayouts[1]
        for (occludeRight in listOf(true, false)) {
            val fixture = buildFixture(plates = layout) { pixels, width, _, _ ->
                for (slot in layout) {
                    val xStart = if (occludeRight) slot.right - 130 else slot.left - 20
                    val xEnd = if (occludeRight) slot.right + 20 else slot.left + 130
                    for (y in (slot.top - 6).coerceAtLeast(0) until (slot.bottom + 6).coerceAtMost(1080)) {
                        for (x in xStart.coerceAtLeast(0) until xEnd.coerceAtMost(width)) {
                            pixels[y * width + x] = 0xFF333333.toInt()
                        }
                    }
                }
            }
            assertDetectedLayout(fixture, layout)
        }
    }

    @Test
    fun `faint fade-in alpha choice plate is rejected by visibility gate`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val layout = regions.choiceSlotLayouts[0]
        val fixture = buildFixture(backgroundColor = WHITE_BG, plates = layout, plateAlpha = 0.25f)
        assertTrue(detector.detectFixedChoiceSlots(fixture.bitmap, regions.choiceSlotLayouts, fixture.pixels).isEmpty())
    }

    @Test
    fun `title screen style white logo and missing second slot are rejected`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val fixture = buildFixture(
            backgroundColor = 0xFF1A1E28.toInt(),
            decorate = { pixels, width, _, _ ->
                for (y in listOf(250, 251, 380, 381, 437, 438, 568, 569)) {
                    for (x in 500 until 1800) pixels[y * width + x] = GREY_BORDER
                }
            }
        )
        val raw = listOf(Rect(430, 280, 1900, 368))
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, raw, regions.choiceSlotLayouts, fixture.pixels
        )
        assertTrue(snapped.isEmpty())
        assertTrue(detector.detectFixedChoiceSlots(fixture.bitmap, regions.choiceSlotLayouts, fixture.pixels).isEmpty())
    }

    @Test
    fun `LOG backlog pitch-black panel without bevels is rejected`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val slot = regions.choiceSlotLayouts[0].single()
        val fixture = buildFixture(bands = listOf(slot))
        assertTrue(detector.detectFixedChoiceSlots(fixture.bitmap, regions.choiceSlotLayouts, fixture.pixels).isEmpty())
    }

    @Test
    fun `white-bordered rectangle matching exact choice geometry is rejected`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val slot = regions.choiceSlotLayouts[0].single()
        val fixture = buildFixture(bands = listOf(slot)) { pixels, width, _, _ ->
            for (y in slot.top until slot.top + 6) {
                for (x in 444 until 1896) pixels[y * width + x] = WHITE_BG
            }
            for (y in slot.bottom - 6 until slot.bottom) {
                for (x in 444 until 1896) pixels[y * width + x] = GREY_BORDER
            }
            for (y in slot.top until slot.bottom) {
                for (x in 444 until 450) pixels[y * width + x] = WHITE_BG
                for (x in 1890 until 1896) pixels[y * width + x] = WHITE_BG
            }
        }
        assertTrue(detector.detectFixedChoiceSlots(fixture.bitmap, regions.choiceSlotLayouts, fixture.pixels).isEmpty())
    }

    @Test
    fun `dark blue menu with only bottom steel band and no top cyan bevel is rejected`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val slot = regions.choiceSlotLayouts[0].single()
        val fixture = buildFixture(bands = listOf(slot)) { pixels, width, _, _ ->
            for (y in slot.bottom - 6 until slot.bottom) {
                for (x in 444 until 1896) pixels[y * width + x] = BOTTOM_BEVEL_STEEL
            }
        }
        assertTrue(detector.detectFixedChoiceSlots(fixture.bitmap, regions.choiceSlotLayouts, fixture.pixels).isEmpty())
    }

    @Test
    fun `portrait bitmap is rejected even with matching raw bounds`() {
        val regions = FgoViewportLayout.regionsForScreen(1080, 2340)
        val layout = regions.choiceSlotLayouts[0]
        val fixture = buildFixture(width = 1080, height = 2340, plates = layout)
        assertTrue(detector.detectFixedChoiceSlots(fixture.bitmap, regions.choiceSlotLayouts, fixture.pixels).isEmpty())
        assertTrue(
            detector.snapChoiceButtonsToFixedSlots(
                fixture.bitmap, layout.map { Rect(it) }, regions.choiceSlotLayouts, fixture.pixels
            ).isEmpty()
        )
    }
}
