package com.fgogotran.ocr

import kotlin.test.Test
import kotlin.test.assertEquals

class PaddleSolidMaskDetectorTest {
    @Test
    fun detectorFindsTheFixedTenSquaresAndTwoSeparators() {
        val width = 180
        val height = 40
        val pixels = IntArray(width * height) { BLACK }
        listOf(10, 22, 34, 46, 58, 86, 114, 126, 138, 150).forEach { left ->
            fillRect(pixels, width, left, 12, left + 10, 22, WHITE)
        }
        fillRect(pixels, width, 75, 15, 79, 19, WHITE)
        fillRect(pixels, width, 103, 15, 107, 19, WHITE)

        val rows = PaddleSolidMaskDetector.detectRows(pixels, width, height)

        assertEquals(1, rows.size)
        assertEquals(10, rows.single().masks.size)
        assertEquals(2, rows.single().separators.size)
    }

    private fun fillRect(
        pixels: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        color: Int
    ) {
        for (y in top until bottom) {
            for (x in left until right) {
                pixels[y * width + x] = color
            }
        }
    }

    private companion object {
        const val BLACK = -0x1000000
        const val WHITE = -0x1
    }
}
