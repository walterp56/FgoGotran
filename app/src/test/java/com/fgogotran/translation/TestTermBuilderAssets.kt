package com.fgogotran.translation

import com.fgogotran.translation.assets.TranslationAssetStore
import java.io.File

internal fun termBuilderFile(name: String): File {
    val candidates = listOf(
        File("term_builder/$name"),
        File("../term_builder/$name"),
        File("../../term_builder/$name")
    )
    return candidates.firstOrNull(File::isFile)
        ?: error("Missing term_builder asset: $name (cwd=${File(".").absolutePath})")
}

internal fun setTraditionalGlossaryForTest(
    translator: Translator,
    overrides: TraditionalGlossaryOverrides
) {
    Translator::class.java.getDeclaredField("traditionalGlossaryCache")
        .apply { isAccessible = true }
        .set(translator, overrides)
}

internal fun seedTranslationAssets(store: TranslationAssetStore) {
    for (name in TranslationAssetStore.ASSET_NAMES) {
        termBuilderFile(name).copyTo(store.file(name), overwrite = true)
    }
}
