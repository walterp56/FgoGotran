package com.fgogotran.storylibrary

import com.fgogotran.data.SettingsRepository
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Story Library menu catalog, served from `story/latest/catalog.json` on the CDN.
 *
 * `story_builder/package-story-release.mjs` generates this document from
 * `story_builder/catalog.tsv`. Unknown fields are ignored so the app keeps working
 * when the catalog grows.
 */
@Serializable
data class StoryCatalogDocument(
    val manifestVersion: Int = 0,
    val schemaVersion: Int = 0,
    val minimumAppVersion: String = "",
    val baseUrl: String = "",
    val generatedAt: String = "",
    val chapters: List<StoryCatalogChapter> = emptyList()
)

@Serializable
data class StoryCatalogChapter(
    val chapterId: String = "",
    val titles: StoryChapterTitles = StoryChapterTitles(),
    val category: String = "",
    val latest: Boolean = false,
    val status: String = "",
    val order: String = "",
    val available: Boolean = false,
    val contentVersion: String? = null,
    val dbUrl: String? = null,
    val dbSha256: String? = null,
    @Serializable(with = NullAsZeroLongSerializer::class)
    val dbSize: Long = 0L,
    /** Compressed (gzip) copy of [dbUrl]; the raw file remains the source of truth. */
    val dbGzUrl: String? = null,
    @Serializable(with = NullAsZeroLongSerializer::class)
    val dbGzSize: Long = 0L,
    val dbGzSha256: String? = null,
    @Serializable(with = NullAsZeroIntSerializer::class)
    val entryCount: Int = 0,
    val coverage: StoryChapterCoverage? = null,
    val translatedThrough: StoryChapterTitles? = null
) {
    fun progress() = StoryPackProgress(contentVersion.orEmpty(), status, translatedThrough)
}

/** Captured with the installed pack so a newer catalogue cannot advance its label. */
@Serializable
data class StoryPackProgress(
    val contentVersion: String,
    val status: String,
    val translatedThrough: StoryChapterTitles? = null
) {
    fun display(language: String): StoryTranslationStatus {
        if (status.equals(StoryCatalogRules.FINISHED, ignoreCase = true)) return StoryTranslationStatus.Finished
        val range = translatedThrough?.takeIf {
            status.equals("progressing", ignoreCase = true) && contentVersion.isNotBlank()
        }
        val label = when (SettingsRepository.normalizeTargetLanguage(language)) {
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> range?.tw
            SettingsRepository.TARGET_LANGUAGE_ENGLISH -> range?.en
            else -> range?.cn
        }.orEmpty().trim()
        return if (label.isEmpty()) StoryTranslationStatus.Translating else StoryTranslationStatus.Through(label)
    }
}

sealed interface StoryTranslationStatus {
    data object Finished : StoryTranslationStatus
    data object Translating : StoryTranslationStatus
    data class Through(val label: String) : StoryTranslationStatus
}

private object NullAsZeroLongSerializer : KSerializer<Long> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("NullAsZeroLong", PrimitiveKind.LONG)

    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)

    override fun deserialize(decoder: Decoder): Long {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonNull) return 0L
            return element.jsonPrimitive.longOrNull ?: 0L
        }
        return decoder.decodeLong()
    }
}

private object NullAsZeroIntSerializer : KSerializer<Int> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("NullAsZeroInt", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value)

    override fun deserialize(decoder: Decoder): Int {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonNull) return 0
            return element.jsonPrimitive.intOrNull ?: 0
        }
        return decoder.decodeInt()
    }
}

@Serializable
data class StoryChapterTitles(
    val jp: String = "",
    val cn: String = "",
    val tw: String = "",
    val en: String = ""
)

@Serializable
data class StoryChapterCoverage(
    val cn: Double = 0.0,
    val tw: Double = 0.0,
    val en: Double = 0.0
)

enum class StoryChapterCategory(val catalogValue: String) {
    MAIN_STORY("Main Story"),
    EVENTS("Events"),
    INTERLUDES("Interludes"),
    VALENTINE("Valentine");

    companion object {
        fun fromCatalog(value: String): StoryChapterCategory? =
            entries.firstOrNull { it.catalogValue.equals(value.trim(), ignoreCase = true) }
    }
}

object StoryCatalogRules {
    const val CATALOG_URL = "https://cdn.fgogotran.com/story/latest/catalog.json"

    /** Announcement board document; published next to [CATALOG_URL]. */
    const val ANNOUNCEMENTS_URL = "https://cdn.fgogotran.com/story/latest/announcements.json"
    const val SUPPORTED_SCHEMA_VERSION = 1
    const val FINISHED = "finished"

    fun title(chapter: StoryCatalogChapter, targetLocale: String): String {
        val titles = chapter.titles
        return when (SettingsRepository.normalizeTargetLanguage(targetLocale)) {
            SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED -> titles.cn.ifBlank { titles.jp }
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> titles.tw.ifBlank { titles.jp }
            SettingsRepository.TARGET_LANGUAGE_ENGLISH -> titles.en.ifBlank { titles.jp }
            else -> titles.jp
        }.ifBlank { chapter.chapterId }
    }

    fun category(chapter: StoryCatalogChapter): StoryChapterCategory? =
        StoryChapterCategory.fromCatalog(chapter.category)

    /** Fallback for older catalog rows that predate the explicit category field. */
    fun categoryForId(chapterId: String): StoryChapterCategory? = when {
        chapterId.startsWith("main-") -> StoryChapterCategory.MAIN_STORY
        chapterId.startsWith("event-") -> StoryChapterCategory.EVENTS
        chapterId.startsWith("interlude-") -> StoryChapterCategory.INTERLUDES
        chapterId.startsWith("valentine-") -> StoryChapterCategory.VALENTINE
        chapterId.startsWith("chocolate-") -> StoryChapterCategory.VALENTINE
        else -> null
    }

    /** Only use the online progress when it describes the selected local database. */
    fun activeProgress(
        chapter: StoryCatalogChapter?,
        version: String,
        saved: StoryPackProgress?
    ): StoryPackProgress? {
        if (version.isBlank()) return null
        val local = saved?.takeIf { it.contentVersion == version }
        if (chapter?.contentVersion != version) return local
        val current = chapter.progress()
        return if (current.translatedThrough == null && local?.translatedThrough != null &&
            current.status == local.status
        ) local else current
    }

    fun isNewest(chapter: StoryCatalogChapter): Boolean = chapter.latest

    /** Coverage for the active target locale, 0..1. */
    fun coverage(chapter: StoryCatalogChapter, targetLocale: String): Double {
        val coverage = chapter.coverage ?: return 0.0
        return when (SettingsRepository.normalizeTargetLanguage(targetLocale)) {
            SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED -> coverage.cn
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> coverage.tw
            else -> coverage.en
        }
    }

    fun isDownloadable(chapter: StoryCatalogChapter): Boolean =
        chapter.available && !chapter.dbUrl.isNullOrBlank() && !chapter.dbSha256.isNullOrBlank() &&
            chapter.dbSize > 0L

    /**
     * Matches the chapter id and every localised title, including the Japanese
     * original. Whitespace and common Japanese separators are ignored so that
     * searching without `・`, `～`, or spaces still finds the chapter.
     */
    fun matchesQuery(chapter: StoryCatalogChapter, query: String): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) return true
        val values = listOf(chapter.chapterId, chapter.titles.jp, chapter.titles.cn, chapter.titles.tw, chapter.titles.en)
        if (values.any { it.contains(needle, ignoreCase = true) }) return true
        val normalizedNeedle = normalizeForSearch(needle)
        if (normalizedNeedle.isEmpty()) return false
        return values.any { normalizeForSearch(it).contains(normalizedNeedle) }
    }

    private fun normalizeForSearch(value: String): String =
        value.lowercase().filterNot { character ->
            character.isWhitespace() || character in "・～~!！?？、。,.「」『』【】"
        }
}
