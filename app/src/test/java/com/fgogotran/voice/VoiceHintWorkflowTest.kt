package com.fgogotran.voice

import androidx.room.Room
import com.fgogotran.data.SettingsRepository
import com.fgogotran.storylibrary.StoryChapterRepository
import com.fgogotran.storylibrary.StoryChapterResolver
import com.fgogotran.storylibrary.StoryChapterStorage
import com.fgogotran.data.UserProfile
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.scriptmemory.ScriptMemory
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.TermDao
import com.fgogotran.translation.*
import com.fgogotran.translation.assets.TranslationAssetStore
import io.ktor.client.HttpClient
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Generated-prompt contracts and coordinator wiring; no provider calls or device playback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class VoiceHintWorkflowTest {
    private var promptTranslator: Translator? = null
    private var promptDb: TranslationCacheDb? = null

    @After fun closePromptResources() {
        promptTranslator?.let {
            val client = Translator::class.java.getDeclaredField("httpClient").apply { isAccessible = true }
            (client.get(it) as HttpClient).close()
        }
        promptDb?.close()
    }

    private fun prompt(name: String, vararg args: Any?): String {
        val translator = promptTranslator ?: run {
            val app = RuntimeEnvironment.getApplication()
            val local = unusedDao(LocalGlossaryDao::class.java)
            val settings = SettingsRepository(app, local)
            val db = Room.inMemoryDatabaseBuilder(app, TranslationCacheDb::class.java).build()
            promptDb = db
            val assets = TranslationAssetStore(app)
            seedTranslationAssets(assets)
            Translator(settings, UserProfile(settings), unusedDao(TermDao::class.java), local,
                PromptBuilder(), CharacterContextRepository(assets), assets, db,
                DiagnosticEventStore(app), ScriptMemory(app), StoryChapterResolver(app, settings, StoryChapterRepository(settings, StoryChapterStorage(app))), app).also { promptTranslator = it }
        }
        return Translator::class.java.declaredMethods.single { it.name == name && it.parameterCount == args.size }
            .apply { isAccessible = true }.invoke(translator, *args) as String
    }

    private fun hintPrompts(context: VoiceHintContext): List<String> = listOf(
        prompt("buildVoiceHintPrompt", "マシュ", "先輩、大丈夫ですか？", context),
        prompt("buildDialogueWithVoiceHintUserPrompt", "先輩、大丈夫ですか？", context,
            emptyList<SceneDialogueContext>(), "マシュ", emptyList<TranslationGlossaryEntry>()),
        scenePrompt(context)
    )

    private fun scenePrompt(context: VoiceHintContext?): String = prompt("buildSceneUserPrompt",
        "マシュ", "先輩、大丈夫ですか？", listOf("大丈夫"), context != null, true, true,
        emptyList<SceneDialogueContext>(), "マシュ", emptyList<TranslationGlossaryEntry>(), context)

    private fun <T : Any> unusedDao(type: Class<T>): T = requireNotNull(type.cast(Proxy.newProxyInstance(
        type.classLoader, arrayOf(type)
    ) { _, method, _ -> error("Unexpected DAO access: ${method.name}") }))

    @Test
    fun `temporary API prompt specifies units and exact columns before profile construction`() {
        val builder = source("voice/TempVoiceProfileBuilder.kt")
        val prompt = function(builder, "buildUserPrompt")
        assertTrue(prompt.contains("刚好7列、6个制表符"))
        assertTrue(prompt.contains("cn_style 填 none"))
        assertTrue(prompt.contains("中性 1.00"))
        assertTrue(prompt.contains("不用百分比或 0"))
        assertTrue(prompt.contains("cn_volume 填 100"))
        val parser = function(builder, "parseResponse")
        assertTrue(parser.indexOf("TempVoiceProfileFormat.columns(line)") < parser.indexOf("parseColumns("))
        assertFalse(builder.contains("parseVoiceFirstColumns"))
    }

    @Test
    fun `production and settings only cache audio returned through the validation and retry policy`() {
        val client = source("voice/AzureTtsClient.kt")
        val synthesize = function(client, "synthesize")
        assertTrue(synthesize.indexOf("AzureTtsAudioPolicy.synthesize(text, rate)") < synthesize.indexOf("httpClient.post(endpoint)"))
        assertTrue(synthesize.contains("AzureTtsAudioPolicy.AUDIO_FORMAT"))
        val service = source("voice/AiVoiceService.kt")
        assertTrue(function(service, "synthesizeVoiceLines").contains("azureTtsClient.synthesize("))
        assertTrue(function(service, "playAzureVoiceTest").contains("azureTtsClient.synthesize("))
        assertTrue(source("voice/VoiceModels.kt").contains("append(AzureTtsAudioPolicy.CACHE_VERSION)"))
    }

    @Test
    fun `each hint prompt retains its own outer response keys`() {
        val context = VoiceHintContext(listOf("zh-CN-XiaoxiaoNeural"), listOf("sad"))
        val expected = listOf(setOf("voice_hint"), setOf("dialogue", "voice_hint"),
            setOf("name", "dialogue", "choices", "voice_hint"), setOf("name", "dialogue", "choices"))
        val examples = listOf("Neutral/unclear example: ", "Neutral example: ", "Example shape: ", "Example shape: ")
        (hintPrompts(context) + scenePrompt(null)).forEachIndexed { index, prompt ->
            val contract = Regex("Return JSON only with exactly (?:this key|these keys): ([^.]+)\\.")
                .findAll(prompt).toList().single().groupValues[1].split(", ").toSet()
            assertEquals(expected[index], contract)
            val example = prompt.lineSequence().single { it.startsWith(examples[index]) }
                .removePrefix(examples[index])
            assertEquals(expected[index], Json.parseToJsonElement(example).jsonObject.keys)
        }
        assertFalse(scenePrompt(null).contains("Allowed styles:"))
        assertTrue(source("translation/Translator.kt").contains("VOICE_HINT_TEST_MAX_TOKENS = 96"))
    }

    @Test
    fun `all three hint prompts and the cache path use the same request context`() {
        val translator = source("translation/Translator.kt")
        val contexts = listOf(
            VoiceHintContext(listOf("zh-CN-XiaoxiaoNeural"), listOf("sad", "whispering")),
            VoiceHintContext(listOf("en-US-JennyNeural"), listOf("angry", "shouting")),
            VoiceHintContext(listOf("ja-JP-NanamiNeural"), emptyList())
        )
        // Revisit the first voice to catch request-global style/context leakage.
        for (context in contexts + contexts.first()) for (prompt in hintPrompts(context)) {
            assertTrue(prompt.contains(buildVoiceHintInstructions(context)))
            assertEquals(1, Regex("Voice\\(s\\): ").findAll(prompt).count())
            assertEquals(1, Regex("Allowed styles: ").findAll(prompt).count())
            for (other in contexts.filter { it != context }) {
                assertFalse(prompt.contains(other.voiceNames.single()))
                for (style in other.allowedStyles) assertFalse(prompt.contains(style))
            }
        }
        assertFalse(translator.contains("VOICE_HINT_NORMAL_STYLES"))
        assertFalse(translator.contains("VOICE_HINT_DRAGON_STYLES"))
        val cached = translator.substringAfter(
            "if (requestVoiceHint && !needsName && !needsDialogue && neededChoiceIndices.isEmpty())"
        ).substringBefore("val uncachedName")
        assertTrue(cached.contains("requestVoiceHint("))
        assertTrue(cached.contains("voiceHintContext = voiceHintContext"))
        val parser = function(translator, "parseSceneResult")
        assertTrue(parser.contains("parseVoiceLineHint("))
        assertTrue(parser.contains("voiceHintContext"))
        val request = function(translator, "requestVoiceHint")
        assertTrue(request.indexOf("if (voiceHintContext == null) return null") < request.indexOf("getRuntimeConfig()"))
    }

    @Test
    fun `non JP resolves before hint reuses profile and keeps choices free of API hints`() {
        val service = source("accessibility/FgoAccessibilityService.kt")
        val request = function(service, "requestVoiceOnlyScene")
        assertTrue(request.indexOf("prepareKnownVoiceTarget(") < request.indexOf("requestVoiceOnlyVoiceHint("))
        assertTrue(request.contains("preparedTarget = voiceTarget"))
        val choices = request.substringAfter("if (choiceText != null)")
        assertTrue(choices.contains("voiceHint = null"))
        assertFalse(choices.contains("requestVoiceOnlyVoiceHint("))
        val hint = function(service, "requestVoiceOnlyVoiceHint")
        assertTrue(hint.contains("withTimeoutOrNull(VOICE_HINT_REQUEST_TIMEOUT_MS)"))
        assertTrue(hint.contains("translator.requestVoiceHint(speakerName, dialogue, voiceHintContext)"))
        assertTrue(service.contains("VOICE_HINT_REQUEST_TIMEOUT_MS = 2_500L"))
    }

    @Test
    fun `JP passes the same voice target into translation and later playback`() {
        val service = source("accessibility/FgoAccessibilityService.kt")
        val render = function(service, "translateAndRenderScene")
        assertTrue(render.indexOf("prepareKnownVoiceTarget(") < render.indexOf("translateSceneSource("))
        val translationCall = render.substringAfter("val sceneTranslation = rechecked?.value?.translation ?: translateSceneSource(")
            .substringBefore("val translationDuration")
        assertTrue(translationCall.contains("sceneSource,"))
        assertTrue(translationCall.contains("voiceTarget,"))
        assertTrue(translationCall.contains("forceFreshTranslation = mode == ProcessingMode.MANUAL_TAP"))
        assertTrue(render.contains("maybeSpeakRenderedDialogue(sceneSource, sceneTranslation, instructions, voiceTarget, usageOrigin)"))
        val scene = function(service, "translateSceneSource")
        assertTrue(scene.contains("translator.translateScene("))
        assertTrue(scene.contains("input,"))
        assertTrue(scene.contains("voiceTarget?.hintContext,"))
        assertTrue(scene.contains("forceFreshTranslation = forceFreshTranslation"))
        assertTrue(function(service, "shouldRequestVoiceHint").contains("!aiVoiceEnabled || !aiVoiceApiHintsEnabled"))
        val speak = function(service, "maybeSpeakRenderedDialogue")
        assertTrue(speak.contains("preparedTarget = voiceTarget"))
        assertTrue(speak.substringAfter("if (choiceText != null)").contains("voiceHint = null"))
    }

    @Test
    fun `known target lookup is local and does not generate temporary voices`() {
        val service = source("voice/AiVoiceService.kt")
        val prepare = function(service, "prepareKnownVoiceTarget")
        assertTrue(prepare.contains("findKnownVoiceProfile("))
        assertFalse(prepare.contains("resolveVoiceProfile("))
        assertFalse(prepare.contains("updateIfNeeded("))
        assertFalse(prepare.contains("translator."))
        val playback = function(service, "speakDialogue")
        assertTrue(playback.contains("it.matches(normalizedServer, speakers)"))
        assertTrue(function(service, "prepareVoiceLines").contains("preparedTarget?.profilesBySpeaker?.get(speaker)"))
    }

    @Test
    fun `voice settings test prepares before hint and reuses its refreshed profile`() {
        val ui = source("ui/screen/VoiceSettingsScreen.kt")
        val test = ui.substringAfter("fun testAzureVoice()").substringBefore("fun ")
        assertTrue(test.indexOf("prepareAzureVoiceTest(") < test.indexOf("translator.testVoiceHint("))
        assertTrue(test.contains("voiceTarget.hintContext"))
        assertTrue(test.contains("preparedTarget = voiceTarget"))
        val voice = source("voice/AiVoiceService.kt")
        assertTrue(function(voice, "prepareAzureVoiceTest").contains("updateIfNeeded(force = true)"))
        val play = function(voice, "playAzureVoiceTest")
        assertTrue(play.contains("preparedTarget?.takeIf"))
        assertFalse(play.contains("updateIfNeeded("))
    }

    @Test
    fun `voice test uses the draft and cannot replay a cached success or replace saved credentials`() {
        val ui = source("ui/screen/VoiceSettingsScreen.kt")
        val preview = ui.substringAfter("fun testAzureVoice()").substringBefore("    Scaffold(")
        assertTrue(preview.contains("AzureSpeechConfig(azureSpeechKey.trim()"))
        assertTrue(preview.contains("normalizeAzureSpeechRegion(azureSpeechRegion)"))
        assertTrue(preview.contains("config = config"))
        assertFalse(preview.contains("saveAzureSpeechSettings("))
        assertFalse(ui.contains("settingsRepository.setAzureSpeechRegion("))
        assertTrue(ui.substringBefore("fun testAzureVoice()").contains("settingsRepository.saveAzureSpeechSettings(key, region, endpoint)"))
        val service = source("voice/AiVoiceService.kt")
        val test = function(service, "playAzureVoiceTest")
        assertTrue(test.contains("config = config"))
        assertFalse(test.contains("settingsRepository.azureSpeech"))
        assertFalse(test.contains("cachedFile("))
        assertTrue(service.substringAfter(test).contains("audioCache.cachedFile("))
    }

    @Test
    fun `playback and voice test read the saved switch and discard earlier hints when OFF`() {
        val service = source("voice/AiVoiceService.kt")
        val playback = function(service, "speakDialogue")
        assertTrue(playback.contains("settingsRepository.aiVoiceApiHintsEnabled.first()"))
        assertTrue(playback.contains("voiceHint = voiceHint.takeIf { emotionEnhancementEnabled }"))
        assertTrue(playback.contains("emotionEnhancementEnabled = emotionEnhancementEnabled"))
        val test = function(service, "playAzureVoiceTest")
        assertTrue(test.contains("settingsRepository.aiVoiceApiHintsEnabled.first()"))
        assertTrue(test.contains("val effectiveVoiceHint = voiceHint.takeIf { emotionEnhancementEnabled }"))
        assertTrue(test.contains("emotionEnhancementEnabled = emotionEnhancementEnabled"))
        val expression = function(service, "voiceExpressionFor")
        assertTrue(expression.contains("emotionEnhancementEnabled = emotionEnhancementEnabled"))
    }

    @Test
    fun `OFF returns saved profiles but exits before temporary profile generation`() {
        val service = source("voice/AiVoiceService.kt")
        val resolve = function(service, "resolveVoiceProfile")
        val lookup = resolve.indexOf("findKnownVoiceProfile(normalizedServer, speaker)")
        val off = resolve.indexOf("if (!allowTemporaryProfile)")
        val generation = resolve.indexOf("tempProfileMutex.withLock")
        assertTrue(lookup >= 0 && off > lookup && generation > off)
        assertTrue(resolve.substring(off, generation).contains("return null"))
        assertTrue(resolve.substring(generation).contains("tempVoiceProfileBuilder.build("))
        val prepare = function(service, "prepareVoiceLines")
        assertTrue(prepare.contains("allowTemporaryProfile = emotionEnhancementEnabled"))
        assertTrue(prepare.contains("emotionEnhancementEnabled = emotionEnhancementEnabled"))
    }

    @Test
    fun `OFF remains the saved default and is logged distinctly from ON fallback`() {
        val settings = source("data/SettingsRepository.kt")
        assertTrue(settings.contains("DEFAULT_AI_VOICE_API_HINTS_ENABLED = false"))
        val logger = function(source("voice/AiVoiceService.kt"), "logVoiceExpression")
        assertTrue(logger.contains("if (emotionEnhancementEnabled) \"enhanced_or_local\" else \"presets_only\""))
        assertTrue(logger.contains("expressionMode="))
    }

    @Test
    fun `explicit OFF is not described as Sakura local fallback`() {
        val settings = source("ui/screen/SettingsScreen.kt")
        assertTrue(settings.contains("!aiVoiceApiHintsEnabled -> stringResource(R.string.settings_auto_54)"))
        val voice = source("ui/screen/VoiceSettingsScreen.kt")
        assertTrue(voice.contains("!apiVoiceHintsSupported && aiVoiceApiHintsEnabled -> stringResource(R.string.voice_auto_4)"))
    }

    @Test
    fun `voice card shows inactive before saved hint preference or model support`() {
        val settings = source("ui/screen/SettingsScreen.kt")
        assertTrue(settings.contains(
            "val aiVoiceActive = aiVoiceEnabled && SettingsRepository.readTextAvailableFor(targetLanguage)"
        ))
        val row = settings.substringAfter("label = stringResource(R.string.settings_auto_33),")
            .substringBefore("Button(")
        val value = row.substringAfter("value = when {").substringBefore("valueColor =")
        val inactive = value.indexOf("!aiVoiceActive -> stringResource(R.string.voice_ai_expression_inactive)")
        val off = value.indexOf("!aiVoiceApiHintsEnabled ->")
        val unsupported = value.indexOf("!apiVoiceHintsSupported ->")
        val on = value.indexOf("else -> stringResource(R.string.settings_auto_53)")
        assertTrue(inactive >= 0 && off > inactive && unsupported > off && on > unsupported)
        val color = row.substringAfter("valueColor = when {")
        assertTrue(color.indexOf("!aiVoiceActive -> FgoSettingsColors.value") >= 0)
        assertTrue(color.indexOf("apiVoiceHintsSupported && aiVoiceApiHintsEnabled -> FgoUiColors.success") >
            color.indexOf("!aiVoiceActive ->"))
        assertTrue(color.contains("else -> FgoSettingsColors.supporting"))
        assertFalse(row.contains("setAiVoiceApiHintsEnabled"))
    }

    @Test
    fun `voice settings collapses inactive playback without resetting expression preference`() {
        val voice = source("ui/screen/VoiceSettingsScreen.kt")
        val row = voice.substringAfter("title = stringResource(R.string.voice_auto_32),")
            .substringBefore("VoiceSettingsCard(")
        val group = voice.substringAfter("if (aiVoiceActive) {").substringBefore("VoiceMasterGenderIndicator(")
        assertTrue(group.contains("title = stringResource(R.string.voice_auto_32)"))
        assertTrue(row.contains("!apiVoiceHintsSupported && aiVoiceApiHintsEnabled ->"))
        assertTrue(row.contains("checked = effectiveApiVoiceHintsEnabled"))
        assertTrue(row.contains("enabled = apiVoiceHintsSupported && aiVoiceActive"))
        val beforeUserChange = row.substringBefore("onCheckedChange =")
        assertFalse(beforeUserChange.contains("setAiVoiceApiHintsEnabled"))
    }

    private fun source(relativePath: String): String = listOf(
        File("src/main/java/com/fgogotran/$relativePath"),
        File("app/src/main/java/com/fgogotran/$relativePath")
    ).first(File::isFile).readText()

    private fun function(source: String, name: String): String =
        Regex("(?m)^    (?:private )?(?:suspend )?fun ").split(source).drop(1)
            .first { it.startsWith("$name(") }
}
