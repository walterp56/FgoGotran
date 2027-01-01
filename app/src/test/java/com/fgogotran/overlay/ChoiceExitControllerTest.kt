package com.fgogotran.overlay

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChoiceExitControllerTest {
    @Test fun `covers lead text opacity to block bright Japanese glyphs while fading out cleanly`() {
        for ((selected, start, end) in listOf(Triple(false, 140L, 640L), Triple(true, 740L, 1_340L))) {
            var previousText = 255
            var previousCover = 255
            for (time in 0L..end) {
                val text = ChoiceExitController.alpha(selected, time)
                val cover = ChoiceExitController.backgroundAlpha(selected, time)
                val extra = ChoiceExitController.additionalBackgroundAlpha(selected, time)
                assertTrue(text in 0..255 && cover in text..255 && extra in 0..255)
                assertTrue(text <= previousText && cover <= previousCover)
                val composedCover = text + extra * (255 - text) / 255
                assertTrue(kotlin.math.abs(cover - composedCover) <= 1, "cover composition at $selected/$time")
                if (time <= start) assertEquals(0, extra)
                previousText = text; previousCover = cover
            }
            assertEquals(0, ChoiceExitController.backgroundAlpha(selected, end))
            assertEquals(0, ChoiceExitController.additionalBackgroundAlpha(selected, end))
        }
        // Early fade stays fully opaque while underlying Japanese glyphs are still bright (>50%).
        assertEquals(255, ChoiceExitController.backgroundAlpha(false, 265))
        assertEquals(255, ChoiceExitController.backgroundAlpha(true, 890))
        // By half-fade (text alpha 63), cover is smoothly translucent at ~50% (126).
        assertTrue(ChoiceExitController.backgroundAlpha(false, 390) in 120..127)
        assertTrue(ChoiceExitController.backgroundAlpha(true, 1_040) in 120..127)
        for ((selected, end) in listOf(false to 640L, true to 1_340L)) {
            assertEquals(255, ChoiceExitController.backgroundAlpha(selected, Long.MIN_VALUE))
            assertTrue(ChoiceExitController.backgroundAlpha(selected, end - 100L) < 24)
            assertEquals(0, ChoiceExitController.backgroundAlpha(selected, end - 20L))
            assertEquals(0, ChoiceExitController.backgroundAlpha(selected, Long.MAX_VALUE))
            assertEquals(0, ChoiceExitController.alpha(selected, end - 20L))
            assertEquals(0, ChoiceExitController.additionalBackgroundAlpha(selected, end - 20L),
                "no empty cover once translated text has disappeared")
        }
    }

    @Test fun `selection echo aligns with unselected fade start and follows native FGO 250ms curve`() {
        assertEquals(ChoiceExitController.UNSELECTED_HOLD_MS, ChoiceExitController.SELECTION_START_MS)
        assertEquals(250L, ChoiceExitController.SELECTION_EFFECT_MS)
        assertEquals(390L, ChoiceExitController.SELECTION_END_MS)
        for (time in listOf(Long.MIN_VALUE, -1L, 0L, 60L, 140L)) {
            assertEquals(0, ChoiceExitController.selectionAlpha(time), "silent before FGO reacts at $time")
            assertEquals(1f, ChoiceExitController.selectionScale(time), "unscaled before FGO reacts at $time")
        }
        for (time in listOf(141L, 173L, 207L, 230L)) {
            assertEquals(255, ChoiceExitController.selectionAlpha(time), "bright hold at $time")
        }
        // Native FGO measured alpha after bright hold (~70% at +133ms, ~50% at +167ms, ~11% at +233ms).
        assertTrue(ChoiceExitController.selectionAlpha(273) in 175..200)
        assertTrue(ChoiceExitController.selectionAlpha(307) in 120..145)
        assertTrue(ChoiceExitController.selectionAlpha(373) in 20..40)
        assertEquals(0, ChoiceExitController.selectionAlpha(390))
        assertEquals(0, ChoiceExitController.selectionAlpha(Long.MAX_VALUE))

        // Native FGO measured scale (~1.20x at +33ms, ~1.47x at +100ms, 2.0x at +250ms).
        assertTrue(ChoiceExitController.selectionScale(173) in 1.16f..1.23f)
        assertTrue(ChoiceExitController.selectionScale(240) in 1.44f..1.52f)
        assertEquals(2f, ChoiceExitController.selectionScale(390))
        assertEquals(2f, ChoiceExitController.selectionScale(Long.MAX_VALUE))
        assertEquals(1_340L, ChoiceExitController.DURATION_MS)
    }

    @Test fun `a single selected row sleeps until FGO reacts then runs echo and sleeps until fade`() {
        for (multiple in listOf(false, true)) {
            assertEquals(140L, ChoiceExitController.nextUpdateDelayMs(0L, multiple, true))
            assertEquals(80L, ChoiceExitController.nextUpdateDelayMs(60L, multiple, true))
            for (time in listOf(140L, 173L, 240L, 389L)) {
                assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(time, multiple, true))
            }
            assertEquals(100L, ChoiceExitController.nextUpdateDelayMs(640L, multiple, true))
            assertEquals(null, ChoiceExitController.nextUpdateDelayMs(1_340L, multiple, true))
        }
        assertEquals(350L, ChoiceExitController.nextUpdateDelayMs(390L, false, true))
        assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(390L, true, true))
        assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(440L, true, true))
        assertEquals(300L, ChoiceExitController.nextUpdateDelayMs(440L, false, true))
        // With an active tap diamond burst, frames stay continuous from 0ms until DURATION_MS (360ms).
        for (time in listOf(0L, 60L, 139L, 200L, 359L)) {
            assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(time, false, true, hasTapEffect = true))
        }
        assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(360L, false, true, hasTapEffect = true))
        assertEquals(350L, ChoiceExitController.nextUpdateDelayMs(390L, false, true, hasTapEffect = true))
    }

    @Test fun `video calibrated fades lose opacity faster first and retire unselected rows first`() {
        for ((time, selected, unselected) in listOf(
            Triple(0L, 255, 255), Triple(140L, 255, 255), Triple(265L, 255, 143),
            Triple(390L, 255, 63), Triple(515L, 255, 15), Triple(640L, 255, 0),
            Triple(740L, 255, 0), Triple(890L, 143, 0), Triple(1_040L, 63, 0),
            Triple(1_190L, 15, 0), Triple(1_340L, 0, 0), Triple(2_000L, 0, 0)
        )) {
            assertEquals(selected, ChoiceExitController.alpha(true, time), "selected at $time")
            assertEquals(unselected, ChoiceExitController.alpha(false, time), "unselected at $time")
        }
    }

    @Test fun `hold intervals do not request continuous display frames`() {
        assertEquals(140L, ChoiceExitController.nextUpdateDelayMs(0, true))
        assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(290, true))
        assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(440, true))
        assertEquals(100L, ChoiceExitController.nextUpdateDelayMs(640, true))
        assertEquals(0L, ChoiceExitController.nextUpdateDelayMs(1_040, true))
        assertEquals(null, ChoiceExitController.nextUpdateDelayMs(1_340, true))
        assertEquals(740L, ChoiceExitController.nextUpdateDelayMs(0, false))
    }

    @Test fun `late gesture callbacks or slow frames catch up rather than extending the exit`() {
        assertEquals(60L, ChoiceExitController.nextUpdateDelayMs(80, true))
        assertEquals(15, ChoiceExitController.alpha(true, 1_190))
        assertEquals(0, ChoiceExitController.alpha(true, Long.MAX_VALUE))
        assertEquals(255, ChoiceExitController.alpha(true, -100))
        assertEquals(255, ChoiceExitController.alpha(true, Long.MIN_VALUE))
    }
}
