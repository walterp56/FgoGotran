package com.fgogotran.translation

import com.fgogotran.terminology.CharacterNameEntity
import com.fgogotran.terminology.TermEntity
import com.fgogotran.text.EmphasisRange
import com.fgogotran.text.EmphasisText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class GlossaryOcrCorrectorTest {
    private val examples = listOf("二キチッチ" to "ニキチッチ", "口ビンフッド" to "ロビンフッド",
        "工ミヤ" to "エミヤ", "力ーマ" to "カーマ", "夕マモキャット" to "タマモキャット",
        "アス卜ルフォ" to "アストルフォ", "へクトール" to "ヘクトール")
    private val rows = examples.map { (_, name) -> CharacterNameEntity(jpName = name, cnName = name,
        enName = name, gender = "女性") }
    private fun corrector(characters: List<CharacterNameEntity> = rows) = GlossaryOcrCorrector(characters,
        characters.map { TermEntity(jpTerm = it.jpName, cnTerm = it.cnName, category = "character", aliases = it.aliases) })

    @Test fun `seven one glyph confusions correct complete visible names`() {
        val matcher = corrector()
        for ((bad, good) in examples) {
            assertEquals(good, matcher.correctName(bad).text)
            assertEquals(1, matcher.correctName(bad).edits.size)
            assertFalse(matcher.correctName(good).changed)
        }
    }

    @Test fun `embedded words keep boundaries and conservatively require four characters`() {
        val matcher = corrector()
        assertEquals("ニキチッチさん、ロビンフッド！", matcher.correctText("二キチッチさん、口ビンフッド！").text)
        for (source in listOf("工ミヤ", "力ーマ", "二キチッチャ", "二キチッチ二", "ア二キチッチ")) {
            assertEquals(source, matcher.correctText(source).text)
        }
    }

    @Test fun `mixed names recover only a dash that completes a known surface`() {
        val olga = CharacterNameEntity(jpName = "Ｕ－オルガマリー", cnName = "U－奥尔加玛丽")
        val flare = CharacterNameEntity(jpName = "Ｅ－フレアマリー", cnName = "E－火玛丽")
        val matcher = corrector(listOf(olga, flare))
        for (source in listOf("Uーオルガマリー", "U一オルガマリー", "Ｕｰオルガマリー")) {
            val result = matcher.correctName(source)
            assertTrue(GlossaryOcrCorrector.mightNeedCorrection(source))
            assertEquals("U-オルガマリー", NameBoxLookupPolicy.lookupKey(result.text))
            assertEquals(1, result.edits.single().start)
            assertEquals(olga.cnName, NameBoxLookupPolicy.findTranslation(result.text, listOf(olga), false))
        }
        assertEquals("E-フレアマリーへ向かう", matcher.correctText("E一フレアマリーへ向かう").text)
        for (literal in listOf("U-オルガマリー", "Wーオルガマリー", "Uーオルガマリー（？）", "Uーオルガマリーたち")) {
            assertFalse(matcher.correctName(literal).changed, literal)
        }
        assertFalse(matcher.correctText("QUーオルガマリー").changed)
        assertFalse(GlossaryOcrCorrector.mightNeedCorrection("オルガマリー、ストーム・ボーダー"))

        val literal = CharacterNameEntity(jpName = "Uーオルガマリー", cnName = "自訂")
        val withExact = corrector(listOf(literal, olga))
        assertFalse(withExact.correctName(literal.jpName).changed)
        assertFalse(withExact.correctText("${literal.jpName}です。").changed)
    }

    @Test fun `name and term lookup recover migrated spellings without OCR aliases`() {
        val caenis = CharacterNameEntity(jpName = "カイニス", cnName = "凯妮斯")
        val nikitich = CharacterNameEntity(jpName = "ドブルイニャ・ニキチッチ", cnName = "多布雷尼亚·尼基季奇",
            aliases = "ドブルイニャニキチッチ")
        val olga = CharacterNameEntity(jpName = "オルガマリー", cnName = "奥尔加玛丽")
        val names = listOf(caenis, nikitich, olga)
        val terms = listOf(
            TermEntity(jpTerm = "カルデニア", cnTerm = "迦勒迪尼亚", category = "place"),
            TermEntity(jpTerm = "ボーダー", cnTerm = "Border", category = "place"),
            TermEntity(jpTerm = "ストーム・ボーダー", cnTerm = "Storm Border", category = "place", aliases = "ストームボーダー"),
            TermEntity(jpTerm = "シャドウ・ボーダー", cnTerm = "Shadow Border", category = "place", aliases = "シャドウボーダー")
        )
        val matcher = GlossaryOcrCorrector(names, terms)
        for ((misread, name) in listOf("力イニス" to caenis, "ドブルイニャ・二キチッチ" to nikitich,
            "ドブルイニャ二キチッチ" to nikitich, "オルガマリ一" to olga)) {
            val fixed = matcher.correctName(misread)
            assertTrue(fixed.changed, misread)
            assertEquals(name.cnName, NameBoxLookupPolicy.findTranslation(fixed.text, names, false))
        }
        for ((misread, spelling) in listOf("カルデ二ア" to "カルデニア", "ボーダ一" to "ボーダー",
            "ストーム・ボーダ一" to "ストーム・ボーダー", "ストームボーダ一" to "ストームボーダー",
            "シャドウ・ボーダ一" to "シャドウ・ボーダー", "シャドウボーダ一" to "シャドウボーダー")) {
            assertEquals("${spelling}へ向かう", matcher.correctText("${misread}へ向かう").text)
        }
        for (literal in listOf("一人", "第一", "ボーダ一人", "ボーダ一つ", "ボーダ一か月", "カルデ二アへリ")) {
            assertFalse(matcher.correctText(literal).changed, literal)
        }
        assertEquals("ストーム・ボーダーが来た", matcher.correctText("ス卜ーム・ボーダーが来た").text)
        assertFalse(matcher.correctText("ス卜ーム・ボーダーが来た", playerName = "ス卜ーム").changed)
    }

    @Test fun `whole labels do not drop state punctuation or fabricate parts`() {
        val matcher = corrector()
        for (source in listOf("二キチッチ（偽）", "二キチッチさん", "二キチッチ？", "二キチッチ1", "二キチッチ・何者")) {
            assertEquals(source, matcher.correctName(source).text)
        }
        val fullOnly = corrector(listOf(CharacterNameEntity(jpName = "ドブルイニャ・ニキチッチ", cnName = "全名")))
        assertFalse(fullOnly.correctName("二キチッチ").changed)
        assertEquals("ニキチッチ", matcher.correctName("二キチッチ").text)
    }

    @Test fun `explicit stored forms and local literals always beat correction`() {
        val custom = CharacterNameEntity(jpName = "二キチッチ", cnName = "自訂")
        val matcher = corrector(listOf(custom) + rows)
        assertFalse(matcher.correctName("二キチッチ").changed)
        assertFalse(matcher.correctText("二キチッチです。").changed)
        assertEquals("自訂", NameBoxLookupPolicy.findTranslation("二キチッチ", listOf(custom) + rows, false))
    }

    @Test fun `configured player name remains literal even inside a longer sentence`() {
        assertEquals("二キチッチ", corrector().correctName("二キチッチ", "二キチッチ").text)
        assertEquals("二キチッチさんとニキチッチ。",
            corrector().correctText("二キチッチさんとニキチッチ。", "二キチッチ").text)
    }

    @Test fun `promoted small kana is repaired back inside known forms`() {
        val matcher = corrector()
        assertEquals("ニキチッチ", matcher.correctName("ニキチツチ").text)
        assertEquals("ロビンフッド", matcher.correctName("ロビンフツド").text)
        assertEquals("ニキチッチとロビンフッド。", matcher.correctText("ニキチツチとロビンフツド。").text)

        val term = TermEntity(jpTerm = "ジャンヌ・ダルク", cnTerm = "貞德", category = "character")
        val withTerm = GlossaryOcrCorrector(emptyList(), listOf(term))
        assertEquals("ジャンヌ・ダルク", withTerm.correctText("ジヤンヌ・ダルク").text)
        assertEquals("ジャンヌ・ダルクとジヤンヌ。", withTerm.correctText("ジヤンヌ・ダルクとジヤンヌ。").text)
    }

    @Test fun `ordinary kanji short labels and two mistakes remain unchanged`() {
        for (source in listOf("二人", "第二", "魔力", "工房", "入口", "二世", "二キチツチ", "工ミャ", "シツソン", "ー一")) {
            assertFalse(corrector().correctText(source).changed, source)
            assertFalse(corrector().correctName(source).changed, source)
        }
    }

    @Test fun `ambiguous aliases are refused and JSON alias commas stay literal`() {
        val a = CharacterNameEntity(jpName = "マシュ", cnName = "甲", aliases = "[\"ニキチッチ\",\"別名,その二\"]")
        val b = CharacterNameEntity(jpName = "ロビンフッド", cnName = "乙", aliases = "ニキチッチ")
        for (matcher in listOf(corrector(listOf(a, b)), corrector(listOf(b, a)))) {
            assertFalse(matcher.correctName("二キチッチ").changed)
            assertFalse(matcher.correctText("二キチッチさん").changed)
        }
        assertFalse(corrector(listOf(a)).correctName("その二").changed)
    }

    @Test fun `ruby reading emphasis ranges newline and raw source survive`() {
        val raw = "二キチッチ〈二キチッチ〉！\n口ビンフッド。"
        val marked = EmphasisText.encode(raw, listOf(EmphasisRange(0, 5)))
        val result = corrector().correctText(marked)
        assertEquals("ニキチッチ〈二キチッチ〉！\nロビンフッド。", EmphasisText.plain(result.text))
        assertEquals(EmphasisText.decode(marked).ranges, EmphasisText.decode(result.text).ranges)
        assertEquals("二キチッチ〈二キチッチ〉！\n口ビンフッド。", raw)
    }

    @Test fun `aliases preserve their surface instead of expanding to full canonical name`() {
        val row = CharacterNameEntity(jpName = "ドブルイニャ・ニキチッチ", cnName = "全名", aliases = "ニキチッチ")
        val result = corrector(listOf(row)).correctName(" 二キチッチ　")
        assertEquals(" ニキチッチ　", result.text)
        assertEquals(row.jpName, result.edits.single().canonical)
    }

    @Test fun `one character emphasis and long annotated inputs retain exact offsets`() {
        for (prefix in listOf("", "あ".repeat(1_100))) {
            val source = prefix + "二キチッチ。"
            val ranges = listOf(EmphasisRange(prefix.length, prefix.length + 1))
            val result = corrector().correctText(EmphasisText.encode(source, ranges))
            assertEquals(prefix + "ニキチッチ。", EmphasisText.plain(result.text))
            assertEquals(ranges, EmphasisText.decode(result.text).ranges)
        }
    }

    @Test fun `cache policy changes only corrected requests`() {
        val material = listOf("existing", "key", "")
        assertSame(material, extendGlossaryOcrCacheMaterial(material, glossaryOcrCachePolicy(corrector().correctName("ニキチッチ"))))
        val policy = glossaryOcrCachePolicy(null, corrector().correctName("二キチッチ"))
        assertEquals("ocr-glossary-v3", policy)
        assertEquals(material + "ocr=ocr-glossary-v3", extendGlossaryOcrCacheMaterial(material, policy))
    }

    @Test fun `snapshot is reused and invalidation reloads local overrides`() = runBlocking {
        var loads = 0
        var active = rows
        val cache = GlossaryOcrCorrectorCache({ loads++; active }, { emptyList() })
        val first = cache.snapshot()
        assertSame(first, cache.snapshot()); assertEquals(1, loads)
        active = listOf(CharacterNameEntity(jpName = "二キチッチ", cnName = "自訂")) + rows
        cache.clear()
        assertFalse(cache.snapshot().correctName("二キチッチ").changed)
        assertEquals(2, loads)
    }

    @Test fun `reload during construction cannot publish the old snapshot`() = runBlocking {
        val started = CompletableDeferred<Unit>(); val resume = CompletableDeferred<Unit>()
        var loads = 0
        val cache = GlossaryOcrCorrectorCache({
            if (++loads == 1) { started.complete(Unit); resume.await(); rows }
            else listOf(CharacterNameEntity(jpName = "二キチッチ", cnName = "自訂")) + rows
        }, { emptyList() })
        val pending = async { cache.snapshot() }
        started.await(); cache.clear(); resume.complete(Unit)
        assertFalse(pending.await().correctName("二キチッチ").changed)
        assertEquals(2, loads)
    }
}
