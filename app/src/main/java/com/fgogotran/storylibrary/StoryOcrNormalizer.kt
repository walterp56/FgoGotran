package com.fgogotran.storylibrary

import com.fgogotran.scriptmemory.ScriptMemory
import com.fgogotran.text.KanaFold
import java.security.MessageDigest
import java.text.Normalizer

/**
 * OCR normalization for the downloaded chapter database.
 *
 * This is the app-side half of the `fgogotran-ocr-v3` contract produced by
 * `story_builder/build-story-db.mjs`: the legacy stored key keeps the masculine
 * side of a gender control, the player-name slot keeps a token, ruby readings and
 * emphasis markers are dropped, then NFKC, whitespace, the FGO punctuation set, and
 * bar characters (`― — ─ ━`, the `[line N]` rule the game paints) are removed. Both
 * the builder and this object must change together; a mismatch would silently break
 * exact lookup.
 *
 * `⟦…⟧` marks the words the game draws emphasis dots above. The marks stay in the
 * displayed strings, because the overlay paints the dots from them, but OCR never
 * reads them: [normalize] deletes them before hashing. Packs published before
 * `fgogotran-ocr-v3` kept the marks inside `jp_norm`/`jp_hash`, so [foldKey] strips
 * them as well and the fuzzy path still reaches those older rows.
 *
 * The stored key describes only one of the two renderings a `[&male:female]`
 * row can have. [genderVariants] is the additive API used by the app-side index:
 * the game's OCR sees the rendered side, so both sides must be matchable.
 *
 * A player-name slot (`[%1]`) survives normalization as a `%1` token, which the
 * rendered screen never shows, so those lines are matched through [slotKey] and
 * [slotTemplateKey] instead of the exact hash.
 *
 * A leading `⟬L⟭` / `⟬S⟭` is the row's render size ([DialogueSize]), not text:
 * it is removed before every rule below so a marked row hashes like the plain
 * line the OCR reads.
 */
object StoryOcrNormalizer {
    const val GENDER_MALE = "male"
    const val GENDER_FEMALE = "female"

    /** Several `[&]` controls picked different sides; no single gender describes the row. */
    const val GENDER_MIXED = "mixed"

    private const val MAX_GENDER_CONTROLS = 4
    private const val MAX_GENDER_VARIANTS = 16

    private val genderControl = Regex("\\[&([^:\\]]*):([^\\]]*)\\]")
    private val masterName = Regex("\\[%(\\d+)\\]")
    private val masterNameToken = Regex("%\\d+")
    private val ruby = Regex("〈[^〉]*〉")
    // `⟦…⟧` is the pack's emphasis mark: presentation, not text. OCR never reads it,
    // so it must leave the key or every marked row misses its own capture.
    private val emphasis = Regex("[\\u27E6\\u27E7]")
    private val spaces = Regex("[\\s\\u3000]+")
    // `・` is the source middle dot, but OCR reports the same glyph as the Latin `·` (U+00B7)
    // or a bullet `•` (U+2022) on large spaced-out titles. Both are punctuation and must leave
    // the key, or `蘭丸·X` keeps a fourth character against `蘭丸X` and the exact hash misses.
    private val punctuation =
        Regex("[。、，．,.！？!?…‥・：:；;「」『』（）()\\[\\]［］〈〉《》\\u2015\\u2014\\u2500\\u2501\\u00B7\\u2022]")
    // Subset of [punctuation] that represents FGO `[line N]` horizontal rules (`― — ─ ━`).
    private val lineRuleBars = Regex("[\\u2015\\u2014\\u2500\\u2501]")

    // OCR and the JP source disagree about dash width far more often than about any
    // other character class: NFKC folds `～` (U+FF5E) to ASCII `~` but leaves `〜`
    // (U+301C) untouched, so the exact hash silently misses otherwise identical
    // lines. The same pass folds the long-vowel mark onto the kanji OCR keeps
    // reading it as (`ー` seen as `一`, e.g. `ほーん` captured as `ほ一ん`) and onto
    // ASCII or typographic hyphens (the source `これーーー、` captured as
    // `これ---、`), which is the same glyph with a different dash width.
    private val waveDashes = Regex("[\\u301C\\uFF5E\\u007E\\u223C]")
    private val horizontalBars =
        Regex("[\\u2015\\u2014\\u2500\\u2501\\u2212\\uFF0D\\u002D\\u2010\\u2011\\u2012\\u2013]")
    // A long run of `ー` (`じぃーーーーーーーーーー。`) paints as one continuous bar that OCR
    // often collapses to a single `ー` (`じいー`). Collapsing runs to one mark puts both sides
    // on the same folded key while leaving the exact hash contract untouched.
    private val repeatedLongVowel = Regex("ー{2,}")

    fun normalize(text: String): String = DialogueSize.strip(text)
        .replace(genderControl) { match ->
            match.groupValues[1].ifEmpty { match.groupValues[2] }
        }
        .replace(masterName, "%$1")
        .replace(ruby, "")
        .replace(emphasis, "")
        .let { Normalizer.normalize(it, Normalizer.Form.NFKC) }
        .replace(spaces, "")
        .replace(punctuation, "")

    /** One normalized rendering of a row that carries `[&male:female]` controls. */
    data class GenderVariant(val norm: String, val gender: String)

    /**
     * Every rendering the game can paint for [text], normalized like [normalize].
     *
     * The legacy [normalize] contract keeps the masculine side because the published
     * `jp_norm`/`jp_hash` columns are built that way. OCR, however, sees the rendered
     * side and never the `[&]` markup, so a female player's capture cannot match the
     * masculine hash. This additive API exposes all sides without changing the stored
     * contract; rows without a gender control return an empty list.
     *
     * [gender] is `male`/`female` for a single side and [GENDER_MIXED] when several
     * controls choose different sides. Identical normalized variants collapse to one
     * entry so the indexes never hold duplicates.
     */
    fun genderVariants(text: String): List<GenderVariant> {
        val stripped = DialogueSize.strip(text)
        if (!stripped.contains("[&")) return emptyList()
        val expanded = ArrayList<Pair<String, String>>(MAX_GENDER_VARIANTS)
        expandGender(stripped, "", 0, expanded)
        if (expanded.isEmpty()) return emptyList()
        val variants = LinkedHashMap<String, String>(expanded.size)
        for ((value, gender) in expanded) {
            val norm = normalize(value)
            if (norm.isEmpty()) continue
            val existing = variants[norm]
            variants[norm] = if (existing == null || existing == gender) {
                existing ?: gender
            } else {
                GENDER_MIXED
            }
        }
        return variants.map { (norm, gender) -> GenderVariant(norm, gender) }
    }

    private fun expandGender(
        text: String,
        gender: String,
        controls: Int,
        out: MutableList<Pair<String, String>>
    ) {
        val match = genderControl.find(text)
        if (match == null) {
            out.add(text to gender)
            return
        }
        if (controls >= MAX_GENDER_CONTROLS || out.size >= MAX_GENDER_VARIANTS) return
        val prefix = text.substring(0, match.range.first)
        val suffix = text.substring(match.range.last + 1)
        val male = match.groupValues[1]
        val female = match.groupValues[2]
        expandGender(
            prefix + male + suffix,
            combineGender(gender, GENDER_MALE),
            controls + 1,
            out
        )
        if (out.size >= MAX_GENDER_VARIANTS) return
        expandGender(
            prefix + female + suffix,
            combineGender(gender, GENDER_FEMALE),
            controls + 1,
            out
        )
    }

    private fun combineGender(current: String, branch: String): String = when {
        current.isEmpty() -> branch
        current == branch -> current
        else -> GENDER_MIXED
    }

    /** SHA-1 of [normalize], or an empty string when nothing visible remains. */
    fun hash(text: String): String {
        val normalized = normalize(text)
        if (normalized.isEmpty()) return ""
        return sha1(normalized)
    }

    /**
     * Lookup key for approximate matching: [normalize] with dash width and small
     * katakana folded.
     *
     * The exact [hash] contract is unchanged so already-published databases keep
     * matching; this key is app-side only.
     */
    fun fuzzyKey(text: String): String = foldKey(normalize(text))

    /**
     * Folds a [normalize]d string; exposed so the builder/test side can mirror it.
     *
     * Packs published before `fgogotran-ocr-v3` keep the `⟦…⟧` emphasis marks inside
     * `jp_norm`, so the marks are dropped here too: such a row folds onto the same key
     * as the plain OCR reading, and the fuzzy path still reaches it.
     */
    fun foldKey(normalized: String): String = KanaFold.smallKana(
        normalized
            .replace(emphasis, "")
            .replace(waveDashes, "~")
            .replace(horizontalBars, "ー")
            .replace('一', 'ー')
            .replace(repeatedLongVowel, "ー")
    )

    /**
     * Alternate folded keys for a stored line whose raw text draws `[line N]`
     * horizontal bars (`― — ─ ━`).
     *
     * [normalize] strips those bars, while OCR frequently reads a painted bar as `一`,
     * `ー`, or `-`, which [foldKey] collapses to `ー`. Keeping the bars as `ー` aligns
     * short bar lines such as `―――でも。` with OCR captures like `一でも。` inside a
     * confirmed scene window without widening matching for non-bar lines.
     *
     * Returns an empty list when [jpDialog] has no stripped bar, when removing bars
     * leaves no text (punctuation-only lines stay on the punctuation lookup), or when
     * every bar-preserved key matches the base folded key.
     */
    fun barPreservedFuzzyKeys(jpDialog: String): List<String> {
        if (!lineRuleBars.containsMatchIn(jpDialog)) return emptyList()
        val replaced = jpDialog.replace(lineRuleBars, "ー")
        if (!jpDialog.contains("[&")) {
            val baseNorm = normalize(jpDialog)
            if (baseNorm.isEmpty()) return emptyList()
            val baseKey = foldKey(baseNorm)
            val barKey = fuzzyKey(replaced)
            return if (barKey.isNotEmpty() && barKey != baseKey) listOf(barKey) else emptyList()
        }
        val baseKeys = genderVariants(jpDialog).mapTo(HashSet()) { foldKey(it.norm) }
        if (baseKeys.isEmpty()) return emptyList()
        return genderVariants(replaced)
            .map { foldKey(it.norm) }
            .filter { it.isNotEmpty() && it !in baseKeys }
            .distinct()
    }

    /**
     * Key for a line whose `[%1]` slot the game filled with the player's name.
     *
     * The database stores the source template (`…きた%1でーす`), but OCR reads the
     * rendered line (`…きた九条京香でーす`), so neither [hash] nor [fuzzyKey] can
     * ever match it. Removing the rendered name from the capture puts the capture
     * on the same template as [slotTemplateKey] of the stored row.
     *
     * [playerName] falls back to the name the renderer uses for an unset name, so
     * a default-named player matches too.
     */
    fun slotKey(text: String, playerName: String): String {
        val key = normalize(text)
        val name = normalize(playerName.ifBlank { ScriptMemory.DEFAULT_MASTER_NAME })
        return foldKey(if (name.isEmpty()) key else key.replace(name, ""))
    }

    /** Template side of [slotKey]: the stored `jp_norm` with its `%N` slots removed. */
    fun slotTemplateKey(storedNorm: String): String = foldKey(storedNorm.replace(masterNameToken, ""))

    /**
     * Speaker key for the pack, folded the same way as [fuzzyKey].
     *
     * A name plate is short and read by the same OCR, so it suffers the same small
     * katakana promotion (`カッツ` captured as `カツツ`, `ノッブ` as `ノツブ`). Those
     * names are three characters, below [StoryFuzzyMatcher]'s approximate minimum,
     * so the fold is the only rule that can recover them; the name-box lookup in
     * `Translator.normalizeNameLookup` folds the yōon kana for the same reason.
     */
    fun nameKey(name: String): String = foldKey(normalizeName(name))

    /** Speaker key; NFKC folds full-width punctuation before the exact name lookup. */
    fun normalizeName(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFKC)
        .replace(spaces, "")
        .trim()

    /**
     * Key for a line that has no letters or digits left after [normalize].
     *
     * Ellipsis and shout-only lines (`……`, `！？`, `――`) are real story lines, but
     * [normalize] removes their every character, so they have no hash and used to be
     * unmatchable. The database keeps `jp_dialog`, so those rows are matched on the
     * punctuation itself after the same width folding OCR needs.
     */
    fun visualKey(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(spaces, "")
        .replace(waveDashes, "~")
        .replace(horizontalBars, "ー")
        .trim()

    fun sha1(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
