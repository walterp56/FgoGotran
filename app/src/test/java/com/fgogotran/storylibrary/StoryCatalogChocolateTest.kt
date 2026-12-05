package com.fgogotran.storylibrary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryCatalogChocolateTest {
    private val chocolate = StoryCatalogChapter(
        chapterId = "chocolate-101700",
        titles = StoryChapterTitles(
            jp = "宮本武蔵 — チョコレート",
            cn = "宫本武藏 — 巧克力",
            tw = "宮本武藏 — 巧克力",
            en = "Miyamoto Musashi — Chocolate"
        ),
        category = "Valentine"
    )

    @Test
    fun `chocolate id falls back to the valentine category`() {
        assertEquals(StoryChapterCategory.VALENTINE, StoryCatalogRules.categoryForId("chocolate-101700"))
        assertEquals(StoryChapterCategory.VALENTINE, StoryCatalogRules.category(chocolate))
    }

    @Test
    fun `servant name and localized chocolate titles are searchable`() {
        assertTrue(StoryCatalogRules.matchesQuery(chocolate, "宮本武蔵"))
        assertTrue(StoryCatalogRules.matchesQuery(chocolate, "宫本武藏"))
        assertTrue(StoryCatalogRules.matchesQuery(chocolate, "Miyamoto Musashi"))
        assertTrue(StoryCatalogRules.matchesQuery(chocolate, "chocolate-101700"))
    }
}
