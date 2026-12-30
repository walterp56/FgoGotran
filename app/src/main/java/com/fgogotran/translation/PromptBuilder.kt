package com.fgogotran.translation

import com.fgogotran.text.EmphasisText

import com.fgogotran.data.SettingsRepository
import com.fgogotran.terminology.TermEntity
import com.fgogotran.util.FgoLogger
import java.text.Normalizer
import javax.inject.Inject
import javax.inject.Singleton

private val promptSectionNamePattern = Regex("[a-z][a-z0-9_]*")

/** Human-readable target name shared by every prompt and repair instruction. */
internal fun targetLanguagePromptLabel(targetLanguage: String): String =
    when (SettingsRepository.normalizeTargetLanguage(targetLanguage)) {
        SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> "Traditional Chinese"
        SettingsRepository.TARGET_LANGUAGE_ENGLISH -> "English"
        else -> "Simplified Chinese"
    }

internal fun buildPromptSection(
    name: String,
    content: String
): String {
    require(promptSectionNamePattern.matches(name)) { "Invalid prompt section name: $name" }
    val trimmedContent = content.trim()
    if (trimmedContent.isEmpty()) return ""
    val heading = when (name) {
        "matched_glossary" -> "Glossary (mandatory — use each target exactly as listed)"
        "choice_context" -> "Player choices (context only; do not translate)"
        "current_japanese" -> "Current Japanese"
        "current_japanese_rows" -> "Current Japanese rows"
        "current_scene" -> "Current scene"
        "current_line" -> "Current line"
        "required_output" -> "Required output"
        "reference_context" -> "Previous context (reference only)"
        "speaker_context" -> "Current speaker (context only)"
        "previous_draft" -> "Previous draft (repair only)"
        else -> name.split('_').joinToString(" ") { word ->
            word.replaceFirstChar { character -> character.uppercase() }
        }
    }
    return "$heading:\n$trimmedContent"
}

internal fun StringBuilder.appendPromptSection(
    name: String,
    content: String
) {
    val section = buildPromptSection(name, content)
    if (section.isEmpty()) return
    if (isNotEmpty()) {
        if (last() != '\n') append('\n')
        if (length < 2 || this[length - 2] != '\n') append('\n')
    }
    append(section)
}

internal fun StringBuilder.appendPromptSectionText(section: String) {
    val trimmedSection = section.trim()
    if (trimmedSection.isEmpty()) return
    if (isNotEmpty()) {
        if (last() != '\n') append('\n')
        if (length < 2 || this[length - 2] != '\n') append('\n')
    }
    append(trimmedSection)
}

internal fun StringBuilder.appendTranslationGlossarySection(
    entries: List<TranslationGlossaryEntry>
) {
    if (entries.isEmpty()) return
    appendPromptSection(
        "matched_glossary",
        TranslationGlossaryBuilder.render(entries)
    )
}

internal fun StringBuilder.appendGeneralTranslationGlossarySection(
    entries: List<TranslationGlossaryEntry>
) {
    if (entries.isEmpty()) return
    appendPromptSectionText(
        "Glossary (exact targets for matching source meanings):\n" +
            "Use a listed target exactly when the source occurrence has its specified meaning.\n" +
            "Do not insert an entry merely because it is listed.\n" +
            "Gender notes apply only to explicit references to that person, never to omitted subjects or possessors.\n" +
            TranslationGlossaryBuilder.render(TranslationGlossaryBuilder.qualifyGeneral(entries))
    )
    val playerNames = TranslationGlossaryBuilder.protectedPlayerNameTargets(entries)
    if (playerNames.isNotEmpty()) {
        appendPromptSectionText(
            "Protected player names (copy exactly; never translate, transliterate or romanize):\n" +
                playerNames.joinToString("\n")
        )
    }
    val collidingPlayerNames = TranslationGlossaryBuilder.collidingPlayerNameEntries(entries)
    if (collidingPlayerNames.isNotEmpty()) {
        appendPromptSectionText(
            "Player-name collisions (decide from context):\n" +
                collidingPlayerNames.joinToString("\n") { entry ->
                    val role = listOf(entry.collidingPlayerNameGender.orEmpty(), "configured player name")
                        .filter(String::isNotBlank)
                        .joinToString("; ")
                    "${entry.source} ($role): copy verbatim as ${entry.source} when addressing or " +
                        "referring to the player/Master; use ${entry.target} when referring to the " +
                        "FGO character/term."
                }
        )
    }
}

internal fun renderNumberedPromptItems(items: List<String>): String = items
    .mapIndexed { index, item ->
        val normalized = item.trim().replace("\n", "\n   ")
        "${index + 1}. $normalized"
    }
    .joinToString("\n")

enum class PromptOutputFormat(val logName: String) {
    PLAIN_TEXT("plain_text"),
    JSON_ARRAY("json_array"),
    JSON_OBJECT("json_object")
}

enum class TranslationPromptProfile {
    GENERAL,
    BATTLE_SUBTITLE,
    DIALOGUE_SUBTITLE
}

enum class HonorificPromptRule(val sourceSuffix: String) {
    SAN("さん"),
    KUN("くん"),
    CHAN("ちゃん"),
    TONO("殿"),
    TAN("たん"),
    TYA("てゃ"),
    SAMA("様"),
    SHI("氏"),
    CCHI("っち")
}

data class HonorificPromptMatch(
    val rule: HonorificPromptRule,
    val presentExceptions: List<String> = emptyList()
)

data class NamePluralPromptUsage(
    val inOtherText: Boolean = false
) {
    val isPresent: Boolean
        get() = inOtherText
}

data class PromptContext(
    val outputFormat: PromptOutputFormat = PromptOutputFormat.PLAIN_TEXT,
    val targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
    val promptProfile: TranslationPromptProfile = TranslationPromptProfile.GENERAL,
    val isCropMode: Boolean = false,
    val isDialogue: Boolean = true,
    val isUnattributedDialogue: Boolean = false,
    val requestVoiceHint: Boolean = false,
    val hasPlaceholders: Boolean = false,
    val hasMasks: Boolean = false,
    val hasMasterWord: Boolean = false,
    val hasChoices: Boolean = false,
    val hasName: Boolean = false,
    val hasRuby: Boolean = false,
    val honorificMatches: List<HonorificPromptMatch> = emptyList(),
    val namePluralUsage: NamePluralPromptUsage = NamePluralPromptUsage(),
    val hasAddressPronouns: Boolean = false,
    val hasBenefactivePassiveCausative: Boolean = false,
    val characterContextPrompt: String = "",
    val currentSpeakerGender: String = "",
    val playerGender: String = SettingsRepository.DEFAULT_PLAYER_GENDER,
    val specialFirstPersonMappings: List<SpecialFirstPersonPromptMapping> = emptyList(),
    val specialSecondPersonMappings: List<SpecialSecondPersonPromptMapping> = emptyList(),
    val hasAmbiguousRoman: Boolean = false
)

/**
 * Constructs system and user prompts for the LLM translation backends.
 *
 * ## System prompt structure
 * Target-specific core/task, then the output contract, then request-local rule cards.
 *
 * ## User prompt structure
 * Optional readable glossary/context followed by the unwrapped current Japanese.
 * JSON is reserved for response contracts that genuinely return multiple fields.
 *
 * ## RAG (Retrieval-Augmented Generation)
 * The [extractTermMatches] method finds FGO-specific proper nouns in the JP text.
 * Every model receives the complete JP source plus the same readable JP->target glossary;
 * exact character matches may include gender as context-only metadata.
 */
@Singleton
class PromptBuilder @Inject constructor() {

    companion object {
        const val PROMPT_VERSION = "jp-cn-fgo-target-v102-punctuation"
        const val BATTLE_PROMPT_VERSION = "battle-subtitle-v12-spoken-dialogue"
        const val PROMPT_VERSION_EN = "jp-en-fgo-target-v10-punctuation"
        const val BATTLE_PROMPT_VERSION_EN = "battle-subtitle-en-v6-spoken-dialogue"
        const val DIALOGUE_SUBTITLE_PROMPT_VERSION = "dialogue-subtitle-v4-playback-context"
        const val DIALOGUE_SUBTITLE_PROMPT_VERSION_EN = "dialogue-subtitle-en-v4-playback-context"

        fun dialogueSubtitlePromptVersion(targetLanguage: String): String =
            if (SettingsRepository.normalizeTargetLanguage(targetLanguage) == SettingsRepository.TARGET_LANGUAGE_ENGLISH)
                DIALOGUE_SUBTITLE_PROMPT_VERSION_EN else DIALOGUE_SUBTITLE_PROMPT_VERSION

        /** Prompt/cache version for the requested target; English has its own block set. */
        fun promptVersionFor(targetLanguage: String, battleSubtitle: Boolean): String {
            val english = SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
                SettingsRepository.TARGET_LANGUAGE_ENGLISH
            return when {
                english && battleSubtitle -> BATTLE_PROMPT_VERSION_EN
                english -> PROMPT_VERSION_EN
                battleSubtitle -> BATTLE_PROMPT_VERSION
                else -> PROMPT_VERSION
            }
        }
        private const val MAX_RAG_TERMS = 5
        private const val MIN_TERM_MATCH_LENGTH = 2
        /** Rollback switch: false restores the old linear term scan. */
        private const val TERM_MATCH_INDEX_ENABLED = true
        private val maskPattern = Regex("""\?{3,}|？{3,}|[■□▇█]""")
        private val honorificExceptionsByRule = mapOf(
            HonorificPromptRule.SAN to setOf(
                "皆さん", "みなさん", "たくさん", "お父さん", "父さん", "お母さん", "母さん",
                "お兄さん", "兄さん", "お姉さん", "姉さん", "お客さん", "おじさん", "おばさん",
                "叔父さん", "叔母さん"
            ),
            HonorificPromptRule.CHAN to setOf(
                "赤ちゃん", "お父ちゃん", "父ちゃん", "お母ちゃん", "母ちゃん", "お兄ちゃん",
                "兄ちゃん", "お姉ちゃん", "姉ちゃん", "おじいちゃん", "じいちゃん",
                "おばあちゃん", "ばあちゃん"
            ),
            HonorificPromptRule.TAN to setOf(
                "かんたん", "ぼたん", "ひょうたん", "牛たん", "ぎゅうたん", "たんたん"
            ),
            HonorificPromptRule.CCHI to setOf(
                "こっち", "そっち", "あっち", "どっち", "ぼっち", "えっち", "わっち", "めっちゃ"
            ),
            HonorificPromptRule.SAMA to setOf(
                "皆様", "みな様", "お客様", "神様", "王様", "奥様", "お嬢様", "殿様"
            ),
            HonorificPromptRule.TONO to setOf(
                "殿様", "神殿", "宮殿", "御殿", "殿堂", "殿方"
            ),
            HonorificPromptRule.SHI to setOf("彼氏")
        )
        internal val HONORIFIC_EXCEPTION_PHRASES = honorificExceptionsByRule.values
            .flatten()
            .toSet()
        private val honorificExceptionPattern = Regex(
            HONORIFIC_EXCEPTION_PHRASES
                .sortedByDescending(String::length)
                .joinToString("|") { Regex.escape(it) }
        )
        private val addressPronounPattern =
            Regex("""あなた|貴方|あんた|お前|おまえ|そなた|其方|お主""")
        private val namePluralZuCandidatePattern =
            Regex("""[\p{IsHan}\u3040-\u30FF\uFF66-\uFF9DA-Za-z0-9・ー]ズ(?![\u30A0-\u30FF\uFF66-\uFF9Dー])""")
        private val benefactiveAuxPattern = Regex(
            """(?:て|で)(?:く(?:れ|ださ)|もら(?:う|っ|え|い)|いただ(?:く|い|け|き)|あげ|や(?:る|っ|ろ))"""
        )
        private val passiveCausativeAuxPattern = Regex(
            """(?:させられ|せられ|させ|され|られ)(?:る|た|て|ない|なかった|ぬ|ん(?=[、,。．.…─—！？!?「」『』（）()\sぞよなねかだわ]|$)|ず|そう|よう|ま(?:す|せん|し)|れば|ろ|よ|つつ|ながら|(?=[、,。．.…─—！？!?「」『』（）()\s]|$))"""
        )
        /**
         * These blocks are intentionally assembled in a stable order and
         * concatenated into one natural-language prompt.
         *
         * Keeping rare rules conditional lowers prompt noise while preserving the
         * safety rules that must apply to every request.
         */
        // One policy for every general target/profile; keep the trained Sakura prompt independent.
        private const val FOREIGN_EXPRESSION_PROMPT =
            "Translate foreign expressions naturally or retain by context. " +
                "Keep the word itself in language discussion or wordplay. " +
                "When retaining, use clear foreign spelling with diacritics; if unsure, translate meaning."

        // ─── Chinese (Simplified/Traditional) prompt set ───────────────────────────
        private val BASE_TRANSLATION_PROMPT = """
            You are an expert Japanese-to-Chinese localizer for Fate/Grand Order.
            Translate into concise, natural in-game {target_chinese}; keep every meaning, role, relationship, uncertainty, ambiguity, repetition, and ellipsis, and add nothing.
            Keep fragments and interrupted sentences unfinished; never summarize or complete the source.
            Use neutral modern standard written Chinese; keep register and voice only when the Japanese carries them. Use natural Chinese order, not Japanese syntax.
            Use glossary targets exactly for their specified source meanings.
            Preserve configured player names and explicitly protected literals verbatim, including kana.
            Translate or transliterate all other kana; common loanwords may use compact English.
            $FOREIGN_EXPRESSION_PROMPT
            Preserve stated references and action roles; use natural Chinese omission when Japanese omits them, and never infer them from speaker identity.
            Keep source sentences aligned; line breaks only when meaningful. Use …… and ─── as minimum pause/line lengths; preserve longer source runs and expressive punctuation order.
            """.trimIndent()

        private val BATTLE_SUBTITLE_BASE_PROMPT = """
            You are an expert Japanese-to-Chinese localizer for Fate/Grand Order battle subtitles.
            Translate the text as spoken character dialogue in one concise, natural {target_chinese} caption, in order; OCR newlines are visual wrapping.
            Preserve meaning, action direction, sentence type, voice, intensity, repetition, and expressive punctuation; fragments stay fragments, never invent text.
            Neutral modern standard Chinese, natural Chinese order, not Japanese syntax; keep register only when the Japanese carries it.
            Use glossary targets exactly for their specified source meanings.
            Preserve configured player names and explicitly protected literals verbatim, including kana.
            Translate or transliterate all other kana; common loanwords may use compact English.
            $FOREIGN_EXPRESSION_PROMPT
            Use …… and ─── as minimum pause/line lengths; preserve longer source runs.
            """.trimIndent()

        private val CROP_BASE_PROMPT = """
            Translate visible Fate/Grand Order Japanese OCR into natural {target_chinese}, row by row and concise; do not infer text outside the crop.
            Neutral modern standard Chinese, natural Chinese order.
            Use glossary targets exactly for their specified source meanings.
            Preserve configured player names and explicitly protected literals verbatim, including kana.
            Translate or transliterate all other kana; common loanwords may use compact English.
            $FOREIGN_EXPRESSION_PROMPT
            """.trimIndent()

        private val PLAIN_OUTPUT_PROMPT = """
            Return only the Chinese translation, without notes, labels, wrappers, or source text.
            """.trimIndent()

        private val TRADITIONAL_PLAIN_OUTPUT_PROMPT = """
            Return only the 繁體中文 translation, without notes, labels, wrappers, or source text.
            """.trimIndent()

        private val BATTLE_PLAIN_OUTPUT_PROMPT = """
            Return only the Chinese translation; no explanations, labels, or code fences.
            """.trimIndent()

        private val JSON_OBJECT_OUTPUT_PROMPT = """
            Return JSON only with exactly the requested keys; no extra keys or text.
            """.trimIndent()

        private val JSON_ARRAY_OUTPUT_PROMPT = """
            Return only a JSON array containing exactly the requested number of nonempty translation strings, in input order.
            Never use null, numbers, booleans, objects, or arrays as items.
            """.trimIndent()

        private val PLACEHOLDER_PROMPT = """
            - Keep every placeholder token starting with __FGO unchanged exactly.
            """.trimIndent()

        private val UNATTRIBUTED_DIALOGUE_PROMPT = """
            - No speaker detected: use current and previous Japanese to distinguish narration, inner thought, or an unidentified voice; never assume the previous speaker.
            """.trimIndent()

        private const val SPOKEN_DIALOGUE_PROMPT =
            "These are spoken character lines, even without a name box. Translate as dialogue, not narration; do not guess the speaker."

        private val PARTICIPANT_DIRECTION_PROMPT = """
            - For benefactives, causatives, and 〜(ら)れる, preserve action direction and possession from Japanese syntax; do not default to passive.
            """.trimIndent()

        private val CROP_STYLE_PROMPT = """
            - Preserve OCR row order and every visible fragment; never merge, split, add, omit, or complete text.
            - Preserve numbers, percentages, levels, ranks, counts, and text-like icons.
            - Dialogue: preserve voice. Other text: concise game-UI style. Never add names or labels.
            """.trimIndent()

        private val VOICE_HINT_PROMPT = """
            - voice_hint describes delivery only and must not change translation; use null when unclear.
            """.trimIndent()

        private val CHOICE_PROMPT = """
            - Choices are Master/player replies, not narration or objective description; this role never licenses a first-person pronoun absent from the choice source.
            - Preserve the original sentence type; do not expand partial or attitude choices into full explanations.
            """.trimIndent()

        private val NAME_PROMPT = """
            - Name-box: translate the complete visible label as a concise in-game label, not dialogue or explanation; never infer a hidden identity.
            - Use glossary spellings for name parts. Translate roles/descriptions by meaning; transliterate only unknown proper names in FGO/TYPE-MOON style.
            - Preserve titles/familiar address, groups, states, uncertainty, letters/numbers, brackets, separators and ruby. Interpret endings by meaning, not spelling alone.
            - Named groups: prefer the translated name plus {name_plural}, not a name plus a gendered pronoun; retain explicit source pronouns and group descriptions.
            """.trimIndent()

        private val RUBY_PROMPT = """
            - base〈ruby〉: preserve both meanings and their base/ruby roles; apply the target-language and foreign-expression rules to both. Use 〈〉 only.
            - Never omit source ruby or invent annotations.
            - If the translated ruby is identical to the translated base, output the base only (no 〈〉 marker).
            """.trimIndent()

        private val ADDRESS_PRONOUN_PROMPT = """
            - Translate Japanese second-person address by tone/relationship; never keep it as Japanese or a name.
            """.trimIndent()

        private val AMBIGUOUS_ROMAN_PROMPT = """
            - ロマン is a character/name only when clearly a person; otherwise translate it as 浪漫.
            """.trimIndent()

        // ─── English (FGO NA) prompt set ────────────────────────────────────────────
        private val BASE_TRANSLATION_PROMPT_EN = """
            You are an expert Japanese-to-English localizer for Fate/Grand Order (NA).
            Translate into concise, natural in-game English; keep every meaning, role, relationship, uncertainty, ambiguity, repetition, and ellipsis, and add nothing.
            Keep fragments and interrupted sentences unfinished; never summarize or complete the source.
            Use neutral modern American English; keep register and voice only when the Japanese carries it. Write natural English, not Japanese word order.
            Use glossary targets exactly for their specified source meanings, including spelling and capitalization.
            Preserve configured player names and explicitly protected literals verbatim, including kana.
            For other katakana names and terms, use official NA spelling when known, otherwise an appropriate translation or standard romanization; leave no other kana.
            $FOREIGN_EXPRESSION_PROMPT
            Use an explicit subject only when English grammar requires one; preserve natural fragments and imperatives, and never invent a person or relationship. Translate second-person address as "you" (or an English insult when hostile), never a name.
            Convert 「」『』 to "..." (nested quotes use '...'). Use ... and — as minimum pause/line lengths; preserve longer source runs and !? / !!. Keep source sentences aligned; line breaks only when meaningful.
            """.trimIndent()

        private val BATTLE_SUBTITLE_BASE_PROMPT_EN = """
            You are an expert Japanese-to-English localizer for Fate/Grand Order battle subtitles.
            Translate the text as spoken character dialogue in one concise, natural English caption, in order; OCR newlines are visual wrapping.
            Match FGO NA battle style: short and punchy; fragments stay fragments; keep intensity and expressive punctuation (!?, !!, ...); never add text that is not visible.
            Neutral modern American English, natural English order, not Japanese syntax; keep register only when the Japanese carries it.
            Use glossary targets exactly for their specified source meanings, including spelling and capitalization.
            Preserve configured player names and explicitly protected literals verbatim, including kana.
            For other katakana names and terms, use official NA spelling when known, otherwise an appropriate translation or standard romanization; leave no other kana.
            $FOREIGN_EXPRESSION_PROMPT
            Use ... and — as minimum pause/line lengths; preserve longer source runs.
            """.trimIndent()

        private val CROP_BASE_PROMPT_EN = """
            Translate visible Fate/Grand Order Japanese OCR into natural English, row by row and concise; do not infer text outside the crop.
            Neutral modern American English, natural English order.
            Use glossary targets exactly for their specified source meanings, including spelling and capitalization.
            Preserve configured player names and explicitly protected literals verbatim, including kana.
            For other katakana names and terms, use official NA spelling when known, otherwise an appropriate translation or standard romanization; leave no other kana.
            $FOREIGN_EXPRESSION_PROMPT
            """.trimIndent()

        private val PLAIN_OUTPUT_PROMPT_EN = """
            Return only the English translation, without notes, labels, wrappers, or source text.
            """.trimIndent()

        private val BATTLE_PLAIN_OUTPUT_PROMPT_EN = """
            Return only the English translation; no explanations, labels, or code fences.
            """.trimIndent()

        private val PARTICIPANT_DIRECTION_PROMPT_EN = """
            - For benefactives, causatives, and 〜(ら)れる, preserve action direction and possession from Japanese syntax; do not default to passive.
            """.trimIndent()

        private val CROP_STYLE_PROMPT_EN = """
            - Preserve OCR row order and every visible fragment; never merge, split, add, omit, or complete text.
            - Preserve numbers, percentages, levels, ranks, counts, and text-like icons.
            - Dialogue: preserve voice. Other text: concise game-UI style (Title Case for UI labels, sentence case for dialogue). Never add names or labels.
            """.trimIndent()

        private val CHOICE_PROMPT_EN = """
            - Choices are Master/player replies, not narration or objective description; keep the elliptical English style ("Yes.", "Understood.") and add "I" only when English grammar requires a subject and the choice is clearly the player's own act.
            - Preserve the original sentence type; do not expand partial or attitude choices into full explanations.
            """.trimIndent()

        private val NAME_PROMPT_EN = """
            - Name-box: translate the complete visible label as a concise in-game label, not dialogue or explanation; never infer a hidden identity.
            - Use glossary spellings for name parts. Translate roles/descriptions by meaning; keep appropriate Japanese or Western name order.
            - Preserve titles/familiar address, groups, states, uncertainty, letters/numbers, brackets, separators and ruby. Interpret endings by meaning, not spelling alone.
            - Express groups as plurals or a person with associates, according to the source and explicit context; do not assume multiple versions of one character. Retain explicit source pronouns and group descriptions without adding gender or members.
            """.trimIndent()

        private val RUBY_PROMPT_EN = """
            - base〈ruby〉: preserve both meanings and their base/ruby roles; apply the target-language and foreign-expression rules to both. Use 〈〉 only.
            - Never omit source ruby or invent annotations.
            - If the translated ruby is identical to the translated base, output the base only (no 〈〉 marker).
            - Never output 〈〉 for anything except ruby.
            """.trimIndent()

        private val AMBIGUOUS_ROMAN_PROMPT_EN = """
            - ロマン is the character only when it clearly refers to a person ("Roman", Dr. Roman); otherwise translate the ordinary noun as "romance".
            """.trimIndent()


    }

    private val tag = "PromptBuilder"

    private class TermMatchIndex(
        val buckets: Map<Char, List<IndexedNeedle>>,
        val needleCount: Int
    )

    private data class IndexedNeedle(
        val termIndex: Int,
        val needle: String,
        val katakanaBoundaryRequired: Boolean
    )

    private val termIndexLock = Any()
    private var cachedTermIndexTerms: List<TermEntity>? = null
    private var cachedTermIndex: TermMatchIndex? = null

    private data class TermSearchText(
        val sourceText: String,
        val compactText: String,
        val sourceIndices: List<Int>
    )

    fun buildPromptContext(
        outputFormat: PromptOutputFormat,
        sourceText: String,
        choiceTexts: List<String> = emptyList(),
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED,
        hasName: Boolean = false,
        nameText: String? = null,
        forceRuby: Boolean = false,
        isCropMode: Boolean = false,
        isDialogue: Boolean = !isCropMode,
        requestVoiceHint: Boolean = false,
        playerName: String = "",
        playerGender: String = SettingsRepository.DEFAULT_PLAYER_GENDER,
        playerReferenceText: String = "",
        currentSpeaker: String = "",
        currentSpeakerGender: String = "",
        characterContextPrompt: String = "",
        isChoiceBatch: Boolean = false,
        promptProfile: TranslationPromptProfile = TranslationPromptProfile.GENERAL,
        generalModel: Boolean = true
    ): PromptContext {
        val isBattleSubtitle = promptProfile == TranslationPromptProfile.BATTLE_SUBTITLE
        val isSpokenSubtitle = promptProfile == TranslationPromptProfile.DIALOGUE_SUBTITLE
        val cleanNameText = nameText
            ?.takeIf { it.isNotBlank() }
            ?.takeUnless { isBattleSubtitle }
        val relevantChoiceTexts = choiceTexts.takeUnless { isBattleSubtitle }.orEmpty()
        val primarySourceText = listOfNotNull(cleanNameText, sourceText.takeIf { it.isNotBlank() })
            .joinToString("\n")
        // Standalone name requests also pass their label as sourceText. Do not
        // mistake that duplicate field for dialogue and add a second group rule.
        val otherSourceText = sourceText.takeUnless {
            hasName && !isDialogue && it == cleanNameText
        }.orEmpty()
        val otherText = EmphasisText.plain((listOf(otherSourceText) + relevantChoiceTexts).joinToString("\n"))
        val combinedText = EmphasisText.plain((listOf(primarySourceText) + relevantChoiceTexts).joinToString("\n"))
        val playerRuleText = EmphasisText.plain(playerReferenceText).trim().ifBlank { combinedText }
        val cleanPlayerName = playerName.trim()
        val normalizedTargetLocale = SettingsRepository.normalizeTargetLanguage(targetLanguage)
        val hasMasterWord = containsMasterWord(playerRuleText)
        val needsPlayerNameRule = cleanPlayerName.isNotBlank() &&
            playerRuleText.contains(cleanPlayerName)
        val relevantPlayerGender = SettingsRepository.normalizePlayerGender(playerGender)
            .takeIf {
                // A player choice excludes the scene speaker, but can still mention the Master.
                !isBattleSubtitle && (!isChoiceBatch || generalModel) &&
                    (hasMasterWord || needsPlayerNameRule)
            }
            ?: SettingsRepository.DEFAULT_PLAYER_GENDER
        return PromptContext(
            outputFormat = outputFormat,
            targetLanguage = normalizedTargetLocale,
            promptProfile = promptProfile,
            isCropMode = isCropMode,
            isDialogue = isDialogue,
            isUnattributedDialogue = !isBattleSubtitle && !isSpokenSubtitle &&
                !isCropMode &&
                isDialogue &&
                !isChoiceBatch &&
                currentSpeaker.isBlank(),
            requestVoiceHint = requestVoiceHint && !isBattleSubtitle && !isSpokenSubtitle,
            hasPlaceholders = containsPlaceholder(combinedText),
            hasMasks = containsMask(combinedText),
            hasMasterWord = hasMasterWord,
            hasChoices = !isBattleSubtitle &&
                (relevantChoiceTexts.isNotEmpty() || isChoiceBatch),
            hasName = hasName && !isBattleSubtitle,
            hasRuby = !isBattleSubtitle && !isCropMode && (forceRuby || containsRuby(combinedText)),
            honorificMatches = detectHonorificPromptMatches(combinedText),
            namePluralUsage = detectNamePluralPromptUsage(
                otherText = otherText,
                enabled = !isCropMode
            ),
            hasAddressPronouns = containsAddressPronoun(combinedText),
            hasBenefactivePassiveCausative = containsBenefactivePassiveCausative(combinedText),
            characterContextPrompt = characterContextPrompt.trim().takeUnless { isBattleSubtitle }.orEmpty(),
            currentSpeakerGender = currentSpeakerGender.trim()
                .takeIf {
                    !isBattleSubtitle && !isCropMode && isDialogue &&
                        !isChoiceBatch && currentSpeaker.isNotBlank()
                }
                .orEmpty(),
            playerGender = relevantPlayerGender,
            specialFirstPersonMappings = SpecialFirstPersonPronouns.promptMappings(
                combinedText,
                normalizedTargetLocale
            ),
            specialSecondPersonMappings = SpecialSecondPersonPronouns.promptMappings(
                combinedText,
                normalizedTargetLocale
            ),
            hasAmbiguousRoman = containsAmbiguousRoman(combinedText)
        )
    }

    /** Builds the system prompt for the complete Japanese source text. */
    fun buildSystemPrompt(
        context: PromptContext = PromptContext()
    ): String {
        val sb = StringBuilder()
        val rules = StringBuilder()
        val blockNames = mutableListOf<String>()
        val targetLanguageLabel = targetLanguagePromptLabel(context.targetLanguage)
        val isEnglish = SettingsRepository.normalizeTargetLanguage(context.targetLanguage) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH
        val isBattleSubtitle =
            context.promptProfile == TranslationPromptProfile.BATTLE_SUBTITLE
        val isSpokenSubtitle = context.promptProfile == TranslationPromptProfile.DIALOGUE_SUBTITLE
        val generalTraditional = context.promptProfile == TranslationPromptProfile.GENERAL && !context.isCropMode &&
            SettingsRepository.normalizeTargetLanguage(context.targetLanguage) == SettingsRepository.TARGET_LANGUAGE_TRADITIONAL
        val basePrompt = when {
            context.isCropMode -> if (isEnglish) CROP_BASE_PROMPT_EN else CROP_BASE_PROMPT
            isBattleSubtitle ->
                if (isEnglish) BATTLE_SUBTITLE_BASE_PROMPT_EN else BATTLE_SUBTITLE_BASE_PROMPT
            else -> if (isEnglish) BASE_TRANSLATION_PROMPT_EN else BASE_TRANSLATION_PROMPT
        }
        val baseBlockName = when {
            context.isCropMode -> "crop_base"
            isBattleSubtitle -> "battle_base"
            else -> "base"
        }
        sb.append(applyTargetLanguage(basePrompt, if (generalTraditional) "繁體中文 (Traditional Chinese)" else targetLanguageLabel))
        blockNames += baseBlockName
        if (isSpokenSubtitle) {
            appendPromptBlock(rules, blockNames, "spoken_dialogue", SPOKEN_DIALOGUE_PROMPT)
        }
        if (context.hasPlaceholders) {
            appendPromptBlock(rules, blockNames, "placeholder", PLACEHOLDER_PROMPT)
        }
        if (context.isCropMode) {
            appendPromptBlock(
                rules,
                blockNames,
                "crop_style",
                if (isEnglish) CROP_STYLE_PROMPT_EN else CROP_STYLE_PROMPT
            )
        } else {
            if (context.isDialogue && !isBattleSubtitle) {
                if (context.characterContextPrompt.isNotBlank()) {
                    appendPromptBlock(
                        rules,
                        blockNames,
                        "character_context",
                        buildCharacterContextPrompt(context.characterContextPrompt)
                    )
                }
                if (context.isUnattributedDialogue && !isSpokenSubtitle) {
                    appendPromptBlock(
                        rules,
                        blockNames,
                        "unattributed_dialogue",
                        UNATTRIBUTED_DIALOGUE_PROMPT
                    )
                }
            }
            if (context.currentSpeakerGender.isNotBlank()) {
                appendPromptBlock(
                    rules,
                    blockNames,
                    "current_speaker_gender",
                    buildCurrentSpeakerGenderPrompt(context.currentSpeakerGender)
                )
            }
        }
        if (!isBattleSubtitle && !isSpokenSubtitle && context.requestVoiceHint) {
            appendPromptBlock(rules, blockNames, "voice_hint", VOICE_HINT_PROMPT)
        }
        featurePromptBlocks(context).forEach { (name, block) ->
            appendPromptBlock(rules, blockNames, name, applyTargetLanguage(block, targetLanguageLabel))
        }
        val useBattlePlainOutput =
            isBattleSubtitle && context.outputFormat == PromptOutputFormat.PLAIN_TEXT
        val outputPrompt = when {
            useBattlePlainOutput && isEnglish -> BATTLE_PLAIN_OUTPUT_PROMPT_EN
            useBattlePlainOutput -> BATTLE_PLAIN_OUTPUT_PROMPT
            generalTraditional && context.outputFormat == PromptOutputFormat.PLAIN_TEXT -> TRADITIONAL_PLAIN_OUTPUT_PROMPT
            else -> outputPromptBlock(context.outputFormat, isEnglish)
        }
        sb.appendPromptSectionText(outputPrompt)
        sb.appendPromptSectionText(rules.toString())
        blockNames += if (useBattlePlainOutput) {
            "battle_plain_output"
        } else {
            outputBlockName(context.outputFormat)
        }
        FgoLogger.debug(
            tag,
            "System prompt combination: profile=${context.promptProfile}, " +
                "format=${context.outputFormat.logName}, " +
                "target=${context.targetLanguage}, blocks=${blockNames.joinToString("+")}, " +
                "chars=${sb.length}"
        )
        return sb.toString()
    }

    private fun outputBlockName(outputFormat: PromptOutputFormat): String {
        return when (outputFormat) {
            PromptOutputFormat.PLAIN_TEXT -> "plain_output"
            PromptOutputFormat.JSON_ARRAY -> "json_array_output"
            PromptOutputFormat.JSON_OBJECT -> "json_object_output"
        }
    }

    private fun outputPromptBlock(outputFormat: PromptOutputFormat, english: Boolean): String {
        return when (outputFormat) {
            PromptOutputFormat.PLAIN_TEXT ->
                if (english) PLAIN_OUTPUT_PROMPT_EN else PLAIN_OUTPUT_PROMPT
            PromptOutputFormat.JSON_ARRAY -> JSON_ARRAY_OUTPUT_PROMPT
            PromptOutputFormat.JSON_OBJECT -> JSON_OBJECT_OUTPUT_PROMPT
        }
    }

    private fun applyTargetLanguage(block: String, targetLanguageLabel: String): String {
        return block.replace("{target_chinese}", targetLanguageLabel)
    }

    private fun appendPromptBlock(
        sb: StringBuilder,
        blockNames: MutableList<String>,
        name: String,
        block: String
    ) {
        if (block.isBlank()) return
        if (sb.isNotEmpty()) sb.append("\n\n")
        sb.append(block.trim())
        blockNames += name
    }

    private fun featurePromptBlocks(context: PromptContext): List<Pair<String, String>> {
        val isBattleSubtitle =
            context.promptProfile == TranslationPromptProfile.BATTLE_SUBTITLE
        val english = SettingsRepository.normalizeTargetLanguage(context.targetLanguage) ==
            SettingsRepository.TARGET_LANGUAGE_ENGLISH
        return buildList {
            if (!context.isCropMode && context.hasBenefactivePassiveCausative) {
                add(
                    "participant_direction" to
                        if (english) PARTICIPANT_DIRECTION_PROMPT_EN else PARTICIPANT_DIRECTION_PROMPT
                )
            }
            if (!isBattleSubtitle && context.hasChoices) {
                add("choices" to if (english) CHOICE_PROMPT_EN else CHOICE_PROMPT)
            }
            if (!isBattleSubtitle && context.hasName) {
                add("name" to buildNamePrompt(context.targetLanguage))
            }
            if (context.namePluralUsage.isPresent) {
                add(
                    "name_plural" to buildNamePluralPrompt(
                        context.namePluralUsage,
                        context.targetLanguage
                    )
                )
            }
            if (!isBattleSubtitle && context.hasRuby) {
                add("ruby" to if (english) RUBY_PROMPT_EN else RUBY_PROMPT)
            }
            if (context.honorificMatches.isNotEmpty()) {
                add(
                    "honorific" to buildHonorificPrompt(
                        context.honorificMatches,
                        context.targetLanguage
                    )
                )
            }
            if (!english && context.hasAddressPronouns) {
                add("address_pronoun" to ADDRESS_PRONOUN_PROMPT)
            }
            if (context.hasAmbiguousRoman) {
                add(
                    "ambiguous_roman" to
                        if (english) AMBIGUOUS_ROMAN_PROMPT_EN else AMBIGUOUS_ROMAN_PROMPT
                )
            }
        }
    }

    /**
     * Builds the user prompt containing the JP text to translate.
     *
     * @param japaneseText the dialogue text from OCR
     * @param choiceTexts optional player choice strings appearing on the same screen
     * @return complete user prompt string
     */
    internal fun buildUserPrompt(
        japaneseText: String,
        choiceTexts: List<String>,
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList()
    ): String {
        val sb = StringBuilder()

        sb.appendGeneralTranslationGlossarySection(glossaryEntries)
        sb.appendGeneralReferenceMarkSection(listOf(japaneseText))
        sb.appendGeneralEmphasisSection(listOf(japaneseText) + choiceTexts)
        if (choiceTexts.isNotEmpty()) {
            sb.appendPromptSection(
                "choice_context",
                renderNumberedPromptItems(choiceTexts)
            )
        }
        sb.appendPromptSection("current_japanese", japaneseText)

        FgoLogger.debug(tag, "User prompt: ${sb.length} chars, choices=${choiceTexts.size}")
        return sb.toString()
    }

    internal fun buildCropUserPrompt(
        japaneseText: String,
        glossaryEntries: List<TranslationGlossaryEntry> = emptyList()
    ): String {
        val sb = StringBuilder()
        val lines = japaneseText.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }

        sb.appendGeneralTranslationGlossarySection(glossaryEntries)
        sb.appendGeneralReferenceMarkSection(lines)
        sb.appendPromptSection("current_japanese_rows", renderNumberedPromptItems(lines))
        sb.appendPromptSection(
            "required_output",
            "Return a JSON array of exactly ${lines.size} nonempty translated strings, one per OCR row, in the same order."
        )

        FgoLogger.debug(tag, "Crop user prompt: ${sb.length} chars")
        return sb.toString()
    }

    internal fun buildDialogueSubtitleRowsPrompt(
        rows: List<String>, glossaryEntries: List<TranslationGlossaryEntry> = emptyList()
    ): String = buildString {
        appendGeneralTranslationGlossarySection(glossaryEntries)
        appendGeneralReferenceMarkSection(rows)
        appendPromptSection("current_japanese_rows", renderNumberedPromptItems(rows))
        appendPromptSection("required_output",
            "Read all rows as connected speech, not separate sentences. Return a JSON array of exactly " +
                "${rows.size} nonempty translation strings in source-row order, one corresponding fragment per row. " +
                "Preserve the full meaning across row boundaries, including repetition present in the source. " +
                "Do not introduce duplicate content.")
    }

    private fun containsRuby(text: String): Boolean {
        return '〈' in text && '〉' in text
    }

    private fun containsPlaceholder(text: String): Boolean {
        return "__FGO" in text
    }

    private fun containsMask(text: String): Boolean {
        return maskPattern.containsMatchIn(text)
    }

    private fun containsMasterWord(text: String): Boolean {
        return "マスター" in text
    }

    private fun detectHonorificPromptMatches(text: String): List<HonorificPromptMatch> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val presentExceptions = honorificExceptionPattern.findAll(normalized)
            .map { it.value }
            .distinct()
            .toList()
        val withoutKnownExceptions = honorificExceptionPattern.replace(normalized) { match ->
            " ".repeat(match.value.length)
        }
        return HonorificPromptRule.entries.mapNotNull { rule ->
            if (!withoutKnownExceptions.contains(rule.sourceSuffix)) {
                return@mapNotNull null
            }
            val relevantExceptions = honorificExceptionsByRule[rule].orEmpty()
            HonorificPromptMatch(
                rule = rule,
                presentExceptions = presentExceptions.filter { it in relevantExceptions }
            )
        }
    }

    private fun containsAddressPronoun(text: String): Boolean {
        return addressPronounPattern.containsMatchIn(text)
    }

    private fun containsBenefactivePassiveCausative(text: String): Boolean {
        val normalized = Normalizer.normalize(
            TextNormalizer.stripRubyAnnotations(text),
            Normalizer.Form.NFKC
        )
        return benefactiveAuxPattern.containsMatchIn(normalized) ||
            passiveCausativeAuxPattern.containsMatchIn(normalized)
    }

    private fun detectNamePluralPromptUsage(
        otherText: String,
        enabled: Boolean
    ): NamePluralPromptUsage {
        if (!enabled) return NamePluralPromptUsage()
        return NamePluralPromptUsage(
            inOtherText = namePluralZuCandidatePattern.containsMatchIn(otherText)
        )
    }

    internal fun buildCharacterContextPrompt(prompt: String): String {
        return buildString {
            appendLine(
                "- Apply character context only to the current dialogue, never names or choices. " +
                    "It is voice/register guidance, not evidence for unstated participants, possession, " +
                    "or relationships; do not add tics absent from current JP."
            )
            append("- ")
            append(prompt.trim())
        }
    }

    private fun buildCurrentSpeakerGenderPrompt(currentSpeakerGender: String): String {
        val gender = playerGenderPromptLabel(currentSpeakerGender)
        if (gender.isBlank()) return ""
        return "- Current speaker gender: $gender. Use only for explicit references to the speaker."
    }

    private fun playerGenderPromptLabel(gender: String): String = when (gender.trim()) {
        SettingsRepository.PLAYER_GENDER_MALE, "男性" -> "male"
        SettingsRepository.PLAYER_GENDER_FEMALE, "女性" -> "female"
        else -> ""
    }

    private fun buildNamePrompt(targetLanguage: String): String =
        when (SettingsRepository.normalizeTargetLanguage(targetLanguage)) {
            SettingsRepository.TARGET_LANGUAGE_ENGLISH -> NAME_PROMPT_EN
            SettingsRepository.TARGET_LANGUAGE_TRADITIONAL -> NAME_PROMPT.replace("{name_plural}", "們")
            else -> NAME_PROMPT.replace("{name_plural}", "们")
        }

    internal fun buildNamePluralPrompt(
        usage: NamePluralPromptUsage,
        targetLanguage: String
    ): String {
        // Name-field groups are handled only by the name card. Keep the existing
        // context-sensitive guidance for dialogue/choices, never a mechanical name rule.
        if (!usage.inOtherText) return ""
        val normalizedTarget = SettingsRepository.normalizeTargetLanguage(targetLanguage)
        if (normalizedTarget == SettingsRepository.TARGET_LANGUAGE_ENGLISH) {
            return "- If Xズ clearly denotes a character/name group, use \"the Xs\"; otherwise treat ズ as " +
                "part of the ordinary word."
        }
        val plural = if (normalizedTarget == SettingsRepository.TARGET_LANGUAGE_TRADITIONAL) {
            "們"
        } else {
            "们"
        }
        return "- If Xズ clearly denotes a character/name group, use X$plural; otherwise treat ズ as " +
            "part of the ordinary word."
    }

    private fun buildHonorificPrompt(
        matches: List<HonorificPromptMatch>,
        targetLanguage: String
    ): String {
        val normalizedTarget = SettingsRepository.normalizeTargetLanguage(targetLanguage)
        val traditional = normalizedTarget == SettingsRepository.TARGET_LANGUAGE_TRADITIONAL
        if (normalizedTarget == SettingsRepository.TARGET_LANGUAGE_ENGLISH) {
            val englishMappings = matches.joinToString("; ") { match ->
                when (match.rule) {
                    HonorificPromptRule.SAN -> "XXさん->XX-san"
                    HonorificPromptRule.KUN -> "XXくん->XX-kun"
                    HonorificPromptRule.CHAN -> "XXちゃん->XX-chan"
                    HonorificPromptRule.SAMA ->
                        "XX様->Lord/Lady/Sir/Madam by context (王様->the King, 神様->God, " +
                            "お嬢様->milady, 皆様->everyone, 陛下->Your Majesty)"
                    HonorificPromptRule.TONO -> "殿 expresses formal address"
                    HonorificPromptRule.SHI -> "氏 expresses respectful reference"
                    HonorificPromptRule.TAN -> "XXたん->XX-tan"
                    HonorificPromptRule.TYA -> "XXてゃ->XX-tya"
                    HonorificPromptRule.CCHI -> "XXっち->little XX"
                }
            }
            val englishExceptions = matches.flatMap { it.presentExceptions }.distinct()
            return buildString {
                append("- Names only: ")
                append(englishMappings)
                append('.')
                if (matches.any { it.rule == HonorificPromptRule.SHI || it.rule == HonorificPromptRule.TONO }) {
                    append("\nPreserve that respect without inferring gender or noble rank from the suffix.")
                    append("\nUse an English title only when Japanese or explicit context supports it.")
                }
                if (englishExceptions.isNotEmpty()) {
                    append(" Current-source exceptions (ordinary/kinship/title, not name suffixes): ")
                    append(englishExceptions.joinToString(", "))
                    append('.')
                }
            }
        }
        val mappings = matches.joinToString("; ") { match ->
            when (match.rule) {
                HonorificPromptRule.SAN -> "XXさん->XX桑"
                HonorificPromptRule.KUN -> "XXくん->XX君"
                HonorificPromptRule.CHAN -> "XXちゃん->XX${if (traditional) "醬" else "酱"}"
                HonorificPromptRule.TONO -> "XX殿->XX${if (traditional) "閣下" else "阁下"}"
                HonorificPromptRule.TAN -> "XXたん->XX炭"
                HonorificPromptRule.TYA -> "XXてゃ->XX${if (traditional) "寶" else "宝"}"
                HonorificPromptRule.SAMA -> "XX様->XX大人"
                HonorificPromptRule.SHI -> "XX氏->XX氏"
                HonorificPromptRule.CCHI -> "XXっち->小XX (never XX小)"
            }
        }
        val presentExceptions = matches
            .flatMap { it.presentExceptions }
            .distinct()
        return buildString {
            append("- Names only: ")
            append(mappings)
            append('.')
            if (presentExceptions.isNotEmpty()) {
                append(" Current-source exceptions (ordinary/kinship/title, not name suffixes): ")
                append(presentExceptions.joinToString(", "))
                append('.')
            }
        }
    }

    private fun containsAmbiguousRoman(text: String): Boolean {
        return "ロマン" in text
    }

    /**
     * Finds FGO terminology terms that appear in the Japanese text.
     *
     * Matching strategy:
     * 1. Exact substring match against the term's primary JP name (e.g., "マシュ")
     * 2. Alias match: aliases are stored as a comma-separated JSON-like string
     *    (e.g., `["マシュ・キリエライト","盾兵"]`) — we strip JSON wrapper chars
     *    and check each alias as a substring.
     *
     * @param japaneseText the full OCR-extracted JP dialogue text
     * @param terms all known FGO terms from the glossary database
     * @return subset of terms that appear in the text
     */
    fun extractTermMatches(
        japaneseText: String,
        terms: List<TermEntity>,
        targetLanguage: String = SettingsRepository.TARGET_LANGUAGE_SIMPLIFIED
    ): List<TermEntity> {
        val searchText = buildTermSearchText(japaneseText)
        if (searchText.compactText.isBlank()) return emptyList()

        val bestLengths = if (TERM_MATCH_INDEX_ENABLED) {
            val index = termMatchIndexFor(terms)
            matchTermLengthsWithIndex(index, searchText, terms.size)
        } else {
            IntArray(terms.size) { termIndex ->
                longestMatchedNeedleLength(searchText, terms[termIndex])
            }
        }
        val matches = terms.asSequence()
            .mapIndexedNotNull { termIndex, term ->
                val matchedLength = bestLengths[termIndex]
                if (matchedLength > 0) term to matchedLength else null
            }
            .sortedWith(
                compareByDescending<Pair<TermEntity, Int>> { it.second }
                    .thenBy { it.first.category }
                    .thenBy { it.first.jpTerm }
            )
            .map { it.first }
            .distinctBy { it.jpTerm }
            .take(MAX_RAG_TERMS)
            .toList()

        FgoLogger.debug(tag, "Term matching: ${matches.size} of ${terms.size} terms matched")
        if (matches.isNotEmpty()) {
            // These are raw database values; Translator logs the prepared API glossary separately.
            val englishTarget = SettingsRepository.normalizeTargetLanguage(targetLanguage) ==
                SettingsRepository.TARGET_LANGUAGE_ENGLISH
            FgoLogger.debug(
                tag,
                "RAG DB raw (${if (englishTarget) "en" else "zh"}): ${
                    matches.joinToString(limit = MAX_RAG_TERMS) { term ->
                        val target = if (englishTarget) {
                            term.enTerm.trim().ifBlank { term.cnTerm }
                        } else {
                            term.cnTerm
                        }
                        "${term.jpTerm}->$target"
                    }
                }"
            )
        }
        return matches
    }

    /**
     * Builds (once per glossary list instance) the needle buckets used to find term occurrences.
     * Normalizing every term on every call was the dominant cost of the old linear scan.
     */
    private fun termMatchIndexFor(terms: List<TermEntity>): TermMatchIndex {
        synchronized(termIndexLock) {
            val cached = cachedTermIndex
            if (cached != null && cachedTermIndexTerms === terms) return cached

            val startedAt = System.currentTimeMillis()
            val buckets = HashMap<Char, MutableList<IndexedNeedle>>()
            var needleCount = 0
            terms.forEachIndexed { termIndex, term ->
                candidateNeedles(term).forEach { needle ->
                    if (needle.isEmpty()) return@forEach
                    buckets.getOrPut(needle[0]) { ArrayList() }.add(
                        IndexedNeedle(
                            termIndex = termIndex,
                            needle = needle,
                            katakanaBoundaryRequired = needle.requiresKatakanaBoundary()
                        )
                    )
                    needleCount++
                }
            }
            val frozen = buckets.mapValues { (_, needles) ->
                needles.sortedByDescending { it.needle.length }
            }
            val built = TermMatchIndex(frozen, needleCount)
            cachedTermIndexTerms = terms
            cachedTermIndex = built
            FgoLogger.debug(
                tag,
                "Term match index built: terms=${terms.size}, needles=$needleCount, " +
                    "elapsed=${System.currentTimeMillis() - startedAt}ms"
            )
            return built
        }
    }

    /**
     * Same result as the linear scan: for every term the length of its longest needle that occurs
     * in the text (katakana needles additionally require a katakana word boundary).
     */
    private fun matchTermLengthsWithIndex(
        index: TermMatchIndex,
        text: TermSearchText,
        termCount: Int
    ): IntArray {
        val best = IntArray(termCount)
        val compact = text.compactText
        var position = 0
        while (position < compact.length) {
            val bucket = index.buckets[compact[position]]
            if (bucket != null) {
                for (needle in bucket) {
                    if (!compact.startsWith(needle.needle, position)) continue
                    if (needle.katakanaBoundaryRequired) {
                        val sourceStart = text.sourceIndices[position]
                        val sourceEndExclusive =
                            text.sourceIndices[position + needle.needle.length - 1] + 1
                        if (!text.hasKatakanaWordBoundary(sourceStart, sourceEndExclusive)) continue
                    }
                    if (needle.needle.length > best[needle.termIndex]) {
                        best[needle.termIndex] = needle.needle.length
                    }
                }
            }
            position++
        }
        return best
    }

    private fun longestMatchedNeedleLength(text: TermSearchText, term: TermEntity): Int {
        return candidateNeedles(term)
            .filter { text.containsNeedle(it) }
            .maxOfOrNull { it.length }
            ?: 0
    }

    private fun candidateNeedles(term: TermEntity): List<String> {
        return buildList {
            normalizeForTermMatch(term.jpTerm)
                .takeIf { it.length >= MIN_TERM_MATCH_LENGTH }
                ?.let(::add)
            term.aliases.orEmpty()
                .split(',', '，', '\n')
                .map { it.trim('"', '\'', '[', ']', ' ', '\t', '\r') }
                .map(::normalizeForTermMatch)
                .filter { it.length >= MIN_TERM_MATCH_LENGTH }
                .forEach(::add)
        }.distinct()
    }

    private fun buildTermSearchText(annotatedText: String): TermSearchText {
        val text = EmphasisText.plain(annotatedText)
        val compactText = StringBuilder()
        val sourceIndices = mutableListOf<Int>()
        val normalized = Normalizer.normalize(text.trim(), Normalizer.Form.NFKC)
        for (index in normalized.indices) {
            val normalizedChar = normalizeOcrTermGlyphs(normalized[index].toString())
            for (char in normalizedChar) {
                if (!char.isTermMatchSeparator()) {
                    compactText.append(char)
                    sourceIndices += index
                }
            }
        }
        return TermSearchText(normalized, compactText.toString(), sourceIndices)
    }

    private fun TermSearchText.containsNeedle(needle: String): Boolean {
        if (needle.isBlank()) return false
        var startIndex = 0
        while (startIndex <= compactText.length - needle.length) {
            val matchStart = compactText.indexOf(needle, startIndex)
            if (matchStart < 0) return false

            val matchEnd = matchStart + needle.length - 1
            val sourceStart = sourceIndices[matchStart]
            val sourceEndExclusive = sourceIndices[matchEnd] + 1
            if (!needle.requiresKatakanaBoundary() ||
                hasKatakanaWordBoundary(sourceStart, sourceEndExclusive)
            ) {
                return true
            }
            startIndex = matchStart + 1
        }
        return false
    }

    private fun TermSearchText.hasKatakanaWordBoundary(start: Int, endExclusive: Int): Boolean {
        val before = sourceText.getOrNull(start - 1)
        val after = sourceText.getOrNull(endExclusive)
        return before?.isKatakanaWordChar() != true && after?.isKatakanaWordChar() != true
    }

    private fun normalizeForTermMatch(text: String): String {
        return normalizeOcrTermGlyphs(Normalizer.normalize(text.trim(), Normalizer.Form.NFKC))
            .replace(Regex("""[\s　]+"""), "")
            .replace(Regex("""[・･·•,，、。.!！?？:：;；\[\]（）()「」『』"“”'’‘=＝\-－—―_＿]"""), "")
    }

    private fun normalizeOcrTermGlyphs(text: String): String {
        return text
            .replace('一', 'ー')
    }

    private fun String.requiresKatakanaBoundary(): Boolean {
        return isNotBlank() && all { it.isKatakanaWordChar() }
    }

    private fun Char.isKatakanaWordChar(): Boolean {
        return this in '\u30A1'..'\u30FA' ||
                this == 'ー' ||
                this in '\u31F0'..'\u31FF' ||
                this in '\uFF66'..'\uFF9D' ||
                this == 'ｰ'
    }

    private fun Char.isTermMatchSeparator(): Boolean {
        return isWhitespace() || this in setOf(
            '　', '・', '･', '·', '•', ',', '，', '、', '。', '.', '!',
            '！', '?', '？', ':', '：', ';', '；', '[', ']', '（',
            '）', '(', ')', '「', '」', '『', '』', '"', '“', '”',
            '\'', '’', '‘', '=', '＝', '-', '－', '—', '―', '_', '＿'
        )
    }
}
