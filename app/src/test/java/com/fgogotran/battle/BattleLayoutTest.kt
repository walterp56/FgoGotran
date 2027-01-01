package com.fgogotran.battle

import com.fgogotran.overlay.FgoReferenceRect
import com.fgogotran.overlay.FgoViewportGeometry
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BattleLayoutTest {
    @Test fun `reference screen uses exact coordinates`() {
        assertEquals(FgoReferenceRect(0, 0, 1920, 1080), FgoViewportGeometry.viewport(1920, 1080))
        assertEquals(BattleLayout.subtitle, BattleLayout.map(BattleLayout.subtitle, 1920, 1080))
    }

    @Test fun `wide phones use centered reference with extended side artwork`() {
        assertEquals(FgoReferenceRect(210, 0, 2130, 1080), FgoViewportGeometry.viewport(2340, 1080))
        assertEquals(FgoReferenceRect(310, 688, 2030, 866), BattleLayout.map(BattleLayout.subtitle, 2340, 1080))
    }

    @Test fun `source recording crop matches observed subtitle position`() {
        val subtitle = BattleLayout.map(BattleLayout.subtitle, 1920, 888)
        assertEquals(FgoReferenceRect(253, 566, 1667, 712), subtitle)
        // The recording has 96-pixel top/bottom bars outside the actual game image.
        assertTrue(690 - 96 in subtitle.top..subtitle.bottom)
        assertTrue(785 - 96 in subtitle.top..subtitle.bottom)
        val viewport = FgoViewportGeometry.viewport(1920, 888)
        assertTrue(subtitle.left >= viewport.left && subtitle.right <= viewport.right)
        assertTrue(subtitle.top >= viewport.top && subtitle.bottom <= viewport.bottom)
    }

    @Test fun `narrower landscape displays letterbox the same canvas`() {
        assertEquals(FgoReferenceRect(0, 75, 1600, 975), FgoViewportGeometry.viewport(1600, 1050))
        val rect = BattleLayout.map(BattleLayout.subtitle, 1600, 1050)
        assertTrue(rect.top > 75 && rect.bottom < 975)
    }

    @Test fun `battle caption typography follows the centered FGO viewport`() {
        assertTextSize(46f, 1920, 1080)
        assertTextSize(46f * 2f / 3f, 1280, 720)
        assertTextSize(46f * 4f / 3f, 2560, 1440)
        assertTextSize(46f, 2340, 1080)
        assertTextSize(52f, 1920, 1080, english = true)
        assertTextSize(52f * 2f / 3f, 1280, 720, english = true)
        assertTextSize(52f, 2340, 1080, english = true)
    }

    @Test fun `battle caption reflows visual line breaks without changing punctuation`() {
        assertEquals(
            "「那麼，基列萊特。這樣我們彼此都痛快了吧。我才不會說什麼互相廝殺呢。因為是我單方面地把你殺掉啊！」",
            BattleSubtitleStyle.displayText(
                "「那麼，基列萊特。這樣我們彼此都痛快了吧。\n" +
                    "我才不會說什麼互相廝殺呢。因為是我單方面地把你\n殺掉啊！」",
                english = false
            )
        )
        assertEquals("Fate Grand Order", BattleSubtitleStyle.displayText(" Fate \r\n Grand Order ", english = true))
        assertEquals("第一句。第二句！", BattleSubtitleStyle.displayText("第一句。\n\n第二句！", english = false))
    }

    @Test fun `English battle captions keep spaces after punctuation at row breaks`() {
        assertEquals("right? I won't", BattleSubtitleStyle.displayText("right?\nI won't", english = true))
        assertEquals("Dr. Roman", BattleSubtitleStyle.displayText("Dr.\nRoman", english = true))
        assertEquals("“Wait!” Run!", BattleSubtitleStyle.displayText("“Wait!”\nRun!", english = true))
        assertEquals("Wait… what?", BattleSubtitleStyle.displayText("Wait…\nwhat?", english = true))
        assertEquals("問 Caster?Caster 回答", BattleSubtitleStyle.displayText("問 Caster?\nCaster 回答", english = false))
    }

    @Test fun `English reflow preserves tokens that break at punctuation`() {
        assertEquals("3.14", BattleSubtitleStyle.displayText("3.\n14", english = true))
        assertEquals("https://example.com", BattleSubtitleStyle.displayText("https://example.\ncom", english = true))
        assertEquals("anti-Army", BattleSubtitleStyle.displayText("anti-\nArmy", english = true))
        assertEquals("I'm ready.", BattleSubtitleStyle.displayText("I'\nm ready.", english = true))
    }

    @Test fun `battle caption width grows before wrapping at the safe maximum`() {
        assertEquals(423, BattleSubtitleStyle.captionWidthPx(400.1f, 11, 1720))
        assertEquals(1720, BattleSubtitleStyle.captionWidthPx(1900f, 12, 1720))
        assertEquals(1, BattleSubtitleStyle.captionWidthPx(0f, 0, 1720))
        assertEquals(0, BattleSubtitleStyle.captionWidthPx(400f, 12, 0))
    }

    @Test fun `battle line planner balances two lines at sentence punctuation instead of orphan stubs`() {
        val lilith = "「那么，基列莱特。这样一来彼此都痛快了吧。我可不会说什么互相厮杀喔。因为我会单方面把你宰了的嘛！」"
        val planned = BattleSubtitleStyle.planLines(
            text = lilith,
            maxWidthPx = 37f * 46f,
            english = false,
            measureText = { it.length * 46f }
        )
        assertEquals(
            listOf(
                "「那么，基列莱特。这样一来彼此都痛快了吧。",
                "我可不会说什么互相厮杀喔。因为我会单方面把你宰了的嘛！」"
            ),
            planned
        )
        assertTrue(BattleSubtitleStyle.hasHangingOpeningQuote(planned))
        assertTrue(
            BattleSubtitleStyle.hasHangingOpeningQuote(
                listOf("“那么，基列莱特。我们这下都痛快了吧。", "我可不会说什么互相厮杀。”")
            )
        )
        assertTrue(
            !BattleSubtitleStyle.hasHangingOpeningQuote(
                listOf("“Now then, Kyrielight.", "That settles things.”"),
                english = true
            )
        )
    }

    @Test fun `battle line planner ignores heavily unbalanced early punctuation and keeps English words intact`() {
        val earlyBang = "喂！前面那群敌人马上就要发动宝具了，大家快点做好防御准备吧！"
        val plannedCjk = BattleSubtitleStyle.planLines(
            text = earlyBang,
            maxWidthPx = 24f * 46f,
            english = false,
            measureText = { it.length * 46f }
        )
        assertEquals(2, plannedCjk.size)
        assertTrue(plannedCjk[0].length >= 10, "Should not split after tiny '喂！': $plannedCjk")

        val english = "Now then, Kyrielight. That settles things. I won't pretend this is a fair fight!"
        val plannedEn = BattleSubtitleStyle.planLines(
            text = english,
            maxWidthPx = 56f * 24f,
            english = true,
            measureText = { it.length * 24f }
        )
        assertEquals(2, plannedEn.size)
        assertEquals("Now then, Kyrielight. That settles things.", plannedEn[0])
        assertEquals("I won't pretend this is a fair fight!", plannedEn[1])
    }

    private fun assertTextSize(expected: Float, width: Int, height: Int, english: Boolean = false) {
        assertTrue(
            abs(BattleSubtitleStyle.textSizePx(width, height, english = english) - expected) < 0.01f,
            "Expected ${expected}px for ${width}x$height (en=$english)"
        )
    }
}
