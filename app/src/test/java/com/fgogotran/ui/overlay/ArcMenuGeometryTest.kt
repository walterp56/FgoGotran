package com.fgogotran.ui.overlay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArcMenuGeometryTest {
    @Test fun `moving the button to the other side mirrors the arc without reversing the order`() {
        for (height in listOf(240f, 360f)) {
            val bounds = ArcMenuRect(8f, 8f, 772f, height - 8f)
            fun arc(x: Float) = assertNotNull(ArcMenuGeometry.layout(
                bounds, x, height / 2, 64f, 48f, 48f, allowFlattening = true
            ))
            val left = arc(48f)
            val right = arc(732f)
            assertEquals(5, left.capacity)
            assertEquals(left.capacity, right.capacity)
            (left.actions + left.navigation).zip(right.actions + right.navigation).forEach { (a, b) ->
                assertEquals(a.top, b.top, EPSILON)
                assertEquals(780f - a.right, b.left, EPSILON)
            }
        }
    }

    @Test fun `non JP skips only pages with no usable actions`() {
        val pageCounts = listOf(5, 3, 3, 2, 2)
        for (capacity in 1..5) {
            val pages = ArcMenuGeometry.pageIndices(capacity, listOf(5, 4)) { it >= 4 }
            assertEquals(pageCounts[capacity - 1], pages.size)
            assertEquals((4..8).toList(), pages.flatten().filter { it >= 4 })
            assertTrue(pages.all { page -> page.any { it >= 4 } })
            assertEquals(ArcMenuGeometry.pageIndices(capacity, listOf(5, 4)).first { 4 in it }, pages.first())
        }
    }

    @Test fun `new dialogue action is included for every capacity without mixing action groups`() {
        for (capacity in 1..5) {
            val pages = ArcMenuGeometry.pageIndices(capacity, listOf(5, 4))
            assertEquals((0..8).toList(), pages.flatten())
            assertTrue(pages.all { it.size in 1..capacity })
            assertTrue(pages.all { page -> page.all { it < 5 } || page.all { it >= 5 } })
        }
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4), listOf(5, 6, 7, 8)),
            ArcMenuGeometry.pageIndices(4, listOf(5, 4)))
    }

    @Test fun `five features and four controls form exactly two pages when five fit`() {
        assertEquals(listOf(listOf(0, 1, 2, 3, 4), listOf(5, 6, 7, 8)),
            ArcMenuGeometry.pageIndices(5, listOf(5, 4)))
    }

    @Test fun `shorter layouts balance each group rather than leaving an avoidable singleton`() {
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4), listOf(5, 6), listOf(7, 8)),
            ArcMenuGeometry.pageIndices(3, listOf(5, 4)))
        for (capacity in 3..5) {
            assertTrue(ArcMenuGeometry.pageIndices(capacity, listOf(5, 4)).none { it.size == 1 })
        }
    }

    @Test fun `balanced pages use the fewest pages and differ by at most one action within a group`() {
        for (capacity in 1..5) for (size in 1..40) {
            val pages = ArcMenuGeometry.pageIndices(capacity, listOf(size))
            assertEquals((size - 1) / capacity + 1, pages.size)
            assertEquals((0 until size).toList(), pages.flatten())
            assertTrue(pages.all { it.size in 1..capacity })
            assertTrue(pages.maxOf { it.size } - pages.minOf { it.size } <= 1)
        }
    }

    @Test
    fun `normal phone and high resolution emulator fit five actions without shrinking`() {
        for (bounds in listOf(ArcMenuRect(8f, 8f, 772f, 352f), ArcMenuRect(8f, 8f, 952f, 592f))) {
            for (anchor in anchors(bounds)) {
                val layout = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second, 64f, 65f, 46f))
                assertEquals(5, layout.capacity)
                layout.actions.forEach {
                    assertEquals(64f, it.width, EPSILON)
                    assertEquals(65f, it.height, EPSILON)
                }
                assertEquals(46f, layout.navigation.width, EPSILON)
                assertEquals(46f, layout.navigation.height, EPSILON)
                assertSafe(bounds, layout)
            }
        }
    }

    @Test
    fun `larger labels reduce capacity without shrinking the pills`() {
        val bounds = ArcMenuRect(8f, 8f, 772f, 312f)
        val normal = assertNotNull(ArcMenuGeometry.layout(bounds, 750f, 160f, 64f, 65f, 46f))
        val large = assertNotNull(ArcMenuGeometry.layout(bounds, 750f, 160f, 112f, 105f, 64f))
        assertEquals(4, normal.capacity)
        assertTrue(large.capacity < normal.capacity)
        large.actions.forEach {
            assertEquals(112f, it.width, EPSILON)
            assertEquals(105f, it.height, EPSILON)
        }
        assertSafe(bounds, large)
    }

    @Test
    fun `all five capacities are available on progressively shorter screens`() {
        val capacities = (120..600 step 4).mapNotNull { height ->
            ArcMenuGeometry.layout(ArcMenuRect(8f, 8f, 772f, height.toFloat()), 750f, 60f, 112f, 105f, 64f)?.capacity
        }.toSet()
        assertEquals(setOf(1, 2, 3, 4, 5), capacities)
    }

    @Test
    fun `short landscape falls back to two points on the arc diameter`() {
        val bounds = ArcMenuRect(8f, 8f, 772f, 118f)
        val layout = assertNotNull(ArcMenuGeometry.layout(bounds, 760f, 100f, 128f, 105f, 64f))
        assertEquals(1, layout.capacity)
        assertSafe(bounds, layout)
    }

    @Test
    fun `geometry stays inside inset bounds at every button edge and outside anchor`() {
        val bounds = ArcMenuRect(40f, 20f, 740f, 320f)
        for (anchor in anchors(bounds) + listOf(-100f to -100f, 1000f to 1000f)) {
            assertSafe(bounds, assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second, 96f, 91f, 60f)))
        }
    }

    @Test
    fun `phone tablet and emulator size matrix has no clipped or overlapping actions`() {
        for (width in listOf(320f, 360f, 640f, 780f, 960f, 1280f)) {
            for (height in listOf(180f, 240f, 320f, 360f, 600f)) {
                val bounds = ArcMenuRect(8f, 8f, width - 8f, height - 8f)
                for ((pillWidth, pillHeight, navSize) in listOf(
                    Triple(64f, 54f, 46f), Triple(80f, 72f, 48f),
                    Triple(112f, 105f, 64f), Triple(144f, 140f, 72f)
                )) {
                    for (anchor in anchors(bounds)) {
                        val layout = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second,
                            pillWidth, pillHeight, navSize), "$width x $height; $pillWidth x $pillHeight; $anchor")
                        assertSafe(bounds, layout)
                    }
                }
            }
        }
    }

    @Test
    fun `a window smaller than one action is rejected without a clamp exception`() {
        assertNull(ArcMenuGeometry.layout(ArcMenuRect(0f, 0f, 30f, 30f), 0f, 0f, 64f, 54f, 46f))
        assertNull(ArcMenuGeometry.layout(ArcMenuRect(0f, 0f, 30f, 30f), 0f, 0f, 64f, 48f, 48f,
            allowFlattening = true))
    }

    @Test fun `compact decoration preserves two line labels and minimum touch targets`() {
        for (labelHeight in listOf(14f, 28f, 42f, 56f)) {
            val style = ArcMenuItemStyle.COMPACT
            val height = style.heightDp(labelHeight)
            assertTrue(height >= 48f)
            assertTrue(height >= style.iconSizeDp + style.labelGapDp + labelHeight + 2f * style.verticalPaddingDp)
            assertTrue(height < ArcMenuItemStyle.STANDARD.heightDp(labelHeight))
        }
    }

    @Test fun `allowing an oval does not change a circular layout that already fits`() {
        val bounds = ArcMenuRect(8f, 8f, 772f, 352f)
        for (anchor in anchors(bounds)) {
            val normal = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second, 64f, 65f, 48f))
            val adaptive = ArcMenuGeometry.layout(bounds, anchor.first, anchor.second, 64f, 65f, 48f,
                allowFlattening = true)
            assertEquals(5, normal.capacity)
            assertEquals(normal, adaptive)
        }
    }

    @Test fun `short landscape keeps all five two line features by using a flatter arc`() {
        val bounds = ArcMenuRect(8f, 8f, 772f, 272f)
        val height = ArcMenuItemStyle.COMPACT.heightDp(28f)
        for (anchor in anchors(bounds)) {
            val circular = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second, 64f, height, 48f))
            val oval = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second, 64f, height, 48f,
                allowFlattening = true))
            assertTrue(circular.capacity < 5)
            assertEquals(5, oval.capacity)
            oval.actions.forEach { assertEquals(64f, it.width, EPSILON); assertEquals(height, it.height, EPSILON) }
            assertEquals(48f, oval.navigation.width, EPSILON)
            assertSafe(bounds, oval)
            assertEquals(2, ArcMenuGeometry.pageIndices(oval.capacity, listOf(5, 4)).size)
            val rects = oval.actions + oval.navigation
            assertTrue(rects.maxOf { it.bottom } - rects.minOf { it.top } < 256f)
        }
    }

    @Test fun `single line labels fit five full touch targets in a 240dp landscape window`() {
        val bounds = ArcMenuRect(8f, 8f, 772f, 232f)
        for (anchor in anchors(bounds)) {
            val layout = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second,
                64f, ArcMenuItemStyle.COMPACT.heightDp(14f), 48f, allowFlattening = true))
            assertEquals(5, layout.capacity)
            assertSafe(bounds, layout)
        }
    }

    @Test fun `a narrow window uses available height before giving up an oval action slot`() {
        val bounds = ArcMenuRect(8f, 8f, 472f, 352f)
        val height = ArcMenuItemStyle.COMPACT.heightDp(56f)
        for (anchor in anchors(bounds)) {
            val layout = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second,
                112f, height, 64f, allowFlattening = true))
            assertEquals(4, layout.capacity)
            assertSafe(bounds, layout)
        }
    }

    @Test fun `oval layouts paginate large labels without clipping or overlapping touch targets`() {
        for (width in listOf(320f, 360f, 640f, 780f)) for (height in listOf(180f, 240f, 280f, 320f, 360f)) {
            val bounds = ArcMenuRect(8f, 8f, width - 8f, height - 8f)
            for ((pillWidth, pillHeight, navSize) in listOf(Triple(64f, 48f, 48f), Triple(64f, 58f, 48f),
                Triple(112f, ArcMenuItemStyle.COMPACT.heightDp(56f), 64f), Triple(144f, 140f, 72f))) {
                for (anchor in anchors(bounds) + listOf(-100f to -100f, 1_000f to 1_000f)) {
                    val circular = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second,
                        pillWidth, pillHeight, navSize))
                    val oval = assertNotNull(ArcMenuGeometry.layout(bounds, anchor.first, anchor.second,
                        pillWidth, pillHeight, navSize, allowFlattening = true))
                    assertTrue(oval.capacity >= circular.capacity)
                    oval.actions.forEach {
                        assertEquals(pillWidth, it.width, EPSILON)
                        assertEquals(pillHeight, it.height, EPSILON)
                    }
                    assertSafe(bounds, oval)
                    val pages = ArcMenuGeometry.pageIndices(oval.capacity, listOf(5, 4))
                    assertEquals((0..8).toList(), pages.flatten())
                    assertTrue(pages.all { page -> page.all { it < 5 } || page.all { it >= 5 } })
                }
            }
        }
    }

    @Test fun `fractional dpi bounds at exact fit do not fail range clamping`() {
        val density = 2.625f // 420 dpi emulator density (21/8 produces repeating binary fractions in dp)
        val widthDp = 1080f / density
        for (heightPx in listOf(682, 683)) {
            val heightDp = heightPx / density
            for (topInsetPx in 0..100) {
                val bounds = ArcMenuRect(
                    left = 8f,
                    top = topInsetPx / density + 8f,
                    right = widthDp - 8f,
                    bottom = heightDp - 8f
                )
                for (navSize in listOf(48f, 52f, 56f)) {
                    val layout = assertNotNull(
                        ArcMenuGeometry.layout(
                            bounds = bounds,
                            anchorX = 28f / density,
                            anchorY = 220f / density,
                            pillWidth = 64f,
                            pillHeight = ArcMenuItemStyle.COMPACT.heightDp(14f),
                            navigationSize = navSize,
                            allowFlattening = true
                        )
                    )
                    assertSafe(bounds, layout)
                }
            }
        }
        // Symmetric tight-width check for horizontal float-rounding inversion on the 2-slot diameter fallback.
        for (widthPx in 310..350) {
            for (leftInsetPx in 0..20) {
                val bounds = ArcMenuRect(
                    left = leftInsetPx / density + 8f,
                    top = 8f,
                    right = widthPx / density - 8f,
                    bottom = 120f
                )
                ArcMenuGeometry.layout(
                    bounds = bounds,
                    anchorX = bounds.left,
                    anchorY = (bounds.top + bounds.bottom) / 2f,
                    pillWidth = 64f,
                    pillHeight = 48f,
                    navigationSize = 48f,
                    allowFlattening = true
                )?.let { assertSafe(bounds, it) }
            }
        }
    }

    @Test
    fun `normal pages preserve the feature and mode groups`() {
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4, 5, 6, 7)), ArcMenuGeometry.pageIndices(4))
    }

    @Test
    fun `two action pages preserve the approved action order`() {
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), listOf(4, 5), listOf(6, 7)), ArcMenuGeometry.pageIndices(2))
    }

    @Test
    fun `every capacity includes each action exactly once and never mixes groups`() {
        for (capacity in 1..5) {
            val pages = ArcMenuGeometry.pageIndices(capacity)
            assertEquals((0..7).toList(), pages.flatten())
            assertTrue(pages.all { it.size in 1..capacity })
            assertTrue(pages.all { page -> page.all { it < 4 } || page.all { it >= 4 } })
            // The UI's next-page operation cycles without omitting a page.
            var page = 0
            val visited = mutableListOf<Int>()
            repeat(pages.size) {
                visited += page
                page = (page + 1) % pages.size
            }
            assertEquals(pages.indices.toList(), visited)
            assertEquals(0, page)
        }
    }

    @Test
    fun `invalid capacities cannot silently hide menu actions`() {
        assertFailsWith<IllegalArgumentException> { ArcMenuGeometry.pageIndices(0) }
        assertFailsWith<IllegalArgumentException> { ArcMenuGeometry.pageIndices(6) }
        assertFailsWith<IllegalArgumentException> { ArcMenuGeometry.pageIndices(5, emptyList()) }
        assertFailsWith<IllegalArgumentException> { ArcMenuGeometry.pageIndices(5, listOf(5, 0)) }
    }

    private fun anchors(bounds: ArcMenuRect): List<Pair<Float, Float>> = listOf(
        bounds.left to bounds.top, bounds.right to bounds.top,
        bounds.left to bounds.bottom, bounds.right to bounds.bottom,
        bounds.left to (bounds.top + bounds.bottom) / 2f,
        bounds.right to (bounds.top + bounds.bottom) / 2f,
        (bounds.left + bounds.right) / 2f to (bounds.top + bounds.bottom) / 2f
    )

    private fun assertSafe(bounds: ArcMenuRect, layout: ArcMenuLayout) {
        assertEquals(layout.capacity, layout.actions.size)
        val rects = layout.actions + layout.navigation
        rects.forEach {
            assertTrue(it.left >= bounds.left - EPSILON && it.right <= bounds.right + EPSILON, "$it outside $bounds")
            assertTrue(it.top >= bounds.top - EPSILON && it.bottom <= bounds.bottom + EPSILON, "$it outside $bounds")
        }
        rects.forEachIndexed { index, first ->
            rects.drop(index + 1).forEach { second ->
                assertTrue(first.right + 4f <= second.left + EPSILON || second.right + 4f <= first.left + EPSILON ||
                    first.bottom + 4f <= second.top + EPSILON || second.bottom + 4f <= first.top + EPSILON,
                    "overlapping or insufficient gap: $first and $second")
            }
        }
    }

    companion object { private const val EPSILON = 0.001f }
}
