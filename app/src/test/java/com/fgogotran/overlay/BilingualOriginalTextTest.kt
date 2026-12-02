package com.fgogotran.overlay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BilingualOriginalTextTest {
    @Test fun `reported two-row Japanese has no merged rendering alternative`() {
        val source = "大気中の魔力密度が爆発的に上昇し、\n二つ目の高濃度魔力反応が出現！"
        val candidates = BilingualOriginalText.candidates(source, 2) { error("Two rows must not reflow") }
        assertEquals(listOf(source), candidates)
        assertEquals(2, candidates.single().lines().size)
    }

    @Test fun `source normalization preserves explicit rows and inline ruby`() {
        val source = "  星見台〈カルデア〉へ。\r\n\r\n  まだ、\tまだ……！  "
        assertEquals(listOf("星見台〈カルデア〉へ。\nまだ、 まだ……！"),
            BilingualOriginalText.candidates(source, 2) { error("Two rows must not reflow") })
    }

    @Test fun `single-row source stays one row and blank source has no candidate`() {
        assertEquals(listOf("はじめまして。"),
            BilingualOriginalText.candidates("はじめまして。", 2) { error("One row must not reflow") })
        assertTrue(BilingualOriginalText.candidates(" \r\n\t", 2) { error("Blank source must not reflow") }.isEmpty())
    }

    @Test fun `more than two OCR rows can still use the existing complete line planner`() {
        val source = listOf("大気中の魔力密度が", "爆発的に上昇し、", "二つ目の反応が出現！")
        var planningCalls = 0
        val candidates = BilingualOriginalText.candidates(source.joinToString("\n"), 2) { rows ->
            planningCalls++
            DialogueLinePlanner.plan(rows, 20f, { it.length.toFloat() })
        }
        assertEquals(1, planningCalls)
        assertTrue(candidates.isNotEmpty())
        candidates.forEach { candidate ->
            assertEquals(source.joinToString(""), candidate.filterNot(Char::isWhitespace))
            assertTrue(candidate.lines().size <= 2)
        }
    }
}
