package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.fgogotran.accessibility.FgoAccessibilityService
import com.fgogotran.story.AutoStoryScenePolicy
import com.fgogotran.story.AutoStoryScenePolicy.Stage
import com.fgogotran.story.VoiceOnlyStoryState
import com.fgogotran.util.FramePixelReader
import com.fgogotran.util.framePixels
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DialogueMarkerTest {
    private val detector = BackgroundDetector()
    private val missing = DialogueMarkerReport(shapeVisible = false, evidence = false)
    private val recovered = DialogueMarkerReport(shapeVisible = false, evidence = true)
    private val strict = DialogueMarkerReport(shapeVisible = true, evidence = true)

    // Draw in the actual viewport, with positions expressed in the 64 x 121 reference ROI.
    private fun report(
        width: Int = 2340,
        height: Int = 1080,
        fgColor: Int = Color.WHITE,
        bgColor: Int = Color.rgb(24, 42, 76),
        lit: (Float, Float) -> Boolean
    ): DialogueMarkerReport {
        val bounds = FgoViewportLayout.regionsForScreen(width, height).dialogueComplete
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val w = bounds.width()
            val h = bounds.height()
            val pixels = IntArray(w * h) { i ->
                val x = (i % w + 0.5f) * 64 / w
                val y = (i / w + 0.5f) * 121 / h
                if (lit(x, y)) fgColor else bgColor
            }
            bitmap.setPixels(pixels, 0, w, bounds.left, bounds.top, w, h)
            return detector.dialogueCompleteMarkerReport(bitmap, bounds)
        } finally {
            bitmap.recycle()
        }
    }

    private fun diamond(x: Float, y: Float): Boolean {
        fun ring(cy: Float) = abs(x - 32f) / 20f + abs(y - cy) / 24f in 0.8f..1.05f
        return ring(24f) || ring(46f)
    }

    @Test fun edgeContactDetectsAcrossViewports() {
        for ((w, h) in listOf(960 to 540, 1600 to 720, 2340 to 1080, 2560 to 1440, 2048 to 1536)) {
            val top = report(w, h) { x, y -> diamond(x, y - 8f) || (y < 8 && x in 10f..33f) }
            val bottom = report(w, h) { x, y -> diamond(x, y - 40f) || y >= 108 }
            // Template matching recognizes top AUTO contact directly without waiting for 3-frame fallback.
            assertEquals(strict, top, "AUTO at ${w}x$h")
            // Heavy bottom solid-white overlap preserves at least fallback evidence.
            assertTrue(bottom.evidence, "bright background at ${w}x$h")
        }
        assertTrue(report { x, y -> diamond(x, y - 40f) || (y >= 108 && x < 42) }.evidence)
    }

    @Test fun ordinaryStrictAndLowContrastFadeGatesWork() {
        assertEquals(strict, report { x, y -> diamond(x, y - 20f) || y >= 108 })
        // Faint 20%-contrast fade-out diamond must be rejected by the contrast floor.
        val fadedFg = Color.rgb(
            (24 + (255 - 24) * 0.20f).roundToInt(),
            (42 + (255 - 42) * 0.20f).roundToInt(),
            (76 + (255 - 76) * 0.20f).roundToInt()
        )
        assertEquals(missing, report(fgColor = fadedFg) { x, y -> diamond(x, y - 20f) })
    }

    @Test fun edgesSolidAndRectangularPanelsDoNotSupplyEvidence() {
        assertEquals(missing, report { _, _ -> false })
        assertEquals(missing, report { _, _ -> true })
        assertEquals(missing, report { _, y -> y < 8 || y >= 108 })
        // Solid 30x50 white rectangle matching diamond bounding box must be rejected.
        assertEquals(missing, report { x, y -> x in 17f..47f && y in 35f..85f })
        assertEquals(missing, report { x, y ->
            y >= 108 || (x in 11f..53f && y >= 40 && (x !in 17f..47f || y !in 46f..102f))
        })
        // A slightly bevelled frame narrows at both ends, but much less than a diamond.
        assertEquals(missing, report { x, y ->
            val halfWidth = if (y in 50f..98f) 21f else 19f
            y >= 108 || (y >= 40 && abs(x - 32) <= halfWidth && (abs(x - 32) >= 15 || y !in 46f..102f))
        })
        assertEquals(missing, report { x, y -> diamond(x - 14f, y - 40f) || y >= 108 })
    }

    @Test fun recoveryCannotOverrideChoicesOrSkipStableFrameChecks() {
        val r = recovered
        val choices = AutoStoryScenePolicy.select(r.shapeVisible, true, r.evidence)
        assertEquals(Stage.CHOICES, choices)
        assertFalse(AutoStoryScenePolicy.acceptsResult(Stage.DIALOGUE, choices))
        assertEquals(Stage.DIALOGUE, AutoStoryScenePolicy.select(r.shapeVisible, false, r.evidence))
        val voice = VoiceOnlyStoryState<Int>()
        fun complete(mask: Int) = voice.dialogueComplete(r.shapeVisible, r.evidence, mask, Int::equals)
        assertFalse(complete(1))
        assertFalse(complete(1))
        assertFalse(complete(2))
        assertFalse(complete(2))
        assertTrue(complete(2))
    }

    @Test fun dialogueFallbackRestartsWhenTextChangesOrMarkerDisappears() {
        val service = Robolectric.buildService(FgoAccessibilityService::class.java).get()
        val fallback = FgoAccessibilityService::class.java.getDeclaredMethod(
            "dialogueCompleteWithFallback", Bitmap::class.java, FgoScreenRegions::class.java,
            DialogueMarkerReport::class.java, FramePixelReader::class.java
        ).apply { isAccessible = true }
        val marker = recovered
        val regions = FgoViewportLayout.regionsForScreen(2340, 1080)
        val frame = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
        try {
            fun complete(r: DialogueMarkerReport = marker) =
                fallback.invoke(service, frame, regions, r, frame.framePixels()) as Boolean
            val canvas = Canvas(frame)
            val ink = Paint().apply { color = Color.WHITE }
            fun drawLine(y: Int) = with(regions.dialogue) {
                canvas.drawRect(left.toFloat(), y.toFloat(), centerX().toFloat(), y + 32f, ink)
            }
            drawLine(regions.dialogue.top + 10)
            assertFalse(complete())
            assertFalse(complete())
            drawLine(regions.dialogue.centerY())
            assertFalse(complete())
            assertFalse(complete())
            assertFalse(complete(missing))
            assertFalse(complete())
            assertFalse(complete())
            assertTrue(complete())
        } finally {
            frame.recycle()
        }
    }
}
