package com.fgogotran.translation

import com.fgogotran.terminology.CharacterNameEntity
import com.fgogotran.terminology.TermEntity
import com.fgogotran.text.EmphasisText
import java.text.Normalizer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class GlossaryOcrEdit(val start: Int, val before: String, val after: String, val canonical: String)
internal data class GlossaryOcrCorrection(val text: String, val edits: List<GlossaryOcrEdit> = emptyList()) {
    val changed: Boolean get() = edits.isNotEmpty()
}

internal fun glossaryOcrCachePolicy(vararg corrections: GlossaryOcrCorrection?): String =
    if (corrections.any { it?.changed == true }) GlossaryOcrCorrector.CACHE_POLICY else ""

/** Empty policy must preserve every pre-existing cache key byte for byte. */
internal fun extendGlossaryOcrCacheMaterial(material: List<String>, policy: String): List<String> =
    if (policy.isBlank()) material else material + "ocr=$policy"

/** Immutable, dictionary-bounded one-glyph fallback. Never changes raw OCR or invents name parts. */
internal class GlossaryOcrCorrector(characters: List<CharacterNameEntity>, terms: List<TermEntity>) {
    private data class Form(val text: String, val owner: String)
    private data class Candidate(val owner: String, val offset: Int, val replacement: Char)
    private class Index(forms: List<Form>, minimum: Int) {
        val exact = forms.map { it.text }.filter(String::isNotBlank).toSet()
        val exactBuckets = exact.groupBy { it.first() }.mapValues { (_, forms) -> forms.sortedByDescending(String::length) }
        val variants: Map<String, Candidate?>
        val buckets: Map<Char, List<String>>
        init {
            val generated = mutableMapOf<String, MutableSet<Candidate>>()
            for (form in forms) {
                val text = form.text
                if (text.length !in minimum..MAX_LENGTH) continue
                val dash = text.indexOf('-')
                val latinPrefix = dash > 0 && text.substring(0, dash).all(::isAsciiLetter) &&
                    text.getOrNull(dash + 1)?.let(::isKatakana) == true
                val start = if (latinPrefix) dash + 1 else 0
                if (!text.substring(start).all(::isCanonicalWordChar)) continue

                fun addVariant(index: Int, misread: Char) {
                    val variant = text.replaceRange(index, index + 1, misread.toString())
                    generated.getOrPut(variant) { linkedSetOf() }.add(Candidate(form.owner, index, text[index]))
                }

                if (latinPrefix) {
                    addVariant(dash, 'ー')
                    addVariant(dash, '一')
                }
                for (index in start until text.length) {
                    val char = text[index]
                    CONFUSABLES[char]?.let { addVariant(index, it) }
                    if (char == 'ー' && index > start && isKatakana(text[index - 1])) addVariant(index, '一')
                }
            }
            variants = generated.mapValues { (_, candidates) -> candidates.singleOrNull() }
            buckets = variants.keys.groupBy { it.first() }.mapValues { (_, keys) -> keys.sortedByDescending(String::length) }
        }
    }

    private val names = Index(characters.flatMap { row ->
        forms(row.jpName, row.aliases)
    }, 3)
    private val words = Index(terms.flatMap { row -> forms(row.jpTerm, row.aliases) }, 4)

    fun correctName(text: String, playerName: String = ""): GlossaryOcrCorrection {
        if (EmphasisText.has(text) || text.contains('〈')) return GlossaryOcrCorrection(text)
        val key = NameBoxLookupPolicy.lookupKey(text)
        if (key in names.exact || key == NameBoxLookupPolicy.lookupKey(playerName)) return GlossaryOcrCorrection(text)
        // Per-character normalization keeps indices aligned. Multi-codepoint compositions are
        // left alone, even if whole-string NFKC could have made a match.
        val view = searchView(text)
        val start = view.indexOfFirst { !it.isWhitespace() }.takeIf { it >= 0 } ?: return GlossaryOcrCorrection(text)
        val end = view.indexOfLast { !it.isWhitespace() } + 1
        val candidate = names.variants[view.substring(start, end)] ?: return GlossaryOcrCorrection(text)
        val edit = candidate.edit(text, start)
        return GlossaryOcrCorrection(text.replaceRange(edit.start, edit.start + 1, edit.after), listOf(edit))
    }

    fun correctText(text: String, playerName: String = ""): GlossaryOcrCorrection {
        val edits = mutableListOf<GlossaryOcrEdit>()
        val parsed = EmphasisText.decode(text)
        val corrected = run {
            val plain = parsed.text
            val view = searchView(plain)
            val protected = BooleanArray(plain.length)
            fun protect(start: Int, end: Int) { for (i in start until end) protected[i] = true }
            // Ruby readings and configured player literals are not glossary repair targets.
            RUBY.findAll(plain).forEach { protect(it.range.first, it.range.last + 1) }
            if (playerName.isNotBlank()) {
                val player = searchView(playerName)
                var at = view.indexOf(player)
                while (at >= 0) { protect(at, at + player.length); at = view.indexOf(player, at + 1) }
            }
            for (at in view.indices) for (literal in words.exactBuckets[view[at]].orEmpty()) {
                val end = at + literal.length
                if (view.startsWith(literal, at) && boundary(view, at, end)) protect(at, end)
            }
            val output = StringBuilder(plain)
            var at = 0
            while (at < view.length) {
                val matched = words.buckets[view[at]].orEmpty().firstOrNull { variant ->
                    val end = at + variant.length
                    view.startsWith(variant, at) && boundary(view, at, end)
                }
                if (matched == null) { at++; continue }
                val candidate = words.variants[matched]
                val editAt = candidate?.let { at + it.offset }
                val end = at + matched.length
                if (candidate != null && editAt != null && !protected[editAt] &&
                    !couldEndInNumber(view, editAt, end, candidate.replacement)) {
                    val edit = candidate.edit(plain, at)
                    output.replace(edit.start, edit.start + 1, edit.after)
                    edits += edit
                }
                // A rejected longest match must never fall back to a shorter name part.
                at = end
            }
            output.toString()
        }
        // Every edit is one UTF-16 unit for one unit, so annotation offsets are exact.
        // Do not use generic edit-distance remapping, which can discard ambiguous ranges.
        return GlossaryOcrCorrection(if (edits.isEmpty()) text else EmphasisText.encode(corrected, parsed.ranges), edits)
    }

    // The matched variant supplies the only changed offset in the length-preserving search view.
    private fun Candidate.edit(text: String, start: Int): GlossaryOcrEdit =
        GlossaryOcrEdit(start + offset, text[start + offset].toString(), replacement.toString(), owner)

    companion object {
        const val CACHE_POLICY = "ocr-glossary-v3"
        private const val MAX_LENGTH = 64
        private val CONFUSABLES = mapOf('ニ' to '二', 'ロ' to '口', 'エ' to '工', 'カ' to '力',
            'タ' to '夕', 'ト' to '卜', 'ヘ' to 'へ',
            // OCR promotes a small kana to its full-size form (ジャンヌ read as ジヤンヌ),
            // so a known form is repaired back the same way a katakana read as kanji is.
            'ョ' to 'ヨ', 'ッ' to 'ツ', 'ャ' to 'ヤ', 'ュ' to 'ユ')
        private val RUBY = Regex("〈[^〉]*〉")
        fun mightNeedCorrection(text: String): Boolean = text.indices.any { index ->
            val char = text[index]
            char in CONFUSABLES.values || when (char) {
                '一', 'ー', 'ｰ' -> {
                    val left = text.getOrNull(index - 1)
                    val right = text.getOrNull(index + 1)
                    (char == '一' && isOcrKatakana(left)) ||
                        (left != null && (isAsciiLetter(left) || left in 'Ａ'..'Ｚ' || left in 'ａ'..'ｚ') &&
                            isOcrKatakana(right))
                }
                else -> false
            }
        }
        private fun forms(source: String, aliases: String?): List<Form> {
            val owner = NameBoxLookupPolicy.lookupKey(source)
            return (listOf(source) + NameBoxLookupPolicy.storedAliases(aliases)).map {
                Form(NameBoxLookupPolicy.lookupKey(it), owner)
            }.filter { it.text.isNotBlank() }.distinct()
        }
        private fun searchView(text: String): String = text.map { char ->
            Normalizer.normalize(char.toString(), Normalizer.Form.NFKC).singleOrNull() ?: char
        }.joinToString("")
        private fun isAsciiLetter(char: Char): Boolean = char in 'A'..'Z' || char in 'a'..'z'
        private fun isKatakana(char: Char): Boolean = char in '\u30A1'..'\u30FA'
        private fun isOcrKatakana(char: Char?): Boolean = char != null &&
            (isKatakana(char) || char in '\uFF66'..'\uFF9D' || char in '\u31F0'..'\u31FF')

        private fun isCanonicalWordChar(char: Char): Boolean = isKatakana(char) || char == 'ー' ||
            char in "・· ＝=／/＆&－-"
        private fun isWordChar(char: Char?): Boolean = char != null &&
            (isOcrKatakana(char) || char == 'ー' || char in CONFUSABLES.values ||
                isAsciiLetter(char) || char in '0'..'9')

        private fun boundary(text: String, start: Int, end: Int): Boolean {
            val right = text.getOrNull(end)
            // へ can be a real particle at the end of a term or misread ヘ inside a longer word.
            return !isWordChar(text.getOrNull(start - 1)) &&
                (!isWordChar(right) || (right == 'へ' && !isWordChar(text.getOrNull(end + 1))))
        }

        private fun couldEndInNumber(text: String, editAt: Int, end: Int, replacement: Char): Boolean {
            if (editAt != end - 1 || replacement != 'ー' || text[editAt] != '一') return false
            val next = text.getOrNull(end) ?: return false
            // A final 一 before a counter can be a real numeral. Allow ordinary particles.
            if (text.startsWith("さん", end) || text.startsWith("さま", end) ||
                text.startsWith("ちゃん", end) || next in "君氏様") return false
            return next in '\u3400'..'\u9FFF' || (next in 'ぁ'..'ゖ' && next !in "はがをにでともへやのよね")
        }
    }
}

/** Same generation guard as the character snapshot: never publish an index built across reloads. */
internal class GlossaryOcrCorrectorCache(
    private val loadCharacters: suspend () -> List<CharacterNameEntity>,
    private val loadTerms: suspend () -> List<TermEntity>
) {
    private val lock = Any()
    private val loading = Mutex()
    private var generation = Any()
    private var cached: GlossaryOcrCorrector? = null

    fun clear() = synchronized(lock) { generation = Any(); cached = null }
    suspend fun snapshot(): GlossaryOcrCorrector {
        while (true) {
            synchronized(lock) { cached?.let { return it } }
            val result = loading.withLock {
                val token = synchronized(lock) { cached?.let { return@withLock it }; generation }
                val characters = loadCharacters()
                val terms = loadTerms()
                val candidate = GlossaryOcrCorrector(characters, terms)
                synchronized(lock) {
                    if (token === generation) { cached = candidate; candidate } else null
                }
            }
            if (result != null) return result
        }
    }
}
