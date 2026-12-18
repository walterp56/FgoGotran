package com.fgogotran.overlay

import com.fgogotran.storylibrary.DialogueSize
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BilingualDialogueSizeTest {

    @Test
    fun `bilingual dialogue keeps Japanese fixed across sizes and scales English proportionally`() {
        val scale = 1.5f
        assertEquals(70f, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.NORMAL, scale, "zh-Hans"), 0.001f)
        assertEquals(70f, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.NORMAL, scale, "zh-Hant"), 0.001f)
        assertEquals(79f, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.NORMAL, scale, "en"), 0.001f)
        assertEquals(53f * 0.70f * scale, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.SMALL, scale, "zh-Hans"), 0.001f)
        assertEquals(61f * 0.70f * scale, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.SMALL, scale, "en"), 0.001f)
        assertEquals(53f * 1.652f * scale, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.LARGE, scale, "zh-Hant"), 0.001f)
        assertEquals(61f * 1.652f * scale, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.LARGE, scale, "en"), 0.001f)
        assertEquals(53f * 2.32f * scale, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.EXTRA_LARGE, scale, "zh-Hans"), 0.001f)
        assertEquals(61f * 2.32f * scale, OverlayRenderer.bilingualTranslationPreferredSize(DialogueSize.EXTRA_LARGE, scale, "en"), 0.001f)
        for (size in DialogueSize.entries) {
            assertEquals(46f, OverlayRenderer.bilingualOriginalPreferredSize(size, scale), 0.001f)
        }
    }
}
