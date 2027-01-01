package com.fgogotran.overlay

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** Raster measurements of translated ink and the cyan original, excluding shadows. */
internal object RealScreenInk {
    private const val CYAN = 0x50ebeb
    private const val NEUTRAL_STORY_INK = 0xdadada
    private const val SILVER_MIN_CHANNEL = 188
    private const val SILVER_MAX_CHANNEL = 248

    fun measure(bitmap: Bitmap, bounds: Rect, target: Int): JSONObject {
        val row = IntArray(bounds.width())
        val translated = Ink()
        val original = Ink()
        for (y in bounds.top until bounds.bottom) {
            bitmap.getPixels(row, 0, row.size, bounds.left, y, row.size, 1)
            for (index in row.indices) {
                val pixel = row[index]
                if (pixel ushr 24 < 250) continue
                if (matchesTarget(pixel, target)) translated.add(bounds.left + index, y)
                if (near(pixel, CYAN)) original.add(bounds.left + index, y)
            }
        }
        return JSONObject().put("pixels", translated.count).put("cyan", original.count)
            .put("bounds", translated.box()).put("originalBounds", original.box())
            .put("bands", translated.bands).put("originalBands", original.bands)
    }

    private fun matchesTarget(pixel: Int, target: Int): Boolean =
        if ((target and 0xffffff) == NEUTRAL_STORY_INK) isNeutralSilverInk(pixel) else near(pixel, target)

    private fun isNeutralSilverInk(pixel: Int): Boolean {
        val r = (pixel ushr 16) and 255
        val g = (pixel ushr 8) and 255
        val b = pixel and 255
        val hi = maxOf(r, g, b)
        val lo = minOf(r, g, b)
        return lo >= SILVER_MIN_CHANNEL && hi <= SILVER_MAX_CHANNEL && hi - lo <= 4
    }

    private fun near(a: Int, b: Int): Boolean =
        abs((a and 255) - (b and 255)) <= 3 &&
            abs(((a ushr 8) and 255) - ((b ushr 8) and 255)) <= 3 &&
            abs(((a ushr 16) and 255) - ((b ushr 16) and 255)) <= 3

    private class Ink {
        var count = 0
        private var left = Int.MAX_VALUE
        private var right = 0
        private var top = -1
        private var bottom = -1
        val bands = JSONArray()

        fun add(x: Int, y: Int) {
            left = minOf(left, x)
            right = maxOf(right, x + 1)
            if (top == -1) top = y
            if (y > bottom) bands.put(JSONArray(listOf(y, y + 1)))
            else if (y == bottom) bands.getJSONArray(bands.length() - 1).put(1, y + 1)
            bottom = y + 1
            count++
        }

        fun box() = if (count == 0) JSONArray() else JSONArray(listOf(left, top, right, bottom))
    }
}
