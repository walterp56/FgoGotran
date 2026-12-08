package com.fgogotran.translation

data class DialogueSubtitleReference(val japanese: String, val translation: String? = null)

/** Main-thread playback history. A queued input captures only entries preceding that input. */
internal class DialogueSubtitlePlaybackContext {
    class Entry(val japanese: String) {
        var translation: String? = null
    }

    private val entries = mutableListOf<Entry>()

    fun previousEntries(): List<Entry> = entries.toList()

    fun capture(japanese: String): Entry {
        val entry = Entry(japanese.trim())
        if (entry.japanese.isNotEmpty()) entries.add(entry)
        return entry
    }

    fun complete(entry: Entry, result: TranslateResult) {
        // After clear, only requests already queued in that playback still hold this entry.
        if (result.trustedForContext && !result.isFailure && result.translatedText.isNotBlank()) {
            entry.translation = result.translatedText
        }
    }

    fun clear() {
        entries.clear()
    }
}

internal fun buildDialogueSubtitleReferencePrompt(references: List<DialogueSubtitleReference>): String {
    val blocks = references.mapNotNull { reference ->
        val japanese = reference.japanese.trim()
        if (japanese.isEmpty()) return@mapNotNull null
        val translation = reference.translation?.trim().orEmpty()
        if (translation.isNotEmpty()) {
            "Japanese: $japanese\nTranslation: $translation"
        } else {
            "Japanese: $japanese"
        }
    }
    if (blocks.isEmpty()) return ""
    return buildPromptSection(
        "reference_context",
        "Earlier Japanese and translations from this summon playback are reference only. " +
            "Use prior translations for consistent terminology and tone where appropriate. " +
            "Translate only the current Japanese. Do not assume the same speaker.\n" + blocks.joinToString("\n\n")
    )
}

/** Canonical cached/output rows. Never invent alignment by splitting a translated sentence. */
internal fun dialogueSubtitleTranslatedRows(text: String, expectedCount: Int): List<String>? {
    if (expectedCount <= 0) return null
    if (expectedCount == 1) return listOf(text.lineSequence().map(String::trim)
        .filter(String::isNotEmpty).joinToString(" ")).takeIf { it.single().isNotBlank() }
    return text.replace("\r\n", "\n").replace('\r', '\n').trim().lines().map(String::trim)
        .takeIf { it.size == expectedCount && it.all(String::isNotBlank) }
}
