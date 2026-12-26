package com.fgogotran.overlay

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Guards against bundling proprietary/non-open-source fonts into the APK. */
class BundledFontLicenseTest {

    @Test
    fun `every bundled story font carries an open-source SIL OFL license`() {
        val dir = listOf(
            File("src/main/assets/fonts"),
            File("app/src/main/assets/fonts"),
        ).first(File::isDirectory)
        val fontFiles = dir.listFiles { f -> f.isFile && (f.name.endsWith(".otf") || f.name.endsWith(".ttf")) }
            ?.sortedBy { it.name }
            .orEmpty()

        assertEquals(
            listOf("FgoStory.otf", "FgoStory_en.ttf", "FgoStory_td.otf"),
            fontFiles.map { it.name },
        )

        val expectedFamilies = mapOf(
            "FgoStory.otf" to "Glow Sans SC Normal",
            "FgoStory_en.ttf" to "Zen Kaku Gothic New",
            "FgoStory_td.otf" to "GenRyuMin2 TW",
        )

        for (file in fontFiles) {
            val names = readSfntNames(file)
            val combined = names.values.joinToString("\n")
            assertTrue(
                combined.contains("SIL Open Font License", ignoreCase = true) ||
                    combined.contains("scripts.sil.org/OFL", ignoreCase = true),
                "${file.name} must declare SIL Open Font License in its SFNT name table"
            )
            assertFalse(
                combined.contains("Founder Electronics", ignoreCase = true),
                "${file.name} must not be a proprietary Founder font"
            )
            val expectedFamily = expectedFamilies.getValue(file.name)
            assertTrue(
                combined.contains(expectedFamily),
                "${file.name} expected family containing '$expectedFamily'"
            )
        }
    }

    private fun readSfntNames(file: File): Map<Int, String> {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val numTables = buf.getShort(4).toInt() and 0xFFFF
        var nameOffset = -1
        for (i in 0 until numTables) {
            val rec = 12 + i * 16
            val tag = String(bytes, rec, 4, Charsets.US_ASCII)
            if (tag == "name") {
                nameOffset = buf.getInt(rec + 8)
                break
            }
        }
        check(nameOffset >= 0) { "Missing SFNT name table in ${file.name}" }
        val count = buf.getShort(nameOffset + 2).toInt() and 0xFFFF
        val stringStorage = nameOffset + (buf.getShort(nameOffset + 4).toInt() and 0xFFFF)
        val out = linkedMapOf<Int, String>()
        for (i in 0 until count) {
            val rec = nameOffset + 6 + i * 12
            val platformId = buf.getShort(rec).toInt() and 0xFFFF
            val languageId = buf.getShort(rec + 4).toInt() and 0xFFFF
            val nameId = buf.getShort(rec + 6).toInt() and 0xFFFF
            val length = buf.getShort(rec + 8).toInt() and 0xFFFF
            val offset = buf.getShort(rec + 10).toInt() and 0xFFFF
            if (nameId !in setOf(0, 1, 4, 13, 14)) continue
            val charset = if (platformId == 0 || platformId == 3) Charsets.UTF_16BE else Charsets.ISO_8859_1
            val value = String(bytes, stringStorage + offset, length, charset).trim()
            if (value.isNotEmpty() && (!out.containsKey(nameId) || languageId == 1033 || languageId == 0)) {
                out[nameId] = value
            }
        }
        return out
    }
}
