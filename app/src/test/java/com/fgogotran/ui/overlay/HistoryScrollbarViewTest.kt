package com.fgogotran.ui.overlay

import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.fgogotran.translation.SessionTranslationEntry
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HistoryScrollbarViewTest {
    private val context = RuntimeEnvironment.getApplication()
    private val config = HistoryUiConfiguration(densityDpi = 480, fontScale = 1f, locales = "zh-Hans")
    private val sizing = HistoryContentSizing.forScreen(2340, 1080)

    @BeforeTest
    fun setUp() {
        HistoryRowHeightCache.clear()
    }

    @AfterTest
    fun tearDown() {
        HistoryRowHeightCache.clear()
    }

    private class Harness(
        val root: FrameLayout,
        val list: RecyclerView,
        val manager: LinearLayoutManager,
        val adapter: HistoryRowsAdapter,
        val scrollbar: HistoryScrollbarView,
        var userScrollCount: Int = 0
    ) {
        fun layoutAll(width: Int = 1920, height: Int = 1080) {
            val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            root.measure(wSpec, hSpec)
            root.layout(0, 0, width, height)
        }
    }

    private fun createHarness(entries: List<SessionTranslationEntry>): Harness {
        val adapter = HistoryRowsAdapter()
        val manager = LinearLayoutManager(context)
        val list = RecyclerView(context).apply {
            layoutManager = manager
            this.adapter = adapter
            itemAnimator = null
            isVerticalScrollBarEnabled = false
            setPadding(
                sizing.spacingPx(20),
                sizing.spacingPx(14),
                sizing.spacingPx(28),
                sizing.spacingPx(14)
            )
        }
        val scrollbar = HistoryScrollbarView(context)
        val root = FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(-1, -1))
            addView(scrollbar, FrameLayout.LayoutParams(84, -1))
        }
        val harness = Harness(root, list, manager, adapter, scrollbar)
        scrollbar.attach(list) { harness.userScrollCount++ }
        adapter.submitList(entries.map { HistoryRow(it, config, sizing) })
        harness.layoutAll()
        return harness
    }

    private fun mixedEntries(count: Int): List<SessionTranslationEntry> {
        return List(count) { i ->
            when (i % 5) {
                0 -> SessionTranslationEntry(
                    dialogueText = "短旁白 $i。",
                    sourceKey = "s$i",
                    historyId = i + 1L
                )
                1 -> SessionTranslationEntry(
                    speakerName = "玛修",
                    dialogueText = "前辈，这里的灵子观测读数正在急剧上升，请做好战斗准备！\n我们必须立刻确认特异点的核心位置。",
                    originalDialogueText = "先輩、こちらの霊子観測値が急上昇しています！\nすぐに特異点の中心を確認しましょう。",
                    sourceKey = "s$i",
                    historyId = i + 1L
                )
                2 -> SessionTranslationEntry(
                    choices = listOf("交给我吧！", "先撤退重整队形。"),
                    originalChoices = listOf("任せて！", "一度体制を立て直そう。"),
                    sourceKey = "s$i",
                    historyId = i + 1L
                )
                3 -> SessionTranslationEntry(
                    speakerName = "达·芬奇",
                    dialogueText = "仔细听好了，迦勒底的观测系统捕捉到了非常罕见的魔力波动。".repeat(6),
                    sourceKey = "s$i",
                    historyId = i + 1L
                )
                else -> SessionTranslationEntry(
                    dialogueText = "简短一行 $i",
                    sourceKey = "s$i",
                    historyId = i + 1L
                )
            }
        }
    }

    @Test
    fun `scratch measurement matches laid out RecyclerView row heights exactly`() {
        val entries = mixedEntries(10)
        val harness = createHarness(entries)
        val contentWidth = harness.list.width - harness.list.paddingLeft - harness.list.paddingRight
        val scratch = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        val rows = harness.adapter.currentList
        for (i in 0 until harness.list.childCount) {
            val child = harness.list.getChildAt(i)
            val position = harness.list.getChildAdapterPosition(child)
            val measured = measureHistoryRowHeightPx(scratch, rows[position], contentWidth)
            assertEquals(
                harness.manager.getDecoratedMeasuredHeight(child),
                measured,
                "Row $position height mismatch"
            )
        }
    }

    @Test
    fun `sliding across the same heterogeneous log never changes thumb height`() {
        val entries = mixedEntries(35)
        val harness = createHarness(entries)
        assertFalse(harness.scrollbar.isClickable)

        val initialThumb = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(0f, initialThumb.fraction, 0.001f)

        val observedHeights = mutableListOf(initialThumb.height)
        val observedFractions = mutableListOf(initialThumb.fraction)

        for (pos in listOf(3, 8, 14, 20, 27, entries.lastIndex)) {
            harness.manager.scrollToPositionWithOffset(pos, 0)
            harness.layoutAll()
            val thumb = assertNotNull(harness.scrollbar.currentThumbLayout())
            observedHeights.add(thumb.height)
            observedFractions.add(thumb.fraction)
        }
        // Scroll all the way back to top as well.
        harness.manager.scrollToPositionWithOffset(0, 0)
        harness.layoutAll()
        val backAtTop = assertNotNull(harness.scrollbar.currentThumbLayout())
        observedHeights.add(backAtTop.height)

        for (h in observedHeights) {
            assertEquals(initialThumb.height, h, 0.0001f)
        }
        assertTrue(observedFractions.zipWithNext().all { (a, b) -> b >= a })
        assertEquals(0f, backAtTop.fraction, 0.001f)
    }

    @Test
    fun `thumb length shortens with more log entries and hides when log fits on one screen`() {
        val fitsOneScreen = createHarness(mixedEntries(2))
        assertNull(fitsOneScreen.scrollbar.currentThumbLayout())
        val downOnHidden = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 40f, 300f, 0)
        assertFalse(fitsOneScreen.scrollbar.onTouchEvent(downOnHidden))
        downOnHidden.recycle()

        val shortScrollable = createHarness(mixedEntries(8))
        val longScrollable = createHarness(mixedEntries(35))
        val shortThumb = assertNotNull(shortScrollable.scrollbar.currentThumbLayout())
        val longThumb = assertNotNull(longScrollable.scrollbar.currentThumbLayout())
        assertTrue(shortThumb.height > longThumb.height)
    }

    @Test
    fun `dragging scrollbar scrubs smoothly without changing thumb height and marks user scroll`() {
        val entries = mixedEntries(30)
        val harness = createHarness(entries)
        val startThumb = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(0, harness.userScrollCount)

        // Grab inside thumb near top: should not jump, should mark user scroll.
        val downInsideY = startThumb.top + startThumb.height * 0.25f
        val downEvent = MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_DOWN, 40f, downInsideY, 0)
        assertTrue(harness.scrollbar.onTouchEvent(downEvent))
        downEvent.recycle()
        assertTrue(harness.scrollbar.isDragging)
        assertEquals(1, harness.userScrollCount)
        harness.layoutAll()
        val afterDown = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(startThumb.top, afterDown.top, 1f)
        assertEquals(startThumb.height, afterDown.height, 0.0001f)

        // Drag halfway down the track.
        val midMoveY = downInsideY + startThumb.travel * 0.5f
        val moveMid = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_MOVE, 40f, midMoveY, 0)
        assertTrue(harness.scrollbar.onTouchEvent(moveMid))
        moveMid.recycle()
        harness.layoutAll()
        val midThumb = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(startThumb.height, midThumb.height, 0.0001f)
        assertTrue(abs(midThumb.fraction - 0.5f) < 0.02f, "Expected ~0.5, got ${midThumb.fraction}")

        // Drag to bottom.
        val bottomMoveY = downInsideY + startThumb.travel + 100f
        val moveBottom = MotionEvent.obtain(0L, 30L, MotionEvent.ACTION_MOVE, 40f, bottomMoveY, 0)
        assertTrue(harness.scrollbar.onTouchEvent(moveBottom))
        moveBottom.recycle()
        harness.layoutAll()
        val bottomThumb = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(startThumb.height, bottomThumb.height, 0.0001f)
        assertEquals(1f, bottomThumb.fraction, 0.01f)

        // Release.
        val upEvent = MotionEvent.obtain(0L, 40L, MotionEvent.ACTION_UP, 40f, bottomMoveY, 0)
        assertTrue(harness.scrollbar.onTouchEvent(upEvent))
        upEvent.recycle()
        assertFalse(harness.scrollbar.isDragging)
    }

    @Test
    fun `tapping track outside thumb jumps cleanly and oversized entries keep thumb height constant`() {
        val entries = mixedEntries(20) + SessionTranslationEntry(
            speakerName = "福尔摩斯",
            dialogueText = "这是一段远超单屏高度的推理长文，用来验证超长条目与普通条目混排时滑块长度完全稳定。".repeat(30),
            sourceKey = "oversized",
            historyId = 999L
        )
        val harness = createHarness(entries)
        val atTop = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(0f, atTop.fraction, 0.001f)

        // Tap near the bottom of the track (well outside the thumb at top).
        val tapBottomY = harness.scrollbar.height - 40f
        val down = MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_DOWN, 40f, tapBottomY, 0)
        assertTrue(harness.scrollbar.onTouchEvent(down))
        down.recycle()
        val up = MotionEvent.obtain(0L, 20L, MotionEvent.ACTION_UP, 40f, tapBottomY, 0)
        assertTrue(harness.scrollbar.onTouchEvent(up))
        up.recycle()
        harness.layoutAll()

        val atBottom = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(atTop.height, atBottom.height, 0.0001f)
        assertTrue(atBottom.fraction > 0.85f, "Expected jump near bottom, got ${atBottom.fraction}")

        // Scroll partway into the oversized entry and confirm thumb height is still identical.
        harness.manager.scrollToPositionWithOffset(entries.lastIndex, -400)
        harness.layoutAll()
        val midOversized = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertEquals(atTop.height, midOversized.height, 0.0001f)

        // Appending more entries to the same live list shortens the thumb proportionally.
        val expanded = entries + mixedEntries(25).mapIndexed { idx, e -> e.copy(historyId = 2000L + idx) }
        var committed = false
        harness.adapter.submitList(expanded.map { HistoryRow(it, config, sizing) }) {
            committed = true
        }
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!committed && System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(committed, "Expected ListAdapter commit callback")
        harness.layoutAll()
        val afterAppend = assertNotNull(harness.scrollbar.currentThumbLayout())
        assertTrue(
            afterAppend.height < atTop.height,
            "Expected thumb to shorten after append: before=${atTop.height}, after=${afterAppend.height}"
        )
    }
}
