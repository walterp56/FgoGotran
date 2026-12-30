package com.fgogotran.translation

/** Pure general request assembly, shared by production routing and offline evaluation. */
private const val SCENE_EXAMPLE_NAME = "translated name"
private const val SCENE_EXAMPLE_DIALOGUE = "translated dialogue"
private const val SCENE_EXAMPLE_CHOICE_PREFIX = "translated choice "
private val SCENE_EXAMPLE_CHOICE_PATTERN =
    Regex("""^translated choice [1-9]\d*$""", RegexOption.IGNORE_CASE)

internal fun buildGeneralSceneResponseExample(
    expectName: Boolean,
    expectDialogue: Boolean,
    choiceCount: Int,
    requestVoiceHint: Boolean
): String {
    require(choiceCount >= 0) { "Scene example choice count must not be negative" }
    return buildString {
        append("""{"name":""")
        append(if (expectName) "\"$SCENE_EXAMPLE_NAME\"" else "null")
        append(""","dialogue":""")
        append(if (expectDialogue) "\"$SCENE_EXAMPLE_DIALOGUE\"" else "null")
        append(""","choices":[""")
        for (index in 1..choiceCount) {
            if (index > 1) append(',')
            append("\"$SCENE_EXAMPLE_CHOICE_PREFIX$index\"")
        }
        append(']')
        if (requestVoiceHint) {
            append(""","voice_hint":null""")
        }
        append('}')
    }
}

internal fun hasGeneralSceneExamplePlaceholder(fields: GeneralSceneTextFields): Boolean =
    fields.name?.equals(SCENE_EXAMPLE_NAME, ignoreCase = true) == true ||
        fields.dialogue?.equals(SCENE_EXAMPLE_DIALOGUE, ignoreCase = true) == true ||
        fields.choices.any(SCENE_EXAMPLE_CHOICE_PATTERN::matches)

internal fun buildGeneralSceneUserPrompt(
    name: String?,
    dialogue: String?,
    choices: List<String>,
    requestVoiceHint: Boolean,
    translateName: Boolean,
    translateDialogue: Boolean,
    previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
    currentSpeaker: String = "",
    glossaryEntries: List<TranslationGlossaryEntry> = emptyList(),
    voiceHintContext: VoiceHintContext? = null,
    contextChoices: List<String> = emptyList()
): String {
    val expectName = translateName && name != null
    val expectDialogue = translateDialogue && dialogue != null
    val responseKeys = if (requestVoiceHint) {
        "name, dialogue, choices, voice_hint"
    } else {
        "name, dialogue, choices"
    }
    val exampleShape = buildGeneralSceneResponseExample(
        expectName = expectName,
        expectDialogue = expectDialogue,
        choiceCount = choices.size,
        requestVoiceHint = requestVoiceHint
    )
    return buildString {
        appendGeneralTranslationGlossarySection(glossaryEntries)
        appendGeneralReferenceMarkSection(listOfNotNull(name.takeIf { translateName },
            dialogue.takeIf { translateDialogue }) + choices)
        appendGeneralEmphasisSection(listOfNotNull(dialogue.takeIf { translateDialogue }) + choices)
        appendPromptSectionText(
            buildGeneralCurrentSpeakerContext(
                currentSpeaker,
                appliesToDialogue = translateDialogue && dialogue != null
            )
        )
        appendPromptSectionText(buildGeneralPreviousSceneContextPrompt(previousDialogueContexts))
        appendPromptSection(
            "current_scene",
            buildString {
                name?.let {
                    append("Name JP (${if (translateName) "translate" else "context only"}): ")
                    appendLine(it)
                }
                dialogue?.let {
                    appendLine("Dialogue JP (${if (translateDialogue) "translate" else "context only"}):")
                    appendLine(it)
                }
                val cleanContextChoices = contextChoices.map(String::trim).filter(String::isNotBlank)
                if (cleanContextChoices.isNotEmpty()) {
                    appendLine("Other player choices on this screen (context only; do not translate):")
                    appendLine(renderNumberedPromptItems(cleanContextChoices))
                }
                if (choices.isNotEmpty()) {
                    appendLine("Player choices JP (translate):")
                    append(renderNumberedPromptItems(choices))
                }
            }.trim()
        )
        appendPromptSection(
            "required_output",
            buildString {
                appendLine("Return JSON only with exactly these keys: $responseKeys.")
                appendLine("Example shape: $exampleShape")
                appendLine(
                    "Set name=${if (expectName) "a nonempty translated JSON string" else "null"}; " +
                        "dialogue=${if (expectDialogue) "a nonempty translated JSON string" else "null"}; " +
                        "choices=exactly ${choices.size} nonempty translated JSON strings in the same order."
                )
                if (requestVoiceHint) {
                    append(buildVoiceHintInstructions(checkNotNull(voiceHintContext)))
                }
            }
        )
    }
}

internal fun buildGeneralDialogueWithVoiceHintUserPrompt(
    dialogue: String,
    voiceHintContext: VoiceHintContext,
    previousDialogueContexts: List<SceneDialogueContext> = emptyList(),
    currentSpeaker: String = "",
    glossaryEntries: List<TranslationGlossaryEntry> = emptyList()
): String {
    return buildString {
        appendGeneralTranslationGlossarySection(glossaryEntries)
        appendGeneralReferenceMarkSection(listOf(dialogue))
        appendGeneralEmphasisSection(listOf(dialogue))
        appendPromptSectionText(buildGeneralCurrentSpeakerContext(currentSpeaker, appliesToDialogue = true))
        appendPromptSectionText(buildGeneralPreviousSceneContextPrompt(previousDialogueContexts))
        appendPromptSection("current_japanese", dialogue)
        appendPromptSection(
            "required_output",
            buildString {
                appendLine("Return JSON only with exactly these keys: dialogue, voice_hint.")
                appendLine("dialogue must be a nonempty translated JSON string.")
                appendLine("""Neutral example: {"dialogue":"$SCENE_EXAMPLE_DIALOGUE","voice_hint":null}""")
                append(buildVoiceHintInstructions(voiceHintContext))
            }
        )
    }
}

