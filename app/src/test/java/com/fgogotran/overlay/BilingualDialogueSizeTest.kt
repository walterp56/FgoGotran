package com.fgogotran.overlay

import com.fgogotran.storylibrary.DialogueSize
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Bilingual dialogue keeps the Japanese original (blue) at one fixed size while the
 * translated row follows the game's `[f small]` / `[f large]` / `[f x-large]` marker.
 */
@RunWith(RobolectricTestRunner::class)
class BilingualDialogueSizeTest {

    @Test
    fun `translation follows the pack size while japanese stays fixed`() {
        val scale = 1.5f
        assertEquals(
            53f * scale,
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
        val original = OverlayRenderer.bilingualOriginalPreferredSize(scale)
        assertEquals(26f * scale, original, 0.001f)
    }
}
