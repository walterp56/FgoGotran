package com.fgogotran.overlay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BilingualChoiceGeometryTest {
    private val chinese = BilingualDialogueGeometry.Metrics(
        translation = BilingualDialogueGeometry.TextMetrics(41.88f, 3.88f, 46.28f),
        original = BilingualDialogueGeometry.TextMetrics(25.36f, 0f, 27.0f),
        rubyHeight = 20f, rubyGap = 3f, translationToOriginalGap = 4f, beforeRubyGap = 2f
    )
    private val english = BilingualDialogueGeometry.Metrics(
        translation = BilingualDialogueGeometry.TextMetrics(37.1f, 0f, 48.1f),
        original = BilingualDialogueGeometry.TextMetrics(25.36f, 0f, 27.0f),
        rubyHeight = 20.2f, rubyGap = 3f, translationToOriginalGap = 4f, beforeRubyGap = 2f
    )

    @Test fun `choice pair keeps fixed translation-to-original gap and full ruby headroom across languages`() {
        for (metrics in listOf(chinese, english)) {
            val layout = assertNotNull(BilingualChoiceGeometry.layout(352f, 468f, 4f, metrics))
            assertEquals(4f, layout.originalInkTop - layout.translationInkBottom, 0.001f)
            assertTrue(layout.translationInkTop - metrics.rubyGap - metrics.rubyHeight >= layout.minimumRubyTop - 0.001f)
            assertTrue(layout.originalInkBottom + 4f <= 468f)
        }
    }

    @Test fun `choice pair centres vertically when extra plate height exceeds ruby headroom`() {
        val compact = chinese.copy(rubyHeight = 8f)
        val layout = assertNotNull(BilingualChoiceGeometry.layout(352f, 468f, 4f, compact))
        val topMargin = layout.translationInkTop - 352f
        val bottomMargin = (468f - 4f) - layout.originalInkBottom
        assertEquals(topMargin, bottomMargin, 0.001f)
    }

    @Test fun `overflowing plate returns null so caller can shrink cleanly`() {
        assertNull(BilingualChoiceGeometry.layout(352f, 430f, 4f, english))
    }

    @Test fun `layout scales linearly across viewport scales`() {
        val base = assertNotNull(BilingualChoiceGeometry.layout(352f, 468f, 4f, english))
        for (scale in listOf(2f / 3f, 1.5f, 2f)) {
            val scaledMetrics = english.copy(
                translation = english.translation.copy(
                    baseline = english.translation.baseline * scale,
                    inkTop = english.translation.inkTop * scale,
                    inkBottom = english.translation.inkBottom * scale
                ),
                original = english.original.copy(
                    baseline = english.original.baseline * scale,
                    inkTop = english.original.inkTop * scale,
                    inkBottom = english.original.inkBottom * scale
                ),
                rubyHeight = english.rubyHeight * scale,
                rubyGap = english.rubyGap * scale,
                translationToOriginalGap = english.translationToOriginalGap * scale,
                beforeRubyGap = english.beforeRubyGap * scale
            )
            val scaled = assertNotNull(BilingualChoiceGeometry.layout(352f * scale, 468f * scale, 4f * scale, scaledMetrics))
            assertEquals(base.translationBaseline * scale, scaled.translationBaseline, 0.001f)
            assertEquals(base.originalBaseline * scale, scaled.originalBaseline, 0.001f)
            assertEquals(4f * scale, scaled.originalInkTop - scaled.translationInkBottom, 0.001f)
        }
    }
}
