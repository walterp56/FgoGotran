package com.fgogotran.diagnostic

import android.content.Context
import android.os.Build
import com.fgogotran.ui.about.formatDeviceLabel
import com.fgogotran.util.FgoLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

data class DiagnosticEvent(
    val timestampMs: Long,
    val level: String,
    val category: String,
    val eventId: String,
    val title: String,
    val message: String = "",
    val server: String = "",
    val mode: String = "",
    val speaker: String = "",
    val detail: String = "",
    val voiceType: String = "",
    val voiceName: String = "",
    val apiBackend: String = "",
    val errorCode: String = "",
    val textPreview: String = "",
    val repeatCount: Int = 1,
    val lastTimestampMs: Long = timestampMs,
    val stackTrace: String = ""
) {
    /** Most recent occurrence timestamp (differs from [timestampMs] when folded). */
    val effectiveTimestampMs: Long get() = maxOf(timestampMs, lastTimestampMs)
}

/** Optional safe runtime/configuration snapshot attached to exported text reports. */
data class DiagnosticReportContext(
    val deviceLines: List<String> = emptyList(),
    val healthLines: List<String> = emptyList(),
    val configLines: List<String> = emptyList(),
    val processExitLines: List<String> = emptyList(),
    val breadcrumbs: List<DiagnosticBreadcrumb> = emptyList(),
    val masterNameToRedact: String = ""
)

@Singleton
class DiagnosticEventStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val eventsFile = File(File(context.filesDir, "diagnostics"), "recent_events.tsv")
    private val exportDir = File(context.cacheDir, "diagnostics")
    private val _events = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val events: StateFlow<List<DiagnosticEvent>> = _events.asStateFlow()
    private var loadedFromDisk = false

    init {
        scope.launch {
            mutex.withLock {
                ensureLoadedLocked()
            }
        }
    }

    fun record(
        level: String,
        category: String,
        eventId: String,
        title: String,
        message: String = "",
        server: String = "",
        mode: String = "",
        speaker: String = "",
        detail: String = "",
        voiceType: String = "",
        voiceName: String = "",
        apiBackend: String = "",
        errorCode: String = "",
        textPreview: String = "",
        throwable: Throwable? = null,
        stackTrace: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val safeEvent = sanitizeEvent(
            DiagnosticEvent(
                timestampMs = timestampMs,
                level = level,
                category = category,
                eventId = eventId,
                title = title,
                message = message,
                server = server,
                mode = mode,
                speaker = speaker,
                detail = detail,
                voiceType = voiceType,
                voiceName = voiceName,
                apiBackend = apiBackend,
                errorCode = errorCode,
                textPreview = textPreview,
                repeatCount = 1,
                lastTimestampMs = timestampMs,
                stackTrace = stackTrace.ifBlank { DiagnosticSanitizer.compactStackTrace(throwable) }
            )
        )
        scope.launch {
            mutex.withLock {
                ensureLoadedLocked()
                val nextEvents = mergeAndPruneEvents(_events.value, safeEvent)
                _events.value = nextEvents
                writeEventsLocked(nextEvents)
            }
        }
    }

    /**
     * Synchronous best-effort write for uncaught exceptions right before the process terminates.
     * Avoids coroutines so the crash event is flushed atomically before JVM exit.
     */
    internal fun recordSyncForCrash(event: DiagnosticEvent) {
        val safeEvent = sanitizeEvent(event)
        val baseEvents = if (loadedFromDisk) _events.value else readRawEventsLocked()
        val nextEvents = mergeAndPruneEvents(baseEvents, safeEvent)
        _events.value = nextEvents
        writeEventsLocked(nextEvents)
    }

    fun clear() {
        scope.launch {
            mutex.withLock {
                loadedFromDisk = true
                _events.value = emptyList()
                writeEventsLocked(emptyList())
            }
        }
    }

    /** Awaits any pending disk load so callers (such as report builders) see persisted events. */
    suspend fun awaitLoaded(): List<DiagnosticEvent> {
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                ensureLoadedLocked()
                _events.value
            }
        }
    }

    suspend fun exportTextReport(
        eventsToExport: List<DiagnosticEvent> = _events.value,
        includeTextPreview: Boolean = false,
        reportContext: DiagnosticReportContext? = null
    ): File {
        return withContext(Dispatchers.IO) {
            mutex.withLock { ensureLoadedLocked() }
            exportDir.mkdirs()
            pruneStaleExportFiles()
            val file = File(exportDir, "fgogotran_diagnostic_${System.currentTimeMillis()}.txt")
            file.writeText(
                buildReport(
                    eventsToExport = eventsToExport,
                    includeTextPreview = includeTextPreview,
                    reportContext = reportContext
                ),
                Charsets.UTF_8
            )
            file
        }
    }

    fun buildReport(
        eventsToExport: List<DiagnosticEvent> = _events.value,
        includeTextPreview: Boolean = false,
        reportContext: DiagnosticReportContext? = null
    ): String {
        val masterName = reportContext?.masterNameToRedact.orEmpty()
        return buildString {
            appendLine("FgoGotran diagnostic report")
            appendLine("generated_at=${Instant.now()}")
            appendLine("package=${context.packageName}")
            appendLine("app_version=${appVersionLabel()}")
            appendLine("android_release=${Build.VERSION.RELEASE.orEmpty()}")
            appendLine("android_sdk=${Build.VERSION.SDK_INT}")
            appendLine("device=${formatDeviceLabel(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())}")
            appendLine("text_previews_included=$includeTextPreview")
            appendLine("event_count=${eventsToExport.size}")

            if (reportContext != null) {
                if (reportContext.deviceLines.isNotEmpty()) {
                    appendLine()
                    appendLine("[Device & Build]")
                    reportContext.deviceLines.forEach { appendLine(it) }
                }
                if (reportContext.healthLines.isNotEmpty()) {
                    appendLine()
                    appendLine("[Runtime Health]")
                    reportContext.healthLines.forEach { appendLine(it) }
                }
                if (reportContext.configLines.isNotEmpty()) {
                    appendLine()
                    appendLine("[App Configuration (Safe)]")
                    reportContext.configLines.forEach { appendLine(it) }
                }
                if (reportContext.processExitLines.isNotEmpty()) {
                    appendLine()
                    appendLine("[Recent Process Exits]")
                    reportContext.processExitLines.forEach { appendLine(it) }
                }
            }

            appendLine()
            appendLine("[Diagnostic Events (${eventsToExport.size})]")
            if (eventsToExport.isEmpty()) {
                appendLine("(none)")
            } else {
                eventsToExport.sortedByDescending { it.effectiveTimestampMs }.forEach { event ->
                    appendLine(event.formatForExport(includeTextPreview, masterName))
                }
            }

            val breadcrumbs = reportContext?.breadcrumbs.orEmpty()
            if (breadcrumbs.isNotEmpty()) {
                appendLine()
                appendLine("[Recent Breadcrumbs (${breadcrumbs.size})]")
                breadcrumbs.forEach { entry ->
                    appendLine(DiagnosticBreadcrumbs.formatForExport(entry))
                }
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        val raw = readRawEventsLocked()
        val loaded = pruneEvents(raw)
        _events.value = loaded
        if (loaded.size != raw.size) {
            writeEventsLocked(loaded)
        }
    }

    private fun readRawEventsLocked(): List<DiagnosticEvent> {
        if (!eventsFile.exists()) return emptyList()
        return runCatching {
            eventsFile.readLines(Charsets.UTF_8)
                .asSequence()
                .filter { it.isNotBlank() }
                .filterNot { it.startsWith(HEADER_PREFIX) }
                .mapNotNull(::parseEvent)
                .toList()
        }.getOrDefault(emptyList())
    }

    private fun writeEventsLocked(events: List<DiagnosticEvent>) {
        val failure = writeDiagnosticFile(eventsFile) { writer ->
            writer.appendLine(HEADER)
            events.sortedBy { it.effectiveTimestampMs }.forEach { event ->
                writer.appendLine(event.toTsvLine())
            }
        }
        if (failure != null) {
            // Do not record this in the store: that would retry the failing write recursively.
            FgoLogger.warn("Diagnostics", "Could not persist diagnostic events; keeping in-memory events", failure)
        }
    }

    private fun pruneEvents(events: List<DiagnosticEvent>, now: Long = System.currentTimeMillis()): List<DiagnosticEvent> {
        val minTimestamp = now - RETENTION_MS
        return events
            .filter { it.effectiveTimestampMs >= minTimestamp }
            .sortedBy { it.effectiveTimestampMs }
            .takeLast(MAX_EVENTS)
    }

    private fun mergeAndPruneEvents(
        existing: List<DiagnosticEvent>,
        incoming: DiagnosticEvent
    ): List<DiagnosticEvent> {
        val key = duplicateKeyFor(incoming)
        val matchIndex = existing.indexOfLast { candidate ->
            duplicateKeyFor(candidate) == key &&
                kotlin.math.abs(incoming.timestampMs - candidate.effectiveTimestampMs) < DUPLICATE_SUPPRESS_MS
        }
        val merged = if (matchIndex >= 0) {
            val previous = existing[matchIndex]
            val folded = previous.copy(
                repeatCount = (previous.repeatCount + incoming.repeatCount).coerceAtMost(MAX_REPEAT_COUNT),
                timestampMs = minOf(previous.timestampMs, incoming.timestampMs),
                lastTimestampMs = maxOf(previous.effectiveTimestampMs, incoming.effectiveTimestampMs),
                stackTrace = incoming.stackTrace.ifBlank { previous.stackTrace },
                detail = incoming.detail.ifBlank { previous.detail }
            )
            existing.toMutableList().apply { set(matchIndex, folded) }
        } else {
            existing + incoming
        }
        return pruneEvents(merged, now = maxOf(System.currentTimeMillis(), incoming.effectiveTimestampMs))
    }

    private fun sanitizeEvent(raw: DiagnosticEvent): DiagnosticEvent {
        return DiagnosticEvent(
            timestampMs = raw.timestampMs,
            level = normalizeToken(raw.level).ifBlank { LEVEL_INFO },
            category = normalizeToken(raw.category).ifBlank { CATEGORY_APP_ERROR },
            eventId = normalizeToken(raw.eventId).ifBlank { "unknown_event" },
            title = DiagnosticSanitizer.redactSecrets(raw.title).cleanField(TITLE_MAX_CHARS),
            message = DiagnosticSanitizer.redactSecrets(raw.message).cleanField(MESSAGE_MAX_CHARS),
            server = raw.server.cleanField(SHORT_FIELD_MAX_CHARS),
            mode = raw.mode.cleanField(SHORT_FIELD_MAX_CHARS),
            speaker = raw.speaker.cleanField(SPEAKER_MAX_CHARS),
            detail = DiagnosticSanitizer.redactSecrets(raw.detail).cleanField(DETAIL_MAX_CHARS),
            voiceType = raw.voiceType.cleanField(SHORT_FIELD_MAX_CHARS),
            voiceName = raw.voiceName.cleanField(SHORT_FIELD_MAX_CHARS),
            apiBackend = raw.apiBackend.cleanField(SHORT_FIELD_MAX_CHARS),
            errorCode = raw.errorCode.cleanField(SHORT_FIELD_MAX_CHARS),
            textPreview = DiagnosticSanitizer.redactSecrets(raw.textPreview).cleanField(TEXT_PREVIEW_MAX_CHARS),
            repeatCount = raw.repeatCount.coerceIn(1, MAX_REPEAT_COUNT),
            lastTimestampMs = maxOf(raw.timestampMs, raw.lastTimestampMs),
            stackTrace = DiagnosticSanitizer.redactSecrets(raw.stackTrace).take(STACK_TRACE_MAX_CHARS)
        )
    }

    private fun duplicateKeyFor(event: DiagnosticEvent): String {
        return listOf(
            event.category,
            event.eventId,
            event.server,
            event.mode,
            event.speaker,
            event.voiceName,
            event.apiBackend,
            event.errorCode,
            DiagnosticSanitizer.normalizeForDedup(event.message),
            DiagnosticSanitizer.normalizeForDedup(event.detail.take(80))
        ).joinToString("|")
    }

    private fun pruneStaleExportFiles() {
        runCatching {
            val files = exportDir.listFiles { file ->
                file.isFile && file.name.startsWith("fgogotran_diagnostic_") && file.name.endsWith(".txt")
            } ?: return
            files.sortedByDescending { it.lastModified() }
                .drop(MAX_CACHED_EXPORTS)
                .forEach { it.delete() }
        }
    }

    private fun parseEvent(line: String): DiagnosticEvent? {
        val columns = line.split('\t')
        if (columns.size < LEGACY_COLUMN_COUNT) return null
        val timestampMs = columns[0].toLongOrNull() ?: return null
        val repeatCount = columns.getOrNull(15)?.toIntOrNull()?.coerceIn(1, MAX_REPEAT_COUNT) ?: 1
        val lastTimestampMs = columns.getOrNull(16)?.toLongOrNull()?.let { maxOf(timestampMs, it) } ?: timestampMs
        val stackTrace = columns.getOrNull(17)?.let(DiagnosticSanitizer::decodeMultilineTsvField).orEmpty()
        return DiagnosticEvent(
            timestampMs = timestampMs,
            level = columns[1],
            category = columns[2],
            eventId = columns[3],
            title = columns[4],
            message = columns[5],
            server = columns[6],
            mode = columns[7],
            speaker = columns[8],
            detail = columns[9],
            voiceType = columns[10],
            voiceName = columns[11],
            apiBackend = columns[12],
            errorCode = columns[13],
            textPreview = columns[14],
            repeatCount = repeatCount,
            lastTimestampMs = lastTimestampMs,
            stackTrace = stackTrace
        )
    }

    private fun DiagnosticEvent.toTsvLine(): String {
        return listOf(
            timestampMs.toString(),
            level,
            category,
            eventId,
            title.toTsvField(),
            message.toTsvField(),
            server.toTsvField(),
            mode.toTsvField(),
            speaker.toTsvField(),
            detail.toTsvField(),
            voiceType.toTsvField(),
            voiceName.toTsvField(),
            apiBackend.toTsvField(),
            errorCode.toTsvField(),
            textPreview.toTsvField(),
            repeatCount.toString(),
            effectiveTimestampMs.toString(),
            DiagnosticSanitizer.encodeMultilineTsvField(stackTrace)
        ).joinToString("\t")
    }

    private fun DiagnosticEvent.formatForExport(
        includeTextPreview: Boolean,
        masterName: String
    ): String {
        fun safe(value: String): String = DiagnosticSanitizer.redactSecrets(value, masterName)

        val parts = mutableListOf<String>()
        parts += Instant.ofEpochMilli(effectiveTimestampMs).toString()
        if (repeatCount > 1) {
            parts += "x$repeatCount(first=${Instant.ofEpochMilli(timestampMs)})"
        }
        parts += level.uppercase()
        if (category.isNotBlank()) parts += "cat=$category"
        parts += eventId
        if (title.isNotBlank()) parts += "title=${safe(title)}"
        if (server.isNotBlank()) parts += "server=$server"
        if (mode.isNotBlank()) parts += "mode=$mode"
        if (speaker.isNotBlank()) parts += "speaker=${safe(speaker)}"
        if (voiceType.isNotBlank()) parts += "voice_type=$voiceType"
        if (voiceName.isNotBlank()) parts += "voice=$voiceName"
        if (apiBackend.isNotBlank()) parts += "api=$apiBackend"
        if (errorCode.isNotBlank()) parts += "code=$errorCode"
        if (message.isNotBlank()) parts += "message=${safe(message)}"
        if (detail.isNotBlank()) parts += "detail=${safe(detail)}"
        if (includeTextPreview && textPreview.isNotBlank()) {
            parts += "text=${safe(textPreview)}"
        }
        val headerLine = parts.joinToString(" | ")
        if (stackTrace.isBlank()) return headerLine
        val traceLines = safe(stackTrace)
            .lineSequence()
            .filter { it.isNotBlank() }
            .joinToString("\n") { "    $it" }
        return "$headerLine\n$traceLines"
    }

    @Suppress("DEPRECATION")
    private fun appVersionLabel(): String {
        return runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
            "${info.versionName}($code)"
        }.getOrDefault("unknown")
    }

    private fun String.toTsvField(): String {
        return replace('\t', ' ')
            .replace('\r', ' ')
            .replace('\n', ' ')
            .trim()
    }

    private fun String.cleanField(maxChars: Int): String {
        return toTsvField().take(maxChars)
    }

    private fun normalizeToken(value: String): String {
        return value.trim()
            .lowercase()
            .replace(Regex("[^a-z0-9_]+"), "_")
            .trim('_')
            .take(SHORT_FIELD_MAX_CHARS)
    }

    companion object {
        const val LEVEL_ERROR = "error"
        const val LEVEL_WARNING = "warning"
        const val LEVEL_INFO = "info"
        const val CATEGORY_APP_ERROR = "app_error"
        const val CATEGORY_SETUP = "setup"
        const val CATEGORY_DATA_UPDATE = "data_update"
        const val CATEGORY_OCR = "ocr"
        const val CATEGORY_STORY = "story"
        const val CATEGORY_CRASH = "crash"
        const val CATEGORY_MISSING_VOICE = "missing_voice"
        const val CATEGORY_TEMP_VOICE_API = "temp_voice_api"
        const val CATEGORY_VOICE_HINT_API = "voice_hint_api"
        const val CATEGORY_LIVE_VOICE_TRANSLATION = "live_voice_translation"
        private const val MAX_EVENTS = 300
        private const val MAX_REPEAT_COUNT = 9999
        private const val MAX_CACHED_EXPORTS = 3
        private const val RETENTION_MS = 7L * 24L * 60L * 60L * 1000L
        private const val DUPLICATE_SUPPRESS_MS = 60_000L
        private const val SHORT_FIELD_MAX_CHARS = 64
        private const val TITLE_MAX_CHARS = 80
        private const val MESSAGE_MAX_CHARS = 220
        private const val SPEAKER_MAX_CHARS = 80
        private const val DETAIL_MAX_CHARS = 320
        private const val TEXT_PREVIEW_MAX_CHARS = 80
        private const val STACK_TRACE_MAX_CHARS = 700
        private const val LEGACY_COLUMN_COUNT = 15
        private const val HEADER_PREFIX = "timestamp_ms\t"
        private const val HEADER =
            "timestamp_ms\tlevel\tcategory\tevent_id\ttitle\tmessage\tserver\tmode\tspeaker\tdetail\tvoice_type\tvoice_name\tapi_backend\terror_code\ttext_preview\trepeat_count\tlast_timestamp_ms\tstack_trace"
    }
}
