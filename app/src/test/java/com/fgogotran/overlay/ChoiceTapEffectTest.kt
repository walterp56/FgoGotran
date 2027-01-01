package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import com.fgogotran.ocr.OcrEngineId
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChoiceTapEffectTest {
    @Test fun `active window spans 0 to 360ms and transitions from emerald green to cobalt indigo`() {
        val effect = ChoiceTapEffect(120f, 120f, scale = 1f, seed = 0)
        assertFalse(effect.isActive(-1L))
        assertTrue(effect.isActive(0L))
        assertTrue(effect.isActive(359L))
        assertFalse(effect.isActive(ChoiceTapEffect.DURATION_MS))
        assertFalse(effect.isActive(Long.MAX_VALUE))

        val early = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val late = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        val done = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
        try {
            early.eraseColor(Color.BLACK)
            effect.draw(Canvas(early), 33L)
            late.eraseColor(Color.BLACK)
            effect.draw(Canvas(late), 220L)
            done.eraseColor(Color.BLACK)
            effect.draw(Canvas(done), ChoiceTapEffect.DURATION_MS)

            var greenPixels = 0
            var bluePixels = 0
            var leftover = 0
            for (y in 0 until 240) {
                for (x in 0 until 240) {
                    val pe = early.getPixel(x, y)
                    if (Color.green(pe) > 160 && Color.green(pe) > Color.blue(pe) + 50) greenPixels++
                    val pl = late.getPixel(x, y)
                    if (Color.blue(pl) > 80 && Color.blue(pl) > Color.green(pl) + 30) bluePixels++
                    if (done.getPixel(x, y) != Color.BLACK) leftover++
                }
            }
            assertTrue(greenPixels > 400, "early phase should draw vivid emerald 8-diamond ring: $greenPixels")
            assertTrue(bluePixels > 400, "late phase should draw cobalt/indigo layered diamonds: $bluePixels")
            assertEquals(0, leftover, "tap effect must paint zero pixels at DURATION_MS")
        } finally {
            early.recycle(); late.recycle(); done.recycle()
        }
    }

    @Test fun `choice exit tap effect stays strictly clipped inside chamfered choice plate and retires cleanly`() {
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val source = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val slots = FgoViewportLayout.regionsForScreen(1920, 1080).choiceSlotLayouts[1]
        val instructions = listOf(
            RenderInstruction(
                ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), slots[0], OcrEngineId.PADDLE_OCR),
                "啪啪啪（總之先鼓掌）", "ぱちぱちぱち（とりあえず拍手）", targetLocale = "zh-Hant"
            ),
            RenderInstruction(
                ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), slots[1], OcrEngineId.PADDLE_OCR),
                "總之，我可以先坐下嗎？", "とりあえず座っていいですか？", targetLocale = "zh-Hant"
            )
        )
        try {
            val rendered = renderer.renderWithChoices(source, instructions)
            val topFill = ChoicePlateGeometry.overlayFill(RectF(slots[0]), 1920, 1080)
            // Tap right next to the top-left chamfered corner so the 90px burst overlaps the cut corner & bevel.
            val cornerTap = PointF(topFill.left + 48f, topFill.top + 38f)
            val withVfx = ChoiceExitFrame.capture(rendered.bitmap, rendered.choices, 0, cornerTap)
            val withoutVfx = ChoiceExitFrame.capture(rendered.bitmap, rendered.choices, 0, null)
            assertTrue(withVfx.hasTapEffect)
            assertFalse(withoutVfx.hasTapEffect)
            val outVfx = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            val outRef = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            try {
                // Sample across green, transition, blue, and post-end phases.
                val previewDir = System.getenv("FGO_TAP_VFX_PREVIEW_DIR")?.let { File(it).apply { mkdirs() } }
                val times = listOf(0L, 33L, 66L, 100L, 133L, 166L, 200L, 233L, 266L, 300L, 333L, 360L)
                for (t in times) {
                    outVfx.eraseColor(Color.TRANSPARENT)
                    outRef.eraseColor(Color.TRANSPARENT)
                    withVfx.draw(Canvas(outVfx), t)
                    withoutVfx.draw(Canvas(outRef), t)

                    // Top-left chamfered triangle outside the cut corner must stay 100% transparent.
                    val cutX = (topFill.left + 4f).toInt()
                    val cutY = (topFill.top + 4f).toInt()
                    assertEquals(Color.TRANSPARENT, outVfx.getPixel(cutX, cutY), "must not leak into cut corner at $t")
                    // Above the top bevel and below the bottom bevel must stay 100% transparent.
                    assertEquals(Color.TRANSPARENT, outVfx.getPixel(cornerTap.x.toInt(), topFill.top.toInt() - 4),
                        "must not leak above top bevel at $t")
                    assertEquals(Color.TRANSPARENT, outVfx.getPixel(cornerTap.x.toInt(), topFill.bottom.toInt() + 4),
                        "must not leak below bottom bevel at $t")

                    // Count interior pixel differences inside the plate.
                    var innerChanges = 0
                    val b = rendered.choices[0].paintBounds
                    for (y in b.top until b.bottom) {
                        for (x in b.left until b.right) {
                            if (outVfx.getPixel(x, y) != outRef.getPixel(x, y)) innerChanges++
                        }
                    }
                    if (t < 330L) assertTrue(innerChanges > 200, "expected visible tap VFX inside plate at $t: $innerChanges")
                    if (t >= ChoiceTapEffect.DURATION_MS) assertEquals(0, innerChanges, "VFX must retire cleanly at $t")

                    previewDir?.let { dir ->
                        val crop = Bitmap.createBitmap(outVfx, b.left, b.top, b.width(), b.height())
                        try {
                            File(dir, "tap-vfx-$t.png").outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        } finally { crop.recycle() }
                    }
                }
            } finally {
                withVfx.close(); withoutVfx.close(); outVfx.recycle(); outRef.recycle()
            }
        } finally {
            source.recycle(); renderer.releaseBuffers()
        }
    }

    @Test fun `tap near bottom of compact choice spans into adjacent plate without leaking into inter-row gap`() {
        val renderer = OverlayRenderer(RuntimeEnvironment.getApplication())
        val source = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        // 5-choice layout has a compact 9px slot gap (~25px between plate interiors).
        val slots = FgoViewportLayout.regionsForScreen(1920, 1080).choiceSlotLayouts[4]
        val instructions = slots.mapIndexed { idx, slot ->
            RenderInstruction(
                ClassifiedRegion(TextRegion.CHOICE_BUTTON, emptyList(), slot, OcrEngineId.PADDLE_OCR),
                "選項 ${idx + 1}", "選択肢${idx + 1}", targetLocale = "zh-Hant"
            )
        }
        try {
            val rendered = renderer.renderWithChoices(source, instructions)
            val row0Fill = ChoicePlateGeometry.overlayFill(RectF(slots[0]), 1920, 1080)
            val row1Fill = ChoicePlateGeometry.overlayFill(RectF(slots[1]), 1920, 1080)
            val edgeTap = PointF(row0Fill.centerX() + 260f, row0Fill.bottom - 10f)
            val withVfx = ChoiceExitFrame.capture(rendered.bitmap, rendered.choices, 0, edgeTap)
            val withoutVfx = ChoiceExitFrame.capture(rendered.bitmap, rendered.choices, 0, null)
            val outVfx = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            val outRef = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            try {
                withVfx.draw(Canvas(outVfx), 90L)
                withoutVfx.draw(Canvas(outRef), 90L)
                // Gap between row 0 and row 1 stays 100% transparent so FGO's real outer VFX is never doubled.
                val gapY = ((row0Fill.bottom + row1Fill.top) / 2f).toInt()
                for (x in (edgeTap.x - 100f).toInt()..(edgeTap.x + 100f).toInt()) {
                    assertEquals(Color.TRANSPARENT, outVfx.getPixel(x, gapY), "inter-row gap must remain transparent at x=$x")
                }
                // Inside row 1's plate (underneath the burst), the clipped VFX illuminates the neighboring opaque plate.
                var row1Changes = 0
                val b1 = rendered.choices[1].paintBounds
                for (y in b1.top until b1.bottom) {
                    for (x in (edgeTap.x - 100f).toInt()..(edgeTap.x + 100f).toInt()) {
                        if (outVfx.getPixel(x, y) != outRef.getPixel(x, y)) row1Changes++
                    }
                }
                assertTrue(row1Changes > 100, "adjacent plate within burst radius should receive clipped tap VFX: $row1Changes")
            } finally {
                withVfx.close(); withoutVfx.close(); outVfx.recycle(); outRef.recycle()
            }
        } finally {
            source.recycle(); renderer.releaseBuffers()
        }
    }
}
