package com.fgogotran.translation

import com.fgogotran.translation.assets.TranslationAssetStore
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class CharacterContextCdnTest {
    private lateinit var store: TranslationAssetStore
    private lateinit var repository: CharacterContextRepository

    @BeforeTest
    fun setUp() {
        store = TranslationAssetStore(RuntimeEnvironment.getApplication())
        store.clear()
        repository = CharacterContextRepository(store)
    }

    @AfterTest
    fun tearDown() {
        store.clear()
    }

    @Test
    fun `empty CDN storage falls back to an empty profile index`() {
        assertNull(repository.resolveProfileOrNull("紅閻魔"))
    }

    @Test
    fun `install then reload makes the CDN profile visible`() {
        assertNull(repository.resolveProfileOrNull("紅閻魔"))
        seedTranslationAssets(store)
        repository.reload()

        assertEquals("紅閻魔", repository.resolveProfileOrNull("紅閻魔")?.speakerId)
    }
}
