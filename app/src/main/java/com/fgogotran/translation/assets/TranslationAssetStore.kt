package com.fgogotran.translation.assets

import android.content.Context
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TranslationAssetMetadata(
    val contentVersion: String = "",
    val characterContextSha256: String = "",
    val traditionalGlossarySha256: String = "",
    val updatedAt: Long = 0L
)

/**
 * Installed CDN translation assets. There is deliberately no APK asset fallback:
 * the character context and Traditional glossary are CDN-only, like the term DB.
 */
@Singleton
class TranslationAssetStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun directory(): File = File(context.filesDir, DIRECTORY_NAME).apply { mkdirs() }

    fun file(name: String): File = File(directory(), safeName(name))

    fun open(name: String): InputStream? {
        val file = file(name)
        if (!file.isFile || file.length() <= 0L) return null
        return FileInputStream(file)
    }

    fun has(name: String): Boolean {
        val file = file(name)
        return file.isFile && file.length() > 0L
    }

    fun install(downloaded: File, name: String) {
        val target = file(name)
        target.parentFile?.mkdirs()
        try {
            Files.move(
                downloaded.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(downloaded.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun readMetadata(): TranslationAssetMetadata? {
        val metadata = File(directory(), METADATA_NAME)
        if (!metadata.isFile) return null
        return runCatching {
            json.decodeFromString(TranslationAssetMetadata.serializer(), metadata.readText(Charsets.UTF_8))
        }.onFailure {
            FgoLogger.warn(TAG, "Ignoring invalid translation asset metadata", it)
        }.getOrNull()
    }

    fun saveMetadata(metadata: TranslationAssetMetadata) {
        val target = File(directory(), METADATA_NAME)
        val temp = File(directory(), "$METADATA_NAME.download")
        temp.writeText(
            json.encodeToString(TranslationAssetMetadata.serializer(), metadata) + "\n",
            Charsets.UTF_8
        )
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun clear() {
        directory().listFiles()?.forEach { file ->
            if (!file.delete()) FgoLogger.warn(TAG, "Unable to delete translation asset ${file.name}")
        }
    }

    private fun safeName(name: String): String {
        require(name in ASSET_NAMES) { "Invalid translation asset name: $name" }
        return name
    }

    companion object {
        const val CHARACTER_CONTEXT = "character_context_prompts.tsv"
        const val TRADITIONAL_GLOSSARY = "traditional_glossary_overrides.tsv"
        private const val DIRECTORY_NAME = "translation_assets"
        private const val METADATA_NAME = "metadata.json"
        private const val TAG = "TranslationAssetStore"
        val ASSET_NAMES = setOf(CHARACTER_CONTEXT, TRADITIONAL_GLOSSARY)
    }
}
