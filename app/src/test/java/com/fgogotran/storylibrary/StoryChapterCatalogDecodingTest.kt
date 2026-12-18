package com.fgogotran.storylibrary

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Test

class StoryChapterCatalogDecodingTest {
    private val json = Json { ignoreUnknownKeys = true }

    // The previous decoder knew the status but had no field for translatedThrough.
    @Serializable
    private data class LegacyChapter(val chapterId: String, val status: String, val contentVersion: String)

    private val staged = """
        {
          "chapterId":"event-80646", "status":"progressing", "contentVersion":"2026.12.18.1",
          "translatedThrough":{"jp":"第二節","cn":"第二节","tw":"第二節","en":"Section 2"}
        }
    """.trimIndent()

    @Test
    fun `daily release uses the translated section and legacy readers keep progressing`() {
        val document = json.decodeFromString(
            StoryCatalogDocument.serializer(), """{"schemaVersion":1,"chapters":[$staged]}"""
        )
        assertEquals(StoryCatalogRules.SUPPORTED_SCHEMA_VERSION, document.schemaVersion)
        val chapter = document.chapters.single()
        val progress = chapter.progress()
        assertEquals(StoryTranslationStatus.Through("第二節"), progress.display("zh-Hant"))
        assertEquals(StoryTranslationStatus.Through("第二节"), progress.display("zh-Hans"))
        assertEquals(StoryTranslationStatus.Through("Section 2"), progress.display("en"))
        val legacy = json.decodeFromString(LegacyChapter.serializer(), staged)
        assertEquals(LegacyChapter("event-80646", "progressing", "2026.12.18.1"), legacy)
        assertEquals(StoryTranslationStatus.Finished, progress.copy(status = "finished").display("en"))
    }

    @Test
    fun `old catalog or missing locale makes no claim about a section`() {
        val legacy = json.decodeFromString(StoryCatalogChapter.serializer(), """{"status":"progressing"}""")
        assertEquals(StoryTranslationStatus.Translating, legacy.progress().display("zh-Hant"))
        val incomplete = StoryPackProgress("1", "progressing", StoryChapterTitles(tw = "第一節", en = " "))
        assertEquals(StoryTranslationStatus.Translating, incomplete.display("en"))
        assertEquals(StoryTranslationStatus.Translating, incomplete.copy(contentVersion = "").display("zh-Hant"))
    }

    @Test
    fun `current device progress cannot advance on a catalog refresh`() {
        val latest = json.decodeFromString(StoryCatalogChapter.serializer(), staged)
        val old = StoryPackProgress("2026.12.17.1", "progressing", StoryChapterTitles(tw = "第一節"))
        assertEquals(old, StoryCatalogRules.activeProgress(latest, old.contentVersion, old))
        assertNull(StoryCatalogRules.activeProgress(latest, old.contentVersion, null))
        assertNull(StoryCatalogRules.activeProgress(latest, old.contentVersion, latest.progress()))
        assertEquals(latest.progress(), StoryCatalogRules.activeProgress(latest, "2026.12.18.1", old))
        assertEquals(old, StoryCatalogRules.activeProgress(latest.copy(status = "finished"), old.contentVersion, old))
        assertEquals(old, StoryCatalogRules.activeProgress(
            latest.copy(contentVersion = old.contentVersion, translatedThrough = null), old.contentVersion, old
        ))
    }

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
