package com.fgogotran.story

import com.fgogotran.story.ManualStoryScenePolicy.Route
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManualStoryScenePolicyTest {
    @Test
    fun `manual tap routes strictly by continue diamond presence`() {
        assertEquals(Route.DIALOGUE, ManualStoryScenePolicy.select(hasDiamond = true))
        assertEquals(Route.CHOICES, ManualStoryScenePolicy.select(hasDiamond = false))
    }

    @Test
    fun `manual scene content keeps dialogue and choices strictly exclusive`() {
        assertTrue(ManualStoryScenePolicy.isExclusiveContent(hasName = true, hasDialogue = true, hasChoices = false))
        assertTrue(ManualStoryScenePolicy.isExclusiveContent(hasName = false, hasDialogue = true, hasChoices = false))
        assertTrue(ManualStoryScenePolicy.isExclusiveContent(hasName = false, hasDialogue = false, hasChoices = true))
        assertFalse(ManualStoryScenePolicy.isExclusiveContent(hasName = false, hasDialogue = true, hasChoices = true))
        assertFalse(ManualStoryScenePolicy.isExclusiveContent(hasName = true, hasDialogue = true, hasChoices = true))
        assertFalse(ManualStoryScenePolicy.isExclusiveContent(hasName = true, hasDialogue = false, hasChoices = true))
        assertFalse(ManualStoryScenePolicy.isExclusiveContent(hasName = true, hasDialogue = false, hasChoices = false))
        assertFalse(ManualStoryScenePolicy.isExclusiveContent(hasName = false, hasDialogue = false, hasChoices = false))
    }

    private val service by lazy {
        listOf(
            File("src/main/java/com/fgogotran/accessibility/FgoAccessibilityService.kt"),
            File("app/src/main/java/com/fgogotran/accessibility/FgoAccessibilityService.kt")
        ).first(File::isFile).readText().replace("\r\n", "\n")
    }

    private fun function(name: String): String =
        Regex("(?m)^    (?:private )?(?:suspend )?fun ").split(service).drop(1)
            .first { it.startsWith("$name(") }

    @Test
    fun `both JP and voice-only manual scans enforce strict diamond-first mutually exclusive routing`() {
        assertFalse(service.contains("mergeManualSceneRegions("))

        val manualEntry = function("processManualScreen")
        assertTrue(manualEntry.contains("scanManualScene(source, screenRegions, dialogueComplete, frame)"))

        val voiceManual = function("scanVoiceOnlyManualScene")
        assertTrue(voiceManual.contains("backgroundDetector.dialogueCompleteMarkerReport("))
        assertTrue(voiceManual.contains(".shapeVisible"))
        assertTrue(voiceManual.contains("ManualStoryScenePolicy.select(hasDiamond = hasDiamond)"))

        for (name in listOf("scanManualScene", "scanVoiceOnlyManualScene")) {
            val body = function(name)
            val dialogueBranch = body.substringAfter("ManualStoryScenePolicy.Route.DIALOGUE -> {")
                .substringBefore("ManualStoryScenePolicy.Route.CHOICES -> {")
            val choiceBranch = body.substringAfter("ManualStoryScenePolicy.Route.CHOICES -> {")

            assertTrue(dialogueBranch.contains("recognizeDialogueRegions("), "$name dialogue branch")
            assertTrue(dialogueBranch.contains("allowRedTextFallback = true"), "$name red fallback")
            assertTrue(dialogueBranch.contains("pixels = frame.pixels"), "$name reuse frame pixels")
            for (forbidden in listOf("recognizeChoiceRegions(", "detectChoiceBounds(", "completeChoiceSceneSourceFor(")) {
                assertFalse(dialogueBranch.contains(forbidden), "$name dialogue branch must not call $forbidden")
            }

            assertTrue(choiceBranch.contains("recognizeChoiceRegions("), "$name choice branch")
            assertTrue(choiceBranch.contains("completeChoiceSceneSourceFor("), "$name complete choices only")
            for (forbidden in listOf("recognizeDialogueRegions(", "mergeManualSceneRegions(")) {
                assertFalse(choiceBranch.contains(forbidden), "$name choice branch must not call $forbidden")
            }
        }
    }
}
