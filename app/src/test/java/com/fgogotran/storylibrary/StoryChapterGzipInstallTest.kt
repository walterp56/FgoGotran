package com.fgogotran.storylibrary

import android.database.sqlite.SQLiteDatabase
import com.fgogotran.data.SettingsRepository
import com.fgogotran.terminology.LocalGlossaryDao
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * End-to-end contract for the compressed chapter download: the gzip copy is preferred, and
 * anything wrong with it falls back to the raw file that shipped before gzip existed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class StoryChapterGzipInstallTest {

    private lateinit var settings: SettingsRepository
    private lateinit var storage: StoryChapterStorage
    private lateinit var repository: StoryChapterRepository
    private lateinit var server: TestHttpServer
    private lateinit var rawDatabase: ByteArray
    private var gzPayload: ByteArray? = null
    private var gzSize = 0L
    private var rawFailure = false
    private val requests = CopyOnWriteArrayList<String>()

    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() = runBlocking {
        settings = SettingsRepository(app, emptyGlossaryDao())
        storage = StoryChapterStorage(app)
        repository = StoryChapterRepository(settings, storage)
        settings.clearStoryChapter()
        storage.deleteDownloads(CHAPTER)
        File(app.filesDir, "story_chapters").mkdirs()

        rawDatabase = buildDatabase(File(app.cacheDir, "gzip-fixture.db"))
        gzPayload = gzip(rawDatabase)
        gzSize = gzPayload!!.size.toLong()
        rawFailure = false
        requests.clear()

        server = TestHttpServer { path ->
            requests.add(path)
            when (path) {
                "/story.db.gz" -> gzPayload?.let { TestResponse(200, it) } ?: TestResponse(404, null)
                "/story.db" -> if (rawFailure) TestResponse(500, null) else TestResponse(200, rawDatabase)
                else -> TestResponse(404, null)
            }
        }
    }

    @After
    fun tearDown() = runBlocking {
        server.close()
        storage.deleteChapter(CHAPTER)
        storage.deleteDownloads(CHAPTER)
        settings.clearStoryChapter()
    }

    @Test
    fun `compressed download is used and staging files are removed`() = runBlocking {
        repository.downloadAndApply(chapter())

        assertEquals(StoryInstallPhase.DONE, repository.installState.value.phase)
        assertEquals(CHAPTER, settings.storyChapterId.first())
        assertTrue(storage.chapterFile(CHAPTER).readBytes().contentEquals(rawDatabase))
        assertFalse(storage.downloadFile(CHAPTER).exists())
        assertFalse(storage.downloadGzFile(CHAPTER).exists())
        assertEquals(listOf("/story.db.gz"), requests)
    }

    @Test
    fun `a legacy catalog entry without gzip downloads the raw database only`() = runBlocking {
        repository.downloadAndApply(chapter().copy(dbGzUrl = null, dbGzSize = 0L))

        assertEquals(StoryInstallPhase.DONE, repository.installState.value.phase)
        assertEquals(CHAPTER, settings.storyChapterId.first())
        assertTrue(storage.chapterFile(CHAPTER).readBytes().contentEquals(rawDatabase))
        assertEquals(listOf("/story.db"), requests)
    }

    @Test
    fun `a missing compressed copy falls back to the raw database`() = runBlocking {
        gzPayload = null

        repository.downloadAndApply(chapter())

        assertEquals(StoryInstallPhase.DONE, repository.installState.value.phase)
        assertEquals(CHAPTER, settings.storyChapterId.first())
        assertTrue(storage.chapterFile(CHAPTER).readBytes().contentEquals(rawDatabase))
        assertEquals(listOf("/story.db.gz", "/story.db"), requests)
    }

    @Test
    fun `a corrupt compressed copy falls back to the raw database`() = runBlocking {
        gzPayload = ByteArray(256) { (it * 7).toByte() }

        repository.downloadAndApply(chapter())

        assertEquals(StoryInstallPhase.DONE, repository.installState.value.phase)
        assertEquals(CHAPTER, settings.storyChapterId.first())
        assertTrue(storage.chapterFile(CHAPTER).readBytes().contentEquals(rawDatabase))
        assertEquals(listOf("/story.db.gz", "/story.db"), requests)
    }

    @Test
    fun `both sources failing reports a failure and activates nothing`() = runBlocking {
        gzPayload = null
        rawFailure = true

        repository.downloadAndApply(chapter())

        assertEquals(StoryInstallPhase.FAILED, repository.installState.value.phase)
        assertEquals("", settings.storyChapterId.first())
        assertFalse(storage.chapterFile(CHAPTER).exists())
        assertFalse(storage.downloadFile(CHAPTER).exists())
        assertFalse(storage.downloadGzFile(CHAPTER).exists())
    }

    @Test
    fun `only a verified update advances progress`() = runBlocking {
        val first = chapter().copy(status = "progressing", translatedThrough = StoryChapterTitles(tw = "第一節"))
        repository.downloadAndApply(first)
        assertEquals(repository.installState.value.error, StoryInstallPhase.DONE, repository.installState.value.phase)
        assertEquals(first.progress(), storage.readProgress(CHAPTER))
        val second = first.copy(contentVersion = "day-2", translatedThrough = StoryChapterTitles(tw = "第二節"))
        val reopened = StoryChapterRepository(settings, StoryChapterStorage(app))
        reopened.applyInstalled(second)
        assertEquals(reopened.installState.value.error, StoryInstallPhase.DONE, reopened.installState.value.phase)
        assertEquals(first.progress(), reopened.installedChapters(emptyList(), CHAPTER)[CHAPTER])
        assertEquals(first.progress(), reopened.installedChapters(listOf(second), "")[CHAPTER])
        assertEquals(first.contentVersion, reopened.activeVersion())

        // Even a verified hash cannot attach day 2 metadata to a DB stamped day 1.
        reopened.downloadAndApply(second)
        assertEquals(StoryInstallPhase.FAILED, reopened.installState.value.phase)
        assertEquals(first.progress(), storage.readProgress(CHAPTER))
        assertEquals(first.contentVersion, reopened.activeVersion())

        rawDatabase = buildDatabase(File(app.cacheDir, "updated.db"), "day-2")
        reopened.downloadAndApply(second.copy(
            dbGzUrl = null, dbSha256 = rawDatabase.sha256(), dbSize = rawDatabase.size.toLong()
        ))
        assertEquals(StoryInstallPhase.DONE, reopened.installState.value.phase)
        assertEquals(second.contentVersion, reopened.activeVersion())
        assertEquals(second.progress(), storage.readProgress(CHAPTER))
        reopened.removeChapter(CHAPTER)
        assertEquals(null, storage.readProgress(CHAPTER))
        assertFalse(storage.hasChapter(CHAPTER))
    }

    private fun chapter(): StoryCatalogChapter = StoryCatalogChapter(
        chapterId = CHAPTER,
        titles = StoryChapterTitles(jp = "テスト"),
        category = "Main Story",
        available = true,
        contentVersion = "gzip-test",
        dbUrl = "http://127.0.0.1:${server.port}/story.db",
        dbSha256 = rawDatabase.sha256(),
        dbSize = rawDatabase.size.toLong(),
        dbGzUrl = "http://127.0.0.1:${server.port}/story.db.gz",
        dbGzSize = gzSize,
        entryCount = 1
    )

    private fun buildDatabase(file: File, version: String = "gzip-test"): ByteArray {
        file.parentFile?.mkdirs()
        file.delete()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            db.execSQL("PRAGMA user_version = 1")
            db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.execSQL(
                """
                CREATE TABLE entries(
                  entry_id TEXT PRIMARY KEY,
                  seq INTEGER NOT NULL UNIQUE,
                  script_id TEXT NOT NULL,
                  scene_id TEXT NOT NULL,
                  position INTEGER NOT NULL,
                  type TEXT NOT NULL,
                  branch_id TEXT,
                  choice_group TEXT,
                  choice_slot TEXT,
                  jp_name TEXT NOT NULL,
                  jp_dialog TEXT NOT NULL,
                  jp_norm TEXT NOT NULL,
                  jp_hash TEXT NOT NULL,
                  cn_name TEXT NOT NULL,
                  cn_dialog TEXT NOT NULL,
                  tw_name TEXT NOT NULL,
                  tw_dialog TEXT NOT NULL,
                  en_name TEXT NOT NULL,
                  en_dialog TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE TABLE script_openings(" +
                    "script_id TEXT NOT NULL, seq INTEGER NOT NULL, jp_norm TEXT NOT NULL)"
            )
            meta(db, "chapter_id", CHAPTER)
            meta(db, "content_version", version)
            meta(db, "status", "finished")
            meta(db, "normalization", "fgogotran-ocr-v3")
            meta(db, "entry_count", "1")
            val jp = "はい。"
            db.execSQL(
                "INSERT INTO entries(entry_id, seq, script_id, scene_id, position, type, " +
                    "branch_id, choice_group, choice_slot, jp_name, jp_dialog, jp_norm, jp_hash, " +
                    "cn_name, cn_dialog, tw_name, tw_dialog, en_name, en_dialog) " +
                    "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf(
                    "e1", 1, "s1", "sc1", 0, "dialogue", null, null, null,
                    "", jp, StoryOcrNormalizer.normalize(jp), StoryOcrNormalizer.hash(jp),
                    "", "是。", "", "是。", "", "Yes."
                )
            )
        } finally {
            db.close()
        }
        return file.readBytes()
    }

    private fun meta(db: SQLiteDatabase, key: String, value: String) {
        db.execSQL("INSERT INTO meta(key, value) VALUES(?, ?)", arrayOf(key, value))
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray()
    }

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

    private fun emptyGlossaryDao(): LocalGlossaryDao = Proxy.newProxyInstance(
        LocalGlossaryDao::class.java.classLoader,
        arrayOf(LocalGlossaryDao::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "getAllCharacterNames", "getAllTerms" -> emptyList<Any>()
            "deleteCharacterName", "upsertCharacterName" -> Unit
            else -> error("Unexpected DAO call ${method.name}")
        }
    } as LocalGlossaryDao

    private data class TestResponse(val status: Int, val body: ByteArray?)

    /** Minimal HTTP/1.1 server: one request per connection, Content-Length, then close. */
    private class TestHttpServer(
        private val handler: (String) -> TestResponse
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        private val thread = Thread(::acceptLoop, "story-http-test").apply {
            isDaemon = true
            start()
        }

        private fun acceptLoop() {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                client.use(::serve)
            }
        }

        private fun serve(client: Socket) {
            val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val requestLine = reader.readLine() ?: return
            val path = requestLine.split(' ').getOrNull(1) ?: return
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
            }
            val response = handler(path)
            val output = client.getOutputStream()
            val reason = if (response.status == 200) "OK" else "Error"
            output.write("HTTP/1.1 ${response.status} $reason\r\n".toByteArray(Charsets.ISO_8859_1))
            if (response.body == null) {
                output.write("Content-Length: 0\r\n".toByteArray(Charsets.ISO_8859_1))
            } else {
                output.write("Content-Type: application/octet-stream\r\n".toByteArray(Charsets.ISO_8859_1))
                output.write("Content-Length: ${response.body.size}\r\n".toByteArray(Charsets.ISO_8859_1))
            }
            output.write("Connection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            response.body?.let(output::write)
            output.flush()
        }

        override fun close() {
            runCatching { socket.close() }
            thread.join(1_000)
        }
    }

    private companion object {
        const val CHAPTER = "main-gzip-test"
    }
}
