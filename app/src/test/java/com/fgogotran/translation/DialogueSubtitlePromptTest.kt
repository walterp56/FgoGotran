package com.fgogotran.translation

import java.io.File
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DialogueSubtitlePromptTest {
    private val builder = PromptBuilder()

    @Test fun `unnamed character speech is not classified as narration in any target`() {
        for (target in listOf("zh-Hans", "zh-Hant", "en")) {
            val context = builder.buildPromptContext(PromptOutputFormat.PLAIN_TEXT, "私はククルカン。",
                targetLanguage = target, requestVoiceHint = true,
                promptProfile = TranslationPromptProfile.DIALOGUE_SUBTITLE)
            val prompt = builder.buildSystemPrompt(context)
            assertTrue(prompt.contains("These are spoken character lines"))
            assertTrue(prompt.contains("do not guess the speaker"))
            assertFalse(prompt.contains("No speaker detected"))
            assertFalse(prompt.contains("short and punchy"))
            assertFalse(prompt.contains("battle subtitles"))
            assertFalse(context.requestVoiceHint)
            assertFalse(context.isUnattributedDialogue)
            assertTrue(prompt.contains("Use glossary targets exactly"))
        }
    }

    @Test fun `conditional ruby and grammar rules remain available without battle restrictions`() {
        val context = builder.buildPromptContext(PromptOutputFormat.PLAIN_TEXT, "全て遠き理想郷〈アヴァロン〉を守る。",
            forceRuby = true, promptProfile = TranslationPromptProfile.DIALOGUE_SUBTITLE)
        assertTrue(context.hasRuby)
        assertTrue(builder.buildSystemPrompt(context).contains("base〈ruby〉"))
    }

    @Test fun `playback keeps earlier Japanese and pairs translations by capture order`() {
        val playback = DialogueSubtitlePlaybackContext()
        val opening = playback.capture("私はククルカン。")
        val second = playback.capture("えーーと……")
        val third = playback.capture("なんだっけ？")
        val referencesForFourth = playback.previousEntries()
        playback.capture("ま、いいですよね。")
        playback.complete(third, TranslateResult("是什麼來著？", "deepseek", false))
        playback.complete(second, TranslateResult("untrusted", "deepseek", false, trustedForContext = false))
        playback.complete(opening, TranslateResult("我是庫庫爾坎。", "deepseek", false))
        val references = referencesForFourth.map { DialogueSubtitleReference(it.japanese, it.translation) }
        assertEquals(listOf(
            DialogueSubtitleReference("私はククルカン。", "我是庫庫爾坎。"),
            DialogueSubtitleReference("えーーと……"),
            DialogueSubtitleReference("なんだっけ？", "是什麼來著？")
        ), references)
        assertEquals("", buildDialogueSubtitleReferencePrompt(emptyList()))
        val prompt = buildDialogueSubtitleReferencePrompt(references)
        assertTrue(prompt.contains("Translate only the current Japanese"))
        assertTrue(prompt.contains("Japanese: 私はククルカン。\nTranslation: 我是庫庫爾坎。"))
        assertFalse(prompt.contains("untrusted"))
        assertFalse(prompt.contains("ま、いいですよね。"))
    }

    @Test fun `late results inform queued lines from the same playback only`() {
        val playback = DialogueSubtitlePlaybackContext()
        val first = playback.capture("私はククルカン。")
        val referencesForLastLine = playback.previousEntries()
        playback.capture("これからよろしくお願いします。")
        playback.clear()
        assertTrue(playback.previousEntries().isEmpty())
        val next = playback.capture("私は謎のアイドルX・オルタ。")
        playback.complete(first, TranslateResult("我是庫庫爾坎。", "deepseek", false))
        playback.complete(next, TranslateResult("failed", "deepseek", false, isFailure = true))
        assertEquals(first, referencesForLastLine.single())
        assertEquals("我是庫庫爾坎。", referencesForLastLine.single().translation)
        assertEquals(listOf(next), playback.previousEntries())
        assertNull(next.translation)
    }

    @Test fun `long playback keeps all earlier Japanese and translations in order`() {
        val playback = DialogueSubtitlePlaybackContext()
        val sources = listOf("始".repeat(40), "旧".repeat(160), "長".repeat(400), "新".repeat(160))
        val translations = listOf("甲".repeat(300), "乙".repeat(250), "丙".repeat(600), "丁")
        for ((source, translation) in sources.zip(translations)) {
            val entry = playback.capture(source)
            playback.complete(entry, TranslateResult(translation, "deepseek", false))
        }
        val references = playback.previousEntries().map { DialogueSubtitleReference(it.japanese, it.translation) }
        assertEquals(sources, references.map { it.japanese })
        val prompt = buildDialogueSubtitleReferencePrompt(references)
        val positions = sources.zip(translations).map { (source, translation) ->
            prompt.indexOf("Japanese: $source\nTranslation: $translation")
        }
        assertTrue(positions.first() >= 0)
        assertTrue(positions.zipWithNext().all { (left, right) -> left < right })
    }

    @Test fun `spoken cache namespace is independent of battle and general in each target`() {
        for (target in listOf("zh-Hans", "zh-Hant", "en")) {
            val version = PromptBuilder.dialogueSubtitlePromptVersion(target)
            assertNotEquals(PromptBuilder.promptVersionFor(target, false), version)
            assertNotEquals(PromptBuilder.promptVersionFor(target, true), version)
            assertTrue(version.contains("v4-playback-context"))
        }
    }

    @Test fun `wrapped spoken request translates connected speech with an ordered row contract`() {
        val rows = listOf("これからたくさん、貴方たちの文化を学ばせて", "いただきます♡")
        val request = builder.buildDialogueSubtitleRowsPrompt(rows)
        assertTrue(rows.all(request::contains))
        assertTrue(request.contains("connected speech, not separate sentences"))
        assertTrue(request.contains("exactly 2 nonempty translation strings"))
        assertTrue(request.contains("one corresponding fragment per row"))
        assertTrue(request.contains("including repetition present in the source"))
        assertTrue(request.contains("Do not introduce duplicate content."))
        assertFalse(request.contains("do not repeat overlapping meaning"))
        assertFalse(request.contains("concise"))
        for (target in listOf("zh-Hans", "zh-Hant", "en")) {
            val context = builder.buildPromptContext(PromptOutputFormat.JSON_ARRAY, rows.joinToString("\n"),
                targetLanguage = target, promptProfile = TranslationPromptProfile.DIALOGUE_SUBTITLE)
            val system = builder.buildSystemPrompt(context)
            assertTrue(system.contains("JSON array"))
            assertTrue(system.contains("These are spoken character lines"))
            assertFalse(system.contains("No speaker detected"))
        }
    }

    @Test fun `canonical row output survives cache and rejects missing or invented alignment`() {
        for (rows in listOf(listOf("學習你們的文化", "今後請多指教♡"),
            listOf("学习你们的文化", "今后请多指教♡"), listOf("I will learn about", "your culture♡"))) {
            val json = Json.parseToJsonElement(rows.joinToString(prefix = "[\"", postfix = "\"]", separator = "\",\""))
            val parsed = GeneralTranslationResponseContract.parseStrings(json, 2)
            assertEquals(rows, dialogueSubtitleTranslatedRows(parsed.joinToString("\n"), 2))
            assertEquals(rows, dialogueSubtitleTranslatedRows(parsed.joinToString("\r\n"), 2))
        }
        assertNull(dialogueSubtitleTranslatedRows("One whole translated sentence", 2))
        assertNull(dialogueSubtitleTranslatedRows("one\n\nthree", 3))
        assertNull(dialogueSubtitleTranslatedRows("one\ntwo\nthree", 2))
        assertNull(dialogueSubtitleTranslatedRows("", 1))
        assertEquals(listOf("one wrapped sentence"), dialogueSubtitleTranslatedRows("one\nwrapped sentence", 1))
        assertFailsWith<IllegalArgumentException> {
            GeneralTranslationResponseContract.parseStrings(Json.parseToJsonElement("[\"one\"]"), 2)
        }
    }

    @Test fun `row alignment applies to prompt retry cache and target output without enabling Crop`() {
        val translator = listOf(File("src/main/java/com/fgogotran/translation/Translator.kt"),
            File("app/src/main/java/com/fgogotran/translation/Translator.kt")).first(File::isFile).readText()
        assertTrue(translator.contains("subtitleRowCount = alignedSubtitleRows"))
        assertTrue(translator.contains("sanitizeDialogueSubtitleCacheRows(sourceText, cachedText"))
        assertTrue(translator.contains("sanitizeDialogueSubtitleCacheRows(normalizedText, translatedText"))
        assertTrue(translator.contains(".forTargetLocale(config, punctuationSourceText).withDialogueSubtitleRows(subtitleRowCount)"))
        assertTrue(translator.contains("else if (alignedSubtitleRows == 0)"))
    }
}
