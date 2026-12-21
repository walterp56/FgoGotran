package com.fgogotran.translation

import androidx.room.Room
import com.fgogotran.data.SettingsRepository
import com.fgogotran.data.UserProfile
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.scriptmemory.ScriptMemory
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.storylibrary.StoryChapterResolver
import com.fgogotran.storylibrary.StoryChapterStorage
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.TermDao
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
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import java.lang.reflect.Proxy
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** MOD-01 from the translator boundary. The in-process Ktor engine has no network transport. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@OptIn(io.ktor.util.InternalAPI::class)
class PcWorkflowManualRefreshTest {
    private val input = SceneTranslateInput(null, "どこへ行こうか？", listOf("カルデアへ戻る", "ここに残る"))
    private val first = listOf("去哪里？", "回迦勒底", "留在这里")
    private val second = listOf("要去哪儿？", "返回迦勒底", "留在此处")

    @Test(timeout = 30_000)
    fun repeatedManualSceneRefreshReplacesDialogueAndBothChoices() = runBlocking {
        checkRefresh(cacheEnabled = true)
    }

    @Test(timeout = 30_000)
    fun cacheDisabledKeepsManualSceneResultsOutOfRoomAndMemory() = runBlocking {
        checkRefresh(cacheEnabled = false)
    }

    private suspend fun checkRefresh(cacheEnabled: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        val local = emptyDao(LocalGlossaryDao::class.java)
        val settings = SettingsRepository(app, local)
        settings.saveApiSettings(settings.recommendedApiProfile("deepseek").copy(
            apiKey = "offline-fixture-only", model = "deepseek-chat"
        ))
        settings.setTargetLanguage("zh-Hans")
        settings.setCacheEnabled(cacheEnabled)
        val assets = TranslationAssetStore(app)
        seedTranslationAssets(assets)
        var requests = 0
        val engine = object : HttpClientEngineBase("pc-refresh") {
            override val config = HttpClientEngineConfig()
            override val supportedCapabilities = setOf(HttpTimeout)
            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                val answer = when (++requests) {
                    1, 3 -> first
                    2 -> second
                    else -> error("Unexpected additional scene request")
                }
                val scene = """{"dialogue":"${answer.first()}","choices":${Json.encodeToString(answer.drop(1))}}"""
                val body = """{"choices":[{"message":{"content":${Json.encodeToString(scene)}},"finish_reason":"stop"}]}"""
                return HttpResponseData(HttpStatusCode.OK, GMTDate(),
                    headersOf(HttpHeaders.ContentType, "application/json"), HttpProtocolVersion.HTTP_1_1,
                    ByteReadChannel(body), callContext())
            }
        }
        val db = Room.inMemoryDatabaseBuilder(app, TranslationCacheDb::class.java).build()
        val client = HttpClient(engine) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }
        try {
            val translator = Translator(settings, UserProfile(settings), emptyDao(TermDao::class.java),
                local, PromptBuilder(), CharacterContextRepository(assets), assets, db,
                DiagnosticEventStore(app), ScriptMemory(app),
                StoryChapterResolver(app, settings, StoryChapterRepository(settings, StoryChapterStorage(app))), app)
            val field = Translator::class.java.getDeclaredField("httpClient").apply { isAccessible = true }
            (field.get(translator) as HttpClient).close()
            field.set(translator, client)

            suspend fun verify(refresh: Boolean, expected: List<String>, count: Int) {
                val scene = translator.translateScene(input, forceFreshTranslation = refresh)
                val lines = listOf(requireNotNull(scene.dialogue)) + scene.choices
                assertEquals(count, requests)
                assertEquals(expected, lines.map { it.translatedText })
                for (line in lines) {
                    assertFalse(line.isFailure)
                    assertEquals(cacheEnabled && !refresh, line.cached)
                }
                assertEquals(if (cacheEnabled) 3 else 0, db.cacheDao().count())
            }
            verify(true, first, 1)
            verify(true, second, 2)
            if (cacheEnabled) verify(false, second, 2) else verify(false, first, 3)
        } finally {
            client.close()
            db.close()
        }
    }

    private fun <T : Any> emptyDao(type: Class<T>): T = requireNotNull(type.cast(Proxy.newProxyInstance(
        type.classLoader, arrayOf(type)
    ) { _, method, _ -> when (method.name) {
        "getAllCharacterNames", "getAllTerms" -> emptyList<Any>()
        else -> error("Unexpected DAO call ${method.name}")
    } }))
}
