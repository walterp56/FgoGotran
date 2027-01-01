package com.fgogotran.accessibility

import android.graphics.Bitmap
import android.graphics.Color
import android.view.Display
import kotlin.test.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ScreenshotSamplesTest {
    @Test fun onlyFirstFullyBlackSecondaryManualCaptureRetries() {
        val image = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.BLACK)
        val black = ScreenshotSamples.read(image)
        assertEquals(144, black.total)
        assertEquals(0, black.visible)
        assertTrue(black.suspect)
        assertTrue(black.retryOnce(2, true, 1))
        assertFalse(black.retryOnce(2, true, 2))
        assertFalse(black.retryOnce(2, false, 1))
        assertFalse(black.retryOnce(Display.DEFAULT_DISPLAY, true, 1))
        assertFalse(black.retryOnce(Display.INVALID_DISPLAY, true, 1))
        image.eraseColor(Color.WHITE)
        val recovered = ScreenshotSamples.read(image)
        assertFalse(recovered.suspect)
        assertFalse(recovered.retryOnce(2, true, 1))
        image.recycle()
    }

    @Test fun darkContentCanWarnWithoutRetryAndThreeVisiblePixelsClearWarning() {
        val image = Bitmap.createBitmap(16, 9, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.rgb(7, 8, 8))
        val dark = ScreenshotSamples.read(image)
        assertTrue(dark.suspect)
        assertFalse(dark.retryOnce(3, true, 1))
        for (x in 0..2) {
            image.setPixel(x, 0, Color.rgb(8, 8, 8))
            val sampled = ScreenshotSamples.read(image)
            assertEquals(x + 1, sampled.visible)
            assertEquals(x < 2, sampled.suspect)
        }
        image.recycle()
    }
}
