package com.fgogotran.translation

import com.fgogotran.text.EmphasisText
import com.fgogotran.text.EmphasisRange
import com.fgogotran.text.KanaFold

import android.icu.text.Transliterator
import com.fgogotran.data.ApiSamplingSettings
import com.fgogotran.data.TranslationApiFormat
import com.fgogotran.data.TranslationApiProfile
import com.fgogotran.data.TranslationRequestOptions
import android.content.Context
import com.fgogotran.R
import com.fgogotran.data.SettingsRepository
import com.fgogotran.scriptmemory.ScriptMemory
import com.fgogotran.storylibrary.StoryChapterResolver
import com.fgogotran.storylibrary.DialogueSize
import com.fgogotran.localization.AppLanguageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import com.fgogotran.data.UserProfile
import com.fgogotran.diagnostic.DiagnosticBreadcrumbs
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.network.ApiEndpointPolicy
import com.fgogotran.terminology.CharacterNameEntity
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.TermDao
import com.fgogotran.terminology.TermEntity
import com.fgogotran.translation.assets.TranslationAssetStore
import com.fgogotran.util.FgoLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.text.Normalizer
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

@Serializable
data class ChatMessage(
    val role: String,
    val content: String
)

internal fun normalizeEscapedTranslationLineBreaks(
    sourceText: String,
    translatedText: String
): String {
    val sourceHasLineBreak = sourceText.any { it == '\n' || it == '\r' }
    if (!sourceHasLineBreak || '\\' !in translatedText) return translatedText

    return translatedText
        .replace("\\r\\n", "\n")
        .replace("\\n", "\n")
        .replace("\\r", "\n")
}

private val returnedRubyAnglePattern = Regex("""([^〈〉\s])〈([^〈〉]+)〉""")

internal fun cleanReturnedRubyMarkup(text: String): String {
    return returnedRubyAnglePattern.replace(text) { match ->
        val baseTail = match.groupValues[1]
        val reading = match.groupValues[2].trim()
        // The base has no start marker: compare the complete reading with its immediate prefix.
        val readingEnd = match.range.first + baseTail.length
        val readingStart = readingEnd - reading.length
        val repeatsBase = readingStart >= 0 &&
            text.regionMatches(readingStart, reading, 0, reading.length)
        if (reading.isBlank() || repeatsBase) baseTail else match.value
    }
}

data class TranslateResult(
    val translatedText: String,
    val backend: String,
    val cached: Boolean,
    val targetLocale: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
    val trustedForContext: Boolean = true,
    val isFailure: Boolean = false,
    /** The failure is a configuration problem (missing/invalid key or quota), not the network. */
    val isAuthFailure: Boolean = false,
    // Known status/error output is still rendered as before, but is not successful use.
    val countsAsUsage: Boolean = true,
    val dialogueSubtitleRows: List<String> = emptyList(),
    val emphasisRanges: List<EmphasisRange> = emptyList(),
    /**
     * Source line the answer came from, when a backend stores it verbatim.
     *
     * The chapter database stores the line exactly as the game renders it, so bilingual
     * display, history and the scene context use that instead of a damaged OCR reading.
     * Null for every backend that only has the OCR text, which keeps their behaviour
     * unchanged.
     */
    val sourceText: String? = null,
    internal val hasReviewedTraditionalName: Boolean = false
)

data class ApiSettingsTestResult(
    val translatedText: String,
    val ignoredSamplingParameters: List<String>
)

data class SceneTranslateInput @JvmOverloads constructor(
    val name: String?,
    val dialogue: String?,
    val choices: List<String>,
    val requestVoiceHint: Boolean = false,
    val previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
    val dialogueEmphasisRanges: List<EmphasisRange> = emptyList(),
    val choiceEmphasisRanges: List<List<EmphasisRange>> = emptyList()
)

data class SceneDialogueContext @JvmOverloads constructor(
    val sourceSpeakerName: String?,
    val translatedSpeakerName: String?,
    val sourceDialogue: String,
    val translatedDialogue: String?,
    val targetLocale: String,
    val dialogueSourceKey: String,
    val generalPreparedSourceDialogue: String? = null
)

internal fun buildPreviousSceneBilingualContextPrompt(
    contexts: List<SceneDialogueContext>
): String {
    if (contexts.isEmpty()) return ""
    return buildPromptSection(
        "reference_context",
        buildString {
            appendLine("Use only to understand the current line; never output or continue these scenes.")
            contexts.forEachIndexed { index, context ->
                if (index > 0) appendLine()
                appendLine("Scene ${index + 1}:")
                context.sourceSpeakerName?.takeIf(String::isNotBlank)?.let { sourceSpeaker ->
                    appendLine("Speaker JP: $sourceSpeaker")
                    appendLine("Speaker CN: ${context.translatedSpeakerName.orEmpty()}")
                }
                appendLine("JP: ${context.sourceDialogue}")
                append("CN: ${context.translatedDialogue.orEmpty()}")
            }
        }
    )
}

/**
 * Shared bound for descriptive and combined name-box labels such as `マシュ＆ダ・ヴィンチ`.
 */
internal const val NAME_BOX_MAX_TRANSLATED_LENGTH = 48

private const val COMBINED_NAME_MAX_TRANSLATED_LENGTH = NAME_BOX_MAX_TRANSLATED_LENGTH

private val nameBoxUncertaintyPattern = Regex("""\(\s*\?\s*\)""")

/** The existing name punctuation allowance, including source-supported parenthesized uncertainty. */
internal fun hasAllowedVisibleNamePunctuation(sourceText: String, translatedText: String): Boolean {
    val translated = translatedText.trim()
    if (translated.none { it in "\n\r。！？!?" }) return true
    if (translated.any { it in "\n\r。" }) return false

    val source = Normalizer.normalize(TextNormalizer.normalizeForTranslation(sourceText), Normalizer.Form.NFKC)
    val target = Normalizer.normalize(translated, Normalizer.Form.NFKC)
    val sourceUncertaintyCount = nameBoxUncertaintyPattern.findAll(source).count()
    val targetUncertaintyCount = nameBoxUncertaintyPattern.findAll(target).count()
    if (sourceUncertaintyCount != targetUncertaintyCount) return false

    // Remove matching uncertainty markers only from the validation view, never from rendered text.
    val sourceCore = nameBoxUncertaintyPattern.replace(source, "").trim()
    val targetCore = nameBoxUncertaintyPattern.replace(target, "").trim()
    if (targetCore.isBlank()) return false
    if (targetCore.none { it in "!?" }) return targetUncertaintyCount > 0

    // Preserve the previous single trailing !/? allowance, with width differences normalized.
    val sourceMark = sourceCore.lastOrNull()?.takeIf { it in "!?…" } ?: return false
    val targetMark = targetCore.lastOrNull()?.takeIf { it in "!?…" } ?: return false
    return sourceMark == targetMark && targetCore.dropLast(1).let { core ->
        core.isNotBlank() && core.none { it in "!?" }
    }
}

/**
 * Joins resolved combined-name parts with the separator of the target language.
 *
 * Chinese targets keep the full-width `＆` used by the game; other targets use ` & `.
 * Returns null when a part is blank or the result is too long, so the caller can fall back.
 */
internal fun composeCombinedCharacterName(parts: List<String>, targetLanguage: String): String? {
    val translatedParts = parts.map { it.trim() }
    if (translatedParts.isEmpty() || translatedParts.any { it.isBlank() }) return null
    val separator = if (SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
        SettingsRepository.TARGET_LANGUAGE_ENGLISH
    ) {
        " & "
    } else {
        "＆"
    }
    return translatedParts
        .joinToString(separator)
        .takeIf { it.length <= COMBINED_NAME_MAX_TRANSLATED_LENGTH }
}

data class SceneTranslateResult(
    val name: TranslateResult?,
    val dialogue: TranslateResult?,
    val choices: List<TranslateResult>,
    val voiceHint: VoiceLineHint? = null,
    val generalPreparedSourceDialogue: String? = null,
    /**
     * The dialogue line missed the chapter pack and was sent through the API fallback.
     */
    val storyFallback: Boolean = false,
    /**
     * The overlay must draw this warning in the dialogue box instead of a translation.
     *
     * Set when the chapter is known not to be in the pack (three misses in a row): the
     * reader sees the warning on that line and every following miss until a pack line
     * resolves and clears the state.
     */
    val warning: TranslateResult? = null,
    /**
     * Render size the chapter pack attached to the dialogue line that answered.
     *
     * Only the dialogue box follows it; the name plate, the bilingual original
     * text, and history keep their fixed sizes.
     */
    val dialogueSize: DialogueSize = DialogueSize.NORMAL,
    /**
     * The result came from a chapter pack lookup, with optional API translations for missed choices.
     *
     * A pack miss is a normal outcome, not a failed render: the surface keeps the game's
     * own text and never shows a warning, so the caller must not treat a blank line or a
     * blank choice as a reason to retry or notify.
     */
    val chapterPack: Boolean = false
)

internal const val GENERAL_HANT_REFERENCE_POLICY_VERSION = "general-hant-reference-v1"

// A batch can share one Master note across all its choices, including rows without the title.
internal fun choiceCacheVersion(choiceBatch: Boolean, general: Boolean, playerGender: String): String = when {
    !choiceBatch -> ""
    general && playerGender == SettingsRepository.PLAYER_GENDER_FEMALE -> "choice-batch-v2"
    else -> "choice-batch-v1"
}

/** Scopes cached general player-choice translations to their on-screen dialogue and sibling choices. */
internal fun choiceSceneContextCacheVersion(
    general: Boolean,
    choiceBatch: Boolean,
    sceneDialogue: String?,
    siblingChoices: List<String>
): String {
    if (!general || !choiceBatch) return ""
    val normalizedDialogue = sceneDialogue
        ?.let(EmphasisText::plain)
        ?.let(TextNormalizer::normalizeForTranslation)
        ?.trim()
        .orEmpty()
    val normalizedSiblings = siblingChoices
        .map { TextNormalizer.normalizeForTranslation(EmphasisText.plain(it)).trim() }
        .filter(String::isNotEmpty)
    if (normalizedDialogue.isEmpty() && normalizedSiblings.isEmpty()) return ""
    val material = buildString {
        append("dialogue=")
        append(normalizedDialogue)
        append('\u001F')
        append("siblings=")
        append(normalizedSiblings.joinToString("\u001E"))
    }
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(material.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(16)
    return "choice-scene-ctx-v1:$digest"
}

private fun normalizeGlossaryCollisionKey(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace('一', 'ー')
        .filterNot { ch ->
            ch.isWhitespace() || ch in setOf(
                '・', '･', '·', '•', '.', ',', '，', '、', '。', '!',
                '?', '！', '？', ':', '：', ';', '；', '"', '\'',
                '“', '”', '‘', '’', '「', '」', '『', '』', '(',
                ')', '（', '）', '[', ']', '【', '】', '{', '}',
                '〈', '〉', '《', '》', '<', '>', '/', '\\', '|'
            )
        }
        .lowercase(Locale.ROOT)

/** Scoped cache version applied only when a general request hits a player-name/glossary collision. */
internal fun playerNameCollisionCacheVersion(
    general: Boolean,
    playerName: String,
    sourceTexts: List<String>,
    glossaryFingerprint: String
): String {
    if (!general) return ""
    val normalizedPlayer = TextNormalizer.normalizeForTranslation(playerName)
    if (normalizedPlayer.length < 2) return ""
    val playerKey = normalizeGlossaryCollisionKey(normalizedPlayer)
    if (playerKey.length < 2) return ""
    val plainSources = sourceTexts.map(EmphasisText::plain)
    if (plainSources.none { normalizeGlossaryCollisionKey(it).contains(playerKey) }) return ""
    if (playerKey == normalizeGlossaryCollisionKey("マスター")) {
        return "player-term-collision-v1"
    }
    if (glossaryFingerprint.isBlank()) return ""
    val termPart = glossaryFingerprint.substringBefore("|name-hints=")
    val hintsPart = glossaryFingerprint.substringAfter("|name-hints=", "")
    val termSources = termPart.split('\u001F').asSequence()
        .filter(String::isNotBlank)
        .flatMap { entry ->
            val jpTerm = entry.substringBefore('→')
            val rawAliases = entry.substringAfterLast('|', "")
            val aliasList = rawAliases.trim('[', ']').split(',')
                .map { it.trim('"', ' ', '\t', '\r', '\n') }
                .filter(String::isNotBlank)
            sequenceOf(jpTerm) + aliasList.asSequence()
        }
    val hintSources = hintsPart.split(';').asSequence()
        .filter(String::isNotBlank)
        .map { it.substringBefore('=') }
    val collides = (termSources + hintSources).any { candidate ->
        normalizeGlossaryCollisionKey(TextNormalizer.normalizeForTranslation(candidate)) == playerKey
    }
    return if (collides) "player-term-collision-v1" else ""
}

/** Bump when shared Chinese postprocessing changes cached output, independently of prompts. */
internal const val CHINESE_POSTPROCESSING_CACHE_VERSION = "chinese-postprocessing-v1"

/** Apply one output-policy version to Chinese results; retain existing model/language namespaces. */
internal fun extendChinesePostprocessingCacheMaterial(
    material: List<String>,
    targetLanguage: String
): List<String> = when (SettingsRepository.normalizeTargetLanguage(targetLanguage)) {
    SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
    SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> material + CHINESE_POSTPROCESSING_CACHE_VERSION
    else -> material
}

/** Preserve legacy, Hans, and English keys; Hant references get their own versioned namespace. */
internal fun extendGeneralPromptCacheMaterial(
    legacyMaterial: List<String>,
    general: Boolean,
    resolvedSpeaker: String = "",
    speakerGender: String = "",
    targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
    traditionalGlossaryIdentity: String = "",
    referenceMarkSources: List<String> = emptyList()
): List<String> {
    if (!general) return legacyMaterial
    val material = legacyMaterial + listOf("general-response-contract-v1", resolvedSpeaker, speakerGender) +
        if (referenceMarkSources.any(GeneralReferenceMarkPolicy::containsRun))
            listOf(GeneralReferenceMarkPolicy.CACHE_VERSION) else emptyList()
    return if (SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
        SettingsRepository.TARGET_LANGUAGE_TRADITIONAL
    ) {
        material + listOf("target=zh-Hant", GENERAL_HANT_REFERENCE_POLICY_VERSION) +
            listOf(traditionalGlossaryIdentity).filter(String::isNotBlank)
    } else {
        material
    }
}

data class VoiceLineHint(
    val styles: List<String> = emptyList(),
    val dragonStyles: List<String> = emptyList(),
    val intensity: Double? = null,
    val rate: Int? = null,
    val pitch: Int? = null,
    val pause: Int? = null,
    val confidence: Double? = null,
    val targetVoiceNames: Set<String> = emptySet()
)

/**
 * Orchestrates Japanese-to-Chinese/English translation with cache, glossary injection,
 * and provider-specific API calls.
 */
@Singleton
class Translator @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val userProfile: UserProfile,
    private val termDao: TermDao,
    private val localGlossaryDao: LocalGlossaryDao,
    private val promptBuilder: PromptBuilder,
    private val characterContextRepository: CharacterContextRepository,
    private val translationAssetStore: TranslationAssetStore,
    private val cacheDb: TranslationCacheDb,
    private val diagnosticEventStore: DiagnosticEventStore,
    private val scriptMemory: ScriptMemory,
    private val storyChapterResolver: StoryChapterResolver,
    @ApplicationContext private val context: Context
) {
    /** Placeholder text is drawn into the overlay bitmap, so resolve it with the app UI language. */
    private fun localizedTranslationText(resId: Int, vararg args: Any): String =
        AppLanguageManager.wrap(context).getString(resId, *args)

    private val httpClient = HttpClient {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = TRANSLATION_CONNECT_TIMEOUT_MS
            socketTimeoutMillis = TRANSLATION_SOCKET_TIMEOUT_MS
            requestTimeoutMillis = TRANSLATION_REQUEST_TIMEOUT_MS
        }
        install(ContentNegotiation) {
            json(Json {
                ignoreUnknownKeys = true
                isLenient = true
            })
        }
    }
    private val localApiRequestMutex = Mutex()
    private val unsupportedSamplingParameters = ConcurrentHashMap.newKeySet<String>()

    private val cacheDao = cacheDb.cacheDao()
    private val tag = "Translator"
    private val responseJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private var cachedRuntimeConfig: RuntimeConfig? = null
    private var cachedRuntimeConfigAt = 0L
    private var cachedTermRows: List<TermEntity>? = null
    private var cachedTerms: List<TermEntity>? = null
    private val characterGenderLookup = CharacterGenderLookup(
        loadCharacters = ::loadCharacterNames,
        lookupKeys = ::characterLookupKeys,
        canonicalKey = ::normalizeNameLookup,
        normalizeGender = ::normalizeCharacterGender
    )
    private var cachedTermSourceLookup: Map<String, String> = emptyMap()
    private var cachedCharacterSourceLookup: Map<String, String> = emptyMap()
    @Volatile private var localCharacterOverrideKeys: Set<String> = emptySet()
    @Volatile private var traditionalGlossaryCache: TraditionalGlossaryOverrides? = null

    private fun traditionalGlossary(): TraditionalGlossaryOverrides {
        traditionalGlossaryCache?.let { return it }
        synchronized(this) {
            traditionalGlossaryCache?.let { return it }
            val input = translationAssetStore.open(TranslationAssetStore.TRADITIONAL_GLOSSARY)
            val loaded = if (input == null) {
                FgoLogger.info(tag, "Traditional glossary asset is not installed yet")
                TraditionalGlossaryOverrides.EMPTY
            } else {
                runCatching {
                    input.bufferedReader(Charsets.UTF_8).use { reader ->
                        TraditionalGlossaryOverrides.parse(reader.lineSequence(), ::normalizeNameLookup)
                    }
                }.onFailure {
                    FgoLogger.warn(tag, "Failed to load traditional glossary overrides", it)
                }.getOrDefault(TraditionalGlossaryOverrides.EMPTY)
            }
            traditionalGlossaryCache = loaded
            return loaded
        }
    }

    fun reloadTraditionalGlossary() {
        traditionalGlossaryCache = null
    }
    private var cachedTermLookup: Map<String, String>? = null
    private var cachedTermLookupEn: Map<String, String>? = null
    private var cachedCharacterNameLookup: Map<String, String>? = null
    private var cachedCharacterNameLookupEn: Map<String, String>? = null
    private var cachedCharacterNameVariants: List<NormalizedCharacterNameVariant>? = null
    private val glossaryOcrCorrector = GlossaryOcrCorrectorCache(::getCachedCharacterNames, ::getCachedTerms)
    internal var retryDelayAction: suspend (Long) -> Unit = { delay(it) }
    private val memoryCacheLock = Any()
    private val memoryTranslationCache = object : LinkedHashMap<String, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean {
            return size > MEMORY_TRANSLATION_CACHE_MAX_ENTRIES
        }
    }

    fun clearGlossaryCache() {
        cachedRuntimeConfig = null
        cachedRuntimeConfigAt = 0L
        cachedTermRows = null
        cachedTermLookup = null
        cachedTermSourceLookup = emptyMap()
        cachedTermLookupEn = null
        clearCharacterNameCaches()
        FgoLogger.info(tag, "Glossary and memory translation cache cleared")
    }

    suspend fun clearTranslationCache(): Int {
        val clearedCount = cacheDao.count()
        cacheDao.clearAll()
        synchronized(memoryCacheLock) {
            memoryTranslationCache.clear()
        }
        FgoLogger.info(tag, "Translation cache cleared: $clearedCount rows")
        return clearedCount
    }

    suspend fun testApiSettings(
        profile: TranslationApiProfile,
        confirmedOrigin: String? = null
    ): ApiSettingsTestResult {
        val validated = profile.resolved()
        val normalizedBackend = validated.backend
        validated.requireCredentialConfirmation(
            settingsRepository.getApiProfile(normalizedBackend), confirmedOrigin
        )
        val config = RuntimeConfig(
            backend = normalizedBackend,
            apiKey = validated.apiKey,
            apiBaseUrl = validated.endpoint,
            apiModel = validated.model,
            playerName = "",
            playerGender = SettingsRepository.DEFAULT_PLAYER_GENDER,
            cacheEnabled = false,
            targetLanguage = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
            glossaryCacheKey = "api-test",
            samplingSettings = validated.sampling,
            requestOptions = validated.requestOptions
        )
        if (config.requiresApiKey && config.apiKey.isBlank()) {
            throw IllegalStateException("API Key is empty")
        }
        FgoLogger.info(
            tag,
            "API test config: backend=${config.backend}, model=${config.apiModel}, " +
                "origin=${ApiEndpointPolicy.origin(config.apiBaseUrl)}"
        )

        val normalizedText = TextNormalizer.normalizeForTranslation(API_TEST_JAPANESE_TEXT)
        val matchedTerms = try {
            val allTerms = getCachedTerms()
            filterDialogueMatchedTerms(
                promptBuilder.extractTermMatches(normalizedText, allTerms, config.targetLanguage)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "API test RAG term lookup failed, continuing without glossary", e)
            emptyList()
        }
        val useSakuraPrompt = usesSakuraPrompt(config)
        val protectedInput = preparePromptText(normalizedText)
        val matchedGlossaryEntries = buildMatchedGlossaryEntries(
            sourceText = normalizedText,
            matchedTerms = matchedTerms,
            playerName = config.playerName,
            playerGender = config.playerGender,
            targetLanguage = promptTargetLanguage(config),
            useTraditionalOverrides = usesTraditionalOverrides(config)
        )
        val promptContext = promptBuilder.buildPromptContext(
            outputFormat = PromptOutputFormat.PLAIN_TEXT,
            sourceText = protectedInput.text,
            targetLanguage = promptTargetLanguage(config),
            playerName = config.playerName,
            playerGender = config.playerGender,
            playerReferenceText = normalizedText
        )
        val promptGlossaryEntries = TranslationGlossaryBuilder.build(
            sourceText = normalizedText,
            context = promptContext,
            matchedEntries = matchedGlossaryEntries,
            currentSpeaker = "",
            includeCurrentSpeaker = false
        )
        logGeneralPromptGlossary(config, promptGlossaryEntries)
        val messages = listOf(
                ChatMessage(
                    "system",
                    if (useSakuraPrompt) {
                        SakuraPromptBuilder.buildSystemPrompt()
                    } else {
                        promptBuilder.buildSystemPrompt(promptContext)
                    }
                ),
                ChatMessage(
                    "user",
                    if (useSakuraPrompt) {
                        SakuraPromptBuilder.buildSingleRequest(
                            japaneseText = protectedInput.text,
                            previousDialogueContexts = emptyList(),
                            currentSpeaker = "",
                            context = promptContext,
                            glossaryEntries = matchedGlossaryEntries
                        ).userPrompt
                    } else {
                        buildSingleUserPrompt(
                            japaneseText = protectedInput.text,
                            choiceTexts = emptyList(),
                            glossaryEntries = promptGlossaryEntries
                        )
                    }
                )
            )
        val response = try {
            callTranslationBackend(
                config = config,
                messages = messages,
                maxTokens = API_TEST_MAX_TOKENS,
                promptKind = "api_test"
            ).trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { recordTranslationApiFailure(config, e, "api_test", attemptsUsed = 1) }
            throw e
        }
        FgoLogger.debug(tag, "API test model content: ${apiResponseLogSample(response)}")
        if (response.isBlank()) {
            throw IllegalStateException("API returned an empty response")
        }
        val restoredResponse = restoreProtectedTranslation(
            response,
            protectedInput
        )
        var translated = restoredResponse?.let {
            sanitizeModelTranslationForMode(
                sourceText = normalizedText,
                translatedText = it,
                config = config,
                cropMode = false,
                allowPlainLineResult = useSakuraPrompt
            ).trim()
        }.orEmpty()
        FgoLogger.debug(tag, "API test sanitized content: ${apiResponseLogSample(translated)}")
        if (translated.isBlank() && restoredResponse != null) {
            throw IllegalStateException("API returned an empty translation")
        }
        val initialSafety = restoredResponse?.let {
            classifyTranslationSafety(
                normalizedText,
                translated,
                config.playerName
            )
        } ?: TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
        if (initialSafety.status != TranslationSafetyStatus.OK) {
            logUnsafeTranslationSafety("API test response needs repair", initialSafety)
            FgoLogger.warn(tag, "API test response looked unsafe/untranslated; trying strict retry")
            val repairOutcome = retryUntranslatedSingle(
                config = config,
                playerName = config.playerName,
                normalizedText = normalizedText,
                normalizedChoices = emptyList(),
                protectedInput = protectedInput,
                badTranslation = translated,
                badSafety = initialSafety,
                maxTokens = API_TEST_MAX_TOKENS,
                glossaryEntries = matchedGlossaryEntries,
                generalInitialMessages = messages.takeUnless { useSakuraPrompt }
            )
            translated = when (repairOutcome) {
                is TranslationRepairOutcome.Repaired -> repairOutcome.result.text.trim()
                is TranslationRepairOutcome.ApiFailure -> throw repairOutcome.error
                TranslationRepairOutcome.Empty -> ""
            }
            FgoLogger.debug(tag, "API test retry content: ${apiResponseLogSample(translated)}")
            if (translated.isBlank() ||
                classifyTranslationSafety(
                    normalizedText,
                    translated,
                    config.playerName
                ).status != TranslationSafetyStatus.OK
            ) {
                throw IllegalStateException("API returned untranslated Japanese")
            }
        }
        val promptTarget = promptTargetLanguage(config)
        if (!hasTargetScript(translated, promptTarget)) {
            throw IllegalStateException(
                "API returned no ${targetLanguagePromptLabel(promptTarget)} text"
            )
        }
        FgoLogger.info(
            tag,
            "API test succeeded: backend=$normalizedBackend, model=${config.apiModel}, responseLen=${translated.length}"
        )
        return ApiSettingsTestResult(
            translatedText = translated,
            ignoredSamplingParameters = ignoredSamplingParameters(config).toList()
        )
    }

    suspend fun testVoiceHint(
        speakerName: String,
        dialogue: String,
        voiceHintContext: VoiceHintContext?
    ): VoiceLineHint? {
        return requestVoiceHint(speakerName, dialogue, voiceHintContext)
    }

    suspend fun requestVoiceHint(
        speakerName: String,
        dialogue: String,
        voiceHintContext: VoiceHintContext?
    ): VoiceLineHint? {
        if (voiceHintContext == null) return null
        val config = getRuntimeConfig()
        if (!SettingsRepository.readTextAvailableFor(config.targetLanguage)) {
            FgoLogger.debug(
                tag,
                "Voice hint skipped: no read text for target=${config.targetLanguage}"
            )
            return null
        }
        if (!supportsApiVoiceHintsForModel(config.apiModel)) {
            FgoLogger.debug(
                tag,
                "Voice hint skipped: Sakura uses local expression rules"
            )
            return null
        }
        if (config.requiresApiKey && config.apiKey.isBlank()) {
            throw IllegalStateException("API Key is empty")
        }
        val cleanSpeakerName = TextNormalizer.normalizeForTranslation(speakerName)
            .take(VOICE_HINT_SPEAKER_MAX_CHARS)
        val cleanDialogue = TextNormalizer.normalizeForTranslation(EmphasisText.plain(dialogue))
            .take(VOICE_HINT_DIALOGUE_MAX_CHARS)
        if (!TextNormalizer.hasTranslatableContent(cleanDialogue)) return null

        FgoLogger.info(tag, "Calling ${config.backend} API for voice hint only")
        val rawResult = callTranslationBackend(
            config = config,
            messages = listOf(
                ChatMessage(
                    "system",
                    "You create Azure TTS acting hints for Fate/Grand Order dialogue. Return valid JSON only."
                ),
                ChatMessage(
                    "user",
                    buildVoiceHintPrompt(
                        speakerName = cleanSpeakerName,
                        dialogue = cleanDialogue,
                        voiceHintContext = voiceHintContext
                    )
                )
            ),
            maxTokens = VOICE_HINT_TEST_MAX_TOKENS,
            promptKind = "voice_hint"
        ).trim()
        if (rawResult.isBlank()) {
            throw IllegalStateException("API returned an empty response")
        }
        FgoLogger.debug(tag, "Voice hint model content: ${apiResponseLogSample(rawResult)}")
        return parseSceneResult(
            rawResult = rawResult,
            expectName = false,
            expectDialogue = false,
            expectedChoiceCount = 0,
            expectVoiceHint = true,
            voiceHintContext = voiceHintContext
        ).voiceHint
    }

    suspend fun completeUtilityPrompt(
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = UTILITY_PROMPT_MAX_TOKENS
    ): String {
        val config = getRuntimeConfig()
        if (config.requiresApiKey && config.apiKey.isBlank()) {
            throw IllegalStateException("API Key is empty")
        }
        return callTranslationBackend(
            config = config,
            messages = listOf(
                ChatMessage("system", systemPrompt),
                ChatMessage("user", userPrompt)
            ),
            maxTokens = maxTokens,
            promptKind = "utility"
        ).trim()
    }

    private fun clearCharacterNameCaches() {
        glossaryOcrCorrector.clear()
        cachedTerms = null
        characterGenderLookup.clear()
        cachedCharacterNameLookup = null
        cachedCharacterSourceLookup = emptyMap()
        localCharacterOverrideKeys = emptySet()
        cachedCharacterNameLookupEn = null
        cachedCharacterNameVariants = null
        synchronized(memoryCacheLock) {
            memoryTranslationCache.clear()
        }
    }

    private data class RuntimeConfig(
        val backend: String,
        val apiKey: String,
        val apiBaseUrl: String,
        val apiModel: String,
        val playerName: String,
        val playerGender: String,
        val cacheEnabled: Boolean,
        val targetLanguage: String,
        val glossaryCacheKey: String,
        val samplingSettings: ApiSamplingSettings,
        val requestOptions: TranslationRequestOptions
    ) {
        val requiresApiKey: Boolean
            get() = SettingsRepository.requiresApiKey(backend)
    }

    private data class EffectiveApiSampling(
        val temperature: Double? = null,
        val topP: Double? = null,
        val doSample: Boolean? = null
    ) {
        val parameterNames: Set<String>
            get() = listOfNotNull(
                temperature?.let { "temperature" },
                topP?.let { "top_p" },
                doSample?.let { "do_sample" }
            ).toSet()

        val parameterIdentity: String
            get() = parameterNames.joinToString("+")

        val logSummary: String
            get() = listOfNotNull(
                temperature?.let { "temperature=$it" },
                topP?.let { "top_p=$it" },
                doSample?.let { "do_sample=$it" }
            ).joinToString(",").ifBlank { "provider-default" }

        fun without(parameters: Set<String>): EffectiveApiSampling {
            if (parameters.isEmpty()) return this
            return EffectiveApiSampling(
                temperature = temperature.takeUnless { "temperature" in parameters },
                topP = topP.takeUnless { "top_p" in parameters },
                doSample = doSample.takeUnless { "do_sample" in parameters }
            )
        }
    }

    private data class CharacterNameVariant(
        val jpName: String,
        val cnName: String,
        val enName: String = "",
        val canonicalSource: String = jpName
    )

    private data class NormalizedCharacterNameVariant(
        val jpName: String,
        val cnName: String,
        val enName: String,
        val lookupKey: String,
        val cnLookupKey: String,
        val enLookupKey: String,
        val canonicalSource: String
    )

    private data class CharacterNameState(
        val baseName: String,
        val stateText: String
    )

    private enum class TranslationSafetyStatus {
        OK,
        PARTIAL_KANA_LEAK,
        PROMPT_ECHO,
        UNTRANSLATED
    }

    private data class TranslationSafetyResult(
        val status: TranslationSafetyStatus,
        val kanaTokens: List<String> = emptyList(),
        val kanaCount: Int = 0,
        val cjkCount: Int = 0,
        val meaningfulCount: Int = 0
    )

    private data class TranslationRepairResult(
        val text: String,
        val safety: TranslationSafetyResult
    )

    private sealed class TranslationRepairOutcome {
        data class Repaired(val result: TranslationRepairResult) : TranslationRepairOutcome()
        object Empty : TranslationRepairOutcome()
        data class ApiFailure(val error: Exception) : TranslationRepairOutcome()
    }

    companion object {
        /** Sakura is a translation specialist and does not reliably follow the voice-hint JSON contract. */
        fun supportsApiVoiceHintsForModel(apiModel: String): Boolean =
            !SakuraPromptBuilder.matchesModel(apiModel)

        private const val RUNTIME_CONFIG_CACHE_TTL_MS = 60_000L
        private const val MEMORY_TRANSLATION_CACHE_MAX_ENTRIES = 256
        /**
         * Cache-miss reason codes: they make "why did this line miss" readable straight from the
         * log instead of a bare "Cache miss".
         */
        private const val CACHE_MISS_DISABLED = "cache_disabled"
        private const val CACHE_MISS_REFRESH_REQUESTED = "refresh_requested"
        private const val CACHE_MISS_KEY_NOT_FOUND = "key_not_found"
        private const val CACHE_MISS_CACHED_EMPTY = "cached_empty"
        private const val CACHE_MISS_CACHED_UNSAFE = "cached_unsafe"
        private const val TRANSLATION_CONNECT_TIMEOUT_MS = 10_000L
        private const val TRANSLATION_SOCKET_TIMEOUT_MS = 20_000L
        private const val TRANSLATION_REQUEST_TIMEOUT_MS = 20_000L
        private const val LOCAL_API_SOCKET_TIMEOUT_MS = 90_000L
        private const val LOCAL_API_REQUEST_TIMEOUT_MS = 90_000L
        private const val CHAT_COMPLETION_MAX_TOKENS = 256
        private const val API_TEST_MAX_TOKENS = 96
        private const val VOICE_HINT_TEST_MAX_TOKENS = 96
        private const val VOICE_HINT_SPEAKER_MAX_CHARS = 80
        private const val VOICE_HINT_DIALOGUE_MAX_CHARS = 320
        private const val UTILITY_PROMPT_MAX_TOKENS = 128
        private const val API_TEST_JAPANESE_TEXT = "マスター、カルデアに戻りましょう。"
        private const val DIALOGUE_TRANSLATION_MAX_TOKENS = 256
        private const val BATCH_TRANSLATION_MAX_TOKENS = 384
        private const val SCENE_DIALOGUE_WITH_VOICE_HINT_SHORT_MAX_TOKENS = 256
        private const val SCENE_DIALOGUE_WITH_VOICE_HINT_LONG_MAX_TOKENS = 384
        private const val SCENE_DIALOGUE_WITH_VOICE_HINT_SHORT_CHAR_LIMIT = 120
        private const val SCENE_TRANSLATION_MAX_TOKENS = 704
        private const val SCENE_CONTEXT_CACHE_POLICY_VERSION = "scene-context-bilingual-v8"
        private const val CURRENT_SPEAKER_CONTEXT_MAX_CHARS = 160
        private const val SCENE_DIALOGUE_CONTEXT_MAX_CHARS = 320
        private const val MAX_TRANSLATION_API_ATTEMPTS = 3
        private const val UNTRANSLATED_FALLBACK = ""
                private const val MASKED_TEXT_BACKEND = "masked-source"
        private const val MASKED_TEXT_MIN_TRANSLATABLE_CHARS = 4
        private const val LOG_SAMPLE_MAX_CHARS = 120
        private const val API_RESPONSE_LOG_SAMPLE_MAX_CHARS = 500
        private const val PARTIAL_KANA_MIN_CJK_CHARS = 6
        private const val PARTIAL_KANA_MAX_KANA_CHARS = 14
        private const val PARTIAL_KANA_MAX_PERCENT = 35
        private const val SOURCE_COPY_MIN_CHARS = 12
        private const val PLAYER_NAME_OCR_MIN_LOOKUP_LENGTH = 4
        private const val PLAYER_NAME_OCR_MAX_LOOKUP_LENGTH = 16
        private const val NAME_STATE_MAX_SOURCE_LENGTH = 24
        private const val NAME_STATE_MAX_TRANSLATED_LENGTH = 18
        private const val NAME_WITH_STATE_MAX_TRANSLATED_LENGTH = NAME_BOX_MAX_TRANSLATED_LENGTH
        private const val COMBINED_NAME_MAX_PARTS = 4
        private const val VOICE_HINT_NULL_EXAMPLE =
            """{"voice_hint":null}"""
        private val PROMPT_ECHO_STRONG_MARKERS = listOf(
            "你是一个轻小说翻译模型",
            "将下面的日文文本翻译成中文：",
            "将下面的日文文本根据对应关系和备注翻译成中文：",
            "根据以下术语表",
            "根據以下術語表",
            "上文（勿输出）",
            "上文（勿輸出）",
            "选项参考（勿输出）",
            "選項參考（勿輸出）",
            "重新翻译当前日文",
            "重新翻譯當前日文",
            "只供理解，不要翻译",
            "只供理解，不要翻譯",
            "<current_input>",
            "</current_input>",
            "<output_contract>",
            "</output_contract>",
            "<reference_context>",
            "</reference_context>",
            "Current Japanese:",
            "Current Japanese rows:",
            "Current scene:",
            "Required output:",
            "当前日文：",
            "當前日文：",
            "当前日语：",
            "當前日語：",
            "所需输出：",
            "所需輸出："
        )
        private val PROMPT_ECHO_SECTION_MARKERS = listOf(
            "说话人：",
            "說話人：",
            "角色：",
            "术语：",
            "術語：",
            "规则：",
            "規則：",
            "要求：",
            "翻译：",
            "翻譯：",
            "翻译人名：",
            "翻譯人名：",
            "翻译选项",
            "翻譯選項",
            "翻译战斗字幕：",
            "翻譯戰鬥字幕：",
            "翻译OCR：",
            "翻譯OCR：",
            "逐行翻译：",
            "逐行翻譯："
        )
        private val PROMPT_ECHO_LEADING_MARKERS = listOf(
            "翻译人名：",
            "翻譯人名：",
            "翻译选项",
            "翻譯選項",
            "翻译战斗字幕：",
            "翻譯戰鬥字幕：",
            "翻译OCR：",
            "翻譯OCR：",
            "逐行翻译：",
            "逐行翻譯："
        )
        private val PROMPT_ECHO_JSON_KEY_PATTERN = Regex(
            """[\"“”](?:dialogue_jp|name_jp|player_choice_jp|player_choices_jp|items_jp|ocr_rows_jp|對話日文|对话日文|對話文本|对话文本)[\"“”]\s*:""",
            RegexOption.IGNORE_CASE
        )
        private val PROMPT_ECHO_XML_SECTION_PATTERN = Regex(
            """</?(?:translation_task|active_rules|output_contract|current_input|reference_context|speaker_context|matched_glossary|choice_context|previous_draft)>""",
            RegexOption.IGNORE_CASE
        )
        private val AMBIGUOUS_DIALOGUE_CHARACTER_LOOKUPS = setOf("ロマン")
        private val maskedSourceIgnoredChars = setOf(
            '、', '。', '，', '．', '.', ',', '・', '･', '·', '：', ':',
            '；', ';', '！', '!', '？', '?', '…', '‥', '—', '―', '–',
            '-', 'ー', '─', '━', '～', '~', '「', '」', '『', '』',
            '（', '）', '(', ')', '[', ']', '【', '】', '〈', '〉',
            '《', '》', '"', '\'', '“', '”', '‘', '’', '/', '\\', '|'
        )
        private val nameSanHonorificPattern =
            Regex("([\\p{IsHan}\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})さん")
        private val nameKunHonorificPattern =
            Regex("([\\p{IsHan}\\u3040-\\u309F\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})くん")
        private val nameChanHonorificPattern =
            Regex("([\\p{IsHan}\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})ちゃん")
        private val nameTanHonorificPattern =
            Regex("([\\p{IsHan}\\u3040-\\u309F\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})たん")
        private val nameTyaHonorificPattern =
            Regex("([\\p{IsHan}\\u3040-\\u309F\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})てゃ")
        private val nameCchiHonorificPattern =
            Regex("([\\p{IsHan}\\u3040-\\u309F\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})っち")
        private val nameSamaHonorificPattern =
            Regex("([\\p{IsHan}\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})様")
        private val nameTonoHonorificPattern =
            Regex("([\\p{IsHan}\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})殿")
        private val nameShiHonorificPattern =
            Regex("([\\p{IsHan}\\u30A0-\\u30FF\\uFF66-\\uFF9DA-Za-z0-9_・ー〇○-]{1,32})氏")
        private val wrongSanHonorificSuffixes =
            listOf("先生", "小姐", "女士", "大人", "阁下", "閣下", "君", "酱", "醬", "宝", "寶")
        private val wrongKunHonorificSuffixes =
            listOf("同学", "先生", "小姐", "女士", "大人", "阁下", "閣下", "桑", "酱", "醬", "宝", "寶")
        private val wrongChanHonorificSuffixes =
            listOf("小妹妹", "妹妹", "小姐", "同学", "亲", "親", "桑", "君", "大人", "阁下", "閣下", "宝", "寶")
        private val wrongTanHonorificSuffixes =
            listOf("酱", "醬", "小妹妹", "妹妹", "小姐", "同学", "亲", "親", "桑", "君", "大人", "宝", "寶")
        private val wrongTyaHonorificSuffixes =
            listOf("宝宝", "寶寶", "宝贝", "寶貝", "酱", "醬", "炭", "桑", "君", "大人", "阁下", "閣下", "様", "殿", "氏")
        private val wrongCchiHonorificSuffixes =
            listOf("阁下", "閣下", "大人", "酱", "醬", "炭", "桑", "君", "様", "殿", "氏", "宝", "寶", "小")
        private val wrongSamaHonorificSuffixes =
            listOf("阁下", "閣下", "先生", "小姐", "女士", "同学", "桑", "君", "酱", "醬", "宝", "寶", "殿", "様")
        private val wrongTonoHonorificSuffixes =
            listOf("大人", "先生", "小姐", "女士", "同学", "桑", "君", "酱", "醬", "宝", "寶", "殿", "様")
        private val wrongShiHonorificSuffixes =
            listOf("先生", "小姐", "女士", "大人", "阁下", "閣下", "桑", "君", "酱", "醬", "宝", "寶")
        private val leakedMasterTitlePattern = Regex("(?i)\\bmaster\\b|マスター")
        private val standaloneMasterTitleWrongSuffixes = listOf("御主人", "主人", "大师")
        private val standaloneJapaneseAddressSourcePattern =
            Regex("""あなた|貴方|あんた|お前|おまえ|貴様|汝|そなた|其方|お主|てめえ?|卿""")
        private val leakedStandaloneAddressWordPattern =
            Regex("""貴方|贵方|貴様|贵样""")
        private val honorificExceptionPhrases = PromptBuilder.HONORIFIC_EXCEPTION_PHRASES
        private const val NAME_HONORIFIC_SAN_TARGET_SUFFIX = "桑"
        private const val NAME_HONORIFIC_KUN_TARGET_SUFFIX = "君"
        private const val NAME_HONORIFIC_CHAN_TARGET_SUFFIX = "酱"
        private const val NAME_HONORIFIC_TAN_TARGET_SUFFIX = "炭"
        private const val NAME_HONORIFIC_TYA_TARGET_SUFFIX = "宝"
        private const val NAME_HONORIFIC_CCHI_TARGET_PREFIX = "小"
        private const val NAME_HONORIFIC_SAMA_TARGET_SUFFIX = "大人"
        private const val NAME_HONORIFIC_TONO_TARGET_SUFFIX = "阁下"
        private const val NAME_HONORIFIC_SHI_TARGET_SUFFIX = "氏"
        private const val MASTER_TITLE_SOURCE = "マスター"
        private const val MASTER_TITLE_OFFICIAL = "御主"
        private val malformedProtectedTokenPattern =
            Regex("__FGO(?:TERM|PLAYER)_([^_\\s]{1,64})(?:_(PLURAL|SAN|KUN|CHAN|TAN|TYA|CCHI|SAMA|TONO|SHI|MASTER))?__")
        private val anyProtectedTokenPattern =
            Regex("__FGO(?:TERM|PLAYER)_[^\\s]{1,96}__")
        private val protectedTokenNumericVariantBodyPattern =
            Regex("\\d+_(PLURAL|SAN|KUN|CHAN|TAN|TYA|CCHI|SAMA|TONO|SHI|MASTER)")
        private val protectedTokenMarkerBodies = setOf(
            "MASTER",
            "PLAYER",
            "PLURAL",
            "SAN",
            "KUN",
            "CHAN",
            "TAN",
            "TYA",
            "CCHI",
            "SAMA",
            "TONO",
            "SHI"
        )
    }

    private fun formatUserFacingApiError(error: Exception): String {
        if (error is ApiOutputLimitException) {
            return runCatching { localizedTranslationText(R.string.api_error_output_limit) }
                .getOrDefault(error.message?.trim()?.takeIf(String::isNotBlank) ?: "模型输出超出上限")
        }
        if (error is HttpRequestTimeoutException || error.message?.contains("timeout", ignoreCase = true) == true) {
            return "请求超时，请稍后重试或更换模型"
        }
        return error.message?.trim()?.takeIf(String::isNotBlank) ?: "未知错误"
    }

    /** A configuration or quota problem rather than a transient network error. */
    private fun isCredentialFailure(error: Exception): Boolean =
        TranslationApiErrorPolicy.isCredentialOrQuotaFailure(error)

    private fun isRetryableTranslationFailure(error: Exception): Boolean =
        TranslationApiErrorPolicy.classify(error) !in setOf(
            TranslationApiErrorKind.AUTH_OR_QUOTA,
            TranslationApiErrorKind.NON_RETRYABLE_CLIENT
        )

    private fun recordTranslationApiFailure(
        config: RuntimeConfig,
        error: Exception,
        context: String,
        attemptsUsed: Int = 0
    ) {
        val code = when (error) {
            is TranslationApiHttpException -> "HTTP_${error.statusCode}"
            else -> error::class.java.simpleName
        }
        val detailParts = buildList {
            add("context=$context")
            add("model=${config.apiModel}")
            if (attemptsUsed > 0) add("attempts=$attemptsUsed")
            error.cause?.let { cause ->
                val causeLabel = cause::class.java.simpleName
                val causeMsg = cause.message?.trim().orEmpty().take(80)
                add(if (causeMsg.isBlank()) "cause=$causeLabel" else "cause=$causeLabel:$causeMsg")
            }
        }
        val eventId = if (context == "api_test") "api_test_failed" else "translation_api_failed"
        val title = if (context == "api_test") "API 测试失败" else "翻译 API 失败"
        diagnosticEventStore.record(
            level = if (context == "single") {
                DiagnosticEventStore.LEVEL_ERROR
            } else {
                DiagnosticEventStore.LEVEL_WARNING
            },
            category = DiagnosticEventStore.CATEGORY_APP_ERROR,
            eventId = eventId,
            title = title,
            message = formatUserFacingApiError(error),
            detail = detailParts.joinToString(" "),
            apiBackend = config.backend,
            errorCode = code,
            throwable = error
        )
        DiagnosticBreadcrumbs.record(
            "Translator",
            "api_fail context=$context backend=${config.backend} model=${config.apiModel} code=$code"
        )
    }

    suspend fun warmUp() {
        try {
            getRuntimeConfig()
            getCachedTerms()
            getCachedTermLookup()
            getCachedCharacterNameVariants()
            getCachedCharacterNameLookup()
            characterGenderLookup.warmUp()
            characterContextRepository.warmUp()
            glossaryOcrCorrector.snapshot()
            FgoLogger.info(tag, "Translator warm-up complete")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "Translator warm-up failed; manual translation will load caches on demand", e)
        }
    }

    suspend fun translate(
        japaneseText: String,
        choiceTexts: List<String> = emptyList(),
        preserveRubyMeaning: Boolean = false,
        cropMode: Boolean = false,
        maxTokens: Int = CHAT_COMPLETION_MAX_TOKENS,
        useTranslationCache: Boolean = true,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        currentSpeaker: String = "",
        currentSpeakerSourceName: String = "",
        currentSpeakerGender: String = "",
        characterContext: CharacterContextProfile? = null,
        translateAsChoices: Boolean = false,
        maxApiAttempts: Int = MAX_TRANSLATION_API_ATTEMPTS,
        restoreSourcePunctuation: Boolean = true,
        promptProfile: TranslationPromptProfile = TranslationPromptProfile.GENERAL,
        translateAsName: Boolean = false,
        nameHints: List<NameTranslationHint> = emptyList(),
        forceFreshTranslation: Boolean = false,
        subtitleReferences: List<DialogueSubtitleReference> = emptyList(),
        subtitleRowCount: Int = 0,
        emphasisRanges: List<EmphasisRange> = emptyList(),
        storyChapter: Boolean = false
    ): TranslateResult {
        if (scriptMemoryEligible(japaneseText, choiceTexts, cropMode, translateAsChoices, translateAsName)) {
            val locale = settingsRepository.targetLanguage.first()
            scriptMemory.lookup(japaneseText, currentSpeaker, locale)?.let { hit ->
                val playerName = settingsRepository.playerName.first()
                val gender = settingsRepository.playerGender.first()
                return TranslateResult(
                    translatedText = ScriptMemory.renderOfficial(hit.text, playerName, gender),
                    backend = "script-memory",
                    cached = false,
                    targetLocale = locale,
                    trustedForContext = false,
                    countsAsUsage = false
                ).withDecodedEmphasis()
            }
        }
        // A downloaded chapter pack answers only the story surfaces. Crop, battle subtitles
        // and voice subtitles keep the API even while a chapter is installed: their geometry
        // and wording are not story lines, and a miss must never swallow the request.
        if (storyChapter) {
            when (val chapter = storyChapterResolver.translateLine(
                text = japaneseText,
                speaker = currentSpeaker,
                kind = when {
                    translateAsName -> StoryChapterResolver.LineKind.NAME
                    translateAsChoices -> StoryChapterResolver.LineKind.CHOICE
                    else -> StoryChapterResolver.LineKind.DIALOGUE
                }
            )) {
                is StoryChapterResolver.LineResult.Hit -> return TranslateResult(
                    translatedText = chapter.text,
                    backend = "chapter-db",
                    cached = false,
                    targetLocale = settingsRepository.targetLanguage.first(),
                    trustedForContext = false,
                    countsAsUsage = false
                ).withDecodedEmphasis()

                is StoryChapterResolver.LineResult.Miss -> return TranslateResult(
                    // A miss paints nothing: the game's own text stays, and the reader
                    // never sees the Japanese source restyled as a translation.
                    translatedText = "",
                    backend = "chapter-db",
                    cached = false,
                    targetLocale = settingsRepository.targetLanguage.first(),
                    trustedForContext = false,
                    isFailure = false,
                    countsAsUsage = false
                )

                StoryChapterResolver.LineResult.Inactive -> Unit
            }
        }
        val result = translateInternal(
            japaneseText = EmphasisText.encode(japaneseText, emphasisRanges),
            choiceTexts = choiceTexts,
            preserveRubyMeaning = preserveRubyMeaning,
            cropMode = cropMode,
            maxTokens = maxTokens,
            useTranslationCache = useTranslationCache,
            previousDialogueContexts = previousDialogueContexts,
            currentSpeaker = currentSpeaker,
            currentSpeakerSourceName = currentSpeakerSourceName,
            currentSpeakerGender = currentSpeakerGender,
            characterContext = characterContext,
            translateAsChoices = translateAsChoices,
            maxApiAttempts = maxApiAttempts,
            restoreSourcePunctuation = restoreSourcePunctuation,
            promptProfile = promptProfile,
            translateAsName = translateAsName,
            nameHints = nameHints,
            forceFreshTranslation = forceFreshTranslation,
            subtitleReferences = subtitleReferences,
            subtitleRowCount = subtitleRowCount
        )
        return result.withDecodedEmphasis()
    }

    private suspend fun translateInternal(
        japaneseText: String,
        choiceTexts: List<String> = emptyList(),
        preserveRubyMeaning: Boolean = false,
        cropMode: Boolean = false,
        maxTokens: Int = CHAT_COMPLETION_MAX_TOKENS,
        useTranslationCache: Boolean = true,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        currentSpeaker: String = "",
        currentSpeakerSourceName: String = "",
        currentSpeakerGender: String = "",
        characterContext: CharacterContextProfile? = null,
        translateAsChoices: Boolean = false,
        maxApiAttempts: Int = MAX_TRANSLATION_API_ATTEMPTS,
        restoreSourcePunctuation: Boolean = true,
        promptProfile: TranslationPromptProfile = TranslationPromptProfile.GENERAL,
        translateAsName: Boolean = false,
        nameHints: List<NameTranslationHint> = emptyList(),
        forceFreshTranslation: Boolean = false,
        subtitleReferences: List<DialogueSubtitleReference> = emptyList(),
        subtitleRowCount: Int = 0,
        sceneDialogueContext: String? = null,
        siblingChoiceContexts: List<String> = emptyList()
    ): TranslateResult {
        val rawNormalizedText = TextNormalizer.normalizeForTranslation(japaneseText)
        if (rawNormalizedText.isBlank()) {
            return TranslateResult("", "none", true)
        }

        val config = getRuntimeConfig()
        val backend = config.backend
        val apiKey = config.apiKey
        val playerName = config.playerName
        val cacheEnabled = config.cacheEnabled && useTranslationCache
        // Refresh skips old answers, but eligible new output still replaces the same cache key.
        val cacheReadEnabled = cacheEnabled && !forceFreshTranslation
        val attemptLimit = maxApiAttempts.coerceIn(1, MAX_TRANSLATION_API_ATTEMPTS)
        val normalizedSourceText = if (!cropMode && !translateAsChoices && !translateAsName) {
            FgoDialogueSymbols.normalizeLeadingOcrDash(rawNormalizedText)
                .let(FgoDialogueSymbols::normalizePauseDots)
        } else {
            rawNormalizedText
        }
        val textCorrection = correctGlossaryOcrSource(
            correctPlayerNameOcr(normalizedSourceText, playerName, "TEXT"), playerName, "TEXT", translateAsName)
        val normalizedText = textCorrection.text
        val cropSourceChars = if (cropMode) normalizedText.count { !it.isWhitespace() } else null
        val isBattleSubtitle = promptProfile == TranslationPromptProfile.BATTLE_SUBTITLE
        val isSpokenSubtitle = promptProfile == TranslationPromptProfile.DIALOGUE_SUBTITLE
        require(subtitleRowCount >= 0 &&
            (subtitleRowCount == 0 || (isSpokenSubtitle && !cropMode && !translateAsName && !translateAsChoices)))
        val alignedSubtitleRows = subtitleRowCount.takeIf { it > 1 } ?: 0
        require(alignedSubtitleRows == 0 || normalizedText.lines().size == alignedSubtitleRows)
        val choiceCorrections = mutableListOf<GlossaryOcrCorrection>()
        val normalizedChoices = if (isBattleSubtitle || isSpokenSubtitle) {
            emptyList()
        } else {
            choiceTexts.mapIndexedNotNull { index, choice ->
                TextNormalizer.normalizeForTranslation(choice)
                    .takeIf { it.isNotBlank() }
                    ?.let {
                        correctGlossaryOcrSource(correctPlayerNameOcr(it, playerName, "CHOICE[$index]"),
                            playerName, "CHOICE[$index]").also(choiceCorrections::add).text
                    }
            }
        }
        val punctuationSourceText = rawNormalizedText.takeIf { restoreSourcePunctuation && alignedSubtitleRows == 0 }
        if (!cropMode && !translateAsChoices && !translateAsName &&
            alignedSubtitleRows == 0 && TextNormalizer.isPunctuationOnlyDialogue(normalizedText)
        ) {
            return TranslateResult(normalizedText, "source-punctuation", true, trustedForContext = false)
                .forTargetLocale(config, punctuationSourceText)
        }
        maskedSourceFallback(normalizedText)?.takeIf { alignedSubtitleRows == 0 }?.let {
            return it.forTargetLocale(config, punctuationSourceText)
        }
        if (!TextNormalizer.hasTranslatableContent(normalizedText)) {
            FgoLogger.info(tag, "Source has no translatable text; skipping API")
            return TranslateResult("", "none", true)
                .forTargetLocale(config, punctuationSourceText)
        }

        if (translateAsName) {
            // Name-only fallbacks must obey the same whole-label rule as translateScene.
            if (!forceFreshTranslation && !EmphasisText.has(normalizedText) && !TextNormalizer.hasRubyAnnotations(normalizedText)) {
                findExactVisibleCharacterNameTranslation(normalizedText, config.targetLanguage, useTraditionalOverrides = usesTraditionalOverrides(config))?.let {
                    FgoLogger.info(tag, "Character TSV HIT exact visible name")
                    return it.forTargetLocale(config, punctuationSourceText)
                }
            }
        } else if (alignedSubtitleRows == 0) {
            val skipExactLookupForPlayerCollision = !usesSakuraPrompt(config) &&
                matchesConfiguredPlayerNameOnly(normalizedText, playerName)
            if (!skipExactLookupForPlayerCollision) {
                if (!forceFreshTranslation) findCharacterNameTranslation(
                    normalizedText,
                    allowAmbiguousDialogueName = false,
                    targetLanguage = config.targetLanguage,
                    useTraditionalOverrides = usesTraditionalOverrides(config)
                )?.let {
                    if (!EmphasisText.has(normalizedText) && !TextNormalizer.hasRubyAnnotations(normalizedText)) {
                        FgoLogger.info(tag, "Character exact HIT")
                        return TranslateResult(sanitizeCharacterNameResult(it), "character-db", true)
                            .withEnglishGlossaryPunctuation(
                                punctuationSourceText.takeUnless { cropMode || isBattleSubtitle || isSpokenSubtitle },
                                config.targetLanguage
                            ).forTargetLocale(config, punctuationSourceText)
                    }
                }

                if (!forceFreshTranslation && !EmphasisText.has(normalizedText) && !TextNormalizer.hasRubyAnnotations(normalizedText)) {
                    findTermTranslation(normalizedText, targetLanguage = config.targetLanguage, useTraditionalOverrides = usesTraditionalOverrides(config))?.let {
                        FgoLogger.info(tag, "Glossary exact HIT")
                        return TranslateResult(
                            sanitizeExactGlossaryTranslation(normalizedText, it, config),
                            "glossary",
                            true
                        ).withEnglishGlossaryPunctuation(
                            punctuationSourceText.takeUnless { cropMode || isBattleSubtitle || isSpokenSubtitle },
                            config.targetLanguage
                        ).forTargetLocale(config, punctuationSourceText)
                    }
                }
            }
        }

        val useSakuraPrompt = usesSakuraPrompt(config)
        val activePreviousDialogueContexts = if (cropMode || isBattleSubtitle || isSpokenSubtitle || translateAsName) {
            emptyList()
        } else {
            sceneDialogueContextsForPrompt(previousDialogueContexts, promptTargetLanguage(config), general = !useSakuraPrompt)
        }
        val activeCurrentSpeaker = if (cropMode || isBattleSubtitle || isSpokenSubtitle || translateAsName) {
            ""
        } else {
            normalizeCurrentSpeakerContext(currentSpeaker)
        }
        val activeCurrentSpeakerGender = if (
            cropMode || isBattleSubtitle || translateAsChoices || translateAsName ||
            activeCurrentSpeaker.isBlank()
        ) {
            ""
        } else {
            normalizeCharacterGender(currentSpeakerGender)
        }
        val currentSpeakerCacheIdentity = if (isBattleSubtitle || isSpokenSubtitle) {
            ""
        } else {
            normalizeCurrentSpeakerContext(currentSpeakerSourceName)
                .ifBlank { activeCurrentSpeaker }
        }
        val activeCharacterContext = characterContext
            ?.takeUnless {
                cropMode || isBattleSubtitle || translateAsChoices || translateAsName ||
                    activeCurrentSpeaker.isBlank()
            }
        val preparedGeneralCharacterContext = activeCharacterContext?.takeUnless { useSakuraPrompt }?.let {
            characterContextRepository.prepareGeneralContext(it, normalizedText, promptTargetLanguage(config))
        }
        val activeCharacterContextPrompt = if (useSakuraPrompt) {
            activeCharacterContext?.promptFor(promptTargetLanguage(config), isSakuraModel = true).orEmpty()
        } else preparedGeneralCharacterContext?.prompt.orEmpty()
        val activeCharacterContextCacheIdentity = if (useSakuraPrompt) {
            activeCharacterContext?.cacheIdentityFor(promptTargetLanguage(config), isSakuraModel = true).orEmpty()
        } else preparedGeneralCharacterContext?.cacheIdentity.orEmpty()
        val subtitleReferencePrompt = if (isSpokenSubtitle && !useSakuraPrompt) {
            buildDialogueSubtitleReferencePrompt(subtitleReferences)
        } else ""
        val sceneContextPolicyKey = if (subtitleReferencePrompt.isNotEmpty()) {
            "dialogue-playback-context-v2:" + hashText(subtitleReferencePrompt)
        } else sceneContextCachePolicyKey(activePreviousDialogueContexts, general = !useSakuraPrompt)
        val promptPolicyKey = when {
            isSpokenSubtitle -> PromptBuilder.dialogueSubtitlePromptVersion(config.targetLanguage) +
                ":rows=$subtitleRowCount"
            isBattleSubtitle ->
                PromptBuilder.promptVersionFor(config.targetLanguage, battleSubtitle = true)
            cropMode -> if (useSakuraPrompt) "crop-screen-v2" else "crop-screen-v3"
            translateAsName -> NameBoxLookupPolicy.SINGLE_CACHE_POLICY
            preserveRubyMeaning -> "ruby-angle-v4"
            else -> ""
        }
        // The matched terms are part of the cache identity, so they are resolved before the
        // lookup. The indexed matcher keeps this cheap enough to also run on cache hits.
        val ragSourceText = (listOf(normalizedText) + normalizedChoices).joinToString("\n")
        val matchedTerms = try {
            val allTerms = getCachedTerms()
            val rawMatches = promptBuilder.extractTermMatches(
                ragSourceText,
                allTerms,
                config.targetLanguage
            )
            val matches = if (cropMode) rawMatches else filterDialogueMatchedTerms(rawMatches)
            FgoLogger.debug(tag, "RAG: matched ${matches.size} of ${allTerms.size} terms")
            matches
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "RAG term lookup failed, continuing without glossary", e)
            emptyList()
        }
        val nameHintFingerprint = if (nameHints.isEmpty()) {
            ""
        } else {
            nameHints.sortedBy { it.source }
                .joinToString(prefix = "|name-hints=", separator = ";") { hint ->
                    "${hint.source}=${hint.target}"
                }
        }
        val choiceSceneContextPolicyKey = choiceSceneContextCacheVersion(
            general = !useSakuraPrompt,
            choiceBatch = translateAsChoices,
            sceneDialogue = sceneDialogueContext,
            siblingChoices = siblingChoiceContexts
        )
        val cacheKeyInfo = cacheKeyWithChoiceSceneContext(
            normalizedText,
            normalizedChoices,
            config,
            promptPolicyKey,
            sceneContextPolicyKey,
            currentSpeakerCacheIdentity,
            activeCharacterContextCacheIdentity,
            translateAsChoices,
            glossaryFingerprintOf(matchedTerms) + nameHintFingerprint,
            generalSpeakerContext = activeCurrentSpeaker,
            generalSpeakerGender = activeCurrentSpeakerGender,
            ocrCorrectionPolicy = glossaryOcrCachePolicy(textCorrection, *choiceCorrections.toTypedArray()),
            punctuationSource = rawNormalizedText + "\n" + choiceTexts.joinToString("\n"),
            choiceSceneContextPolicyKey = choiceSceneContextPolicyKey
        )
        val hash = cacheKeyInfo.hash

        FgoLogger.debug(
            tag,
            "translate: textLen=${normalizedText.length}, choices=${normalizedChoices.size}, " +
                "crop=$cropMode, speaker=${activeCurrentSpeaker.isNotBlank()}, " +
                "character=${activeCharacterContext?.speakerId.orEmpty()}"
        )
        logSceneContext("single", activePreviousDialogueContexts)

        if (cacheReadEnabled) {
            lookupCachedTranslation(hash, normalizedText, playerName, "Cache", cacheKeyInfo.parts,
                targetLanguage = config.targetLanguage, general = !useSakuraPrompt,
                subtitleRowCount = alignedSubtitleRows)?.let { cached ->
                return TranslateResult(cached, "cache", true)
                    .forTargetLocale(config, punctuationSourceText)
                    .withDialogueSubtitleRows(subtitleRowCount)
            }
        } else {
            logCacheMiss(
                "Cache",
                if (forceFreshTranslation) CACHE_MISS_REFRESH_REQUESTED else CACHE_MISS_DISABLED,
                hash,
                cacheKeyInfo.parts
            )
        }
        FgoLogger.debug(tag, "Cache miss, hash=${hash.take(8)}...")

        if (config.requiresApiKey && apiKey.isBlank()) {
            FgoLogger.warn(tag, "No API key configured; returning placeholder")
            return TranslateResult(
                localizedTranslationText(R.string.translation_no_api_key),
                "none",
                false,
                trustedForContext = false,
                isFailure = true
            ).forTargetLocale(config, punctuationSourceText)
        }

        val protectedInput = preparePromptText(normalizedText)
        val protectedChoiceTexts = normalizedChoices.map {
            preparePromptText(it).text
        }
        val matchedGlossaryEntries = buildMatchedGlossaryEntries(
            sourceText = ragSourceText,
            matchedTerms = matchedTerms,
            playerName = playerName,
            playerGender = config.playerGender,
            targetLanguage = promptTargetLanguage(config),
            useTraditionalOverrides = usesTraditionalOverrides(config)
        )
        val promptContext = promptBuilder.buildPromptContext(
            outputFormat = if (cropMode || alignedSubtitleRows > 0) PromptOutputFormat.JSON_ARRAY else PromptOutputFormat.PLAIN_TEXT,
            sourceText = protectedInput.text,
            choiceTexts = protectedChoiceTexts,
            targetLanguage = promptTargetLanguage(config),
            hasName = translateAsName,
            nameText = protectedInput.text.takeIf { translateAsName },
            forceRuby = preserveRubyMeaning,
            isCropMode = cropMode,
            isDialogue = !cropMode && !translateAsName,
            playerName = playerName,
            playerGender = config.playerGender,
            playerReferenceText = ragSourceText,
            currentSpeaker = activeCurrentSpeaker,
            currentSpeakerGender = activeCurrentSpeakerGender,
            characterContextPrompt = activeCharacterContextPrompt,
            isChoiceBatch = translateAsChoices,
            promptProfile = promptProfile,
            generalModel = !useSakuraPrompt
        )
        val builtGlossaryEntries = TranslationGlossaryBuilder.build(
            sourceText = ragSourceText,
            context = promptContext,
            matchedEntries = matchedGlossaryEntries,
            currentSpeaker = activeCurrentSpeaker,
            includeCurrentSpeaker = false
        )
        val promptGlossaryEntries = if (nameHints.isEmpty()) {
            builtGlossaryEntries
        } else {
            val builtBySource = builtGlossaryEntries.associateBy { it.source }
            val hintEntries = nameHints.map { hint ->
                val shadowed = builtBySource[hint.source]
                val collisionGender = when {
                    shadowed == null -> null
                    shadowed.collidingPlayerNameGender != null -> shadowed.collidingPlayerNameGender
                    shadowed.target != hint.target &&
                        TranslationGlossaryBuilder.isProtectedPlayerNameEntry(shadowed) ->
                        TranslationGlossaryBuilder.extractPlayerNameGenderNote(shadowed.note)
                    else -> null
                }
                TranslationGlossaryEntry(hint.source, hint.target, "official name", collisionGender)
            }
            (hintEntries + builtGlossaryEntries).distinctBy { it.source }
        }
        logGeneralPromptGlossary(config, promptGlossaryEntries)
        val systemPrompt = if (useSakuraPrompt) {
            SakuraPromptBuilder.buildSystemPrompt()
        } else {
            promptBuilder.buildSystemPrompt(promptContext)
        }
        val sakuraSingleRequest = if (useSakuraPrompt && !cropMode) {
            SakuraPromptBuilder.buildSingleRequest(
                japaneseText = protectedInput.text,
                previousDialogueContexts = activePreviousDialogueContexts,
                currentSpeaker = activeCurrentSpeaker,
                context = promptContext,
                glossaryEntries = matchedGlossaryEntries,
                translateAsChoices = translateAsChoices,
                translateAsName = translateAsName
            )
        } else {
            null
        }
        val userPrompt = if (isSpokenSubtitle && !useSakuraPrompt) {
            buildString {
                appendPromptSectionText(subtitleReferencePrompt)
                appendPromptSectionText(if (alignedSubtitleRows > 0) {
                    promptBuilder.buildDialogueSubtitleRowsPrompt(protectedInput.text.lines(), promptGlossaryEntries)
                } else promptBuilder.buildUserPrompt(protectedInput.text, emptyList(), promptGlossaryEntries))
            }
        } else if (cropMode) {
            if (useSakuraPrompt) {
                SakuraPromptBuilder.buildCropUserPrompt(
                    japaneseText = protectedInput.text,
                    context = promptContext,
                    glossaryEntries = matchedGlossaryEntries
                )
            } else {
                promptBuilder.buildCropUserPrompt(
                    japaneseText = protectedInput.text,
                    glossaryEntries = promptGlossaryEntries
                )
            }
        } else if (useSakuraPrompt) {
            requireNotNull(sakuraSingleRequest).userPrompt
        } else {
            buildSingleUserPrompt(
                japaneseText = protectedInput.text,
                choiceTexts = protectedChoiceTexts,
                previousDialogueContexts = activePreviousDialogueContexts,
                currentSpeaker = activeCurrentSpeaker,
                translateAsChoices = translateAsChoices,
                translateAsName = translateAsName,
                glossaryEntries = promptGlossaryEntries,
                sceneDialogueContext = sceneDialogueContext,
                siblingChoiceContexts = siblingChoiceContexts
            )
        }

        val messages = listOf(
            ChatMessage("system", systemPrompt),
            ChatMessage("user", userPrompt)
        )

        var attemptsUsed = 0
        var lastApiError: Exception? = null
        var result: String? = null
        while (result == null && attemptsUsed < attemptLimit) {
            attemptsUsed++
            FgoLogger.info(tag, "Calling $backend API (attempt $attemptsUsed/$attemptLimit)")
            try {
                result = callTranslationBackend(
                    config = config,
                    messages = messages,
                    maxTokens = maxTokens,
                    cropSourceChars = cropSourceChars,
                    promptKind = when {
                        isSpokenSubtitle -> "dialogue_subtitle"
                        isBattleSubtitle -> "battle"
                        cropMode -> "crop"
                        else -> "single"
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastApiError = e
                val retryDelayMs = TranslationApiErrorPolicy.retryDelayMillisOrNull(
                    error = e,
                    attemptsUsed = attemptsUsed,
                    attemptLimit = attemptLimit,
                    allowMultipleTransientRetries = true
                ) ?: break
                FgoLogger.warn(
                    tag,
                    "$backend API attempt $attemptsUsed/$attemptLimit failed temporarily; " +
                        "retrying in ${retryDelayMs}ms: ${e.message}"
                )
                if (retryDelayMs > 0L) {
                    retryDelayAction(retryDelayMs)
                }
            }
        }
        val completedResult = result ?: run {
            val error = lastApiError ?: IllegalStateException("API returned no response")
            FgoLogger.error(tag, "$backend API call failed after $attemptsUsed attempt(s): ${error.message}", error)
            recordTranslationApiFailure(config, error, "single", attemptsUsed = attemptsUsed)
            return TranslateResult(
                "[翻译失败：${formatUserFacingApiError(error)}]\n请检查 API Key、模型和网络连接。",
                backend,
                false,
                trustedForContext = false,
                isFailure = true,
                isAuthFailure = isCredentialFailure(error)
            ).forTargetLocale(config, punctuationSourceText)
        }

        val restoredFullResult = restoreProtectedTranslation(
            completedResult,
            protectedInput
        )
        val restoredResult = if (useSakuraPrompt && sakuraSingleRequest != null) {
            sakuraSingleRequest.extractCurrentTranslation(restoredFullResult.orEmpty())
                .also { extracted ->
                    if (restoredFullResult != null &&
                        sakuraSingleRequest.previousSourceLineCount > 0 &&
                        extracted == null
                    ) {
                        FgoLogger.warn(
                            tag,
                            "Sakura context response line count mismatch; retrying current JP only"
                        )
                    }
                }
        } else {
            restoredFullResult
        }
        var simplifiedResult = restoredResult?.let {
            sanitizeModelTranslationForMode(
                normalizedText,
                it,
                config,
                cropMode,
                allowPlainLineResult = useSakuraPrompt,
                subtitleRowCount = alignedSubtitleRows
            )
        }.orEmpty()
        simplifiedResult = enforceMaskedTranslationPolicy(normalizedText, simplifiedResult, general = !useSakuraPrompt)
        if (isMaskedSourcePreserved(normalizedText, simplifiedResult, general = !useSakuraPrompt)) {
            return modelTranslateResult(simplifiedResult, MASKED_TEXT_BACKEND, true, config)
                .forTargetLocale(config, punctuationSourceText)
        }
        var canCacheResult = true
        val initialSafety = if (
            restoredFullResult?.let(::looksLikePromptEcho) == true
        ) {
            TranslationSafetyResult(TranslationSafetyStatus.PROMPT_ECHO)
        } else restoredResult?.let {
            if (simplifiedResult.isBlank()) {
                TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
            } else {
                classifyTranslationSafety(
                    normalizedText,
                    simplifiedResult,
                    playerName
                )
            }
        } ?: TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
        if (initialSafety.status != TranslationSafetyStatus.OK) {
            logUnsafeTranslationSafety("API response needs repair", initialSafety)
            if (initialSafety.status == TranslationSafetyStatus.UNTRANSLATED) {
                logUntranslatedResult("API response", normalizedText, simplifiedResult, playerName)
            }
            var latestCandidate = simplifiedResult.takeIf {
                it.isNotBlank() && initialSafety.status != TranslationSafetyStatus.PROMPT_ECHO
            }
            var latestSafety = initialSafety
            var acceptedResult: String? = null
            var repairTransientFailures = 0
            for (attempt in (attemptsUsed + 1)..attemptLimit) {
                FgoLogger.warn(
                    tag,
                    "API returned unsafe Japanese; strict repair attempt $attempt/$attemptLimit"
                )
                val repairOutcome = retryUntranslatedSingle(
                    config = config,
                    playerName = playerName,
                    normalizedText = normalizedText,
                    normalizedChoices = protectedChoiceTexts,
                    protectedInput = protectedInput,
                    badTranslation = latestCandidate.orEmpty(),
                    badSafety = latestSafety,
                    cropMode = cropMode,
                    promptProfile = promptProfile,
                    forceRuby = preserveRubyMeaning,
                    maxTokens = maxTokens,
                    previousDialogueContexts = activePreviousDialogueContexts,
                    currentSpeaker = activeCurrentSpeaker,
                    currentSpeakerGender = activeCurrentSpeakerGender,
                    characterContextPrompt = activeCharacterContextPrompt,
                    translateAsChoices = translateAsChoices,
                    translateAsName = translateAsName,
                    retryStage = attempt - attemptsUsed,
                    glossaryEntries = matchedGlossaryEntries,
                    generalInitialMessages = messages.takeUnless { useSakuraPrompt },
                    subtitleRowCount = alignedSubtitleRows
                )
                val retryResult = when (repairOutcome) {
                    is TranslationRepairOutcome.Repaired -> repairOutcome.result
                    TranslationRepairOutcome.Empty -> continue
                    is TranslationRepairOutcome.ApiFailure -> {
                        val error = repairOutcome.error
                        recordTranslationApiFailure(config, error, "strict_retry", attemptsUsed = attempt)
                        val kind = TranslationApiErrorPolicy.classify(error)
                        if (kind == TranslationApiErrorKind.RATE_LIMITED) {
                            break
                        }
                        repairTransientFailures++
                        val delayMs = TranslationApiErrorPolicy.retryDelayMillisOrNull(
                            error = error,
                            attemptsUsed = repairTransientFailures,
                            attemptLimit = attemptLimit - attempt + repairTransientFailures,
                            allowMultipleTransientRetries = true
                        ) ?: break
                        if (delayMs > 0L) {
                            retryDelayAction(delayMs)
                        }
                        continue
                    }
                }
                val retryText = enforceMaskedTranslationPolicy(normalizedText, retryResult.text, general = !useSakuraPrompt)
                if (retryText.isBlank()) continue
                if (retryResult.safety.status != TranslationSafetyStatus.PROMPT_ECHO) {
                    latestCandidate = retryText
                }
                latestSafety = retryResult.safety
                if (isMaskedSourcePreserved(normalizedText, retryText, general = !useSakuraPrompt)) {
                    return modelTranslateResult(retryText, MASKED_TEXT_BACKEND, true, config)
                        .forTargetLocale(config, punctuationSourceText)
                }
                if (retryResult.safety.status == TranslationSafetyStatus.OK) {
                    acceptedResult = retryText
                    break
                }
                logUnsafeTranslationSafety(
                    "Strict repair attempt $attempt/$attemptLimit still needs repair",
                    retryResult.safety
                )
            }
            if (acceptedResult != null) {
                simplifiedResult = acceptedResult
            } else {
                canCacheResult = false
                simplifiedResult = latestCandidate.orEmpty()
                if (simplifiedResult.isBlank()) {
                    FgoLogger.warn(tag, "Translation attempt limit reached with no renderable API output")
                    return TranslateResult(
                        localizedTranslationText(R.string.translation_failed_empty_output),
                        backend,
                        false,
                        trustedForContext = false,
                        isFailure = true
                    )
                        .forTargetLocale(config, punctuationSourceText)
                }
                FgoLogger.warn(
                    tag,
                    "Translation attempt limit reached; force-rendering latest cleaned API output without cache"
                )
            }
            simplifiedResult = enforceMaskedTranslationPolicy(normalizedText, simplifiedResult, general = !useSakuraPrompt)
            if (isMaskedSourcePreserved(normalizedText, simplifiedResult, general = !useSakuraPrompt)) {
                return modelTranslateResult(simplifiedResult, MASKED_TEXT_BACKEND, true, config)
                    .forTargetLocale(config, punctuationSourceText)
            }
        }

        if (cacheEnabled && canCacheResult) {
            cacheTranslatedText(
                hash,
                japaneseText,
                normalizedText,
                simplifiedResult,
                backend,
                playerName,
                promptVersion = translationPromptVersion(config),
                targetLanguage = config.targetLanguage,
                general = !useSakuraPrompt,
                subtitleRowCount = alignedSubtitleRows
            )
        }

        FgoLogger.info(tag, "Translation complete: backend=$backend, chars=${simplifiedResult.length}")
        return modelTranslateResult(
            translatedText = simplifiedResult,
            backend = backend,
            cached = false,
            config = config,
            trustedForContext = canCacheResult
        ).forTargetLocale(config, punctuationSourceText).withDialogueSubtitleRows(subtitleRowCount)
    }

    suspend fun translateBatch(
        japaneseTexts: List<String>,
        currentSpeaker: String = "",
        currentSpeakerSourceName: String = "",
        translateAsChoices: Boolean = false,
        maxApiAttempts: Int = MAX_TRANSLATION_API_ATTEMPTS,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        forceFreshTranslation: Boolean = false,
        emphasisRanges: List<List<EmphasisRange>> = emptyList()
    ): List<TranslateResult> {
        val result = translateBatchInternal(
            japaneseTexts = japaneseTexts.mapIndexed { i, text -> EmphasisText.encode(text, emphasisRanges.getOrElse(i) { emptyList() }) },
            currentSpeaker = currentSpeaker,
            currentSpeakerSourceName = currentSpeakerSourceName,
            translateAsChoices = translateAsChoices,
            maxApiAttempts = maxApiAttempts,
            previousDialogueContexts = previousDialogueContexts,
            forceFreshTranslation = forceFreshTranslation
        )
        return result.map { it.withDecodedEmphasis() }
    }

    private suspend fun translateBatchInternal(
        japaneseTexts: List<String>,
        currentSpeaker: String = "",
        currentSpeakerSourceName: String = "",
        translateAsChoices: Boolean = false,
        maxApiAttempts: Int = MAX_TRANSLATION_API_ATTEMPTS,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        forceFreshTranslation: Boolean = false,
        sceneDialogueContext: String? = null,
        allChoiceContexts: List<String> = emptyList()
    ): List<TranslateResult> {
        if (japaneseTexts.isEmpty()) return emptyList()

        val rawNormalizedTexts = japaneseTexts.map(TextNormalizer::normalizeForTranslation)
        val config = getRuntimeConfig()
        val backend = config.backend
        val apiKey = config.apiKey
        val playerName = config.playerName
        val cacheEnabled = config.cacheEnabled
        val cacheReadEnabled = cacheEnabled && !forceFreshTranslation
        val attemptLimit = maxApiAttempts.coerceIn(1, MAX_TRANSLATION_API_ATTEMPTS)
        val textCorrections = rawNormalizedTexts.mapIndexed { index, text ->
            correctGlossaryOcrSource(correctPlayerNameOcr(text, playerName, "BATCH[$index]"),
                playerName, "BATCH[$index]")
        }
        val normalizedTexts = textCorrections.map { it.text }
        val activeCurrentSpeaker = normalizeCurrentSpeakerContext(currentSpeaker)
        val currentSpeakerCacheIdentity = normalizeCurrentSpeakerContext(currentSpeakerSourceName)
            .ifBlank { activeCurrentSpeaker }
        val useSakuraPrompt = usesSakuraPrompt(config)
        val activePreviousDialogueContexts = sceneDialogueContextsForPrompt(
            previousDialogueContexts,
            promptTargetLanguage(config),
            general = !useSakuraPrompt
        )
        val sceneContextPolicyKey = sceneContextCachePolicyKey(activePreviousDialogueContexts, general = !useSakuraPrompt)
        val glossaryFingerprints = normalizedTexts.map { text -> glossaryFingerprintFor(text, config.targetLanguage) }
        val normalizedAllChoices = allChoiceContexts
            .map(TextNormalizer::normalizeForTranslation)
            .filter(String::isNotBlank)
        val siblingChoicesPerIndex = normalizedTexts.mapIndexed { index, text ->
            if (!translateAsChoices) {
                emptyList()
            } else if (normalizedAllChoices.isNotEmpty()) {
                var removedSelf = false
                normalizedAllChoices.filter { candidate ->
                    if (!removedSelf && candidate == text) {
                        removedSelf = true
                        false
                    } else {
                        true
                    }
                }
            } else {
                normalizedTexts.filterIndexed { otherIndex, otherText ->
                    otherIndex != index && otherText.isNotBlank()
                }
            }
        }
        val cacheKeys = normalizedTexts.mapIndexed { index, text ->
            cacheKeyWithChoiceSceneContext(
                normalizedText = text,
                choiceTexts = emptyList(),
                config = config,
                sceneContextPolicyKey = sceneContextPolicyKey,
                currentSpeaker = currentSpeakerCacheIdentity,
                choiceBatch = translateAsChoices,
                glossaryFingerprint = glossaryFingerprints[index],
                generalSpeakerContext = activeCurrentSpeaker,
                ocrCorrectionPolicy = glossaryOcrCachePolicy(textCorrections[index]),
                punctuationSource = rawNormalizedTexts[index],
                choiceSceneContextPolicyKey = choiceSceneContextCacheVersion(
                    general = !useSakuraPrompt,
                    choiceBatch = translateAsChoices,
                    sceneDialogue = sceneDialogueContext,
                    siblingChoices = siblingChoicesPerIndex[index]
                )
            )
        }
        val hashes = cacheKeys.map { it.hash }
        val results = MutableList<TranslateResult?>(japaneseTexts.size) { null }
        val uncachedIndices = mutableListOf<Int>()

        FgoLogger.debug(
            tag,
            "translateBatch: count=${japaneseTexts.size}, chars=${normalizedTexts.sumOf { it.length }}, " +
                "speaker=${activeCurrentSpeaker.isNotBlank()}, context=${activePreviousDialogueContexts.size}"
        )
        logSceneContext("batch", activePreviousDialogueContexts)
        if (!cacheReadEnabled) {
            logCacheMiss(
                "Batch",
                if (forceFreshTranslation) CACHE_MISS_REFRESH_REQUESTED else CACHE_MISS_DISABLED,
                "-",
                ""
            )
        }

        for (index in japaneseTexts.indices) {
            val normalizedText = normalizedTexts[index]
            if (normalizedText.isBlank()) {
                results[index] = TranslateResult("", "none", true)
                continue
            }
            val maskedFallback = maskedSourceFallback(normalizedText)
            if (maskedFallback != null) {
                results[index] = maskedFallback
                continue
            }
            if (!TextNormalizer.hasTranslatableContent(normalizedText)) {
                FgoLogger.info(tag, "Batch source[$index] has no translatable text; skipping API")
                results[index] = TranslateResult("", "none", true)
                continue
            }

            // Base-only lookup hits would discard ruby before the API can translate it.
            val hasRuby = EmphasisText.has(normalizedText) || TextNormalizer.hasRubyAnnotations(normalizedText)
            val skipExactLookupForPlayerCollision = !useSakuraPrompt &&
                matchesConfiguredPlayerNameOnly(normalizedText, playerName)
            if (!skipExactLookupForPlayerCollision) {
                val characterTranslation = if (forceFreshTranslation || hasRuby) null else findCharacterNameTranslation(
                    normalizedText,
                    allowAmbiguousDialogueName = false,
                    targetLanguage = config.targetLanguage,
                    useTraditionalOverrides = usesTraditionalOverrides(config)
                )
                if (characterTranslation != null) {
                    FgoLogger.info(tag, "Batch character exact HIT[$index]")
                    results[index] = TranslateResult(sanitizeCharacterNameResult(characterTranslation), "character-db", true)
                        .withEnglishGlossaryPunctuation(normalizedText, config.targetLanguage)
                    continue
                }

                val termTranslation = if (forceFreshTranslation || hasRuby) null else findTermTranslation(
                    normalizedText,
                    targetLanguage = config.targetLanguage,
                    useTraditionalOverrides = usesTraditionalOverrides(config)
                )
                if (termTranslation != null) {
                    FgoLogger.info(tag, "Batch term exact HIT[$index]")
                    results[index] = TranslateResult(
                        sanitizeExactGlossaryTranslation(normalizedText, termTranslation, config),
                        "glossary",
                        true
                    ).withEnglishGlossaryPunctuation(normalizedText, config.targetLanguage)
                    continue
                }
            }

            if (cacheReadEnabled) {
                val cached = lookupCachedTranslation(
                    hashes[index],
                    normalizedText,
                    playerName,
                    "Batch",
                    cacheKeys[index].parts,
                    targetLanguage = config.targetLanguage,
                    general = !useSakuraPrompt
                )
                if (cached != null) {
                    results[index] = TranslateResult(cached, "cache", true)
                    continue
                }
            }
            uncachedIndices.add(index)
        }

        if (uncachedIndices.isEmpty()) {
            return results.completeForTargetLocale(config, rawNormalizedTexts)
        }

        if (config.requiresApiKey && apiKey.isBlank()) {
            FgoLogger.warn(tag, "No API key configured; returning placeholders for batch")
            val placeholder = localizedTranslationText(R.string.translation_no_api_key)
            uncachedIndices.forEach { index ->
                results[index] = TranslateResult(
                    placeholder,
                    "none",
                    false,
                    trustedForContext = false,
                    isFailure = true
                )
            }
            return results.completeForTargetLocale(config, rawNormalizedTexts)
        }

        val uncachedTexts = uncachedIndices.map { normalizedTexts[it] }
        val ragSourceText = uncachedTexts.joinToString("\n")
        val matchedTerms = try {
            val allTerms = getCachedTerms()
            val matches = filterDialogueMatchedTerms(
                promptBuilder.extractTermMatches(ragSourceText, allTerms, config.targetLanguage)
            )
            FgoLogger.debug(tag, "Batch RAG: matched ${matches.size} of ${allTerms.size} terms")
            matches
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "Batch RAG term lookup failed, continuing without glossary", e)
            emptyList()
        }
        val protectedTexts = uncachedTexts.map {
            preparePromptText(it).copy(annotationRequest = uncachedTexts.any(EmphasisText::has))
        }
        val matchedGlossaryEntries = buildMatchedGlossaryEntries(
            sourceText = ragSourceText,
            matchedTerms = matchedTerms,
            playerName = playerName,
            playerGender = config.playerGender,
            targetLanguage = promptTargetLanguage(config),
            useTraditionalOverrides = usesTraditionalOverrides(config)
        )
        val promptContext = promptBuilder.buildPromptContext(
            outputFormat = PromptOutputFormat.JSON_ARRAY,
            sourceText = protectedTexts.joinToString("\n") { it.text },
            targetLanguage = promptTargetLanguage(config),
            playerName = playerName,
            playerGender = config.playerGender,
            playerReferenceText = ragSourceText,
            currentSpeaker = activeCurrentSpeaker,
            isChoiceBatch = translateAsChoices,
            generalModel = !useSakuraPrompt
        )
        val promptGlossaryEntries = TranslationGlossaryBuilder.build(
            sourceText = ragSourceText,
            context = promptContext,
            matchedEntries = matchedGlossaryEntries,
            currentSpeaker = activeCurrentSpeaker,
            includeCurrentSpeaker = false
        )
        logGeneralPromptGlossary(config, promptGlossaryEntries)

        val messages = listOf(
            ChatMessage(
                "system",
                if (useSakuraPrompt) {
                    SakuraPromptBuilder.buildSystemPrompt()
                } else {
                    promptBuilder.buildSystemPrompt(promptContext)
                }
            ),
            ChatMessage(
                "user",
                if (useSakuraPrompt) {
                    SakuraPromptBuilder.buildBatchUserPrompt(
                        texts = protectedTexts.map { it.text },
                        currentSpeaker = activeCurrentSpeaker,
                        context = promptContext,
                        glossaryEntries = matchedGlossaryEntries
                    )
                } else {
                    val remainingUncached = uncachedTexts.toMutableList()
                    val contextOnlySiblingChoices = if (translateAsChoices && normalizedAllChoices.isNotEmpty()) {
                        normalizedAllChoices.filter { candidate ->
                            val matchIndex = remainingUncached.indexOf(candidate)
                            if (matchIndex >= 0) {
                                remainingUncached.removeAt(matchIndex)
                                false
                            } else {
                                true
                            }
                        }
                    } else {
                        emptyList()
                    }
                    buildBatchUserPrompt(
                        texts = protectedTexts.map { it.text },
                        currentSpeaker = activeCurrentSpeaker,
                        translateAsChoices = translateAsChoices,
                        glossaryEntries = promptGlossaryEntries,
                        previousDialogueContexts = activePreviousDialogueContexts,
                        sceneDialogueContext = sceneDialogueContext,
                        siblingChoiceContexts = contextOnlySiblingChoices
                    )
                }
            )
        )

        FgoLogger.info(
            tag,
            "Calling $backend API for batch (${uncachedTexts.size} items, attempt 1/$attemptLimit)"
        )
        var batchAttemptsUsed = 0
        var batchError: Exception? = null
        var parsedBatchTexts: List<String>? = null
        while (parsedBatchTexts == null && batchAttemptsUsed < attemptLimit) {
            batchAttemptsUsed++
            try {
                val rawResult = callTranslationBackend(
                    config,
                    messages,
                    maxTokens = BATCH_TRANSLATION_MAX_TOKENS,
                    promptKind = "batch"
                )
                parsedBatchTexts = if (useSakuraPrompt) {
                    parseSakuraLineResult(rawResult, uncachedTexts.size)
                } else {
                    parseBatchResult(rawResult, uncachedTexts.size, strictGeneral = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                batchError = e
                val kind = TranslationApiErrorPolicy.classify(e)
                if (TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind)) {
                    break
                }
                val retryDelayMs = TranslationApiErrorPolicy.retryDelayMillisOrNull(
                    error = e,
                    attemptsUsed = batchAttemptsUsed,
                    attemptLimit = attemptLimit,
                    allowMultipleTransientRetries = false
                ) ?: break
                FgoLogger.warn(
                    tag,
                    "Batch API attempt $batchAttemptsUsed/$attemptLimit failed temporarily; " +
                        "retrying same batch in ${retryDelayMs}ms: ${e.message}"
                )
                if (retryDelayMs > 0L) {
                    retryDelayAction(retryDelayMs)
                }
            }
        }
        val translatedTexts = parsedBatchTexts ?: run {
            val e = batchError ?: IllegalStateException("Batch API returned no response")
            FgoLogger.warn(tag, "Batch translation failed", e)
            recordTranslationApiFailure(config, e, "batch", attemptsUsed = batchAttemptsUsed)
            val kind = TranslationApiErrorPolicy.classify(e)
            val remainingAttempts = if (TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind)) {
                attemptLimit - 1
            } else {
                0
            }
            if (remainingAttempts > 0) {
                FgoLogger.warn(
                    tag,
                    "Falling back to single calls with $remainingAttempts attempt(s) remaining per item"
                )
                for (index in uncachedIndices) {
                    results[index] = translateInternal(
                        japaneseTexts[index],
                        maxTokens = BATCH_TRANSLATION_MAX_TOKENS,
                        currentSpeaker = activeCurrentSpeaker,
                        currentSpeakerSourceName = currentSpeakerCacheIdentity,
                        translateAsChoices = translateAsChoices,
                        maxApiAttempts = remainingAttempts,
                        previousDialogueContexts = activePreviousDialogueContexts,
                        forceFreshTranslation = forceFreshTranslation,
                        sceneDialogueContext = sceneDialogueContext,
                        siblingChoiceContexts = siblingChoicesPerIndex[index]
                    )
                }
            } else {
                val failure = "[翻译失败：${formatUserFacingApiError(e)}]"
                uncachedIndices.forEach { index ->
                    results[index] = TranslateResult(
                        failure,
                        backend,
                        false,
                        trustedForContext = false,
                        isFailure = true,
                        isAuthFailure = isCredentialFailure(e)
                    )
                }
            }
            return results.completeForTargetLocale(config, rawNormalizedTexts)
        }

        for ((batchIndex, originalIndex) in uncachedIndices.withIndex()) {
            val restored = restoreProtectedTranslation(
                translatedTexts[batchIndex],
                protectedTexts[batchIndex]
            )
            val sanitized = restored?.let {
                sanitizeModelTranslation(normalizedTexts[originalIndex], it, config)
            }.orEmpty()
            val maskedSafe = enforceMaskedTranslationPolicy(normalizedTexts[originalIndex], sanitized, general = !useSakuraPrompt)
            if (isMaskedSourcePreserved(normalizedTexts[originalIndex], maskedSafe, general = !useSakuraPrompt)) {
                results[originalIndex] = modelTranslateResult(maskedSafe, MASKED_TEXT_BACKEND, true, config)
                continue
            }
            val safety = if (!useSakuraPrompt && maskedSafe.isBlank()) {
                TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
            } else restored?.let {
                classifyTranslationSafety(
                    normalizedTexts[originalIndex],
                    maskedSafe,
                    playerName
                )
            } ?: TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
            val needsRepair = safety.status != TranslationSafetyStatus.OK
            if (needsRepair) {
                logUnsafeTranslationSafety("Batch item[$originalIndex] needs repair", safety)
                val remainingAttempts = attemptLimit - 1
                if (remainingAttempts > 0) {
                    FgoLogger.warn(
                        tag,
                        "Batch item[$originalIndex] returned unsafe Japanese; " +
                            "retrying with $remainingAttempts attempt(s) remaining"
                    )
                    val retryResult = translateInternal(
                        japaneseTexts[originalIndex],
                        maxTokens = BATCH_TRANSLATION_MAX_TOKENS,
                        currentSpeaker = activeCurrentSpeaker,
                        currentSpeakerSourceName = currentSpeakerCacheIdentity,
                        translateAsChoices = translateAsChoices,
                        maxApiAttempts = remainingAttempts,
                        previousDialogueContexts = activePreviousDialogueContexts,
                        forceFreshTranslation = forceFreshTranslation
                    )
                    if (retryResult.translatedText.isNotBlank() &&
                        !retryResult.translatedText.isSceneContextErrorText()
                    ) {
                        results[originalIndex] = retryResult
                        continue
                    }
                    if (maskedSafe.isBlank()) {
                        results[originalIndex] = retryResult
                        continue
                    }
                }
                val forcedText = maskedSafe.takeUnless(::looksLikePromptEcho)
                    .orEmpty()
                    .ifBlank { localizedTranslationText(R.string.translation_failed_empty_output) }
                results[originalIndex] = forceRenderedApiResult(
                    text = forcedText,
                    backend = backend,
                    config = config,
                    reason = "batch item[$originalIndex] reached attempt limit"
                )
                continue
            }
            results[originalIndex] = modelTranslateResult(maskedSafe, backend, false, config)
            if (cacheEnabled) {
                cacheTranslatedText(
                    hashes[originalIndex],
                    japaneseTexts[originalIndex],
                    normalizedTexts[originalIndex],
                    maskedSafe,
                    backend,
                    playerName,
                    promptVersion = translationPromptVersion(config),
                    targetLanguage = config.targetLanguage,
                    general = !useSakuraPrompt
                )
            }
        }

        FgoLogger.info(tag, "Batch translation complete: backend=$backend, items=${uncachedTexts.size}")
        return results.completeForTargetLocale(config, rawNormalizedTexts)
    }

    private fun scriptMemoryEligible(
        japaneseText: String,
        choiceTexts: List<String>,
        cropMode: Boolean,
        translateAsChoices: Boolean,
        translateAsName: Boolean
    ): Boolean = !cropMode && !translateAsChoices && !translateAsName &&
        choiceTexts.isEmpty() && japaneseText.trim().length >= ScriptMemory.MIN_QUERY_LENGTH

    private fun TranslateResult.withDecodedEmphasis(): TranslateResult {
        val parsed = EmphasisText.decode(translatedText)
        if (parsed.text == translatedText && parsed.ranges.isEmpty()) return this
        return copy(translatedText = parsed.text, emphasisRanges = parsed.ranges,
            dialogueSubtitleRows = dialogueSubtitleRows.map(EmphasisText::plain))
    }

    suspend fun translateScene(
        input: SceneTranslateInput,
        voiceHintContext: VoiceHintContext? = null,
        forceFreshTranslation: Boolean = false,
        storyChapter: Boolean = false,
        storyApiFallback: Boolean = false,
        storyChoiceApiFallback: Boolean = storyApiFallback
    ): SceneTranslateResult {
        val packed = input.copy(
            dialogue = input.dialogue?.let { EmphasisText.encode(it, input.dialogueEmphasisRanges) },
            choices = input.choices.mapIndexed { i, text ->
                EmphasisText.encode(text, input.choiceEmphasisRanges.getOrElse(i) { emptyList() })
            }, dialogueEmphasisRanges = emptyList(), choiceEmphasisRanges = emptyList()
        )
        var result = translateSceneInternal(packed, voiceHintContext, forceFreshTranslation, storyChapter)
        if (result.chapterPack && (storyApiFallback || storyChoiceApiFallback)) {
            val dialogueMissed = storyApiFallback && result.dialogue == null && !packed.dialogue.isNullOrBlank()
            val missingChoices = packed.choices.mapIndexed { index, choice ->
                choice.takeIf { storyChoiceApiFallback && result.choices[index].translatedText.isBlank() }.orEmpty()
            }
            if (dialogueMissed || missingChoices.any(String::isNotBlank)) {
                val fallbackInput = packed.copy(
                    name = packed.name.takeIf { dialogueMissed },
                    dialogue = packed.dialogue.takeIf { dialogueMissed },
                    choices = missingChoices,
                    requestVoiceHint = dialogueMissed && packed.requestVoiceHint
                )
                val fallback = translateSceneInternal(fallbackInput, voiceHintContext, forceFreshTranslation)
                val choices = result.choices.mapIndexed { index, packChoice ->
                    if (missingChoices[index].isBlank()) return@mapIndexed packChoice
                    // An API echo may be OCR noise. Keep the original game button in that case.
                    val source = TextNormalizer.stripRubyAnnotations(missingChoices[index])
                    fallback.choices[index].takeIf {
                        !it.isFailure && it.trustedForContext && it.backend != MASKED_TEXT_BACKEND &&
                            it.translatedText.isNotBlank() &&
                            !TextNormalizer.stripRubyAnnotations(it.translatedText).equals(source, ignoreCase = true)
                    } ?: packChoice
                }
                result = if (dialogueMissed) fallback.copy(choices = choices, storyFallback = true)
                else result.copy(choices = choices)
            }
        }
        return result.copy(name = result.name?.withDecodedEmphasis(),
            dialogue = result.dialogue?.withDecodedEmphasis(),
            choices = result.choices.map { it.withDecodedEmphasis() },
            generalPreparedSourceDialogue = result.generalPreparedSourceDialogue?.let(EmphasisText::plain))
    }

    private suspend fun translateSceneInternal(
        input: SceneTranslateInput,
        voiceHintContext: VoiceHintContext? = null,
        forceFreshTranslation: Boolean = false,
        storyChapter: Boolean = false
    ): SceneTranslateResult {
        // The chapter lookup runs first. The caller uses this same pipeline for permitted misses.
        if (storyChapter) storyChapterResolver.translateScene(input)?.let { return it }
        val rawNormalizedName = input.name?.let(TextNormalizer::normalizeForTranslation)?.takeIf { it.isNotBlank() }
        val rawNormalizedDialogue = input.dialogue
            ?.let(TextNormalizer::normalizeForTranslation)
            ?.let(FgoDialogueSymbols::normalizeLeadingOcrDash)
            ?.let(FgoDialogueSymbols::normalizePauseDots)
            ?.takeIf { it.isNotBlank() }
        val rawNormalizedChoices = input.choices
            .map(TextNormalizer::normalizeForTranslation)
            .map { it.takeIf(String::isNotBlank) }

        val config = getRuntimeConfig()
        val backend = config.backend
        val apiKey = config.apiKey
        val cacheEnabled = config.cacheEnabled
        val cacheReadEnabled = cacheEnabled && !forceFreshTranslation
        val playerName = config.playerName
        val useSakuraPrompt = usesSakuraPrompt(config)
        val nameCorrection = rawNormalizedName?.let {
            correctGlossaryOcrSource(correctPlayerNameOcr(it, playerName, "SCENE_NAME"), playerName, "SCENE_NAME", true)
        }
        val dialogueCorrection = rawNormalizedDialogue?.let {
            correctGlossaryOcrSource(correctPlayerNameOcr(it, playerName, "SCENE_DIALOGUE"), playerName, "SCENE_DIALOGUE")
        }
        val choiceCorrections = rawNormalizedChoices.mapIndexed { index, text ->
            text?.let { correctGlossaryOcrSource(correctPlayerNameOcr(it, playerName, "SCENE_CHOICE[$index]"),
                playerName, "SCENE_CHOICE[$index]") }
        }
        val normalizedName = nameCorrection?.text
        val normalizedDialogue = dialogueCorrection?.text
        val normalizedChoices = choiceCorrections.map { it?.text }

        var nameResult: TranslateResult? = null
        var dialogueResult: TranslateResult? = null
        val choiceResults = MutableList<TranslateResult?>(input.choices.size) { null }
        val nameForLlm = normalizedName?.takeIf { shouldTranslateUnknownNameWithLlm(it, playerName) }

        normalizedName?.let { normalized ->
            maskedSourceFallback(normalized)?.let {
                nameResult = it
            }
        }
        normalizedName?.let { normalized ->
            if (nameResult != null) return@let
            if (!EmphasisText.has(normalized) && !TextNormalizer.hasRubyAnnotations(normalized)) {
                findExactVisibleCharacterNameTranslation(
                    normalized,
                    targetLanguage = config.targetLanguage,
                    useTraditionalOverrides = usesTraditionalOverrides(config)
                )?.let {
                    FgoLogger.info(tag, "Character TSV HIT exact visible name")
                    nameResult = it
                }
            }
            if (nameResult == null) {
                if (nameForLlm != null) {
                    FgoLogger.info(tag, "Character TSV MISS exact visible name; will ask LLM with full label")
                } else {
                    FgoLogger.info(tag, "Character TSV MISS exact visible name; skipping player/plain name API")
                }
            }
        }
        normalizedDialogue?.let { normalized ->
            if (TextNormalizer.isPunctuationOnlyDialogue(normalized)) {
                dialogueResult = TranslateResult(normalized, "source-punctuation", true, trustedForContext = false)
                return@let
            }
            maskedSourceFallback(normalized)?.let {
                dialogueResult = it
            }
            if (dialogueResult != null) return@let
            if (!TextNormalizer.hasTranslatableContent(normalized)) {
                FgoLogger.info(tag, "Scene dialogue has no translatable text; skipping API")
                dialogueResult = TranslateResult("", "none", true)
                return@let
            }
            val skipExactLookupForPlayerCollision = !useSakuraPrompt &&
                matchesConfiguredPlayerNameOnly(normalized, playerName)
            if (!skipExactLookupForPlayerCollision) {
                if (!forceFreshTranslation && !EmphasisText.has(normalized) && !TextNormalizer.hasRubyAnnotations(normalized)) {
                    findTermTranslation(normalized, targetLanguage = config.targetLanguage, useTraditionalOverrides = usesTraditionalOverrides(config))?.let {
                        FgoLogger.info(tag, "Term exact HIT dialogue")
                        dialogueResult = TranslateResult(
                            sanitizeExactGlossaryTranslation(normalized, it, config),
                            "glossary",
                            true
                        ).withEnglishGlossaryPunctuation(normalized, config.targetLanguage)
                    }
                }
            }
        }
        normalizedChoices.forEachIndexed { index, normalized ->
            if (normalized == null) return@forEachIndexed
            maskedSourceFallback(normalized)?.let {
                choiceResults[index] = it
            }
            if (choiceResults[index] != null) return@forEachIndexed
            if (!TextNormalizer.hasTranslatableContent(normalized)) {
                FgoLogger.info(tag, "Scene choice[$index] has no translatable text; skipping API")
                choiceResults[index] = TranslateResult("", "none", true)
                return@forEachIndexed
            }
            val skipExactLookupForPlayerCollision = !useSakuraPrompt &&
                matchesConfiguredPlayerNameOnly(normalized, playerName)
            if (!skipExactLookupForPlayerCollision) {
                if (!forceFreshTranslation && !EmphasisText.has(normalized) && !TextNormalizer.hasRubyAnnotations(normalized)) {
                    findTermTranslation(normalized, targetLanguage = config.targetLanguage, useTraditionalOverrides = usesTraditionalOverrides(config))?.let {
                        FgoLogger.info(tag, "Term exact HIT choice[$index]")
                        choiceResults[index] = TranslateResult(
                            sanitizeExactGlossaryTranslation(normalized, it, config),
                            "glossary",
                            true
                        ).withEnglishGlossaryPunctuation(normalized, config.targetLanguage)
                    }
                }
                if (!forceFreshTranslation && choiceResults[index] == null && !EmphasisText.has(normalized) && !TextNormalizer.hasRubyAnnotations(normalized)) {
                    findCharacterNameTranslation(
                        normalized,
                        allowAmbiguousDialogueName = false,
                        targetLanguage = config.targetLanguage,
                        useTraditionalOverrides = usesTraditionalOverrides(config)
                    )?.let {
                        FgoLogger.info(tag, "Character exact HIT choice[$index]")
                        choiceResults[index] = TranslateResult(sanitizeCharacterNameResult(it), "character-db", true)
                            .withEnglishGlossaryPunctuation(normalized, config.targetLanguage)
                    }
                }
            }
        }

        val hasDialogueNeedingApiBeforeCache = normalizedDialogue != null && dialogueResult == null
        val hasChoiceNeedingApiBeforeCache = normalizedChoices.indices.any { index ->
            normalizedChoices[index] != null && choiceResults[index] == null
        }
        val activePreviousDialogueContexts = if (
            hasDialogueNeedingApiBeforeCache || hasChoiceNeedingApiBeforeCache
        ) {
            sceneDialogueContextsForPrompt(input.previousDialogueContexts, promptTargetLanguage(config), general = !useSakuraPrompt)
        } else {
            emptyList()
        }
        val sceneContextPolicyKey = sceneContextCachePolicyKey(activePreviousDialogueContexts, general = !useSakuraPrompt)
        val nameKey = nameForLlm?.let {
            cacheKey(
                normalizedText = it,
                choiceTexts = emptyList(),
                config = config,
                promptPolicyKey = NameBoxLookupPolicy.SCENE_CACHE_POLICY,
                glossaryFingerprint = glossaryFingerprintFor(it, config.targetLanguage),
                ocrCorrectionPolicy = glossaryOcrCachePolicy(nameCorrection)
            )
        }
        val nameHash = nameKey?.hash

        if (cacheEnabled && nameForLlm != null && nameHash != null && nameResult == null) {
            lookupCachedTranslation(nameHash, nameForLlm, playerName, "Scene name", nameKey?.parts.orEmpty(), targetLanguage = config.targetLanguage, general = !useSakuraPrompt)?.let { cached ->
                val cachedName = sanitizeSceneNameTranslation(
                    sourceText = nameForLlm,
                    translatedText = cached,
                    targetLanguage = config.targetLanguage
                )
                if (isBadLlmNameTranslation(nameForLlm, cachedName, playerName, config.targetLanguage)) {
                    FgoLogger.warn(tag, "Dropping unsafe cached name translation, hash=${nameHash.take(8)}...")
                    removeMemoryCachedTranslation(nameHash)
                    cacheDao.deleteByHash(nameHash)
                } else {
                    nameResult = TranslateResult(cachedName, "cache", true)
                }
            }
        }

        val currentSpeaker = buildCurrentSpeakerContext(
            sourceName = normalizedName,
            resolvedName = nameResult?.translatedText,
            targetLanguage = promptTargetLanguage(config),
            general = !useSakuraPrompt
        )
        val currentSpeakerSourceName = normalizeCurrentSpeakerContext(normalizedName.orEmpty())
        val currentSpeakerGender = if (normalizedDialogue != null) {
            resolveCurrentSpeakerGender(
                normalizedName = normalizedName.orEmpty(),
                playerName = playerName,
                playerGender = config.playerGender
            )
        } else {
            ""
        }
        val characterContext = normalizedDialogue?.let {
            characterContextRepository.resolveProfileOrNull(normalizedName)
        }
        val preparedGeneralCharacterContext = characterContext?.takeUnless { useSakuraPrompt }?.let {
            characterContextRepository.prepareGeneralContext(it, normalizedDialogue.orEmpty(), promptTargetLanguage(config))
        }
        val characterContextPrompt = if (useSakuraPrompt) {
            characterContext?.promptFor(promptTargetLanguage(config), isSakuraModel = true).orEmpty()
        } else preparedGeneralCharacterContext?.prompt.orEmpty()
        val characterContextCacheIdentity = if (useSakuraPrompt) {
            characterContext?.cacheIdentityFor(promptTargetLanguage(config), isSakuraModel = true).orEmpty()
        } else preparedGeneralCharacterContext?.cacheIdentity.orEmpty()
        val dialogueKey = normalizedDialogue?.let {
            cacheKey(
                normalizedText = it,
                choiceTexts = emptyList(),
                config = config,
                sceneContextPolicyKey = sceneContextPolicyKey,
                currentSpeaker = currentSpeakerSourceName,
                characterContextCacheIdentity = characterContextCacheIdentity,
                glossaryFingerprint = glossaryFingerprintFor(it, config.targetLanguage),
                generalSpeakerContext = currentSpeaker,
                generalSpeakerGender = currentSpeakerGender,
                ocrCorrectionPolicy = glossaryOcrCachePolicy(nameCorrection, dialogueCorrection),
                punctuationSource = input.dialogue.orEmpty()
            )
        }
        val dialogueHash = dialogueKey?.hash
        val choiceKeys = normalizedChoices.mapIndexed { index, text ->
            text?.let {
                val siblingChoices = normalizedChoices.mapIndexedNotNull { otherIndex, otherText ->
                    otherText.takeIf { otherIndex != index && !it.isNullOrBlank() }
                }
                cacheKeyWithChoiceSceneContext(
                    normalizedText = it,
                    choiceTexts = emptyList(),
                    config = config,
                    sceneContextPolicyKey = sceneContextPolicyKey,
                    currentSpeaker = currentSpeakerSourceName,
                    choiceBatch = true,
                    glossaryFingerprint = glossaryFingerprintFor(it, config.targetLanguage),
                    generalSpeakerContext = currentSpeaker,
                    ocrCorrectionPolicy = glossaryOcrCachePolicy(nameCorrection, choiceCorrections[index]),
                    punctuationSource = input.choices[index],
                    choiceSceneContextPolicyKey = choiceSceneContextCacheVersion(
                        general = !useSakuraPrompt,
                        choiceBatch = true,
                        sceneDialogue = normalizedDialogue,
                        siblingChoices = siblingChoices
                    )
                )
            }
        }
        val choiceHashes = choiceKeys.map { it?.hash }

        if (cacheReadEnabled) {
            if (normalizedDialogue != null && dialogueHash != null && dialogueResult == null) {
                lookupCachedTranslation(
                    dialogueHash,
                    normalizedDialogue,
                    playerName,
                    "Scene dialogue",
                    dialogueKey?.parts.orEmpty(),
                    targetLanguage = config.targetLanguage,
                    general = !useSakuraPrompt
                )?.let { cached ->
                    dialogueResult = TranslateResult(cached, "cache", true)
                }
            }
            for (index in normalizedChoices.indices) {
                if (choiceResults[index] != null) continue
                val hash = choiceHashes[index] ?: continue
                val source = normalizedChoices[index] ?: continue
                lookupCachedTranslation(
                    hash,
                    source,
                    playerName,
                    "Scene choice[$index]",
                    choiceKeys[index]?.parts.orEmpty(),
                    targetLanguage = config.targetLanguage,
                    general = !useSakuraPrompt
                )?.let { cached ->
                    choiceResults[index] = TranslateResult(cached, "cache", true)
                }
            }
        } else {
            logCacheMiss(
                "Scene",
                if (forceFreshTranslation) CACHE_MISS_REFRESH_REQUESTED else CACHE_MISS_DISABLED,
                "-",
                ""
            )
        }

        val needsName = nameForLlm != null && nameResult == null
        val needsDialogue = normalizedDialogue != null && dialogueResult == null
        val neededChoiceIndices = normalizedChoices.indices
            .filter { normalizedChoices[it] != null && choiceResults[it] == null }
        val voiceHintRequested = input.requestVoiceHint &&
            normalizedDialogue != null &&
            TextNormalizer.hasTranslatableContent(normalizedDialogue)
        val requestVoiceHint = voiceHintRequested &&
            voiceHintContext != null &&
            supportsApiVoiceHintsForModel(config.apiModel)
        if (voiceHintRequested && !supportsApiVoiceHintsForModel(config.apiModel)) {
            FgoLogger.debug(
                tag,
                "Scene voice hint skipped: Sakura uses local expression rules"
            )
        }

        if (!needsName && !needsDialogue && neededChoiceIndices.isEmpty() && !requestVoiceHint) {
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
            ).forTargetLocale(config, input)
        }

        if (needsDialogue && !needsName && neededChoiceIndices.isEmpty() && !requestVoiceHint) {
            FgoLogger.info(tag, "Scene dialogue-only path")
            dialogueResult = translateInternal(
                input.dialogue.orEmpty(),
                maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                previousDialogueContexts = activePreviousDialogueContexts,
                currentSpeaker = currentSpeaker,
                currentSpeakerSourceName = currentSpeakerSourceName,
                currentSpeakerGender = currentSpeakerGender,
                characterContext = characterContext,
                forceFreshTranslation = forceFreshTranslation
            )
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
            ).forTargetLocale(config, input)
        }

        val hasSameScreenChoiceContext = !useSakuraPrompt && (
            normalizedDialogue != null ||
                neededChoiceIndices.size < normalizedChoices.count { !it.isNullOrBlank() }
            )
        if (!needsName &&
            !needsDialogue &&
            neededChoiceIndices.isNotEmpty() &&
            !requestVoiceHint &&
            activePreviousDialogueContexts.isEmpty() &&
            !hasSameScreenChoiceContext
        ) {
            FgoLogger.info(tag, "Scene choices-only path (${neededChoiceIndices.size})")
            val translatedChoices = translateBatchInternal(
                japaneseTexts = neededChoiceIndices.map { input.choices[it] },
                currentSpeaker = currentSpeaker,
                currentSpeakerSourceName = currentSpeakerSourceName,
                translateAsChoices = true,
                forceFreshTranslation = forceFreshTranslation
            )
            translatedChoices.forEachIndexed { batchIndex, result ->
                val choiceIndex = neededChoiceIndices[batchIndex]
                choiceResults[choiceIndex] = result
            }
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
            ).forTargetLocale(config, input)
        }
        if (!needsName &&
            !needsDialogue &&
            neededChoiceIndices.isNotEmpty() &&
            !requestVoiceHint
        ) {
            FgoLogger.info(
                tag,
                "Scene choices-only path with context (${neededChoiceIndices.size}); using structured prompt"
            )
        }

        if (config.requiresApiKey && apiKey.isBlank()) {
            if (!needsName && !needsDialogue && neededChoiceIndices.isEmpty()) {
                FgoLogger.warn(tag, "No API key configured; skipping AI voice hints")
            } else {
                FgoLogger.warn(tag, "No API key configured; returning placeholders for scene")
            }
            val placeholder = localizedTranslationText(R.string.translation_no_api_key)
            if (needsName) {
                nameResult = TranslateResult(
                    "",
                    "none",
                    false,
                    trustedForContext = false,
                    isFailure = true
                )
            }
            if (needsDialogue) {
                dialogueResult = TranslateResult(
                    placeholder,
                    "none",
                    false,
                    trustedForContext = false,
                    isFailure = true,
                    isAuthFailure = true
                )
            }
            neededChoiceIndices.forEach {
                choiceResults[it] = TranslateResult(
                    placeholder,
                    "none",
                    false,
                    trustedForContext = false,
                    isFailure = true
                )
            }
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
            ).forTargetLocale(config, input)
        }

        if (useSakuraPrompt && (needsName || needsDialogue || neededChoiceIndices.isNotEmpty())) {
            FgoLogger.info(
                tag,
                "Sakura scene path: translating fields without structured JSON " +
                    "(name=$needsName, dialogue=$needsDialogue, choices=${neededChoiceIndices.size})"
            )
            if (needsName) {
                val translatedName = translateInternal(
                    japaneseText = input.name.orEmpty(),
                    maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                    restoreSourcePunctuation = false,
                    translateAsName = true
                )
                nameResult = validateLlmNameResult(
                    nameForLlm!!,
                    translatedName,
                    playerName,
                    config.targetLanguage
                )
            }
            val sakuraCurrentSpeaker = buildCurrentSpeakerContext(
                sourceName = normalizedName,
                resolvedName = nameResult?.translatedText,
                targetLanguage = promptTargetLanguage(config),
                general = !useSakuraPrompt
            )
            if (needsDialogue) {
                dialogueResult = translateInternal(
                    japaneseText = input.dialogue.orEmpty(),
                    maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                    previousDialogueContexts = activePreviousDialogueContexts,
                    currentSpeaker = sakuraCurrentSpeaker,
                    currentSpeakerSourceName = currentSpeakerSourceName,
                    currentSpeakerGender = currentSpeakerGender,
                    characterContext = characterContext,
                    forceFreshTranslation = forceFreshTranslation
                )
            }
            if (neededChoiceIndices.isNotEmpty()) {
                val translatedChoices = translateBatchInternal(
                    japaneseTexts = neededChoiceIndices.map { input.choices[it] },
                    currentSpeaker = sakuraCurrentSpeaker,
                    currentSpeakerSourceName = currentSpeakerSourceName,
                    translateAsChoices = true,
                    previousDialogueContexts = activePreviousDialogueContexts,
                    forceFreshTranslation = forceFreshTranslation
                )
                translatedChoices.forEachIndexed { batchIndex, result ->
                    choiceResults[neededChoiceIndices[batchIndex]] = result
                }
            }

            val speakerForHint = nameResult?.translatedText
                ?.takeIf { it.isNotBlank() }
                ?: normalizedName.orEmpty()
            val voiceHint = if (requestVoiceHint) {
                try {
                    requestVoiceHint(speakerForHint, normalizedDialogue.orEmpty(), voiceHintContext)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    FgoLogger.warn(tag, "Sakura scene voice hint failed; continuing without hint", e)
                    recordTranslationApiFailure(config, e, "voice_hint")
                    null
                }
            } else {
                null
            }
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) },
                voiceHint = voiceHint
            ).forTargetLocale(config, input)
        }

        if (requestVoiceHint && !needsName && !needsDialogue && neededChoiceIndices.isEmpty()) {
            val speakerForHint = nameResult?.translatedText
                ?.takeIf { it.isNotBlank() }
                ?: normalizedName.orEmpty()
            val voiceHint = try {
                requestVoiceHint(
                    speakerName = speakerForHint,
                    dialogue = normalizedDialogue.orEmpty(),
                    voiceHintContext = voiceHintContext
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FgoLogger.warn(tag, "Scene voice hint request failed; continuing without hint", e)
                recordTranslationApiFailure(config, e, "voice_hint")
                null
            }
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) },
                voiceHint = voiceHint
            ).forTargetLocale(config, input)
        }

        val uncachedName = if (needsName) nameForLlm else null
        val translateDialogueInScene = needsDialogue || requestVoiceHint
        val sceneDialogueForApi = normalizedDialogue.takeIf { translateDialogueInScene || neededChoiceIndices.isNotEmpty() }
        val uncachedDialogue = normalizedDialogue.takeIf { needsDialogue }
        val uncachedChoices = neededChoiceIndices.mapNotNull { normalizedChoices[it] }
        val cachedContextChoices = normalizedChoices.mapIndexedNotNull { index, text ->
            text.takeIf { index !in neededChoiceIndices && !it.isNullOrBlank() }
        }
        val combinedText = listOfNotNull(uncachedName, sceneDialogueForApi)
            .plus(uncachedChoices)
            .joinToString("\n")
        val matchedTerms = try {
            val allTerms = getCachedTerms()
            val matches = filterDialogueMatchedTerms(
                promptBuilder.extractTermMatches(combinedText, allTerms, config.targetLanguage)
            )
            FgoLogger.debug(tag, "Scene RAG: matched ${matches.size} of ${allTerms.size} terms")
            matches
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "Scene RAG term lookup failed, continuing without glossary", e)
            emptyList()
        }
        val annotationRequest = (listOfNotNull(sceneDialogueForApi.takeIf { translateDialogueInScene }) + uncachedChoices).any(EmphasisText::has)
        val protectedName = uncachedName?.let(::preparePromptText)?.copy(annotationRequest = annotationRequest)
        val protectedDialogue = sceneDialogueForApi?.let(::preparePromptText)?.copy(annotationRequest = annotationRequest)
        val protectedChoices = uncachedChoices.map { preparePromptText(it).copy(annotationRequest = annotationRequest) }
        val matchedGlossaryEntries = buildMatchedGlossaryEntries(
            sourceText = combinedText,
            matchedTerms = matchedTerms,
            playerName = playerName,
            playerGender = config.playerGender,
            targetLanguage = promptTargetLanguage(config),
            useTraditionalOverrides = usesTraditionalOverrides(config)
        )
        val promptContext = promptBuilder.buildPromptContext(
            outputFormat = PromptOutputFormat.JSON_OBJECT,
            sourceText = if (translateDialogueInScene) protectedDialogue?.text.orEmpty() else "",
            choiceTexts = protectedChoices.map { it.text },
            targetLanguage = config.targetLanguage,
            hasName = needsName,
            nameText = protectedName?.text,
            isDialogue = translateDialogueInScene,
            requestVoiceHint = requestVoiceHint,
            playerName = playerName,
            playerGender = config.playerGender,
            playerReferenceText = if (translateDialogueInScene || needsName) combinedText else uncachedChoices.joinToString("\n"),
            currentSpeaker = currentSpeaker,
            currentSpeakerGender = if (translateDialogueInScene) currentSpeakerGender else "",
            characterContextPrompt = if (translateDialogueInScene) {
                characterContextPrompt
            } else {
                ""
            },
            isChoiceBatch = !needsName && !translateDialogueInScene && neededChoiceIndices.isNotEmpty()
        )
        val promptGlossaryEntries = TranslationGlossaryBuilder.build(
            sourceText = combinedText,
            context = promptContext,
            matchedEntries = matchedGlossaryEntries,
            currentSpeaker = currentSpeaker,
            includeCurrentSpeaker = false
        )
        logGeneralPromptGlossary(config, promptGlossaryEntries)
        val useCompactDialogueVoiceHintPrompt =
            requestVoiceHint && !needsName && needsDialogue && neededChoiceIndices.isEmpty()
        val sceneUserPrompt = if (useCompactDialogueVoiceHintPrompt) {
            buildDialogueWithVoiceHintUserPrompt(
                dialogue = protectedDialogue?.text ?: sceneDialogueForApi.orEmpty(),
                voiceHintContext = checkNotNull(voiceHintContext),
                previousDialogueContexts = activePreviousDialogueContexts,
                currentSpeaker = currentSpeaker,
                glossaryEntries = promptGlossaryEntries
            )
        } else {
            buildSceneUserPrompt(
                protectedName?.text,
                protectedDialogue?.text,
                protectedChoices.map { it.text },
                requestVoiceHint,
                translateName = needsName,
                translateDialogue = needsDialogue,
                previousDialogueContexts = activePreviousDialogueContexts,
                currentSpeaker = currentSpeaker,
                glossaryEntries = promptGlossaryEntries,
                voiceHintContext = voiceHintContext,
                contextChoices = cachedContextChoices
            )
        }
        val scenePromptKind = when {
            useCompactDialogueVoiceHintPrompt -> "dialogue_with_voice_hint"
            requestVoiceHint -> "scene_with_voice_hint"
            else -> "scene"
        }

        val messages = listOf(
            ChatMessage("system", promptBuilder.buildSystemPrompt(promptContext)),
            ChatMessage("user", sceneUserPrompt)
        )

        FgoLogger.info(
            tag,
            "Calling $backend API for structured scene " +
                "(name=$needsName, dialogue=$needsDialogue, choices=${uncachedChoices.size}, " +
                "voiceHint=$requestVoiceHint, compact=$useCompactDialogueVoiceHintPrompt, " +
                "speaker=${currentSpeaker.isNotBlank()})"
        )
        logSceneContext(scenePromptKind, activePreviousDialogueContexts)
        val sceneMaxTokens = when {
            useCompactDialogueVoiceHintPrompt ->
                dialogueWithVoiceHintMaxTokens(normalizedDialogue.orEmpty())

            else ->
                SCENE_TRANSLATION_MAX_TOKENS
        }
        var sceneAttemptsUsed = 0
        var sceneError: Exception? = null
        var parsedScene: ParsedSceneResult? = null
        while (parsedScene == null && sceneAttemptsUsed < MAX_TRANSLATION_API_ATTEMPTS) {
            sceneAttemptsUsed++
            try {
                val rawResult = callTranslationBackend(
                    config,
                    messages,
                    maxTokens = sceneMaxTokens,
                    promptKind = scenePromptKind
                )
                parsedScene = parseSceneResult(
                    rawResult, needsName, needsDialogue, uncachedChoices.size,
                    requestVoiceHint, voiceHintContext, strictGeneral = true
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sceneError = e
                val kind = TranslationApiErrorPolicy.classify(e)
                if (TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind)) {
                    break
                }
                val retryDelayMs = TranslationApiErrorPolicy.retryDelayMillisOrNull(
                    error = e,
                    attemptsUsed = sceneAttemptsUsed,
                    attemptLimit = MAX_TRANSLATION_API_ATTEMPTS,
                    allowMultipleTransientRetries = false
                ) ?: break
                FgoLogger.warn(
                    tag,
                    "Structured scene API attempt $sceneAttemptsUsed/$MAX_TRANSLATION_API_ATTEMPTS failed temporarily; " +
                        "retrying same scene in ${retryDelayMs}ms: ${e.message}"
                )
                if (retryDelayMs > 0L) {
                    retryDelayAction(retryDelayMs)
                }
            }
        }
        val translatedScene = parsedScene ?: run {
            val e = sceneError ?: IllegalStateException("Structured scene API returned no response")
            FgoLogger.warn(tag, "Structured scene translation failed", e)
            recordTranslationApiFailure(config, e, "scene", attemptsUsed = sceneAttemptsUsed)
            if (!needsName && !needsDialogue && neededChoiceIndices.isEmpty()) {
                return SceneTranslateResult(
                    name = nameResult,
                    dialogue = dialogueResult,
                    choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
                ).forTargetLocale(config, input)
            }
            val kind = TranslationApiErrorPolicy.classify(e)
            if (!TranslationApiErrorPolicy.canSplitIntoFieldFallbacks(kind)) {
                val failure = "[翻译失败：${formatUserFacingApiError(e)}]"
                val authFailure = isCredentialFailure(e)
                if (needsName) {
                    nameResult = TranslateResult(
                        "",
                        backend,
                        false,
                        trustedForContext = false,
                        isFailure = true,
                        isAuthFailure = authFailure
                    )
                }
                if (needsDialogue) {
                    dialogueResult = TranslateResult(
                        failure,
                        backend,
                        false,
                        trustedForContext = false,
                        isFailure = true,
                        isAuthFailure = authFailure
                    )
                }
                neededChoiceIndices.forEach { index ->
                    choiceResults[index] = TranslateResult(
                        failure,
                        backend,
                        false,
                        trustedForContext = false,
                        isFailure = true,
                        isAuthFailure = authFailure
                    )
                }
                return SceneTranslateResult(
                    name = nameResult,
                    dialogue = dialogueResult,
                    choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
                ).forTargetLocale(config, input)
            }
            if (needsName) {
                val fallbackName = translateInternal(
                    japaneseText = input.name.orEmpty(),
                    translateAsName = true,
                    maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                    maxApiAttempts = MAX_TRANSLATION_API_ATTEMPTS - 1,
                    restoreSourcePunctuation = false
                )
                nameResult = validateLlmNameResult(
                    nameForLlm!!,
                    fallbackName,
                    playerName,
                    config.targetLanguage
                )
            }
            if (needsDialogue) {
                dialogueResult = translateInternal(
                    japaneseText = input.dialogue.orEmpty(),
                    maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                    previousDialogueContexts = activePreviousDialogueContexts,
                    currentSpeaker = currentSpeaker,
                    currentSpeakerSourceName = currentSpeakerSourceName,
                    currentSpeakerGender = currentSpeakerGender,
                    characterContext = characterContext,
                    maxApiAttempts = MAX_TRANSLATION_API_ATTEMPTS - 1,
                    forceFreshTranslation = forceFreshTranslation
                )
            }
            if (neededChoiceIndices.isNotEmpty()) {
                val fallbackChoices = translateBatchInternal(
                    japaneseTexts = neededChoiceIndices.map { input.choices[it] },
                    currentSpeaker = currentSpeaker,
                    currentSpeakerSourceName = currentSpeakerSourceName,
                    translateAsChoices = true,
                    previousDialogueContexts = activePreviousDialogueContexts,
                    maxApiAttempts = MAX_TRANSLATION_API_ATTEMPTS - 1,
                    forceFreshTranslation = forceFreshTranslation,
                    sceneDialogueContext = normalizedDialogue,
                    allChoiceContexts = normalizedChoices.filterNotNull()
                )
                fallbackChoices.forEachIndexed { fallbackIndex, result ->
                    val choiceIndex = neededChoiceIndices[fallbackIndex]
                    choiceResults[choiceIndex] = result
                }
            }
            return SceneTranslateResult(
                name = nameResult,
                dialogue = dialogueResult,
                choices = choiceResults.map { it ?: TranslateResult("", "none", true) }
            ).forTargetLocale(config, input)
        }

        if (needsName) {
            val translatedName = translatedScene.name
                ?: throw IllegalStateException("Structured scene response missing parsed name")
            val restoredName = if (protectedName != null) {
                restoreProtectedTranslation(
                    translatedName,
                    protectedName
                )
            } else {
                translatedName
            }
            val sourceName = nameForLlm!!
            val simplifiedName = restoredName?.let { sanitizeModelTranslation(sourceName, it, config) }.orEmpty()
            val maskedSafeName = enforceMaskedTranslationPolicy(sourceName, simplifiedName, general = !useSakuraPrompt)
            if (isMaskedSourcePreserved(sourceName, maskedSafeName, general = !useSakuraPrompt)) {
                nameResult = modelTranslateResult(maskedSafeName, MASKED_TEXT_BACKEND, true, config)
            } else {
                val nameNeedsRepair = restoredName == null ||
                    isBadLlmNameTranslation(sourceName, maskedSafeName, playerName, config.targetLanguage)
                if (nameNeedsRepair) {
                    FgoLogger.warn(tag, "Structured scene name needs repair; retrying name-only path")
                    val retryResult = translateInternal(
                        japaneseText = input.name.orEmpty(),
                        translateAsName = true,
                        maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                        maxApiAttempts = MAX_TRANSLATION_API_ATTEMPTS - 1,
                        restoreSourcePunctuation = false
                    )
                    nameResult = validateLlmNameResult(
                        sourceName,
                        retryResult,
                        playerName,
                        config.targetLanguage
                    )
                } else {
                    nameResult = modelTranslateResult(maskedSafeName, backend, false, config)
                    if (cacheEnabled) {
                        cacheTranslatedText(
                            nameHash!!,
                            input.name.orEmpty(),
                            sourceName,
                            maskedSafeName,
                            backend,
                            playerName,
                            promptVersion = translationPromptVersion(config),
                            targetLanguage = config.targetLanguage,
                            general = true
                        )
                    }
                }
            }
        }
        if (needsDialogue) {
            val translatedDialogue = translatedScene.dialogue
                ?: throw IllegalStateException("Structured scene response missing parsed dialogue")
            val restoredDialogue = if (protectedDialogue != null) {
                restoreProtectedTranslation(
                    translatedDialogue,
                    protectedDialogue
                )
            } else {
                translatedDialogue
            }
            val simplifiedDialogue = restoredDialogue?.let {
                sanitizeModelTranslation(normalizedDialogue!!, it, config)
            }.orEmpty()
            val maskedSafeDialogue = enforceMaskedTranslationPolicy(normalizedDialogue, simplifiedDialogue, general = !useSakuraPrompt)
            if (isMaskedSourcePreserved(normalizedDialogue, maskedSafeDialogue, general = !useSakuraPrompt)) {
                dialogueResult = modelTranslateResult(maskedSafeDialogue, MASKED_TEXT_BACKEND, true, config)
            } else {
                val dialogueSafety = if (maskedSafeDialogue.isBlank()) {
                    TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
                } else restoredDialogue?.let {
                    classifyTranslationSafety(normalizedDialogue, maskedSafeDialogue, playerName)
                } ?: TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
                val dialogueNeedsRepair = dialogueSafety.status != TranslationSafetyStatus.OK
                if (dialogueNeedsRepair) {
                    logUnsafeTranslationSafety("Structured scene dialogue needs repair", dialogueSafety)
                    FgoLogger.warn(tag, "Structured scene dialogue returned unsafe Japanese; retrying single path")
                    val retryResult = translateInternal(
                        input.dialogue.orEmpty(),
                        maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
                        previousDialogueContexts = activePreviousDialogueContexts,
                        currentSpeaker = currentSpeaker,
                        currentSpeakerSourceName = currentSpeakerSourceName,
                        currentSpeakerGender = currentSpeakerGender,
                        characterContext = characterContext,
                        maxApiAttempts = MAX_TRANSLATION_API_ATTEMPTS - 1,
                        forceFreshTranslation = forceFreshTranslation
                    )
                    val renderResult = if (retryResult.translatedText.isNotBlank() &&
                        !retryResult.translatedText.isSceneContextErrorText()
                    ) {
                        retryResult
                    } else {
                        forceRenderedApiResult(
                            text = maskedSafeDialogue,
                            backend = backend,
                            config = config,
                            reason = "structured dialogue reached attempt limit"
                        )
                    }
                    dialogueResult = renderResult
                    if (!renderResult.translatedText.isSceneContextErrorText()) {
                        if (cacheEnabled && renderResult.trustedForContext) {
                            cacheTranslatedText(
                                dialogueHash!!,
                                input.dialogue.orEmpty(),
                                normalizedDialogue,
                                renderResult.translatedText,
                                renderResult.backend,
                                playerName,
                                promptVersion = translationPromptVersion(config),
                                targetLanguage = config.targetLanguage,
                                general = true
                            )
                        }
                    }
                } else {
                    dialogueResult = modelTranslateResult(maskedSafeDialogue, backend, false, config)
                    if (cacheEnabled) {
                        cacheTranslatedText(dialogueHash!!, input.dialogue.orEmpty(), normalizedDialogue, maskedSafeDialogue, backend, playerName, promptVersion = translationPromptVersion(config), targetLanguage = config.targetLanguage, general = true)
                    }
                }
            }
        }
        for ((batchIndex, originalIndex) in neededChoiceIndices.withIndex()) {
            val normalizedChoice = normalizedChoices[originalIndex] ?: continue
            val hash = choiceHashes[originalIndex] ?: continue
            val restoredChoice = restoreProtectedTranslation(
                translatedScene.choices[batchIndex],
                protectedChoices[batchIndex]
            )
            val translatedChoice = restoredChoice?.let {
                sanitizeModelTranslation(normalizedChoice, it, config)
            }.orEmpty()
            val maskedSafeChoice = enforceMaskedTranslationPolicy(normalizedChoice, translatedChoice, general = !useSakuraPrompt)
            if (isMaskedSourcePreserved(normalizedChoice, maskedSafeChoice, general = !useSakuraPrompt)) {
                choiceResults[originalIndex] = modelTranslateResult(maskedSafeChoice, MASKED_TEXT_BACKEND, true, config)
                continue
            }
            val choiceSafety = if (maskedSafeChoice.isBlank()) {
                TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
            } else restoredChoice?.let {
                classifyTranslationSafety(normalizedChoice, maskedSafeChoice, playerName)
            } ?: TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
            if (choiceSafety.status != TranslationSafetyStatus.OK) {
                logUnsafeTranslationSafety("Structured scene choice[$originalIndex] needs repair", choiceSafety)
                FgoLogger.warn(tag, "Structured scene choice[$originalIndex] returned unsafe Japanese; retrying single path")
                val retrySiblingChoices = normalizedChoices.mapIndexedNotNull { otherIndex, otherText ->
                    otherText.takeIf { otherIndex != originalIndex && !it.isNullOrBlank() }
                }
                val retryResult = translateInternal(
                    input.choices[originalIndex],
                    maxTokens = BATCH_TRANSLATION_MAX_TOKENS,
                    previousDialogueContexts = activePreviousDialogueContexts,
                    currentSpeaker = currentSpeaker,
                    currentSpeakerSourceName = currentSpeakerSourceName,
                    translateAsChoices = true,
                    maxApiAttempts = MAX_TRANSLATION_API_ATTEMPTS - 1,
                    forceFreshTranslation = forceFreshTranslation,
                    sceneDialogueContext = normalizedDialogue,
                    siblingChoiceContexts = retrySiblingChoices
                )
                choiceResults[originalIndex] = if (retryResult.translatedText.isNotBlank() &&
                    !retryResult.translatedText.isSceneContextErrorText()
                ) {
                    retryResult
                } else {
                    forceRenderedApiResult(
                        text = maskedSafeChoice,
                        backend = backend,
                        config = config,
                        reason = "structured choice[$originalIndex] reached attempt limit"
                    )
                }
                continue
            }
            choiceResults[originalIndex] = modelTranslateResult(maskedSafeChoice, backend, false, config)
            if (cacheEnabled) {
                cacheTranslatedText(hash, input.choices[originalIndex], normalizedChoice, maskedSafeChoice, backend, playerName, promptVersion = translationPromptVersion(config), targetLanguage = config.targetLanguage, general = true)
            }
        }

        FgoLogger.info(tag, "Structured scene translation complete: backend=$backend")
        return SceneTranslateResult(
            name = nameResult,
            dialogue = dialogueResult,
            choices = choiceResults.map { it ?: TranslateResult("", "none", true) },
            voiceHint = translatedScene.voiceHint
                ?.takeIf {
                    requestVoiceHint &&
                        dialogueResult?.translatedText?.isNotBlank() == true &&
                        dialogueResult?.trustedForContext == true
                }
        ).forTargetLocale(config, input)
    }

    private suspend fun getRuntimeConfig(): RuntimeConfig {
        val now = System.currentTimeMillis()
        val playerProfile = userProfile.getPlayerProfile()
        val playerName = playerProfile.name
        val profile = settingsRepository.apiProfile.first().resolved()
        val loaded = RuntimeConfig(
            backend = profile.backend,
            apiKey = profile.apiKey,
            apiBaseUrl = profile.endpoint,
            apiModel = profile.model,
            playerName = playerName,
            playerGender = playerProfile.gender,
            cacheEnabled = settingsRepository.cacheEnabled.first(),
            targetLanguage = settingsRepository.targetLanguage.first(),
            glossaryCacheKey = settingsRepository.dbSha256.first().ifBlank { "online-db-pending" },
            samplingSettings = profile.sampling,
            requestOptions = profile.requestOptions
        )
        cachedRuntimeConfig?.let { cached ->
            if (
                cached.playerName != loaded.playerName ||
                cached.playerGender != loaded.playerGender
            ) {
                clearCharacterNameCaches()
                FgoLogger.info(tag, "Player profile changed; local glossary cache cleared")
            }
            if (cached == loaded && now - cachedRuntimeConfigAt < RUNTIME_CONFIG_CACHE_TTL_MS) {
                return cached
            }
        }

        cachedRuntimeConfig = loaded
        cachedRuntimeConfigAt = now
        FgoLogger.debug(tag, "Runtime config refreshed")
        return loaded
    }

    private fun TranslateResult.forTargetLocale(
        config: RuntimeConfig,
        punctuationSourceText: String? = null
    ): TranslateResult {
        val normalizedTargetLocale = SettingsRepository.normalizeTargetLanguage(config.targetLanguage)
        val localized = when {
            isEnglishTarget(normalizedTargetLocale) -> copy(targetLocale = normalizedTargetLocale)
            isTraditionalTarget(normalizedTargetLocale) && hasReviewedTraditionalName ->
                copy(targetLocale = normalizedTargetLocale)
            isTraditionalTarget(normalizedTargetLocale) -> copy(
                translatedText = toTraditionalChinese(translatedText),
                targetLocale = normalizedTargetLocale
            )
            targetLocale == normalizedTargetLocale -> copy(targetLocale = normalizedTargetLocale)
            else -> copy(
                translatedText = toTargetChinese(translatedText, normalizedTargetLocale),
                targetLocale = normalizedTargetLocale
            )
        }
        return if (punctuationSourceText != null && !localized.isFailure &&
            !localized.translatedText.isSceneContextErrorText()
        ) {
            localized.copy(translatedText = TranslationPunctuationNormalizer.normalize(
                localized.translatedText, normalizedTargetLocale, punctuationSourceText))
        } else {
            localized
        }
    }

    private fun TranslateResult.withDialogueSubtitleRows(count: Int): TranslateResult {
        if (count <= 0 || isFailure) return this
        val rows = dialogueSubtitleTranslatedRows(translatedText, count)
            ?: return copy(isFailure = true, trustedForContext = false, countsAsUsage = false)
        return copy(translatedText = rows.joinToString("\n"), dialogueSubtitleRows = rows)
    }

    private fun List<TranslateResult?>.completeForTargetLocale(
        config: RuntimeConfig,
        sourceTexts: List<String>
    ): List<TranslateResult> {
        return mapIndexed { index, result ->
            (result ?: TranslateResult("", "none", true)).forTargetLocale(
                config,
                sourceTexts.getOrNull(index).orEmpty()
            )
        }
    }

    private fun SceneTranslateResult.forTargetLocale(
        config: RuntimeConfig,
        input: SceneTranslateInput
    ): SceneTranslateResult {
        val applyChineseQuoteStyle = !isEnglishTarget(config.targetLanguage)
        return SceneTranslateResult(
            name = name?.forTargetLocale(config),
            dialogue = dialogue
                ?.forTargetLocale(config, input.dialogue.orEmpty())
                ?.let { if (applyChineseQuoteStyle) it.withFinalChineseQuoteStyle() else it },
            choices = choices.mapIndexed { index, result ->
                result
                    .forTargetLocale(config, input.choices.getOrNull(index).orEmpty())
                    .let { if (applyChineseQuoteStyle) it.withFinalChineseQuoteStyle() else it }
            },
            voiceHint = voiceHint,
            generalPreparedSourceDialogue = if (usesSakuraPrompt(config)) null else input.dialogue
        )
    }

    private fun TranslateResult.withFinalChineseQuoteStyle(): TranslateResult {
        val normalizedText = FgoDialogueSymbols.normalizeFinalChineseQuotes(translatedText)
        if (normalizedText == translatedText) return this
        return copy(translatedText = normalizedText)
    }

    private fun modelTranslateResult(
        translatedText: String,
        backend: String,
        cached: Boolean,
        config: RuntimeConfig,
        trustedForContext: Boolean = true
    ): TranslateResult {
        val outputLocale = SettingsRepository.normalizeTargetLanguage(config.targetLanguage)
        return TranslateResult(
            translatedText = translatedText,
            backend = backend,
            cached = cached,
            targetLocale = outputLocale,
            trustedForContext = trustedForContext && !(backend == MASKED_TEXT_BACKEND &&
                !usesSakuraPrompt(config) && GeneralReferenceMarkPolicy.containsRun(translatedText)),
        )
    }

    private fun forceRenderedApiResult(
        text: String,
        backend: String,
        config: RuntimeConfig,
        reason: String
    ): TranslateResult {
        val renderText = text.trim().ifBlank { localizedTranslationText(R.string.translation_failed_empty_output) }
        FgoLogger.warn(tag, "$reason; force-rendering without cache")
        return modelTranslateResult(
            translatedText = renderText,
            backend = backend,
            cached = false,
            config = config,
            trustedForContext = false
        ).copy(countsAsUsage = text.isNotBlank())
    }

    private suspend fun correctGlossaryOcrSource(
        text: String, playerName: String, label: String, wholeName: Boolean = false
    ): GlossaryOcrCorrection {
        if (!GlossaryOcrCorrector.mightNeedCorrection(text)) return GlossaryOcrCorrection(text)
        val corrector = glossaryOcrCorrector.snapshot()
        val result = if (wholeName) corrector.correctName(text, playerName) else corrector.correctText(text, playerName)
        if (result.changed) FgoLogger.debug(tag, "Glossary OCR correction ($label): " +
            result.edits.joinToString { "${it.before}->${it.after} [${it.canonical}]" } +
            "; policy=${GlossaryOcrCorrector.CACHE_POLICY}")
        return result
    }

    private suspend fun getCachedTerms(): List<TermEntity> {
        cachedTerms?.let { return it }
        val loaded = mergeCachedGlossaryTerms(
            getCachedTermRows(),
            getCachedCharacterNames().flatMap(::characterTermEntries)
        )
            .let { enrichCharacterTermGenders(it, characterGenderLookup, ::normalizeNameLookup) }
        cachedTerms = loaded
        if (loaded.isEmpty()) {
            FgoLogger.warn(tag, "Glossary database is empty; RAG and name protection are disabled")
        } else {
            FgoLogger.debug(tag, "Glossary terms cached: ${loaded.size}")
        }
        return loaded
    }

    private fun filterDialogueMatchedTerms(matchedTerms: List<TermEntity>): List<TermEntity> {
        val filtered = matchedTerms.filterNot(::isAmbiguousDialogueCharacterTerm)
        if (filtered.size != matchedTerms.size) {
            FgoLogger.info(tag, "Dialogue RAG skipped ambiguous character term(s)")
        }
        return filtered
    }

    private fun isAmbiguousDialogueCharacterTerm(term: TermEntity): Boolean {
        if (term.category != "character" && term.category != "character_part") return false
        return isAmbiguousDialogueCharacterLookup(normalizeNameLookup(term.jpTerm))
    }

    private fun isAmbiguousDialogueCharacterLookup(lookupKey: String): Boolean {
        return lookupKey in AMBIGUOUS_DIALOGUE_CHARACTER_LOOKUPS
    }

    private suspend fun getCachedTermRows(): List<TermEntity> {
        cachedTermRows?.let { return it }
        val loaded = termDao.getAllTerms()
        cachedTermRows = loaded
        FgoLogger.debug(tag, "Term rows cached: ${loaded.size}")
        return loaded
    }

    private suspend fun getCachedCharacterNames(): List<CharacterNameEntity> =
        characterGenderLookup.characters()

    private suspend fun loadCharacterNames(): List<CharacterNameEntity> {
        val downloadedNames = termDao.getAllCharacterNames()
        val downloadedGenderByName = downloadedNames.associate { character ->
            TextNormalizer.normalizeForTranslation(character.jpName) to character.gender
        }
        val localNames = localGlossaryDao.getAllCharacterNames().map { localName ->
            CharacterNameEntity(
                jpName = localName.jpName,
                cnName = localName.cnName,
                gender = downloadedGenderByName[
                    TextNormalizer.normalizeForTranslation(localName.jpName)
                ].orEmpty(),
                aliases = localName.aliases
            )
        }
        localCharacterOverrideKeys = localNames.flatMap(::characterLookupKeys).toSet()
        val loaded = (localNames + downloadedNames)
            .distinctBy { TextNormalizer.normalizeForTranslation(it.jpName) }
        FgoLogger.debug(tag, "Character names cached: ${loaded.size} (local=${localNames.size})")
        return loaded
    }

    private suspend fun getCachedTermLookup(
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): Map<String, String> {
        val english = isEnglishTarget(targetLanguage)
        val cached = if (english) cachedTermLookupEn else cachedTermLookup
        cached?.let { return it }
        val loaded = LinkedHashMap<String, String>()
        val sources = LinkedHashMap<String, String>()
        getCachedTermRows().forEach { term ->
            val target = if (english) term.enTerm else term.cnTerm
            if (target.isBlank()) return@forEach
            val keys = listOf(term.jpTerm) + aliases(term.aliases)
            keys.forEach { key ->
                val normalizedKey = TextNormalizer.normalizeForTranslation(key)
                if (normalizedKey.isNotBlank()) {
                    loaded.putIfAbsent(normalizedKey, target)
                    sources.putIfAbsent(normalizedKey, term.jpTerm)
                }
            }
        }
        if (english) cachedTermLookupEn = loaded else {
            cachedTermSourceLookup = sources
            cachedTermLookup = loaded
        }
        FgoLogger.debug(tag, "Term lookup cached (${if (english) "en" else "zh"}): ${loaded.size}")
        return loaded
    }

    private suspend fun getCachedCharacterNameLookup(
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): Map<String, String> {
        val english = isEnglishTarget(targetLanguage)
        val cached = if (english) cachedCharacterNameLookupEn else cachedCharacterNameLookup
        cached?.let { return it }
        val loaded = LinkedHashMap<String, String>()
        val sources = LinkedHashMap<String, String>()
        getCachedCharacterNameVariants().forEach { variant ->
            val target = if (english) variant.enName else variant.cnName
            if (variant.lookupKey.isNotBlank() && target.isNotBlank()) {
                loaded.putIfAbsent(variant.lookupKey, target)
                sources.putIfAbsent(variant.lookupKey, variant.canonicalSource)
            }
        }
        if (english) cachedCharacterNameLookupEn = loaded else {
            cachedCharacterSourceLookup = sources
            cachedCharacterNameLookup = loaded
        }
        FgoLogger.debug(tag, "Character name lookup cached (${if (english) "en" else "zh"}): ${loaded.size}")
        return loaded
    }

    private suspend fun getCachedCharacterNameVariants(): List<NormalizedCharacterNameVariant> {
        cachedCharacterNameVariants?.let { return it }
        // Component rows generated by the glossary build (no separator in the JP name)
        // must win over parts synthesised from a longer row, because a longer row can
        // reorder its EN words (e.g. ヴァン・ホーエンハイム・パラケルスス -> Paracelsus von Hohenheim).
        val loaded = getCachedCharacterNames()
            .sortedBy { splitNameComponents(it.jpName).size }
            .flatMap(::characterNameVariants)
            .mapNotNull { variant ->
                val lookupKey = normalizeNameLookup(variant.jpName)
                val cnLookupKey = normalizeNameLookup(variant.cnName)
                val enLookupKey = normalizeNameLookup(variant.enName)
                if (lookupKey.isBlank() || (variant.cnName.isBlank() && variant.enName.isBlank())) {
                    null
                } else {
                    NormalizedCharacterNameVariant(
                        jpName = variant.jpName,
                        cnName = variant.cnName,
                        enName = variant.enName,
                        lookupKey = lookupKey,
                        cnLookupKey = cnLookupKey,
                        enLookupKey = enLookupKey,
                        canonicalSource = variant.canonicalSource
                    )
                }
            }
            .distinctBy { it.lookupKey }
        cachedCharacterNameVariants = loaded
        FgoLogger.debug(tag, "Character name variants cached: ${loaded.size}")
        return loaded
    }

    private suspend fun findExactVisibleCharacterNameTranslation(
        normalizedText: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        useTraditionalOverrides: Boolean = false
    ): TranslateResult? {
        val english = isEnglishTarget(targetLanguage)
        val character = NameBoxLookupPolicy.findCharacter(
            sourceText = normalizedText,
            characters = getCachedCharacterNames(),
            english = english
        ) ?: return null
        val target = if (english) character.enName else character.cnName
        val reviewed = reviewedTraditionalTarget(character.jpName, target, useTraditionalOverrides)
        return TranslateResult(
            translatedText = sanitizeVisibleCharacterNameResult(reviewed ?: target, preserveScript = reviewed != null),
            backend = "character-db",
            cached = true,
            hasReviewedTraditionalName = reviewed != null
        )
    }

    /**
     * Gender is prompt metadata, so only an exact variant that identifies one
     * canonical character may supply it. Shared generated parts such as オルタ
     * deliberately return no gender instead of borrowing the first DB row.
     */
    private suspend fun findUniqueCharacterGender(normalizedName: String): String {
        val sourceName = parseCharacterNameState(normalizedName)?.baseName ?: normalizedName
        if (sourceName.isBlank() || splitCombinedSpeakerNameParts(sourceName).isNotEmpty()) return ""
        val lookupKey = normalizeNameLookup(TextNormalizer.stripRubyAnnotations(sourceName))
        if (lookupKey.isBlank()) return ""

        return characterGenderLookup.find(lookupKey)
    }

    private fun normalizeCharacterGender(gender: String): String = when (gender.trim()) {
        "女性" -> "女性"
        "男性" -> "男性"
        "性別不明", "性别不明" -> "性别不明"
        else -> ""
    }

    private fun playerGenderToCharacterGender(playerGender: String): String = when (
        SettingsRepository.normalizePlayerGender(playerGender)
    ) {
        SettingsRepository.PLAYER_GENDER_MALE -> "男性"
        SettingsRepository.PLAYER_GENDER_FEMALE -> "女性"
        else -> ""
    }

    private suspend fun resolveCurrentSpeakerGender(
        normalizedName: String,
        playerName: String,
        playerGender: String
    ): String {
        val configuredPlayerGender = playerGenderToCharacterGender(playerGender)
        val speakerBaseName = parseCharacterNameState(normalizedName)?.baseName ?: normalizedName
        val speakerKey = normalizeNameLookup(TextNormalizer.stripRubyAnnotations(speakerBaseName))
        val playerKey = normalizeNameLookup(
            TextNormalizer.stripRubyAnnotations(
                TextNormalizer.normalizeForTranslation(playerName)
            )
        )
        if (speakerKey.isNotBlank() && playerKey.isNotBlank() && speakerKey == playerKey) {
            return configuredPlayerGender
        }
        return findUniqueCharacterGender(normalizedName)
    }

    private suspend fun findCharacterNameTranslation(
        normalizedText: String,
        allowOcrWrappedMatch: Boolean = false,
        allowAmbiguousDialogueName: Boolean = true,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        useTraditionalOverrides: Boolean = false
    ): String? {
        val lookupCandidates = exactLookupCandidates(normalizedText)
            .map { normalizeNameLookup(TextNormalizer.stripRubyAnnotations(it)) }
            .filter { it.isNotBlank() }
            .distinct()
        if (!allowAmbiguousDialogueName && lookupCandidates.any(::isAmbiguousDialogueCharacterLookup)) {
            FgoLogger.info(tag, "Character exact skipped for ambiguous dialogue name: $normalizedText")
            return null
        }
        val english = isEnglishTarget(targetLanguage)
        val nameLookup = getCachedCharacterNameLookup(targetLanguage)
        for (candidate in lookupCandidates) {
            nameLookup[candidate]?.let { target ->
                return preferredTraditionalTarget(candidate, target, useTraditionalOverrides,
                    canonicalSource = cachedCharacterSourceLookup[candidate].orEmpty())
            }
        }

        val lookupText = lookupCandidates.firstOrNull() ?: return null
        val variants = getCachedCharacterNameVariants()

        if (allowOcrWrappedMatch) {
            findOcrWrappedCharacterNameTranslation(lookupText, variants, targetLanguage, useTraditionalOverrides)?.let { return it }
        }

        translateCharacterNameComponents(normalizedText, variants, targetLanguage, useTraditionalOverrides)?.let { return it }

        if (isShortKanaOnlyName(lookupText)) {
            FgoLogger.info(tag, "Character fuzzy skipped for short kana name: $normalizedText")
            return null
        }

        variants.firstOrNull { variant ->
            isMeaningfulSuffixedNameLookup(lookupText, variant.lookupKey)
        }?.let {
            FgoLogger.info(tag, "Character fuzzy skipped for suffixed name: $normalizedText -> ${it.jpName}")
            return null
        }

        variants.firstOrNull { variant ->
            isLikelyOcrNameMatch(lookupText, variant.lookupKey)
        }
            ?.let {
                val target = if (english) it.enName else preferredTraditionalTarget(
                    it.jpName, it.cnName, useTraditionalOverrides, it.canonicalSource)
                if (target.isNotBlank()) {
                    FgoLogger.info(tag, "Character fuzzy HIT: $normalizedText -> ${it.jpName}")
                    return target
                }
            }

        return null
    }

    private suspend fun resolveCharacterNameWithState(
        normalizedName: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): TranslateResult? {
        if (isEnglishTarget(targetLanguage)) {
            return resolveEnglishCharacterNameWithState(normalizedName, targetLanguage)
        }
        val stateName = parseCharacterNameState(normalizedName) ?: return null
        val baseTranslation = findCharacterNameTranslation(
            stateName.baseName,
            allowOcrWrappedMatch = true,
            targetLanguage = targetLanguage
        ) ?: return null
        val baseName = sanitizeCharacterNameResult(baseTranslation).takeIf { it.isNotBlank() } ?: return null

        val stateTranslation = translateCharacterNameState(stateName.stateText, targetLanguage)
        if (stateTranslation == null) {
            FgoLogger.warn(tag, "Character name state could not be translated safely: ${stateName.stateText}")
            return TranslateResult(baseName, "character-db", true)
        }

        val composed = composeCharacterNameWithState(baseName, stateTranslation.translatedText)
            ?: return TranslateResult(baseName, "character-db", true)
        val backend = if (stateTranslation.backend == "character-state") {
            "character-db"
        } else {
            "character-db+${stateTranslation.backend}"
        }
        return TranslateResult(composed, backend, stateTranslation.cached)
    }

    /**
     * English-only name+state resolution.
     *
     * Full name hit -> 0 API. State hit in the English glossary -> 0 API.
     * Partial hit -> the whole name goes to the API with the resolved base as a hint.
     * Invalid/failed API result -> base name only (never Japanese text in an English name).
     */
    private suspend fun resolveEnglishCharacterNameWithState(
        normalizedName: String,
        targetLanguage: String
    ): TranslateResult? {
        findExactVisibleCharacterNameTranslation(normalizedName, targetLanguage)?.let { return it }
        val stateName = parseCharacterNameState(normalizedName) ?: return null
        val baseTranslation = findCharacterNameTranslation(
            stateName.baseName,
            allowOcrWrappedMatch = true,
            targetLanguage = targetLanguage
        ) ?: return null
        val baseName = sanitizeCharacterNameResult(baseTranslation).takeIf { it.isNotBlank() } ?: return null

        findTermTranslation(stateName.stateText, targetLanguage)?.let { state ->
            val cleanState = sanitizeNameStateTranslation(stateName.stateText, state, targetLanguage)
            if (isUsableNameStateTranslation(stateName.stateText, cleanState, targetLanguage)) {
                composeCharacterNameWithState(baseName, cleanState)?.let {
                    return TranslateResult(it, "character-db+glossary", true)
                }
            }
        }

        translateEnglishNameWithState(
            normalizedName = normalizedName,
            baseSource = stateName.baseName,
            baseTranslation = baseName
        )?.let { return it }

        FgoLogger.warn(tag, "English name state could not be translated safely: ${stateName.stateText}")
        return TranslateResult(baseName, "character-db", true)
    }

    private suspend fun translateEnglishNameWithState(
        normalizedName: String,
        baseSource: String,
        baseTranslation: String
    ): TranslateResult? {
        val hint = NameTranslationHint(
            source = baseSource,
            target = baseTranslation
        )
        val result = translateInternal(
            japaneseText = normalizedName,
            translateAsName = true,
            nameHints = listOf(hint),
            maxTokens = UTILITY_PROMPT_MAX_TOKENS,
            useTranslationCache = true
        )
        val translated = result.translatedText.trim()
        if (!EnglishNameValidation.isValidFullName(
                sourceName = normalizedName,
                translatedName = translated,
                baseTranslation = baseTranslation,
                maxLength = NAME_WITH_STATE_MAX_TRANSLATED_LENGTH
            )
        ) {
            return null
        }
        return result.copy(translatedText = translated)
    }

    private suspend fun resolveCombinedCharacterNames(
        normalizedName: String,
        playerName: String,
        targetLanguage: String
    ): TranslateResult? {
        val parts = splitCombinedSpeakerNameParts(normalizedName)
        if (parts.size !in 2..COMBINED_NAME_MAX_PARTS) return null

        val resolvedParts = parts.map { part ->
            resolveCombinedCharacterNamePart(part, playerName, targetLanguage) ?: return null
        }
        val composed = composeCombinedCharacterName(
            parts = resolvedParts.map { it.translatedText },
            targetLanguage = targetLanguage
        ) ?: return null

        return TranslateResult(
            translatedText = composed,
            backend = "character-db",
            cached = resolvedParts.all { it.cached },
        )
    }

    private suspend fun resolveCombinedCharacterNamePart(
        namePart: String,
        playerName: String,
        targetLanguage: String
    ): TranslateResult? {
        val normalizedPart = TextNormalizer.normalizeForTranslation(namePart)
        if (normalizedPart.isBlank()) return null

        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        if (normalizedPlayerName.isNotBlank() &&
            normalizeNameLookup(normalizedPart) == normalizeNameLookup(normalizedPlayerName)
        ) {
            return TranslateResult(normalizedPlayerName, "player-name", true)
        }

        val resolved = resolveCharacterNameWithState(normalizedPart, targetLanguage)
            ?: findCharacterNameTranslation(
                normalizedPart,
                allowOcrWrappedMatch = true,
                targetLanguage = targetLanguage
            )?.let {
                TranslateResult(sanitizeCharacterNameResult(it), "character-db", true)
            }
        if (resolved == null) return null
        if (isEnglishTarget(targetLanguage) &&
            !isUsableEnglishCombinedNamePart(resolved.translatedText)
        ) {
            return null
        }
        return resolved
    }

    /**
     * Guards the English combined-name path: a part must be Latin text and must not contain
     * Chinese characters or kana, so an English target can never render Chinese name parts.
     */
    private fun isUsableEnglishCombinedNamePart(text: String): Boolean {
        return !EnglishNameValidation.containsCjkOrKana(text) &&
            EnglishNameValidation.hasLatinLetter(text)
    }

    private fun splitCombinedSpeakerNameParts(normalizedName: String): List<String> {
        val text = TextNormalizer.stripRubyAnnotations(normalizedName).trim()
        if (text.isBlank() || text.any { it == '\n' || it == '\r' }) return emptyList()
        if (!text.any { it == '＆' || it == '&' }) return emptyList()

        return text
            .split(Regex("[＆&]+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun parseCharacterNameState(normalizedName: String): CharacterNameState? {
        val text = normalizedName.trim()
        if (text.length < 4 || text.any { it == '\n' || it == '\r' }) return null
        val close = text.lastOrNull() ?: return null
        if (close != ')' && close != '）') return null

        val openIndex = maxOf(text.lastIndexOf('('), text.lastIndexOf('（'))
        if (openIndex <= 0 || openIndex >= text.lastIndex) return null

        val baseName = text.substring(0, openIndex).trim()
        val stateText = text.substring(openIndex + 1, text.lastIndex).trim()
        if (baseName.isBlank() || stateText.isBlank()) return null
        if (stateText.length > NAME_STATE_MAX_SOURCE_LENGTH) return null
        if (!containsJapaneseScript(baseName)) return null
        if (!TextNormalizer.hasTranslatableContent(stateText)) return null
        return CharacterNameState(baseName, stateText)
    }

    private suspend fun translateCharacterNameState(
        stateText: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): TranslateResult? {
        fallbackCharacterNameState(stateText, targetLanguage)?.let { fallback ->
            if (!stateText.any(::isJapaneseKana)) return fallback
        }

        findTermTranslation(stateText, targetLanguage)?.let {
            val state = sanitizeNameStateTranslation(stateText, it, targetLanguage)
            if (isUsableNameStateTranslation(stateText, state, targetLanguage)) {
                return TranslateResult(state, "glossary", true)
            }
        }
        val translated = translateInternal(
            japaneseText = stateText,
            maxTokens = DIALOGUE_TRANSLATION_MAX_TOKENS,
            restoreSourcePunctuation = false
        )
        val state = sanitizeNameStateTranslation(stateText, translated.translatedText, targetLanguage)
        if (isUsableNameStateTranslation(stateText, state, targetLanguage)) {
            return translated.copy(translatedText = state)
        }
        return fallbackCharacterNameState(stateText, targetLanguage)
    }

    private fun fallbackCharacterNameState(
        stateText: String,
        targetLanguage: String
    ): TranslateResult? {
        // English never uses the Simplified-Chinese pseudo translation as a fallback.
        if (isEnglishTarget(targetLanguage)) return null
        val state = sanitizeNameStateTranslation(
            sourceText = stateText,
            translatedText = toSimplifiedChinese(stateText),
            targetLanguage = targetLanguage
        )
        return if (isUsableNameStateTranslation(stateText, state)) {
            TranslateResult(state, "character-state", true)
        } else {
            null
        }
    }

    private fun composeCharacterNameWithState(baseName: String, stateText: String): String? {
        if (baseName.isBlank() || stateText.isBlank()) return null
        val composed = "$baseName（$stateText）"
        if (composed.length > NAME_WITH_STATE_MAX_TRANSLATED_LENGTH) return null
        if (composed.any(::isJapaneseKana)) return null
        return composed
    }

    private fun sanitizeNameTextForTarget(
        sourceText: String,
        translatedText: String,
        targetLanguage: String
    ): String = when (SettingsRepository.normalizeTargetLanguage(targetLanguage)) {
        SettingsRepository.TARGET_LANGUAGE_TRADITIONAL ->
            sanitizeTraditionalModelTranslation(sourceText, translatedText)
        SettingsRepository.TARGET_LANGUAGE_ENGLISH ->
            sanitizeEnglishModelTranslation(sourceText, translatedText)
        else -> sanitizeTranslation(sourceText, translatedText)
    }

    /** True when the result contains at least one character in the target script. */
    private fun hasTargetScript(text: String, targetLanguage: String): Boolean {
        return if (SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH
        ) {
            text.any { it in 'a'..'z' || it in 'A'..'Z' }
        } else {
            containsCjkIdeograph(text)
        }
    }

    private fun sanitizeNameStateTranslation(
        sourceText: String,
        translatedText: String,
        targetLanguage: String
    ): String {
        return sanitizeNameTextForTarget(sourceText, translatedText, targetLanguage)
            .lineSequence()
            .firstOrNull()
            .orEmpty()
            .trim()
            .stripOuterNameStateBrackets()
            .trim()
            .trimEnd { it.isNameStateTrailingPunctuation() }
            .trim()
    }

    private fun isUsableNameStateTranslation(
        sourceText: String,
        stateText: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): Boolean {
        if (stateText.isBlank()) return false
        if (stateText.length > NAME_STATE_MAX_TRANSLATED_LENGTH) return false
        if (stateText.any(::isJapaneseKana)) return false
        if (isEnglishTarget(targetLanguage) &&
            !EnglishNameValidation.isValidState(stateText, NAME_STATE_MAX_TRANSLATED_LENGTH)
        ) {
            return false
        }
        if (stateText.any { it in setOf('\n', '\r', '。', '！', '？', '!', '?') }) return false
        if (stateText.any { it in setOf('(', ')', '（', '）', '[', ']', '［', '］') }) return false
        return !(
            sourceText.any(::isJapaneseKana) &&
                normalizeNameLookup(sourceText) == normalizeNameLookup(stateText)
            )
    }

    private fun String.stripOuterNameStateBrackets(): String {
        var text = trim()
        var changed = true
        while (changed && text.length >= 2) {
            changed = false
            val first = text.first()
            val last = text.last()
            if ((first == '(' || first == '（') && (last == ')' || last == '）')) {
                text = text.substring(1, text.lastIndex).trim()
                changed = true
            }
        }
        return text
    }

    private fun Char.isNameStateTrailingPunctuation(): Boolean {
        return this in setOf('。', '.', '．', '、', ',', '，', '!', '！', '?', '？')
    }

    private fun findOcrWrappedCharacterNameTranslation(
        lookupText: String,
        variants: List<NormalizedCharacterNameVariant>,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        useTraditionalOverrides: Boolean = false
    ): String? {
        val english = isEnglishTarget(targetLanguage)
        return variants.asSequence()
            .filter { variant -> isLikelyOcrWrappedName(lookupText, variant.lookupKey) }
            .maxByOrNull { variant -> variant.lookupKey.length }
            ?.also { variant ->
                FgoLogger.info(tag, "Character OCR-wrapped HIT: $lookupText -> ${variant.jpName}")
            }
            ?.let { if (english) it.enName else preferredTraditionalTarget(
                    it.jpName, it.cnName, useTraditionalOverrides, it.canonicalSource) }
            ?.takeIf(String::isNotBlank)
    }

    private fun isLikelyOcrWrappedName(input: String, candidate: String): Boolean {
        if (candidate.length < 3) return false
        if (input == candidate) return false
        if (input.length !in (candidate.length + 1)..(candidate.length + 3)) return false

        val start = input.indexOf(candidate)
        if (start < 0) return false

        val prefix = input.substring(0, start)
        val suffix = input.substring(start + candidate.length)
        val extra = prefix + suffix
        return extra.length in 1..3 && extra.all { isJapaneseKana(it) || it.isNameOcrNoisePunctuation() }
    }

    private fun translateCharacterNameComponents(
        normalizedText: String,
        variants: List<NormalizedCharacterNameVariant>,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        useTraditionalOverrides: Boolean = false
    ): String? {
        val parts = splitNameComponents(TextNormalizer.stripRubyAnnotations(normalizedText))
        if (parts.size < 2) return null
        val english = isEnglishTarget(targetLanguage)

        val translatedParts = parts.map { part ->
            val lookupPart = normalizeNameLookup(part)
            val target = variants.firstOrNull { variant -> lookupPart == variant.lookupKey }
                ?.let { if (english) it.enName else preferredTraditionalTarget(
                    it.jpName, it.cnName, useTraditionalOverrides, it.canonicalSource) }
                .orEmpty()
            target.ifBlank { return null }
        }
        return translatedParts.joinToString(if (english) " " else "\u00B7")
    }

    private suspend fun findTermTranslation(
        normalizedText: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        useTraditionalOverrides: Boolean = false
    ): String? {
        val lookupCandidates = exactLookupCandidates(normalizedText)
            .map(TextNormalizer::normalizeForTranslation)
            .filter { it.isNotBlank() }
            .distinct()
        val termLookup = getCachedTermLookup(targetLanguage)
        return lookupCandidates.firstNotNullOfOrNull { candidate ->
            termLookup[candidate]?.let { target ->
                preferredTraditionalTarget(candidate, target, useTraditionalOverrides,
                    canonicalSource = cachedTermSourceLookup[candidate].orEmpty())
            }
        }
    }

    private fun exactLookupCandidates(normalizedText: String): List<String> {
        return listOf(
            normalizedText,
            TextNormalizer.stripRubyAnnotations(normalizedText)
        )
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun aliases(rawAliases: String?): List<String> {
        return rawAliases.orEmpty()
            .trim('[', ']')
            .split(',')
            .map { it.trim('"', ' ', '\t', '\r', '\n') }
            .filter { it.isNotBlank() }
    }

    private fun characterTermEntries(character: CharacterNameEntity): List<TermEntity> {
        return buildList {
            add(
                TermEntity(
                    jpTerm = character.jpName,
                    cnTerm = character.cnName,
                    enTerm = character.enName,
                    category = "character",
                    gender = character.gender,
                    aliases = character.aliases
                )
            )
            characterNameComponents(character.jpName, character.cnName, character.enName).forEach { variant ->
                add(
                    TermEntity(
                        jpTerm = variant.jpName,
                        cnTerm = variant.cnName,
                        enTerm = variant.enName,
                        category = "character_part",
                        aliases = "[]"
                    )
                )
            }
        }.distinctBy { normalizeNameLookup(it.jpTerm) }
    }

    private fun characterNameVariants(character: CharacterNameEntity): List<CharacterNameVariant> {
        return buildList {
            add(CharacterNameVariant(character.jpName, character.cnName, character.enName))
            addAll(characterNameComponents(character.jpName, character.cnName, character.enName))
            aliases(character.aliases).forEach { alias ->
                add(CharacterNameVariant(alias, character.cnName, character.enName, character.jpName))
            }
        }
            .filter { it.jpName.isNotBlank() && (it.cnName.isNotBlank() || it.enName.isNotBlank()) }
            .distinctBy { normalizeNameLookup(it.jpName) }
    }

    private fun characterNameComponents(
        jpName: String,
        cnName: String,
        enName: String
    ): List<CharacterNameVariant> {
        val jpParts = splitNameComponents(jpName)
        val cnParts = splitNameComponents(cnName)
        val enParts = splitNameComponents(enName)
        val byKey = LinkedHashMap<String, CharacterNameVariant>()

        if (jpParts.size >= 2 && jpParts.size == cnParts.size) {
            jpParts.zip(cnParts).forEach { (jpPart, cnPart) ->
                val jpKey = normalizeNameLookup(jpPart)
                if (jpKey.length < 2 || !containsJapaneseScript(jpPart) || cnPart.isBlank()) return@forEach
                byKey.putIfAbsent(jpKey, CharacterNameVariant(jpPart, cnPart))
            }
        }
        if (jpParts.size >= 2 && jpParts.size == enParts.size) {
            jpParts.zip(enParts).forEach { (jpPart, enPart) ->
                val jpKey = normalizeNameLookup(jpPart)
                if (jpKey.length < 2 || !containsJapaneseScript(jpPart) || enPart.isBlank()) return@forEach
                val existing = byKey[jpKey]
                byKey[jpKey] = if (existing == null) {
                    CharacterNameVariant(jpPart, "", enPart)
                } else {
                    existing.copy(enName = enPart)
                }
            }
        }
        return byKey.values.toList()
    }

    private fun splitNameComponents(text: String): List<String> {
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
            .split(Regex("""[\u30FB\uFF65\u00B7\uFF0F/\uFF06&\uFF1D=\s]+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun containsJapaneseScript(text: String): Boolean {
        return text.any { char ->
            char in '\u3040'..'\u30FF' ||
                char in '\uFF66'..'\uFF9D' ||
                char in '\u3400'..'\u9FFF'
        }
    }

    private fun containsCjkIdeograph(text: String): Boolean {
        return text.any { it in '\u3400'..'\u9FFF' }
    }

    private fun characterLookupKeys(character: CharacterNameEntity): List<String> {
        return characterNameVariants(character)
            .map { it.jpName }
            .map(::normalizeNameLookup)
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun normalizeNameLookup(text: String): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFKC)
            .replace(Regex("""[\s　]+"""), "")
            .filterNot { it.isNameLookupPunctuation() }
            .replace('一', 'ー')
            .replace('二', 'ニ')
            .replace('工', 'エ')
            .replace('－', 'ー')
            .replace('-', 'ー')
        // A plate read as ノツブ, カツツ, or ジヤンヌ must reach the same row as the
        // stored ノッブ, カッツ, ジャンヌ; a three-kana name skips the fuzzy stages.
        return KanaFold.smallKana(folded)
    }

    private fun shouldPreserveFullNameBoxText(text: String): Boolean {
        val normalized = TextNormalizer.normalizeForTranslation(text)
        return normalized.hasPairedNameBoxBrackets('《', '》') ||
            normalized.hasPairedNameBoxBrackets('（', '）') ||
            normalized.hasPairedNameBoxBrackets('(', ')') ||
            normalized.lastOrNull()?.isVisibleNameBoxTrailingMark() == true
    }

    private fun String.hasPairedNameBoxBrackets(open: Char, close: Char): Boolean {
        val openIndex = indexOf(open)
        val closeIndex = lastIndexOf(close)
        return openIndex >= 0 && closeIndex > openIndex
    }

    private fun Char.isVisibleNameBoxTrailingMark(): Boolean {
        return this in setOf('?', '？', '!', '！', '…')
    }

    private fun sanitizeCharacterNameResult(name: String): String {
        return toSimplifiedChinese(name)
            .normalizeTranslatedNameSeparators()
            .trim()
            .trimEnd { it.isNameTrailingPunctuation() }
    }

    private fun sanitizeVisibleCharacterNameResult(name: String, preserveScript: Boolean): String {
        return (if (preserveScript) name else toSimplifiedChinese(name))
            .normalizeTranslatedNameSeparators()
            .trim()
    }

    private fun correctPlayerNameOcr(
        sourceText: String,
        playerName: String,
        label: String
    ): String {
        if (EmphasisText.has(sourceText)) return EmphasisText.transform(sourceText) { correctPlayerNameOcr(it, playerName, label) }
        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        val playerLookup = normalizeNameLookup(normalizedPlayerName)
        if (sourceText.isBlank() ||
            normalizedPlayerName.isBlank() ||
            playerLookup.length !in PLAYER_NAME_OCR_MIN_LOOKUP_LENGTH..PLAYER_NAME_OCR_MAX_LOOKUP_LENGTH ||
            !containsJapaneseScript(normalizedPlayerName)
        ) {
            return sourceText
        }

        val candidateLengths = listOf(
            normalizedPlayerName.length,
            normalizedPlayerName.length - 1,
            normalizedPlayerName.length + 1
        )
            .filter { it > 0 }
            .distinct()

        val corrected = StringBuilder(sourceText.length)
        var index = 0
        var changed = false
        while (index < sourceText.length) {
            val matchLength = candidateLengths.firstOrNull { length ->
                index + length <= sourceText.length &&
                    isLikelyPlayerNameOcrMatch(
                        sourceText.substring(index, index + length),
                        normalizedPlayerName,
                        playerLookup
                    )
            }

            if (matchLength == null) {
                corrected.append(sourceText[index])
                index++
                continue
            }

            val candidate = sourceText.substring(index, index + matchLength)
            corrected.append(normalizedPlayerName)
            if (candidate != normalizedPlayerName) {
                changed = true
                FgoLogger.debug(tag, "OCR player name correction ($label): $candidate -> $normalizedPlayerName")
            }
            index += matchLength
        }

        return if (changed) corrected.toString() else sourceText
    }

    private fun isLikelyPlayerNameOcrMatch(
        candidateText: String,
        normalizedPlayerName: String,
        playerLookup: String
    ): Boolean {
        if (candidateText.isBlank() || !containsJapaneseScript(candidateText)) return false
        if (candidateText == normalizedPlayerName) return true

        val candidateLookup = normalizeNameLookup(candidateText)
        if (candidateLookup == playerLookup) return true
        if (candidateLookup.length !in PLAYER_NAME_OCR_MIN_LOOKUP_LENGTH..PLAYER_NAME_OCR_MAX_LOOKUP_LENGTH) {
            return false
        }
        if (kotlin.math.abs(candidateLookup.length - playerLookup.length) > 1) return false
        if (candidateLookup.firstOrNull() != playerLookup.firstOrNull()) return false
        return editDistanceAtMostOne(candidateLookup, playerLookup)
    }

    private fun shouldTranslateUnknownNameWithLlm(normalizedName: String, playerName: String): Boolean {
        if (normalizedName.isBlank()) return false
        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        if (normalizedPlayerName.isNotBlank() &&
            normalizeNameLookup(normalizedName) == normalizeNameLookup(normalizedPlayerName)
        ) {
            return false
        }
        return true
    }

    private suspend fun validateLlmNameResult(
        normalizedName: String,
        result: TranslateResult,
        playerName: String,
        targetLanguage: String
    ): TranslateResult {
        TextNormalizer.canonicalQuestionMask(normalizedName)?.let { mask ->
            return TranslateResult(mask, MASKED_TEXT_BACKEND, true)
        }
        val simplifiedName = sanitizeSceneNameTranslation(
            sourceText = normalizedName,
            translatedText = result.translatedText,
            targetLanguage = targetLanguage
        )
        val maskedSafeName = enforceMaskedTranslationPolicy(normalizedName, simplifiedName)
        return if (isMaskedSourcePreserved(normalizedName, maskedSafeName)) {
            TranslateResult(maskedSafeName, MASKED_TEXT_BACKEND, true)
        } else if (isBadLlmNameTranslation(normalizedName, maskedSafeName, playerName, targetLanguage)) {
            FgoLogger.warn(tag, "LLM name fallback returned unsafe/wrong name; skipping name render")
            result.copy(translatedText = UNTRANSLATED_FALLBACK)
        } else {
            TranslateResult(
                translatedText = maskedSafeName,
                backend = result.backend,
                cached = result.cached,
                targetLocale = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
                trustedForContext = result.trustedForContext,
                countsAsUsage = result.countsAsUsage
            )
        }
    }

    private fun sanitizeSceneNameTranslation(
        sourceText: String,
        translatedText: String,
        targetLanguage: String
    ): String {
        TextNormalizer.canonicalQuestionMask(sourceText)?.let { return it }
        return if (shouldPreserveFullNameBoxText(sourceText)) {
            sanitizeNameTextForTarget(sourceText, translatedText, targetLanguage)
                .lineSequence()
                .firstOrNull()
                .orEmpty()
                .trim()
        } else {
            sanitizeNameTranslation(sourceText, translatedText, targetLanguage)
        }
    }

    private fun sanitizeNameTranslation(
        sourceText: String,
        translatedText: String,
        targetLanguage: String
    ): String {
        TextNormalizer.canonicalQuestionMask(sourceText)?.let { return it }
        return sanitizeNameTextForTarget(sourceText, translatedText, targetLanguage)
            .lineSequence()
            .firstOrNull()
            .orEmpty()
            .trim()
            .trimEnd { it.isNameTrailingPunctuation() }
    }

    private suspend fun isBadLlmNameTranslation(
        sourceText: String,
        translatedText: String,
        playerName: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): Boolean {
        if (TextNormalizer.isQuestionMaskOnly(sourceText)) return false
        val translated = translatedText.trim()
        if (translated.isBlank()) return true
        if (translated.length > NAME_BOX_MAX_TRANSLATED_LENGTH) return true
        if (translated.any(::isJapaneseKana)) return true
        val english = isEnglishTarget(targetLanguage)
        if (english &&
            (EnglishNameValidation.containsCjkOrKana(translated) ||
                !EnglishNameValidation.hasLatinLetter(translated))
        ) {
            return true
        }
        if (!hasAllowedVisibleNamePunctuation(sourceText, translated)) return true
        // A Chinese label can match the Japanese spelling exactly. OCR folding alone is insufficient.
        val sameHanName = !english && sourceText == translated && translated.codePoints().allMatch {
            Character.isIdeographic(it) && Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN
        }
        if (!sameHanName && normalizeNameLookup(sourceText) == normalizeNameLookup(translated)) return true

        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        if (normalizedPlayerName.isNotBlank() &&
            normalizeNameLookup(sourceText) == normalizeNameLookup(normalizedPlayerName)
        ) {
            return true
        }

        return isKnownCharacterTranslationForDifferentName(sourceText, translated)
    }

    private suspend fun isKnownCharacterTranslationForDifferentName(
        sourceText: String,
        translatedText: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): Boolean {
        val translatedKey = normalizeNameLookup(translatedText)
        if (translatedKey.isBlank()) return false
        val sourceKey = normalizeNameLookup(sourceText)
        val english = isEnglishTarget(targetLanguage)
        val matchingTranslatedNames = getCachedCharacterNameVariants()
            .filter { variant ->
                val lookup = if (english) variant.enLookupKey else variant.cnLookupKey
                lookup == translatedKey
            }
        return matchingTranslatedNames.isNotEmpty() &&
            matchingTranslatedNames.none { variant -> variant.lookupKey == sourceKey }
    }

    private fun isShortKanaOnlyName(lookupText: String): Boolean {
        return lookupText.length in 2..4 && lookupText.all(::isJapaneseKana)
    }

    private fun Char.isNameLookupPunctuation(): Boolean {
        return this in setOf(
            '・', '･', '·', '•', '.', '．', '。', '、', ',', '，',
            '!', '！', '?', '？', ':', '：', ';', '；',
            '(', ')', '（', '）', '[', ']', '［', '］',
            '{', '}', '｛', '｝', '「', '」', '『', '』',
            '<', '>', '＜', '＞', '《', '》', '〈', '〉'
        )
    }

    private fun Char.isNameOcrNoisePunctuation(): Boolean {
        return isNameLookupPunctuation() || this in setOf('(', ')', '（', '）')
    }

    private fun Char.isNameTrailingPunctuation(): Boolean {
        return this in setOf('。', '.', '．', '、', ',', '，', '!', '！', '?', '？')
    }

    private fun isLikelyOcrNameMatch(input: String, candidate: String): Boolean {
        if (input.length !in 3..8 || candidate.length !in 3..8) return false
        if (kotlin.math.abs(input.length - candidate.length) > 1) return false
        if (input.firstOrNull() != candidate.firstOrNull()) return false
        return editDistanceAtMostOne(input, candidate)
    }

    private fun isMeaningfulSuffixedNameLookup(input: String, candidate: String): Boolean {
        if (input.length <= candidate.length || !input.startsWith(candidate)) return false
        if (input.length - candidate.length > 2) return false
        return input.substring(candidate.length).all { it.isLatinLetterOrDigit() }
    }

    private fun Char.isLatinLetterOrDigit(): Boolean {
        return this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9'
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        if (a == b) return true
        if (kotlin.math.abs(a.length - b.length) > 1) return false

        var i = 0
        var j = 0
        var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++
                j++
                continue
            }
            edits++
            if (edits > 1) return false
            when {
                a.length > b.length -> i++
                b.length > a.length -> j++
                else -> {
                    i++
                    j++
                }
            }
        }
        if (i < a.length || j < b.length) edits++
        return edits <= 1
    }

    private suspend fun lookupCachedTranslation(
        hash: String,
        sourceText: String,
        playerName: String,
        label: String,
        keyParts: String = "",
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        general: Boolean = false,
        subtitleRowCount: Int = 0
    ): String? {
        var rejectedFromMemory = false
        getMemoryCachedTranslation(hash)?.let { cached ->
            validateCachedTranslation(hash, sourceText, cached, playerName, targetLanguage, general, subtitleRowCount)?.let { validCached ->
                FgoLogger.info(tag, "$label memory HIT, hash=${hash.take(8)}...")
                return validCached
            }
            rejectedFromMemory = true
        }

        val cached = cacheDao.getCached(hash)?.let { EmphasisCachePayload.decode(sourceText, it) }
        if (cached == null) {
            logCacheMiss(
                label,
                if (rejectedFromMemory) CACHE_MISS_CACHED_UNSAFE else CACHE_MISS_KEY_NOT_FOUND,
                hash,
                keyParts
            )
            return null
        }
        if (cached.isBlank()) {
            logCacheMiss(label, CACHE_MISS_CACHED_EMPTY, hash, keyParts)
            return null
        }
        val validCached = validateCachedTranslation(hash, sourceText, cached, playerName, targetLanguage, general, subtitleRowCount)
        if (validCached == null) {
            logCacheMiss(label, CACHE_MISS_CACHED_UNSAFE, hash, keyParts)
            return null
        }
        putMemoryCachedTranslation(hash, validCached)
        FgoLogger.info(tag, "$label cache HIT, hash=${hash.take(8)}...")
        return validCached
    }

    private fun logCacheMiss(label: String, reason: String, hash: String, keyParts: String) {
        val hashLabel = if (hash.isBlank() || hash == "-") "-" else "${hash.take(8)}..."
        FgoLogger.debug(
            tag,
            "$label cache MISS, reason=$reason, hash=$hashLabel" +
                if (keyParts.isBlank()) "" else ", parts=$keyParts"
        )
    }

    private fun getMemoryCachedTranslation(hash: String): String? {
        return synchronized(memoryCacheLock) {
            memoryTranslationCache[hash]
        }
    }

    private fun putMemoryCachedTranslation(hash: String, translatedText: String) {
        if (translatedText.isBlank()) return
        synchronized(memoryCacheLock) {
            memoryTranslationCache[hash] = translatedText
        }
    }

    private fun removeMemoryCachedTranslation(hash: String) {
        synchronized(memoryCacheLock) {
            memoryTranslationCache.remove(hash)
        }
    }

    private suspend fun validateCachedTranslation(
        hash: String,
        sourceText: String,
        cachedText: String,
        playerName: String,
        targetLanguage: String,
        general: Boolean = false,
        subtitleRowCount: Int = 0
    ): String? {
        val simplified = if (subtitleRowCount > 1) {
            sanitizeDialogueSubtitleCacheRows(sourceText, cachedText, targetLanguage, subtitleRowCount)
        } else sanitizeCacheTranslation(sourceText, cachedText, targetLanguage)
        if (subtitleRowCount > 1 && simplified.isBlank()) {
            removeMemoryCachedTranslation(hash)
            cacheDao.deleteByHash(hash)
            return null
        }
        val maskedSafe = enforceMaskedTranslationPolicy(sourceText, simplified, general)
        if (general && maskedSafe.isBlank()) {
            removeMemoryCachedTranslation(hash)
            cacheDao.deleteByHash(hash)
            return null
        }
        if (isMaskedSourcePreserved(sourceText, maskedSafe, general)) {
            FgoLogger.warn(tag, "Dropping unsafe masked cache entry, hash=${hash.take(8)}...")
            removeMemoryCachedTranslation(hash)
            cacheDao.deleteByHash(hash)
            return null
        }
        val safety = classifyTranslationSafety(sourceText, maskedSafe, playerName)
        if (safety.status == TranslationSafetyStatus.OK) {
            return maskedSafe
        }

        logUnsafeTranslationSafety("Dropping unsafe cache entry, hash=${hash.take(8)}", safety)
        removeMemoryCachedTranslation(hash)
        cacheDao.deleteByHash(hash)
        return null
    }

    private fun looksUntranslated(
        sourceText: String,
        translatedText: String,
        playerName: String = ""
    ): Boolean {
        val safety = classifyTranslationSafety(sourceText, translatedText, playerName)
        if (safety.status == TranslationSafetyStatus.PARTIAL_KANA_LEAK) {
            logUnsafeTranslationSafety("Partial kana leak detected", safety)
        }
        return safety.status == TranslationSafetyStatus.UNTRANSLATED
    }

    private fun logUnsafeTranslationSafety(message: String, safety: TranslationSafetyResult) {
        when (safety.status) {
            TranslationSafetyStatus.OK -> Unit
            TranslationSafetyStatus.PARTIAL_KANA_LEAK -> {
                FgoLogger.warn(
                    tag,
                    "$message: partial_kana tokens=${safety.kanaTokens.joinToString(",").ifBlank { "(none)" }}, " +
                        "kana=${safety.kanaCount}, cjk=${safety.cjkCount}, chars=${safety.meaningfulCount}"
                )
            }
            TranslationSafetyStatus.PROMPT_ECHO -> {
                FgoLogger.warn(tag, "$message: prompt_echo_or_wrapper")
            }
            TranslationSafetyStatus.UNTRANSLATED -> {
                FgoLogger.warn(tag, "$message: untranslated_or_unsafe")
            }
        }
    }

    private fun classifyTranslationSafety(
        sourceText: String,
        translatedText: String,
        playerName: String = ""
    ): TranslationSafetyResult {
        val source = TextNormalizer.normalizeForTranslation(EmphasisText.plain(sourceText))
        val translated = TextNormalizer.normalizeForTranslation(EmphasisText.plain(translatedText))
        if (source.isBlank() || translated.isBlank()) return TranslationSafetyResult(TranslationSafetyStatus.OK)
        if (looksLikePromptEcho(translated)) {
            return TranslationSafetyResult(TranslationSafetyStatus.PROMPT_ECHO)
        }
        if (hasLeakedStandaloneAddressWord(source, translated, playerName)) {
            return TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
        }
        val allowedFragments = allowedJapaneseFragments(source, translated, playerName)
        val sourceForCheck = removeAllowedJapaneseFragments(source, allowedFragments)
        val translatedForCheck = removeAllowedJapaneseFragments(translated, allowedFragments)
        if (sourceForCheck.isBlank() && translatedForCheck.isBlank()) {
            return TranslationSafetyResult(TranslationSafetyStatus.OK)
        }
        if (sourceForCheck == translatedForCheck && sourceForCheck.any(::isJapaneseKana)) {
            return TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
        }
        val kanaCount = translatedForCheck.count(::isJapaneseKana)
        if (kanaCount > 0) {
            return classifyKanaLeak(sourceForCheck, translatedForCheck, kanaCount)
        }
        val sourceKanaCount = sourceForCheck.count(::isJapaneseKana)
        return if (sourceKanaCount >= 2 && translatedForCheck.contains(sourceForCheck)) {
            TranslationSafetyResult(TranslationSafetyStatus.UNTRANSLATED)
        } else {
            TranslationSafetyResult(TranslationSafetyStatus.OK)
        }
    }

    private fun classifyKanaLeak(
        sourceText: String,
        translatedText: String,
        kanaCount: Int
    ): TranslationSafetyResult {
        val kanaTokens = japaneseKanaTokens(translatedText)
        val cjkCount = translatedText.count(::isCjkIdeograph)
        val meaningfulCount = translatedText.count { it.isLetterOrDigit() || isCjkIdeograph(it) || isJapaneseKana(it) }
        val copiedSource = compactForCopyCheck(sourceText)
            .takeIf { it.length >= SOURCE_COPY_MIN_CHARS }
            ?.let { compactSource -> compactForCopyCheck(translatedText).contains(compactSource) }
            ?: false
        val partialLeakAllowed = !copiedSource &&
            cjkCount >= PARTIAL_KANA_MIN_CJK_CHARS &&
            kanaCount <= PARTIAL_KANA_MAX_KANA_CHARS &&
            meaningfulCount > 0 &&
            kanaCount * 100 <= meaningfulCount * PARTIAL_KANA_MAX_PERCENT
        return TranslationSafetyResult(
            status = if (partialLeakAllowed) {
                TranslationSafetyStatus.PARTIAL_KANA_LEAK
            } else {
                TranslationSafetyStatus.UNTRANSLATED
            },
            kanaTokens = kanaTokens,
            kanaCount = kanaCount,
            cjkCount = cjkCount,
            meaningfulCount = meaningfulCount
        )
    }

    private fun looksLikePromptEcho(text: String): Boolean {
        if (PROMPT_ECHO_STRONG_MARKERS.any(text::contains)) return true
        if (PROMPT_ECHO_JSON_KEY_PATTERN.containsMatchIn(text)) return true
        if (PROMPT_ECHO_XML_SECTION_PATTERN.containsMatchIn(text)) return true
        val trimmed = text.trimStart()
        if (PROMPT_ECHO_LEADING_MARKERS.any(trimmed::startsWith)) return true
        return PROMPT_ECHO_SECTION_MARKERS.count(text::contains) >= 2
    }

    private fun compactForCopyCheck(text: String): String {
        return TextNormalizer.normalizeForTranslation(text)
            .filterNot { it.isWhitespace() || it.isNameLookupPunctuation() }
    }

    private fun japaneseKanaTokens(text: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) {
                tokens += current.toString()
                current.clear()
            }
        }
        for (char in text) {
            if (isJapaneseKana(char)) {
                current.append(char)
            } else {
                flush()
            }
        }
        flush()
        return tokens.distinct().take(6)
    }

    private fun isCjkIdeograph(char: Char): Boolean {
        return char in '\u3400'..'\u9FFF' || char in '\uF900'..'\uFAFF'
    }

    private fun hasLeakedStandaloneAddressWord(
        sourceText: String,
        translatedText: String,
        playerName: String
    ): Boolean {
        if (!sourceContainsStandaloneAddressWord(sourceText)) return false
        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        return leakedStandaloneAddressWordPattern.findAll(translatedText).any { match ->
            isLeakedStandaloneAddressWord(
                translatedText,
                match.range,
                normalizedPlayerName
            )
        }
    }

    private fun sourceContainsStandaloneAddressWord(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return standaloneJapaneseAddressSourcePattern.containsMatchIn(normalized)
    }

    private fun isLeakedStandaloneAddressWord(
        text: String,
        range: IntRange,
        playerName: String
    ): Boolean {
        if (isRangeInsideFragment(text, range, playerName)) return false
        return true
    }

    private fun isRangeInsideFragment(text: String, range: IntRange, fragment: String): Boolean {
        if (fragment.isBlank()) return false
        var searchStart = 0
        while (searchStart <= text.length - fragment.length) {
            val start = text.indexOf(fragment, startIndex = searchStart)
            if (start < 0) return false
            val endExclusive = start + fragment.length
            if (range.first >= start && range.last < endExclusive) return true
            searchStart = start + 1
        }
        return false
    }

    private fun allowedJapaneseFragments(
        sourceText: String,
        translatedText: String,
        playerName: String
    ): List<String> {
        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        if (normalizedPlayerName.isBlank()) return emptyList()
        if (!normalizedPlayerName.any(::isJapaneseKana)) return emptyList()
        // OCR can slightly misread the player name; allow the configured name
        // when the retry restores it in the translated result.
        if (!sourceText.contains(normalizedPlayerName) && !translatedText.contains(normalizedPlayerName)) {
            return emptyList()
        }
        return listOf(normalizedPlayerName)
    }

    private fun removeAllowedJapaneseFragments(text: String, allowedFragments: List<String>): String {
        var result = text
        for (fragment in allowedFragments.sortedByDescending { it.length }) {
            result = result.replace(fragment, "")
        }
        return result.trim()
    }

    private fun isJapaneseKana(char: Char): Boolean {
        return (char in '\u3040'..'\u30FF' || char in '\uFF66'..'\uFF9D') &&
            char != '\u30FB'
    }

    private fun String.normalizeTranslatedNameSeparators(): String {
        return replace('\u30FB', '\u00B7')
    }

    private fun maskedSourceFallback(sourceText: String): TranslateResult? {
        TextNormalizer.canonicalQuestionMask(sourceText)?.let { mask ->
            FgoLogger.info(tag, "Question mask normalized: ${sourceText.trim()} -> $mask")
            return TranslateResult(mask, MASKED_TEXT_BACKEND, true)
        }
        if (!shouldReturnMaskedSource(sourceText)) return null
        FgoLogger.info(tag, "Masked source has too little readable text; preserving source")
        return TranslateResult(sourceText, MASKED_TEXT_BACKEND, true)
    }

    private fun enforceMaskedTranslationPolicy(
        sourceText: String, translatedText: String, general: Boolean = false
    ): String {
        if (general && !GeneralReferenceMarkPolicy.isPreserved(sourceText, translatedText)) {
            FgoLogger.warn(tag, "Reference-mark count changed; preserving source without API retry or cache")
            return sourceText
        }
        TextNormalizer.canonicalQuestionMask(sourceText)?.let { return it }
        if (!containsMaskPlaceholders(sourceText)) return translatedText
        if (shouldReturnMaskedSource(sourceText)) return sourceText

        val sourceMaskCount = sourceText.count { it.isMaskPlaceholderChar() }
        val translatedMaskCount = translatedText.count { it.isMaskPlaceholderChar() }
        val missingMask = translatedMaskCount < sourceMaskCount
        val unresolvedMaskToken = translatedText.contains("__FGOTERM_MASK_")
        if (translatedText.isBlank() || missingMask || unresolvedMaskToken) {
            FgoLogger.warn(
                tag,
                "Masked translation unsafe; preserving source " +
                    "(sourceMasks=$sourceMaskCount, resultMasks=$translatedMaskCount)"
            )
            return sourceText
        }
        return translatedText
    }

    private fun isMaskedSourcePreserved(
        sourceText: String, translatedText: String, general: Boolean = false
    ): Boolean {
        if (general && GeneralReferenceMarkPolicy.containsRun(sourceText) &&
            TextNormalizer.normalizeForTranslation(sourceText) ==
            TextNormalizer.normalizeForTranslation(translatedText)) return true
        TextNormalizer.canonicalQuestionMask(sourceText)?.let { mask ->
            return TextNormalizer.canonicalQuestionMask(translatedText) == mask
        }
        return containsMaskPlaceholders(sourceText) &&
            TextNormalizer.normalizeForTranslation(sourceText) ==
            TextNormalizer.normalizeForTranslation(translatedText)
    }

    private fun shouldReturnMaskedSource(sourceText: String): Boolean {
        if (!containsMaskPlaceholders(sourceText)) return false
        val readableChars = sourceText.count { it.isMeaningfulMaskedSourceChar() }
        return readableChars < MASKED_TEXT_MIN_TRANSLATABLE_CHARS
    }

    private fun containsMaskPlaceholders(text: String): Boolean {
        return TextNormalizer.isQuestionMaskOnly(text) || text.any { it.isMaskPlaceholderChar() }
    }

    private fun Char.isMaskPlaceholderChar(): Boolean {
        return this == '■' || this == '□' || this == '▇' || this == '█'
    }

    private fun Char.isMeaningfulMaskedSourceChar(): Boolean {
        if (isMaskPlaceholderChar() || isWhitespace() || this in maskedSourceIgnoredChars) {
            return false
        }
        return when (Character.getType(this).toInt()) {
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            Character.MATH_SYMBOL.toInt(),
            Character.MODIFIER_SYMBOL.toInt(),
            Character.OTHER_SYMBOL.toInt() -> false
            else -> true
        }
    }

    private fun sanitizeTranslation(sourceText: String, translatedText: String): String {
        if (EmphasisText.has(translatedText) || EmphasisText.has(sourceText)) {
            return EmphasisText.transform(translatedText) { body -> sanitizeTranslation(EmphasisText.plain(sourceText), body) }
        }
        val lineBreakNormalized = normalizeEscapedTranslationLineBreaks(sourceText, translatedText)
        if (lineBreakNormalized != translatedText) {
            FgoLogger.debug(tag, "Normalized escaped translation line break(s)")
        }
        val restoredText = restoreMalformedProtectedTokens(lineBreakNormalized, emptyList())
        val simplified = stripEdgeKanaLeak(
            cleanReturnedRubyMarkup(toSimplifiedChinese(restoredText))
        )
        val sanAdjusted = applySanHonorificPolicy(sourceText, simplified)
        val kunAdjusted = applyKunHonorificPolicy(sourceText, sanAdjusted)
        val chanAdjusted = applyChanHonorificPolicy(sourceText, kunAdjusted)
        val tanAdjusted = applyTanHonorificPolicy(sourceText, chanAdjusted)
        val tyaAdjusted = applyTyaHonorificPolicy(sourceText, tanAdjusted)
        val cchiAdjusted = applyCchiHonorificPolicy(sourceText, tyaAdjusted)
        val samaAdjusted = applySamaHonorificPolicy(sourceText, cchiAdjusted)
        val tonoAdjusted = applyTonoHonorificPolicy(sourceText, samaAdjusted)
        val shiAdjusted = applyShiHonorificPolicy(sourceText, tonoAdjusted)
        val masterAdjusted = applyMasterTitlePolicy(sourceText, shiAdjusted)
        val firstPersonAdjusted = applyStylizedFirstPersonPronounPolicy(sourceText, masterAdjusted)
        return preserveSourcePunctuation(sourceText, firstPersonAdjusted)
    }

    private fun sanitizeExactGlossaryTranslation(
        sourceText: String,
        translatedText: String,
        config: RuntimeConfig
    ): String {
        val reviewed = reviewedTraditionalTarget(sourceText, translatedText, usesTraditionalOverrides(config),
            canonicalSource = cachedTermSourceLookup[TextNormalizer.normalizeForTranslation(sourceText)].orEmpty())
        return if (reviewed != null) sanitizeTraditionalModelTranslation(sourceText, reviewed)
        else sanitizeCacheTranslation(sourceText, translatedText, config.targetLanguage)
    }

    private fun sanitizeCacheTranslation(
        sourceText: String,
        translatedText: String,
        targetLanguage: String
    ): String {
        if (EmphasisText.has(translatedText) || EmphasisText.has(sourceText)) {
            return EmphasisText.transform(translatedText) { body -> sanitizeCacheTranslation(EmphasisText.plain(sourceText), body, targetLanguage) }
        }
        return if (isEnglishTarget(targetLanguage)) {
            sanitizeEnglishModelTranslation(sourceText, translatedText)
        } else {
            sanitizeTranslation(sourceText, translatedText)
        }
    }

    private fun sanitizeDialogueSubtitleCacheRows(
        source: String, translated: String, target: String, count: Int
    ): String {
        val sources = source.lines()
        val rows = dialogueSubtitleTranslatedRows(translated, count) ?: return ""
        if (sources.size != count) return ""
        return rows.mapIndexed { index, row ->
            sanitizeCacheTranslation(sources[index], row, target).asSingleCropRow()
        }.takeIf { it.all(String::isNotBlank) }?.joinToString("\n").orEmpty()
    }

    private fun sanitizeEnglishModelTranslation(sourceText: String, translatedText: String): String {
        if (EmphasisText.has(translatedText) || EmphasisText.has(sourceText)) {
            return EmphasisText.transform(translatedText) { body -> sanitizeEnglishModelTranslation(EmphasisText.plain(sourceText), body) }
        }
        val lineBreakNormalized = normalizeEscapedTranslationLineBreaks(sourceText, translatedText)
        if (lineBreakNormalized != translatedText) {
            FgoLogger.debug(tag, "Normalized escaped English translation line break(s)")
        }
        return restoreMalformedProtectedTokens(lineBreakNormalized, emptyList())
            .let(::cleanReturnedRubyMarkup)
            .trim()
    }

    private fun sanitizeModelTranslation(
        sourceText: String,
        translatedText: String,
        config: RuntimeConfig
    ): String {
        if (EmphasisText.has(translatedText) || EmphasisText.has(sourceText)) {
            return EmphasisText.transform(translatedText) { body -> sanitizeModelTranslation(EmphasisText.plain(sourceText), body, config) }
        }
        return when (SettingsRepository.normalizeTargetLanguage(config.targetLanguage)) {
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL ->
                sanitizeTraditionalModelTranslation(sourceText, translatedText)
            SettingsRepository.TARGET_LANGUAGE_ENGLISH ->
                sanitizeEnglishModelTranslation(sourceText, translatedText)
            else -> sanitizeTranslation(sourceText, translatedText)
        }
    }

    private fun sanitizeModelTranslationForMode(
        sourceText: String,
        translatedText: String,
        config: RuntimeConfig,
        cropMode: Boolean,
        allowPlainLineResult: Boolean = false,
        subtitleRowCount: Int = 0
    ): String {
        if (subtitleRowCount > 1) {
            val sourceRows = sourceText.lines()
            if (sourceRows.size != subtitleRowCount) return ""
            val rows = if (allowPlainLineResult) {
                // Sakura's official template stays intact; only exact multiline output is aligned.
                dialogueSubtitleTranslatedRows(translatedText, subtitleRowCount)
            } else parseCropTranslationResult(translatedText, subtitleRowCount, strictGeneral = true)
            return rows?.mapIndexed { index, row ->
                sanitizeModelTranslation(sourceRows[index], row, config).asSingleCropRow()
            }?.takeIf { it.all(String::isNotBlank) }?.joinToString("\n").orEmpty()
        }
        if (!cropMode) return sanitizeModelTranslation(sourceText, translatedText, config)
        val sourceLines = cropTranslationSourceLines(sourceText)
        val translatedLines = parseCropTranslationResult(
            rawResult = translatedText,
            expectedCount = sourceLines.size,
            allowPlainLines = allowPlainLineResult,
            strictGeneral = !usesSakuraPrompt(config)
        )
        if (translatedLines == null) {
            if (!usesSakuraPrompt(config)) {
                FgoLogger.warn(tag, "Invalid general crop response; requesting bounded repair")
                return ""
            }
            FgoLogger.warn(tag, "Crop response was not a matching JSON array; falling back to plain text cleanup")
            return sanitizeModelTranslation(sourceText, translatedText, config)
        }
        val sanitizedLines = translatedLines.mapIndexed { index, translatedLine ->
            sanitizeModelTranslation(sourceLines.getOrElse(index) { "" }, translatedLine, config)
                .asSingleCropRow()
        }
        if (!usesSakuraPrompt(config) && sanitizedLines.any(String::isBlank)) return ""
        return sanitizedLines.joinToString("\n")
    }

    private fun cropTranslationSourceLines(sourceText: String): List<String> {
        return sourceText.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .ifEmpty { listOf(sourceText.trim()) }
    }

    private fun parseCropTranslationResult(
        rawResult: String,
        expectedCount: Int,
        allowPlainLines: Boolean = false,
        strictGeneral: Boolean = false
    ): List<String>? {
        if (expectedCount <= 0) return null
        val trimmed = rawResult.trim()
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        if (start < 0 || end <= start) {
            if (!allowPlainLines) return null
            return parsePlainLineResult(rawResult, expectedCount)
        }

        val parsedJson = runCatching {
            val element = responseJson.parseToJsonElement(trimmed.substring(start, end + 1))
            if (strictGeneral) {
                GeneralTranslationResponseContract.parseStrings(element, expectedCount)
            } else {
                val values = element.jsonArray.map { it.jsonPrimitive.content.trim() }
                values.takeIf { it.size == expectedCount }
            }
        }.getOrNull()
        return parsedJson ?: if (allowPlainLines) {
            parsePlainLineResult(rawResult, expectedCount)
        } else {
            null
        }
    }

    private fun String.asSingleCropRow(): String {
        return lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { trim() }
    }

    private fun sanitizeTraditionalModelTranslation(sourceText: String, translatedText: String): String {
        if (EmphasisText.has(translatedText) || EmphasisText.has(sourceText)) {
            return EmphasisText.transform(translatedText) { body -> sanitizeTraditionalModelTranslation(EmphasisText.plain(sourceText), body) }
        }
        val lineBreakNormalized = normalizeEscapedTranslationLineBreaks(sourceText, translatedText)
        if (lineBreakNormalized != translatedText) {
            FgoLogger.debug(tag, "Normalized escaped translation line break(s)")
        }
        val restoredText = restoreMalformedProtectedTokens(lineBreakNormalized, emptyList())
        val cleaned = stripEdgeKanaLeak(cleanReturnedRubyMarkup(restoredText))
        val sanAdjusted = applySanHonorificPolicy(sourceText, cleaned)
        val kunAdjusted = applyKunHonorificPolicy(sourceText, sanAdjusted)
        val chanAdjusted = applyChanHonorificPolicy(sourceText, kunAdjusted)
        val tanAdjusted = applyTanHonorificPolicy(sourceText, chanAdjusted)
        val tyaAdjusted = applyTyaHonorificPolicy(sourceText, tanAdjusted)
        val cchiAdjusted = applyCchiHonorificPolicy(sourceText, tyaAdjusted)
        val samaAdjusted = applySamaHonorificPolicy(sourceText, cchiAdjusted)
        val tonoAdjusted = applyTonoHonorificPolicy(sourceText, samaAdjusted)
        val shiAdjusted = applyShiHonorificPolicy(sourceText, tonoAdjusted)
        val masterAdjusted = applyMasterTitlePolicy(sourceText, shiAdjusted)
        val firstPersonAdjusted = applyStylizedFirstPersonPronounPolicy(
            sourceText,
            masterAdjusted,
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL
        )
        return toTraditionalChinese(preserveSourcePunctuation(sourceText, firstPersonAdjusted))
    }

    private fun applySanHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameSanHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameSanHonorificPattern,
            wrongSanHonorificSuffixes,
            NAME_HONORIFIC_SAN_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameSanHonorificPattern,
            NAME_HONORIFIC_SAN_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameSanHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameSanHonorificPattern.findAll(normalized).any { match ->
            val contextStart = (match.range.first - 2).coerceAtLeast(0)
            val context = normalized.substring(contextStart, match.range.last + 1)
            honorificExceptionPhrases.none { exception ->
                match.value == exception || context.endsWith(exception)
            }
        }
    }

    private fun applyKunHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameKunHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameKunHonorificPattern,
            wrongKunHonorificSuffixes,
            NAME_HONORIFIC_KUN_TARGET_SUFFIX
        )
        return appendKunToStandaloneNameIfMissing(sourceText, adjusted)
    }

    private fun sourceContainsNameKunHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameKunHonorificPattern.containsMatchIn(normalized)
    }

    private fun applyChanHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameChanHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameChanHonorificPattern,
            wrongChanHonorificSuffixes,
            NAME_HONORIFIC_CHAN_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameChanHonorificPattern,
            NAME_HONORIFIC_CHAN_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameChanHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameChanHonorificPattern.findAll(normalized).any { match ->
            val contextStart = (match.range.first - 3).coerceAtLeast(0)
            val context = normalized.substring(contextStart, match.range.last + 1)
            honorificExceptionPhrases.none { exception ->
                match.value == exception || context.endsWith(exception)
            }
        }
    }

    private fun applyTanHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameTanHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameTanHonorificPattern,
            wrongTanHonorificSuffixes,
            NAME_HONORIFIC_TAN_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameTanHonorificPattern,
            NAME_HONORIFIC_TAN_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameTanHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameTanHonorificPattern.findAll(normalized).any { match ->
            honorificExceptionPhrases.none { exception ->
                match.value == exception || match.value.endsWith(exception)
            }
        }
    }

    private fun applyTyaHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameTyaHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameTyaHonorificPattern,
            wrongTyaHonorificSuffixes,
            NAME_HONORIFIC_TYA_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameTyaHonorificPattern,
            NAME_HONORIFIC_TYA_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameTyaHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameTyaHonorificPattern.containsMatchIn(normalized)
    }

    private fun applyCchiHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameCchiHonorific(sourceText)) return translatedText
        if (!sourceIsStandaloneNameHonorific(sourceText, nameCchiHonorificPattern)) {
            return translatedText
        }
        return prefixHonorificToStandaloneName(
            translatedText = translatedText,
            targetPrefix = NAME_HONORIFIC_CCHI_TARGET_PREFIX,
            wrongSuffixes = wrongCchiHonorificSuffixes
        )
    }

    private fun sourceContainsNameCchiHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameCchiHonorificPattern.findAll(normalized).any { match ->
            honorificExceptionPhrases.none { exception ->
                match.value == exception || match.value.endsWith(exception)
            }
        }
    }

    private fun applySamaHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameSamaHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameSamaHonorificPattern,
            wrongSamaHonorificSuffixes,
            NAME_HONORIFIC_SAMA_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameSamaHonorificPattern,
            NAME_HONORIFIC_SAMA_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameSamaHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameSamaHonorificPattern.findAll(normalized).any { match ->
            val contextStart = (match.range.first - 2).coerceAtLeast(0)
            val context = normalized.substring(contextStart, match.range.last + 1)
            honorificExceptionPhrases.none { exception ->
                match.value == exception || context.endsWith(exception)
            }
        }
    }

    private fun applyTonoHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameTonoHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameTonoHonorificPattern,
            wrongTonoHonorificSuffixes,
            NAME_HONORIFIC_TONO_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameTonoHonorificPattern,
            NAME_HONORIFIC_TONO_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameTonoHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameTonoHonorificPattern.findAll(normalized).any { match ->
            val contextStart = (match.range.first - 2).coerceAtLeast(0)
            val context = normalized.substring(contextStart, match.range.last + 1)
            honorificExceptionPhrases.none { exception ->
                match.value == exception || context.endsWith(exception)
            }
        }
    }

    private fun applyShiHonorificPolicy(sourceText: String, translatedText: String): String {
        if (!sourceContainsNameShiHonorific(sourceText)) return translatedText
        val adjusted = replaceStandaloneWrongHonorificIfNeeded(
            sourceText,
            translatedText,
            nameShiHonorificPattern,
            wrongShiHonorificSuffixes,
            NAME_HONORIFIC_SHI_TARGET_SUFFIX
        )
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            adjusted,
            nameShiHonorificPattern,
            NAME_HONORIFIC_SHI_TARGET_SUFFIX
        )
    }

    private fun sourceContainsNameShiHonorific(sourceText: String): Boolean {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        return nameShiHonorificPattern.findAll(normalized).any { match ->
            val contextStart = (match.range.first - 2).coerceAtLeast(0)
            val context = normalized.substring(contextStart, match.range.last + 1)
            honorificExceptionPhrases.none { exception ->
                match.value == exception || context.endsWith(exception)
            }
        }
    }

    private fun applyMasterTitlePolicy(sourceText: String, translatedText: String): String {
        val normalized = Normalizer.normalize(sourceText, Normalizer.Form.NFKC)
        if (!normalized.contains(MASTER_TITLE_SOURCE)) return translatedText
        val leakedAdjusted = leakedMasterTitlePattern.replace(translatedText, MASTER_TITLE_OFFICIAL)
        if (!sourceIsStandaloneText(sourceText, MASTER_TITLE_SOURCE)) return leakedAdjusted
        return replaceStandaloneWrongTerm(leakedAdjusted, standaloneMasterTitleWrongSuffixes, MASTER_TITLE_OFFICIAL)
    }

    private fun applyStylizedFirstPersonPronounPolicy(
        sourceText: String,
        translatedText: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): String {
        val repairs = SpecialFirstPersonPronouns.repairs(sourceText, targetLanguage)
        if (repairs.isEmpty()) return translatedText

        var adjusted = translatedText
        for (repair in repairs) {
            for (wrongName in repair.wrongTranslations) {
                adjusted = replaceStandaloneWrongPronounName(
                    adjusted,
                    wrongName,
                    repair.replacement
                )
            }
        }
        if (adjusted != translatedText) {
            FgoLogger.debug(tag, "Adjusted stylized first-person pronoun rendering")
        }
        return adjusted
    }

    private fun replaceStandaloneWrongPronounName(
        text: String,
        wrongName: String,
        replacement: String
    ): String {
        val pattern = Regex("(?<![\\p{IsHan}A-Za-z0-9])${Regex.escape(wrongName)}(?![\\p{IsHan}A-Za-z0-9])")
        return pattern.replace(text, replacement)
    }

    private fun appendKunToStandaloneNameIfMissing(sourceText: String, translatedText: String): String {
        return appendHonorificToStandaloneNameIfMissing(
            sourceText,
            translatedText,
            nameKunHonorificPattern,
            NAME_HONORIFIC_KUN_TARGET_SUFFIX
        )
    }

    private fun appendHonorificToStandaloneNameIfMissing(
        sourceText: String,
        translatedText: String,
        sourcePattern: Regex,
        targetSuffix: String
    ): String {
        if (translatedContainsOfficialText(translatedText, targetSuffix)) {
            return translatedText
        }
        if (!sourceIsStandaloneNameHonorific(sourceText, sourcePattern)) return translatedText

        val trimmed = translatedText.trim()
        if (trimmed.isBlank() || trimmed.length > 32 || trimmed.any(::isJapaneseKana)) {
            return translatedText
        }

        val trailing = trimmed.takeLastWhile { it.isNameTrailingPunctuation() }
        val name = trimmed.dropLast(trailing.length).trimEnd()
        if (name.any { it.isUnsafeStandaloneNameCharacter() }) return translatedText
        if (name.isBlank()) return translatedText
        return "$name$targetSuffix$trailing"
    }

    private fun prefixHonorificToStandaloneName(
        translatedText: String,
        targetPrefix: String,
        wrongSuffixes: List<String>
    ): String {
        val trimmed = translatedText.trim()
        if (!isSafeStandaloneRepairCandidate(trimmed)) return translatedText

        val trailing = trimmed.takeLastWhile { it.isNameTrailingPunctuation() }
        var name = trimmed.dropLast(trailing.length).trimEnd()
        if (name.startsWith(targetPrefix)) return translatedText

        val wrongSuffix = wrongSuffixes
            .sortedByDescending(String::length)
            .firstOrNull { name.endsWith(it) }
        if (wrongSuffix != null) {
            name = name.dropLast(wrongSuffix.length).trimEnd()
        }
        if (name.isBlank() || name.any { it.isUnsafeStandaloneNameCharacter() }) {
            return translatedText
        }
        return "$targetPrefix$name$trailing"
    }

    private fun replaceStandaloneWrongHonorificIfNeeded(
        sourceText: String,
        translatedText: String,
        sourcePattern: Regex,
        wrongSuffixes: List<String>,
        targetSuffix: String
    ): String {
        if (!sourceIsStandaloneNameHonorific(sourceText, sourcePattern)) return translatedText
        return replaceStandaloneWrongSuffix(translatedText, wrongSuffixes, targetSuffix)
    }

    private fun sourceIsStandaloneNameHonorific(sourceText: String, sourcePattern: Regex): Boolean {
        return sourcePattern.matchEntire(normalizedStandaloneSourceCandidate(sourceText)) != null
    }

    private fun sourceIsStandaloneText(sourceText: String, expectedText: String): Boolean {
        return normalizedStandaloneSourceCandidate(sourceText) == expectedText
    }

    private fun normalizedStandaloneSourceCandidate(sourceText: String): String {
        return Normalizer.normalize(
            TextNormalizer.stripRubyAnnotations(sourceText).trim(),
            Normalizer.Form.NFKC
        ).trim { it.isWhitespace() || it.isNameLookupPunctuation() }
    }

    private fun replaceStandaloneWrongSuffix(
        translatedText: String,
        wrongSuffixes: List<String>,
        targetSuffix: String
    ): String {
        val trimmed = translatedText.trim()
        if (!isSafeStandaloneRepairCandidate(trimmed)) return translatedText

        val trailing = trimmed.takeLastWhile { it.isNameTrailingPunctuation() }
        val core = trimmed.dropLast(trailing.length).trimEnd()
        for (wrongSuffix in wrongSuffixes.sortedByDescending { it.length }) {
            if (!core.endsWith(wrongSuffix)) continue
            val name = core.dropLast(wrongSuffix.length).trimEnd()
            if (name.isBlank() || name.any { it.isUnsafeStandaloneNameCharacter() }) {
                return translatedText
            }
            return "$name$targetSuffix$trailing"
        }
        return translatedText
    }

    private fun replaceStandaloneWrongTerm(
        translatedText: String,
        wrongTerms: List<String>,
        targetText: String
    ): String {
        val trimmed = translatedText.trim()
        if (!isSafeStandaloneRepairCandidate(trimmed)) return translatedText

        val trailing = trimmed.takeLastWhile { it.isNameTrailingPunctuation() }
        val core = trimmed.dropLast(trailing.length).trimEnd()
        return if (wrongTerms.any { core.equals(it, ignoreCase = true) }) {
            "$targetText$trailing"
        } else {
            translatedText
        }
    }

    private fun isSafeStandaloneRepairCandidate(text: String): Boolean {
        if (text.isBlank() || text.length > 40 || text.any(::isJapaneseKana)) return false
        val trailing = text.takeLastWhile { it.isNameTrailingPunctuation() }
        val core = text.dropLast(trailing.length).trimEnd()
        return core.isNotBlank() && core.none { it.isUnsafeStandaloneNameCharacter() }
    }

    private fun Char.isUnsafeStandaloneNameCharacter(): Boolean {
        return this in setOf(
            '\n', '\r', '。', '，', '、', '；', '：', '！', '？', '!', '?',
            '「', '」', '『', '』', '（', '）', '(', ')', '[', ']', '【', '】',
            '〈', '〉', '《', '》', '<', '>'
        )
    }

    private fun stripEdgeKanaLeak(text: String): String {
        return text
            .replace(Regex("""(?m)^([\s　]*)[\u3040-\u30FF\uFF66-\uFF9D](?=[\u3400-\u9FFF])""")) {
                it.groupValues[1]
            }
            .replace(Regex("""(?m)(?<=[\u3400-\u9FFF])[\u3040-\u30FF\uFF66-\uFF9D]([\s　]*)$""")) {
                it.groupValues[1]
            }
    }

    private data class ProtectedText(
        val text: String,
        val terms: List<TermProtection>,
        val annotationRequest: Boolean = EmphasisText.has(text)
    )

    private data class TermProtection(
        val token: String,
        val officialText: String,
        val pluralToken: String? = null,
        val pluralOfficialText: String? = null,
        val required: Boolean = false
    )

    /** Every model sees the complete normalized Japanese source. */
    private fun preparePromptText(sourceText: String): ProtectedText =
        ProtectedText(sourceText, emptyList())

    private fun matchesConfiguredPlayerNameOnly(text: String, playerName: String): Boolean {
        val normalizedPlayer = TextNormalizer.normalizeForTranslation(playerName)
        if (normalizedPlayer.length < 2) return false
        val strippedText = EmphasisText.plain(text)
            .trim()
            .trim('「', '」', '『', '』', '（', '）', '(', ')')
            .trimEnd { it.isNameTrailingPunctuation() || it in setOf('…', '─', '—', '～', '~') }
            .trim()
        if (strippedText.isEmpty()) return false
        return normalizeGlossaryCollisionKey(strippedText) == normalizeGlossaryCollisionKey(normalizedPlayer)
    }

    private fun buildMatchedGlossaryEntries(
        sourceText: String,
        matchedTerms: List<TermEntity>,
        playerName: String,
        playerGender: String,
        targetLanguage: String,
        useTraditionalOverrides: Boolean = false
    ): List<TranslationGlossaryEntry> {
        val cleanSourceText = EmphasisText.plain(sourceText)
        val rawEntries = buildList {
            matchedTerms.forEach { term ->
                if (term.cnTerm.isBlank() && term.enTerm.isBlank()) return@forEach
                val matchedForms = termProtectionCandidates(term)
                    .filter { candidate -> sourceContainsTermCandidate(cleanSourceText, candidate) }
                    .ifEmpty { listOf(term.jpTerm) }
                matchedForms.forEach { sourceForm ->
                    add(
                        TranslationGlossaryEntry(
                            source = sourceForm,
                            target = targetTermText(term, targetLanguage, useTraditionalOverrides),
                            note = TranslationGlossaryBuilder.genderNoteFor(
                                term.gender,
                                targetLanguage
                            )
                        )
                    )
                }
            }

            val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
            if (normalizedPlayerName.length >= 2 &&
                sourceContainsTermCandidate(cleanSourceText, normalizedPlayerName)
            ) {
                add(
                    TranslationGlossaryEntry(
                        source = normalizedPlayerName,
                        target = normalizedPlayerName,
                        note = run {
                            val english = SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
                                SettingsRepository.TARGET_LANGUAGE_ENGLISH
                            listOf(
                                TranslationGlossaryBuilder.genderNoteFor(
                                    playerGenderToCharacterGender(playerGender),
                                    targetLanguage
                                ),
                                if (english) "player name" else "玩家名"
                            ).filter(String::isNotBlank)
                                .joinToString(if (english) "; " else "；")
                        }
                    )
                )
            }
        }
        val entriesByKey = linkedMapOf<String, TranslationGlossaryEntry>()
        for (entry in rawEntries) {
            val key = normalizeForTermProtection(entry.source)
            val existing = entriesByKey[key]
            if (existing == null) {
                entriesByKey[key] = entry
            } else if (existing.target != entry.target &&
                TranslationGlossaryBuilder.isProtectedPlayerNameEntry(entry)
            ) {
                entriesByKey[key] = existing.copy(
                    collidingPlayerNameGender = existing.collidingPlayerNameGender
                        ?: TranslationGlossaryBuilder.extractPlayerNameGenderNote(entry.note)
                )
            }
        }
        val entries = entriesByKey.values.toList()

        FgoLogger.debug(
            tag,
            "Prompt glossary: ${entries.size} matched JP->${if (isEnglishTarget(targetLanguage)) "EN" else "CN"} entry(s)"
        )
        return entries
    }

    private fun sourceContainsTermCandidate(sourceText: String, candidate: String): Boolean {
        if (sourceText.isBlank() || candidate.isBlank()) return false
        return replaceTermCandidate(sourceText, candidate, "__SAKURA_TERM_MATCH__") != sourceText
    }

    private fun termProtectionCandidates(term: TermEntity): List<String> {
        return (listOf(term.jpTerm) + aliases(term.aliases))
            .map(TextNormalizer::normalizeForTranslation)
            .filter { normalizeForTermProtection(it).length >= 2 }
            .distinctBy { normalizeForTermProtection(it) }
            .sortedByDescending { normalizeForTermProtection(it).length }
    }

    private fun replaceTermCandidate(text: String, candidate: String, token: String): String {
        val exact = replaceExactTermCandidate(text, candidate, token)
        if (exact != text) return exact

        return replaceNormalizedTermCandidate(text, candidate, token)
    }

    private fun replaceExactTermCandidate(text: String, candidate: String, token: String): String {
        if (candidate.isBlank()) return text
        val ignoreCase = candidate.any { it.isAsciiLetter() }
        val requiresKatakanaBoundary = candidate.requiresKatakanaBoundary()
        val result = StringBuilder()
        var searchStart = 0
        var changed = false

        while (searchStart < text.length) {
            val matchStart = text.indexOf(candidate, searchStart, ignoreCase)
            if (matchStart < 0) break

            val matchEndExclusive = matchStart + candidate.length
            result.append(text, searchStart, matchStart)
            if (!requiresKatakanaBoundary ||
                hasKatakanaWordBoundary(text, matchStart, matchEndExclusive)
            ) {
                result.append(token)
                changed = true
            } else {
                result.append(text, matchStart, matchEndExclusive)
            }
            searchStart = matchEndExclusive
        }

        if (!changed) return text
        result.append(text, searchStart, text.length)
        return result.toString()
    }

    private fun replaceNormalizedTermCandidate(text: String, candidate: String, token: String): String {
        val normalizedCandidate = normalizeForTermProtection(candidate)
        if (normalizedCandidate.length < 2) return text

        var current = text
        while (true) {
            val replacement = replaceFirstNormalizedTermCandidate(current, normalizedCandidate, token)
            if (replacement == current) return current
            current = replacement
        }
    }

    private fun replaceFirstNormalizedTermCandidate(
        text: String,
        normalizedCandidate: String,
        token: String
    ): String {
        val normalizedText = StringBuilder()
        val sourceIndices = mutableListOf<Int>()
        for (index in text.indices) {
            val normalizedChar = normalizeForTermProtection(text[index].toString())
            for (char in normalizedChar) {
                normalizedText.append(char)
                sourceIndices += index
            }
        }

        var searchStart = 0
        while (searchStart <= normalizedText.length - normalizedCandidate.length) {
            val matchStart = normalizedText.toString().indexOf(
                normalizedCandidate,
                startIndex = searchStart,
                ignoreCase = normalizedCandidate.any { it.isAsciiLetter() }
            )
            if (matchStart < 0) return text

            val matchEnd = matchStart + normalizedCandidate.length - 1
            val sourceStart = sourceIndices[matchStart]
            val sourceEndExclusive = sourceIndices[matchEnd] + 1
            if (!normalizedCandidate.requiresKatakanaBoundary() ||
                hasKatakanaWordBoundary(text, sourceStart, sourceEndExclusive)
            ) {
                return text.substring(0, sourceStart) + token + text.substring(sourceEndExclusive)
            }
            searchStart = matchStart + 1
        }
        return text
    }

    private fun normalizeForTermProtection(text: String): String {
        return normalizeOcrTermGlyphs(Normalizer.normalize(text, Normalizer.Form.NFKC))
            .filterNot { it.isTermProtectionSeparator() }
    }

    private fun normalizeOcrTermGlyphs(text: String): String {
        return text
            .replace('一', 'ー')
    }

    private fun String.requiresKatakanaBoundary(): Boolean {
        return isNotBlank() && all { it.isKatakanaWordChar() }
    }

    private fun hasKatakanaWordBoundary(text: String, start: Int, endExclusive: Int): Boolean {
        val before = text.getOrNull(start - 1)
        val after = text.getOrNull(endExclusive)
        return before?.isKatakanaWordChar() != true && after?.isKatakanaWordChar() != true
    }

    private fun Char.isKatakanaWordChar(): Boolean {
        return this in '\u30A1'..'\u30FA' ||
                this == 'ー' ||
                this in '\u31F0'..'\u31FF' ||
                this in '\uFF66'..'\uFF9D' ||
                this == 'ｰ'
    }

    private fun Char.isTermProtectionSeparator(): Boolean {
        return isWhitespace() || this in setOf(
            '・', '･', '·', '•', '.', ',', '，', '、', '。', '!',
            '?', '！', '？', ':', '：', ';', '；', '"', '\'',
            '“', '”', '‘', '’', '「', '」', '『', '』', '(',
            ')', '（', '）', '[', ']', '【', '】', '{', '}',
            '〈', '〉', '《', '》', '<', '>', '/', '\\', '|'
        )
    }

    private fun restoreProtectedTerms(translatedText: String, protections: List<TermProtection>): String {
        var restored = translatedText
        for (protection in protections) {
            val pluralToken = protection.pluralToken ?: continue
            val pluralOfficialText = protection.pluralOfficialText ?: continue
            restored = restored.replace(pluralToken, pluralOfficialText)
        }
        for (protection in protections) {
            restored = restored.replace(protection.token, protection.officialText)
        }
        restored = restoreMalformedProtectedTokens(restored, protections)
        for (protection in protections) {
            val unresolvedToken = listOfNotNull(protection.token, protection.pluralToken)
                .firstOrNull { restored.contains(it) }
            if (unresolvedToken != null) {
                FgoLogger.warn(tag, "LLM returned unresolved terminology token $unresolvedToken")
            }
        }
        if (anyProtectedTokenPattern.containsMatchIn(restored)) {
            FgoLogger.warn(tag, "LLM returned malformed terminology token in translation")
        }
        return restored
    }

    private fun restoreProtectedTranslation(
        translatedText: String,
        protectedText: ProtectedText
    ): String? {
        val missingRequiredProtection = protectedText.terms
            .firstOrNull { it.required && !containsRequiredProtectedTerm(translatedText, it) }
        if (missingRequiredProtection != null) {
            FgoLogger.warn(
                tag,
                "LLM dropped locked terminology token ${missingRequiredProtection.token}"
            )
            return null
        }
        return EmphasisText.fromResponse(protectedText.text, restoreProtectedTerms(translatedText, protectedText.terms), protectedText.annotationRequest)
    }

    private fun containsRequiredProtectedTerm(
        translatedText: String,
        protection: TermProtection
    ): Boolean {
        if (translatedText.contains(protection.token)) return true
        if (protection.pluralToken?.let { translatedText.contains(it) } == true) return true
        if (translatedContainsOfficialText(translatedText, protection.officialText)) return true
        val pluralOfficialText = protection.pluralOfficialText ?: return false
        return translatedContainsOfficialText(translatedText, pluralOfficialText)
    }

    private fun translatedContainsOfficialText(translatedText: String, officialText: String): Boolean {
        val official = officialText.trim()
        if (official.isBlank()) return false
        if (translatedText.contains(official)) return true
        return toSimplifiedChinese(translatedText).contains(toSimplifiedChinese(official))
    }

    private fun restoreMalformedProtectedTokens(
        translatedText: String,
        protections: List<TermProtection>
    ): String {
        if (!translatedText.contains("__FGO")) return translatedText

        val officialByText = buildMap {
            for (protection in protections) {
                putProtectionAlias(protection.officialText, protection.officialText)
                protection.pluralOfficialText?.let { pluralOfficialText ->
                    putProtectionAlias(pluralOfficialText, pluralOfficialText)
                    putProtectionAlias(protection.officialText, pluralOfficialText, "PLURAL")
                }
            }
            putProtectionAlias(MASTER_TITLE_OFFICIAL, MASTER_TITLE_OFFICIAL)
            putProtectionAlias(MASTER_TITLE_SOURCE, MASTER_TITLE_OFFICIAL)
        }

        return malformedProtectedTokenPattern.replace(translatedText) { match ->
            val body = match.groupValues[1].trim()
            val suffix = match.groupValues.getOrNull(2).orEmpty().takeIf { it.isNotBlank() }
            val normalizedKey = malformedProtectionAliasKey(body, suffix)
            officialByText[normalizedKey]
                ?: body.takeIf { suffix == null && it.shouldUnwrapMalformedPlaceholderBody() }
                ?: match.value
        }
    }

    private fun MutableMap<String, String>.putProtectionAlias(
        source: String,
        official: String,
        suffix: String? = null
    ) {
        val trimmed = source.trim()
        if (trimmed.isBlank()) return
        this[malformedProtectionAliasKey(trimmed, suffix)] = official
        this[malformedProtectionAliasKey(toSimplifiedChinese(trimmed), suffix)] = official
    }

    private fun malformedProtectionAliasKey(body: String, suffix: String?): String {
        val normalizedBody = Normalizer.normalize(toSimplifiedChinese(body.trim()), Normalizer.Form.NFKC)
        return if (suffix.isNullOrBlank()) normalizedBody else "$normalizedBody:$suffix"
    }

    private fun String.shouldUnwrapMalformedPlaceholderBody(): Boolean {
        val trimmed = trim()
        if (trimmed.isBlank()) return false
        if (trimmed.all { it.isDigit() }) return false

        val upper = trimmed.uppercase()
        if (upper in protectedTokenMarkerBodies) return false
        if (protectedTokenNumericVariantBodyPattern.matches(upper)) return false

        return trimmed.any { !it.isAsciiLetterOrDigit() } || trimmed.any { it.isLowerCase() }
    }

    private fun Char.isAsciiLetter(): Boolean {
        return this in 'A'..'Z' || this in 'a'..'z'
    }

    private fun Char.isAsciiLetterOrDigit(): Boolean {
        return isAsciiLetter() || this in '0'..'9'
    }

    private fun preserveSourcePunctuation(sourceText: String, translatedText: String): String {
        return TranslationPunctuationNormalizer.normalize(translatedText, "zh-Hans", sourceText)
    }

    private fun toSimplifiedChinese(text: String): String {
        return buildString(text.length) {
            for (char in text) {
                append(traditionalToSimplified[char] ?: char)
            }
        }
    }

    private fun toTargetChinese(text: String, targetLocale: String): String {
        if (EmphasisText.has(text)) return EmphasisText.transform(text) { body -> toTargetChinese(body, targetLocale) }
        return if (
            isTraditionalTarget(targetLocale)
        ) {
            toTraditionalChinese(text)
        } else {
            text
        }
    }

    private fun isTraditionalTarget(targetLocale: String): Boolean {
        return SettingsRepository.normalizeTargetLanguage(targetLocale) ==
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL
    }

    private fun isEnglishTarget(targetLocale: String): Boolean {
        return SettingsRepository.normalizeTargetLanguage(targetLocale) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH
    }

    private fun logGeneralPromptGlossary(config: RuntimeConfig, entries: List<TranslationGlossaryEntry>) {
        if (!usesSakuraPrompt(config)) {
            FgoLogger.debug(tag, formatGeneralPromptGlossaryLog(entries, config.targetLanguage))
        }
    }

    private fun targetTermText(term: TermEntity, targetLanguage: String, useTraditionalOverrides: Boolean): String {
        // Reviewed Hant spellings must not make a lossy Hant -> Hans -> Hant round trip.
        val reviewed = reviewedTraditionalTarget(term.jpTerm, term.cnTerm,
            useTraditionalOverrides && isTraditionalTarget(targetLanguage))
        return reviewed ?: selectPromptGlossaryTarget(
            term.cnTerm, term.enTerm, targetLanguage, ::targetOfficialChinese)
    }

    private fun preferredTraditionalTarget(
        source: String,
        reference: String,
        enabled: Boolean,
        canonicalSource: String = source,
        allowConvertedReference: Boolean = false
    ): String = reviewedTraditionalTarget(source, reference, enabled, canonicalSource, allowConvertedReference) ?: reference

    private fun reviewedTraditionalTarget(
        source: String,
        reference: String,
        enabled: Boolean,
        canonicalSource: String = source,
        allowConvertedReference: Boolean = false
    ): String? {
        if (!enabled) return null
        val sources = listOf(source, canonicalSource).filter(String::isNotBlank).distinct()
        if (sources.any { normalizeNameLookup(it) in localCharacterOverrideKeys }) return null
        return traditionalGlossary().findTarget(sources, reference,
            convertedReference = if (allowConvertedReference) ::toTraditionalChinese else null)
    }

    private fun targetOfficialChinese(text: String, targetLanguage: String): String {
        if (isEnglishTarget(targetLanguage)) return text.trim()
        val simplified = toSimplifiedChinese(text.trim())
        return toTargetChinese(simplified, targetLanguage)
    }

    private fun toTraditionalChinese(text: String): String {
        if (EmphasisText.has(text)) return EmphasisText.transform(text) { body -> toTraditionalChinese(body) }
        hansToHantTransliterator?.let { return it.transliterate(text) }
        return buildString(text.length) {
            for (char in text) {
                append(simplifiedToTraditional[char] ?: char)
            }
        }
    }

    private val hansToHantTransliterator: Transliterator? by lazy {
        listOf("Hans-Hant", "Simplified-Traditional")
            .firstNotNullOfOrNull { id ->
                runCatching { Transliterator.getInstance(id) }
                    .onFailure { FgoLogger.warn(tag, "Chinese transliterator unavailable: $id", it) }
                    .getOrNull()
            }
    }

    private val simplifiedToTraditional: Map<Char, Char> by lazy {
        traditionalToSimplified.entries.associate { (traditional, simplified) ->
            simplified to traditional
        }
    }

    private val traditionalToSimplified = mapOf(
        '萬' to '万', '與' to '与', '專' to '专', '業' to '业', '東' to '东',
        '絲' to '丝', '丟' to '丢', '兩' to '两', '嚴' to '严', '喪' to '丧',
        '個' to '个', '豐' to '丰', '臨' to '临', '為' to '为', '麗' to '丽',
        '舉' to '举', '麼' to '么', '義' to '义', '烏' to '乌', '樂' to '乐',
        '喬' to '乔', '習' to '习', '鄉' to '乡', '書' to '书', '買' to '买',
        '亂' to '乱', '爭' to '争', '於' to '于', '虧' to '亏', '雲' to '云',
        '亞' to '亚', '產' to '产', '畝' to '亩', '親' to '亲', '褻' to '亵',
        '嚲' to '亸', '億' to '亿', '僅' to '仅', '僕' to '仆', '從' to '从',
        '侖' to '仑', '倉' to '仓', '儀' to '仪', '們' to '们', '價' to '价',
        '眾' to '众', '優' to '优', '會' to '会', '傘' to '伞', '偉' to '伟',
        '傳' to '传', '傷' to '伤', '倫' to '伦', '偽' to '伪', '體' to '体',
        '餘' to '余', '傭' to '佣', '僉' to '佥', '俠' to '侠', '侶' to '侣',
        '僥' to '侥', '偵' to '侦', '側' to '侧', '僑' to '侨', '儈' to '侩',
        '儂' to '侬', '俁' to '俣', '倆' to '俩', '儔' to '俦', '儼' to '俨',
        '倀' to '伥', '倖' to '幸', '傾' to '倾', '偵' to '侦', '償' to '偿',
        '兒' to '儿', '兌' to '兑', '黨' to '党', '蘭' to '兰', '關' to '关',
        '興' to '兴', '養' to '养', '獸' to '兽', '內' to '内', '岡' to '冈',
        '冊' to '册', '寫' to '写', '軍' to '军', '農' to '农', '馮' to '冯',
        '衝' to '冲', '決' to '决', '況' to '况', '凍' to '冻', '淨' to '净',
        '淒' to '凄', '準' to '准', '涼' to '凉', '減' to '减', '湊' to '凑',
        '凜' to '凛', '幾' to '几', '鳳' to '凤', '憑' to '凭', '凱' to '凯',
        '擊' to '击', '鑿' to '凿', '劃' to '划', '劉' to '刘', '則' to '则',
        '剛' to '刚', '創' to '创', '刪' to '删', '別' to '别', '剎' to '刹',
        '劑' to '剂', '剮' to '剐', '劍' to '剑', '劇' to '剧', '勸' to '劝',
        '辦' to '办', '務' to '务', '動' to '动', '勵' to '励', '勁' to '劲',
        '勞' to '劳', '勢' to '势', '勳' to '勋', '勝' to '胜', '區' to '区',
        '醫' to '医', '華' to '华', '協' to '协', '單' to '单', '賣' to '卖',
        '盧' to '卢', '衛' to '卫', '卻' to '却', '廠' to '厂', '廳' to '厅',
        '歷' to '历', '厲' to '厉', '壓' to '压', '厭' to '厌', '廁' to '厕',
        '廚' to '厨', '廄' to '厩', '廈' to '厦', '縣' to '县', '參' to '参',
        '雙' to '双', '發' to '发', '變' to '变', '敘' to '叙', '葉' to '叶',
        '號' to '号', '嘆' to '叹', '嘰' to '叽', '嚇' to '吓', '嗎' to '吗',
        '啟' to '启', '吳' to '吴', '吶' to '呐', '員' to '员', '聽' to '听',
        '唄' to '呗', '問' to '问', '啞' to '哑', '喚' to '唤', '喪' to '丧',
        '喬' to '乔', '單' to '单', '喲' to '哟', '嘔' to '呕', '嘖' to '啧',
        '嘗' to '尝', '嘮' to '唠', '嘯' to '啸', '囂' to '嚣', '團' to '团',
        '園' to '园', '圓' to '圆', '圖' to '图', '國' to '国', '圍' to '围',
        '聖' to '圣', '場' to '场', '壞' to '坏', '塊' to '块', '堅' to '坚',
        '壇' to '坛', '壩' to '坝', '塢' to '坞', '墳' to '坟', '墜' to '坠',
        '墮' to '堕', '墻' to '墙', '壯' to '壮', '聲' to '声', '殼' to '壳',
        '壺' to '壶', '處' to '处', '備' to '备', '複' to '复', '夠' to '够',
        '頭' to '头', '誇' to '夸', '夾' to '夹', '奪' to '夺', '奮' to '奋',
        '奧' to '奥', '姦' to '奸', '婦' to '妇', '媽' to '妈', '嫵' to '妩',
        '妝' to '妆', '姍' to '姗', '薑' to '姜', '娛' to '娱', '婁' to '娄',
        '嬌' to '娇', '孫' to '孙', '學' to '学', '寧' to '宁', '寶' to '宝',
        '實' to '实', '寵' to '宠', '審' to '审', '憲' to '宪', '宮' to '宫',
        '寬' to '宽', '賓' to '宾', '寢' to '寝', '對' to '对', '尋' to '寻',
        '導' to '导', '將' to '将', '爾' to '尔', '塵' to '尘', '嘗' to '尝',
        '堯' to '尧', '屍' to '尸', '盡' to '尽', '層' to '层', '屆' to '届',
        '屬' to '属', '歲' to '岁', '島' to '岛', '峽' to '峡', '崗' to '岗',
        '嶺' to '岭', '嶽' to '岳', '巋' to '岿', '巔' to '巅', '幣' to '币',
        '帥' to '帅', '師' to '师', '帳' to '帐', '帶' to '带', '幀' to '帧',
        '幫' to '帮', '幹' to '干', '庫' to '库', '廟' to '庙', '廢' to '废',
        '廣' to '广', '慶' to '庆', '廬' to '庐', '應' to '应', '廟' to '庙',
        '開' to '开', '異' to '异', '棄' to '弃', '張' to '张', '彌' to '弥',
        '彎' to '弯', '彈' to '弹', '強' to '强', '歸' to '归', '當' to '当',
        '錄' to '录', '彥' to '彦', '徹' to '彻', '徑' to '径', '後' to '后',
        '從' to '从', '徠' to '徕', '復' to '复', '徵' to '征', '德' to '德',
        '憶' to '忆', '懺' to '忏', '憂' to '忧', '懷' to '怀', '態' to '态',
        '慫' to '怂', '憐' to '怜', '總' to '总', '戀' to '恋', '恆' to '恒',
        '懇' to '恳', '惡' to '恶', '惱' to '恼', '悅' to '悦', '懸' to '悬',
        '驚' to '惊', '懼' to '惧', '慘' to '惨', '懲' to '惩', '憊' to '惫',
        '慚' to '惭', '慣' to '惯', '慟' to '恸', '憤' to '愤', '願' to '愿',
        '戲' to '戏', '戰' to '战', '戶' to '户', '撲' to '扑', '執' to '执',
        '擴' to '扩', '掃' to '扫', '揚' to '扬', '擾' to '扰', '撫' to '抚',
        '拋' to '抛', '摶' to '抟', '搶' to '抢', '護' to '护', '報' to '报',
        '擔' to '担', '擬' to '拟', '攏' to '拢', '揀' to '拣', '擁' to '拥',
        '攔' to '拦', '擰' to '拧', '撥' to '拨', '擇' to '择', '掛' to '挂',
        '摯' to '挚', '摳' to '抠', '掄' to '抡', '損' to '损', '換' to '换',
        '據' to '据', '揮' to '挥', '撓' to '挠', '撿' to '捡', '捨' to '舍',
        '敗' to '败', '敘' to '叙', '敵' to '敌', '數' to '数', '齋' to '斋',
        '斬' to '斩', '斷' to '断', '於' to '于', '時' to '时', '曠' to '旷',
        '曇' to '昙', '晝' to '昼', '暈' to '晕', '暫' to '暂', '曉' to '晓',
        '曆' to '历', '會' to '会', '朧' to '胧', '術' to '术', '樸' to '朴',
        '機' to '机', '殺' to '杀', '雜' to '杂', '權' to '权', '條' to '条',
        '來' to '来', '楊' to '杨', '傑' to '杰', '極' to '极', '構' to '构',
        '樞' to '枢', '標' to '标', '棧' to '栈', '棟' to '栋', '欄' to '栏',
        '樹' to '树', '樣' to '样', '橋' to '桥', '檔' to '档', '檢' to '检',
        '櫻' to '樱', '歡' to '欢', '歐' to '欧', '歲' to '岁', '歷' to '历',
        '殘' to '残', '殞' to '殒', '毀' to '毁', '毆' to '殴', '氣' to '气',
        '漢' to '汉', '湯' to '汤', '溝' to '沟', '沒' to '没', '沖' to '冲',
        '況' to '况', '洶' to '汹', '決' to '决', '淚' to '泪', '潔' to '洁',
        '灑' to '洒', '濁' to '浊', '測' to '测', '濟' to '济', '瀏' to '浏',
        '渾' to '浑', '濃' to '浓', '澤' to '泽', '澆' to '浇', '塗' to '涂',
        '湧' to '涌', '濤' to '涛', '渦' to '涡', '滅' to '灭', '滯' to '滞',
        '滲' to '渗', '滾' to '滚', '滿' to '满', '濾' to '滤', '灘' to '滩',
        '災' to '灾', '為' to '为', '烏' to '乌', '無' to '无', '煉' to '炼',
        '煙' to '烟', '煩' to '烦', '燒' to '烧', '燭' to '烛', '熱' to '热',
        '愛' to '爱', '爺' to '爷', '牆' to '墙', '牽' to '牵', '犧' to '牺',
        '狀' to '状', '獨' to '独', '狹' to '狭', '獅' to '狮', '獎' to '奖',
        '瑪' to '玛', '環' to '环', '現' to '现', '琺' to '珐', '電' to '电',
        '畫' to '画', '暢' to '畅', '畢' to '毕', '異' to '异', '療' to '疗',
        '癥' to '症', '癡' to '痴', '癢' to '痒', '癮' to '瘾', '癬' to '癣',
        '發' to '发', '盜' to '盗', '盞' to '盏', '監' to '监', '盤' to '盘',
        '盧' to '卢', '眥' to '眦', '著' to '着', '睜' to '睁', '瞞' to '瞒',
        '矯' to '矫', '礦' to '矿', '碼' to '码', '磚' to '砖', '確' to '确',
        '禮' to '礼', '禍' to '祸', '禪' to '禅', '離' to '离', '種' to '种',
        '積' to '积', '稱' to '称', '穩' to '稳', '窮' to '穷', '竅' to '窍',
        '競' to '竞', '筆' to '笔', '築' to '筑', '簡' to '简', '簽' to '签',
        '籃' to '篮', '類' to '类', '糧' to '粮', '緊' to '紧', '糾' to '纠',
        '紀' to '纪', '紂' to '纣', '約' to '约', '紅' to '红', '紋' to '纹',
        '紡' to '纺', '紐' to '纽', '純' to '纯', '紗' to '纱', '紙' to '纸',
        '級' to '级', '紛' to '纷', '素' to '素', '紡' to '纺', '索' to '索',
        '練' to '练', '組' to '组', '細' to '细', '織' to '织', '終' to '终',
        '絆' to '绊', '紹' to '绍', '繹' to '绎', '經' to '经', '綁' to '绑',
        '綜' to '综', '綠' to '绿', '綴' to '缀', '網' to '网', '綱' to '纲',
        '綺' to '绮', '綻' to '绽', '綽' to '绰', '綾' to '绫', '綿' to '绵',
        '緊' to '紧', '緒' to '绪', '線' to '线', '締' to '缔', '編' to '编',
        '緩' to '缓', '緯' to '纬', '緻' to '致', '縱' to '纵', '縛' to '缚',
        '縣' to '县', '縫' to '缝', '縮' to '缩', '總' to '总', '績' to '绩',
        '繪' to '绘', '繩' to '绳', '繼' to '继', '續' to '续', '纏' to '缠',
        '罰' to '罚', '羅' to '罗', '羆' to '罴', '羈' to '羁', '聖' to '圣',
        '聞' to '闻', '聯' to '联', '聰' to '聪', '聲' to '声', '聳' to '耸',
        '職' to '职', '聶' to '聂', '腎' to '肾', '腫' to '肿', '脹' to '胀',
        '腦' to '脑', '腳' to '脚', '腸' to '肠', '臉' to '脸', '臟' to '脏',
        '臨' to '临', '臺' to '台', '與' to '与', '興' to '兴', '舊' to '旧',
        '艦' to '舰', '艙' to '舱', '藝' to '艺', '節' to '节', '範' to '范',
        '薦' to '荐', '藥' to '药', '萬' to '万', '蕭' to '萧', '薩' to '萨',
        '藍' to '蓝', '虛' to '虚', '蟲' to '虫', '蠟' to '蜡', '蠶' to '蚕',
        '蠻' to '蛮', '補' to '补', '裝' to '装', '裡' to '里', '製' to '制',
        '複' to '复', '見' to '见', '規' to '规', '覓' to '觅', '視' to '视',
        '覺' to '觉', '覽' to '览', '觀' to '观', '觸' to '触', '訂' to '订',
        '計' to '计', '訊' to '讯', '討' to '讨', '訓' to '训', '託' to '托',
        '記' to '记', '訟' to '讼', '訪' to '访', '設' to '设', '許' to '许',
        '訴' to '诉', '診' to '诊', '詆' to '诋', '詐' to '诈', '詔' to '诏',
        '評' to '评', '詞' to '词', '試' to '试', '詩' to '诗', '誠' to '诚',
        '話' to '话', '誕' to '诞', '該' to '该', '詳' to '详', '誇' to '夸',
        '譽' to '誉', '謄' to '誊', '誌' to '志', '認' to '认', '誡' to '诫',
        '誣' to '诬', '語' to '语', '誤' to '误', '說' to '说', '誰' to '谁',
        '課' to '课', '誼' to '谊', '調' to '调', '諒' to '谅', '談' to '谈',
        '請' to '请', '諸' to '诸', '諾' to '诺', '謀' to '谋', '謁' to '谒',
        '謂' to '谓', '謎' to '谜', '謠' to '谣', '謹' to '谨', '識' to '识',
        '譜' to '谱', '警' to '警', '譯' to '译', '議' to '议', '讓' to '让',
        '豔' to '艳', '貝' to '贝', '貞' to '贞', '負' to '负', '財' to '财',
        '貢' to '贡', '貧' to '贫', '貨' to '货', '貪' to '贪', '貫' to '贯',
        '責' to '责', '賢' to '贤', '敗' to '败', '賬' to '账', '質' to '质',
        '賭' to '赌', '購' to '购', '贈' to '赠', '贊' to '赞', '趕' to '赶',
        '趙' to '赵', '跡' to '迹', '踐' to '践', '躍' to '跃', '車' to '车',
        '軌' to '轨', '軍' to '军', '軟' to '软', '軸' to '轴', '較' to '较',
        '載' to '载', '輕' to '轻', '輝' to '辉', '輩' to '辈', '輪' to '轮',
        '輯' to '辑', '輸' to '输', '轄' to '辖', '辭' to '辞', '邊' to '边',
        '遼' to '辽', '達' to '达', '遷' to '迁', '過' to '过', '運' to '运',
        '還' to '还', '這' to '这', '進' to '进', '遠' to '远', '違' to '违',
        '連' to '连', '遲' to '迟', '適' to '适', '選' to '选', '遺' to '遗',
        '郵' to '邮', '鄧' to '邓', '鄭' to '郑', '鄰' to '邻', '鄲' to '郸',
        '醞' to '酝', '醫' to '医', '釀' to '酿', '釋' to '释', '裡' to '里',
        '鑒' to '鉴', '鑰' to '钥', '鈣' to '钙', '鈍' to '钝', '鈔' to '钞',
        '鐘' to '钟', '鋼' to '钢', '錢' to '钱', '鑽' to '钻', '鐵' to '铁',
        '長' to '长', '門' to '门', '閃' to '闪', '閉' to '闭', '問' to '问',
        '間' to '间', '閑' to '闲', '聞' to '闻', '閣' to '阁', '閱' to '阅',
        '隊' to '队', '陽' to '阳', '陰' to '阴', '陣' to '阵', '階' to '阶',
        '際' to '际', '隨' to '随', '隱' to '隐', '險' to '险', '難' to '难',
        '雖' to '虽', '雙' to '双', '雞' to '鸡', '離' to '离', '雜' to '杂',
        '電' to '电', '霧' to '雾', '靈' to '灵', '靜' to '静', '頂' to '顶',
        '頃' to '顷', '項' to '项', '順' to '顺', '須' to '须', '頑' to '顽',
        '顧' to '顾', '頓' to '顿', '頒' to '颁', '預' to '预', '領' to '领',
        '頰' to '颊', '頭' to '头', '頸' to '颈', '頻' to '频', '題' to '题',
        '額' to '额', '顏' to '颜', '風' to '风', '飛' to '飞', '飢' to '饥',
        '飯' to '饭', '飲' to '饮', '飼' to '饲', '飽' to '饱', '飾' to '饰',
        '餃' to '饺', '餅' to '饼', '餘' to '余', '館' to '馆', '馬' to '马',
        '馭' to '驭', '駁' to '驳', '駐' to '驻', '駕' to '驾', '駛' to '驶',
        '駝' to '驼', '駱' to '骆', '騎' to '骑', '騙' to '骗', '騰' to '腾',
        '驅' to '驱', '驚' to '惊', '驗' to '验', '髒' to '脏', '鬥' to '斗',
        '魚' to '鱼', '魯' to '鲁', '鮮' to '鲜', '鳥' to '鸟', '鳴' to '鸣',
        '鴻' to '鸿', '鵬' to '鹏', '鷹' to '鹰', '麥' to '麦', '黃' to '黄',
        '點' to '点', '齊' to '齐', '齒' to '齿', '龍' to '龙',
        // Honorifics and reviewed Hant glossary characters missing from the original table.
        '醬' to '酱', '呂' to '吕', '溫' to '温', '納' to '纳', '維' to '维',
        '茲' to '兹', '萊' to '莱', '蓋' to '盖', '貴' to '贵'
    )

    private suspend fun cacheTranslatedText(
        hash: String,
        originalText: String,
        normalizedText: String,
        translatedText: String,
        backend: String,
        playerName: String,
        promptVersion: String,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        general: Boolean = false,
        subtitleRowCount: Int = 0
    ) {
        val simplified = if (subtitleRowCount > 1) {
            sanitizeDialogueSubtitleCacheRows(normalizedText, translatedText, targetLanguage, subtitleRowCount)
        } else sanitizeCacheTranslation(normalizedText, translatedText, targetLanguage)
        if (subtitleRowCount > 1 && simplified.isBlank()) return
        if (general && simplified.isBlank()) return
        val safety = classifyTranslationSafety(normalizedText, simplified, playerName)
        if (safety.status != TranslationSafetyStatus.OK) {
            logUnsafeTranslationSafety("Not caching unsafe result, hash=${hash.take(8)}", safety)
            return
        }
        cacheDao.insert(
            CachedTranslation(
                jpTextHash = hash,
                jpText = EmphasisText.plain(originalText),
                normalizedJpText = EmphasisText.plain(normalizedText),
                cnText = EmphasisCachePayload.encode(normalizedText, simplified),
                backend = backend,
                promptVersion = promptVersion
            )
        )
        putMemoryCachedTranslation(hash, simplified)
        FgoLogger.debug(tag, "Scene cached result, hash=${hash.take(8)}...")
    }

    private data class ParsedSceneResult(
        val name: String?,
        val dialogue: String?,
        val choices: List<String>,
        val voiceHint: VoiceLineHint? = null
    )

    private fun dialogueWithVoiceHintMaxTokens(dialogue: String): Int {
        val compactLength = dialogue.count { !it.isWhitespace() }
        return if (compactLength <= SCENE_DIALOGUE_WITH_VOICE_HINT_SHORT_CHAR_LIMIT) {
            SCENE_DIALOGUE_WITH_VOICE_HINT_SHORT_MAX_TOKENS
        } else {
            SCENE_DIALOGUE_WITH_VOICE_HINT_LONG_MAX_TOKENS
        }
    }

    private fun buildSceneUserPrompt(
        name: String?,
        dialogue: String?,
        choices: List<String>,
        requestVoiceHint: Boolean,
        translateName: Boolean,
        translateDialogue: Boolean,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        currentSpeaker: String = "",
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList(),
        voiceHintContext: VoiceHintContext? = null
    ): String = buildGeneralSceneUserPrompt(
        name, dialogue, choices, requestVoiceHint, translateName, translateDialogue,
        previousDialogueContexts, currentSpeaker, glossaryEntries, voiceHintContext
    )

    private fun buildSceneUserPrompt(
        name: String?,
        dialogue: String?,
        choices: List<String>,
        requestVoiceHint: Boolean,
        translateName: Boolean,
        translateDialogue: Boolean,
        previousDialogueContexts: List<SceneDialogueContext>,
        currentSpeaker: String,
        glossaryEntries: List<TranslationGlossaryEntry>,
        voiceHintContext: VoiceHintContext?,
        contextChoices: List<String>
    ): String = buildGeneralSceneUserPrompt(
        name, dialogue, choices, requestVoiceHint, translateName, translateDialogue,
        previousDialogueContexts, currentSpeaker, glossaryEntries, voiceHintContext, contextChoices
    )

    private fun buildDialogueWithVoiceHintUserPrompt(
        dialogue: String,
        voiceHintContext: VoiceHintContext,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        currentSpeaker: String = "",
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList()
    ): String = buildGeneralDialogueWithVoiceHintUserPrompt(
        dialogue, voiceHintContext, previousDialogueContexts, currentSpeaker, glossaryEntries
    )

    private fun StringBuilder.appendCurrentSpeakerContextBlock(currentSpeaker: String) {
        if (currentSpeaker.isBlank()) return
        appendPromptSection(
            "speaker_context",
            currentSpeaker.trim() +
                "\nUse only for voice and register supported by the Japanese. " +
                "Never output it or infer omitted participants, possession, or relationships."
        )
    }

    private fun StringBuilder.appendSceneDialogueContextBlock(
        previousDialogueContexts: List<SceneDialogueContext>
    ) {
        appendPromptSectionText(buildGeneralPreviousSceneContextPrompt(previousDialogueContexts))
    }

    private fun buildVoiceHintPrompt(
        speakerName: String,
        dialogue: String,
        voiceHintContext: VoiceHintContext
    ): String {
        return buildString {
            appendPromptSection(
                "current_line",
                "Speaker: $speakerName\nDialogue: $dialogue"
            )
            appendPromptSection(
                "required_output",
                buildString {
                    appendLine("Create an Azure TTS acting hint for this FGO line without translating it.")
                    appendLine("Return JSON only with exactly this key: voice_hint.")
                    appendLine("Neutral/unclear example: $VOICE_HINT_NULL_EXAMPLE")
                    appendLine(buildVoiceHintInstructions(voiceHintContext))
                    append("Do not use old keys: emotion, energy, delivery, attitude, pace.")
                }
            )
        }
    }

    private fun parseSceneResult(
        rawResult: String,
        expectName: Boolean,
        expectDialogue: Boolean,
        expectedChoiceCount: Int,
        expectVoiceHint: Boolean = false,
        voiceHintContext: VoiceHintContext? = null,
        strictGeneral: Boolean = false
    ): ParsedSceneResult {
        val trimmed = rawResult.trim()
        if (looksLikePromptEcho(trimmed)) {
            throw IllegalArgumentException("Scene response echoed prompt input or wrappers")
        }
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) {
            val plainText = cleanModelText(trimmed)
            if (expectedChoiceCount == 0 && plainText.isNotBlank()) {
                if (expectDialogue && !expectName) {
                    return ParsedSceneResult(
                        name = null,
                        dialogue = plainText,
                        choices = emptyList()
                    )
                }
                if (expectName && !expectDialogue) {
                    return ParsedSceneResult(
                        name = plainText,
                        dialogue = null,
                        choices = emptyList()
                    )
                }
            }
            throw IllegalArgumentException("Scene response did not contain a JSON object")
        }

        val jsonText = trimmed.substring(start, end + 1)
        val obj = responseJson.parseToJsonElement(jsonText).jsonObject
        if (strictGeneral) {
            val fields = GeneralTranslationResponseContract.parseScene(
                obj, expectName, expectDialogue, expectedChoiceCount
            )
            if (hasGeneralSceneExamplePlaceholder(fields)) {
                throw IllegalArgumentException("Scene response copied example placeholder")
            }
            return ParsedSceneResult(
                fields.name, fields.dialogue, fields.choices,
                if (expectVoiceHint) parseVoiceLineHint(obj["voice_hint"] ?: obj["voiceHint"], voiceHintContext) else null
            )
        }
        val name = obj["name"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.trim()
        val dialogue = obj["dialogue"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content?.trim()
        val choices = obj["choices"]
            ?.takeUnless { it is JsonNull }
            ?.jsonArray
            ?.map { it.jsonPrimitive.content.trim() }
            ?: emptyList()
        val voiceHint = if (expectVoiceHint) {
            parseVoiceLineHint(obj["voice_hint"] ?: obj["voiceHint"], voiceHintContext)
        } else null

        if (expectName && name.isNullOrBlank()) {
            throw IllegalArgumentException("Scene response missing name")
        }
        if (expectDialogue && dialogue.isNullOrBlank()) {
            throw IllegalArgumentException("Scene response missing dialogue")
        }
        if (choices.size != expectedChoiceCount) {
            throw IllegalArgumentException(
                "Scene response choice count ${choices.size} != expected $expectedChoiceCount"
            )
        }
        return ParsedSceneResult(
            name = name,
            dialogue = dialogue,
            choices = choices,
            voiceHint = voiceHint
        )
    }


    private fun cleanModelText(text: String): String {
        return text
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    private fun buildSingleUserPrompt(
        japaneseText: String,
        choiceTexts: List<String>,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        currentSpeaker: String = "",
        translateAsChoices: Boolean = false,
        translateAsName: Boolean = false,
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList(),
        sceneDialogueContext: String? = null,
        siblingChoiceContexts: List<String> = emptyList()
    ): String {
        return buildGeneralSingleUserPrompt(
            promptBuilder, japaneseText, choiceTexts, previousDialogueContexts,
            currentSpeaker, translateAsChoices, translateAsName, glossaryEntries,
            sceneDialogueContext, siblingChoiceContexts
        )
    }

    private fun buildBatchUserPrompt(
        texts: List<String>,
        currentSpeaker: String = "",
        translateAsChoices: Boolean = false,
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList(),
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        sceneDialogueContext: String? = null,
        siblingChoiceContexts: List<String> = emptyList()
    ): String {
        return buildGeneralBatchUserPrompt(
            texts, currentSpeaker, translateAsChoices, glossaryEntries, previousDialogueContexts,
            sceneDialogueContext, siblingChoiceContexts
        )
    }

    private suspend fun retryUntranslatedSingle(
        config: RuntimeConfig,
        playerName: String,
        normalizedText: String,
        normalizedChoices: List<String>,
        protectedInput: ProtectedText,
        badTranslation: String = "",
        badSafety: TranslationSafetyResult? = null,
        cropMode: Boolean = false,
        promptProfile: TranslationPromptProfile = TranslationPromptProfile.GENERAL,
        forceRuby: Boolean = false,
        maxTokens: Int,
        previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
        currentSpeaker: String = "",
        currentSpeakerGender: String = "",
        characterContextPrompt: String = "",
        translateAsChoices: Boolean = false,
        translateAsName: Boolean = false,
        retryStage: Int = 1,
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList(),
        generalInitialMessages: List<ChatMessage>? = null,
        subtitleRowCount: Int = 0
    ): TranslationRepairOutcome {
        val useSakuraPrompt = usesSakuraPrompt(config)
        val retryMessages = if (useSakuraPrompt) {
            val retryContext = promptBuilder.buildPromptContext(
                outputFormat = if (cropMode) PromptOutputFormat.JSON_ARRAY else PromptOutputFormat.PLAIN_TEXT,
                sourceText = protectedInput.text,
                choiceTexts = normalizedChoices.takeIf { translateAsChoices }.orEmpty(),
                targetLanguage = promptTargetLanguage(config),
                hasName = translateAsName,
                nameText = protectedInput.text.takeIf { translateAsName },
                isCropMode = cropMode,
                isDialogue = !cropMode && !translateAsName,
                forceRuby = forceRuby,
                promptProfile = promptProfile,
                playerName = playerName,
                playerGender = config.playerGender,
                playerReferenceText = (listOf(normalizedText) + normalizedChoices).joinToString("\n"),
                currentSpeaker = currentSpeaker,
                currentSpeakerGender = currentSpeakerGender,
                characterContextPrompt = characterContextPrompt,
                isChoiceBatch = translateAsChoices,
                generalModel = false
            )
            val retryUserPrompt = if (cropMode) {
                SakuraPromptBuilder.buildCropUserPrompt(
                    japaneseText = protectedInput.text,
                    context = retryContext,
                    glossaryEntries = glossaryEntries
                )
            } else {
                SakuraPromptBuilder.buildSingleRequest(
                    japaneseText = protectedInput.text,
                    previousDialogueContexts = previousDialogueContexts,
                    currentSpeaker = currentSpeaker,
                    context = retryContext,
                    glossaryEntries = glossaryEntries,
                    translateAsChoices = translateAsChoices,
                    translateAsName = translateAsName,
                    retryStage = retryStage
                ).userPrompt
            }
            listOf(
                ChatMessage("system", SakuraPromptBuilder.buildSystemPrompt()),
                ChatMessage("user", retryUserPrompt)
            )
        } else {
            buildGeneralStrictRepairMessages(
                initialMessages = checkNotNull(generalInitialMessages),
                targetLanguage = config.targetLanguage,
                badTranslation = badTranslation,
                kanaTokens = badSafety?.kanaTokens.orEmpty()
            )
        }

        val retryRaw = try {
            callTranslationBackend(
                config = config,
                messages = retryMessages,
                maxTokens = maxTokens,
                promptKind = if (cropMode) "strict_retry_crop" else "strict_retry",
                cropSourceChars = if (cropMode) normalizedText.count { !it.isWhitespace() } else null,
                isSubtitle = promptProfile == TranslationPromptProfile.BATTLE_SUBTITLE ||
                    promptProfile == TranslationPromptProfile.DIALOGUE_SUBTITLE
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "Strict retry API call failed: ${e.message}", e)
            return TranslationRepairOutcome.ApiFailure(e)
        }

        val retryRestored = restoreProtectedTranslation(
            retryRaw,
            protectedInput
        ) ?: return TranslationRepairOutcome.Empty
        val retrySimplified = sanitizeModelTranslationForMode(
            normalizedText,
            retryRestored,
            config,
            cropMode,
            allowPlainLineResult = useSakuraPrompt,
            subtitleRowCount = subtitleRowCount
        )
        if (retrySimplified.isBlank()) return TranslationRepairOutcome.Empty
        if (looksUntranslated(normalizedText, retrySimplified, playerName)) {
            logUntranslatedResult("Strict retry response", normalizedText, retrySimplified, playerName)
        }
        val retrySafety = classifyTranslationSafety(
            normalizedText,
            retrySimplified,
            playerName
        )
        if (retrySafety.status == TranslationSafetyStatus.OK) {
            FgoLogger.info(tag, "Strict retry produced translated result")
        } else {
            logUnsafeTranslationSafety("Strict retry produced unsafe result", retrySafety)
        }
        return TranslationRepairOutcome.Repaired(TranslationRepairResult(retrySimplified, retrySafety))
    }

    private fun logUntranslatedResult(
        stage: String,
        sourceText: String,
        translatedText: String,
        playerName: String
    ) {
        FgoLogger.warn(
            tag,
            "$stage looked untranslated; source=\"${logSample(sourceText, playerName)}\", " +
                "result=\"${logSample(translatedText, playerName)}\""
        )
    }

    private fun logSample(
        text: String,
        playerName: String,
        maxLength: Int = LOG_SAMPLE_MAX_CHARS
    ): String {
        var sample = TextNormalizer.normalizeForTranslation(text)
            .replace(Regex("\\s+"), " ")
            .trim()
        val normalizedPlayerName = TextNormalizer.normalizeForTranslation(playerName)
        if (normalizedPlayerName.isNotBlank()) {
            sample = sample.replace(normalizedPlayerName, "{player}")
        }
        return if (sample.length <= maxLength) sample else sample.take(maxLength) + "..."
    }

    private fun parseBatchResult(rawResult: String, expectedCount: Int, strictGeneral: Boolean = false): List<String> {
        val trimmed = rawResult.trim()
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        if (start < 0 || end <= start) {
            throw IllegalArgumentException("Batch response did not contain a JSON array")
        }

        val jsonText = trimmed.substring(start, end + 1)
        val element = responseJson.parseToJsonElement(jsonText)
        if (strictGeneral) {
            val parsed = GeneralTranslationResponseContract.parseStrings(element, expectedCount)
            if (hasGeneralBatchExamplePlaceholder(parsed)) {
                throw IllegalArgumentException("Batch response copied example placeholder")
            }
            return parsed
        }
        val values = element
            .jsonArray
            .map { it.jsonPrimitive.content.trim() }
        if (values.size != expectedCount) {
            throw IllegalArgumentException(
                "Batch response item count ${values.size} != expected $expectedCount"
            )
        }
        return values
    }

    private fun parseSakuraLineResult(rawResult: String, expectedCount: Int): List<String> {
        runCatching { parseBatchResult(rawResult, expectedCount) }
            .getOrNull()
            ?.let { return it }
        return parsePlainLineResult(rawResult, expectedCount)
            ?: throw IllegalArgumentException(
                "Sakura response line count did not match expected $expectedCount"
            )
    }

    private fun parsePlainLineResult(rawResult: String, expectedCount: Int): List<String>? {
        if (expectedCount <= 0) return null
        val normalized = cleanModelText(rawResult)
            .replace("\\r\\n", "\n")
            .replace("\\n", "\n")
            .replace("\\r", "\n")
        val lines = normalized.lineSequence()
            .map(String::trim)
            .filter(String::isNotBlank)
            .toList()
        return lines.takeIf { it.size == expectedCount }
    }

    private fun chatMessagesJson(messages: List<ChatMessage>) = buildJsonArray {
        for (msg in messages) {
            add(buildJsonObject {
                put("role", JsonPrimitive(msg.role))
                put("content", JsonPrimitive(EmphasisText.wire(msg.content)))
            })
        }
    }

    private fun claudeSystemPrompt(messages: List<ChatMessage>): String {
        return messages
            .filter { it.role == "system" }
            .joinToString("\n\n") { it.content.trim() }
            .trim()
    }

    private fun claudeMessagesJson(messages: List<ChatMessage>) = buildJsonArray {
        for (msg in messages) {
            if (msg.role == "system") continue
            add(buildJsonObject {
                val role = if (msg.role == "assistant") "assistant" else "user"
                put("role", JsonPrimitive(role))
                put("content", JsonPrimitive(EmphasisText.wire(msg.content)))
            })
        }
    }

    private fun effectiveApiSampling(config: RuntimeConfig): EffectiveApiSampling {
        if (config.requestOptions.format == TranslationApiFormat.ANTHROPIC_MESSAGES) {
            return EffectiveApiSampling()
        }
        val settings = SettingsRepository.normalizeApiSamplingSettings(
            backend = config.backend,
            apiModel = config.apiModel,
            settings = config.samplingSettings,
            format = config.requestOptions.format
        )
        return when (settings.mode) {
            SettingsRepository.API_SAMPLING_MODE_PROVIDER_DEFAULT -> EffectiveApiSampling()
            SettingsRepository.API_SAMPLING_MODE_CUSTOM -> EffectiveApiSampling(
                temperature = settings.temperature.takeIf { settings.temperatureEnabled },
                topP = settings.topP.takeIf { settings.topPEnabled },
                doSample = true.takeIf {
                    config.backend == SettingsRepository.BACKEND_ZHIPU &&
                        config.apiBaseUrl.trimEnd('/') == SettingsRepository.DEFAULT_ZHIPU_BASE_URL &&
                        (settings.temperatureEnabled || settings.topPEnabled)
                }
            )
            else -> when (config.backend) {
                SettingsRepository.BACKEND_DEEPSEEK -> EffectiveApiSampling(
                    temperature = SettingsRepository.DEFAULT_DEEPSEEK_TEMPERATURE
                )
                SettingsRepository.BACKEND_ZHIPU -> EffectiveApiSampling(doSample = false)
                SettingsRepository.BACKEND_GPT -> {
                    if (SettingsRepository.supportsApiSamplingCustomization(
                            config.backend,
                            config.apiModel
                        )
                    ) {
                        EffectiveApiSampling(temperature = 0.3)
                    } else {
                        EffectiveApiSampling()
                    }
                }
                SettingsRepository.BACKEND_CUSTOM_OPENAI -> EffectiveApiSampling()
                else -> EffectiveApiSampling()
            }
        }
    }

    private fun samplingParameterCompatibilityKey(
        apiBaseUrl: String,
        apiModel: String,
        parameter: String
    ): String {
        return listOf(
            apiBaseUrl.trim(),
            apiModel.trim().lowercase(Locale.US),
            parameter
        ).joinToString("\u001F")
    }

    private fun ignoredSamplingParameters(config: RuntimeConfig): Set<String> {
        val sampling = effectiveApiSampling(config)
        return rememberedUnsupportedSamplingParameters(
            apiBaseUrl = config.apiBaseUrl,
            apiModel = config.apiModel,
            sampling = sampling
        )
    }

    private fun rememberedUnsupportedSamplingParameters(
        apiBaseUrl: String,
        apiModel: String,
        sampling: EffectiveApiSampling
    ): Set<String> {
        return sampling.parameterNames.filterTo(linkedSetOf()) { parameter ->
            samplingParameterCompatibilityKey(apiBaseUrl, apiModel, parameter) in
                unsupportedSamplingParameters
        }
    }

    private fun rejectedSamplingParameters(
        statusCode: Int,
        responseBody: String,
        requestedSampling: EffectiveApiSampling
    ): Set<String> {
        if (statusCode != 400 && statusCode != 422) return emptySet()
        val normalized = responseBody.lowercase(Locale.US)
        val rejectionMarkerFound = listOf(
            "unsupported",
            "not support",
            "unknown",
            "unrecognized",
            "not allowed",
            "invalid parameter",
            "invalid value",
            "extra inputs",
            "does not accept",
            "must be omitted",
            "不支持",
            "无效参数"
        ).any { it in normalized }
        if (!rejectionMarkerFound) return emptySet()

        return requestedSampling.parameterNames.filterTo(linkedSetOf()) { parameter ->
            when (parameter) {
                "top_p" -> "top_p" in normalized || "top-p" in normalized
                "do_sample" -> "do_sample" in normalized || "do-sample" in normalized
                else -> parameter in normalized
            }
        }
    }

    private fun samplingCacheIdentity(config: RuntimeConfig): String {
        val settings = SettingsRepository.normalizeApiSamplingSettings(
            backend = config.backend,
            apiModel = config.apiModel,
            settings = config.samplingSettings
        )
        return when (settings.mode) {
            SettingsRepository.API_SAMPLING_MODE_PROVIDER_DEFAULT -> "sampling-v2:provider-default"
            SettingsRepository.API_SAMPLING_MODE_CUSTOM -> listOfNotNull(
                "sampling-v2:custom",
                settings.temperature.takeIf { settings.temperatureEnabled }
                    ?.let { "temperature=$it" },
                settings.topP.takeIf { settings.topPEnabled }?.let { "top_p=$it" }
            ).joinToString(":")
            else -> "sampling-v2:auto"
        }
    }

    private suspend fun translateClaude(
        apiKey: String,
        apiBaseUrl: String,
        apiModel: String,
        messages: List<ChatMessage>,
        maxTokens: Int
    ): String {
        val systemPrompt = claudeSystemPrompt(messages)
        FgoLogger.debug(
            tag,
            "Claude request: model=$apiModel, origin=${ApiEndpointPolicy.origin(apiBaseUrl)}, " +
                "messages=${messages.count { it.role != "system" }}, " +
                "systemChars=${systemPrompt.length}, maxTokens=$maxTokens, keyChars=${apiKey.length}"
        )
        val response = httpClient.post(apiBaseUrl) {
            header("x-api-key", apiKey)
            header("anthropic-version", "2023-06-01")
            contentType(ContentType.Application.Json)
            setBody(
                buildJsonObject {
                    put("model", JsonPrimitive(apiModel))
                    put("max_tokens", JsonPrimitive(maxTokens))
                    if (systemPrompt.isNotBlank()) {
                        put("system", JsonPrimitive(systemPrompt))
                    }
                    put("messages", claudeMessagesJson(messages))
                }
            )
        }

        val rawBody = response.bodyAsText()
        if (!response.status.isSuccess()) {
            val apiError = extractChatApiError(rawBody)
                ?: "HTTP ${response.status.value}: ${apiResponseLogSample(rawBody, 240)}"
            val retryAfterMillis = TranslationApiErrorPolicy.parseRetryAfterMillis(
                response.headers[HttpHeaders.RetryAfter]
            )
            FgoLogger.warn(
                tag,
                "Claude API error: status=${response.status.value}, " +
                    "message=$apiError, body=${apiResponseLogSample(rawBody)}"
            )
            throw TranslationApiHttpException(response.status.value, apiError, retryAfterMillis)
        }
        FgoLogger.debug(
            tag,
            "Claude API success: status=${response.status.value}, bodyChars=${rawBody.length}"
        )

        val body = try {
            responseJson.parseToJsonElement(rawBody).jsonObject
        } catch (e: Exception) {
            throw Exception("Claude returned non-JSON response: ${rawBody.take(240)}")
        }
        requireCompleteApiOutput((body["stop_reason"] as? JsonPrimitive)?.contentOrNull, "max_tokens")
        val contentArray = runCatching { body["content"]?.jsonArray }.getOrNull()
        val text = contentArray
            ?.mapNotNull { block ->
                runCatching {
                    val obj = block.jsonObject
                    obj["text"]?.jsonPrimitive?.contentOrNull.takeIf {
                        obj["type"]?.jsonPrimitive?.contentOrNull in listOf(null, "text")
                    }
                }.getOrNull()
            }
            ?.joinToString("")
            ?.trim()
        return text?.takeIf { it.isNotBlank() }
            ?: throw Exception("Claude returned empty response")
    }

    private suspend fun translateOpenAiCompatible(
        apiKey: String,
        apiBaseUrl: String,
        apiModel: String,
        messages: List<ChatMessage>,
        maxTokens: Int = CHAT_COMPLETION_MAX_TOKENS,
        disableThinking: Boolean,
        requestOptions: TranslationRequestOptions,
        allowSamplingRetry: Boolean,
        sampling: EffectiveApiSampling
    ): String {
        val isPrivateLanHttp = ApiEndpointPolicy.isPrivateLanHttp(apiBaseUrl)
        return if (isPrivateLanHttp) {
            localApiRequestMutex.withLock {
                executeOpenAiCompatibleRequest(
                    apiKey = apiKey,
                    apiBaseUrl = apiBaseUrl,
                    apiModel = apiModel,
                    messages = messages,
                    maxTokens = maxTokens,
                    disableThinking = disableThinking,
                    requestOptions = requestOptions,
                    allowSamplingRetry = allowSamplingRetry,
                    useLocalTimeout = true,
                    sampling = sampling
                )
            }
        } else {
            executeOpenAiCompatibleRequest(
                apiKey = apiKey,
                apiBaseUrl = apiBaseUrl,
                apiModel = apiModel,
                messages = messages,
                maxTokens = maxTokens,
                disableThinking = disableThinking,
                requestOptions = requestOptions,
                allowSamplingRetry = allowSamplingRetry,
                useLocalTimeout = false,
                sampling = sampling
            )
        }
    }

    private suspend fun executeOpenAiCompatibleRequest(
        apiKey: String,
        apiBaseUrl: String,
        apiModel: String,
        messages: List<ChatMessage>,
        maxTokens: Int,
        disableThinking: Boolean,
        requestOptions: TranslationRequestOptions,
        allowSamplingRetry: Boolean,
        useLocalTimeout: Boolean,
        sampling: EffectiveApiSampling
    ): String {
        suspend fun executeRequest(requestSampling: EffectiveApiSampling): Triple<Int, String, Long?> {
            val response = httpClient.post(apiBaseUrl) {
                if (useLocalTimeout) {
                    timeout {
                        connectTimeoutMillis = TRANSLATION_CONNECT_TIMEOUT_MS
                        socketTimeoutMillis = LOCAL_API_SOCKET_TIMEOUT_MS
                        requestTimeoutMillis = LOCAL_API_REQUEST_TIMEOUT_MS
                    }
                }
                if (apiKey.isNotBlank()) {
                    header("Authorization", "Bearer $apiKey")
                }
                contentType(ContentType.Application.Json)
                setBody(
                    buildJsonObject {
                        put("model", JsonPrimitive(apiModel))
                        put("messages", chatMessagesJson(messages))
                        put(requestOptions.outputLimit.field, JsonPrimitive(maxTokens))
                        requestSampling.temperature?.let {
                            put("temperature", JsonPrimitive(it))
                        }
                        requestSampling.topP?.let { put("top_p", JsonPrimitive(it)) }
                        requestSampling.doSample?.let { put("do_sample", JsonPrimitive(it)) }
                        requestOptions.reasoning.value?.let {
                            put("reasoning_effort", JsonPrimitive(it))
                        }
                        if (disableThinking) {
                            put(
                                "thinking",
                                buildJsonObject {
                                    put("type", JsonPrimitive("disabled"))
                                }
                            )
                        }
                    }
                )
            }
            val retryAfterMillis = TranslationApiErrorPolicy.parseRetryAfterMillis(
                response.headers[HttpHeaders.RetryAfter]
            )
            return Triple(response.status.value, response.bodyAsText(), retryAfterMillis)
        }

        val alreadyUnsupported = rememberedUnsupportedSamplingParameters(
            apiBaseUrl = apiBaseUrl,
            apiModel = apiModel,
            sampling = sampling
        )
        val initialSampling = sampling.without(alreadyUnsupported)
        var (statusCode, rawBody, retryAfterMillis) = executeRequest(initialSampling)
        val rejectedParameters = if (allowSamplingRetry) {
            rejectedSamplingParameters(statusCode, rawBody, initialSampling)
        } else {
            emptySet()
        }
        if (rejectedParameters.isNotEmpty()) {
            rejectedParameters.forEach { parameter ->
                unsupportedSamplingParameters += samplingParameterCompatibilityKey(
                    apiBaseUrl = apiBaseUrl,
                    apiModel = apiModel,
                    parameter = parameter
                )
            }
            val fallbackSampling = initialSampling.without(rejectedParameters)
            FgoLogger.warn(
                tag,
                "Sampling parameter rejected; retrying once without only the rejected fields: " +
                    "model=$apiModel, rejected=${rejectedParameters.joinToString("+")}, " +
                    "preserved=${fallbackSampling.parameterIdentity.ifBlank { "none" }}, " +
                    "status=$statusCode, body=${apiResponseLogSample(rawBody)}"
            )
            val fallbackResponse = executeRequest(fallbackSampling)
            statusCode = fallbackResponse.first
            rawBody = fallbackResponse.second
            retryAfterMillis = fallbackResponse.third
        }
        if (statusCode !in 200..299) {
            val apiError = extractChatApiError(rawBody)
                ?: "HTTP $statusCode: ${apiResponseLogSample(rawBody, 240)}"
            FgoLogger.warn(
                tag,
                "Chat API error: model=$apiModel, origin=${ApiEndpointPolicy.origin(apiBaseUrl)}, " +
                    "status=$statusCode, message=$apiError, " +
                    "body=${apiResponseLogSample(rawBody)}"
            )
            throw TranslationApiHttpException(statusCode, apiError, retryAfterMillis)
        }
        FgoLogger.debug(
            tag,
            "Chat API success: model=$apiModel, status=$statusCode, bodyChars=${rawBody.length}"
        )
        return parseChatCompletionContent(rawBody, "Chat completions API")
    }

    private fun parseChatCompletionContent(rawBody: String, providerName: String): String {
        val jsonElement = try {
            responseJson.parseToJsonElement(rawBody)
        } catch (e: Exception) {
            throw Exception("$providerName returned non-JSON response: ${rawBody.take(240)}")
        }
        val jsonObject = jsonElement as? JsonObject
            ?: throw Exception("$providerName returned invalid response: ${rawBody.take(240)}")

        val choices = runCatching { jsonObject["choices"]?.jsonArray }.getOrNull()
        val firstChoice = choices?.firstOrNull() as? JsonObject
        requireCompleteApiOutput((firstChoice?.get("finish_reason") as? JsonPrimitive)?.contentOrNull, "length")
        val content = runCatching {
            firstChoice
                ?.jsonObject
                ?.get("message")
                ?.jsonObject
                ?.get("content")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.trim()
        }.getOrNull()
        if (!content.isNullOrBlank()) {
            return content
        }

        extractChatApiError(jsonObject)?.let { error ->
            throw Exception(error)
        }
        throw Exception("$providerName returned empty or unsupported response: ${rawBody.take(240)}")
    }

    private fun requireCompleteApiOutput(stopReason: String?, limitReason: String) {
        if (stopReason == limitReason) throw ApiOutputLimitException()
    }

    private fun extractChatApiError(rawBody: String): String? {
        val jsonObject = runCatching {
            responseJson.parseToJsonElement(rawBody).jsonObject
        }.getOrNull() ?: return null
        return extractChatApiError(jsonObject)
    }

    private fun apiResponseLogSample(
        rawBody: String,
        maxChars: Int = API_RESPONSE_LOG_SAMPLE_MAX_CHARS
    ): String {
        val compact = rawBody
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (compact.length <= maxChars) {
            compact
        } else {
            compact.take(maxChars) + "..."
        }
    }

    private fun extractChatApiError(jsonObject: JsonObject): String? {
        val directMessage = listOf("message", "msg", "error_msg", "error_message")
            .firstNotNullOfOrNull { key ->
                (jsonObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
            }
        if (directMessage != null) return directMessage

        val error = jsonObject["error"] ?: return null
        if (error is JsonPrimitive) {
            return error.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        }
        val errorObject = error as? JsonObject ?: return null
        val message = listOf("message", "msg", "error_msg", "error_message")
            .firstNotNullOfOrNull { key ->
                (errorObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
            }
        val parameter = (errorObject["param"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
        val detail = if (parameter != null && message?.contains(parameter) != true) {
            listOfNotNull(parameter, message).joinToString(": ")
        } else {
            message
        }
        val code = listOf("code", "type")
            .firstNotNullOfOrNull { key ->
                (errorObject[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
            }
        return when {
            detail != null && code != null -> "$detail ($code)"
            detail != null -> detail
            code != null -> code
            else -> null
        }
    }

    /** Cache identity plus a short, log-friendly digest of the fields that produced it. */
    private data class CacheKeyInfo(val hash: String, val parts: String)

    /**
     * The glossary entries this line actually matched, rendered deterministically. The cache key
     * uses this instead of the whole glossary-DB hash: updating an unrelated term no longer
     * invalidates every cached line, while a change to a term this line matches still does.
     */
    private fun glossaryFingerprintOf(matchedTerms: List<TermEntity>): String =
        matchedTerms
            .sortedBy { it.jpTerm }
            .joinToString("\u001F") {
                "${it.jpTerm}→${it.cnTerm}→${it.enTerm}#${it.category}|${it.gender}|${it.aliases.orEmpty()}"
            }

    /** Matched-term fingerprint for one text (used by the paths that look up the cache per field). */
    private suspend fun glossaryFingerprintFor(
        sourceText: String,
        targetLanguage: String,
        choiceTexts: List<String> = emptyList(),
        cropMode: Boolean = false
    ): String {
        val ragSourceText = (listOf(sourceText) + choiceTexts).joinToString("\n")
        return try {
            val allTerms = getCachedTerms()
            val rawMatches = promptBuilder.extractTermMatches(
                ragSourceText,
                allTerms,
                targetLanguage
            )
            val matches = if (cropMode) rawMatches else filterDialogueMatchedTerms(rawMatches)
            glossaryFingerprintOf(matches)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            FgoLogger.warn(tag, "Glossary fingerprint failed; using empty fingerprint", e)
            ""
        }
    }

    private fun cacheKey(
        normalizedText: String,
        choiceTexts: List<String>,
        config: RuntimeConfig,
        promptPolicyKey: String = "",
        sceneContextPolicyKey: String = "",
        currentSpeaker: String = "",
        characterContextCacheIdentity: String = "",
        choiceBatch: Boolean = false,
        glossaryFingerprint: String,
        generalSpeakerContext: String = "",
        generalSpeakerGender: String = "",
        ocrCorrectionPolicy: String = "",
        punctuationSource: String = normalizedText
    ): CacheKeyInfo = cacheKeyWithChoiceSceneContext(
        normalizedText = normalizedText,
        choiceTexts = choiceTexts,
        config = config,
        promptPolicyKey = promptPolicyKey,
        sceneContextPolicyKey = sceneContextPolicyKey,
        currentSpeaker = currentSpeaker,
        characterContextCacheIdentity = characterContextCacheIdentity,
        choiceBatch = choiceBatch,
        glossaryFingerprint = glossaryFingerprint,
        generalSpeakerContext = generalSpeakerContext,
        generalSpeakerGender = generalSpeakerGender,
        ocrCorrectionPolicy = ocrCorrectionPolicy,
        punctuationSource = punctuationSource,
        choiceSceneContextPolicyKey = ""
    )

    private fun cacheKeyWithChoiceSceneContext(
        normalizedText: String,
        choiceTexts: List<String>,
        config: RuntimeConfig,
        promptPolicyKey: String = "",
        sceneContextPolicyKey: String = "",
        currentSpeaker: String = "",
        characterContextCacheIdentity: String = "",
        choiceBatch: Boolean = false,
        glossaryFingerprint: String,
        generalSpeakerContext: String = "",
        generalSpeakerGender: String = "",
        ocrCorrectionPolicy: String = "",
        punctuationSource: String = normalizedText,
        choiceSceneContextPolicyKey: String = ""
    ): CacheKeyInfo {
        val promptVersion = translationPromptVersion(config)
        val backend = config.backend
        val sampling = samplingCacheIdentity(config)
        val speakerIdentity = normalizeCurrentSpeakerContext(currentSpeaker)
        val playerIdentity = TextNormalizer.normalizeForTranslation(config.playerName)
        val genderIdentity = SettingsRepository.normalizePlayerGender(config.playerGender)
        val general = !usesSakuraPrompt(config)
        val normalizedTargetLanguage = SettingsRepository.normalizeTargetLanguage(config.targetLanguage)
        val cacheLanguageNamespace = if (
            normalizedTargetLanguage == SettingsRepository.TARGET_LANGUAGE_ENGLISH
        ) {
            "target=$normalizedTargetLanguage"
        } else {
            ""
        }
        val requestOptions = config.requestOptions
        val requestCachePolicy = if (requestOptions == TranslationRequestOptions.recommended(config.backend) &&
            config.backend != SettingsRepository.BACKEND_GPT
        ) {
            emptyList()
        } else {
            listOf(
                "api-request-v1", requestOptions.format.name, requestOptions.outputLimit.field,
                requestOptions.outputBudget?.toString().orEmpty(), requestOptions.reasoning.value.orEmpty(),
                requestOptions.disablesThinking(config.backend, config.apiModel).toString()
            )
        }
        val emphasisCachePolicy = if ((listOf(normalizedText) + choiceTexts).any(EmphasisText::has)) listOf(EmphasisText.CACHE_VERSION) else emptyList()
        val hashMaterial = (listOf(
            promptVersion,
            backend,
            config.apiBaseUrl,
            config.apiModel,
            sampling,
            promptPolicyKey,
            sceneContextPolicyKey,
            speakerIdentity,
            characterContextCacheIdentity,
            choiceCacheVersion(choiceBatch, general, genderIdentity),
            glossaryFingerprint,
            playerIdentity,
            genderIdentity,
            normalizedText,
            choiceTexts.joinToString("\n")
        ) + requestCachePolicy + emphasisCachePolicy + listOf(TranslationPunctuationNormalizer.VERSION,
            TranslationPunctuationNormalizer.sourceSignature(punctuationSource))).toMutableList()
        if (cacheLanguageNamespace.isNotBlank()) {
            hashMaterial += cacheLanguageNamespace
        }
        val playerCollisionCachePolicy = playerNameCollisionCacheVersion(
            general = general,
            playerName = playerIdentity,
            sourceTexts = listOf(normalizedText) + choiceTexts,
            glossaryFingerprint = glossaryFingerprint
        )
        if (playerCollisionCachePolicy.isNotEmpty()) {
            hashMaterial += playerCollisionCachePolicy
        }
        if (choiceSceneContextPolicyKey.isNotEmpty()) {
            hashMaterial += choiceSceneContextPolicyKey
        }
        val effectiveHashMaterial = extendGeneralPromptCacheMaterial(
            hashMaterial,
            general = general,
            resolvedSpeaker = normalizeCurrentSpeakerContext(generalSpeakerContext),
            speakerGender = normalizeCharacterGender(generalSpeakerGender),
            targetLanguage = normalizedTargetLanguage,
            traditionalGlossaryIdentity = if (usesTraditionalGlossaryOverrides(
                normalizedTargetLanguage, general)) traditionalGlossary().cacheIdentity else "",
            referenceMarkSources = listOf(normalizedText) + choiceTexts
        )
        val finalHashMaterial = extendChinesePostprocessingCacheMaterial(
            effectiveHashMaterial, normalizedTargetLanguage
        )
        val hash = hashText(extendGlossaryOcrCacheMaterial(finalHashMaterial, ocrCorrectionPolicy).joinToString("\u001F"))
        // Diagnostic only: two miss lines for the same text can be diffed on "parts" to see which
        // key field changed (prompt / model / speaker / glossary / ...).
        val parts = (listOf(
            "prompt=$promptVersion",
            "lang=$normalizedTargetLanguage",
            "backend=$backend",
            "model=${config.apiModel}",
            "base=${shortKeyDigest(config.apiBaseUrl)}",
            "sampling=$sampling",
            "punctuation=${TranslationPunctuationNormalizer.VERSION}",
            "policy=${promptPolicyKey.ifBlank { "-" }}",
            "ctx=${sceneContextPolicyKey.ifBlank { "-" }}",
            "speaker=${shortKeyDigest(speakerIdentity)}",
            "char=${shortKeyDigest(characterContextCacheIdentity)}",
            "choice=${if (choiceBatch) 1 else 0}",
            "glossary=${shortKeyDigest(glossaryFingerprint)}",
            "player=${shortKeyDigest(playerIdentity)}",
            "gender=${genderIdentity.ifBlank { "-" }}",
            "text=${hashText(normalizedText).take(6)}/${normalizedText.length}"
        ) + if (GENERAL_HANT_REFERENCE_POLICY_VERSION in effectiveHashMaterial) {
            listOf("refs=$GENERAL_HANT_REFERENCE_POLICY_VERSION")
        } else {
            emptyList()
        } + if (finalHashMaterial !== effectiveHashMaterial) {
            listOf("postprocess=$CHINESE_POSTPROCESSING_CACHE_VERSION")
        } else {
            emptyList()
        } + if (ocrCorrectionPolicy.isNotBlank()) listOf("ocr=$ocrCorrectionPolicy") else emptyList()).joinToString(",")
        return CacheKeyInfo(hash, parts)
    }

    private fun shortKeyDigest(value: String): String =
        if (value.isBlank()) "-" else hashText(value).take(6)

    private fun usesTraditionalOverrides(config: RuntimeConfig): Boolean =
        usesTraditionalGlossaryOverrides(config.targetLanguage, !usesSakuraPrompt(config))

    private fun usesSakuraPrompt(config: RuntimeConfig): Boolean {
        return SakuraPromptBuilder.matchesModel(config.apiModel)
    }

    private fun promptTargetLanguage(config: RuntimeConfig): String {
        return if (usesSakuraPrompt(config)) {
            SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
        } else {
            config.targetLanguage
        }
    }

    private fun translationPromptVersion(config: RuntimeConfig): String {
        return if (usesSakuraPrompt(config)) {
            SakuraPromptBuilder.PROMPT_VERSION
        } else {
            PromptBuilder.promptVersionFor(
                targetLanguage = promptTargetLanguage(config),
                battleSubtitle = false
            )
        }
    }

    private fun buildCurrentSpeakerContext(
        sourceName: String?,
        resolvedName: String?,
        targetLanguage: String,
        general: Boolean = false
    ): String {
        val source = normalizeCurrentSpeakerContext(sourceName.orEmpty())
        if (source.isBlank()) return ""

        val resolved = resolvedName
            ?.takeIf { it.isNotBlank() && !it.isSceneContextErrorText() }
            ?.let { preferredTraditionalTarget(source, it,
                usesTraditionalGlossaryOverrides(targetLanguage, general), allowConvertedReference = true) }
            ?.let { targetOfficialChinese(it, targetLanguage) }
            ?.let(::normalizeCurrentSpeakerContext)
            .orEmpty()
        if (resolved.isBlank() || resolved == source) return source

        return normalizeCurrentSpeakerContext("$resolved (JP: $source)")
    }

    private fun normalizeCurrentSpeakerContext(speaker: String): String {
        return TextNormalizer.normalizeForTranslation(speaker)
            .lines()
            .map(String::trim)
            .filter(String::isNotBlank)
            .joinToString(" ")
            .take(CURRENT_SPEAKER_CONTEXT_MAX_CHARS)
    }

    private fun normalizeSceneDialogueContext(dialogue: String): String {
        return TextNormalizer.normalizeForTranslation(EmphasisText.plain(dialogue))
            .lines()
            .map(String::trim)
            .filter(String::isNotBlank)
            .joinToString(" ")
            .take(SCENE_DIALOGUE_CONTEXT_MAX_CHARS)
    }

    private fun sceneDialogueContextsForPrompt(
        contexts: List<SceneDialogueContext>,
        targetLanguage: String,
        general: Boolean = false
    ): List<SceneDialogueContext> {
        if (general) {
            return prepareGeneralSceneDialogueContexts(
                contexts, targetLanguage,
                ::normalizeCurrentSpeakerContext,
                ::normalizeSceneDialogueContext,
                ::targetOfficialChinese,
                selectSpeakerTarget = { source, translated, locale ->
                    preferredTraditionalTarget(source, translated,
                        usesTraditionalGlossaryOverrides(locale, true), allowConvertedReference = true)
                }
            )
        }
        if (contexts.isEmpty()) return emptyList()
        return contexts
            .filter { context -> context.sourceDialogue.isNotBlank() }
            .mapNotNull { context ->
                val sourceSpeakerName = context.sourceSpeakerName
                    ?.let(::normalizeCurrentSpeakerContext)
                    ?.takeIf(String::isNotBlank)
                val sourceDialogue = normalizeSceneDialogueContext(
                    FgoDialogueSymbols.normalizeLeadingOcrDash(context.sourceDialogue)
                )
                val translatedDialogue = context.translatedDialogue
                    ?.let { targetOfficialChinese(it, targetLanguage) }
                    ?.let(::normalizeSceneDialogueContext)
                    ?.takeIf(String::isNotBlank)
                val translatedSpeakerName = context.translatedSpeakerName
                    ?.let { targetOfficialChinese(it, targetLanguage) }
                    ?.let(::normalizeCurrentSpeakerContext)
                    ?.takeIf(String::isNotBlank)
                if (
                    sourceDialogue.isBlank() ||
                    translatedDialogue == null ||
                    (sourceSpeakerName != null && translatedSpeakerName == null)
                ) {
                    null
                } else {
                    context.copy(
                        sourceSpeakerName = sourceSpeakerName,
                        translatedSpeakerName = translatedSpeakerName,
                        sourceDialogue = sourceDialogue,
                        translatedDialogue = translatedDialogue,
                        targetLocale = SettingsRepository.normalizeTargetLanguage(targetLanguage)
                    )
                }
            }
            .takeLast(SettingsRepository.MAX_TRANSLATION_CONTEXT_SCENE_COUNT)
    }

    private fun sceneContextCachePolicyKey(contexts: List<SceneDialogueContext>, general: Boolean = false): String {
        if (contexts.isEmpty()) return ""
        val material = if (general) buildGeneralPreviousSceneContextPrompt(contexts)
            else buildPreviousSceneBilingualContextPrompt(contexts)
        val version = if (general) GENERAL_SCENE_CONTEXT_CACHE_POLICY_VERSION else SCENE_CONTEXT_CACHE_POLICY_VERSION
        return "$version:${hashText(material)}"
    }

    private fun logSceneContext(promptKind: String, contexts: List<SceneDialogueContext>) {
        if (contexts.isEmpty()) return
        val jpChars = contexts.sumOf { context ->
            context.sourceSpeakerName.orEmpty().length +
                context.sourceDialogue.length
        }
        val cnChars = contexts.sumOf { context ->
            context.translatedSpeakerName.orEmpty().length +
                context.translatedDialogue.orEmpty().length
        }
        FgoLogger.debug(
            tag,
            "Scene context: kind=$promptKind, scenes=${contexts.size}, jpChars=$jpChars, cnChars=$cnChars"
        )
    }

    private fun String.isSceneContextErrorText(): Boolean {
        val text = trim()
        return text.startsWith("[未配置 API Key]") ||
            text.startsWith("[翻译失败") ||
            text.startsWith("[翻譯失敗") ||
            text == "翻译失败" ||
            text == "翻譯失敗"
    }

    private fun hashText(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private suspend fun callTranslationBackend(
        config: RuntimeConfig,
        messages: List<ChatMessage>,
        maxTokens: Int = CHAT_COMPLETION_MAX_TOKENS,
        promptKind: String = "translation",
        cropSourceChars: Int? = null,
        isSubtitle: Boolean = promptKind == "battle" || promptKind == "dialogue_subtitle"
    ): String {
        val apiMessages = messages.map { it.copy(content = EmphasisText.wire(it.content)) }
        val options = config.requestOptions
        val effectiveMaxTokens = TranslationOutputBudget.resolve(
            backend = config.backend,
            model = config.apiModel,
            options = options,
            taskBudget = maxTokens,
            promptKind = promptKind,
            cropSourceChars = cropSourceChars,
            isSubtitle = isSubtitle
        )
        val sampling = effectiveApiSampling(config)
        logPromptRequest(promptKind, config, apiMessages, effectiveMaxTokens, sampling)
        val startedAt = System.currentTimeMillis()
        val result = when (options.format) {
            TranslationApiFormat.ANTHROPIC_MESSAGES -> translateClaude(
                apiKey = config.apiKey,
                apiBaseUrl = config.apiBaseUrl,
                apiModel = config.apiModel,
                messages = apiMessages,
                maxTokens = effectiveMaxTokens
            )

            TranslationApiFormat.CHAT_COMPLETIONS -> translateOpenAiCompatible(
                apiKey = config.apiKey,
                apiBaseUrl = config.apiBaseUrl,
                apiModel = config.apiModel,
                messages = apiMessages,
                maxTokens = effectiveMaxTokens,
                disableThinking = options.disablesThinking(config.backend, config.apiModel),
                requestOptions = options,
                allowSamplingRetry = config.backend != SettingsRepository.BACKEND_DEEPSEEK,
                sampling = sampling
            )
        }
        FgoLogger.debug(
            tag,
            "Prompt response: kind=$promptKind, backend=${config.backend}, " +
                "elapsedMs=${System.currentTimeMillis() - startedAt}, resultChars=${result.length}"
        )
        return result
    }

    private fun logPromptRequest(
        promptKind: String,
        config: RuntimeConfig,
        messages: List<ChatMessage>,
        maxTokens: Int,
        sampling: EffectiveApiSampling
    ) {
        val systemChars = messages
            .filter { it.role == "system" }
            .sumOf { it.content.length }
        val userChars = messages
            .filter { it.role != "system" }
            .sumOf { it.content.length }
        val ignoredParameters = ignoredSamplingParameters(config)
        val compatibleSampling = sampling.without(ignoredParameters)
        val samplingLog = if (ignoredParameters.isNotEmpty()) {
            "${compatibleSampling.logSummary} " +
                "(compatibility ignored=${ignoredParameters.joinToString("+")})"
        } else {
            sampling.logSummary
        }
        FgoLogger.debug(
            tag,
            "Prompt request: kind=$promptKind, backend=${config.backend}, model=${config.apiModel}, " +
                "profile=${if (usesSakuraPrompt(config)) "sakura" else "general"}, " +
                "messages=${messages.size}, systemChars=$systemChars, userChars=$userChars, " +
                "totalChars=${systemChars + userChars}, maxTokens=$maxTokens, " +
                "sampling=$samplingLog"
        )
    }
}

