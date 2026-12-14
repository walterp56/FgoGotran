package com.fgogotran.voice

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Speakability of a rendered line; not a claim of device playback. */
class VoiceDialoguePolicyTest {

    @Test
    fun `a trusted API line that reached the dialogue box is spoken`() {
        assertTrue(
            VoiceDialoguePolicy.canSpeakRenderedDialogue(
                renderedDialogue = true,
                trustedForContext = true,
                chapterPack = false
            )
        )
    }

    @Test
    fun `a chapter pack line is spoken even though it is not prompt context`() {
        assertTrue(
            VoiceDialoguePolicy.canSpeakRenderedDialogue(
                renderedDialogue = true,
                trustedForContext = false,
                chapterPack = true
            )
        )
        assertTrue(
            VoiceDialoguePolicy.canSpeakRenderedDialogue(
                renderedDialogue = true,
                trustedForContext = true,
                chapterPack = true
            )
        )
    }

    @Test
    fun `an untrusted line outside a chapter pack is never spoken`() {
        assertFalse(
            VoiceDialoguePolicy.canSpeakRenderedDialogue(
                renderedDialogue = true,
                trustedForContext = false,
                chapterPack = false
            )
        )
    }

    @Test
    fun `a line that did not reach the dialogue box is never spoken`() {
        assertFalse(
            VoiceDialoguePolicy.canSpeakRenderedDialogue(
                renderedDialogue = false,
                trustedForContext = true,
                chapterPack = false
            )
        )
        assertFalse(
            VoiceDialoguePolicy.canSpeakRenderedDialogue(
                renderedDialogue = false,
                trustedForContext = false,
                chapterPack = true
            )
        )
    }

    @Test
    fun `the render pipeline asks the policy and keeps the pack flag visible`() {
        val service = source("accessibility/FgoAccessibilityService.kt")
        val speak = service.substringAfter("private fun maybeSpeakRenderedDialogue(")
            .substringBefore("private fun voiceSpeakerForDialogue(")
        assertTrue(speak.contains("VoiceDialoguePolicy.canSpeakRenderedDialogue("))
        assertTrue(speak.contains("chapterPack = sceneTranslation.chapterPack"))
        assertTrue(speak.contains("trustedForContext = dialogueResult?.trustedForContext == true"))
        assertTrue(speak.indexOf("if (sceneTranslation.warning != null) return") <
            speak.indexOf("VoiceDialoguePolicy.canSpeakRenderedDialogue("))
        // The offline pack stays out of the prompt context; only the speech decision changes.
        assertTrue(source("storylibrary/StoryChapterResolver.kt").contains("trustedForContext = false"))
    }

    private fun source(path: String) = listOf(File("src/main/java/com/fgogotran/$path"),
        File("app/src/main/java/com/fgogotran/$path")).first(File::isFile).readText().replace("\r\n", "\n")
}
