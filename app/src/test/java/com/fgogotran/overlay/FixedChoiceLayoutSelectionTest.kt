package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Rect
import com.fgogotran.util.FramePixelReader
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Fixed-layout choice validation must accept every real FGO choice plate (1–6 slots across
 * supported aspect ratios, black narration backgrounds, long choice text, and floating-button
 * overlap on one edge) while rejecting non-story UI (title logo, LOG backlog, dark-blue menus,
 * white-framed boxes, half-height background bands, and portrait screens).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class FixedChoiceLayoutSelectionTest {
    private val detector = BackgroundDetector()

    private companion object {
        const val DARK_FILL = 0xFF0A0A0A.toInt()
        const val TOP_BEVEL_CYAN = 0xFFB8EEE6.toInt()
        const val BOTTOM_BEVEL_STEEL = 0xFF4E6FAF.toInt()
        const val LEFT_BEVEL_BLUE = 0xFF82AFCC.toInt()
        const val RIGHT_BEVEL_BLUE = 0xFF94C2D2.toInt()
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
        decorate: (pixels: IntArray, width: Int, height: Int, regions: FgoScreenRegions) -> Unit = { _, _, _, _ -> }
    ): Fixture {
        val pixels = IntArray(width * height) { backgroundColor }
        val regions = FgoViewportLayout.regionsForScreen(width, height)
        val viewport = regions.viewport
        val scale = FgoViewportLayout.viewportScaleForScreen(width, height)

        fun fillRect(rect: Rect, color: Int) {
            val l = rect.left.coerceIn(0, width)
            val t = rect.top.coerceIn(0, height)
            val r = rect.right.coerceIn(l, width)
            val b = rect.bottom.coerceIn(t, height)
            for (y in t until b) {
                for (x in l until r) pixels[y * width + x] = color
            }
        }

        fun paintNativePlate(slot: Rect) {
            val bevelThickness = maxOf(3, (6f * scale).roundToInt())
            val plateLeft = viewport.left + (234f * scale).roundToInt()
            val plateRight = viewport.left + (1686f * scale).roundToInt()
            val chamferX = (34f * scale).roundToInt()
            val chamferY = (32f * scale).roundToInt()

            fillRect(Rect(plateLeft, slot.top, plateRight, slot.bottom), DARK_FILL)
            // Top ice-cyan bevel (inset past top-left chamfer)
            fillRect(
                Rect(plateLeft + chamferX, slot.top, plateRight, slot.top + bevelThickness),
                TOP_BEVEL_CYAN
            )
            // Bottom steel-blue bevel (inset past bottom-right chamfer)
            fillRect(
                Rect(plateLeft, slot.bottom - bevelThickness, plateRight - chamferX, slot.bottom),
                BOTTOM_BEVEL_STEEL
            )
            // Left vertical bevel (below top-left chamfer)
            fillRect(
                Rect(plateLeft, slot.top + chamferY, plateLeft + bevelThickness, slot.bottom),
                LEFT_BEVEL_BLUE
            )
            // Right vertical bevel (above bottom-right chamfer)
            fillRect(
                Rect(plateRight - bevelThickness, slot.top, plateRight, slot.bottom - chamferY),
                RIGHT_BEVEL_BLUE
            )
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

    private fun assertDetectedLayout(fixture: Fixture, layout: List<Rect>) {
        val (bitmap, pixels, regions) = fixture
        // Include the upper rows of tall lists and the rare sixth slot in the search.
        val search = Rect(regions.choiceSearch).apply {
            union(layout.first())
            union(layout.last())
        }
        val raw = detector.detectChoiceButtons(bitmap, search, pixels)
        val snapped = detector.snapChoiceButtonsToFixedSlots(bitmap, raw, regions.choiceSlotLayouts, pixels)
        assertEquals("resolution=${bitmap.width}x${bitmap.height} raw=$raw", layout, snapped)
    }

    @Test
    fun `one through six real plates pass across phone and tablet resolutions`() {
        val resolutions = listOf(
            1280 to 720,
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
    fun `long text crossing both anchors keeps two choices through discovery and validation`() {
        for ((width, height) in listOf(2340 to 1080, 1280 to 720, 2560 to 1440)) {
            val regions = FgoViewportLayout.regionsForScreen(width, height)
            val layout = regions.choiceSlotLayouts[1]
            val first = layout.first()
            val scale = FgoViewportLayout.viewportScaleForScreen(width, height)
            // At 1080p the first button's text breaks the dark run at y=335..339.
            // Splitting there leaves only a 91px candidate for a 135px slot.
            val strokeTop = first.top + (85 * scale).roundToInt()
            val fixture = buildFixture(width, height, plates = layout) { pixels, stride, _, _ ->
                for (y in strokeTop until strokeTop + (5 * scale).roundToInt()) {
                    for (x in first.left + 40 until first.right - 40) {
                        if (x % 5 < 3) pixels[y * stride + x] = WHITE_BG
                    }
                }
            }
            assertDetectedLayout(fixture, layout)
        }
    }

    @Test
    fun `long dashes across both anchors keep the whole first plate on dark backgrounds`() {
        for ((width, height) in listOf(2340 to 1080, 1366 to 768, 1280 to 720, 2560 to 1440, 2048 to 1536)) {
            val layout = FgoViewportLayout.regionsForScreen(width, height).choiceSlotLayouts[1]
            val slot = layout.first()
            val scale = FgoViewportLayout.viewportScaleForScreen(width, height)
            // REG-024: the dashes at y=318..324 leave 56% and 51% dark in the two anchors.
            val top = slot.top + (68 * scale).roundToInt()
            val fixture = buildFixture(width, height, backgroundColor = DARK_FILL, plates = layout) { pixels, stride, _, _ ->
                for (y in top until top + (7 * scale).roundToInt()) {
                    for (x in slot.left until slot.right) {
                        val fraction = (x - slot.left).toFloat() / slot.width()
                        if (fraction in 0.132f..0.237f || fraction in 0.753f..0.868f) {
                            pixels[y * stride + x] = WHITE_BG
                        }
                    }
                }
            }
            assertTrue(detector.mayContainChoiceButtons(fixture.bitmap, fixture.regions.choiceSearch, fixture.pixels))
            assertDetectedLayout(fixture, layout)
        }
    }

    @Test
    fun `a full width bright divider still splits dark bands at bevel thickness`() {
        val slot = FgoViewportLayout.regionsForScreen(2340, 1080).choiceSlotLayouts[1].first()
        val fixture = buildFixture(bands = listOf(slot)) { pixels, stride, _, _ ->
            for (y in slot.top + 65 until slot.top + 71) {
                for (x in slot.left until slot.right) pixels[y * stride + x] = WHITE_BG
            }
        }
        val raw = detector.detectChoiceButtons(fixture.bitmap, fixture.regions.choiceSearch, fixture.pixels)
        assertEquals(2, raw.size)
        assertTrue(raw.all { it.height() < slot.height() * 0.8f })
    }

    @Test
    fun `partial darkness cannot join bands across an oversized text gap`() {
        val slot = FgoViewportLayout.regionsForScreen(2340, 1080).choiceSlotLayouts[1].first()
        val fixture = buildFixture(plates = listOf(slot)) { pixels, stride, _, _ ->
            for (y in slot.top + 60 until slot.top + 70) {
                for (x in slot.left + 195 until slot.left + 345) pixels[y * stride + x] = WHITE_BG
            }
        }
        val raw = detector.detectChoiceButtons(fixture.bitmap, fixture.regions.choiceSearch, fixture.pixels)
        assertTrue(raw.none { it.height() >= slot.height() * 0.8f })
    }

    @Test
    fun `bright streak at the plate edge cannot extend the normal gap`() {
        val slot = FgoViewportLayout.regionsForScreen(2340, 1080).choiceSlotLayouts[1].first()
        val fixture = buildFixture(bands = listOf(slot)) { pixels, stride, _, _ ->
            // Same left dark ratio as a centered dash, but no dark margin on the outside.
            for (y in slot.top + 64 until slot.top + 71) {
                for (x in slot.left + 29 until slot.left + 159) pixels[y * stride + x] = WHITE_BG
            }
        }
        val raw = detector.detectChoiceButtons(fixture.bitmap, fixture.regions.choiceSearch, fixture.pixels)
        assertEquals(2, raw.size)
    }

    @Test
    fun `real choice plate with long white text and floating button occluding right edge still passes`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val layout = regions.choiceSlotLayouts[0] // 1-choice
        val slot = layout.single()
        val fixture = buildFixture(plates = layout) { pixels, width, _, _ ->
            // Simulate long white choice text reaching slightly into anchor areas (~15% bright rows)
            for (y in slot.top + 52 until slot.top + 82) {
                for (x in slot.left + 140 until slot.right - 140 step 2) {
                    pixels[y * width + x] = WHITE_BG
                }
            }
            // Simulate floating button completely covering the right vertical bevel and 10% of top/bottom bevels
            for (y in slot.top - 4 until slot.bottom + 4) {
                for (x in slot.right - 130 until slot.right + 20) {
                    pixels[y * width + x] = 0xFF333333.toInt()
                }
            }
        }
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, listOf(Rect(slot)), regions.choiceSlotLayouts, fixture.pixels
        )
        assertEquals(layout, snapped)
    }

    @Test
    fun `title screen style white logo and missing second slot are rejected`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val fixture = buildFixture(
            backgroundColor = 0xFF1A1E28.toInt(),
            decorate = { pixels, width, _, _ ->
                // Bright white/silver FGO title logo streaks near slot edges
                for (y in listOf(250, 251, 380, 381, 437, 438, 568, 569)) {
                    for (x in 500 until 1800) pixels[y * width + x] = GREY_BORDER
                }
            }
        )
        // Mirrors real title-screen log: 1 half-height raw panel, second slot missing
        val raw = listOf(Rect(430, 280, 1900, 368))
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, raw, regions.choiceSlotLayouts, fixture.pixels
        )
        assertTrue(snapped.isEmpty())
    }

    @Test
    fun `LOG backlog pitch-black panel without bevels is rejected`() {
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val slot = regions.choiceSlotLayouts[0].single()
        val fixture = buildFixture(bands = listOf(slot))
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, listOf(Rect(slot)), regions.choiceSlotLayouts, fixture.pixels
        )
        assertTrue(snapped.isEmpty())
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
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, listOf(Rect(slot)), regions.choiceSlotLayouts, fixture.pixels
        )
        assertTrue(snapped.isEmpty())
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
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, listOf(Rect(slot)), regions.choiceSlotLayouts, fixture.pixels
        )
        assertTrue(snapped.isEmpty())
    }

    @Test
    fun `portrait bitmap is rejected even with matching raw bounds`() {
        val regions = FgoViewportLayout.regionsForScreen(1080, 2340)
        val layout = regions.choiceSlotLayouts[0]
        val fixture = buildFixture(width = 1080, height = 2340, plates = layout)
        val snapped = detector.snapChoiceButtonsToFixedSlots(
            fixture.bitmap, layout.map { Rect(it) }, regions.choiceSlotLayouts, fixture.pixels
        )
        assertTrue(snapped.isEmpty())
    }
}
