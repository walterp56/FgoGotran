package com.fgogotran.storylibrary

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.junit.Test

/**
 * The gzip copy is an optional transport optimisation: it must expand to exactly the raw
 * database, and the raw download must always remain available.
 */
class StoryChapterGzipTest {

    @Test
    fun `gzip expands to the original database bytes`() = withTempDir { dir ->
        val raw = ByteArray(64 * 1024) { (it % 251).toByte() }
        val source = File(dir, "story.db.gz").apply { writeBytes(gzip(raw)) }
        val target = File(dir, "story.db")

        decompressGzip(source, target, raw.size.toLong())

        assertTrue(raw.contentEquals(target.readBytes()))
    }

    @Test
    fun `truncated gzip fails instead of installing a partial database`() = withTempDir { dir ->
        val raw = ByteArray(4096) { it.toByte() }
        val gz = gzip(raw)
        val source = File(dir, "story.db.gz").apply { writeBytes(gz.copyOf(gz.size - 4)) }

        assertFailsWith<Exception> {
            decompressGzip(source, File(dir, "story.db"), raw.size.toLong())
        }
    }

    @Test
    fun `payload larger than the declared size is rejected`() = withTempDir { dir ->
        val raw = ByteArray(4096) { it.toByte() }
        val source = File(dir, "story.db.gz").apply { writeBytes(gzip(raw)) }

        assertFailsWith<IllegalStateException> {
            decompressGzip(source, File(dir, "story.db"), 1024L)
        }
    }

    @Test
    fun `payload smaller than the declared size is rejected`() = withTempDir { dir ->
        val raw = ByteArray(1024) { it.toByte() }
        val source = File(dir, "story.db.gz").apply { writeBytes(gzip(raw)) }

        assertFailsWith<IllegalStateException> {
            decompressGzip(source, File(dir, "story.db"), 4096L)
        }
    }

    @Test
    fun `compressed source is tried before the raw file`() {
        val sources = chapter().downloadSources()

        assertEquals(2, sources.size)
        assertTrue(sources[0].gzip)
        assertEquals("https://cdn.example/story.db.gz", sources[0].url)
        assertEquals(40L, sources[0].expectedBytes)
        assertTrue(!sources[1].gzip)
        assertEquals("https://cdn.example/story.db", sources[1].url)
        assertEquals(100L, sources[1].expectedBytes)
    }

    @Test
    fun `missing compressed copy keeps the raw-only path`() {
        assertEquals(
            listOf(false),
            chapter(dbGzUrl = null).downloadSources().map { it.gzip }
        )
        assertEquals(
            listOf(false),
            chapter(dbGzSize = 0L).downloadSources().map { it.gzip }
        )
    }

    @Test
    fun `chapter without a raw url has no download source`() {
        assertTrue(chapter(dbUrl = null).downloadSources().isEmpty())
    }

    @Test
    fun `catalog reads the optional gzip fields and tolerates their absence`() {
        val json = Json { ignoreUnknownKeys = true }
        val withGzip = json.decodeFromString(
            StoryCatalogDocument.serializer(),
            """
            {"chapters":[{
              "chapterId":"main-501",
              "available":true,
              "dbUrl":"https://cdn.example/story.db","dbSha256":"${"0".repeat(64)}","dbSize":100,
              "dbGzUrl":"https://cdn.example/story.db.gz","dbGzSize":40,"dbGzSha256":"${"1".repeat(64)}"
            }]}
            """.trimIndent()
        ).chapters.single()
        assertEquals("https://cdn.example/story.db.gz", withGzip.dbGzUrl)
        assertEquals(40L, withGzip.dbGzSize)
        assertEquals("1".repeat(64), withGzip.dbGzSha256)

        val legacy = json.decodeFromString(
            StoryCatalogDocument.serializer(),
            """
            {"chapters":[{
              "chapterId":"main-500",
              "available":true,
              "dbUrl":"https://cdn.example/story.db","dbSha256":"${"0".repeat(64)}","dbSize":100
            }]}
            """.trimIndent()
        ).chapters.single()
        assertNull(legacy.dbGzUrl)
        assertEquals(0L, legacy.dbGzSize)
        assertEquals(listOf(false), legacy.downloadSources().map { it.gzip })
    }

    private fun chapter(
        dbUrl: String? = "https://cdn.example/story.db",
        dbSize: Long = 100L,
        dbGzUrl: String? = "https://cdn.example/story.db.gz",
        dbGzSize: Long = 40L
    ) = StoryCatalogChapter(
        chapterId = "main-501",
        titles = StoryChapterTitles(jp = "テスト"),
        available = true,
        dbUrl = dbUrl,
        dbSha256 = "0".repeat(64),
        dbSize = dbSize,
        dbGzUrl = dbGzUrl,
        dbGzSize = dbGzSize
    )

    private fun gzip(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private inline fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("story-gzip-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }
}
