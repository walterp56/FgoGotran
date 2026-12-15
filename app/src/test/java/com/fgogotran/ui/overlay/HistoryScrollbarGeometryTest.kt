package com.fgogotran.ui.overlay

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryScrollbarGeometryTest {
    @Test
    fun `thumb height stays constant at every scroll offset of a variable height log`() {
        val rowHeights = intArrayOf(90, 420, 110, 85, 640, 150, 95, 1900, 130, 380)
        val offsets = HistoryScrollbarGeometry.buildOffsets(rowHeights)
        val total = HistoryScrollbarGeometry.totalHeight(offsets)
        val viewport = 960
        val maxScroll = HistoryScrollbarGeometry.maxScroll(total, viewport)
        assertEquals(rowHeights.sum(), total)
        assertEquals(total - viewport, maxScroll)

        val expectedThumb = assertNotNull(
            HistoryScrollbarGeometry.computeThumb(
                totalContentHeight = total,
                viewportHeight = viewport,
                scrollOffsetPx = 0,
                trackTop = 24f,
                trackHeight = 1032f,
                minThumbHeight = 84f
            )
        )
        var previousTop = -1f
        for (step in 0..20) {
            val scrollPx = (maxScroll * step / 20f).roundToInt()
            val thumb = assertNotNull(
                HistoryScrollbarGeometry.computeThumb(
                    totalContentHeight = total,
                    viewportHeight = viewport,
                    scrollOffsetPx = scrollPx,
                    trackTop = 24f,
                    trackHeight = 1032f,
                    minThumbHeight = 84f
                )
            )
            assertEquals(expectedThumb.height, thumb.height, 0.0001f)
            assertTrue(thumb.top >= previousTop)
            previousTop = thumb.top
        }
    }

    @Test
    fun `more log produces a shorter thumb and less log produces a longer thumb`() {
        val viewport = 1000
        val trackHeight = 1000f
        val minThumb = 84f

        val shortLog = assertNotNull(
            HistoryScrollbarGeometry.computeThumb(1500, viewport, 0, 0f, trackHeight, minThumb)
        )
        val mediumLog = assertNotNull(
            HistoryScrollbarGeometry.computeThumb(4000, viewport, 0, 0f, trackHeight, minThumb)
        )
        val longLog = assertNotNull(
            HistoryScrollbarGeometry.computeThumb(10000, viewport, 0, 0f, trackHeight, minThumb)
        )
        val hugeLog = assertNotNull(
            HistoryScrollbarGeometry.computeThumb(80000, viewport, 0, 0f, trackHeight, minThumb)
        )

        assertTrue(shortLog.height > mediumLog.height)
        assertTrue(mediumLog.height > longLog.height)
        assertTrue(longLog.height > hugeLog.height)
        assertEquals(minThumb, hugeLog.height, 0.0001f)
    }

    @Test
    fun `log that fits inside one screen hides the scrollbar`() {
        assertNull(HistoryScrollbarGeometry.computeThumb(800, 1000, 0, 16f, 968f, 84f))
        assertNull(HistoryScrollbarGeometry.computeThumb(1000, 1000, 0, 16f, 968f, 84f))
        assertNull(HistoryScrollbarGeometry.computeThumb(0, 1000, 0, 16f, 968f, 84f))
    }

    @Test
    fun `target scroll lookup round trips across mixed and oversized rows`() {
        val rowHeights = intArrayOf(120, 0, 350, 2200, 140)
        val offsets = HistoryScrollbarGeometry.buildOffsets(rowHeights)
        val total = HistoryScrollbarGeometry.totalHeight(offsets)
        val maxScroll = HistoryScrollbarGeometry.maxScroll(total, 900)
        val paddingTop = 42

        for (targetPx in listOf(0, 1, 119, 120, 469, 470, 1200, maxScroll - 1, maxScroll)) {
            val target = assertNotNull(HistoryScrollbarGeometry.targetForScrollOffset(offsets, targetPx))
            val decoratedTop = paddingTop + target.itemTopOffset
            val recovered = HistoryScrollbarGeometry.scrollOffsetForVisibleItem(
                offsets = offsets,
                firstVisiblePosition = target.position,
                firstVisibleTop = decoratedTop,
                paddingTop = paddingTop,
                maxScroll = maxScroll
            )
            assertEquals(targetPx, recovered, "targetPx=$targetPx target=$target")
        }
        // Boundary right after row 0 skips zero-height row 1 and lands on row 2.
        assertEquals(
            HistoryScrollbarGeometry.ScrollTarget(position = 2, itemTopOffset = 0),
            HistoryScrollbarGeometry.targetForScrollOffset(offsets, 120)
        )
    }

    @Test
    fun `grabbing inside thumb or its expanded touch band avoids jumping while track tap centers`() {
        val thumb = HistoryScrollbarGeometry.ThumbLayout(
            top = 300f,
            height = 84f,
            travel = 900f,
            fraction = 300f / 900f
        )
        // Touch inside visual thumb: preserves offset and keeps fraction unchanged.
        val (insideOffset, insideHit) = HistoryScrollbarGeometry.grabOffsetForTouchDown(
            touchY = 320f,
            thumb = thumb,
            minTouchTargetHeight = 144f
        )
        assertTrue(insideHit)
        assertEquals(20f, insideOffset, 0.0001f)
        assertEquals(
            thumb.fraction,
            HistoryScrollbarGeometry.fractionForDrag(320f, insideOffset, 0f, thumb.travel),
            0.0001f
        )

        // Touch inside expanded 144px touch target (30px above thumb.top): still counts as thumb grab.
        val (slopOffset, slopHit) = HistoryScrollbarGeometry.grabOffsetForTouchDown(
            touchY = 280f,
            thumb = thumb,
            minTouchTargetHeight = 144f
        )
        assertTrue(slopHit)
        assertEquals(-20f, slopOffset, 0.0001f)
        assertEquals(
            thumb.fraction,
            HistoryScrollbarGeometry.fractionForDrag(280f, slopOffset, 0f, thumb.travel),
            0.0001f
        )

        // Touch far outside on track: centers thumb on finger.
        val (trackOffset, trackHit) = HistoryScrollbarGeometry.grabOffsetForTouchDown(
            touchY = 700f,
            thumb = thumb,
            minTouchTargetHeight = 144f
        )
        assertFalse(trackHit)
        assertEquals(42f, trackOffset, 0.0001f)
    }
}
