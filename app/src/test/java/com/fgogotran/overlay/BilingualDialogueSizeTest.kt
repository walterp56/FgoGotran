package com.fgogotran.overlay

import com.fgogotran.storylibrary.DialogueSize
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BilingualDialogueSizeTest {

    @Test
    fun `normal and small dialogue balance both languages while large markers keep the translation preference`() {
        val scale = 1.5f
        assertEquals(
            70f,
            OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.NORMAL, scale),
            0.001f
        )
        assertEquals(
            53f * 0.70f * scale,
            OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.SMALL, scale),
            0.001f
        )
        assertEquals(
            53f * 1.652f * scale,
            OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.LARGE, scale),
            0.001f
        )
        assertEquals(
            53f * 2.32f * scale,
            OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.EXTRA_LARGE, scale),
            0.001f
        )
        for (size in DialogueSize.entries) {
            val original = when (size) {
                DialogueSize.NORMAL -> 46f
                DialogueSize.SMALL -> 30f * scale
                DialogueSize.LARGE, DialogueSize.EXTRA_LARGE -> 40f * scale
            }
            assertEquals(original, OverlayRenderer.bilingualOriginalPreferredSize(size, scale), 0.001f)
        }
    }
}
