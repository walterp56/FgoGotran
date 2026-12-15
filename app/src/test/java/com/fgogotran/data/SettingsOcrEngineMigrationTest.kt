package com.fgogotran.data

import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsOcrEngineMigrationTest {
    @Test
    fun `legacy and unknown OCR engine preferences normalize to PaddleOCR`() {
        for (stored in listOf("mlkit", "mlkit_chinese", "", "unknown", SettingsRepository.OCR_ENGINE_PADDLE)) {
            assertEquals(SettingsRepository.OCR_ENGINE_PADDLE, SettingsRepository.normalizeOcrEngine(stored), stored)
            assertEquals("PaddleOCR PP-OCRv6", SettingsRepository.ocrEngineDisplayName(stored), stored)
        }
        assertEquals(SettingsRepository.OCR_ENGINE_PADDLE, SettingsRepository.DEFAULT_OCR_ENGINE)
    }
}
