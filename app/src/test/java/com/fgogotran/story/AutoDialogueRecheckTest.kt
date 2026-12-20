package com.fgogotran.story

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.fgogotran.overlay.BackgroundDetector
import com.fgogotran.overlay.FgoViewportLayout
import com.fgogotran.story.AutoStoryScenePolicy.Stage
import com.fgogotran.util.framePixels
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutoDialogueRecheckTest {
    private val queue = AutoDialogueRecheck<String>()
    private val frame = Bitmap.createBitmap(2340, 1080, Bitmap.Config.ARGB_8888)
    private val regions = FgoViewportLayout.regionsForScreen(frame.width, frame.height)
    private val canvas = Canvas(frame)
    private val ink = Paint().apply { color = Color.WHITE }

    private fun drawSource() {
        frame.eraseColor(Color.rgb(24, 42, 76))
        canvas.drawRect(360f, 860f, 700f, 895f, ink)
        canvas.drawRect(270f, 755f, 365f, 790f, ink)
    }

    @Test fun onlyAmbiguousAutoDialogueTransitionsQualify() {
        for (expected in Stage.entries) for (observed in Stage.entries) for (evidence in listOf(false, true)) {
            val eligible = AutoDialogueRecheck.eligible(expected, observed, evidence)
            if (expected != Stage.DIALOGUE || observed == Stage.DIALOGUE) assertFalse(eligible)
            else if (observed == Stage.CHOICES) assertEquals(evidence, eligible)
            else assertTrue(eligible)
        }
    }

    @Test fun missedMarkerThenStrictDiamondKeepsTheResultForOneCapture() {
        drawSource()
        val detector = BackgroundDetector()
        val r = regions.dialogueComplete
        fun marker() = detector.dialogueCompleteMarkerReport(frame, r)
        for (y in 0 until 72) for (x in 0 until 42) {
            val distance = kotlin.math.abs(x - 21) * 24 + minOf(kotlin.math.abs(y - 24), kotlin.math.abs(y - 46)) * 20
            if (distance in 380..500) frame.setPixel(r.left + x + 11, r.top + y + 20, Color.WHITE)
        }
        assertTrue(marker().shapeVisible)
        val original = frame.copy(Bitmap.Config.ARGB_8888, false)
        // Background joined to the edge during the first freshness check.
        drawSource()
        canvas.drawRect(r.left.toFloat(), r.bottom - 81f, r.right.toFloat(), r.bottom.toFloat(), ink)
        assertFalse(marker().shapeVisible)
        val snapshot = assertNotNull(AutoDialogueRecheck.Ink.unchanged(original.framePixels(), frame.framePixels()))
        queue.defer("completed", snapshot, 0)
        canvas.drawBitmap(original, 0f, 0f, null)
        assertTrue(marker().shapeVisible)
        val pending = assertNotNull(queue.take())
        assertTrue(pending.current(534, queue.generation))
        assertTrue(pending.matches(frame.framePixels()))
        assertEquals("completed", pending.value)
        assertNull(queue.take())
    }

    @Test fun addedTextOutsideOldBoundsChangedNameAndRotationCannotReuse() {
        drawSource()
        val original = frame.framePixels()
        val snapshot = assertNotNull(AutoDialogueRecheck.Ink.capture(original))
        queue.defer("old", snapshot, 0)
        val pending = assertNotNull(queue.take())
        for ((x, y) in listOf(401 to 876, 869 to 995, 530 to 780, 291 to 773)) {
            drawSource()
            frame.setPixel(x, y, if (frame.getPixel(x, y) == Color.WHITE) Color.BLACK else Color.WHITE)
            assertNull(AutoDialogueRecheck.Ink.unchanged(original, frame.framePixels()))
            assertFalse(pending.matches(frame.framePixels()))
        }
        frame.eraseColor(Color.BLACK)
        assertNull(AutoDialogueRecheck.Ink.capture(frame.framePixels()))
        val portrait = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        assertFalse(pending.matches(portrait.framePixels()))
    }

    @Test fun tapCancellationTimeoutAndFailedCaptureDiscardThePendingAnswer() {
        drawSource()
        val snapshot = assertNotNull(AutoDialogueRecheck.Ink.capture(frame.framePixels()))
        queue.defer("one", snapshot, 100)
        val inFlight = assertNotNull(queue.take())
        assertFalse(inFlight.current(1301, queue.generation))
        queue.invalidate()
        assertFalse(inFlight.current(500, queue.generation))
        queue.defer("two", snapshot, 300)
        queue.invalidate()
        assertNull(queue.take())
        queue.defer("three", snapshot, 400)
        queue.take() // Failed screenshot
        assertNull(queue.take())
    }
}
