package com.fgogotran.ui.overlay

import kotlin.math.max

/**
 * Deterministic proportional scrollbar math backed by exact per-row pixel heights.
 * Keeps thumb length fixed while scrolling a given log and maps thumb drags 1:1.
 */
internal object HistoryScrollbarGeometry {

    data class ThumbLayout(
        val top: Float,
        val height: Float,
        val travel: Float,
        val fraction: Float
    )

    data class ScrollTarget(
        val position: Int,
        val itemTopOffset: Int
    )

    /** Builds cumulative prefix sums `offsets[0..rowHeights.size]`, clamping negatives to 0. */
    fun buildOffsets(rowHeights: IntArray): IntArray {
        val offsets = IntArray(rowHeights.size + 1)
        var total = 0
        for (i in rowHeights.indices) {
            total += rowHeights[i].coerceAtLeast(0)
            offsets[i + 1] = total
        }
        return offsets
    }

    fun totalHeight(offsets: IntArray): Int = if (offsets.isEmpty()) 0 else offsets[offsets.lastIndex]

    fun maxScroll(totalContentHeight: Int, viewportHeight: Int): Int {
        if (viewportHeight <= 0 || totalContentHeight <= viewportHeight) return 0
        return totalContentHeight - viewportHeight
    }

    /**
     * Computes the exact vertical scroll offset in `[0, maxScroll]` from the first visible row.
     * `firstVisibleTop` is the decorated top of `firstVisiblePosition` in RecyclerView coordinates.
     */
    fun scrollOffsetForVisibleItem(
        offsets: IntArray,
        firstVisiblePosition: Int,
        firstVisibleTop: Int,
        paddingTop: Int,
        maxScroll: Int
    ): Int {
        if (maxScroll <= 0 || offsets.size <= 1) return 0
        if (firstVisiblePosition < 0 || firstVisiblePosition >= offsets.lastIndex) return 0
        val scrolledInItem = paddingTop - firstVisibleTop
        return (offsets[firstVisiblePosition] + scrolledInItem).coerceIn(0, maxScroll)
    }

    /**
     * Computes thumb geometry along `[trackTop, trackTop + trackHeight]`.
     * Returns null when the content fits inside one viewport (no scrollbar shown).
     */
    fun computeThumb(
        totalContentHeight: Int,
        viewportHeight: Int,
        scrollOffsetPx: Int,
        trackTop: Float,
        trackHeight: Float,
        minThumbHeight: Float
    ): ThumbLayout? {
        val maxScroll = maxScroll(totalContentHeight, viewportHeight)
        if (maxScroll <= 0 || trackHeight <= 0f) return null
        val safeMin = minThumbHeight.coerceIn(0f, trackHeight)
        val proportional = trackHeight * viewportHeight.toFloat() / totalContentHeight.toFloat()
        val thumbHeight = max(safeMin, proportional).coerceAtMost(trackHeight)
        val travel = (trackHeight - thumbHeight).coerceAtLeast(0f)
        val fraction = scrollOffsetPx.coerceIn(0, maxScroll).toFloat() / maxScroll.toFloat()
        val top = trackTop + travel * fraction
        return ThumbLayout(
            top = top,
            height = thumbHeight,
            travel = travel,
            fraction = fraction
        )
    }

    /**
     * Computes grab offset relative to `thumb.top` on touch-down.
     * Returns `(grabOffsetY, hitThumb)`:
     * - Touching inside the thumb (expanded symmetrically to at least `minTouchTargetHeight`)
     *   keeps the finger locked onto the thumb without jumping.
     * - Touching elsewhere on the track centers the thumb on the touch point.
     */
    fun grabOffsetForTouchDown(
        touchY: Float,
        thumb: ThumbLayout,
        minTouchTargetHeight: Float
    ): Pair<Float, Boolean> {
        val extraSlop = ((minTouchTargetHeight - thumb.height) / 2f).coerceAtLeast(0f)
        val hitTop = thumb.top - extraSlop
        val hitBottom = thumb.top + thumb.height + extraSlop
        return if (touchY in hitTop..hitBottom) {
            (touchY - thumb.top) to true
        } else {
            (thumb.height / 2f) to false
        }
    }

    fun fractionForDrag(
        touchY: Float,
        grabOffsetY: Float,
        trackTop: Float,
        travel: Float
    ): Float {
        if (travel <= 0f) return 0f
        return ((touchY - grabOffsetY - trackTop) / travel).coerceIn(0f, 1f)
    }

    /**
     * Maps a target scroll pixel offset in `[0, maxScroll]` to `(position, itemTopOffset)` for
     * `LinearLayoutManager.scrollToPositionWithOffset(position, itemTopOffset)`.
     */
    fun targetForScrollOffset(offsets: IntArray, targetScrollPx: Int): ScrollTarget? {
        val itemCount = offsets.size - 1
        if (itemCount <= 0) return null
        val total = offsets[itemCount]
        if (total <= 0) return ScrollTarget(0, 0)
        val clamped = targetScrollPx.coerceIn(0, total)
        var low = 0
        var high = itemCount - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (offsets[mid] <= clamped) {
                low = mid
            } else {
                high = mid - 1
            }
        }
        val pos = low
        val offsetInItem = (clamped - offsets[pos]).coerceAtLeast(0)
        return ScrollTarget(position = pos, itemTopOffset = -offsetInItem)
    }
}
