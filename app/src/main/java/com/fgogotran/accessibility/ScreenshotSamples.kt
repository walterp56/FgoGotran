package com.fgogotran.accessibility

import android.graphics.Bitmap
import android.view.Display

/** Keep the existing near-black warning separate from the stricter manual retry threshold. */
internal class ScreenshotSamples private constructor(val visible: Int, private val allBlack: Boolean) {
    val total get() = COLUMNS * ROWS
    val suspect get() = visible.toFloat() / total < 0.02f

    fun retryOnce(displayId: Int, manualFgo: Boolean, attempt: Int): Boolean =
        manualFgo && displayId > Display.DEFAULT_DISPLAY && attempt == 1 && allBlack

    companion object {
        private const val COLUMNS = 16
        private const val ROWS = 9

        fun read(frame: Bitmap): ScreenshotSamples {
            var visible = 0
            var allBlack = true
            for (row in 0 until ROWS) {
                val y = ((row + 0.5f) * frame.height / ROWS).toInt()
                for (column in 0 until COLUMNS) {
                    val x = ((column + 0.5f) * frame.width / COLUMNS).toInt()
                    val pixel = frame.getPixel(x, y)
                    val rgb = ((pixel shr 16) and 255) + ((pixel shr 8) and 255) + (pixel and 255)
                    if (rgb != 0) allBlack = false
                    if (rgb >= 24) visible++
                }
            }
            return ScreenshotSamples(visible, allBlack)
        }
    }
}
