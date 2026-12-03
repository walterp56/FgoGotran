package com.fgogotran.translation

import com.fgogotran.translation.assets.TranslationAssetMetadata
import com.fgogotran.translation.assets.TranslationAssetStore
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class TranslationAssetStoreTest {
    private lateinit var store: TranslationAssetStore

    @BeforeTest
    fun setUp() {
        store = TranslationAssetStore(RuntimeEnvironment.getApplication())
        store.clear()
    }

    @AfterTest
    fun tearDown() {
        store.clear()
    }

    @Test
    fun `missing CDN asset is empty without an APK fallback`() {
        assertNull(store.open(TranslationAssetStore.CHARACTER_CONTEXT))
        assertNull(store.open(TranslationAssetStore.TRADITIONAL_GLOSSARY))
    }

    @Test
    fun `installed asset opens and metadata round trips`() {
        val source = termBuilderFile("character_context_prompts.tsv")
        val temp = File(store.directory(), "incoming.tsv")
        source.copyTo(temp, overwrite = true)
        store.install(temp, TranslationAssetStore.CHARACTER_CONTEXT)

        assertEquals(source.readBytes().toList(), store.open(TranslationAssetStore.CHARACTER_CONTEXT)!!
            .use { it.readBytes().toList() })
        store.saveMetadata(
            TranslationAssetMetadata(
                contentVersion = "2026.12.03.1",
                characterContextSha256 = "a".repeat(64),
                traditionalGlossarySha256 = "b".repeat(64),
                updatedAt = 1L
            )
        )
        assertEquals("2026.12.03.1", store.readMetadata()?.contentVersion)
    }

    @Test
    fun `unknown asset names are rejected`() {
        assertFailsWith<IllegalArgumentException> {
            store.open("../escape.tsv")
        }
        assertTrue(TranslationAssetStore.ASSET_NAMES.contains(TranslationAssetStore.CHARACTER_CONTEXT))
    }
}
