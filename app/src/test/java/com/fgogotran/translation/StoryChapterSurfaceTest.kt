package com.fgogotran.translation

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.fgogotran.data.SettingsRepository
import com.fgogotran.data.UserProfile
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.scriptmemory.ScriptMemory
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.storylibrary.StoryChapterResolver
import com.fgogotran.storylibrary.StoryChapterStorage
import com.fgogotran.storylibrary.StoryOcrNormalizer
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.TermDao
import com.fgogotran.terminology.TermEntity
import com.fgogotran.text.EmphasisRange
import com.fgogotran.translation.assets.TranslationAssetStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The installed chapter pack answers story frames only.
 *
 * Crop, battle subtitles and voice subtitles share [Translator.translate], and the story
 * pipeline shares [Translator.translateScene]. While a chapter is installed, both entry
 * points must keep the API for every surface that is not a story frame: otherwise their
 * text either picks up a chapter line, or a miss silently swallows the API request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@OptIn(io.ktor.util.InternalAPI::class)
class StoryChapterSurfaceTest {

    private lateinit var settings: SettingsRepository
    private lateinit var storage: StoryChapterStorage
    private lateinit var repository: StoryChapterRepository
    private lateinit var db: TranslationCacheDb
    private lateinit var translator: Translator
    private val requests = mutableListOf<String>()

    private var answer = "這是測試譯文。"
    private var responseStatus = HttpStatusCode.OK

    @Before
    fun setUp() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val local = dao(LocalGlossaryDao::class.java, emptyList())
        val terms = dao(TermDao::class.java, emptyList())
        settings = SettingsRepository(app, local)
        settings.saveApiSettings(
            settings.recommendedApiProfile("deepseek").copy(
                apiKey = "offline-fixture-only", model = "deepseek-chat"
            )
        )
        settings.setTargetLanguage("zh-Hant")
        storage = StoryChapterStorage(app)
        val installed = storage.chapterFile(CHAPTER)
        buildDatabase(installed)
        settings.setStoryChapter(CHAPTER, "test", storage.sha256(installed))
        settings.setStoryChapterDbEnabled(true)
        repository = StoryChapterRepository(settings, storage)
        db = Room.inMemoryDatabaseBuilder(app, TranslationCacheDb::class.java).build()
        val assets = TranslationAssetStore(app)
        seedTranslationAssets(assets)
        translator = Translator(
            settings, UserProfile(settings), terms, local, PromptBuilder(),
            CharacterContextRepository(assets), assets, db,
            DiagnosticEventStore(app), ScriptMemory(app),
            StoryChapterResolver(app, settings, repository), app
        )
        val engine = object : HttpClientEngineBase("story-chapter-surface-offline") {
            override val config = HttpClientEngineConfig()
            override val supportedCapabilities = setOf(HttpTimeout)
            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                requests += (data.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                val body = """{"choices":[{"message":{"content":${Json.encodeToString(answer)}},"finish_reason":"stop"}]}"""
                return HttpResponseData(
                    responseStatus, GMTDate(),
                    headersOf(HttpHeaders.ContentType, "application/json"),
                    HttpProtocolVersion.HTTP_1_1, ByteReadChannel(body), callContext()
                )
            }
        }
        val client = HttpClient(engine) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        }
        val field = Translator::class.java.getDeclaredField("httpClient").apply { isAccessible = true }
        (field.get(translator) as HttpClient).close()
        field.set(translator, client)
    }

    @After
    fun tearDown() {
        if (::translator.isInitialized) {
            runCatching {
                (Translator::class.java.getDeclaredField("httpClient")
                    .apply { isAccessible = true }.get(translator) as HttpClient).close()
            }
        }
        if (::db.isInitialized) db.close()
        if (!::settings.isInitialized) return
        runBlocking {
            settings.clearStoryChapter()
            settings.setStoryChapterDbEnabled(false)
            if (::repository.isInitialized) repository.invalidateActiveDatabase()
            if (::storage.isInitialized) storage.deleteChapter(CHAPTER)
        }
    }

    /** The crop button must ask the API even with a chapter installed. */
    @Test
    fun `crop keeps the API while a chapter is installed`() = runBlocking {
        answer = """["這是測試譯文。"]"""
        val result = translator.translate(
            PACK_LINE, cropMode = true, maxTokens = 512, useTranslationCache = false
        )
        assertNotEquals("chapter-db", result.backend)
        assertTrue(result.translatedText.contains("測試"))
        assertEquals(1, requests.size)
    }

    @Test
    fun `battle subtitles keep the API while a chapter is installed`() = runBlocking {
        val result = translator.translate(
            PACK_LINE, promptProfile = TranslationPromptProfile.BATTLE_SUBTITLE,
            maxApiAttempts = 1, maxTokens = 512
        )
        assertNotEquals("chapter-db", result.backend)
        assertEquals(1, requests.size)
    }

    @Test
    fun `voice subtitles keep the API while a chapter is installed`() = runBlocking {
        val result = translator.translate(
            PACK_LINE, promptProfile = TranslationPromptProfile.DIALOGUE_SUBTITLE, maxTokens = 512
        )
        assertNotEquals("chapter-db", result.backend)
        assertEquals(1, requests.size)
    }

    /** A story frame still answers from the pack, without touching the API. */
    @Test
    fun `a story line answers from the pack`() = runBlocking {
        val result = translator.translate(PACK_LINE, currentSpeaker = SPEAKER, storyChapter = true)
        assertEquals("chapter-db", result.backend)
        assertEquals(PACK_LINE_TARGET, result.translatedText)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `a story scene answers from the pack`() = runBlocking {
        val scene = translator.translateScene(
            SceneTranslateInput(SPEAKER, PACK_LINE, emptyList()), storyChapter = true
        )
        assertEquals(PACK_LINE_TARGET, scene.dialogue?.translatedText)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `choice hits stay visible with fallback disabled`() = runBlocking {
        val scene = translator.translateScene(
            SceneTranslateInput(null, null, listOf(MISSED_CHOICE, PACK_CHOICE)), storyChapter = true
        )
        assertEquals(listOf("", PACK_CHOICE_TARGET), scene.choices.map { it.translatedText })
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `choice hits never go through the API`() = runBlocking {
        val scene = translator.translateScene(
            SceneTranslateInput(null, null, listOf(PACK_CHOICE)), storyChapter = true, storyApiFallback = true
        )
        assertEquals(listOf(PACK_CHOICE_TARGET), scene.choices.map { it.translatedText })
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `choice fallback submits only misses and puts answers back in button order`() = runBlocking {
        val otherMiss = "扉の中でもう少し待とう。"
        answer = """["我們去下一個房間。","在門裡再等一會兒。"]"""
        val scene = translator.translateScene(
            SceneTranslateInput(null, null, listOf(MISSED_CHOICE, PACK_CHOICE, otherMiss)),
            storyChapter = true, storyApiFallback = true
        )
        assertEquals(listOf("我們去下一個房間。", PACK_CHOICE_TARGET, "在門裡再等一會兒。"),
            scene.choices.map { it.translatedText })
        assertEquals(listOf("deepseek", "chapter-db", "deepseek"), scene.choices.map { it.backend })
        assertFalse(scene.storyFallback)
        assertTrue(requests.single().contains(MISSED_CHOICE))
        assertTrue(requests.single().contains(otherMiss))
        assertFalse(requests.single().contains(PACK_CHOICE))
    }

    @Test
    fun `choice fallback works when the pack resolves dialogue`() = runBlocking {
        answer = """["我們去下一個房間。"]"""
        val scene = translator.translateScene(
            SceneTranslateInput(SPEAKER, PACK_LINE, listOf(PACK_CHOICE, MISSED_CHOICE)),
            storyChapter = true, storyApiFallback = true
        )
        assertEquals(PACK_LINE_TARGET, scene.dialogue?.translatedText)
        assertEquals(listOf(PACK_CHOICE_TARGET, "我們去下一個房間。"), scene.choices.map { it.translatedText })
        assertFalse(scene.storyFallback)
        assertTrue(requests.single().contains(MISSED_CHOICE))
        assertFalse(requests.single().contains(PACK_LINE))
    }

    @Test
    fun `choice fallback is independent of the dialogue fallback warning`() = runBlocking {
        answer = """["我們去下一個房間。"]"""
        val scene = translator.translateScene(
            SceneTranslateInput(null, MISSED_DIALOGUE, listOf(MISSED_CHOICE)),
            storyChapter = true, storyApiFallback = false, storyChoiceApiFallback = true
        )
        assertEquals(null, scene.dialogue)
        assertEquals("我們去下一個房間。", scene.choices.single().translatedText)
        assertTrue(requests.single().contains(MISSED_CHOICE))
        assertFalse(requests.single().contains(MISSED_DIALOGUE))
    }

    @Test
    fun `dialogue fallback preserves pack choices and fills only missing choices`() = runBlocking {
        answer = """{"dialogue":"風向忽然變了。","choices":["我們去下一個房間。"]}"""
        val scene = translator.translateScene(
            SceneTranslateInput(null, MISSED_DIALOGUE, listOf(PACK_CHOICE, MISSED_CHOICE)),
            storyChapter = true, storyApiFallback = true
        )
        assertTrue(scene.storyFallback)
        assertEquals("風向忽然變了。", scene.dialogue?.translatedText)
        assertEquals(listOf(PACK_CHOICE_TARGET, "我們去下一個房間。"), scene.choices.map { it.translatedText })
        assertTrue(requests.single().contains(MISSED_DIALOGUE))
        assertTrue(requests.single().contains(MISSED_CHOICE))
        assertFalse(requests.single().contains(PACK_CHOICE))
    }

    @Test
    fun `choice fallback failure leaves only the database translations`() = runBlocking {
        responseStatus = HttpStatusCode.Unauthorized
        val scene = translator.translateScene(
            SceneTranslateInput(null, null, listOf(PACK_CHOICE, MISSED_CHOICE)),
            storyChapter = true, storyApiFallback = true
        )
        assertEquals(listOf(PACK_CHOICE_TARGET, ""), scene.choices.map { it.translatedText })
        assertTrue(requests.isNotEmpty())
        assertTrue(requests.all { it.contains(MISSED_CHOICE) && !it.contains(PACK_CHOICE) })
    }

    @Test
    fun `choice fallback echo leaves the game text visible`() = runBlocking {
        val misreadChoice = "iy 7!?"
        answer = Json.encodeToString(listOf(misreadChoice))
        val scene = translator.translateScene(
            SceneTranslateInput(null, null, listOf(PACK_CHOICE, misreadChoice)),
            storyChapter = true, storyApiFallback = true
        )
        assertEquals(listOf(PACK_CHOICE_TARGET, ""), scene.choices.map { it.translatedText })
        assertTrue(requests.single().contains(misreadChoice))
    }

    /** No story flag: the same scene reaches the API instead of the pack. */
    @Test
    fun `a scene without the story flag keeps the API`() = runBlocking {
        val scene = translator.translateScene(SceneTranslateInput(null, PACK_LINE, emptyList()))
        assertTrue(scene.dialogue?.translatedText.orEmpty().contains("測試"))
        assertEquals(1, requests.size)
    }

    /** Story Library lookup ignores OCR emphasis PUA markers and preserves pack official emphasis. */
    @Test
    fun `emphasized dialogue and choices still hit the story pack without calling API`() = runBlocking {
        val dialogueStart = PACK_EMPHASIS_LINE.indexOf("二重底")
        val choiceStart = PACK_CHOICE.indexOf("大丈夫")
        val scene = translator.translateScene(
            SceneTranslateInput(
                name = SPEAKER,
                dialogue = PACK_EMPHASIS_LINE,
                choices = listOf(PACK_CHOICE),
                dialogueEmphasisRanges = listOf(EmphasisRange(dialogueStart, dialogueStart + 3)),
                choiceEmphasisRanges = listOf(listOf(EmphasisRange(choiceStart, choiceStart + 3)))
            ),
            storyChapter = true,
            storyApiFallback = true
        )
        assertTrue(scene.chapterPack)
        assertTrue(requests.isEmpty())
        assertEquals("這條溪谷是雙層底。", scene.dialogue?.translatedText)
        assertEquals(listOf(EmphasisRange(5, 8)), scene.dialogue?.emphasisRanges)
        assertEquals(listOf(PACK_CHOICE_TARGET), scene.choices.map { it.translatedText })
    }

    /** Control: pure API mode keeps OCR emphasis dots in the outgoing prompt and decoded result. */
    @Test
    fun `api mode preserves emphasis markers when story chapter is disabled`() = runBlocking {
        val start = PACK_LINE.indexOf("二重底")
        answer = "阿祖紗的看法是，這條溪谷有⟦雙層底⟧。"
        val scene = translator.translateScene(
            SceneTranslateInput(
                name = null,
                dialogue = PACK_LINE,
                choices = emptyList(),
                dialogueEmphasisRanges = listOf(EmphasisRange(start, start + 3))
            ),
            storyChapter = false
        )
        assertEquals(1, requests.size)
        assertTrue(requests.single().contains("⟦二重底⟧"))
        assertEquals("阿祖紗的看法是，這條溪谷有雙層底。", scene.dialogue?.translatedText)
        assertEquals(listOf(EmphasisRange(13, 16)), scene.dialogue?.emphasisRanges)
    }

    /** Control: story library miss falling back to API still forwards OCR emphasis markers. */
    @Test
    fun `story library api fallback preserves emphasis markers on pack miss`() = runBlocking {
        val start = MISSED_DIALOGUE.indexOf("風向き")
        answer = "⟦風向⟧忽然變了。"
        val scene = translator.translateScene(
            SceneTranslateInput(
                name = null,
                dialogue = MISSED_DIALOGUE,
                choices = emptyList(),
                dialogueEmphasisRanges = listOf(EmphasisRange(start, start + 3))
            ),
            storyChapter = true,
            storyApiFallback = true
        )
        assertTrue(scene.storyFallback)
        assertEquals(1, requests.size)
        assertTrue(requests.single().contains("⟦風向き⟧"))
        assertEquals("風向忽然變了。", scene.dialogue?.translatedText)
        assertEquals(listOf(EmphasisRange(0, 2)), scene.dialogue?.emphasisRanges)
    }

    private fun buildDatabase(file: File) {
        file.parentFile?.mkdirs()
        file.delete()
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            raw.execSQL("PRAGMA user_version = 1")
            raw.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            raw.execSQL(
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
            raw.execSQL(
                "CREATE TABLE script_openings(" +
                    "script_id TEXT NOT NULL, seq INTEGER NOT NULL, jp_norm TEXT NOT NULL)"
            )
            for ((key, value) in listOf(
                "chapter_id" to CHAPTER, "content_version" to "test",
                "status" to "finished", "entry_count" to "4"
            )) {
                raw.execSQL("INSERT INTO meta(key, value) VALUES(?, ?)", arrayOf(key, value))
            }
            insert(raw, 1, SPEAKER, PACK_LINE, PACK_LINE_TARGET)
            insert(raw, 2, "", "そうか。", "這樣啊。")
            insert(raw, 3, "", PACK_CHOICE, PACK_CHOICE_TARGET, type = "choice")
            insert(raw, 4, SPEAKER, "この谷は⟦二重底⟧だ。", "這條溪谷是⟦雙層底⟧。")
        } finally {
            raw.close()
        }
    }

    private fun insert(
        db: SQLiteDatabase,
        seq: Int,
        name: String,
        jp: String,
        target: String,
        type: String = "dialogue"
    ) {
        val norm = StoryOcrNormalizer.normalize(jp)
        val hash = if (norm.isEmpty()) "" else StoryOcrNormalizer.sha1(norm)
        db.execSQL(
            "INSERT INTO entries(entry_id, seq, script_id, scene_id, position, type, branch_id, " +
                "choice_group, choice_slot, jp_name, jp_dialog, jp_norm, jp_hash, cn_name, cn_dialog, " +
                "tw_name, tw_dialog, en_name, en_dialog) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf(
                "e$seq", seq, "s1", "scene-1", seq, type, null, null, null,
                name, jp, norm, hash,
                target, target, target, target, target, target
            )
        )
    }

    private fun <T : Any> dao(type: Class<T>, rows: List<Any>): T = requireNotNull(
        type.cast(
            Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
                when (method.name) {
                    "getAllCharacterNames" -> rows
                    "getAllTerms" -> emptyList<TermEntity>()
                    else -> error("Unexpected DAO call ${method.name}")
                }
            }
        )
    )

    private companion object {
        const val CHAPTER = "event-surface-test"
        const val SPEAKER = "才蔵"
        const val PACK_LINE = "アズサの見立てでは、この谷は二重底だ。"
        const val PACK_LINE_TARGET = "阿祖紗的看法是，這條溪谷有雙層底。"
        const val PACK_EMPHASIS_LINE = "この谷は二重底だ。"
        const val PACK_CHOICE = "大丈夫だ、任せてくれ。"
        const val PACK_CHOICE_TARGET = "放心，交給我吧。"
        const val MISSED_CHOICE = "次の部屋へ進もう。"
        const val MISSED_DIALOGUE = "風向きが急に変わった。"
        const val API_ANSWER = "這是測試譯文。"
    }
}
