package com.fgogotran.storylibrary

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryCatalogSearchTest {
    private val chapter = StoryCatalogChapter(
        chapterId = "main-501",
        titles = StoryChapterTitles(
            jp = "運命の三女神編 郷愁永巡刻盤 パスト・カルデア",
            cn = "命运三女神篇 乡愁永巡刻盘 过去·迦勒底",
            tw = "命運三女神篇 鄉愁永巡刻盤 過去·迦勒底",
            en = "The Three Fates: Past Chaldea"
        )
    )

    @Test
    fun `japanese title is searchable`() {
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "郷愁"))
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "三女神編"))
    }

    @Test
    fun `japanese search ignores separators and spaces`() {
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "パストカルデア"))
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "郷愁永巡刻盤パストカルデア"))
    }

    @Test
    fun `localised titles and chapter id still match`() {
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "乡愁永巡刻盘"))
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "鄉愁永巡刻盤"))
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "Three Fates"))
        assertTrue(StoryCatalogRules.matchesQuery(chapter, "main-501"))
        assertFalse(StoryCatalogRules.matchesQuery(chapter, "FGO"))
    }
}
