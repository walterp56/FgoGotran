package com.fgogotran.translation

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.Room
import com.fgogotran.data.SettingsRepository
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.storylibrary.StoryChapterResolver
import com.fgogotran.storylibrary.StoryChapterStorage
import com.fgogotran.data.TranslationApiFormat
import com.fgogotran.data.TranslationReasoning
import com.fgogotran.data.TranslationRequestMode
import com.fgogotran.data.TranslationOutputLimit
import com.fgogotran.data.UserProfile
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.scriptmemory.ScriptMemory
import com.fgogotran.terminology.CharacterNameEntity
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.TermDao
import com.fgogotran.terminology.TermEntity
import com.fgogotran.translation.assets.TranslationAssetStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import java.io.File
import java.lang.reflect.Proxy
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@OptIn(io.ktor.util.InternalAPI::class)
class GlossaryOcrTranslationIntegrationTest {
    private lateinit var translator: Translator
    private lateinit var db: TranslationCacheDb
    private lateinit var settings: SettingsRepository
    private val requests = mutableListOf<String>()
    private val answers = ArrayDeque<String>()
    private val rawAnswers = ArrayDeque<String>()
    private val scriptedResponses = ArrayDeque<Triple<HttpStatusCode, String, String?>>()
    private val recordedRetryDelays = mutableListOf<Long>()
    private var responseStatus = HttpStatusCode.OK
    private val sentRequests = mutableListOf<HttpRequestData>()
    private val nikitich = CharacterNameEntity(jpName = "ニキチッチ", cnName = "尼基季奇", enName = "Nikitich", gender = "女性")
    private val nobbu = CharacterNameEntity(jpName = "ノッブ", cnName = "阿信", enName = "Nobu")
    private val uOlga = CharacterNameEntity(jpName = "Ｕ－オルガマリー", cnName = "U－奥尔加玛丽", enName = "U-Olga Marie")
    private val illya = CharacterNameEntity(jpName = "イリヤ", cnName = "伊莉雅", enName = "Illya", gender = "女性")

    @Before fun setup() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val local = dao(LocalGlossaryDao::class.java, emptyList<Any>())
        val terms = dao(TermDao::class.java, listOf(nikitich, nobbu, uOlga, illya))
        settings = SettingsRepository(app, local)
        settings.saveApiSettings(settings.recommendedApiProfile("deepseek").copy(
            apiKey = "offline-fixture-only", model = "deepseek-chat"
        ))
        settings.setTargetLanguage("zh-Hans")
        db = Room.inMemoryDatabaseBuilder(app, TranslationCacheDb::class.java).build()
        val assets = TranslationAssetStore(app)
        seedTranslationAssets(assets)
        translator = Translator(settings, UserProfile(settings), terms, local, PromptBuilder(),
            CharacterContextRepository(assets), assets, db,
            DiagnosticEventStore(app), ScriptMemory(app), StoryChapterResolver(app, settings, StoryChapterRepository(settings, StoryChapterStorage(app))), app)
        val engine = object : HttpClientEngineBase("glossary-ocr-offline") {
            override val config = HttpClientEngineConfig()
            override val supportedCapabilities = setOf(HttpTimeout)
            override suspend fun execute(data: HttpRequestData): HttpResponseData {
                requests += (data.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                sentRequests += data
                val scripted = scriptedResponses.removeFirstOrNull()
                if (scripted != null) {
                    val headers = HeadersBuilder().apply {
                        append(HttpHeaders.ContentType, "application/json")
                        scripted.third?.let { append(HttpHeaders.RetryAfter, it) }
                    }.build()
                    return HttpResponseData(
                        scripted.first, GMTDate(), headers,
                        HttpProtocolVersion.HTTP_1_1, ByteReadChannel(scripted.second), callContext()
                    )
                }
                check(answers.isNotEmpty() || rawAnswers.isNotEmpty()) { "Unexpected API request: ${requests.last()}" }
                val response = rawAnswers.removeFirstOrNull()
                    ?: """{"choices":[{"message":{"content":${Json.encodeToString(answers.removeFirst())}},"finish_reason":"stop"}]}"""
                return HttpResponseData(responseStatus, GMTDate(), headersOf(HttpHeaders.ContentType, "application/json"),
                    HttpProtocolVersion.HTTP_1_1, ByteReadChannel(response), callContext())
            }
        }
        val client = HttpClient(engine) { install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) } }
        val field = Translator::class.java.getDeclaredField("httpClient").apply { isAccessible = true }
        (field.get(translator) as HttpClient).close()
        field.set(translator, client)
        translator.retryDelayAction = { recordedRetryDelays += it }
    }

    @After fun close() = runBlocking {
        if (::settings.isInitialized) {
            settings.setPlayerProfile("", SettingsRepository.DEFAULT_PLAYER_GENDER)
            settings.setTargetLanguage("zh-Hans")
            settings.setCacheEnabled(true)
        }
        if (::translator.isInitialized) (Translator::class.java.getDeclaredField("httpClient")
            .apply { isAccessible = true }.get(translator) as HttpClient).close()
        if (::db.isInitialized) db.close()
    }

    @Test fun legacyProfilesKeepTheEndpointAndModelThatWereActuallyUsed() {
        val legacy = preferencesOf(
            stringPreferencesKey("translation_backend") to "gpt",
            stringPreferencesKey("api_base_url_gpt") to "https://unused.invalid/chat",
            stringPreferencesKey("api_model_gpt") to "gpt-4.1-mini",
            stringPreferencesKey("api_key_gpt") to "old-gpt-key",
            stringPreferencesKey("qwen_site") to "international",
            stringPreferencesKey("api_key_qwen") to "old-qwen-key",
            stringPreferencesKey("api_base_url_custom_openai") to "http://192.168.1.20:8080/v1/chat/completions",
            stringPreferencesKey("api_model_custom_openai") to "local-model",
            stringPreferencesKey("api_key_custom_openai") to "old-local-key"
        )
        val gpt = settings.readApiProfile(legacy).validated()
        assertEquals("https://api.openai.com/v1/chat/completions", gpt.endpoint)
        assertEquals("gpt-4.1-mini", gpt.model)
        assertEquals("old-gpt-key", gpt.apiKey)
        assertEquals(TranslationOutputLimit.MAX_COMPLETION_TOKENS, gpt.requestOptions.outputLimit)

        val qwen = settings.readApiProfile(legacy, "qwen").validated()
        assertEquals(SettingsRepository.DEFAULT_QWEN_INTERNATIONAL_BASE_URL, qwen.endpoint)
        assertEquals("old-qwen-key", qwen.apiKey)
        val local = settings.readApiProfile(legacy, "custom_openai").validated()
        assertEquals("http://192.168.1.20:8080/v1/chat/completions", local.endpoint)
        assertEquals("local-model", local.model)
        assertEquals("old-local-key", local.apiKey)
        assertFailsWith<IllegalArgumentException> { local.copy(endpoint = "http://public.invalid/chat").validated() }
    }

    @Test(timeout = 30_000) fun apiTestAndGameplayUseTheSameSavedEndpointAndRequestOptions() = runBlocking {
        val official = settings.recommendedApiProfile(SettingsRepository.BACKEND_GPT)
        val draft = official.copy(
            endpoint = "https://offline.invalid/chat",
            apiKey = "offline-fixture-only",
            model = "gpt-6-luna",
            requestMode = TranslationRequestMode.MANUAL,
            requestOptions = official.requestOptions.copy(outputBudget = 1024, reasoning = TranslationReasoning.LOW)
        )
        answers += "御主，我们回迦勒底吧。"
        translator.testApiSettings(draft)
        assertEquals("deepseek", settings.apiProfile.first().backend)
        settings.saveApiSettings(draft)
        assertEquals(draft, settings.apiProfile.first())

        answers += """{"dialogue":"我们回去吧。"}"""
        assertFalse(translator.translateScene(SceneTranslateInput(null, "戻りましょう。", emptyList()))
            .dialogue?.isFailure ?: true)
        assertEquals(2, requests.size)
        for (request in sentRequests) {
            assertEquals(draft.endpoint, request.url.toString())
            assertEquals("Bearer offline-fixture-only", request.headers[HttpHeaders.Authorization])
        }
        for (request in requests) {
            val body = Json.parseToJsonElement(request).jsonObject
            assertEquals("gpt-6-luna", body["model"]?.jsonPrimitive?.content)
            assertEquals("1024", body["max_completion_tokens"]?.jsonPrimitive?.content)
            assertEquals("low", body["reasoning_effort"]?.jsonPrimitive?.content)
            assertFalse("max_tokens" in body || "temperature" in body || "top_p" in body)
        }

        val moved = draft.copy(endpoint = "https://another.invalid/chat")
        assertFailsWith<IllegalArgumentException> { translator.testApiSettings(moved) }
        assertEquals(2, requests.size)
        assertFailsWith<IllegalArgumentException> { settings.saveApiSettings(moved) }
        assertEquals(draft, settings.apiProfile.first())
        settings.saveApiSettings(moved, "https://another.invalid:443")
        assertEquals(moved, settings.apiProfile.first())
    }

    @Test(timeout = 30_000) fun bundledPresetsSendTheirExpectedFormatAndRejectTruncatedOutput() = runBlocking {
        val backends = listOf("deepseek", "zhipu", "qwen", "gpt", "gemini", "claude", "custom_openai")
        for (backend in backends) {
            val preset = settings.recommendedApiProfile(backend)
            val profile = preset.copy(
                endpoint = preset.endpoint.ifBlank { "https://offline.invalid/custom" },
                model = preset.model.ifBlank { "fixture" },
                apiKey = "offline-fixture-only"
            )
            val isClaude = profile.requestOptions.format == TranslationApiFormat.ANTHROPIC_MESSAGES
            for (content in listOf("null", Json.encodeToString("御主，我们回"))) {
                rawAnswers += if (isClaude) {
                    """{"stop_reason":"max_tokens","content":[{"type":"text","text":$content}]}"""
                } else {
                    """{"choices":[{"message":{"content":$content},"finish_reason":"length"}]}"""
                }
                assertFailsWith<ApiOutputLimitException> { translator.testApiSettings(profile) }
                val request = sentRequests.last()
                val body = Json.parseToJsonElement(requests.last()).jsonObject
                val field = if (backend == "gpt") "max_completion_tokens" else "max_tokens"
                assertEquals(setOf(field), body.keys.intersect(setOf("max_tokens", "max_completion_tokens")))
                assertEquals(if (backend in setOf("gpt", "gemini")) "512" else "96",
                    body[field]?.jsonPrimitive?.content)
                assertEquals(if (backend in setOf("gpt", "gemini")) "low" else null,
                    body["reasoning_effort"]?.jsonPrimitive?.content)
                assertEquals(backend == "zhipu" || backend == "deepseek", "thinking" in body)
                if (isClaude) {
                    assertEquals(profile.apiKey, request.headers["x-api-key"])
                    assertEquals("2023-06-01", request.headers["anthropic-version"])
                    assertTrue("system" in body)
                } else {
                    assertEquals("Bearer ${profile.apiKey}", request.headers[HttpHeaders.Authorization])
                }
            }
        }
        assertEquals(backends.size * 2, requests.size)
    }

    @Test(timeout = 30_000) fun apiReplayRejectsInvalidRepliesAndRecovers() = runBlocking {
        val profile = settings.apiProfile.first()
        suspend fun reject(status: HttpStatusCode, rawBody: String, expected: String) {
            val before = requests.size
            responseStatus = status
            rawAnswers += rawBody
            val error = assertFailsWith<Exception> { translator.testApiSettings(profile) }
            assertContains(error.message.orEmpty(), expected)
            assertEquals(before + 1, requests.size, "unexpected retry for $status")
            assertTrue(rawAnswers.isEmpty())
        }
        for (code in listOf(401, 429, 500)) {
            // Even a valid-looking translation must be discarded when the HTTP status fails.
            val body = """{"error":{"message":"fixture-$code"},"choices":[{"message":{"content":"不应显示。"}}]}"""
            reject(HttpStatusCode.fromValue(code), body, "fixture-$code")
        }
        reject(HttpStatusCode.OK, """{"choices":[""", "non-JSON response")
        reject(HttpStatusCode.OK, """{"choices":[{"message":{"content":" "}}]}""", "empty or unsupported response")

        responseStatus = HttpStatusCode.OK
        answers += "御主，我们回迦勒底吧。"
        val recovered = translator.testApiSettings(profile)
        assertContains(recovered.translatedText, "迦勒底")
        assertEquals(6, requests.size)
        for (request in requests) {
            val body = Json.parseToJsonElement(request).jsonObject
            assertEquals(profile.model, body.getValue("model").jsonPrimitive.content)
            val messages = body.getValue("messages").jsonArray
            assertEquals(listOf("system", "user"), messages.map { it.jsonObject.getValue("role").jsonPrimitive.content })
            assertContains(messages.last().jsonObject.getValue("content").jsonPrimitive.content, "カルデア")
        }
    }

    @Test(timeout = 30_000) fun automaticOpenAiBudgetChangesWithTheTask() = runBlocking {
        val profile = settings.recommendedApiProfile(SettingsRepository.BACKEND_GPT).copy(
            model = "gpt-6-luna",
            apiKey = "offline-budget-fixture"
        )
        answers += "御主，我们回迦勒底吧。"
        translator.testApiSettings(profile)
        settings.saveApiSettings(profile)

        answers += "我们回去吧。"
        val scene = translator.translateScene(SceneTranslateInput(null, "戻りましょう。", emptyList()))
        assertFalse(scene.dialogue?.isFailure ?: true)

        answers += """{"dialogue":"去哪里？","choices":["回迦勒底","留在这里"]}"""
        val sceneWithChoices = translator.translateScene(
            SceneTranslateInput(null, "どこへ行こうか？", listOf("カルデアへ戻る", "ここに残る"))
        )
        assertFalse(sceneWithChoices.dialogue?.isFailure ?: true)
        assertEquals(listOf("512", "1024", "1536"), requests.map {
            Json.parseToJsonElement(it).jsonObject["max_completion_tokens"]?.jsonPrimitive?.content
        })
    }

    @Test fun migrationKeepsExplicitOverridesAndAlternateEndpointsInManual() {
        val gpt = settings.recommendedApiProfile(SettingsRepository.BACKEND_GPT)
        val legacyOptions = gpt.requestOptions.copy(outputBudget = 850)
        val prefs = preferencesOf(
            stringPreferencesKey("api_model_gpt") to "gpt-5.4-mini",
            stringPreferencesKey("api_base_url_gpt") to "https://gateway.invalid/v1/chat/completions",
            stringPreferencesKey("api_key_gpt") to "offline-migration-fixture",
            stringPreferencesKey("api_request_options_gpt") to Json.encodeToString(legacyOptions)
        )
        val saved = settings.readApiProfile(prefs, gpt.backend)
        assertEquals(TranslationRequestMode.MANUAL, saved.requestMode)
        assertEquals("gpt-5.4-mini", saved.model)
        assertEquals(850, saved.resolved().requestOptions.outputBudget)
        assertFailsWith<IllegalArgumentException> {
            saved.copy(requestMode = TranslationRequestMode.AUTO).resolved()
        }
    }

    @Test(timeout = 30_000) fun autoStoresTheManualOverrideForSwitchingBack() = runBlocking {
        val gpt = settings.recommendedApiProfile(SettingsRepository.BACKEND_GPT)
        val profile = gpt.copy(
            model = "gpt-5.4-mini",
            apiKey = "offline-switch-fixture",
            requestOptions = gpt.requestOptions.copy(
                outputBudget = 850,
                outputLimit = TranslationOutputLimit.MAX_TOKENS
            )
        )
        settings.saveApiSettings(profile)
        val saved = settings.getApiProfile(profile.backend)
        assertEquals(TranslationRequestMode.AUTO, saved.requestMode)
        assertEquals(850, saved.requestOptions.outputBudget)
        assertNull(saved.resolved().requestOptions.outputBudget)
        assertEquals(TranslationOutputLimit.MAX_COMPLETION_TOKENS, saved.resolved().requestOptions.outputLimit)
        val manual = saved.copy(requestMode = TranslationRequestMode.MANUAL)
        settings.saveApiSettings(manual)
        assertEquals(manual, settings.getApiProfile(manual.backend))
    }

    @Test(timeout = 30_000) fun denseCropAndSubtitlesKeepTheirOwnAutomaticLimits() = runBlocking {
        val profile = settings.recommendedApiProfile(SettingsRepository.BACKEND_GPT).copy(
            apiKey = "offline-mode-budget-fixture"
        )
        settings.saveApiSettings(profile)
        settings.setTargetLanguage("en")
        val sourceRow = "カルデアの記録を確認しましょう。"
        val source = List(20) { sourceRow }.joinToString("\n")
        answers += Json.encodeToString(List(20) { "Let's check Chaldea's records." })
        assertFalse(translator.translate(source, cropMode = true, maxTokens = 512,
            useTranslationCache = false).isFailure)

        answers += "Let's go back."
        assertFalse(translator.translate(
            "戻りましょう。",
            promptProfile = TranslationPromptProfile.BATTLE_SUBTITLE,
            maxTokens = 512,
            useTranslationCache = false
        ).isFailure)
        assertEquals(listOf("1024", "512"), requests.map {
            Json.parseToJsonElement(it).jsonObject["max_completion_tokens"]?.jsonPrimitive?.content
        })
    }

    @Test(timeout = 30_000) fun correctedSceneAndStandaloneNamesUseTheStoredShortTargetBeforeAnyApi() = runBlocking {
        for ((target, expected) in listOf("zh-Hans" to "尼基季奇", "zh-Hant" to "尼基季奇", "en" to "Nikitich")) {
            settings.setTargetLanguage(target)
            val scene = translator.translateScene(SceneTranslateInput("二キチッチ", null, emptyList()))
            assertEquals(expected, scene.name?.translatedText)
            assertEquals("character-db", scene.name?.backend)
            assertEquals(expected, translator.translate("二キチッチ", translateAsName = true).translatedText)
        }
        assertTrue(requests.isEmpty(), "known short names must not need API fallback")
    }

    @Test(timeout = 30_000) fun uOlgaDashMisreadsResolveOnFirstAndRepeatedSceneWithoutAnApiRequest() = runBlocking {
        // This manifest-free Robolectric fixture does not mount the production assets.
        val overrides = termBuilderFile("traditional_glossary_overrides.tsv").useLines { lines ->
            TraditionalGlossaryOverrides.parse(lines, ::nameLookup)
        }
        setTraditionalGlossaryForTest(translator, overrides)
        for ((target, expected) in listOf("zh-Hant" to "U－奧爾嘉瑪麗", "zh-Hans" to "U－奥尔加玛丽", "en" to "U-Olga Marie")) {
            settings.setTargetLanguage(target)
            for (source in listOf("Uーオルガマリー", "U一オルガマリー")) {
                val input = SceneTranslateInput(source, null, emptyList())
                repeat(2) {
                    val result = translator.translateScene(input).name
                    assertEquals("character-db", result?.backend)
                    assertEquals(expected, result?.translatedText)
                }
            }
        }
        assertTrue(requests.isEmpty())
    }

    @Test(timeout = 30_000) fun cropBattleAndSummonKeepTheirOutputFormatWithTheCorrectedSource() = runBlocking {
        val source = "Uーオルガマリーが来た。"
        val translation = "U－奥尔加玛丽来了。"
        answers += Json.encodeToString(listOf(translation))
        assertFalse(translator.translate(source, cropMode = true, useTranslationCache = false).isFailure)

        answers += translation
        assertFalse(translator.translate(source, promptProfile = TranslationPromptProfile.BATTLE_SUBTITLE,
            useTranslationCache = false).isFailure)

        answers += Json.encodeToString(listOf(translation, "去迎接她吧。"))
        val summon = translator.translate("$source\n迎えに行こう。", promptProfile = TranslationPromptProfile.DIALOGUE_SUBTITLE,
            subtitleRowCount = 2, useTranslationCache = false)
        assertFalse(summon.isFailure)
        assertEquals(2, summon.dialogueSubtitleRows.size)
        assertEquals(3, requests.size)
        assertTrue(requests.all { "U-オルガマリー" in it && "Uーオルガマリー" !in it })
    }

    @Test(timeout = 30_000) fun scenePromptGetsCorrectedRagSpeakerGenderAndRawInputStaysIntact() = runBlocking {
        val input = SceneTranslateInput("二キチッチ", "二キチッチはお茶を飲む。", emptyList())
        for ((target, name) in listOf("zh-Hans" to "尼基季奇", "zh-Hant" to "尼基季奇", "en" to "Nikitich")) {
            settings.setTargetLanguage(target)
            answers += if (target == "en") """{"dialogue":"Nikitich drinks tea."}""" else """{"dialogue":"尼基季奇喝茶。"}"""
            val result = translator.translateScene(input)
            assertEquals(name, result.name?.translatedText)
            assertFalse(result.dialogue?.isFailure ?: true)
            val request = requests.last()
            assertTrue(request.contains("ニキチッチ"))
            assertTrue(request.contains(name))
            assertTrue(request.contains("女性") || request.contains("female"), request)
            assertFalse(request.contains("二キチッチ"))
        }
        assertEquals(3, requests.size)
        assertEquals("二キチッチ", input.name)
        assertEquals("二キチッチはお茶を飲む。", input.dialogue)
    }

    @Test(timeout = 30_000) fun choiceTitleTracksPlayerAcrossBatchSceneRepairAndCache() = runBlocking {
        val choices = listOf("マスターとして頑張る", "もう少し考える")
        val batch = SceneTranslateInput(null, null, choices)
        settings.setCacheEnabled(true)
        for (target in listOf("zh-Hans", "zh-Hant", "en")) {
            settings.setTargetLanguage(target)
            val english = target == "en"
            val first = if (english) "I will do my best as Master." else "我会尽御主的本分。"
            val second = if (english) "Give me a moment." else "再想一下。"
            val scene = batch.copy(previousDialogueContexts = listOf(
                SceneDialogueContext(null, null, "どうしますか？",
                    if (english) "What will you do?" else "怎么办？", target, "previous")
            ))
            for (gender in listOf("female", "male")) {
                settings.setPlayerProfile("九条京香", gender)
                val before = requests.size
                answers += Json.encodeToString(listOf(first, second))
                val fresh = translator.translateScene(batch)
                assertTrue(fresh.choices.all { !it.cached && !it.isFailure })
                assertTrue(translator.translateScene(batch).choices.all { it.cached })
                assertEquals(before + 1, requests.size)

                // Echoing Japanese in one field forces the real single-choice repair path.
                answers += Json.encodeToString(mapOf("choices" to listOf(choices.first(), second)))
                answers += first
                val repaired = translator.translateScene(scene)
                assertEquals(fresh.choices.map { it.translatedText }, repaired.choices.map { it.translatedText })
                assertEquals(before + 3, requests.size)
                val prompts = requests.drop(before).map { body ->
                    Json.parseToJsonElement(body).jsonObject.getValue("messages").jsonArray.last()
                        .jsonObject.getValue("content").jsonPrimitive.content
                }
                assertContains(prompts[0], "Current Japanese rows:")
                assertContains(prompts[1], "Current scene:")
                assertContains(prompts[2], "Current Japanese:")
                val expected = if (english) "Master #$gender;" else
                    if (gender == "female") "御主 #女性；" else "御主 #男性；"
                prompts.forEach { assertContains(it, "マスター->$expected") }
            }
        }
    }

    @Test(timeout = 30_000) fun sceneExampleMatchesRequestedFieldsAndRejectsCopiedPlaceholder() = runBlocking {
        settings.setTargetLanguage("zh-Hant")
        val scene = SceneTranslateInput(
            name = null,
            dialogue = null,
            choices = listOf("そうしよう", "危なくないかな？"),
            previousDialogueContexts = listOf(
                SceneDialogueContext(null, null, "接触を試みますか？", "要試著接觸嗎？", "zh-Hant", "previous")
            )
        )
        val before = requests.size
        answers += """{"name":null,"dialogue":null,"choices":["translated choice 1","translated choice 2"]}"""
        answers += """["就這麼辦。", "不會有危險吧？"]"""

        val result = translator.translateScene(scene)
        assertEquals(listOf("就這麼辦。", "不會有危險吧？"), result.choices.map { it.translatedText })
        assertTrue(result.choices.all { !it.isFailure })
        assertEquals(before + 2, requests.size)
        val firstPrompt = Json.parseToJsonElement(requests[before]).jsonObject
            .getValue("messages").jsonArray.last()
            .jsonObject.getValue("content").jsonPrimitive.content
        assertContains(
            firstPrompt,
            """Example shape: {"name":null,"dialogue":null,"choices":["translated choice 1","translated choice 2"]}"""
        )
    }

    @Test(timeout = 30_000) fun collidingPlayerNameReachesGeneralPromptAndBypassesBlindDialogueShortcut() = runBlocking {
        settings.setPlayerProfile("イリヤ", "female")
        for (target in listOf("zh-Hans", "zh-Hant", "en")) {
            settings.setTargetLanguage(target)
            val english = target == "en"
            val official = if (english) "Illya" else "伊莉雅"
            val reply = when (target) {
                "en" -> "イリヤ, you decide."
                "zh-Hant" -> "イリヤ，由你決定。"
                else -> "イリヤ，由你决定。"
            }

            val before = requests.size
            answers += reply
            val dialogue = translator.translate("イリヤ、君が決めてくれ。")
            assertFalse(dialogue.isFailure)
            assertEquals(reply, dialogue.translatedText)
            assertEquals(before + 1, requests.size, "Preserving colliding player name must not trigger kana-leak retry")
            val userPrompt = Json.parseToJsonElement(requests[before]).jsonObject
                .getValue("messages").jsonArray.last()
                .jsonObject.getValue("content").jsonPrimitive.content
            assertContains(userPrompt, "イリヤ->$official")
            assertContains(userPrompt, "Player-name collisions (decide from context):")
            assertContains(userPrompt, "copy verbatim as イリヤ when addressing or referring to the player/Master")
            assertFalse(userPrompt.contains("Protected player names"))

            // Bare colliding dialogue bypasses blind exact-DB shortcut so LLM can use context.
            val beforeBare = requests.size
            val bareReply = if (english) "イリヤ!" else "イリヤ！"
            answers += bareReply
            val bare = translator.translate("イリヤ！")
            assertEquals(bareReply, bare.translatedText)
            assertEquals(beforeBare + 1, requests.size)

            // Speaker name-box still resolves official character name directly from character DB.
            val beforeNameBox = requests.size
            answers += if (english) "Hello." else "你好。"
            val scene = translator.translateScene(SceneTranslateInput("イリヤ", "こんにちは。", emptyList()))
            assertEquals(official, scene.name?.translatedText)
            assertEquals("character-db", scene.name?.backend)
            assertEquals(beforeNameBox + 1, requests.size)
        }
    }

    @Test(timeout = 30_000) fun choiceSceneKeepsCachedDialogueSiblingContextAndScopedCache() = runBlocking {
        settings.setTargetLanguage("zh-Hant")
        settings.setCacheEnabled(true)

        // Frame 1: dialogue appears and gets cached.
        val beforeFrame1 = requests.size
        answers += "要試著接觸嗎？"
        val frame1 = translator.translateScene(SceneTranslateInput("ニキチッチ", "接触を試みますか？", emptyList()))
        assertEquals("要試著接觸嗎？", frame1.dialogue?.translatedText)
        assertFalse(frame1.dialogue!!.cached)
        assertEquals(beforeFrame1 + 1, requests.size)

        // Frame 2: choices appear over the same cached dialogue; choice 1 echoes JP to test repair context too.
        val frame2Input = SceneTranslateInput("ニキチッチ", "接触を試みますか？", listOf("そうしよう", "危なくないかな？"))
        val beforeFrame2 = requests.size
        answers += """{"name":null,"dialogue":null,"choices":["就這麼辦。","危なくないかな？"]}"""
        answers += "不會有危險吧？"
        val frame2 = translator.translateScene(frame2Input)
        assertTrue(frame2.dialogue!!.cached)
        assertEquals(listOf("就這麼辦。", "不會有危險吧？"), frame2.choices.map { it.translatedText })
        assertEquals(beforeFrame2 + 2, requests.size)

        val sceneReqMessages = Json.parseToJsonElement(requests[beforeFrame2]).jsonObject.getValue("messages").jsonArray
        val sceneSystemPrompt = sceneReqMessages[0].jsonObject.getValue("content").jsonPrimitive.content
        val sceneUserPrompt = sceneReqMessages.last().jsonObject.getValue("content").jsonPrimitive.content
        assertFalse(sceneSystemPrompt.contains("Current speaker gender"), "NPC speaker gender must not leak to choice-only prompt")
        assertContains(sceneUserPrompt, "Scene speaker (reference only):")
        assertContains(sceneUserPrompt, "Dialogue JP (context only):\n接触を試みますか？")
        assertContains(sceneUserPrompt, "Player choices JP (translate):\n1. そうしよう\n2. 危なくないかな？")

        val repairUserPrompt = Json.parseToJsonElement(requests[beforeFrame2 + 1]).jsonObject
            .getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
        assertContains(repairUserPrompt, "Current scene (context only; do not translate):")
        assertContains(repairUserPrompt, "Dialogue JP:\n接触を試みますか？")
        assertContains(repairUserPrompt, "Other player choices JP:\n1. そうしよう")
        assertContains(repairUserPrompt, "Current Japanese:\n危なくないかな？")

        // Repeat Frame 2: dialogue and BOTH choices (including the repaired one) must hit cache.
        val repeatFrame2 = translator.translateScene(frame2Input)
        assertTrue(repeatFrame2.dialogue!!.cached)
        assertTrue(repeatFrame2.choices.all { it.cached })
        assertEquals(listOf("就這麼辦。", "不會有危險吧？"), repeatFrame2.choices.map { it.translatedText })
        assertEquals(beforeFrame2 + 2, requests.size)

        // Partial choice cache hit: evict only choice 2 so choice 1 stays cached and becomes context-only.
        db.openHelper.writableDatabase.execSQL("DELETE FROM translation_cache WHERE jp_text = ?", arrayOf("危なくないかな？"))
        val memCacheField = Translator::class.java.getDeclaredField("memoryTranslationCache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (memCacheField.get(translator) as MutableMap<String, *>).clear()
        val beforePartial = requests.size
        answers += """{"name":null,"dialogue":null,"choices":["不會太危險嗎？"]}"""
        val partial = translator.translateScene(frame2Input)
        assertTrue(partial.dialogue!!.cached)
        assertTrue(partial.choices[0].cached)
        assertFalse(partial.choices[1].cached)
        assertEquals(listOf("就這麼辦。", "不會太危險嗎？"), partial.choices.map { it.translatedText })
        assertEquals(beforePartial + 1, requests.size)
        val partialUserPrompt = Json.parseToJsonElement(requests[beforePartial]).jsonObject
            .getValue("messages").jsonArray.last().jsonObject.getValue("content").jsonPrimitive.content
        assertContains(partialUserPrompt, "Dialogue JP (context only):\n接触を試みますか？")
        assertContains(partialUserPrompt, "Other player choices on this screen (context only; do not translate):\n1. そうしよう")
        assertContains(partialUserPrompt, """Example shape: {"name":null,"dialogue":null,"choices":["translated choice 1"]}""")

        // Frame 3: different on-screen dialogue with the same short choice "そうしよう" must NOT reuse Frame 2's cache.
        val beforeFrame3 = requests.size
        answers += """{"name":null,"dialogue":"要撤退嗎？","choices":["好，就撤退吧。","再觀察一下。"]}"""
        val frame3 = translator.translateScene(
            SceneTranslateInput("ニキチッチ", "引き返しますか？", listOf("そうしよう", "もう少し待つ"))
        )
        assertFalse(frame3.choices[0].cached)
        assertEquals("好，就撤退吧。", frame3.choices[0].translatedText)
        assertEquals(beforeFrame3 + 1, requests.size)
    }

    @Test(timeout = 30_000) fun authAndQuotaFailuresStopImmediatelyWithIsAuthFailureAcrossSingleBatchAndScene() = runBlocking {
        settings.setCacheEnabled(false)
        for (status in listOf(401, 402, 403)) {
            val httpStatus = HttpStatusCode.fromValue(status)
            val body = """{"error":{"message":"auth-$status"}}"""

            val beforeSingle = requests.size
            scriptedResponses += Triple(httpStatus, body, null)
            val single = translator.translate("準備はいいですか？")
            assertTrue(single.isFailure)
            assertTrue(single.isAuthFailure, "single HTTP $status must flag isAuthFailure")
            assertEquals(beforeSingle + 1, requests.size, "single HTTP $status must not retry")

            val beforeBatch = requests.size
            scriptedResponses += Triple(httpStatus, body, null)
            val batch = translator.translateBatch(listOf("そうしよう", "もう少し待つ"), translateAsChoices = true)
            assertTrue(batch.all { it.isFailure && it.isAuthFailure })
            assertEquals(beforeBatch + 1, requests.size, "batch HTTP $status must not retry or fan out")

            val beforeScene = requests.size
            scriptedResponses += Triple(httpStatus, body, null)
            val scene = translator.translateScene(
                SceneTranslateInput(null, "接触を試みますか？", listOf("そうしよう", "危なくないかな？"))
            )
            assertTrue(scene.dialogue!!.isFailure && scene.dialogue!!.isAuthFailure)
            assertTrue(scene.choices.all { it.isFailure && it.isAuthFailure })
            assertEquals(beforeScene + 1, requests.size, "scene HTTP $status must not retry or fan out")
        }
    }

    @Test(timeout = 30_000) fun rateLimitAndServerErrorsUseBoundedBackoffWithoutBatchOrSceneFanOut() = runBlocking {
        settings.setCacheEnabled(false)

        // 1) 429 with short Retry-After on 3 choices: retries the SAME batch once after 2000ms and recovers.
        recordedRetryDelays.clear()
        val beforeRecover = requests.size
        scriptedResponses += Triple(HttpStatusCode.TooManyRequests, """{"error":{"message":"rate limited"}}""", "2")
        answers += """["好，就這麼辦。","再想想。","先撤退。"]"""
        val recovered = translator.translateBatch(
            listOf("そうしよう", "もう少し考える", "撤退しよう"),
            translateAsChoices = true
        )
        assertEquals(listOf("好，就这么办。", "再想想。", "先撤退。"), recovered.map { it.translatedText })
        assertEquals(beforeRecover + 2, requests.size)
        assertEquals(listOf(2_000L), recordedRetryDelays)

        // 2) 429 with long Retry-After (30s) on 3 choices: fails fast in 1 request, never 7 requests or 30s block.
        recordedRetryDelays.clear()
        val beforeLongWait = requests.size
        scriptedResponses += Triple(HttpStatusCode.TooManyRequests, """{"error":{"message":"wait 30s"}}""", "30")
        val longWait = translator.translateBatch(
            listOf("そうしよう", "もう少し考える", "撤退しよう"),
            translateAsChoices = true
        )
        assertTrue(longWait.all { it.isFailure && !it.isAuthFailure })
        assertEquals(beforeLongWait + 1, requests.size)
        assertTrue(recordedRetryDelays.isEmpty())

        // 3) Persistent 503 on 3 choices: retries same batch at most once (2 calls total, NOT 7).
        recordedRetryDelays.clear()
        val before503 = requests.size
        scriptedResponses += Triple(HttpStatusCode.ServiceUnavailable, """{"error":{"message":"down-1"}}""", null)
        scriptedResponses += Triple(HttpStatusCode.ServiceUnavailable, """{"error":{"message":"down-2"}}""", null)
        val serverDown = translator.translateBatch(
            listOf("そうしよう", "もう少し考える", "撤退しよう"),
            translateAsChoices = true
        )
        assertTrue(serverDown.all { it.isFailure })
        assertEquals(before503 + 2, requests.size)
        assertEquals(listOf(400L), recordedRetryDelays)

        // 4) Strict repair stops immediately on HTTP 401 instead of firing attempt 3.
        recordedRetryDelays.clear()
        val beforeRepair = requests.size
        scriptedResponses += Triple(
            HttpStatusCode.OK,
            """{"choices":[{"message":{"content":"このまま進むしかない。"},"finish_reason":"stop"}]}""",
            null
        )
        scriptedResponses += Triple(HttpStatusCode.Unauthorized, """{"error":{"message":"bad key during repair"}}""", null)
        val repaired = translator.translate("このまま進むしかない。")
        assertFalse(repaired.trustedForContext)
        assertEquals(beforeRepair + 2, requests.size, "repair must stop immediately on HTTP 401")
        assertTrue(recordedRetryDelays.isEmpty())

        // 5) Format error on structured scene STILL splits into field-scoped fallbacks and recovers.
        recordedRetryDelays.clear()
        val beforeFormat = requests.size
        answers += """{"name":null,"dialogue":"接触を試みますか？","choices":[]}""" // wrong choice count -> FORMAT_OR_CONTRACT
        answers += "要试着接触吗？"
        answers += """["就这么办。","不会有危险吧？"]"""
        val formatRecovered = translator.translateScene(
            SceneTranslateInput(null, "接触を試みますか？", listOf("そうしよう", "危なくないかな？"))
        )
        assertEquals("要试着接触吗？", formatRecovered.dialogue?.translatedText)
        assertEquals(listOf("就这么办。", "不会有危险吧？"), formatRecovered.choices.map { it.translatedText })
        assertEquals(beforeFormat + 3, requests.size)
        assertTrue(recordedRetryDelays.isEmpty())
    }

    @Test(timeout = 30_000) fun batchChoicePromptIncludesDynamicExampleAndRejectsCopiedPlaceholder() = runBlocking {
        settings.setTargetLanguage("zh-Hant")
        settings.setCacheEnabled(false)
        val before = requests.size
        answers += """["translated item 1","translated item 2"]"""
        answers += "作為御主好好努力"
        answers += "再多想想"

        val result = translator.translateBatch(
            listOf("マスターとして頑張る", "もう少し考える"),
            translateAsChoices = true
        )
        assertEquals(listOf("作為御主好好努力", "再多想想"), result.map { it.translatedText })
        assertTrue(result.all { !it.isFailure })
        assertEquals(before + 3, requests.size)
        val batchUserPrompt = Json.parseToJsonElement(requests[before]).jsonObject
            .getValue("messages").jsonArray.last()
            .jsonObject.getValue("content").jsonPrimitive.content
        assertContains(batchUserPrompt, """Example shape: ["translated item 1","translated item 2"]""")
    }

    @Test(timeout = 30_000) fun singleAndBatchRequestsUseCorrectedSourceAndCorrectedCacheOnRepeat() = runBlocking {
        answers += "尼基季奇喝茶。"
        val first = translator.translate("二キチッチはお茶を飲む。")
        assertFalse(first.isFailure)
        val second = translator.translate("二キチッチはお茶を飲む。")
        assertTrue(second.cached)
        assertEquals(first.translatedText, second.translatedText)
        assertEquals(1, requests.size)
        assertTrue(requests.first().contains("ニキチッチ"))
        assertFalse(requests.first().contains("二キチッチ"))
        answers += "尼基季奇喝茶。"
        assertFalse(translator.translate("ニキチッチはお茶を飲む。").cached)
        assertEquals(2, requests.size, "changed requests have their own correction-policy namespace")
        assertTrue(translator.translate("ニキチッチはお茶を飲む。").cached)
        answers += """["尼基季奇，再喝一杯。"]"""
        val batch = translator.translateBatch(listOf("二キチッチ、もう一杯。"))
        assertFalse(batch.single().isFailure)
        assertTrue(requests.last().contains("ニキチッチ"))
        assertFalse(requests.last().contains("二キチッチ"))
    }

    @Test(timeout = 30_000) fun sakuraReceivesTheSameCorrectedSourceWithoutAnExtraRepairInstruction() = runBlocking {
        settings.saveApiSettings(settings.recommendedApiProfile("deepseek").copy(
            apiKey = "offline-fixture-only", model = "sakura-14b-qwen2.5-v1.0"
        ))
        answers += "尼基季奇喝茶。"
        assertFalse(translator.translate("二キチッチはお茶を飲む。").isFailure)
        assertTrue(requests.single().contains("ニキチッチ"))
        assertFalse(requests.single().contains("二キチッチ"))
        assertFalse(requests.single().contains("ocr-glossary"), "correction policy belongs in keys, not prompts")
    }

    @Test(timeout = 30_000) fun unchangedHanNameNeedsOnlyTheSceneRequestInChinese() = runBlocking {
        settings.setTargetLanguage("zh-Hant")
        val input = SceneTranslateInput("店員", "らっしゃっせー。", emptyList())
        answers += """{"name":"店員","dialogue":"歡迎光臨。"}"""
        val previous = settings.cacheEnabled.first()
        settings.setCacheEnabled(false)
        val scene = try {
            translator.translateScene(input)
        } finally {
            settings.setCacheEnabled(previous)
        }
        assertEquals(1, requests.size)
        assertEquals("店員", scene.name?.translatedText)
        assertEquals("歡迎光臨。", scene.dialogue?.translatedText)
    }

    @Test(timeout = 30_000) fun unchangedHanNamesSurviveCacheReadsAndNameOnlyRepair() = runBlocking {
        settings.setCacheEnabled(true)
        for ((target, name) in listOf("zh-Hant" to "店員", "zh-Hans" to "老人")) {
            settings.setTargetLanguage(target)
            val input = SceneTranslateInput(name, null, emptyList())
            answers += """{"name":"$name"}"""
            assertEquals(name, translator.translateScene(input).name?.translatedText)
            val cached = translator.translateScene(input).name
            assertEquals(name, cached?.translatedText)
            assertTrue(cached?.cached == true)
        }
        assertEquals(2, requests.size)

        answers += """{"name":"マシュ"}"""
        answers += "少年"
        val repaired = translator.translateScene(SceneTranslateInput("少年", null, emptyList()))
        assertEquals("少年", repaired.name?.translatedText)
        assertEquals(4, requests.size)
    }

    @Test(timeout = 30_000) fun unchangedNameExceptionRequiresExactHanAndChineseAndPreservesIdentityChecks() = runBlocking {
        suspend fun expectRepair(source: String, returned: String, replacement: String) {
            val before = requests.size
            answers += """{"name":"$returned"}"""
            answers += replacement
            val scene = translator.translateScene(SceneTranslateInput(source, null, emptyList()))
            assertEquals(before + 2, requests.size, source)
            assertEquals(replacement, scene.name?.translatedText, source)
        }
        expectRepair("謎の男", "謎の男", "神秘男子")
        expectRepair("村人A", "村人A", "村民A")
        expectRepair("村・人", "村人", "村民")
        expectRepair("阿信", "阿信", "信先生") // Chinese name of a different known character.
        settings.setTargetLanguage("en")
        expectRepair("店員", "店員", "Clerk")
    }

    @Test(timeout = 30_000) fun oldWrongNameCacheCannotOverrideCorrectedDatabaseHit() = runBlocking {
        // Reproduce the old path with repair disabled, using real cache keys and writes.
        val cache = Translator::class.java.getDeclaredField("glossaryOcrCorrector")
            .apply { isAccessible = true }.get(translator) as GlossaryOcrCorrectorCache
        GlossaryOcrCorrectorCache::class.java.getDeclaredField("cached").apply { isAccessible = true }
            .set(cache, GlossaryOcrCorrector(emptyList(), emptyList()))
        answers += """{"name":"二基奇奇"}"""
        val input = SceneTranslateInput("二キチッチ", null, emptyList())
        assertEquals("二基奇奇", translator.translateScene(input).name?.translatedText)
        assertTrue(translator.translateScene(input).name?.cached == true)
        assertEquals(1, requests.size)
        cache.clear()
        val fixed = translator.translateScene(input).name
        assertEquals("尼基季奇", fixed?.translatedText)
        assertEquals("character-db", fixed?.backend)
        assertEquals(1, requests.size, "repair must bypass the real poisoned cache without another API call")
    }

    /**
     * Real capture: the plate stores `ノッブ` but the OCR promoted the small `ッ` to
     * `ツ`. A three-kana name is below every fuzzy stage and the visible-name lookup
     * is exact by design, so the repair stage is what restores the stored form; the
     * folded map key covers the dialogue, suffix, and glossary paths.
     */
    @Test(timeout = 30_000) fun promotedSmallKanaPlateResolvesFromTheCharacterDatabase() = runBlocking {
        for ((target, expected) in listOf("zh-Hans" to "阿信", "zh-Hant" to "阿信", "en" to "Nobu")) {
            settings.setTargetLanguage(target)
            val scene = translator.translateScene(SceneTranslateInput("ノツブ", null, emptyList()))
            assertEquals(expected, scene.name?.translatedText)
            assertEquals("character-db", scene.name?.backend)
        }
        assertTrue(requests.isEmpty(), "the repaired plate must answer without the API")
        // The map key behind dialogue suffixes and glossary lookups carries the same fold.
        assertEquals(nameLookup("ノッブ"), nameLookup("ノツブ"))
    }

    private fun nameLookup(text: String): String =
        Translator::class.java.getDeclaredMethod("normalizeNameLookup", String::class.java)
            .apply { isAccessible = true }
            .invoke(translator, text) as String

    private fun <T : Any> dao(type: Class<T>, names: List<Any>): T = requireNotNull(type.cast(Proxy.newProxyInstance(
        type.classLoader, arrayOf(type)
    ) { _, method, _ -> when (method.name) {
        "deleteCharacterName", "upsertCharacterName" -> Unit
        "getAllCharacterNames" -> names
        "getAllTerms" -> emptyList<TermEntity>()
        else -> error("Unexpected DAO call ${method.name}")
    } }))
}
