package com.fgogotran.storylibrary

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.junit.Test

class StoryChapterCatalogDecodingTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `decodes unavailable chapter with null numeric fields as zero`() {
        val document = json.decodeFromString(
            StoryCatalogDocument.serializer(),
            """
            {
              "manifestVersion": 1,
              "schemaVersion": 1,
              "chapters": [
                {
                  "chapterId": "interlude-91205101",
                  "titles": { "jp": "杉谷善住坊", "cn": "杉谷善住坊", "tw": "杉谷善住坊", "en": "Sugitani" },
                  "category": "Interludes",
                  "latest": false,
                  "status": "finished",
                  "order": "2026-12-11",
                  "available": false,
                  "contentVersion": null,
                  "dbUrl": null,
                  "dbSha256": null,
                  "dbSize": null,
                  "dbGzUrl": null,
                  "dbGzSize": null,
                  "dbGzSha256": null,
                  "entryCount": null,
                  "coverage": null
                }
              ]
            }
            """.trimIndent()
        )

        val chapter = document.chapters.single()
        assertEquals("interlude-91205101", chapter.chapterId)
        assertFalse(chapter.available)
        assertNull(chapter.dbUrl)
        assertEquals(0L, chapter.dbSize)
        assertEquals(0L, chapter.dbGzSize)
        assertEquals(0, chapter.entryCount)
        assertFalse(StoryCatalogRules.isDownloadable(chapter))
    }

    @Test
    fun `preserves numeric values for available chapter`() {
        val document = json.decodeFromString(
            StoryCatalogDocument.serializer(),
            """
            {
              "chapters": [
                {
                  "chapterId": "chocolate-705200",
                  "available": true,
                  "contentVersion": "2026.12.15.1",
                  "dbUrl": "https://cdn.example/story.db",
                  "dbSha256": "${"a".repeat(64)}",
                  "dbSize": 286720,
                  "dbGzUrl": "https://cdn.example/story.db.gz",
                  "dbGzSize": 93823,
                  "dbGzSha256": "${"b".repeat(64)}",
                  "entryCount": 275
                }
              ]
            }
            """.trimIndent()
        )

        val chapter = document.chapters.single()
        assertTrue(chapter.available)
        assertEquals(286720L, chapter.dbSize)
        assertEquals(93823L, chapter.dbGzSize)
        assertEquals(275, chapter.entryCount)
        assertTrue(StoryCatalogRules.isDownloadable(chapter))
    }
}
