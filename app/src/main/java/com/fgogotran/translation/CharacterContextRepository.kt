package com.fgogotran.translation

import com.fgogotran.data.SettingsRepository
import com.fgogotran.translation.assets.TranslationAssetStore
import com.fgogotran.util.FgoLogger
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton

data class CharacterContextProfile internal constructor(
    val speakerId: String,
    val aliases: List<String>,
    val generalPrompt: String,
    val sakuraPrompt: String,
    val englishPrompt: String,
    internal val generalRule: GeneralCharacterContextRule? = null
) {
    internal fun promptFor(targetLanguage: String, isSakuraModel: Boolean): String =
        when (promptVariantFor(targetLanguage, isSakuraModel)) {
            "english" -> englishPrompt
            "sakura" -> sakuraPrompt
            else -> generalPrompt
        }

    internal fun cacheIdentityFor(targetLanguage: String, isSakuraModel: Boolean): String = listOf(
        speakerId,
        promptVariantFor(targetLanguage, isSakuraModel),
        promptFor(targetLanguage, isSakuraModel)
    ).joinToString("\u001D")

    private fun promptVariantFor(targetLanguage: String, isSakuraModel: Boolean): String = when {
        SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH -> "english"
        isSakuraModel -> "sakura"
        else -> "general"
    }
}

@Singleton
class CharacterContextRepository @Inject constructor(
    private val assetStore: TranslationAssetStore
) {
    @Volatile
    private var cachedIndex: CharacterContextIndex? = null

    internal fun prepareGeneralContext(
        profile: CharacterContextProfile, japaneseSource: String, targetLanguage: String
    ): PreparedGeneralCharacterContext = prepareGeneralCharacterContext(profile, japaneseSource, targetLanguage)

    fun warmUp() {
        currentIndex()
    }

    /** Drops the in-memory index after a CDN asset install. */
    fun reload() {
        cachedIndex = null
    }

    fun resolveProfileOrNull(japaneseSpeakerName: String?): CharacterContextProfile? {
        val key = normalizeCharacterContextSpeakerName(japaneseSpeakerName.orEmpty())
        if (key.isBlank()) return null
        return currentIndex().profilesByAlias[key]
    }

    private fun currentIndex(): CharacterContextIndex =
        cachedIndex ?: synchronized(this) {
            cachedIndex ?: loadIndex().also { cachedIndex = it }
        }

    private fun loadIndex(): CharacterContextIndex {
        val input = assetStore.open(TranslationAssetStore.CHARACTER_CONTEXT)
            ?: run {
                FgoLogger.info(TAG, "Character context asset is not installed yet")
                return CharacterContextIndex.EMPTY
            }
        return runCatching {
            input.bufferedReader(Charsets.UTF_8).use { reader ->
                buildCharacterContextIndex(parseCharacterContextProfiles(reader.lineSequence()))
            }
        }.onSuccess { loaded ->
            FgoLogger.info(
                TAG,
                "Loaded character contexts: profiles=${loaded.profileCount}, " +
                    "aliases=${loaded.profilesByAlias.size}, ambiguous=${loaded.ambiguousAliasCount}"
            )
        }.onFailure { error ->
            FgoLogger.warn(TAG, "Failed to load character context profiles", error)
        }.getOrDefault(CharacterContextIndex.EMPTY)
    }

    private companion object {
        const val TAG = "CharacterContext"
    }
}

internal data class CharacterContextIndex(
    val profilesByAlias: Map<String, CharacterContextProfile>,
    val profileCount: Int,
    val ambiguousAliasCount: Int
) {
    companion object {
        val EMPTY = CharacterContextIndex(emptyMap(), 0, 0)
    }
}

internal fun parseCharacterContextProfiles(
    lines: Sequence<String>
): List<CharacterContextProfile> {
    val rows = lines
        .mapIndexed { index, line -> index + 1 to line.trimEnd('\r', '\n') }
        .filter { (_, line) -> line.isNotBlank() && !line.startsWith('#') }
        .toList()
    if (rows.isEmpty()) return emptyList()

    val header = rows.first().second.removePrefix("\uFEFF").split('\t')
    require(header == CHARACTER_CONTEXT_HEADER) {
        "Character context TSV header must be: ${CHARACTER_CONTEXT_HEADER.joinToString("\\t")}"
    }

    return rows.drop(1).map { (lineNumber, line) ->
        val columns = line.split('\t')
        require(columns.size == CHARACTER_CONTEXT_HEADER.size) {
            "Character context TSV line $lineNumber must have ${CHARACTER_CONTEXT_HEADER.size} columns"
        }
        val speakerId = columns[0].trim()
        val aliases = columns[1]
            .split('|')
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()
        val baseGeneral = columns[2].normalizeCharacterContextPrompt()
        val baseEnglish = columns[3].normalizeCharacterContextPrompt()
        val sourcePattern = columns[4].trim()
        val conditionalGeneral = columns[5].normalizeCharacterContextPrompt()
        val conditionalEnglish = columns[6].normalizeCharacterContextPrompt()
        val sakuraPrompt = columns[7].normalizeCharacterContextPrompt()
        val conditionalFields = listOf(sourcePattern, conditionalGeneral, conditionalEnglish)
        require(conditionalFields.all(String::isBlank) || conditionalFields.all(String::isNotBlank)) {
            "Character context source_pattern and both conditional prompts must be supplied together at line $lineNumber"
        }
        require(sourcePattern.length <= 160) { "Character context source_pattern is too long at line $lineNumber" }
        val generalRule = if (sourcePattern.isBlank()) null else GeneralCharacterContextRule(
            Regex(sourcePattern), baseGeneral, baseEnglish, conditionalGeneral, conditionalEnglish
        )
        // Compose the legacy full variants once, without storing a second copy in another TSV.
        val generalPrompt = listOf(baseGeneral, conditionalGeneral).filter(String::isNotBlank).joinToString(" ")
        val englishPrompt = listOf(baseEnglish, conditionalEnglish).filter(String::isNotBlank).joinToString(" ")
        require(speakerId.isNotBlank()) { "Blank speaker_id at character context TSV line $lineNumber" }
        require(baseGeneral.isNotBlank()) {
            "Blank base_general at character context TSV line $lineNumber"
        }
        require(sakuraPrompt.isNotBlank()) {
            "Blank prompt_sakura at character context TSV line $lineNumber"
        }
        require(baseEnglish.isNotBlank()) {
            "Blank base_english at character context TSV line $lineNumber"
        }
        require(generalPrompt.length <= CHARACTER_CONTEXT_PROMPT_MAX_CHARS) {
            "Character context prompt_general is too long at line $lineNumber: ${generalPrompt.length} chars"
        }
        require(sakuraPrompt.length <= CHARACTER_CONTEXT_PROMPT_MAX_CHARS) {
            "Character context prompt_sakura is too long at line $lineNumber: ${sakuraPrompt.length} chars"
        }
        require(englishPrompt.length <= CHARACTER_CONTEXT_PROMPT_MAX_CHARS) {
            "Character context prompt_english is too long at line $lineNumber: ${englishPrompt.length} chars"
        }
        CharacterContextProfile(
            speakerId = speakerId,
            aliases = aliases,
            generalPrompt = generalPrompt,
            sakuraPrompt = sakuraPrompt,
            englishPrompt = englishPrompt,
            generalRule = generalRule
        )
    }
}

internal fun buildCharacterContextIndex(
    profiles: List<CharacterContextProfile>
): CharacterContextIndex {
    val duplicateSpeakerIds = profiles
        .groupBy { normalizeCharacterContextSpeakerName(it.speakerId) }
        .filterValues { it.size > 1 }
        .keys
    require(duplicateSpeakerIds.isEmpty()) {
        "Duplicate character context speaker_id: ${duplicateSpeakerIds.joinToString()}"
    }

    val candidatesByAlias = linkedMapOf<String, MutableList<CharacterContextProfile>>()
    profiles.forEach { profile ->
        (listOf(profile.speakerId) + profile.aliases).forEach { alias ->
            val key = normalizeCharacterContextSpeakerName(alias)
            if (key.isNotBlank()) {
                candidatesByAlias.getOrPut(key, ::mutableListOf).add(profile)
            }
        }
    }

    var ambiguousAliasCount = 0
    val profilesByAlias = buildMap {
        candidatesByAlias.forEach { (alias, candidates) ->
            val uniqueCandidates = candidates.distinctBy(CharacterContextProfile::speakerId)
            if (uniqueCandidates.size == 1) {
                put(alias, uniqueCandidates.single())
            } else {
                ambiguousAliasCount++
            }
        }
    }
    return CharacterContextIndex(
        profilesByAlias = profilesByAlias,
        profileCount = profiles.distinctBy(CharacterContextProfile::speakerId).size,
        ambiguousAliasCount = ambiguousAliasCount
    )
}

internal fun normalizeCharacterContextSpeakerName(name: String): String {
    return Normalizer.normalize(name, Normalizer.Form.NFKC)
        .replace(Regex("[\\s　]+"), "")
        .trim()
}

private fun String.normalizeCharacterContextPrompt(): String =
    replace(Regex("\\s+"), " ").trim()

private val CHARACTER_CONTEXT_HEADER =
    listOf("speaker_id", "aliases", "base_general", "base_english", "source_pattern",
        "conditional_general", "conditional_english", "prompt_sakura")
private const val CHARACTER_CONTEXT_PROMPT_MAX_CHARS = 800
