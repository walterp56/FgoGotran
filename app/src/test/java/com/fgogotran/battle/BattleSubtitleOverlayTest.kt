package com.fgogotran.battle

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import android.view.WindowManager
import com.fgogotran.overlay.FgoTypefaceProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.lang.reflect.Proxy
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class BattleSubtitleOverlayTest {

    private val root: File by lazy {
        generateSequence(File(requireNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
    }

    private class Harness : AutoCloseable {
        var addedView: BattleSubtitleOverlay.BattleCaptionView? = null
        var layoutParams: WindowManager.LayoutParams? = null
        private val wm = Proxy.newProxyInstance(
            WindowManager::class.java.classLoader,
            arrayOf(WindowManager::class.java)
        ) { _, method, args ->
            when (method.name) {
                "addView", "updateViewLayout" -> {
                    val v = args!![0] as BattleSubtitleOverlay.BattleCaptionView
                    val lp = args[1] as WindowManager.LayoutParams
                    addedView = v
                    layoutParams = lp
                    v.layoutParams = lp
                    v.layout(0, 0, lp.width, lp.height)
                    null
                }
                "removeViewImmediate", "removeView" -> {
                    addedView = null
                    layoutParams = null
                    null
                }
                else -> null
            }
        } as WindowManager

        private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.WINDOW_SERVICE) wm else super.getSystemService(name)
        }

        val overlay = BattleSubtitleOverlay(context)

        override fun close() {
            overlay.destroy()
        }
    }

    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun `battle caption renders proportional soft vertical edge, wide side feathering, uniform white ink, and stays above OCR band`() = withFonts {
        Harness().use { h ->
            val lilith = "“那么，基列莱特。我们这下都痛快了吧。我可不会说什么互相厮杀。我会单方面把你宰了！”"
            assertTrue(h.overlay.show(lilith, "zh-Hans", 2340, 1080) {})
            advance(BattleSubtitleOverlay.FADE_IN_MS + 20L)

            val view = assertNotNull(h.addedView)
            val lp = assertNotNull(h.layoutParams)
            val subtitle = BattleLayout.map(BattleLayout.subtitle, 2340, 1080)

            // Strictly above the OCR band (never covers source text).
            assertTrue(lp.y + lp.height < subtitle.top, "Caption overlapped OCR band: ${lp.y + lp.height} >= ${subtitle.top}")
            // Balanced 2-line split at natural sentence boundary.
            assertEquals(2, view.plannedLines.size)
            assertEquals("“那么，基列莱特。我们这下都痛快了吧。", view.plannedLines[0])
            assertEquals(1f, view.alpha, 0.01f)

            val rendered = Bitmap.createBitmap(lp.width, lp.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(rendered))

                // Left & right edges fade smoothly over ~200 px; corners stay transparent.
                val leftEdgeAlpha = Color.alpha(rendered.getPixel(2, lp.height / 2))
                val leftMidFeatherAlpha = Color.alpha(rendered.getPixel(100, lp.height / 2))
                val rightEdgeAlpha = Color.alpha(rendered.getPixel(lp.width - 3, lp.height / 2))
                assertTrue(leftEdgeAlpha < 15, "Left edge not feathered: $leftEdgeAlpha")
                assertTrue(rightEdgeAlpha < 15, "Right edge not feathered: $rightEdgeAlpha")
                assertTrue(leftMidFeatherAlpha in 55..105, "Unexpected horizontal feather midpoint alpha=$leftMidFeatherAlpha")
                assertTrue(Color.alpha(rendered.getPixel(1, 1)) < 10, "Corner must stay near-transparent")

                // 2-line top & bottom edges have a tight ~8.6 px (~5%) soft fade matching native FGO.
                val midX = lp.width / 2
                val topOuterAlpha = Color.alpha(rendered.getPixel(midX, 0))
                val topMidFadeAlpha = Color.alpha(rendered.getPixel(midX, 4))
                val topCoreAlpha = Color.alpha(rendered.getPixel(midX, 11))
                val bottomOuterAlpha = Color.alpha(rendered.getPixel(midX, lp.height - 1))
                val bottomMidFadeAlpha = Color.alpha(rendered.getPixel(midX, lp.height - 5))
                val bottomCoreAlpha = Color.alpha(rendered.getPixel(midX, lp.height - 12))
                val midBgAlpha = Color.alpha(rendered.getPixel(midX, lp.height / 2))
                assertTrue(topOuterAlpha < 25, "2-line top outer edge should fade softly, got $topOuterAlpha")
                assertTrue(bottomOuterAlpha < 25, "2-line bottom outer edge should fade softly, got $bottomOuterAlpha")
                assertTrue(topMidFadeAlpha in 40..120, "2-line top mid-fade out of range: $topMidFadeAlpha")
                assertTrue(bottomMidFadeAlpha in 40..120, "2-line bottom mid-fade out of range: $bottomMidFadeAlpha")
                assertTrue(topCoreAlpha in 140..165, "2-line top inner core should reach ~60% scrim, got $topCoreAlpha")
                assertTrue(bottomCoreAlpha in 140..165, "2-line bottom inner core should reach ~60% scrim, got $bottomCoreAlpha")
                assertTrue(midBgAlpha in 140..165, "Unexpected center scrim alpha=$midBgAlpha")

                // Translated battle glyphs use uniform bright white ink top-to-bottom like native FGO.
                val topRowYs = mutableListOf<Pair<Int, Int>>()
                for (y in 0 until lp.height / 2) {
                    for (x in 0 until lp.width) {
                        val p = rendered.getPixel(x, y)
                        if (Color.alpha(p) < 250) continue
                        val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                        if (abs(r - g) <= 2 && abs(g - b) <= 2 && r >= 200) topRowYs += y to r
                    }
                }
                assertTrue(topRowYs.size > 100, "Missing rendered battle glyphs")
                val minY = topRowYs.minOf { it.first }
                val maxY = topRowYs.maxOf { it.first }
                val topMax = topRowYs.filter { it.first <= minY + 6 }.maxOf { it.second }
                val botMax = topRowYs.filter { it.first >= maxY - 6 }.maxOf { it.second }
                assertTrue(topMax >= 250, "Top ink too dim: $topMax")
                assertTrue(botMax >= 250, "Bottom ink should stay uniform white, got $botMax")
                assertTrue(abs(topMax - botMax) <= 5, "Battle ink should not dim in lower half: $topMax -> $botMax")
            } finally {
                rendered.recycle()
            }
        }
    }

    @Test
    fun `single-line battle caption keeps tighter ~4-5 px proportional vertical soft edge`() = withFonts {
        Harness().use { h ->
            assertTrue(h.overlay.show("「好喔御主，儘管拚命幫我疊滿增益吧！」", "zh-Hant", 2340, 1080) {})
            advance(BattleSubtitleOverlay.FADE_IN_MS + 20L)

            val view = assertNotNull(h.addedView)
            val lp = assertNotNull(h.layoutParams)
            assertEquals(1, view.plannedLines.size)

            val rendered = Bitmap.createBitmap(lp.width, lp.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(rendered))
                val midX = lp.width / 2
                val topOuter = Color.alpha(rendered.getPixel(midX, 0))
                val topAfterTightFade = Color.alpha(rendered.getPixel(midX, 6))
                val bottomOuter = Color.alpha(rendered.getPixel(midX, lp.height - 1))
                val bottomAfterTightFade = Color.alpha(rendered.getPixel(midX, lp.height - 7))
                assertTrue(topOuter < 35, "1-line top outer edge should fade softly, got $topOuter")
                assertTrue(bottomOuter < 35, "1-line bottom outer edge should fade softly, got $bottomOuter")
                assertTrue(topAfterTightFade in 140..165, "1-line top edge must stay tight (~4.8 px), got alpha=$topAfterTightFade at y=6")
                assertTrue(bottomAfterTightFade in 140..165, "1-line bottom edge must stay tight (~4.8 px), got alpha=$bottomAfterTightFade at y=${lp.height - 7}")
            } finally {
                rendered.recycle()
            }
        }
    }

    @Test
    fun `fade out hides smoothly, immediate hide clears at once, and replacement cancels pending fade out`() = withFonts {
        Harness().use { h ->
            assertTrue(h.overlay.show("寶具解放！", "zh-Hant", 1920, 1080) {})
            val view = assertNotNull(h.addedView)
            assertEquals(View.VISIBLE, view.visibility)
            advance(BattleSubtitleOverlay.FADE_IN_MS + 40L)
            assertEquals(1f, view.alpha, 0.01f)

            // Normal fade-out takes FADE_OUT_MS before hiding.
            h.overlay.hide(immediate = false)
            advance(BattleSubtitleOverlay.FADE_OUT_MS / 2)
            assertEquals(View.VISIBLE, view.visibility)
            assertTrue(view.alpha in 0.05f..0.95f, "Expected mid fade-out alpha, got ${view.alpha}")

            // Showing a new caption mid-fade-out cancels the hide and restores full opacity.
            assertTrue(h.overlay.show("下一句戰鬥台詞！", "zh-Hant", 1920, 1080) {})
            advance(BattleSubtitleOverlay.FADE_OUT_MS + 60L)
            assertEquals(View.VISIBLE, view.visibility)
            assertEquals(1f, view.alpha, 0.01f)

            // Uninterrupted normal fade-out finishes at GONE.
            h.overlay.hide(immediate = false)
            advance(BattleSubtitleOverlay.FADE_OUT_MS + 40L)
            assertEquals(View.GONE, view.visibility)

            // Immediate hide hides synchronously with zero lingering alpha.
            assertTrue(h.overlay.show("立刻隱藏測試", "zh-Hant", 1920, 1080) {})
            advance(BattleSubtitleOverlay.FADE_IN_MS + 40L)
            h.overlay.hide(immediate = true)
            assertEquals(View.GONE, view.visibility)
            assertEquals(0f, view.alpha, 0.001f)
        }
    }

    @Test
    fun `ellipsis battle caption renders crisp uniform white ink`() = withFonts {
        Harness().use { h ->
            assertTrue(h.overlay.show("……", "en", 1920, 1080) {})
            advance(BattleSubtitleOverlay.FADE_IN_MS + 20L)
            val view = assertNotNull(h.addedView)
            val lp = assertNotNull(h.layoutParams)
            val rendered = Bitmap.createBitmap(lp.width, lp.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(rendered))
                var brightWhite = 0
                for (y in 0 until lp.height) {
                    for (x in 0 until lp.width) {
                        val p = rendered.getPixel(x, y)
                        if (Color.alpha(p) >= 250 &&
                            Color.red(p) >= 250 &&
                            Color.green(p) >= 250 &&
                            Color.blue(p) >= 250
                        ) {
                            brightWhite++
                        }
                    }
                }
                assertTrue(brightWhite >= 20, "English battle ellipsis lost crisp white ink: $brightWhite")
            } finally {
                rendered.recycle()
            }
        }
    }

    private inline fun withFonts(block: () -> Unit) {
        val fields = listOf(
            "cachedSimplifiedTypeface" to "FgoStory.otf",
            "cachedTraditionalTypeface" to "FgoStory_td.otf",
            "cachedEnglishTypeface" to "FgoStory_en.ttf"
        ).map { (name, file) ->
            val field = FgoTypefaceProvider::class.java.getDeclaredField(name).apply { isAccessible = true }
            Triple(field, field.get(null), File(root, "app/src/main/assets/fonts/$file"))
        }
        try {
            fields.forEach { (field, _, file) -> field.set(null, Typeface.createFromFile(file)) }
            block()
        } finally {
            fields.forEach { (field, original, _) -> field.set(null, original) }
        }
    }
}
