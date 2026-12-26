package com.fgogotran.translation.assets

import com.fgogotran.diagnostic.DiagnosticBreadcrumbs
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.translation.CharacterContextRepository
import com.fgogotran.translation.Translator
import com.fgogotran.util.FgoLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json

/**
 * Best-effort CDN loader for character context and Traditional glossary TSVs.
 *
 * There is no APK fallback. Until the first successful download the consumers
 * use empty indexes; a later success reloads them in place.
 */
@Singleton
class TranslationAssetUpdateManager @Inject constructor(
    private val store: TranslationAssetStore,
    private val characterContextRepository: CharacterContextRepository,
    private val translator: Translator,
    private val diagnosticEventStore: DiagnosticEventStore
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }
    private val tag = "TranslationAssets"

    suspend fun updateIfNeeded(force: Boolean = false) {
        if (!force && !hasAttemptedUpdate.compareAndSet(false, true)) return
        if (!updateInProgress.compareAndSet(false, true)) return
        try {
            val manifest = fetchManifest()
            val entries = validateManifest(manifest)
            val metadata = store.readMetadata()
            val matches = metadata != null &&
                metadata.contentVersion == manifest.contentVersion &&
                entries.all { store.has(it.fileName) && metadata.matches(it) }
            if (matches) {
                characterContextRepository.reload()
                translator.reloadTraditionalGlossary()
                FgoLogger.info(tag, "Translation assets already current: ${manifest.contentVersion}")
                return
            }

            FgoLogger.info(
                tag,
                "Downloading translation assets version=${manifest.contentVersion} " +
                    "files=${entries.size}"
            )
            val downloads = entries.map { entry ->
                val temp = download(entry)
                validateFile(temp, entry)
                entry to temp
            }
            downloads.forEach { (entry, temp) -> store.install(temp, entry.fileName) }
            store.saveMetadata(
                TranslationAssetMetadata(
                    contentVersion = manifest.contentVersion,
                    characterContextSha256 = entries.first { it.key == CHARACTER_CONTEXT_KEY }.sha256,
                    traditionalGlossarySha256 = entries.first { it.key == TRADITIONAL_GLOSSARY_KEY }.sha256,
                    updatedAt = System.currentTimeMillis()
                )
            )
            characterContextRepository.reload()
            translator.reloadTraditionalGlossary()
            FgoLogger.info(tag, "Installed translation assets version=${manifest.contentVersion}")
            DiagnosticBreadcrumbs.record("TranslationAssets", "installed version=${manifest.contentVersion}")
        } catch (error: Exception) {
            FgoLogger.warn(tag, "Translation asset update failed; keeping installed files", error)
            diagnosticEventStore.record(
                level = DiagnosticEventStore.LEVEL_ERROR,
                category = DiagnosticEventStore.CATEGORY_DATA_UPDATE,
                eventId = "translation_assets_update_failed",
                title = "翻译资料更新失败",
                message = error.message.orEmpty().ifBlank { error::class.java.simpleName },
                detail = MANIFEST_URL,
                errorCode = error::class.java.simpleName,
                throwable = error
            )
            hasAttemptedUpdate.set(false)
        } finally {
            updateInProgress.set(false)
        }
    }

    private suspend fun fetchManifest(): TranslationAssetManifest {
        val url = cacheBustedUrl(MANIFEST_URL)
        FgoLogger.info(tag, "Fetching translation asset manifest $url")
        val response = httpClient.get(url) {
            header(HttpHeaders.CacheControl, "no-cache, no-store, max-age=0")
            header(HttpHeaders.Pragma, "no-cache")
        }
        val body = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw IllegalStateException("Manifest HTTP ${response.status.value}: ${body.take(240)}")
        }
        return json.decodeFromString(TranslationAssetManifest.serializer(), body)
    }

    private fun validateManifest(manifest: TranslationAssetManifest): List<Entry> {
        require(manifest.manifestVersion == 1) {
            "Unsupported translation asset manifest version: ${manifest.manifestVersion}"
        }
        require(manifest.schemaVersion == 1) {
            "Unsupported translation asset schema version: ${manifest.schemaVersion}"
        }
        require(manifest.contentVersion.isNotBlank()) { "Blank translation asset content version" }
        return listOf(
            CHARACTER_CONTEXT_KEY to TranslationAssetStore.CHARACTER_CONTEXT,
            TRADITIONAL_GLOSSARY_KEY to TranslationAssetStore.TRADITIONAL_GLOSSARY
        ).map { (key, fileName) ->
            val file = manifest.files[key] ?: error("Missing translation asset entry: $key")
            require(file.fileName == fileName) { "Unexpected fileName for $key: ${file.fileName}" }
            require(file.url.startsWith("https://")) { "Translation asset URL must use HTTPS: $key" }
            require(file.size in 1..MAX_FILE_BYTES) { "Invalid translation asset size for $key" }
            require(SHA256.matches(file.sha256)) { "Invalid SHA-256 for translation asset $key" }
            Entry(key, file.fileName, file.url, file.sha256.lowercase(), file.size)
        }
    }

    private suspend fun download(entry: Entry): File {
        val temp = File(store.directory(), "${entry.fileName}.download")
        if (temp.exists() && !temp.delete()) {
            throw IllegalStateException("Unable to delete stale translation asset: ${temp.absolutePath}")
        }
        val response = httpClient.get(cacheBustedUrl(entry.url))
        if (!response.status.isSuccess()) {
            throw IllegalStateException(
                "Translation asset HTTP ${response.status.value} for ${entry.fileName}"
            )
        }
        val channel = response.bodyAsChannel()
        temp.outputStream().buffered().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = channel.readAvailable(buffer, 0, buffer.size)
                if (read == -1) break
                if (read > 0) output.write(buffer, 0, read)
            }
        }
        return temp
    }

    private fun validateFile(file: File, entry: Entry) {
        require(file.length() == entry.size) {
            "Size mismatch for ${entry.fileName}: expected=${entry.size}, actual=${file.length()}"
        }
        val actual = sha256File(file)
        require(actual.equals(entry.sha256, ignoreCase = true)) {
            "SHA-256 mismatch for ${entry.fileName}: expected=${entry.sha256.take(12)}..., " +
                "actual=${actual.take(12)}..."
        }
    }

    private fun TranslationAssetMetadata.matches(entry: Entry): Boolean =
        when (entry.key) {
            CHARACTER_CONTEXT_KEY -> characterContextSha256.equals(entry.sha256, ignoreCase = true)
            TRADITIONAL_GLOSSARY_KEY -> traditionalGlossarySha256.equals(entry.sha256, ignoreCase = true)
            else -> false
        }

    private fun cacheBustedUrl(url: String): String =
        url + if (url.contains('?')) "&t=${System.currentTimeMillis()}" else "?t=${System.currentTimeMillis()}"

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private data class Entry(
        val key: String,
        val fileName: String,
        val url: String,
        val sha256: String,
        val size: Long
    )

    private companion object {
        const val MANIFEST_URL = "https://cdn.fgogotran.com/translation-assets/latest/manifest.json"
        const val CHARACTER_CONTEXT_KEY = "characterContext"
        const val TRADITIONAL_GLOSSARY_KEY = "traditionalGlossary"
        const val CONNECT_TIMEOUT_MS = 10_000L
        const val REQUEST_TIMEOUT_MS = 30_000L
        const val MAX_FILE_BYTES = 1_048_576L
        val SHA256 = Regex("[0-9a-fA-F]{64}")
        val hasAttemptedUpdate = AtomicBoolean(false)
        val updateInProgress = AtomicBoolean(false)
    }
}
