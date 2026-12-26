package com.fgogotran.storylibrary

import com.fgogotran.data.SettingsRepository
import com.fgogotran.diagnostic.DiagnosticBreadcrumbs
import com.fgogotran.diagnostic.DiagnosticEventStore
import com.fgogotran.util.FgoLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.GZIPInputStream
import javax.inject.Inject
import javax.inject.Singleton

data class StoryCatalogUiState(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val chapters: List<StoryCatalogChapter> = emptyList(),
    val generatedAt: String = "",
    val error: String = ""
)

/** `story/latest/announcements.json`; a failure keeps the previous board visible. */
data class StoryAnnouncementsUiState(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val announcements: List<StoryAnnouncement> = emptyList(),
    val error: String = ""
)

enum class StoryInstallPhase { IDLE, DOWNLOADING, VERIFYING, INSTALLING, DONE, FAILED }

data class StoryInstallUiState(
    val chapterId: String = "",
    val phase: StoryInstallPhase = StoryInstallPhase.IDLE,
    val bytesRead: Long = 0L,
    val totalBytes: Long = 0L,
    val contentVersion: String = "",
    val error: String = ""
)

/**
 * Story Library state: the chapter catalog from the CDN, one downloaded chapter
 * database at a time, and the "use the downloaded chapter DB" switch.
 *
 * The app never falls back to the API while a chapter pack is active; that policy
 * lives in [StoryChapterResolver] and `Translator`.
 */
@Singleton
class StoryChapterRepository private constructor(
    private val settingsRepository: SettingsRepository,
    private val storage: StoryChapterStorage,
    private val diagnosticEventStore: DiagnosticEventStore?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) {
    @Inject
    constructor(
        settingsRepository: SettingsRepository,
        storage: StoryChapterStorage,
        diagnosticEventStore: DiagnosticEventStore
    ) : this(settingsRepository, storage, diagnosticEventStore, Unit)

    internal constructor(
        settingsRepository: SettingsRepository,
        storage: StoryChapterStorage
    ) : this(settingsRepository, storage, null, Unit)
    private val httpClient = HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val catalogMutex = Mutex()
    private val installMutex = Mutex()
    private val databaseLock = Any()

    /** Set by [cancelInstall]; checked by the download loop so the UI can stop a transfer. */
    @Volatile
    private var installCancelled = false

    private val _catalogState = MutableStateFlow(StoryCatalogUiState())
    val catalogState: StateFlow<StoryCatalogUiState> = _catalogState

    private val _announcementsState = MutableStateFlow(StoryAnnouncementsUiState())
    val announcementsState: StateFlow<StoryAnnouncementsUiState> = _announcementsState

    private val _installState = MutableStateFlow(StoryInstallUiState())
    val installState: StateFlow<StoryInstallUiState> = _installState

    private var catalogFetchedAt = 0L
    private var announcementsFetchedAt = 0L
    private var cachedDatabase: StoryChapterDatabase? = null
    private var cachedDatabaseKey = ""

    suspend fun refreshCatalog(force: Boolean = false) {
        catalogMutex.withLock {
            val ageMs = System.currentTimeMillis() - catalogFetchedAt
            val current = _catalogState.value
            if (!force && current.loaded && ageMs in 0 until CATALOG_TTL_MS) return
            _catalogState.value = current.copy(loading = true, error = "")
            try {
                val body = withContext(Dispatchers.IO) {
                    val response = httpClient.get(cacheBustedUrl(StoryCatalogRules.CATALOG_URL))
                    if (!response.status.isSuccess()) {
                        throw IllegalStateException("Catalog HTTP ${response.status.value}: ${response.bodyAsText().take(200)}")
                    }
                    response.bodyAsText()
                }
                val document = json.decodeFromString(StoryCatalogDocument.serializer(), body)
                if (document.schemaVersion > StoryCatalogRules.SUPPORTED_SCHEMA_VERSION) {
                    throw IllegalStateException("Catalog schema ${document.schemaVersion} is newer than this app")
                }
                val chapters = document.chapters
                    .filter { it.chapterId.isNotBlank() }
                    .sortedWith(compareByDescending<StoryCatalogChapter> { it.order }.thenBy { it.chapterId })
                _catalogState.value = StoryCatalogUiState(
                    loading = false,
                    loaded = true,
                    chapters = chapters,
                    generatedAt = document.generatedAt,
                    error = ""
                )
                catalogFetchedAt = System.currentTimeMillis()
                FgoLogger.info(tag, "Story catalog loaded: ${chapters.size} chapters, generated=${document.generatedAt}")
                DiagnosticBreadcrumbs.record("StoryLibrary", "catalog_loaded chapters=${chapters.size}")
            } catch (error: Throwable) {
                FgoLogger.warn(tag, "Story catalog fetch failed", error)
                diagnosticEventStore?.record(
                    level = DiagnosticEventStore.LEVEL_WARNING,
                    category = DiagnosticEventStore.CATEGORY_DATA_UPDATE,
                    eventId = "story_catalog_fetch_failed",
                    title = "剧情库目录获取失败",
                    message = error.message.orEmpty().ifBlank { error.javaClass.simpleName },
                    detail = StoryCatalogRules.CATALOG_URL,
                    errorCode = error.javaClass.simpleName,
                    throwable = error
                )
                _catalogState.value = current.copy(
                    loading = false,
                    error = error.message ?: error.javaClass.simpleName
                )
            }
        }
    }

    /**
     * Refreshes the announcement board from `story/latest/announcements.json`.
     *
     * Announcements are informational: a failure keeps the previous board visible
     * and never blocks the chapter catalog.
     */
    suspend fun refreshAnnouncements(force: Boolean = false) {
        val ageMs = System.currentTimeMillis() - announcementsFetchedAt
        val current = _announcementsState.value
        if (!force && current.loaded && ageMs in 0 until CATALOG_TTL_MS) return
        _announcementsState.value = current.copy(loading = true, error = "")
        try {
            val body = withContext(Dispatchers.IO) {
                val response = httpClient.get(cacheBustedUrl(StoryCatalogRules.ANNOUNCEMENTS_URL))
                if (!response.status.isSuccess()) {
                    throw IllegalStateException("Announcements HTTP ${response.status.value}")
                }
                response.bodyAsText()
            }
            val document = StoryAnnouncementsDocumentCodec.decode(body)
            val announcements = document.announcements
                .filter { it.id.isNotBlank() && !it.title.isBlank() }
            _announcementsState.value = StoryAnnouncementsUiState(
                loading = false,
                loaded = true,
                announcements = announcements,
                error = ""
            )
            announcementsFetchedAt = System.currentTimeMillis()
            FgoLogger.info(
                tag,
                "Story announcements loaded: ${announcements.size}, generated=${document.generatedAt}"
            )
        } catch (error: Throwable) {
            FgoLogger.warn(tag, "Story announcements fetch failed", error)
            _announcementsState.value = current.copy(
                loading = false,
                error = error.message ?: error.javaClass.simpleName
            )
        }
    }

    /** Downloads, verifies, installs, and activates [chapter]. */
    suspend fun downloadAndApply(chapter: StoryCatalogChapter) {
        installCancelled = false
        installMutex.withLock {
            val chapterId = chapter.chapterId
            val dbUrl = chapter.dbUrl
            val sha256 = chapter.dbSha256
            if (dbUrl.isNullOrBlank() || sha256.isNullOrBlank() || chapter.dbSize <= 0L) {
                _installState.value = StoryInstallUiState(
                    chapterId = chapterId,
                    phase = StoryInstallPhase.FAILED,
                    error = "Catalog entry has no downloadable database"
                )
                return
            }
            try {
                // Never delete the working chapter before its replacement has
                // downloaded, verified, and opened successfully. A day-by-day
                // update must leave the old pack usable if the network fails.
                val temp = storage.downloadFile(chapterId)
                temp.parentFile?.mkdirs()
                var verifiedSha = ""
                var downloaded = false
                var lastError: Throwable? = null
                for (source in chapter.downloadSources()) {
                    if (installCancelled) throw CancellationException("Install cancelled")
                    storage.deleteDownloads(chapterId)
                    try {
                        _installState.value = StoryInstallUiState(
                            chapterId = chapterId,
                            phase = StoryInstallPhase.DOWNLOADING,
                            totalBytes = source.expectedBytes,
                            contentVersion = chapter.contentVersion.orEmpty()
                        )
                        if (source.gzip) {
                            val compressed = storage.downloadGzFile(chapterId)
                            download(source.url, compressed, source.expectedBytes)
                            _installState.value =
                                _installState.value.copy(phase = StoryInstallPhase.VERIFYING)
                            decompressGzip(compressed, temp, chapter.dbSize)
                            runCatching { compressed.delete() }
                        } else {
                            download(source.url, temp, source.expectedBytes)
                            _installState.value =
                                _installState.value.copy(phase = StoryInstallPhase.VERIFYING)
                        }
                        check(temp.length() == chapter.dbSize) {
                            "Size mismatch: expected=${chapter.dbSize}, actual=${temp.length()}"
                        }
                        val actualSha = storage.sha256(temp)
                        check(actualSha.equals(sha256, ignoreCase = true)) {
                            "SHA-256 mismatch: expected=${sha256.take(12)}…, actual=${actualSha.take(12)}…"
                        }
                        verifiedSha = actualSha
                        downloaded = true
                        FgoLogger.debug(tag, "Story chapter source verified: ${source.url}")
                        break
                    } catch (cancelled: CancellationException) {
                        storage.deleteDownloads(chapterId)
                        throw cancelled
                    } catch (error: Throwable) {
                        // The compressed copy is an optimisation; a broken or missing one
                        // must never block the raw download that worked before gzip existed.
                        FgoLogger.warn(
                            tag,
                            "Story chapter download attempt failed: ${source.url}",
                            error
                        )
                        lastError = error
                        storage.deleteDownloads(chapterId)
                    }
                }
                if (!downloaded) {
                    throw lastError ?: IllegalStateException("Chapter database download failed")
                }

                val database = StoryChapterDatabase.open(temp, chapterId)
                val version = database.contentVersion.ifBlank { chapter.contentVersion.orEmpty() }
                val entries = database.entryCount
                database.close()
                check(chapter.contentVersion.isNullOrBlank() || version == chapter.contentVersion) {
                    "Chapter version mismatch: catalog=${chapter.contentVersion}, database=$version"
                }
                if (chapter.entryCount > 0) {
                    check(entries == chapter.entryCount) {
                        "Entry count mismatch: catalog=${chapter.entryCount}, database=$entries"
                    }
                }

                _installState.value = _installState.value.copy(phase = StoryInstallPhase.INSTALLING)
                invalidateActiveDatabase()
                storage.install(temp, chapterId)
                storage.saveProgress(chapterId, chapter.progress().copy(contentVersion = version))
                // A reopen that raced the move above may have cached the old inode under
                // the new key; drop it once the replacement is in place.
                invalidateActiveDatabase()
                settingsRepository.setStoryChapter(chapterId, version, verifiedSha)
                settingsRepository.setStoryChapterDbEnabled(true)
                _installState.value = StoryInstallUiState(
                    chapterId = chapterId,
                    phase = StoryInstallPhase.DONE,
                    totalBytes = chapter.dbSize,
                    bytesRead = chapter.dbSize,
                    contentVersion = version
                )
                FgoLogger.info(tag, "Story chapter installed: $chapterId version=$version")
                DiagnosticBreadcrumbs.record("StoryLibrary", "installed chapter=$chapterId version=$version")
            } catch (error: CancellationException) {
                // Cancelled from the UI (or the screen left): drop the partial files and
                // leave the card idle instead of showing a failure.
                storage.deleteDownloads(chapterId)
                FgoLogger.info(tag, "Story chapter install cancelled: $chapterId")
                _installState.value = StoryInstallUiState()
                throw error
            } catch (error: Throwable) {
                storage.deleteDownloads(chapterId)
                FgoLogger.warn(tag, "Story chapter install failed: $chapterId", error)
                diagnosticEventStore?.record(
                    level = DiagnosticEventStore.LEVEL_ERROR,
                    category = DiagnosticEventStore.CATEGORY_DATA_UPDATE,
                    eventId = "story_chapter_install_failed",
                    title = "剧情章节安装失败",
                    message = error.message.orEmpty().ifBlank { error.javaClass.simpleName },
                    detail = "chapter=$chapterId version=${chapter.contentVersion.orEmpty()}",
                    errorCode = error.javaClass.simpleName,
                    throwable = error
                )
                _installState.value = StoryInstallUiState(
                    chapterId = chapterId,
                    phase = StoryInstallPhase.FAILED,
                    error = error.message ?: error.javaClass.simpleName
                )
            }
        }
    }

    /** Activates an already installed chapter without downloading it again. */
    suspend fun applyInstalled(chapter: StoryCatalogChapter) {
        val file = storage.chapterFile(chapter.chapterId)
        val database = runCatching { StoryChapterDatabase.open(file, chapter.chapterId) }.getOrNull()
        if (database == null) {
            _installState.value = StoryInstallUiState(
                chapterId = chapter.chapterId,
                phase = StoryInstallPhase.FAILED,
                error = "Chapter database is not installed"
            )
            return
        }
        val databaseVersion = database.contentVersion
        database.close()
        val sha = storage.sha256(file)
        val version = databaseVersion.ifBlank {
            if (sha.equals(chapter.dbSha256, ignoreCase = true)) chapter.contentVersion.orEmpty() else ""
        }
        invalidateActiveDatabase()
        settingsRepository.setStoryChapter(chapter.chapterId, version, sha)
        settingsRepository.setStoryChapterDbEnabled(true)
        _installState.value = StoryInstallUiState(
            chapterId = chapter.chapterId,
            phase = StoryInstallPhase.DONE,
            bytesRead = file.length(),
            totalBytes = file.length(),
            contentVersion = version
        )
    }

    suspend fun removeChapter(chapterId: String) {
        installMutex.withLock {
            runCatching { storage.deleteChapter(chapterId) }
            invalidateActiveDatabase()
            if (settingsRepository.storyChapterId.first() == chapterId) {
                settingsRepository.clearStoryChapter()
            }
            _installState.value = StoryInstallUiState()
        }
    }

    suspend fun setEnabled(enabled: Boolean) {
        settingsRepository.setStoryChapterDbEnabled(enabled)
    }

    suspend fun isEnabled(): Boolean = settingsRepository.storyChapterDbEnabled.first()

    suspend fun activeChapterId(): String = settingsRepository.storyChapterId.first()

    suspend fun activeVersion(): String = settingsRepository.storyChapterVersion.first()

    /** A null value means an older installation with no saved progress. */
    suspend fun installedChapters(
        chapters: List<StoryCatalogChapter>,
        activeId: String
    ): Map<String, StoryPackProgress?> = withContext(Dispatchers.IO) {
        val ids = chapters.mapTo(mutableSetOf()) { it.chapterId }
        // The selected pack remains usable before refresh and when the catalogue is offline.
        if (activeId.isNotBlank()) ids.add(activeId)
        ids.filter(storage::hasChapter).associateWith(storage::readProgress)
    }

    /** Stops the running download; the install state returns to idle. */
    fun cancelInstall() {
        installCancelled = true
    }

    /**
     * The database for the active chapter, or null when the switch is off, no
     * chapter is selected, or the installed file is missing or corrupt.
     *
     * The cache key carries the file's own size and mtime as well as the catalog
     * version: reinstalling the same version replaces the file under a new inode,
     * and an SQLite handle that stays open keeps reading the unlinked bytes.
     */
    internal suspend fun activeDatabase(): StoryChapterDatabase? {
        val chapterId = if (isEnabled()) activeChapterId() else ""
        if (chapterId.isBlank()) {
            // A cleared or disabled chapter must not keep the replaced file's handle.
            invalidateActiveDatabase()
            return null
        }
        val version = activeVersion()
        synchronized(databaseLock) {
            val file = storage.chapterFile(chapterId)
            if (!file.isFile || file.length() <= 0L) {
                releaseCachedDatabase()
                return null
            }
            val key = databaseCacheKey(chapterId, version, file)
            val cached = cachedDatabase
            if (cached != null && cachedDatabaseKey == key) return cached
            releaseCachedDatabase()
            val opened = runCatching { StoryChapterDatabase.open(file, chapterId) }
                .onFailure {
                    FgoLogger.warn(tag, "Active chapter database is unusable: $chapterId", it)
                    diagnosticEventStore?.record(
                        level = DiagnosticEventStore.LEVEL_ERROR,
                        category = DiagnosticEventStore.CATEGORY_STORY,
                        eventId = "story_chapter_db_corrupt",
                        title = "剧情章节数据库无法打开",
                        message = it.message.orEmpty().ifBlank { it.javaClass.simpleName },
                        detail = "chapter=$chapterId size=${file.length()}",
                        errorCode = it.javaClass.simpleName,
                        throwable = it
                    )
                }
                .getOrNull() ?: return null
            cachedDatabase = opened
            cachedDatabaseKey = key
            FgoLogger.debug(
                tag,
                "Chapter database opened: ${opened.describe()}, file=${file.length()}B@${file.lastModified()}"
            )
            return opened
        }
    }

    fun invalidateActiveDatabase() {
        synchronized(databaseLock) { releaseCachedDatabase() }
    }

    /** Caller holds [databaseLock]. */
    private fun releaseCachedDatabase() {
        cachedDatabase?.close()
        cachedDatabase = null
        cachedDatabaseKey = ""
    }

    private suspend fun download(url: String, target: File, expectedBytes: Long) {
        withContext(Dispatchers.IO) {
            val response = httpClient.get(url)
            if (!response.status.isSuccess()) {
                throw IllegalStateException("HTTP ${response.status.value} for $url")
            }
            val channel = response.bodyAsChannel()
            var written = 0L
            var lastReported = 0L
            target.outputStream().buffered().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    if (installCancelled) throw CancellationException("Install cancelled")
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read == -1) break
                    if (read > 0) {
                        output.write(buffer, 0, read)
                        written += read
                        if (written - lastReported >= PROGRESS_STEP_BYTES) {
                            lastReported = written
                            _installState.value = _installState.value.copy(
                                bytesRead = written,
                                totalBytes = if (expectedBytes > 0) expectedBytes else written
                            )
                        }
                    }
                }
            }
            _installState.value = _installState.value.copy(bytesRead = written, totalBytes = expectedBytes.coerceAtLeast(written))
        }
    }

    private fun cacheBustedUrl(url: String): String {
        val separator = if (url.contains('?')) '&' else '?'
        return "$url${separator}t=${System.currentTimeMillis()}"
    }

    companion object {
        private const val tag = "StoryLibrary"
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val REQUEST_TIMEOUT_MS = 60_000L
        private const val CATALOG_TTL_MS = 10 * 60 * 1000L
        private const val PROGRESS_STEP_BYTES = 256 * 1024L
    }
}

/**
 * Identity of the file an open handle reads, not of the catalog entry it came from.
 *
 * `chapterId@version` alone survives a reinstall of the same version, and the SQLite
 * handle would keep serving the replaced (unlinked) pack. Size and mtime change with
 * almost every replacement, so the handle is reopened instead.
 */
internal fun databaseCacheKey(chapterId: String, version: String, file: File): String =
    "$chapterId@$version@${file.length()}@${file.lastModified()}"

/** One place a chapter database can be fetched from, raw or gzip-compressed. */
internal data class StoryDownloadSource(
    val url: String,
    val gzip: Boolean,
    val expectedBytes: Long
)

/**
 * Download candidates for a chapter, compressed first when the catalog advertises it.
 *
 * The raw file is always last, so a missing, corrupt, or unreadable `.gz` falls back to
 * exactly the download path that shipped before gzip existed.
 */
internal fun StoryCatalogChapter.downloadSources(): List<StoryDownloadSource> {
    val rawUrl = dbUrl
    if (rawUrl.isNullOrBlank() || dbSize <= 0L) return emptyList()
    return buildList {
        val gzUrl = dbGzUrl
        if (!gzUrl.isNullOrBlank() && dbGzSize > 0L) {
            add(StoryDownloadSource(url = gzUrl, gzip = true, expectedBytes = dbGzSize))
        }
        add(StoryDownloadSource(url = rawUrl, gzip = false, expectedBytes = dbSize))
    }
}

/**
 * Expands [source] into [target], refusing payloads larger than [expectedBytes].
 *
 * GZIP also verifies its own CRC while reading, so a truncated or corrupt archive throws
 * here and the caller retries the raw file instead of installing a partial database.
 */
internal fun decompressGzip(source: File, target: File, expectedBytes: Long) {
    require(expectedBytes > 0L) { "Expected size must be positive" }
    GZIPInputStream(source.inputStream().buffered()).use { input ->
        target.outputStream().buffered().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var written = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) continue
                written += read
                check(written <= expectedBytes) {
                    "Gzip payload exceeds expected size: expected=$expectedBytes"
                }
                output.write(buffer, 0, read)
            }
            check(written == expectedBytes) {
                "Gzip payload size mismatch: expected=$expectedBytes, actual=$written"
            }
        }
    }
}
