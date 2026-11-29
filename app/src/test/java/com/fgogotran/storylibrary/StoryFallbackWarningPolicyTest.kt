package com.fgogotran.storylibrary

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryFallbackWarningPolicyTest {

    @Test
    fun `a dialogue miss while unpacked shows the warning in the dialogue box`() {
        assertTrue(
            StoryFallbackWarningPolicy.showsInDialogueBox(
                unpacked = true,
                dialogueLine = true,
                packMissed = true,
                fallbackEnabled = true
            )
        )
    }

    @Test
    fun `a choice frame never shows the warning`() {
        assertFalse(
            StoryFallbackWarningPolicy.showsInDialogueBox(
                unpacked = true,
                dialogueLine = false,
                packMissed = true,
                fallbackEnabled = true
            )
        )
    }

    @Test
    fun `the warning needs the unpacked state, a miss, and the enabled fallback`() {
        assertFalse(
            StoryFallbackWarningPolicy.showsInDialogueBox(
                unpacked = false,
                dialogueLine = true,
                packMissed = true,
                fallbackEnabled = true
            )
        )
        assertFalse(
            StoryFallbackWarningPolicy.showsInDialogueBox(
                unpacked = true,
                dialogueLine = true,
                packMissed = false,
                fallbackEnabled = true
            )
        )
        assertFalse(
            StoryFallbackWarningPolicy.showsInDialogueBox(
                unpacked = true,
                dialogueLine = true,
                packMissed = true,
                fallbackEnabled = false
            )
        )
    }
}
