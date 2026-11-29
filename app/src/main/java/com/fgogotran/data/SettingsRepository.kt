package com.fgogotran.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fgogotran.analytics.AnalyticsOutbox
import com.fgogotran.analytics.AnalyticsOutboxStore
import com.fgogotran.analytics.AnalyticsProtocol
import com.fgogotran.overlay.DialoguePlaybackSettings
import com.fgogotran.overlay.DialogueTextSpeed
import com.fgogotran.terminology.LocalCharacterNameEntity
import com.fgogotran.terminology.LocalGlossaryDao
import com.fgogotran.terminology.LocalGlossaryDatabase
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class ApiSamplingSettings(
    val mode: String,
    val temperatureEnabled: Boolean,
    val temperature: Double,
    val topPEnabled: Boolean,
    val topP: Double
)

data class ApiSamplingCapabilities(
    val supportsTemperature: Boolean,
    val supportsTopP: Boolean,
    val allowsCombinedParameters: Boolean
) {
    val supportsCustomization: Boolean
        get() = supportsTemperature || supportsTopP
}

data class PlayerProfileSettings(
    val name: String,
    val gender: String
)

/**
 * Persistent application settings backed by Jetpack DataStore Preferences.
 *
 * All settings are exposed as [Flow] for reactive reading and have
 * corresponding suspend setter functions for writing.
 *
 * Settings persist across app restarts and survive APK updates.
 */
@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val localGlossaryDao: LocalGlossaryDao
) : AnalyticsOutboxStore {
    companion object {
        val KEY_TRANSLATION_BACKEND = stringPreferencesKey("translation_backend")
        val KEY_API_KEY = stringPreferencesKey("api_key")
        val KEY_API_BASE_URL = stringPreferencesKey("api_base_url")
        val KEY_API_MODEL = stringPreferencesKey("api_model")
        val KEY_PLAYER_NAME = stringPreferencesKey("player_name")
        val KEY_PLAYER_GENDER = stringPreferencesKey("player_gender")
        val KEY_CACHE_ENABLED = booleanPreferencesKey("cache_enabled")
        val KEY_TRANSLATION_CONTEXT_ENABLED = booleanPreferencesKey("translation_context_enabled")
        val KEY_TRANSLATION_CONTEXT_SCENE_COUNT = intPreferencesKey("translation_context_scene_count")
        val KEY_SHOW_ORIGINAL_GAME_TEXT = booleanPreferencesKey("show_original_game_text")
        private val KEY_DIALOGUE_TEXT_SPEED = stringPreferencesKey("dialogue_text_speed")
        private val KEY_DIALOGUE_PUNCTUATION_PAUSE = intPreferencesKey("dialogue_punctuation_pause")
        val KEY_TRANSLATION_INCLUDE_RUBY = booleanPreferencesKey("translation_include_ruby")
        val KEY_AI_VOICE_ENABLED = booleanPreferencesKey("ai_voice_enabled")
        val KEY_AI_VOICE_LANGUAGE = stringPreferencesKey("ai_voice_language")
        val KEY_AI_VOICE_API_HINTS_ENABLED = booleanPreferencesKey("ai_voice_api_hints_enabled")
        val KEY_AI_VOICE_VOLUME_PERCENT = intPreferencesKey("ai_voice_volume_percent")
        val KEY_AI_VOICE_SPEED_PERCENT = intPreferencesKey("ai_voice_speed_percent")
        val KEY_AI_VOICE_NAMED_DIALOGUE_ENABLED = booleanPreferencesKey("ai_voice_named_dialogue_enabled")
        val KEY_AI_VOICE_NO_SPEAKER_DIALOGUE_ENABLED = booleanPreferencesKey("ai_voice_no_speaker_dialogue_enabled")
        val KEY_AI_VOICE_CHOICE_TEXT_ENABLED = booleanPreferencesKey("ai_voice_choice_text_enabled")
        val KEY_AZURE_SPEECH_KEY = stringPreferencesKey("azure_speech_key")
        val KEY_AZURE_SPEECH_REGION = stringPreferencesKey("azure_speech_region")
        val KEY_AZURE_SPEECH_ENDPOINT = stringPreferencesKey("azure_speech_endpoint")
        val KEY_LIVE_VOICE_TRANSLATION_ENABLED = booleanPreferencesKey("live_voice_translation_enabled")
        val KEY_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP = intPreferencesKey("live_voice_subtitle_font_size_sp")
        val KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_X = intPreferencesKey("live_voice_subtitle_portrait_x")
        val KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_Y = intPreferencesKey("live_voice_subtitle_portrait_y")
        val KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_X = intPreferencesKey("live_voice_subtitle_landscape_x")
        val KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_Y = intPreferencesKey("live_voice_subtitle_landscape_y")
        val KEY_DEBUG_LOGGING_ENABLED = booleanPreferencesKey("debug_logging_enabled")
        val KEY_STORY_CHAPTER_DB_ENABLED = booleanPreferencesKey("story_chapter_db_enabled")
        val KEY_STORY_CHAPTER_ID = stringPreferencesKey("story_chapter_id")
        val KEY_STORY_CHAPTER_VERSION = stringPreferencesKey("story_chapter_version")
        val KEY_STORY_CHAPTER_SHA256 = stringPreferencesKey("story_chapter_sha256")
        val KEY_STORY_CHAPTER_FUZZY_MATCH = booleanPreferencesKey("story_chapter_fuzzy_match")
        val KEY_STORY_CHAPTER_FAST_OCR = booleanPreferencesKey("story_chapter_fast_ocr")
        val KEY_STORY_CHAPTER_API_FALLBACK = booleanPreferencesKey("story_chapter_api_fallback")
        val KEY_FOREGROUND_TEST_OVERRIDE_ENABLED = booleanPreferencesKey("foreground_test_override_enabled")
        val KEY_OCR_ENGINE = stringPreferencesKey("ocr_engine")
        val KEY_TARGET_LANGUAGE = stringPreferencesKey("target_chinese_locale") // legacy key name kept for migration
        val KEY_GAME_SERVER = stringPreferencesKey("game_server")
        val KEY_APP_THEME_MODE = stringPreferencesKey("app_theme_mode")
        val KEY_DB_CONTENT_VERSION = stringPreferencesKey("db_content_version")
        val KEY_DB_SHA256 = stringPreferencesKey("db_sha256")
        val KEY_DB_LOCALE = stringPreferencesKey("db_locale")
        val KEY_DB_LAST_CHECK_AT = longPreferencesKey("db_last_check_at")
        val KEY_DB_LAST_FAILED_CHECK_AT = longPreferencesKey("db_last_failed_check_at")
        val KEY_DB_LAST_UPDATE_AT = longPreferencesKey("db_last_update_at")
        val KEY_VOICE_DATA_CONTENT_VERSION = stringPreferencesKey("voice_data_content_version")
        val KEY_VOICE_DATA_PACKAGE_SHA256 = stringPreferencesKey("voice_data_package_sha256")
        val KEY_VOICE_DATA_PROFILE_SHA256 = stringPreferencesKey("voice_data_profile_sha256")
        val KEY_VOICE_DATA_NAME_MAP_SHA256 = stringPreferencesKey("voice_data_name_map_sha256")
        val KEY_VOICE_DATA_LOCALE = stringPreferencesKey("voice_data_locale")
        val KEY_VOICE_DATA_LAST_CHECK_AT = longPreferencesKey("voice_data_last_check_at")
        val KEY_VOICE_DATA_LAST_FAILED_CHECK_AT = longPreferencesKey("voice_data_last_failed_check_at")
        val KEY_VOICE_DATA_LAST_UPDATE_AT = longPreferencesKey("voice_data_last_update_at")
        val KEY_APP_VERSION_LAST_CHECK_AT = longPreferencesKey("app_version_last_check_at")
        val KEY_APP_VERSION_LAST_FAILED_CHECK_AT = longPreferencesKey("app_version_last_failed_check_at")
        val KEY_IGNORED_APP_UPDATE_VERSION_CODE = longPreferencesKey("ignored_app_update_version_code")
        val KEY_FLOATING_BUTTON_X = intPreferencesKey("floating_button_x")
        val KEY_FLOATING_BUTTON_Y = intPreferencesKey("floating_button_y")
        val KEY_FLOATING_BUTTON_PORTRAIT_X = intPreferencesKey("floating_button_portrait_x")
        val KEY_FLOATING_BUTTON_PORTRAIT_Y = intPreferencesKey("floating_button_portrait_y")
        val KEY_FLOATING_BUTTON_LANDSCAPE_X = intPreferencesKey("floating_button_landscape_x")
        val KEY_FLOATING_BUTTON_LANDSCAPE_Y = intPreferencesKey("floating_button_landscape_y")
        val KEY_FLOATING_BUTTON_SIZE_DP = intPreferencesKey("floating_button_size_dp")
        val KEY_LAST_TRANSLATION_MODE = stringPreferencesKey("last_translation_mode")
        val KEY_ANALYTICS_INSTALL_ID = stringPreferencesKey("analytics_install_id")
        val KEY_ANALYTICS_V2_OUTBOX = stringPreferencesKey("analytics_v2_outbox")
        val KEY_QWEN_SITE = stringPreferencesKey("qwen_site")

        const val DEFAULT_FLOATING_BUTTON_X = 8
        const val DEFAULT_FLOATING_BUTTON_Y = 300
        const val MIN_FLOATING_BUTTON_SIZE_DP = 38
        const val DEFAULT_FLOATING_BUTTON_SIZE_DP = 54
        const val MAX_FLOATING_BUTTON_SIZE_DP = 72
        const val DEFAULT_TRANSLATION_MODE = "MANUAL"
        const val DEFAULT_FOREGROUND_TEST_OVERRIDE_ENABLED = true
        const val DEFAULT_TRANSLATION_CONTEXT_ENABLED = true
        /** Ruby readings are removed before translation unless the user opts in. */
        const val DEFAULT_TRANSLATION_INCLUDE_RUBY = true

        const val MIN_TRANSLATION_CONTEXT_SCENE_COUNT = 1

        const val DEFAULT_TRANSLATION_CONTEXT_SCENE_COUNT = 2
        const val MAX_TRANSLATION_CONTEXT_SCENE_COUNT = 5
        // Kept only so previously stored values can fall back cleanly to the new male default.
        const val PLAYER_GENDER_UNSPECIFIED = "unspecified"
        const val PLAYER_GENDER_MALE = "male"
        const val PLAYER_GENDER_FEMALE = "female"
        const val DEFAULT_PLAYER_GENDER = PLAYER_GENDER_MALE
        const val AZURE_SPEECH_REGION_GLOBAL_SOUTHEAST_ASIA = "southeastasia"
        const val AZURE_SPEECH_REGION_CHINA_NORTH3 = "chinanorth3"
        const val DEFAULT_AZURE_SPEECH_REGION = AZURE_SPEECH_REGION_GLOBAL_SOUTHEAST_ASIA
        const val MIN_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP = 14
        const val DEFAULT_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP = 20
        const val MAX_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP = 32
        const val AI_VOICE_LANGUAGE_CN_TRANSLATION = "cn_translation"
        const val AI_VOICE_LANGUAGE_EN_TRANSLATION = "en_translation"
        const val DEFAULT_AI_VOICE_LANGUAGE = AI_VOICE_LANGUAGE_CN_TRANSLATION
        const val DEFAULT_AI_VOICE_API_HINTS_ENABLED = false
        const val MIN_AI_VOICE_VOLUME_PERCENT = 0
        const val DEFAULT_AI_VOICE_VOLUME_PERCENT = 100
        const val MAX_AI_VOICE_VOLUME_PERCENT = 100
        const val MIN_AI_VOICE_SPEED_PERCENT = 50
        const val DEFAULT_AI_VOICE_SPEED_PERCENT = 100
        const val MAX_AI_VOICE_SPEED_PERCENT = 200
        const val AI_VOICE_SPEED_STEP_PERCENT = 5
        const val DEFAULT_AI_VOICE_NAMED_DIALOGUE_ENABLED = true
        const val DEFAULT_AI_VOICE_NO_SPEAKER_DIALOGUE_ENABLED = false
        const val DEFAULT_AI_VOICE_CHOICE_TEXT_ENABLED = false
        const val AI_VOICE_MASTER_MALE = "male"
        const val AI_VOICE_MASTER_FEMALE = "female"
        const val DEFAULT_AI_VOICE_MASTER_VOICE = AI_VOICE_MASTER_MALE
        const val OCR_ENGINE_MLKIT = "mlkit"
        const val OCR_ENGINE_MLKIT_CHINESE = "mlkit_chinese"
        const val OCR_ENGINE_PADDLE = "paddle"
        const val DEFAULT_OCR_ENGINE = OCR_ENGINE_PADDLE

        /** DeepSeek Chat API (default). */
        const val BACKEND_DEEPSEEK = "deepseek"
        /** Zhipu BigModel GLM OpenAI-compatible API. */
        const val BACKEND_ZHIPU = "zhipu"
        /** Alibaba Cloud Bailian / Model Studio Qwen OpenAI-compatible API. */
        const val BACKEND_QWEN = "qwen"
        /** Anthropic Claude Messages API. */
        const val BACKEND_CLAUDE = "claude"
        /** OpenAI GPT Chat Completions API. */
        const val BACKEND_GPT = "gpt"
        /** Google Gemini OpenAI-compatible API. */
        const val BACKEND_GEMINI = "gemini"
        /** Custom OpenAI-compatible Chat Completions API. */
        const val BACKEND_CUSTOM_OPENAI = "custom_openai"

        const val DEFAULT_DEEPSEEK_BASE_URL = "https://api.deepseek.com/v1/chat/completions"
        const val DEFAULT_ZHIPU_BASE_URL = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
        const val QWEN_SITE_CHINA = "china"
        const val QWEN_SITE_INTERNATIONAL = "international"
        const val DEFAULT_QWEN_SITE = QWEN_SITE_CHINA

        const val DEFAULT_QWEN_CHINA_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions"
        const val DEFAULT_QWEN_INTERNATIONAL_BASE_URL = "https://dashscope-intl.aliyuncs.com/compatible-mode/v1/chat/completions"
        const val DEFAULT_QWEN_BASE_URL = DEFAULT_QWEN_CHINA_BASE_URL
        const val DEFAULT_OPENAI_BASE_URL = "https://api.openai.com/v1/chat/completions"
        const val DEFAULT_GEMINI_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
        const val DEFAULT_CLAUDE_BASE_URL = "https://api.anthropic.com/v1/messages"
        const val DEFAULT_CUSTOM_BASE_URL = ""

        const val DEFAULT_DEEPSEEK_MODEL = "deepseek-flash"
        const val DEFAULT_ZHIPU_MODEL = "glm-4.5-air"
        const val DEFAULT_QWEN_MODEL = "qwen-flash"
        const val DEFAULT_OPENAI_MODEL = "gpt-6-luna"
        const val DEFAULT_GEMINI_MODEL = "gemini-3.1-flash-lite"
        const val DEFAULT_CLAUDE_MODEL = "claude-sonnet-4-6"
        const val DEFAULT_CUSTOM_MODEL = ""
        const val API_SAMPLING_MODE_AUTO = "auto"
        const val API_SAMPLING_MODE_PROVIDER_DEFAULT = "provider_default"
        const val API_SAMPLING_MODE_CUSTOM = "custom"
        private const val LEGACY_API_SAMPLING_MODE_TEMPERATURE = "temperature"
        private const val LEGACY_API_SAMPLING_MODE_TOP_P = "top_p"
        const val MIN_API_TEMPERATURE = 0.0
        const val MAX_API_TEMPERATURE = 1.0
        const val MIN_API_TOP_P = 0.01
        const val MAX_API_TOP_P = 1.0
        const val DEFAULT_DEEPSEEK_TEMPERATURE = 1.0
        const val TARGET_LANGUAGE_SIMPLIFIED = "zh-Hans"
        const val TARGET_LANGUAGE_TRADITIONAL = "zh-Hant"
        const val TARGET_LANGUAGE_ENGLISH = "en"
        const val GAME_SERVER_JP = "jp"
        const val GAME_SERVER_CN = "cn"
        const val GAME_SERVER_TW = "tw"
        const val GAME_SERVER_EN = "en"
        const val DEFAULT_GAME_SERVER = GAME_SERVER_JP

        private val SUPPORTED_BACKENDS = setOf(
            BACKEND_DEEPSEEK,
            BACKEND_ZHIPU,
            BACKEND_QWEN,
            BACKEND_CLAUDE,
            BACKEND_GPT,
            BACKEND_GEMINI,
            BACKEND_CUSTOM_OPENAI
        )
        private val SUPPORTED_TRANSLATION_MODES = setOf("MANUAL", "SEMI_AUTO", "AUTO")
        private val SUPPORTED_OCR_ENGINES = setOf(OCR_ENGINE_MLKIT, OCR_ENGINE_PADDLE)
        private val SUPPORTED_GAME_SERVERS =
            setOf(GAME_SERVER_JP, GAME_SERVER_CN, GAME_SERVER_TW, GAME_SERVER_EN)
        private val SUPPORTED_PLAYER_GENDERS = setOf(
            PLAYER_GENDER_MALE,
            PLAYER_GENDER_FEMALE
        )
        private val SUPPORTED_AZURE_SPEECH_REGIONS = setOf(
            AZURE_SPEECH_REGION_GLOBAL_SOUTHEAST_ASIA,
            AZURE_SPEECH_REGION_CHINA_NORTH3
        )
        fun normalizeBackend(backend: String): String =
            backend.takeIf { it in SUPPORTED_BACKENDS } ?: BACKEND_DEEPSEEK

        fun normalizeTranslationMode(mode: String): String =
            mode.takeIf { it in SUPPORTED_TRANSLATION_MODES } ?: DEFAULT_TRANSLATION_MODE

        fun normalizePlayerGender(gender: String): String =
            gender.takeIf { it in SUPPORTED_PLAYER_GENDERS } ?: DEFAULT_PLAYER_GENDER

        fun normalizeOcrEngine(engine: String): String =
            when (engine) {
                OCR_ENGINE_MLKIT_CHINESE -> OCR_ENGINE_MLKIT
                in SUPPORTED_OCR_ENGINES -> engine
                else -> DEFAULT_OCR_ENGINE
            }

        fun normalizeAiVoiceVolumePercent(volumePercent: Int): Int =
            volumePercent.coerceIn(MIN_AI_VOICE_VOLUME_PERCENT, MAX_AI_VOICE_VOLUME_PERCENT)

        fun normalizeAiVoiceSpeedPercent(speedPercent: Int): Int {
            val clamped = speedPercent.coerceIn(
                MIN_AI_VOICE_SPEED_PERCENT,
                MAX_AI_VOICE_SPEED_PERCENT
            )
            val offset = clamped - MIN_AI_VOICE_SPEED_PERCENT
            val snappedOffset = (
                (offset + AI_VOICE_SPEED_STEP_PERCENT / 2) /
                    AI_VOICE_SPEED_STEP_PERCENT
                ) * AI_VOICE_SPEED_STEP_PERCENT
            return (MIN_AI_VOICE_SPEED_PERCENT + snappedOffset)
                .coerceAtMost(MAX_AI_VOICE_SPEED_PERCENT)
        }

        fun normalizeAiVoiceMasterVoice(masterVoice: String): String =
            masterVoice.takeIf {
                it == AI_VOICE_MASTER_MALE || it == AI_VOICE_MASTER_FEMALE
            } ?: DEFAULT_AI_VOICE_MASTER_VOICE

        fun aiVoiceMasterVoiceForPlayerGender(playerGender: String): String =
            when (normalizePlayerGender(playerGender)) {
                PLAYER_GENDER_FEMALE -> AI_VOICE_MASTER_FEMALE
                else -> AI_VOICE_MASTER_MALE
            }

        fun ocrEngineDisplayName(engine: String): String = when (normalizeOcrEngine(engine)) {
            OCR_ENGINE_PADDLE -> "PaddleOCR PP-OCRv6"
            else -> "ML Kit OCR"
        }

        fun normalizeFloatingButtonSizeDp(sizeDp: Int): Int =
            sizeDp.coerceIn(MIN_FLOATING_BUTTON_SIZE_DP, MAX_FLOATING_BUTTON_SIZE_DP)

        fun normalizeTranslationContextSceneCount(sceneCount: Int): Int =
            sceneCount.coerceIn(
                MIN_TRANSLATION_CONTEXT_SCENE_COUNT,
                MAX_TRANSLATION_CONTEXT_SCENE_COUNT
            )

        fun normalizeLiveVoiceSubtitleFontSizeSp(fontSizeSp: Int): Int =
            fontSizeSp.coerceIn(
                MIN_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP,
                MAX_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP
            )

        /**
         * Whether a read-aloud text exists for [targetLanguage].
         *
         * Chinese read text covers the 简中/繁中 subtitles; English read text covers English
         * subtitles. Japanese original read text is not offered.
         */
        fun readTextAvailableFor(targetLanguage: String): Boolean =
            when (normalizeTargetLanguage(targetLanguage)) {
                TARGET_LANGUAGE_SIMPLIFIED,
                TARGET_LANGUAGE_TRADITIONAL,
                TARGET_LANGUAGE_ENGLISH -> true
                else -> false
            }

        /**
         * The read text a target language requires: Chinese subtitles read the Chinese
         * translation, English subtitles read the English translation.
         */
        fun readTextLanguageFor(targetLanguage: String): String =
            when (normalizeTargetLanguage(targetLanguage)) {
                TARGET_LANGUAGE_ENGLISH -> AI_VOICE_LANGUAGE_EN_TRANSLATION
                else -> AI_VOICE_LANGUAGE_CN_TRANSLATION
            }

        fun normalizeAiVoiceLanguage(language: String?): String =
            when (language) {
                AI_VOICE_LANGUAGE_EN_TRANSLATION -> AI_VOICE_LANGUAGE_EN_TRANSLATION
                else -> AI_VOICE_LANGUAGE_CN_TRANSLATION
            }

        fun isReadTextCompatible(targetLanguage: String, aiVoiceLanguage: String?): Boolean =
            normalizeAiVoiceLanguage(aiVoiceLanguage) == readTextLanguageFor(targetLanguage)

        /** Keeps the remembered read text when it matches the target, otherwise uses the required one. */
        fun resolveReadTextLanguage(targetLanguage: String, aiVoiceLanguage: String?): String {
            val required = readTextLanguageFor(targetLanguage)
            return normalizeAiVoiceLanguage(aiVoiceLanguage).takeIf { it == required } ?: required
        }

    fun normalizeTargetLanguage(locale: String): String = when {
            locale == TARGET_LANGUAGE_TRADITIONAL || locale.startsWith("zh-Hant") -> TARGET_LANGUAGE_TRADITIONAL
            locale.startsWith("en", ignoreCase = true) -> TARGET_LANGUAGE_ENGLISH
            else -> TARGET_LANGUAGE_SIMPLIFIED
        }

        fun normalizeGameServer(server: String): String =
            server.takeIf { it in SUPPORTED_GAME_SERVERS } ?: DEFAULT_GAME_SERVER

        fun gameServerDisplayName(server: String): String = when (normalizeGameServer(server)) {
            GAME_SERVER_CN -> "简中服"
            GAME_SERVER_TW -> "繁中服"
            GAME_SERVER_EN -> "美服"
            else -> "日服"
        }

        fun normalizeAzureSpeechRegion(region: String): String =
            region.trim().lowercase()
                .takeIf { it in SUPPORTED_AZURE_SPEECH_REGIONS }
                ?: DEFAULT_AZURE_SPEECH_REGION

        fun normalizeQwenSite(site: String): String = when (site) {
            QWEN_SITE_INTERNATIONAL -> QWEN_SITE_INTERNATIONAL
            else -> QWEN_SITE_CHINA
        }

        fun defaultQwenBaseUrl(site: String): String = when (normalizeQwenSite(site)) {
            QWEN_SITE_INTERNATIONAL -> DEFAULT_QWEN_INTERNATIONAL_BASE_URL
            else -> DEFAULT_QWEN_CHINA_BASE_URL
        }

        fun inferQwenSiteFromBaseUrl(baseUrl: String): String? {
            val normalized = baseUrl.trim().lowercase()
            return when {
                "dashscope-intl.aliyuncs.com" in normalized -> QWEN_SITE_INTERNATIONAL
                "ap-southeast-1.maas.aliyuncs.com" in normalized -> QWEN_SITE_INTERNATIONAL
                "dashscope.aliyuncs.com" in normalized -> QWEN_SITE_CHINA
                "cn-beijing.maas.aliyuncs.com" in normalized -> QWEN_SITE_CHINA
                "cn-hongkong.maas.aliyuncs.com" in normalized -> QWEN_SITE_INTERNATIONAL
                else -> null
            }
        }

        fun defaultApiBaseUrl(backend: String): String = when (normalizeBackend(backend)) {
            BACKEND_ZHIPU -> DEFAULT_ZHIPU_BASE_URL
            BACKEND_QWEN -> DEFAULT_QWEN_BASE_URL
            BACKEND_CLAUDE -> DEFAULT_CLAUDE_BASE_URL
            BACKEND_GPT -> DEFAULT_OPENAI_BASE_URL
            BACKEND_GEMINI -> DEFAULT_GEMINI_BASE_URL
            BACKEND_CUSTOM_OPENAI -> DEFAULT_CUSTOM_BASE_URL
            else -> DEFAULT_DEEPSEEK_BASE_URL
        }

        fun defaultApiModel(backend: String): String = when (normalizeBackend(backend)) {
            BACKEND_ZHIPU -> DEFAULT_ZHIPU_MODEL
            BACKEND_QWEN -> DEFAULT_QWEN_MODEL
            BACKEND_CLAUDE -> DEFAULT_CLAUDE_MODEL
            BACKEND_GPT -> DEFAULT_OPENAI_MODEL
            BACKEND_GEMINI -> DEFAULT_GEMINI_MODEL
            BACKEND_CUSTOM_OPENAI -> DEFAULT_CUSTOM_MODEL
            else -> DEFAULT_DEEPSEEK_MODEL
        }

        fun defaultApiSamplingSettings(backend: String): ApiSamplingSettings {
            val normalizedBackend = normalizeBackend(backend)
            val temperature = when (normalizedBackend) {
                BACKEND_DEEPSEEK -> DEFAULT_DEEPSEEK_TEMPERATURE
                BACKEND_ZHIPU -> 0.2
                BACKEND_CUSTOM_OPENAI -> 0.2
                else -> 0.3
            }
            val topP = when (normalizedBackend) {
                BACKEND_ZHIPU -> 0.95
                BACKEND_QWEN -> 0.8
                else -> 0.9
            }
            return ApiSamplingSettings(
                mode = API_SAMPLING_MODE_AUTO,
                temperatureEnabled = false,
                temperature = temperature,
                topPEnabled = false,
                topP = topP
            )
        }

        fun normalizeApiSamplingMode(mode: String): String = when (mode) {
            API_SAMPLING_MODE_PROVIDER_DEFAULT -> mode
            API_SAMPLING_MODE_CUSTOM,
            LEGACY_API_SAMPLING_MODE_TEMPERATURE,
            LEGACY_API_SAMPLING_MODE_TOP_P -> API_SAMPLING_MODE_CUSTOM
            else -> API_SAMPLING_MODE_AUTO
        }

        fun apiSamplingCapabilities(
            backend: String,
            apiModel: String,
            format: TranslationApiFormat = TranslationRequestOptions.recommended(normalizeBackend(backend)).format
        ): ApiSamplingCapabilities {
            if (format == TranslationApiFormat.ANTHROPIC_MESSAGES) {
                return ApiSamplingCapabilities(false, false, false)
            }
            return when (normalizeBackend(backend)) {
                BACKEND_GEMINI -> ApiSamplingCapabilities(
                    supportsTemperature = false,
                    supportsTopP = false,
                    allowsCombinedParameters = false
                )
                BACKEND_GPT -> {
                    val normalizedModel = apiModel.trim().lowercase()
                    val supportsSampling = normalizedModel.startsWith("gpt-4") ||
                        normalizedModel.startsWith("gpt-3.5") ||
                        normalizedModel.startsWith("chatgpt-4o")
                    ApiSamplingCapabilities(
                        supportsTemperature = supportsSampling,
                        supportsTopP = supportsSampling,
                        allowsCombinedParameters = false
                    )
                }
                BACKEND_CUSTOM_OPENAI -> ApiSamplingCapabilities(
                    supportsTemperature = true,
                    supportsTopP = true,
                    allowsCombinedParameters = true
                )
                else -> ApiSamplingCapabilities(
                    supportsTemperature = true,
                    supportsTopP = true,
                    allowsCombinedParameters = false
                )
            }
        }

        fun supportsApiSamplingCustomization(backend: String, apiModel: String): Boolean =
            apiSamplingCapabilities(backend, apiModel).supportsCustomization

        fun normalizeApiSamplingSettings(
            backend: String,
            apiModel: String,
            settings: ApiSamplingSettings,
            format: TranslationApiFormat = TranslationRequestOptions.recommended(normalizeBackend(backend)).format
        ): ApiSamplingSettings {
            val defaults = defaultApiSamplingSettings(backend)
            val capabilities = apiSamplingCapabilities(backend, apiModel, format)
            val normalizedMode = normalizeApiSamplingMode(settings.mode).let { mode ->
                if (mode == API_SAMPLING_MODE_PROVIDER_DEFAULT || capabilities.supportsCustomization) mode
                else API_SAMPLING_MODE_AUTO
            }
            val temperatureEnabled =
                normalizedMode == API_SAMPLING_MODE_CUSTOM &&
                    capabilities.supportsTemperature &&
                    settings.temperatureEnabled
            var topPEnabled =
                normalizedMode == API_SAMPLING_MODE_CUSTOM &&
                    capabilities.supportsTopP &&
                    settings.topPEnabled
            if (!capabilities.allowsCombinedParameters && temperatureEnabled && topPEnabled) {
                topPEnabled = false
            }
            return ApiSamplingSettings(
                mode = normalizedMode,
                temperatureEnabled = temperatureEnabled,
                temperature = settings.temperature
                    .takeIf { it.isFinite() && it in MIN_API_TEMPERATURE..MAX_API_TEMPERATURE }
                    ?: defaults.temperature,
                topPEnabled = topPEnabled,
                topP = settings.topP
                    .takeIf { it.isFinite() && it in MIN_API_TOP_P..MAX_API_TOP_P }
                    ?: defaults.topP
            )
        }

        fun backendDisplayName(backend: String): String = when (normalizeBackend(backend)) {
            BACKEND_DEEPSEEK -> "DeepSeek"
            BACKEND_ZHIPU -> "智谱 GLM"
            BACKEND_QWEN -> "阿里云百炼 Qwen"
            BACKEND_CLAUDE -> "Anthropic Claude"
            BACKEND_GPT -> "OpenAI GPT"
            BACKEND_GEMINI -> "Google Gemini"
            BACKEND_CUSTOM_OPENAI -> "自定义 / 本地 AI"
            else -> "DeepSeek"
        }

        fun requiresApiKey(backend: String): Boolean = normalizeBackend(backend).isNotBlank()

        fun apiKeyPreferenceKey(backend: String) =
            stringPreferencesKey("api_key_${normalizeBackend(backend)}")

        fun apiBaseUrlPreferenceKey(backend: String) =
            stringPreferencesKey("api_base_url_${normalizeBackend(backend)}")

        fun apiModelPreferenceKey(backend: String) =
            stringPreferencesKey("api_model_${normalizeBackend(backend)}")

        fun apiSamplingModePreferenceKey(backend: String) =
            stringPreferencesKey("api_sampling_mode_${normalizeBackend(backend)}")

        fun apiTemperaturePreferenceKey(backend: String) =
            stringPreferencesKey("api_temperature_${normalizeBackend(backend)}")

        fun apiTemperatureEnabledPreferenceKey(backend: String) =
            booleanPreferencesKey("api_temperature_enabled_${normalizeBackend(backend)}")

        fun apiTopPPreferenceKey(backend: String) =
            stringPreferencesKey("api_top_p_${normalizeBackend(backend)}")

        fun apiTopPEnabledPreferenceKey(backend: String) =
            booleanPreferencesKey("api_top_p_enabled_${normalizeBackend(backend)}")

    }

    private val tag = "Settings"

    /** Which LLM backend to use for translation. Default: [BACKEND_DEEPSEEK]. */
    val translationBackend: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeBackend(prefs[KEY_TRANSLATION_BACKEND] ?: BACKEND_DEEPSEEK)
    }

    val apiProfile: Flow<TranslationApiProfile> = context.dataStore.data.map { readApiProfile(it) }
    val apiModel: Flow<String> = apiProfile.map { it.model }.distinctUntilChanged()

    /**
     * Whether the active backend can translate without the user fixing settings first.
     *
     * The Story Library API fallback switch is only offered (and only acts) when this is
     * true: a backend that needs a key and has none would fail on every story frame.
     */
    val translationApiReady: Flow<Boolean> = apiProfile
        .map { profile -> !requiresApiKey(profile.backend) || profile.apiKey.isNotBlank() }
        .distinctUntilChanged()
    suspend fun getApiProfile(backend: String): TranslationApiProfile =
        readApiProfile(context.dataStore.data.first(), backend)

    internal fun readApiProfile(
        prefs: Preferences,
        backend: String = prefs[KEY_TRANSLATION_BACKEND] ?: BACKEND_DEEPSEEK
    ): TranslationApiProfile {
        val normalized = normalizeBackend(backend)
        val isSelected = normalized == normalizeBackend(prefs[KEY_TRANSLATION_BACKEND] ?: BACKEND_DEEPSEEK)
        val site = resolveQwenSite(prefs)
        val storedOptions = prefs[apiRequestOptionsKey(normalized)]
        val recommended = recommendedApiProfile(normalized, site)
        val options = storedOptions?.let { apiRequestOptionsJson.decodeFromString<TranslationRequestOptions>(it) }
            ?: recommended.requestOptions
        val savedEndpoint = prefs[apiBaseUrlPreferenceKey(normalized)]
            ?: prefs[KEY_API_BASE_URL]?.takeIf { isSelected }
        // Before editable profiles, cloud URLs in preferences were ignored by the runtime.
        val endpoint = if (storedOptions != null || normalized == BACKEND_CUSTOM_OPENAI) {
            savedEndpoint?.ifBlank { recommended.endpoint } ?: recommended.endpoint
        } else {
            recommended.endpoint
        }
        val model = (prefs[apiModelPreferenceKey(normalized)]
            ?: prefs[KEY_API_MODEL]?.takeIf { isSelected })
            ?.ifBlank { recommended.model } ?: recommended.model
        val mode = prefs[apiSamplingModePreferenceKey(normalized)] ?: recommended.sampling.mode
        val profile = recommended.copy(
            endpoint = endpoint,
            model = model,
            apiKey = prefs[apiKeyPreferenceKey(normalized)].orEmpty(),
            sampling = ApiSamplingSettings(
                mode = mode,
                temperatureEnabled = prefs[apiTemperatureEnabledPreferenceKey(normalized)]
                    ?: (mode == LEGACY_API_SAMPLING_MODE_TEMPERATURE),
                temperature = prefs[apiTemperaturePreferenceKey(normalized)]?.toDoubleOrNull()
                    ?: recommended.sampling.temperature,
                topPEnabled = prefs[apiTopPEnabledPreferenceKey(normalized)]
                    ?: (mode == LEGACY_API_SAMPLING_MODE_TOP_P),
                topP = prefs[apiTopPPreferenceKey(normalized)]?.toDoubleOrNull()
                    ?: recommended.sampling.topP
            ),
            requestOptions = options
        )
        val requestMode = prefs[apiRequestModeKey(normalized)]
        return profile.copy(requestMode = when (requestMode) {
            TranslationRequestMode.AUTO.name -> TranslationRequestMode.AUTO
            TranslationRequestMode.MANUAL.name -> TranslationRequestMode.MANUAL
            else -> if (
                (normalized == BACKEND_CUSTOM_OPENAI || profile.usesProviderEndpoint()) &&
                options == recommended.requestOptions && mode == API_SAMPLING_MODE_AUTO &&
                !profile.sampling.temperatureEnabled && !profile.sampling.topPEnabled
            ) {
                TranslationRequestMode.AUTO
            } else {
                TranslationRequestMode.MANUAL
            }
        })
    }

    private val apiRequestOptionsJson = Json { encodeDefaults = true }

    private fun apiRequestOptionsKey(backend: String) = stringPreferencesKey("api_request_options_$backend")
    private fun apiRequestModeKey(backend: String) = stringPreferencesKey("api_request_mode_$backend")

    fun recommendedApiProfile(backend: String, qwenSite: String = DEFAULT_QWEN_SITE): TranslationApiProfile {
        val normalized = normalizeBackend(backend)
        return TranslationApiProfile(
            backend = normalized,
            endpoint = TranslationApiProfile.recommendedEndpoint(normalized, qwenSite),
            model = defaultApiModel(normalized),
            apiKey = "",
            qwenSite = normalizeQwenSite(qwenSite),
            sampling = defaultApiSamplingSettings(normalized),
            requestOptions = TranslationRequestOptions.recommended(normalized),
            requestMode = TranslationRequestMode.AUTO
        )
    }

    /** The player's local FGO Master profile for dialogue personalization. */
    val playerProfile: Flow<PlayerProfileSettings> = context.dataStore.data.map { prefs ->
        PlayerProfileSettings(
            name = prefs[KEY_PLAYER_NAME] ?: "",
            gender = normalizePlayerGender(
                prefs[KEY_PLAYER_GENDER] ?: DEFAULT_PLAYER_GENDER
            )
        )
    }

    val playerName: Flow<String> = playerProfile.map { profile -> profile.name }

    val playerGender: Flow<String> = playerProfile.map { profile -> profile.gender }

    /** Whether translation caching is enabled. */
    val cacheEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_CACHE_ENABLED] ?: true
    }

    /** Whether recent trusted JP+CN scene pairs are sent as dialogue translation context. */
    val translationContextEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_TRANSLATION_CONTEXT_ENABLED] ?: DEFAULT_TRANSLATION_CONTEXT_ENABLED
    }

    /** Number of recent trusted JP+CN scene pairs included in translation prompts. */
    val translationContextSceneCount: Flow<Int> = context.dataStore.data.map { prefs ->
        normalizeTranslationContextSceneCount(
            prefs[KEY_TRANSLATION_CONTEXT_SCENE_COUNT]
                ?: DEFAULT_TRANSLATION_CONTEXT_SCENE_COUNT
        )
    }

    /** Whether the dialogue overlay also renders the original game text below translation. */
    val showOriginalGameText: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_SHOW_ORIGINAL_GAME_TEXT] ?: false
    }

    /** Visual playback only; independent of OCR, prompt context and translation caching. */
    val dialoguePlaybackSettings: Flow<DialoguePlaybackSettings> = context.dataStore.data.map { prefs ->
        DialoguePlaybackSettings(
            DialogueTextSpeed.fromStored(prefs[KEY_DIALOGUE_TEXT_SPEED]),
            (prefs[KEY_DIALOGUE_PUNCTUATION_PAUSE] ?: 0).coerceIn(0, 3)
        )
    }

    /**
     * Whether detected 〈…〉 ruby annotations are included in translation requests. Included by
     * default; an explicitly saved preference is preserved. OCR detection is always unchanged.
     */
    val translationIncludeRuby: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_TRANSLATION_INCLUDE_RUBY] ?: DEFAULT_TRANSLATION_INCLUDE_RUBY
    }

    /** Default-on external-app override; the hidden ten-tap toggle preserves an explicit choice. */
    val foregroundTestOverrideEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_FOREGROUND_TEST_OVERRIDE_ENABLED] ?: DEFAULT_FOREGROUND_TEST_OVERRIDE_ENABLED
    }

    suspend fun setForegroundTestOverrideEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_FOREGROUND_TEST_OVERRIDE_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: foreground_test_override=$enabled")
    }

    /** Whether story dialogue should be read aloud with character voice-style profiles. */
    val aiVoiceEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_VOICE_ENABLED] ?: false
    }

    /** Remembered read-text preference. It is applied only when it matches the target language. */
    val aiVoiceLanguage: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeAiVoiceLanguage(prefs[KEY_AI_VOICE_LANGUAGE])
    }

    /** Enables sentence-based voice expression, API hints and new temporary voice profiles. */
    val aiVoiceApiHintsEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_VOICE_API_HINTS_ENABLED] ?: DEFAULT_AI_VOICE_API_HINTS_ENABLED
    }

    /** Local playback volume for AI voice audio. */
    val aiVoiceVolumePercent: Flow<Int> = context.dataStore.data.map { prefs ->
        normalizeAiVoiceVolumePercent(
            prefs[KEY_AI_VOICE_VOLUME_PERCENT] ?: DEFAULT_AI_VOICE_VOLUME_PERCENT
        )
    }

    /** Base speaking speed preference for AI voice audio. Character and emotion tuning apply on top. */
    val aiVoiceSpeedPercent: Flow<Int> = context.dataStore.data.map { prefs ->
        normalizeAiVoiceSpeedPercent(
            prefs[KEY_AI_VOICE_SPEED_PERCENT] ?: DEFAULT_AI_VOICE_SPEED_PERCENT
        )
    }

    /** Whether dialogue with a visible speaker name box should be read aloud. */
    val aiVoiceNamedDialogueEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_VOICE_NAMED_DIALOGUE_ENABLED] ?: DEFAULT_AI_VOICE_NAMED_DIALOGUE_ENABLED
    }

    /** Whether dialogue without a visible speaker name box should use the no_speaker profile. */
    val aiVoiceNoSpeakerDialogueEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_VOICE_NO_SPEAKER_DIALOGUE_ENABLED] ?: DEFAULT_AI_VOICE_NO_SPEAKER_DIALOGUE_ENABLED
    }

    /** Whether translated choice button text should be read aloud. */
    val aiVoiceChoiceTextEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_AI_VOICE_CHOICE_TEXT_ENABLED] ?: DEFAULT_AI_VOICE_CHOICE_TEXT_ENABLED
    }

    /** Master voice used for choice text, derived from the single saved Master gender setting. */
    val aiVoiceMasterVoice: Flow<String> = playerGender.map(::aiVoiceMasterVoiceForPlayerGender)

    /** Azure Speech resource key shared by opt-in voice reading and live voice translation. */
    val azureSpeechKey: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_AZURE_SPEECH_KEY] ?: ""
    }

    /** Azure Speech resource region, limited to the supported Global/China endpoints. */
    val azureSpeechRegion: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeAzureSpeechRegion(prefs[KEY_AZURE_SPEECH_REGION] ?: DEFAULT_AZURE_SPEECH_REGION)
    }

    /** Azure China resource root endpoint used by the Speech SDK sovereign-cloud connection. */
    val azureSpeechEndpoint: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_AZURE_SPEECH_ENDPOINT]?.trim().orEmpty()
    }

    /** Whether FGO playback audio should be streamed to Azure for live Chinese subtitles. */
    val liveVoiceTranslationEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_LIVE_VOICE_TRANSLATION_ENABLED] ?: false
    }

    /** Font size used by the draggable live-translation subtitle overlay. */
    val liveVoiceSubtitleFontSizeSp: Flow<Int> = context.dataStore.data.map { prefs ->
        normalizeLiveVoiceSubtitleFontSizeSp(
            prefs[KEY_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP]
                ?: DEFAULT_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP
        )
    }

    /** User-positioned subtitle coordinates, or null until the subtitle is dragged. */
    val liveVoiceSubtitlePortraitPosition: Flow<Pair<Int, Int>?> =
        liveVoiceSubtitlePosition(
            xKey = KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_X,
            yKey = KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_Y
        )

    /** User-positioned landscape subtitle coordinates, kept separate from portrait. */
    val liveVoiceSubtitleLandscapePosition: Flow<Pair<Int, Int>?> =
        liveVoiceSubtitlePosition(
            xKey = KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_X,
            yKey = KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_Y
        )

    /** Whether diagnostic Logcat output is enabled. Disabled by default for privacy. */
    val debugLoggingEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_DEBUG_LOGGING_ENABLED] ?: false
    }

    /** Local OCR engine used for screenshot text recognition. */
    val ocrEngine: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeOcrEngine(prefs[KEY_OCR_ENGINE] ?: DEFAULT_OCR_ENGINE)
    }

    suspend fun getOcrEngine(): String {
        return ocrEngine.first()
    }

    /** Target language for translated output. */
    val targetLanguage: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeTargetLanguage(prefs[KEY_TARGET_LANGUAGE] ?: TARGET_LANGUAGE_SIMPLIFIED)
    }

    /** UI-only preference; the runner and in-game overlays do not observe this flow. */
    val appThemeMode: Flow<AppThemeMode> = context.dataStore.data.map { prefs ->
        AppThemeMode.fromPreference(prefs[KEY_APP_THEME_MODE])
    }.distinctUntilChanged()

    /** FGO server source currently being read from the game screen. */
    val gameServer: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeGameServer(prefs[KEY_GAME_SERVER] ?: DEFAULT_GAME_SERVER)
    }

    /** Latest installed CDN terminology DB content version, blank before online DB install. */
    val dbContentVersion: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_DB_CONTENT_VERSION] ?: ""
    }

    /** SHA-256 of the installed terminology DB package, blank when unknown. */
    val dbSha256: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_DB_SHA256] ?: ""
    }

    /** Locale of the installed terminology DB package. */
    val dbLocale: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_DB_LOCALE] ?: "zh-Hans"
    }

    /** Last time an online terminology DB check was attempted, as epoch millis. */
    val dbLastCheckAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_DB_LAST_CHECK_AT] ?: 0L
    }

    /** Last time an online terminology DB check failed, as epoch millis. */
    val dbLastFailedCheckAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_DB_LAST_FAILED_CHECK_AT] ?: 0L
    }

    /** Last time an online terminology DB package was installed, as epoch millis. */
    val dbLastUpdateAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_DB_LAST_UPDATE_AT] ?: 0L
    }

    /** Latest installed CDN voice data content version, blank before online install. */
    val voiceDataContentVersion: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_CONTENT_VERSION] ?: ""
    }

    /** SHA-256 of the installed voice data ZIP package, blank when unknown. */
    val voiceDataPackageSha256: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_PACKAGE_SHA256] ?: ""
    }

    /** SHA-256 of the installed character voice profile TSV. */
    val voiceDataProfileSha256: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_PROFILE_SHA256] ?: ""
    }

    /** SHA-256 of the installed JP/CN name map TSV. */
    val voiceDataNameMapSha256: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_NAME_MAP_SHA256] ?: ""
    }

    /** Locale tag of the installed voice data package. */
    val voiceDataLocale: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_LOCALE] ?: "zh"
    }

    /** Last time an online voice data check was attempted, as epoch millis. */
    val voiceDataLastCheckAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_LAST_CHECK_AT] ?: 0L
    }

    /** Last time an online voice data check failed, as epoch millis. */
    val voiceDataLastFailedCheckAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_LAST_FAILED_CHECK_AT] ?: 0L
    }

    /** Last time an online voice data package was installed, as epoch millis. */
    val voiceDataLastUpdateAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_VOICE_DATA_LAST_UPDATE_AT] ?: 0L
    }

    /** Last time an app-version manifest check was attempted, as epoch millis. */
    val appVersionLastCheckAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_APP_VERSION_LAST_CHECK_AT] ?: 0L
    }

    /** Last time an app-version manifest check failed, as epoch millis. */
    val appVersionLastFailedCheckAt: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_APP_VERSION_LAST_FAILED_CHECK_AT] ?: 0L
    }

    /** Latest app update version code the user chose not to be reminded about automatically. */
    val ignoredAppUpdateVersionCode: Flow<Long> = context.dataStore.data.map { prefs ->
        prefs[KEY_IGNORED_APP_UPDATE_VERSION_CODE] ?: 0L
    }

    /** Last user-positioned floating button x coordinate. */
    val floatingButtonX: Flow<Int> = context.dataStore.data.map { prefs ->
        prefs[KEY_FLOATING_BUTTON_X] ?: DEFAULT_FLOATING_BUTTON_X
    }

    /** Last user-positioned floating button y coordinate. */
    val floatingButtonY: Flow<Int> = context.dataStore.data.map { prefs ->
        prefs[KEY_FLOATING_BUTTON_Y] ?: DEFAULT_FLOATING_BUTTON_Y
    }

    /** User-selected floating button diameter in dp. */
    val floatingButtonSizeDp: Flow<Int> = context.dataStore.data.map { prefs ->
        normalizeFloatingButtonSizeDp(prefs[KEY_FLOATING_BUTTON_SIZE_DP] ?: DEFAULT_FLOATING_BUTTON_SIZE_DP)
    }

    /** Last translation mode selected by the user from the floating menu. */
    val lastTranslationMode: Flow<String> = context.dataStore.data.map { prefs ->
        normalizeTranslationMode(prefs[KEY_LAST_TRANSLATION_MODE] ?: DEFAULT_TRANSLATION_MODE)
    }

    suspend fun getLastTranslationMode(): String {
        return lastTranslationMode.first()
    }

    suspend fun setLastTranslationMode(mode: String) {
        val normalizedMode = normalizeTranslationMode(mode)
        context.dataStore.edit { it[KEY_LAST_TRANSLATION_MODE] = normalizedMode }
        FgoLogger.debug(tag, "Setting updated: last_translation_mode=$normalizedMode")
    }

    override suspend fun readAnalyticsOutbox(): AnalyticsOutbox {
        val prefs = context.dataStore.data.first()
        val raw = prefs[KEY_ANALYTICS_V2_OUTBOX] ?: return updateAnalyticsOutbox { it }
        return AnalyticsProtocol.storageJson.decodeFromString<AnalyticsOutbox>(raw).also {
            check(it.installId == prefs[KEY_ANALYTICS_INSTALL_ID])
        }
    }

    override suspend fun updateAnalyticsOutbox(change: (AnalyticsOutbox) -> AnalyticsOutbox): AnalyticsOutbox {
        lateinit var updated: AnalyticsOutbox
        context.dataStore.edit { prefs ->
            val raw = prefs[KEY_ANALYTICS_V2_OUTBOX]
            val current = if (raw == null) {
                val installId = prefs[KEY_ANALYTICS_INSTALL_ID]?.takeIf { it.isNotBlank() }
                    ?: UUID.randomUUID().toString()
                AnalyticsOutbox(installId)
            } else {
                // Fail closed on damaged storage; never reset a revision while reusing an ID.
                AnalyticsProtocol.storageJson.decodeFromString<AnalyticsOutbox>(raw)
            }
            check(prefs[KEY_ANALYTICS_INSTALL_ID].isNullOrBlank() || prefs[KEY_ANALYTICS_INSTALL_ID] == current.installId)
            updated = change(current)
            check(updated.installId == current.installId)
            check((updated.state?.revision ?: -1) >= (current.state?.revision ?: -1))
            check(updated.state == current.state || (updated.state?.revision ?: -1) > (current.state?.revision ?: -1))
            prefs[KEY_ANALYTICS_INSTALL_ID] = updated.installId
            prefs[KEY_ANALYTICS_V2_OUTBOX] = AnalyticsProtocol.storageJson.encodeToString(updated)
        }
        return updated
    }

    suspend fun getIgnoredAppUpdateVersionCode(): Long {
        return ignoredAppUpdateVersionCode.first()
    }

    suspend fun setIgnoredAppUpdateVersionCode(versionCode: Long) {
        val safeVersionCode = versionCode.coerceAtLeast(0L)
        context.dataStore.edit { it[KEY_IGNORED_APP_UPDATE_VERSION_CODE] = safeVersionCode }
        FgoLogger.debug(tag, "Setting updated: ignored_app_update_version_code=$safeVersionCode")
    }

    suspend fun saveApiSettings(profile: TranslationApiProfile, confirmedOrigin: String? = null) {
        val effective = profile.resolved()
        val validated = if (profile.requestMode == TranslationRequestMode.AUTO) {
            effective.copy(requestOptions = profile.requestOptions, sampling = profile.sampling)
        } else {
            profile.validated()
        }
        val backend = validated.backend
        val sampling = validated.sampling
        context.dataStore.edit { prefs ->
            validated.requireCredentialConfirmation(readApiProfile(prefs, backend), confirmedOrigin)
            prefs[KEY_TRANSLATION_BACKEND] = backend
            prefs[apiKeyPreferenceKey(backend)] = validated.apiKey
            prefs[apiBaseUrlPreferenceKey(backend)] = validated.endpoint
            prefs[apiModelPreferenceKey(backend)] = validated.model
            prefs[KEY_API_BASE_URL] = validated.endpoint
            prefs[KEY_API_MODEL] = validated.model
            prefs[apiSamplingModePreferenceKey(backend)] = sampling.mode
            prefs[apiTemperatureEnabledPreferenceKey(backend)] = sampling.temperatureEnabled
            prefs[apiTemperaturePreferenceKey(backend)] = sampling.temperature.toString()
            prefs[apiTopPEnabledPreferenceKey(backend)] = sampling.topPEnabled
            prefs[apiTopPPreferenceKey(backend)] = sampling.topP.toString()
            prefs[apiRequestOptionsKey(backend)] = apiRequestOptionsJson.encodeToString(validated.requestOptions)
            prefs[apiRequestModeKey(backend)] = validated.requestMode.name
            if (backend == BACKEND_QWEN) prefs[KEY_QWEN_SITE] = validated.qwenSite
        }
        FgoLogger.debug(tag, "API settings updated: backend=$backend, model=${validated.model}")
    }

    suspend fun setPlayerProfile(name: String, gender: String) {
        val trimmedName = name.trim()
        val normalizedGender = normalizePlayerGender(gender)
        context.dataStore.edit {
            it[KEY_PLAYER_NAME] = trimmedName
            it[KEY_PLAYER_GENDER] = normalizedGender
        }
        if (trimmedName.isBlank()) {
            localGlossaryDao.deleteCharacterName(LocalGlossaryDatabase.PLAYER_NAME_RECORD_ID)
            FgoLogger.debug(tag, "Local player name glossary row removed")
        } else {
            localGlossaryDao.upsertCharacterName(
                LocalCharacterNameEntity(
                    id = LocalGlossaryDatabase.PLAYER_NAME_RECORD_ID,
                    jpName = trimmedName,
                    cnName = trimmedName,
                    aliases = null
                )
            )
            FgoLogger.debug(tag, "Local player name glossary row updated")
        }
        FgoLogger.debug(
            tag,
            "Setting updated: player_name=$trimmedName, player_gender=$normalizedGender"
        )
    }

    suspend fun setCacheEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_CACHE_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: cache_enabled=$enabled")
    }

    suspend fun setTranslationContextEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_TRANSLATION_CONTEXT_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: translation_context_enabled=$enabled")
    }

    suspend fun setTranslationContextSceneCount(sceneCount: Int) {
        val normalizedCount = normalizeTranslationContextSceneCount(sceneCount)
        context.dataStore.edit { it[KEY_TRANSLATION_CONTEXT_SCENE_COUNT] = normalizedCount }
        FgoLogger.debug(tag, "Setting updated: translation_context_scene_count=$normalizedCount")
    }

    suspend fun setShowOriginalGameText(enabled: Boolean) {
        context.dataStore.edit { it[KEY_SHOW_ORIGINAL_GAME_TEXT] = enabled }
        FgoLogger.debug(tag, "Setting updated: show_original_game_text=$enabled")
    }

    suspend fun setDialogueTextSpeed(speed: DialogueTextSpeed) {
        context.dataStore.edit { it[KEY_DIALOGUE_TEXT_SPEED] = speed.storedValue }
    }

    suspend fun setDialoguePunctuationPause(level: Int) {
        context.dataStore.edit { it[KEY_DIALOGUE_PUNCTUATION_PAUSE] = level.coerceIn(0, 3) }
    }

    suspend fun resetDialoguePlayback() {
        context.dataStore.edit {
            it.remove(KEY_DIALOGUE_TEXT_SPEED)
            it.remove(KEY_DIALOGUE_PUNCTUATION_PAUSE)
        }
    }

    suspend fun setTranslationIncludeRuby(enabled: Boolean) {
        context.dataStore.edit { it[KEY_TRANSLATION_INCLUDE_RUBY] = enabled }
        FgoLogger.debug(tag, "Setting updated: translation_include_ruby=$enabled")
    }

    suspend fun setAiVoiceEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_AI_VOICE_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: ai_voice_enabled=$enabled")
    }

    suspend fun setAiVoiceLanguage(language: String) {
        val normalized = normalizeAiVoiceLanguage(language)
        context.dataStore.edit { it[KEY_AI_VOICE_LANGUAGE] = normalized }
        FgoLogger.debug(tag, "Setting updated: ai_voice_language=$normalized")
    }

    suspend fun setAiVoiceApiHintsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_AI_VOICE_API_HINTS_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: ai_voice_api_hints_enabled=$enabled")
    }

    suspend fun setAiVoiceVolumePercent(volumePercent: Int) {
        val normalizedVolume = normalizeAiVoiceVolumePercent(volumePercent)
        context.dataStore.edit { it[KEY_AI_VOICE_VOLUME_PERCENT] = normalizedVolume }
        FgoLogger.debug(tag, "Setting updated: ai_voice_volume_percent=$normalizedVolume")
    }

    suspend fun setAiVoiceSpeedPercent(speedPercent: Int) {
        val normalizedSpeed = normalizeAiVoiceSpeedPercent(speedPercent)
        context.dataStore.edit { it[KEY_AI_VOICE_SPEED_PERCENT] = normalizedSpeed }
        FgoLogger.debug(tag, "Setting updated: ai_voice_speed_percent=$normalizedSpeed")
    }

    suspend fun setAiVoiceNamedDialogueEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_AI_VOICE_NAMED_DIALOGUE_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: ai_voice_named_dialogue_enabled=$enabled")
    }

    suspend fun setAiVoiceNoSpeakerDialogueEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_AI_VOICE_NO_SPEAKER_DIALOGUE_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: ai_voice_no_speaker_dialogue_enabled=$enabled")
    }

    suspend fun setAiVoiceChoiceTextEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_AI_VOICE_CHOICE_TEXT_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: ai_voice_choice_text_enabled=$enabled")
    }

    suspend fun saveAzureSpeechSettings(
        speechKey: String,
        speechRegion: String = DEFAULT_AZURE_SPEECH_REGION,
        speechEndpoint: String? = null
    ) {
        val normalizedRegion = normalizeAzureSpeechRegion(speechRegion)
        context.dataStore.edit {
            it[KEY_AZURE_SPEECH_KEY] = speechKey.trim()
            it[KEY_AZURE_SPEECH_REGION] = normalizedRegion
            speechEndpoint?.let { endpoint ->
                it[KEY_AZURE_SPEECH_ENDPOINT] = endpoint.trim()
            }
        }
        FgoLogger.debug(tag, "Setting updated: azure_speech_region=$normalizedRegion")
    }

    suspend fun setAzureSpeechRegion(speechRegion: String) {
        val normalizedRegion = normalizeAzureSpeechRegion(speechRegion)
        context.dataStore.edit { it[KEY_AZURE_SPEECH_REGION] = normalizedRegion }
        FgoLogger.debug(tag, "Setting updated: azure_speech_region=$normalizedRegion")
    }

    suspend fun setLiveVoiceTranslationEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_LIVE_VOICE_TRANSLATION_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: live_voice_translation_enabled=$enabled")
    }

    suspend fun setLiveVoiceSubtitleFontSizeSp(fontSizeSp: Int) {
        val safeSize = normalizeLiveVoiceSubtitleFontSizeSp(fontSizeSp)
        context.dataStore.edit { it[KEY_LIVE_VOICE_SUBTITLE_FONT_SIZE_SP] = safeSize }
        FgoLogger.debug(tag, "Setting updated: live_voice_subtitle_font_size_sp=$safeSize")
    }

    suspend fun setLiveVoiceSubtitlePosition(x: Int, y: Int, isLandscape: Boolean) {
        val safeX = x.coerceAtLeast(0)
        val safeY = y.coerceAtLeast(0)
        context.dataStore.edit {
            if (isLandscape) {
                it[KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_X] = safeX
                it[KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_Y] = safeY
            } else {
                it[KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_X] = safeX
                it[KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_Y] = safeY
            }
        }
        val orientation = if (isLandscape) "landscape" else "portrait"
        FgoLogger.debug(tag, "Setting updated: live_voice_subtitle_$orientation=($safeX,$safeY)")
    }

    suspend fun resetLiveVoiceSubtitlePosition() {
        context.dataStore.edit {
            it.remove(KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_X)
            it.remove(KEY_LIVE_VOICE_SUBTITLE_PORTRAIT_Y)
            it.remove(KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_X)
            it.remove(KEY_LIVE_VOICE_SUBTITLE_LANDSCAPE_Y)
        }
        FgoLogger.debug(tag, "Setting updated: live_voice_subtitle_position=default")
    }

    suspend fun setDebugLoggingEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_DEBUG_LOGGING_ENABLED] = enabled }
        FgoLogger.setEnabled(enabled)
        FgoLogger.debug(tag, "Setting updated: debug_logging_enabled=$enabled")
    }

    suspend fun setOcrEngine(engine: String) {
        val normalizedEngine = normalizeOcrEngine(engine)
        context.dataStore.edit { it[KEY_OCR_ENGINE] = normalizedEngine }
        FgoLogger.debug(tag, "Setting updated: ocr_engine=$normalizedEngine")
    }

    suspend fun setTargetLanguage(locale: String) {
        val normalizedLocale = normalizeTargetLanguage(locale)
        context.dataStore.edit { it[KEY_TARGET_LANGUAGE] = normalizedLocale }
        FgoLogger.debug(tag, "Setting updated: target_language=$normalizedLocale")
    }

    suspend fun getGameServer(): String {
        return gameServer.first()
    }

    suspend fun setAppThemeMode(mode: AppThemeMode) {
        context.dataStore.edit { it[KEY_APP_THEME_MODE] = mode.preferenceValue }
        FgoLogger.debug(tag, "Setting updated: app_theme_mode=${mode.preferenceValue}")
    }

    suspend fun setGameServer(server: String) {
        val normalizedServer = normalizeGameServer(server)
        context.dataStore.edit { it[KEY_GAME_SERVER] = normalizedServer }
        FgoLogger.debug(tag, "Setting updated: game_server=$normalizedServer")
    }

    private fun resolveQwenSite(prefs: Preferences): String {
        prefs[KEY_QWEN_SITE]?.let { return normalizeQwenSite(it) }

        val selectedBackend = normalizeBackend(prefs[KEY_TRANSLATION_BACKEND] ?: BACKEND_DEEPSEEK)
        val savedQwenBaseUrl = prefs[apiBaseUrlPreferenceKey(BACKEND_QWEN)]
        val legacySelectedBaseUrl = prefs[KEY_API_BASE_URL]?.takeIf { selectedBackend == BACKEND_QWEN }
        return inferQwenSiteFromBaseUrl(savedQwenBaseUrl.orEmpty())
            ?: inferQwenSiteFromBaseUrl(legacySelectedBaseUrl.orEmpty())
            ?: DEFAULT_QWEN_SITE
    }

    private fun liveVoiceSubtitlePosition(
        xKey: Preferences.Key<Int>,
        yKey: Preferences.Key<Int>
    ): Flow<Pair<Int, Int>?> = context.dataStore.data.map { prefs ->
        val x = prefs[xKey]
        val y = prefs[yKey]
        if (x == null || y == null) null else Pair(x.coerceAtLeast(0), y.coerceAtLeast(0))
    }

    suspend fun setFloatingButtonPosition(x: Int, y: Int) {
        val safeX = x.coerceAtLeast(0)
        val safeY = y.coerceAtLeast(0)
        context.dataStore.edit {
            it[KEY_FLOATING_BUTTON_X] = safeX
            it[KEY_FLOATING_BUTTON_Y] = safeY
        }
        FgoLogger.debug(tag, "Setting updated: floating_button=($safeX,$safeY)")
    }

    suspend fun getFloatingButtonPosition(isLandscape: Boolean): Pair<Int, Int> {
        return context.dataStore.data.map { prefs ->
            if (isLandscape) {
                Pair(
                    prefs[KEY_FLOATING_BUTTON_LANDSCAPE_X]
                        ?: prefs[KEY_FLOATING_BUTTON_X]
                        ?: DEFAULT_FLOATING_BUTTON_X,
                    prefs[KEY_FLOATING_BUTTON_LANDSCAPE_Y]
                        ?: prefs[KEY_FLOATING_BUTTON_Y]
                        ?: DEFAULT_FLOATING_BUTTON_Y
                )
            } else {
                Pair(
                    prefs[KEY_FLOATING_BUTTON_PORTRAIT_X] ?: DEFAULT_FLOATING_BUTTON_X,
                    prefs[KEY_FLOATING_BUTTON_PORTRAIT_Y] ?: DEFAULT_FLOATING_BUTTON_Y
                )
            }
        }.first()
    }

    suspend fun setFloatingButtonPosition(x: Int, y: Int, isLandscape: Boolean) {
        val safeX = x.coerceAtLeast(0)
        val safeY = y.coerceAtLeast(0)
        context.dataStore.edit {
            if (isLandscape) {
                it[KEY_FLOATING_BUTTON_LANDSCAPE_X] = safeX
                it[KEY_FLOATING_BUTTON_LANDSCAPE_Y] = safeY
            } else {
                it[KEY_FLOATING_BUTTON_PORTRAIT_X] = safeX
                it[KEY_FLOATING_BUTTON_PORTRAIT_Y] = safeY
            }
        }
        val orientation = if (isLandscape) "landscape" else "portrait"
        FgoLogger.debug(tag, "Setting updated: floating_button_$orientation=($safeX,$safeY)")
    }

    suspend fun getFloatingButtonSizeDp(): Int {
        return floatingButtonSizeDp.first()
    }

    suspend fun setFloatingButtonSizeDp(sizeDp: Int) {
        val safeSize = normalizeFloatingButtonSizeDp(sizeDp)
        context.dataStore.edit { it[KEY_FLOATING_BUTTON_SIZE_DP] = safeSize }
        FgoLogger.debug(tag, "Setting updated: floating_button_size_dp=$safeSize")
    }

    suspend fun setDbLastCheckAt(checkedAt: Long) {
        context.dataStore.edit { it[KEY_DB_LAST_CHECK_AT] = checkedAt }
        FgoLogger.debug(tag, "Setting updated: db_last_check_at=$checkedAt")
    }

    suspend fun setDbLastFailedCheckAt(failedAt: Long) {
        context.dataStore.edit { it[KEY_DB_LAST_FAILED_CHECK_AT] = failedAt.coerceAtLeast(0L) }
        FgoLogger.debug(tag, "Setting updated: db_last_failed_check_at=${failedAt.coerceAtLeast(0L)}")
    }

    suspend fun saveDbUpdateMetadata(
        contentVersion: String,
        sha256: String,
        locale: String,
        updatedAt: Long
    ) {
        context.dataStore.edit {
            it[KEY_DB_CONTENT_VERSION] = contentVersion
            it[KEY_DB_SHA256] = sha256
            it[KEY_DB_LOCALE] = locale
            it[KEY_DB_LAST_UPDATE_AT] = updatedAt
        }
        FgoLogger.info(
            tag,
            "DB metadata updated: version=$contentVersion, locale=$locale, sha256=$sha256"
        )
    }

    suspend fun setVoiceDataLastCheckAt(checkedAt: Long) {
        context.dataStore.edit { it[KEY_VOICE_DATA_LAST_CHECK_AT] = checkedAt }
        FgoLogger.debug(tag, "Setting updated: voice_data_last_check_at=$checkedAt")
    }

    suspend fun setVoiceDataLastFailedCheckAt(failedAt: Long) {
        context.dataStore.edit { it[KEY_VOICE_DATA_LAST_FAILED_CHECK_AT] = failedAt.coerceAtLeast(0L) }
        FgoLogger.debug(
            tag,
            "Setting updated: voice_data_last_failed_check_at=${failedAt.coerceAtLeast(0L)}"
        )
    }

    suspend fun saveVoiceDataUpdateMetadata(
        contentVersion: String,
        packageSha256: String,
        profileSha256: String,
        nameMapSha256: String,
        locale: String,
        updatedAt: Long
    ) {
        context.dataStore.edit {
            it[KEY_VOICE_DATA_CONTENT_VERSION] = contentVersion
            it[KEY_VOICE_DATA_PACKAGE_SHA256] = packageSha256
            it[KEY_VOICE_DATA_PROFILE_SHA256] = profileSha256
            it[KEY_VOICE_DATA_NAME_MAP_SHA256] = nameMapSha256
            it[KEY_VOICE_DATA_LOCALE] = locale
            it[KEY_VOICE_DATA_LAST_UPDATE_AT] = updatedAt
        }
        FgoLogger.info(
            tag,
            "Voice data metadata updated: version=$contentVersion, locale=$locale, packageSha256=$packageSha256"
        )
    }

    suspend fun setAppVersionLastCheckAt(checkedAt: Long) {
        context.dataStore.edit { it[KEY_APP_VERSION_LAST_CHECK_AT] = checkedAt }
        FgoLogger.debug(tag, "Setting updated: app_version_last_check_at=$checkedAt")
    }

    suspend fun setAppVersionLastFailedCheckAt(failedAt: Long) {
        context.dataStore.edit { it[KEY_APP_VERSION_LAST_FAILED_CHECK_AT] = failedAt.coerceAtLeast(0L) }
        FgoLogger.debug(
            tag,
            "Setting updated: app_version_last_failed_check_at=${failedAt.coerceAtLeast(0L)}"
        )
    }

    /** Whether the downloaded Story Library chapter database replaces API translation. */
    val storyChapterDbEnabled: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_DB_ENABLED] ?: false
    }

    /** Story Library chapter id currently installed and selected, or blank. */
    val storyChapterId: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_ID] ?: ""
    }

    /** Content version of the selected chapter pack. */
    val storyChapterVersion: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_VERSION] ?: ""
    }

    /** SHA-256 of the installed chapter pack, for update checks. */
    val storyChapterSha256: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_SHA256] ?: ""
    }

    /** Whether OCR lines may match the chapter pack approximately. Default on. */
    val storyChapterFuzzyMatch: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_FUZZY_MATCH] ?: true
    }

    /**
     * Whether story frames use the Story Library OCR instead of the API pipeline. Default
     * on; turning it off runs exactly the pipeline that predates the fast path.
     */
    val storyChapterFastOcr: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_FAST_OCR] ?: true
    }

    /**
     * Whether a Story Library miss may fall back to the API. Default off.
     *
     * The switch is only useful together with a usable API configuration; the caller also
     * checks [translationApiReady] before acting on it.
     */
    val storyChapterApiFallback: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[KEY_STORY_CHAPTER_API_FALLBACK] ?: false
    }

    suspend fun setStoryChapterDbEnabled(enabled: Boolean) {
        context.dataStore.edit { it[KEY_STORY_CHAPTER_DB_ENABLED] = enabled }
        FgoLogger.debug(tag, "Setting updated: story_chapter_db_enabled=$enabled")
    }

    suspend fun setStoryChapterFastOcr(enabled: Boolean) {
        context.dataStore.edit { it[KEY_STORY_CHAPTER_FAST_OCR] = enabled }
        FgoLogger.debug(tag, "Setting updated: story_chapter_fast_ocr=$enabled")
    }

    suspend fun setStoryChapterApiFallback(enabled: Boolean) {
        context.dataStore.edit { it[KEY_STORY_CHAPTER_API_FALLBACK] = enabled }
        FgoLogger.debug(tag, "Setting updated: story_chapter_api_fallback=$enabled")
    }

    suspend fun setStoryChapterFuzzyMatch(enabled: Boolean) {
        context.dataStore.edit { it[KEY_STORY_CHAPTER_FUZZY_MATCH] = enabled }
        FgoLogger.debug(tag, "Setting updated: story_chapter_fuzzy_match=$enabled")
    }

    suspend fun setStoryChapter(chapterId: String, contentVersion: String, sha256: String) {
        context.dataStore.edit { prefs ->
            prefs[KEY_STORY_CHAPTER_ID] = chapterId
            prefs[KEY_STORY_CHAPTER_VERSION] = contentVersion
            prefs[KEY_STORY_CHAPTER_SHA256] = sha256
        }
        FgoLogger.debug(tag, "Setting updated: story_chapter_id=$chapterId version=$contentVersion")
    }

    suspend fun clearStoryChapter() {
        context.dataStore.edit { prefs ->
            prefs.remove(KEY_STORY_CHAPTER_ID)
            prefs.remove(KEY_STORY_CHAPTER_VERSION)
            prefs.remove(KEY_STORY_CHAPTER_SHA256)
            prefs[KEY_STORY_CHAPTER_DB_ENABLED] = false
        }
        FgoLogger.debug(tag, "Setting updated: story chapter cleared")
    }
}

