package com.fgogotran.translation

import com.fgogotran.text.EmphasisRange
import com.fgogotran.text.EmphasisText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeneralTranslationResponseContractTest {
    private val hintContext = VoiceHintContext(
        voiceNames = listOf("zh-CN-Xiaoxiao2:DragonHDFlashLatestNeural"),
        allowedStyles = listOf("anxious", "whispering")
    )

    @Test
    fun `batch strings preserve literal primitive words and punctuation`() {
        val strings = GeneralTranslationResponseContract.parseStrings(
            Json.parseToJsonElement("""[" null ","true","42","……？！","  台詞。  "]"""),
            expectedCount = 5
        )
        assertEquals(listOf("null", "true", "42", "……？！", "台詞。"), strings)
        assertEquals(emptyList(), GeneralTranslationResponseContract.parseStrings(
            Json.parseToJsonElement("[]"), expectedCount = 0
        ))
    }

    @Test
    fun `batch rejects non arrays and incorrect item counts`() {
        for (raw in listOf("null", "true", "42", "\"台詞\"", "{}")) {
            assertFailsWith<IllegalArgumentException>(raw) {
                GeneralTranslationResponseContract.parseStrings(Json.parseToJsonElement(raw), 1)
            }
        }
        for (raw in listOf("[]", "[\"一\",\"二\"]")) {
            assertFailsWith<IllegalArgumentException>(raw) {
                GeneralTranslationResponseContract.parseStrings(Json.parseToJsonElement(raw), 1)
            }
        }
    }

    @Test
    fun `batch rejects non string and blank items`() {
        for (raw in invalidStringValues) {
            assertFailsWith<IllegalArgumentException>(raw) {
                GeneralTranslationResponseContract.parseStrings(
                    Json.parseToJsonElement("[$raw]"), expectedCount = 1
                )
            }
        }
    }

    @Test
    fun `full scene parses exact requested text fields and tolerates unknown keys`() {
        val fields = parseScene("""{
            "name":"  角色  ","dialogue":"  ……？！  ","choices":[" null ","true","42"],
            "unknown":{"nested":true},"styles":["anxious"]
        }""", expectName = true, expectDialogue = true, expectedChoiceCount = 3)
        assertEquals(GeneralSceneTextFields("角色", "……？！", listOf("null", "true", "42")), fields)
    }

    @Test
    fun `requested scene fields reject missing non string and blank values`() {
        for (field in listOf("name", "dialogue")) {
            assertFailsWith<IllegalArgumentException>("missing $field") {
                parseScene("{}", expectName = field == "name", expectDialogue = field == "dialogue")
            }
            for (raw in invalidStringValues) {
                assertFailsWith<IllegalArgumentException>("$field=$raw") {
                    parseScene("""{"$field":$raw}""",
                        expectName = field == "name", expectDialogue = field == "dialogue")
                }
            }
        }
    }

    @Test
    fun `compact scene permits missing or null unrequested text fields`() {
        for (raw in listOf(
            """{"dialogue":"台詞。"}""",
            """{"name":null,"dialogue":"台詞。","choices":[]}"""
        )) {
            assertEquals(GeneralSceneTextFields(null, "台詞。", emptyList()),
                parseScene(raw, expectDialogue = true))
        }
        assertEquals(GeneralSceneTextFields("角色", null, emptyList()),
            parseScene("""{"name":"角色","dialogue":null}""", expectName = true))
        assertEquals(GeneralSceneTextFields(null, null, listOf("選項")),
            parseScene("""{"choices":["選項"]}""", expectedChoiceCount = 1))
    }

    @Test
    fun `unrequested scene text fields must be missing or null`() {
        for (field in listOf("name", "dialogue")) {
            for (raw in invalidStringValues.filterNot { it == "null" } + "\"unexpected\"") {
                assertFailsWith<IllegalArgumentException>("$field=$raw") {
                    parseScene("""{"$field":$raw}""")
                }
            }
        }
    }

    @Test
    fun `scene choices enforce arrays exact counts and nonempty strings`() {
        assertFailsWith<IllegalArgumentException> {
            parseScene("{}", expectedChoiceCount = 1)
        }
        for (raw in listOf("null", "true", "42", "\"選項\"", "{}", "[]", "[\"一\",\"二\"]")) {
            assertFailsWith<IllegalArgumentException>(raw) {
                parseScene("""{"choices":$raw}""", expectedChoiceCount = 1)
            }
        }
        for (raw in invalidStringValues) {
            assertFailsWith<IllegalArgumentException>(raw) {
                parseScene("""{"choices":[$raw]}""", expectedChoiceCount = 1)
            }
        }
        for (raw in listOf("null", "{}", "\"\"", "[\"unexpected\"]")) {
            assertFailsWith<IllegalArgumentException>(raw) {
                parseScene("""{"choices":$raw}""", expectedChoiceCount = 0)
            }
        }
    }

    @Test
    fun `malformed optional voice hints cannot invalidate parsed translation`() {
        val malformedHints = listOf(
            "null", "[]", "42", "\"Exasperated, scolding tone\"", "{}",
            """{"styles":[{},null,5],"rate":{},"pitch":[],"pause":true}"""
        )
        for (raw in malformedHints) {
            val response = sceneObject("""{"dialogue":"台詞。","voice_hint":$raw}""")
            assertEquals(GeneralSceneTextFields(null, "台詞。", emptyList()),
                GeneralTranslationResponseContract.parseScene(response, false, true, 0))
            assertNull(parseVoiceLineHint(response["voice_hint"], hintContext), raw)
        }

        val response = sceneObject("""{
            "name":"角色","dialogue":"台詞。","choices":["選項"],"voice_hint":{
                "styles":[{},null,5,"anxious"],"rate":{},"pitch":[],"pause":true,
                "intensity":[],"confidence":{}
            }
        }""")
        assertEquals(GeneralSceneTextFields("角色", "台詞。", listOf("選項")),
            GeneralTranslationResponseContract.parseScene(response, true, true, 1))
        val hint = assertNotNull(parseVoiceLineHint(response["voice_hint"], hintContext))
        assertEquals(listOf("anxious"), hint.styles)
        assertNull(hint.rate)
        assertNull(hint.pitch)
        assertNull(hint.pause)
        assertNull(hint.intensity)
        assertNull(hint.confidence)
    }

    @Test
    fun `valid translation retains request local hint aliases and exact styles`() {
        for (field in listOf("styles", "style", "dragon_styles", "dragonStyles")) {
            val response = sceneObject("""{
                "dialogue":"台詞。","voice_hint":{"$field":"WHISPERING"}
            }""")
            assertEquals("台詞。", GeneralTranslationResponseContract.parseScene(
                response, expectName = false, expectDialogue = true, expectedChoiceCount = 0
            ).dialogue)
            val hint = assertNotNull(parseVoiceLineHint(response["voice_hint"], hintContext))
            assertEquals(listOf("whispering"), hint.styles)
            assertEquals(hintContext.voiceNames.toSet(), hint.targetVoiceNames)
        }
        val response = sceneObject("""{
            "dialogue":"台詞。","voice_hint":{"styles":["serious","strict"]}
        }""")
        assertEquals("台詞。", GeneralTranslationResponseContract.parseScene(response, false, true, 0).dialogue)
        assertNull(parseVoiceLineHint(response["voice_hint"], hintContext))
    }

    @Test
    fun `scene prompt example shape always satisfies the scene response contract`() {
        val sampleChoices = listOf("そうしよう", "危なくないかな？", "もう少し様子を見よう")
        for (name in listOf(null, "マシュ")) {
            for (translateName in listOf(false, true)) {
                for (dialogue in listOf(null, "待って！")) {
                    for (translateDialogue in listOf(false, true)) {
                        for (choiceCount in 0..3) {
                            for (requestVoiceHint in listOf(false, true)) {
                                val choices = sampleChoices.take(choiceCount)
                                val prompt = buildGeneralSceneUserPrompt(
                                    name = name,
                                    dialogue = dialogue,
                                    choices = choices,
                                    requestVoiceHint = requestVoiceHint,
                                    translateName = translateName,
                                    translateDialogue = translateDialogue,
                                    voiceHintContext = hintContext.takeIf { requestVoiceHint }
                                )
                                val exampleLine = prompt.lineSequence()
                                    .single { it.startsWith("Example shape: ") }
                                    .removePrefix("Example shape: ")
                                val exampleObj = sceneObject(exampleLine)
                                val expectName = translateName && name != null
                                val expectDialogue = translateDialogue && dialogue != null
                                val expectedKeys = if (requestVoiceHint) {
                                    setOf("name", "dialogue", "choices", "voice_hint")
                                } else {
                                    setOf("name", "dialogue", "choices")
                                }
                                assertEquals(expectedKeys, exampleObj.keys)
                                val parsed = GeneralTranslationResponseContract.parseScene(
                                    exampleObj,
                                    expectName = expectName,
                                    expectDialogue = expectDialogue,
                                    expectedChoiceCount = choiceCount
                                )
                                assertEquals(if (expectName) "translated name" else null, parsed.name)
                                assertEquals(if (expectDialogue) "translated dialogue" else null, parsed.dialogue)
                                assertEquals((1..choiceCount).map { "translated choice $it" }, parsed.choices)
                                if (requestVoiceHint) {
                                    assertNull(parseVoiceLineHint(exampleObj["voice_hint"], hintContext))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `placeholder guard catches copied example values without flagging normal translations`() {
        assertTrue(hasGeneralSceneExamplePlaceholder(GeneralSceneTextFields("translated name", null, emptyList())))
        assertTrue(hasGeneralSceneExamplePlaceholder(GeneralSceneTextFields(null, "Translated Dialogue", emptyList())))
        assertTrue(hasGeneralSceneExamplePlaceholder(GeneralSceneTextFields(null, null, listOf("好", "translated choice 2"))))
        assertFalse(hasGeneralSceneExamplePlaceholder(GeneralSceneTextFields("瑪修", "就這麼辦。", listOf("不會有危險吧？"))))
        assertFalse(hasGeneralSceneExamplePlaceholder(GeneralSceneTextFields("Name", "A translated choice for now.", listOf("Choice 1"))))
    }

    @Test
    fun `context-only dialogue and sibling choices preserve speaker isolation and exact choice count`() {
        val prompt = buildGeneralSceneUserPrompt(
            name = null,
            dialogue = "接触を試みますか？",
            choices = listOf("危なくないかな？"),
            requestVoiceHint = false,
            translateName = false,
            translateDialogue = false,
            currentSpeaker = "瑪修 (JP: マシュ)",
            contextChoices = listOf("そうしよう")
        )
        assertTrue(prompt.contains("Scene speaker (reference only):"))
        assertFalse(prompt.contains("Use this identity only for voice and register of the current dialogue"))
        assertTrue(prompt.contains("Dialogue JP (context only):\n接触を試みますか？"))
        assertTrue(prompt.contains("Other player choices on this screen (context only; do not translate):\n1. そうしよう"))
        assertTrue(prompt.contains("Player choices JP (translate):\n1. 危なくないかな？"))
        val exampleLine = prompt.lineSequence()
            .single { it.startsWith("Example shape: ") }
            .removePrefix("Example shape: ")
        assertEquals(
            GeneralSceneTextFields(null, null, listOf("translated choice 1")),
            GeneralTranslationResponseContract.parseScene(sceneObject(exampleLine), false, false, 1)
        )
    }

    @Test
    fun `choice scene context cache key isolates dialogue and siblings only for general choices`() {
        val base = choiceSceneContextCacheVersion(true, true, "接触を試みますか？", listOf("危なくないかな？"))
        val withEmphasis = choiceSceneContextCacheVersion(
            true,
            true,
            EmphasisText.encode("接触を試みますか？", listOf(EmphasisRange(0, 2))),
            listOf("危なくないかな？")
        )
        val differentDialogue = choiceSceneContextCacheVersion(true, true, "引き返しますか？", listOf("危なくないかな？"))
        val differentSibling = choiceSceneContextCacheVersion(true, true, "接触を試みますか？", listOf("ここで待つ"))

        assertTrue(base.startsWith("choice-scene-ctx-v1:"))
        assertEquals(base, withEmphasis)
        assertTrue(base != differentDialogue)
        assertTrue(base != differentSibling)
        assertEquals("", choiceSceneContextCacheVersion(false, true, "接触を試みますか？", listOf("危なくないかな？")))
        assertEquals("", choiceSceneContextCacheVersion(true, false, "接触を試みますか？", listOf("危なくないかな？")))
        assertEquals("", choiceSceneContextCacheVersion(true, true, null, emptyList()))
    }

    @Test
    fun `batch prompt example shape satisfies array contract and guards copied placeholders`() {
        val sample = listOf("そうしよう", "危なくないかな？", "もう少し待つ", "了解")
        for (asChoices in listOf(false, true)) {
            for (count in 1..sample.size) {
                val prompt = buildGeneralBatchUserPrompt(sample.take(count), translateAsChoices = asChoices)
                val exampleLine = prompt.lineSequence()
                    .single { it.startsWith("Example shape: ") }
                    .removePrefix("Example shape: ")
                val parsed = GeneralTranslationResponseContract.parseStrings(
                    Json.parseToJsonElement(exampleLine),
                    expectedCount = count
                )
                assertEquals((1..count).map { "translated item $it" }, parsed)
                assertTrue(hasGeneralBatchExamplePlaceholder(parsed))
            }
        }
        assertTrue(hasGeneralBatchExamplePlaceholder(listOf("好的", "Translated Item 2")))
        assertFalse(hasGeneralBatchExamplePlaceholder(listOf("就這麼辦。", "不會有危險吧？")))
        assertFalse(hasGeneralBatchExamplePlaceholder(listOf("I translated item 1 yesterday.")))
    }

    private fun parseScene(
        raw: String,
        expectName: Boolean = false,
        expectDialogue: Boolean = false,
        expectedChoiceCount: Int = 0
    ): GeneralSceneTextFields = GeneralTranslationResponseContract.parseScene(
        sceneObject(raw), expectName, expectDialogue, expectedChoiceCount
    )

    private fun sceneObject(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private val invalidStringValues = listOf(
        "null", "true", "false", "42", "{}", "[]", "\"\"", "\" \\t \\n \""
    )
}
