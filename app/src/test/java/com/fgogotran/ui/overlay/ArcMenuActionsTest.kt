package com.fgogotran.ui.overlay

import com.fgogotran.translation.TranslationMode
import com.fgogotran.ui.overlay.ArcMenuAction.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ArcMenuActionsTest {
    @Test fun `only the story shortcut changes on a normal first page`() {
        for ((mode, shortcut) in listOf(
            TranslationMode.MANUAL to MANUAL,
            TranslationMode.SEMI_AUTO to SEMI,
            TranslationMode.AUTO to AUTO
        )) {
            val pages = ArcMenuAction.pages(5, mode, true)
            assertEquals(listOf(LOG, CROP, shortcut, BATTLE, SUMMON), pages.first())
            assertEquals((listOf(MANUAL, SEMI, AUTO) - shortcut) + LIVE + STOP, pages.last())
            assertEquals(mode, pages.first()[2].storyMode)
            assertEquals(2, pages.size)
        }
    }

    @Test fun `a short viewport moves tools before moving the story return or subtitles`() {
        for (capacity in 1..5) for (mode in TranslationMode.entries) {
            val pages = ArcMenuAction.pages(capacity, mode, true)
            assertEquals(ArcMenuAction.entries.toSet(), pages.flatten().toSet())
            assertEquals(ArcMenuAction.entries.size, pages.flatten().size)
            assertTrue(pages.all { it.size in 1..capacity })
            assertEquals(listOf(mode), pages.first().mapNotNull { it.storyMode })
            assertTrue(pages.first().containsAll(listOf(BATTLE, SUMMON).take(capacity - 1)))
            if (capacity >= 3) {
                assertEquals(TranslationMode.entries - mode, pages[1].mapNotNull { it.storyMode })
            }
            assertEquals(STOP, pages.last().last())
        }
    }

    @Test fun `non JP never offers unsupported OCR actions`() {
        for (capacity in 1..5) for (mode in TranslationMode.entries) {
            val pages = ArcMenuAction.pages(capacity, mode, false)
            assertEquals(mode, pages.first().first().storyMode)
            assertEquals(setOf(MANUAL, SEMI, AUTO, LIVE, STOP), pages.flatten().toSet())
            assertEquals(5, pages.flatten().size)
            assertTrue(pages.all { it.size in 1..capacity })
        }
    }
}
